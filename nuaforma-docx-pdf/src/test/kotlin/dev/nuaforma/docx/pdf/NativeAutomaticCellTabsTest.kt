package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class NativeAutomaticCellTabsTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `a fitting plain terminal tab preserves words positions and pixels in an automatic table`() {
        val support = NativeWordFeatureSupport(temporary)
        val markers = Regex("START_WIDE_FIELD|OTHER_CELL|BELOW_TABLE")
        val preservedSpaces = """<w:r><w:t xml:space="preserve">  </w:t></w:r>"""
        for (width in listOf(112, 240)) for (prefix in listOf("", preservedSpaces)) {
            val control = support.generate(template(support, prefix, width), "standard")
            val changed = support.generate(template(support, prefix + terminalTab, width), "standard")
            Loader.loadPDF(control).use { before ->
                Loader.loadPDF(changed).use { after ->
                    val expected = support.positions(before, markers)
                    assertEquals(3, expected.size)
                    assertEquals(expected, support.positions(after, markers))
                    assertImagesMatch(PDFRenderer(before).renderImageWithDPI(0, 96f), PDFRenderer(after).renderImageWithDPI(0, 96f)) {
                        pixelTolerance = 0.0; allowedDifferentPixelsPercent = 0.0; threshold = 1
                    }
                }
            }
        }
    }

    @Test
    fun `a single ordinary interior tab uses the same stop in an automatic and fixed saved grid`() {
        val support = NativeWordFeatureSupport(temporary)
        val suffix = terminalTab + "<w:r><w:t>AFTER_TAB</w:t></w:r>"
        val markers = Regex("START_WIDE_FIELD|AFTER_TAB|OTHER_CELL|BELOW_TABLE")
        Loader.loadPDF(support.generate(template(support, suffix, layout = "fixed"), "standard")).use { fixed ->
            Loader.loadPDF(support.generate(template(support, suffix), "standard")).use { automatic ->
                val expected = support.positions(fixed, markers)
                assertEquals(4, expected.size)
                assertEquals(expected, support.positions(automatic, markers))
            }
        }
    }

    @Test
    fun `ordinary default tab text wraps within the saved automatic cell width`() {
        val support = NativeWordFeatureSupport(temporary)
        val longField = "TAB_PAYLOAD " + "wide ordinary words ".repeat(9)
        val markers = Regex("START_WIDE_FIELD|TAB_PAYLOAD|CONTINUATION|OTHER_CELL|BELOW_TABLE")
        for (softBreak in listOf("", "<w:br/>")) {
            val suffix = terminalTab + """<w:r><w:t xml:space="preserve">$longField</w:t>$softBreak
                <w:t>CONTINUATION</w:t></w:r>"""
            val fixed = support.generate(template(support, suffix, width = 200, layout = "fixed"), "standard")
            val automatic = support.generate(template(support, suffix, width = 200), "standard")
            Loader.loadPDF(fixed).use { control ->
                Loader.loadPDF(automatic).use { rendered ->
                    val expected = support.positions(control, markers)
                    assertEquals(5, expected.size)
                    assertTrue(expected.getValue("CONTINUATION").y > expected.getValue("TAB_PAYLOAD").y)
                    assertEquals(expected, support.positions(rendered, markers))
                    assertImagesMatch(PDFRenderer(control).renderImageWithDPI(0, 96f),
                        PDFRenderer(rendered).renderImageWithDPI(0, 96f)) {
                        pixelTolerance = 0.0
                        allowedDifferentPixelsPercent = 0.0
                        threshold = 1
                    }
                }
            }
        }
    }
    @Test
    fun `an explicit dotted stop still rejects in an automatic table cell`() {
        val support = NativeWordFeatureSupport(temporary)
        val suffix = terminalTab + "<w:r><w:t>AFTER_TAB</w:t></w:r>"
        val failure = assertThrows(GenerationException::class.java) {
            support.generate(template(support, suffix, explicitTab = true), "standard")
        }
        val detail = failure.diagnostics.single().sourceContext?.explanation.orEmpty()
        assertTrue(detail.contains("Automatic table widths require plain terminal tabs or consecutive interior default tabs with optional background shading"), detail)
    }

    @Test
    fun `a fitting explicit left terminal stop preserves the automatic table geometry`() {
        val support = NativeWordFeatureSupport(temporary)
        val control = support.generate(template(support, "", plainStop = 2400), "standard")
        val qualified = support.generate(template(support, terminalTab, plainStop = 2400), "standard")
        Loader.loadPDF(control).use { expected ->
            Loader.loadPDF(qualified).use { actual ->
                assertImagesMatch(PDFRenderer(expected).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0; allowedDifferentPixelsPercent = 0.0; threshold = 1
                }
            }
        }
        assertThrows(GenerationException::class.java) {
            support.generate(template(support, terminalTab, width = 112, plainStop = 2400), "standard")
        }
    }

    @Test
    fun `left aligned overhanging saved grid retains multiple inline tabs on A4 and Letter`() {
        val support = NativeWordFeatureSupport(temporary)
        val markers = Regex("START|MID_FIELD|LAST_FIELD|OTHER_CELL|AFTER_TABLE")
        for ((paper, pageWidth) in listOf("a4" to 11906, "letter" to 12240)) {
            for (explicit in listOf(false, true)) {
                val automatic = wideTemplate(support, pageWidth, paper, explicit)
                val fixed = wideTemplate(support, pageWidth, paper, explicit, fixed = true)
                Loader.loadPDF(support.generate(fixed, "standard")).use { reference ->
                    Loader.loadPDF(support.generate(automatic, "standard")).use { rendered ->
                        val expected = support.positions(reference, markers)
                        assertEquals(5, expected.size)
                        assertEquals(expected, support.positions(rendered, markers))
                    }
                }
            }
            for (unsafe in listOf(wideTemplate(support, pageWidth, paper, false, mismatch = true),
                wideTemplate(support, pageWidth, paper, false, outsidePaper = true))) {
                val failure = assertThrows(GenerationException::class.java) { support.generate(unsafe, "standard") }
                assertTrue(failure.diagnostics.single().sourceContext?.explanation.orEmpty()
                    .contains("Automatic table widths require plain terminal tabs"))
            }
        }
    }

    private fun wideTemplate(support: NativeWordFeatureSupport, pageWidth: Int, paper: String, explicit: Boolean,
        fixed: Boolean = false, mismatch: Boolean = false, outsidePaper: Boolean = false): ByteArray {
        val parts = PdfFixture.unzip(support.bytes("/floating-drawings/control/a4/source.docx")).toMutableMap()
        val settings = "word/settings.xml"
        parts[settings] = parts.getValue(settings).decodeToString().replace("</w:settings>", """<w:compat>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>
            </w:compat></w:settings>""").toByteArray()
        val name = "word/document.xml"
        val xml = parts.getValue(name).decodeToString()
        val total = if (outsidePaper) pageWidth + 160 else pageWidth - 2880 + 1080
        val first = total * 45 / 100
        val second = total - first
        val savedSecond = second + if (mismatch) 80 else 0
        val tabs = if (explicit) """<w:tabs><w:tab w:val="left" w:pos="1180"/><w:tab w:val="right" w:pos="2600"/></w:tabs>""" else ""
        val fields = paragraph("START", terminalTab + "<w:r><w:t>MID_FIELD</w:t></w:r>" +
            terminalTab + "<w:r><w:t>LAST_FIELD</w:t></w:r>")
            .replace("</w:pPr>", """$tabs<w:jc w:val="both"/></w:pPr>""")
        val layout = if (fixed) "fixed" else "autofit"
        val height = if (paper == "a4") 16838 else 15840
        parts[name] = (xml.substringBefore("<w:body>") + """<w:body><w:tbl><w:tblPr>
            <w:tblW w:w="$total" w:type="dxa"/><w:tblInd w:w="-725" w:type="dxa"/><w:tblLayout w:type="$layout"/>
            <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="80" w:type="dxa"/>
            <w:bottom w:w="0" w:type="dxa"/><w:right w:w="80" w:type="dxa"/></w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="$first"/><w:gridCol w:w="$second"/></w:tblGrid><w:tr>
            <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="$first"/></w:tcPr>$fields</w:tc>
            <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="$savedSecond"/></w:tcPr>""" + paragraph("OTHER_CELL") +
            "</w:tc></w:tr></w:tbl>" + paragraph("AFTER_TABLE") + """<w:sectPr><w:pgSz w:w="$pageWidth" w:h="$height"/>
            <w:pgMar w:top="1440" w:bottom="1440" w:left="1440" w:right="1440"/></w:sectPr></w:body></w:document>""").toByteArray()
        return PdfFixture.zip(parts)
    }

    private fun template(support: NativeWordFeatureSupport, suffix: String, width: Int = 240,
        layout: String = "autofit", explicitTab: Boolean = false, plainStop: Int? = null): ByteArray {
        val parts = PdfFixture.unzip(support.bytes("/floating-drawings/control/a4/source.docx")).toMutableMap()
        val name = "word/document.xml"
        val xml = parts.getValue(name).decodeToString()
        val column = width * 20
        val total = column + 2600
        parts[name] = (xml.substringBefore("<w:body>") +
            """<w:body><w:tbl><w:tblPr><w:tblW w:w="$total" w:type="dxa"/><w:tblLayout w:type="$layout"/>""" +
            """<w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="80" w:type="dxa"/>""" +
            """<w:bottom w:w="0" w:type="dxa"/><w:right w:w="80" w:type="dxa"/></w:tblCellMar></w:tblPr>""" +
            """<w:tblGrid><w:gridCol w:w="$column"/><w:gridCol w:w="2600"/></w:tblGrid><w:tr>""" +
            """<w:tc><w:tcPr><w:tcW w:type="dxa" w:w="$column"/></w:tcPr>""" +
            paragraph("START_WIDE_FIELD", suffix).let { paragraph ->
                if (explicitTab) paragraph.replace("</w:pPr>",
                    """<w:tabs><w:tab w:val="left" w:pos="1080" w:leader="dot"/></w:tabs></w:pPr>""")
                else if (plainStop != null) paragraph.replace("</w:pPr>",
                    """<w:tabs><w:tab w:val="left" w:pos="$plainStop"/></w:tabs></w:pPr>""")
                else paragraph
            } + """</w:tc><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2600"/></w:tcPr>""" +
            paragraph("OTHER_CELL") + "</w:tc></w:tr></w:tbl>" + paragraph("BELOW_TABLE") +
            "<w:sectPr>" + xml.substringAfter("<w:sectPr>")).toByteArray()
        return PdfFixture.zip(parts)
    }

    private fun paragraph(text: String, suffix: String = ""): String =
        """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="280" w:lineRule="exact"/></w:pPr>""" +
            "<w:r><w:t>$text</w:t></w:r>$suffix</w:p>"

    private companion object {
        const val terminalTab = "<w:r><w:tab/></w:r>"
    }
}
