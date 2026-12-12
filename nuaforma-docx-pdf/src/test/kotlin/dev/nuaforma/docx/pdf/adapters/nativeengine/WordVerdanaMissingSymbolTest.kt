package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfRectangleRun
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WordVerdanaMissingSymbolTest {
    @Test
    fun `a legacy missing Verdana mark uses the measured outline and advance`() {
        fun read(family: String, hasQualifiedOutline: Boolean, properties: String = "") = PdfFixture.parts().let { parts ->
            val document = "word/document.xml"
            val source = parts.getValue(document).decodeToString().replace("<w:b/>",
                """<w:rFonts w:ascii="$family" w:hAnsi="$family"/><w:sz w:val="18"/>$properties""")
                .replace("Hello {name}", "Before\uF0B7After")
            val model = NativeDocxReader(GenerationContext(), { _, _, _ -> "regular" }, { _, _, _ -> false },
                { null }, null, { hasQualifiedOutline }).read(PdfFixture.zip(parts + (document to source.toByteArray())))
            model.blocks.filterIsInstance<PdfParagraph>().single().runs
        }

        val runs = read("Verdana", true)
        assertEquals(listOf("Before", "After"), runs.filterIsInstance<PdfTextRun>().map { it.text })
        val mark = runs.filterIsInstance<PdfRectangleRun>().single()
        assertEquals(9f, mark.advanceWidth)
        assertEquals(6.75f, mark.advanceHeight)
        assertEquals(.5625f, mark.border?.width)
        assertEquals("Before\uF0B7After", (read("Verdana", false).single() as PdfTextRun).text)
        assertEquals("Before\uF0B7After", (read("Arial", true).single() as PdfTextRun).text)
        assertEquals("Before\uF0B7After", (read("Verdana", true, """<w:u w:val="single"/>""").single() as PdfTextRun).text)
    }
}
