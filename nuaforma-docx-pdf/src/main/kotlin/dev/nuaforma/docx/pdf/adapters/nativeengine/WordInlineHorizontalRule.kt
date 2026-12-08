package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfHorizontalRuleRun
import dev.nuaforma.pdf.PdfLineStroke
import javax.xml.namespace.QName

/** Fixed inline connectors carry horizontal advance even though their saved height is zero. */
internal object WordInlineHorizontalRule {
    private const val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private const val a = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val wps = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"

    fun matches(drawing: XmlElement): Boolean = drawing.child(wp, "inline")?.child(a, "graphic")
        ?.child(a, "graphicData")?.child(wps, "wsp")?.child(wps, "spPr")?.child(a, "prstGeom")
        ?.attribute("", "prst") == "line"

    fun read(drawing: XmlElement, theme: XmlElement?, colors: WordThemeColors,
        reject: (XmlElement, String) -> Nothing): PdfHorizontalRuleRun {
        fun one(parent: XmlElement, namespace: String, local: String) = parent.child(namespace, local)
            ?: reject(parent, "Missing or duplicate inline rule $local")
        fun valid(node: XmlElement, condition: Boolean) {
            if (!condition || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(node, "Unsupported inline rule geometry or paint: ${node.name.localPart}")
        }
        fun empty(node: XmlElement) = node.elements().isEmpty() && node.children.filterIsInstance<XmlText>().none { it.text.isNotBlank() }

        val inline = one(drawing, wp, "inline")
        val graphic = one(inline, a, "graphic")
        val extent = one(inline, wp, "extent")
        val doc = one(inline, wp, "docPr")
        valid(drawing, drawing.elements().size == 1)
        valid(inline, inline.attributes.all { (key, value) ->
            key.namespaceURI.isEmpty() && key.localPart in setOf("distT", "distB", "distL", "distR") && value == "0"
        } && inline.elements().all { it === graphic || it.name.namespaceURI == wp &&
            it.name.localPart in setOf("extent", "effectExtent", "docPr", "cNvGraphicFramePr") } &&
            inline.elements().map { it.name }.toSet().size == inline.elements().size)
        valid(doc, doc.attributes.keys.all { it.namespaceURI.isEmpty() && it.localPart in setOf("id", "name", "descr", "title") } && empty(doc))
        inline.child(wp, "cNvGraphicFramePr")?.let { valid(it, it.attributes.isEmpty() && empty(it)) }
        val padding = WordInlineImagePadding.inline(drawing, reject)
        valid(inline, maxOf(padding.left, padding.top, padding.right, padding.bottom) == 0f)

        val data = one(graphic, a, "graphicData")
        val shape = one(data, wps, "wsp")
        val connector = one(shape, wps, "cNvCnPr")
        val properties = one(shape, wps, "spPr")
        val transform = one(properties, a, "xfrm")
        val offset = one(transform, a, "off")
        val size = one(transform, a, "ext")
        val preset = one(properties, a, "prstGeom")
        val adjust = one(preset, a, "avLst")
        val line = one(properties, a, "ln")
        val width = extent.attribute("", "cx")?.toLongOrNull()?.takeIf { it in 1_270L..12_700_000L }
            ?: reject(extent, "Invalid inline rule width")
        valid(graphic, graphic.attributes.isEmpty() && graphic.elements().size == 1)
        valid(data, data.attributes == mapOf(QName("uri") to wps) && data.elements().size == 1)
        valid(shape, shape.attributes.isEmpty() && shape.elements().all { it === connector || it === properties ||
            it.name in setOf(QName(wps, "style"), QName(wps, "bodyPr")) } && shape.elements().map { it.name }.toSet().size == shape.elements().size)
        valid(connector, connector.attributes.isEmpty() && empty(connector))
        shape.child(wps, "bodyPr")?.let { valid(it, it.attributes.isEmpty() && empty(it)) }
        valid(properties, properties.attributes.isEmpty() && properties.elements().size == 3)
        valid(transform, transform.attributes.isEmpty() && transform.elements().size == 2)
        valid(offset, offset.attributes == mapOf(QName("x") to "0", QName("y") to "0") && empty(offset))
        valid(extent, extent.attributes.size == 2 && extent.attribute("", "cy") == "0" && empty(extent))
        valid(size, size.attributes == extent.attributes && empty(size))
        valid(preset, preset.attributes == mapOf(QName("prst") to "line") && preset.elements().size == 1)
        valid(adjust, adjust.attributes.isEmpty() && empty(adjust))
        shape.child(wps, "style")?.let { style ->
            requireNeutralWordLineStyle(style, theme, reject)
        }
        valid(line, line.attributes.keys == setOf(QName("w")) && line.elements().singleOrNull()?.name == QName(a, "solidFill"))
        val border = WordFramePaint.stroke(line, colors, reject) ?: reject(line, "An inline rule requires a solid stroke")
        return PdfHorizontalRuleRun(width / 12_700f, PdfLineStroke(border.width, border.color))
    }

    private fun XmlElement.child(namespace: String, name: String): XmlElement? = elements().singleOrNull { it.name == QName(namespace, name) }
}

/** An explicit solid line may inherit only the neutral geometry of Word's first theme line. */
internal fun requireNeutralWordLineStyle(style: XmlElement, theme: XmlElement?, reject: (XmlElement, String) -> Nothing) {
    val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"
    fun XmlElement.child(local: String) = elements().singleOrNull { it.name == QName(drawing, local) }
    fun XmlElement.hasText() = children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }
    val indices = mapOf("lnRef" to "1", "fillRef" to "0", "effectRef" to "0", "fontRef" to "minor")
    val references = style.elements()
    if (style.attributes.isNotEmpty() || style.hasText() || references.map { it.name }.toSet().size != references.size ||
        references.any { ref ->
            val expected = indices[ref.name.localPart]
            val color = ref.child("schemeClr")
            expected == null || ref.name.namespaceURI != drawing || ref.attributes != mapOf(QName("idx") to expected) ||
                ref.elements().size != 1 || ref.hasText() || color == null || color.attributes != mapOf(QName("val") to
                if (ref.name.localPart == "fontRef") "tx1" else "accent1") || color.elements().isNotEmpty() || color.hasText()
        }) reject(style, "Unsupported line style reference")
    if (style.child("lnRef") == null) return
    val line = theme?.child("themeElements")?.child("fmtScheme")?.child("lnStyleLst")?.elements()?.firstOrNull()
    if (line?.name != QName(drawing, "ln") || line.attribute("", "cap") !in setOf(null, "flat") ||
        line.attribute("", "cmpd") !in setOf(null, "sng") || line.attribute("", "algn") !in setOf(null, "ctr") ||
        line.elements().any { it.name != QName(drawing, "solidFill") &&
            (it.name != QName(drawing, "prstDash") || it.attributes != mapOf(QName("val") to "solid") || it.elements().isNotEmpty()) })
        reject(style, "Unsupported inherited line stroke")
}
