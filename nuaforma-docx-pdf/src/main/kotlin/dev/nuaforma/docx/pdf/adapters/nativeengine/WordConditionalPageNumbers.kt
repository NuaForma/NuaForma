package dev.nuaforma.docx.pdf.adapters.nativeengine

/** The nested PAGE markers are inserted by the OOXML field reader, never taken from source text. */
internal object WordConditionalPageNumbers {
    const val operand = '\uFFFC'
    private val syntax = Regex(
        """IF\s*$operand\s*=\s*([0-9]{1,4})\s+"([^"]{0,80})"\s+"([^"]{0,80})"\s*""",
        RegexOption.IGNORE_CASE,
    )

    data class Condition(val page: Int, val match: Boolean, val before: String, val after: String, val other: String)

    fun begins(code: CharSequence): Boolean = code.toString().trim().equals("IF", ignoreCase = true)

    fun parse(code: String, fail: (String) -> Nothing): Condition {
        val normalized = code.trim().replace('„', '"').replace('“', '"').replace('”', '"')
        val (number, onMatch, onMismatch) = syntax.matchEntire(normalized)?.destructured
            ?: fail("Unsupported conditional page number instruction")
        val match = operand in onMatch
        val shown = if (match) onMatch else onMismatch
        val other = if (match) onMismatch else onMatch
        if (shown.count { it == operand } != 1 || operand in other ||
            (shown + other).any { it.isISOControl() }) fail("A conditional page number requires one numbered branch and one literal branch")
        return Condition(number.toInt(), match, shown.substringBefore(operand), shown.substringAfter(operand), other)
    }
}
