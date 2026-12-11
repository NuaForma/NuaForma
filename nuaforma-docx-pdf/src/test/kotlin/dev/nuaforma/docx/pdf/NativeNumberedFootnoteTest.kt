package dev.nuaforma.docx.pdf

import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path

class NativeNumberedFootnoteTest {
    @TempDir lateinit var temporary: Path

    @ParameterizedTest
    @ValueSource(strings = ["word/document.xml", "word/footnotes.xml"])
    fun `ordinary footnote calls and labels do not activate East Asian punctuation overflow`(part: String) {
        val support = NativeWordFeatureSupport(temporary)
        val original = PdfFixture.unzip(support.bytes("/note-separator-formatting/control/a4/source.docx"))
        val flag = """<w:overflowPunct w:val="1"/>"""
        val source = original.getValue(part).decodeToString()
        val flagged = if (part == "word/document.xml") source.replaceFirst("<w:p><w:r><w:t>CALL01</w:t>",
            "<w:p><w:pPr>$flag</w:pPr><w:r><w:t>CALL01</w:t>") else source.replaceFirst(
            """<w:footnote w:id="1"><w:p><w:pPr><w:pStyle w:val="NoteText" />""",
            """<w:footnote w:id="1"><w:p><w:pPr><w:pStyle w:val="NoteText" />$flag""")
        assertTrue(flagged != source)
        assertSamePages(support, PdfFixture.zip(original), PdfFixture.zip(original + (part to flagged.toByteArray())))
    }

    @ParameterizedTest
    @ValueSource(strings = ["keepNext", "keepLines"])
    fun `a leading inline page break preserves numbered note placement and paragraph keeps`(keep: String) {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val original = PdfFixture.unzip(support.bytes("/note-separator-formatting/control/a4/source.docx"))
        val source = original.getValue(part).decodeToString()
        val before = "<w:p><w:r><w:t>Before the forced page change.</w:t></w:r></w:p>"
        val target = "<w:p><w:r><w:t>CALL01</w:t>"
        assertTrue(source.contains(target))
        fun template(flag: String, inline: String) = PdfFixture.zip(original + (part to source.replaceFirst(target,
            "$before<w:p><w:pPr><w:$keep/>$flag</w:pPr>$inline<w:r><w:t>CALL01</w:t>").toByteArray()))
        assertSamePages(support, template("<w:pageBreakBefore/>", ""), template("", """<w:r><w:br w:type="page"/></w:r>"""))
    }

    private fun assertSamePages(support: NativeWordFeatureSupport, controlSource: ByteArray, candidateSource: ByteArray) {
        Loader.loadPDF(support.generate(controlSource, "standard")).use { before ->
            Loader.loadPDF(support.generate(candidateSource, "standard")).use { after ->
                assertEquals(before.numberOfPages, after.numberOfPages)
                val control = PDFRenderer(before)
                val candidate = PDFRenderer(after)
                for (page in 0 until before.numberOfPages) {
                    assertImagesMatch(control.renderImageWithDPI(page, 96f), candidate.renderImageWithDPI(page, 96f)) {
                        pixelTolerance = 0.0
                        allowedDifferentPixelsPercent = 0.0
                        threshold = 1
                    }
                }
            }
        }
    }

    @Test
    fun listNumberingAndFootnotesKeepTheirIndependentLabelsAndNavigation() {
        val support = NativeWordFeatureSupport(temporary)
        for (paper in listOf("a4", "letter")) {
            val source = numberedSource(support, paper)
            for (profile in listOf("standard", "pdfa-3b")) {
                Loader.loadPDF(support.generate(source, profile)).use { pdf ->
                    val positions = support.positions(pdf, Regex("""(?:CALL01|CALL12|1\.|2\.)"""))
                    val first = positions.getValue("1:CALL01")
                    val firstNumber = positions.getValue("1:1.")
                    val lastNumber = positions.getValue("2:2.")
                    assertEquals(18f, first.x - firstNumber.x, .2f)
                    assertEquals(firstNumber.x, lastNumber.x, .2f)
                    val destinations = pdf.documentCatalog.names.dests.names
                    for (note in listOf(1, 12)) {
                        assertTrue(destinations.containsKey("source-footnote$note"))
                        assertTrue(destinations.containsKey("source-footnote$note-call"))
                    }
                    assertTrue(pdf.pages.sumOf { it.annotations.size } >= 24)
                }
            }
        }
    }

    private fun numberedSource(support: NativeWordFeatureSupport, paper: String): ByteArray {
        val parts = PdfFixture.unzip(support.bytes("/note-separator-formatting/control/$paper/source.docx")).toMutableMap()
        val lists = PdfFixture.unzip(support.bytes("/word-numbering-style/control0/$paper/source.docx"))
        parts["word/numbering.xml"] = lists.getValue("word/numbering.xml")
        val overrides = """<Override PartName="/word/numbering.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml"/>"""
        val relation = """<Relationship Id="numberingFixture" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering" Target="numbering.xml"/>"""
        insert(parts, "[Content_Types].xml", "</Types>", overrides)
        insert(parts, "word/_rels/document.xml.rels", "</Relationships>", relation)
        val properties = """<w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>"""
        val part = "word/document.xml"
        var document = parts.getValue(part).decodeToString()
        for (mark in listOf("CALL01", "CALL12")) {
            val start = "<w:p><w:r><w:t>$mark</w:t>"
            assertTrue(document.contains(start), mark)
            document = document.replaceFirst(start, "<w:p>$properties<w:r><w:t>$mark</w:t>")
        }
        parts[part] = document.toByteArray()
        return PdfFixture.zip(parts)
    }

    private fun insert(parts: MutableMap<String, ByteArray>, name: String, before: String, value: String) {
        val xml = parts.getValue(name).decodeToString()
        assertTrue(xml.contains(before), name)
        parts[name] = xml.replaceFirst(before, "$value$before").toByteArray()
    }
}
