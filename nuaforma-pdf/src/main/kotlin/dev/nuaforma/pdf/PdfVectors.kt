package dev.nuaforma.pdf

import java.util.Collections

/** Inline vector geometry with independent advances in points. */
sealed interface PdfInlineVector : PdfInline {
    val advanceWidth: Float
    val advanceHeight: Float
}

/** Position and span of an inline rule's ink relative to the run origin and text baseline. */
data class PdfHorizontalRuleInk(val left: Float, val length: Float, val rise: Float) {
    init {
        require(left in 0f..8f && length in .1f..1000f && rise in 0f..8f) { "Invalid inline rule ink geometry" }
    }
}

/** An opaque horizontal stroke with its advance and ink measured in points. */
data class PdfHorizontalRuleRun @JvmOverloads constructor(
    val width: Float, val stroke: PdfLineStroke, val ink: PdfHorizontalRuleInk? = null,
) : PdfInlineVector {
    init {
        require(width in .1f..1000f && (ink == null || ink.length <= width + .001f)) { "Invalid inline rule width" }
    }

    override val advanceWidth: Float get() = width
    override val advanceHeight: Float get() = 0f
}

/** Atomic inline opaque vector. Size is in points; the bottom edge sits on the text baseline. */
data class PdfVectorRun(
    val vector: PdfVector,
    val width: Float,
    val height: Float,
    val color: PdfColor,
) : PdfInlineVector {
    override val advanceWidth: Float get() = width
    override val advanceHeight: Float get() = height

    init {
        require(width.isFinite() && width in 0.1f..1000f && height.isFinite() && height in 0.1f..1000f) {
            "Invalid inline vector size"
        }
        require(kotlin.math.abs(width - height) < .001f) { "Stroked inline vectors require a square view box" }
    }
}

/** An inline rectangle with opaque fill, a centered outline, or both, and separate flow clearance. */
data class PdfRectangleRun @JvmOverloads constructor(
    val width: Float,
    val height: Float,
    val border: PdfBorder?,
    val clearance: PdfMargins = PdfMargins(0f, 0f, 0f, 0f),
    val fill: PdfColor? = null,
) : PdfInlineVector {
    override val advanceWidth: Float get() = width + clearance.left + clearance.right
    override val advanceHeight: Float get() = height + clearance.top + clearance.bottom

    fun copy(width: Float, height: Float, border: PdfBorder?, clearance: PdfMargins): PdfRectangleRun =
        copy(width, height, border, clearance, fill)

    init {
        require(width.isFinite() && height.isFinite() && width >= .1f && height >= .1f &&
            advanceWidth <= 1000f && advanceHeight <= 1000f) { "Invalid inline rectangle size" }
    }
}

/** An opaque fill and/or outline positioned from a table-cell paragraph without taking up flow space. */
data class PdfCellRectangle(
    val left: Float, val top: Float, val width: Float, val height: Float, val fill: PdfColor?, val border: PdfBorder?,
) {
    init {
        require(left.isFinite() && left in -14_400f..14_400f && top.isFinite() && top in 0f..14_400f &&
            width.isFinite() && width in .1f..1_000f && height.isFinite() && height in .1f..1_000f &&
            (fill != null || border != null)) { "Invalid table-cell rectangle" }
    }
}

internal fun PdfInlineVector.controlPoints(): Int = when (this) {
    is PdfVectorRun -> vector.paths.sumOf { it.points.size }
    is PdfRectangleRun -> 4
    is PdfHorizontalRuleRun -> 2
}

/** Bounded opaque polylines with round caps/joins; independent of template and provider contracts. */
class PdfVector @JvmOverloads constructor(paths: List<PdfVectorPath>, val strokeWidth: Int = 70) {
    val paths: List<PdfVectorPath> = Collections.unmodifiableList(ArrayList(paths))

    init {
        require(strokeWidth in 10..100) { "Invalid vector stroke width" }
        require(this.paths.size in 1..8 && this.paths.sumOf { it.points.size } <= 64) { "Vector geometry budget exceeded" }
        val margin = (strokeWidth + 1) / 2
        require(this.paths.all { path -> path.points.all {
            it.x in margin..1000 - margin && it.y in margin..1000 - margin
        } }) { "Vector stroke exceeds its view box" }
    }
}

data class PdfVectorPoint(val x: Int, val y: Int) {
    init {
        require(x in 0..1000 && y in 0..1000) { "Invalid vector point" }
    }
}

class PdfVectorPath @JvmOverloads constructor(points: List<PdfVectorPoint>, val closed: Boolean = false) {
    val points: List<PdfVectorPoint> = Collections.unmodifiableList(ArrayList(points))

    init {
        require(this.points.size in (if (closed) 3 else 2)..16) { "Invalid vector path length" }
        require(this.points.zipWithNext().all { (a, b) -> a != b }) { "Degenerate vector segment" }
        require(!closed || this.points.first() != this.points.last()) { "Closed paths close implicitly" }
    }
}
