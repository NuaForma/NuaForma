package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.*
import javax.xml.namespace.QName

/** Paint-only first-page Word shapes can preserve their fill and visible edges when clipped to the paper. */
internal object WordPageBackdrop {
    private const val a = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val wps = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"

    fun read(shape: XmlElement, extent: XmlElement, left: Float, width: Float, height: Float, page: PdfPage,
             order: PdfDrawingOrder, style: PdfTextStyle, theme: XmlElement?, colors: WordThemeColors,
             reject: (XmlElement, String) -> Nothing): PdfTextBox {
        fun check(node: XmlElement, valid: Boolean) {
            if (!valid || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(node, "Unsupported page backdrop property: ${node.name.localPart}")
        }

        fun child(node: XmlElement, ns: String, local: String): XmlElement? =
            node.elements().singleOrNull { it.name == QName(ns, local) }

        fun required(node: XmlElement, ns: String, local: String): XmlElement =
            child(node, ns, local) ?: reject(node, "Missing or duplicate page backdrop $local")

        fun leaf(node: XmlElement, attributes: Map<QName, String> = emptyMap()) =
            check(node, node.attributes == attributes && node.elements().isEmpty())

        fun only(node: XmlElement, ns: String, vararg names: String) {
            val children = node.elements().map { it.name }
            check(node, node.attributes.isEmpty() && children.toSet().size == children.size &&
                children.all { it.namespaceURI == ns && it.localPart in names })
        }

        check(shape, left in 0f..12f && width >= page.width * .75f && left + width <= page.width + 12f &&
            height in page.height..(page.height + 12f) && WordUnlabelledShape.isUnlabelledShape(shape, requireStyle = false))
        only(shape, wps, "cNvSpPr", "spPr", "style", "bodyPr")

        val paint = required(shape, wps, "spPr")
        only(paint, a, "xfrm", "prstGeom", "custGeom", "solidFill", "ln")
        val transform = required(paint, a, "xfrm")
        only(transform, a, "off", "ext")
        leaf(required(transform, a, "off"), mapOf(QName("x") to "0", QName("y") to "0"))
        leaf(required(transform, a, "ext"), extent.attributes)
        val preset = child(paint, a, "prstGeom")
        val custom = child(paint, a, "custGeom")
        check(paint, (preset == null) != (custom == null))
        preset?.let {
            check(it, it.attributes == mapOf(QName("prst") to "rect") && it.elements().size <= 1)
            it.elements().singleOrNull()?.let { adjustment ->
                check(adjustment, adjustment.name == QName(a, "avLst"))
                leaf(adjustment)
            }
        }
        val fill = WordFramePaint.fill(paint, colors, reject) ?: reject(paint, "A page backdrop requires an opaque fill")
        val explicitStroke = child(paint, a, "ln")
        val border = child(shape, wps, "style")?.let { reference ->
            check(reference, preset != null)
            WordFramePaint.outline(required(reference, a, "lnRef"), explicitStroke, theme, colors, reject)
        } ?: explicitStroke?.let { WordFramePaint.stroke(it, colors, reject) }
        if (custom != null && border != null) reject(custom, "A clipped custom backdrop cannot have a stroke")
        if (border != null && border.width > 4f) reject(paint, "Page backdrop stroke exceeds the supported width")

        val halfStroke = (border?.width ?: 0f) / 2f
        val frameLeft = maxOf(0f, left - halfStroke)
        val visibleWidth = minOf(width, page.width - left)
        val fillLeft = left - frameLeft
        val fillRight = fillLeft + visibleWidth
        val frameWidth = minOf(page.width - frameLeft, fillLeft + width + halfStroke)
        val visibleHeight = page.height
        val path = custom?.let {
            val outline = WordClosedFillPath.read(it, width, height, false, reject, allowRoundedExtent = true)
            if (outline.segments.any { segment -> segment !is PdfFillPathSegment.LineTo })
                reject(it, "A clipped page backdrop requires straight edges")
            val points = listOf(outline.start) + outline.segments.map { segment -> segment.end }
            val clippedPoints = clip(clip(points, visibleWidth, PdfPathPoint::x), visibleHeight, PdfPathPoint::y)
            val clipped = clippedPoints.filterIndexed { index, point -> index == 0 || point != clippedPoints[index - 1] }
                .let { pointsOnPage -> if (pointsOnPage.size > 1 && pointsOnPage.first() == pointsOnPage.last())
                    pointsOnPage.dropLast(1) else pointsOnPage }
            check(it, clipped.size in 3..64)
            PdfFillPath(clipped.first(), clipped.drop(1).map(PdfFillPathSegment::LineTo))
        } ?: if (fillLeft > 0f || fillRight < frameWidth) {
            PdfFillPath(PdfPathPoint(fillLeft, 0f), listOf(PdfPathPoint(fillRight, 0f),
                PdfPathPoint(fillRight, visibleHeight), PdfPathPoint(fillLeft, visibleHeight)).map(PdfFillPathSegment::LineTo))
        } else null
        val lines = border?.let {
            val leftEdge = maxOf(fillLeft - halfStroke, 0f)
            val rightEdge = minOf(fillLeft + width + halfStroke, frameWidth)
            val leftWidth = fillLeft + halfStroke - leftEdge
            val rightWidth = rightEdge - (fillLeft + width - halfStroke)
            fun edge(x: Float, y: Float, endX: Float, endY: Float, strokeWidth: Float): PdfLineDrawing {
                check(paint, strokeWidth in .1f..4f)
                return PdfLineDrawing(x, y, endX, endY, PdfLineStroke(strokeWidth, it.color), behindText = false)
            }
            val bottomEdge = minOf(height + halfStroke, visibleHeight)
            val bottomWidth = bottomEdge - (height - halfStroke)
            val leftCenter = leftEdge + leftWidth / 2f
            val rightCenter = rightEdge - rightWidth / 2f
            listOfNotNull(edge(leftEdge, halfStroke / 2f, rightEdge, halfStroke / 2f, halfStroke),
                edge(leftCenter, 0f, leftCenter, bottomEdge, leftWidth),
                if (rightWidth > 0f) edge(rightCenter, 0f, rightCenter, bottomEdge, rightWidth) else null,
                if (bottomWidth > 0f) edge(leftEdge, bottomEdge - bottomWidth / 2f,
                    rightEdge, bottomEdge - bottomWidth / 2f, bottomWidth) else null)
        }.orEmpty()
        val ink = PdfParagraph(listOf(PdfTextRun(" ", style.copy(size = 1f))),
            format = PdfParagraphFormat(exactLineHeight = 3f), borders = null, lines = lines)
        return PdfTextBox(frameLeft, 0f, frameWidth, visibleHeight, listOf(ink), PdfBoxAnchor.PAGE,
            padding = PdfMargins(0f, 0f, 0f, 0f), fill = fill).withDrawingOrder(order).withBackgroundPath(path)
    }

    fun matchesBodyRectangle(node: XmlElement): Boolean {
        val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
        fun XmlElement.child(namespace: String, local: String) =
            elements().singleOrNull { it.name == QName(namespace, local) }

        val anchor = node.child(wp, "anchor") ?: return false
        if (anchor.attribute("", "behindDoc") !in setOf("1", "true") || anchor.child(wp, "wrapNone") == null) return false
        val shape = anchor.child(a, "graphic")?.child(a, "graphicData")?.child(wps, "wsp") ?: return false
        return WordUnlabelledShape.isUnlabelledShape(shape) &&
            shape.child(wps, "spPr")?.child(a, "prstGeom")?.attribute("", "prst") == "rect"
    }

    fun readBodyRectangle(shape: XmlElement, extent: XmlElement, left: Float, top: Float, width: Float, height: Float,
                          page: PdfPage, order: PdfDrawingOrder, owner: String, style: PdfTextStyle, colors: WordThemeColors,
                          reject: (XmlElement, String) -> Nothing): PdfTextBox {
        fun check(node: XmlElement, valid: Boolean) {
            if (!valid || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(node, "Unsupported body backdrop property: ${node.name.localPart}")
        }

        fun children(node: XmlElement, namespace: String, vararg names: String): Map<String, XmlElement> {
            val children = node.elements()
            check(node, children.size == names.size && children.map { it.name }.toSet() == names.map { QName(namespace, it) }.toSet())
            return children.associateBy { it.name.localPart }
        }

        fun leaf(node: XmlElement, attributes: Map<QName, String> = emptyMap()) =
            check(node, node.attributes == attributes && node.elements().isEmpty())

        check(shape, shape.attributes.isEmpty() && WordUnlabelledShape.isUnlabelledShape(shape) &&
            left >= 0f && top in -72f..0f && width in (page.width * .75f)..page.width &&
            left + width <= page.width && height in 1f..page.height)
        val paint = children(shape, wps, "cNvSpPr", "spPr", "style", "bodyPr").getValue("spPr")
        check(paint, paint.attributes.isEmpty())
        val parts = children(paint, a, "xfrm", "prstGeom", "solidFill", "ln")
        fixedWordPresetSize(paint, extent, "body backdrop", "rect", reject)
        val stroke = parts.getValue("ln")
        check(stroke, stroke.attributes.isEmpty())
        leaf(children(stroke, a, "noFill").getValue("noFill"))
        val fill = WordFramePaint.fill(paint, colors, reject) ?: reject(paint, "A body backdrop requires an opaque fill")
        val blank = PdfParagraph(listOf(PdfTextRun(" ", style.copy(size = 1f))), spaceAfter = 0f,
            format = PdfParagraphFormat(exactLineHeight = 3f))
        return PdfTextBox(left, top, width, height, listOf(blank), PdfBoxAnchor.PARAGRAPH,
            padding = PdfMargins(0f, 0f, 0f, 0f), fill = fill).withDrawingOrder(order).withAnchorParagraph(owner)
    }

    private fun clip(points: List<PdfPathPoint>, limit: Float, coordinate: (PdfPathPoint) -> Float): List<PdfPathPoint> =
        buildList {
            if (points.isEmpty()) return@buildList
            var previous = points.last()
            for (point in points) {
                val start = coordinate(previous)
                val end = coordinate(point)
                if ((start <= limit) != (end <= limit)) {
                    val ratio = (limit - start) / (end - start)
                    add(PdfPathPoint(previous.x + (point.x - previous.x) * ratio, previous.y + (point.y - previous.y) * ratio))
                }
                if (end <= limit) add(point)
                previous = point
            }
        }
}
