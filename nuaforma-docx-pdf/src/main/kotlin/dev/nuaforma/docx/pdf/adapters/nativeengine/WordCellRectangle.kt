package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfCellRectangle
import dev.nuaforma.pdf.PdfDrawingLayer

/** Fixed, unwrapped DrawingML rectangles inside a table's cell content. */
internal object WordCellRectangle {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private const val wp14 = "http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing"
    private const val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val wps = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"

    fun drawingFrom(run: XmlElement): XmlElement? {
        if (run.name.namespaceURI != word || run.name.localPart != "r" || run.attributes.isNotEmpty() || run.hasText()) return null
        val drawingNode = run.child(word, "drawing") ?: return null
        val other = run.elements().filter { it !== drawingNode }
        val properties = other.singleOrNull()
        // Word writes noProof beside the drawing. Authoring normalization leaves an empty rPr.
        if (other.isNotEmpty() && (properties == null || properties.name.namespaceURI != word ||
                properties.name.localPart != "rPr" || !properties.isEmpty())) return null
        val shape = drawingNode.child(wp, "anchor")?.child(drawing, "graphic")?.child(drawing, "graphicData")?.child(wps, "wsp")
            ?: return null
        return drawingNode.takeIf {
            shape.child(wps, "txbx") == null && shape.child(wps, "spPr")?.child(drawing, "prstGeom")?.attribute("", "prst") == "rect"
        }
    }

    fun read(drawingNode: XmlElement, theme: XmlElement?, colors: WordThemeColors, reject: (XmlElement, String) -> Nothing): PdfCellRectangle {
        fun one(parent: XmlElement, namespace: String, local: String) = parent.child(namespace, local)
            ?: reject(parent, "Missing or duplicate table-cell rectangle $local")

        if (drawingNode.attributes.isNotEmpty() || drawingNode.hasText() || drawingNode.elements().size != 1)
            reject(drawingNode, "Expected one table-cell rectangle drawing")
        val anchor = one(drawingNode, wp, "anchor")
        val order = WordDrawingOrder.read(anchor, reject = reject)
        val anchorProperties = setOf("simplePos", "positionH", "positionV", "extent", "effectExtent", "wrapNone", "docPr", "cNvGraphicFramePr")
        val relativeSizeNames = setOf("sizeRelH", "sizeRelV")
        if (order.layer != PdfDrawingLayer.FOREGROUND || anchor.attribute("", "layoutInCell") !in setOf("1", "true") ||
            anchor.hasText() || anchor.elements().any { !(it.name.namespaceURI == wp && it.name.localPart in anchorProperties ||
                it.name.namespaceURI == wp14 && it.name.localPart in relativeSizeNames ||
                it.name.namespaceURI == drawing && it.name.localPart == "graphic") })
            reject(anchor, "Table-cell rectangles must be in-cell foreground objects without wrapping")
        if (!one(anchor, wp, "wrapNone").isEmpty()) reject(anchor, "Invalid unwrapped table-cell rectangle")
        val relativeSizes = anchor.elements().filter { it.name.namespaceURI == wp14 }
        if (relativeSizes.map { it.name }.toSet().size != relativeSizes.size) reject(anchor, "Duplicate table-cell rectangle relative size")
        for (size in relativeSizes) {
            if (WordAnchorMetadata.read(size) { message -> reject(size, message) } != null)
                reject(size, "Table-cell rectangles require fixed extents")
        }
        anchor.elements().filter { it.name.namespaceURI == wp && it.name.localPart == "effectExtent" }.let { effects ->
            if (effects.size > 1) reject(effects[1], "Duplicate table-cell rectangle effect extent")
            effects.singleOrNull()?.let { effect ->
                val inset = WordInlineImagePadding.read(effect, reject)
                if (maxOf(inset.left, inset.top, inset.right, inset.bottom) > 4f) reject(effect, "Table-cell rectangle effect extent is too large")
            }
        }
        val doc = one(anchor, wp, "docPr")
        if (doc.attributes.keys.any { it.namespaceURI.isNotEmpty() || it.localPart !in setOf("id", "name") } ||
            !doc.hasEmptyBody() || !one(anchor, wp, "cNvGraphicFramePr").isEmpty())
            reject(doc, "Table-cell rectangles require neutral drawing metadata")

        fun offset(axis: String, relativeTo: String): Float {
            val position = one(anchor, wp, axis)
            val value = one(position, wp, "posOffset")
            if (position.attributes.size != 1 || position.attribute("", "relativeFrom") != relativeTo ||
                position.hasText() || position.elements().size != 1 || value.attributes.isNotEmpty() || value.elements().isNotEmpty())
                reject(position, "Table-cell rectangles require explicit column and paragraph offsets")
            val emu = value.children.filterIsInstance<XmlText>().joinToString("") { it.text }.toLongOrNull()
                ?.takeIf { it in (if (axis == "positionH") -182_880_000L else 0L)..182_880_000L }
                ?: reject(value, "Invalid table-cell rectangle offset")
            return emu / 12_700f
        }

        val graphic = one(anchor, drawing, "graphic")
        val data = one(graphic, drawing, "graphicData")
        val shape = one(data, wps, "wsp")
        val shapeParts = setOf("cNvSpPr", "spPr", "style", "bodyPr")
        if (graphic.attributes.isNotEmpty() || graphic.hasText() || graphic.elements().size != 1 || data.attributes.size != 1 ||
            data.attribute("", "uri") != wps || data.hasText() || data.elements().size != 1 || shape.attributes.isNotEmpty() ||
            shape.hasText() || shape.elements().any { it.name.namespaceURI != wps || it.name.localPart !in shapeParts } ||
            !WordUnlabelledShape.isUnlabelledShape(shape, requireStyle = false))
            reject(shape, "Expected one unlabelled table-cell rectangle")
        val properties = one(shape, wps, "spPr")
        val passive = WordFramePaint.passivePaintMetadata(properties, reject)
        if (properties.attributes.isNotEmpty() || properties.hasText() || properties.elements().any { it !in passive &&
                (it.name.namespaceURI != drawing || it.name.localPart !in setOf("xfrm", "prstGeom", "solidFill", "noFill", "ln")) })
            reject(properties, "Unsupported table-cell rectangle paint or geometry")

        val extent = one(anchor, wp, "extent")
        val (width, height) = fixedWordRectangleSize(properties, extent, "table-cell rectangle", reject)
        if (properties.elements().count { it.name.namespaceURI == drawing && it.name.localPart in setOf("solidFill", "noFill") } != 1)
            reject(properties, "Table-cell rectangles require an explicit fill policy")
        val fill = WordFramePaint.cellFill(properties, colors, reject)
        val line = one(properties, drawing, "ln")
        val reference = shape.child(wps, "style")?.child(drawing, "lnRef")
        val border = WordFramePaint.cellOutline(line, reference, theme, colors, reject)
        if (fill == null && border == null) reject(properties, "An empty table-cell rectangle has no paint")

        return PdfCellRectangle(offset("positionH", "column"), offset("positionV", "paragraph"), width, height, fill, border)
    }

    private fun XmlElement.child(namespace: String, local: String): XmlElement? =
        elements().singleOrNull { it.name.namespaceURI == namespace && it.name.localPart == local }

    private fun XmlElement.hasText(): Boolean = children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }

    private fun XmlElement.hasEmptyBody(): Boolean = elements().isEmpty() && !hasText()

    private fun XmlElement.isEmpty(): Boolean = attributes.isEmpty() && hasEmptyBody()
}
