package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName

/** Saved inline footer canvas with one framed textbox and an optional fully occluded rectangle. */
internal object WordFooterCanvas {
    const val namespace = "http://schemas.microsoft.com/office/word/2010/wordprocessingCanvas"
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val anchor = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private const val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val shape = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
    private val dimensions = setOf(QName("cx"), QName("cy"))
    private val coordinates = setOf(QName("x"), QName("y"))

    internal data class Canvas(val width: Float, val height: Float, val frame: WordHeaderDrawingGroup.Frame)

    private data class Rectangle(val left: Long, val top: Long, val width: Long, val height: Long) {
        val right get() = left + width
        val bottom get() = top + height

        fun contains(other: Rectangle): Boolean =
            left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom
    }

    fun matches(node: XmlElement): Boolean {
        if (node.name != QName(word, "drawing")) return false
        val data = node.child(anchor, "inline")?.child(drawing, "graphic")?.child(drawing, "graphicData") ?: return false
        if (data.attribute("", "uri") != namespace) return false
        val shapes = data.child(namespace, "wpc")?.elements()?.filter { it.name == QName(shape, "wsp") } ?: return false
        return shapes.size in 1..2 && shapes.last().child(shape, "txbx") != null && shapes.all {
            it.child(shape, "spPr")?.child(drawing, "prstGeom")?.attribute("", "prst") == "rect"
        }
    }

    fun read(node: XmlElement, theme: WordThemeColors, reject: (XmlElement, String) -> Nothing): Canvas {
        fun require(node: XmlElement, test: Boolean) {
            if (!test || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(node, "Unsupported inline footer canvas geometry or paint")
        }

        fun child(node: XmlElement, ns: String, local: String) =
            node.child(ns, local) ?: reject(node, "Missing or duplicate footer canvas property: $local")

        fun number(node: XmlElement, name: String, least: Long = 0L): Long =
            node.attribute("", name)?.toLongOrNull()?.takeIf { it in least..182_880_000L }
                ?: reject(node, "Invalid footer canvas coordinate")

        fun blankLeaf(node: XmlElement): Boolean =
            node.attributes.isEmpty() && node.elements().isEmpty() && node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }

        fun noPaint(node: XmlElement): Boolean =
            node.attributes.isEmpty() && node.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                node.elements().singleOrNull()?.let { it.name == QName(drawing, "noFill") && blankLeaf(it) } == true

        fun properties(item: XmlElement) = child(item, shape, "spPr")

        fun rectangle(item: XmlElement): Rectangle {
            val paint = properties(item)
            val preset = child(paint, drawing, "prstGeom")
            val adjust = child(preset, drawing, "avLst")
            require(preset, preset.attributes == mapOf(QName("prst") to "rect") &&
                preset.elements() == listOf(adjust) && blankLeaf(adjust))
            val transform = child(paint, drawing, "xfrm")
            val origin = child(transform, drawing, "off")
            val extent = child(transform, drawing, "ext")
            require(transform, transform.attributes.isEmpty() && transform.elements() == listOf(origin, extent))
            require(origin, origin.attributes.keys == coordinates && origin.elements().isEmpty())
            require(extent, extent.attributes.keys == dimensions && extent.elements().isEmpty())
            return Rectangle(number(origin, "x"), number(origin, "y"), number(extent, "cx", 1), number(extent, "cy", 1))
        }

        val inline = child(node, anchor, "inline")
        require(node, node.attributes.isEmpty() && node.elements() == listOf(inline))
        require(inline, inline.attributes.all { (key, value) ->
            key.namespaceURI.isEmpty() && key.localPart in setOf("distT", "distR", "distB", "distL") && value == "0" ||
                key.namespaceURI == "http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing" &&
                    key.localPart in setOf("anchorId", "editId") && value.matches(Regex("[0-9A-Fa-f]{8}"))
        } && inline.elements().map { it.name }.distinct().size == inline.elements().size &&
            inline.elements().all { it.name == QName(drawing, "graphic") || it.name.namespaceURI == anchor &&
                it.name.localPart in setOf("extent", "effectExtent", "docPr", "cNvGraphicFramePr") })
        val extent = child(inline, anchor, "extent")
        require(extent, extent.attributes.keys == dimensions && extent.elements().isEmpty())
        val bounds = Rectangle(0L, 0L, number(extent, "cx", 1), number(extent, "cy", 1))
        inline.child(anchor, "effectExtent")?.let { effect ->
            require(effect, effect.attributes == listOf("l", "t", "r", "b").associate { QName(it) to "0" } && effect.elements().isEmpty())
        }
        inline.child(anchor, "docPr")?.let { identity ->
            require(identity, identity.elements().isEmpty() && identity.attributes.keys.all {
                it.namespaceURI.isEmpty() && it.localPart in setOf("id", "name", "descr", "title")
            })
        }
        inline.child(anchor, "cNvGraphicFramePr")?.let { flags ->
            require(flags, flags.attributes.isEmpty() && (flags.elements().isEmpty() || flags.elements().singleOrNull()?.let {
                it.name == QName(drawing, "graphicFrameLocks") && it.attributes.keys == setOf(QName("noChangeAspect")) &&
                    it.attribute("", "noChangeAspect") in setOf("0", "1", "false", "true") && it.elements().isEmpty()
            } == true))
        }
        val graphic = child(inline, drawing, "graphic")
        val data = child(graphic, drawing, "graphicData")
        val canvas = child(data, namespace, "wpc")
        require(graphic, graphic.attributes.isEmpty() && graphic.elements() == listOf(data))
        require(data, data.attributes == mapOf(QName("uri") to namespace) && data.elements() == listOf(canvas))
        val background = child(canvas, namespace, "bg")
        val outline = child(canvas, namespace, "whole")
        val members = canvas.elements().filter { it.name == QName(shape, "wsp") }
        require(canvas, canvas.attributes.isEmpty() && members.size in 1..2 &&
            canvas.elements() == listOf(background, outline) + members && noPaint(background) &&
            outline.attributes.isEmpty() && outline.elements().singleOrNull()?.let { it.name == QName(drawing, "ln") && noPaint(it) } == true)
        val top = members.last()
        val topBounds = rectangle(top)
        require(top, bounds.contains(topBounds))
        fun points(value: Long) = (value / 12_700.0).toFloat()
        val frame = WordHeaderDrawingGroup.readFrame(top, properties(top), points(topBounds.left), points(topBounds.top),
            points(topBounds.width), points(topBounds.height), theme, anchored = true, reject = reject, allowShapeText = true)
        members.dropLast(1).singleOrNull()?.let { underneath ->
            val paint = properties(underneath)
            val body = child(underneath, shape, "bodyPr")
            val flags = child(underneath, shape, "cNvSpPr")
            if (frame.fill == null || !topBounds.contains(rectangle(underneath)))
                reject(underneath, "A lower footer canvas rectangle must be fully covered by the opaque textbox")
            require(underneath, underneath.attributes.isEmpty() && underneath.elements().map { it.name } ==
                    listOf("cNvPr", "cNvSpPr", "spPr", "bodyPr").map { QName(shape, it) } &&
                flags.attributes.isEmpty() && (flags.elements().isEmpty() ||
                    flags.elements().singleOrNull()?.let { lock ->
                        lock.name == QName(drawing, "spLocks") && lock.attributes.keys == setOf(QName("noChangeArrowheads")) &&
                            lock.attribute("", "noChangeArrowheads") in setOf("0", "1", "false", "true") && lock.children.isEmpty()
                    } == true) &&
                body.elements().singleOrNull()?.let { it.name == QName(drawing, "noAutofit") && blankLeaf(it) } == true)
            val identity = child(underneath, shape, "cNvPr")
            require(identity, identity.elements().isEmpty() && identity.attributes.keys.all {
                it.namespaceURI.isEmpty() && it.localPart in setOf("id", "name", "descr", "title")
            })
            val line = child(paint, drawing, "ln")
            val inactive = WordFramePaint.passivePaintMetadata(paint, reject)
            val automaticPaint = paint.attributes.isEmpty() || paint.attributes == mapOf(QName("bwMode") to "auto")
            require(paint, automaticPaint && noPaint(line) &&
                paint.elements().all { it.name.namespaceURI == drawing && it.name.localPart in setOf("xfrm", "prstGeom", "solidFill", "ln", "extLst") } &&
                paint.elements().map { it.name }.distinct().size == paint.elements().size &&
                paint.child(drawing, "extLst")?.let { it in inactive } != false)
            WordFramePaint.fill(paint, theme, reject)
        }
        omitEmptyFontHints(frame.content)
        return Canvas(points(bounds.width), points(bounds.height), frame)
    }

    private fun omitEmptyFontHints(content: XmlElement) {
        for (paragraph in content.elements()) {
            val properties = paragraph.child(word, "pPr") ?: continue
            if (paragraph.elements() != listOf(properties) ||
                paragraph.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) continue
            val mark = properties.child(word, "rPr") ?: continue
            val hint = mark.child(word, "rFonts") ?: continue
            if (hint.attributes == mapOf(QName(word, "hint") to "cs") && hint.children.isEmpty() &&
                mark.elements() == listOf(hint)) mark.children.remove(hint)
        }
    }

    private fun XmlElement.child(namespace: String, local: String): XmlElement? =
        elements().singleOrNull { it.name == QName(namespace, local) }
}
