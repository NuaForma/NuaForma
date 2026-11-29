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
