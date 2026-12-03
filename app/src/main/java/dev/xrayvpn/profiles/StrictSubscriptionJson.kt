package dev.xrayvpn.profiles

/** Strict and bounded JSON reader, shared by Android and JVM tests without Android's lenient JSONObject. */
internal object StrictSubscriptionJson {
    fun read(text: String): Any? = try {
        Reader(text).read()
    } catch (_: MalformedJson) {
        null
    }

    class Object(val fields: Map<String, Any?>)
    class Number(val literal: String)

    private object MalformedJson : RuntimeException(null, null, false, false)

    private class Reader(private val text: String) {
        private var index = 0
        private var values = 0

        fun read(): Any? {
            val root = value(0)
            whitespace()
            if (index != text.length) throw MalformedJson
            return root
        }

        private fun value(depth: Int): Any? {
            require(depth <= 32 && ++values <= 250_000) { "Subscription JSON is too complex." }
            whitespace()
            return when (peek()) {
                '{' -> jsonObject(depth)
                '[' -> array(depth)
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                '-', in '0'..'9' -> number()
                else -> throw MalformedJson
            }
        }

        private fun jsonObject(depth: Int): Object {
            take('{')
            val fields = LinkedHashMap<String, Any?>()
            whitespace()
            if (!take('}')) {
                do {
                    whitespace()
                    val key = string()
                    if (key in fields) throw MalformedJson
                    whitespace()
                    expect(':')
                    fields[key] = value(depth + 1)
                    whitespace()
                } while (take(','))
                expect('}')
            }
            return Object(fields)
        }

        private fun array(depth: Int): List<Any?> {
            take('[')
            val items = ArrayList<Any?>()
            whitespace()
            if (!take(']')) {
                do {
                    items.add(value(depth + 1))
                    whitespace()
                } while (take(','))
                expect(']')
            }
            return items
        }

        private fun string(): String {
            expect('"')
            val result = StringBuilder()
            while (index < text.length) {
                val char = text[index++]
                when {
                    char == '"' -> return result.toString()
                    char == '\\' -> appendCharacter(result, escapedCharacter())
                    char < ' ' -> throw MalformedJson
                    else -> appendCharacter(result, char)
                }
            }
            throw MalformedJson
        }

        private fun appendCharacter(result: StringBuilder, char: Char) {
            if (char.isLowSurrogate()) throw MalformedJson
            result.append(char)
            if (char.isHighSurrogate()) {
                if (index == text.length) throw MalformedJson
                val rawLow = text[index++]
                val low = if (rawLow == '\\') escapedCharacter() else rawLow
                if (!low.isLowSurrogate()) throw MalformedJson
                result.append(low)
            }
        }

        private fun escapedCharacter(): Char {
            if (index == text.length) throw MalformedJson
            return when (val char = text[index++]) {
                '"', '\\', '/' -> char
                'b' -> '\b'
                'f' -> '\u000C'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> {
                    if (index + 4 > text.length) throw MalformedJson
                    var code = 0
                    repeat(4) {
                        val digit = when (val hex = text[index++]) {
                            in '0'..'9' -> hex - '0'
                            in 'a'..'f' -> hex - 'a' + 10
                            in 'A'..'F' -> hex - 'A' + 10
                            else -> throw MalformedJson
                        }
                        code = code * 16 + digit
                    }
                    code.toChar()
                }
                else -> throw MalformedJson
            }
        }

        private fun number(): Number {
            val start = index
            take('-')
            if (!take('0')) digits()
            if (take('.')) digits()
            if (take('e') || take('E')) {
                if (!take('+')) take('-')
                digits()
            }
            return Number(text.substring(start, index))
        }

        private fun digits() {
            val start = index
            while (peek() in '0'..'9') index++
            if (index == start) throw MalformedJson
        }

        private fun literal(token: String, value: Any?): Any? {
            if (!text.startsWith(token, index)) throw MalformedJson
            index += token.length
            return value
        }

        private fun whitespace() {
            while (peek() in " \t\r\n") index++
        }

        private fun peek(): Char = text.getOrElse(index) { '\u0000' }

        private fun take(char: Char): Boolean {
            if (peek() != char) return false
            index++
            return true
        }

        private fun expect(char: Char) {
            if (!take(char)) throw MalformedJson
        }
    }
}
