package dev.nuaforma.pdf

import java.util.Collections

/** A point in a shape's local coordinate space, measured from its top left in points. */
data class PdfPathPoint(val x: Float, val y: Float) {
    init { require(x in 0f..14_400f && y in 0f..14_400f) { "Invalid fill path point" } }
}

sealed interface PdfFillPathSegment {
    val end: PdfPathPoint

    data class LineTo(override val end: PdfPathPoint) : PdfFillPathSegment
    data class CubicTo(val firstControl: PdfPathPoint, val secondControl: PdfPathPoint, override val end: PdfPathPoint) : PdfFillPathSegment
}

/** One closed, opaque fill outline consisting of straight segments and cubic Bézier curves. */
class PdfFillPath(val start: PdfPathPoint, segments: List<PdfFillPathSegment>) {
    val segments: List<PdfFillPathSegment> = Collections.unmodifiableList(ArrayList(segments))

    init { require(this.segments.size in 2..64) { "Invalid fill path segment count" } }

    override fun equals(other: Any?): Boolean = other is PdfFillPath && start == other.start && segments == other.segments

    override fun hashCode(): Int = 31 * start.hashCode() + segments.hashCode()
}

/** An opaque path painted at a signed offset from its owning table-cell paragraph. */
data class PdfCellPath(
    val left: Float, val top: Float, val width: Float, val height: Float, val path: PdfFillPath,
    val fill: PdfColor?, val border: PdfBorder?, val drawingOrder: PdfDrawingOrder,
) {
    init {
        require(left in -14_400f..14_400f && top in -14_400f..14_400f && width in .1f..1_000f && height in .1f..1_000f &&
            (fill != null || border != null)) { "Invalid table-cell path" }
        fun contains(point: PdfPathPoint) = point.x <= width && point.y <= height
        require(contains(path.start) && path.segments.all { segment ->
            contains(segment.end) && (segment !is PdfFillPathSegment.CubicTo || contains(segment.firstControl) && contains(segment.secondControl))
        }) { "Table-cell path exceeds its view box" }
    }
}
