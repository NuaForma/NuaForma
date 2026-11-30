package dev.nuaforma.docx.pdf

import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class NativeCellKeepNextTest {

    @TempDir lateinit var temporary: Path

    @Test
    fun `the leading cell determines whether an indivisible row stays with its successor`() {
        val support = NativeWordFeatureSupport(temporary)
        for ((paper, leadingHeight) in listOf("a4" to 11400, "letter" to 10400)) {
            val parts = PdfFixture.unzip(support.bytes("/note-separator-formatting/control/$paper/source.docx")).toMutableMap()
            val path = "word/document.xml"
            val document = parts.getValue(path).decodeToString()
            fun cell(text: String, keep: Boolean): String {
                val option = if (keep) "<w:keepNext/>" else ""
                return """<w:tc><w:tcPr><w:tcW w:w="3000" w:type="dxa"/></w:tcPr><w:p><w:pPr>$option</w:pPr><w:r><w:t>$text</w:t></w:r></w:p></w:tc>"""
            }
            for (keep in listOf("none", "middle", "last", "first", "visible")) {
                val rows = (1..4).joinToString("") { index ->
                    val flag = index == 2 && keep in setOf("middle", "visible") || index == 4 && keep == "last"
                    val first = cell("ROW_$index", index == 2 && keep == "first")
                    val second = cell(if (keep == "visible") "RIGHT_$index" else "", flag)
                    """<w:tr><w:trPr><w:cantSplit/><w:trHeight w:val="1000" w:hRule="atLeast"/></w:trPr>$first$second</w:tr>"""
                }
                val margins = listOf("top" to 0, "left" to 80, "bottom" to 0, "right" to 80).joinToString("") {
                    (side, width) -> """<w:$side w:w="$width" w:type="dxa"/>"""
                }
                val table = """<w:tbl><w:tblPr><w:tblW w:w="6000" w:type="dxa"/><w:tblLayout w:type="fixed"/><w:tblCellMar>$margins</w:tblCellMar></w:tblPr><w:tblGrid><w:gridCol w:w="3000"/><w:gridCol w:w="3000"/></w:tblGrid>$rows</w:tbl>"""
                val leading = """<w:p><w:pPr><w:spacing w:line="$leadingHeight" w:lineRule="exact"/></w:pPr><w:r><w:t>BEFORE</w:t></w:r></w:p>"""
                val trailing = "<w:p><w:r><w:t>AFTER</w:t></w:r></w:p>"
                val before = document.substringBefore("<w:body>") + "<w:body>"
                parts[path] = (before + leading + table + trailing + "<w:sectPr" + document.substringAfter("<w:sectPr")).toByteArray()
                val source = PdfFixture.zip(parts)
                val output = ByteArrayOutputStream()
                support.generate(source, "standard", output)
                Loader.loadPDF(output.toByteArray()).use { pdf ->
                    assertEquals(2, pdf.numberOfPages)
                    val expected = if (keep == "first") listOf(listOf("ROW_1"), listOf("ROW_2", "ROW_3", "ROW_4"))
                        else listOf(listOf("ROW_1", "ROW_2"), listOf("ROW_3", "ROW_4"))
                    for (page in 1..2) {
                        val text = PDFTextStripper().apply { startPage = page; endPage = page }.getText(pdf)
                        assertEquals(expected[page - 1], Regex("ROW_[1-4]").findAll(text).map { it.value }.toList())
                    }
                }
            }
        }
    }

}
