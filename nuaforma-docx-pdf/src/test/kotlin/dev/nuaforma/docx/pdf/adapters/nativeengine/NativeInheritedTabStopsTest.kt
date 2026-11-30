package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.contracts.GenerationLogging
import dev.nuaforma.contracts.LoggingMode
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTab
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativeInheritedTabStopsTest {

    @Test
    fun `unused inherited ruler presets do not block conversion while active oversized rulers report their origin`() {
        val paragraph = read(withTab = false)
        assertNull(paragraph.format.tabs)
        assertEquals("Printed text", (paragraph.runs.single() as PdfTextRun).text)

        val failure = assertThrows(NativeDocxReadException::class.java) { read(withTab = true) }
        assertEquals("Too many active tab stops. Found 34; maximum 32", failure.message)
        assertEquals("word/document.xml", failure.part)
        assertTrue(failure.sourceContext.path.orEmpty().endsWith("w:tabs[1]"))
    }

    @Test
    fun `a long left aligned ruler retains the reachable stops and both off page sentinels`() {
        val positions = listOf(100, 200, 300, 400) + (13000..15900 step 100)
        val paragraph = read(withTab = true, positions = positions)
        assertEquals(1, paragraph.runs.filterIsInstance<PdfTab>().size)
        assertEquals(listOf(5f, 10f, 15f, 20f, 650f, 795f), paragraph.format.tabs?.stops?.map { it.position })

        val failure = assertThrows(NativeDocxReadException::class.java) {
            read(withTab = true, positions = positions, centeredStop = 13100)
        }
        assertEquals("Too many active tab stops. Found 34; maximum 32", failure.message)
    }

    private fun read(withTab: Boolean, positions: List<Int> = (1..34).map { it * 200 }, centeredStop: Int? = null): PdfParagraph {
        val parts = PdfFixture.parts()
        val styles = "word/styles.xml"
        parts[styles] = parts.getValue(styles).decodeToString().replace("</w:docDefaults>",
            "<w:pPrDefault><w:pPr>${stops(positions.take(28), centeredStop)}</w:pPr></w:pPrDefault></w:docDefaults>").toByteArray()
        val document = "word/document.xml"
        val content = "<w:t>Printed text</w:t>" + if (withTab) "<w:tab/><w:t>Next</w:t>" else ""
        parts[document] = parts.getValue(document).decodeToString()
            .replace("<w:body><w:p>", "<w:body><w:p><w:pPr>${stops(positions.drop(28), centeredStop)}</w:pPr>")
            .replace("<w:t>Hello {name}</w:t>", content).toByteArray()
        val context = GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT))
        return NativeDocxReader(context) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).blocks.single() as PdfParagraph
    }

    private fun stops(positions: List<Int>, centeredStop: Int?): String = positions.joinToString("", "<w:tabs>", "</w:tabs>") {
        val alignment = if (it == centeredStop) "center" else "left"
        """<w:tab w:val="$alignment" w:pos="$it"/>"""
    }
}
