package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfImageWrapContour
import dev.nuaforma.pdf.PdfImageWrapPoint
import dev.nuaforma.pdf.PdfMargins
import dev.nuaforma.pdf.PdfRectangularWrapInsets

/** Validate the stored polygon and project it onto the supported rectangular exclusions. */
internal object WordImageWrapContour {
    private const val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"

    private const val scale = 21_600

    data class FrameContour(val insets: PdfRectangularWrapInsets, val extraRight: Float, val extraBottom: Float) {
        val extendsBeyondFrame: Boolean get() = extraRight > 0f || extraBottom > 0f
    }

    private data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

    fun bottom(wrap: XmlElement, reject: (XmlElement, String) -> Nothing): Float =
        vertices(wrap, reject).maxOf { it.second } / scale.toFloat()

    fun rectangle(wrap: XmlElement, width: Float, height: Float, reject: (XmlElement, String) -> Nothing): PdfMargins {
        val (left, top, right, bottom) = rectangleBounds(wrap, vertices(wrap, reject), reject)
        return PdfMargins(height * top / scale, width * (scale - right) / scale,
            height * (scale - bottom) / scale, width * left / scale)
    }

    data class ThroughRectangle(val insets: PdfMargins, val extraLeft: Float, val extraTop: Float,
        val savedExtraRight: Float, val savedExtraBottom: Float)

    fun throughRectangle(wrap: XmlElement, width: Float, height: Float, reject: (XmlElement, String) -> Nothing): ThroughRectangle {
        val saved = wrap.elements().singleOrNull()?.attribute("", "edited") in setOf(null, "0", "false")
        val tolerance = if (saved) scale / 100 else 0
        val points = vertices(wrap, reject, limit = scale + tolerance, leftLimit = -tolerance, topLimit = -tolerance)
        val (left, top, right, bottom) = rectangleBounds(wrap, points, reject)
        if (right <= 0 || bottom <= 0 || left >= scale || top >= scale)
            reject(wrap, "A saved through contour must overlap the picture")
        // Word clips the saved right and bottom wrap edges to the picture's extent.
        return ThroughRectangle(
            PdfMargins(height * top.coerceAtLeast(0) / scale, width * (scale - right).coerceAtLeast(0) / scale,
                height * (scale - bottom).coerceAtLeast(0) / scale, width * left.coerceAtLeast(0) / scale),
            width * (-left).coerceAtLeast(0) / scale,
            height * (-top).coerceAtLeast(0) / scale,
            width * (right - scale).coerceAtLeast(0) / scale,
            height * (bottom - scale).coerceAtLeast(0) / scale,
        )
    }

    data class PictureEnvelope(val insets: PdfMargins, val rectangular: Boolean)

    fun firstPictureEnvelope(wrap: XmlElement, width: Float, height: Float, reject: (XmlElement, String) -> Nothing): PictureEnvelope {
        val points = vertices(wrap, reject)
        val bounds = bounds(points)
        if (bounds.left == bounds.right || bounds.top == bounds.bottom)
            reject(wrap, "A floating picture contour must enclose an area")
        val rectangle = isRectangle(points, bounds)
        if (!rectangle && wrap.elements().single().attribute("", "edited") !in setOf(null, "0", "false"))
            reject(wrap, "An edited picture contour requires a rectangular body exclusion")
        return PictureEnvelope(PdfMargins(height * bounds.top / scale, width * (scale - bounds.right) / scale,
            height * (scale - bounds.bottom) / scale, width * bounds.left / scale), rectangle)
    }

    fun convexBodyPicture(wrap: XmlElement, reject: (XmlElement, String) -> Nothing): PdfImageWrapContour? {
        val saved = wrap.elements().singleOrNull()?.attribute("", "edited") in setOf(null, "0", "false")
        val points = vertices(wrap, reject, leftLimit = if (saved) -scale / 100 else 0)
        if (isRectangle(points, bounds(points))) return null
        if (!saved) reject(wrap, "Edited nonrectangular picture contours are outside this profile")
        return try {
            PdfImageWrapContour(points.map { (x, y) -> PdfImageWrapPoint(x / scale.toFloat(), y / scale.toFloat()) })
        } catch (_: IllegalArgumentException) {
            reject(wrap, "Body picture wrapping requires a convex outline")
        }
    }

    fun frameRectangle(wrap: XmlElement, reject: (XmlElement, String) -> Nothing): FrameContour {
        val saved = wrap.elements().singleOrNull()?.attribute("", "edited") in setOf(null, "0", "false")
        val vertices = vertices(wrap, reject, if (saved) scale + scale / 100 else scale)
        val (left, top, right, bottom) = rectangleBounds(wrap, vertices, reject)
        val extraRight = (right - scale).coerceAtLeast(0) / scale.toFloat()
        val extraBottom = (bottom - scale).coerceAtLeast(0) / scale.toFloat()
        if ((extraRight > 0f || extraBottom > 0f) && (left != 0 || top != 0))
            reject(wrap, "A saved contour extending beyond its frame must start at its top-left corner")
        val insets = PdfRectangularWrapInsets(top / scale.toFloat(), (scale - right).coerceAtLeast(0) / scale.toFloat(),
            (scale - bottom).coerceAtLeast(0) / scale.toFloat(), left / scale.toFloat())
        return FrameContour(insets, extraRight, extraBottom)
    }

    private fun bounds(points: List<Pair<Int, Int>>) =
        Bounds(points.minOf { it.first }, points.minOf { it.second }, points.maxOf { it.first }, points.maxOf { it.second })

    private fun isRectangle(vertices: List<Pair<Int, Int>>, bounds: Bounds): Boolean {
        val (left, top, right, bottom) = bounds
        val spans = vertices.zipWithNext()
        val onPerimeter = spans.all { (a, b) ->
            (a.first == b.first && a.first in setOf(left, right)) ||
                (a.second == b.second && a.second in setOf(top, bottom))
        }
        val twiceArea = spans.sumOf { (a, b) -> a.first.toLong() * b.second - a.second.toLong() * b.first }
        return onPerimeter && kotlin.math.abs(twiceArea) == 2L * (right - left) * (bottom - top) && left != right && top != bottom
    }

    private fun rectangleBounds(wrap: XmlElement, vertices: List<Pair<Int, Int>>, reject: (XmlElement, String) -> Nothing): Bounds {
        val bounds = bounds(vertices)
        if (!isRectangle(vertices, bounds))
            reject(wrap, "Body image contour wrapping requires a rectangular outline")
        return bounds
    }

    private fun vertices(wrap: XmlElement, reject: (XmlElement, String) -> Nothing, limit: Int = scale,
        leftLimit: Int = 0, topLimit: Int = 0): List<Pair<Int, Int>> {
        if (wrap.attributes.size != 1 || wrap.attribute("", "wrapText") != "bothSides" || hasText(wrap))
            reject(wrap, "Unsupported image contour wrapping properties")
        val contour = wrap.elements().singleOrNull()
        if (contour == null || contour.name.namespaceURI != wp || contour.name.localPart != "wrapPolygon" ||
            contour.attributes.keys.any { it.namespaceURI.isNotEmpty() || it.localPart != "edited" } ||
            contour.attribute("", "edited") !in setOf(null, "0", "false", "1", "true") || hasText(contour))
            reject(contour ?: wrap, "Invalid image wrapping contour")
        val points = contour.elements()
        if (points.size !in 4..128) reject(contour, "Invalid image wrapping contour point count")
        val vertices = points.mapIndexed { index, node ->
            if (node.name.namespaceURI != wp || node.name.localPart != (if (index == 0) "start" else "lineTo") ||
                node.attributes.size != 2 || node.elements().isNotEmpty() || hasText(node))
                reject(node, "Invalid image wrapping contour vertex")
            fun coordinate(axis: String, minimum: Int): Int =
                node.attribute("", axis)?.toIntOrNull()?.takeIf { it in minimum..limit }
                    ?: reject(node, "Image wrapping contour vertex exceeds the image extent")
            coordinate("x", leftLimit) to coordinate("y", topLimit)
        }
        if (vertices.first() != vertices.last() || vertices.distinct().size < 3)
            reject(contour, "Image wrapping contour must be a closed polygon")
        return vertices
    }

    private fun hasText(node: XmlElement): Boolean = node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }
}
