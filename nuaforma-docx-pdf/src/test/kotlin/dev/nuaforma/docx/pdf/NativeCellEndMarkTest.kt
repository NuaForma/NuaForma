package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import dev.nuaforma.pdf.PdfTable
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class NativeCellEndMarkTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `hiding a blank final marker reduces only its line and respects a row floor`() {
        val visible = markers(mark = 72)
        val hidden = markers(mark = 72, toggle = "<w:hideMark/>")
        assertTrue(distance(visible) - distance(hidden) > 40f)
        val minimum = markers(mark = 72, toggle = "<w:hideMark/>", rowFloor = 300)
        assertEquals(15f, distance(minimum) - distance(hidden), .05f)
        assertEquals(visible, markers(mark = 72, toggle = """<w:hideMark w:val="off"/>"""))
        val retainedParagraph = markers(mark = 72, toggle = "<w:hideMark/>", precedingText = true)
        assertTrue(retainedParagraph.containsKey("FIRST_TEXT"))
        assertTrue(distance(retainedParagraph) - distance(hidden) > 10f)
    }

    @Test
    fun `the hidden empty marker contributes neither its line nor its paragraph spacing`() {
        for (preceding in listOf(false, true)) {
            val hidden = markers(mark = 72, toggle = "<w:hideMark/>", precedingText = preceding)
            val spacedHidden = markers(mark = 72, toggle = "<w:hideMark/>", precedingText = preceding, markerSpacing = 180)
            val spacedVisible = markers(mark = 72, precedingText = preceding, markerSpacing = 180)
            assertEquals(hidden, spacedHidden)
            assertTrue(distance(spacedVisible) - distance(spacedHidden) > 40f)
        }
    }

    @Test
    fun `hiding a large mark in a populated cell retains the visible text and its ordinary line`() {
        val ordinary = markers(mark = 22, populated = true)
        val hidden = markers(mark = 72, populated = true, toggle = "<w:hideMark/>")
        assertEquals(ordinary.keys, hidden.keys)
        assertTrue(hidden.containsKey("CELL_TEXT"))
        assertEquals(distance(ordinary), distance(hidden), .15f)
    }

    @Test
    fun `modern table cells take line height from visible runs and retain large blank marks`() {
        val ordinary = markers(mark = 22, populated = true, modern = true)
        val large = markers(mark = 72, populated = true, modern = true)
        assertEquals(ordinary, large)
        val blank = markers(mark = 72, modern = true)
        assertTrue(distance(blank) - distance(ordinary) > 20f)
    }

    @Test
    fun `hiding the end mark in a merged origin retains all of its printed paragraphs`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes(source)).toMutableMap()
        val original = parts.getValue(part).decodeToString()
        fun render(toggle: String) = Loader.loadPDF(support.generate(PdfFixture.zip(parts.apply {
            val base = fixture(original, "", 22, true, null, true)
            val ordinary = row(paragraph("FIRST_TEXT", 22) + paragraph("CELL_TEXT", 22), "", null)
            val merge = row(paragraph("FIRST_TEXT", 22) + paragraph("CELL_TEXT", 22),
                """<w:vMerge w:val="restart"/>$toggle""", null) + row(paragraph("", 22), "<w:vMerge/>", 280)
            put(part, base.replace(ordinary, merge).toByteArray())
        }), "standard"))
        render("").use { expected -> render("<w:hideMark/>").use { actual ->
            assertEquals(1, actual.numberOfPages)
            val text = PDFTextStripper().getText(actual)
            assertEquals(PDFTextStripper().getText(expected), text)
            for (marker in listOf("FIRST_TEXT", "CELL_TEXT", "AFTER_CELL")) assertTrue(text.contains(marker))
            assertImagesMatch(PDFRenderer(expected).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                pixelTolerance = 0.0
                allowedDifferentPixelsPercent = 0.0
                threshold = 1
            }
        } }
    }

    @Test
    fun `an empty merged origin can omit its mark while retaining the row floor`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes(source)).toMutableMap()
        val original = parts.getValue(part).decodeToString()
        fun render(mark: Int, hide: Boolean) = Loader.loadPDF(support.generate(PdfFixture.zip(parts.apply {
            val base = fixture(original, "", mark, false, 900, false)
            val ordinary = row(paragraph("", mark), "", 900)
            val toggle = if (hide) "<w:hideMark/>" else ""
            val merge = row(paragraph("", mark), """<w:vMerge w:val="restart"/>$toggle""", 900) +
                row(paragraph("", 22), "<w:vMerge/>", 400)
            put(part, base.replace(ordinary, merge).toByteArray())
        }), "standard"))
        render(22, false).use { expected -> render(120, true).use { actual ->
            assertEquals(1, actual.numberOfPages)
            fun visibleText(pdf: org.apache.pdfbox.pdmodel.PDDocument) = PDFTextStripper().getText(pdf).lines().filter(String::isNotBlank)
            assertEquals(visibleText(expected), visibleText(actual))
            assertImagesMatch(PDFRenderer(expected).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                pixelTolerance = 0.0
                allowedDifferentPixelsPercent = 0.0
                threshold = 1
            }
        } }
    }

    @Test
    fun `an empty merged cell keeps the origin top and the continuation bottom`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes(source)).toMutableMap()
        val original = parts.getValue(part).decodeToString()
        val settings = "word/settings.xml"
        parts[settings] = parts.getValue(settings).decodeToString().replace("</w:settings>",
            """<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat></w:settings>""").toByteArray()
        fun edge(side: String, width: Int) = """<w:$side w:val="single" w:sz="$width" w:color="000000"/>"""
        val sides = edge("left", 8) + edge("right", 8)
        val hideMark = "<w:hideMark/>"
        val originEdges = "<w:tcBorders>${edge("top", 4)}$sides${edge("bottom", 8)}</w:tcBorders>"
        val lastEdges = """<w:tcBorders><w:top w:val="nil"/>$sides${edge("bottom", 4)}</w:tcBorders>"""
        val merged = row(paragraph("\u00a0", 22), """<w:vMerge w:val="restart"/>$hideMark$originEdges""", 500) +
            row(paragraph("", 22), "<w:vMerge/>$hideMark$lastEdges", 500)
        val source = fixture(original, "", 22, false, 500, false)
            .replace(row(paragraph("", 22), "", 500), merged)
        parts[part] = source.toByteArray()
        val table = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }
            .read(PdfFixture.zip(parts)).blocks.filterIsInstance<PdfTable>().single()
        val cell = table.rows[1].cells.single()
        assertEquals(2, cell.rowSpan)
        assertEquals(.5f, cell.borders?.top?.border?.width)
        assertEquals(.5f, cell.borders?.bottom?.border?.width)
        assertEquals(1f, cell.borders?.left?.border?.width)
    }

    @Test
    fun `invalid original cell mark toggles are diagnosed on the cell property`() {
        val support = NativeWordFeatureSupport(temporary)
        for (invalid in listOf("""<w:hideMark val="1"/>""", """<w:hideMark w:val="unknown"/>""",
            "<w:hideMark/><w:hideMark/>", "<w:hideMark>text</w:hideMark>")) {
            support.rejectChanged(source, part, "hideMark") { fixture(it, invalid, 24, false, null, false) }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `an omitted cell mark preserves simple numbering and visible footnote references`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        for (withNote in listOf(true, false)) {
            val fixture = if (withNote) "note-separator-formatting/control" else "word-numbering-style/inherited-without-effects"
            fun render(hidden: Boolean) = Loader.loadPDF(support.generate(
                cellWithReference(support.bytes("/$fixture/$paper/source.docx"), withNote, hidden), "standard"))
            render(false).use { control ->
                render(true).use { actual ->
                    assertEquals(1, actual.numberOfPages)
                    val text = PDFTextStripper().getText(actual)
                    assertEquals(PDFTextStripper().getText(control), text)
                    assertTrue(text.contains("AFTER_CELL"))
                    assertTrue(text.contains("CELL_CONTENT"))
                    assertImagesMatch(PDFRenderer(control).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                        pixelTolerance = 0.0
                        allowedDifferentPixelsPercent = 0.0
                        threshold = 1
                    }
                }
            }
        }
    }

    @Test
    fun `coincident black numbering shadow keeps PDF pixels and other shadows are diagnosed`() {
        val support = NativeWordFeatureSupport(temporary)
        for (paper in listOf("a4", "letter")) {
            val source = cellWithReference(support.bytes("/word-numbering-style/inherited-without-effects/$paper/source.docx"), false, true)
            val parts = PdfFixture.unzip(source).toMutableMap()
            val name = "word/numbering.xml"
            val numbering = parts.getValue(name).decodeToString()
            val ink = """<w:color w:val="000000"/>"""
            val effect = """<e:shadow xmlns:e="http://schemas.microsoft.com/office/word/2010/wordml" e:blurRad="0" e:dist="0" e:dir="0" e:sx="0" e:sy="0" e:kx="0" e:ky="0" e:algn="none"><e:srgbClr e:val="000000"/></e:shadow>"""
            fun withEffect(mark: String): ByteArray {
                val level = requireNotNull(Regex("""<w:lvl w:ilvl="0"[^>]*>.*?</w:lvl>""", RegexOption.DOT_MATCHES_ALL).find(numbering)).value
                val replacement = if ("</w:rPr>" !in level) level.replace("</w:lvl>", "<w:rPr>$ink$mark</w:rPr></w:lvl>")
                    else level.replace(Regex("""<w:color\b[^>]*/>"""), "").replace("</w:rPr>", "$ink$mark</w:rPr>")
                parts[name] = numbering.replaceFirst(level, replacement).toByteArray()
                return PdfFixture.zip(parts)
            }
            Loader.loadPDF(support.generate(withEffect(""), "standard")).use { expected ->
                Loader.loadPDF(support.generate(withEffect(effect), "standard")).use { actual ->
                    assertEquals(expected.numberOfPages, actual.numberOfPages)
                    for (page in 0 until expected.numberOfPages) assertImagesMatch(
                        PDFRenderer(expected).renderImageWithDPI(page, 96f), PDFRenderer(actual).renderImageWithDPI(page, 96f)) {
                        pixelTolerance = 0.0
                        allowedDifferentPixelsPercent = 0.0
                        threshold = 1
                    }
                }
            }
            for (active in listOf(effect.replace("000000", "DD0000"), effect.replace("e:dist=\"0\"", "e:dist=\"100\""))) {
                val output = ByteArrayOutputStream()
                val error = assertThrows(GenerationException::class.java) {
                    support.generate(withEffect(active), "standard", output)
                }
                assertEquals(name, error.diagnostics.single().part)
                assertEquals(0, output.size())
            }
        }
    }

    private fun cellWithReference(source: ByteArray, withNote: Boolean, hidden: Boolean): ByteArray {
        val parts = PdfFixture.unzip(source).toMutableMap()
        val xml = parts.getValue(part).decodeToString()
        val list = if (withNote) "" else """<w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr>"""
        val note = if (withNote) """<w:r><w:rPr><w:vertAlign w:val="superscript"/></w:rPr><w:footnoteReference w:id="1"/></w:r>""" else ""
        val flag = if (hidden) "<w:hideMark/>" else ""
        val tableStart = """<w:tbl><w:tblPr><w:tblW w:w="4000" w:type="dxa"/><w:tblLayout w:type="fixed"/>
            <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="0" w:type="dxa"/>
            <w:bottom w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="4000"/></w:tblGrid>"""
        val mark = if (hidden) 72 else 22
        fun cell(text: String, markSize: Int, suffix: String = "", toggle: String = "") = row(
            paragraph(text, markSize).replace("<w:pPr>", "<w:pPr>$list").replace("</w:p>", "$suffix</w:p>"), toggle, null)
        val tail = "<w:sectPr" + xml.substringAfter("<w:sectPr")
        val section = if (withNote && hidden) tail.replace("</w:sectPr>", """<w15:footnoteColumns xmlns:w15="http://schemas.microsoft.com/office/word/2012/wordml" w:val="1"/></w:sectPr>""") else tail
        val leading = if (withNote) "" else cell("LIST_FIRST", 22)
        parts[part] = (xml.substringBefore("<w:body>") + "<w:body>" + tableStart + leading +
            cell("CELL_CONTENT", mark, note, flag) + cell("AFTER_CELL", 22) + "</w:tbl>" + section).toByteArray()
        return PdfFixture.zip(parts)
    }

    private fun distance(markers: Map<String, NativeWordFeatureSupport.Position>) =
        markers.getValue("AFTER_CELL").y - markers.getValue("BEFORE_CELL").y

    private fun markers(mark: Int, toggle: String = "", populated: Boolean = false, rowFloor: Int? = null,
        precedingText: Boolean = false, markerSpacing: Int = 0, modern: Boolean = false): Map<String, NativeWordFeatureSupport.Position> {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes(source)).toMutableMap()
        parts[part] = fixture(parts.getValue(part).decodeToString(), toggle, mark, populated, rowFloor, precedingText, markerSpacing).toByteArray()
        if (modern) {
            val settings = "word/settings.xml"
            parts[settings] = parts.getValue(settings).decodeToString().replace(
                "</w:settings>",
                """<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat></w:settings>""",
            ).toByteArray()
        }
        return Loader.loadPDF(support.generate(PdfFixture.zip(parts), "standard")).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            support.positions(pdf, Regex("BEFORE_CELL|AFTER_CELL|CELL_TEXT|FIRST_TEXT"))
        }
    }

    private fun fixture(xml: String, toggle: String, mark: Int, populated: Boolean, rowFloor: Int?, precedingText: Boolean, markerSpacing: Int = 0): String {
        val previous = if (precedingText) paragraph("FIRST_TEXT", 22) else ""
        val cellContent = previous + paragraph(if (populated) "CELL_TEXT" else "", mark, markerSpacing)
        return xml.substringBefore("<w:body>") +
            """<w:body><w:tbl><w:tblPr><w:tblW w:w="4000" w:type="dxa"/><w:tblLayout w:type="fixed"/>""" +
            """<w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="0" w:type="dxa"/>""" +
            """<w:bottom w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar></w:tblPr>""" +
            """<w:tblGrid><w:gridCol w:w="4000"/></w:tblGrid>""" +
            row(paragraph("BEFORE_CELL", 22), "", 280) + row(cellContent, toggle, rowFloor) +
            row(paragraph("AFTER_CELL", 22), "", 280) + "</w:tbl><w:sectPr>" + xml.substringAfter("<w:sectPr>")
    }

    private fun row(content: String, toggle: String, height: Int?): String {
        val rowMinimum = height?.let { """<w:trPr><w:trHeight w:val="$it" w:hRule="atLeast"/></w:trPr>""" }.orEmpty()
        return """<w:tr>$rowMinimum<w:tc><w:tcPr><w:tcW w:type="dxa" w:w="4000"/>$toggle</w:tcPr>$content</w:tc></w:tr>"""
    }

    private fun paragraph(text: String, mark: Int, spacing: Int = 0): String {
        val run = if (text.isEmpty()) "" else """<w:r><w:rPr><w:sz w:val="22"/></w:rPr><w:t>$text</w:t></w:r>"""
        return """<w:p><w:pPr><w:spacing w:before="$spacing" w:after="$spacing" w:line="240" w:lineRule="auto"/>""" +
            """<w:rPr><w:sz w:val="$mark"/></w:rPr></w:pPr>$run</w:p>"""
    }

    private companion object {
        const val source = "/floating-drawings/control/a4/source.docx"
        const val part = "word/document.xml"
    }
}
