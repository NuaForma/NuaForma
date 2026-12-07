package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfDrawingLayer
import dev.nuaforma.pdf.PdfDrawingOrder
import javax.xml.namespace.QName

/** Converts Word's saved rectangular footer form to an ordinary fixed rectangle. */
internal class WordSavedFooterFrames(private val context: GenerationContext) {
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val vml = "urn:schemas-microsoft-com:vml"
    private val office = "urn:schemas-microsoft-com:office:office"
    private val word10 = "urn:schemas-microsoft-com:office:word"
    private val anchorIdentity = QName("http://schemas.microsoft.com/office/word/2010/wordml", "anchorId")
    private val footerPath = Regex("word/footer[1-9][0-9]?[.]xml")
    private val identity = Regex("[A-Za-z_][A-Za-z0-9_.-]{0,127}")
    private val styleKeys = setOf("position", "margin-left", "margin-top", "width", "height", "z-index",
        "mso-position-horizontal-relative", "mso-position-vertical-relative", "v-text-anchor")

    private data class Geometry(val width: Float, val height: Float, val bodyBottom: Float)

    fun normalize(parts: Map<String, XmlElement>): Map<XmlElement, PdfDrawingOrder> {
        val sections = parts["word/document.xml"]?.descendants()?.filter { it.name == QName(word, "sectPr") }?.toList().orEmpty()
        if (sections.size !in 1..32) return emptyMap()
        val bounds = sections.map { geometry(it) ?: return emptyMap() }
        val ordered = mutableMapOf<XmlElement, PdfDrawingOrder>()
        for ((path, footer) in parts) {
            context.checkActive()
            if (!footerPath.matches(path) || footer.name != QName(word, "ftr")) continue
            val drawings = footer.descendants().filter { it.name in setOf(QName(word, "pict"), QName(word, "drawing")) }.toList()
            val picture = drawings.singleOrNull()?.takeIf { it.name == QName(word, "pict") } ?: continue
            val (rectangle, order) = rectangle(picture, bounds) ?: continue
            picture.children.removeAll(picture.elements().toSet())
            picture.children.add(rectangle)
            ordered[picture] = order
        }
        return ordered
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
        val entries = shape.attribute("", "style")?.split(';')?.filter { it.isNotBlank() } ?: return null
        val css = entries.associate { it.substringBefore(':').trim() to it.substringAfter(':', "").trim() }
        if (css.keys != styleKeys || css.size != entries.size || css["position"] != "absolute" ||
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

        val style = (css - "z-index" + ("margin-left" to "0pt")).entries.joinToString(";") { (k, v) -> "$k:$v" }
        val ordinary = XmlElement(QName(vml, "rect", "v"), linkedMapOf(QName("style") to style,
            QName("filled") to "f", QName("stroked") to "f")).also {
            it.sourceLine = shape.sourceLine
            it.sourceColumn = shape.sourceColumn
        }
        ordinary.children += XmlElement(QName(vml, "textbox", "v"), linkedMapOf(QName("inset") to "7.2pt,0pt,7.2pt,0pt")).also {
            it.children += textbox.children
        }
        return ordinary to PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, zIndex)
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
