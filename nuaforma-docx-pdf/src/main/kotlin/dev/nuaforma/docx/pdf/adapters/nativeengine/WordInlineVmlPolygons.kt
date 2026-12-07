package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.Diagnostic
import dev.nuaforma.contracts.DiagnosticCodes
import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.contracts.RejectionReason
import dev.nuaforma.docx.pdf.adapters.nativeengine.emf.EmfPng
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfImage
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import javax.xml.namespace.QName
import kotlin.math.ceil

/** Rasterizes bounded opaque VML polygons with the physical advance of an inline picture. */
internal class WordInlineVmlPolygons(private val context: GenerationContext) {
    companion object {
        private const val vml = "urn:schemas-microsoft-com:vml"
        private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

        fun matches(picture: XmlElement): Boolean {
            if (picture.name != QName(word, "pict")) return false
            val group = picture.elements().singleOrNull() ?: return false
            return group.name == QName(vml, "group") &&
                group.attribute("", "style")?.contains("mso-position-horizontal-relative:char") == true &&
                group.elements().isNotEmpty() && group.elements().all { it.name == QName(vml, "shape") && it.attribute("", "path") != null }
        }
    }

    private data class ViewBox(val x: Int, val y: Int, val width: Int, val height: Int)
    private data class PaintedPath(val fill: Color, val path: Path2D.Double)
    private var pixels = 0L
    private var bytes = 0L

    fun read(picture: XmlElement, inspect: Boolean, reject: (XmlElement, String) -> Nothing): PdfImage {
        val group = picture.elements().single()
        val css = style(group, reject)
        if (!matches(picture) || picture.attributes.isNotEmpty() || !blank(picture) ||
            !attributes(group, "style", "coordorigin", "coordsize") || !blank(group) ||
            css.keys != setOf("width", "height", "mso-position-horizontal-relative", "mso-position-vertical-relative") ||
            css["mso-position-horizontal-relative"] != "char" || css["mso-position-vertical-relative"] != "line" ||
            group.elements().size !in 1..8) reject(group, "Unsupported inline VML polygon group")
        val width = points(css["width"], group, reject)
        val height = points(css["height"], group, reject)
        val view = viewBox(group, reject)
        var pointCount = 0
        val paths = group.elements().map { shape ->
            paintedPath(shape, view, reject) {
                if (++pointCount > 512) reject(shape, "VML polygon point budget exceeded")
            }
        }
        val columns = if (inspect) 1 else ceil(width * 12f).toInt()
        val rows = if (inspect) 1 else ceil(height * 12f).toInt()
        pixels += columns.toLong() * rows
        resource(pixels <= minOf(4_194_304L, context.limits.maxExpandedBytes / 4))
        val image = BufferedImage(columns, rows, BufferedImage.TYPE_INT_ARGB)
        try {
            if (!inspect) {
                val graphics = image.createGraphics()
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    graphics.scale(columns.toDouble() / view.width, rows.toDouble() / view.height)
                    for (paint in paths) {
                        context.checkActive()
                        graphics.color = paint.fill
                        graphics.fill(paint.path)
                    }
                } finally {
                    graphics.dispose()
                }
            }
            val png = EmfPng.encode(image, context)
            bytes += png.size
            resource(bytes <= minOf(16_777_216L, context.limits.maxExpandedBytes))
            return PdfImage(png, width, height)
        } finally {
            image.flush()
        }
    }

    private fun paintedPath(shape: XmlElement, group: ViewBox, reject: (XmlElement, String) -> Nothing,
                            countPoint: () -> Unit): PaintedPath {
        context.checkActive()
        val css = style(shape, reject)
        val props = shape.elements()
        if (!attributes(shape, "style", "coordorigin", "coordsize", "path", "filled", "fillcolor", "stroked") || !blank(shape) ||
            shape.attribute("", "filled") !in setOf("true", "t") || shape.attribute("", "stroked") !in setOf("false", "f") ||
            css.keys != setOf("position", "left", "top", "width", "height") || css["position"] != "absolute" ||
            props.map { it.name } != listOf(QName(vml, "path"), QName(vml, "fill")) || props.any { !blank(it) || it.elements().isNotEmpty() } ||
            !attributes(props[0], "arrowok") || props[0].attribute("", "arrowok") != "t" ||
            !attributes(props[1], "type") || props[1].attribute("", "type") != "solid") {
            reject(shape, "Unsupported inline VML polygon paint or placement")
        }
        val fill = shape.attribute("", "fillcolor")?.takeIf { it.matches(Regex("#[0-9A-Fa-f]{6}")) }
            ?: reject(shape, "Unsupported VML polygon fill color")
        val view = viewBox(shape, reject)
        val left = coordinate(css["left"], shape, reject) - group.x
        val top = coordinate(css["top"], shape, reject) - group.y
        val width = coordinate(css["width"], shape, reject)
        val height = coordinate(css["height"], shape, reject)
        if (minOf(left, top) < 0 || minOf(width, height) == 0 || left + width > group.width || top + height > group.height)
            reject(shape, "VML polygon leaves its inline group")
        val rawPath = shape.attribute("", "path")?.takeIf { it.length in 1..4096 && it.startsWith("m") && it.endsWith("xe") }
            ?: reject(shape, "Invalid VML polygon path")
        val segments = rawPath.dropLast(2).split("xm")
        if (segments.size !in 1..8) reject(shape, "VML polygon contour budget exceeded")
        val result = Path2D.Double(Path2D.WIND_NON_ZERO)
        for ((index, segment) in segments.withIndex()) {
            val commands = segment.removePrefix(if (index == 0) "m" else "").split('l', limit = 3)
            if (commands.size != 2 || commands[0].count { it == ',' } != 1) reject(shape, "Invalid VML polygon commands")
            val coordinates = (commands[0] + "," + commands[1]).split(',')
            if (coordinates.size !in 6..512 || coordinates.size % 2 != 0) reject(shape, "Invalid VML polygon coordinates")
            for (i in coordinates.indices step 2) {
                context.checkActive()
                val x = coordinate(coordinates[i], shape, reject) - view.x
                val y = coordinate(coordinates[i + 1], shape, reject) - view.y
                if (x !in 0..view.width || y !in 0..view.height) reject(shape, "VML polygon leaves its shape bounds")
                countPoint()
                val dx = left + x.toDouble() * width / view.width
                val dy = top + y.toDouble() * height / view.height
                if (i == 0) result.moveTo(dx, dy) else result.lineTo(dx, dy)
            }
            result.closePath()
        }
        return PaintedPath(Color(fill.drop(1).toInt(16)), result)
    }

    private fun viewBox(node: XmlElement, reject: (XmlElement, String) -> Nothing): ViewBox {
        fun pair(name: String): List<Int> {
            val parts = node.attribute("", name)?.split(',', limit = 3)
            if (parts?.size != 2) reject(node, "Invalid VML polygon coordinate view box")
            return parts.map { coordinate(it, node, reject) }
        }
        val (x, y) = pair("coordorigin")
        val (width, height) = pair("coordsize")
        if (minOf(width, height) == 0) reject(node, "Invalid VML polygon coordinate view box")
        return ViewBox(x, y, width, height)
    }

    private fun style(node: XmlElement, reject: (XmlElement, String) -> Nothing): Map<String, String> {
        val value = node.attribute("", "style")?.takeIf { it.length <= 384 } ?: reject(node, "Invalid VML polygon style")
        val pairs = value.split(';').filter { it.isNotBlank() }.map {
            val pair = it.split(':', limit = 2)
            if (pair.size != 2) reject(node, "Invalid VML polygon style")
            pair[0].trim() to pair[1].trim()
        }
        return pairs.toMap().also { if (it.size != pairs.size) reject(node, "Duplicate VML polygon style") }
    }

    private fun points(value: String?, node: XmlElement, reject: (XmlElement, String) -> Nothing): Float =
        value?.takeIf { it.endsWith("pt") }?.dropLast(2)?.toFloatOrNull()?.takeIf { it in .1f..144f }
            ?: reject(node, "Unsupported inline VML polygon dimensions")

    private fun coordinate(value: String?, node: XmlElement, reject: (XmlElement, String) -> Nothing): Int =
        value?.toIntOrNull()?.takeIf { it in 0..21_600 } ?: reject(node, "Invalid VML polygon coordinate")

    private fun blank(node: XmlElement): Boolean = node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }

    private fun attributes(node: XmlElement, vararg names: String): Boolean =
        node.attributes.size == names.size && names.all { node.attribute("", it) != null }

    private fun resource(allowed: Boolean) {
        if (!allowed) throw GenerationException(listOf(Diagnostic(DiagnosticCodes.RESOURCE_LIMIT_EXCEEDED,
            RejectionReason.PDF_CONVERSION_BYTE_BUDGET_WAS_EXCEEDED)))
    }
}
