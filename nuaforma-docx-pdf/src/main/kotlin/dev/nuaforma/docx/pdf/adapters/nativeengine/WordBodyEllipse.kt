package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.*
import javax.xml.namespace.QName

/** A fixed Word oval that paints independently of its owning body paragraph. */
internal object WordBodyEllipse {
    private const val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val wps = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"

    fun matchesDrawing(node: XmlElement): Boolean {
        val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
        val shape = node.child(wp, "anchor")?.child(drawing, "graphic")?.child(drawing, "graphicData")?.child(wps, "wsp")
            ?: return false
        return matches(shape)
    }

    fun matches(shape: XmlElement): Boolean =
        shape.child(wps, "spPr")?.child(drawing, "prstGeom")?.attribute("", "prst") == "ellipse" &&
            WordUnlabelledShape.isUnlabelledShape(shape)

    fun read(shape: XmlElement, extent: XmlElement, left: Float, top: Float, page: PdfPage, order: PdfDrawingOrder,
        owner: String, placeholder: PdfTextStyle, theme: XmlElement?, colors: WordThemeColors,
        reject: (XmlElement, String) -> Nothing): PdfTextBox {
        fun only(node: XmlElement, namespace: String, names: Set<String>) {
            val children = node.elements().map { it.name }
            if (children.toSet().size != children.size || children.any { it.namespaceURI != namespace || it.localPart !in names } ||
                node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(node, "Unexpected child in Word body ellipse")
        }

        only(shape, wps, setOf("cNvSpPr", "spPr", "style", "bodyPr"))
        if (!matches(shape) || shape.attributes.isNotEmpty())
            reject(shape, "A body ellipse requires unlabelled fixed geometry")
        val paint = requireNotNull(shape.child(wps, "spPr"))
        only(paint, drawing, setOf("xfrm", "prstGeom", "solidFill", "ln"))
        if (paint.attributes.isNotEmpty() && paint.attributes != mapOf(QName("bwMode") to "auto"))
            reject(paint, "Unsupported ellipse paint mode")
        val (width, height) = fixedWordPresetSize(paint, extent, "body ellipse", "ellipse", reject)
        val fill = WordFramePaint.fill(paint, colors, reject) ?: reject(paint, "A body ellipse requires an opaque fill")
        val reference = requireNotNull(shape.child(wps, "style")?.child(drawing, "lnRef"))
        val explicitLine = paint.child(drawing, "ln")
        val border = if (explicitLine == null || explicitLine.elements().isEmpty() &&
            explicitLine.children.filterIsInstance<XmlText>().all { it.text.isBlank() }) {
            val inherited = WordFramePaint.outline(reference, null, theme, colors, reject)
            val width = explicitLine?.attribute("", "w")
            if (width == null && explicitLine?.attributes.orEmpty().isEmpty()) inherited
            else {
                val line = requireNotNull(explicitLine)
                val widthEmu = width?.toLongOrNull()?.takeIf { it in 1_270..50_800 && line.attributes.size == 1 }
                    ?: reject(line, "Unsupported ellipse outline width")
                inherited?.copy(width = widthEmu / 12_700f) ?: reject(line, "Missing inherited ellipse outline paint")
            }
        } else WordFramePaint.cellOutline(explicitLine, reference, theme, colors, reject)

        val halfStroke = (border?.width ?: 0f) / 2f
        if (left < halfStroke || top < halfStroke || left + width + halfStroke > page.width + .001f ||
            top + height + halfStroke > page.height + .001f)
            reject(extent, "The ellipse paint bounds exceed the physical page")
        val rx = width / 2f
        val ry = height / 2f
        val kappa = .5522848f
        fun p(x: Float, y: Float) = PdfPathPoint(rx + halfStroke + x, ry + halfStroke + y)
        val path = PdfFillPath(p(0f, -ry), listOf(
            PdfFillPathSegment.CubicTo(p(kappa * rx, -ry), p(rx, -kappa * ry), p(rx, 0f)),
            PdfFillPathSegment.CubicTo(p(rx, kappa * ry), p(kappa * rx, ry), p(0f, ry)),
            PdfFillPathSegment.CubicTo(p(-kappa * rx, ry), p(-rx, kappa * ry), p(-rx, 0f)),
            PdfFillPathSegment.CubicTo(p(-rx, -kappa * ry), p(-kappa * rx, -ry), p(0f, -ry)),
        ))
        val blank = PdfParagraph(listOf(PdfTextRun(" ", placeholder.copy(size = 1f))), 0f, 0f,
            PdfParagraphFormat(exactLineHeight = 3f))
        return PdfTextBox(left - halfStroke, top - halfStroke, width + 2f * halfStroke, height + 2f * halfStroke,
            listOf(blank), padding = PdfMargins(0f, 0f, 0f, 0f), fill = fill, border = border)
            .withBackgroundPath(path).withDrawingOrder(order).withAnchorParagraph(owner)
    }

    private fun XmlElement.child(namespace: String, name: String) = elements().singleOrNull { it.name == QName(namespace, name) }
}
