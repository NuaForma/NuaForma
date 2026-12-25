package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfFillPath
import dev.nuaforma.pdf.PdfFillPathSegment
import dev.nuaforma.pdf.PdfMargins
import dev.nuaforma.pdf.PdfPathPoint
import java.awt.BasicStroke
import java.awt.geom.Path2D
import javax.xml.namespace.QName
import kotlin.math.abs

/** The DrawingML rectangular callout's pointer can extend beyond its text rectangle. */
internal object WordWedgeCallout {
    private const val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"

    data class Bounds(val width: Float, val height: Float, val extensions: PdfMargins, val path: PdfFillPath)

    fun read(geometry: XmlElement, width: Float, height: Float, stroke: Float,
        reject: (XmlElement, String) -> Nothing,
    ): Bounds {
        if (geometry.attributes != mapOf(QName("prst") to "wedgeRectCallout") || hasText(geometry))
            reject(geometry, "Invalid rectangular callout geometry")
        val list = geometry.elements().singleOrNull()
        if (geometry.elements().isNotEmpty() &&
            (list?.name != QName(drawing, "avLst") || list.attributes.isNotEmpty() || hasText(list)))
            reject(geometry, "Invalid rectangular callout adjustments")
        val adjustments = mutableMapOf<String, Int>()
        for (guide in list?.elements().orEmpty()) {
            val name = guide.attribute("", "name")
            val formula = guide.attribute("", "fmla")
            val adjustment = formula?.takeIf { it.startsWith("val ") }?.substring(4)?.toIntOrNull()
            if (guide.name != QName(drawing, "gd") || name !in setOf("adj1", "adj2") || adjustment == null ||
                guide.attributes.size != 2 || guide.elements().isNotEmpty() || hasText(guide) ||
                adjustments.putIfAbsent(requireNotNull(name), adjustment) != null)
                reject(guide, "Invalid rectangular callout adjustment")
        }
        val shiftX = (adjustments["adj1"] ?: -20_833) / 100_000f
        val shiftY = (adjustments["adj2"] ?: 62_500) / 100_000f
        val tipX = width * (.5f + shiftX)
        val tipY = height * (.5f + shiftY)
        val verticalPointer = abs(shiftY) > abs(shiftX)
        val startX = width * (if (shiftX > 0) 7 else 2) / 12
        val endX = width * (if (shiftX > 0) 10 else 5) / 12
        val startY = height * (if (shiftY > 0) 7 else 2) / 12
        val endY = height * (if (shiftY > 0) 10 else 5) / 12
        val points = buildList {
            add(0f to 0f)
            if (verticalPointer && shiftY <= 0f) addAll(listOf(startX to 0f, tipX to tipY, endX to 0f))
            add(width to 0f)
            if (!verticalPointer && shiftX > 0f) addAll(listOf(width to startY, tipX to tipY, width to endY))
            add(width to height)
            if (verticalPointer && shiftY > 0f) addAll(listOf(endX to height, tipX to tipY, startX to height))
            add(0f to height)
            if (!verticalPointer && shiftX <= 0f) addAll(listOf(0f to endY, tipX to tipY, 0f to startY))
        }
        val path = Path2D.Float().apply {
            moveTo(0f, 0f)
            points.drop(1).forEach { (x, y) -> lineTo(x, y) }
            closePath()
        }
        val ink = if (stroke > 0f) BasicStroke(stroke, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER)
            .createStrokedShape(path).bounds2D else path.bounds2D
        val inset = stroke / 2f
        val left = maxOf(0f, -ink.minX.toFloat(), -points.minOf { it.first } + inset)
        val top = maxOf(0f, -ink.minY.toFloat(), -points.minOf { it.second } + inset)
        val right = maxOf(0f, ink.maxX.toFloat() - width, points.maxOf { it.first } - width + inset)
        val bottom = maxOf(0f, ink.maxY.toFloat() - height, points.maxOf { it.second } - height + inset)
        val outerWidth = width + left + right
        val outerHeight = height + top + bottom
        if (outerWidth !in 1f..14_400f || outerHeight !in 1f..14_400f)
            reject(geometry, "Rectangular callout exceeds supported frame bounds")
        fun local(point: Pair<Float, Float>) = PdfPathPoint(point.first + left, point.second + top)
        return Bounds(outerWidth, outerHeight, PdfMargins(top, right, bottom, left),
            PdfFillPath(local(points.first()), points.drop(1).map { PdfFillPathSegment.LineTo(local(it)) }))
    }

    private fun hasText(element: XmlElement) = element.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }
}
