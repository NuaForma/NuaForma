package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.PdfBorder
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfLineStyle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class WordTableBorderWidthsTest {
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val source = ConversionXml(GenerationContext())
    private val reject: (XmlElement, String) -> Nothing = { _, message -> throw IllegalArgumentException(message) }

    @Test
    fun `the six point limit preserves valid solid widths and rejects wider table strokes`() {
        val colors = WordThemeColors(null, reject)
        fun read(units: Int) = WordTableBorders.read(source.read(
            """<w:top xmlns:w="$word" w:val="single" w:sz="$units" w:color="03A783"/>""".toByteArray()), colors, reject)
        val color = PdfColor(3, 167, 131)
        assertEquals(PdfBorder(.5f, color), read(4))
        assertEquals(PdfBorder(4f, color), read(32))
        assertEquals(PdfBorder(6f, color), read(48))
        assertThrows(IllegalArgumentException::class.java) { read(49) }
        assertThrows(IllegalArgumentException::class.java) { PdfBorder(6.125f, color) }
    }
    @Test
    fun `small gap cell borders preserve their full occupied width and declared order`() {
        fun edge(style: String, size: Int, side: String = "left") = source.read(
            """<w:$side xmlns:w="$word" w:val="$style" w:sz="$size" w:color="03A783"/>""".toByteArray())
        val thinThick = edge("thinThickSmallGap", 24)
        val thickThin = edge("thickThinSmallGap", 12)
        assertEquals(PdfLineStyle.THIN_THICK_SMALL_GAP, WordTableBorders.compoundStyle(thinThick))
        assertEquals(PdfLineStyle.THICK_THIN_SMALL_GAP, WordTableBorders.compoundStyle(thickThin))
        assertEquals(11, WordTableBorders.borderNumber(thinThick))
        assertEquals(12, WordTableBorders.borderNumber(thickThin))
        val color = PdfColor(3, 167, 131)
        assertEquals(PdfBorder(4.5f, color), WordTableBorders.compoundCell(thinThick, PdfLineStyle.THIN_THICK_SMALL_GAP, reject))
        assertEquals(PdfBorder(3f, color), WordTableBorders.compoundCell(thickThin, PdfLineStyle.THICK_THIN_SMALL_GAP, reject))
        for (unsupported in listOf(edge("thinThickSmallGap", 33), edge("thinThickSmallGap", 24, "insideV"))) {
            assertThrows(IllegalArgumentException::class.java) {
                WordTableBorders.compoundCell(unsupported, PdfLineStyle.THIN_THICK_SMALL_GAP, reject)
            }
        }
    }

}
