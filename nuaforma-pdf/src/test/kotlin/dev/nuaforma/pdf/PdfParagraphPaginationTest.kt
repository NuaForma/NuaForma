package dev.nuaforma.pdf

import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PdfParagraphPaginationTest {
    private val page = PdfPage(140f, 124f, PdfMargins(20f, 20f, 20f, 20f))
    private val fonts = FoundationLetter.fonts()
    private fun p(text: String, next: Boolean = false, lines: Boolean = false, widow: Boolean = false, before: Boolean = false) =
        PdfParagraph(listOf(PdfTextRun(text, PdfTextStyle("regular", 10f))), 0f, 0f,
            PdfParagraphFormat(exactLineHeight = 14f, keepWithNext = next, keepLines = lines, widowControl = widow, pageBreakBefore = before))
    private fun tokens(count: Int) = (1..count).joinToString(" ") { "Q%02dWWWWWWWW".format(java.util.Locale.ROOT, it) }
    private fun fillers(count: Int) = (1..count).map { p("Filler $it") }
    private fun pages(blocks: List<PdfBlock>): List<String> = Loader.loadPDF(PdfEngine().render(PdfDocument(page, blocks, PdfFlow()), fonts)).use { pdf ->
        (1..pdf.numberOfPages).map { n -> PDFTextStripper().apply { startPage = n; endPage = n }.getText(pdf) }
    }

    @Test fun `headings and chained headings move with the final paragraph`() {
        for ((count, headings) in listOf(5 to listOf(p("Heading", next = true)),
            4 to listOf(p("Heading", next = true), p("Subheading", next = true)))) {
            val result = pages(fillers(count) + headings + p("Following"))
            assertEquals(2, result.size)
            assertFalse(result[0].contains("Heading"))
            assertTrue(result[1].contains("Heading") && result[1].contains("Following"))
        }
    }

    @Test fun `keep next protects the following start without keeping the entire following paragraph`() {
        val result = pages(fillers(3) + p("Heading", next = true) + p(tokens(4)))
        assertTrue(result[0].contains("Heading") && result[0].contains("Q01") && result[0].contains("Q02"))
        assertFalse(result[0].contains("Q03"))
        assertTrue(result[1].contains("Q03") && result[1].contains("Q04"))
    }

    @Test fun `heading moves with a three line widow protected paragraph instead of being orphaned`() {
        val result = pages(fillers(3) + p("Heading", next = true) + p(tokens(3), widow = true))
        assertFalse(result[0].contains("Heading"))
        assertTrue(result[1].contains("Heading") && result[1].contains("Q01") && result[1].contains("Q03"))
    }

    @Test fun `kept lines move whole while oversized kept paragraphs fail`() {
        val result = pages(fillers(5) + p(tokens(3), lines = true))
        assertEquals(2, result.size)
        assertFalse(result[0].contains("Q01"))
        assertTrue(result[1].contains("Q01") && result[1].contains("Q03"))
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(PdfDocument(page, listOf(p(tokens(7), lines = true)), PdfFlow()), fonts)
        }.code)
    }

    @Test fun `widow control prevents both single first and single last lines`() {
        val orphan = pages(fillers(5) + p(tokens(4), widow = true))
        assertFalse(orphan[0].contains("Q01")); assertTrue(orphan[1].contains("Q01") && orphan[1].contains("Q04"))
        val widow = pages(fillers(3) + p(tokens(4), widow = true))
        assertTrue(widow[0].contains("Q01") && widow[0].contains("Q02")); assertFalse(widow[0].contains("Q03"))
        assertTrue(widow[1].contains("Q03") && widow[1].contains("Q04"))
        val noPolicy = pages(fillers(3) + p(tokens(4)))
        assertTrue(noPolicy[0].contains("Q03")); assertTrue(noPolicy[1].contains("Q04"))
    }

    @Test fun `explicit breaks override keep next and do not create an initial blank page`() {
        val result = pages(listOf(p("Start", before = true), p("Heading", next = true), p("Break wins", before = true)))
        assertEquals(2, result.size)
        assertTrue(result[0].contains("Start") && result[0].contains("Heading"))
        assertTrue(result[1].contains("Break wins"))
    }

    @Test fun `a leading hard break does not lay out an empty line on a nearly full page`() {
        val style = PdfTextStyle("regular", 10f)
        val next = PdfParagraph(listOf(PdfPageBreak(style), PdfTextRun("After break", style)), 0f, 0f,
            PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing(1f)))
        val preceding = p("Before break").copy(format = PdfParagraphFormat(exactLineHeight = 79f))
        val exact = next.copy(format = PdfParagraphFormat(exactLineHeight = 14f))
        val minimum = next.copy(format = PdfParagraphFormat()).withMinimumLineHeight(14f)
        for (paragraph in listOf(next, exact, minimum)) {
            val result = pages(listOf(preceding, paragraph))
            assertEquals(2, result.size)
            assertTrue(result[0].contains("Before break"))
            assertTrue(result[1].contains("After break"))
            val visible = paragraph.copy(runs = listOf(PdfTextRun("Visible", style)) + paragraph.runs)
            val split = pages(listOf(preceding, visible))
            assertEquals(3, split.size)
            assertTrue(split[1].contains("Visible"))
        }
    }

    @Test fun `heading stays with the first atomic table row and with an image`() {
        val table = PdfTable(listOf(90f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(p("Table row")))))))
        val result = pages(fillers(5) + p("Heading", next = true) + table)
        assertFalse(result[0].contains("Heading")); assertTrue(result[1].contains("Heading") && result[1].contains("Table row"))
        val image = PdfImage(FoundationLetter.resource("/fixtures/nuaforma-icon-transparent.png"), 18f, 18f)
        Loader.loadPDF(PdfEngine().render(PdfDocument(page, fillers(5) + p("Heading", next = true) + image, PdfFlow()), fonts)).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            assertEquals(1, pdf.getPage(1).resources.xObjectNames.count())
        }
    }

    @Test fun `a heading moves with a plain paragraph that owns an unwrapped page picture`() {
        val image = PdfImage(FoundationLetter.resource("/fixtures/nuaforma-icon-transparent.png"), 18f, 18f)
        val anchor = PdfAnchoredImage(image, 100f, 96f, PdfBoxAnchor.PAGE, PdfImageWrap.NONE)
        val target = p("Picture paragraph").copy(anchoredImages = listOf(anchor))
        val doc = PdfDocument(page, fillers(5) + p("Heading", next = true) + target, PdfFlow())
        Loader.loadPDF(PdfEngine().render(doc, fonts)).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            assertEquals(0, pdf.getPage(0).resources.xObjectNames.count())
            assertEquals(1, pdf.getPage(1).resources.xObjectNames.count())
            val final = PDFTextStripper().apply { startPage = 2; endPage = 2 }.getText(pdf)
            assertTrue(final.contains("Heading") && final.contains("Picture paragraph"))
        }
        val wrapped = target.copy(anchoredImages = listOf(anchor.copy(wrap = PdfImageWrap.RIGHT)))
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(PdfDocument(page, listOf(p("Heading", next = true), wrapped), PdfFlow()), fonts)
        }.code)
    }

    @Test fun `a kept heading follows the start of a one-cell row across the page boundary`() {
        val style = PdfTextStyle("regular", 10f)
        val runs = (1..4).flatMap { line -> listOf(PdfTextRun("CELL_0$line", style), PdfLineBreak(style)) }.dropLast(1)
        val cell = PdfParagraph(runs, 0f, 0f, PdfParagraphFormat(exactLineHeight = 14f, widowControl = false))
        val table = PdfTable(listOf(90f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(cell))), allowSplit = true)))
        val over = pages(fillers(5) + p("Heading", next = true) + table)
        assertEquals(2, over.size)
        assertFalse(over[0].contains("Heading"))
        assertTrue(over[1].contains("Heading") && over[1].contains("CELL_01") && over[1].contains("CELL_04"))
        val shared = pages(fillers(3) + p("Heading", next = true) + table)
        assertEquals(2, shared.size)
        assertTrue(shared[0].contains("Heading") && shared[0].contains("CELL_01"))
        assertFalse(shared[0].contains("CELL_04"))
        assertTrue(shared[1].contains("CELL_04"))
    }

    @Test fun `a kept heading uses the common line grid or a whole first row that fits`() {
        fun table(rightHeight: Float): PdfTable {
            val left = PdfTableCell(listOf(p("L1"), p("L2"), p("L3")))
            val right = PdfTableCell(listOf(p("R1"), p("R2"), p("R3")).map {
                it.copy(format = it.format.copy(exactLineHeight = rightHeight))
            })
            return PdfTable(listOf(45f, 45f), listOf(PdfTableRow(listOf(left, right), allowSplit = true)))
        }
        val heading = p("Heading", next = true)
        val split = pages(fillers(3) + heading + table(14f))
        assertEquals(2, split.size)
        assertTrue(listOf("Heading", "L1", "R1").all { split[0].contains(it) })
        assertTrue(listOf("L3", "R3").all { split[1].contains(it) })
        val whole = pages(listOf(heading, table(12f))).single()
        assertTrue(listOf("Heading", "L1", "R1", "L3", "R3").all { whole.contains(it) })
        val error = assertThrows(PdfRenderException::class.java) {
            pages(fillers(3) + heading + table(12f))
        }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, error.code)
        assertEquals("Keep-with-next requires matching line grids when the first row needs to split", error.message)
    }

    @Test fun `a kept heading reserves the first atomic row of a vertically merged table`() {
        val table = PdfTable(
            listOf(45f, 45f),
            listOf(
                PdfTableRow(listOf(PdfTableCell(listOf(p("Merged")), rowSpan = 3), PdfTableCell(listOf(p("FIRST")))), minimumHeight = 20f),
                PdfTableRow(listOf(PdfTableCell(listOf(p("SECOND")))), minimumHeight = 20f),
                PdfTableRow(listOf(PdfTableCell(listOf(p("THIRD")))), minimumHeight = 20f),
            ),
            cellMargins = PdfMargins(0f, 0f, 0f, 0f),
            border = null,
        )
        val heading = p("Heading", next = true)
        val partial = pages(fillers(3) + heading + table)
        assertEquals(2, partial.size)
        assertTrue(listOf("Heading", "Merged", "FIRST").all { it in partial[0] })
        assertTrue(listOf("SECOND", "THIRD").all { it in partial[1] })
        assertFalse("Merged" in partial[1] || "SECOND" in partial[0])
        val moved = pages(fillers(4) + heading + table)
        assertEquals(2, moved.size)
        assertFalse("Heading" in moved[0] || "FIRST" in moved[0])
        assertTrue(listOf("Heading", "Merged", "FIRST", "SECOND", "THIRD").all { it in moved[1] })
    }

    @Test fun `keep lines reserves a merged final cell with or without a visible neighbor`() {
        val style = PdfTextStyle("regular", 10f)
        val content = (1..5).flatMap { i -> listOf(PdfTextRun("CELL_$i", style), PdfLineBreak(style)) }.dropLast(1)
        fun table(keep: Boolean, fullWidth: Boolean, neighborText: String = "Side") = PdfTable(
            List(if (fullWidth) 2 else 3) { 30f },
            listOf(
                PdfTableRow(List(if (fullWidth) 2 else 3) { PdfTableCell(listOf(p("First"))) }),
                PdfTableRow(
                    listOf(PdfTableCell(listOf(p("placeholder", lines = keep).copy(runs = content)), columnSpan = 2)) +
                        if (fullWidth) emptyList() else listOf(PdfTableCell(listOf(p(neighborText)))),
                    allowSplit = true,
                ),
            ),
            cellMargins = PdfMargins(0f, 0f, 0f, 0f),
            border = null,
        )
        val split = pages(fillers(3) + table(keep = false, fullWidth = true))
        assertEquals(2, split.size)
        assertTrue("CELL_1" in split[0] && "CELL_5" in split[1])
        val keptTables = listOf(table(keep = true, fullWidth = true),
            table(keep = true, fullWidth = false, neighborText = " "), table(keep = true, fullWidth = false))
        for ((index, source) in keptTables.withIndex()) {
            val kept = pages(fillers(3) + source)
            assertEquals(2, kept.size)
            assertFalse("CELL_" in kept[0])
            assertTrue((1..5).all { "CELL_$it" in kept[1] })
            if (index == keptTables.lastIndex) {
                assertFalse("Side" in kept[0])
                assertTrue("Side" in kept[1])
            }
        }
    }

    @Test fun `a fixed one-row nested table is kept whole only while it fits in place`() {
        val nested = PdfTable(listOf(55f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(p("Nested")))))))
        fun table(allowSplit: Boolean) = PdfTable(listOf(95f), listOf(PdfTableRow(
            listOf(PdfTableCell(listOf(p("Before"), nested, p("After")))), allowSplit = allowSplit,
        )))
        val permitted = pages(listOf(table(true))).single()
        assertTrue(listOf("Before", "Nested", "After").all { it in permitted })
        assertEquals(pages(listOf(table(false))), listOf(permitted))

        val failure = assertThrows(PdfRenderException::class.java) { pages(fillers(5) + table(true)) }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, failure.code)
        assertTrue(failure.message.orEmpty().startsWith("Nested table row needs whole placement; required="))
        assertTrue(failure.message.orEmpty().endsWith("available=14.0 pt"))
    }

    @Test fun `keeps reject first rows that span more than four rows and unsupported wrapped frames`() {
        val merged = PdfTable(listOf(90f),
            listOf(PdfTableRow(listOf(PdfTableCell(listOf(p("Merged")), rowSpan = 5)))) + List(4) { PdfTableRow(emptyList()) })
        val frame = PdfTextBox(20f, 20f, 80f, 40f, listOf(p("Frame")),
            anchor = PdfBoxAnchor.PAGE, wrap = PdfBoxWrap.TOP_BOTTOM)
        for (target in listOf(merged, frame)) {
            assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
                PdfEngine().render(PdfDocument(page, listOf(p("Heading", next = true), target), PdfFlow()), fonts)
            }.code)
        }
    }

    @Test fun `impossible keeps and insufficient widow space fail within budgets`() {
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(PdfDocument(page, listOf(p(tokens(6), next = true), p("Following")), PdfFlow()), fonts)
        }.code)
        val tiny = PdfPage(140f, 68f, page.margins)
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(PdfDocument(tiny, listOf(p(tokens(3), widow = true)), PdfFlow()), fonts)
        }.code)
        assertEquals(PdfFailureCode.RESOURCE_LIMIT, assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(PdfDocument(page, fillers(5) + p(tokens(3), lines = true), PdfFlow(maxPages = 1)), fonts)
        }.code)
    }

    @Test fun `page breaks inside frames or bands and keeps beside wrapped frames fail explicitly`() {
        val box = PdfTextBox(20f, 20f, 80f, 40f, listOf(p("Frame", before = true)), anchor = PdfBoxAnchor.PAGE)
        val band = PdfPageBand(0f, 20f, listOf(p("Band", before = true)))
        val wrapped = PdfTextBox(20f, 20f, 80f, 40f, listOf(p("Frame")), anchor = PdfBoxAnchor.PAGE, wrap = PdfBoxWrap.TOP_BOTTOM)
        for ((blocks, flow) in listOf(listOf(box) to PdfFlow(), listOf(p("Body")) to PdfFlow(header = band),
            listOf(wrapped, p(tokens(5), widow = true)) to PdfFlow())) {
            assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
                PdfEngine().render(PdfDocument(page, blocks, flow), fonts)
            }.code)
        }
    }

    @Test fun `tables and explicit page breaks can follow a cleared wrapped frame`() {
        val frame = PdfTextBox(20f, 20f, 80f, 40f, listOf(p("Frame")), anchor = PdfBoxAnchor.PAGE, wrap = PdfBoxWrap.TOP_BOTTOM)
        val table = PdfTable(listOf(90f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(p("Table text")))))))
        val text = pages(listOf(frame, p("After the frame"), table)).single()
        assertTrue("Frame" in text && "After the frame" in text && "Table text" in text)
        assertEquals("A table next to an active wrapped frame is not qualified", assertThrows(PdfRenderException::class.java) {
            pages(listOf(frame, table))
        }.message)

        val style = PdfTextStyle("regular", 10f)
        val breakAfter = PdfParagraph(listOf(PdfTextRun("Before break", style), PdfPageBreak(style),
            PdfTextRun("After break", style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 14f))
        val broken = pages(listOf(frame, p("After the frame"), breakAfter))
        assertEquals(2, broken.size)
        assertTrue("Before break" in broken.first() && "After break" in broken.last())
        assertEquals("Inline page breaks with wrapped frames are not qualified", assertThrows(PdfRenderException::class.java) {
            pages(listOf(frame, breakAfter))
        }.message)
    }

    @Test fun `rounding at the bottom fits while a genuinely larger line fails`() {
        val tight = PdfPage(140f, 64f, PdfMargins(32f, 20f, 21.062016f, 20f))
        fun document(height: Float) = PdfDocument(tight, listOf(
            PdfParagraph(listOf(PdfTextRun("Last line", PdfTextStyle("regular", 6f))), 0f, 0f,
                PdfParagraphFormat(exactLineHeight = height))
        ))
        Loader.loadPDF(PdfEngine().render(document(10.937988f), fonts)).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            assertEquals("Last line", PDFTextStripper().getText(pdf).trim())
        }
        val failure = assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(document(10.95f), fonts)
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, failure.code)
        assertTrue(failure.message.orEmpty().startsWith("Line box exceeds remaining area height;"))
    }

    @Test fun `single line widow control preserves text below a wrapped frame`() {
        val frame = PdfTextBox(20f, 20f, 80f, 40f, listOf(p("Frame")), anchor = PdfBoxAnchor.PAGE, wrap = PdfBoxWrap.TOP_BOTTOM)
        val ordinary = pages(listOf(frame, p("Body")))
        assertEquals(ordinary, pages(listOf(frame, p("Body", widow = true))))
        assertTrue(ordinary.single().contains("Frame") && ordinary.single().contains("Body"))
    }

    @Test fun `paragraph keep state is private across concurrent shared engine calls`() {
        val engine = PdfEngine()
        val executor = Executors.newFixedThreadPool(4)
        try {
            val results = (1..8).map { n -> executor.submit<String> {
                val blocks = fillers(5) + p("Request$n", next = true) + p(tokens(3), lines = true, widow = true)
                Loader.loadPDF(engine.render(PdfDocument(page, blocks, PdfFlow()), fonts)).use { pdf ->
                    assertEquals(2, pdf.numberOfPages)
                    PDFTextStripper().apply { startPage = 2; endPage = 2 }.getText(pdf)
                }
            } }
            results.forEachIndexed { index, result ->
                assertEquals(listOf("Request${index + 1}"), Regex("Request\\d+").findAll(result.get(30, TimeUnit.SECONDS)).map { it.value }.toList())
            }
        } finally { executor.shutdownNow(); assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS)) }
    }
}
