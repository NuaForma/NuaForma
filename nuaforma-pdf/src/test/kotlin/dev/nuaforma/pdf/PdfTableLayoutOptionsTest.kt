package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.FlowLayouter
import dev.nuaforma.pdf.internal.PositionedBox
import dev.nuaforma.pdf.internal.PositionedRectangle
import dev.nuaforma.pdf.internal.PositionedElement
import dev.nuaforma.pdf.internal.PositionedImage
import dev.nuaforma.pdf.internal.PositionedTableBorder
import dev.nuaforma.pdf.internal.PositionedText
import dev.nuaforma.pdf.internal.TableBorderLayouter
import dev.nuaforma.pdf.internal.TableLayouter
import dev.nuaforma.pdf.internal.TextMeasurer
import dev.nuaforma.pdf.internal.TextMetrics
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PdfTableLayoutOptionsTest {
    private val style = PdfTextStyle("fixture", 10f)
    private val blank = PdfParagraph(listOf(PdfTextRun(" ", style)))
    private val text = PdfParagraph(listOf(PdfTextRun("Cell", style)))
    private val cell = PdfTableCell(listOf(text))
    private val row = PdfTableRow(listOf(cell))
    private val table = PdfTable(listOf(100f), listOf(row))

    private fun rejected(message: String, operation: () -> Unit) {
        assertEquals(message, assertThrows(IllegalArgumentException::class.java) { operation() }.message)
    }

    @Test
    fun `fixed tables can use wider grids within the existing grid budget`() {
        val widths = List(20) { 13f }
        val spanning = PdfTableRow(listOf(PdfTableCell(listOf(text.copy(format = PdfParagraphFormat(exactLineHeight = 14f))), columnSpan = widths.size)))
        assertEquals(400, PdfTable(widths, List(400) { spanning }).rows.size)
        assertEquals(20, PdfTable(widths, listOf(PdfTableRow(List(20) { cell }))).rows.single().cells.size)
        rejected("Table grid budget exceeded") { PdfTable(widths, List(401) { spanning }) }
        rejected("Invalid table widths") {
            PdfTable(widths, listOf(spanning), widthPolicy = PdfTableWidthPolicy.AUTO_FIT)
        }
        rejected("Invalid table widths") { PdfTable(widths + 12f, listOf(spanning)) }
        val wide = PdfTable(widths, listOf(spanning))
        val measurer = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        assertEquals(20, TableLayouter.measure(wide, measurer, 300f).table.columnWidths.size)
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
            TableLayouter.measure(wide, measurer, 300f, depth = 1)
        }.code)
    }

    @Test
    fun `a small upward offset uses only the space of the preceding blank paragraph`() {
        val page = PdfPage(200f, 200f, PdfMargins(20f, 20f, 20f, 20f))
        val measurer = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        val line = PdfParagraphFormat(exactLineHeight = 14f)
        val bodyTable = PdfTable(listOf(100f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(text.copy(format = line)))))))
        fun position(previous: PdfParagraph, offset: Float): PositionedText {
            val blocks = listOf(previous.copy(format = line), bodyTable.withTextRelativeTopOffset(offset))
            return FlowLayouter.layout(PdfDocument(page, blocks, PdfFlow()), measurer).single().elements
                .filterIsInstance<PositionedText>().single { it.text == "Cell" }
        }

        val normal = position(blank, 0f)
        val raised = position(blank, -2.05f)
        assertEquals(normal.x, raised.x, .001f)
        assertEquals(2.05f, normal.baseline - raised.baseline, .001f)
        assertEquals(10f, position(blank, 10f).baseline - normal.baseline, .001f)
        val collision = assertThrows(PdfRenderException::class.java) { position(text.copy(runs = listOf(PdfTextRun("Printed", style))), -2.05f) }
        assertEquals("An upward floating table offset requires clear space in its blank anchor paragraph", collision.message)
    }

    @Test
    fun `a wrapping table moves a clear exact blank line below its raised position`() {
        val page = PdfPage(200f, 260f, PdfMargins(20f, 20f, 20f, 20f))
        val measurer = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        val line = PdfParagraphFormat(exactLineHeight = 14f)
        val before = PdfParagraph(listOf(PdfTextRun("Before", style)), format = line)
        val after = PdfParagraph(listOf(PdfTextRun("After", style)), format = line)
        val exactBlank = blank.copy(spaceAfter = 0f, format = PdfParagraphFormat(exactLineHeight = 60f))
        val bodyTable = PdfTable(listOf(160f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(text.copy(format = line)))))))
        fun position(previous: PdfParagraph, offset: Float) = FlowLayouter.layout(PdfDocument(page,
            listOf(before, previous, bodyTable.withFullWidthAnchorWrap(offset), after),
            PdfFlow()), measurer).single().elements.filterIsInstance<PositionedText>().associate { it.text to it.baseline }

        val normal = position(exactBlank, 4f)
        val raised = position(exactBlank, -30f)
        assertEquals(34f, normal.getValue("Cell") - raised.getValue("Cell"), .001f)
        assertEquals(26f, raised.getValue("After") - normal.getValue("After"), .001f)
        assertThrows(PdfRenderException::class.java) { position(exactBlank.copy(runs = text.runs), -30f) }
        assertThrows(PdfRenderException::class.java) { position(blank.copy(format = line), -30f) }
    }

    @Test
    fun `a square cell picture snaps to the print margin while an unwrapped picture crops at the page edge`() {
        val wrapped = placeCellPicture(-26f, PdfImageWrap.BOTH)
        assertEquals(20f, wrapped.x, .001f)
        assertEquals(20f, wrapped.image.width, .001f)
        val unwrapped = placeCellPicture(-26f, PdfImageWrap.NONE)
        assertEquals(0f, unwrapped.x, .001f)
        assertEquals(14f, unwrapped.image.width, .001f)
        assertEquals(wrapped.top, unwrapped.top, .001f)
    }

    @Test
    fun `a cell picture retains its in-cell offset and rejects active square wrapping`() {
        assertEquals(60f, placeCellPicture(40f, PdfImageWrap.BOTH).x, .001f)
        val failure = assertThrows(PdfRenderException::class.java) {
            placeCellPicture(40f, PdfImageWrap.BOTH, text)
        }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, failure.code)
        assertEquals("A square-wrapped cell picture intersects printable cell lines", failure.message)
    }

    @Test
    fun `an unwrapped cell text frame follows its paragraph to the next page without resizing the row`() {
        val page = PdfPage(200f, 190f, PdfMargins(20f, 20f, 20f, 20f))
        val measurer = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        val before = text.copy(format = PdfParagraphFormat(exactLineHeight = 105f))
        val after = text.copy(runs = listOf(PdfTextRun("After", style)), format = PdfParagraphFormat(exactLineHeight = 14f))
        val owner = text.copy(format = PdfParagraphFormat(exactLineHeight = 14f))
        val frame = PdfTextBox(10f, 15f, 44f, 24f, listOf(owner.copy(spaceAfter = 0f)), anchor = PdfBoxAnchor.PARAGRAPH,
            padding = PdfMargins(1f, 1f, 1f, 1f), fill = PdfColor(225, 235, 245))
        fun render(frame: PdfTextBox?, spacing: Float = 0f) = FlowLayouter.layout(PdfDocument(page, listOf(before,
            PdfTable(listOf(70f, 70f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(owner)),
                PdfTableCell(listOfNotNull(owner.copy(spaceBefore = spacing), frame))), minimumHeight = 70f)),
                cellMargins = PdfMargins(4f, 5f, 4f, 5f), border = null), after), PdfFlow()), measurer)
        val regular = render(null)
        val anchored = render(frame)
        assertEquals(2, regular.size)
        assertEquals(2, anchored.size)
        assertTrue(anchored[0].elements.none { it is PositionedBox })
        val box = anchored[1].elements.filterIsInstance<PositionedBox>().single()
        assertEquals(105f, box.x, .001f)
        assertEquals(39f, box.top, .001f)
        assertEquals(regular[1].elements.filterIsInstance<PositionedText>(), anchored[1].elements.filterIsInstance<PositionedText>())
        val spaced = render(frame, spacing = 12f)[1].elements.filterIsInstance<PositionedBox>().single()
        assertEquals(box.top, spaced.top, .001f)
        rejected("A cell text frame must be fixed and follow its owning paragraph") { PdfTableCell(listOf(frame, owner)) }
    }

    @Test
    fun `a fixed empty leading cell can position a text frame inside a floating table`() {
        val page = PdfPage(200f, 190f, PdfMargins(20f, 20f, 20f, 20f))
        val measurer = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        val paragraph = text.copy(format = PdfParagraphFormat(exactLineHeight = 14f))
        val blank = paragraph.copy(runs = listOf(PdfTextRun(" ", style)))
        fun table(top: Float) = PdfTable(listOf(160f), listOf(
            PdfTableRow(listOf(PdfTableCell(listOf(blank,
                PdfTextBox(10f, top, 60f, 32f, listOf(paragraph), padding = PdfMargins(1f, 1f, 1f, 1f)))))).withExactHeight(30f),
            PdfTableRow(listOf(PdfTableCell(listOf(paragraph)))).withExactHeight(40f),
        ), cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null).withTextRelativeTopOffset(1f)

        val measured = TableLayouter.measure(table(8f), measurer, 160f, bodyPage = page)
        val painted = mutableListOf<PositionedElement>()
        TableLayouter.slice(measured, 0f, measured.contentEnd, 0f, 0f, painted)
        val box = painted.filterIsInstance<PositionedBox>().single()
        assertEquals(10f, box.x, .001f)
        assertEquals(8f, box.top, .001f)
        assertEquals(listOf(30f, 40f), measured.heights)

        val overflow = assertThrows(PdfRenderException::class.java) {
            TableLayouter.measure(table(40f), measurer, 160f, bodyPage = page)
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, overflow.code)
    }

    @Test
    fun `an exact merged cell keeps its height when only the unused line descent overflows`() {
        val paragraph = text.copy(spaceAfter = 0f, format = PdfParagraphFormat(exactLineHeight = 14f))
        val table = PdfTable(listOf(100f), listOf(
            PdfTableRow(listOf(PdfTableCell(listOf(paragraph), rowSpan = 2))).withExactHeight(6.5f),
            PdfTableRow(emptyList()).withExactHeight(6.5f),
        ), cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null)
        fun measure(inkDescent: Float) = TableLayouter.measure(table, object : TextMeasurer {
            override fun measure(text: String, style: PdfTextStyle) = TextMetrics(text.length * 5f, 10f, 4f)
            override fun ink(text: String, style: PdfTextStyle) = TextMetrics(text.length * 5f, 8f, inkDescent)
        }, 100f)

        val layout = measure(1f)
        assertEquals(13f, layout.height, .001f)
        val elements = mutableListOf<PositionedElement>()
        TableLayouter.slice(layout, 0f, layout.contentEnd, 0f, 0f, elements)
        assertEquals("Cell", elements.filterIsInstance<PositionedText>().single().text)
        val error = assertThrows(PdfRenderException::class.java) { measure(4f) }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)
    }

    @Test
    fun `a merged text line is clipped on its first page and is not repeated on the second`() {
        val page = PdfPage(200f, 190f, PdfMargins(20f, 20f, 20f, 20f))
        val before = PdfParagraph(listOf(PdfTextRun("Before", style)), spaceAfter = 0f, format = PdfParagraphFormat(exactLineHeight = 140f))
        val merged = PdfParagraph(listOf(PdfTextRun("Merged", style)), spaceAfter = 0f, format = PdfParagraphFormat(exactLineHeight = 14f))
        val short = PdfParagraph(listOf(PdfTextRun("First row", style.copy(size = 5f))), spaceAfter = 0f,
            format = PdfParagraphFormat(exactLineHeight = 6f))
        val table = PdfTable(listOf(70f, 70f), listOf(
            PdfTableRow(listOf(PdfTableCell(listOf(merged), rowSpan = 2), PdfTableCell(listOf(short))), minimumHeight = 8f),
            PdfTableRow(listOf(PdfTableCell(listOf(merged.copy(runs = listOf(PdfTextRun("Second row", style)))))), minimumHeight = 18f),
        ), cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null)
        val measurer = TextMeasurer { value, textStyle -> TextMetrics(value.length * textStyle.size / 2f, textStyle.size * .8f, textStyle.size * .2f) }
        val pages = FlowLayouter.layout(PdfDocument(page, listOf(before, table), PdfFlow()), measurer)
        assertEquals(2, pages.size)
        val first = pages[0].elements.filterIsInstance<PositionedText>()
        assertEquals(168f, requireNotNull(first.single { it.text == "Merged" }.clip).bottom, .001f)
        assertTrue(pages[1].elements.filterIsInstance<PositionedText>().none { it.text == "Merged" })
    }

    @Test
    fun `a following paragraph in a merged cell starts on the next page when needed`() {
        val page = PdfPage(200f, 190f, PdfMargins(20f, 20f, 20f, 20f))
        val before = PdfParagraph(listOf(PdfTextRun("Before", style)), spaceAfter = 0f, format = PdfParagraphFormat(exactLineHeight = 140f))
        val first = PdfParagraph(listOf(PdfTextRun("Note", style.copy(size = 4f))), spaceAfter = 0f,
            format = PdfParagraphFormat(exactLineHeight = 4f))
        val second = PdfParagraph(listOf(PdfTextRun("Merged", style)), spaceAfter = 0f,
            format = PdfParagraphFormat(exactLineHeight = 14f))
        val tail = PdfParagraph(listOf(PdfTextRun("Tail", style.copy(size = 5f))), spaceAfter = 0f,
            format = PdfParagraphFormat(exactLineHeight = 7f))
        val table = PdfTable(listOf(70f, 70f), listOf(
            PdfTableRow(listOf(PdfTableCell(listOf(first, second, tail), rowSpan = 2), PdfTableCell(listOf(first))), minimumHeight = 8f),
            PdfTableRow(listOf(PdfTableCell(listOf(first))), minimumHeight = 24f),
        ), cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null)
        val measurer = TextMeasurer { value, textStyle -> TextMetrics(value.length * textStyle.size / 2f, textStyle.size * .8f, textStyle.size * .2f) }
        val pages = FlowLayouter.layout(PdfDocument(page, listOf(before, table), PdfFlow()), measurer)
        assertEquals(2, pages.size)
        assertTrue(pages[0].elements.filterIsInstance<PositionedText>().none { it.text in setOf("Merged", "Tail") })
        val continuation = pages[1].elements.filterIsInstance<PositionedText>().filter { it.text in setOf("Merged", "Tail") }
        assertEquals(listOf("Merged", "Tail"), continuation.map { it.text })
        assertTrue(continuation.all { it.clip == null })
    }

    @Test
    fun `a square picture follows its cell content top and leaves text to its left intact`() {
        val page = PdfPage(200f, 200f, PdfMargins(20f, 20f, 20f, 20f))
        val image = PdfImage(FoundationLetter.resource("/fixtures/nuaforma-icon-transparent.png"), 20f, 12f)
        val line = PdfParagraphFormat(exactLineHeight = 14f)
        val first = PdfParagraph(listOf(PdfTextRun("First", style)), spaceAfter = 0f, format = line)
        val second = PdfParagraph(listOf(PdfTextRun("Second", style)), spaceAfter = 0f, format = line)
        val measurer = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        fun place(offset: Float, color: PdfColor? = null): List<PositionedElement> {
            val anchor = PdfAnchoredImage.inTableCell(image, offset, 2f).copy(wrap = PdfImageWrap.BOTH)
                .withAnchorAtCellContentTop(true)
            assertTrue(anchor.copy().anchorAtCellContentTop)
            val host = second.copy(anchoredImages = listOf(anchor))
            val table = PdfTable(listOf(160f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(first.withBackground(color), host))))),
                cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null)
            val layout = TableLayouter.measure(table, measurer, 160f, bodyPage = page)
            return mutableListOf<PositionedElement>().also { TableLayouter.slice(layout, 0f, layout.contentEnd, 20f, 45f, it) }
        }
        val model = place(80f)
        val picture = model.filterIsInstance<PositionedImage>().single()
        assertEquals(47f, picture.top, .001f)
        assertEquals(100f, picture.x, .001f)
        assertEquals(listOf("First", "Second"), model.filterIsInstance<PositionedText>().map { it.text })
        val collision = assertThrows(PdfRenderException::class.java) { place(20f) }
        assertEquals("A square-wrapped cell picture intersects printable cell lines", collision.message)
        assertThrows(PdfRenderException::class.java) { place(80f, PdfColor(200, 200, 200)) }
    }

    @Test
    fun `a square cell picture can anchor before its paragraph spacing`() {
        val page = PdfPage(200f, 200f, PdfMargins(20f, 20f, 20f, 20f))
        val image = PdfImage(FoundationLetter.resource("/fixtures/nuaforma-icon-transparent.png"), 20f, 7f)
        val line = PdfParagraphFormat(exactLineHeight = 14f)
        val measure = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        val picture = PdfAnchoredImage.inTableCell(image, 70f, 2f).copy(wrap = PdfImageWrap.BOTH)
            .withAnchorBeforeParagraphSpacing(true)

        fun place(before: Float, anchor: PdfAnchoredImage): List<PositionedElement> {
            val host = PdfParagraph(listOf(PdfTextRun(" ", style)), spaceBefore = before, spaceAfter = 0f, format = line,
                anchoredImages = listOf(anchor))
            val caption = PdfParagraph(listOf(PdfTextRun("Caption", style)), spaceAfter = 0f, format = line)
            val table = PdfTable(listOf(160f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(host, caption))))),
                cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null)
            val layout = TableLayouter.measure(table, measure, 160f, bodyPage = page)
            return mutableListOf<PositionedElement>().also { TableLayouter.slice(layout, 0f, layout.contentEnd, 20f, 45f, it) }
        }

        val unspaced = place(0f, picture)
        val spaced = place(8f, picture)
        val normal = place(8f, picture.withAnchorBeforeParagraphSpacing(false))
        assertEquals(47f, unspaced.filterIsInstance<PositionedImage>().single().top, .001f)
        assertEquals(47f, spaced.filterIsInstance<PositionedImage>().single().top, .001f)
        assertEquals(55f, normal.filterIsInstance<PositionedImage>().single().top, .001f)
        val initialCaption = unspaced.filterIsInstance<PositionedText>().single { it.text == "Caption" }
        val movedCaption = spaced.filterIsInstance<PositionedText>().single { it.text == "Caption" }
        assertEquals(8f, movedCaption.baseline - initialCaption.baseline, .001f)
    }

    @Test
    fun `overwide leading spaces advance one line only for an undecorated left-aligned cell prefix`() {
        val measured = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        val format = PdfParagraphFormat(exactLineHeight = 14f)
        val words = " ".repeat(13) + "Text"
        val plain = PdfParagraph(listOf(PdfTextRun(words, style)), format = format)
        val enabled = plain.withOverwideLeadingSpaceWrapping(true)
        fun layout(paragraph: PdfParagraph): TableLayouter.Measured {
            val row = PdfTableRow(listOf(PdfTableCell(listOf(paragraph))))
            val table = PdfTable(listOf(60f), listOf(row), cellMargins = PdfMargins(0f, 0f, 0f, 0f))
            return TableLayouter.measure(table, measured, 100f)
        }

        val short = enabled.copy(runs = listOf(PdfTextRun("    Text", style)))
        val normalHeight = layout(short).rowCells(0).single().contentHeight
        assertEquals(normalHeight + 14f, layout(enabled).rowCells(0).single().contentHeight, .001f)
        val split = enabled.copy(runs = listOf(PdfTextRun(" ".repeat(13), style), PdfTextRun("Text", style)))
        assertEquals(normalHeight + 14f, layout(split).rowCells(0).single().contentHeight, .001f)
        for (invalid in listOf(
            plain,
            enabled.copy(format = format.copy(alignment = PdfAlignment.RIGHT)),
            enabled.copy(runs = listOf(PdfTextRun(words, style.copy(underline = true)))),
            enabled.copy(runs = listOf(PdfTextRun(words, style.withStrikethrough(true)))),
            enabled.copy(runs = listOf(PdfTextRun(words, style.withBackground(PdfColor(200, 200, 200))))),
            enabled.copy(runs = listOf(PdfTextRun(" ".repeat(13), style), PdfTextRun("Text", style.copy(size = 11f)))),
            enabled.copy(runs = listOf(PdfTextRun(" ".repeat(25) + "Text", style))),
        )) {
            val error = assertThrows(PdfRenderException::class.java) { layout(invalid) }
            assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)
        }
    }

    private fun placeCellPicture(offset: Float, wrap: PdfImageWrap, host: PdfParagraph = blank): PositionedImage {
        val page = PdfPage(200f, 200f, PdfMargins(20f, 20f, 20f, 20f))
        val image = PdfImage(FoundationLetter.resource("/fixtures/nuaforma-icon-transparent.png"), 20f, 12f)
        val anchor = PdfAnchoredImage.inTableCell(image, offset, 2f).copy(wrap = wrap)
        val pictured = host.copy(format = host.format.copy(exactLineHeight = 14f), anchoredImages = listOf(anchor))
        val cell = PdfTableCell(listOf(pictured))
        val row = PdfTableRow(listOf(cell), minimumHeight = 40f)
        val table = PdfTable(listOf(100f), listOf(row), cellMargins = PdfMargins(0f, 0f, 0f, 0f))
        val measurer = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        val layout = TableLayouter.measure(table, measurer, 160f, bodyPage = page)
        val output = mutableListOf<PositionedElement>()
        TableLayouter.slice(layout, 0f, layout.contentEnd, 20f, 45f, output)
        return output.filterIsInstance<PositionedImage>().single()
    }

    @Test
    fun `unwrapped pictures in several cells follow their owning paragraph offsets`() {
        val page = PdfPage(200f, 200f, PdfMargins(20f, 20f, 20f, 20f))
        val image = PdfImage(FoundationLetter.resource("/fixtures/nuaforma-icon-transparent.png"), 20f, 12f)
        val line = PdfParagraph(listOf(PdfTextRun("Cell", style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 14f))
        val first = PdfAnchoredImage.inTableCell(image, 30f, 2f, PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 1))
        val second = PdfAnchoredImage.inTableCell(image, 20f, -4f, PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 2))
        val cells = listOf(PdfTableCell(listOf(line.copy(anchoredImages = listOf(first)), line)),
            PdfTableCell(listOf(line, line.copy(anchoredImages = listOf(second)))))
        val row = PdfTableRow(cells, minimumHeight = 40f)
        val table = PdfTable(listOf(70f, 80f), listOf(row), cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null)
        val measurer = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        val layout = TableLayouter.measure(table, measurer, 160f, bodyPage = page)
        val output = mutableListOf<PositionedElement>()
        TableLayouter.slice(layout, 0f, layout.contentEnd, 20f, 45f, output)
        val pictures = output.filterIsInstance<PositionedImage>()

        assertEquals(listOf(50f to 47f, 110f to 55f), pictures.map { it.x to it.top })
        assertEquals(listOf(first.drawingOrder, second.drawingOrder), pictures.map { it.drawingOrder })
    }

    @Test
    fun `a cell path paints in the foreground without advancing its paragraph`() {
        val page = PdfPage(200f, 200f, PdfMargins(20f, 20f, 20f, 20f))
        val line = PdfParagraph(listOf(PdfTextRun("Cell", style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 14f))
        val path = PdfFillPath(PdfPathPoint(0f, 0f), listOf(PdfFillPathSegment.LineTo(PdfPathPoint(12f, 4f)),
            PdfFillPathSegment.LineTo(PdfPathPoint(0f, 8f))))
        val order = PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 9)
        val shape = PdfCellPath(25f, -3f, 12f, 8f, path, PdfColor(0, 0, 0), null, order)
        val cell = PdfTableCell(listOf(line, line.withCellPaths(listOf(shape))))
        val table = PdfTable(listOf(70f), listOf(PdfTableRow(listOf(cell))), cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null)
        val measurer = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        val layout = TableLayouter.measure(table, measurer, 160f, bodyPage = page)
        val output = mutableListOf<PositionedElement>()
        TableLayouter.slice(layout, 0f, layout.contentEnd, 20f, 45f, output)
        val painted = output.filterIsInstance<PositionedRectangle>().single { it.fillPath != null }

        assertEquals(28f, layout.height)
        assertEquals(45f to 56f, painted.x to painted.top)
        assertEquals(path, painted.fillPath)
        assertEquals(order, painted.drawingOrder)
    }

    @Test
    fun `an unwrapped cell path can cross an intact row on its physical page`() {
        val page = PdfPage(200f, 200f, PdfMargins(20f, 20f, 20f, 20f))
        val line = PdfParagraph(listOf(PdfTextRun("Cell", style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 14f))
        val outline = PdfFillPath(PdfPathPoint(0f, 0f), listOf(PdfFillPathSegment.LineTo(PdfPathPoint(12f, 4f)),
            PdfFillPathSegment.LineTo(PdfPathPoint(0f, 8f))))
        val measurer = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        fun place(offset: Float): PositionedRectangle {
            val shape = PdfCellPath(25f, offset, 12f, 8f, outline, PdfColor(0, 0, 0), null, PdfDrawingOrder(PdfDrawingLayer.FOREGROUND))
            val rows = listOf(PdfTableRow(listOf(PdfTableCell(listOf(line)))),
                PdfTableRow(listOf(PdfTableCell(listOf(line.withCellPaths(listOf(shape)))))))
            val table = PdfTable(listOf(70f), rows, cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null)
            val layout = TableLayouter.measure(table, measurer, 160f, bodyPage = page)
            val output = mutableListOf<PositionedElement>()
            TableLayouter.slice(layout, 0f, layout.contentEnd, 20f, 45f, output)
            return output.filterIsInstance<PositionedRectangle>().single { it.fillPath != null }
        }

        assertEquals(54f, place(-5f).top)
        assertEquals(74f, place(15f).top)
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) { place(-60f) }.code)
    }

    @Test
    fun `omitting a cell paragraph mark keeps the drawing without adding a line`() {
        val page = PdfPage(200f, 200f, PdfMargins(20f, 20f, 20f, 20f))
        val line = PdfParagraph(listOf(PdfTextRun("Cell", style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 14f))
        val outline = PdfFillPath(PdfPathPoint(0f, 0f), listOf(PdfFillPathSegment.LineTo(PdfPathPoint(12f, 4f)),
            PdfFillPathSegment.LineTo(PdfPathPoint(0f, 8f))))
        val shape = PdfCellPath(25f, -5f, 12f, 8f, outline, PdfColor(0, 0, 0), null, PdfDrawingOrder(PdfDrawingLayer.FOREGROUND))
        val mark = line.copy(runs = listOf(PdfTextRun(" ", style))).withCellPaths(listOf(shape))
        val cell = PdfTableCell(listOf(line, mark)).withOmittedTrailingEmptyParagraph(true)
        val table = PdfTable(listOf(70f), listOf(PdfTableRow(listOf(cell))), cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null)
        val measurer = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        val layout = TableLayouter.measure(table, measurer, 160f, bodyPage = page)
        val output = mutableListOf<PositionedElement>()
        TableLayouter.slice(layout, 0f, layout.contentEnd, 20f, 45f, output)

        assertEquals(14f, layout.height)
        assertEquals(54f, output.filterIsInstance<PositionedRectangle>().single { it.fillPath != null }.top)
    }

    @Test
    fun `a narrow omitted first slot retains its own border coordinates`() {
        val layout = narrowMixedBorderLayout()
        val target = mutableListOf<PositionedElement>()
        TableLayouter.slice(layout, 0f, layout.contentEnd, 20f, 35f, target)
        val sides = target.filterIsInstance<PositionedTableBorder>().filterNot { it.horizontal }
        assertTrue(sides.any { it.stroke.lineStyle == PdfLineStyle.SOLID && it.x == 20.5f })
        assertTrue(sides.any { it.stroke.lineStyle == PdfLineStyle.DASHED && it.x == 20f })
        assertTrue(TableLayouter.canContinueBetweenRows(layout, 1))
    }

    @Test
    fun `a split with one spanning cell keeps its independently styled top bottom and side strokes`() {
        val layout = narrowMixedBorderLayout()
        val end = layout.rowCells(1).single().contentHeight
        val firstCut = TableLayouter.cut(layout, 1, 0f, end / 2f)
        assertEquals(.5f, layout.fragmentClosing(1), .001f)
        assertEquals(0f, narrowMixedBorderLayout(bottomBorder = false).fragmentClosing(1), .001f)
        assertTrue(firstCut in .001f..<end)
        for ((from, until) in listOf(0f to firstCut, firstCut to end)) {
            val target = mutableListOf<PositionedElement>()
            TableLayouter.fragment(layout, 1, from, until, 20f, 35f, target)
            val edges = target.filterIsInstance<PositionedTableBorder>()
            assertEquals(listOf(PdfColor(255, 0, 0), PdfColor(0, 0, 255)),
                edges.filter { it.horizontal }.sortedBy { it.top }.map { it.stroke.border.color })
            assertEquals(2, edges.count { !it.horizontal && it.stroke.lineStyle == PdfLineStyle.DASHED })
        }
    }

    private fun narrowMixedBorderLayout(bottomBorder: Boolean = true): TableLayouter.Measured {
        val black = PdfEdgeStroke(PdfBorder(.5f, PdfColor(0, 0, 0)))
        val top = PdfEdgeStroke(PdfBorder(.5f, PdfColor(255, 0, 0)))
        val bottom = PdfEdgeStroke(PdfBorder(.5f, PdfColor(0, 0, 255)))
        val side = PdfEdgeStroke(PdfBorder(.48f, PdfColor(0, 0, 0))).withLineStyle(PdfLineStyle.DASHED)
        val host = text.copy(format = PdfParagraphFormat(exactLineHeight = 14f, widowControl = false))
        val narrow = PdfTableCell(listOf(host), borders = PdfCellBorders(black, black, black, black))
        val full = PdfTableCell(List(8) { host }, columnSpan = 2, borders = PdfCellBorders(top, side, bottom.takeIf { bottomBorder }, side))
        val rows = listOf(PdfTableRow(listOf(narrow)).withOmittedColumns(1, 0), PdfTableRow(listOf(full), allowSplit = true))
        val table = PdfTable(listOf(.5f, 119.5f), rows, border = null)
        val measurer = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        return TableLayouter.measure(table, measurer, 160f)
    }

    @Test
    fun `protected widths can span columns within one physical row`() {
        val preferred = PdfPreferredWidth.points(80f)
        val physical = PdfTableCell(listOf(text), preferredWidth = preferred).withProtectedPreferredWidth(true)
        assertTrue(physical.protectPreferredWidth)
        assertSame(physical, physical.withProtectedPreferredWidth(true))
        assertFalse(physical.withProtectedPreferredWidth(false).protectPreferredWidth)
        for (candidate in listOf(cell, PdfTableCell(listOf(text), preferredWidth = PdfPreferredWidth.percent(60f)),
            PdfTableCell(listOf(text), rowSpan = 2, preferredWidth = preferred))) {
            rejected("Protected cell width requires a positive physical preference within one row") {
                candidate.withProtectedPreferredWidth(true)
            }
        }
        val spanning = PdfTableCell(listOf(text), columnSpan = 2, preferredWidth = preferred).withProtectedPreferredWidth(true)
        assertEquals(2, spanning.columnSpan)
        assertTrue(spanning.protectPreferredWidth)
        val unbroken = cell.withUnbrokenContent(true)
        assertSame(unbroken, unbroken.withUnbrokenContent(true))
        assertEquals(listOf(text), unbroken.printableBlocks)
        assertFalse(unbroken.withUnbrokenContent(false).keepContentUnbroken)
        for (candidate in listOf(PdfTableCell(listOf(text), columnSpan = 2), PdfTableCell(listOf(text), rowSpan = 2),
            PdfTableCell(listOf(table)))) {
            rejected("Unbroken automatic cell content requires unmerged paragraphs") { candidate.withUnbrokenContent(true) }
        }
    }

    @Test
    fun `protected spans preserve ordinary geometry and reject competing minimum widths`() {
        fun paragraph(value: String) = PdfParagraph(listOf(PdfTextRun(value, PdfTextStyle("regular", 10f))),
            format = PdfParagraphFormat(exactLineHeight = 14f))
        val protected = PdfTableCell(listOf(paragraph("MERGED")), columnSpan = 2,
            preferredWidth = PdfPreferredWidth.points(170f)).withProtectedPreferredWidth(true)
        fun render(right: String): ByteArray {
            val lastCell = PdfTableCell(listOf(paragraph(right)))
            val row = PdfTableRow(listOf(protected, lastCell))
            val table = PdfTable(listOf(85f, 85f, 70f), listOf(row),
                widthPolicy = PdfTableWidthPolicy.AUTO_FIT, preferredWidth = PdfPreferredWidth.points(240f))
            val page = PdfPage(612f, 792f, PdfMargins(72f, 72f, 72f, 72f))
            return PdfEngine().render(PdfDocument(page, listOf(table), PdfFlow()), FoundationLetter.fonts())
        }
        org.apache.pdfbox.Loader.loadPDF(render("RIGHT")).use { output ->
            val found = org.apache.pdfbox.text.PDFTextStripper().getText(output)
            assertTrue(found.contains("MERGED") && found.contains("RIGHT"))
        }
        val failure = assertThrows(PdfRenderException::class.java) { render("W".repeat(18)) }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, failure.code)
        assertEquals("Competing column widths exceed the preferred size of a protected merged cell table", failure.message)
    }

    @Test
    fun `vertical continuation borders contain immutable side strokes for every covered row`() {
        val narrow = PdfEdgeStroke(PdfBorder(.5f, PdfColor(0, 0, 0)))
        val wide = PdfEdgeStroke(PdfBorder(1.5f, PdfColor(0, 0, 0)))
        val origin = PdfTableCell(listOf(text), rowSpan = 2, borders = PdfCellBorders(left = narrow, right = narrow))
        val input = mutableListOf(PdfCellBorders(right = wide))
        val merged = origin.withContinuationSideBorders(input)
        input.clear()
        assertEquals(listOf(PdfCellBorders(right = wide)), merged.continuationSideBorders)
        assertEquals(merged.continuationSideBorders, merged.withBlocks(listOf(blank)).continuationSideBorders)
        assertSame(merged, merged.withContinuationSideBorders(listOf(PdfCellBorders(right = wide))))
        assertTrue(merged.withContinuationSideBorders(emptyList()).continuationSideBorders.isEmpty())
        assertTrue(origin.continuationSideBorders.isEmpty())
        for (invalid in listOf(listOf(PdfCellBorders(top = narrow)), listOf(PdfCellBorders(), PdfCellBorders()))) {
            rejected("Continuation borders require left and right edges for each following row") {
                origin.withContinuationSideBorders(invalid)
            }
        }
    }

    @Test
    fun `omitted cell marks must contain only unstyled unlinked spaces`() {
        val cellWithMark = PdfTableCell(listOf(text, blank)).withOmittedTrailingEmptyParagraph(true)
        assertSame(cellWithMark, cellWithMark.withOmittedTrailingEmptyParagraph(true))
        assertEquals(listOf(text), cellWithMark.printableBlocks)
        assertEquals(listOf(text, blank), cellWithMark.withOmittedTrailingEmptyParagraph(false).printableBlocks)
        for (block in listOf(table, text, PdfParagraph(listOf(PdfTab(style))),
            PdfParagraph(listOf(PdfTextRun(" ", style.withBackground(PdfColor(1, 2, 3))))),
            PdfParagraph(listOf(PdfTextRun(" ", style.copy(underline = true)))),
            PdfParagraph(listOf(PdfTextRun(" ", style.withStrikethrough(true)))),
            blank.withBackground(PdfColor(1, 2, 3)), blank.copy(format = PdfParagraphFormat(pageBreakBefore = true)))) {
            rejected("Only a plain trailing empty table paragraph can be omitted") {
                PdfTableCell(listOf(text, block)).withOmittedTrailingEmptyParagraph(true)
            }
        }
    }

    @Test
    fun `row continuation and omitted columns preserve the physical grid constraints`() {
        assertSame(row, row.withOmittedColumns(0, 0))
        val omitted = row.withOmittedColumns(1, 2)
        assertEquals(1, omitted.omittedLeadingColumns)
        assertEquals(2, omitted.omittedTrailingColumns)
        for ((left, right) in listOf(-1 to 0, 16 to 0, 0 to -1, 0 to 16, 8 to 8)) {
            rejected("Invalid omitted table-column count") { row.withOmittedColumns(left, right) }
        }
        val empty = PdfTableRow(emptyList())
        for (width in listOf(Float.NaN, -1f, 7f)) {
            rejected("Invalid merged continuation border") { empty.withMergedCellContinuation(blank, width) }
        }
        rejected("Invalid merged continuation border") { empty.withMergedCellContinuation(null, 1f) }
        for (candidate in listOf(row, PdfTableRow(emptyList(), allowSplit = true))) {
            rejected("A merged row continuation must be blank and owned by its origin cell") {
                candidate.withMergedCellContinuation(blank, 0f)
            }
        }
        for (mark in listOf(text, PdfParagraph(listOf(PdfTab(style))), blank.withBackground(PdfColor(1, 2, 3)),
            blank.withEndDestinations(listOf(PdfDestination("mark"))))) {
            rejected("A merged row continuation must be blank and owned by its origin cell") {
                empty.withMergedCellContinuation(mark, 0f)
            }
        }
        val clearance = empty.withMergedCellContinuation(blank, 6f)
        val spanning = PdfTableRow(listOf(PdfTableCell(listOf(text), rowSpan = 2)))
        assertEquals(6f, PdfTable(listOf(100f), listOf(spanning, clearance)).rows.last().continuationTopBorder)
        for (widths in listOf(listOf(100f, 100f), listOf(100f))) {
            rejected("A measured vertical continuation requires one top-aligned cell spanning two rows") {
                PdfTable(widths, listOf(row, clearance))
            }
        }
    }

    @Test
    fun `text-relative positioning retains the fixed left-aligned model`() {
        assertSame(table, table.withTextRelativeTopOffset(null))
        val positioned = table.withTextRelativeTopOffset(12f)
        assertEquals(12f, positioned.textRelativeTopOffset)
        assertSame(positioned, positioned.withTextRelativeTopOffset(12f))
        for (height in listOf(Float.NaN, -4.05f, 14_401f)) {
            rejected("Invalid text-relative table position") { table.withTextRelativeTopOffset(height) }
        }
        rejected("Invalid text-relative table position") { table.withTextRelativeTopOffset(-1f, reserveFlowSpace = true) }
        rejected("Invalid text-relative table position") { positioned.withAlignment(PdfTableAlignment.CENTER) }
        rejected("Invalid text-relative table position") {
            PdfTable(listOf(100f), listOf(row), widthPolicy = PdfTableWidthPolicy.AUTO_FIT).withTextRelativeTopOffset(0f)
        }
    }
    @Test
    fun `compound table strokes retain ordered ink bands and physical clearance`() {
        val stroke = PdfEdgeStroke(PdfBorder(4.5f, PdfColor(30, 70, 110)), 14L)
        val first = stroke.withLineStyle(PdfLineStyle.THIN_THICK_SMALL_GAP)
        val last = stroke.withLineStyle(PdfLineStyle.THICK_THIN_SMALL_GAP)
        assertEquals(first, first.copy())
        assertEquals(14L, first.component2())
        for ((horizontal, edge) in listOf(false to first, true to last)) {
            val positioned = PositionedTableBorder(20f, 22f, 40f, horizontal, edge, Any())
            val actual = TableBorderLayouter.paintElements(listOf(positioned), 100f, 100f).filterIsInstance<PositionedRectangle>()
            if (horizontal) {
                assertEquals(listOf(.75f, 3f), actual.map { it.height })
                assertEquals(listOf(22f, 23.5f), actual.map { it.top })
            } else {
                assertEquals(listOf(3f, .75f), actual.map { it.width })
                assertEquals(listOf(17.75f, 21.5f), actual.map { it.x })
            }
        }
    }

}
