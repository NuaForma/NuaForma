package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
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

    private fun input(parent: String) = """<w:document xmlns:w="$word"><w:$parent><w:sdt>
        <w:sdtPr><w:id w:val="19"/><w:richText/></w:sdtPr><w:sdtEndPr><w:rPr><w:i/><w:iCs/></w:rPr></w:sdtEndPr>
        <w:sdtContent><w:p><w:r><w:t>first</w:t></w:r></w:p><w:p><w:r><w:t>second</w:t></w:r></w:p></w:sdtContent>
        </w:sdt></w:$parent></w:document>"""
}
