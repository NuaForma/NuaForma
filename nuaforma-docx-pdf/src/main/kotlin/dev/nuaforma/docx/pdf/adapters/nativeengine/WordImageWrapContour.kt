package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfMargins

/** Validate the stored polygon and project it onto the supported rectangular exclusions. */
internal object WordImageWrapContour {
    private const val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"

    private const val scale = 21_600

    fun bottom(wrap: XmlElement, reject: (XmlElement, String) -> Nothing): Float =
        vertices(wrap, reject).maxOf { it.second } / scale.toFloat()

    fun rectangle(wrap: XmlElement, width: Float, height: Float, reject: (XmlElement, String) -> Nothing): PdfMargins {
        val vertices = vertices(wrap, reject)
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
        return PdfMargins(height * top / scale, width * (scale - right) / scale,
            height * (scale - bottom) / scale, width * left / scale)
    }

    private fun vertices(wrap: XmlElement, reject: (XmlElement, String) -> Nothing): List<Pair<Int, Int>> {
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
                node.attribute("", axis)?.toIntOrNull()?.takeIf { it in 0..scale }
                    ?: reject(node, "Image wrapping contour vertex exceeds the image extent")
            coordinate("x") to coordinate("y")
        }
        if (vertices.first() != vertices.last() || vertices.distinct().size < 3)
            reject(contour, "Image wrapping contour must be a closed polygon")
        return vertices
    }

    private fun hasText(node: XmlElement): Boolean = node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }
}
