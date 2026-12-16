package dev.nuaforma.pdf

/** Opaque vector strokes, expressed in PDF points independently of the source format. */
enum class PdfLineStyle { SOLID, DASHED, DOTTED, DOUBLE, THIN_THICK_SMALL_GAP, THICK_THIN_SMALL_GAP }

internal const val COMPOUND_BORDER_SMALL_GAP = .75f

data class PdfLineStroke @JvmOverloads constructor(
    val width: Float = 1f,
    val color: PdfColor = PdfColor(0, 0, 0),
    val style: PdfLineStyle = PdfLineStyle.SOLID,
    val dashOn: Float? = null,
    val dashOff: Float? = null,
) {
    init {
        require(width.isFinite() && width in .1f..4f) { "Invalid line width" }
        require(dashOn == null && dashOff == null || style in setOf(PdfLineStyle.DASHED, PdfLineStyle.DOTTED) &&
            dashOn != null && dashOff != null && dashOn.isFinite() && dashOff.isFinite() && dashOn in .1f..14_400f && dashOff in .1f..14_400f) { "Invalid line dash pattern" }
    }
    val extent: Float get() = when (style) {
        PdfLineStyle.DOUBLE -> 3 * width
        PdfLineStyle.THIN_THICK_SMALL_GAP, PdfLineStyle.THICK_THIN_SMALL_GAP -> width + 2 * COMPOUND_BORDER_SMALL_GAP
        else -> width
    }
}

data class PdfParagraphEdge @JvmOverloads constructor(val stroke: PdfLineStroke, val space: Float = 0f) {
    init { require(space.isFinite() && space in 0f..31f) { "Invalid paragraph border spacing" } }
}

/** Select physical pages within a page sequence, independent of their printed numbering. */
enum class PdfPageFrameDisplay { ALL, FIRST, EXCEPT_FIRST }

/** Physical edges of a rectangular page frame. */
enum class PdfPageEdge { TOP, RIGHT, BOTTOM, LEFT }

/** Offsets measure from each physical page edge to the first visible stroke. */
class PdfPageFrame private constructor(
    val offsets: PdfMargins,
    val border: PdfBorder,
    val display: PdfPageFrameDisplay,
    wideOuterEdges: Set<PdfPageEdge>?,
) {
    @JvmOverloads constructor(
        offsets: PdfMargins,
        border: PdfBorder,
        display: PdfPageFrameDisplay = PdfPageFrameDisplay.ALL,
    ) : this(offsets, border, display, null)

    /** Null is a solid frame. An empty set puts the wider stroke on the inside of every edge. */
    val wideOuterEdges: Set<PdfPageEdge>? = wideOuterEdges?.let {
        java.util.Collections.unmodifiableSet(it.toSet())
    }

    /** A compound frame has thin and wide strokes with a gap equal to the thin stroke. */
    fun withCompoundStroke(wideOuterEdges: Set<PdfPageEdge>?): PdfPageFrame =
        PdfPageFrame(offsets, border, display, wideOuterEdges)

    internal val extent: Float get() = if (wideOuterEdges == null) border.width else 2 * border.width

    operator fun component1(): PdfMargins = offsets
    operator fun component2(): PdfBorder = border
    operator fun component3(): PdfPageFrameDisplay = display

    fun copy(offsets: PdfMargins = this.offsets, border: PdfBorder = this.border, display: PdfPageFrameDisplay = this.display): PdfPageFrame =
        PdfPageFrame(offsets, border, display, wideOuterEdges)

    override fun equals(other: Any?): Boolean = other is PdfPageFrame && offsets == other.offsets &&
        border == other.border && display == other.display && wideOuterEdges == other.wideOuterEdges

    override fun hashCode(): Int {
        val base = (offsets.hashCode() * 31 + border.hashCode()) * 31 + display.hashCode()
        return wideOuterEdges?.let { base * 31 + it.hashCode() } ?: base
    }

    override fun toString(): String {
        val compound = wideOuterEdges?.let { ", wideOuterEdges=$it" }.orEmpty()
        return "PdfPageFrame(offsets=$offsets, border=$border, display=$display$compound)"
    }
}

/** Equal borders and indents on consecutive paragraphs form one frame. */
data class PdfParagraphBorders @JvmOverloads constructor(
    val top: PdfParagraphEdge? = null,
    val right: PdfParagraphEdge? = null,
    val bottom: PdfParagraphEdge? = null,
    val left: PdfParagraphEdge? = null,
    val between: PdfParagraphEdge? = null,
    val connectAdjacent: Boolean = true,
)

/** Vertical interval in points relative to the owning paragraph's first line. */
data class PdfLineWrap(val top: Float, val bottom: Float) {
    init {
        require(top in 0f..14_400f && bottom in 0f..14_400f && bottom > top) { "Invalid line wrap interval" }
    }
}

/** A line anchored to the paragraph's outer origin or physical page axes. */
data class PdfLineDrawing(
    val fromX: Float, val fromY: Float, val toX: Float, val toY: Float,
    val stroke: PdfLineStroke,
    val pageX: Boolean, val pageY: Boolean,
    val behindText: Boolean,
    val paragraphWrap: PdfLineWrap?,
    val drawingOrder: PdfDrawingOrder?,
    /** Clip a nearly horizontal, fixed-height line at the physical paper edges. */
    val clipAtPageEdge: Boolean,
) {
    @JvmOverloads
    constructor(fromX: Float, fromY: Float, toX: Float, toY: Float, stroke: PdfLineStroke,
        pageX: Boolean, pageY: Boolean, behindText: Boolean, paragraphWrap: PdfLineWrap?, drawingOrder: PdfDrawingOrder? = null) :
        this(fromX, fromY, toX, toY, stroke, pageX, pageY, behindText, paragraphWrap, drawingOrder, false)

    @JvmOverloads
    constructor(fromX: Float, fromY: Float, toX: Float, toY: Float, stroke: PdfLineStroke = PdfLineStroke(),
        pageX: Boolean = false, pageY: Boolean = false, behindText: Boolean = true) :
        this(fromX, fromY, toX, toY, stroke, pageX, pageY, behindText, null)

    init {
        require(listOf(fromX, fromY, toX, toY).all { it.isFinite() && it in -14_400f..14_400f }) { "Invalid line coordinates" }
        require(fromX != toX || fromY != toY) { "A line requires distinct endpoints" }
        require(!clipAtPageEdge || (pageY && paragraphWrap == null && fromX != toX && kotlin.math.abs(fromY - toY) <= 1f)) {
            "Page clipping requires a nearly horizontal line at a fixed page height"
        }
        require(drawingOrder == null || pageX && pageY && paragraphWrap == null &&
            behindText == (drawingOrder.layer == PdfDrawingLayer.BACKGROUND)) {
            "An ordered line requires a matching physical page layer"
        }
        require(paragraphWrap == null || !pageY && fromY == toY &&
            fromY in paragraphWrap.top..paragraphWrap.bottom) { "Line wrapping requires a horizontal paragraph-relative line" }
    }
}
