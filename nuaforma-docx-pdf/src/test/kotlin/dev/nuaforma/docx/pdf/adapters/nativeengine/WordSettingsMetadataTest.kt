package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordSettingsMetadataTest {
    private val context = GenerationContext()
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val word15 = "http://schemas.microsoft.com/office/word/2012/wordml"

    @Test
    fun `style pane sorting accepts defined names and Word legacy codes but rejects malformed preferences`() {
        for (value in listOf("name", "priority", "font", "basedOn", "type", "default") + (0..5).map { "000$it" }) {
            assertTrue(normalize("<w:stylePaneSortMethod w:val=\"$value\"/>").elements().isEmpty())
        }
        for (bad in listOf("<w:stylePaneSortMethod/>", "<w:stylePaneSortMethod w:val=\"0006\"/>",
            "<w:stylePaneSortMethod val=\"0000\"/>", "<w:stylePaneSortMethod w:val=\"0\"/>",
            "<w:stylePaneSortMethod w:val=\"type\">text</w:stylePaneSortMethod>",
            "<w:stylePaneSortMethod w:val=\"type\"><w:p/></w:stylePaneSortMethod>",
            "<w:stylePaneSortMethod w:val=\"0000\"/><w:stylePaneSortMethod w:val=\"0004\"/>")) {
            assertThrows(NativeDocxReadException::class.java, { normalize(bad) }, bad)
        }
    }

    @Test
    fun `privacy and drawing-grid preferences are validated nonprinting editor metadata`() {
        val values = """<w:removePersonalInformation/><w:removeDateAndTime/><w:doNotUseMarginsForDrawingGridOrigin w:val="true"/>
            <w:savePreviewPicture/><w:drawingGridHorizontalSpacing w:val="100"/><w:drawingGridVerticalSpacing w:val="284"/>
            <w:drawingGridHorizontalOrigin w:val="1134"/><w:drawingGridVerticalOrigin w:val="0"/>
            <w:displayHorizontalDrawingGridEvery w:val="0"/><w:displayVerticalDrawingGridEvery w:val="2"/>"""
        assertTrue(normalize(values).elements().isEmpty())
        for (name in listOf("removePersonalInformation", "removeDateAndTime")) for (value in listOf("0", "1", "true", "false", "on", "off")) {
            assertTrue(normalize("<w:$name w:val=\"$value\"/>").elements().isEmpty())
        }
        assertEquals(listOf("defaultTabStop"), normalize(values + "<w:defaultTabStop w:val=\"720\"/>").elements().map { it.name.localPart })
    }

    @Test
    fun `editor preferences reject duplicates nested data wrong namespaces missing and invalid numbers`() {
        for (bad in listOf("<w:removePersonalInformation/><w:removePersonalInformation/>",
            "<w:removeDateAndTime/><w:removeDateAndTime/>", "<w:removeDateAndTime w:val=\"invalid\"/>",
            "<w:removePersonalInformation w:val=\"invalid\"/>", "<w:removePersonalInformation><w:p/></w:removePersonalInformation>",
            "<w:drawingGridHorizontalSpacing w:val=\"100\"/><w:drawingGridHorizontalSpacing w:val=\"100\"/>",
            "<w:drawingGridHorizontalSpacing w:val=\"0\"/>", "<w:drawingGridHorizontalSpacing w:val=\"-1\"/>",
            "<w:drawingGridVerticalSpacing/>", "<w:drawingGridVerticalOrigin w:val=\"2147483648\"/>",
            "<w:displayVerticalDrawingGridEvery w:val=\"abc\"/>", "<w:displayHorizontalDrawingGridEvery val=\"2\"/>",
            "<w:drawingGridHorizontalOrigin w:val=\"1\">text</w:drawingGridHorizontalOrigin>")) {
            assertThrows(NativeDocxReadException::class.java, { normalize(bad) }, bad)
        }
    }

    @Test
    fun `placeholder resave preference is inert when no saved placeholder is displayed`() {
        val control = """<w:sdt><w:sdtPr><w:placeholder><w:docPart w:val="Example"/></w:placeholder></w:sdtPr></w:sdt>"""
        assertTrue(normalize("<w:formsDesign/>", control).elements().isEmpty())
        val displayed = control.replace("</w:sdtPr>", "<w:showingPlcHdr/></w:sdtPr>")
        assertThrows(NativeDocxReadException::class.java) { normalize("<w:formsDesign/>", displayed) }
        assertTrue(normalize("""<w:formsDesign w:val="false"/>""", displayed).elements().isEmpty())
        assertThrows(NativeDocxReadException::class.java) { normalize("<w:formsDesign/><w:formsDesign/>") }
        assertThrows(NativeDocxReadException::class.java) { normalize("""<w:formsDesign w:val="invalid"/>""") }
    }

    @Test
    fun `font saving preferences do not override output font policy and reject malformed toggles`() {
        for (name in listOf("embedTrueTypeFonts", "saveSubsetFonts")) {
            for (value in listOf("", " w:val=\"1\"", " w:val=\"0\"", " w:val=\"true\"", " w:val=\"false\"", " w:val=\"on\"", " w:val=\"off\""))
                assertTrue(normalize("<w:$name$value/>").elements().isEmpty())
            for (bad in listOf("<w:$name w:val=\"invalid\"/>", "<w:$name val=\"1\"/>",
                "<w:$name>text</w:$name>", "<w:$name><w:p/></w:$name>", "<w:$name/><w:$name/>"))
                assertThrows(NativeDocxReadException::class.java, { normalize(bad) }, bad)
        }
    }

    @Test
    fun `the smart tag save preference preserves the saved content and is validated as an editor toggle`() {
        val name = "doNotEmbedSmartTags"
        for (value in listOf("", """ w:val="on"""", """ w:val="off"""")) {
            assertTrue(normalize("<w:$name$value/>").elements().isEmpty())
        }
        for (bad in listOf("""<w:$name w:val="unknown"/>""", "<w:$name/><w:$name/>", "<w:$name><w:p/></w:$name>")) {
            assertThrows(NativeDocxReadException::class.java) { normalize(bad) }
        }
    }

    private fun xml(content: String) = ConversionXml(context).read(content.toByteArray())

    private fun normalize(content: String, document: String = "") = xml("""<w:settings xmlns:w="$word" xmlns:w15="$word15">$content</w:settings>""").also { root ->
        WordSettingsMetadata(context).normalize(mapOf("word/settings.xml" to root,
            "word/document.xml" to xml("""<w:document xmlns:w="$word">$document</w:document>"""))) { _, node ->
            NativeDocxReadException("Unsupported Word document settings", "word/settings.xml", location = "xml:${node.sourceLine}:${node.sourceColumn}")
        }
    }

    private fun compat(name: String, value: String = "1", extra: String = "") =
        """<w:compatSetting w:name="$name" w:uri="http://schemas.microsoft.com/office/word" w:val="$value" $extra/>"""

    @Test
    fun `named style pane filters are passive and validated individually`() {
        assertTrue(normalize("""<w:stylePaneFormatFilter w:allStyles="1" w:customStyles="false" w:top3HeadingStyles="on"/>""").elements().isEmpty())
        assertTrue(normalize("""<w:stylePaneFormatFilter w:val="3F01" w:allStyles="1"/>""").elements().isEmpty())
        assertThrows(NativeDocxReadException::class.java) { normalize("""<w:stylePaneFormatFilter w:allStyles="maybe"/>""") }
        assertThrows(NativeDocxReadException::class.java) { normalize("""<w:stylePaneFormatFilter w:invented="1"/>""") }
    }

    @Test fun `editing settings are excluded while effective tab stops and note settings survive`() {
        val content = """<w:embedSystemFonts/><w:doNotIncludeSubdocsInStats w:val="off"/><w:noPunctuationKerning w:val="true"/>
            <w:stylePaneFormatFilter w:val="3F01"/><w:documentProtection w:edit="forms" w:enforcement="1" w:formatting="false" w:hash="synthetic"/>
            <w15:chartTrackingRefBased/><w:defaultTabStop w:val="480"/><w:footnotePr/>
            <w:hdrShapeDefaults xmlns:o="urn:schemas-microsoft-com:office:office" xmlns:v="urn:schemas-microsoft-com:vml"><o:shapedefaults v:ext="edit" spidmax="1026"/><o:shapelayout v:ext="edit"><o:idmap v:ext="edit" data="1"/></o:shapelayout></w:hdrShapeDefaults>"""
        val root = normalize(content)
        assertEquals(listOf("defaultTabStop", "footnotePr"), root.elements().map { it.name.localPart })
        assertEquals("480", root.elements().first().attribute(word, "val"))
        WordSettingsMetadata(context).normalize(emptyMap()) { _, _ -> error("No settings") }
    }

    @Test fun `recognized compatibility switches retain compatibility mode and do not remove unknown flags`() {
        for (value in listOf("1", "true", "on", "0", "false", "off")) {
            val flags = listOf("overrideTableStyleFontSizeAndJustification", "enableOpenTypeFeatures", "doNotFlipMirrorIndents", "differentiateMultirowTableHeaders")
                .joinToString("") { compat(it, value) }
            val root = normalize("<w:compat><w:doNotUseHTMLParagraphAutoSpacing/>$flags${compat("compatibilityMode", "15")}<w:unknown/></w:compat>")
            assertEquals(listOf("compatSetting", "unknown"), root.elements().single().elements().map { it.name.localPart })
            assertEquals("compatibilityMode", root.elements().single().elements().first().attribute(word, "name"))
        }
        assertTrue(normalize("<w15:unknown/>").elements().isNotEmpty())
        assertTrue(normalize("<w:compat><w15:unknown/></w:compat>").elements().single().elements().isNotEmpty())
    }

    @Test
    fun `extra underline descent is inactive for western text but qualified separately for East Asian text`() {
        val western = """<w:p><w:r><w:rPr><w:u w:val="single"/></w:rPr><w:t>Underlined text</w:t></w:r></w:p>"""
        val setting = """<w:compat><w:spaceForUL/></w:compat>"""
        val off = """<w:compat><w:spaceForUL w:val="off"/></w:compat>"""
        assertTrue(normalize(setting, western).elements().single().elements().isEmpty())
        val asian = western.replace("Underlined text", "漢字").replace("single", "double")
        assertTrue(normalize(setting, asian.replace("double", "none")).elements().single().elements().isEmpty())
        val forced = western.replace("<w:u ", """<w:rFonts w:hint="eastAsia"/><w:u """)
        val dynamicContent = "<w:fldSimple w:instr=\"DOCPROPERTY Example\"/>"
        for (content in listOf(asian, forced, dynamicContent)) {
            assertThrows(NativeDocxReadException::class.java) { normalize(setting, content) }
            assertTrue(normalize(off, content).elements().single().elements().isEmpty())
        }
        assertThrows(NativeDocxReadException::class.java) {
            normalize("""<w:compat><w:spaceForUL w:val="maybe"/></w:compat>""", western)
        }
    }

    @Test
    fun `width balancing is inert for western text and cannot silently change East Asian spacing`() {
        val western = """<w:p><w:r><w:t>Mixed ordinary text 123, left and right.</w:t></w:r></w:p>"""
        val wide = listOf("Text　Text", "Text Ａ", "Text 가나다", "Text 漢字")
        val toggle = "<w:balanceSingleByteDoubleByteWidth/>"
        assertTrue(normalize("<w:compat>$toggle</w:compat>", western).elements().single().elements().isEmpty())
        for (text in wide) {
            val content = "<w:p><w:r><w:t>$text</w:t></w:r></w:p>"
            val off = """<w:balanceSingleByteDoubleByteWidth w:val="off"/>"""
            assertTrue(normalize("<w:compat>$off</w:compat>", content).elements().single().elements().isEmpty())
            assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat>$toggle</w:compat>", content) }
        }
        for (bad in listOf(toggle + toggle, """<w:balanceSingleByteDoubleByteWidth w:val="unknown"/>""",
            "<w:balanceSingleByteDoubleByteWidth><w:p/></w:balanceSingleByteDoubleByteWidth>")) {
            assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat>$bad</w:compat>", western) }
        }
    }

    @Test
    fun `modern Traditional Chinese space balancing preserves its separate line-grid policy`() {
        val xml = ConversionXml(context)
        fun formatting(mode: String, enabled: String, additionalContent: String = "",
            footerContent: String = ""): WordSettingsMetadata.Formatting {
            val settings = """<w:settings xmlns:w="$word"><w:themeFontLang w:eastAsia="zh-TW"/>
                <w:compat><w:balanceSingleByteDoubleByteWidth w:val="$enabled"/>
                <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="$mode"/>
                </w:compat></w:settings>"""
            val document = """<w:document xmlns:w="$word"><w:body><w:p><w:r><w:t>文字 A 文件</w:t></w:r>
                $additionalContent</w:p><w:sectPr><w:docGrid w:type="lines" w:linePitch="360"/></w:sectPr></w:body></w:document>"""
            val parts = mutableMapOf(
                "word/settings.xml" to xml.read(settings.toByteArray()),
                "word/document.xml" to xml.read(document.toByteArray()),
            )
            if (footerContent.isNotEmpty()) {
                val footer = """<w:ftr xmlns:w="$word"><w:p>$footerContent</w:p></w:ftr>"""
                parts["word/footer1.xml"] = xml.read(footer.toByteArray())
            }
            return WordSettingsMetadata(context).normalize(parts) { name, node -> NativeDocxReadException(node.name.localPart, name) }
        }

        val modern = formatting("15", "1")
        assertTrue(modern.balanceEastAsianSpaceWidth)
        assertFalse(modern.balanceCharacterGrid)
        val page = """<w:r><w:fldChar w:fldCharType="begin"/></w:r><w:r><w:instrText>PAGE</w:instrText></w:r>
            <w:r><w:fldChar w:fldCharType="separate"/></w:r><w:r><w:t>1</w:t></w:r><w:r><w:fldChar w:fldCharType="end"/></w:r>"""
        assertTrue(formatting("15", "1", footerContent = page).balanceEastAsianSpaceWidth)
        assertFalse(formatting("15", "0").balanceEastAsianSpaceWidth)
        assertThrows(NativeDocxReadException::class.java) {
            formatting("15", "1", footerContent = "<w:r><w:t>頁</w:t></w:r>$page")
        }
        assertThrows(NativeDocxReadException::class.java) { formatting("14", "1") }
        assertThrows(NativeDocxReadException::class.java) {
            formatting("15", "1", """<w:fldSimple w:instr="DOCPROPERTY Example"/>""")
        }
    }

    @Test
    fun `Far East layout is inert with Arabic text unless East Asian typography can participate`() {
        val flag = "<w:compat><w:useFELayout/></w:compat>"
        val arabic = """<w:p><w:pPr><w:bidi/></w:pPr><w:r><w:rPr><w:rtl/></w:rPr><w:t>العربية Latin 123</w:t></w:r></w:p>"""
        assertTrue(normalize(flag, arabic).elements().single().elements().isEmpty())
        for (extra in listOf("<w:t>漢字</w:t>", "<w:t>，</w:t>", "<w:t>\uD840\uDC00</w:t>",
            """<w:sym w:font="Symbol" w:char="F0B7"/>""", """<w:fldSimple w:instr="DOCPROPERTY 漢字"/>""")) {
            assertThrows(NativeDocxReadException::class.java) {
                normalize(flag, arabic.replace("</w:r>", "$extra</w:r>"))
            }
        }
    }

    @Test
    fun `modern compatibility modes resolve East Asian layout without the legacy force flag`() {
        val text = "<w:p><w:r><w:t>中文（測試）ABC１２３</w:t></w:r></w:p>"
        for (mode in listOf("14", "15")) {
            val settings = "<w:compat>${compat("compatibilityMode", mode)}<w:useFELayout/></w:compat>"
            val entries = normalize(settings, text).elements().single().elements()
            assertEquals(listOf("compatSetting"), entries.map { it.name.localPart })
        }
        for (mode in listOf("11", "12")) {
            val settings = "<w:compat>${compat("compatibilityMode", mode)}<w:useFELayout/></w:compat>"
            assertThrows(NativeDocxReadException::class.java) { normalize(settings, text) }
        }
    }

    @Test
    fun `modern compatibility modes accept the inactive underline descent switch`() {
        val body = """<w:p><w:r><w:rPr><w:u w:val="double"/></w:rPr><w:t>中文（測試）</w:t></w:r></w:p>"""
        for (mode in listOf("14", "15")) {
            val settings = "<w:compat>${compat("compatibilityMode", mode)}<w:spaceForUL/></w:compat>"
            assertEquals(listOf("compatSetting"), normalize(settings, body).elements().single().elements().map { it.name.localPart })
        }
        val old = "<w:compat>${compat("compatibilityMode", "12")}<w:spaceForUL/></w:compat>"
        assertThrows(NativeDocxReadException::class.java) { normalize(old, body) }
    }

    @Test
    fun `numeric page fields cannot make the backslash display setting active`() {
        val setting = "<w:compat><w:doNotLeaveBackslashAlone/></w:compat>"
        for (field in listOf(
            """<w:fldSimple w:instr="PAGE \* MERGEFORMAT"><w:r><w:t>2</w:t></w:r></w:fldSimple>""",
            """<w:r><w:instrText>NUMPAGES \# 0</w:instrText></w:r>""",
            """<w:r><w:instrText>SECTIONPAGES</w:instrText></w:r>""",
        )) assertTrue(normalize(setting, "<w:p>$field</w:p>").elements().single().elements().isEmpty())

        for (content in listOf(
            """<w:p><w:r><w:t>Japanese \ Latin</w:t></w:r></w:p>""",
            """<w:lvl><w:lvlText w:val="\%1"/></w:lvl>""",
            """<w:p><w:r><w:instrText>DOCPROPERTY subject</w:instrText></w:r></w:p>""",
            """<w:p><w:fldSimple w:instr="PAGE \# &quot;\&quot;"/></w:p>""",
        )) assertThrows(NativeDocxReadException::class.java) { normalize(setting, content) }
    }

    @Test
    fun `alternate kinsoku rules are ignored only when inactive for the document text`() {
        val flag = "useAltKinsokuLineBreakRules"
        val western = """<w:p><w:r><w:rPr><w:lang w:val="en-GB"/></w:rPr><w:t>Text and punctuation, 30%.</w:t></w:r></w:p>"""
        val setting = "<w:compat><w:$flag/></w:compat>"
        assertTrue(normalize(setting, western).elements().single().elements().isEmpty())
        for (content in listOf(western.replace("en-GB", "zh-TW"), western.replace("en-GB", "und-Hans"),
            western.replace("30%", "30％"), western.replace("Text", "漢字"),
            western.replace("<w:p>", "<w:p><w:pPr><w:kinsoku/></w:pPr>"))) {
            assertThrows(NativeDocxReadException::class.java) { normalize(setting, content) }
            val disabled = """<w:compat><w:$flag w:val="off"/></w:compat>"""
            assertTrue(normalize(disabled, content).elements().single().elements().isEmpty())
        }
        for (invalid in listOf("<w:$flag/><w:$flag/>", """<w:$flag w:val="unknown"/>""")) {
            assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat>$invalid</w:compat>", western) }
        }
    }

    @Test
    fun `page border exclusions are passive when no section declares page borders`() {
        val sides = listOf("top", "right", "bottom", "left").joinToString("") {
            """<w:$it w:val="single" w:sz="8" w:space="4"/>"""
        }
        val bordered = """<w:sectPr><w:pgBorders w:offsetFrom="page">$sides</w:pgBorders></w:sectPr>"""
        for (flag in listOf("bordersDoNotSurroundHeader", "bordersDoNotSurroundFooter")) {
            assertTrue(normalize("<w:$flag/>", "<w:p/>").elements().isEmpty())
            assertTrue(normalize("""<w:$flag w:val="off"/>""", bordered).elements().isEmpty())
            assertThrows(NativeDocxReadException::class.java) { normalize("<w:$flag/>", bordered) }
            for (bad in listOf("<w:$flag/><w:$flag/>", """<w:$flag w:val="unknown"/>""")) {
                assertThrows(NativeDocxReadException::class.java) { normalize(bad) }
            }
        }
    }

    @Test
    fun `legacy table spacing flag is validated independently of inherited paragraph styles`() {
        val flag = "allowSpaceOfSameStyleInTable"
        val wordParagraph = "<w:p><w:pPr><w:contextualSpacing/></w:pPr><w:r><w:t>Paragraph</w:t></w:r></w:p>"
        val cell = "<w:tbl><w:tr><w:tc>$wordParagraph</w:tc></w:tr></w:tbl>"
        val on = "<w:compat><w:$flag/></w:compat>"
        val off = """<w:compat><w:$flag w:val="off"/></w:compat>"""
        assertTrue(normalize(on, wordParagraph).elements().single().elements().isEmpty())
        assertTrue(normalize(on, cell.replace("<w:contextualSpacing/>", "")).elements().single().elements().isEmpty())
        assertTrue(normalize(off, cell).elements().single().elements().isEmpty())
        assertTrue(normalize(on, cell).elements().single().elements().isEmpty())
        assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat><w:$flag/><w:$flag/></w:compat>", wordParagraph) }
    }

    @Test
    fun `Word schema editor switches are passive without mapped story content`() {
        val flags = listOf("doNotValidateAgainstSchema", "doNotDemarcateInvalidXml")
        val switches = flags.joinToString("") { "<w:$it/>" }
        assertTrue(normalize(switches, "<w:p/>").elements().isEmpty())
        for (marker in listOf("customXml", "customXmlPr", "dataBinding", "attachedSchema")) {
            assertThrows(NativeDocxReadException::class.java) { normalize(switches, "<w:$marker/>") }
        }
        for (flag in flags) {
            assertThrows(NativeDocxReadException::class.java) { normalize("<w:$flag/><w:$flag/>") }
            assertThrows(NativeDocxReadException::class.java) { normalize("""<w:$flag w:val="unknown"/>""") }
        }
    }

    @Test fun `table precedence and identifier-only header defaults survive while visible defaults still reject`() {
        assertTrue(normalize("<w:compat>${compat("overrideTableStyleFontSizeAndJustification", "0")}</w:compat>", "<w:tbl/>").elements().single().elements().isEmpty())
        assertTrue(normalize("<w:compat>${compat("overrideTableStyleFontSizeAndJustification")}</w:compat>", "<w:tbl/>").elements().single().elements().isEmpty())
        assertTrue(normalize("<w:hdrShapeDefaults/>", """<v:line xmlns:v="urn:schemas-microsoft-com:vml"/>""").elements().isEmpty())
        assertThrows(NativeDocxReadException::class.java) {
            normalize("""<w:hdrShapeDefaults xmlns:o="urn:schemas-microsoft-com:office:office"><o:shapedefaults fillcolor="red"/></w:hdrShapeDefaults>""")
        }
    }

    @Test fun `known setting names cannot disguise nested text attributes or invalid toggles`() {
        for (value in listOf("<w:embedSystemFonts w:val=\"invalid\"/>", "<w:noPunctuationKerning extra=\"1\"/>",
            "<w:noPunctuationKerning>text</w:noPunctuationKerning>", "<w:noPunctuationKerning><w:p/></w:noPunctuationKerning>",
            "<w:stylePaneFormatFilter w:val=\"xyz\"/>", "<w:stylePaneFormatFilter w15:val=\"3F01\"/>",
            "<w:documentProtection w:edit=\"invalid\"/>", "<w:documentProtection w:enforcement=\"invalid\"/>",
            "<w:documentProtection unexpected=\"1\"/>", "<w:hdrShapeDefaults unexpected=\"1\"/>",
            "<w:hdrShapeDefaults><w:p/></w:hdrShapeDefaults>", "<w15:chartTrackingRefBased w15:val=\"invalid\"/>")) {
            val error = assertThrows(NativeDocxReadException::class.java) { normalize(value) }
            assertEquals("word/settings.xml", error.part)
            assertTrue(error.location!!.startsWith("xml:"))
        }
    }

    @Test fun `compatibility entries reject duplicate names foreign attributes bad URIs and nested data`() {
        val valid = compat("enableOpenTypeFeatures")
        for (value in listOf(valid + valid, "<w:doNotUseHTMLParagraphAutoSpacing/><w:doNotUseHTMLParagraphAutoSpacing/>",
            compat("enableOpenTypeFeatures", "invalid"), compat("enableOpenTypeFeatures", extra = "extra=\"1\""),
            valid.replace(" w:val=\"1\"", ""),
            valid.replace("http://schemas.microsoft.com/office/word", "https://invalid.example/"),
            valid.replace("/>", "><w:p/></w:compatSetting>"), "<w:doNotUseHTMLParagraphAutoSpacing w:val=\"invalid\"/>"))
            assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat>$value</w:compat>") }
    }

    @Test
    fun `identifier defaults accept allocated IDs with existing VML and reject malformed hierarchy or visible properties`() {
        val prefix = """<w:hdrShapeDefaults xmlns:o="urn:schemas-microsoft-com:office:office" xmlns:v="urn:schemas-microsoft-com:vml">"""
        val defaults = """<o:shapedefaults v:ext="edit" spidmax="2050"/>"""
        val layout = """<o:shapelayout v:ext="edit"><o:idmap v:ext="edit" data="1,2,3"/></o:shapelayout>"""
        val vml = """<v:rect xmlns:v="urn:schemas-microsoft-com:vml"/>"""
        for (id in listOf("0", "1026", "2050", "8193", "2147483647")) {
            assertTrue(normalize(prefix + defaults.replace("2050", id) + layout + "</w:hdrShapeDefaults>", vml).elements().isEmpty())
        }
        for (bad in listOf(defaults + defaults, layout + layout, "<o:idmap data=\"1\"/>",
            defaults.replace("2050", "-1"), defaults.replace("2050", "2147483648"), defaults.replace("2050", "invalid"),
            defaults.replace("v:ext=\"edit\"", "ext=\"edit\""), defaults.replace("v:ext=\"edit\"", "v:ext=\"unknown\""),
            defaults.replace("spidmax=", "v:spidmax="), defaults.replace("/>", " style=\"width:40pt\"/>"),
            defaults.replace("/>", "><o:idmap/></o:shapedefaults>"), layout.replace("data=\"1,2,3\"", "data=\"1,1\""),
            layout.replace("data=\"1,2,3\"", "data=\"1,\""), layout.replace("data=\"1,2,3\"", "data=\"1,-2\""),
            layout.replace("data=\"1,2,3\"", "data=\"${"1,".repeat(400)}\""),
            layout.replace("data=\"1,2,3\"", "data=\"${(1..65).joinToString(",")}\""),
            layout.replace("<o:idmap", "<o:unknown"), "<o:shapelayout><o:shapedefaults/></o:shapelayout>",
            "<o:shapelayout><o:idmap/><o:idmap/></o:shapelayout>", "<o:shapedefaults>text</o:shapedefaults>")) {
            assertThrows(NativeDocxReadException::class.java, { normalize(prefix + bad + "</w:hdrShapeDefaults>", vml) }, bad)
        }
        assertThrows(NativeDocxReadException::class.java) { normalize("<w:hdrShapeDefaults/><w:hdrShapeDefaults/>") }
    }

    @Test
    fun `header stroke menu is passive and malformed color menus still reject`() {
        val menu = """<o:colormenu v:ext="edit" strokecolor="red"/>"""

        fun defaults(content: String) = """<w:hdrShapeDefaults xmlns:o="urn:schemas-microsoft-com:office:office" xmlns:v="urn:schemas-microsoft-com:vml">
            <o:shapedefaults v:ext="edit" spidmax="16385">$content</o:shapedefaults></w:hdrShapeDefaults>"""

        for (value in listOf(menu, menu.replace("red", "#00ff00"))) {
            assertTrue(normalize(defaults(value)).elements().isEmpty())
        }
        for (value in listOf(menu + menu, menu.replace("red", "#00gg00"), menu.replace("o:colormenu", "v:colormenu"),
            menu.replace("strokecolor", "fillcolor"), menu.replace("""strokecolor="red"""", ""), menu.replace("edit", "unknown"),
            menu.replace("/>", "><o:stroke/></o:colormenu>"), menu.replace("/>", ">text</o:colormenu>"))) {
            assertThrows(NativeDocxReadException::class.java) { normalize(defaults(value)) }
        }
    }

    @Test fun `inactive section grids are removed without requiring a settings part while active grids reject`() {

        fun document(grid: String) = xml("""<w:document xmlns:w="$word"><w:body><w:sectPr><w:pgSz w:w="12240" w:h="15840"/>$grid</w:sectPr></w:body></w:document>""")

        fun apply(root: dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement) {
            WordSettingsMetadata(context).normalize(mapOf("word/document.xml" to root)) { part, _ -> NativeDocxReadException("Unsupported Word document settings", part) }
        }

        for (grid in listOf("<w:docGrid/>", "<w:docGrid w:linePitch=\"360\"/>", "<w:docGrid w:type=\"default\" w:charSpace=\"0\"/>")) {
            val root = document(grid)
            apply(root)
            assertEquals(listOf("pgSz"), root.descendants().single { it.name.localPart == "sectPr" }.elements().map { it.name.localPart })
        }
        for (grid in listOf("<w:docGrid w:type=\"lines\"/>", "<w:docGrid w:type=\"linesAndChars\"/>", "<w:docGrid w:type=\"snapToChars\"/>",
            "<w:docGrid w:linePitch=\"invalid\"/>", "<w:docGrid unexpected=\"1\"/>", "<w:docGrid/><w:docGrid/>")) {
            val error = assertThrows(NativeDocxReadException::class.java) { apply(document(grid)) }
            assertEquals("word/document.xml", error.part)
        }
    }


    @Test
    fun `legacy switches remain qualified when the visible trigger is absent`() {
        val ordinary = "<w:p><w:r><w:t>Plain example</w:t></w:r></w:p>"
        val cases = mapOf(
            "doNotLeaveBackslashAlone" to listOf("<w:r><w:t>Path\\File</w:t></w:r>", "<w:r><w:instrText>DOCPROPERTY title</w:instrText></w:r>"),
        )
        for ((property, active) in cases) {
            val enabled = "<w:compat><w:$property/></w:compat>"
            val disabled = """<w:compat><w:$property w:val="0"/></w:compat>"""
            assertTrue(normalize(enabled, ordinary).elements().single().elements().isEmpty())
            for (run in active) {
                val paragraph = "<w:p>$run</w:p>"
                assertThrows(NativeDocxReadException::class.java) { normalize(enabled, paragraph) }
                assertTrue(normalize(disabled, paragraph).elements().single().elements().isEmpty())
            }
        }
    }

    @Test
    fun `Word 97 wrapping stays inactive without a negative line-relative wrapped anchor`() {
        val enabled = "<w:compat><w:shapeLayoutLikeWW8/></w:compat>"
        val disabled = """<w:compat><w:shapeLayoutLikeWW8 w:val="false"/></w:compat>"""
        fun drawing(relative: String, offset: String, wrap: String) = """<w:p><w:r><w:drawing>
            <wp:anchor xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing">
              <wp:positionV relativeFrom="$relative"><wp:posOffset>$offset</wp:posOffset></wp:positionV><wp:$wrap/>
            </wp:anchor></w:drawing></w:r></w:p>"""
        val qualified = listOf(drawing("paragraph", "-12700", "wrapTopAndBottom"),
            drawing("line", "12700", "wrapSquare"), drawing("line", "-12700", "wrapNone"))
        for (body in qualified) assertTrue(normalize(enabled, body).elements().single().elements().isEmpty())
        for (body in listOf(drawing("line", "-12700", "wrapTight"), drawing("unknown", "0", "wrapSquare"),
            drawing("line", "invalid", "wrapSquare"), """<w:p><w:pPr><w:framePr/></w:pPr></w:p>""",
            """<w:p><w:pict><o:wrap xmlns:o="urn:schemas-microsoft-com:office:word" type="square"/></w:pict></w:p>""")) {
            assertThrows(NativeDocxReadException::class.java) { normalize(enabled, body) }
            assertTrue(normalize(disabled, body).elements().single().elements().isEmpty())
        }
        for (invalid in listOf("<w:shapeLayoutLikeWW8/><w:shapeLayoutLikeWW8/>", """<w:shapeLayoutLikeWW8 val="1"/>""",
            "<w:shapeLayoutLikeWW8><w:p/></w:shapeLayoutLikeWW8>")) {
            assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat>$invalid</w:compat>") }
        }
    }

    @Test
    fun `soft-break justification maps a unique validated compatibility switch`() {
        fun formatting(switch: String): WordSettingsMetadata.Formatting {
            val settings = xml("""<w:settings xmlns:w="$word"><w:compat>$switch</w:compat></w:settings>""")
            return WordSettingsMetadata(context).normalize(mapOf("word/settings.xml" to settings)) { part, _ ->
                NativeDocxReadException("Unsupported Word document settings", part)
            }
        }
        val enabled = "<w:doNotExpandShiftReturn/>"
        assertTrue(formatting("").justifySoftLineBreaks)
        assertFalse(formatting(enabled).justifySoftLineBreaks)
        assertTrue(formatting("""<w:doNotExpandShiftReturn w:val="0"/>""").justifySoftLineBreaks)
        for (invalid in listOf(enabled + enabled, """<w:doNotExpandShiftReturn w:val="invalid"/>""",
            "<w:doNotExpandShiftReturn><w:p/></w:doNotExpandShiftReturn>")) {
            assertThrows(NativeDocxReadException::class.java) { formatting(invalid) }
        }
    }

    @Test
    fun `the style chosen when an editor applies list numbering does not change saved formatting`() {
        val numbered = """<w:p><w:pPr><w:pStyle w:val="ListParagraph"/><w:numPr><w:numId w:val="1"/></w:numPr></w:pPr>
            <w:r><w:t>Existing list item</w:t></w:r></w:p>"""
        val flag = "useNormalStyleForList"
        for (value in listOf("", " w:val=\"true\"", " w:val=\"off\"")) {
            val settings = normalize("<w:compat><w:$flag$value/></w:compat>", numbered)
            assertTrue(settings.elements().single().elements().isEmpty())
        }
        for (invalid in listOf("<w:$flag/><w:$flag/>", "<w:$flag val=\"0\"/>",
            "<w:$flag w:val=\"invalid\"/>", "<w:$flag><w:p/></w:$flag>")) {
            assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat>$invalid</w:compat>", numbered) }
        }
    }

    @Test
    fun `supplementary smart tag names are accepted only as passive identities`() {
        val type = """<w:smartTagType w:namespaceuri="urn:qualified" w:name="locality"/>"""
        assertTrue(normalize(type).elements().isEmpty())
        for (bad in listOf(type + type, type.replace("urn:qualified", "relative"),
            type.replace("w:name", "name"), type.replace("/>", """ w:url="https://example.test/"/>"""),
            type.replace("/>", "><w:p/></w:smartTagType>"))) {
            assertThrows(NativeDocxReadException::class.java) { normalize(bad) }
        }
    }

    @Test
    fun `indent suppression is inert without an object that can wrap text at its sides`() {
        val flag = "doNotSuppressIndentation"
        val enabled = "<w:compat><w:$flag/></w:compat>"
        val disabled = """<w:compat><w:$flag w:val="false"/></w:compat>"""
        val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"

        fun drawing(wrap: String) = """<w:drawing xmlns:wp="$wp"><wp:anchor>$wrap</wp:anchor></w:drawing>"""

        val inactive = listOf("<w:p/>", drawing("<wp:wrapNone/>"), drawing("<wp:wrapTopAndBottom/>"),
            """<w:pict><v:wrap xmlns:v="urn:schemas-microsoft-com:office:word" type="none"/></w:pict>""")
        inactive.forEach { assertTrue(normalize(enabled, it).elements().single().elements().isEmpty()) }

        val active = listOf(drawing("<wp:wrapSquare/>"), drawing("<wp:wrapThrough/>"), drawing(""),
            drawing("<wp:wrapNone/><wp:wrapTight/>"), "<w:tblpPr/>", "<w:framePr/>",
            """<w:pict><v:wrap xmlns:v="urn:schemas-microsoft-com:office:word" type="tight"/></w:pict>""")
        for (body in active) {
            assertThrows(NativeDocxReadException::class.java, { normalize(enabled, body) }, body)
            assertTrue(normalize(disabled, body).elements().single().elements().isEmpty())
        }
        for (invalid in listOf("<w:$flag/><w:$flag/>", """<w:$flag w:val="unknown"/>""", "<w:$flag><w:p/></w:$flag>")) {
            assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat>$invalid</w:compat>") }
        }
    }

    @Test
    fun `explicit permission overrides the secondary track-bottom preference regardless of property order`() {
        val flag = "allowHyphenationAtTrackBottom"
        val secondary = "useWord2013TrackBottomHyphenation"
        val enabled = "<w:compat>${compat(flag)}</w:compat>"
        val disabled = "<w:compat>${compat(flag, "0")}</w:compat>"
        val plain = "<w:p><w:r><w:t>Simple text</w:t></w:r></w:p>"
        assertTrue(normalize(enabled, plain).elements().single().elements().isEmpty())
        assertTrue(normalize(disabled, plain).elements().single().elements().isEmpty())
        val candidates = listOf(plain.replace("Simple text", "long-term"),
            plain.replace("Simple text", "dis\u00ADcretionary"), "<w:r><w:softHyphen/></w:r>",
            "<w:r><w:instrText>PAGE</w:instrText></w:r>", "<w:fldSimple/>", "<w:sym/>")
        for (content in candidates) {
            for (alternate in listOf(compat(secondary), compat(secondary, "0"))) {
                for (settings in listOf(compat(flag) + alternate, alternate + compat(flag))) {
                    assertTrue(normalize("<w:compat>$settings</w:compat>", content).elements().single().elements().isEmpty())
                }
                assertThrows(NativeDocxReadException::class.java) {
                    normalize("<w:compat>${compat(flag, "0")}$alternate</w:compat>", content)
                }
                assertEquals(secondary, normalize("<w:compat>$alternate</w:compat>", content).elements().single().elements().single()
                    .attribute(word, "name"))
            }
            assertTrue(normalize(disabled, content).elements().single().elements().isEmpty())
        }
        val invalidSettings = listOf(compat(flag) + compat(flag), compat(flag, "unknown"),
            compat(flag, extra = """w:extra="1""""),
            compat(flag) + compat(secondary) + compat(secondary), compat(flag) + compat(secondary, "invalid"),
            compat(flag) + compat(secondary).replace("http://schemas.microsoft.com/office/word", "urn:invalid"))
        for (invalid in invalidSettings) {
            assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat>$invalid</w:compat>", plain) }
        }
    }

    @Test
    fun `table layout preferences are inert with complete widths and no side wrapping floats`() {
        val constrained = "doNotAutofitConstrainedTables"
        val widthOverride = "autofitToFirstFixedWidthCell"
        val cell = """<w:tc><w:tcPr><w:tcW w:type="dxa" w:w="1440"/></w:tcPr><w:p/></w:tc>"""
        val auto = "<w:tbl><w:tr>$cell</w:tr></w:tbl>"
        val unspecified = auto.replace(Regex("<w:tcPr>.*?</w:tcPr>"), "")
        val fixed = unspecified.replace("<w:tbl>", """<w:tbl><w:tblPr><w:tblLayout w:type="fixed"/></w:tblPr>""")
        val float = "<w:p><w:pPr><w:framePr/></w:pPr></w:p>"

        assertTrue(normalize("<w:compat><w:$constrained/><w:$widthOverride/></w:compat>", auto).elements().single().elements().isEmpty())
        assertTrue(normalize("<w:compat><w:$constrained/><w:$widthOverride/></w:compat>", fixed + float).elements().single().elements().isEmpty())
        assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat><w:$constrained/></w:compat>", auto + float) }
        assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat><w:$widthOverride/></w:compat>", unspecified) }
        assertTrue(normalize("""<w:compat><w:$constrained w:val="0"/><w:$widthOverride w:val="0"/></w:compat>""",
            unspecified + float).elements().single().elements().isEmpty())
        for (flag in listOf(constrained, widthOverride)) {
            for (bad in listOf("<w:$flag/><w:$flag/>", """<w:$flag w:val="invalid"/>""")) {
                assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat>$bad</w:compat>", auto) }
            }
        }
    }

    @Test
    fun `fixed Hangul widths require absence of Korean text and symbol substitutions`() {
        val flag = "displayHangulFixedWidth"
        val ordinary = "<w:p><w:r><w:t>Latin text</w:t></w:r></w:p>"
        assertTrue(normalize("<w:compat><w:$flag/></w:compat>", ordinary).elements().single().elements().isEmpty())
        val influenced = listOf("<w:t>한글</w:t>", "<w:instrText> han 한 </w:instrText>",
            """<w:fldSimple w:instr="FIELD 가"/>""", "<w:sym/>")
        for (content in influenced) {
            assertThrows(NativeDocxReadException::class.java) {
                normalize("<w:compat><w:$flag/></w:compat>", content)
            }
        }
    }

    @Test
    fun `placement flags retain their restrictions for floating shapes in cells and floating tables`() {
        val align = "doNotVertAlignCellWithSp"
        val split = "doNotBreakConstrainedForcedTable"
        val inline = """<w:drawing xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"><wp:inline/></w:drawing>"""
        val anchored = inline.replace("wp:inline", "wp:anchor")
        val ordinary = "<w:tbl><w:tr><w:tc><w:p><w:r>$inline</w:r></w:p></w:tc></w:tr></w:tbl>"
        val outside = "<w:p><w:r>$anchored</w:r></w:p>$ordinary"
        for (story in listOf(ordinary, outside)) {
            assertTrue(normalize("<w:compat><w:$align/><w:$split/></w:compat>", story).elements().single().elements().isEmpty())
        }
        val inside = ordinary.replace(inline, anchored)
        val legacy = ordinary.replace(inline, "<w:pict/>")
        for (story in listOf(inside, legacy)) {
            assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat><w:$align/></w:compat>", story) }
        }
        val floating = ordinary.replace("<w:tbl>", "<w:tbl><w:tblPr><w:tblpPr/></w:tblPr>")
        assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat><w:$split/></w:compat>", floating) }
        for (flag in listOf(align, split)) {
            assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat><w:$flag/><w:$flag/></w:compat>", ordinary) }
        }
    }

    @Test
    fun `cached column balance needs a single column and a valid toggle`() {
        val flag = "cachedColBalance"
        val one = """<w:sectPr><w:cols w:num="1"/></w:sectPr>"""
        val two = one.replace("w:num=\"1\"", "w:num=\"2\"")
        assertTrue(normalize("<w:compat><w:$flag/></w:compat>", one).elements().single().elements().isEmpty())
        assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat><w:$flag/></w:compat>", two) }
        assertThrows(NativeDocxReadException::class.java) { normalize("<w:compat><w:$flag/><w:$flag/></w:compat>", one) }
        assertTrue(normalize("""<w:compat><w:$flag w:val="0"/></w:compat>""", two).elements().single().elements().isEmpty())
    }

}
