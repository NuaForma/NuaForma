package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.GermanHyphenation
import dev.nuaforma.pdf.internal.PageLayouter
import dev.nuaforma.pdf.internal.PositionedText
import dev.nuaforma.pdf.internal.TextMeasurer
import dev.nuaforma.pdf.internal.TextMetrics
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GermanAutomaticHyphenationTest {
    private val policy = PdfAutomaticHyphenation(PdfHyphenationLanguage.GERMAN_1996)
    private val style = PdfTextStyle("regular", 11f).withAutomaticHyphenation(policy)

    @Test
    fun `reformed German patterns keep compound boundaries and honor capital policy`() {
        assertEquals(listOf(3, 5, 8, 11, 14, 17), GermanHyphenation.breaks("Mitarbeitervertretung", false))
        assertEquals(GermanHyphenation.breaks("Mitarbeitervertretung", false),
            GermanHyphenation.breaks("MITARBEITERVERTRETUNG", true))
        assertTrue(GermanHyphenation.breaks("MITARBEITERVERTRETUNG", false).isEmpty())
        assertTrue(GermanHyphenation.breaks("P4sswort", true).isEmpty())
        assertTrue(GermanHyphenation.breaks("über", true).isEmpty())
        assertEquals(policy, style.copy(size = 9f).automaticHyphenation)
    }

    @Test
    fun `German text can hyphenate after consecutive default tabs`() {
        val page = PdfPage(210f, 160f, PdfMargins(20f, 20f, 20f, 20f))
        val format = PdfParagraphFormat(exactLineHeight = 16f, tabs = PdfTabSettings(defaultInterval = 24f))
        val metrics = TextMeasurer { text, _ -> TextMetrics(text.length * 6f, 10f, 2f) }
        for (shade in listOf(null, PdfColor(219, 229, 241))) {
            val tab = PdfTab(style.withBackground(shade))
            val runs = listOf(PdfTextRun("Hinweis:", style), tab, tab, PdfTextRun("Mitarbeitervertretung", style))
            val lines = PageLayouter.layout(PdfDocument(page, listOf(PdfParagraph(runs, format = format))), metrics).elements
                .filterIsInstance<PositionedText>().groupBy { it.baseline }.values.toList()
            assertEquals(2, lines.size)
            assertEquals("Mitarbeiter-", lines.first().filter { it.x >= 116f }.joinToString("") { it.text })
            assertEquals(116f, lines.first().first { it.text.startsWith("Mit") }.x, .001f)
            assertEquals(if (shade == null) 0 else 2, lines.first().count { it.background != null })
            assertEquals("vertretung", lines.last().joinToString("") { it.text })
        }
    }

    @Test
    fun `line breaking chooses the last fitting pattern without altering source text`() {
        val page = PdfPage(140f, 160f, PdfMargins(20f, 20f, 20f, 20f))
        val runs = listOf(PdfTextRun("die Mitar", style), PdfTextRun("beitervertretung", style))
        val paragraph = PdfParagraph(runs, 0f, 0f, PdfParagraphFormat(exactLineHeight = 16f))
        val metrics = TextMeasurer { text, _ -> TextMetrics(text.length * 6f, 10f, 2f) }
        val placed = PageLayouter.layout(PdfDocument(page, listOf(paragraph)), metrics).elements
            .filterIsInstance<PositionedText>().groupBy { it.baseline }.values
            .map { line -> line.joinToString("") { it.text } }
        assertEquals(listOf("die Mitarbeiter-", "vertretung"), placed)
        assertEquals("die Mitarbeitervertretung", paragraph.runs.joinToString("") { (it as PdfTextRun).text })

        val narrow = PdfPage(135.5f, 160f, page.margins)
        val justified = paragraph.copy(format = paragraph.format.copy(alignment = PdfAlignment.JUSTIFY))
        val firstLine = PageLayouter.layout(PdfDocument(narrow, listOf(justified)), metrics).elements
            .filterIsInstance<PositionedText>().groupBy { it.baseline }.values.first()
        assertEquals("die Mitarbeiter-", firstLine.joinToString("") { it.text })
        assertEquals(narrow.width - narrow.margins.right, firstLine.last().x + 6f, .001f)

    }
}
