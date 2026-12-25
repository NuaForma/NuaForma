package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.DocumentLayouter
import dev.nuaforma.pdf.internal.PositionedText
import dev.nuaforma.pdf.internal.TextMeasurer
import dev.nuaforma.pdf.internal.TextMetrics
import org.apache.pdfbox.Loader
import org.apache.pdfbox.contentstream.operator.Operator
import org.apache.pdfbox.pdfparser.PDFStreamParser
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PdfFlowTest {
    private val style = PdfTextStyle("regular", 10f)
    private fun paragraph(text: String) = PdfParagraph(listOf(PdfTextRun(text, style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 14f))
    private val page = PdfPage(240f, 180f, PdfMargins(30f, 20f, 30f, 20f))

    @Test fun `flow splits paragraphs without empty trailing pages and enforces page limits`() {
        val blocks = (1..16).map { paragraph("Entry $it") }
        Loader.loadPDF(PdfEngine().render(PdfDocument(page, blocks, PdfFlow()), FoundationLetter.fonts())).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val text = PDFTextStripper().getText(pdf)
            assertTrue(text.contains("Entry 1")); assertTrue(text.contains("Entry 16"))
        }
        val error = assertThrows(PdfRenderException::class.java) { PdfEngine().render(PdfDocument(page, blocks, PdfFlow(maxPages = 1)), FoundationLetter.fonts()) }
        assertEquals(PdfFailureCode.RESOURCE_LIMIT, error.code)
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) { PdfEngine().render(PdfDocument(page, blocks), FoundationLetter.fonts()) }.code)
    }

    @Test fun `equal columns keep reading order and explicit breaks advance to a physical page`() {
        val blocks = ('A'..'P').map { paragraph(it.toString()) }
        fun render(content: List<PdfBlock>, count: Int) = Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(
            PdfPageSequence(page, content, PdfFlow()).withBodyColumns(PdfBodyColumns(count, 20f)))), FoundationLetter.fonts()))
        fun origins(bytes: org.apache.pdfbox.pdmodel.PDDocument): Map<String, Pair<Int, Float>> {
            val positions = linkedMapOf<String, Pair<Int, Float>>()
            object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    positions[text.unicode] = currentPageNo to text.xDirAdj
                    super.processTextPosition(text)
                }
            }.getText(bytes)
            return positions
        }
        render(blocks, 2).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            val points = origins(pdf)
            assertEquals(blocks.size, points.size)
            assertEquals(1 to 20f, points.getValue("H"))
            assertEquals(1 to 130f, points.getValue("I"))
        }
        render(blocks + paragraph("Q"), 3).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            val points = origins(pdf)
            assertEquals(1, points.getValue("Q").first)
            assertEquals(166.6667f, points.getValue("Q").second, .001f)
        }
        val paragraphAfterBreak = blocks[9].copy(runs = listOf(PdfPageBreak(style)) + blocks[9].runs)
        render(blocks.take(9) + paragraphAfterBreak + blocks.drop(10), 2).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val points = origins(pdf)
            assertEquals(1 to 130f, points.getValue("I"))
            assertEquals(2 to 20f, points.getValue("J"))
        }
    }

    @Test
    fun `column compounds wrap at a visible hyphen and preserve the original run styles`() {
        val tailStyle = style.copy(color = PdfColor(80, 30, 20))
        val measurer = TextMeasurer { text, _ -> TextMetrics(text.length * 6f, 10f, 3f) }
        fun layout(prefix: String, columnWidth: Float): List<PositionedText> {
            val sheet = PdfPage(2 * columnWidth + 60f, 180f, PdfMargins(30f, 20f, 30f, 20f))
            val content = PdfParagraph(listOf(PdfTextRun("Lead marker $prefix", style), PdfTextRun("sample", tailStyle)),
                format = PdfParagraphFormat(exactLineHeight = 16f), semantics = PdfBlockSemantics("column-compound"))
            val columns = PdfPageSequence(sheet, listOf(content), PdfFlow()).withBodyColumns(PdfBodyColumns(2, 20f))
            return DocumentLayouter.plain(PdfDocument(listOf(columns)), measurer, PdfRenderControl()).pages.single().elements
                .filterIsInstance<PositionedText>()
        }
        fun lines(paint: List<PositionedText>) = paint.groupBy { it.baseline }.values.map { row -> row.joinToString("") { it.text } }
        val broken = layout("EU/e-", 102f)
        assertEquals(listOf("Lead marker EU/e-", "sample"), lines(broken))
        assertEquals(tailStyle, broken.last().style)
        assertEquals(17, broken.last().logicalOffset)
        assertEquals(listOf("Lead marker", "EU/e-sample"), lines(layout("EU/e-", 96f)))
        assertEquals(listOf("Lead marker", "EU/esample"), lines(layout("EU/e", 102f)))
        assertEquals(listOf("Lead marker EU/e-sample"), lines(layout("EU/e-", 144f)))
    }

    @Test
    fun `a fixed header wrap extent reserves body space only on pages that use its band`() {
        val header = PdfPageBand(10f, 90f, listOf(paragraph("H"))).withContentReservation(48f)
        val second = paragraph("B").copy(runs = listOf(PdfPageBreak(style)) + paragraph("B").runs)
        val blocks = listOf(paragraph("A"), second)
        val flow = PdfFlow(firstPageBands = PdfPageBands(header))
        val fonts = FoundationLetter.fonts()
        val positions = mutableMapOf<String, Pair<Int, Float>>()
        Loader.loadPDF(PdfEngine().render(PdfDocument(page, blocks, flow), fonts)).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    positions[text.unicode] = currentPageNo to text.yDirAdj
                    super.processTextPosition(text)
                }
            }.getText(pdf)
        }
        assertEquals(1, positions.getValue("A").first)
        assertEquals(2, positions.getValue("B").first)
        assertEquals(18f, positions.getValue("A").second - positions.getValue("B").second, .01f)
        assertEquals(21.2f, positions.getValue("H").second, .01f)
        assertThrows(IllegalArgumentException::class.java) { header.withContentReservation(101f) }
    }

    @Test
    fun `continuous columns use continuation margins only on later physical pages`() {
        val laterMargins = page.margins.copy(top = 16f, bottom = 10f)
        val columns = PdfBodyColumns(2, 20f, firstBlockIndex = 1, firstWidth = 60f)
        val right = paragraph("C").let { it.copy(runs = listOf(PdfPageBreak(style).withColumnAdvance()) + it.runs) }
        val secondPage = paragraph("D").let { it.copy(runs = listOf(PdfPageBreak(style)) + it.runs) }
        val blocks = listOf(paragraph("A"), paragraph("B"), right, secondPage) + ('E'..'M').map { paragraph(it.toString()) }
        for (policy in listOf(columns, columns.copy(endBlockIndex = 3))) {
            val sequence = PdfPageSequence(page, blocks, PdfFlow()).withBodyColumns(policy)
                .withContinuationMargins(laterMargins)
            assertEquals(laterMargins, sequence.withStartingPageParity(PdfPageParity.ODD).continuationMargins)
            assertThrows(IllegalArgumentException::class.java) {
                sequence.withContinuationMargins(laterMargins.copy(left = 21f))
            }
            val origin = mutableMapOf<String, Triple<Int, Float, Float>>()
            Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())).use { pdf ->
                assertEquals(2, pdf.numberOfPages)
                object : PDFTextStripper() {
                    override fun processTextPosition(text: TextPosition) {
                        origin[text.unicode] = Triple(currentPageNo, text.xDirAdj, text.yDirAdj)
                        super.processTextPosition(text)
                    }
                }.getText(pdf)
            }
            assertEquals(41.2f, origin.getValue("A").third, .01f)
            assertEquals(55.2f, origin.getValue("B").third, .01f)
            assertEquals(55.2f, origin.getValue("C").third, .01f)
            assertEquals(2, origin.getValue("D").first)
            assertEquals(27.2f, origin.getValue("D").third, .01f)
            assertEquals(20f, origin.getValue("M").second, .01f)
            assertEquals(153.2f, origin.getValue("M").third, .01f)
        }
    }

    @Test
    fun `unequal columns remeasure whole paragraphs after both automatic and explicit moves`() {
        val columns = PdfBodyColumns(2, 20f, firstWidth = 60f)
        for (explicit in listOf(false, true)) {
            val first = if (explicit) listOf(paragraph("A")) else ('A'..'H').map { paragraph(it.toString()) }
            val text = paragraph("One two three four five")
            val right = if (explicit) text.copy(runs = listOf(PdfPageBreak(style).withColumnAdvance()) + text.runs) else text
            val sequence = PdfPageSequence(page, first + right + paragraph("Z"), PdfFlow()).withBodyColumns(columns)
            Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())).use { pdf ->
                val origins = mutableMapOf<String, Pair<Float, Float>>()
                object : PDFTextStripper() {
                    override fun processTextPosition(text: TextPosition) {
                        origins[text.unicode] = text.xDirAdj to text.yDirAdj
                        super.processTextPosition(text)
                    }
                }.getText(pdf)
                assertEquals(1, pdf.numberOfPages)
                assertEquals(100f, origins.getValue("O").first, .001f)
                assertEquals(100f, origins.getValue("Z").first, .001f)
                assertEquals(origins.getValue("O").second + 14f, origins.getValue("Z").second, .001f)
            }
        }
        val blocks = List(7) { paragraph("A") } + paragraph("A long passage ".repeat(20))
        val partial = PdfPageSequence(page, blocks, PdfFlow()).withBodyColumns(columns)
        val failure = assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(PdfDocument(listOf(partial)), FoundationLetter.fonts())
        }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, failure.code)
        assertEquals("A paragraph split across unequal columns is not qualified", failure.message)

        val keepTogether = paragraph("One two three ".repeat(12)).copy(
            format = PdfParagraphFormat(exactLineHeight = 14f, keepLines = true))
        val wideFirst = PdfBodyColumns(2, 20f, firstWidth = 120f)
        val delayed = PdfPageSequence(page, List(7) { paragraph("A") } + keepTogether, PdfFlow()).withBodyColumns(wideFirst)
        Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(delayed)), FoundationLetter.fonts())).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val secondPage = PDFTextStripper().apply { startPage = 2; endPage = 2 }.getText(pdf)
            assertEquals(12, Regex("three").findAll(secondPage).count())
        }
    }

    @Test
    fun `a leading column break moves a list label with its text into the unequal column`() {
        val columns = PdfBodyColumns(2, 20f, firstWidth = 60f)
        val format = PdfParagraphFormat(exactLineHeight = 14f, leftIndent = 18f, firstLineIndent = -12f)
        val columnBreak = PdfPageBreak(style).withColumnAdvance()
        val body = paragraph("Entry").runs

        fun render(item: PdfParagraph) = PdfEngine().render(PdfDocument(listOf(
            PdfPageSequence(page, listOf(paragraph("Left"), item, paragraph("Next")), PdfFlow()).withBodyColumns(columns),
        )), FoundationLetter.fonts())

        for ((ordinal, marker) in listOf(1 to "1.", null to "•")) {
            val label = PdfListLabel(PdfListValue("example", 0, ordinal, marker), style, tabStop = 18f)
            val item = PdfParagraph(listOf(columnBreak) + body, 0f, 0f, format, listLabel = label)
            Loader.loadPDF(render(item)).use { pdf ->
                val positions = mutableMapOf<String, Pair<Float, Float>>()
                object : PDFTextStripper() {
                    override fun processTextPosition(text: TextPosition) {
                        positions[text.unicode] = text.xDirAdj to text.yDirAdj
                        super.processTextPosition(text)
                    }
                }.getText(pdf)
                assertEquals(1, pdf.numberOfPages)
                assertEquals(106f, positions.getValue(marker.take(1)).first, .001f)
                assertEquals(118f, positions.getValue("E").first, .001f)
                assertEquals(positions.getValue("E").second, positions.getValue(marker.take(1)).second, .001f)
                assertEquals(positions.getValue("L").second, positions.getValue("E").second, .001f)
            }
            val nonLeading = item.copy(runs = body + columnBreak + body)
            assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
                render(nonLeading)
            }.code)
        }
    }

    @Test
    fun `a trailing break preserves its paragraph mark in the next unequal column`() {
        val columns = PdfBodyColumns(2, 20f, firstWidth = 60f)
        val columnBreak = PdfPageBreak(style).withColumnAdvance().withFollowingParagraphMark(style)
        val first = paragraph("A").copy(runs = paragraph("A").runs + columnBreak)
        val second = paragraph("B").copy(runs = paragraph("B").runs + columnBreak)
        val sequence = PdfPageSequence(page, listOf(first, second, paragraph("C")), PdfFlow()).withBodyColumns(columns)

        Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())).use { pdf ->
            val positions = mutableMapOf<String, Triple<Int, Float, Float>>()
            object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    positions[text.unicode] = Triple(currentPageNo, text.xDirAdj, text.yDirAdj)
                    super.processTextPosition(text)
                }
            }.getText(pdf)
            assertEquals(2, pdf.numberOfPages)
            val (_, left, top) = positions.getValue("A")
            assertEquals(Triple(1, 100f, top + 14f), positions.getValue("B"))
            assertEquals(Triple(2, left, top + 14f), positions.getValue("C"))
        }
    }

    @Test
    fun `space before a break-only paragraph belongs to the destination column`() {
        val columns = PdfBodyColumns(2, 20f, firstWidth = 60f)
        val columnBreak = PdfPageBreak(style).withColumnAdvance().withFollowingParagraphMark(style)
        fun positions(before: Float, sourceText: String): Map<String, Float> {
            val breaks = (if (sourceText.isEmpty()) emptyList() else paragraph(sourceText).runs) + columnBreak
            val boundary = paragraph(" ").copy(runs = breaks, spaceBefore = before)
            val sequence = PdfPageSequence(page, listOf(paragraph("A"), boundary, paragraph("B")), PdfFlow()).withBodyColumns(columns)
            return Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                val found = mutableMapOf<String, Float>()
                object : PDFTextStripper() {
                    override fun processTextPosition(text: TextPosition) {
                        found[text.unicode] = text.yDirAdj
                        super.processTextPosition(text)
                    }
                }.getText(pdf)
                found
            }
        }

        assertEquals(10.55f, positions(10.55f, "").getValue("B") - positions(0f, "").getValue("B"), .001f)
        val original = positions(0f, "C")
        val padded = positions(10.55f, "C")
        assertEquals(10.55f, padded.getValue("C") - original.getValue("C"), .001f)
        assertEquals(original.getValue("B"), padded.getValue("B"), .001f)
    }

    @Test
    fun `a column break within a paragraph retains spacing and drops its first line indent in the next column`() {
        val columns = PdfBodyColumns(2, 20f, firstWidth = 60f)
        val columnBreak = PdfPageBreak(style).withColumnAdvance()
        val source = paragraph("B")
        val boundary = source.copy(runs = source.runs + columnBreak + paragraph("C").runs, spaceBefore = 10.55f, spaceAfter = 9f,
            format = source.format.copy(leftIndent = 9f, firstLineIndent = 12f))
        val sequence = PdfPageSequence(page, listOf(paragraph("A"), boundary, paragraph("D")), PdfFlow()).withBodyColumns(columns)
        Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            val positions = mutableMapOf<String, Pair<Float, Float>>()
            object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    positions[text.unicode] = text.xDirAdj to text.yDirAdj
                    super.processTextPosition(text)
                }
            }.getText(pdf)
            val (_, top) = positions.getValue("A")

            assertEquals(41f, positions.getValue("B").first, .001f)
            assertEquals(top + 24.55f, positions.getValue("B").second, .001f)
            assertEquals(109f to top, positions.getValue("C"))
            assertEquals(100f to top + 23f, positions.getValue("D"))
        }
    }

    @Test
    fun `successive column regions reset their widths and resume below the preceding region`() {
        val columnBreak = PdfPageBreak(style).withColumnAdvance()
        fun nextColumn(text: String) = paragraph(text).let { it.copy(runs = listOf(columnBreak) + it.runs) }
        val fullWidthTable = PdfTable(listOf(160f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(paragraph("G")))))),
            cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null)
        for (interlude in listOf(emptyList(), listOf(paragraph("G")), listOf(fullWidthTable))) {
            val middle = 3 + interlude.size
            val blocks = listOf(paragraph("A"), paragraph("B"), nextColumn("C")) + interlude +
                listOf(paragraph("D"), nextColumn("E"), paragraph("F"))
            val regions = listOf(PdfBodyColumns(2, 20f, 1, 60f, 3), PdfBodyColumns(2, 20f, middle, 100f, middle + 2))
            val sequence = PdfPageSequence(page, blocks, PdfFlow()).withBodyColumnRegions(regions)
            Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                val positions = mutableMapOf<String, Pair<Float, Float>>()
                object : PDFTextStripper() {
                    override fun processTextPosition(text: TextPosition) {
                        positions[text.unicode] = text.xDirAdj to text.yDirAdj
                        super.processTextPosition(text)
                    }
                }.getText(pdf)
                val (_, firstLine) = positions.getValue("B")
                val secondLine = firstLine + 14f * (interlude.size + 1)
                assertEquals(100f to firstLine, positions.getValue("C"))
                assertEquals(20f to secondLine, positions.getValue("D"))
                assertEquals(140f to secondLine, positions.getValue("E"))
                assertEquals(20f to secondLine + 14f, positions.getValue("F"))
                if (interlude.isNotEmpty()) assertEquals(20f to firstLine + 14f, positions.getValue("G"))
            }
            assertThrows(IllegalArgumentException::class.java) {
                sequence.withBodyColumnRegions(listOf(regions[0], regions[1].copy(firstBlockIndex = 2)))
            }
            if (interlude.singleOrNull() is PdfTable) {
                val tableInColumns = sequence.withBodyColumnRegions(listOf(regions[0].copy(endBlockIndex = 4), regions[1]))
                assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
                    PdfEngine().render(PdfDocument(listOf(tableInColumns)), FoundationLetter.fonts())
                }.code)
            }
        }
    }

    @Test
    fun `negative column indents can use the gutter without entering the next column`() {
        fun render(leftColumnRightIndent: Float, rightColumnLeftIndent: Float): ByteArray {
            val left = paragraph("L").let { it.copy(format = it.format.copy(rightIndent = leftColumnRightIndent)) }
            val right = paragraph("R").let { it.copy(runs = listOf(PdfPageBreak(style).withColumnAdvance()) + it.runs,
                format = it.format.copy(leftIndent = rightColumnLeftIndent)) }
            val columns = PdfBodyColumns(2, 20f, firstWidth = 60f)
            val sequence = PdfPageSequence(page, listOf(left, right), PdfFlow()).withBodyColumns(columns)
            return PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())
        }
        Loader.loadPDF(render(-2.5f, -3f)).use { pdf ->
            val positions = mutableMapOf<String, Float>()
            object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    positions[text.unicode] = text.xDirAdj
                    super.processTextPosition(text)
                }
            }.getText(pdf)
            assertEquals(20f, positions.getValue("L"), .001f)
            assertEquals(97f, positions.getValue("R"), .001f)
        }
        val overflow = assertThrows(PdfRenderException::class.java) { render(-21f, 0f) }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, overflow.code)
    }

    @Test
    fun `fixed artwork keeps its anchors around successive unequal columns`() {
        fun nextColumn(text: String) = paragraph(text).let { it.copy(runs = listOf(PdfPageBreak(style).withColumnAdvance()) + it.runs) }
        val owner = paragraph("First").copy(semantics = PdfBlockSemantics("column-art-owner"))
        val before = PdfTextBox(145f, 4f, 75f, 20f, listOf(paragraph("Before art")), anchor = PdfBoxAnchor.PAGE,
            padding = PdfMargins(0f, 0f, 0f, 0f)).withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 1))
        fun inside(wrap: PdfBoxWrap, anchor: PdfBoxAnchor) = PdfTextBox(145f,
            if (anchor == PdfBoxAnchor.PAGE) 68f else 4f, 75f, 20f, listOf(paragraph("Column art")),
            anchor = anchor, padding = PdfMargins(0f, 0f, 0f, 0f), wrap = wrap)
            .withAnchorParagraph("column-art-owner".takeIf { anchor == PdfBoxAnchor.PARAGRAPH }).withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 2))
        val regions = listOf(PdfBodyColumns(2, 20f, 2, 60f, 5), PdfBodyColumns(2, 20f, 5, 95f, 7))
        fun render(wrap: PdfBoxWrap, anchor: PdfBoxAnchor): ByteArray {
            val blocks = listOf(before, paragraph("Opening"), inside(wrap, anchor), owner, nextColumn("Right one"),
                paragraph("Second"), nextColumn("Right two"), paragraph("Full width"))
            val sequence = PdfPageSequence(page, blocks, PdfFlow()).withBodyColumnRegions(regions)
            return PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())
        }
        for (anchor in listOf(PdfBoxAnchor.PAGE, PdfBoxAnchor.PARAGRAPH)) {
            Loader.loadPDF(render(PdfBoxWrap.NONE, anchor)).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                val text = PDFTextStripper().getText(pdf)
                for (marker in listOf("Before art", "Column art", "First", "Right one", "Second", "Right two", "Full width")) {
                    assertEquals(1, Regex(marker).findAll(text).count())
                }
            }
        }
        val failure = assertThrows(PdfRenderException::class.java) { render(PdfBoxWrap.TOP_BOTTOM, PdfBoxAnchor.PARAGRAPH) }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, failure.code)
    }

    @Test
    fun `full width resumes below the tallest column of a bounded region`() {
        val columnBreak = PdfPageBreak(style).withColumnAdvance()
        for ((leftCount, rightCount) in listOf(3 to 1, 1 to 3)) {
            val left = listOf(paragraph("L")) + List(leftCount - 1) { paragraph("F") }
            val right = listOf(paragraph("R").copy(runs = listOf(columnBreak) + paragraph("R").runs)) +
                List(rightCount - 1) { paragraph("F") }
            val columns = PdfBodyColumns(2, 20f, firstBlockIndex = 1, firstWidth = 60f, endBlockIndex = 1 + leftCount + rightCount)
            val sequence = PdfPageSequence(page, listOf(paragraph("A")) + left + right + paragraph("Z"), PdfFlow())
                .withBodyColumns(columns)

            Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())).use { pdf ->
                val origins = mutableMapOf<String, Pair<Float, Float>>()
                object : PDFTextStripper() {
                    override fun processTextPosition(text: TextPosition) {
                        origins[text.unicode] = text.xDirAdj to text.yDirAdj
                        super.processTextPosition(text)
                    }
                }.getText(pdf)
                assertEquals(1, pdf.numberOfPages)
                val (leftEdge, start) = origins.getValue("A")
                assertEquals(leftEdge to start + 14f, origins.getValue("L"))
                assertEquals(100f to start + 14f, origins.getValue("R"))
                assertEquals(leftEdge to start + 56f, origins.getValue("Z"))
            }
        }
    }

    @Test
    fun `a bounded region balances equal columns before returning to full width`() {
        val columns = PdfBodyColumns(2, 20f, endBlockIndex = 5, balance = true)
        val blocks = ("ABCDEZ").map { paragraph(it.toString()).copy(spaceBefore = 0f, spaceAfter = 0f) }
        fun layout(content: List<PdfParagraph>, paper: PdfPage = page) = PdfEngine().render(
            PdfDocument(listOf(PdfPageSequence(paper, content, PdfFlow()).withBodyColumns(columns))),
            FoundationLetter.fonts())

        Loader.loadPDF(layout(blocks)).use { pdf ->
            val origins = mutableMapOf<String, Pair<Float, Float>>()
            object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    origins[text.unicode] = text.xDirAdj to text.yDirAdj
                    super.processTextPosition(text)
                }
            }.getText(pdf)
            assertEquals(1, pdf.numberOfPages)
            val (left, top) = origins.getValue("A")
            assertEquals(left to top + 28f, origins.getValue("C"))
            assertEquals((page.width / 2 + 10f) to top, origins.getValue("D"))
            assertEquals(left to top + 42f, origins.getValue("Z"))
        }
        val withKeep = blocks.toMutableList()
        withKeep[1] = withKeep[1].copy(format = withKeep[1].format.copy(keepWithNext = true))
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) { layout(withKeep) }.code)
        val overflow = assertThrows(PdfRenderException::class.java) { layout(blocks, page.copy(height = 100f)) }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, overflow.code)
        assertEquals("Balanced columns exceed the available body area; required=42.0 pt; available=40.0 pt", overflow.message)
    }

    @Test
    fun `equal columns can balance the lines of one paragraph across both columns`() {
        val runs = "ABCDE".flatMapIndexed { index, letter ->
            val text = PdfTextRun(letter.toString(), style)
            if (index == 0) listOf(text) else listOf(PdfLineBreak(style), text)
        }
        val opening = paragraph("A")
        val source = opening.copy(runs = runs, format = opening.format.copy(widowControl = false))
        val columns = PdfBodyColumns(2, 20f, endBlockIndex = 1, balance = true)
        fun render(first: PdfParagraph) = PdfEngine().render(
            PdfDocument(listOf(PdfPageSequence(page, listOf(first, paragraph("Z")), PdfFlow()).withBodyColumns(columns))),
            FoundationLetter.fonts())

        Loader.loadPDF(render(source)).use { pdf ->
            val origins = mutableMapOf<String, Pair<Float, Float>>()
            object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    origins[text.unicode] = text.xDirAdj to text.yDirAdj
                    super.processTextPosition(text)
                }
            }.getText(pdf)
            assertEquals(1, pdf.numberOfPages)
            val (left, top) = origins.getValue("A")
            assertEquals(left to top + 28f, origins.getValue("C"))
            assertEquals((page.width / 2 + 10f) to top, origins.getValue("D"))
            assertEquals(left to top + 42f, origins.getValue("Z"))
        }
        val keep = source.copy(format = source.format.copy(keepLines = true))
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) { render(keep) }.code)
    }

    @Test
    fun `terminal columns change horizontal margins immediately and vertical margins on the next page`() {
        val next = paragraph("E")
        val blocks = listOf(paragraph("A"), paragraph("B"), paragraph("C"), paragraph("D"),
            next.copy(format = next.format.copy(pageBreakBefore = true)))
        val regions = listOf(PdfBodyColumns(2, 20f, endBlockIndex = 2, balance = true),
            PdfBodyColumns(3, 10f, firstBlockIndex = 3, leftMargin = 30f, rightMargin = 25f))
        val sequence = PdfPageSequence(page, blocks, PdfFlow()).withBodyColumnRegions(regions)
            .withContinuationMargins(page.margins.copy(top = 20f), 3)
        Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val positions = mutableMapOf<String, Triple<Int, Float, Float>>()
            object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    positions[text.unicode] = Triple(currentPageNo, text.xDirAdj, text.yDirAdj)
                    super.processTextPosition(text)
                }
            }.getText(pdf)
            val first = positions.getValue("D")
            val following = positions.getValue("E")
            assertEquals(1, first.first)
            assertEquals(2, following.first)
            assertEquals(30f, first.second, .001f)
            assertEquals(30f, following.second, .001f)
            assertTrue(first.third > positions.getValue("C").third)
            assertEquals(31.2f, following.third, .01f)
        }
    }

    @Test
    fun `balanced columns count each paragraph gap once`() {
        val blocks = ('A'..'D').map { paragraph(it.toString()).copy(spaceBefore = 5f, spaceAfter = 5f) } + paragraph("E")
        val sequence = PdfPageSequence(page, blocks, PdfFlow()).withBodyColumns(PdfBodyColumns(2, 20f, endBlockIndex = 4, balance = true))
        Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            val positions = mutableMapOf<String, Pair<Float, Float>>()
            object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    positions[text.unicode] = text.xDirAdj to text.yDirAdj
                    super.processTextPosition(text)
                }
            }.getText(pdf)
            assertEquals(20f, positions.getValue("A").first, .001f)
            assertEquals(20f, positions.getValue("B").first, .001f)
            assertEquals(130f, positions.getValue("C").first, .001f)
            assertEquals(130f, positions.getValue("D").first, .001f)
            assertEquals(24f, positions.getValue("B").second - positions.getValue("A").second, .001f)
            assertEquals(24f, positions.getValue("D").second - positions.getValue("C").second, .001f)
            assertEquals(24f - 5f, positions.getValue("E").second - positions.getValue("B").second, .001f)
        }
    }

    @Test
    fun `balanced columns account for fixed paragraph gaps and differing one-line heights`() {
        val cases = listOf(
            Triple(listOf(14f, 14f, 14f, 14f, 14f), 3f, 3),
            Triple(listOf(12f, 16f, 24f, 12f, 16f, 14f), 0f, 3),
            Triple(listOf(12f, 16f, 15f, 12f, 24f, 14f), 0f, 4),
        )
        for ((heights, after, cut) in cases) {
            val blocks = heights.mapIndexed { index, height ->
                val line = paragraph(('A' + index).toString())
                line.copy(spaceAfter = after, format = line.format.copy(exactLineHeight = height))
            }
            val columns = PdfBodyColumns(2, 20f, endBlockIndex = heights.size, balance = true)
            val sequence = PdfPageSequence(page, blocks + paragraph("Z"), PdfFlow()).withBodyColumns(columns)
            Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())).use { pdf ->
                val origins = mutableMapOf<String, Float>()
                object : PDFTextStripper() {
                    override fun processTextPosition(text: TextPosition) {
                        origins[text.unicode] = text.xDirAdj
                        super.processTextPosition(text)
                    }
                }.getText(pdf)
                assertEquals(1, pdf.numberOfPages)
                assertEquals(List(cut) { page.margins.left } + List(heights.size - cut) { page.width / 2 + 10f },
                    heights.indices.map { origins.getValue(('A' + it).toString()) })
                assertEquals(page.margins.left, origins.getValue("Z"))
            }
        }
    }

    @Test
    fun `vertical section margins apply when a new page starts after the continuous boundary`() {
        val blocks = ('A'..'V').map { paragraph(it.toString()) }
        val band = PdfPageBand(5f, 20f, listOf(paragraph("Header"))).withContentReservation()
        for (flow in listOf(PdfFlow(), PdfFlow(header = band))) {
            val sequence = PdfPageSequence(page, blocks, flow)
                .withContinuationMargins(page.margins.copy(top = 42f), startBlockIndex = 10)
            Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())).use { pdf ->
                assertEquals(3, pdf.numberOfPages)
                fun positions(number: Int): Map<String, Float> {
                    val result = mutableMapOf<String, Float>()
                    object : PDFTextStripper() {
                        override fun processTextPosition(text: TextPosition) {
                            result[text.unicode] = text.yDirAdj
                            super.processTextPosition(text)
                        }
                    }.apply { startPage = number; endPage = number }.getText(pdf)
                    return result
                }
                val oldTop = positions(1).getValue("A")
                val shared = positions(2)
                assertEquals(oldTop, shared.getValue("I"))
                assertEquals(oldTop + 28f, shared.getValue("K"))
                assertEquals(oldTop + 12f, positions(3).getValue("Q"))
            }
        }
    }

    @Test
    fun `changed band geometry preserves the column page and refuses to reuse those bands after a later page break`() {
        val columnBreak = PdfPageBreak(style).withColumnAdvance()
        val left = paragraph("L")
        val right = paragraph("R").copy(runs = listOf(columnBreak) + paragraph("R").runs)
        val columns = PdfBodyColumns(2, 20f, firstWidth = 60f, endBlockIndex = 2,
            keepFollowingBlocksOnSamePage = true)
        val sequence = PdfPageSequence(page, listOf(left, right) + List(70) { paragraph("Tail") }, PdfFlow())
        val engine = PdfEngine()
        val fonts = FoundationLetter.fonts()
        val failure = assertThrows(PdfRenderException::class.java) {
            engine.render(PdfDocument(listOf(sequence.withBodyColumns(columns))), fonts)
        }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, failure.code)
        assertTrue(failure.message.orEmpty().contains("Changing page-band offsets"))
        val unrestricted = sequence.withBodyColumns(columns.copy(keepFollowingBlocksOnSamePage = false))
        Loader.loadPDF(engine.render(PdfDocument(listOf(unrestricted)), fonts)).use {
            assertTrue(it.numberOfPages > 1)
        }
    }

    @Test fun `shaped column text uses searchable adjusted text operations`() {
        val kerned = style.withFontFeatures(PdfFontFeatures(PdfKerning.PAIRS))
        val blocks = (1..16).map { index ->
            PdfParagraph(listOf(PdfTextRun("WAVE$index", kerned)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 14f))
        }
        val sequence = PdfPageSequence(page, blocks, PdfFlow()).withBodyColumns(PdfBodyColumns(2, 20f))
        Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            assertEquals((1..16).map { "WAVE$it" }, PDFTextStripper().getText(pdf).lineSequence().filter(String::isNotBlank).toList())
            val operators = PDFStreamParser(pdf.getPage(0)).parse().filterIsInstance<Operator>()
            assertEquals(16, operators.count { it.name == "TJ" })
        }
    }

    @Test fun `a manual column break preserves the paragraph and advances by one region`() {
        val columnBreak = PdfPageBreak(style).withColumnAdvance()
        val first = paragraph("A").copy(runs = listOf(PdfTextRun("A", style), columnBreak, PdfTextRun("B", style)))
        val second = paragraph("C").copy(runs = listOf(PdfTextRun("C", style), columnBreak, PdfTextRun("D", style)))
        val sequence = PdfPageSequence(page, listOf(first, second), PdfFlow()).withBodyColumns(PdfBodyColumns(2, 20f))
        Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())).use { pdf ->
            val positions = mutableMapOf<String, Triple<Int, Float, Float>>()
            object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    positions[text.unicode] = Triple(currentPageNo, text.xDirAdj, text.yDirAdj)
                    super.processTextPosition(text)
                }
            }.getText(pdf)
            assertEquals(2, pdf.numberOfPages)
            val (_, left, top) = positions.getValue("A")
            assertEquals(Triple(1, 130f, top), positions.getValue("B"))
            assertEquals(Triple(1, 130f, top + 14f), positions.getValue("C"))
            assertEquals(Triple(2, left, top), positions.getValue("D"))
        }
    }

    @Test fun `columns following a full-width paragraph share its page and reset at the next page`() {
        val blocks = listOf(paragraph("A")) + ('B'..'P').map { paragraph(it.toString()) }
        val sequence = PdfPageSequence(page, blocks, PdfFlow()).withBodyColumns(PdfBodyColumns(2, 20f, firstBlockIndex = 1))
        Loader.loadPDF(PdfEngine().render(PdfDocument(listOf(sequence)), FoundationLetter.fonts())).use { pdf ->
            val positions = mutableMapOf<String, Triple<Int, Float, Float>>()
            object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    positions[text.unicode] = Triple(currentPageNo, text.xDirAdj, text.yDirAdj)
                    super.processTextPosition(text)
                }
            }.getText(pdf)
            assertEquals(2, pdf.numberOfPages)
            val (initialPage, initialX, initialY) = positions.getValue("A")
            val (_, leftX, leftY) = positions.getValue("B")
            val (rightPage, rightX, rightY) = positions.getValue("I")
            assertEquals(initialPage, rightPage)
            assertEquals(20f, initialX)
            assertEquals(initialX, leftX)
            assertEquals(130f, rightX)
            assertEquals(initialY + 14f, leftY, .01f)
            assertEquals(leftY, rightY, .01f)
            assertEquals(Triple(2, initialX, initialY), positions.getValue("P"))
        }
    }

    @Test fun `oversized table rows and overlapping bands reject rather than split clip or loop`() {
        val cell = PdfTableCell(listOf(paragraph("row ".repeat(100))))
        val table = PdfTable(listOf(180f), listOf(PdfTableRow(listOf(cell))))
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) { PdfEngine().render(PdfDocument(page, listOf(table), PdfFlow()), FoundationLetter.fonts()) }.code)
        val band = PdfPageBand(20f, 20f, listOf(paragraph("header")))
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) { PdfEngine().render(PdfDocument(page, listOf(paragraph("body")), PdfFlow(header = band)), FoundationLetter.fonts()) }.code)
    }

    @Test fun `table collections are defensive and repeated headers cannot consume every row`() {
        val cells = mutableListOf(PdfTableCell(listOf(paragraph("content"))))
        val row = PdfTableRow(cells)
        cells.clear()
        val rows = mutableListOf(row)
        val widths = mutableListOf(100f)
        val table = PdfTable(widths, rows)
        widths.clear(); rows.clear()
        assertEquals(1, table.rows.single().cells.size)
        assertEquals(100f, table.columnWidths.single())
        assertThrows(IllegalArgumentException::class.java) { PdfTable(listOf(100f), listOf(row), repeatedHeaderRows = 1) }
        val sharedCell = PdfTableCell(List(16) { paragraph("x") })
        val sharedRow = PdfTableRow(List(16) { sharedCell })
        val oversized = PdfTable(List(16) { 20f }, List(500) { sharedRow })
        assertTrue(assertThrows(IllegalArgumentException::class.java) { PdfDocument(page, listOf(oversized), PdfFlow()) }.message!!.contains("Paragraph budget"))
    }

    @Test fun `invalid span coverage and mixed fragmentation fail before rendering`() {
        val p = paragraph("x")
        assertThrows(IllegalArgumentException::class.java) { PdfTable(listOf(90f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(p), rowSpan = 2))))) }
        assertThrows(IllegalArgumentException::class.java) { PdfTable(listOf(90f, 90f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(p)))))) }
        val spanning = PdfTableRow(listOf(PdfTableCell(listOf(p), rowSpan = 2)))
        assertThrows(IllegalArgumentException::class.java) { PdfTable(listOf(90f), listOf(spanning, PdfTableRow(emptyList(), allowSplit = true))) }
        assertThrows(IllegalArgumentException::class.java) { PdfTable(listOf(90f), listOf(spanning, PdfTableRow(emptyList())), repeatedHeaderRows = 1) }
        fun wrap(block: PdfBlock) = PdfTable(listOf(180f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(block))))))
        assertThrows(IllegalArgumentException::class.java) { PdfDocument(page, listOf(wrap(wrap(wrap(p)))), PdfFlow()) }
    }

    @Test fun `oversized preservation is opt in and fragmentation respects page budget`() {
        val cell = PdfTableCell((1..30).map { paragraph("Line $it") })
        val table = PdfTable(listOf(180f), listOf(PdfTableRow(listOf(cell), splitOversized = true)))
        Loader.loadPDF(PdfEngine().render(PdfDocument(page, listOf(table), PdfFlow()), FoundationLetter.fonts())).use { pdf ->
            assertTrue(pdf.numberOfPages > 1)
            val text = PDFTextStripper().getText(pdf)
            (1..30).forEach { assertEquals(1, Regex("Line $it\\b").findAll(text).count()) }
        }
        val error = assertThrows(PdfRenderException::class.java) { PdfEngine().render(PdfDocument(page, listOf(table), PdfFlow(maxPages = 1)), FoundationLetter.fonts()) }
        assertEquals(PdfFailureCode.RESOURCE_LIMIT, error.code)
    }
}
