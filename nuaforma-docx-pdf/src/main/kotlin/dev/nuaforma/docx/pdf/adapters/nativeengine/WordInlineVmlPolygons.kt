package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.Diagnostic
import dev.nuaforma.contracts.DiagnosticCodes
import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.contracts.RejectionReason
import dev.nuaforma.docx.DocxImages
import dev.nuaforma.docx.pdf.adapters.nativeengine.emf.EmfPng
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfImage
import dev.nuaforma.pdf.PdfAnchoredImage
import dev.nuaforma.pdf.PdfBoxAnchor
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfDrawingLayer
import dev.nuaforma.pdf.PdfDrawingOrder
import dev.nuaforma.pdf.PdfImageWrap
import dev.nuaforma.pdf.PdfLineDrawing
import dev.nuaforma.pdf.PdfLineStroke
import dev.nuaforma.pdf.PdfPage
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import javax.xml.namespace.QName
import kotlin.math.ceil

/** Rasterizes bounded opaque VML polygons with the physical advance of an inline picture. */
internal class WordInlineVmlPolygons(private val context: GenerationContext) {
    companion object {
        private const val vml = "urn:schemas-microsoft-com:vml"
        private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        private const val word10 = "urn:schemas-microsoft-com:office:word"
        private const val office = "urn:schemas-microsoft-com:office:office"
        private const val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

        fun matches(picture: XmlElement): Boolean {
            if (picture.name != QName(word, "pict")) return false
            val group = picture.elements().singleOrNull() ?: return false
            return group.name == QName(vml, "group") &&
                group.attribute("", "style")?.contains("mso-position-horizontal-relative:char") == true &&
                group.elements().isNotEmpty() && group.elements().all { it.name == QName(vml, "shape") && it.attribute("", "path") != null }
        }

        fun matchesHeader(picture: XmlElement): Boolean =
            picture.name == QName(word, "pict") && picture.elements().singleOrNull()?.let { group ->
                group.name == QName(vml, "group") &&
                    group.elements().dropWhile { it.name == QName(vml, "line") }.firstOrNull()?.name == QName(vml, "rect") &&
                    group.attribute("", "style")?.contains("mso-position-vertical-relative:page") == true
            } == true

        fun headerOrder(zIndex: Int, child: Int = 0): PdfDrawingOrder =
            PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, (zIndex + 134_217_728L) * 16 + child)
    }

    private data class ViewBox(val x: Int, val y: Int, val width: Int, val height: Int)
    private data class PaintedPath(val fill: Color, val path: Path2D.Double)
    data class HeaderArt(val images: List<PdfAnchoredImage>, val edge: PdfLineDrawing?)

    private val savedHeaders = mutableMapOf<Pair<XmlElement, Boolean>, HeaderArt>()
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
        return rasterize(view, width, height, density = 12f, paths, inspect)
    }

    fun readHeader(picture: XmlElement, page: PdfPage, inspect: Boolean, png: (String) -> ByteArray?,
                   reject: (XmlElement, String) -> Nothing): HeaderArt {
        val group = picture.elements().single()
        val css = style(group, reject)
        if (!matchesHeader(picture) || picture.attributes.isNotEmpty() || !blank(picture) ||
            !attributes(group, "style", "coordorigin", "coordsize") || !blank(group) ||
            css.keys != setOf("position", "margin-left", "margin-top", "width", "height", "z-index",
                "mso-position-horizontal-relative", "mso-position-vertical-relative") || css["position"] != "absolute" ||
            css["margin-left"] !in setOf("0pt", ".0pt") || css["margin-top"] != "0pt" ||
            listOf("horizontal", "vertical").any { css["mso-position-$it-relative"] != "page" }) {
            reject(group, "Unsupported page-relative VML header group")
        }
        fun size(name: String): Float =
            css[name]?.takeIf { it.endsWith("pt") }?.dropLast(2)?.toFloatOrNull()?.takeIf { it.isFinite() && it >= 1f }
                ?: reject(group, "Physical VML header group dimensions required")

        val width = size("width")
        val height = size("height")
        if (width !in (page.width - .25f)..(page.width + .001f) || width > 900f || height > minOf(120f, page.margins.top))
            reject(group, "VML header artwork must fit the top page margin")
        val savedKey = picture to inspect
        savedHeaders[savedKey]?.let { return it }
        val zIndex = css["z-index"]?.toIntOrNull()?.takeIf { it in -134_217_728 until 0 }
            ?: reject(group, "Invalid background stacking order")
        val view = viewBox(group, reject)
        val children = group.elements()
        val wrap = children.last()
        if (children.size !in 3..10 || wrap.name != QName(word10, "wrap") ||
            wrap.attributes != mapOf(QName("type") to "none") || wrap.elements().isNotEmpty() || !blank(wrap)) {
            reject(group, "VML header group requires unwrapped artwork")
        }
        val line = children.first().takeIf { it.name == QName(vml, "line") }
        val background = children[if (line == null) 0 else 1]
        val fill = background.elements().singleOrNull()
        if (background.name != QName(vml, "rect") ||
            !attributes(background, "style", "filled", "fillcolor", "stroked") || !blank(background) ||
            background.attribute("", "filled") !in setOf("true", "t") ||
            background.attribute("", "stroked") !in setOf("false", "f") ||
            fill?.name != QName(vml, "fill") || fill.attributes != mapOf(QName("type") to "solid") ||
            fill.elements().isNotEmpty() || !blank(fill)) {
            reject(background, "VML header group requires a solid background rectangle")
        }
        val rectangle = placement(background, view, reject)
        if (rectangle.x != 0 || rectangle.y != 0 || rectangle.height != view.height ||
            (view.width - rectangle.width) * width / view.width > .301f)
            reject(background, "VML header background does not cover its group")
        val edge = line?.let { readHeaderEdge(it, background, view, width, height, reject) }
        val canvas = Path2D.Double().apply {
            moveTo(0.0, 0.0)
            lineTo(rectangle.width.toDouble(), 0.0)
            lineTo(rectangle.width.toDouble(), rectangle.height.toDouble())
            lineTo(0.0, rectangle.height.toDouble())
            closePath()
        }
        val paths = mutableListOf(PaintedPath(color(background, reject), canvas))
        val imageFrames = mutableListOf<ViewBox>()
        val decorations = mutableListOf<PdfAnchoredImage>()
        var pointCount = 0
        val artwork = children.drop(if (line == null) 1 else 2).dropLast(1)
        if (artwork.count { it.attribute("", "path") != null } !in 1..3)
            reject(group, "VML header polygon required")
        for (image in artwork) {
            val frame = placement(image, view, reject)
            if (image.name == QName(vml, "shape") && image.attribute("", "path") != null) {
                if (imageFrames.any { it.intersects(frame) }) reject(image, "VML header polygon overlaps an earlier picture")
                paths += paintedPath(image, view, reject, implicitClose = true) {
                    if (++pointCount > 512) reject(image, "VML polygon point budget exceeded")
                }
                continue
            }
            val data = image.elements().singleOrNull()
            val id = data?.attribute(rel, "id")
            val title = data?.attribute(office, "title")
            if (image.name != QName(vml, "shape") || !attributes(image, "style", "type", "stroked") || !blank(image) ||
                image.attribute("", "type") != "#_x0000_t75" || image.attribute("", "stroked") !in setOf("false", "f") ||
                data?.name != QName(vml, "imagedata") || id == null || data.elements().isNotEmpty() || !blank(data) ||
                data.attributes.keys.any { it !in setOf(QName(rel, "id"), QName(office, "title")) } ||
                title?.let { it.length > 256 || it.any(Char::isISOControl) } == true) {
                reject(image, "Unsupported VML header picture")
            }
            val source = png(id)?.takeIf(::boundedPng) ?: reject(data, "Missing or oversized internal VML header PNG")
            val pixels = DocxImages.normalize(source, context)
            bytes += pixels.size
            resource(bytes <= minOf(16_777_216L, context.limits.maxExpandedBytes))
            imageFrames += frame
            decorations += PdfAnchoredImage(PdfImage(pixels, frame.width * width / view.width, frame.height * height / view.height),
                frame.x * width / view.width, frame.y * height / view.height, PdfBoxAnchor.PAGE, PdfImageWrap.NONE)
                .withDrawingOrder(headerOrder(zIndex, imageFrames.size))
        }
        val backdrop = rasterize(view, width, height, density = 6f, paths, inspect)
        val images = listOf(PdfAnchoredImage(backdrop, 0f, 0f, PdfBoxAnchor.PAGE, PdfImageWrap.NONE)
            .withDrawingOrder(headerOrder(zIndex))) + decorations
        val art = HeaderArt(images, edge)
        savedHeaders[savedKey] = art
        return art
    }

    private fun ViewBox.intersects(other: ViewBox): Boolean =
        x < other.x + other.width && x + width > other.x && y < other.y + other.height && y + height > other.y

    private fun readHeaderEdge(line: XmlElement, background: XmlElement, view: ViewBox, width: Float, height: Float,
        reject: (XmlElement, String) -> Nothing): PdfLineDrawing {
        val stroke = line.elements().singleOrNull()
        val right = view.x + view.width
        val bottom = view.y + view.height
        if (!attributes(line, "style", "from", "to", "stroked", "strokeweight", "strokecolor") ||
            style(line, reject) != mapOf("position" to "absolute") || !blank(line) ||
            line.attribute("", "from") != "$right,${view.y}" ||
            line.attribute("", "to") !in setOf("$right,$bottom", "$right,${bottom - 1}") ||
            line.attribute("", "stroked") !in setOf("true", "t") ||
            line.attribute("", "strokeweight") !in setOf(".000001pt", "0.000001pt") ||
            line.attribute("", "strokecolor") != background.attribute("", "fillcolor") ||
            stroke?.name != QName(vml, "stroke") || stroke.attributes != mapOf(QName("dashstyle") to "solid") ||
            stroke.elements().isNotEmpty() || !blank(stroke)) {
            reject(line, "Unsupported VML header group edge")
        }
        val color = color(background, reject)
        val end = if (line.attribute("", "to") == "$right,$bottom") height else height * (view.height - 1) / view.height
        // Word's PDF export paints this saved near-zero weight with a 0.14 point stroke.
        return PdfLineDrawing(width, 0f, width, end, PdfLineStroke(.14f, PdfColor(color.red, color.green, color.blue)),
            pageX = true, pageY = true, behindText = false)
    }

    private fun rasterize(view: ViewBox, width: Float, height: Float, density: Float,
                          paths: List<PaintedPath>, inspect: Boolean): PdfImage {
        val columns = if (inspect) 1 else ceil(width * density).toInt()
        val rows = if (inspect) 1 else ceil(height * density).toInt()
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
                            implicitClose: Boolean = false,
                            countPoint: () -> Unit): PaintedPath {
        context.checkActive()
        val props = shape.elements()
        if (!attributes(shape, "style", "coordorigin", "coordsize", "path", "filled", "fillcolor", "stroked") || !blank(shape) ||
            shape.attribute("", "filled") !in setOf("true", "t") || shape.attribute("", "stroked") !in setOf("false", "f") ||
            props.map { it.name } != listOf(QName(vml, "path"), QName(vml, "fill")) || props.any { !blank(it) || it.elements().isNotEmpty() } ||
            !attributes(props[0], "arrowok") || props[0].attribute("", "arrowok") != "t" ||
            !attributes(props[1], "type") || props[1].attribute("", "type") != "solid") {
            reject(shape, "Unsupported inline VML polygon paint or placement")
        }
        val fill = color(shape, reject)
        val view = viewBox(shape, reject)
        val (left, top, width, height) = placement(shape, group, reject)
        val storedPath = shape.attribute("", "path")?.takeIf { it.length in 1..4096 && it.startsWith("m") }
            ?: reject(shape, "Invalid VML polygon path")
        val rawPath = when {
            storedPath.endsWith("xe") -> storedPath
            implicitClose && storedPath.matches(Regex("[ml,0-9]+e")) ->
                "m" + storedPath.drop(1).dropLast(1).replace("m", "xm") + "xe"
            else -> reject(shape, "Invalid VML polygon path")
        }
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
        return PaintedPath(fill, result)
    }

    private fun placement(shape: XmlElement, group: ViewBox, reject: (XmlElement, String) -> Nothing): ViewBox {
        val css = style(shape, reject)
        if (css.keys != setOf("position", "left", "top", "width", "height") || css["position"] != "absolute")
            reject(shape, "Invalid VML group child placement")
        val left = coordinate(css["left"], shape, reject) - group.x
        val top = coordinate(css["top"], shape, reject) - group.y
        val width = coordinate(css["width"], shape, reject)
        val height = coordinate(css["height"], shape, reject)
        if (minOf(left, top) < 0 || minOf(width, height) == 0 || left + width > group.width || top + height > group.height)
            reject(shape, "VML artwork leaves its group")
        return ViewBox(left, top, width, height)
    }

    private fun color(shape: XmlElement, reject: (XmlElement, String) -> Nothing): Color {
        val fill = shape.attribute("", "fillcolor")?.takeIf { it.matches(Regex("#[0-9A-Fa-f]{6}")) }
            ?: reject(shape, "Unsupported VML polygon fill color")
        return Color(fill.drop(1).toInt(16))
    }

    private fun boundedPng(bytes: ByteArray): Boolean {
        if (bytes.size !in 24..262_144) return false
        val header = ByteBuffer.wrap(bytes)
        return header.long == 0x89504E470D0A1A0AuL.toLong() && header.int == 13 && header.int == 0x49484452 &&
            header.int in 1..512 && header.int in 1..512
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
