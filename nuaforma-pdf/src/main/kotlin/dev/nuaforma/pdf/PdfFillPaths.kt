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
