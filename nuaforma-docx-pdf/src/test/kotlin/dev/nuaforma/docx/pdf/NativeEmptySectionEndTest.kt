package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.pdf.PdfPageNumber
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTable
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.nio.file.Path

class NativeEmptySectionEndTest {
    @TempDir lateinit var temporary: Path

    @ParameterizedTest(name = "{0}")
    @CsvSource("A4,11906,16838,48,530", "Letter,12240,15840,45,372")
    fun `empty table section terminators do not consume an extra page`(
        format: String, width: Int, height: Int, fillerCount: Int, firstLine: Int,
    ) {
        val support = NativeWordFeatureSupport(temporary)
        val profiles = listOf("standard", "pdfa-3b")
        for (profile in profiles) {
            fun pages(properties: String, contents: String): List<String> = Loader.loadPDF(support.generate(
                source(width, height, fillerCount, firstLine, properties, contents), profile,
            )).use { pdf ->
                (1..pdf.numberOfPages).map { page ->
                    PDFTextStripper().apply { startPage = page; endPage = page }.getText(pdf).trim()
                }
            }

            val ordinary = pages("", "")
            assertEquals(2, ordinary.size, "$format $profile")
            assertTrue(ordinary.first().contains("TABLE_END"), "$format $profile")
            assertEquals("NEXT_SECTION", ordinary.last())

            val forced = pages("<w:pageBreakBefore/>", "")
            assertEquals(listOf(ordinary.first(), "", ordinary.last()), forced, "$format $profile")

            val visible = pages("", """<w:r><w:t>VISIBLE_SECTION_END</w:t></w:r>""")
            assertEquals(listOf(ordinary.first(), "VISIBLE_SECTION_END", ordinary.last()), visible, "$format $profile")
        }
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource("A4,11906,16838,48,530", "Letter,12240,15840,45,372")
    fun `a blank mark after a full table does not add a portrait page before landscape`(
        format: String, width: Int, height: Int, fillerCount: Int, firstLine: Int,
    ) {
        val support = NativeWordFeatureSupport(temporary)
        for (start in listOf("", """<w:type w:val="continuous"/>""")) {
            for (contents in listOf("", "<w:r><w:t>VISIBLE_SECTION_END</w:t></w:r>")) {
                val template = source(width, height, fillerCount, firstLine, "", contents, nextLandscape = true,
                    firstSectionStart = start, nextSectionStart = start)
                Loader.loadPDF(support.generate(template, "standard")).use { pdf ->
                    assertEquals(if (contents.isEmpty()) 2 else 3, pdf.numberOfPages, format)
                    assertTrue(pdf.getPage(0).mediaBox.width < pdf.getPage(0).mediaBox.height)
                    val final = pdf.getPage(pdf.numberOfPages - 1).mediaBox
                    assertTrue(final.width > final.height)
                    if (contents.isNotEmpty()) assertTrue(PDFTextStripper().apply {
                        startPage = 2
                        endPage = 2
                    }.getText(pdf).contains("VISIBLE_SECTION_END"))
                }
            }
        }
    }

    @Test
    fun `the last landscape table omits its unpainted document end mark and retains visible text`() {
        fun lastBlock(mark: String) = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(
            source(11906, 16838, 48, 530, "", "", nextLandscape = true, finalTableEnd = mark),
        ).pageSequences.last().blocks.last()

        assertTrue(lastBlock("") is PdfTable)
        assertTrue(lastBlock("<w:r><w:t>VISIBLE_FINAL_MARK</w:t></w:r>") is PdfParagraph)
    }

    @Test
    fun `a suppressed portrait section mark still collapses spacing before its landscape successor`() {
        for ((after, before, expected) in listOf(Triple(0, 240, 12f), Triple(160, 240, 4f), Triple(480, 240, 0f), Triple(480, 720, 12f))) {
            val document = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(
                source(11906, 16838, 48, 530, "", "", nextLandscape = true, markAfter = after, nextBefore = before),
            )
            assertTrue(document.pageSequences.first().blocks.last() is PdfTable)
            val next = document.pageSequences.last().blocks.first() as PdfParagraph
            assertEquals(expected, next.spaceBefore)
        }
    }

    @Test
    fun `an inherited ordinary page number does not create a page for a landscape section end mark`() {
        val relations = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val margins = """<w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"
            w:header="708" w:footer="708"/>"""
        val portrait = """<w:pgSz w:w="11906" w:h="16838"/>"""
        val landscape = """<w:pgSz w:w="15840" w:h="12240" w:orient="landscape"/>"""
        val reference = """<w:footerReference w:type="default" r:id="footer"/>"""
        val prior = """<w:p><w:pPr><w:sectPr>$reference$portrait$margins</w:sectPr></w:pPr><w:r><w:t>Prior</w:t></w:r></w:p>"""
        val table = """<w:tbl><w:tblPr><w:tblW w:w="9600" w:type="dxa"/><w:tblLayout w:type="fixed"/><w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/><w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="9600"/></w:tblGrid><w:tr><w:tc><w:tcPr><w:tcW w:w="9600" w:type="dxa"/></w:tcPr>
            ${line("TABLE_END")}</w:tc></w:tr></w:tbl>"""
        val later = line("NEXT_SECTION") + "<w:sectPr>$portrait$margins</w:sectPr>"
        fun model(visible: Boolean, footerText: String = "", after: Int = 0, spacing: Int = 240) = PdfFixture.parts().let { parts ->
            val result = if (visible) "<w:r><w:t>Visible mark</w:t></w:r>" else ""
            val boundary = """<w:p><w:pPr><w:spacing w:before="0" w:after="$after" w:line="$spacing" w:lineRule="auto"/>
                <w:sectPr>$landscape$margins</w:sectPr></w:pPr>$result</w:p>"""
            parts["word/document.xml"] = """<w:document xmlns:w="${PdfFixture.W}" xmlns:r="$relations">
                <w:body>$prior$table$boundary$later</w:body></w:document>""".toByteArray()
            parts["word/footer1.xml"] = """<w:ftr xmlns:w="${PdfFixture.W}"><w:p>$footerText<w:fldSimple w:instr="PAGE">
                <w:r><w:t>1</w:t></w:r></w:fldSimple></w:p><w:p/></w:ftr>""".toByteArray()
            val rels = "word/_rels/document.xml.rels"
            val link = """<Relationship Id="footer" Type="$relations/footer" Target="footer1.xml"/>"""
            parts[rels] = parts.getValue(rels).decodeToString().replace("</Relationships>", "$link</Relationships>").toByteArray()
            val manifest = "[Content_Types].xml"
            val type = """<Override PartName="/word/footer1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/>"""
            parts[manifest] = parts.getValue(manifest).decodeToString().replace("</Types>", "$type</Types>").toByteArray()
            NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
        }

        val document = model(false)
        assertEquals(3, document.pageSequences.size)
        val middle = document.pageSequences[1]
        assertTrue(middle.blocks.single() is PdfTable)
        assertTrue(middle.flow?.footer?.blocks.orEmpty().filterIsInstance<PdfParagraph>().any { paragraph ->
            paragraph.runs.any { it is PdfPageNumber }
        })
        assertTrue(model(false, after = 200, spacing = 276).pageSequences[1].blocks.single() is PdfTable)
        assertTrue(model(false, after = 480).pageSequences[1].blocks.last() is PdfParagraph)
        assertTrue(model(true).pageSequences[1].blocks.last() is PdfParagraph)
        assertTrue(model(false, "<w:r><w:t>Footer label</w:t></w:r>").pageSequences[1].blocks.last() is PdfParagraph)
    }

    private fun source(width: Int, height: Int, fillerCount: Int, firstLine: Int, properties: String, contents: String,
                       nextLandscape: Boolean = false, finalTableEnd: String? = null, markAfter: Int = 560,
                       nextBefore: Int = 0, firstSectionStart: String = "", nextSectionStart: String = ""): ByteArray {
        val section = """<w:sectPr><w:pgSz w:w="$width" w:h="$height"/>""" +
            """<w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134"/></w:sectPr>"""
        val tableWidth = width - 2268
        val table = """<w:tbl><w:tblPr><w:tblW w:w="$tableWidth" w:type="dxa"/><w:tblLayout w:type="fixed"/>""" +
            """<w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>""" +
            """<w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar></w:tblPr>""" +
            """<w:tblGrid><w:gridCol w:w="$tableWidth"/></w:tblGrid><w:tr><w:tc>""" +
            """<w:tcPr><w:tcW w:w="$tableWidth" w:type="dxa"/></w:tcPr>""" +
            line("TABLE_START") + line("TABLE_END") + "</w:tc></w:tr></w:tbl>"
        val markSpacing = if (nextLandscape) """<w:spacing w:before="120" w:after="$markAfter" w:line="240" w:lineRule="auto"/>"""
            else spacing(256)
        val firstSection = section.replace("<w:sectPr>", "<w:sectPr>$firstSectionStart")
        val terminator = "<w:p><w:pPr>$properties$markSpacing$firstSection</w:pPr>$contents</w:p>"
        val parts = PdfFixture.parts()
        val savedNext = section.replace("<w:sectPr>", "<w:sectPr>$nextSectionStart")
        val nextSection = if (nextLandscape) savedNext.replace("w:w=\"$width\" w:h=\"$height\"",
            "w:w=\"$height\" w:h=\"$width\" w:orient=\"landscape\"") else savedNext
        parts["word/styles.xml"] = parts.getValue("word/styles.xml").decodeToString()
            .replace("DejaVu Sans", "Liberation Sans").replace("""w:val="22"""", """w:val="20"""").toByteArray()
        val finalTable = finalTableEnd?.let { "$table<w:p><w:pPr>$markSpacing</w:pPr>$it</w:p>" }.orEmpty()
        val next = line("NEXT_SECTION").replace("w:before=\"0\"", "w:before=\"$nextBefore\"")
        parts["word/document.xml"] = ("""<w:document xmlns:w="${PdfFixture.W}"><w:body>""" +
            line("FIRST_SECTION", firstLine) + line("BODY_FILLER").repeat(fillerCount) + table + terminator +
            next + finalTable + nextSection + "</w:body></w:document>").toByteArray()
        return PdfFixture.zip(parts)
    }

    private fun line(text: String, height: Int = 280) =
        "<w:p><w:pPr>${spacing(height)}</w:pPr><w:r><w:t>$text</w:t></w:r></w:p>"

    private fun spacing(height: Int) = """<w:spacing w:before="0" w:after="0" w:line="$height" w:lineRule="exact"/>"""
}
