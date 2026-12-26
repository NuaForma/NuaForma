package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PdfAutoTableWidthsTest {
    private val measurer = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }

    private fun paragraph(text: String) = PdfParagraph(listOf(PdfTextRun(text, PdfTextStyle("regular", 10f))),
        format = PdfParagraphFormat(exactLineHeight = 14f))

    private fun cell(text: String, preference: PdfPreferredWidth? = null, span: Int = 1) =
        PdfTableCell(listOf(paragraph(text)), columnSpan = span, preferredWidth = preference)

    private fun table(cells: List<PdfTableCell>, preference: PdfPreferredWidth? = null, columns: Int = cells.sumOf { it.columnSpan }) =
        PdfTable(List(columns) { 0f }, listOf(PdfTableRow(cells)), widthPolicy = PdfTableWidthPolicy.AUTO_FIT, preferredWidth = preference)

    @Test
    fun `table percentages use available content width and cell percentages use the resulting table width`() {
        val source = table(listOf(cell("A", PdfPreferredWidth.percent(25f)), cell("B", PdfPreferredWidth.percent(75f))), PdfPreferredWidth.percent(80f))
        val widths = TableWidthResolver.resolve(source, measurer, 400f).columnWidths
        assertEquals(320f, widths.sum(), .01f)
        assertEquals(80f, widths[0], .01f)
        assertEquals(240f, widths[1], .01f)
        val smaller = TableWidthResolver.resolve(source, measurer, 250f).columnWidths
        assertEquals(200f, smaller.sum(), .01f)
        assertEquals(50f, smaller[0], .01f)
        assertEquals(listOf(0f, 0f), source.columnWidths)
    }

    @Test
    fun `outlined percentage cells and a full span can use new column widths`() {
        val color = PdfColor(255, 255, 255)
        val thin = PdfEdgeStroke(PdfBorder(1f, color))
        val thick = PdfEdgeStroke(PdfBorder(3f, color))
        fun outlined(label: String, percentage: Float, span: Int = 1) = PdfTableCell(
            listOf(paragraph(label)), columnSpan = span, preferredWidth = PdfPreferredWidth.percent(percentage),
            borders = PdfCellBorders(top = thin, right = thin.copy(priority = 1), bottom = thick, left = thin),
        )
        val source = PdfTable(listOf(90f, 109f), listOf(
            PdfTableRow(listOf(outlined("First", 30f), outlined("Second", 70f))),
            PdfTableRow(listOf(outlined("Full row", 100f, 2))),
        ), border = null, repeatedHeaderRows = 1, widthPolicy = PdfTableWidthPolicy.AUTO_FIT,
            preferredWidth = PdfPreferredWidth.points(200f))

        val measured = TableLayouter.measure(source, measurer, 200f)

        assertEquals(60f, measured.table.columnWidths.first(), .01f)
        assertEquals(140f, measured.table.columnWidths.last(), .01f)
        assertEquals(2, measured.table.rows.last().cells.single().columnSpan)
        assertEquals(thick, measured.table.rows.last().cells.single().borders?.bottom)
        assertTrue(TableLayouter.canFragmentRow(measured, 1))
    }

    @Test
    fun `preferred physical widths wrap breakable content instead of overflowing the page`() {
        val source = table(listOf(cell("alpha beta gamma delta epsilon", PdfPreferredWidth.points(240f)), cell("END", PdfPreferredWidth.points(120f))))
        val measured = TableLayouter.measure(source, measurer, 150f)
        assertEquals(150f, measured.table.columnWidths.sum(), .01f)
        assertTrue(measured.cells.first().pieces.size > 1)
        assertTrue(measured.table.columnWidths.all { it > 12f })
    }

    @Test
    fun `a saved full-width cell measures its square-wrapped picture without changing column widths`() {
        val width = PdfPreferredWidth.points(240f)
        val image = PdfImage(FoundationLetter.resource("/fixtures/nuaforma-icon-transparent.png"), 45f, 20f)
        val picture = PdfAnchoredImage.inTableCell(image, 150f, 5f).copy(wrap = PdfImageWrap.BOTH)
        fun source(anchor: PdfAnchoredImage?, preferred: PdfPreferredWidth = width): PdfTable {
            val host = paragraph(" ").copy(anchoredImages = listOfNotNull(anchor)).withBackground(PdfColor(237, 241, 252))
            return PdfTable(listOf(100f, 140f), listOf(
                PdfTableRow(listOf(PdfTableCell(listOf(host), columnSpan = 2, preferredWidth = preferred))),
                PdfTableRow(listOf(cell("One", PdfPreferredWidth.points(100f)), cell("Two", PdfPreferredWidth.points(140f)))),
            ), widthPolicy = PdfTableWidthPolicy.AUTO_FIT, preferredWidth = width)
        }
        assertEquals(listOf(100f, 140f), TableWidthResolver.resolve(source(picture), measurer, 300f).columnWidths)
        assertEquals(240f, TableWidthResolver.resolve(source(null), measurer, 300f).columnWidths.sum(), .001f)
        assertThrows(PdfRenderException::class.java) {
            TableWidthResolver.resolve(source(picture, PdfPreferredWidth.points(200f)), measurer, 300f)
        }
    }

    @Test
    fun `automatic tabs measure wrapping and continuation lines independently`() {
        val style = PdfTextStyle("regular", 10f)
        val format = PdfParagraphFormat(leftIndent = 20f, firstLineIndent = -20f, exactLineHeight = 14f)
        val tabbed = listOf(PdfTextRun("A", style), PdfTab(style), PdfTextRun("one two three", style))
        val singleField = PageLayouter.intrinsicWidths(PdfParagraph(tabbed, format = format), measurer)
        assertEquals(45f, singleField.minimum)
        assertEquals(85f, singleField.maximum)

        val continued = tabbed + listOf(PdfLineBreak(style), PdfTextRun("continuation continued tail", style))
        val twoLines = PageLayouter.intrinsicWidths(PdfParagraph(continued, format = format), measurer)
        assertEquals(80f, twoLines.minimum)
        assertEquals(155f, twoLines.maximum)

        val consecutive = tabbed.take(2) + PdfTab(style) + tabbed.last()
        val justified = format.copy(alignment = PdfAlignment.JUSTIFY)
        val twoTabs = PageLayouter.intrinsicWidths(PdfParagraph(consecutive, format = justified), measurer)
        assertEquals(51f, twoTabs.minimum)
        assertEquals(101f, twoTabs.maximum)
        val shaded = consecutive.map { if (it is PdfTab) PdfTab(style.withBackground(PdfColor(219, 229, 241))) else it }
        assertEquals(twoTabs, PageLayouter.intrinsicWidths(PdfParagraph(shaded, format = justified), measurer))
    }

    @Test
    fun `automatic widths measure fields after leading tabs and blank prefixes`() {
        val style = PdfTextStyle("regular", 10f)
        val shaded = PdfTab(style.withBackground(PdfColor(219, 229, 241)))
        val field = listOf(shaded, shaded, PdfTextRun("AB CD", style))
        val format = PdfParagraphFormat(exactLineHeight = 14f, tabs = PdfTabSettings(defaultInterval = 24f))
        for ((prefix, start) in listOf("" to 48f, " " to 48f, "      " to 72f)) {
            val runs = if (prefix.isEmpty()) field else listOf(PdfTextRun(prefix, style)) + field
            val sizes = PageLayouter.intrinsicWidths(PdfParagraph(runs, format = format), measurer)
            assertEquals(start + 10f, sizes.minimum)
            assertEquals(start + 25f, sizes.maximum)
        }
    }

    @Test
    fun `blank default tabs contribute intrinsic width only through the last shaded advance`() {
        val normal = PdfTab(PdfTextStyle("regular", 10f))
        val shaded = PdfTab(normal.style.withBackground(PdfColor(219, 229, 241)))
        val format = PdfParagraphFormat(exactLineHeight = 14f, alignment = PdfAlignment.JUSTIFY,
            tabs = PdfTabSettings(defaultInterval = 24f))
        for ((tabs, width) in listOf(listOf(normal, normal) to 0f, listOf(shaded, normal) to 24f,
            listOf(normal, shaded, normal) to 48f, listOf(shaded, shaded, shaded) to 72f)) {
            val result = PageLayouter.intrinsicWidths(PdfParagraph(tabs, format = format), measurer)
            assertEquals(width, result.minimum)
            assertEquals(width, result.maximum)
        }
        val hanging = format.copy(leftIndent = 20f, firstLineIndent = -20f)
        assertEquals(20f, PageLayouter.intrinsicWidths(PdfParagraph(listOf(shaded), format = hanging), measurer).maximum)
        assertEquals(24f, PageLayouter.intrinsicWidths(PdfParagraph(listOf(normal, shaded), format = hanging), measurer).maximum)
    }

    @Test
    fun `a blank cell can reserve a single explicit left tab stop without drawing a leader`() {
        val tab = PdfTab(PdfTextStyle("regular", 10f))
        val format = PdfParagraphFormat(exactLineHeight = 14f)
        fun source(stop: PdfTabStop) = PdfParagraph(listOf(tab), format = format.copy(tabs = PdfTabSettings(listOf(stop))))

        val stop = PdfTabStop(48.4f, PdfTabAlignment.LEFT)
        val widths = PageLayouter.intrinsicWidths(source(stop), measurer)
        assertEquals(48.4f, widths.minimum)
        assertEquals(48.4f, widths.maximum)
        val justified = source(stop).copy(format = source(stop).format.copy(alignment = PdfAlignment.JUSTIFY))
        assertEquals(widths, PageLayouter.intrinsicWidths(justified, measurer))
        val cells = listOf(cell("AB"), PdfTableCell(listOf(source(stop))))
        val source = table(cells)
        assertEquals(48.4f + source.cellMargins.left + source.cellMargins.right,
            TableWidthResolver.resolve(source, measurer, 150f).columnWidths.last(), .01f)
        assertThrows(PdfRenderException::class.java) {
            PageLayouter.intrinsicWidths(source(PdfTabStop(48.4f, PdfTabAlignment.LEFT, PdfTabLeader.DOT)), measurer)
        }
    }

    @Test
    fun `optional hyphens reduce minimum automatic cell widths without changing the unbroken width`() {
        val source = table(listOf(cell("\u00ADsection\u00ADbreak\u00ADworks\u00AD", PdfPreferredWidth.points(54f)),
            cell("DONE", PdfPreferredWidth.points(44f))))
        val measured = TableLayouter.measure(source, measurer, 98f)
        val lines = measured.cells.first().pieces.map { piece ->
            DocumentLayouter.texts(piece.elements).joinToString("") { it.text }
        }
        assertEquals(listOf("section-", "break-", "works"), lines)
        val intrinsic = PageLayouter.intrinsicWidths(paragraph("section\u00ADbreak\u00ADworks"), measurer)
        assertEquals(40f, intrinsic.minimum)
        assertEquals(85f, intrinsic.maximum)
    }

    @Test
    fun `protected physical preferences yield only after other cells reach their minimum`() {
        val first = cell("FIRST", PdfPreferredWidth.points(180f)).withProtectedPreferredWidth(true)
        val second = cell("SECOND", PdfPreferredWidth.points(160f))
        val preferred = table(listOf(first, second), PdfPreferredWidth.points(290f))
        val constrained = TableWidthResolver.resolve(preferred, measurer, 400f).columnWidths
        assertEquals(180f, constrained.first(), .01f)
        assertEquals(110f, constrained.last(), .01f)
        val tight = table(listOf(first, second), PdfPreferredWidth.points(160f))
        val expanded = TableWidthResolver.resolve(tight, measurer, 400f).columnWidths
        assertEquals(180f, expanded.first(), .01f)
        assertEquals(42f, expanded.last(), .01f)
        val bounded = TableWidthResolver.resolve(tight, measurer, 190f).columnWidths
        assertEquals(148f, bounded.first(), .01f)
        assertEquals(42f, bounded.last(), .01f)
    }

    @Test
    fun `width protection accepts horizontal spans with a positive physical preference`() {
        val merged = cell("A", PdfPreferredWidth.points(60f), span = 2).withProtectedPreferredWidth(true)
        val neighbor = cell("B", PdfPreferredWidth.points(80f))
        val room = table(listOf(merged, neighbor), PdfPreferredWidth.points(140f))
        val widths = TableWidthResolver.resolve(room, measurer, 200f).columnWidths
        assertEquals(60f, widths.take(2).sum(), .01f)
        assertEquals(80f, widths.last(), .01f)
        val tooTight = table(listOf(merged, neighbor), PdfPreferredWidth.points(50f))
        val conflict = assertThrows(PdfRenderException::class.java) { TableWidthResolver.resolve(tooTight, measurer, 200f) }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, conflict.code)
        assertEquals("Competing column widths exceed the preferred size of a protected merged cell table", conflict.message)
        for (invalid in listOf(cell("A"), cell("A", PdfPreferredWidth.percent(50f)),
            cell("A", PdfPreferredWidth.points(0f)),
            PdfTableCell(listOf(paragraph("A")), rowSpan = 2, preferredWidth = PdfPreferredWidth.points(60f)))) {
            assertThrows(IllegalArgumentException::class.java) { invalid.withProtectedPreferredWidth(true) }
        }
    }

    @Test
    fun `protected overlapping preferences may reuse a matching grid that extends into the margin`() {
        fun protectedCell(text: String, width: Float, columns: Int = 1) =
            cell(text, PdfPreferredWidth.points(width), columns).withProtectedPreferredWidth(true)

        val columns = listOf(80f, 50f, 40f)
        val merged = PdfTableRow(listOf(protectedCell("A", 80f), protectedCell("Wide", 90f, 2)))
        fun source(secondWidth: Float) = PdfTable(columns, listOf(merged,
            PdfTableRow(listOf(protectedCell("B", 80f), protectedCell("C", secondWidth), protectedCell("D", 40f)))),
            leftIndent = -10f, widthPolicy = PdfTableWidthPolicy.AUTO_FIT, preferredWidth = PdfPreferredWidth.points(170f))

        assertEquals(columns, TableWidthResolver.resolve(source(50f).withRightOverflow(20f), measurer, 140f).columnWidths)
        for (rejected in listOf(source(50f), source(54f).withRightOverflow(20f))) {
            val problem = assertThrows(PdfRenderException::class.java) { TableWidthResolver.resolve(rejected, measurer, 140f) }
            assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, problem.code)
        }
    }

    @Test
    fun `merged cell text constrains the shared columns without changing the grid`() {
        val source = PdfTable(listOf(0f, 0f), listOf(PdfTableRow(listOf(cell("A"), cell("B"))),
            PdfTableRow(listOf(cell("LONGWORD", span = 2)))), widthPolicy = PdfTableWidthPolicy.AUTO_FIT)
        val result = TableLayouter.measure(source, measurer, 150f)
        assertTrue(result.table.columnWidths.sum() >= 52f)
        assertEquals(3, result.cells.size)
        assertEquals(1, result.cells.last().pieces.size)
    }

    @Test
    fun `unbreakable content and nested fixed tables retain explicit overflow`() {
        val long = table(listOf(cell("X".repeat(50))))
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) {
            TableLayouter.measure(long, measurer, 100f)
        }.code)
        val nested = PdfTable(listOf(200f), listOf(PdfTableRow(listOf(cell("NESTED")))))
        val outer = PdfTable(listOf(0f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(nested))))), widthPolicy = PdfTableWidthPolicy.AUTO_FIT)
        assertThrows(PdfRenderException::class.java) { TableLayouter.measure(outer, measurer, 150f) }
    }

    @Test
    fun `immutable document transformations retain both preferences`() {
        val source = table(listOf(cell("A", PdfPreferredWidth.points(70f)).withProtectedPreferredWidth(true), cell("B")), PdfPreferredWidth.percent(60f))
        val page = PdfPage(300f, 300f, PdfMargins(30f, 30f, 30f, 30f))
        val result = DocumentTransforms.normalized(PdfDocument(page, listOf(source), PdfFlow())).blocks.single() as PdfTable
        assertEquals(source.preferredWidth, result.preferredWidth)
        assertEquals(source.rows[0].cells[0].preferredWidth, result.rows[0].cells[0].preferredWidth)
        assertTrue(result.rows[0].cells[0].protectPreferredWidth)
        assertEquals(PdfTableWidthPolicy.AUTO_FIT, result.widthPolicy)
    }

    @Test
    fun `nested automatic percentages use parent cell content width`() {
        val child = table(listOf(cell("CHILD")), PdfPreferredWidth.percent(80f))
        val parent = PdfTable(listOf(200f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(child))))))
        val layout = TableLayouter.measure(parent, measurer, 240f)
        val frame = layout.cells.single().pieces.single().elements.filterIsInstance<PositionedRectangle>().single()
        assertEquals((200f - 12f) * .8f, frame.width, .01f)
    }

    @Test
    fun `very long breakable text wraps and is not treated as an oversized unbreakable string`() {
        val source = table(listOf(cell("word ".repeat(800))))
        val result = TableLayouter.measure(source, measurer, 120f)
        assertEquals(120f, result.table.columnWidths.sum(), .01f)
        assertTrue(result.cells.single().pieces.size > 100)
    }

    @Test
    fun `one immutable table resolves independently for simultaneous containing widths`() {
        val source = table(listOf(cell("A", PdfPreferredWidth.percent(25f)), cell("B", PdfPreferredWidth.percent(75f))), PdfPreferredWidth.percent(80f))
        val pool = Executors.newFixedThreadPool(3)
        try {
            val widths = listOf(200f, 300f, 400f, 250f, 350f, 450f)
            val jobs = widths.map { width -> pool.submit<List<Float>> { TableWidthResolver.resolve(source, measurer, width).columnWidths } }
            for ((index, job) in jobs.withIndex()) {
                val actual = job.get(30, TimeUnit.SECONDS)
                assertEquals(widths[index] * .8f, actual.sum(), .01f)
                assertEquals(widths[index] * .2f, actual.first(), .01f)
            }
            assertEquals(listOf(0f, 0f), source.columnWidths)
        } finally {
            pool.shutdownNow()
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        }
    }

    @Test
    fun `actual PDF output retains wrapped text in body and percentage header table`() {
        val content = table(listOf(cell("A sequence of short words that wraps in a narrow column", PdfPreferredWidth.percent(60f)), cell("FINAL", PdfPreferredWidth.percent(40f))), PdfPreferredWidth.percent(100f))
        val header = table(listOf(cell("HEADER_LEFT", PdfPreferredWidth.percent(50f)), cell("HEADER_RIGHT", PdfPreferredWidth.percent(50f))), PdfPreferredWidth.percent(80f))
        val document = PdfDocument(PdfPage(300f, 400f, PdfMargins(100f, 30f, 30f, 30f)), listOf(content),
            PdfFlow(header = PdfPageBand(10f, 70f, listOf(header))))
        Loader.loadPDF(PdfEngine().render(document, FoundationLetter.fonts())).use { pdf ->
            val text = PDFTextStripper().getText(pdf).replace(Regex("\\s+"), " ")
            for (value in listOf("HEADER_LEFT", "HEADER_RIGHT", "A sequence of short words that wraps in a narrow column", "FINAL")) assertTrue(text.contains(value), text)
            assertEquals(1, pdf.numberOfPages)
            assertTrue(pdf.getPage(0).resources.fontNames.all { pdf.getPage(0).resources.getFont(it).isEmbedded })
        }
    }

    @Test
    fun `invalid preference values reject and zero preferences remain bounded`() {
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, -1f)) {
            assertThrows(IllegalArgumentException::class.java) { PdfPreferredWidth.points(value) }
            assertThrows(IllegalArgumentException::class.java) { PdfPreferredWidth.percent(value) }
        }
        assertThrows(IllegalArgumentException::class.java) { PdfPreferredWidth.percent(101f) }
        assertThrows(IllegalArgumentException::class.java) { PdfPreferredWidth.points(14_401f) }
        assertEquals(PdfPreferredWidth.percent(0f), PdfPreferredWidth.percent(-0f))
        val widths = TableWidthResolver.resolve(table(listOf(cell(" ", PdfPreferredWidth.points(0f)))), measurer, 100f).columnWidths
        assertTrue(widths.single() > 12f)
    }

}
