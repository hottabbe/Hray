package dev.xrayvpn.ui

/**
 * Section titles come from the subscription itself and are often decorated with
 * emoji/arrows. They are valid data for grouping, but too noisy for compact UI
 * labels such as chips and the per-app server picker.
 */
internal fun sectionDisplayLabel(raw: String): String {
    val builder = StringBuilder(raw.length)
    var index = 0
    while (index < raw.length) {
        val codePoint = raw.codePointAt(index)
        val width = Character.charCount(codePoint)
        val decorative = when (codePoint) {
            in 0x1F000..0x1FAFF, in 0x2600..0x27BF, in 0x2B00..0x2BFF,
            0xFE0F, 0xFE0E, 0x200D, 0x20E3, in 0xE0020..0xE007F,
            -> true
            else -> false
        }
        if (!decorative) builder.appendCodePoint(codePoint)
        index += width
    }
    return builder.toString()
        .trim()
        .trim('·', '-', '—', '|', ' ')
        .trim()
        .ifEmpty { "Прочее" }
}
