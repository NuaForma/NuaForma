package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NativeSymbolFontFallbackTest {

    @Test
    fun `a rounded square changes face independently of neighboring text and retains its Unicode value`() {
        val content = "Before \u25A2 middle \u25A2 after"
        val replacement = read(content) { "symbol" }
        assertEquals(listOf("Before " to "primary", "\u25A2" to "symbol", " middle " to "primary",
            "\u25A2" to "symbol", " after" to "primary"), replacement.map { it.text to it.style.fontId })
        assertEquals(content, replacement.joinToString("") { it.text })

        var requests = 0
        val original = read(content) { requests++; null }
        assertEquals(1, requests)
        assertEquals(listOf(content to "primary"), original.map { it.text to it.style.fontId })

        val bold = read(content, bold = true) { error("Bold text must not request a regular symbol fallback") }
        assertEquals(listOf(content to "primary"), bold.map { it.text to it.style.fontId })
    }

    private fun read(text: String, bold: Boolean = false, fallback: (String) -> String?): List<PdfTextRun> {
        val parts = PdfFixture.parts()
        val part = "word/document.xml"
        val original = parts.getValue(part).decodeToString()
        val color = if (bold) original else original.replace("<w:b/>", "<w:color w:val=\"303030\"/>")
        parts[part] = color.replace("Hello {name}", text).toByteArray()
        val reader = NativeDocxReader(GenerationContext(), { _, _, _ -> "primary" }, { _, _, _ -> false }, fallback)
        return (reader.read(PdfFixture.zip(parts)).blocks.single() as PdfParagraph).runs.filterIsInstance<PdfTextRun>()
    }
}
