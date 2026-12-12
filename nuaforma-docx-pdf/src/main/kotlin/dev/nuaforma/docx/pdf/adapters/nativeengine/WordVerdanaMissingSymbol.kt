package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.pdf.PdfBorder
import dev.nuaforma.pdf.PdfInline
import dev.nuaforma.pdf.PdfMargins
import dev.nuaforma.pdf.PdfRectangleRun
import dev.nuaforma.pdf.PdfTextRun
import java.awt.Font
import java.awt.font.FontRenderContext
import java.awt.geom.AffineTransform
import java.awt.geom.Area
import java.awt.geom.Rectangle2D

/** Reproduce the missing-glyph outline Word uses for a legacy bullet typed as Verdana text. */
internal object WordVerdanaMissingSymbol {
    const val character: Char = '\uF0B7'

    fun matches(font: Font): Boolean {
        if (!font.family.equals("Verdana", ignoreCase = true) || font.canDisplay(character)) return false
        val context = FontRenderContext(AffineTransform(), false, true)
        val missing = font.deriveFont(16f).createGlyphVector(context, intArrayOf(font.missingGlyphCode))
        if (missing.getGlyphMetrics(0).advance != 16f) return false
        val expected = Area(Rectangle2D.Float(2f, -12f, 12f, 12f))
        expected.subtract(Area(Rectangle2D.Float(3f, -11f, 10f, 10f)))
        return expected.equals(Area(missing.outline))
    }

    fun inline(run: PdfTextRun): List<PdfInline> {
        val size = run.style.size
        val stroke = size / 16f
        val width = size * .75f - stroke
        val halfStroke = stroke / 2f
        val sideBearing = size / 8f + halfStroke
        val outline = PdfRectangleRun(width, width, PdfBorder(stroke, run.style.color),
            PdfMargins(halfStroke, sideBearing, halfStroke, sideBearing))
        return buildList {
            run.text.split(character).forEachIndexed { index, text ->
                if (index != 0) add(outline)
                if (text.isNotEmpty()) add(run.copy(text = text))
            }
        }
    }
}
