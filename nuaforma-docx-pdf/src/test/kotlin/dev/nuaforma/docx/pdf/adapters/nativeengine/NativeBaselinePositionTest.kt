package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfPageBreak
import dev.nuaforma.pdf.PdfLineBreak
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTab
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativeBaselinePositionTest {

    @Test
    fun `baseline positioning retains nominal size and an explicit zero resets the inherited shift`() {
        val paragraph = read(
            """
            <w:r><w:t>Inherited</w:t></w:r>
            <w:r><w:rPr><w:position w:val="0"/></w:rPr><w:t>Reset</w:t></w:r>
            <w:r><w:rPr><w:position w:val="-6"/></w:rPr><w:t>Lowered</w:t></w:r>
            """.trimIndent(),
            defaultPosition = 6,
        )
        val runs = paragraph.runs.filterIsInstance<PdfTextRun>()
        assertEquals(listOf("Inherited", "Reset", "Lowered"), runs.map { it.text })
        assertEquals(listOf(3f, 0f, -3f), runs.map { it.style.baselineShift })
        assertEquals(1, runs.map { it.style.size }.distinct().size)
    }

    @Test
    fun `subscripts scale and lower text while a direct baseline resets the inherited setting`() {
        val paragraph = read(
            """<w:r><w:t>Subscript</w:t></w:r>
                <w:r><w:rPr><w:vertAlign w:val="baseline"/></w:rPr><w:t>Baseline</w:t></w:r>
                <w:r><w:rPr><w:vertAlign w:val="superscript"/></w:rPr><w:t>Superscript</w:t></w:r>""",
            defaultScript = "subscript",
        )
        val (subscript, baseline, superscript) = paragraph.runs.filterIsInstance<PdfTextRun>().map { it.style }
        assertEquals(7f, subscript.size)
        assertEquals(-.825f, subscript.baselineShift, .001f)
        assertEquals(11f, baseline.size)
        assertEquals(0f, baseline.baselineShift)
        assertEquals(subscript.size, superscript.size)
        assertEquals(4f, superscript.baselineShift)
    }

    @Test
    fun `active baseline positioning with unsupported run content or script scaling is rejected`() {
        val superscript = """<w:r><w:rPr><w:vertAlign w:val="superscript"/></w:rPr><w:t>Raised</w:t></w:r>"""
        val subscript = superscript.replace("superscript", "subscript")
        val tab = "<w:r><w:tab/></w:r>"
        assertThrows(NativeDocxReadException::class.java) { read(superscript, defaultPosition = 6) }
        assertThrows(NativeDocxReadException::class.java) { read(subscript, defaultPosition = 6) }
        assertThrows(NativeDocxReadException::class.java) { read(tab, defaultPosition = 6) }
    }

    @Test
    fun `overflow punctuation does not prevent a paragraph containing only a page break`() {
        val settings = """
            <w:pPr><w:overflowPunct/></w:pPr>
        """.trimIndent()
        val paragraph = read("""<w:r><w:br w:type="page"/></w:r>""", paragraphProperties = settings)
        assertEquals(1, paragraph.runs.filterIsInstance<PdfPageBreak>().size)
    }

    @Test
    fun `overflow punctuation accepts ordinary Latin line controls and refuses unsupported script rules`() {
        val overflow = "<w:overflowPunct/>"
        val properties = "<w:pPr>$overflow</w:pPr>"
        val runs = """<w:r><w:t>Latin, punctuation.</w:t><w:tab/><w:t>Next</w:t><w:br/>
            <w:t>After line</w:t><w:br w:type="page"/><w:t>After page</w:t></w:r>"""
        val paragraph = read(runs, paragraphProperties = properties)
        assertEquals(1, paragraph.runs.filterIsInstance<PdfTab>().size)
        assertEquals(1, paragraph.runs.filterIsInstance<PdfLineBreak>().size)
        assertEquals(1, paragraph.runs.filterIsInstance<PdfPageBreak>().size)
        assertEquals(listOf("Latin, punctuation.", "Next", "After line", "After page"),
            paragraph.runs.filterIsInstance<PdfTextRun>().map { it.text })
        val invalid = listOf(
            """<w:r><w:rPr><w:lang w:val="ja-JP"/></w:rPr><w:t>Latin</w:t></w:r>""" to properties,
            """<w:r><w:rPr><w:lang w:val="zh-Hans"/></w:rPr><w:t>Latin</w:t></w:r>""" to properties,
            "<w:r><w:t>Latin</w:t></w:r>" to "<w:pPr>$overflow<w:bidi/></w:pPr>",
        )
        for ((content, settings) in invalid) {
            val error = assertThrows(NativeDocxReadException::class.java) {
                read(content, paragraphProperties = settings)
            }
            assertEquals("Active punctuation overflow is not yet qualified for this text", error.message)
        }
    }

    @Test
    fun `a column break advances the page in an ordinary single column paragraph`() {
        val leading = read("""<w:r><w:br w:type="column"/><w:t>After</w:t></w:r>""")
        val inline = read("""<w:r><w:t>Before</w:t><w:br w:type="column"/><w:t>After</w:t></w:r>""")
        assertEquals(0, leading.runs.indexOfFirst { it is PdfPageBreak })
        assertEquals(1, inline.runs.indexOfFirst { it is PdfPageBreak })
        assertEquals(listOf("Before", "After"), inline.runs.filterIsInstance<PdfTextRun>().map { it.text })
    }

    private fun read(runs: String, defaultPosition: Int = 0, paragraphProperties: String = "", defaultScript: String? = null): PdfParagraph {
        val parts = PdfFixture.parts()
        val styles = "word/styles.xml"
        if (defaultPosition != 0) {
            parts[styles] = parts.getValue(styles).decodeToString()
                .replaceFirst("</w:rPr>", """<w:position w:val="$defaultPosition"/></w:rPr>""").toByteArray()
        }
        if (defaultScript != null) {
            parts[styles] = parts.getValue(styles).decodeToString()
                .replaceFirst("</w:rPr>", """<w:vertAlign w:val="$defaultScript"/></w:rPr>""").toByteArray()
        }
        val document = "word/document.xml"
        val source = parts.getValue(document).decodeToString()
        val before = source.substringBefore("<w:body>")
        val section = source.substringAfter("<w:sectPr")
        parts[document] = "$before<w:body><w:p>$paragraphProperties$runs</w:p><w:sectPr$section".toByteArray()
        return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }
            .read(PdfFixture.zip(parts)).blocks.single() as PdfParagraph
    }
}
