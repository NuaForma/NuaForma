package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WordCheckboxDisplayTest {
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val word14 = "http://schemas.microsoft.com/office/word/2010/wordml"

    @Test
    fun `the saved checkbox glyph selects the run font slot and preserves its visible formatting`() {
        for ((hint, family) in listOf("" to "Segoe UI Symbol", "eastAsia" to "MS Gothic")) {
            val context = GenerationContext()
            val input = ConversionXml(context).read(checkbox(hint = hint).toByteArray())
            assertTrue(WordInlineContentControls.normalizeSource(input, context))
            val paragraph = input.descendants().single { it.name.localPart == "p" }
            assertEquals("r", paragraph.elements().single().name.localPart)
            val saved = paragraph.descendants().single { it.name.localPart == "t" }
            assertEquals("\u2612", saved.children.filterIsInstance<XmlText>().single().text)
            val fonts = paragraph.descendants().single { it.name.localPart == "rFonts" }
            assertEquals(mapOf("ascii" to family, "hAnsi" to family), fonts.attributes.mapKeys { it.key.localPart })
            assertEquals("205080", paragraph.descendants().single { it.name.localPart == "color" }.attribute(word, "val"))
        }
    }

    @Test
    fun `unsupported glyph values mixed font slots and bound checkboxes are preserved for diagnostics`() {
        val source = checkbox()
        for (invalid in listOf(checkbox(glyph = "X"), checkbox(hint = "cs"),
            source.replace("w:hAnsi=\"Segoe UI Symbol\"", "w:hAnsi=\"Arial\""),
            source.replace("<w14:checkbox>", "<w:dataBinding w:xpath=\"/root\"/><w14:checkbox>"))) {
            val context = GenerationContext()
            val input = ConversionXml(context).read(invalid.toByteArray())
            assertFalse(WordInlineContentControls.normalizeSource(input, context))
            assertTrue(input.descendants().any { it.name.localPart == "sdt" })
        }
    }

    @Test
    fun `a matching saved checkbox preserves one whole cell and its paragraph formatting`() {
        val source = checkboxCell()
        val context = GenerationContext()
        val input = ConversionXml(context).read(source.toByteArray())
        assertTrue(WordInlineContentControls.normalizeSource(input, context))
        val cell = input.descendants().single { it.name.localPart == "tr" }.elements().single()
        assertEquals("tc", cell.name.localPart)
        assertEquals("1600", cell.descendants().single { it.name.localPart == "tcW" }.attribute(word, "w"))
        assertEquals("center", cell.descendants().single { it.name.localPart == "jc" }.attribute(word, "val"))
        assertEquals("\u2610", cell.descendants().single { it.name.localPart == "t" }.children.filterIsInstance<XmlText>().single().text)
        assertEquals("MS Gothic", cell.descendants().single { it.name.localPart == "rFonts" }.attribute(word, "ascii"))
        val checked = source.replace("\u2610", "\u2612").replace("""checked w14:val="0""", """checked w14:val="1""")
        assertTrue(WordInlineContentControls.normalizeSource(ConversionXml(context).read(checked.toByteArray()), context))
    }

    @Test
    fun `checkbox insertion bold metadata preserves the independent saved visible face`() {
        val inline = checkbox().replace("<w:sdtPr>", """<w:sdtPr><w:rPr><w:b/><w:bCs w:val="0"/></w:rPr>""")
        val cell = checkboxCell().replace("<w:bCs/>", """<w:b w:val="on"/><w:bCs/>""")
        for (sample in listOf(inline, cell)) {
            val printed = sample.replace("<w:color", """<w:b w:val="0"/><w:color""")
            val context = GenerationContext()
            val input = ConversionXml(context).read(printed.toByteArray())
            assertTrue(WordInlineContentControls.normalizeSource(input, context))
            val saved = input.descendants().single { it.name.localPart == "b" }
            assertEquals("0", saved.attribute(word, "val"))
            assertFalse(input.descendants().any { it.name.localPart == "bCs" || it.name.localPart == "sdt" })

            val invalid = printed.replaceFirst(Regex("""<w:b(?: w:val="on")?/>"""), """<w:b w:val="invalid"/>""")
            val malformed = ConversionXml(context).read(invalid.toByteArray())
            assertFalse(WordInlineContentControls.normalizeSource(malformed, context))
        }
    }

    @Test
    fun `conflicting or complex saved checkbox cells remain available for precise rejection`() {
        val source = checkboxCell()
        val invalidSources = listOf(source.replace("\u2610", "\u2612"),
            source.replace("</w:p></w:tc>", "</w:p><w:p/></w:tc>"),
            source.replace("</w:r>", "</w:r><w:r><w:t>extra</w:t></w:r>"),
            source.replace("<w14:checkbox>", """<w:dataBinding w:xpath="/root"/><w14:checkbox>"""))
        for ((index, invalid) in invalidSources.withIndex()) {
            assertFalse(source == invalid, "Control $index must change the source")
            val context = GenerationContext()
            val input = ConversionXml(context).read(invalid.toByteArray())
            assertFalse(WordInlineContentControls.normalizeSource(input, context), "Control $index must remain unsupported")
            assertTrue(input.descendants().any { it.name.localPart == "sdt" })
        }
    }

    @Test
    fun `saved checkbox validation keeps malformed state and font settings intact`() {
        val source = checkboxCell()
        val mutations = listOf(
            "<w14:checkbox>" to """<w14:checkbox unexpected="1">""",
            "<w14:checkbox>" to "<w14:checkbox>text",
            "<w14:checkbox>" to "<w14:checkbox><w14:checked/>",
            """<w14:checked w14:val="0"/>""" to """<w14:checked w14:val="maybe"/>""",
            """<w14:checked w14:val="0"/>""" to """<w14:checked val="0"/>""",
            """<w14:checked w14:val="0"/>""" to """<w14:checked w14:val="0">extra</w14:checked>""",
            """w14:val="2610"""" to """w14:val="invalid"""",
            """w14:val="2612"""" to """w14:val="2713"""",
            """w14:font="MS Gothic"""" to """w14:font=" """",
            """w14:font="MS Gothic"""" to """w14:font="MS&#x9;Gothic"""",
            """w14:font="MS Gothic"""" to """w14:font="${"a".repeat(129)}"""",
            """w14:font="MS Gothic"""" to """font="MS Gothic"""",
            """w14:font="MS Gothic"""" to """w14:font="MS Gothic" w14:other="yes"""",
            "<w:t>☐</w:t>" to "<w:t>☐☐</w:t>",
            """w:hint="eastAsia"""" to """w:hint="eastAsia" other="1"""",
            """w:hint="eastAsia"""" to """w:hint="cs"""",
            """w:eastAsia="MS Gothic"""" to "",
            """w:ascii="Segoe UI Symbol"""" to "",
            """w:ascii="Segoe UI Symbol"""" to """w:ascii="Segoe&#x9;UI Symbol"""",
            """w:hint="eastAsia"/>""" to """w:hint="eastAsia"><w:unknown/></w:rFonts>""",
            """w:hint="eastAsia"/>""" to """w:hint="eastAsia">text</w:rFonts>""",
            """w14:paraId="37159A01"""" to """w14:paraId="bad"""",
            """w14:paraId="37159A01"""" to """w14:extra="37159A01"""",
            """w:rsidR="37159A01"""" to """w:unexpected="37159A01"""",
            """w:rsidR="37159A01"""" to """unexpected="37159A01"""",
        )
        for ((before, after) in mutations) {
            val invalid = source.replaceFirst(before, after)
            assertFalse(source == invalid, before)
            val context = GenerationContext()
            val input = ConversionXml(context).read(invalid.toByteArray())
            assertFalse(WordInlineContentControls.normalizeSource(input, context), before)
            assertTrue(input.descendants().any { it.name.localPart == "sdt" })
        }
    }

    private fun checkboxCell(): String = checkbox(hint = "eastAsia", glyph = "\u2610")
        .replace("<w:p><w:sdt>", "<w:tbl><w:tr><w:sdt>")
        .replace("<w:sdtPr>", """<w:sdtPr><w:rPr><w:bCs/><w:szCs w:val="24"/></w:rPr>""")
        .replace("</w:sdtPr><w:sdtContent>", """</w:sdtPr><w:sdtEndPr/><w:sdtContent><w:tc>
            <w:tcPr><w:tcW w:w="1600" w:type="dxa"/></w:tcPr><w:p w14:paraId="37159A01" w:rsidR="37159A01">
            <w:pPr><w:jc w:val="center"/></w:pPr>""")
        .replace("</w:sdtContent></w:sdt></w:p>", "</w:p></w:tc></w:sdtContent></w:sdt></w:tr></w:tbl>")

    private fun checkbox(hint: String = "", glyph: String = "\u2612"): String {
        val fontHint = if (hint.isEmpty()) "" else "w:hint=\"$hint\""
        return """<w:document xmlns:w="$word" xmlns:w14="$word14"><w:body><w:p><w:sdt><w:sdtPr>
            <w:id w:val="73"/><w14:checkbox><w14:checked w14:val="0"/>
            <w14:checkedState w14:val="2612" w14:font="MS Gothic"/>
            <w14:uncheckedState w14:val="2610" w14:font="MS Gothic"/></w14:checkbox></w:sdtPr><w:sdtContent>
            <w:r><w:rPr><w:rFonts w:ascii="Segoe UI Symbol" w:hAnsi="Segoe UI Symbol" w:eastAsia="MS Gothic" $fontHint/>
            <w:color w:val="205080"/><w:sz w:val="24"/></w:rPr><w:t>$glyph</w:t></w:r>
            </w:sdtContent></w:sdt></w:p></w:body></w:document>"""
    }
}
