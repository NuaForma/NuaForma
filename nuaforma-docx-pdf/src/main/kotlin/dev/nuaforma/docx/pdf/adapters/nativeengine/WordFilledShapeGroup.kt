package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfDrawingOrder
import dev.nuaforma.pdf.PdfFillPath
import dev.nuaforma.pdf.PdfFillPathSegment
import dev.nuaforma.pdf.PdfFrameOutline
import dev.nuaforma.pdf.PdfMargins
import dev.nuaforma.pdf.PdfPathPoint
import javax.xml.namespace.QName

/** Fixed artwork consisting of a closed background path and one overlaid rectangular text frame. */
internal object WordFilledShapeGroup {
    private const val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private const val a = "http://schemas.openxmlformats.org/drawingml/2006/main"
    const val namespace = "http://schemas.microsoft.com/office/word/2010/wordprocessingGroup"
    private const val wpg = namespace
    private const val wsp = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    data class TextFrame(val left: Float, val top: Float, val width: Float, val height: Float, val padding: PdfMargins,
        val content: XmlElement)

    data class Group(val left: Float, val top: Float, val width: Float, val height: Float, val fill: PdfColor,
        val path: PdfFillPath, val text: TextFrame, val order: PdfDrawingOrder, val frameOutline: PdfFrameOutline?)

    private data class Point(val x: Long, val y: Long)

    fun matches(drawing: XmlElement): Boolean {
        val group = drawing.child(wp, "anchor")?.child(a, "graphic")?.child(a, "graphicData")?.child(wpg, "wgp")
            ?: return false
        val shapes = group.elements().filter { it.name == QName(wsp, "wsp") }
        return shapes.size == 2 && shapes[0].child(wsp, "spPr")?.child(a, "custGeom") != null &&
            shapes[1].child(wsp, "txbx") != null
    }

    fun matchesBody(drawing: XmlElement): Boolean {
        val anchor = drawing.child(wp, "anchor") ?: return false
        return matches(drawing) && anchor.child(wp, "wrapNone") != null &&
            listOf("positionH", "positionV").all { anchor.child(wp, it)?.attribute("", "relativeFrom") == "page" }
    }

    fun paragraphWrap(drawing: XmlElement): String? {
        val anchor = drawing.child(wp, "anchor") ?: return null
        if (!matches(drawing) || anchor.child(wp, "positionH")?.attribute("", "relativeFrom") != "page" ||
            anchor.child(wp, "positionV")?.attribute("", "relativeFrom") != "paragraph") return null
        return listOf("wrapNone", "wrapTopAndBottom").singleOrNull { anchor.child(wp, it) != null }
    }

    fun read(drawing: XmlElement, colors: WordThemeColors, pageRelative: Boolean = false,
             paragraphWrap: String? = null,
             reject: (XmlElement, String) -> Nothing): Group {
        val story = if (pageRelative) "body" else "footer"

        fun valid(node: XmlElement, condition: Boolean) {
            if (!condition || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(node, "Unsupported grouped $story geometry or paint: ${node.name.localPart}")
        }

        fun one(node: XmlElement, ns: String, local: String) = node.child(ns, local)
            ?: reject(node, "Missing or duplicate grouped $story $local")

        fun plain(node: XmlElement, allowed: Set<QName>, repeated: QName? = null) {
            val children = node.elements().map { it.name }
            valid(node, node.attributes.isEmpty() && children.size <= allowed.size + (if (repeated == null) 0 else 1) &&
                children.all { it in allowed } && children.count { it != repeated } == children.filterNot { it == repeated }.toSet().size)
        }
        fun names(ns: String, vararg local: String): Set<QName> = local.map { QName(ns, it) }.toSet()

        fun emptyEditingLock(node: XmlElement, name: String) {
            plain(node, names(a, name))
            node.child(a, name)?.let { plain(it, emptySet()) }
        }

        fun number(node: XmlElement, attr: String) = node.attribute("", attr)?.toLongOrNull()?.takeIf { it in -12_700_000..12_700_000 }
            ?: reject(node, "Invalid grouped $story coordinate")
        fun point(node: XmlElement, x: String, y: String): Point {
            valid(node, node.attributes.keys == setOf(QName(x), QName(y)) && node.elements().isEmpty())
            return Point(number(node, x), number(node, y))
        }
        fun fixedOffset(node: XmlElement, reference: String): Float {
            val saved = one(node, wp, "posOffset")
            valid(node, node.attributes == mapOf(QName("relativeFrom") to reference) && node.elements().size == 1)
            val amount = saved.children.filterIsInstance<XmlText>().joinToString("") { it.text }.trim().toLongOrNull()
            if (saved.attributes.isNotEmpty() || saved.elements().isNotEmpty() || amount == null || amount !in -12_700_000..12_700_000)
                reject(saved, "Invalid grouped $story offset")
            return amount / 12_700f
        }

        val anchor = one(drawing, wp, "anchor")
        valid(drawing, drawing.attributes.isEmpty() && drawing.elements().size == 1)
        WordDrawingOrder.validate(anchor, reject)
        val order = WordDrawingOrder.read(anchor, reject = reject)
        val wrap = paragraphWrap ?: "wrapNone"
        val anchorNames = names(wp, "simplePos", "positionH", "positionV", "extent", "effectExtent", wrap, "docPr", "cNvGraphicFramePr") +
            QName(a, "graphic")
        valid(anchor, anchor.elements().all { it.name in anchorNames } && anchor.elements().map { it.name }.toSet().size == anchor.elements().size &&
            anchor.attribute("", "simplePos") in setOf(null, "0", "false") &&
            anchor.attribute("", "layoutInCell") in setOf(null, "1", "true") && anchor.attribute("", "locked") in setOf(null, "0", "false"))
        plain(one(anchor, wp, wrap), emptySet())
        if (wrap == "wrapTopAndBottom") {
            valid(anchor, listOf("distT", "distB", "distL", "distR").all { anchor.attribute("", it) in setOf(null, "0") })
        }
        anchor.child(wp, "simplePos")?.let { valid(it, point(it, "x", "y") == Point(0, 0)) }
        anchor.child(wp, "effectExtent")?.let { effect ->
            val sides = setOf("l", "t", "r", "b")
            valid(effect, effect.attributes.keys == sides.map { QName(it) }.toSet() && effect.elements().isEmpty() &&
                sides.all { number(effect, it) in 0..12700 })
        }
        fun drawingProperties(node: XmlElement) = valid(node, node.elements().isEmpty() && node.attributes.keys.all {
            it.namespaceURI.isEmpty() && it.localPart in setOf("id", "name", "descr", "title")
        })
        drawingProperties(one(anchor, wp, "docPr"))
        anchor.child(wp, "cNvGraphicFramePr")?.let { emptyEditingLock(it, "graphicFrameLocks") }
        val left = fixedOffset(one(anchor, wp, "positionH"), if (pageRelative) "page" else "column")
        val top = fixedOffset(one(anchor, wp, "positionV"), if (pageRelative && paragraphWrap == null) "page" else "paragraph")
        val extent = point(one(anchor, wp, "extent"), "cx", "cy")
        valid(anchor, extent.x in 12700..12_700_000 && extent.y in 12700..1_524_000)
        val graphic = one(anchor, a, "graphic")
        plain(graphic, names(a, "graphicData"))
        val data = one(graphic, a, "graphicData")
        valid(data, data.attributes == mapOf(QName("uri") to wpg) && data.elements().size == 1)
        val group = one(data, wpg, "wgp")
        plain(group, names(wpg, "cNvPr", "cNvGrpSpPr", "grpSpPr") + QName(wsp, "wsp"), repeated = QName(wsp, "wsp"))
        group.child(wpg, "cNvPr")?.let(::drawingProperties)
        group.child(wpg, "cNvGrpSpPr")?.let { emptyEditingLock(it, "grpSpLocks") }
        val properties = one(group, wpg, "grpSpPr")
        plain(properties, names(a, "xfrm"))
        val groupTransform = one(properties, a, "xfrm")
        plain(groupTransform, names(a, "off", "ext", "chOff", "chExt"))
        valid(groupTransform, point(one(groupTransform, a, "off"), "x", "y") == Point(0, 0) &&
            (groupTransform.child(a, "chOff")?.let { point(it, "x", "y") } ?: Point(0, 0)) == Point(0, 0) &&
            point(one(groupTransform, a, "ext"), "cx", "cy") == extent)
        val childSize = point(one(groupTransform, a, "chExt"), "cx", "cy")
        valid(groupTransform, childSize.x > 0 && childSize.y > 0)
        fun x(value: Long) = (value.toDouble() * extent.x / childSize.x / 12700).toFloat()
        fun y(value: Long) = (value.toDouble() * extent.y / childSize.y / 12700).toFloat()

        val shapes = group.elements().filter { it.name == QName(wsp, "wsp") }
        valid(group, shapes.size == 2)
        val (backdrop, text) = shapes
        plain(backdrop, names(wsp, "cNvPr", "cNvSpPr", "spPr", "style", "bodyPr"))
        plain(text, names(wsp, "cNvPr", "cNvSpPr", "spPr", "txbx", "bodyPr"))
        for (shape in shapes) shape.child(wsp, "cNvPr")?.let(::drawingProperties)
        backdrop.child(wsp, "cNvSpPr")?.let { plain(it, emptySet()) }
        text.child(wsp, "cNvSpPr")?.let { valid(it, it.elements().isEmpty() &&
            it.attributes.keys == setOf(QName("txBox")) && it.attribute("", "txBox") in setOf("1", "true")) }
        val painted = one(backdrop, wsp, "spPr")
        plain(painted, names(a, "xfrm", "custGeom", "solidFill", "ln"))
        val fill = WordFramePaint.fill(painted, colors, reject) ?: reject(painted, "Grouped $story background requires a solid fill")
        val transparent = one(text, wsp, "spPr")
        plain(transparent, names(a, "xfrm", "prstGeom", "noFill", "ln"))
        val noFill = transparent.child(a, "noFill")
        // A body text box with no shape style has the same transparent fill as an explicit noFill.
        if (noFill != null || !pageRelative) plain(one(transparent, a, "noFill"), emptySet())
        val rectangle = one(transparent, a, "prstGeom")
        valid(rectangle, rectangle.attributes == mapOf(QName("prst") to "rect") && rectangle.elements().size <= 1 &&
            rectangle.elements().all { it.name == QName(a, "avLst") })
        rectangle.child(a, "avLst")?.let { plain(it, emptySet()) }
        painted.child(a, "ln")?.let { line ->
            valid(line, line.elements().size == 1 && WordFramePaint.stroke(line, colors, reject) == null)
        }
        val textBorder = transparent.child(a, "ln")?.let { line ->
            val border = WordFramePaint.stroke(line, colors, reject)
            valid(line, if (border == null) line.elements().size == 1 else paragraphWrap != null)
            border
        }
        backdrop.child(wsp, "style")?.let { style ->
            val indices = mapOf("lnRef" to "2", "fillRef" to "1", "effectRef" to "0", "fontRef" to "minor")
            plain(style, names(a, *indices.keys.toTypedArray()))
            valid(style, painted.child(a, "ln") != null && style.elements().map { it.name }.toSet().size == style.elements().size)
            for (reference in style.elements()) {
                val role = reference.name.localPart
                val color = one(reference, a, "schemeClr")
                valid(reference, reference.elements().size == 1 && reference.attributes == mapOf(QName("idx") to indices[role]))
                val shade = color.child(a, "shade")
                valid(color, color.attributes == mapOf(QName("val") to if (role == "fontRef") "lt1" else "accent1") &&
                    (color.elements().isEmpty() || role == "lnRef" && shade != null && color.elements().size == 1))
                shade?.let { valid(it, it.attributes == mapOf(QName("val") to "50000") && it.elements().isEmpty()) }
            }
        }
        fun transform(property: XmlElement, rotating: Boolean): Triple<Point, Point, Boolean> {
            val node = one(property, a, "xfrm")
            val halfTurn = node.attribute("", "rot") == "10800000"
            valid(node, node.elements().size == 2 && node.attributes.keys.all { it == QName("rot") } &&
                (node.attribute("", "rot") in setOf(null, "0") || rotating && halfTurn))
            val origin = point(one(node, a, "off"), "x", "y")
            val size = point(one(node, a, "ext"), "cx", "cy")
            valid(node, origin.x >= 0 && origin.y >= 0 && size.x > 0 && size.y > 0 &&
                origin.x + size.x <= childSize.x + 127 && origin.y + size.y <= childSize.y + 127)
            return Triple(origin, size, halfTurn)
        }
        val (paintOrigin, paintSize, halfTurn) = transform(painted, rotating = true)
        val (textOrigin, textSize) = transform(transparent, rotating = false)
        val frameOutline = textBorder?.let { border ->
            val result = PdfFrameOutline(x(textOrigin.x), y(textOrigin.y), x(textSize.x), y(textSize.y), border)
            val bleed = border.width / 2f
            val availableWidth = extent.x / 12700f - result.left - bleed
            val availableHeight = extent.y / 12700f - result.top - bleed
            valid(transparent, result.left >= bleed - .001f && result.top >= bleed - .001f &&
                availableWidth >= .1f && availableHeight >= .1f &&
                result.width <= availableWidth + .051f && result.height <= availableHeight + .051f)
            // The saved child stroke may extend past its group by one Word twip.
            result.copy(width = minOf(result.width, availableWidth), height = minOf(result.height, availableHeight))
        }
        val stackedPaint = frameOutline != null && !halfTurn && paintOrigin.x == 0L && paintOrigin.y > 0L &&
            kotlin.math.abs(paintOrigin.y - (textOrigin.y + textSize.y)) <= 12_700
        valid(painted, paintOrigin == Point(0, 0) || stackedPaint)
        val savedPath = WordClosedFillPath.read(one(painted, a, "custGeom"), x(paintSize.x), y(paintSize.y), halfTurn, reject)
        val path = if (stackedPaint) {
            val top = y(paintOrigin.y)
            fun translate(point: PdfPathPoint) = point.copy(y = point.y + top)
            PdfFillPath(translate(savedPath.start), savedPath.segments.map { segment ->
                when (segment) {
                    is PdfFillPathSegment.LineTo -> PdfFillPathSegment.LineTo(translate(segment.end))
                    is PdfFillPathSegment.CubicTo -> PdfFillPathSegment.CubicTo(
                        translate(segment.firstControl), translate(segment.secondControl), translate(segment.end))
                }
            })
        } else savedPath
        for (shape in shapes) {
            val body = one(shape, wsp, "bodyPr")
            if (body.elements().isEmpty()) plain(body, emptySet()) else {
                // The painted child has no text to rotate. Its saved text policy is editing metadata.
                WordFrameTextMetadata.validateFixed(body, unrotated = true, reject)
            }
        }
        val body = one(text, wsp, "bodyPr")
        WordFrameTextMetadata.validate(body, unrotated = true, reject)
        valid(body, body.attribute("", "rot") in setOf(null, "0") && body.attribute("", "vert") in setOf(null, "horz") &&
            body.attribute("", "wrap") in setOf(null, "square") && body.attribute("", "anchor") in setOf(null, "t"))
        fun inset(name: String, default: Long): Long {
            if (body.attribute("", name) == null) return default
            val saved = number(body, name)
            valid(body, saved in 0..254_000)
            return saved
        }
        val padding = PdfMargins(y(inset("tIns", 45720)), x(inset("rIns", 91440)), y(inset("bIns", 45720)), x(inset("lIns", 91440)))
        val textBox = one(text, wsp, "txbx")
        plain(textBox, names(word, "txbxContent"))
        val content = one(textBox, word, "txbxContent")
        valid(content, content.attributes.isEmpty() && content.elements().size in 1..4 && content.elements().all { it.name == QName(word, "p") })
        return Group(left, top, extent.x / 12700f, extent.y / 12700f, fill, path,
            TextFrame(x(textOrigin.x), y(textOrigin.y), x(textSize.x), y(textSize.y), padding, content), order, frameOutline)
    }

    private fun XmlElement.child(ns: String, name: String): XmlElement? = elements().singleOrNull { it.name == QName(ns, name) }
}
