package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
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

    private fun rectangleBounds(wrap: XmlElement, vertices: List<Pair<Int, Int>>, reject: (XmlElement, String) -> Nothing): Bounds {
        val left = vertices.minOf { it.first }
        val right = vertices.maxOf { it.first }
        val top = vertices.minOf { it.second }
        val bottom = vertices.maxOf { it.second }
        val spans = vertices.zipWithNext()
        val onPerimeter = spans.all { (a, b) ->
            (a.first == b.first && a.first in setOf(left, right)) ||
                (a.second == b.second && a.second in setOf(top, bottom))
        }
        val twiceArea = spans.sumOf { (a, b) -> a.first.toLong() * b.second - a.second.toLong() * b.first }
        if (!onPerimeter || kotlin.math.abs(twiceArea) != 2L * (right - left) * (bottom - top) || left == right || top == bottom)
            reject(wrap, "Body image contour wrapping requires a rectangular outline")
        return Bounds(left, top, right, bottom)
    }

    private fun vertices(wrap: XmlElement, reject: (XmlElement, String) -> Nothing, limit: Int = scale): List<Pair<Int, Int>> {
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
            fun coordinate(axis: String): Int =
                node.attribute("", axis)?.toIntOrNull()?.takeIf { it in 0..limit }
                    ?: reject(node, "Image wrapping contour vertex exceeds the image extent")
            coordinate("x") to coordinate("y")
        }
        if (vertices.first() != vertices.last() || vertices.distinct().size < 3)
            reject(contour, "Image wrapping contour must be a closed polygon")
        return vertices
    }

    private fun hasText(node: XmlElement): Boolean = node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }
}
