package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.contracts.CancellationToken
import dev.nuaforma.contracts.DocumentFormat
import dev.nuaforma.contracts.FormatRequest
import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.contracts.GenerationLogging
import dev.nuaforma.contracts.GenerationRequest
import dev.nuaforma.contracts.GenerationRequirements
import dev.nuaforma.contracts.LoggingMode
import dev.nuaforma.contracts.TemplateCleanupAction
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.docx.pdf.NativeWordFeatureSupport
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import dev.nuaforma.pdf.PdfLink
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTextRun
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class WordTypographyPreferencesTest {
    @TempDir lateinit var temporary: Path
    private val word = PdfFixture.W

    private fun source(settings: String = "", style: String = "", properties: String = "", text: String = "Visible text"): ByteArray {
        val parts = PdfFixture.parts()
        parts["word/styles.xml"] = parts.getValue("word/styles.xml").decodeToString()
            .replace("</w:style>", "$style</w:style>").toByteArray()
        parts["word/document.xml"] = parts.getValue("word/document.xml").decodeToString()
            .replace("<w:p>", "<w:p><w:pPr>$properties</w:pPr>").replace("Hello {name}", text).toByteArray()
        parts["word/settings.xml"] = "<w:settings xmlns:w=\"$word\">$settings</w:settings>".toByteArray()
        parts["word/_rels/document.xml.rels"] = parts.getValue("word/_rels/document.xml.rels").decodeToString()
            .replace("</Relationships>", """<Relationship Id="settings" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/></Relationships>""").toByteArray()
        parts["[Content_Types].xml"] = parts.getValue("[Content_Types].xml").decodeToString()
            .replace("</Types>", """<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/></Types>""").toByteArray()
        return PdfFixture.zip(parts)
    }

    private fun read(bytes: ByteArray) = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(bytes)

    private fun policy(settings: String) = (read(source(settings)).blocks.single() as PdfParagraph).underlineTrailingSpaces

    @Test
    fun `trailing underline policy accepts on off values preserves absence and rejects malformed duplicates`() {
        assertNull(policy(""))
        for ((value, expected) in listOf("" to true, " w:val=\"1\"" to true, " w:val=\"on\"" to true,
            " w:val=\"false\"" to false, " w:val=\"off\"" to false, " w:val=\"0\"" to false)) {
            assertEquals(expected, policy("<w:compat><w:ulTrailSpace$value/></w:compat>"))
        }
        for (bad in listOf("<w:ulTrailSpace w:val=\"bad\"/>", "<w:ulTrailSpace val=\"1\"/>",
            "<w:ulTrailSpace/><w:ulTrailSpace/>", "<w:ulTrailSpace>text</w:ulTrailSpace>", "<w:ulTrailSpace><w:p/></w:ulTrailSpace>")) {
            val failure = assertThrows(NativeDocxReadException::class.java) { policy("<w:compat>$bad</w:compat>") }
            assertEquals("word/settings.xml", failure.part)
        }
    }

    @Test
    fun `paragraph overrides disable inherited punctuation overflow and suppression gates active hyphenation`() {
        val inherited = "<w:pPr><w:overflowPunct/><w:suppressAutoHyphens/></w:pPr>"
        assertDoesNotThrow { read(source("<w:autoHyphenation/>", inherited, "<w:overflowPunct w:val=\"0\"/>")) }
        assertDoesNotThrow { read(source(style = inherited)) }
        val overflow = assertThrows(NativeDocxReadException::class.java) {
            read(source(style = inherited, text = "文字。"))
        }
        assertEquals("word/styles.xml", overflow.part)
        val restored = read(source("<w:autoHyphenation/>", inherited,
            "<w:overflowPunct w:val=\"0\"/><w:suppressAutoHyphens w:val=\"0\"/>")).blocks.single() as PdfParagraph
        assertTrue(restored.explicitLineBreaksOnly)
        for (value in listOf("0", "1", "true", "false", "on", "off")) assertDoesNotThrow {
            read(source("<w:autoHyphenation w:val=\"0\"/><w:doNotHyphenateCaps/>", properties = "<w:suppressAutoHyphens w:val=\"$value\"/>"))
        }
        for (bad in listOf("<w:overflowPunct w:val=\"invalid\"/>", "<w:suppressAutoHyphens w:val=\"invalid\"/>",
            "<w:overflowPunct/><w:overflowPunct/>", "<w:suppressAutoHyphens>text</w:suppressAutoHyphens>")) {
            assertThrows(NativeDocxReadException::class.java) { read(source(properties = bad)) }
        }
    }

    @Test
    fun `explicitly disabled East Asian prohibited line breaks leave paragraph layout unchanged`() {
        val plain = read(source()).blocks.single() as PdfParagraph
        for (off in listOf("0", "false", "off")) {
            val parsed = read(source(properties = """<w:kinsoku w:val="$off"/>""")).blocks.single() as PdfParagraph
            assertEquals(plain.format, parsed.format)
            assertEquals(plain.runs, parsed.runs)
        }
        for (unsupported in listOf("<w:kinsoku/>", """<w:kinsoku w:val="bogus"/>""",
            """<w:kinsoku w:val="0"><w:p/></w:kinsoku>""", """<w:kinsoku w:val="0">text</w:kinsoku>""")) {
            assertThrows(NativeDocxReadException::class.java) { read(source(properties = unsupported)) }
        }
    }

    @Test
    fun `global automatic hyphenation has no effect on empty or punctuation-only paragraphs`() {
        for (text in listOf("", " ", "2026-12-02 — 1 / 3")) {
            val ordinary = read(source(text = text)).blocks.single() as PdfParagraph
            val enabled = read(source("<w:autoHyphenation/>", text = text)).blocks.single() as PdfParagraph
            assertEquals(ordinary.runs, enabled.runs)
            assertEquals(ordinary.paragraphMarkStyle, enabled.paragraphMarkStyle)
            assertEquals(ordinary.format, enabled.format)
        }
        val active = read(source("<w:autoHyphenation/>", text = "Élan")).blocks.single() as PdfParagraph
        assertTrue(active.explicitLineBreaksOnly)
    }

    @Test
    fun `modern German hyphenation preserves caps and run proofing preferences`() {
        val mode = """<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        fun paragraph(settings: String, runProperties: String = ""): PdfParagraph {
            val parts = PdfFixture.unzip(source(settings, text = "Mitarbeitervertretung")).toMutableMap()
            val document = "word/document.xml"
            parts[document] = parts.getValue(document).decodeToString()
                .replace("<w:b/>", """<w:lang w:val="de-DE"/>$runProperties""").toByteArray()
            return read(PdfFixture.zip(parts)).blocks.single() as PdfParagraph
        }
        val enabled = "<w:autoHyphenation/>"
        val plain = paragraph(mode + enabled)
        assertFalse(plain.explicitLineBreaksOnly)
        assertTrue((plain.runs.single() as PdfTextRun).style.automaticHyphenation!!.allowCapitals)
        val capped = paragraph("<w:doNotHyphenateCaps/>" + enabled + mode)
        assertFalse((capped.runs.single() as PdfTextRun).style.automaticHyphenation!!.allowCapitals)
        assertEquals(capped.runs, paragraph(mode + enabled + "<w:doNotHyphenateCaps/>").runs)
        val proofingOff = paragraph(mode + enabled, "<w:noProof/>")
        assertFalse(proofingOff.explicitLineBreaksOnly)
        assertNull((proofingOff.runs.single() as PdfTextRun).style.automaticHyphenation)
        assertThrows(NativeDocxReadException::class.java) { paragraph(mode + enabled, "<w:noProof/><w:noProof/>") }
        val legacy = paragraph(enabled)
        assertTrue(legacy.explicitLineBreaksOnly)
        assertNull((legacy.runs.single() as PdfTextRun).style.automaticHyphenation)
    }

    @Test
    fun `German paragraphs keep ordinary hyphenation outside a short external link`() {
        val mode = """<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val relationships = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val url = "https://example.invalid/mitarbeit"
        val parts = PdfFixture.unzip(source(mode + "<w:autoHyphenation/>", text = "Mitarbeitervertretung ")).toMutableMap()
        val document = "word/document.xml"
        val rels = "word/_rels/document.xml.rels"
        val language = """<w:lang w:val="de-DE"/>"""
        val link = """<w:hyperlink xmlns:r="$relationships" r:id="german-link"><w:r><w:rPr>$language</w:rPr><w:t>Information</w:t></w:r></w:hyperlink>"""
        parts[document] = parts.getValue(document).decodeToString().replace("<w:b/>", language)
            .replace("</w:p>", "$link</w:p>").toByteArray()
        parts[rels] = parts.getValue(rels).decodeToString().replace("</Relationships>",
            """<Relationship Id="german-link" Type="$relationships/hyperlink" TargetMode="External" Target="$url"/></Relationships>""").toByteArray()
        val paragraph = read(PdfFixture.zip(parts)).blocks.single() as PdfParagraph
        val runs = paragraph.runs.filterIsInstance<PdfTextRun>()
        assertFalse(paragraph.explicitLineBreaksOnly)
        assertNotNull(runs.first().style.automaticHyphenation)
        assertNull(runs.last().style.automaticHyphenation)
        assertEquals(url, (runs.last().navigation?.link as PdfLink.External).uri)
    }

    @Test
    fun `German text retains a bookmark and can wrap between manual breaks`() {
        val mode = """<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val parts = PdfFixture.unzip(source(mode + "<w:autoHyphenation/>", text = "Mitarbeitervertretung")).toMutableMap()
        val document = "word/document.xml"
        val language = """<w:lang w:val="de-DE"/>"""
        parts[document] = parts.getValue(document).decodeToString().replace("<w:b/>", language)
            .replace("<w:r>", """<w:bookmarkStart w:id="1" w:name="Target"/><w:r>""")
            .replace("</w:p>", """<w:bookmarkEnd w:id="1"/><w:r><w:rPr>$language</w:rPr><w:br/><w:t>Weitere Information</w:t></w:r></w:p>""")
            .toByteArray()
        val paragraph = read(PdfFixture.zip(parts)).blocks.single() as PdfParagraph
        assertFalse(paragraph.explicitLineBreaksOnly)
        val first = paragraph.runs.first() as PdfTextRun
        assertNotNull(first.style.automaticHyphenation)
        assertNotNull(first.navigation?.destinations?.singleOrNull())
        assertNull(first.navigation?.link)
    }

    @Test
    fun `body and table lines with automatic hyphenation must fit after binding`() {
        val support = NativeWordFeatureSupport(temporary)
        val document = "word/document.xml"
        val styles = "word/styles.xml"
        fun input(enabled: Boolean, cell: Boolean, narrow: Boolean): ByteArray {
            val parts = PdfFixture.unzip(source(if (enabled) "<w:autoHyphenation/>" else ""))
            val xml = parts.getValue(document).decodeToString()
            val content = """<w:r><w:t>{label}</w:t></w:r>""" +
                """<w:r><w:br/><w:t>Reading room entry</w:t></w:r>"""
            val paragraph = if (narrow && !cell) """<w:p><w:pPr><w:ind w:right="7960"/></w:pPr>$content</w:p>"""
                else "<w:p>$content</w:p>"
            val width = if (narrow) 1400 else 5200
            val margins = listOf("top", "left", "bottom", "right").joinToString("", "<w:tblCellMar>", "</w:tblCellMar>") {
                """<w:$it w:type="dxa" w:w="60"/>"""
            }
            val body = if (cell) """<w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="$width"/><w:tblLayout w:type="fixed"/>$margins</w:tblPr>""" +
                """<w:tblGrid><w:gridCol w:w="$width"/></w:tblGrid><w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="$width"/></w:tcPr>""" +
                "$paragraph</w:tc></w:tr></w:tbl>" else paragraph
            val changed = xml.substringBefore("<w:body>") + "<w:body>$body<w:sectPr>" + xml.substringAfter("<w:sectPr>")
            return PdfFixture.zip(parts + (document to changed.toByteArray()) +
                (styles to parts.getValue(styles).decodeToString().replace("DejaVu Sans", "Liberation Sans").toByteArray()))
        }
        fun render(input: ByteArray, profile: String): ByteArray {
            val output = ByteArrayOutputStream()
            val requirements = GenerationRequirements(FormatRequest(DocumentFormat.DOCX),
                FormatRequest(DocumentFormat.PDF, mapOf("profile" to profile)))
            support.provider.generate(GenerationRequest(input.inputStream(), requirements,
                mapOf("label" to "Public library records")), output, GenerationContext())
            return output.toByteArray()
        }
        for (cell in listOf(false, true)) {
            Loader.loadPDF(render(input(enabled = false, cell, narrow = false), "pdfa-3b")).use { expected ->
                Loader.loadPDF(render(input(enabled = true, cell, narrow = false), "pdfa-3b")).use { actual ->
                    assertImagesMatch(PDFRenderer(expected).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                        pixelTolerance = 0.0; allowedDifferentPixelsPercent = 0.0; threshold = 1
                    }
                }
            }
            render(input(enabled = false, cell, narrow = true), "standard")
            val failure = assertThrows(GenerationException::class.java) {
                render(input(enabled = true, cell, narrow = true), "standard")
            }
            assertTrue(failure.cause?.message.orEmpty().contains("requires wrapping"))
        }
    }

    @Test
    fun `editor style updates retain explicit formatting but reject malformed metadata`() {
        for (value in listOf("", " w:val=\"0\"", " w:val=\"1\"", " w:val=\"false\"")) {
            assertDoesNotThrow { read(source(style = "<w:autoRedefine$value/>")) }
        }
        for (bad in listOf("<w:autoRedefine w:val=\"bad\"/>", "<w:autoRedefine/><w:autoRedefine/>",
            "<w:autoRedefine><w:rPr/></w:autoRedefine>", "<w:autoRedefine val=\"1\"/>", "<w:autoRedefine>text</w:autoRedefine>")) {
            val failure = assertThrows(NativeDocxReadException::class.java) { read(source(style = bad)) }
            assertEquals("word/styles.xml", failure.part)
        }
    }

    @Test
    fun `grammar preferences remain inert and accept legacy locale spellings without fetching a grammar provider`() {
        val preference = """<w:activeWritingStyle w:lang="es-ES_tradnl" w:vendorID="64" w:dllVersion="4096" w:nlCheck="1" w:checkStyle="0" w:appName="MSWord"/>"""
        assertDoesNotThrow { read(source(preference)) }
        assertDoesNotThrow { read(source(preference + preference.replace("es-ES_tradnl", "nl-NL"))) }
        val bounded = (1..64).joinToString("") { preference.replace("es-ES_tradnl", "lang-$it") }
        assertDoesNotThrow { read(source(bounded)) }
        assertThrows(NativeDocxReadException::class.java) { read(source(bounded + preference)) }
        for (bad in listOf(preference + preference, preference.replace("w:nlCheck=\"1\"", "w:nlCheck=\"maybe\""),
            preference.replace("w:lang=\"es-ES_tradnl\"", "w:lang=\"../bad\""),
            preference.replace("/>", ">text</w:activeWritingStyle>"), preference.replace(" w:lang=", " unexpected=\"1\" w:lang="))) {
            assertThrows(NativeDocxReadException::class.java) { read(source(bad)) }
        }
    }

    @Test
    fun `Far East layout remains guarded for complex scripts and validates source switches`() {
        assertDoesNotThrow { read(source("<w:compat><w:useFELayout/></w:compat>")) }
        assertDoesNotThrow { read(source("<w:compat><w:useFELayout/></w:compat>", text = "Latin Ελληνικά Кириллица")) }
        for (bad in listOf("<w:useFELayout w:val=\"bad\"/>", "<w:useFELayout/><w:useFELayout/>"))
            assertThrows(NativeDocxReadException::class.java) { read(source("<w:compat>$bad</w:compat>")) }
        val context = GenerationContext()
        val xml = ConversionXml(context)
        val settings = xml.read("<w:settings xmlns:w=\"$word\"><w:compat><w:useFELayout/></w:compat></w:settings>".toByteArray())
        val document = xml.read("<w:document xmlns:w=\"$word\"><w:body><w:p><w:r><w:t>中文</w:t></w:r></w:p></w:body></w:document>".toByteArray())
        assertThrows(NativeDocxReadException::class.java) {
            WordSettingsMetadata(context).normalize(mapOf("word/settings.xml" to settings, "word/document.xml" to document)) { part, _ -> NativeDocxReadException("Unsupported settings", part) }
        }
    }

    @Test
    fun `ligature preferences cascade without enabling discretionary or historical features`() {
        val namespace = "http://schemas.microsoft.com/office/word/2010/wordml"
        val settings = """<w:compat><w:compatSetting w:name="enableOpenTypeFeatures" w:uri="http://schemas.microsoft.com/office/word" w:val="1"/></w:compat>"""

        fun feature(value: String) = """<w:rPr xmlns:w14="$namespace"><w14:ligatures w14:val="$value"/></w:rPr>"""

        for ((value, enabled) in listOf("none" to false, "standard" to true, "standardContextual" to true)) {
            val paragraph = read(source(settings, style = feature(value))).blocks.single() as PdfParagraph
            assertEquals(enabled, (paragraph.runs.single() as PdfTextRun).style.fontFeatures.standardLigatures)
        }
        for (value in listOf("all", "historical", "discretionary", "contextual", "unknown", "")) {
            assertThrows(NativeDocxReadException::class.java) { read(source(settings, style = feature(value))) }
        }
    }

    @Test
    fun `settings order cannot lose active hyphenation or the underline policy`() {
        val flags = "<w:compat><w:ulTrailSpace/></w:compat>"
        for (settings in listOf(flags + "<w:autoHyphenation/>", "<w:autoHyphenation/>" + flags)) {
            val paragraph = read(source(settings, properties = "<w:suppressAutoHyphens/>")).blocks.single() as PdfParagraph
            assertEquals(true, paragraph.underlineTrailingSpaces)
            assertFalse(paragraph.explicitLineBreaksOnly)
            val active = read(source(settings)).blocks.single() as PdfParagraph
            assertEquals(true, active.underlineTrailingSpaces)
            assertTrue(active.explicitLineBreaksOnly)
        }
    }

    @Test
    fun `settings normalization observes cancellation before consuming preferences`() {
        val xml = ConversionXml(GenerationContext())
        val settings = xml.read("<w:settings xmlns:w=\"$word\"><w:compat><w:ulTrailSpace/></w:compat></w:settings>".toByteArray())
        val cancelled = GenerationContext(cancellation = CancellationToken { true })
        assertThrows(GenerationException::class.java) {
            WordSettingsMetadata(cancelled).normalize(mapOf("word/settings.xml" to settings)) { part, _ -> NativeDocxReadException("Unexpected source failure", part) }
        }
        assertEquals(1, settings.elements().size)
    }

    @Test
    fun `an unused punctuation overflow style does not activate its geometry`() {
        val parts = PdfFixture.unzip(source()).toMutableMap()
        parts["word/styles.xml"] = parts.getValue("word/styles.xml").decodeToString().replace("</w:styles>",
            """<w:style w:type="paragraph" w:styleId="Unused"><w:name w:val="Unused"/><w:pPr><w:overflowPunct/></w:pPr></w:style></w:styles>""").toByteArray()
        assertDoesNotThrow { read(PdfFixture.zip(parts)) }
    }

    @Test
    fun `cleanup retains measurable hyphenation while removing unsupported punctuation overflow`() {
        val input = source("<w:autoHyphenation/>", "<w:pPr><w:overflowPunct/></w:pPr>", text = "文字。 Keep {name}")
        val (cleaned, report) = NativeTemplateCleanup(GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT))).clean(input)
        val before = PdfFixture.unzip(input)
        val after = PdfFixture.unzip(cleaned)
        assertArrayEquals(before.getValue("word/document.xml"), after.getValue("word/document.xml"))
        assertEquals(1, report.changes.size)
        assertEquals("word/styles.xml", report.changes.single().part)
        assertArrayEquals(before.getValue("word/settings.xml"), after.getValue("word/settings.xml"))
        assertTrue(report.changes.all { it.action == TemplateCleanupAction.REMOVE_ELEMENT })
        assertDoesNotThrow { read(cleaned) }
    }

}
