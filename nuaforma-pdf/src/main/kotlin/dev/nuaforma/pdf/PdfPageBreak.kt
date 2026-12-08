package dev.nuaforma.pdf

import java.util.Collections

/** In-paragraph hard page break. Optional destinations identify the caret before the break. */
class PdfPageBreak private constructor(val style: PdfTextStyle, destinations: List<PdfDestination>,
                                       val followingParagraphMark: PdfTextStyle?) : PdfInline {
    constructor(style: PdfTextStyle) : this(style, emptyList(), null)

    val destinations: List<PdfDestination> = Collections.unmodifiableList(ArrayList(destinations))

    init {
        require(this.destinations.size <= 32 && this.destinations.map { it.name }.distinct().size == this.destinations.size) {
            "Invalid page break destinations"
        }
        require(followingParagraphMark == null || this.destinations.isEmpty()) {
            "A page break with a following paragraph mark cannot carry destinations"
        }
    }

    fun withDestinations(destinations: List<PdfDestination>): PdfPageBreak = PdfPageBreak(style, destinations, followingParagraphMark)

    /** The terminal break leaves a blank line for this paragraph mark on the next page. */
    fun withFollowingParagraphMark(style: PdfTextStyle?): PdfPageBreak = PdfPageBreak(this.style, destinations, style)

    operator fun component1(): PdfTextStyle = style

    fun copy(style: PdfTextStyle = this.style): PdfPageBreak = PdfPageBreak(style, destinations, followingParagraphMark)

    override fun equals(other: Any?): Boolean =
        other is PdfPageBreak && other.style == style && other.destinations == destinations &&
            other.followingParagraphMark == followingParagraphMark

    override fun hashCode(): Int = 31 * (31 * style.hashCode() + destinations.hashCode()) + followingParagraphMark.hashCode()

    override fun toString(): String = "PdfPageBreak(style=$style, destinations=$destinations, followingParagraphMark=$followingParagraphMark)"
}
