package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.PdfParagraph
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativeNumberingCompatibilityTest {
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    private fun xml(text: String) = ConversionXml(GenerationContext()).read(text.toByteArray())

    private fun level(index: Int, format: String = "decimal", pattern: String = "%1.", extra: String = "") =
        """<w:lvl w:ilvl="$index"><w:start w:val="1"/><w:numFmt w:val="$format"/><w:lvlText w:val="$pattern"/>$extra</w:lvl>"""

    private fun root(extra: String = "", override: String = "", first: String = level(0)) = xml(
        """<w:numbering xmlns:w="$word"><w:abstractNum w:abstractNumId="0">$first</w:abstractNum><w:num w:numId="1"><w:abstractNumId w:val="0"/>$override</w:num>$extra</w:numbering>""")

    private fun paragraph(id: Int = 1, depth: Int = 0) = """<w:p><w:pPr><w:numPr><w:numId w:val="$id"/><w:ilvl w:val="$depth"/></w:numPr></w:pPr><w:r><w:t>Visible body</w:t></w:r></w:p>"""

    private fun body(text: String) = xml("""<w:body xmlns:w="$word">$text</w:body>""")

    @Test
    fun `unbound inherited levels keep ordinary body paragraphs unnumbered`() {
        val document = body("<w:p><w:r><w:t>Ordinary</w:t></w:r></w:p>")
        val paragraph = document.elements().single()
        val style = xml("""<w:style xmlns:w="$word" w:styleId="Hint"><w:pPr><w:numPr>
            <w:ilvl w:val="1"/></w:numPr></w:pPr></w:style>""")
        val plain = NativeDocxNumbering(root(), document) { listOf(style) }
        assertNull(plain.entry(paragraph))
        assertTrue(plain.hasInheritedLevelHint(paragraph))
        val copy = body("<w:p/>").elements().single()
        plain.alias(paragraph, copy)
        assertTrue(plain.hasInheritedLevelHint(copy))

        val linked = NativeDocxNumbering(root(first = level(0, extra = """<w:pStyle w:val="Hint"/>""")), document) { listOf(style) }
        assertFalse(linked.hasInheritedLevelHint(paragraph))
        val direct = body("""<w:p><w:pPr><w:numPr><w:ilvl w:val="1"/></w:numPr></w:pPr></w:p>""")
        assertThrows(IllegalArgumentException::class.java) { NativeDocxNumbering(root(), direct) { listOf(style) } }
    }

    @Test
    fun `table list items keep source order and unsupported legacy frames still reject`() {
        val document = body(paragraph() + "<w:tbl><w:tr><w:tc>${paragraph()}</w:tc><w:tc>${paragraph()}</w:tc></w:tr></w:tbl>" + paragraph())
        val numbering = NativeDocxNumbering(root(), document) { emptyList() }
        assertEquals(listOf("1.", "2.", "3.", "4."), document.descendants().filter { it.name.localPart == "p" }.map { numbering.entry(it)!!.value.text }.toList())
        assertThrows(IllegalArgumentException::class.java) { NativeDocxNumbering(root(), body("<w:txbxContent>${paragraph()}</w:txbxContent>")) { emptyList() } }
    }

    @Test
    fun `drawing text boxes continue one list independently of the main story`() {
        fun frame() = """<wps:wsp xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
             <wps:txbx><w:txbxContent>${paragraph()}${paragraph()}</w:txbxContent></wps:txbx></wps:wsp>"""
        val document = body(paragraph() + frame() + paragraph() + frame() + paragraph())
        val definition = root(override = """<w:lvlOverride w:ilvl="0"><w:startOverride w:val="5"/></w:lvlOverride>""")
        val numbering = NativeDocxNumbering(definition, document) { emptyList() }
        val labels = document.descendants().filter { it.name.localPart == "p" }
            .map { requireNotNull(numbering.entry(it)).value.text }.toList()
        assertEquals(listOf("5.", "5.", "6.", "6.", "7.", "8.", "7."), labels)
    }

    @Test
    fun `empty overrides inherit and Word uses the start stored with a full replacement level`() {
        val p = body(paragraph())
        val empty = NativeDocxNumbering(root(override = "<w:lvlOverride w:ilvl=\"0\"/>"), p) { emptyList() }
        assertEquals("1.", empty.entry(p.elements().single())!!.value.text)
        val custom = level(0, pattern = "[%1]", extra = "<w:pPr><w:ind w:left=\"720\"/></w:pPr>")
        val override = "<w:lvlOverride w:ilvl=\"0\"><w:startOverride w:val=\"5\"/>$custom</w:lvlOverride>"
        val changed = NativeDocxNumbering(root(override = override), p) { emptyList() }.entry(p.elements().single())!!
        assertEquals("[1]", changed.value.text)
        assertEquals("720", changed.level.elements().single { it.name.localPart == "pPr" }.elements().single().attribute(word, "left"))
        val noFullStart = override.replace("""<w:start w:val="1"/>""", "")
        assertEquals("[5]", NativeDocxNumbering(root(override = noFullStart), p) { emptyList() }.entry(p.elements().single())!!.value.text)
        assertThrows(IllegalArgumentException::class.java) { NativeDocxNumbering(root(override = override.replace("<w:lvl w:ilvl=\"0\"", "<w:lvl w:ilvl=\"1\"")), p) { emptyList() } }
    }

    @Test
    fun `unnumbered levels are allowed while active legacy geometry and malformed metadata fail`() {
        val noMarker = level(0, "none", "")
        val legacyGeometry = level(0, extra = "<w:legacy w:legacy=\"1\" w:legacySpace=\"0\" w:legacyIndent=\"283\"/>")
        for (definition in listOf(noMarker, legacyGeometry)) {
            val extra = "<w:abstractNum w:abstractNumId=\"9\">$definition</w:abstractNum><w:num w:numId=\"9\"><w:abstractNumId w:val=\"9\"/></w:num>"
            val p = body(paragraph())
            assertEquals("1.", NativeDocxNumbering(root(extra), p) { emptyList() }.entry(p.elements().single())!!.value.text)
            val active = body(paragraph(9))
            if (definition == noMarker) {
                assertEquals("", NativeDocxNumbering(root(extra), active) { emptyList() }.entry(active.elements().single())!!.value.text)
            } else {
                assertThrows(IllegalArgumentException::class.java) { NativeDocxNumbering(root(extra), active) { emptyList() } }
            }
            assertThrows(IllegalArgumentException::class.java) { NativeDocxNumbering(root(extra.replace("<w:lvl ", "<w:lvl unexpected=\"1\" ")), p) { emptyList() } }
        }
        val bad = level(0, "unknown", "%1")
        assertThrows(IllegalArgumentException::class.java) { NativeDocxNumbering(root("<w:abstractNum w:abstractNumId=\"9\">$bad</w:abstractNum>"), body(paragraph())) { emptyList() } }
    }

    @Test
    fun `number references use their list scope and never fabricate missing or unnumbered targets`() {
        val levels = level(0) + level(1, pattern = "%2.")
        val body = body(paragraph() + paragraph(depth = 1) + paragraph(depth = 1) + "<w:p/>" + paragraph(id = 2))
        val (heading, first, second, plain, otherList) = body.elements()
        val secondList = """<w:num w:numId="2"><w:abstractNumId w:val="0"/></w:num>"""
        val numbering = NativeDocxNumbering(root(extra = secondList, first = levels), body, capturePositions = true) { emptyList() }
        val full = NativeDocxFields.ReferenceNumber.FULL
        val relative = NativeDocxFields.ReferenceNumber.RELATIVE
        val currentLevel = NativeDocxFields.ReferenceNumber.CURRENT_LEVEL
        assertEquals("1.2", numbering.referenceNumber(first, second, full))
        assertEquals("2", numbering.referenceNumber(first, second, relative))
        assertEquals("1.2", numbering.referenceNumber(plain, second, relative))
        assertEquals("1.2", numbering.referenceNumber(otherList, second, relative))
        assertEquals("1", numbering.referenceNumber(second, heading, relative))
        assertEquals("0", numbering.referenceNumber(second, plain, full))
        assertEquals("2", numbering.referenceNumber(plain, second, currentLevel))
        assertEquals("1", numbering.referenceNumber(first, heading, currentLevel))
        assertEquals("0", numbering.referenceNumber(second, plain, currentLevel))

        val includedAncestors = level(0) + level(1, pattern = "%1.%2.")
        val compound = NativeDocxNumbering(root(extra = secondList, first = includedAncestors), body, capturePositions = true) { emptyList() }
        assertEquals("1.2", compound.referenceNumber(plain, second, currentLevel))

        val none = body(paragraph())
        val owned = NativeDocxNumbering(root(first = level(0, "none", "")), none, capturePositions = true) { emptyList() }
        assertEquals("0", numbering.referenceNumber(plain, none.elements().single(), full))
        val failure = assertThrows(IllegalArgumentException::class.java) {
            owned.referenceNumber(plain, none.elements().single(), full)
        }
        assertEquals("Paragraph-number reference to an unnumbered list level is not qualified", failure.message)
    }

    @Test
    fun `legacy Times New Roman bullet uses the printable marker Word displays`() {
        fun label(family: String, extra: String = "", pattern: String = "&#127;"): String {
            val document = body(paragraph())
            val fonts = """<w:rPr><w:rFonts w:ascii="$family" w:hAnsi="$family" $extra/></w:rPr>"""
            val definition = root(first = level(0, "bullet", pattern, fonts))
            val numbering = NativeDocxNumbering(definition, document) { emptyList() }
            return requireNotNull(numbering.entry(document.elements().single())).value.text
        }

        assertEquals("\u2022", label("Times New Roman"))
        assertEquals("\u007f", label("Arial"))
        assertEquals("\u007f", label("Times New Roman", """w:asciiTheme="minorHAnsi""""))
        assertEquals("\uf0ff", label("Symbol", pattern = "&#61695;"))
    }

    @Test
    fun `Symbol bullet size follows the paragraph mark unless numbering supplies its own size`() {
        for ((size, expected) in listOf("" to 14f, """<w:sz w:val="26"/>""" to 13f)) {
            val parts = PdfFixture.parts()
            parts["word/numbering.xml"] = """<w:numbering xmlns:w="$word"><w:abstractNum w:abstractNumId="0">
                ${level(0, "bullet", "&#61623;", """<w:rPr><w:rFonts w:ascii="Symbol" w:hAnsi="Symbol"/>$size</w:rPr>""")}
                </w:abstractNum><w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num></w:numbering>""".toByteArray()
            parts["word/_rels/document.xml.rels"] = parts.getValue("word/_rels/document.xml.rels").decodeToString()
                .replace("</Relationships>", """<Relationship Id="numbering" Target="numbering.xml"
                    Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering"/></Relationships>""").toByteArray()
            parts["[Content_Types].xml"] = parts.getValue("[Content_Types].xml").decodeToString()
                .replace("</Types>", """<Override PartName="/word/numbering.xml"
                    ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml"/></Types>""").toByteArray()
            val item = paragraph().replace("</w:pPr>", """<w:rPr><w:sz w:val="28"/></w:rPr></w:pPr>""")
                .replace("<w:r><w:t>", """<w:r><w:rPr><w:sz w:val="18"/></w:rPr><w:t>""")
            parts["word/document.xml"] = parts.getValue("word/document.xml").decodeToString()
                .replace(Regex("<w:p>.*?</w:p>")) { item }.toByteArray()
            val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
            val label = requireNotNull((model.blocks.single() as PdfParagraph).listLabel)
            assertEquals(expected, label.style.size)
            assertNull(label.markerOutline)
        }
    }

    @Test
    fun `Hebrew numeral definitions resolve visible counters and preserve unused gallery formats`() {
        fun extra(format: String) = """<w:abstractNum w:abstractNumId="9">${level(0, format)}</w:abstractNum>
            <w:num w:numId="9"><w:abstractNumId w:val="9"/></w:num>"""
        val definition = root(extra("hebrew2"), first = level(0, "hebrew1", "%1)"))
        val plain = body(paragraph() + paragraph() + paragraph())
        val numbers = NativeDocxNumbering(definition, plain) { emptyList() }
        assertEquals(listOf("א)", "ב)", "ג)"), plain.elements().map { requireNotNull(numbers.entry(it)).value.text })
        for (format in listOf("hebrew2", "chosung")) {
            assertThrows(IllegalArgumentException::class.java) {
                NativeDocxNumbering(root(extra(format)), body(paragraph(9))) { emptyList() }
            }
        }
    }

    @Test
    fun `unused ordinal numbering definitions retain other labels and active ordinal numbering stays unsupported`() {
        val ordinal = level(0, "ordinal", "%1)")
        val extra = """<w:abstractNum w:abstractNumId="9">$ordinal</w:abstractNum>
            <w:num w:numId="9"><w:abstractNumId w:val="9"/></w:num>"""
        val plain = body(paragraph() + paragraph())
        val numbers = NativeDocxNumbering(root(extra), plain) { emptyList() }
        assertEquals(listOf("1.", "2."), plain.elements().map { requireNotNull(numbers.entry(it)).value.text })

        val active = body(paragraph(9))
        var focus: XmlElement? = null
        val failure = assertThrows(IllegalArgumentException::class.java) {
            NativeDocxNumbering(root(extra), active, { focus = it }) { emptyList() }
        }
        assertEquals("Unsupported numbering format", failure.message)
        assertEquals("lvl", focus?.name?.localPart)
    }

    @Test
    fun `Japanese gallery formats are passive unless used by visible numbering`() {
        for (format in listOf("aiueoFullWidth", "decimalEnclosedCircle", "decimalFullWidth")) {
            val extra = """<w:abstractNum w:abstractNumId="9">${level(0, format)}</w:abstractNum>
                <w:num w:numId="9"><w:abstractNumId w:val="9"/></w:num>"""
            val unselected = body(paragraph() + paragraph())
            val numbers = NativeDocxNumbering(root(extra), unselected) { emptyList() }
            assertEquals(listOf("1.", "2."), unselected.elements().map { requireNotNull(numbers.entry(it)).value.text })

            var focus: XmlElement? = null
            val failure = assertThrows(IllegalArgumentException::class.java) {
                NativeDocxNumbering(root(extra), body(paragraph(9)), { focus = it }) { emptyList() }
            }
            assertEquals("Unsupported numbering format", failure.message)
            assertEquals("lvl", focus?.name?.localPart)
        }
    }

    @Test
    fun `a saved Traditional Chinese child level does not block the visible decimal list`() {
        val definition = root(first = level(0) + level(1, "ideographTraditional", "%2、") + level(2, pattern = "%2.%3"))
        val visible = body(paragraph() + paragraph())
        val result = NativeDocxNumbering(definition, visible, capturePositions = true) { emptyList() }
        assertEquals(listOf("1.", "2."), visible.elements().map { result.entry(it)!!.value.text })
        for (depth in listOf(1, 2)) {
            val failure = assertThrows(IllegalArgumentException::class.java) {
                NativeDocxNumbering(definition, body(paragraph(depth = depth))) { emptyList() }
            }
            assertEquals("Unsupported numbering format", failure.message)
        }
    }

    @Test
    fun `unused numbering style references retain other lists and active references remain unsupported`() {
        val link = """<w:numStyleLink w:val="NumberingStyle"/>"""
        val abstract = """<w:abstractNum w:abstractNumId="9">$link</w:abstractNum>"""
        val instance = """<w:num w:numId="9"><w:abstractNumId w:val="9"/></w:num>"""
        val styles = { name: String -> name == "NumberingStyle" }
        val plain = body(paragraph() + paragraph())
        val numbers = NativeDocxNumbering(root(abstract + instance), plain, isNumberingStyle = styles) { emptyList() }
        assertEquals(listOf("1.", "2."), plain.elements().map { requireNotNull(numbers.entry(it)).value.text })

        var focused: XmlElement? = null
        val failure = assertThrows(IllegalArgumentException::class.java) {
            NativeDocxNumbering(root(abstract + instance), body(paragraph(9)), { focused = it }, styles) { emptyList() }
        }
        assertTrue(failure.message.orEmpty().startsWith("Active numbering style links"))
        assertEquals("numStyleLink", focused?.name?.localPart)

        for (invalid in listOf(abstract.replace("NumberingStyle", "Unknown"), abstract.replace(link, link + link),
            abstract.replace(link, link + level(0)), abstract.replace(link, link.replace("/>", " bad=\"1\"/>")))) {
            assertThrows(IllegalArgumentException::class.java) {
                NativeDocxNumbering(root(invalid + instance), plain, isNumberingStyle = styles) { emptyList() }
            }
        }
    }

    @Test
    fun `numbering style links preserve base geometry and the referring instance overrides and counters`() {
        val abstract = """<w:abstractNum w:abstractNumId="9"><w:numStyleLink w:val="NumberingStyle"/></w:abstractNum>"""
        val override = """<w:lvlOverride w:ilvl="1"><w:startOverride w:val="7"/>${level(1, pattern = "[%2]")}</w:lvlOverride>"""
        val referring = """<w:num w:numId="9"><w:abstractNumId w:val="9"/>$override</w:num>"""
        val base = level(0, extra = """<w:pPr><w:ind w:left="360"/></w:pPr>""") + level(1, pattern = "%1.%2.")
        val document = body(paragraph(9) + paragraph(1) + paragraph(9, 1) + paragraph(9, 1) + paragraph(1, 1))
        fun resolve(numbering: XmlElement, target: String = "1") = NativeDocxNumbering(numbering, document,
            isNumberingStyle = { it == "NumberingStyle" }, styleNumberingInstance = { target }) { emptyList() }

        val applied = resolve(root(extra = abstract + referring, first = base))
        val entries = document.elements().map { requireNotNull(applied.entry(it)) }
        assertEquals(listOf("1.", "1.", "[1]", "[2]", "1.1."), entries.map { it.value.text })
        assertEquals("360", entries.first().level.elements().single { it.name.localPart == "pPr" }
            .elements().single().attribute(word, "left"))
        for (invalidTarget in listOf("0", "9", "15")) {
            assertThrows(IllegalArgumentException::class.java) { resolve(root(extra = abstract + referring, first = base), invalidTarget) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            resolve(root(extra = abstract + referring, first = base, override = """<w:lvlOverride w:ilvl="0"/>"""))
        }
    }

    @Test
    fun `resolver failures identify the first failing paragraph rather than the last style or later step`() {
        val p = body(paragraph() + paragraph() + paragraph() + paragraph())
        var focused: XmlElement? = null
        val failure = assertThrows(IllegalArgumentException::class.java) {
            NativeDocxNumbering(root(first = level(0, "upperRoman").replace("w:val=\"1\"", "w:val=\"3998\"")), p, focus = { focused = it }) { emptyList() }
        }
        assertTrue(failure.message!!.contains("Roman"))
        assertSame(p.elements()[2], focused)
        val inherited = body("<w:p><w:r><w:t>Inherited list</w:t></w:r></w:p>")
        assertThrows(IllegalArgumentException::class.java) {
            NativeDocxNumbering(root(), inherited, focus = { focused = it }) { _ ->
                focused = root()
                listOf(xml("""<w:style xmlns:w="$word"><w:pPr><w:numPr><w:numId w:val="99"/></w:numPr></w:pPr></w:style>"""))
            }
        }
        assertSame(inherited.elements().first(), focused)
    }

}
