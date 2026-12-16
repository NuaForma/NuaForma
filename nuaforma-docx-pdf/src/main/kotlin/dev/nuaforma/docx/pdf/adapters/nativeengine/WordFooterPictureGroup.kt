package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfDrawingOrder
import javax.xml.namespace.QName

/** Fixed footer artwork, using the saved group viewport to place each embedded picture. */
internal object WordFooterPictureGroup {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private const val wp14 = "http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing"
    private const val a = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val pic = "http://schemas.openxmlformats.org/drawingml/2006/picture"
    private const val wpg = WordFilledShapeGroup.namespace
    private const val emusPerPoint = 12_700.0
    private const val maxCoordinate = 12_700_000L

    data class Picture(val inline: XmlElement, val left: Float, val top: Float, val width: Float, val height: Float)
    data class Group(val left: Float, val top: Float, val order: PdfDrawingOrder, val pictures: List<Picture>)
    private data class Point(val x: Long, val y: Long)

    fun matches(drawing: XmlElement): Boolean =
        drawing.name == QName(word, "drawing") &&
            drawing.child(wp, "anchor")?.child(a, "graphic")?.child(a, "graphicData")?.child(wpg, "wgp")
                ?.elements()?.any { it.name == QName(pic, "pic") } == true

    fun read(drawing: XmlElement, alias: (XmlElement, XmlElement) -> Unit, reject: (XmlElement, String) -> Nothing): Group {
        fun valid(node: XmlElement, condition: Boolean) {
            if (!condition || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(node, "Unsupported footer picture group geometry: ${node.name.localPart}")
        }

        fun one(node: XmlElement, ns: String, local: String) = node.child(ns, local)
            ?: reject(node, "Missing or duplicate footer picture group $local")

        fun plain(node: XmlElement, names: Set<QName>) {
            val children = node.elements().map { it.name }
            valid(node, node.attributes.isEmpty() && children.all { it in names } && children.distinct().size == children.size)
        }

        fun names(namespace: String, vararg names: String) = names.map { QName(namespace, it) }.toSet()

        fun number(node: XmlElement, name: String) = node.attribute("", name)?.toLongOrNull()
            ?.takeIf { it in -maxCoordinate..maxCoordinate } ?: reject(node, "Invalid footer picture group coordinate")

        fun point(node: XmlElement, x: String, y: String): Point {
            valid(node, node.attributes.keys == setOf(QName(x), QName(y)) && node.elements().isEmpty())
            return Point(number(node, x), number(node, y))
        }

        fun position(anchor: XmlElement, key: String, reference: String): Float {
            val position = one(anchor, wp, key)
            val offset = one(position, wp, "posOffset")
            valid(position, position.attributes == mapOf(QName("relativeFrom") to reference) && position.elements().size == 1)
            val value = offset.children.filterIsInstance<XmlText>().joinToString("") { it.text }.trim().toLongOrNull()
            if (offset.attributes.isNotEmpty() || offset.elements().isNotEmpty() || value == null || value !in -maxCoordinate..maxCoordinate)
                reject(offset, "Invalid footer picture group position")
            return (value / emusPerPoint).toFloat()
        }

        plain(drawing, names(wp, "anchor"))
        val anchor = one(drawing, wp, "anchor")
        val order = WordDrawingOrder.read(anchor, reject = reject)
        val allowed = names(wp, "simplePos", "positionH", "positionV", "extent", "effectExtent", "wrapNone", "docPr", "cNvGraphicFramePr") +
            QName(a, "graphic") + names(wp14, "sizeRelH", "sizeRelV")
        val children = anchor.elements().map { it.name }
        valid(anchor, children.all { it in allowed } && children.distinct().size == children.size)
        plain(one(anchor, wp, "wrapNone"), emptySet())
        anchor.child(wp, "cNvGraphicFramePr")?.let { plain(it, emptySet()) }
        anchor.child(wp, "effectExtent")?.let { effect ->
            val sides = setOf("l", "t", "r", "b")
            valid(effect, effect.attributes.keys == sides.map { QName(it) }.toSet() && effect.elements().isEmpty() &&
                sides.all { number(effect, it) in 0..12700 })
        }
        val properties = one(anchor, wp, "docPr")
        valid(properties, properties.elements().isEmpty() && properties.attributes.keys.all {
            it.namespaceURI.isEmpty() && it.localPart in setOf("id", "name", "descr", "title")
        })
        val left = position(anchor, "positionH", "column")
        val top = position(anchor, "positionV", "paragraph")
        val extent = point(one(anchor, wp, "extent"), "cx", "cy")
        valid(anchor, extent.x > 0 && extent.y > 0)
        val graphic = one(anchor, a, "graphic")
        plain(graphic, names(a, "graphicData"))
        val data = one(graphic, a, "graphicData")
        valid(data, data.attributes == mapOf(QName("uri") to wpg) && data.elements().size == 1)
        val group = one(data, wpg, "wgp")
        val pictures = group.elements().filter { it.name == QName(pic, "pic") }
        val metadata = group.elements().filterNot { it.name == QName(pic, "pic") }.map { it.name }
        valid(group, group.attributes.isEmpty() && pictures.size in 1..4 &&
            metadata.all { it in names(wpg, "cNvGrpSpPr", "grpSpPr") } && metadata.distinct().size == metadata.size)
        group.child(wpg, "cNvGrpSpPr")?.let { plain(it, emptySet()) }
        val shape = one(group, wpg, "grpSpPr")
        plain(shape, names(a, "xfrm"))
        val transform = one(shape, a, "xfrm")
        plain(transform, names(a, "off", "ext", "chOff", "chExt"))
        val childOrigin = point(one(transform, a, "chOff"), "x", "y")
        val childSize = point(one(transform, a, "chExt"), "cx", "cy")
        valid(transform, point(one(transform, a, "off"), "x", "y") == Point(0, 0) &&
            point(one(transform, a, "ext"), "cx", "cy") == extent && childSize.x > 0 && childSize.y > 0)
        fun x(value: Long) = (value.toDouble() * extent.x / childSize.x / emusPerPoint).toFloat()
        fun y(value: Long) = (value.toDouble() * extent.y / childSize.y / emusPerPoint).toFloat()

        return Group(left, top, order, pictures.map { picture ->
            val shapeProperties = one(picture, pic, "spPr")
            val pictureTransform = one(shapeProperties, a, "xfrm")
            plain(pictureTransform, names(a, "off", "ext"))
            val pictureOrigin = point(one(pictureTransform, a, "off"), "x", "y")
            val size = point(one(pictureTransform, a, "ext"), "cx", "cy")
            val dx = pictureOrigin.x - childOrigin.x
            val dy = pictureOrigin.y - childOrigin.y
            valid(pictureTransform, dx >= 0 && dy >= 0 && size.x > 0 && size.y > 0 &&
                dx + size.x <= childSize.x + 127 && dy + size.y <= childSize.y + 127)
            Picture(inlinePicture(picture, pictureTransform, alias), x(dx), y(dy), x(size.x), y(size.y))
        })
    }

    private fun inlinePicture(picture: XmlElement, transform: XmlElement, alias: (XmlElement, XmlElement) -> Unit): XmlElement {
        fun node(namespace: String, name: String, vararg children: XmlElement) =
            XmlElement(QName(namespace, name), children = children.toMutableList()).also { alias(it, picture) }

        fun copy(element: XmlElement): XmlElement {
            val children = element.children.map { if (it is XmlElement) copy(it) else it }.toMutableList()
            val duplicate = XmlElement(element.name, element.attributes.toMutableMap(), element.namespaces.toMutableMap(), children)
            alias(duplicate, element)
            if (element === transform) {
                val origin = requireNotNull(duplicate.child(a, "off"))
                origin.attributes[QName("x")] = "0"
                origin.attributes[QName("y")] = "0"
            }
            return duplicate
        }

        val savedExtent = requireNotNull(transform.child(a, "ext"))
        val extent = XmlElement(QName(wp, "extent"), savedExtent.attributes.toMutableMap()).also { alias(it, savedExtent) }
        val data = node(a, "graphicData", copy(picture))
        data.attributes[QName("uri")] = pic
        return node(word, "drawing", node(wp, "inline", extent, node(a, "graphic", data)))
    }

    private fun XmlElement.child(namespace: String, local: String) = elements().singleOrNull { it.name == QName(namespace, local) }
}
