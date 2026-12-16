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
import dev.nuaforma.pdf.PdfImageRun
import dev.nuaforma.pdf.PdfAnchoredImage
import dev.nuaforma.pdf.PdfBoxAnchor
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfDrawingLayer
import dev.nuaforma.pdf.PdfDrawingOrder
import dev.nuaforma.pdf.PdfFillPath
import dev.nuaforma.pdf.PdfFillPathSegment
import dev.nuaforma.pdf.PdfMargins
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfParagraphFormat
import dev.nuaforma.pdf.PdfPathPoint
import dev.nuaforma.pdf.PdfTextBox
import dev.nuaforma.pdf.PdfTextRun
import dev.nuaforma.pdf.PdfTextStyle
import dev.nuaforma.pdf.PdfImageWrap
import dev.nuaforma.pdf.PdfLineDrawing
import dev.nuaforma.pdf.PdfLineStroke
import dev.nuaforma.pdf.PdfPage
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.geom.AffineTransform
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import javax.xml.namespace.QName
import javax.imageio.ImageIO
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Rasterizes bounded opaque VML polygons with the physical advance of an inline picture. */
internal class WordInlineVmlPolygons(private val context: GenerationContext) {
    companion object {
        private const val vml = "urn:schemas-microsoft-com:vml"
        private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        private const val word10 = "urn:schemas-microsoft-com:office:word"
        private const val word14 = "http://schemas.microsoft.com/office/word/2010/wordml"
        private const val office = "urn:schemas-microsoft-com:office:office"
        private const val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

        fun matches(picture: XmlElement): Boolean {
            if (picture.name != QName(word, "pict")) return false
            val group = picture.elements().singleOrNull() ?: return false
            return group.name == QName(vml, "group") &&
                group.attribute("", "style")?.contains("mso-position-horizontal-relative:char") == true &&
                group.elements().isNotEmpty() && group.elements().all { it.name == QName(vml, "shape") && it.attribute("", "path") != null }
        }

        fun matchesMixedArtwork(picture: XmlElement): Boolean {
            if (picture.name != QName(word, "pict")) return false
            val group = picture.elements().singleOrNull() ?: return false
            return group.name == QName(vml, "group") &&
                group.attribute("", "style")?.contains("mso-position-horizontal-relative:char") == true &&
                group.elements().any { it.name == QName(vml, "shape") && it.attribute("", "path") != null } &&
                group.elements().any { it.name == QName(vml, "shapetype") && it.attribute("", "id") == "_x0000_t75" }
        }

        fun matchesBodyArtwork(picture: XmlElement): Boolean {
            if (picture.name != QName(word, "pict")) return false
            val group = picture.elements().singleOrNull() ?: return false
            return group.name == QName(vml, "group") &&
                group.attribute("", "style")?.contains("mso-position-horizontal-relative:page") == true &&
                group.elements().any { it.name == QName(vml, "shape") && it.attribute("", "path") != null } &&
                group.elements().lastOrNull()?.name == QName(word10, "wrap")
        }

        fun matchesHeader(picture: XmlElement): Boolean =
            picture.name == QName(word, "pict") && picture.elements().singleOrNull()?.let { group ->
                group.name == QName(vml, "group") &&
                    group.elements().dropWhile { it.name == QName(vml, "line") }.firstOrNull()?.name == QName(vml, "rect") &&
                    group.attribute("", "style")?.contains("mso-position-vertical-relative:page") == true
            } == true

        fun matchesBodyRectangles(picture: XmlElement): Boolean {
            if (picture.name != QName(word, "pict")) return false
            val group = picture.elements().singleOrNull() ?: return false
            return group.name == QName(vml, "group") && group.elements().any { it.name == QName(vml, "rect") } &&
                group.elements().all { it.name in setOf(QName(vml, "rect"), QName(vml, "group"), QName(word10, "wrap")) }
        }

        fun headerOrder(zIndex: Int, child: Int = 0): PdfDrawingOrder =
            PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, (zIndex + 134_217_728L) * 16 + child)
    }

    private data class ViewBox(val x: Int, val y: Int, val width: Int, val height: Int)
    private data class Bounds(val left: Float, val top: Float, val width: Float, val height: Float)
    private data class PaintedPath(val fill: Color, val paths: List<Shape>)
    private data class InlinePicture(val frame: ViewBox, val png: ByteArray)
    data class HeaderArt(val images: List<PdfAnchoredImage>, val edge: PdfLineDrawing?)

    private val savedHeaders = mutableMapOf<Pair<XmlElement, Boolean>, HeaderArt>()
    private val polygonCommand = Regex("[mlr][0-9,-]*")
    private var pixels = 0L
    private var bytes = 0L

    fun read(picture: XmlElement, inspect: Boolean, png: (String) -> ByteArray? = { null },
             reject: (XmlElement, String) -> Nothing): PdfImage {
        val group = picture.elements().single()
        val css = style(group, reject)
        val mixed = matchesMixedArtwork(picture)
        val groupAttributes = if (mixed) savedInlineAttributes(group, setOf("style", "coordorigin", "coordsize"), root = true)
            else attributes(group, "style", "coordorigin", "coordsize")
        if ((!matches(picture) && !mixed) || picture.attributes.isNotEmpty() || !blank(picture) ||
            !groupAttributes || !blank(group) ||
            css.keys != setOf("width", "height", "mso-position-horizontal-relative", "mso-position-vertical-relative") ||
            css["mso-position-horizontal-relative"] != "char" || css["mso-position-vertical-relative"] != "line" ||
            group.elements().size !in 1..8) reject(group, "Unsupported inline VML polygon group")
        val width = points(css["width"], group, reject)
        val height = points(css["height"], group, reject)
        val view = if (mixed) viewBox(group, reject, implicitOrigin = true, coordinateLimit = 65_536) else viewBox(group, reject)
        val members = group.elements()
        val boundary = if (mixed) members.indexOfFirst { it.name == QName(vml, "shapetype") } else members.size
        val pictures = if (mixed) inlinePictures(members.drop(boundary), view, png, reject) else emptyList()
        var pointCount = 0
        val paths = members.take(boundary).map { shape ->
            if (shape.name != QName(vml, "shape")) reject(shape, "Unsupported inline VML group member")
            paintedPath(shape, view, reject, savedSize = (width to height).takeIf { mixed }) {
                if (++pointCount > 512) reject(shape, "VML polygon point budget exceeded")
            }
        }
        return rasterize(view, width, height, density = 12f, paths, inspect, pictures)
    }

    private fun inlinePictures(members: List<XmlElement>, view: ViewBox, png: (String) -> ByteArray?,
                               reject: (XmlElement, String) -> Nothing): List<InlinePicture> {
        val type = members.first()
        if (!standardInlinePictureType(type)) reject(type, "Unsupported VML inline picture shape type")
        val anchor = members.last().takeIf { it.name == QName(word10, "anchorlock") }
        if (anchor != null && (anchor.attributes.isNotEmpty() || anchor.elements().isNotEmpty() || !blank(anchor)))
            reject(anchor, "Invalid VML inline picture anchor lock")
        val artwork = members.drop(1).dropLast(if (anchor == null) 0 else 1)
        if (artwork.size !in 1..3) reject(type, "VML inline artwork requires one to three PNG pictures")
        return decodePictures(artwork, view, png, reject)
    }

    private fun decodePictures(artwork: List<XmlElement>, view: ViewBox, png: (String) -> ByteArray?,
                               reject: (XmlElement, String) -> Nothing, background: Boolean = false): List<InlinePicture> =
        artwork.map { image ->
            val data = image.elements().singleOrNull()
            val id = data?.attribute(rel, "id")
            val title = data?.attribute(office, "title")
            if (image.name != QName(vml, "shape") || !blank(image) || image.attribute("", "type") != "#_x0000_t75" ||
                !savedInlineAttributes(image, setOf("style", "type")) ||
                data?.name != QName(vml, "imagedata") || id == null ||
                data.attributes.keys.any { it !in setOf(QName(rel, "id"), QName(office, "title")) } ||
                data.elements().isNotEmpty() || !blank(data) || title?.let { it.length > 256 || it.any(Char::isISOControl) } == true)
                reject(image, "Unsupported VML inline picture")
            val frame = placement(image, view, reject, savedArtwork = true)
            val source = png(id)?.takeIf { bytes -> boundedPng(bytes, background) }
                ?: reject(data, "Missing or oversized internal VML group PNG")
            val normalized = DocxImages.normalize(source, context)
            bytes += normalized.size
            resource(bytes <= minOf(16_777_216L, context.limits.maxExpandedBytes))
            InlinePicture(frame, normalized)
        }
    private fun savedInlineAttributes(node: XmlElement, visible: Set<String>, root: Boolean = false,
                                      metadataLimit: Int = 262_144): Boolean =
        node.attributes.all { (key, value) ->
            when {
                key == QName("id") -> value.isNotBlank() && value.length <= 128 && value.none(Char::isISOControl)
                key == QName("alt") -> root && value.length <= 1_024 && value.none(Char::isISOControl)
                key.namespaceURI.isEmpty() -> key.localPart in visible
                key == QName(word14, "anchorId") -> root && value.matches(Regex("[0-9A-Fa-f]{8}"))
                key == QName(office, "spid") -> value.matches(Regex("_x0000_s[0-9]{1,9}"))
                // Word stores alternate editing data here; the explicit inline children supply all visible artwork.
                key == QName(office, "gfxdata") -> value.length in 24..metadataLimit && value.startsWith("UEsDB") &&
                    value.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "+/=" || it.isWhitespace() }
                else -> false
            }
        }

    fun standardInlinePictureType(type: XmlElement): Boolean {
        val expected = mapOf(QName("id") to "_x0000_t75", QName("coordsize") to "21600,21600",
            QName(office, "preferrelative") to "t",
            QName("path") to "m@4@5l@4@11@9@11@9@5xe", QName("filled") to "f", QName("stroked") to "f")
        val children = type.elements()
        if (type.attributes - QName(office, "spt") != expected || type.attribute(office, "spt") !in setOf("75", "75.0") ||
            !blank(type) || children.size != 4) return false
        val (stroke, formulas, path, lock) = children
        fun leaf(node: XmlElement, name: QName, expected: Map<QName, String>): Boolean =
            node.name == name && node.attributes == expected && node.elements().isEmpty() && blank(node)
        val equations = listOf("if lineDrawn pixelLineWidth 0", "sum @0 1 0", "sum 0 0 @1", "prod @2 1 2",
            "prod @3 21600 pixelWidth", "prod @3 21600 pixelHeight", "sum @0 0 1", "prod @6 1 2",
            "prod @7 21600 pixelWidth", "sum @8 21600 0", "prod @7 21600 pixelHeight", "sum @10 21600 0")
        return type.name == QName(vml, "shapetype") && leaf(stroke, QName(vml, "stroke"), mapOf(QName("joinstyle") to "miter")) &&
            formulas.name == QName(vml, "formulas") && formulas.attributes.isEmpty() && blank(formulas) &&
            formulas.elements().size == equations.size && formulas.elements().zip(equations).all { (node, equation) ->
                leaf(node, QName(vml, "f"), mapOf(QName("eqn") to equation))
            } && leaf(path, QName(vml, "path"), mapOf(QName(office, "extrusionok") to "f", QName("gradientshapeok") to "t",
                QName(office, "connecttype") to "rect")) &&
            leaf(lock, QName(office, "lock"), mapOf(QName(vml, "ext") to "edit", QName("aspectratio") to "t"))
    }

    fun readBodyArtwork(picture: XmlElement, page: PdfPage, inspect: Boolean, standardPictureType: Boolean,
                        png: (String) -> ByteArray?, reject: (XmlElement, String) -> Nothing): PdfAnchoredImage {
        val group = picture.elements().single()
        val css = style(group, reject)
        val supportedStyle = setOf("position", "margin-left", "margin-top", "width", "height", "z-index",
            "mso-wrap-distance-left", "mso-wrap-distance-right", "mso-position-horizontal-relative", "mso-position-vertical-relative")
        val wrap = group.elements().last()
        if (picture.attributes.isNotEmpty() || !blank(picture) || !blank(group) ||
            !savedInlineAttributes(group, setOf("style", "coordorigin", "coordsize"), root = true, metadataLimit = 524_288) ||
            css.keys.any { it !in supportedStyle } || css["position"] != "absolute" ||
            css["mso-position-horizontal-relative"] != "page" || css["mso-position-vertical-relative"] !in setOf(null, "text") ||
            listOf("mso-wrap-distance-left", "mso-wrap-distance-right").any { css[it] !in setOf(null, "0", "0pt") } ||
            wrap.attribute("", "anchorx") != "page" || wrap.attribute("", "type") !in setOf(null, "none") ||
            wrap.attributes.keys.any { it !in setOf(QName("anchorx"), QName("type")) } || !blank(wrap) || wrap.elements().isNotEmpty())
            reject(group, "Unsupported placement for a VML body artwork group")
        val zIndex = css["z-index"]?.toIntOrNull()?.takeIf { it < 0 }
            ?: reject(group, "A VML body artwork group requires background stacking")
        fun dimension(name: String, allowed: ClosedFloatingPointRange<Float>): Float =
            css[name]?.takeIf { it == "0" || it.endsWith("pt") }?.removeSuffix("pt")?.toFloatOrNull()
                ?.takeIf { it in allowed } ?: reject(group, "Invalid VML body artwork position or size")
        val left = dimension("margin-left", 0f..page.width)
        val top = dimension("margin-top", -page.height..page.height)
        val width = dimension("width", 1f..page.width)
        val height = dimension("height", 1f..page.height)
        if (left + width > page.width + .001f) reject(group, "VML body artwork exceeds the page width")
        val view = viewBox(group, reject, implicitOrigin = true, coordinateLimit = 65_536)
        val members = group.elements().dropLast(1)
        val polygons = members.takeWhile { it.name == QName(vml, "shape") && it.attribute("", "path") != null }
        val tail = members.drop(polygons.size)
        val localType = tail.firstOrNull()?.takeIf { it.name == QName(vml, "shapetype") }
        val imageNodes = tail.drop(if (localType == null) 0 else 1)
        if (polygons.size !in 1..4 || imageNodes.size > 3 ||
            localType?.let { !standardInlinePictureType(it) } == true || imageNodes.isNotEmpty() && !standardPictureType)
            reject(group, "Unsupported VML body artwork group members")
        var points = 0
        val paints = polygons.map { shape ->
            paintedPath(shape, view, reject, savedSize = width to height, bodyRounding = true) {
                if (++points > 512) reject(shape, "VML polygon point budget exceeded")
            }
        }
        val images = decodePictures(imageNodes, view, png, reject, background = true)
        val artwork = rasterize(view, width, height, density = 4f, paints, inspect, images)
        return PdfAnchoredImage(artwork, left, top, PdfBoxAnchor.PARAGRAPH, PdfImageWrap.NONE)
            .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, zIndex.toLong() - Int.MIN_VALUE))
    }

    fun readBodyRectangles(picture: XmlElement, page: PdfPage, owner: String, fontId: String,
        reject: (XmlElement, String) -> Nothing): List<PdfTextBox> {
        val group = picture.elements().single()
        val css = style(group, reject)
        val positions = setOf("position", "margin-left", "margin-top", "width", "height", "z-index",
            "mso-position-horizontal-relative", "mso-position-vertical-relative")
        val vertical = css["mso-position-vertical-relative"]
        val members = group.elements().filter { it.name != QName(word10, "wrap") }
        val flatRectangles = members.all { it.name == QName(vml, "rect") }
        val horizontal = css["mso-position-horizontal-relative"]
        val legacyMarginGroup = !flatRectangles && horizontal in setOf(null, "margin") &&
            vertical in setOf(null, "text") && css["mso-width-relative"] == "margin" && css["mso-height-relative"] == "margin"
        val editingMetadata = flatRectangles || legacyMarginGroup
        val allowedPositions = if (legacyMarginGroup) positions + setOf("mso-width-relative", "mso-height-relative") else positions
        if (!matchesBodyRectangles(picture) || picture.attributes.isNotEmpty() || !blank(picture) || !blank(group) ||
            !bodyRectangleAttributes(group, setOf("id", "style", "coordsize", "coordorigin"), editingMetadata, root = true) ||
            css.keys.any { it !in allowedPositions } || css["position"] != "absolute" ||
            !legacyMarginGroup && horizontal != "page" || vertical !in setOf(null, "text", "page"))
            reject(group, "Unsupported geometry for a VML body rectangle group")
        val wrapping = group.elements().filter { it.name == QName(word10, "wrap") }
        if (wrapping.size > 1 || wrapping.isEmpty() && !legacyMarginGroup)
            reject(group, "A VML body rectangle group requires an unambiguous anchor")
        wrapping.singleOrNull()?.let { wrap ->
            val relative = if (legacyMarginGroup) "margin" else "page"
            if (!blank(wrap) || wrap.elements().isNotEmpty() || wrap.attribute("", "anchorx") != relative ||
                wrap.attribute("", "type") !in setOf(null, "none") ||
                wrap.attributes.keys.any { it.namespaceURI.isNotEmpty() || it.localPart !in setOf("anchorx", "type") })
                reject(wrap, "A VML background group must not wrap text")
        }
        val zIndex = css["z-index"]?.toIntOrNull()?.takeIf { it < 0 }
            ?: reject(group, "A VML body rectangle group requires background stacking")

        fun position(name: String, minimum: Float = 0f): Float =
            css[name]?.takeIf { it == "0" || it.endsWith("pt") }?.removeSuffix("pt")
                ?.toFloatOrNull()?.takeIf { it in minimum..page.width }
                ?: reject(group, "Invalid VML rectangle group position")
        val leftOrigin = if (legacyMarginGroup) page.margins.left else 0f
        val minimumTop = if (legacyMarginGroup) -page.margins.top else 0f
        val bounds = Bounds(leftOrigin + position("margin-left", -leftOrigin), position("margin-top", minimumTop),
            position("width"), position("height"))
        if (bounds.width < 2f || bounds.height !in 2f..120f || bounds.left + bounds.width > page.width ||
            bounds.top + bounds.height > page.height) reject(group, "VML body rectangle group exceeds its supported bounds")
        val coordinateLimit = if (legacyMarginGroup) 131_072 else 21_600
        val minimumCoordinate = if (legacyMarginGroup) -coordinateLimit else 0
        val anchor = if (vertical == "page") PdfBoxAnchor.PAGE else PdfBoxAnchor.PARAGRAPH
        val placeholder = PdfParagraph(listOf(PdfTextRun(" ", PdfTextStyle(fontId, 1f))),
            0f, 0f, PdfParagraphFormat(exactLineHeight = 1.5f))
        val result = mutableListOf<PdfTextBox>()

        fun add(bounds: Bounds, fill: PdfColor? = null, path: PdfFillPath? = null, paragraph: PdfParagraph = placeholder) {
            if (result.size >= 16 || bounds.left < 0f || bounds.left + bounds.width > page.width ||
                bounds.top < minimumTop || bounds.top + bounds.height > page.height)
                reject(group, "A VML rectangle leaves its supported drawing area")
            result += PdfTextBox(bounds.left, bounds.top, bounds.width, bounds.height, listOf(paragraph), anchor,
                padding = PdfMargins(0f, 0f, 0f, 0f), fill = fill).withBackgroundPath(path).withAnchorParagraph(owner)
                .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, zIndex.toLong() - Int.MIN_VALUE, result.size.toLong()))
        }

        fun visit(node: XmlElement, view: ViewBox, parent: Bounds, depth: Int) {
            context.checkActive()
            val inner = style(node, reject)
            val isGroup = node.name == QName(vml, "group")
            val shapeProperties = if (isGroup) emptySet() else setOf("visibility", "mso-wrap-style", "v-text-anchor")
            if (!blank(node) || inner.keys.any { it !in setOf("position", "left", "top", "width", "height") && it !in shapeProperties } ||
                inner["position"] != "absolute" || inner["visibility"] !in setOf(null, "visible") ||
                inner["mso-wrap-style"] !in setOf(null, "square") ||
                inner["v-text-anchor"] !in setOf(null, "top") && !(legacyMarginGroup && inner["v-text-anchor"] == "middle"))
                reject(node, "Unsupported positioning within a VML body rectangle group")
            val x = coordinate(inner["left"] ?: "0", node, reject, coordinateLimit, minimumCoordinate) - view.x
            val y = coordinate(inner["top"] ?: "0", node, reject, coordinateLimit, minimumCoordinate) - view.y
            val width = coordinate(inner["width"], node, reject, coordinateLimit)
            val height = coordinate(inner["height"], node, reject, coordinateLimit)
            if (x < 0 || y < 0 || width <= 0 || height <= 0 || x + width > view.width || y + height > view.height)
                reject(node, "VML body artwork leaves its coordinate group")
            val scaleX = parent.width / view.width
            val scaleY = parent.height / view.height
            val placed = Bounds(parent.left + x * scaleX, parent.top + y * scaleY, width * scaleX, height * scaleY)
            if (placed.width < 2f || placed.height < 2f) reject(node, "VML body artwork is smaller than the supported frame")
            if (isGroup) {
                if (depth >= 2 || node.elements().size !in 1..8 ||
                    !bodyRectangleAttributes(node, setOf("id", "style", "coordorigin", "coordsize"), legacyMarginGroup))
                    reject(node, "Unsupported nested VML body rectangle group")
                val innerView = viewBox(node, reject, implicitOrigin = true, coordinateLimit = coordinateLimit,
                    signedOrigin = legacyMarginGroup)
                for (member in node.elements()) visit(member, innerView, placed, depth + 1)
                return
            }
            val paint = node.elements().singleOrNull()
            val gradient = paint?.takeIf { legacyMarginGroup && it.name == QName(vml, "fill") }
            val pathOptions = mapOf(QName("shadowok") to "f", QName("arrowok") to "t")
            if (node.name != QName(vml, "rect") || node.elements().size > 1 ||
                paint != null && gradient == null && (paint.name != QName(vml, "path") || !blank(paint) || paint.elements().isNotEmpty() ||
                    paint.attributes.isEmpty() || paint.attributes.any { (key, value) -> pathOptions[key] != value }) ||
                !bodyRectangleAttributes(node, setOf("id", "style", "fillcolor", "filled", "stroked", "strokecolor", "strokeweight"), editingMetadata)
            ) reject(node, "Unsupported paint in a VML body rectangle group")
            fun paintEnabled(name: String): Boolean = when (node.attribute("", name)) {
                null, "t", "true", "1" -> true
                "f", "false", "0" -> false
                else -> reject(node, "Invalid VML rectangle paint switch")
            }
            if (paintEnabled("filled")) {
                val fill = if (legacyMarginGroup) rectangleFill(node, reject) else color(node, reject)
                if (gradient == null) add(placed, PdfColor(fill.red, fill.green, fill.blue), rectangleOutline(placed.width, placed.height))
                else {
                    val image = rectangleGradient(gradient, fill, placed, reject)
                    val paintRun = PdfImageRun(image).withLineClipping(true).withBaselineShift(-placed.height * .2f)
                    val content = PdfParagraph(listOf(paintRun), 0f, 0f,
                        PdfParagraphFormat(exactLineHeight = placed.height))
                    add(placed, paragraph = content)
                }
            } else if (gradient != null) reject(gradient, "Unsupported disabled VML rectangle gradient")
            if (paintEnabled("stroked")) {
                val raw = node.attribute("", "strokecolor") ?: "#000000"
                val ink = raw.takeIf { it.matches(Regex("#[0-9A-Fa-f]{6}")) }?.drop(1)?.toInt(16)?.let(::Color)
                    ?: reject(node, "Unsupported VML rectangle stroke color")
                val stroke = points(node.attribute("", "strokeweight") ?: ".75pt", node, reject)
                if (stroke > minOf(4f, placed.width / 2f, placed.height / 2f)) reject(node, "Unsupported VML rectangle stroke width")
                val outlined = Bounds(placed.left - stroke / 2, placed.top - stroke / 2, placed.width + stroke, placed.height + stroke)
                add(outlined, PdfColor(ink.red, ink.green, ink.blue), rectangleOutline(outlined.width, outlined.height, stroke))
            }
        }
        if (members.size !in 2..8) reject(group, "Unsupported VML body rectangle group size")
        val outerView = viewBox(group, reject, coordinateLimit = coordinateLimit, signedOrigin = legacyMarginGroup)
        for (member in members) visit(member, outerView, bounds, 1)
        if (result.isEmpty()) reject(group, "A VML body rectangle group has no visible paint")
        return result
    }

    private fun bodyRectangleAttributes(node: XmlElement, visible: Set<String>, editingMetadata: Boolean, root: Boolean = false): Boolean =
        node.attributes.all { (key, value) ->
            when {
                key.namespaceURI.isEmpty() -> key.localPart in visible
                !editingMetadata -> false
                else -> when (key) {
                    QName(word14, "anchorId") -> root && value.length == 8 && value.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' }
                    QName(office, "allowincell") -> root && value in setOf("f", "false", "0")
                    QName(office, "spid") -> value.matches(Regex("_x0000_s[0-9]{1,9}"))
                    // This is alternate drawing data for editing. The explicit flat VML rectangles supply all paint.
                    QName(office, "gfxdata") -> value.length in 24..262_144 && value.startsWith("UEsDB") &&
                        value.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "+/=" || it.isWhitespace() }
                    else -> false
                }
            }
        }

    private fun rectangleFill(node: XmlElement, reject: (XmlElement, String) -> Nothing, attribute: String = "fillcolor"): Color {
        val label = node.attribute("", attribute).orEmpty()
        val literal = Regex("(white|#[0-9A-Fa-f]{6})(?: \\[[0-9]{1,6}\\])?").matchEntire(label)?.groupValues?.get(1)
            ?: reject(node, "Unsupported VML rectangle fill color")
        return if (literal == "white") Color.WHITE else Color(literal.drop(1).toInt(16))
    }

    private fun rectangleGradient(node: XmlElement, fill: Color, bounds: Bounds,
                                  reject: (XmlElement, String) -> Nothing): PdfImage {
        val enclosed = node.elements().singleOrNull()
        val opacity = node.attribute("", "opacity").orEmpty()
        val focus = node.attribute("", "focus").orEmpty()
        val peakOpacity = opacity.takeIf { it.matches(Regex("[0-9]{1,5}f")) }?.dropLast(1)?.toIntOrNull()
        val focusPercent = focus.takeIf { it.matches(Regex("[0-9]{1,2}%")) }?.dropLast(1)?.toIntOrNull()
        val gradientAttributes = setOf(QName("opacity"), QName("color2"), QName(office, "opacity2"),
            QName("angle"), QName("focus"), QName("type"))
        if (!blank(node) || node.attributes.keys != gradientAttributes || peakOpacity !in 1..65_536 ||
            focusPercent !in 1..99 || node.attribute("", "type") != "gradient" || node.attribute("", "angle") != "270" ||
            node.attribute(office, "opacity2") != "0" || rectangleFill(node, reject, "color2") != fill ||
            enclosed?.name != QName(office, "fill") || !blank(enclosed) || enclosed.elements().isNotEmpty() ||
            enclosed.attributes != mapOf(QName(vml, "ext") to "view", QName("type") to "gradientUnscaled"))
            reject(node, "Unsupported VML rectangle gradient")
        // Word's focus value determines the peak from the right edge. The saved second opacity applies on both edges.
        val peak = 1.0 - requireNotNull(focusPercent) / 100.0
        val opacityFraction = requireNotNull(peakOpacity) / 65_536.0
        val columns = 512
        val rows = 2
        pixels += columns.toLong() * rows
        resource(pixels <= minOf(4_194_304L, context.limits.maxExpandedBytes / 4))
        val image = BufferedImage(columns, rows, BufferedImage.TYPE_INT_ARGB)
        try {
            for (x in 0 until columns) {
                val position = (x + .5) / columns
                val relativeOpacity = if (position <= peak) position / peak else (1.0 - position) / (1.0 - peak)
                val alpha = (255 * relativeOpacity * opacityFraction).roundToInt()
                val argb = (alpha shl 24) or (fill.rgb and 0xffffff)
                for (y in 0 until rows) image.setRGB(x, y, argb)
            }
            val png = EmfPng.encode(image, context)
            bytes += png.size
            resource(bytes <= minOf(16_777_216L, context.limits.maxExpandedBytes))
            return PdfImage(png, bounds.width, bounds.height)
        } finally {
            image.flush()
        }
    }

    private fun rectangleOutline(width: Float, height: Float, stroke: Float? = null): PdfFillPath {
        val start = PdfPathPoint(0f, 0f)
        val contour = mutableListOf(PdfPathPoint(width, 0f), PdfPathPoint(width, height), PdfPathPoint(0f, height))
        if (stroke != null) {
            val inside = PdfPathPoint(stroke, stroke)
            contour += listOf(start, inside, PdfPathPoint(stroke, height - stroke),
                PdfPathPoint(width - stroke, height - stroke), PdfPathPoint(width - stroke, stroke), inside, start)
        }
        return PdfFillPath(start, contour.map { PdfFillPathSegment.LineTo(it) })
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
        val paths = mutableListOf(PaintedPath(color(background, reject), listOf(canvas)))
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
                          paths: List<PaintedPath>, inspect: Boolean, pictures: List<InlinePicture> = emptyList()): PdfImage {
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
                        paint.paths.forEach(graphics::fill)
                    }
                    for ((frame, png) in pictures) {
                        context.checkActive()
                        val picture = ImageIO.read(ByteArrayInputStream(png))
                        try {
                            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                            graphics.drawImage(picture, frame.x, frame.y, frame.width, frame.height, null)
                        } finally {
                            picture.flush()
                        }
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
                            implicitClose: Boolean = false, savedSize: Pair<Float, Float>? = null, bodyRounding: Boolean = false,
                            countPoint: () -> Unit): PaintedPath {
        context.checkActive()
        val props = shape.elements()
        val savedInline = savedSize != null
        val allowed = setOf("style", "coordsize", "coordorigin", "path", "filled", "fillcolor", "stroked")
        val filled = shape.attribute("", "filled")
        val stroked = shape.attribute("", "stroked")
        val outlineOnly = savedInline && filled in setOf("f", "false") && stroked in setOf(null, "t", "true")
        val attributesOk = if (savedInline) {
            savedInlineAttributes(shape, if (outlineOnly) allowed + setOf("strokecolor", "strokeweight") else allowed)
        } else shape.attributes.keys.all { it.namespaceURI.isEmpty() && it.localPart in allowed }
        val outline = props.firstOrNull()
        val paint = props.getOrNull(1)
        val solidFill = paint?.let { it.name == QName(vml, "fill") && attributes(it, "type") && it.attribute("", "type") == "solid" }
        val validPaint = if (outlineOnly) props.size == 1 && shape.attribute("", "fillcolor") == null
            else (filled in setOf("true", "t") || savedInline && filled == null) && stroked in setOf("false", "f") &&
                (props.size == 2 && solidFill == true || savedInline && props.size == 1)
        if (!attributesOk || !blank(shape) || !validPaint || props.any { !blank(it) || it.elements().isNotEmpty() } ||
            outline?.name != QName(vml, "path") || !attributes(outline, "arrowok") || outline.attribute("", "arrowok") != "t" ||
            outlineOnly && shape.attribute("", "strokeweight") == null) {
            reject(shape, "Unsupported inline VML polygon paint or placement")
        }
        val fill = color(shape, reject, if (outlineOnly) "strokecolor" else "fillcolor")
        // Word can save paths at a higher resolution than their enclosing group's coordinates.
        val shapeLimit = if (savedInline) 5_400_000 else 2_160_000
        val view = viewBox(shape, reject, implicitOrigin = true, coordinateLimit = shapeLimit)
        val (left, top, width, height) = placement(shape, group, reject, savedArtwork = savedInline,
            bodySize = if (bodyRounding) savedSize else null)
        val storedPath = shape.attribute("", "path")?.takeIf { it.length in 1..4096 && it.startsWith("m") }
            ?: reject(shape, "Invalid VML polygon path")
        val rawPath = when {
            storedPath.endsWith("xe") -> storedPath
            implicitClose && storedPath.matches(Regex("[ml,0-9]+e")) ->
                "m" + storedPath.drop(1).dropLast(1).replace("m", "xm") + "xe"
            else -> reject(shape, "Invalid VML polygon path")
        }
        val fills = rawPath.drop(1).dropLast(2).split("xem").map { it.split("xm") }
        if (fills.sumOf { it.size } !in 1..8) reject(shape, "VML polygon contour budget exceeded")
        val paths = fills.map { contours ->
            Path2D.Double(Path2D.WIND_NON_ZERO).apply {
                for (encoded in contours) {
                    appendPolygonContour(this, "m$encoded", view, ViewBox(left, top, width, height), shape, reject, countPoint)
                }
            }
        }
        if (!outlineOnly) return PaintedPath(fill, paths)
        val (groupWidth, groupHeight) = requireNotNull(savedSize)
        val lineWidth = points(shape.attribute("", "strokeweight"), shape, reject)
        if (lineWidth > 4f) reject(shape, "Unsupported VML polygon stroke width")
        val toPoints = AffineTransform.getScaleInstance(groupWidth.toDouble() / group.width, groupHeight.toDouble() / group.height)
        val toGroup = toPoints.createInverse()
        val stroke = BasicStroke(lineWidth, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER)
        return PaintedPath(fill, paths.map { path ->
            val border = stroke.createStrokedShape(toPoints.createTransformedShape(path))
            val bounds = border.bounds2D
            if (bounds.minX < -.001 || bounds.minY < -.001 || bounds.maxX > groupWidth + .001 || bounds.maxY > groupHeight + .001)
                reject(shape, "VML polygon stroke leaves its group")
            toGroup.createTransformedShape(border)
        })
    }

    private fun appendPolygonContour(result: Path2D.Double, contour: String, view: ViewBox, place: ViewBox,
        shape: XmlElement, reject: (XmlElement, String) -> Nothing, countPoint: () -> Unit) {
        var consumed = 0
        var points = 0
        var x = 0
        var y = 0
        for (token in polygonCommand.findAll(contour)) {
            val command = token.value.first()
            if (token.range.first != consumed || (command == 'm') != (points == 0))
                reject(shape, "Invalid VML polygon commands")
            consumed = token.range.last + 1
            val coordinates = token.value.drop(1).split(',')
            if (coordinates.size % 2 != 0 || command == 'm' && coordinates.size != 2)
                reject(shape, "Invalid VML polygon coordinates")
            fun number(value: String, origin: Int, span: Int): Int {
                val range = if (command == 'r') -span..span else origin..origin + span
                val coordinate = if (value.isEmpty()) 0 else value.toIntOrNull()
                    ?: reject(shape, "Invalid VML polygon coordinate")
                if (coordinate !in range) reject(shape, "VML polygon leaves its shape bounds")
                return coordinate
            }
            for (i in coordinates.indices step 2) {
                context.checkActive()
                x = number(coordinates[i], view.x, view.width) + if (command == 'r') x else -view.x
                y = number(coordinates[i + 1], view.y, view.height) + if (command == 'r') y else -view.y
                if (x !in 0..view.width || y !in 0..view.height)
                    reject(shape, "VML polygon leaves its shape bounds")
                if (++points > 256) reject(shape, "VML polygon contour point budget exceeded")
                countPoint()
                val dx = place.x + x.toDouble() * place.width / view.width
                val dy = place.y + y.toDouble() * place.height / view.height
                if (command == 'm') result.moveTo(dx, dy) else result.lineTo(dx, dy)
            }
        }
        if (consumed != contour.length || points < 3) reject(shape, "Invalid VML polygon commands")
        result.closePath()
    }

    private fun placement(shape: XmlElement, group: ViewBox, reject: (XmlElement, String) -> Nothing,
                          savedArtwork: Boolean = false, bodySize: Pair<Float, Float>? = null): ViewBox {
        val css = style(shape, reject)
        val placement = if (savedArtwork) {
            if (css["visibility"] !in setOf(null, "visible") || css["mso-wrap-style"] !in setOf(null, "square") ||
                css["v-text-anchor"] !in setOf(null, "top")) reject(shape, "Invalid VML group child placement")
            mapOf("left" to "0", "top" to "0") + (css - setOf("visibility", "mso-wrap-style", "v-text-anchor"))
        } else css
        if (placement.keys != setOf("position", "left", "top", "width", "height") || css["position"] != "absolute")
            reject(shape, "Invalid VML group child placement")
        val limit = if (savedArtwork) maxOf(group.x + group.width, group.y + group.height) else 21_600
        val left = coordinate(placement["left"], shape, reject, limit) - group.x
        val top = coordinate(placement["top"], shape, reject, limit) - group.y
        val width = coordinate(css["width"], shape, reject, if (bodySize == null) limit else limit + 2)
        val height = coordinate(css["height"], shape, reject, if (bodySize == null) limit else limit + 2)
        val outsideX = (left + width - group.width).coerceAtLeast(0)
        val outsideY = (top + height - group.height).coerceAtLeast(0)
        // Word rounds the child and group dimensions independently when saving body artwork.
        val roundedEdge = bodySize != null && outsideX <= 2 && outsideY <= 2 &&
            outsideX * bodySize.first / group.width <= .02f && outsideY * bodySize.second / group.height <= .02f
        if (minOf(left, top) < 0 || width <= outsideX || height <= outsideY || (outsideX != 0 || outsideY != 0) && !roundedEdge)
            reject(shape, "VML artwork leaves its group")
        return ViewBox(left, top, width - outsideX, height - outsideY)
    }

    private fun color(shape: XmlElement, reject: (XmlElement, String) -> Nothing, attribute: String = "fillcolor"): Color {
        val fill = shape.attribute("", attribute)?.takeIf { it.matches(Regex("#[0-9A-Fa-f]{6}")) }
            ?: reject(shape, if (attribute == "fillcolor") "Unsupported VML polygon fill color" else "Unsupported VML polygon stroke color")
        return Color(fill.drop(1).toInt(16))
    }

    private fun boundedPng(bytes: ByteArray, background: Boolean = false): Boolean {
        val byteLimit = if (background) 524_288 else 262_144
        val dimensionLimit = if (background) 1_024 else 512
        if (bytes.size !in 24..byteLimit) return false
        val header = ByteBuffer.wrap(bytes)
        return header.long == 0x89504E470D0A1A0AuL.toLong() && header.int == 13 && header.int == 0x49484452 &&
            header.int in 1..dimensionLimit && header.int in 1..dimensionLimit
    }

    private fun viewBox(node: XmlElement, reject: (XmlElement, String) -> Nothing, implicitOrigin: Boolean = false,
                        coordinateLimit: Int = 21_600, signedOrigin: Boolean = false): ViewBox {
        fun pair(name: String): List<Int> {
            val parts = node.attribute("", name)?.split(',', limit = 3)
            val origin = signedOrigin && name == "coordorigin"
            if (origin && parts?.size == 1) return listOf(coordinate(parts.single(), node, reject, coordinateLimit, -coordinateLimit), 0)
            if (parts?.size != 2) reject(node, "Invalid VML polygon coordinate view box")
            return parts.map { coordinate(it, node, reject, coordinateLimit, if (origin) -coordinateLimit else 0) }
        }
        val (x, y) = if (implicitOrigin && node.attribute("", "coordorigin") == null) listOf(0, 0) else pair("coordorigin")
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

    private fun coordinate(value: String?, node: XmlElement, reject: (XmlElement, String) -> Nothing,
                           limit: Int = 21_600, minimum: Int = 0): Int =
        value?.toIntOrNull()?.takeIf { it in minimum..limit } ?: reject(node, "Invalid VML polygon coordinate")

    private fun blank(node: XmlElement): Boolean = node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }

    private fun attributes(node: XmlElement, vararg names: String): Boolean =
        node.attributes.size == names.size && names.all { node.attribute("", it) != null }

    private fun resource(allowed: Boolean) {
        if (!allowed) throw GenerationException(listOf(Diagnostic(DiagnosticCodes.RESOURCE_LIMIT_EXCEEDED,
            RejectionReason.PDF_CONVERSION_BYTE_BUDGET_WAS_EXCEEDED)))
    }
}
