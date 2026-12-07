package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfDrawingLayer
import dev.nuaforma.pdf.PdfDrawingOrder
import javax.xml.namespace.QName

/** Converts validated Word VML page-band text frames to ordinary fixed rectangles. */
internal class WordSavedFooterFrames(private val context: GenerationContext) {
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val vml = "urn:schemas-microsoft-com:vml"
    private val office = "urn:schemas-microsoft-com:office:office"
    private val word10 = "urn:schemas-microsoft-com:office:word"
    private val anchorIdentity = QName("http://schemas.microsoft.com/office/word/2010/wordml", "anchorId")
    private val footerPath = Regex("word/footer[1-9][0-9]?[.]xml")
    private val headerPath = Regex("word/header[1-9][0-9]?[.]xml")
    private val identity = Regex("[A-Za-z_][A-Za-z0-9_.-]{0,127}")
    private val styleKeys = setOf("position", "margin-left", "margin-top", "width", "height", "z-index",
        "mso-position-horizontal-relative", "mso-position-vertical-relative", "v-text-anchor")

    private data class Geometry(val width: Float, val height: Float, val bodyBottom: Float)
    private data class SavedFrame(val rectangle: XmlElement, val order: PdfDrawingOrder,
        val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun overlaps(other: SavedFrame): Boolean =
            left < other.right && right > other.left && top < other.bottom && bottom > other.top
    }

    fun normalize(parts: Map<String, XmlElement>): Map<XmlElement, PdfDrawingOrder> {
        val sections = parts["word/document.xml"]?.descendants()?.filter { it.name == QName(word, "sectPr") }?.toList().orEmpty()
        if (sections.size !in 1..32) return emptyMap()
        val bounds = sections.map { geometry(it) ?: return emptyMap() }
        val standardType by lazy {
            parts.values.asSequence().onEach { context.checkActive() }.flatMap { it.descendants() }.filter {
                it.name == QName(vml, "shapetype") && it.attribute("", "id") == "_x0000_t202"
            }.all(::validType)
        }
        val ordered = mutableMapOf<XmlElement, PdfDrawingOrder>()
        for ((path, footer) in parts) {
            context.checkActive()
            val isHeader = headerPath.matches(path) && footer.name == QName(word, "hdr")
            if (!isHeader && (!footerPath.matches(path) || footer.name != QName(word, "ftr"))) continue
            val drawings = footer.descendants().filter { it.name in setOf(QName(word, "pict"), QName(word, "drawing")) }.toList()
            if (isHeader) {
                if (footer.elements().size != 1 || drawings.size !in 1..2) continue
                val picture = drawings.last()
                if (picture.name != QName(word, "pict") || drawings.dropLast(1).any { !WordInlineVmlPolygons.matchesHeader(it) }) continue
                val frame = standardUnwrappedFrame(picture, bounds, header = true) ?: continue
                if (standardType) install(picture, frame.rectangle, frame.order, ordered)
                continue
            }
            if (drawings.size !in 1..4 || drawings.any { it.name != QName(word, "pict") }) continue
            val ordinary = drawings.singleOrNull()?.let { rectangle(it, bounds) }
            if (ordinary != null) {
                install(drawings.single(), ordinary.first, ordinary.second, ordered)
                continue
            }
            val frames = drawings.mapNotNull { standardUnwrappedFrame(it, bounds) }
            if (frames.size != drawings.size || !standardType ||
                frames.indices.any { index -> frames.take(index).any(frames[index]::overlaps) }) continue
            drawings.zip(frames).forEach { (picture, frame) -> install(picture, frame.rectangle, frame.order, ordered) }
        }
        return ordered
    }

    private fun install(picture: XmlElement, rectangle: XmlElement, order: PdfDrawingOrder,
        ordered: MutableMap<XmlElement, PdfDrawingOrder>) {
        picture.children.removeAll(picture.elements().toSet())
        picture.children.add(rectangle)
        ordered[picture] = order
    }

    private fun standardUnwrappedFrame(picture: XmlElement, bounds: List<Geometry>, header: Boolean = false): SavedFrame? {
        if (picture.attributes.isNotEmpty() || !blank(picture)) return null
        val elements = picture.elements()
        val shape = if (header && elements.size == 2 && validType(elements.first())) elements.last()
            else elements.singleOrNull() ?: return null
        if (shape.name != QName(vml, "shape") || !blank(shape) || shape.attributes.keys !=
            setOf(QName("style"), QName("type"), QName("filled"), QName("stroked")) ||
            shape.attribute("", "type") != "#_x0000_t202" || shape.attribute("", "filled") !in setOf("f", "false") ||
            shape.attribute("", "stroked") !in setOf("f", "false")) return null
        val css = declarations(shape) ?: return null
        if (css.keys != styleKeys - "v-text-anchor" || css["position"] != "absolute" ||
            css["mso-position-horizontal-relative"] != "page" || css["mso-position-vertical-relative"] != "page") return null
        val left = points(css["margin-left"]) ?: return null
        val top = points(css["margin-top"]) ?: return null
        val width = points(css["width"])?.takeIf { it >= 1f } ?: return null
        val height = points(css["height"])?.takeIf { it >= 1f } ?: return null
        val zIndex = css["z-index"]?.toIntOrNull()?.takeIf { it < 0 && (!header || it >= -134_217_728) } ?: return null
        // These transparent frames are fixed in the bottom page strip even when a section
        // explicitly reserves a smaller margin. The page-band layouter measures their extent.
        if (bounds.any {
                left + width > it.width + .001f ||
                    if (header) top + height > it.height * .10f else top < it.height * .94f || top + height > it.height + .001f
            }) return null
        if (shape.elements().size != 2) return null
        val (textbox, wrap) = shape.elements()
        if (textbox.name != QName(vml, "textbox") || !blank(textbox) ||
            textbox.attributes != mapOf(QName("inset") to "0,0,0,0") ||
            textbox.elements().singleOrNull()?.name != QName(word, "txbxContent") ||
            !leaf(wrap, word10, "wrap", mapOf(QName("type") to "none"))) return null

        val normalized = rectangleShape(shape, textbox, css + ("v-text-anchor" to "top"), "0pt,0pt,0pt,0pt")
        val order = if (header) WordInlineVmlPolygons.headerOrder(zIndex)
            else PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, zIndex.toLong() - Int.MIN_VALUE)
        return SavedFrame(normalized, order,
            left, top, left + width, top + height)
    }

    private fun geometry(section: XmlElement): Geometry? {
        val size = section.elements().singleOrNull { it.name == QName(word, "pgSz") } ?: return null
        val margins = section.elements().singleOrNull { it.name == QName(word, "pgMar") } ?: return null
        val width = size.attribute(word, "w")?.toIntOrNull()?.takeIf { it in 1..288_000 } ?: return null
        val height = size.attribute(word, "h")?.toIntOrNull()?.takeIf { it in 1..288_000 } ?: return null
        val bottom = margins.attribute(word, "bottom")?.toIntOrNull()?.takeIf { it in 0 until height } ?: return null
        return Geometry(width / 20f, height / 20f, (height - bottom) / 20f)
    }

    private fun rectangle(picture: XmlElement, bounds: List<Geometry>): Pair<XmlElement, PdfDrawingOrder>? {
        if (picture.attributes.any { (name, value) -> name != anchorIdentity || !value.matches(Regex("[0-9A-Fa-f]{8}")) } ||
            !blank(picture) || picture.elements().size != 2) return null
        val (type, shape) = picture.elements()
        if (!validType(type) || shape.name != QName(vml, "shape") || !blank(shape)) return null
        val id = shape.attribute("", "id")?.takeIf(identity::matches) ?: return null
        val allowed = setOf(QName("id"), QName("style"), QName("type"), QName("alt"), QName("filled"),
            QName("stroked"), QName(office, "spid"), QName(office, "allowincell"))
        if (shape.attributes.keys.any { it !in allowed } || shape.attribute("", "type") != "#_x0000_t202" ||
            shape.attribute("", "filled") != "f" || shape.attribute("", "stroked") != "f" ||
            shape.attribute(office, "allowincell") != "f" ||
            shape.attribute("", "alt")?.let { it.length > 2_048 || it.any(Char::isISOControl) } == true ||
            shape.attribute(office, "spid")?.let { !identity.matches(it) } == true) return null
        val css = declarations(shape) ?: return null
        if (css.keys != styleKeys || css["position"] != "absolute" ||
            css["margin-left"] !in setOf("0", "0pt") || css["mso-position-horizontal-relative"] != "page" ||
            css["mso-position-vertical-relative"] != "page" || css["v-text-anchor"] != "bottom") return null
        val top = points(css["margin-top"]) ?: return null
        val width = points(css["width"])?.takeIf { it >= 1f } ?: return null
        val height = points(css["height"])?.takeIf { it >= 1f } ?: return null
        val zIndex = css["z-index"]?.toLongOrNull()?.takeIf { it in 0L..Int.MAX_VALUE.toLong() } ?: return null
        // The entire rectangle lies in the footer reserve for every candidate page geometry.
        if (bounds.any { top < it.bodyBottom || top + height > it.height + .001f || width > it.width + .001f }) return null

        if (shape.elements().size != 2) return null
        val (textbox, wrap) = shape.elements()
        if (textbox.name != QName(vml, "textbox") || !blank(textbox) ||
            textbox.attributes.keys.any { it !in setOf(QName("inset"), QName("style")) } ||
            textbox.attribute("", "inset") != ",0,,0" || textbox.attribute("", "style") !in setOf(null, "mso-next-textbox:#$id") ||
            textbox.elements().singleOrNull()?.name != QName(word, "txbxContent") ||
            !leaf(wrap, word10, "wrap", mapOf(QName("anchorx") to "page", QName("anchory") to "page"))) return null

        return rectangleShape(shape, textbox, css + ("margin-left" to "0pt"), "7.2pt,0pt,7.2pt,0pt") to
            PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, zIndex)
    }

    private fun declarations(shape: XmlElement): Map<String, String>? {
        val entries = shape.attribute("", "style")?.split(';')?.filter { it.isNotBlank() } ?: return null
        return entries.associate { it.substringBefore(':').trim() to it.substringAfter(':', "").trim() }
            .takeIf { it.size == entries.size }
    }

    private fun rectangleShape(shape: XmlElement, textbox: XmlElement, css: Map<String, String>, inset: String): XmlElement {
        val style = (css - "z-index").entries.joinToString(";") { (key, value) -> "$key:$value" }
        val rectangle = XmlElement(QName(vml, "rect", "v"), linkedMapOf(QName("style") to style,
            QName("filled") to "f", QName("stroked") to "f")).also {
            it.sourceLine = shape.sourceLine
            it.sourceColumn = shape.sourceColumn
        }
        rectangle.children += XmlElement(QName(vml, "textbox", "v"), linkedMapOf(QName("inset") to inset)).also {
            it.children += textbox.children
        }
        return rectangle
    }

    private fun validType(node: XmlElement): Boolean {
        val spt = QName(office, "spt")
        if (node.name != QName(vml, "shapetype") || node.attributes[spt] !in setOf("202", "202.0") ||
            node.attributes - spt != mapOf(QName("id") to "_x0000_t202", QName("coordsize") to "21600,21600",
                QName("path") to "m,l,21600r21600,l21600,xe") || !blank(node) || node.elements().size != 2) return false
        val (stroke, path) = node.elements()
        return leaf(stroke, vml, "stroke", mapOf(QName("joinstyle") to "miter")) &&
            leaf(path, vml, "path", mapOf(QName("gradientshapeok") to "t", QName(office, "connecttype") to "rect"))
    }

    private fun points(text: String?): Float? =
        text?.takeIf { it.endsWith("pt") }?.dropLast(2)?.toFloatOrNull()?.takeIf { it.isFinite() && it in 0f..14_400f }

    private fun blank(node: XmlElement): Boolean = node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }

    private fun leaf(node: XmlElement, namespace: String, local: String, attributes: Map<QName, String>): Boolean =
        node.name == QName(namespace, local) && node.attributes == attributes && node.elements().isEmpty() && blank(node)
}
