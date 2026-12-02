package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativeSavedMergeFieldTest {
    private val saved = """<w:r><w:t xml:space="preserve">Saved </w:t></w:r>
        <w:r><w:rPr><w:b/></w:rPr><w:t>display</w:t></w:r>"""

    @Test
    fun `simple and complex merge fields keep the stored text and each run style`() {
        val simple = """<w:fldSimple w:instr="MERGEFIELD Example">$saved</w:fldSimple>"""
        val complex = control("begin") + """<w:r><w:instrText> MERGEFIELD Example </w:instrText></w:r>""" +
            control("separate") + saved + control("end")
        for (markup in listOf(simple, complex)) {
            val text = read(markup).runs.filterIsInstance<PdfTextRun>()
            assertEquals(listOf("Saved ", "display"), text.map { it.text })
            assertEquals(listOf("regular", "bold"), text.map { it.style.fontId })
        }
    }

    @Test
    fun `merge fields require ordinary stored runs and a supported instruction`() {
        for (markup in listOf(
            """<w:fldSimple w:instr="MERGEFIELD Example"/>""",
            """<w:fldSimple w:instr="MERGEFIELD Example \b prefix">$saved</w:fldSimple>""",
            """<w:fldSimple w:instr="MERGEFIELD Example"><w:r><w:tab/></w:r></w:fldSimple>""",
            """<w:fldSimple w:instr="MERGEFIELD">$saved</w:fldSimple>""",
        )) {
            assertThrows(NativeDocxReadException::class.java) { read(markup) }
        }
    }

    private fun control(type: String) = """<w:r><w:fldChar w:fldCharType="$type"/></w:r>"""

    private fun read(markup: String): PdfParagraph {
        val parts = PdfFixture.parts()
        val part = "word/document.xml"
        val original = parts.getValue(part).decodeToString()
        parts[part] = (original.substringBefore("<w:body>") + "<w:body><w:p>$markup</w:p><w:sectPr" +
            original.substringAfter("<w:sectPr")).toByteArray()
        return NativeDocxReader(GenerationContext()) { _, bold, _ -> if (bold) "bold" else "regular" }
            .read(PdfFixture.zip(parts)).blocks.single() as PdfParagraph
    }
}
