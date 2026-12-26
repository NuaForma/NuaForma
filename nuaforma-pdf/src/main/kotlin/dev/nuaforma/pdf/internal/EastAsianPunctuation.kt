package dev.nuaforma.pdf.internal

internal enum class EastAsianPunctuation(private val before: Float, private val after: Float) {
    OPENING(.5f, 0f),
    CLOSING(0f, .5f),
    MIDDLE(.25f, .25f);

    fun allowance(advance: Float, ink: TextMetrics): Allowance = Allowance(
        minOf(advance * before, ink.inkLeft.coerceAtLeast(0f)),
        minOf(advance * after, (advance - ink.inkRight).coerceAtLeast(0f)),
    )

    fun kernsWith(right: EastAsianPunctuation?): Boolean = this != MIDDLE && this == right

    data class Allowance(val leading: Float, val trailing: Float) {
        fun total(first: Boolean): Float = if (first) trailing else leading + trailing
    }

    companion object {
        fun of(character: Char, centered: Boolean = false): EastAsianPunctuation? = when (character) {
            in "（［｛〈《「『【〔〖〘〚" -> OPENING
            in "、。，．" -> if (centered) MIDDLE else CLOSING
            in "）］｝〉》」』】〕〗〙〛" -> CLOSING
            '・', '：', '；' -> MIDDLE
            else -> null
        }
    }
}
