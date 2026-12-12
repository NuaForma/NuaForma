package dev.nuaforma.pdf

import java.util.Collections

/** In-paragraph hard break. Optional destinations identify the caret before the break. */
class PdfPageBreak private constructor(val style: PdfTextStyle, destinations: List<PdfDestination>,
                                       val followingParagraphMark: PdfTextStyle?, val advancesColumn: Boolean) : PdfInline {
    constructor(style: PdfTextStyle) : this(style, emptyList(), null, false)

    val destinations: List<PdfDestination> = Collections.unmodifiableList(ArrayList(destinations))

    init {
        require(this.destinations.size <= 32 && this.destinations.map { it.name }.distinct().size == this.destinations.size) {
            "Invalid page break destinations"
        }
        require(followingParagraphMark == null || this.destinations.isEmpty()) {
            "A page break with a following paragraph mark cannot carry destinations"
        }
    }

    fun withDestinations(destinations: List<PdfDestination>): PdfPageBreak =
        PdfPageBreak(style, destinations, followingParagraphMark, advancesColumn)

    /** The terminal break leaves a blank line for this paragraph mark in the next region. */
    fun withFollowingParagraphMark(style: PdfTextStyle?): PdfPageBreak =
        PdfPageBreak(this.style, destinations, style, advancesColumn)

    /** Advance to the next body column when one remains on the current page. */
    fun withColumnAdvance(): PdfPageBreak = PdfPageBreak(style, destinations, followingParagraphMark, true)

    operator fun component1(): PdfTextStyle = style

    fun copy(style: PdfTextStyle = this.style): PdfPageBreak =
        PdfPageBreak(style, destinations, followingParagraphMark, advancesColumn)

    override fun equals(other: Any?): Boolean =
        other is PdfPageBreak && other.style == style && other.destinations == destinations &&
            other.followingParagraphMark == followingParagraphMark && other.advancesColumn == advancesColumn

    override fun hashCode(): Int =
        31 * (31 * (31 * style.hashCode() + destinations.hashCode()) + followingParagraphMark.hashCode()) + advancesColumn.hashCode()

    override fun toString(): String =
        "PdfPageBreak(style=$style, destinations=$destinations, followingParagraphMark=$followingParagraphMark, advancesColumn=$advancesColumn)"
}
