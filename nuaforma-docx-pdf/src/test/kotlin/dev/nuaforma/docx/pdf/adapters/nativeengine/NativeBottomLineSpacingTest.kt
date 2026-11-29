package dev.nuaforma.docx.pdf

import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class NativeBottomLineSpacingTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `trailing exact line leading can yield at the bottom without moving the glyphs`() {
        val support = NativeWordFeatureSupport(temporary)
        for (paper in listOf("a4", "letter")) for (soft in listOf(false, true)) {
            fun pdf(active: Boolean) = Loader.loadPDF(support.generate(template(support, paper, soft, active), "standard"))
            pdf(false).use { control -> pdf(true).use { qualified ->
                assertEquals(2, control.numberOfPages)
                assertEquals(2, qualified.numberOfPages)
                fun firstPage(document: org.apache.pdfbox.pdmodel.PDDocument): String =
                    PDFTextStripper().apply { endPage = 1 }.getText(document)
                val normal = firstPage(control)
                val limited = firstPage(qualified)
                assertTrue(normal.contains("LINE_12"))
                assertFalse(normal.contains("LINE_13"))
                assertTrue(limited.contains("LINE_13"))
                assertFalse(limited.contains("LINE_14"))
                val pattern = Regex("LINE_[0-9]+")
                val earlier = support.positions(control, pattern)
                val current = support.positions(qualified, pattern)
                for (line in 1..12) {
                    val key = "1:LINE_" + line.toString().padStart(2, '0')
                    assertEquals(earlier.getValue(key), current.getValue(key))
                }
            } }
        }
    }

    private fun template(support: NativeWordFeatureSupport, paper: String, soft: Boolean, active: Boolean): ByteArray {
        val parts = PdfFixture.unzip(support.bytes("/passive-office-package/$paper/source.docx")).toMutableMap()
        val source = parts.getValue("word/document.xml").decodeToString()
        val suffix = "<w:sectPr" + source.substringAfter("<w:sectPr")
        val spacing = """<w:pPr><w:widowControl w:val="0"/><w:spacing w:before="0" w:after="0" w:line="960" w:lineRule="exact"/></w:pPr>"""
        val lines = (1..24).map { number ->
            val label = "LINE_" + number.toString().padStart(2, '0')
            """<w:r><w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"/><w:sz w:val="20"/></w:rPr><w:t>$label</w:t></w:r>"""
        }
        val content = if (soft) "<w:p>$spacing${lines.joinToString("<w:r><w:br/></w:r>")}</w:p>"
            else lines.joinToString("") { "<w:p>$spacing$it</w:p>" }
        val bottom = if (paper == "a4") 2998 else 2000
        val margins = """<w:pgMar w:top="1440" w:bottom="$bottom" w:left="1440" w:right="1440" w:header="720" w:footer="720" w:gutter="0"/>"""
        parts["word/document.xml"] = (source.substringBefore("<w:body>") + "<w:body>" + content +
            suffix.replaceFirst(Regex("<w:pgMar\\b.*?/>", RegexOption.DOT_MATCHES_ALL), margins)).toByteArray()
        val settings = parts.getValue("word/settings.xml").decodeToString()
        val needle = requireNotNull(Regex("<w:compat(?:\\s[^>]*)?>").find(settings)).value
        val flag = if (active) "<w:suppressBottomSpacing/>" else """<w:suppressBottomSpacing w:val="0"/>"""
        parts["word/settings.xml"] = settings.replaceFirst(needle, needle + flag).toByteArray()
        return PdfFixture.zip(parts)
    }
}
