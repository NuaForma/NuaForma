package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.*
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import dev.nuaforma.pdf.PdfTable
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import javax.imageio.ImageIO

class NativeWideFixedTableTest {
    @TempDir lateinit var temporary: Path

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `fixed grids extending into the body margin retain Word geometry`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        for (mode in listOf("12", "15")) for (kind in listOf("omitted", "zero", "positive", "negative")) {
            val profiles = if (paper == "a4" && mode == "15" && kind == "zero")
                listOf("standard", "pdfa-1b", "pdfa-2b", "pdfa-3b") else listOf("standard")
            support.verify("/wide-fixed-tables/$mode-$kind/$paper/", profiles, Regex("I[0-9]{2}[AB]"), 6)
        }
    }

    @Test
    fun `cleanup retains every qualified fixed grid byte for byte`() {
        val support = NativeWordFeatureSupport(temporary)
        for (mode in listOf("12", "15")) for (kind in listOf("omitted", "zero", "positive", "negative")) for (paper in listOf("a4", "letter")) {
            val source = support.bytes("/wide-fixed-tables/$mode-$kind/$paper/source.docx")
            val first = ByteArrayOutputStream()
            val context = GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT))
            assertTrue(support.provider.cleanTemplate(source.inputStream(), first, context).changes.isEmpty())
            assertArrayEquals(source, first.toByteArray())
            val second = ByteArrayOutputStream()
            assertTrue(support.provider.cleanTemplate(first.toByteArray().inputStream(), second, context).changes.isEmpty())
            assertArrayEquals(source, second.toByteArray())
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `automatic zero width with a fixed grid renders like its physical width control`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        val folder = "/wide-fixed-tables/15-zero/$paper/"
        val source = support.bytes(folder + "source.docx")
        val parts = PdfFixture.unzip(source)
        val document = parts.getValue("word/document.xml").decodeToString()
        val tableWidth = Regex("""<w:tblW\b[^>]*/>""")
        assertEquals(1, tableWidth.findAll(document).count())
        val modified = tableWidth.replace(document, """<w:tblW w:w="0" w:type="auto"/>""")
        val automatic = PdfFixture.zip(parts + ("word/document.xml" to modified.toByteArray()))
        val cleaned = ByteArrayOutputStream()
        val context = GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT))
        assertTrue(support.provider.cleanTemplate(automatic.inputStream(), cleaned, context).changes.isEmpty())
        assertArrayEquals(automatic, cleaned.toByteArray())
        Loader.loadPDF(support.generate(automatic, "standard")).use { native ->
            val golden = ImageIO.read(support.bytes(folder + "page-1.png").inputStream())
            assertEquals(1, native.numberOfPages)
            assertImagesMatch(golden, PDFRenderer(native).renderImageWithDPI(0, 96f)) {
                pixelTolerance = 0.0
                allowedDifferentPixelsPercent = 0.0
                threshold = 1
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `a complete outlined automatic column retains its width inside the page margin`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        val pageWidth = if (paper == "a4") 11906 else 12240
        val width = pageWidth - 2880 + 400
        fun overflow(source: ByteArray): Float = NativeDocxReader(GenerationContext()) { _, _, _ -> "fixture" }
            .read(source).blocks.filterIsInstance<PdfTable>().single().rightOverflow

        val automatic = outlinedColumn(support, paper, width, "autofit")
        assertEquals(19.6f, overflow(automatic), .002f)
        assertEquals(0f, overflow(outlinedColumn(support, paper, pageWidth + 180, "autofit")))
        val fixed = outlinedColumn(support, paper, width, "fixed")
        Loader.loadPDF(support.generate(fixed, "standard")).use { control ->
            Loader.loadPDF(support.generate(automatic, "standard")).use { result ->
                val markers = Regex("WIDE_FIELD|TAIL_FIELD|SECOND_ROW")
                val expected = support.positions(control, markers)
                assertEquals(3, expected.size)
                assertEquals(expected, support.positions(result, markers))
                assertImagesMatch(PDFRenderer(control).renderImageWithDPI(0, 96f),
                    PDFRenderer(result).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
    }

    private fun outlinedColumn(support: NativeWordFeatureSupport, paper: String, width: Int, layout: String): ByteArray {
        val parts = PdfFixture.unzip(support.bytes("/wide-fixed-tables/15-zero/$paper/source.docx"))
        val path = "word/document.xml"
        val original = parts.getValue(path).decodeToString()
        val pageWidth = if (paper == "a4") 11906 else 12240
        val pageHeight = if (paper == "a4") 16838 else 15840
        val edges = listOf("top", "left", "bottom", "right")
        val margins = edges.joinToString("") { """<w:$it w:w="0" w:type="dxa"/>""" }
        val borders = edges.joinToString("") { """<w:$it w:val="single" w:sz="4" w:color="000000"/>""" }
        val first = "WIDE_FIELD " + "Aaaaa ".repeat(if (paper == "a4") 12 else 13) + "TAIL_FIELD"
        val rows = listOf(first, "SECOND_ROW").joinToString("") { text ->
            """<w:tr><w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/>
            <w:tcBorders>$borders</w:tcBorders><w:tcMar>$margins</w:tcMar></w:tcPr>
            <w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="300" w:lineRule="exact"/></w:pPr>
            <w:r><w:rPr><w:sz w:val="20"/></w:rPr><w:t>$text</w:t></w:r></w:p></w:tc></w:tr>"""
        }
        val document = original.substringBefore("<w:body>") + """
            <w:body><w:tbl><w:tblPr><w:tblW w:w="$width" w:type="dxa"/><w:tblInd w:w="-8" w:type="dxa"/>
            <w:tblBorders><w:bottom w:val="single" w:sz="10" w:color="CCCCCC"/></w:tblBorders>
            <w:tblLayout w:type="$layout"/><w:tblCellMar>$margins</w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="$width"/></w:tblGrid>$rows</w:tbl>
            <w:sectPr><w:pgSz w:w="$pageWidth" w:h="$pageHeight"/>
            <w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/>
            </w:sectPr></w:body></w:document>
        """.trimIndent()
        return PdfFixture.zip(parts + (path to document.toByteArray()))
    }

    private fun rejected(support: NativeWordFeatureSupport, source: ByteArray, explanation: String) {
        for (profile in listOf("standard", "pdfa-3b")) {
            val output = ByteArrayOutputStream()
            val failure = assertThrows(GenerationException::class.java) { support.generate(source, profile, output) }
            assertEquals(0, output.size())
            assertEquals(RejectionReason.NATIVE_PDF_RENDER_REJECTED, failure.diagnostics.single().rejectionReason)
            assertTrue(failure.diagnostics.single().sourceContext?.explanation.orEmpty().contains(explanation), failure.diagnostics.toString())
        }
    }

    @Test
    fun `fixed tables cannot extend beyond the physical page or diverge from their declared grid`() {
        val support = NativeWordFeatureSupport(temporary)
        for (paper in listOf("a4", "letter")) {
            val source = "/wide-fixed-tables/15-zero/$paper/source.docx"
            val parts = PdfFixture.unzip(support.bytes(source)).toMutableMap()
            val original = parts.getValue("word/document.xml").decodeToString()
            val changed = original.replace(Regex("""(<w:tblW\b[^>]*\bw:w=")[0-9]+""")) { "${it.groupValues[1]}12000" }
                .replace(Regex("""(<w:(?:gridCol|tcW)\b[^>]*\bw:w=")[0-9]+""")) { "${it.groupValues[1]}6000" }
            assertNotEquals(original, changed)
            parts["word/document.xml"] = changed.toByteArray()
            rejected(support, PdfFixture.zip(parts), "Table exceeds its containing width")
            fun addTwips(xml: String, count: Int): String {
                val width = Regex("""<w:tblW\b[^>]*\bw:w="([0-9]+)"""").find(xml)!!.groups[1]!!
                return xml.replaceRange(width.range, (width.value.toInt() + count).toString())
            }
            val rounded = PdfFixture.zip(parts + ("word/document.xml" to addTwips(original, 1).toByteArray()))
            Loader.loadPDF(support.generate(rounded, "standard")).use { native ->
                assertEquals(1, native.numberOfPages)
                val golden = ImageIO.read(support.bytes("/wide-fixed-tables/15-zero/$paper/page-1.png").inputStream())
                assertImagesMatch(golden, PDFRenderer(native).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
            support.rejectChanged(source, "word/document.xml", "tbl") { addTwips(it, 10) }
        }
    }

    @Test
    fun `nested cells and legacy page bands keep their width limit`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes("/wide-fixed-tables/15-zero/a4/source.docx")).toMutableMap()
        val original = parts.getValue("word/document.xml").decodeToString()
        val table = Regex("<w:tbl>.*?</w:tbl>", RegexOption.DOT_MATCHES_ALL).find(original)!!.value
        val firstCell = Regex("<w:tc>.*?</w:tcPr>", RegexOption.DOT_MATCHES_ALL).find(original)!!
        parts["word/document.xml"] = original.replaceRange(firstCell.range, firstCell.value + table).toByteArray()
        val nested = PdfFixture.zip(parts)
        val model = NativeDocxReader(GenerationContext(), { _, _, _ -> "fixture" }).read(nested)
        val inner = model.blocks.filterIsInstance<PdfTable>().single().rows.first().cells.first().blocks.filterIsInstance<PdfTable>().single()
        assertEquals(0f, inner.rightOverflow)
        rejected(support, nested, "Table exceeds its containing width")

        val relationship = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        parts["word/document.xml"] = original.replace("<w:sectPr>", "<w:sectPr><w:headerReference xmlns:r=\"$relationship\" w:type=\"default\" r:id=\"wideHeader\"/>")
            .replace("<w:pgMar ", "<w:pgMar w:header=\"720\" ").toByteArray()
        parts["word/header1.xml"] = ("<w:hdr xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" + table + "</w:hdr>").toByteArray()
        parts["word/_rels/document.xml.rels"] = parts.getValue("word/_rels/document.xml.rels").decodeToString()
            .replace("</Relationships>", "<Relationship Id=\"wideHeader\" Type=\"$relationship/header\" Target=\"header1.xml\"/></Relationships>").toByteArray()
        parts["[Content_Types].xml"] = parts.getValue("[Content_Types].xml").decodeToString()
            .replace("</Types>", "<Override PartName=\"/word/header1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml\"/></Types>").toByteArray()
        val header = PdfFixture.zip(parts)
        val band = NativeDocxReader(GenerationContext(), { _, _, _ -> "fixture" }).read(header).flow!!.header!!
        assertTrue(band.blocks.filterIsInstance<PdfTable>().single().rightOverflow in 23f..24f)

        val settings = parts.getValue("word/settings.xml").decodeToString()
        val legacy = settings.replace("w:val=\"15\"", "w:val=\"12\"")
        assertNotEquals(settings, legacy)
        val legacyHeader = PdfFixture.zip(parts + ("word/settings.xml" to legacy.toByteArray()))
        val legacyBand = NativeDocxReader(GenerationContext(), { _, _, _ -> "fixture" }).read(legacyHeader).flow!!.header!!
        assertEquals(0f, legacyBand.blocks.filterIsInstance<PdfTable>().single().rightOverflow)
        rejected(support, legacyHeader, "Table exceeds its containing width")
    }

}
