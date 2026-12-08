package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTable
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

        fun label(tabs: String, indent: Int = 454, mode: String = "") = run {
            val settings = originalSettings.replace(Regex("""<w:compat\b.*?</w:compat>""", RegexOption.DOT_MATCHES_ALL), "")
                .replace("</w:settings>", "<w:compat><w:doNotUseIndentAsNumberingTabStop/>$mode</w:compat></w:settings>")
            val item = """<w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr>$tabs
                <w:ind w:left="$indent" w:hanging="341"/></w:pPr><w:r><w:t>List item</w:t></w:r></w:p>"""
            val body = document.replace(Regex("""<w:body\b.*?</w:body>""", RegexOption.DOT_MATCHES_ALL)) {
                "<w:body>$item$section</w:body>"
            }
            val parts = base + mapOf("word/settings.xml" to settings.toByteArray(), "word/numbering.xml" to definitions.toByteArray(),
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
    }

}
