package dev.xrayvpn.profiles

import org.json.JSONArray
import org.json.JSONObject
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.error.YAMLException
import org.yaml.snakeyaml.nodes.Tag
import org.yaml.snakeyaml.representer.Representer
import org.yaml.snakeyaml.resolver.Resolver
import java.util.regex.Pattern

/** YAML files must describe an Xray JSON-shaped object or list of objects. */
internal object XrayYamlImport {
    // These are the top-level keys an Xray YAML document can use. Leave link
    // lists, Base64 and JSON on the existing import path.
    private val configKey = Regex("""(?:^|\n)[ \t]*(?:-[ \t]*)?(?:["'])?(?:inbounds|outbounds|remarks|routing|dns)(?:["'])?[ \t]*:""")

    fun normalize(body: String): String {
        val content = body.trimStart().removePrefix("\uFEFF").trimStart()
        if (content.startsWith('{') || content.startsWith('[') || !configKey.containsMatchIn(content)) return body
        return toJson(content)
    }

    fun toJson(body: String): String {
        val options = LoaderOptions().apply {
            isAllowDuplicateKeys = false
            maxAliasesForCollections = 0
            nestingDepthLimit = 40
            codePointLimit = MAX_SUBSCRIPTION_BYTES
        }
        val output = DumperOptions()
        val yaml = Yaml(SafeConstructor(options), Representer(output), output, options, JsonResolver())
        val parsed = try {
            yaml.load<Any?>(body)
        } catch (_: YAMLException) {
            throw IllegalArgumentException("Invalid YAML")
        }
        require(parsed is Map<*, *> || parsed is List<*>)
        var remaining = MAX_SUBSCRIPTION_BYTES
        val consume: (Int) -> Unit = { size ->
            remaining -= size
            require(remaining >= 0)
        }
        return jsonValue(parsed, 0, consume).toString().also { require(it.length <= MAX_SUBSCRIPTION_BYTES) }
    }

    private fun jsonValue(value: Any?, depth: Int, consume: (Int) -> Unit): Any {
        require(depth <= 40)
        consume(4)
        return when (value) {
            null -> JSONObject.NULL
            is String -> value.also { consume(it.length) }
            is Boolean -> value
            is Number -> value.also {
                require(it.toDouble().isFinite())
                consume(it.toString().length)
            }
            is Map<*, *> -> JSONObject().apply {
                for ((key, item) in value) {
                    require(key is String)
                    consume(key.length)
                    put(key, jsonValue(item, depth + 1, consume))
                }
            }
            is List<*> -> JSONArray().apply {
                value.forEach { put(jsonValue(it, depth + 1, consume)) }
            }
            else -> throw IllegalArgumentException("Unsupported YAML value")
        }
    }

    // Keep Xray strings like `on`, `off` and unquoted dates intact.
    private class JsonResolver : Resolver() {
        override fun addImplicitResolvers() {
            addImplicitResolver(Tag.BOOL, Pattern.compile("^(?:true|false)$"), "tf")
            addImplicitResolver(Tag.INT, Pattern.compile("^-?(?:0|[1-9][0-9]*)$"), "-0123456789")
            addImplicitResolver(Tag.FLOAT, Pattern.compile("^-?(?:0|[1-9][0-9]*)(?:(?:\\.[0-9]+)(?:[eE][+-]?[0-9]+)?|[eE][+-]?[0-9]+)$"), "-0123456789")
            addImplicitResolver(Tag.NULL, Pattern.compile("^(?:null|~)?$"), "n~\u0000")
        }
    }
}
