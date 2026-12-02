package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTableAlignment
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativeLegacyRightCellBorderTest {
    @Test
    fun `identical solid cell strokes receive the same right clearance as a table-level grid`() {
        val direct = read(drawOnCells = true)
        val shared = read(drawOnCells = false)
        assertEquals(PdfTableAlignment.RIGHT, direct.alignment)
        assertEquals(listOf(120f, 60f), direct.columnWidths)
        assertEquals(shared.leftIndent, direct.leftIndent)
        assertEquals(shared.rightOverflow, direct.rightOverflow)
        assertEquals(4.25f, direct.rightOverflow)
    }

    @Test
    fun `an incomplete or unequal direct grid still requires a qualified right-edge rule`() {
        for (incomplete in listOf(false, true)) {
            assertThrows(NativeDocxReadException::class.java) {
                read(drawOnCells = true, lastEdge = if (incomplete) "" else edge("right", "C0C0C0"))
            }
        }
    }

    private fun edge(side: String, color: String = "BFBFBF") =
        """<w:$side w:val="single" w:sz="4" w:color="$color"/>"""

    private fun read(drawOnCells: Boolean, lastEdge: String = edge("right")): PdfTable {
        val parts = PdfFixture.parts()
        val part = "word/document.xml"
        val original = parts.getValue(part).decodeToString()
        val shared = if (drawOnCells) "" else
            listOf("top", "left", "bottom", "right", "insideH", "insideV")
                .joinToString("", prefix = "<w:tblBorders>", postfix = "</w:tblBorders>") { edge(it) }
        fun cell(width: Int, right: String = edge("right")): String {
            val direct = if (drawOnCells) "<w:tcBorders>${edge("top")}${edge("left")}${edge("bottom")}$right</w:tcBorders>" else ""
            return """<w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/>$direct</w:tcPr>
                <w:p><w:r><w:t>Cell</w:t></w:r></w:p></w:tc>"""
        }
        val body = """<w:tbl><w:tblPr><w:tblW w:w="3600" w:type="dxa"/><w:jc w:val="right"/>$shared
            <w:tblLayout w:type="fixed"/><w:tblCellMar><w:top w:w="40" w:type="dxa"/>
            <w:left w:w="80" w:type="dxa"/><w:bottom w:w="40" w:type="dxa"/><w:right w:w="80" w:type="dxa"/>
            </w:tblCellMar></w:tblPr><w:tblGrid><w:gridCol w:w="2400"/><w:gridCol w:w="1200"/></w:tblGrid>
            <w:tr>${cell(2400)}${cell(1200)}</w:tr><w:tr>${cell(2400)}${cell(1200, lastEdge)}</w:tr></w:tbl>"""
        parts[part] = (original.substringBefore("<w:body>") + "<w:body>$body<w:sectPr" + original.substringAfter("<w:sectPr")).toByteArray()
        return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).blocks.single() as PdfTable
    }
}
