package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfMargins
import dev.nuaforma.pdf.PdfPage
import dev.nuaforma.pdf.PdfPageEdge
import dev.nuaforma.pdf.PdfPageFrame

internal object PageFrameBands {
    fun rectangles(frame: PdfPageFrame, page: PdfPage): List<PositionedRectangle> {
        val outside = requireNotNull(frame.wideOuterEdges)
        val wide = frame.border.width
        val thin = wide / 2f
        fun width(edge: PdfPageEdge) = if (edge in outside) wide else thin
        val outerInk = PdfMargins(width(PdfPageEdge.TOP), width(PdfPageEdge.RIGHT),
            width(PdfPageEdge.BOTTOM), width(PdfPageEdge.LEFT))
        val gap = PdfMargins(thin, thin, thin, thin)
        val innerInk = PdfMargins(wide + thin - outerInk.top, wide + thin - outerInk.right,
            wide + thin - outerInk.bottom, wide + thin - outerInk.left)
        return buildList {
            var edges = frame.offsets
            for ((band, color) in listOf(outerInk to frame.border.color, gap to PdfColor(255, 255, 255), innerInk to frame.border.color)) {
                val innerTop = edges.top + band.top
                val innerBottom = page.height - edges.bottom - band.bottom
                val fullWidth = page.width - edges.left - edges.right
                add(PositionedRectangle(edges.left, edges.top, fullWidth, band.top, color, null))
                add(PositionedRectangle(edges.left, innerBottom, fullWidth, band.bottom, color, null))
                add(PositionedRectangle(edges.left, innerTop, band.left, innerBottom - innerTop, color, null))
                add(PositionedRectangle(page.width - edges.right - band.right, innerTop, band.right, innerBottom - innerTop, color, null))
                edges = PdfMargins(innerTop, edges.right + band.right, edges.bottom + band.bottom, edges.left + band.left)
            }
        }
    }
}
