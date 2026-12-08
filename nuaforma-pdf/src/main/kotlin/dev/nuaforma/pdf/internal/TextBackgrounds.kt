package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.PdfBorder
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfFailureCode
import dev.nuaforma.pdf.PdfRenderException

internal object TextBackgrounds {

    fun rectangle(text: PositionedText, width: Float, height: Float): PositionedRectangle? {
        val color = text.style.background ?: return null
        val background = text.background ?: return null
        return rectangle(text, background, width, height, color, null)
    }

    fun border(text: PositionedText, width: Float, height: Float): PositionedRectangle? {
        val stroke = text.style.runBorder?.stroke ?: return null
        val geometry = text.runBorderBox ?: return null
        if (geometry.height <= 0f) reject("Run border exceeds line height", stroke.width, geometry.height + stroke.width)
        return rectangle(text, geometry, width, height, null, stroke)
    }

    private fun rectangle(text: PositionedText, box: TextBackground, width: Float, height: Float,
        color: PdfColor?, stroke: PdfBorder?): PositionedRectangle {
        val x = text.x + box.offset
        val top = text.baseline - box.ascent
        val bleed = (stroke?.width ?: 0f) / 2f
        val description = if (stroke == null) "Text background" else "Run border"
        if (x - bleed < -.001f) reject("$description exceeds physical left boundary", bleed - x, 0f)
        if (x + box.width + bleed > width + .001f) reject("$description exceeds physical right boundary", box.width + bleed, width - x)
        if (top - bleed < -.001f) reject("$description exceeds physical top boundary", bleed - top, 0f)
        if (top + box.height + bleed > height + .001f) reject("$description exceeds physical bottom boundary", box.height + bleed, height - top)
        return PositionedRectangle(x, top, box.width, box.height, color, stroke)
    }

    private fun reject(reason: String, required: Float, available: Float): Nothing =
        throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW, "$reason; required=$required pt; available=$available pt")

}
