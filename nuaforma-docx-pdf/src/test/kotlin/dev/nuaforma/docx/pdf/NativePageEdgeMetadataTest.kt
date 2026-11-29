package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path

class NativePageEdgeMetadataTest {
    @TempDir lateinit var temporary: Path

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `first-line spacing option is inert for automatic lines and footnotes use the single body column`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        fun render(top: String = "", footnotes: String = "") =
            Loader.loadPDF(support.generate(template(support, paper, top, footnotes), "standard"))
        render().use { reference ->
            assertEquals(1, reference.numberOfPages)
            val expected = PDFRenderer(reference).renderImageWithDPI(0, 96f)
            for (columns in listOf("", noteColumns("0"), noteColumns("1"))) {
                render("<w:suppressTopSpacing/>", columns).use { actual ->
                    assertEquals(1, actual.numberOfPages)
                    assertImagesMatch(expected, PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                        pixelTolerance = 0.0
                        allowedDifferentPixelsPercent = 0.0
                        threshold = 1
                    }
                }
            }
        }
    }

    @Test
    fun `reject active minimum or exact first-line layout and unsupported footnote columns precisely`() {
        val support = NativeWordFeatureSupport(temporary)
        for (rule in listOf("exact", "atLeast")) {
            val failure = assertThrows(GenerationException::class.java) {
                support.generate(template(support, "a4", "<w:suppressTopSpacing/>", "", rule), "standard")
            }
            val detail = failure.diagnostics.single()
            assertEquals("word/settings.xml", detail.part)
            assertTrue(detail.sourceContext?.path.orEmpty().contains("suppressTopSpacing"))
        }
        for ((top, notes) in listOf(
            "<w:suppressTopSpacing w:val=\"sometimes\"/>" to "",
            "<w:suppressTopSpacing/><w:suppressTopSpacing/>" to "",
            "" to noteColumns("2"),
            "" to noteColumns("1").repeat(2),
        )) {
            val failure = assertThrows(GenerationException::class.java) {
                support.generate(template(support, "a4", top, notes), "standard")
            }
            val detail = failure.diagnostics.single()
            assertEquals(if (top.isEmpty()) "word/document.xml" else "word/settings.xml", detail.part)
            assertTrue(detail.sourceContext?.path.orEmpty().contains(if (top.isEmpty()) "footnoteColumns" else "suppressTopSpacing"))
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `paragraph and run grid switches preserve layout in an inactive document grid`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        fun render(grid: String, flags: String) =
            Loader.loadPDF(support.generate(withGrid(template(support, paper, "", ""), grid, flags), "standard"))
        render("", "").use { control ->
            val expected = PDFRenderer(control).renderImageWithDPI(0, 96f)
            for (flags in listOf("<w:snapToGrid/>", """<w:snapToGrid w:val="0"/>""")) {
                render("""<w:docGrid w:type="default" w:linePitch="800" w:charSpace="40960"/>""", flags).use { pdf ->
                    assertEquals(1, pdf.numberOfPages)
                    assertImagesMatch(expected, PDFRenderer(pdf).renderImageWithDPI(0, 96f)) {
                        pixelTolerance = 0.0
                        allowedDifferentPixelsPercent = 0.0
                        threshold = 1
                    }
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `vertical grid positions natural lines and follows the explicit table and paragraph switches`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val settingsPart = "word/settings.xml"
        val parts = PdfFixture.unzip(template(support, paper, "", "")).toMutableMap()
        val source = parts.getValue(part).decodeToString()
        val run = { text: String -> "<w:r><w:rPr><w:sz w:val=\"20\"/></w:rPr><w:t>$text</w:t></w:r>" }
        fun paragraph(a: String, b: String, grid: Boolean = true): String {
            val flag = if (grid) "" else """<w:snapToGrid w:val="0"/>"""
            return """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="auto"/>$flag</w:pPr>
                ${run(a)}<w:r><w:br/></w:r>${run(b)}</w:p>"""
        }
        val edges = listOf("top", "bottom", "left", "right").joinToString("") { """<w:$it w:type="dxa" w:w="0"/>""" }
        val table = """<w:tbl><w:tblPr><w:tblW w:w="3000" w:type="dxa"/><w:tblLayout w:type="fixed"/>
            <w:tblCellMar>$edges</w:tblCellMar></w:tblPr><w:tblGrid><w:gridCol w:w="3000"/></w:tblGrid>
            <w:tr><w:tc><w:tcPr><w:tcW w:w="3000" w:type="dxa"/></w:tcPr>${paragraph("Ø", "Ñ")}</w:tc></w:tr></w:tbl>"""
        val section = source.substring(source.indexOf("<w:sectPr")).replace(Regex("<w:docGrid\\b[^>]*/>"), "")
            .replace("</w:sectPr>", """<w:docGrid w:type="lines" w:linePitch="480"/></w:sectPr>""")
        parts[part] = (source.substringBefore("<w:body>") + "<w:body>" + paragraph("Å", "Æ") +
            table + paragraph("Ç", "Ù", grid = false) + section).toByteArray()
        val settings = parts.getValue(settingsPart).decodeToString()

        fun positions(tableGrid: Boolean): Map<String, Float> {
            val switch = if (tableGrid) "<w:adjustLineHeightInTable/>" else ""
            parts[settingsPart] = settings.replace("</w:compat>", "$switch</w:compat>").toByteArray()
            return Loader.loadPDF(support.generate(PdfFixture.zip(parts), "standard")).use { pdf ->
                val baselines = mutableMapOf<String, Float>()
                val stripper = object : PDFTextStripper() {
                    override fun processTextPosition(position: TextPosition) {
                        if (position.unicode in setOf("Å", "Æ", "Ø", "Ñ", "Ç", "Ù")) {
                            assertNull(baselines.put(position.unicode, position.yDirAdj))
                        }
                        super.processTextPosition(position)
                    }
                }
                stripper.getText(pdf)
                assertEquals(6, baselines.size)
                baselines
            }
        }

        val ordinary = positions(tableGrid = false)
        val aligned = positions(tableGrid = true)
        fun gap(points: Map<String, Float>, from: String, to: String) = points.getValue(to) - points.getValue(from)
        assertEquals(24f, gap(ordinary, "Å", "Æ"), .02f)
        assertEquals(24f, gap(aligned, "Å", "Æ"), .02f)
        assertEquals(24f, gap(aligned, "Ø", "Ñ"), .02f)
        assertTrue(gap(ordinary, "Ø", "Ñ") in 10f..16f)
        assertTrue(gap(aligned, "Ç", "Ù") in 10f..16f)
        assertEquals(gap(ordinary, "Ç", "Ù"), gap(aligned, "Ç", "Ù"), .02f)
    }

    @Test
    fun `reject unqualified grids and malformed grid switches at the original source`() {
        val support = NativeWordFeatureSupport(temporary)
        for ((grid, switch) in listOf(
            """<w:docGrid w:type="lines" w:linePitch="800"/>""" to "<w:snapToGrid/>",
            """<w:docGrid w:type="linesAndChars" w:linePitch="800"/>""" to "",
            "" to """<w:snapToGrid w:val="invalid"/>""",
            "" to "<w:snapToGrid/><w:snapToGrid/>",
            "" to """<g:snapToGrid xmlns:g="urn:invalid" w:val="0"/>""",
        )) {
            val failure = assertThrows(GenerationException::class.java) {
                support.generate(withGrid(template(support, "a4", "", ""), grid, switch), "standard")
            }
            val diagnostic = failure.diagnostics.single()
            assertEquals("word/document.xml", diagnostic.part)
            val element = if (grid.isEmpty()) "snapToGrid" else "docGrid"
            assertTrue(diagnostic.sourceContext?.path.orEmpty().contains(element))
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `unused line-number switches retain layout while active section numbering still rejects`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        val source = template(support, paper, "", "")
        fun adjusted(flags: String, numbered: Boolean = false): ByteArray {
            val parts = PdfFixture.unzip(source).toMutableMap()
            val part = "word/document.xml"
            val body = parts.getValue(part).decodeToString().replace("<w:pPr>", "<w:pPr>$flags")
            val numbers = if (numbered) """<w:lnNumType w:countBy="1" w:restart="newPage"/>""" else ""
            parts[part] = body.replace("</w:sectPr>", "$numbers</w:sectPr>").toByteArray()
            return PdfFixture.zip(parts)
        }
        Loader.loadPDF(support.generate(source, "standard")).use { control ->
            val expected = PDFRenderer(control).renderImageWithDPI(0, 96f)
            for (flag in listOf("<w:suppressLineNumbers/>", """<w:suppressLineNumbers w:val="0"/>""")) {
                Loader.loadPDF(support.generate(adjusted(flag), "standard")).use { render ->
                    assertImagesMatch(expected, PDFRenderer(render).renderImageWithDPI(0, 96f)) {
                        pixelTolerance = 0.0
                        allowedDifferentPixelsPercent = 0.0
                        threshold = 1
                    }
                }
            }
        }
        val switch = "<w:suppressLineNumbers/>"
        for ((flag, active, element) in listOf(
            Triple(switch, true, "lnNumType"),
            Triple(switch + switch, false, "suppressLineNumbers"),
            Triple("""<w:suppressLineNumbers w:val="unsupported"/>""", false, "suppressLineNumbers"),
        )) {
            val failure = assertThrows(GenerationException::class.java) { support.generate(adjusted(flag, active), "standard") }
            assertTrue(failure.diagnostics.single().sourceContext?.path.orEmpty().contains(element))
        }
    }

    private fun withGrid(source: ByteArray, grid: String, flags: String): ByteArray {
        val parts = PdfFixture.unzip(source).toMutableMap()
        parts["word/document.xml"] = parts.getValue("word/document.xml").decodeToString()
            .replace(Regex("<w:docGrid\\b[^>]*/>"), "")
            .replace("</w:sectPr>", "$grid</w:sectPr>")
            .replace("</w:pPr>", "$flags<w:rPr>$flags</w:rPr></w:pPr>")
            .replace("<w:r><w:t>", "<w:r><w:rPr>$flags</w:rPr><w:t>").toByteArray()
        return PdfFixture.zip(parts)
    }

    private fun noteColumns(value: String) =
        """<w15:footnoteColumns xmlns:w15="http://schemas.microsoft.com/office/word/2012/wordml" w:val="$value"/>"""

    private fun template(support: NativeWordFeatureSupport, paper: String, top: String, footnotes: String, rule: String = "auto"): ByteArray {
        val parts = PdfFixture.unzip(support.bytes("/passive-office-package/$paper/source.docx")).toMutableMap()
        val document = parts.getValue("word/document.xml").decodeToString()
        val body = """<w:body><w:p><w:pPr><w:spacing w:line="480" w:lineRule="$rule"/></w:pPr>
            <w:r><w:t>BODY_FIRST_LINE</w:t></w:r><w:r><w:br/></w:r><w:r><w:t>BODY_SECOND_LINE</w:t></w:r></w:p>"""
        parts["word/document.xml"] = (document.substringBefore("<w:body>") + body +
            "<w:sectPr" + document.substringAfter("<w:sectPr").replace("</w:sectPr>", "$footnotes</w:sectPr>")).toByteArray()
        val settings = parts.getValue("word/settings.xml").decodeToString()
        val compat = requireNotNull(Regex("<w:compat(?:\\s[^>]*)?>").find(settings)).value
        parts["word/settings.xml"] = settings.replaceFirst(compat, compat + top).toByteArray()
        return PdfFixture.zip(parts)
    }
}
