package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordAuthoringMetadataTest {

    @Test
    fun `next paragraph style is passive even for missing self and cyclic editor targets`() {
        val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

        fun styles(next: String) = ConversionXml(GenerationContext()).read(
            """<w:styles xmlns:w="$word"><w:style w:type="paragraph" w:styleId="Body">$next<w:basedOn w:val="Normal"/><w:rPr><w:b/></w:rPr></w:style></w:styles>""".toByteArray())

        for (target in listOf("Body", "Missing", "Other Style", "x".repeat(253))) {
            val root = styles("<w:next w:val=\"$target\"/>")
            WordAuthoringMetadata.normalize(root, "word/styles.xml", false)
            assertEquals(listOf("basedOn", "rPr"), root.elements().single().elements().map { it.name.localPart })
        }
        for (bad in listOf("<w:next/>", "<w:next w:val=\"\"/>", "<w:next val=\"Normal\"/>",
            "<w:next w:val=\"${"x".repeat(254)}\"/>", "<w:next w:val=\"Normal\" extra=\"1\"/>",
            "<w:next w:val=\"Normal\">text</w:next>", "<w:next w:val=\"Normal\"><w:p/></w:next>",
            "<w:next w:val=\"Normal\"/><w:next w:val=\"Body\"/>")) {
            assertThrows(NativeDocxReadException::class.java, { WordAuthoringMetadata.normalize(styles(bad), "word/styles.xml", false) }, bad)
        }
    }

    @Test
    fun `style revision metadata has no print behavior and only accepts a four byte hexadecimal identifier`() {
        val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

        fun styles(revision: String) = ConversionXml(GenerationContext()).read(
            """<w:styles xmlns:w="$word"><w:style w:type="paragraph" w:styleId="Body">$revision<w:rPr><w:b/></w:rPr></w:style></w:styles>""".toByteArray())

        for (value in listOf("00000000", "FFFFFFFF", "3E412d01")) {
            val root = styles("""<w:rsid w:val="$value"> </w:rsid>""")
            WordAuthoringMetadata.normalize(root, "word/styles.xml", false)
            assertEquals("rPr", root.elements().single().elements().single().name.localPart)
        }
        for (revision in listOf("""<w:rsid/>""", """<w:rsid w:val="FFFF"/>""", """<w:rsid w:val="000000000"/>""",
            """<w:rsid w:val="0000000G"/>""", """<w:rsid val="00000001"/>""", """<w:rsid w:val=" 00000001"/>""",
            """<w:rsid w:val="00000001" extra="1"/>""", """<w:rsid w:val="00000001"><w:r/></w:rsid>""",
            """<w:rsid w:val="00000001">content</w:rsid>""", """<w:rsid w:val="00000001"/><w:rsid w:val="00000002"/>""")) {
            assertThrows(NativeDocxReadException::class.java) { WordAuthoringMetadata.normalize(styles(revision), "word/styles.xml", false) }
        }
    }

    @Test
    fun `linked styles keep independent formatting definitions and validate pairing metadata`() {
        val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

        fun styles(link: String) = ConversionXml(GenerationContext()).read(
            """<w:styles xmlns:w="$word"><w:style w:type="paragraph" w:styleId="Heading">$link<w:rPr><w:b/></w:rPr></w:style></w:styles>""".toByteArray())

        val valid = styles("""<w:link w:val="HeadingChar"/>""")
        WordAuthoringMetadata.normalize(valid, "word/styles.xml", false)
        assertEquals("rPr", valid.elements().single().elements().single().name.localPart)
        for (link in listOf("<w:link/>", "<w:link w:val=\"\"/>",
            "<w:link w:val=\"x\" w:extra=\"1\"/>", "<w:link w:val=\"x\"><w:r/></w:link>",
            "<w:link w:val=\"x\"/><w:link w:val=\"y\"/>")) {
            assertThrows(NativeDocxReadException::class.java) { WordAuthoringMetadata.normalize(styles(link), "word/styles.xml", false) }
        }
    }

    private fun paragraph(content: String) = ConversionXml(GenerationContext()).read(
        ("<w:p xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" + content + "</w:p>").toByteArray())

    @Test fun `qualified proofing markers are passive while visible text remains unchanged`() {
        val root = paragraph("<w:r><w:t>Before</w:t></w:r>" +
            listOf("spellStart", "spellEnd", "gramStart", "gramEnd").joinToString("") { "<w:proofErr w:type=\"$it\"/>" } +
            "<w:r><w:t>After</w:t></w:r>")
        WordAuthoringMetadata.normalize(root, "word/document.xml", false)
        assertEquals(listOf("r", "r"), root.elements().map { it.name.localPart })
    }

    @Test fun `proofing markers cannot disguise unsupported attributes or child content`() {
        for (xml in listOf("<w:proofErr/>", "<w:proofErr w:type=\"other\"/>",
            "<w:proofErr w:type=\"spellStart\" w:other=\"1\"/>",
            "<w:proofErr w:type=\"spellStart\"><w:r><w:t>Hidden content</w:t></w:r></w:proofErr>")) {
            assertThrows(NativeDocxReadException::class.java) {
                WordAuthoringMetadata.normalize(paragraph(xml), "word/document.xml", false)
            }
        }
    }

    @Test fun `paragraph revision and collaboration identifiers do not change note separator structure`() {
        val root = paragraph("<w:r><w:separator/></w:r>")
        val word = root.name.namespaceURI
        val collaboration = "http://schemas.microsoft.com/office/word/2010/wordml"
        for ((namespace, name) in listOf(word to "rsidRDefault", collaboration to "paraId", collaboration to "textId"))
            root.attributes[javax.xml.namespace.QName(namespace, name)] = "00000001"
        WordAuthoringMetadata.normalize(root, "word/footnotes.xml", false)
        assertTrue(root.attributes.isEmpty())
        assertEquals("separator", root.elements().single().elements().single().name.localPart)
        root.attributes[javax.xml.namespace.QName(collaboration, "unknown")] = "00000001"
        WordAuthoringMetadata.normalize(root, "word/footnotes.xml", false)
        assertEquals(1, root.attributes.size)
    }

    @Test fun `inactive complex script face metadata cannot change Latin size bold or italic`() {
        val content = "<w:r><w:rPr><w:sz w:val=\"20\"/><w:szCs w:val=\"28\"/><w:bCs/><w:iCs w:val=\"1\"/></w:rPr><w:t>Latin</w:t></w:r>"
        val root = paragraph(content)
        WordAuthoringMetadata.normalize(root, "word/document.xml", false)
        assertEquals(listOf("sz"), root.elements().single().elements().first().elements().map { it.name.localPart })
        val complex = paragraph(content)
        WordAuthoringMetadata.normalize(complex, "word/document.xml", true)
        assertEquals(4, complex.elements().single().elements().first().elements().size)
        for (property in listOf("<w:szCs w:val=\"bad\"/>", "<w:szCs w:val=\"0\"/>", "<w:bCs w:val=\"bad\"/>",
            "<w:iCs unexpected=\"1\"/>", "<w:szCs w:val=\"20\"><w:t>hidden</w:t></w:szCs>"))
            assertThrows(NativeDocxReadException::class.java) { WordAuthoringMetadata.normalize(paragraph("<w:r><w:rPr>$property</w:rPr></w:r>"), "word/document.xml", false) }
    }

    @Test
    fun `ordinary East Asian text does not use a separately stored complex script face or style`() {
        val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        val saved = """<w:r><w:rPr><w:rFonts w:ascii="Arial" w:eastAsia="MS Gothic" w:cs="Times New Roman"/>
            <w:sz w:val="20"/><w:szCs w:val="28"/><w:bCs/><w:iCs/></w:rPr><w:t>東京都（資料）</w:t></w:r>"""
        val root = paragraph(saved)
        assertTrue(WordAuthoringMetadata.dormantComplexScript(listOf(root), GenerationContext()))
        WordAuthoringMetadata.normalize(root, "word/document.xml", true, dormantComplexScript = true)
        val properties = root.elements().single().elements().first().elements()
        assertEquals(listOf("rFonts", "sz"), properties.map { it.name.localPart })
        assertEquals("MS Gothic", properties.first().attribute(word, "eastAsia"))
        assertNull(properties.first().attribute(word, "cs"))
        val symbolMarker = """<w:lvl><w:numFmt w:val="bullet"/><w:lvlText w:val="&#xF0B7;"/>
            <w:rPr><w:rFonts w:ascii="Symbol" w:hAnsi="Symbol"/></w:rPr></w:lvl>"""
        assertTrue(WordAuthoringMetadata.dormantComplexScript(listOf(root, paragraph(symbolMarker)), GenerationContext()))

        for (changes in listOf(
            saved.replace("東京都（資料）", "مرحبا"),
            saved.replace("東京都（資料）", "漢字\u200F"),
            saved.replace("<w:bCs/>", "<w:rtl/>"),
            saved.replace("<w:bCs/>", "<w:cs/>"),
            saved.replace("<w:t>東京都（資料）</w:t>", """<w:fldChar w:fldCharType="begin"/>"""),
            saved.replace("w:cs=\"Times New Roman\"", """w:cs="Times New Roman" w:hint="cs""""),
            symbolMarker.replace("Symbol", "Arial"),
        )) {
            assertFalse(WordAuthoringMetadata.dormantComplexScript(listOf(paragraph(changes)), GenerationContext()))
        }
    }

    @Test
    fun `East Asian page fields do not activate the stored complex script theme`() {
        val page = """<w:fldSimple w:instr="PAGE"><w:r><w:t>1</w:t></w:r></w:fldSimple>"""
        val contents = """<w:r><w:fldChar w:fldCharType="begin"/></w:r>
            <w:r><w:instrText>TOC \o "1-3" \h</w:instrText></w:r>
            <w:r><w:fldChar w:fldCharType="end"/></w:r>"""
        val text = """<w:r><w:t>測試目錄</w:t></w:r>"""

        assertTrue(WordAuthoringMetadata.dormantComplexScript(listOf(paragraph(text + page + contents)), GenerationContext()))
        for (fields in listOf(page.replace("PAGE", "DOCPROPERTY Title"), page.replace("PAGE", """PAGE \* ROMAN"""),
                contents.replace("1-3", "3-1"), page.replace("<w:t>1", "<w:t>ع"))) {
            assertFalse(WordAuthoringMetadata.dormantComplexScript(listOf(paragraph(text + fields)), GenerationContext()))
        }
    }

    @Test
    fun `dormant bidi proofing preserves the ordinary and East Asian language settings`() {
        val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        fun settings(tag: String) = paragraph("""<w:r><w:rPr><w:lang w:val="en-US" w:eastAsia="zh-CN" w:bidi="$tag"/>
            </w:rPr><w:t>東京都（資料）</w:t></w:r>""")
        val root = settings("ar-SA")
        WordAuthoringMetadata.normalize(root, "word/document.xml", true, dormantComplexScript = true)
        val lang = root.elements().single().elements().first().elements().single()

        assertEquals("en-US", lang.attribute(word, "val"))
        assertEquals("zh-CN", lang.attribute(word, "eastAsia"))
        assertNull(lang.attribute(word, "bidi"))
        assertThrows(NativeDocxReadException::class.java) {
            WordAuthoringMetadata.normalize(settings("invalid value"), "word/document.xml", true, dormantComplexScript = true)
        }
    }

    @Test
    fun `legacy styles with a zero size retain their ordinary face when complex formatting is inactive`() {
        fun styles() = ConversionXml(GenerationContext()).read("""
            <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:style w:type="paragraph" w:styleId="Base"><w:name w:val="Base"/><w:rPr>
                <w:sz w:val="21"/><w:szCs w:val="0"/>
              </w:rPr></w:style>
            </w:styles>""".trimIndent().toByteArray())

        val ordinary = styles()
        WordAuthoringMetadata.normalize(ordinary, "word/styles.xml", false)
        assertEquals(listOf("sz"), ordinary.elements().single().elements().last().elements().map { it.name.localPart })
        val complex = styles()
        WordAuthoringMetadata.normalize(complex, "word/styles.xml", true)
        assertEquals(listOf("sz", "szCs"), complex.elements().single().elements().last().elements().map { it.name.localPart })
    }


    @Test
    fun `passive smart tags keep nested run order and styling without exposing unqualified content`() {
        val tagged = """<w:smartTag w:uri="urn:qualified" w:element="location">
            <w:r><w:rPr><w:b/></w:rPr><w:t>First</w:t></w:r>
            <w:smartTag w:uri="urn:qualified" w:element="city">
                <w:r><w:t>Second</w:t></w:r>
            </w:smartTag></w:smartTag>"""
        val root = paragraph("""<w:r><w:t>Before</w:t></w:r>$tagged<w:r><w:t>After</w:t></w:r>""")
        val originalRuns = root.descendants().filter { it.name.localPart == "r" }.toList()
        WordAuthoringMetadata.normalize(root, "word/document.xml", false)
        assertEquals(originalRuns, root.elements())
        assertEquals(listOf("rPr", "t"), root.elements()[1].elements().map { it.name.localPart })

        for (bad in listOf(tagged.replace("urn:qualified", "relative"),
            tagged.replace("w:element=", "element="), tagged.replace("<w:t>Second</w:t>", "<w:fldChar/>"),
            tagged.replace("<w:r><w:t>Second</w:t></w:r>", "<w:p/>"))) {
            assertThrows(NativeDocxReadException::class.java) {
                WordAuthoringMetadata.normalize(paragraph(bad), "word/document.xml", false)
            }
        }
    }

}
