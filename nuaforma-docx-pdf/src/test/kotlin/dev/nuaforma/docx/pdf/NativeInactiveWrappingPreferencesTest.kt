package dev.nuaforma.docx.pdf

import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class NativeInactiveWrappingPreferencesTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `inactive indentation and track bottom preferences preserve PDF text and pixels`() {
        val support = NativeWordFeatureSupport(temporary)
        Loader.loadPDF(support.generate(fixture(""), "pdfa-3b")).use { ordinary ->
            Loader.loadPDF(support.generate(fixture(
                """<w:doNotSuppressIndentation/>
                    <w:compatSetting w:name="allowHyphenationAtTrackBottom" w:uri="http://schemas.microsoft.com/office/word" w:val="1"/>""",
            ), "pdfa-3b")).use { withPreferences ->
                val expectedText = PDFTextStripper().getText(ordinary)
                assertEquals("Visible indented text", expectedText.trim())
                assertEquals(expectedText, PDFTextStripper().getText(withPreferences))
                assertEquals(1, ordinary.numberOfPages)
                assertEquals(ordinary.numberOfPages, withPreferences.numberOfPages)
                assertImagesMatch(PDFRenderer(ordinary).renderImage(0), PDFRenderer(withPreferences).renderImage(0)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
    }

    @Test
    fun `explicitly allowed soft hyphen stays on the last line of the page`() {
        val flags = """<w:compatSetting w:name="useWord2013TrackBottomHyphenation" w:uri="$compatibilityUri" w:val="1"/>
            <w:compatSetting w:name="allowHyphenationAtTrackBottom" w:uri="$compatibilityUri" w:val="1"/>"""
        val body = """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="14240" w:lineRule="exact"/></w:pPr>
            <w:r><w:t>TRACK_FILL</w:t></w:r></w:p>
            <w:p><w:pPr><w:widowControl w:val="0"/><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="exact"/>
            <w:ind w:right="7280"/></w:pPr><w:r><w:t>BEFORE EXTRAORDI</w:t><w:softHyphen/><w:t>NARY TEST</w:t></w:r></w:p>"""
        val support = NativeWordFeatureSupport(temporary)
        Loader.loadPDF(support.generate(fixture(flags) {
            this["word/document.xml"] = """<w:document xmlns:w="${PdfFixture.W}"><w:body>$body
                <w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134"/>
                </w:sectPr></w:body></w:document>""".toByteArray()
            this["word/styles.xml"] = getValue("word/styles.xml").decodeToString().replace("w:val=\"22\"", "w:val=\"20\"").toByteArray()
        }, "pdfa-3b")).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val first = PDFTextStripper().apply { endPage = 1 }.getText(pdf).trim()
            assertTrue(first.endsWith("BEFORE EXTRAORDI-"), first)
            assertEquals("NARY TEST", PDFTextStripper().apply { startPage = 2 }.getText(pdf).trim())
        }
    }

    @Test
    fun `inactive legacy autofit settings preserve table widths and pixels`() {
        val support = NativeWordFeatureSupport(temporary)
        val flags = "<w:doNotAutofitConstrainedTables/><w:autofitToFirstFixedWidthCell/>"
        val table = """<w:tbl><w:tblPr><w:tblW w:type="auto" w:w="0"/><w:tblLayout w:type="autofit"/>
            <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>
            <w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="1440"/><w:gridCol w:w="2160"/></w:tblGrid>
            <w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1440"/></w:tcPr><w:p><w:r><w:t>LEFT CELL</w:t></w:r></w:p></w:tc>
            <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2160"/></w:tcPr><w:p><w:r><w:t>RIGHT CELL</w:t></w:r></w:p></w:tc></w:tr></w:tbl>"""
        fun source(settings: String) = fixture(settings) {
            this["word/document.xml"] = getValue("word/document.xml").decodeToString()
                .replace(Regex("<w:p>.*?</w:p>")) { table }.toByteArray()
        }
        Loader.loadPDF(support.generate(source(""), "pdfa-3b")).use { ordinary ->
            Loader.loadPDF(support.generate(source(flags), "pdfa-3b")).use { qualified ->
                assertEquals(1, qualified.numberOfPages)
                assertEquals(PDFTextStripper().getText(ordinary), PDFTextStripper().getText(qualified))
                assertImagesMatch(PDFRenderer(ordinary).renderImage(0), PDFRenderer(qualified).renderImage(0)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
    }

    @Test
    fun `legacy frames honor the top alignment override and modern Word retains the saved anchor`() {
        val support = NativeWordFeatureSupport(temporary)
        val footerText = Regex("VISIBLE_FOOTER_TEXT")
        fun position(enabled: Boolean, mode: Int, anchor: String): NativeWordFeatureSupport.Position {
            val flags = """<w:compatSetting w:name="compatibilityMode" w:uri="$compatibilityUri" w:val="$mode"/>
                <w:doNotVertAlignInTxbx w:val="${if (enabled) 1 else 0}"/><w:cachedColBalance/>"""
            val source = fixture(flags) {
                this["word/document.xml"] = getValue("word/document.xml").decodeToString().replace("<w:sectPr>",
                    """<w:sectPr><w:footerReference w:type="default" xmlns:r="$office" r:id="footer"/>""")
                    .replace("<w:pgMar ", """<w:pgMar w:footer="220" """).toByteArray()
                this["word/footer1.xml"] = """<w:ftr xmlns:w="${PdfFixture.W}" xmlns:v="${PdfFixture.V}">
                    <w:p><w:r><w:pict><v:rect filled="f" stroked="f"
                    style="position:absolute;margin-left:0pt;margin-top:758pt;width:612pt;height:28pt;mso-position-horizontal-relative:page;mso-position-vertical-relative:page;v-text-anchor:$anchor">
                    <v:textbox inset="7.2pt,0pt,7.2pt,0pt"><w:txbxContent><w:p><w:r><w:t>VISIBLE_FOOTER_TEXT</w:t></w:r></w:p>
                    </w:txbxContent></v:textbox></v:rect></w:pict></w:r></w:p></w:ftr>""".toByteArray()
                this["word/_rels/document.xml.rels"] = getValue("word/_rels/document.xml.rels").decodeToString()
                    .replace("</Relationships>", """<Relationship Id="footer" Type="$office/footer" Target="footer1.xml"/></Relationships>""")
                    .toByteArray()
                this["[Content_Types].xml"] = getValue("[Content_Types].xml").decodeToString()
                    .replace("</Types>", """<Override PartName="/word/footer1.xml"
                        ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/></Types>""")
                    .toByteArray()
            }
            return Loader.loadPDF(support.generate(source, "pdfa-3b")).use { support.positions(it, footerText).getValue("VISIBLE_FOOTER_TEXT") }
        }
        val legacyTop = position(true, 12, "bottom")
        assertEquals(position(false, 12, "top"), legacyTop)
        assertTrue(position(false, 12, "bottom").y > legacyTop.y)
        assertEquals(position(false, 15, "bottom"), position(true, 15, "bottom"))
    }

    private fun fixture(flags: String, document: MutableMap<String, ByteArray>.() -> Unit = {}): ByteArray = PdfFixture.zip(PdfFixture.parts().apply {
        this["word/document.xml"] = getValue("word/document.xml").decodeToString()
            .replace("Hello {name}", "Visible indented text")
            .replace("<w:p>", """<w:p><w:pPr><w:ind w:left="720"/></w:pPr>""").toByteArray()
        this["word/styles.xml"] = getValue("word/styles.xml").decodeToString()
            .replace("DejaVu Sans", "Liberation Sans").toByteArray()
        this["word/settings.xml"] =
            """<w:settings xmlns:w="${PdfFixture.W}"><w:compat>$flags</w:compat></w:settings>""".toByteArray()
        this["word/_rels/document.xml.rels"] = getValue("word/_rels/document.xml.rels").decodeToString()
            .replace("</Relationships>", """<Relationship Id="settings" Type="$office/settings" Target="settings.xml"/></Relationships>""")
            .toByteArray()
        this["[Content_Types].xml"] = getValue("[Content_Types].xml").decodeToString()
            .replace("</Types>", """<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/></Types>""")
            .toByteArray()
        document()
    })

    private companion object {
        const val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        const val compatibilityUri = "http://schemas.microsoft.com/office/word"
    }
}
