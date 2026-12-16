package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.*
import javax.xml.namespace.QName

/** Fixed, unwrapped DrawingML arrows painted above their owning paragraph or table cell. */
internal object WordCellArrow {
    private const val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private const val wp14 = "http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing"
    private const val a = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val wps = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"

    fun matches(drawing: XmlElement): Boolean = preset(drawing) == "rightArrow"

    fun matchesBody(drawing: XmlElement): Boolean = preset(drawing) == "downArrow"

    private fun preset(drawing: XmlElement): String? = drawing.child(wp, "anchor")?.child(a, "graphic")?.child(a, "graphicData")
        ?.child(wps, "wsp")?.child(wps, "spPr")?.child(a, "prstGeom")?.attribute("", "prst")

    fun read(drawing: XmlElement, theme: XmlElement?, colors: WordThemeColors, reject: (XmlElement, String) -> Nothing): PdfCellPath =
        readPath(drawing, "rightArrow", theme, colors, reject)

    fun readBody(drawing: XmlElement, page: PdfPage, owner: String, placeholder: PdfTextStyle, theme: XmlElement?,
                 colors: WordThemeColors, reject: (XmlElement, String) -> Nothing): PdfTextBox {
        val arrow = readPath(drawing, "downArrow", theme, colors, reject)
        val left = page.margins.left + arrow.left
        if (left < 0f || arrow.top < 0f || left + arrow.width > page.width + .001f ||
            arrow.top + arrow.height > page.height)
            reject(drawing, "A body arrow requires bounded physical geometry")
        val blank = PdfParagraph(listOf(PdfTextRun(" ", placeholder.copy(size = 1f))), 0f, 0f,
            PdfParagraphFormat(exactLineHeight = 3f))
        return PdfTextBox(left, arrow.top, arrow.width, arrow.height, listOf(blank), PdfBoxAnchor.PARAGRAPH,
            padding = PdfMargins(0f, 0f, 0f, 0f), fill = arrow.fill, border = arrow.border)
            .withBackgroundPath(arrow.path).withDrawingOrder(arrow.drawingOrder).withAnchorParagraph(owner)
    }

    private fun readPath(drawing: XmlElement, preset: String, theme: XmlElement?, colors: WordThemeColors,
                         reject: (XmlElement, String) -> Nothing): PdfCellPath {
        fun valid(node: XmlElement, condition: Boolean, reason: String) {
            if (!condition || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) reject(node, reason)
        }
        fun XmlElement.requireChild(namespace: String, local: String) = child(namespace, local)
            ?: reject(this, "Missing or duplicate floating cell arrow property: $local")
        fun open(node: XmlElement, vararg names: Pair<String, String>) = valid(node,
            node.elements().all { child -> names.any { child.name == QName(it.first, it.second) } } &&
                node.elements().map { it.name }.distinct().size == node.elements().size, "Unsupported floating cell arrow children")
        fun empty(node: XmlElement) = valid(node, node.attributes.isEmpty() && node.elements().isEmpty(), "Unsupported floating cell arrow metadata")

        val anchor = drawing.requireChild(wp, "anchor")
        val order = WordDrawingOrder.read(anchor, reject = reject)
        open(drawing, wp to "anchor")
        open(anchor, wp to "simplePos", wp to "positionH", wp to "positionV", wp to "extent", wp to "effectExtent",
            wp to "wrapNone", wp to "docPr", wp to "cNvGraphicFramePr", a to "graphic", wp14 to "sizeRelH", wp14 to "sizeRelV")
        valid(anchor, drawing.attributes.isEmpty() && anchor.attribute("", "layoutInCell") in setOf("1", "true") &&
            order.layer == PdfDrawingLayer.FOREGROUND, "A floating cell arrow requires an unwrapped foreground cell anchor")
        empty(anchor.requireChild(wp, "wrapNone"))
        anchor.child(wp, "cNvGraphicFramePr")?.let(::empty)
        anchor.elements().filter { it.name.namespaceURI == wp14 }.forEach { size ->
            valid(size, WordAnchorMetadata.read(size) { message -> reject(size, message) } == null,
                "Relative sizing of floating cell arrows is not qualified")
        }
        val doc = anchor.requireChild(wp, "docPr")
        valid(doc, doc.elements().isEmpty() && doc.attributes.keys.all { it.namespaceURI.isEmpty() && it.localPart in setOf("id", "name", "descr", "title") },
            "Unsupported floating cell arrow drawing metadata")
        anchor.child(wp, "effectExtent")?.let { extent -> WordInlineImagePadding.read(extent, reject) }
        fun offset(property: String, expected: String): Float {
            val position = anchor.requireChild(wp, property)
            open(position, wp to "posOffset")
            valid(position, position.attributes == mapOf(QName("relativeFrom") to expected), "Unsupported floating cell arrow reference area")
            val value = position.requireChild(wp, "posOffset")
            if (value.attributes.isNotEmpty() || value.elements().isNotEmpty()) reject(value, "Invalid floating cell arrow offset")
            val emu = value.children.filterIsInstance<XmlText>().joinToString("") { it.text }.toLongOrNull()
                ?.takeIf { it in -182_880_000L..182_880_000L } ?: reject(value, "Invalid floating cell arrow offset")
            return emu / 12_700f
        }
        val left = offset("positionH", "column")
        val top = offset("positionV", "paragraph")
        val extent = anchor.requireChild(wp, "extent")
        valid(extent, extent.attributes.keys == setOf(QName("cx"), QName("cy")) && extent.elements().isEmpty(), "Invalid floating cell arrow extent")
        fun dimension(local: String) = (extent.attribute("", local)?.toLongOrNull()?.takeIf { it in 1_270..12_573_000 }
            ?: reject(extent, "Invalid floating cell arrow size")) / 12_700f
        val width = dimension("cx")
        val height = dimension("cy")
        if (preset == "downArrow") valid(extent, width <= 24f && height <= 24f,
            "Only small fixed body arrows are qualified")

        val graphic = anchor.requireChild(a, "graphic")
        val data = graphic.requireChild(a, "graphicData")
        val shape = data.requireChild(wps, "wsp")
        open(graphic, a to "graphicData")
        open(data, wps to "wsp")
        open(shape, wps to "cNvSpPr", wps to "spPr", wps to "style", wps to "bodyPr")
        valid(data, graphic.attributes.isEmpty() && data.attributes == mapOf(QName("uri") to wps) && shape.attributes.isEmpty(),
            "Invalid floating cell arrow container")
        empty(shape.requireChild(wps, "cNvSpPr"))
        val body = shape.requireChild(wps, "bodyPr")
        open(body, a to "prstTxWarp", a to "noAutofit")
        body.child(a, "noAutofit")?.let(::empty)
        body.child(a, "prstTxWarp")?.let { warp ->
            open(warp, a to "avLst")
            valid(warp, warp.attributes == mapOf(QName("prst") to "textNoShape"), "Unexpected shape text settings on a cell arrow")
            warp.child(a, "avLst")?.let(::empty)
        }
        val properties = shape.requireChild(wps, "spPr")
        open(properties, a to "xfrm", a to "prstGeom", a to "solidFill", a to "noFill", a to "ln", a to "effectLst")
        valid(properties, properties.attributes.isEmpty(), "Unsupported floating cell arrow properties")
        properties.child(a, "effectLst")?.let(::empty)
        val geometry = properties.requireChild(a, "prstGeom")
        open(geometry, a to "avLst")
        valid(geometry, geometry.attributes == mapOf(QName("prst") to preset), "Unsupported floating cell arrow preset")
        empty(geometry.requireChild(a, "avLst"))
        val transform = properties.requireChild(a, "xfrm")
        open(transform, a to "off", a to "ext")
        val origin = transform.requireChild(a, "off")
        val size = transform.requireChild(a, "ext")
        val rotation = transform.attribute("", "rot") ?: "0"
        valid(transform, transform.attributes.keys.all { it == QName("rot") } && rotation in setOf("0", "5400000", "10800000", "16200000") &&
            origin.attributes == mapOf(QName("x") to "0", QName("y") to "0") && size.attributes == extent.attributes &&
            origin.children.isEmpty() && size.children.isEmpty(), "Floating cell arrows require a quarter-turn without scaling")

        val style = shape.child(wps, "style")
        val fillReference = style?.child(a, "fillRef")
        val lineReference = style?.child(a, "lnRef")
        if (style != null) validateStyle(style, reject)
        val fill = if (properties.child(a, "solidFill") != null || properties.child(a, "noFill") != null)
            WordFramePaint.cellFill(properties, colors, reject) else fillReference?.let { themeFill(it, theme, colors, reject) }
        val stroke = properties.child(a, "ln")?.let { line ->
            WordFramePaint.cellArrowOutline(line, lineReference, theme, colors, reject)
        }
            ?: lineReference?.takeIf { properties.child(a, "ln") == null }?.let { WordFramePaint.outline(it, null, theme, colors, reject) }
        if (fill == null && stroke == null) reject(properties, "A floating cell arrow requires visible paint")
        val padding = (stroke?.width ?: 0f) * 2.5f
        if (padding > 5f) reject(properties, "Floating cell arrow outline exceeds the qualified width")
        return path(left, top, width, height, rotation, padding, fill, stroke, order, preset == "downArrow")
    }

    private fun validateStyle(style: XmlElement, reject: (XmlElement, String) -> Nothing) {
        val entries = style.elements()
        if (style.attributes.isNotEmpty() || hasText(style) || entries.map { it.name }.toSet() !=
            setOf(QName(a, "fillRef"), QName(a, "lnRef"), QName(a, "effectRef"), QName(a, "fontRef")) || entries.size != 4)
            reject(style, "Unsupported floating cell arrow theme style")
        for (reference in entries) {
            val index = when (reference.name.localPart) {
                "effectRef" -> setOf("0")
                "fontRef" -> setOf("minor", "major")
                else -> setOf("0", "1", "2", "3")
            }
            val color = reference.child(a, "schemeClr")
            val outlined = color != null && reference.name.localPart == "lnRef" && reference.attribute("", "idx") in setOf("1", "2", "3") &&
                WordFramePaint.qualifiedOutlineReference(color) && color.elements().none(::hasText)
            val plain = color != null && color.attributes.keys == setOf(QName("val")) && color.children.isEmpty() &&
                WordThemeColors.drawingSlot(color.attribute("", "val").orEmpty()) != null
            if (reference.attributes.keys != setOf(QName("idx")) || reference.attribute("", "idx") !in index || hasText(reference) ||
                reference.elements().size != 1 || !plain && !outlined)
                reject(reference, "Unsupported floating cell arrow theme reference")
        }
    }

    private fun themeFill(reference: XmlElement, theme: XmlElement?, colors: WordThemeColors,
                          reject: (XmlElement, String) -> Nothing): PdfColor? {
        val index = requireNotNull(reference.attribute("", "idx")).toInt()
        if (index == 0) return null
        val fill = theme?.child(a, "themeElements")?.child(a, "fmtScheme")?.child(a, "fillStyleLst")?.elements()?.getOrNull(index - 1)
            ?: reject(reference, "Floating cell arrow theme fill is unavailable")
        val placeholder = fill.child(a, "schemeClr")
        if (fill.name != QName(a, "solidFill") || hasText(fill) || fill.attributes.isNotEmpty() || fill.elements().size != 1 ||
            placeholder == null || placeholder.attributes != mapOf(QName("val") to "phClr") || placeholder.children.isNotEmpty())
            reject(reference, "Floating cell arrows require a solid theme fill")
        val color = requireNotNull(reference.child(a, "schemeClr"))
        return colors.drawingColor(color, requireNotNull(WordThemeColors.drawingSlot(color.attribute("", "val").orEmpty())), 100_000, 0)
    }

    private fun path(left: Float, top: Float, width: Float, height: Float, rotation: String, padding: Float,
                     fill: PdfColor?, stroke: PdfBorder?, order: PdfDrawingOrder, down: Boolean): PdfCellPath {
        val quarterTurn = rotation == "5400000" || rotation == "16200000"
        val rotatedWidth = if (quarterTurn) height else width
        val rotatedHeight = if (quarterTurn) width else height
        val neck = width - minOf(width, height) / 2f
        fun point(x: Float, y: Float): PdfPathPoint {
            val (rx, ry) = when (rotation) {
                "5400000" -> (height - y) to x
                "10800000" -> (width - x) to (height - y)
                "16200000" -> y to (width - x)
                else -> x to y
            }
            return PdfPathPoint(rx + padding, ry + padding)
        }
        val vertices = if (down) {
            val shoulder = height - minOf(width, height) / 2f
            listOf(point(width / 4f, 0f), point(3f * width / 4f, 0f), point(3f * width / 4f, shoulder),
                point(width, shoulder), point(width / 2f, height), point(0f, shoulder), point(width / 4f, shoulder))
        } else listOf(point(0f, height / 4f), point(neck, height / 4f), point(neck, 0f), point(width, height / 2f),
            point(neck, height), point(neck, 3f * height / 4f), point(0f, 3f * height / 4f))
        return PdfCellPath(left + (width - rotatedWidth) / 2f - padding, top + (height - rotatedHeight) / 2f - padding,
            rotatedWidth + 2f * padding, rotatedHeight + 2f * padding,
            PdfFillPath(vertices.first(), vertices.drop(1).map { PdfFillPathSegment.LineTo(it) }), fill, stroke, order)
    }

    private fun XmlElement.child(namespace: String, local: String): XmlElement? = elements().singleOrNull { it.name == QName(namespace, local) }

    private fun hasText(node: XmlElement): Boolean = node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }
}
