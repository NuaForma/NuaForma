package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfDrawingLayer
import dev.nuaforma.pdf.PdfDrawingOrder
import dev.nuaforma.pdf.PdfLineDrawing
import dev.nuaforma.pdf.PdfLineStroke
import dev.nuaforma.pdf.PdfPage
import javax.xml.namespace.QName

/** Fixed page-band artwork, using the saved group viewport to place each embedded picture. */
internal object WordPageBandPictureGroup {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private const val wp14 = "http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing"
    private const val a = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val pic = "http://schemas.openxmlformats.org/drawingml/2006/picture"
    private const val wsp = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
    private const val wpg = WordFilledShapeGroup.namespace
    private const val emusPerPoint = 12_700.0
    private const val maxCoordinate = 12_700_000L

    data class Picture(val inline: XmlElement, val left: Float, val top: Float, val width: Float, val height: Float,
                       val memberIndex: Int)
    data class Frame(val geometry: WordHeaderDrawingGroup.Frame, val memberIndex: Int)
    data class CoverPanel(val width: Float, val height: Float, val fill: PdfColor)
    data class Group(val left: Float, val top: Float, val order: PdfDrawingOrder, val pictures: List<Picture>,
                     val rules: List<PdfLineDrawing>, val frames: List<Frame>, val minimumBodyOffset: Float, val sideWrapBottom: Float,
                     val cover: CoverPanel? = null)
    private data class Point(val x: Long, val y: Long)
    private data class View(val origin: Point, val size: Point, val left: Double, val top: Double,
                            val width: Double, val height: Double) {
        fun x(value: Long) = value * width / size.x
        fun y(value: Long) = value * height / size.y
    }

    private val picture = QName(pic, "pic")
    private val subgroup = QName(wpg, "grpSp")
    private val rootMetadata = setOf(QName(wpg, "cNvGrpSpPr"), QName(wpg, "grpSpPr"))
    private val nestedMetadata = rootMetadata + QName(wpg, "cNvPr")

    private fun group(drawing: XmlElement): XmlElement? =
        drawing.takeIf { it.name == QName(word, "drawing") }
            ?.child(wp, "anchor")?.child(a, "graphic")?.child(a, "graphicData")?.child(wpg, "wgp")

    fun matches(drawing: XmlElement): Boolean =
        group(drawing)?.elements()?.any { it.name == picture } == true

    fun matchesHeader(drawing: XmlElement): Boolean =
        group(drawing)?.elements()?.filterNot { it.name in rootMetadata }?.let { members ->
            members.isNotEmpty() && members.all { member ->
                member.name == picture || isRule(member) || isFrame(member) || member.name == subgroup &&
                    member.elements().filterNot { it.name in nestedMetadata }.let { nested ->
                        nested.isNotEmpty() && nested.all { it.name == picture || isRule(it) }
                    }
            }
        } == true

    fun matchesBodyCover(drawing: XmlElement): Boolean =
        group(drawing)?.elements()?.filterNot { it.name in rootMetadata }?.let { members ->
            members.size == 4 && isCoverPanel(members.first()) && members.drop(1).count(::isFrame) == 1 &&
                members.drop(1).count { it.name == picture } == 2
        } == true && drawing.child(wp, "anchor")?.child(wp, "wrapNone") != null

    private fun isCoverPanel(node: XmlElement): Boolean =
        node.name == QName(wsp, "wsp") && node.child(wsp, "txbx") == null &&
            node.child(wsp, "spPr")?.child(a, "prstGeom")?.attribute("", "prst") == "rect"

    private fun isRule(node: XmlElement): Boolean =
        node.name == QName(wsp, "wsp") &&
            node.child(wsp, "spPr")?.child(a, "prstGeom")?.attribute("", "prst") == "line"

    private fun isFrame(node: XmlElement): Boolean =
        node.name == QName(wsp, "wsp") && node.child(wsp, "txbx") != null &&
            node.child(wsp, "spPr")?.child(a, "prstGeom")?.attribute("", "prst") == "rect"

    fun read(drawing: XmlElement, alias: (XmlElement, XmlElement) -> Unit, headerPage: PdfPage? = null,
             theme: WordThemeColors? = null, occupiedHeaderFloor: Float = 0f,
             coverPage: PdfPage? = null, reject: (XmlElement, String) -> Nothing): Group {
        fun valid(node: XmlElement, condition: Boolean) {
            if (!condition || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(node, "Unsupported page-band picture group geometry: ${node.name.localPart}")
        }

        fun one(node: XmlElement, ns: String, local: String) = node.child(ns, local)
            ?: reject(node, "Missing or duplicate page-band picture group $local")

        fun plain(node: XmlElement, names: Set<QName>, allowAutoPaint: Boolean = false) {
            val children = node.elements().map { it.name }
            val neutral = node.attributes.isEmpty() || allowAutoPaint && node.attributes == mapOf(QName("bwMode") to "auto")
            valid(node, neutral && children.all { it in names } && children.distinct().size == children.size)
        }

        fun names(namespace: String, vararg names: String) = names.map { QName(namespace, it) }.toSet()

        fun number(node: XmlElement, name: String) = node.attribute("", name)?.toLongOrNull()
            ?.takeIf { it in -maxCoordinate..maxCoordinate } ?: reject(node, "Invalid page-band picture group coordinate")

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
                reject(offset, "Invalid page-band picture group position")
            return (value / emusPerPoint).toFloat()
        }

        plain(drawing, names(wp, "anchor"))
        val anchor = one(drawing, wp, "anchor")
        val order = WordDrawingOrder.read(anchor, reject = reject)
        val squareWrap = anchor.child(wp, "wrapSquare")?.takeIf { headerPage != null }
        val allowed = names(wp, "simplePos", "positionH", "positionV", "extent", "effectExtent",
            if (squareWrap == null) "wrapNone" else "wrapSquare", "docPr", "cNvGraphicFramePr") +
            QName(a, "graphic") + names(wp14, "sizeRelH", "sizeRelV")
        val children = anchor.elements().map { it.name }
        valid(anchor, children.all { it in allowed } && children.distinct().size == children.size)
        if (squareWrap == null) {
            plain(one(anchor, wp, "wrapNone"), emptySet())
        } else {
            valid(squareWrap, squareWrap.attributes == mapOf(QName("wrapText") to "bothSides") && squareWrap.elements().isEmpty() &&
                listOf("distT", "distB").all { anchor.attribute("", it) in setOf(null, "0") })
        }
        anchor.child(wp, "cNvGraphicFramePr")?.let { frame ->
            val locks = if (headerPage == null) emptySet() else names(a, "graphicFrameLocks")
            plain(frame, locks)
            frame.elements().forEach { plain(it, emptySet()) }
        }
        val effect = anchor.child(wp, "effectExtent")
        effect?.let {
            val sides = setOf("l", "t", "r", "b")
            valid(it, it.attributes.keys == sides.map { side -> QName(side) }.toSet() && it.elements().isEmpty() &&
                sides.all { side -> number(it, side) in 0..12700 })
        }
        validateIdentity(one(anchor, wp, "docPr"), reject)
        val extent = point(one(anchor, wp, "extent"), "cx", "cy")
        valid(anchor, extent.x > 0 && extent.y > 0)
        val top = position(anchor, "positionV", if (headerPage == null) "paragraph" else "page") +
            (coverPage?.margins?.top ?: 0f)
        var minimumBodyOffset = 0f
        var sideWrapBottom = 0f
        val left = if (headerPage == null)
            position(anchor, "positionH", "column") + (coverPage?.margins?.left ?: 0f) else {
            val horizontal = one(anchor, wp, "positionH")
            val local = horizontal.child(wp, "align")
            val width = (extent.x / emusPerPoint).toFloat()
            val x = if (local == null) {
                when (horizontal.attribute("", "relativeFrom")) {
                    "page" -> position(anchor, "positionH", "page")
                    "column" -> headerPage.margins.left + position(anchor, "positionH", "column")
                    else -> reject(horizontal, "Unsupported header picture group horizontal offset")
                }
            } else {
                valid(horizontal, horizontal.attributes == mapOf(QName("relativeFrom") to "column") &&
                    horizontal.elements() == listOf(local) && local.elements().isEmpty() && local.attributes.isEmpty() &&
                    local.children.filterIsInstance<XmlText>().joinToString("") { it.text }.trim() == "center")
                (headerPage.width + headerPage.margins.left - headerPage.margins.right - width) / 2f
            }
            fun padding(side: String) = (effect?.let { number(it, side) } ?: 0L) / emusPerPoint
            val paintBottom = top + extent.y / emusPerPoint + padding("b")
            valid(anchor, x - padding("l") >= 0 && x + width + padding("r") <= headerPage.width &&
                top - padding("t") >= 0 && paintBottom < headerPage.height - headerPage.margins.bottom)
            if (squareWrap != null && paintBottom > maxOf(headerPage.margins.top, occupiedHeaderFloor)) {
                val leftDistance = (anchor.attribute("", "distL")?.toLongOrNull() ?: 114300L) / emusPerPoint
                val rightDistance = (anchor.attribute("", "distR")?.toLongOrNull() ?: 114300L) / emusPerPoint
                val wrapLeft = x - padding("l") - leftDistance
                val wrapRight = x + width + padding("r") + rightDistance
                val bodyLeft = headerPage.margins.left
                val bodyRight = headerPage.width - headerPage.margins.right
                if (wrapLeft <= bodyLeft && wrapRight >= bodyRight) minimumBodyOffset = paintBottom.toFloat()
                else if (wrapLeft < bodyRight && wrapRight > bodyLeft) sideWrapBottom = paintBottom.toFloat()
            }
            x
        }
        if (coverPage != null) {
            val width = extent.x / emusPerPoint
            val height = extent.y / emusPerPoint
            valid(anchor, matchesBodyCover(drawing) && order.layer == PdfDrawingLayer.FOREGROUND &&
                width >= coverPage.width * .75f && height >= coverPage.height * .75f &&
                left >= 0f && top >= 0f && left + width <= coverPage.width && top + height <= coverPage.height)
        }
        val graphic = one(anchor, a, "graphic")
        plain(graphic, names(a, "graphicData"))
        val data = one(graphic, a, "graphicData")
        valid(data, data.attributes == mapOf(QName("uri") to wpg) && data.elements().size == 1)
        val group = one(data, wpg, "wgp")
        fun drawingMembers(container: XmlElement, root: Boolean): List<XmlElement> {
            val allowedMetadata = if (root) rootMetadata else nestedMetadata
            val (metadata, members) = container.elements().partition { it.name in allowedMetadata }
            val memberLimit = if (root && headerPage != null) 9 else 4
            valid(container, container.attributes.isEmpty() && members.size in 1..memberLimit &&
                members.count { it.name == subgroup } <= 4 &&
                metadata.map { it.name }.distinct().size == metadata.size && members.all {
                    it.name == picture || headerPage != null && (isRule(it) || root && (isFrame(it) || it.name == subgroup)) ||
                        coverPage != null && root && (isFrame(it) || isCoverPanel(it))
                })
            container.child(wpg, "cNvGrpSpPr")?.let { frame ->
                val locks = if (headerPage == null) emptySet() else names(a, "grpSpLocks")
                plain(frame, locks)
                frame.elements().forEach { plain(it, emptySet()) }
            }
            container.child(wpg, "cNvPr")?.let { validateIdentity(it, reject) }
            return members
        }

        fun groupTransform(container: XmlElement): XmlElement {
            val shape = one(container, wpg, "grpSpPr")
            plain(shape, names(a, "xfrm"), allowAutoPaint = headerPage != null)
            val transform = one(shape, a, "xfrm")
            plain(transform, names(a, "off", "ext", "chOff", "chExt"))
            return transform
        }

        fun view(transform: XmlElement, left: Double, top: Double, width: Double, height: Double): View {
            val origin = point(one(transform, a, "chOff"), "x", "y")
            val size = point(one(transform, a, "chExt"), "cx", "cy")
            valid(transform, size.x > 0 && size.y > 0)
            return View(origin, size, left, top, width, height)
        }

        fun localOrigin(transform: XmlElement, viewport: View, size: Point, tolerance: Int): Point {
            val offset = point(one(transform, a, "off"), "x", "y")
            val dx = offset.x - viewport.origin.x
            val dy = offset.y - viewport.origin.y
            valid(transform, dx >= 0 && dy >= 0 && size.x > 0 && size.y > 0 &&
                dx + size.x <= viewport.size.x + tolerance && dy + size.y <= viewport.size.y + tolerance)
            return Point(dx, dy)
        }

        fun mapPicture(picture: XmlElement, viewport: View, memberIndex: Int): Picture {
            val shape = one(picture, pic, "spPr")
            val transform = one(shape, a, "xfrm")
            plain(transform, names(a, "off", "ext"))
            val size = point(one(transform, a, "ext"), "cx", "cy")
            val offset = localOrigin(transform, viewport, size, if (headerPage == null) 127 else 0)
            return Picture(inlinePicture(picture, transform, alias), (viewport.left + viewport.x(offset.x)).toFloat(),
                (viewport.top + viewport.y(offset.y)).toFloat(), viewport.x(size.x).toFloat(), viewport.y(size.y).toFloat(), memberIndex)
        }

        val members = drawingMembers(group, root = true)
        val transform = groupTransform(group)
        valid(transform, point(one(transform, a, "off"), "x", "y") == Point(0, 0) &&
            point(one(transform, a, "ext"), "cx", "cy") == extent)
        val outer = view(transform, 0.0, 0.0, extent.x / emusPerPoint, extent.y / emusPerPoint)
        val pictures = mutableListOf<Picture>()
        val rules = mutableListOf<PdfLineDrawing>()
        val frames = mutableListOf<Frame>()
        var cover: CoverPanel? = null
        fun addMember(member: XmlElement, viewport: View) {
            val memberIndex = pictures.size + frames.size + rules.size + if (cover == null) 0 else 1
            if (member.name == picture) {
                pictures += mapPicture(member, viewport, memberIndex)
                valid(member, pictures.size <= 4)
                return
            }
            val shape = one(member, wsp, "spPr")
            val local = one(shape, a, "xfrm")
            val size = point(one(local, a, "ext"), "cx", "cy")
            if (coverPage != null && isCoverPanel(member)) {
                valid(member, memberIndex == 0)
                plain(member, names(wsp, "cNvPr", "cNvSpPr", "spPr", "style", "bodyPr"))
                validateIdentity(one(member, wsp, "cNvPr"), reject)
                plain(one(member, wsp, "cNvSpPr"), emptySet())
                // There is no text in the painted panel. Its saved text layout does not affect the group.
                val body = one(member, wsp, "bodyPr")
                valid(body, body.attributes.keys.all { it.namespaceURI.isEmpty() } &&
                    body.elements().all { it.name in names(a, "prstTxWarp", "noAutofit") })
                plain(shape, names(a, "xfrm", "prstGeom", "solidFill", "ln"))
                plain(local, names(a, "off", "ext"))
                val origin = localOrigin(local, viewport, size, 0)
                valid(local, origin == Point(0, 0) && size == viewport.size)
                val preset = one(shape, a, "prstGeom")
                valid(preset, preset.attributes == mapOf(QName("prst") to "rect") &&
                    preset.elements().all { it.name == QName(a, "avLst") && it.attributes.isEmpty() && it.elements().isEmpty() })
                val line = one(shape, a, "ln")
                plain(line, names(a, "noFill"))
                plain(one(line, a, "noFill"), emptySet())
                member.child(wsp, "style")?.let { style ->
                    plain(style, names(a, "lnRef", "fillRef", "effectRef", "fontRef"))
                    val effect = one(style, a, "effectRef")
                    valid(effect, effect.attributes == mapOf(QName("idx") to "0") &&
                        effect.elements().all { it.name == QName(a, "schemeClr") && it.elements().isEmpty() })
                }
                val color = WordFramePaint.fill(shape, theme ?: WordThemeColors(null, reject), reject)
                    ?: reject(shape, "A body cover group requires an opaque rectangle")
                cover = CoverPanel(viewport.width.toFloat(), viewport.height.toFloat(), color)
                return
            }
            if (isFrame(member)) {
                valid(member, frames.isEmpty())
                plain(local, names(a, "off", "ext"))
                val offset = localOrigin(local, viewport, size, 0)
                val frame = WordHeaderDrawingGroup.readFrame(member, shape,
                    (viewport.left + viewport.x(offset.x)).toFloat(), (viewport.top + viewport.y(offset.y)).toFloat(),
                    viewport.x(size.x).toFloat(), viewport.y(size.y).toFloat(),
                    theme ?: WordThemeColors(null, reject), anchored = true, reject = reject)
                frames += Frame(frame, memberIndex)
                return
            }
            val offset = point(one(local, a, "off"), "x", "y")
            val dx = offset.x - viewport.origin.x
            val dy = offset.y - viewport.origin.y
            valid(local, dx >= 0 && dy >= 0 && size.x >= 0 && size.y >= 0 && (size.x == 0L) != (size.y == 0L) &&
                dx + size.x <= viewport.size.x && dy + size.y <= viewport.size.y)
            val stroke = ruleStroke(member, shape, local, reject)
            val x = (viewport.left + viewport.x(dx)).toFloat()
            val y = (viewport.top + viewport.y(dy)).toFloat()
            rules += PdfLineDrawing(x, y, x + viewport.x(size.x).toFloat(), y + viewport.y(size.y).toFloat(), stroke,
                pageX = true, pageY = true, behindText = order.layer == PdfDrawingLayer.BACKGROUND, paragraphWrap = null,
                drawingOrder = order.copy(groupMemberOrder = memberIndex))
            valid(member, rules.size <= 4)
        }
        for (member in members) {
            if (member.name == subgroup) {
                val nested = drawingMembers(member, root = false)
                val inner = groupTransform(member)
                val size = point(one(inner, a, "ext"), "cx", "cy")
                val offset = localOrigin(inner, outer, size, 0)
                val viewport = view(inner, outer.x(offset.x), outer.y(offset.y), outer.x(size.x), outer.y(size.y))
                nested.forEach { addMember(it, viewport) }
            } else addMember(member, outer)
        }
        for (rule in rules) {
            val horizontal = rule.fromY == rule.toY
            val halfStroke = rule.stroke.width / 2
            val minX = rule.fromX - if (horizontal) 0f else halfStroke
            val maxX = rule.toX + if (horizontal) 0f else halfStroke
            val minY = rule.fromY - if (horizontal) halfStroke else 0f
            val maxY = rule.toY + if (horizontal) halfStroke else 0f
            val page = requireNotNull(headerPage)
            valid(group, left + minX >= 0 && left + maxX <= page.width &&
                top + minY >= 0 && top + maxY < page.height - page.margins.bottom)
        }
        val pageRules = rules.map {
            it.copy(fromX = it.fromX + left, fromY = it.fromY + top, toX = it.toX + left, toY = it.toY + top)
        }
        val pageFrames = frames.map { (frame, index) ->
            Frame(frame.copy(left = left + frame.left, top = top + frame.top), index)
        }
        return Group(left, top, order, pictures, pageRules, pageFrames, minimumBodyOffset, sideWrapBottom, cover)
    }

    private fun validateIdentity(node: XmlElement, reject: (XmlElement, String) -> Nothing) {
        if (node.elements().isNotEmpty() || node.attributes.keys.any {
                it.namespaceURI.isNotEmpty() || it.localPart !in setOf("id", "name", "descr", "title")
            } || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
            reject(node, "Invalid page-band group identity")
    }

    private fun ruleStroke(node: XmlElement, paint: XmlElement, transform: XmlElement,
                           reject: (XmlElement, String) -> Nothing): PdfLineStroke {
        fun valid(element: XmlElement, condition: Boolean) {
            if (!condition || element.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(element, "Unsupported page-band rule properties: ${element.name.localPart}")
        }
        fun outline(element: XmlElement, namespace: String, allowed: Set<String>) {
            val children = element.elements()
            valid(element, children.all { it.name.namespaceURI == namespace && it.name.localPart in allowed } &&
                children.map { it.name }.distinct().size == children.size)
        }
        fun leaf(element: XmlElement, attributes: Map<QName, String> = emptyMap()) {
            valid(element, element.attributes == attributes && element.elements().isEmpty())
        }
        outline(node, wsp, setOf("cNvPr", "cNvCnPr", "spPr", "bodyPr"))
        valid(node, node.attributes.isEmpty())
        node.child(wsp, "cNvPr")?.let { validateIdentity(it, reject) }
        node.child(wsp, "cNvCnPr")?.let { leaf(it) }
        node.child(wsp, "bodyPr")?.let { leaf(it) }
        outline(paint, a, setOf("xfrm", "prstGeom", "noFill", "ln", "effectLst", "extLst"))
        valid(paint, paint.attributes in setOf(emptyMap(), mapOf(QName("bwMode") to "auto")))
        outline(transform, a, setOf("off", "ext"))
        valid(transform, transform.attributes.keys.all { it in setOf(QName("rot"), QName("flipH"), QName("flipV")) } &&
            transform.attribute("", "rot") in setOf(null, "0", "10800000") &&
            listOf("flipH", "flipV").all { transform.attribute("", it) in setOf(null, "0", "1", "false", "true") })
        val geometry = paint.child(a, "prstGeom") ?: reject(paint, "Missing page-band rule geometry")
        outline(geometry, a, setOf("avLst"))
        valid(geometry, geometry.attributes == mapOf(QName("prst") to "line"))
        geometry.elements().forEach { leaf(it) }
        paint.child(a, "noFill")?.let { leaf(it) }
        val savedPaint = WordFramePaint.passivePaintMetadata(paint, allowSavedNoFill = true, allowStoredOuterShadow = true, reject = reject)
        for (key in listOf("effectLst", "extLst")) paint.child(a, key)?.takeUnless { it in savedPaint }?.let { leaf(it) }
        val stroke = paint.child(a, "ln") ?: reject(paint, "Missing page-band rule stroke")
        outline(stroke, a, setOf("solidFill", "prstDash", "round", "headEnd", "tailEnd"))
        valid(stroke, stroke.attributes.keys.all { it in setOf(QName("w"), QName("cap"), QName("algn")) } &&
            stroke.attribute("", "cap") in setOf(null, "flat") && stroke.attribute("", "algn") in setOf(null, "ctr"))
        for (key in listOf("round", "headEnd", "tailEnd")) stroke.child(a, key)?.let { leaf(it) }
        stroke.child(a, "prstDash")?.let { leaf(it, mapOf(QName("val") to "solid")) }
        val fill = stroke.child(a, "solidFill") ?: reject(stroke, "Missing page-band rule color")
        outline(fill, a, setOf("srgbClr"))
        valid(fill, fill.attributes.isEmpty())
        val rgb = fill.child(a, "srgbClr") ?: reject(fill, "Only direct page-band rule colors are qualified")
        val color = rgb.attribute("", "val")?.takeIf { it.matches(Regex("[0-9A-Fa-f]{6}")) }
            ?: reject(rgb, "Invalid page-band rule color")
        leaf(rgb, mapOf(QName("val") to color))
        val width = stroke.attribute("", "w")?.toLongOrNull()?.takeIf { it in 1270..101600 }
            ?: reject(stroke, "Page-band rule width is outside its supported range")
        return PdfLineStroke((width / emusPerPoint).toFloat(),
            PdfColor(color.substring(0, 2).toInt(16), color.substring(2, 4).toInt(16), color.substring(4, 6).toInt(16)))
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
