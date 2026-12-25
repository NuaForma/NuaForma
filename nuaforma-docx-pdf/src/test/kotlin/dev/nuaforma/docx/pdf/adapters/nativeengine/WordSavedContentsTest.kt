package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WordSavedContentsTest {
    private val context = GenerationContext()
    private val reader = WordSavedContents(context)
    private val xml = ConversionXml(context)
    private val namespace = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val targets = setOf("_Toc1")
    private val begin = """<w:r><w:fldChar w:fldCharType="begin"/></w:r>"""
    private val separator = """<w:r><w:fldChar w:fldCharType="separate"/></w:r>"""
    private val end = """<w:r><w:fldChar w:fldCharType="end"/></w:r>"""
    private val contentsInstruction = """<w:r><w:instrText>TOC \o "1-3" \h \z \u</w:instrText></w:r>"""
    private val entry = """<w:hyperlink w:anchor="_Toc1" w:history="1"><w:r><w:t>Chapter</w:t></w:r></w:hyperlink>"""
    private val contents = """<w:p>$begin$contentsInstruction$separator</w:p><w:p>$entry</w:p><w:p>$end</w:p>"""

    private fun root(name: String, body: String) =
        xml.read("""<w:$name xmlns:w="$namespace" xmlns:other="urn:other">$body</w:$name>""".toByteArray())

    @Test
    fun `saved entries lose their outer field controls but keep the link and nested page reference`() {
        val nested = """<w:fldSimple w:instr="PAGEREF _Toc1"><w:r><w:t>3</w:t></w:r></w:fldSimple>"""
        val content = root("sdtContent", contents.replace("</w:hyperlink>", "$nested</w:hyperlink>"))
        val paragraphs = content.elements().toList()
        val originalLink = paragraphs[1].elements().single()

        reader.useEntries(content, targets)

        assertEquals(paragraphs.take(2), content.elements())
        assertTrue(paragraphs.first().elements().isEmpty())
        assertEquals(listOf(originalLink), paragraphs[1].elements())
        assertEquals(listOf("r", "fldSimple"), originalLink.elements().map { it.name.localPart })
    }

    @Test
    fun `saved entries preserve section boundaries even when the outline is available`() {
        val nextSection = """<w:p><w:pPr><w:sectPr><w:type w:val="continuous"/><w:cols w:num="2"/></w:sectPr></w:pPr></w:p>"""
        val listing = contents.replace("<w:p>$entry</w:p>", "<w:p>$entry</w:p>$nextSection<w:p>$entry</w:p>")
        val ordinary = root("sdtContent", contents)
        val ordinaryBefore = ordinary.descendants().map { it.children.toList() }.toList()

        reader.useEntries(ordinary, targets, useOrdinaryListing = false)

        assertEquals(ordinaryBefore, ordinary.descendants().map { it.children.toList() }.toList())

        val sectioned = root("sdtContent", listing)
        val originalParagraphs = sectioned.elements().toList()
        val section = originalParagraphs[2].elements().single().elements().single()

        reader.useEntries(sectioned, targets, useOrdinaryListing = false)

        assertEquals(originalParagraphs, sectioned.elements())
        assertEquals(section, sectioned.elements()[2].elements().single().elements().single())
        assertTrue(sectioned.elements().last().elements().isEmpty())
        assertEquals(2, sectioned.descendants().count { it.name.localPart == "hyperlink" })
        assertTrue(sectioned.descendants().none { it.name.localPart in setOf("fldChar", "instrText") })
    }

    @Test
    fun `unsupported or incomplete saved fields leave every paragraph and control untouched`() {
        val invalidContents = mapOf(
            "text outside paragraphs" to "unexpected$contents",
            "too few paragraphs" to contents.replace("<w:p>$entry</w:p>", ""),
            "too many paragraphs" to "<w:p/>".repeat(129) + contents,
            "non-paragraph entry" to contents.replace("<w:p>$entry</w:p>", "<w:tbl/>"),
            "missing separator" to contents.replace(separator, ""),
            "attributed control run" to contents.replace(begin, begin.replace("<w:r>", """<w:r w:rsidR="00000001">""")),
            "text directly in control run" to contents.replace(begin, begin.replace("</w:r>", "text</w:r>")),
            "drawing in control run" to contents.replace(begin, begin.replace("</w:r>", "<w:drawing/></w:r>")),
            "active control attribute" to contents.replace("""w:fldCharType="begin" """.trimEnd(),
                """w:fldCharType="begin" w:dirty="1" """.trimEnd()),
            "control with child" to contents.replace(begin,
                """<w:r><w:fldChar w:fldCharType="begin"><w:ffData/></w:fldChar></w:r>"""),
            "control with text" to contents.replace(begin,
                """<w:r><w:fldChar w:fldCharType="begin">text</w:fldChar></w:r>"""),
            "missing instruction" to contents.replace(contentsInstruction, ""),
            "instruction split too far" to contents.replace(contentsInstruction, contentsInstruction.repeat(7)),
            "non-run instruction" to contents.replace(contentsInstruction, "<w:drawing/>"),
            "attributed instruction run" to contents.replace(contentsInstruction,
                contentsInstruction.replace("<w:r>", """<w:r w:rsidR="00000001">""")),
            "stray instruction text" to contents.replace(contentsInstruction,
                contentsInstruction.replace("</w:r>", "text</w:r>")),
            "foreign instruction node" to contents.replace(contentsInstruction,
                contentsInstruction.replace("</w:r>", "<w:drawing/></w:r>")),
            "nested instruction node" to contents.replace("</w:instrText>", "<w:drawing/></w:instrText>"),
            "long instruction" to contents.replace("TOC", "T".repeat(129)),
            "different field" to contents.replace("TOC", "TOA"),
            "reversed outline range" to contents.replace("1-3", "3-1"),
            "content after the closing control" to contents.replace("$end</w:p>", "$end<w:r><w:t>Tail</w:t></w:r></w:p>"),
            "entry is not a link" to contents.replace(entry, "<w:r><w:t>Chapter</w:t></w:r>"),
            "link without anchor" to contents.replace("""w:anchor="_Toc1" """.trimEnd(), ""),
            "link with a section-style anchor" to contents.replace("_Toc1", "chapter"),
            "link to absent anchor" to contents.replace("_Toc1", "_Toc2"),
            "link with foreign attribute" to contents.replace("<w:hyperlink ", """<w:hyperlink other:mode="1" """),
            "link with unqualified Word attribute" to contents.replace("<w:hyperlink ", """<w:hyperlink w:tooltip="1" """),
            "closing control with paragraph text" to contents.replace("<w:p>$end", "<w:p>text$end"),
            "closing control with section break" to contents.replace("<w:p>$end", "<w:p><w:pPr><w:sectPr/></w:pPr>$end"),
        )
        for ((description, body) in invalidContents) {
            val content = root("sdtContent", body)
            val children = content.descendants().map { it.children.toList() }.toList()

            reader.useEntries(content, targets)

            assertEquals(children, content.descendants().map { it.children.toList() }.toList(), description)
        }
    }

    @Test
    fun `recognises direct default inherited and numbered outlines on content that Word can list`() {
        val style = """<w:style w:type="paragraph" w:styleId="heading"><w:pPr><w:outlineLvl w:val="0"/></w:pPr></w:style>"""
        val inheritance = """<w:style w:type="paragraph" w:styleId="derived"><w:basedOn w:val="heading"/></w:style>"""
        val blank = root("document", "<w:body><w:p/></w:body>")
        val defaultOutline = root("styles", "<w:docDefaults><w:pPrDefault><w:pPr><w:outlineLvl w:val=\"0\"/></w:pPr></w:pPrDefault></w:docDefaults>")
        val namedNormal = root("styles", style.replace("<w:pPr>", """<w:name w:val=" Normal "/><w:pPr>"""))
        val defaultStyle = root("styles", style.replace("<w:style ", """<w:style w:default="true" """))
        assertTrue(reader.hasVisibleOutline(blank, defaultOutline))
        assertTrue(reader.hasVisibleOutline(blank, namedNormal))
        assertTrue(reader.hasVisibleOutline(blank, defaultStyle))
        assertFalse(reader.hasVisibleOutline(blank, root("styles", style + inheritance)))

        val styles = root("styles", style + inheritance)
        val properties = """<w:pPr><w:pStyle w:val="derived"/></w:pPr>"""
        val contents = listOf("<w:t>Heading</w:t>", "<w:sym/>", "<w:fldChar/>", "<w:fldSimple/>")
        for (run in contents) assertTrue(reader.hasVisibleOutline(root("document", "<w:p>$properties<w:r>$run</w:r></w:p>"), styles))
        assertTrue(reader.hasVisibleOutline(root("document",
            "<w:p>${properties.replace("</w:pPr>", "<w:numPr/></w:pPr>")}</w:p>"), styles))
        assertFalse(reader.hasVisibleOutline(root("document", "<w:p>$properties<w:r><w:t> </w:t></w:r></w:p>"), styles))
    }
}
