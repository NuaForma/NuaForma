package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordTableOmittedGridTest {
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val xml = ConversionXml(GenerationContext())
    private val grid = listOf(50f, 60f, 70f)

    private fun row(data: String): XmlElement =
        xml.read("""<w:trPr xmlns:w="$word" xmlns:x="urn:foreign">$data</w:trPr>""".toByteArray())

    private fun reject(node: XmlElement, reason: String): Nothing =
        throw IllegalArgumentException(reason + " at " + node.name.localPart)

    @Test
    fun omittedEdgesUseTheOriginalPhysicalGrid() {
        val properties = row("""<w:gridBefore w:val="1"/><w:wBefore w:type="dxa" w:w="1000"/>
            <w:gridAfter w:val="1"/><w:wAfter w:type="dxa" w:w="1400"/>""")
        WordTableOmittedGrid.validateSource(properties, ::reject)
        assertEquals(1 to 1, WordTableOmittedGrid.read(properties, grid, reject = ::reject))
        assertEquals(1 to 0, WordTableOmittedGrid.read(row("""<w:gridBefore w:val="1"/>"""), grid, reject = ::reject))
        assertEquals(0 to 0, WordTableOmittedGrid.read(null, grid, reject = ::reject))
    }

    @Test
    fun mismatchedWidthAndNonlocalDeclarationsArePreservedAsErrors() {
        val mismatched = row("""<w:gridAfter w:val="1"/><w:wAfter w:type="dxa" w:w="1300"/>""")
        val failure = assertThrows(IllegalArgumentException::class.java) { WordTableOmittedGrid.read(mismatched, grid, reject = ::reject) }
        assertEquals("Trailing omission width differs from the declared table grid at wAfter", failure.message)
        for (markup in listOf("""<x:gridAfter w:val="1"/>""", """<w:gridBefore w:val="16"/>""",
            """<w:gridBefore w:val="1"/><w:gridBefore w:val="1"/>""",
            """<w:gridBefore w:val="1"/><w:wBefore w:type="pct" w:w="1000"/>""")) {
            assertThrows(IllegalArgumentException::class.java) { WordTableOmittedGrid.validateSource(row(markup), ::reject) }
        }
    }

    @Test
    fun aRoundedTrailingPercentageMustCorroborateAnEligiblePhysicalGrid() {
        val stored = """<w:gridAfter w:val="1"/><w:wAfter w:type="pct" w:w="13"/>"""
        val bounds = listOf(166f, 250f, 247f, 1.75f)
        val properties = row(stored)
        WordTableOmittedGrid.validateSource(properties, ::reject)
        assertEquals(0 to 1, WordTableOmittedGrid.read(properties, bounds, allowTrailingPercentage = true, reject = ::reject))
        assertThrows(IllegalArgumentException::class.java) {
            WordTableOmittedGrid.read(properties, bounds, reject = ::reject)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WordTableOmittedGrid.read(row(stored.replace("13", "16")), bounds, allowTrailingPercentage = true, reject = ::reject)
        }
        assertThrows(IllegalArgumentException::class.java) {
            WordTableOmittedGrid.validateSource(row(stored.replace("13", "5001")), ::reject)
        }
    }

    @Test
    fun `omitted slots cannot absorb cells or silently use malformed saved widths`() {
        val invalid = listOf(
            """<w:gridBefore/>""",
            """<w:gridAfter w:val="no"/>""",
            """<w:gridAfter w:val="1">text</w:gridAfter>""",
            """<w:gridAfter w:val="1"><w:drawing/></w:gridAfter>""",
            """<w:gridAfter x:val="1"/>""",
            """<w:gridAfter w:unknown="1"/>""",
            """<w:wAfter w:type="dxa" w:w="1"/>""",
            """<w:gridAfter w:val="1"/><w:wAfter w:type="dxa"/>""",
            """<w:gridAfter w:val="1"/><w:wAfter w:type="dxa" w:w="0"/>""",
            """<w:gridAfter w:val="1"/><w:wAfter w:type="dxa" w:w="288001"/>""",
            """<w:gridBefore w:val="1"/><w:wBefore w:type="dxa" w:w="1100"/>""",
            """<w:gridBefore w:val="2"/><w:gridAfter w:val="1"/>""",
        )
        for (markup in invalid) {
            assertThrows(IllegalArgumentException::class.java, {
                WordTableOmittedGrid.read(row(markup), grid, reject = ::reject)
            }, markup)
        }
        val tinyTail = listOf(166f, 250f, 247f, 1.75f)
        val qualified = """<w:gridAfter w:val="1"/><w:wAfter w:type="pct" w:w="13"/>"""
        assertEquals(0, WordTableOmittedGrid.savedPercentageTail(null, tinyTail, true))
        assertEquals(1, WordTableOmittedGrid.savedPercentageTail(row(qualified), tinyTail, true))
        assertNull(WordTableOmittedGrid.savedPercentageTail(row(qualified), tinyTail, false))
        assertNull(WordTableOmittedGrid.savedPercentageTail(row(qualified), listOf(1.75f), true))
        assertNull(WordTableOmittedGrid.savedPercentageTail(row(qualified), grid, true))
        for (markup in listOf(
            qualified.replace("<w:gridAfter", "<x:gridAfter"),
            qualified.replace("<w:wAfter", "<x:wAfter"),
            qualified.replace("""w:val="1"""", """w:val="2""""),
            qualified.replace("pct", "dxa"),
            qualified.replace("13", "zero"),
            qualified.replace("13", "0"),
            qualified.replace("13", "16"),
            qualified + """<w:gridBefore w:val="0"/>""",
        )) {
            assertNull(WordTableOmittedGrid.savedPercentageTail(row(markup), tinyTail, true), markup)
        }
    }
}
