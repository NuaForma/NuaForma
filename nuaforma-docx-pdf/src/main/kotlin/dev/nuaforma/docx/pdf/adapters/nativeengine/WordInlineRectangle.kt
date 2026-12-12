package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfRectangleRun

/** Plain DrawingML rectangles laid out with the same advance and baseline as an inline object. */
internal object WordInlineRectangle {
    private const val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private const val wps = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
    private const val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"

    fun matches(node: XmlElement): Boolean {
        val shape = node.child(wp, "inline")?.child(drawing, "graphic")?.child(drawing, "graphicData")?.child(wps, "wsp")
            ?: return false
        return shape.child(wps, "txbx") == null && shape.child(wps, "spPr")?.child(drawing, "prstGeom")?.attribute("", "prst") == "rect"
    }

    fun read(node: XmlElement, theme: XmlElement?, colors: WordThemeColors, reject: (XmlElement, String) -> Nothing): PdfRectangleRun {
        fun one(parent: XmlElement, namespace: String, local: String) = parent.child(namespace, local)
            ?: reject(parent, "Missing or duplicate inline rectangle $local")

        val inline = one(node, wp, "inline")
        val allowed = setOf("extent", "effectExtent", "docPr", "cNvGraphicFramePr")
        if (inline.attributes.any { (key, value) -> key.namespaceURI.isNotEmpty() || key.localPart !in setOf("distT", "distB", "distL", "distR") || value != "0" } ||
            inline.hasText() || inline.elements().any { !(it.name.namespaceURI == wp && it.name.localPart in allowed ||
                it.name.namespaceURI == drawing && it.name.localPart == "graphic") })
            reject(inline, "Unsupported inline rectangle position or distances")
        val extent = one(inline, wp, "extent")
        val doc = one(inline, wp, "docPr")
        if (doc.attributes.keys.any { it.namespaceURI.isNotEmpty() || it.localPart !in setOf("id", "name") } ||
            doc.elements().isNotEmpty() || doc.hasText()) reject(doc, "Inline rectangles require neutral drawing metadata")
        val nonvisual = one(inline, wp, "cNvGraphicFramePr")
        if (!nonvisual.isEmpty()) reject(nonvisual, "Unsupported inline rectangle graphic metadata")
        val clearance = WordInlineImagePadding.inline(node, reject)
        if (maxOf(clearance.top, clearance.right, clearance.bottom, clearance.left) > 3f) reject(inline, "Unsupported inline rectangle outer clearance")

        val graphic = one(inline, drawing, "graphic")
        val data = one(graphic, drawing, "graphicData")
        if (graphic.attributes.isNotEmpty() || graphic.hasText() || graphic.elements().size != 1 || data.attributes.size != 1 ||
            data.attribute("", "uri") != wps || data.hasText() || data.elements().size != 1)
            reject(data, "Unsupported inline rectangle graphic content")
        val shape = one(data, wps, "wsp")
        if (shape.attributes.isNotEmpty() || shape.hasText() || shape.elements().size != 4 || !WordUnlabelledShape.isUnlabelledShape(shape))
            reject(shape, "Inline rectangles require an unlabelled fixed shape")
        val properties = one(shape, wps, "spPr")
        val passive = WordFramePaint.passivePaintMetadata(properties, reject)
        if (properties.attributes.isNotEmpty() || properties.hasText() || properties.elements().any { it !in passive &&
                (it.name.namespaceURI != drawing || it.name.localPart !in setOf("xfrm", "prstGeom", "noFill", "ln")) })
            reject(properties, "Unsupported inline rectangle paint or geometry")
        val paint = one(properties, drawing, "noFill")
        if (!paint.isEmpty()) reject(paint, "An inline rectangle must have explicit noFill")
        val (width, height) = fixedWordRectangleSize(properties, extent, "inline rectangle", reject)
        val outlines = properties.elements().filter { it.name.namespaceURI == drawing && it.name.localPart == "ln" }
        if (outlines.size > 1) reject(outlines[1], "Duplicate inline rectangle outline")
        val reference = one(one(shape, wps, "style"), drawing, "lnRef")
        val border = WordFramePaint.outline(reference, outlines.singleOrNull(), theme, colors, reject)
        if (width + clearance.left + clearance.right > 1000f || height + clearance.top + clearance.bottom > 1000f)
            reject(extent, "Inline rectangle exceeds the supported size")
        return PdfRectangleRun(width, height, border, clearance)
    }

    private fun XmlElement.child(namespace: String, local: String): XmlElement? =
        elements().singleOrNull { it.name.namespaceURI == namespace && it.name.localPart == local }

    private fun XmlElement.hasText(): Boolean = children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }

    private fun XmlElement.hasEmptyBody(): Boolean = elements().isEmpty() && !hasText()

    private fun XmlElement.isEmpty(): Boolean = attributes.isEmpty() && hasEmptyBody()
}

internal fun fixedWordRectangleSize(properties: XmlElement, extent: XmlElement, kind: String,
    reject: (XmlElement, String) -> Nothing): Pair<Float, Float> =
    fixedWordPresetSize(properties, extent, kind, "rect", reject)

internal fun fixedWordPresetSize(properties: XmlElement, extent: XmlElement, kind: String, preset: String,
    reject: (XmlElement, String) -> Nothing): Pair<Float, Float> {
    val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"
    fun one(parent: XmlElement, local: String) = parent.elements().singleOrNull { it.name.namespaceURI == drawing && it.name.localPart == local }
        ?: reject(parent, "Missing or duplicate $kind $local")
    fun hasText(node: XmlElement) = node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }
    fun emptyBody(node: XmlElement) = node.elements().isEmpty() && !hasText(node)

    val transform = one(properties, "xfrm")
    val origin = one(transform, "off")
    val size = one(transform, "ext")
    val savedEllipseRounding = preset == "ellipse" && listOf("cx", "cy").all { name ->
        val internal = size.attribute("", name)?.toLongOrNull() ?: return@all false
        val external = extent.attribute("", name)?.toLongOrNull() ?: return@all false
        internal in 1_270L..12_700_000L && external in internal..internal + 635
    }
    if (transform.attributes.keys.any { it.namespaceURI.isNotEmpty() || it.localPart != "rot" } ||
        transform.attribute("", "rot") !in setOf(null, "0") || transform.elements().size != 2 || hasText(transform) ||
        origin.attributes.size != 2 || origin.attribute("", "x") != "0" || origin.attribute("", "y") != "0" || !emptyBody(origin) ||
        !emptyBody(size) || !emptyBody(extent) || (size.attributes != extent.attributes && !savedEllipseRounding) ||
        size.attributes.size != 2 || extent.attributes.size != 2)
        reject(transform, "Unsupported $kind transformation")
    val geometry = one(properties, "prstGeom")
    val adjustment = one(geometry, "avLst")
    if (geometry.attributes.size != 1 || geometry.attribute("", "prst") != preset || hasText(geometry) || geometry.elements().size != 1 ||
        adjustment.attributes.isNotEmpty() || !emptyBody(adjustment)) {
        val shape = if (preset == "rect") "rectangle" else preset
        reject(geometry, "Expected the unadjusted $shape preset")
    }

    fun points(side: String): Float = (extent.attribute("", side)?.toLongOrNull()?.takeIf { it in 1_270L..12_700_000L }
        ?: reject(extent, "Invalid $kind size")) / 12_700f

    return points("cx") to points("cy")
}
