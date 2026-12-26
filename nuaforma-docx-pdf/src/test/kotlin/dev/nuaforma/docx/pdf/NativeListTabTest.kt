package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTable
import org.apache.pdfbox.Loader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path

class NativeListTabTest {
    @TempDir lateinit var temporary: Path

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `tabs inside numbered paragraphs retain actual Word content`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        for (variant in listOf("default-left", "explicit-left", "right", "center", "decimal", "collision", "wrapped", "soft-lines")) {
            val resource = "/list-tabs/$variant/$paper/"
            val profiles = if (paper == "a4" && variant in setOf("default-left", "decimal", "wrapped", "soft-lines"))
                listOf("standard", "pdfa-1b", "pdfa-2b", "pdfa-3b") else listOf("standard")
            support.verify(resource, profiles, Regex("L[01][0-3]_(?:START|TAIL|12,50_END|NEXT|FINAL)"),
                if (variant == "soft-lines") 8 else 4)
        }
    }


    @Test
    fun `only modern numbered table cells with ordinary implicit tabs opt in to the paragraph indent`() {
        val support = NativeWordFeatureSupport(temporary)
        val base = PdfFixture.unzip(support.bytes("/passive-print-metadata/numbering-name/control/a4/source.docx"))
        val document = base.getValue("word/document.xml").decodeToString()
        val originalSettings = base.getValue("word/settings.xml").decodeToString()
        val numbering = """<w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:abstractNum w:abstractNumId="1"><w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/>
            <w:lvlText w:val="%1."/><w:lvlJc w:val="center"/>
            <w:pPr><w:ind w:left="288" w:hanging="188"/></w:pPr></w:lvl></w:abstractNum>
          <w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num>
        </w:numbering>""".trimIndent()
        val item = """<w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>
            <w:r><w:t>List item</w:t></w:r></w:p>"""
        val table = """<w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="3600"/><w:tblLayout w:type="fixed"/><w:tblCellMar>
            <w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/><w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/>
            </w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="3600"/></w:tblGrid><w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="3600"/></w:tcPr>
            $item</w:tc></w:tr></w:tbl>"""
        val section = requireNotNull(Regex("""<w:sectPr\b.*?</w:sectPr>""", RegexOption.DOT_MATCHES_ALL).find(document)).value

        for ((mode, explicit, tabTwips) in listOf(Triple(15, false, 720), Triple(15, true, 720),
            Triple(14, false, 720), Triple(15, false, 708))) for (ignoreIndent in listOf(false, true)) {
            val override = if (ignoreIndent) "<w:doNotUseIndentAsNumberingTabStop/>" else ""
            val compat = """<w:compat>$override<w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="$mode"/></w:compat>"""
            val settings = originalSettings.replace(Regex("""<w:compat\b.*?</w:compat>""", RegexOption.DOT_MATCHES_ALL), "")
                .replace(Regex("""<w:defaultTabStop[^>]*/>"""), "")
                .replace("</w:settings>", """<w:defaultTabStop w:val="$tabTwips"/>$compat</w:settings>""")
            val tab = """<w:tabs><w:tab w:val="num" w:pos="540"/></w:tabs>"""
            val definitions = if (explicit) numbering.replace("<w:pPr>", "<w:pPr>$tab") else numbering
            val body = document.replace(Regex("""<w:body\b.*?</w:body>""", RegexOption.DOT_MATCHES_ALL)) {
                "<w:body>$item$table$section</w:body>"
            }
            val parts = base + mapOf("word/settings.xml" to settings.toByteArray(), "word/numbering.xml" to definitions.toByteArray(),
                "word/document.xml" to body.toByteArray())
            val blocks = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).blocks
            val bodyLabel = requireNotNull((blocks[0] as PdfParagraph).listLabel)
            val cell = (blocks[1] as PdfTable).rows.single().cells.single().blocks.single() as PdfParagraph
            val cellLabel = requireNotNull(cell.listLabel)
            assertEquals(false, bodyLabel.useIndentAsImplicitTab)
            assertEquals(ignoreIndent && mode != 15, bodyLabel.ignoreIndentTab)
            assertEquals(bodyLabel.ignoreIndentTab, cellLabel.ignoreIndentTab)
            assertEquals(mode == 15 && !explicit && tabTwips == 720, cellLabel.useIndentAsImplicitTab)
            assertEquals(if (explicit) 27f else null, cellLabel.tabStop)
        }
    }

    @Test
    fun `a saved Symbol cell bullet uses its level indent before direct paragraph overrides`() {
        val support = NativeWordFeatureSupport(temporary)
        val base = PdfFixture.unzip(support.bytes("/passive-print-metadata/numbering-name/control/a4/source.docx"))
        val document = base.getValue("word/document.xml").decodeToString()
        val settings = base.getValue("word/settings.xml").decodeToString()
            .replace(Regex("""<w:compat\b.*?</w:compat>""", RegexOption.DOT_MATCHES_ALL), "")
            .replace("</w:settings>", """<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat></w:settings>""")
        val styles = base.getValue("word/styles.xml").decodeToString().replace("</w:styles>",
            """<w:style w:type="paragraph" w:styleId="IndentCell"><w:name w:val="Indented cell"/>
                <w:pPr><w:ind w:left="107"/></w:pPr></w:style></w:styles>""")
        val list = """<w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr>"""
        fun paragraph(properties: String) = """<w:p><w:pPr><w:pStyle w:val="IndentCell"/>$properties</w:pPr>
            <w:r><w:t>List item</w:t></w:r></w:p>"""
        val numbering = """<w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
            <w:abstractNum w:abstractNumId="1"><w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="bullet"/>
              <w:lvlText w:val="&#xF0B7;"/><w:lvlJc w:val="left"/><w:pPr><w:ind w:left="827" w:hanging="360"/></w:pPr>
              <w:rPr><w:rFonts w:ascii="Symbol" w:hAnsi="Symbol"/></w:rPr></w:lvl></w:abstractNum>
            <w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num></w:numbering>"""
        val paragraphs = paragraph("") + paragraph("""$list<w:ind w:right="51"/>""") +
            paragraph("""$list<w:ind w:left="500" w:right="51"/>""") + paragraph(list)
        val table = """<w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="3600"/><w:tblLayout w:type="fixed"/></w:tblPr>
            <w:tblGrid><w:gridCol w:w="3600"/></w:tblGrid><w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="3600"/></w:tcPr>
            $paragraphs</w:tc></w:tr></w:tbl>"""
        val section = requireNotNull(Regex("""<w:sectPr\b.*?</w:sectPr>""", RegexOption.DOT_MATCHES_ALL).find(document)).value
        val body = document.replace(Regex("""<w:body\b.*?</w:body>""", RegexOption.DOT_MATCHES_ALL), "<w:body>$table$section</w:body>")
        val parts = base + mapOf("word/settings.xml" to settings.toByteArray(), "word/styles.xml" to styles.toByteArray(),
            "word/numbering.xml" to numbering.toByteArray(), "word/document.xml" to body.toByteArray())
        val rendered = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
        val cell = (rendered.blocks.single() as PdfTable).rows.single().cells.single()
        val stylesInCell = cell.blocks.filterIsInstance<PdfParagraph>().map(PdfParagraph::format)
        assertEquals(listOf(5.35f, 41.35f, 25f, 41.35f), stylesInCell.map { it.leftIndent })
        assertEquals(listOf(0f, -18f, -18f, -18f), stylesInCell.map { it.firstLineIndent })
        assertEquals(listOf(0f, 2.55f, 2.55f, 0f), stylesInCell.map { it.rightIndent })

        val wider = parts + mapOf(
            "word/styles.xml" to styles.replace("w:left=\"107\"", "w:left=\"900\"").toByteArray(),
            "word/numbering.xml" to numbering.replace("w:left=\"827\"", "w:left=\"360\"").toByteArray(),
        )
        val widerDocument = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(wider))
        val widerCell = (widerDocument.blocks.single() as PdfTable).rows.single().cells.single()
        assertEquals(listOf(45f, 18f, 25f, 18f), widerCell.blocks.filterIsInstance<PdfParagraph>().map { it.format.leftIndent })
    }

    @Test
    fun `saved body bullets use the matching hanging indent with absent or rounded tab stops`() {
        val support = NativeWordFeatureSupport(temporary)
        val base = PdfFixture.unzip(support.bytes("/passive-print-metadata/numbering-name/control/a4/source.docx"))
        val document = base.getValue("word/document.xml").decodeToString()
        val originalSettings = base.getValue("word/settings.xml").decodeToString()
        val section = requireNotNull(Regex("""<w:sectPr\b.*?</w:sectPr>""", RegexOption.DOT_MATCHES_ALL).find(document)).value
        val definitions = """<w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:abstractNum w:abstractNumId="1"><w:lvl w:ilvl="0"><w:start w:val="0"/><w:numFmt w:val="bullet"/>
            <w:lvlText w:val="•"/><w:lvlJc w:val="left"/>
            <w:pPr><w:ind w:left="454" w:hanging="341"/></w:pPr></w:lvl></w:abstractNum>
          <w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num>
        </w:numbering>""".trimIndent()

        fun label(tabs: String, indent: Int = 454, mode: String = "", family: String? = null) = run {
            val settings = originalSettings.replace(Regex("""<w:compat\b.*?</w:compat>""", RegexOption.DOT_MATCHES_ALL), "")
                .replace("</w:settings>", "<w:compat><w:doNotUseIndentAsNumberingTabStop/>$mode</w:compat></w:settings>")
            val item = """<w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr>$tabs
                <w:ind w:left="$indent" w:hanging="341"/></w:pPr><w:r><w:t>List item</w:t></w:r></w:p>"""
            val body = document.replace(Regex("""<w:body\b.*?</w:body>""", RegexOption.DOT_MATCHES_ALL)) {
                "<w:body>$item$section</w:body>"
            }
            val numbering = if (family == null) definitions else definitions.replace("•", "o")
                .replace("</w:lvl>", """<w:rPr><w:rFonts w:ascii="$family" w:hAnsi="$family"/></w:rPr></w:lvl>""")
            val parts = base + mapOf("word/settings.xml" to settings.toByteArray(), "word/numbering.xml" to numbering.toByteArray(),
                "word/document.xml" to body.toByteArray())
            val blocks = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).blocks
            requireNotNull((blocks.single() as PdfParagraph).listLabel)
        }

        val rounded = """<w:tabs><w:tab w:val="left" w:pos="453"/><w:tab w:val="left" w:pos="455"/></w:tabs>"""
        for (tabs in listOf("", rounded)) {
            val saved = label(tabs)
            assertEquals(true, saved.useIndentAsImplicitTab)
            assertEquals(false, saved.ignoreIndentTab)
        }
        val explicit = label("""<w:tabs><w:tab w:val="num" w:pos="660"/></w:tabs>""")
        assertEquals(33f, explicit.tabStop)
        assertEquals(false, explicit.useIndentAsImplicitTab)
        assertEquals(false, label("", indent = 455).useIndentAsImplicitTab)
        val legacy = """<w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="14"/>"""
        assertEquals(false, label("", mode = legacy).useIndentAsImplicitTab)
        val modern = legacy.replace("14", "15")
        assertEquals(true, label("", mode = modern, family = "Courier New").useIndentAsImplicitTab)
        assertEquals(true, label(rounded, mode = modern, family = "Courier New").useIndentAsImplicitTab)
        assertEquals(false, label("", mode = modern, family = "Arial").useIndentAsImplicitTab)
        assertEquals(false, label("", mode = legacy, family = "Courier New").useIndentAsImplicitTab)
        val modernExplicit = label("""<w:tabs><w:tab w:val="num" w:pos="660"/></w:tabs>""", mode = modern, family = "Courier New")
        assertEquals(33f, modernExplicit.tabStop)
        assertEquals(false, modernExplicit.useIndentAsImplicitTab)
    }

    @Test
    fun `hanging list text uses the first reachable ruler stop after its marker`() {
        val support = NativeWordFeatureSupport(temporary)
        val base = PdfFixture.unzip(support.bytes("/passive-print-metadata/numbering-name/control/a4/source.docx"))
        val document = base.getValue("word/document.xml").decodeToString()
        val section = requireNotNull(Regex("""<w:sectPr\b.*?</w:sectPr>""", RegexOption.DOT_MATCHES_ALL).find(document)).value
        val tabs = """<w:tabs><w:tab w:val="left" w:pos="851"/><w:tab w:val="num" w:pos="1134"/><w:tab w:val="left" w:pos="1701"/></w:tabs>"""
        val cases = listOf("%1." to 42.55f, "WW%1." to 56.7f, "WWWW%1." to 85.05f)
        val definitions = cases.mapIndexed { index, (marker, _) ->
            val id = index + 1
            """<w:abstractNum w:abstractNumId="$id"><w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/>
                <w:lvlText w:val="$marker"/><w:lvlJc w:val="left"/><w:rPr><w:rFonts w:ascii="Liberation Sans"
                w:hAnsi="Liberation Sans"/><w:sz w:val="20"/></w:rPr></w:lvl></w:abstractNum>"""
        }.joinToString("")
        val instances = cases.indices.joinToString("") { index ->
            val id = index + 1
            """<w:num w:numId="$id"><w:abstractNumId w:val="$id"/></w:num>"""
        }
        val numbering = """<w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">$definitions$instances</w:numbering>"""
        val paragraphs = cases.indices.joinToString("") { index ->
            """<w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="${index + 1}"/></w:numPr>
                $tabs<w:ind w:left="851" w:hanging="425"/></w:pPr><w:r><w:rPr>
                <w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"/><w:sz w:val="20"/></w:rPr>
                <w:t>Probe$index</w:t></w:r></w:p>"""
        }
        val body = document.replace(Regex("""<w:body\b.*?</w:body>""", RegexOption.DOT_MATCHES_ALL)) {
            "<w:body>$paragraphs$section</w:body>"
        }
        val source = PdfFixture.zip(base + mapOf("word/document.xml" to body.toByteArray(),
            "word/numbering.xml" to numbering.toByteArray()))
        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(source)
        Loader.loadPDF(support.generate(source, "standard")).use { pdf ->
            val positions = support.positions(pdf, Regex("Probe[0-2]"))
            for ((index, case) in cases.withIndex()) {
                assertEquals(model.page.margins.left + case.second, positions.getValue("Probe$index").x, .1f)
            }
        }
    }

}
