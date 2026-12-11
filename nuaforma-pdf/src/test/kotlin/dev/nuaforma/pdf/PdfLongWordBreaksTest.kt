package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class PdfLongWordBreaksTest {
    private val style = PdfTextStyle("regular", 10f)
    private val page = PdfPage(55f, 400f, PdfMargins(10f, 10f, 10f, 10f))
    private val measurer = TextMeasurer { text, _ -> TextMetrics(text.codePointCount(0, text.length) * 10f, 8f, 2f) }

    private fun paragraph(vararg runs: PdfInline) = PdfParagraph(runs.toList(), 0f, 0f, PdfParagraphFormat(exactLineHeight = 10f))

    private fun layout(p: PdfParagraph) = PageLayouter.layout(PdfDocument(page, listOf(p)), measurer)

    private fun lines(p: PdfParagraph): List<String> = layout(p).elements.filterIsInstance<PositionedText>()
        .groupBy { it.baseline }.values.map { row -> row.joinToString("") { it.text } }

    @Test
    fun `word breaking is opt in and ordinary words retain their layout`() {
        val long = paragraph(PdfTextRun("ABCDEFG", style))
        assertFalse(long.breakLongWords)
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) { layout(long) }.code)
        assertEquals(listOf("ABC", "DEF", "G"), lines(long.withLongWordBreaking(true)))
        val ordinary = paragraph(PdfTextRun("a b", style))
        assertEquals(layout(ordinary), layout(ordinary.withLongWordBreaking(true)))
    }

    @Test
    fun `underscore fillers wrap within a paragraph and retain closing punctuation and source offsets`() {
        val marked = paragraph(PdfTextRun("a \u201c", style), PdfTextRun("______", style.copy(size = 12f)),
            PdfTextRun("\u201d. z", style)).copy(semantics = PdfBlockSemantics("filler", PdfSemanticRole.PARAGRAPH))
        assertFalse(marked.breakLongWords)
        assertEquals(listOf("a", "\u201c__", "___", "_\u201d.", "z"), lines(marked))
        val parts = layout(marked).elements.filterIsInstance<PositionedText>()
        assertEquals(listOf(0, 2, 3, 5, 8, 9, 12), parts.map { it.logicalOffset })
        assertEquals(listOf(12f, 12f, 12f), parts.filter { it.text.all { glyph -> glyph == '_' } }.map { it.style.size })
        assertEquals(listOf("___", "___", "_"), lines(paragraph(PdfTextRun("_______", style))))
        assertEquals(listOf("___", "_,"), lines(paragraph(PdfTextRun("____,", style))))
        val linked = PdfTextRun("_______", style, PdfTextNavigation(PdfLink.External("https://example.test")))
        for (unsupported in listOf(PdfTextRun("__a____", style), linked)) {
            val error = assertThrows(PdfRenderException::class.java) { lines(paragraph(unsupported)) }
            assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)
        }
    }

    @Test
    fun `dotted fillers wrap across styled runs and retain adjoining text`() {
        val inline = paragraph(PdfTextRun("a:", style), PdfTextRun("…….", style.copy(size = 12f)))
        assertEquals(listOf("a:…", "…."), lines(inline))
        assertEquals(listOf("...", "…b"), lines(paragraph(PdfTextRun("...…b", style))))
        val linked = PdfTextRun("……..", style, PdfTextNavigation(PdfLink.External("https://example.test")))
        for (unsupported in listOf(linked, PdfTextRun("a.b.c.d", style), PdfTextRun("...á...b", style))) {
            assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) { lines(paragraph(unsupported)) }.code)
        }
    }

    @Test
    fun `a bookmarked dot leader wraps without duplicating its destination`() {
        val destination = PdfDestination("DottedSection")
        val run = PdfTextRun("\u2026".repeat(8), style, PdfTextNavigation(destinations = listOf(destination)))
        val parts = layout(paragraph(run)).elements.filterIsInstance<PositionedText>()
        assertEquals(listOf(3, 3, 2), parts.map { it.text.length })
        assertEquals(listOf(destination), parts.flatMap { it.navigation?.destinations.orEmpty() })
        assertEquals(listOf(destination), parts.first().navigation?.destinations)
    }

    @Test
    fun `a single auto fit column grows for dotted fillers while honoring unbroken cells`() {
        val p = paragraph(PdfTextRun("…".repeat(11), style))
        val cell = PdfTableCell(listOf(p))
        fun table(value: PdfTableCell) = PdfTable(listOf(35f), listOf(PdfTableRow(listOf(value))),
            cellMargins = PdfMargins(0f, 0f, 0f, 0f), widthPolicy = PdfTableWidthPolicy.AUTO_FIT,
            preferredWidth = PdfPreferredWidth.points(35f))
        val measured = TableLayouter.measure(table(cell), measurer, 80f)
        assertEquals(80f, measured.table.columnWidths.single(), .002f)
        val text = measured.cells.single().pieces.flatMap { it.elements }.filterIsInstance<PositionedText>()
        assertEquals(listOf("…".repeat(8), "…".repeat(3)), text.map { it.text })
        val failure = assertThrows(PdfRenderException::class.java) {
            TableLayouter.measure(table(cell.withUnbrokenContent(true)), measurer, 80f)
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, failure.code)
    }

    @Test
    fun `a word is rechecked against the narrower continuation after a hanging first line`() {
        val format = PdfParagraphFormat(leftIndent = 15f, firstLineIndent = -15f, exactLineHeight = 10f)
        val paragraph = paragraph(PdfTextRun("ABC DEF", style)).copy(format = format)
        assertEquals(listOf("ABC", "DE", "F"), lines(paragraph.withLongWordBreaking(true)))
        val error = assertThrows(PdfRenderException::class.java) { layout(paragraph) }
        assertEquals("Word width exceeds line width; required=30.0 pt; available=20.0 pt", error.message)
    }

    @Test
    fun `styled words preserve all source offsets and ordinary word boundaries`() {
        val p = paragraph(PdfTextRun("AB", style), PdfTextRun("CDE", style.copy(size = 12f)), PdfTextRun("FG", style))
            .withLongWordBreaking(true).copy(semantics = PdfBlockSemantics("paragraph", PdfSemanticRole.PARAGRAPH))
        assertEquals(listOf("ABC", "DEF", "G"), lines(p))
        val text = layout(p).elements.filterIsInstance<PositionedText>()
        assertEquals(listOf("AB", "C", "DE", "F", "G"), text.map { it.text })
        assertEquals(listOf(0, 2, 3, 5, 6), text.map { it.logicalOffset })
        assertEquals(listOf(10f, 12f, 12f, 10f, 10f), text.map { it.style.size })
        assertEquals(listOf("a", "ABC", "DEF", "G"), lines(paragraph(PdfTextRun("a ABCDEFG", style)).withLongWordBreaking(true)))
        assertEquals(listOf("ABC", "DEF", "G", "hi"), lines(paragraph(PdfTextRun("ABCDEFG hi", style)).withLongWordBreaking(true)))
        assertEquals(listOf("ABC", "DEF", "G", "hi"), lines(paragraph(PdfTextRun("ABCDEFG", style), PdfLineBreak(style), PdfTextRun("hi", style)).withLongWordBreaking(true)))
    }

    @Test
    fun `immutable copy methods retain the breaking policy`() {
        val original = PdfParagraph(listOf(PdfTextRun("a", style)))
        val enabled = original.withLongWordBreaking(true)
        assertFalse(original.breakLongWords)
        for (copy in listOf(enabled.copy(), enabled.withSpacing(PdfParagraphSpacing()), enabled.withPageOffset(null),
            enabled.withMinimumLineStyle(style), enabled.withMinimumLineHeight(12f), enabled.withUnderlineTrailingSpaces(true),
            enabled.withParagraphMarkStyle(style))) assertTrue(copy.breakLongWords)
        assertFalse(enabled.withLongWordBreaking(false).breakLongWords)
    }

    @Test
    fun `Unicode clusters remain intact even across source runs`() {

        fun chunks(runs: List<Pair<String, PdfTextStyle>>): List<String> {
            val breaker = LongWordBreaks(runs, measurer)
            val result = mutableListOf<String>()
            while (breaker.hasMore) result += breaker.next(25f).joinToString("") { runs[it.run].first.substring(it.from, it.until) }
            return result
        }

        val flag = "\uD83C\uDDF3\uD83C\uDDF1"
        assertEquals(listOf("A", flag, "B"), chunks(listOf("A${flag}B" to style)))
        assertEquals(listOf("A", flag, "B"), chunks(listOf("A\uD83C\uDDF3" to style, "\uD83C\uDDF1B" to style)))
    }

    @Test
    fun `an indivisible cluster that cannot fit retains measured overflow`() {
        val breaker = LongWordBreaks(listOf("AB" to style), measurer)
        val error = assertThrows(PdfRenderException::class.java) { breaker.next(5f) }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)
        assertEquals("Word cluster width exceeds line width; required=10.0 pt; available=5.0 pt", error.message)
    }

    @Test
    fun `bounded pair kerned words measure the selected substring without crossing the line boundary`() {
        val shaped = style.withFontFeatures(PdfFontFeatures(kerning = PdfKerning.PAIRS))
        val kerned = TextMeasurer { text, font ->
            val initial = measurer.measure(text, font)
            val correction = text.windowed(2).sumOf { if (it == "AV") -3 else if (it == "VA") 4 else 0 }
            initial.copy(width = initial.width + correction)
        }
        val word = LongWordBreaks(listOf("AVAVA" to shaped), kerned)
        assertEquals(10f, word.maximumUnbreakableWidth)
        val parts = buildList { while (word.hasMore) add(word.next(18f).single()) }
        assertEquals(listOf(0 to 2, 2 to 4, 4 to 5), parts.map { it.from to it.until })
        assertEquals(listOf(17f, 17f, 10f), parts.map { it.metrics.width })
        assertEquals(listOf("ABC", "DEF", "G"), lines(paragraph(PdfTextRun("ABCDEFG", shaped)).withLongWordBreaking(true)))
    }

    @Test
    fun `unqualified scripts and unbounded shaped words still reject explicitly`() {
        val shaped = style.withFontFeatures(PdfFontFeatures(kerning = PdfKerning.OPENTYPE, standardLigatures = true))
        val error = assertThrows(PdfRenderException::class.java) {
            lines(paragraph(PdfTextRun("АБВГДЕЁ", shaped)).withLongWordBreaking(true))
        }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, error.code)
        assertTrue(error.message!!.contains("font shaping"))
        assertEquals(listOf("AB"), lines(paragraph(PdfTextRun("AB", shaped)).withLongWordBreaking(true)))
        val pair = style.withFontFeatures(PdfFontFeatures(kerning = PdfKerning.PAIRS))
        for (runs in listOf(listOf("A".repeat(65) to pair), listOf("AB" to pair, "CD" to style))) {
            assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
                LongWordBreaks(runs, measurer)
            }.code)
        }
    }

    @ParameterizedTest
    @EnumSource(value = PdfKerning::class, names = ["PAIRS", "OPENTYPE"])
    fun `real kerned lines draw the same glyphs as explicit breaks`(kerning: PdfKerning) {
        val narrow = PdfPage(35f, 200f, PdfMargins(10f, 10f, 10f, 10f))
        val font = style.withFontFeatures(PdfFontFeatures(kerning = kerning))
        val automatic = PdfParagraph(listOf(PdfTextRun("AVAVAV", font))).withLongWordBreaking(true)
        val explicit = PdfParagraph(listOf(PdfTextRun("AV", font), PdfLineBreak(font), PdfTextRun("AV", font),
            PdfLineBreak(font), PdfTextRun("AV", font)))

        fun render(value: PdfParagraph) = PdfEngine().render(PdfDocument(narrow, listOf(value)), FoundationLetter.fonts())

        Loader.loadPDF(render(automatic)).use { actual ->
            Loader.loadPDF(render(explicit)).use { expected ->
                assertEquals(PDFTextStripper().getText(expected), PDFTextStripper().getText(actual))
                val a = PDFRenderer(actual).renderImageWithDPI(0, 96f)
                val b = PDFRenderer(expected).renderImageWithDPI(0, 96f)
                assertArrayEquals(b.getRGB(0, 0, b.width, b.height, null, 0, b.width),
                    a.getRGB(0, 0, a.width, a.height, null, 0, a.width))
            }
        }
    }

    @Test
    fun `maximum source length stays linear and cancellation remains cooperative`() {
        var calls = 0
        var measuredCharacters = 0
        val counted = TextMeasurer { text, font ->
            calls++
            measuredCharacters += text.length
            measurer.measure(text, font)
        }
        val source = "ABCD".repeat(25000)
        val breaker = LongWordBreaks(listOf(source to style), counted)
        val restored = StringBuilder()
        while (breaker.hasMore) for (part in breaker.next(35f)) restored.append(source, part.from, part.until)
        assertEquals(source, restored.toString())
        assertTrue(calls <= 150000)
        assertEquals(200000, measuredCharacters)
        try {
            Thread.currentThread().interrupt()
            assertEquals(PdfFailureCode.CANCELLED, assertThrows(PdfRenderException::class.java) {
                LongWordBreaks(listOf("ABC" to style), measurer)
            }.code)
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `real font output matches explicit line controls in all three faces`() {
        val narrow = PdfPage(30f, 200f, PdfMargins(10f, 10f, 10f, 10f))
        for (face in listOf("regular", "bold", "italic")) {
            val font = style.copy(fontId = face)
            val automatic = paragraph(PdfTextRun("WWWW", font)).copy(format = PdfParagraphFormat()).withLongWordBreaking(true)
            val forced = paragraph(PdfTextRun("W", font), PdfLineBreak(font), PdfTextRun("W", font), PdfLineBreak(font),
                PdfTextRun("W", font), PdfLineBreak(font), PdfTextRun("W", font)).copy(format = PdfParagraphFormat())
            val a = PdfEngine().render(PdfDocument(narrow, listOf(automatic)), FoundationLetter.fonts())
            val b = PdfEngine().render(PdfDocument(narrow, listOf(forced)), FoundationLetter.fonts())
            Loader.loadPDF(a).use { first -> Loader.loadPDF(b).use { second ->
                assertEquals(1, first.numberOfPages)
                assertEquals(PDFTextStripper().getText(second), PDFTextStripper().getText(first))
                val x = PDFRenderer(first).renderImageWithDPI(0, 144f)
                val y = PDFRenderer(second).renderImageWithDPI(0, 144f)
                assertArrayEquals(x.getRGB(0, 0, x.width, x.height, null, 0, x.width), y.getRGB(0, 0, y.width, y.height, null, 0, y.width))
            } }
        }
    }
}
