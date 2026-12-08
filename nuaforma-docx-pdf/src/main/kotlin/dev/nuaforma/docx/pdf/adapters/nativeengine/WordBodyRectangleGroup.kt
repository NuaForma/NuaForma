package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.*
import javax.xml.namespace.QName

/** Fixed body artwork consisting of a row of independent painted rectangles. */
internal object WordBodyRectangleGroup {
    const val namespace = WordHeaderDrawingGroup.namespace
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private const val wp14 = "http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing"
    private const val a = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val wsp = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
    private val noPadding = PdfMargins(0f, 0f, 0f, 0f)

    private data class Point(val x: Long, val y: Long)
    private data class Rectangle(val left: Float, val width: Float, val fill: PdfColor?, val border: PdfBorder?)

    fun matches(drawing: XmlElement): Boolean {
        if (drawing.name != QName(word, "drawing")) return false
        val anchor = drawing.child(wp, "anchor") ?: return false
        if (anchor.child(wp, "wrapTopAndBottom") == null) return false
        val data = anchor.child(a, "graphic")?.child(a, "graphicData") ?: return false
        val group = data.child(namespace, "wgp") ?: return false
        val shapes = group.elements().filter { it.name == QName(wsp, "wsp") }
        return data.attribute("", "uri") == namespace && shapes.size in 2..32 && shapes.all { shape ->
            shape.child(wsp, "txbx") == null &&
                shape.child(wsp, "spPr")?.child(a, "prstGeom")?.attribute("", "prst") == "rect"
        }
    }

    fun read(drawing: XmlElement, page: PdfPage, colors: WordThemeColors, owner: String,
             reject: (XmlElement, String) -> Nothing): PdfTextBox = Reader(colors, reject).read(drawing, page, owner)

    private class Reader(private val colors: WordThemeColors, private val reject: (XmlElement, String) -> Nothing) {
        fun read(drawing: XmlElement, page: PdfPage, owner: String): PdfTextBox {
            only(drawing, names(wp, "anchor"))
            val anchor = one(drawing, wp, "anchor")
            val order = WordDrawingOrder.read(anchor, reject = reject)
            val anchorNames = names(wp, "simplePos", "positionH", "positionV", "extent", "effectExtent", "wrapTopAndBottom",
                "docPr", "cNvGraphicFramePr") + names(wp14, "sizeRelH", "sizeRelV") + QName(a, "graphic")
            val anchorChildren = anchor.elements()
            check(anchor, anchorChildren.all { it.name in anchorNames } && anchorChildren.map { it.name }.toSet().size == anchorChildren.size &&
                anchor.attribute("", "simplePos") in setOf("0", "false") && anchor.attribute("", "locked") in setOf("0", "false") &&
                order.layer == PdfDrawingLayer.FOREGROUND)
            only(one(anchor, wp, "wrapTopAndBottom"), emptySet())
            metadata(one(anchor, wp, "docPr"))
            anchor.child(wp, "cNvGraphicFramePr")?.let { editingLock(it, "graphicFrameLocks", setOf("noChangeAspect")) }
            val left = page.margins.left + offset(one(anchor, wp, "positionH"), "column")
            val top = offset(one(anchor, wp, "positionV"), "paragraph")
            val extent = point(one(anchor, wp, "extent"), "cx", "cy")
            val effect = anchor.child(wp, "effectExtent")?.let { WordInlineImagePadding.read(it, reject) } ?: noPadding
            check(anchor, extent.x in 12700..12_700_000 && extent.y in 12700..1_524_000 &&
                listOf(effect.left, effect.right, effect.top, effect.bottom).all { it <= 4f } && top >= effect.top)

            val graphic = one(anchor, a, "graphic")
            only(graphic, names(a, "graphicData"))
            val data = one(graphic, a, "graphicData")
            check(data, data.attributes == mapOf(QName("uri") to namespace) && data.elements().size == 1)
            val group = one(data, namespace, "wgp")
            val shapeName = QName(wsp, "wsp")
            only(group, names(namespace, "cNvGrpSpPr", "grpSpPr") + shapeName, repeated = shapeName)
            group.child(namespace, "cNvGrpSpPr")?.let { editingLock(it, "grpSpLocks", setOf("noUngrp", "noChangeAspect", "noMove", "noResize")) }
            val properties = one(group, namespace, "grpSpPr")
            only(properties, names(a, "xfrm"), blackAndWhiteDefault = true)
            val transform = one(properties, a, "xfrm")
            only(transform, names(a, "off", "ext", "chOff", "chExt"))
            check(transform, point(one(transform, a, "off"), "x", "y") == Point(0, 0) &&
                point(one(transform, a, "ext"), "cx", "cy") == extent)
            val origin = point(one(transform, a, "chOff"), "x", "y")
            val size = point(one(transform, a, "chExt"), "cx", "cy")
            check(transform, size.x > 0 && size.y > 0)
            val shapes = group.elements().filter { it.name == shapeName }
            check(group, shapes.size in 2..32)
            val width = extent.x / 12_700f
            val height = extent.y / 12_700f
            val rectangles = shapes.map { shape -> rectangle(shape, origin, size, width, effect.left) }.sortedBy { it.left }
            val frameWidth = width + effect.left + effect.right
            val runs = rectangleRuns(rectangles, frameWidth, height, effect, group)
            val paragraph = PdfParagraph(runs, 0f, 0f,
                PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing())).withExplicitLineBreaksOnly(true)
            fun distance(name: String): Float = if (anchor.attribute("", name) == null) 0f else coordinate(anchor, name) / 12_700f
            val wrap = PdfMargins(distance("distT"), 0f, distance("distB"), 0f)
            return PdfTextBox(left - effect.left, top - effect.top, frameWidth, height + effect.top + effect.bottom,
                listOf(paragraph), padding = noPadding, wrap = PdfBoxWrap.TOP_BOTTOM)
                .withWrapPadding(wrap).withAnchorParagraph(owner).withDrawingOrder(order)
        }

        private fun rectangle(shape: XmlElement, origin: Point, size: Point, width: Float, leftEffect: Float): Rectangle {
            only(shape, names(wsp, "cNvPr", "cNvSpPr", "spPr", "bodyPr"))
            shape.child(wsp, "cNvPr")?.let(::metadata)
            shape.child(wsp, "cNvSpPr")?.let { editingLock(it, "spLocks", setOf("noChangeArrowheads", "noChangeShapeType")) }
            shape.child(wsp, "bodyPr")?.let { body ->
                check(body, body.attributes.all { (key, value) -> key.namespaceURI.isEmpty() && when (key.localPart) {
                    "rot" -> value == "0"
                    "anchorCtr" -> value in setOf("0", "false")
                    "vert" -> value == "horz"
                    "wrap" -> value in setOf("square", "none")
                    "anchor" -> value == "t"
                    "upright" -> value in setOf("0", "1", "false", "true")
                    "lIns", "tIns", "rIns", "bIns" -> (value.toIntOrNull() ?: -1) in 0..914_400
                    else -> false
                } } && body.elements().size <= 1)
                body.elements().singleOrNull()?.let { inactive ->
                    check(inactive, inactive.name == QName(a, "noAutofit") && inactive.attributes.isEmpty() && inactive.elements().isEmpty())
                }
            }
            val paint = one(shape, wsp, "spPr")
            only(paint, names(a, "xfrm", "prstGeom", "solidFill", "noFill", "ln"), blackAndWhiteDefault = true)
            val shapeTransform = one(paint, a, "xfrm")
            only(shapeTransform, names(a, "off", "ext"))
            val shapeOrigin = point(one(shapeTransform, a, "off"), "x", "y")
            val shapeSize = point(one(shapeTransform, a, "ext"), "cx", "cy")
            check(shapeTransform, shapeOrigin.y == origin.y && shapeSize.y == size.y && shapeOrigin.x >= origin.x &&
                shapeSize.x > 0 && shapeOrigin.x + shapeSize.x <= origin.x + size.x)
            val geometry = one(paint, a, "prstGeom")
            check(geometry, geometry.attributes == mapOf(QName("prst") to "rect") && geometry.elements().size <= 1)
            geometry.elements().singleOrNull()?.let { list ->
                check(list, list.name == QName(a, "avLst") && list.attributes.isEmpty() && list.elements().isEmpty())
            }
            val fill = WordFramePaint.fill(paint, colors, reject)
            val border = paint.child(a, "ln")?.let { WordFramePaint.stroke(it, colors, reject) }
            check(paint, fill != null || border != null)
            val scale = width.toDouble() / size.x
            return Rectangle(leftEffect + ((shapeOrigin.x - origin.x) * scale).toFloat(), (shapeSize.x * scale).toFloat(), fill, border)
        }

        private fun rectangleRuns(rectangles: List<Rectangle>, frameWidth: Float, height: Float, effect: PdfMargins,
                                  group: XmlElement): List<PdfRectangleRun> {
            var previousRight = 0f
            var previousStroke = 0f
            return rectangles.map { rectangle ->
                val stroke = (rectangle.border?.width ?: 0f) / 2f
                check(group, rectangle.width >= .1f && rectangle.left >= previousRight + previousStroke + stroke - .001f &&
                    rectangle.left + rectangle.width + stroke <= frameWidth + .001f &&
                    effect.top >= stroke - .001f && effect.bottom >= stroke - .001f)
                val run = PdfRectangleRun(rectangle.width, height, rectangle.border,
                    PdfMargins(effect.top, 0f, effect.bottom, maxOf(0f, rectangle.left - previousRight)), rectangle.fill)
                previousRight = rectangle.left + rectangle.width
                previousStroke = stroke
                run
            }
        }

        private fun check(node: XmlElement, valid: Boolean) {
            if (!valid || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(node, "Unsupported rectangular drawing group property: ${node.name.localPart}")
        }

        private fun one(node: XmlElement, ns: String, local: String) = node.child(ns, local)
            ?: reject(node, "Missing or duplicate rectangular drawing group property: $local")

        private fun only(node: XmlElement, names: Set<QName>, repeated: QName? = null, blackAndWhiteDefault: Boolean = false) {
            val children = node.elements().map { it.name }
            val unique = children.filterNot { it == repeated }
            val validAttributes = node.attributes.isEmpty() || blackAndWhiteDefault &&
                node.attributes == mapOf(QName("bwMode") to "auto")
            check(node, validAttributes && children.all { it in names } && unique.distinct().size == unique.size)
        }

        private fun names(ns: String, vararg names: String) = names.map { QName(ns, it) }.toSet()

        private fun coordinate(node: XmlElement, name: String): Long = node.attribute("", name)?.toLongOrNull()?.takeIf {
            it in -182_880_000..182_880_000
        } ?: reject(node, "Invalid rectangular drawing group coordinate")

        private fun point(node: XmlElement, x: String, y: String): Point {
            check(node, node.attributes.keys == setOf(QName(x), QName(y)) && node.elements().isEmpty())
            return Point(coordinate(node, x), coordinate(node, y))
        }

        private fun offset(node: XmlElement, reference: String): Float {
            check(node, node.attributes == mapOf(QName("relativeFrom") to reference) && node.elements().size == 1)
            val value = one(node, wp, "posOffset")
            val raw = value.children.filterIsInstance<XmlText>().joinToString("") { it.text }.trim()
            val amount = raw.toLongOrNull()
            if (value.attributes.isNotEmpty() || value.elements().isNotEmpty() || amount == null || amount !in -12_700_000..12_700_000)
                reject(value, "Invalid rectangular drawing group offset")
            return amount / 12_700f
        }

        private fun editingLock(node: XmlElement, child: String, allowed: Set<String>) {
            only(node, names(a, child))
            node.child(a, child)?.let { leaf ->
                check(leaf, leaf.elements().isEmpty() && leaf.attributes.all { (key, value) ->
                    key.namespaceURI.isEmpty() && key.localPart in allowed && value in setOf("0", "1", "false", "true")
                })
            }
        }

        private fun metadata(node: XmlElement) = check(node, node.elements().isEmpty() && node.attributes.keys.all {
            it.namespaceURI.isEmpty() && it.localPart in setOf("id", "name", "descr", "title")
        })
    }

    private fun XmlElement.child(ns: String, local: String): XmlElement? =
        elements().singleOrNull { it.name == QName(ns, local) }
}
