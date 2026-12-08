package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordSavedRichTextBlocksTest {
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    @Test
    fun `default rich text blocks retain the same paragraphs in their existing story`() {
        for (parent in listOf("body", "tc", "txbxContent")) {
            val context = GenerationContext()
            val xml = ConversionXml(context).read(input(parent).toByteArray())
            val originals = xml.descendants().filter { it.name.localPart == "p" }.toList()
            assertTrue(WordSavedRichTextBlocks.normalizeSource(xml, context))
            val owner = xml.elements().single()
            assertEquals(originals, owner.elements())
            assertEquals(listOf("first", "second"), originals.map { paragraph ->
                paragraph.descendants().single { it.name.localPart == "t" }.children.filterIsInstance<XmlText>().single().text
            })
        }
    }

    @Test
    fun `valid insertion appearance leaves stored body paragraphs unchanged`() {
        val style = """<w:rPr><w:rFonts w:ascii="Liberation Sans" w:cstheme="minorBidi"/>
            <w:color w:val="202020" w:themeColor="text1"/><w:sz w:val="20"/><w:szCs w:val="20"/>
            <w:lang w:val="es-ES_tradnl" w:eastAsia="en-US"/></w:rPr>"""
        val source = input("body").replace("<w:sdtPr>", "<w:sdtPr>$style")
        val context = GenerationContext()
        val codec = ConversionXml(context)
        val before = codec.read(source.toByteArray())
        val paragraphs = before.descendants().filter { it.name.localPart == "p" }.toList()
        assertTrue(WordSavedRichTextBlocks.normalizeSource(before, context))
        assertEquals(paragraphs, before.elements().single().elements())
        for (unsupported in listOf(source.replace("text1", "unknown"), source.replace("w:szCs", "w:shd"),
            source.replace("<w:rPr>", "<w:rPr><w:b/>"))) {
            val root = codec.read(unsupported.toByteArray())
            assertFalse(WordSavedRichTextBlocks.normalizeSource(root, context))
        }
    }

    @Test
    fun `metadata capable of changing the printed content remains explicit`() {
        for (source in listOf(
            input("body").replace("<w:richText/>", "<w:dataBinding w:xpath=\"/root\"/>"),
            input("body").replace("<w:i/>", "<w:i w:val=\"unknown\"/>"),
            input("body").replace("</w:sdtContent>", "<w:sectPr/></w:sdtContent>"),
        )) {
            val context = GenerationContext()
            val xml = ConversionXml(context).read(source.toByteArray())
            assertFalse(WordSavedRichTextBlocks.normalizeSource(xml, context))
            assertEquals("sdt", xml.elements().single().elements().single().name.localPart)
        }
    }

    @Test
    fun `page band title binding keeps the saved runs when the verified core title matches`() {
        val xml = titleControl("Styled title")
        val runs = xml.descendants().filter { it.name.localPart == "r" }.toList()
        assertTrue(normalizeTitle(xml, "Styled title"))
        assertEquals(runs, xml.descendants().filter { it.name.localPart == "r" }.toList())
        assertFalse(xml.descendants().any { it.name.localPart == "sdt" })
    }

    @Test
    fun `stale or unverifiable page band title reports its binding without exposing title values`() {
        for ((title, relationships, reason) in listOf(
            Triple("Different title", true, "The saved document title does not match the bound title"),
            Triple("Styled title", false, "The bound document title is missing or invalid"),
        )) {
            val xml = titleControl("Styled title")
            val failure = assertThrows(IllegalArgumentException::class.java) { normalizeTitle(xml, title, relationships) }
            assertEquals("dataBinding: $reason", failure.message)
            assertTrue(xml.descendants().any { it.name.localPart == "sdt" })
        }
        val other = titleControl("Styled title", xpath = "/meta:coreProperties[1]/data:subject[1]")
        assertFalse(normalizeTitle(other, "Styled title"))
        assertTrue(other.descendants().any { it.name.localPart == "sdt" })
    }

    private val core = "http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
    private val dc = "http://purl.org/dc/elements/1.1/"

    @Test
    fun `a recognised title binding rejects controls with contradictory saved formatting`() {
        val source = "Styled title"
        val invalid = listOf(
            "<w:sdtPr>" to """<w:sdtPr w:foo="1">""",
            "</w:sdtPr>" to "<w:lock/></w:sdtPr>",
            "<w:text/>" to "<w:richText/>",
            """w:val="52"""" to """w:val="not an id"""",
            "<w:sdtEndPr/>" to "<w:sdtEndPr><w:rPr/></w:sdtEndPr>",
            "<w:sdtPr>" to """<w:sdtPr><w:alias w:type="invalid"/>""",
            "<w:sdtPr>" to """<w:sdtPr><w:tag w:type="invalid"/>""",
            "<w:rPr>" to "<w:rPr><w:b/>",
            "<w:caps/>" to """<w:caps w:unknown="1"/>""",
            "<w:sdtContent>" to """<w:sdtContent w:mode="1">""",
            "<w:p><w:r w:rsidR" to "<w:p>text<w:r w:rsidR",
            "<w:p><w:r w:rsidR" to "<w:p><w:pPr/><w:pPr/><w:r w:rsidR",
            "<w:p><w:r w:rsidR" to "<w:p><w:drawing/><w:r w:rsidR",
            """w:rsidR="1234ABCD"""" to """w:rsidR="invalid"""",
            """w:rsidR="1234ABCD"""" to """w:active="1234ABCD"""",
            "<w:t>Styled title" to "<w:t><w:drawing/>Styled title",
            "<w:t>Styled title" to """<w:t w:mode="1">Styled title""",
            "<w:t>Styled title" to "<w:t/><w:t>Styled title",
            "<w:rPr><w:caps/></w:rPr><w:t>" to "<w:rPr><w:i/></w:rPr><w:t>",
            "<w:rPr><w:caps/></w:rPr><w:t>" to """<w:rPr><w:caps w:val="0"/></w:rPr><w:t>""",
            "<w:rPr><w:caps/></w:rPr><w:t>" to "<w:rPr><w:caps>text</w:caps></w:rPr><w:t>",
        )
        for ((original, replacement) in invalid) {
            val control = titleControl(source) { it.replaceFirst(original, replacement) }
            val failure = assertThrows(IllegalArgumentException::class.java, { normalizeTitle(control, source) }, replacement)
            assertEquals("dataBinding: Unsupported saved document title control", failure.message)
            assertTrue(control.descendants().any { it.name.localPart == "sdt" })
        }
        val valid = titleControl(source) { it.replace("<w:sdtPr>", """<w:sdtPr><w:alias w:val="Title"/><w:tag w:val="Document title"/>""") }
        assertTrue(normalizeTitle(valid, source))
    }

    @Test
    fun `unknown bindings are preserved without looking up package content`() {
        for ((original, replacement) in listOf(
            "6C3C8BC8" to "6C3C8BC0",
            "xmlns:meta=" to "prefix:meta=",
            "xmlns:meta=" to "xmlns:data=",
            "xmlns:meta=" to "xmlns:misnamed=",
            core to "urn:other-metadata",
            dc to "urn:other-title",
            "w:storeItemID=" to "w:unknown=",
        )) {
            val xml = titleControl("Styled title") { it.replaceFirst(original, replacement) }
            assertFalse(WordSavedTitleBinding.normalize(xml, { error("Unknown binding read metadata") },
                { error("Unknown binding read relationships") }, GenerationContext()) { _, reason -> error(reason) })
        }
    }

    @Test
    fun `title bindings only trust one internal core-properties relationship and one genuine title element`() {
        val value = "Styled title"
        val invalidSources = listOf(
            Triple(false, "docProps/core.xml", "docProps/other.xml"),
            Triple(false, """Id="title"""", """Id="title" TargetMode="External""""),
            Triple(false, "<Relationship ", "<Unexpected "),
            Triple(false, """Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties"""",
                """Type="urn:other""""),
            Triple(true, "cp:coreProperties", "cp:metadata"),
            Triple(true, "<dc:title>", """<dc:title active="1">"""),
            Triple(true, "<dc:title>", "<dc:title><dc:child/>"),
            Triple(true, "<dc:title>", "<dc:title/><dc:title>"),
            Triple(true, value, " "),
            Triple(true, value, "T".repeat(4097)),
        )
        for ((editTitle, before, after) in invalidSources) {
            val saved = titleControl(value)
            val update: (String) -> String = { it.replace(before, after) }
            val failure = assertThrows(IllegalArgumentException::class.java, {
                if (editTitle) normalizeTitle(saved, value, editCore = update)
                else normalizeTitle(saved, value, editRelations = update)
            }, after.take(100))
            assertEquals("dataBinding: The bound document title is missing or invalid", failure.message)
        }
    }

    private fun titleControl(value: String, xpath: String = "/meta:coreProperties[1]/data:title[1]",
        edit: (String) -> String = { it }) =
        ConversionXml(GenerationContext()).read(edit("""<w:hdr xmlns:w="$word"
            xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
            <w:p><w:r><wps:txbx><w:txbxContent><w:sdt><w:sdtPr><w:rPr><w:caps/></w:rPr><w:id w:val="52"/>
            <w:dataBinding w:prefixMappings="xmlns:meta='$core' xmlns:data='$dc' "
                w:storeItemID="{6C3C8BC8-F283-45AE-878A-BAB7291924A1}" w:xpath="$xpath"/><w:text/></w:sdtPr>
            <w:sdtEndPr/><w:sdtContent><w:p><w:r w:rsidR="1234ABCD"><w:rPr><w:caps/></w:rPr><w:t>$value</w:t></w:r></w:p></w:sdtContent>
            </w:sdt></w:txbxContent></wps:txbx></w:r></w:p></w:hdr>""").toByteArray())

    private fun normalizeTitle(root: XmlElement, value: String, withRelationship: Boolean = true,
        editCore: (String) -> String = { it }, editRelations: (String) -> String = { it }): Boolean {
        val context = GenerationContext()
        val xml = ConversionXml(context)
        val corePart = xml.read(editCore("""<cp:coreProperties xmlns:cp="$core" xmlns:dc="$dc"><dc:title>$value</dc:title></cp:coreProperties>""").toByteArray())
        val relations = xml.read(editRelations("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
            <Relationship Id="title" Target="docProps/core.xml"
               Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties"/>
            </Relationships>""").toByteArray())
        return WordSavedTitleBinding.normalize(root, { corePart }, { relations.takeIf { withRelationship } }, context) { node, reason ->
            throw IllegalArgumentException("${node.name.localPart}: $reason")
        }
    }

    private fun input(parent: String) = """<w:document xmlns:w="$word"><w:$parent><w:sdt>
        <w:sdtPr><w:id w:val="19"/><w:richText/></w:sdtPr><w:sdtEndPr><w:rPr><w:i/><w:iCs/></w:rPr></w:sdtEndPr>
        <w:sdtContent><w:p><w:r><w:t>first</w:t></w:r></w:p><w:p><w:r><w:t>second</w:t></w:r></w:p></w:sdtContent>
        </w:sdt></w:$parent></w:document>"""
}
