package dev.nuaforma.pdf

/** Text exclusion around an anchored image. */
enum class PdfImageWrap { NONE, TOP_BOTTOM, LEFT, RIGHT, LARGEST, BOTH }

/** Coordinates are fractions of the painted picture's width and height. */
data class PdfImageWrapPoint(val x: Float, val y: Float) {
    init { require(x in -.01f..1f && y in 0f..1f) { "Image wrap point exceeds the qualified extent" } }
}

/** A closed convex outline, in image-relative coordinates, for a body picture. */
class PdfImageWrapContour(points: List<PdfImageWrapPoint>) {
    val points: List<PdfImageWrapPoint> = java.util.Collections.unmodifiableList(ArrayList(points))

    init {
        require(this.points.size in 4..128 && this.points.first() == this.points.last()) { "Invalid image wrap contour" }
        val vertices = this.points.dropLast(1)
        require(vertices.distinct().size == vertices.size) { "Repeated image wrap vertex" }
        val edges = this.points.zipWithNext()
        val area = edges.sumOf { (a, b) -> a.x.toDouble() * b.y - a.y.toDouble() * b.x }
        require(kotlin.math.abs(area) > 1e-8 && edges.all { (a, b) ->
            vertices.all { p ->
                val cross = (b.x - a.x).toDouble() * (p.y - a.y) - (b.y - a.y).toDouble() * (p.x - a.x)
                if (area > 0) cross >= -1e-7 else cross <= 1e-7
            }
        }) { "Image wrapping requires a convex contour" }
    }

    override fun equals(other: Any?) = other is PdfImageWrapContour && points == other.points
    override fun hashCode() = points.hashCode()
}

/** Positioned picture. A cell-relative picture uses the top left of the cell content. */
class PdfAnchoredImage private constructor(
    val image: PdfImage, val left: Float, val top: Float,
    val anchor: PdfBoxAnchor, val wrap: PdfImageWrap, val distances: PdfMargins,
    val drawingOrder: PdfDrawingOrder?,
    val link: PdfLink.External?,
    val cellRelative: Boolean,
    val wrapInsets: PdfMargins?,
    val anchorBeforeParagraphSpacing: Boolean,
    val wrapLimitedToEmptyHost: Boolean,
    /** Measure the vertical offset from the top of the aligned cell content. */
    val anchorAtCellContentTop: Boolean = false,
    val wrapContour: PdfImageWrapContour? = null,
    val outline: PdfBorder? = null,
) {

    @JvmOverloads constructor(image: PdfImage, left: Float, top: Float,
        anchor: PdfBoxAnchor = PdfBoxAnchor.PARAGRAPH, wrap: PdfImageWrap = PdfImageWrap.TOP_BOTTOM,
        distances: PdfMargins = PdfMargins(0f, 0f, 0f, 0f),
    ) : this(image, left, top, anchor, wrap, distances, null, null, false, null, false, false)

    fun withDrawingOrder(order: PdfDrawingOrder?): PdfAnchoredImage =
        PdfAnchoredImage(image, left, top, anchor, wrap, distances, order, link, cellRelative, wrapInsets,
            anchorBeforeParagraphSpacing, wrapLimitedToEmptyHost, anchorAtCellContentTop, wrapContour, outline)

    /** Inset from the painted image rectangle to its rectangular text exclusion, in points. */
    fun withWrapInsets(insets: PdfMargins?): PdfAnchoredImage =
        if (insets == wrapInsets) this else PdfAnchoredImage(image, left, top, anchor, wrap, distances, drawingOrder, link,
            cellRelative, insets, anchorBeforeParagraphSpacing, wrapLimitedToEmptyHost, anchorAtCellContentTop, wrapContour, outline)

    /** A conservative contour can participate in wrapping only within its empty owning paragraph. */
    fun withWrapLimitedToEmptyHost(enabled: Boolean): PdfAnchoredImage =
        if (enabled == wrapLimitedToEmptyHost) this else PdfAnchoredImage(image, left, top, anchor, wrap, distances,
            drawingOrder, link, cellRelative, wrapInsets, anchorBeforeParagraphSpacing, enabled, anchorAtCellContentTop, wrapContour, outline)

    /** Wrap against the supplied outline instead of a rectangle. */
    fun withWrapContour(contour: PdfImageWrapContour?): PdfAnchoredImage =
        if (contour == wrapContour) this else PdfAnchoredImage(image, left, top, anchor, wrap, distances, drawingOrder, link,
            cellRelative, wrapInsets, anchorBeforeParagraphSpacing, wrapLimitedToEmptyHost, anchorAtCellContentTop, contour, outline)

    /** Paint a stroke around the outside of a paragraph picture without resizing its raster. */
    fun withOutline(border: PdfBorder?): PdfAnchoredImage =
        if (border == outline) this else PdfAnchoredImage(image, left, top, anchor, wrap, distances, drawingOrder, link,
            cellRelative, wrapInsets, anchorBeforeParagraphSpacing, wrapLimitedToEmptyHost, anchorAtCellContentTop, wrapContour, border)

    /** An inert hyperlink covering a fixed unwrapped picture on the page. */
    fun withLink(link: PdfLink.External?): PdfAnchoredImage =
        PdfAnchoredImage(image, left, top, anchor, wrap, distances, drawingOrder, link, cellRelative, wrapInsets,
            anchorBeforeParagraphSpacing, wrapLimitedToEmptyHost, anchorAtCellContentTop, wrapContour, outline)

    /** Measure a top-and-bottom body picture's offset before its paragraph's leading space. */
    fun withAnchorBeforeParagraphSpacing(enabled: Boolean): PdfAnchoredImage =
        if (enabled == anchorBeforeParagraphSpacing) this else PdfAnchoredImage(image, left, top, anchor, wrap, distances,
            drawingOrder, link, cellRelative, wrapInsets, enabled, wrapLimitedToEmptyHost, anchorAtCellContentTop, wrapContour, outline)

    fun withAnchorAtCellContentTop(enabled: Boolean): PdfAnchoredImage =
        if (enabled == anchorAtCellContentTop) this else PdfAnchoredImage(image, left, top, anchor, wrap, distances,
            drawingOrder, link, cellRelative, wrapInsets, anchorBeforeParagraphSpacing, wrapLimitedToEmptyHost, enabled, wrapContour, outline)

    fun copy(image: PdfImage = this.image, left: Float = this.left, top: Float = this.top,
        anchor: PdfBoxAnchor = this.anchor, wrap: PdfImageWrap = this.wrap, distances: PdfMargins = this.distances,
    ): PdfAnchoredImage = PdfAnchoredImage(image, left, top, anchor, wrap, distances, drawingOrder, link, cellRelative, wrapInsets,
        anchorBeforeParagraphSpacing, wrapLimitedToEmptyHost, anchorAtCellContentTop, wrapContour, outline)

    operator fun component1(): PdfImage = image

    operator fun component2(): Float = left

    operator fun component3(): Float = top

    operator fun component4(): PdfBoxAnchor = anchor

    operator fun component5(): PdfImageWrap = wrap

    operator fun component6(): PdfMargins = distances

    override fun equals(other: Any?): Boolean = other is PdfAnchoredImage && image == other.image && left.toBits() == other.left.toBits() &&
        top.toBits() == other.top.toBits() && anchor == other.anchor && wrap == other.wrap && distances == other.distances && drawingOrder == other.drawingOrder && link == other.link && cellRelative == other.cellRelative && wrapInsets == other.wrapInsets &&
        anchorBeforeParagraphSpacing == other.anchorBeforeParagraphSpacing && wrapLimitedToEmptyHost == other.wrapLimitedToEmptyHost &&
        anchorAtCellContentTop == other.anchorAtCellContentTop && wrapContour == other.wrapContour && outline == other.outline

    override fun hashCode(): Int {
        var value = image.hashCode()
        for (part in listOf(left.hashCode(), top.hashCode(), anchor.hashCode(), wrap.hashCode(), distances.hashCode())) value = 31 * value + part
        drawingOrder?.let { value = 31 * value + it.hashCode() }
        link?.let { value = 31 * value + it.hashCode() }
        wrapInsets?.let { value = 31 * value + it.hashCode() }
        wrapContour?.let { value = 31 * value + it.hashCode() }
        outline?.let { value = 31 * value + it.hashCode() }
        if (anchorBeforeParagraphSpacing) value = 31 * value + 1
        if (wrapLimitedToEmptyHost) value = 31 * value + 1
        if (anchorAtCellContentTop) value = 31 * value + 1
        return if (cellRelative) 31 * value + 1 else value
    }

    override fun toString(): String = "PdfAnchoredImage(image=$image, left=$left, top=$top, anchor=$anchor, wrap=$wrap, distances=$distances" +
        (drawingOrder?.let { ", drawingOrder=$it" } ?: "") + (if (link == null) "" else ", linked=true") +
        (if (cellRelative) ", cellRelative=true" else "") +
        (if (anchorBeforeParagraphSpacing) ", anchorBeforeParagraphSpacing=true" else "") +
        (if (wrapLimitedToEmptyHost) ", wrapLimitedToEmptyHost=true" else "") +
        (if (anchorAtCellContentTop) ", anchorAtCellContentTop=true" else "") + ")"

    companion object {
        /** Unwrapped picture anchored at an offset from a page-band cell's content. */
        @JvmStatic
        fun inTableCell(image: PdfImage, left: Float, top: Float, drawingOrder: PdfDrawingOrder? = null): PdfAnchoredImage =
            PdfAnchoredImage(image, left, top, PdfBoxAnchor.PARAGRAPH, PdfImageWrap.NONE,
                PdfMargins(0f, 0f, 0f, 0f), drawingOrder, null, true, null, false, false)
    }

    init {
        require(outline == null || !cellRelative && anchor == PdfBoxAnchor.PARAGRAPH && link == null) {
            "An outline requires a paragraph picture outside a table"
        }
        require(!anchorAtCellContentTop || cellRelative && top >= 0f) { "A cell-content origin requires a nonnegative cell picture offset" }
        require(!anchorBeforeParagraphSpacing || anchor == PdfBoxAnchor.PARAGRAPH &&
            (!cellRelative && wrap == PdfImageWrap.TOP_BOTTOM || cellRelative && wrap == PdfImageWrap.BOTH && !anchorAtCellContentTop)) {
            "Measuring from before paragraph spacing requires a top-and-bottom body picture or a square-wrapped cell picture"
        }
        require(wrapInsets == null || wrap != PdfImageWrap.NONE && wrapInsets.left + wrapInsets.right < image.width &&
            wrapInsets.top + wrapInsets.bottom < image.height) { "Image wrapping insets leave no exclusion area" }
        require(wrapContour == null || !cellRelative && anchor == PdfBoxAnchor.PARAGRAPH &&
            wrap in setOf(PdfImageWrap.BOTH, PdfImageWrap.RIGHT) && wrapInsets == null) { "Polygon wrapping requires a paragraph-relative body picture" }
        require(!wrapLimitedToEmptyHost || !cellRelative && anchor == PdfBoxAnchor.PAGE && wrap == PdfImageWrap.BOTH &&
            wrapInsets != null) { "Limited contour wrapping requires a fixed body picture with side wrapping" }
        require(!cellRelative || anchor == PdfBoxAnchor.PARAGRAPH && wrap in setOf(PdfImageWrap.NONE, PdfImageWrap.BOTH)) {
            "Invalid cell-relative picture"
        }
        require(link == null || anchor == PdfBoxAnchor.PAGE && wrap == PdfImageWrap.NONE) { "Picture links require fixed unwrapped placement" }
        require(left.isFinite() && top.isFinite() && left in (if (cellRelative) -14_400f else 0f)..14_400f && top in -14_400f..14_400f) { "Invalid anchored image position" }
        require(listOf(distances.top, distances.right, distances.bottom, distances.left).all { it <= 14_400f }) { "Invalid image wrapping distance" }
    }
}

/** Positive fractions trim the source. Bounded negative fractions expose a margin inside the image rectangle. */
data class PdfImageCrop @JvmOverloads constructor(val top: Float = 0f, val right: Float = 0f, val bottom: Float = 0f, val left: Float = 0f) {
    init {
        require(listOf(top, right, bottom, left).all { it.isFinite() && it in -.25f..<1f } &&
            maxOf(0f, top) + maxOf(0f, bottom) < 1f && maxOf(0f, left) + maxOf(0f, right) < 1f) {
            "Invalid image crop"
        }
    }
}
