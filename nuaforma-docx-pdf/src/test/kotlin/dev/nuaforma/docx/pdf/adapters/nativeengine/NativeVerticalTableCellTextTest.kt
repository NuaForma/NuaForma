package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativeVerticalTableCellTextTest {
    private fun read(direction: String, continuationDirection: String = direction, height: Int = 1080): PdfDocument {
        fun cell(text: String, mode: String? = null, merge: String? = null, alignment: String = "left"): String {
            val orientation = mode?.let { """<w:textDirection w:val="$it"/>""" }.orEmpty()
            val mergeRule = merge?.let { """<w:vMerge w:val="$it"/>""" }.orEmpty()
            return """<w:tc><w:tcPr><w:tcW w:w="1600" w:type="dxa"/>$mergeRule$orientation</w:tcPr>
                <w:p><w:pPr><w:jc w:val="$alignment"/><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="exact"/></w:pPr>
                <w:r><w:t>$text</w:t></w:r></w:p></w:tc>"""
        }
        val rowProperties = """<w:trPr><w:cantSplit/><w:trHeight w:val="$height" w:hRule="atLeast"/></w:trPr>"""
        val table = """<w:tbl><w:tblPr><w:tblW w:w="3200" w:type="dxa"/><w:tblLayout w:type="fixed"/>
            <w:tblCellMar><w:top w:w="80" w:type="dxa"/><w:left w:w="160" w:type="dxa"/>
            <w:bottom w:w="120" w:type="dxa"/><w:right w:w="200" w:type="dxa"/></w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="1600"/><w:gridCol w:w="1600"/></w:tblGrid>
            <w:tr>$rowProperties${cell("UP", direction, "restart")}${cell("FIRST")}</w:tr>
            <w:tr>$rowProperties${cell("", continuationDirection, "continue")}${cell("LAST", direction, alignment = "right")}</w:tr></w:tbl>"""
        val parts = PdfFixture.parts()
        val document = parts.getValue("word/document.xml").decodeToString()
        parts["word/document.xml"] = (document.substringBefore("<w:body>") + "<w:body>$table<w:sectPr" +
            document.substringAfter("<w:sectPr")).toByteArray()
        return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
    }

    @Test
    fun `rotated content retains text and runs upward in a vertically merged body cell`() {
        val model = read("btLr")
        val table = model.blocks.single() as PdfTable
        val cell = table.rows.first().cells.first()
        assertEquals(2, cell.rowSpan)
        assertEquals(PdfCellTextDirection.BOTTOM_TO_TOP, cell.textDirection)
        assertEquals(PdfCellTextDirection.HORIZONTAL, table.rows.first().cells.last().textDirection)
        assertEquals(PdfCellTextDirection.HORIZONTAL, (read("lrTb").blocks.single() as PdfTable).rows.first().cells.first().textDirection)
        val font = requireNotNull(javaClass.getResourceAsStream("/own-engine-fonts/LiberationSans-Regular.ttf")).use { it.readBytes() }
        Loader.loadPDF(PdfEngine().render(model, listOf(PdfFont("regular", font)))).use { pdf ->
            val upward = mutableListOf<TextPosition>()
            val text = object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    if (text.textMatrix.shearY > .5f) upward += text
                    super.processTextPosition(text)
                }
            }.getText(pdf)
            assertTrue(text.contains("FIRST")) { text }
            assertEquals("UPLAST", upward.joinToString("") { it.unicode })
            assertEquals(upward[0].textMatrix.translateX, upward[1].textMatrix.translateX, .01f)
            assertTrue(upward[1].textMatrix.translateY > upward[0].textMatrix.translateY)
        }
    }

    @Test
    fun `a continuation cannot change a merged cell direction and unknown directions fail at source`() {
        assertThrows(IllegalArgumentException::class.java) { read("btLr", "lrTb") }
        assertThrows(IllegalArgumentException::class.java) { read("tbLrV") }
    }
}
