package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class NativeTableFormulaTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `directional formulas recalculate the nearest run and add referenced cells`() {
        val support = NativeWordFeatureSupport(temporary)
        val picture = """ \# "$#,##0.00""""
        val input = source(support, listOf(
            listOf("label", "2", "3", formula("PRODUCT(LEFT)", picture)),
            listOf("2", "", "7", formula("PRODUCT(LEFT)", picture)),
            listOf("", "", "summary", formula("SUM(ABOVE)", picture)),
            listOf("", "", "total", formula("D1 + D2", picture)),
        ))
        Loader.loadPDF(support.generate(input, "pdfa-3b")).use { pdf ->
            val text = PDFTextStripper().getText(pdf)
            for (expected in listOf("$6.00", "$7.00", "$13.00")) assertTrue(text.contains(expected), text)
            assertTrue(Regex("\\$13\\.00").findAll(text).count() == 2, text)
            assertFalse(text.contains("99999"), text)
        }
    }

    @Test
    fun `circular and external formula references reject at the original field`() {
        val support = NativeWordFeatureSupport(temporary)
        for (code in listOf("A1 + B1", "[external]A1 + B1")) {
            val input = source(support, listOf(listOf(formula(code), "3")))
            val failure = assertThrows<GenerationException> { support.generate(input, "standard") }
            val diagnostic = failure.diagnostics.single()
            assertTrue(diagnostic.part == "word/document.xml")
            assertTrue(diagnostic.sourceContext?.path?.contains("fldChar") == true)
        }
    }

    private fun formula(code: String, picture: String = ""): String =
        """<w:r><w:fldChar w:fldCharType="begin"/></w:r>""" +
            """<w:r><w:instrText xml:space="preserve"> =$code$picture </w:instrText></w:r>""" +
            """<w:r><w:fldChar w:fldCharType="separate"/></w:r>""" +
            """<w:r><w:t>99999</w:t></w:r><w:r><w:fldChar w:fldCharType="end"/></w:r>"""

    private fun source(support: NativeWordFeatureSupport, rows: List<List<String>>): ByteArray {
        val parts = PdfFixture.unzip(support.bytes("/word-numbering-style/heading-direct-zero/a4/source.docx"))
        val part = "word/document.xml"
        val original = parts.getValue(part).decodeToString()
        val columns = rows.first().size
        val grid = """<w:tblGrid>${"""<w:gridCol w:w="1500"/>""".repeat(columns)}</w:tblGrid>"""
        val margins = listOf("top", "left", "bottom", "right").joinToString("", "<w:tblCellMar>", "</w:tblCellMar>") {
            """<w:$it w:type="dxa" w:w="60"/>"""
        }
        val properties = """<w:tblPr><w:tblW w:type="dxa" w:w="${columns * 1500}"/><w:tblLayout w:type="fixed"/>$margins</w:tblPr>"""
        val tableRows = rows.joinToString("") { row ->
            row.joinToString("", "<w:tr>", "</w:tr>") { value ->
                val content = when {
                    value.isEmpty() -> ""
                    value.startsWith("<w:r>") -> value
                    else -> "<w:r><w:t>$value</w:t></w:r>"
                }
                """<w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1500"/></w:tcPr><w:p>$content</w:p></w:tc>"""
            }
        }
        val xml = original.substringBefore("<w:body>") + "<w:body><w:tbl>$properties$grid$tableRows</w:tbl>" +
            "<w:sectPr>" + original.substringAfter("<w:sectPr>")
        return PdfFixture.zip(parts + (part to xml.toByteArray()))
    }
}
