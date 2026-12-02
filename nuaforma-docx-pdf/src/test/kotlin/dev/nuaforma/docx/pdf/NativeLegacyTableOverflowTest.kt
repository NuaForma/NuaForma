package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class NativeLegacyTableOverflowTest {
    @TempDir lateinit var temporary: Path

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `legacy signed percentage and automatic widths retain Word placement`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        for (kind in listOf("autofit-physical", "fit-contents", "percent-50", "percent-100")) for (sign in listOf("negative", "zero")) {
            val folder = "/legacy-table-overflow/12-$kind-$sign/$paper/"
            val golden = if (kind != "autofit-physical") folder + "page-1.png"
                else if (sign == "negative") "/signed-table-indent/12-truncate/$paper/page-1.png"
                else "/implicit-table-indent/12-explicit/$paper/page-1.png"
            val profiles = if (kind == "percent-100" && paper == "a4")
                listOf("standard", "pdfa-1b", "pdfa-2b", "pdfa-3b") else listOf("standard")
            support.verify(folder, profiles, Regex("I[0-9]{2}[AB]"), 6, golden = golden)
        }
    }

    @Test
    fun `cleanup retains supported percentage widths without changing template bytes`() {
        val support = NativeWordFeatureSupport(temporary)
        val context = GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT))
        for (sign in listOf("negative", "zero")) {
            val source = support.bytes("/legacy-table-overflow/12-percent-100-$sign/a4/source.docx")
            val output = ByteArrayOutputStream()
            assertTrue(support.provider.cleanTemplate(source.inputStream(), output, context).changes.isEmpty())
            assertArrayEquals(source, output.toByteArray())
            val again = ByteArrayOutputStream()
            assertTrue(support.provider.cleanTemplate(output.toByteArray().inputStream(), again, context).changes.isEmpty())
            assertArrayEquals(output.toByteArray(), again.toByteArray())
        }
    }

    @Test
    fun `source percentage preference cannot place the table beyond the physical page`() {
        val support = NativeWordFeatureSupport(temporary)
        val source = support.bytes("/legacy-table-overflow/12-percent-100-zero/a4/source.docx")
        val parts = PdfFixture.unzip(source).toMutableMap()
        val original = parts.getValue("word/document.xml").decodeToString()
        val changed = original.replace(Regex("""(<w:pgMar\b[^>]*\bw:right=")[0-9]+""")) { "${it.groupValues[1]}0" }
        assertNotEquals(original, changed)
        parts["word/document.xml"] = changed.toByteArray()
        val output = ByteArrayOutputStream()
        val failure = assertThrows(GenerationException::class.java) { support.generate(PdfFixture.zip(parts), "standard", output) }
        assertEquals(0, output.size())
        assertEquals(DiagnosticCodes.UNSUPPORTED_INPUT, failure.diagnostics.single().code)
        assertEquals(RejectionReason.NATIVE_PDF_RENDER_REJECTED, failure.diagnostics.single().rejectionReason)
    }

    @Test
    fun `legacy automatic spanning table keeps heavy outer rules and thin inside rules`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes("/legacy-table-overflow/12-percent-100-zero/a4/source.docx"))
        val part = "word/document.xml"
        val settingsPart = "word/settings.xml"
        val original = parts.getValue(part).decodeToString()
        val mode = """<w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="14"/>"""
        val settings = parts.getValue(settingsPart).decodeToString()
            .replace(Regex("""<w:compatSetting[^>]*w:name="compatibilityMode"[^>]*/>"""), "")
            .replace("</w:compat>", "$mode</w:compat>")
        fun edge(name: String) = """<w:$name w:val="single" w:sz="${if (name.startsWith("inside")) 4 else 12}" w:color="auto"/>"""
        fun fixture(width: Int): ByteArray {
            fun cell(span: Int, marker: String): String {
                val spanNode = if (span == 2) """<w:gridSpan w:val="2"/>""" else ""
                return """<w:tc><w:tcPr><w:tcW w:w="${width * span}" w:type="dxa"/>$spanNode</w:tcPr>
                    <w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="280" w:lineRule="exact"/></w:pPr><w:r>
                    <w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"/><w:sz w:val="22"/></w:rPr>
                    <w:t>$marker</w:t></w:r></w:p></w:tc>"""
            }
            val rules = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") { edge(it) }
            val column = """<w:gridCol w:w="$width"/>"""
            val xml = original.substringBefore("<w:body>") + """<w:body><w:tbl><w:tblPr>
                <w:tblW w:w="0" w:type="auto"/><w:tblInd w:w="0" w:type="dxa"/><w:tblBorders>$rules</w:tblBorders>
                <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>
                <w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar>
                </w:tblPr><w:tblGrid>$column$column</w:tblGrid>
                <w:tr>${cell(2, "TOP_CELL")}</w:tr><w:tr>${cell(1, "LEFT_CELL")}${cell(1, "RIGHT_CELL")}</w:tr>
                <w:tr>${cell(2, "BOTTOM_CELL")}</w:tr></w:tbl><w:sectPr><w:pgSz w:w="11906" w:h="16838"/>
                <w:pgMar w:top="720" w:right="720" w:bottom="720" w:left="720" w:header="360" w:footer="360" w:gutter="0"/>
                </w:sectPr></w:body></w:document>"""
            return PdfFixture.zip(parts + (part to xml.toByteArray()) + (settingsPart to settings.toByteArray()))
        }

        Loader.loadPDF(support.generate(fixture(5341), "standard")).use { pdf ->
            val markers = support.positions(pdf, Regex("(?:TOP|LEFT|RIGHT|BOTTOM)_CELL"))
            assertEquals(4, markers.size)
            assertEquals(36f, markers.getValue("LEFT_CELL").x, .03f)
            assertEquals(267.05f, markers.getValue("RIGHT_CELL").x - markers.getValue("LEFT_CELL").x, .03f)
            val image = PDFRenderer(pdf).renderImageWithDPI(0, 288f)
            val ink = (140..215).filter { row -> (image.getRGB(400, row) and 255) < 64 }
            val outside = ink.takeWhile { it < 156 }
            assertTrue(outside.size >= 5, "The heavy rule stays at the outer edge")
            assertTrue(ink.size - outside.size in 1..3, "The shared inside rule retains its smaller stroke")
        }
        val output = ByteArrayOutputStream()
        assertThrows(GenerationException::class.java) { support.generate(fixture(5120), "standard", output) }
        assertEquals(0, output.size())
    }
}
