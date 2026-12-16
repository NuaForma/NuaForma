package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PdfLayoutOverflowDiagnosticsTest {
    private val style = PdfTextStyle("test", 10f)
    private val page = PdfPage(100f, 100f, PdfMargins(10f, 10f, 10f, 10f))
    private val measurer = TextMeasurer { text, _ -> TextMetrics(text.length * 10f, 8f, 2f) }

    private fun paragraph(text: String = "a", format: PdfParagraphFormat = PdfParagraphFormat(exactLineHeight = 10f),
        label: PdfListLabel? = null) = PdfParagraph(listOf(PdfTextRun(text, style)), 0f, 0f, format, label)

    private fun layout(vararg blocks: PdfBlock) = PageLayouter.layout(PdfDocument(page, blocks.toList()), measurer)

    private fun failure(reason: String, required: Float, available: Float, unit: String = "pt", action: () -> Any?) {
        val error = assertThrows(PdfRenderException::class.java) { action() }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)
        assertEquals("$reason; required=$required $unit; available=$available $unit", error.message)
    }

    @Test
    fun `images page breaks and list markers identify the exact failing boundary`() {
        failure("Image exceeds area width", 81f, 80f) { layout(PdfImage(ByteArray(24), 81f, 1f)) }
        failure("Image exceeds remaining area height", 81f, 80f) { layout(PdfImage(ByteArray(24), 1f, 81f)) }
        failure("Page break requires another layout area", 2f, 1f, "areas") {
            layout(paragraph(), paragraph(format = PdfParagraphFormat(pageBreakBefore = true)))
        }
        val label = PdfListLabel(PdfListValue("list", 0, 1, "1"), style, PdfAlignment.RIGHT)
        failure("List marker exceeds left boundary", 10f, 0f) { layout(paragraph(label = label)) }
        failure("List marker exceeds right boundary", 85f, 80f) {
            layout(paragraph(format = PdfParagraphFormat(leftIndent = 75f), label = label.copy(alignment = PdfAlignment.LEFT)))
        }
    }

    @Test
    fun `line geometry distinguishes width height ascent descent and border spacing`() {
        failure("Line start leaves no content width", 0f, 0f) {
            PageLayouter.layout(PdfDocument(page, listOf(paragraph())), measurer, { ParagraphLineArea(0f, 0f) })
        }
        failure("Paragraph indents leave no content width", 90f, 80f) {
            layout(paragraph(format = PdfParagraphFormat(leftIndent = 50f, rightIndent = 40f, firstLineIndent = -50f)))
        }
        failure("Line box exceeds remaining area height", 81f, 80f) { layout(paragraph(format = PdfParagraphFormat(exactLineHeight = 81f))) }
        failure("Line ascent exceeds space above baseline", 8f, 4f) { layout(paragraph(format = PdfParagraphFormat(exactLineHeight = 5f))) }
        failure("Line descent exceeds space below baseline", 20f, 16f) {
            PageLayouter.layout(PdfDocument(page, listOf(paragraph(format = PdfParagraphFormat(exactLineHeight = 80f)))),
                TextMeasurer { text, _ -> TextMetrics(text.length * 10f, 8f, 20f) })
        }
        failure("Paragraph border spacing exceeds remaining height", 2f, 0f) {
            layout(PdfParagraph(listOf(PdfTextRun("a", style)), 0f, 0f, PdfParagraphFormat(exactLineHeight = 80f),
                borders = PdfParagraphBorders(bottom = PdfParagraphEdge(PdfLineStroke(), 1f))))
        }
    }

    @Test
    fun `tabs clamp backwards alignment and distinguish start from payload overflow`() {

        fun tab(text: String, position: Float, alignment: PdfTabAlignment, prefix: String = ""): PdfParagraph =
            PdfParagraph(listOfNotNull(prefix.takeIf { it.isNotEmpty() }?.let { PdfTextRun(it, style) }) + PdfTab(style) + PdfTextRun(text, style),
                0f, 0f, PdfParagraphFormat(exactLineHeight = 10f, tabs = PdfTabSettings(listOf(PdfTabStop(position, alignment)))))

        assertDoesNotThrow { layout(tab("aa", 11f, PdfTabAlignment.RIGHT, "a")) }
        failure("Tab start exceeds line boundary", 81f, 80f) { layout(tab("a", 81f, PdfTabAlignment.LEFT)) }
        assertDoesNotThrow { layout(tab("aa", 75f, PdfTabAlignment.CENTER)) }
        failure("Aligned tab content exceeds line boundary", 90f, 80f) { layout(tab("a".repeat(9), 40f, PdfTabAlignment.CENTER)) }
    }

    @Test
    fun `words and whitespace preserve the actual available width after wrapping`() {
        failure("Word and leading spaces exceed line width", 90f, 80f) { layout(paragraph("aaaaaaaaa")) }
        failure("Word width exceeds line width", 70f, 60f) {
            layout(paragraph("aaaaaa aaaaaaa", PdfParagraphFormat(leftIndent = 20f, firstLineIndent = -20f, exactLineHeight = 10f)))
        }
        failure("Whitespace exceeds line width", 90f, 80f) { layout(paragraph(" ".repeat(9))) }
        assertDoesNotThrow { layout(paragraph("a".repeat(8), PdfParagraphFormat(exactLineHeight = 80f))) }
    }

    @Test
    fun `justified body items retain their hanging marker and the following text indent`() {
        val label = PdfListLabel(PdfListValue("list", 0, 1, "1."), style, PdfAlignment.LEFT, PdfListSuffix.TAB)
        val format = PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY, leftIndent = 25f, firstLineIndent = -32f,
            exactLineHeight = 10f)
        val item = paragraph("aa bb cc dd", format, label)
        val flow = DocumentLayouter.plain(PdfDocument(page, listOf(item), PdfFlow()), measurer, PdfRenderControl())
        val text = flow.pages.single().elements.filterIsInstance<PositionedText>()
        assertEquals(3f, text.single { it.text == "1." }.x, .002f)
        assertEquals(35f, text.single { it.text == "aa" }.x, .002f)
    }

    @Test
    fun `centered and right aligned cell list markers may occupy verified padding`() {
        val label = PdfListLabel(PdfListValue("list", 0, 1, "1."), style, PdfAlignment.CENTER, PdfListSuffix.TAB)
        val format = PdfParagraphFormat(leftIndent = 25f, firstLineIndent = -25f, exactLineHeight = 10f)

        fun cell(marker: PdfListLabel, padding: Float): PdfTable = PdfTable(
            listOf(70f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(paragraph("a", format, marker)))))),
            cellMargins = PdfMargins(0f, 0f, 0f, padding), border = PdfBorder(.5f, PdfColor(0, 0, 0)),
        )

        for ((marker, padding, overlap) in listOf(
            Triple(label, 11f, 10f),
            Triple(label.copy(alignment = PdfAlignment.RIGHT), 21f, 20f),
        )) {
            val result = DocumentLayouter.plain(PdfDocument(page, listOf(cell(marker, padding)), PdfFlow()), measurer, PdfRenderControl())
            val text = result.pages.single().elements.filterIsInstance<PositionedText>()
            assertEquals(10f + padding - overlap, text.single { it.text == "1." }.x, .002f)
            assertEquals(10f + padding + 25f, text.single { it.text == "a" }.x, .002f)
        }

        failure("List marker exceeds left boundary", 10f, 8.75f) {
            TableLayouter.measure(cell(label, 9f), measurer, 80f)
        }
        failure("List marker exceeds left boundary", 10f, 10.75f) {
            TableLayouter.measure(cell(label.copy(tabStop = 28f), 11f), measurer, 80f)
        }

        val thin = PdfEdgeStroke(PdfBorder(.5f, PdfColor(0, 0, 0)))
        val thick = PdfEdgeStroke(PdfBorder(2f, PdfColor(0, 0, 0)), priority = 1)
        val neighbor = PdfTableCell(listOf(paragraph("b")), borders = PdfCellBorders(right = thick))
        val numbered = PdfTableCell(listOf(paragraph("a", format, label)), borders = PdfCellBorders(left = thin))
        val adjacent = PdfTable(listOf(30f, 50f), listOf(PdfTableRow(listOf(neighbor, numbered))),
            cellMargins = PdfMargins(0f, 0f, 0f, 10.5f))
        failure("List marker exceeds left boundary", 10f, 9.5f) {
            TableLayouter.measure(adjacent, measurer, 80f)
        }
    }

    @Test
    fun `tables report which edge exceeds the available geometry`() {
        fun table(width: Float, indent: Float = 0f, border: PdfBorder? = null) =
            PdfTable(listOf(width), listOf(PdfTableRow(listOf(PdfTableCell(listOf(paragraph()))))),
                border = border, leftIndent = indent)

        failure("Table exceeds its physical left boundary", 12f, 10f) {
            TableLayouter.checkWidth(table(50f, -12f), 80f, 10f, 90f)
        }
        failure("Table exceeds its containing width", 81f, 80f) {
            TableLayouter.checkWidth(table(81f), 80f, 10f, 90f)
        }
        failure("Table exceeds its physical right boundary", 90.5f, 90f) {
            val stroked = table(90f, border = PdfBorder(1f, PdfColor(0, 0, 0))).withRightOverflow(10f)
            TableLayouter.checkWidth(stroked, 80f, 10f, 90f)
        }
    }

    @Test
    fun `a fixed page band preserves text alignment while clipping a narrow right overhang`() {
        val largePage = PdfPage(160f, 200f, PdfMargins(40f, 10f, 20f, 10f))
        val sky = PdfColor(130, 190, 230)
        val top = PdfEdgeStroke(PdfBorder(.5f, PdfColor(0, 0, 0)))
        fun table(
            rightWidth: Float, side: PdfEdgeStroke? = null, caption: String = "end", navigation: PdfTextNavigation? = null,
        ): PdfTable {
            val left = PdfTableCell(listOf(paragraph("start")), borders = PdfCellBorders(top = top))
            val rightText = paragraph(caption, PdfParagraphFormat(exactLineHeight = 10f, alignment = PdfAlignment.RIGHT))
                .copy(runs = listOf(PdfTextRun(caption, style, navigation)))
            val right = PdfTableCell(listOf(rightText), background = sky, borders = PdfCellBorders(top = top, right = side))
            return PdfTable(listOf(60f, rightWidth), listOf(PdfTableRow(listOf(left, right))),
                cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null, leftIndent = -9.5f).withRightOverflow(60f)
        }
        fun band(grid: PdfTable) = FlowLayouter.bandContent(PdfPageBand(0f, 40f, listOf(grid)), largePage,
            number = 1, totalPages = 1, sequencePages = 1, measurer = measurer).first
        val anchor = PdfTextNavigation(destinations = listOf(PdfDestination("headerNote")))
        val elements = band(table(110f, navigation = anchor))
        val text = elements.filterIsInstance<PositionedText>().single { it.text == "end" }
        assertEquals(140.5f, text.x, .002f)
        assertEquals(anchor, text.navigation)
        val shade = elements.filterIsInstance<PositionedRectangle>().single { it.fill == sky }
        assertEquals(160f, shade.x + shade.width, .002f)
        val rules = TableBorderLayouter.paintElements(elements, largePage.width, largePage.height).filterIsInstance<PositionedRectangle>()
        assertEquals(160f, rules.maxOf { it.x + it.width }, .002f)

        failure("Page-band bookmark falls outside the physical page", 160.5f, 160f) {
            band(table(110f, caption = "x", navigation = anchor))
        }
        val link = PdfTextNavigation(PdfLink.External("https://example.invalid/header"))
        for (unsupported in listOf(table(130f), table(110f, top), table(110f, navigation = link))) {
            val error = assertThrows(PdfRenderException::class.java) { band(unsupported) }
            assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)
        }
    }

    @Test
    fun `automatic table negotiation reports the combined cell minima and available width`() {
        val cells = listOf(PdfTableCell(listOf(paragraph("ABCDE"))), PdfTableCell(listOf(paragraph("KLMNO"))))
        val table = PdfTable(listOf(40f, 40f), listOf(PdfTableRow(cells)),
            cellMargins = PdfMargins(0f, 0f, 0f, 0f), widthPolicy = PdfTableWidthPolicy.AUTO_FIT)
        val error = assertThrows(PdfRenderException::class.java) { AutoTableWidths.resolve(table, measurer, 80f) }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)
        val measurements = Regex("Automatic table minimum widths exceed the containing width or layout limit; required=([0-9.]+) pt; available=80.0 pt")
            .matchEntire(error.message.orEmpty())
        assertNotNull(measurements, error.message)
        assertEquals(100f, measurements!!.groupValues[1].toFloat(), .003f)
    }

    @Test
    fun `saved mixed borders allow only a half twip of line adjustment inside existing cell padding`() {
        val blocks = listOf(paragraph("ABC"))
        fun measure(width: Float, margins: PdfMargins): AutoTableWidths.SavedGrid {
            val source = PdfTable(listOf(width),
                listOf(PdfTableRow(listOf(PdfTableCell(blocks, preferredWidth = PdfPreferredWidth.points(width))))),
                cellMargins = margins, widthPolicy = PdfTableWidthPolicy.AUTO_FIT,
                preferredWidth = PdfPreferredWidth.points(width))
            return AutoTableWidths.resolveMixedBorderGrid(source, measurer, 80f)
        }
        val padding = PdfMargins(0f, 1f, 0f, 1.01f)
        val calibrated = measure(32f, padding)
        assertEquals(listOf(32f), calibrated.table.columnWidths)
        assertEquals(.011f, calibrated.lineWidthAdjustments.getValue(0 to 0), .001f)
        assertTrue(measure(33f, padding).lineWidthAdjustments.isEmpty())
        assertThrows(PdfRenderException::class.java) { measure(31.95f, padding) }
        assertThrows(PdfRenderException::class.java) { measure(29.99f, PdfMargins(0f, 0f, 0f, 0f)) }
    }

    @Test
    fun `borderless omitted columns retain fitting cells and reject oversize content`() {
        fun measure(text: String): TableLayouter.Measured {
            fun cell(text: String, width: Float, span: Int = 1) = PdfTableCell(listOf(paragraph(text)),
                columnSpan = span, preferredWidth = PdfPreferredWidth.points(width))
            val full = PdfTableRow(listOf(cell("AB", 30f), cell("CD", 45f, span = 2)))
            val omitted = PdfTableRow(listOf(cell("EF", 30f), cell(text, 40f))).withOmittedColumns(0, 1)
            val table = PdfTable(listOf(30f, 40f, 5f), listOf(full, omitted, full, omitted),
                cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null, widthPolicy = PdfTableWidthPolicy.AUTO_FIT)
            return TableLayouter.measure(table, measurer, 80f)
        }
        val measured = measure("ABC DEF")
        assertEquals(listOf(30f, 40f, 5f), measured.table.columnWidths)
        assertEquals(listOf(0, 1, 0, 1), measured.table.rows.map { it.omittedTrailingColumns })
        val failure = assertThrows(PdfRenderException::class.java) { measure("ABCDE") }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, failure.code)
        val widths = Regex("required=([0-9.]+) pt; available=([0-9.]+) pt").find(failure.message.orEmpty())
        assertNotNull(widths, failure.message)
        assertTrue(widths!!.groupValues[1].toFloat() > widths.groupValues[2].toFloat(), failure.message)
    }

    @Test
    fun `a narrow cell keeps its blank line without suppressing decorated spaces or printed text`() {
        fun table(text: String, face: PdfTextStyle = style, trim: Boolean? = null): TableLayouter.Measured =
            TableLayouter.measure(PdfTable(listOf(30f, 1.2f, 30f), listOf(PdfTableRow(listOf(
                PdfTableCell(listOf(paragraph("A"))), PdfTableCell(listOf(PdfParagraph(listOf(PdfTextRun(text, face)),
                    format = PdfParagraphFormat(exactLineHeight = 12f)).withUnderlineTrailingSpaces(trim))),
                PdfTableCell(listOf(paragraph("B")))))), cellMargins = PdfMargins(0f, 0f, 0f, 0f)), measurer, 80f)
        val empty = table(" ", trim = false)
        val filled = table("   ")
        assertEquals(empty.table.columnWidths, filled.table.columnWidths)
        assertEquals(empty.heights, filled.heights)
        val visible = assertThrows(PdfRenderException::class.java) { table("C") }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, visible.code)
        val styled = listOf(style.copy(underline = true), style.withStrikethrough(true), style.withBackground(PdfColor(255, 255, 0)))
        for (face in styled) {
            val failure = assertThrows(PdfRenderException::class.java) { table(" ", face) }
            assertContainsWidth(failure)
        }
    }

    private fun assertContainsWidth(failure: PdfRenderException) {
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, failure.code)
        assertTrue(failure.message.orEmpty().startsWith("Whitespace exceeds line width; required="))
    }

    @Test
    fun `blank subpoint band cells retain vertical space with unpainted horizontal indentation`() {
        val pageBand = PdfParagraphFormat(leftIndent = 7.2f, rightIndent = 5f, firstLineIndent = 3f, exactLineHeight = 12f)
        fun measure(text: String, format: PdfParagraphFormat, face: PdfTextStyle = style): TableLayouter.Measured {
            val marker = PdfParagraph(listOf(PdfTextRun(text, face)), 0f, 0f, format)
            val cells = listOf(PdfTableCell(listOf(paragraph("A"))), PdfTableCell(listOf(marker)), PdfTableCell(listOf(paragraph("B"))))
            return TableLayouter.measure(PdfTable(listOf(30f, .5f, 30f), listOf(PdfTableRow(cells)),
                cellMargins = PdfMargins(0f, 0f, 0f, 0f)), measurer, 80f, band = true)
        }
        val normal = measure(" ", PdfParagraphFormat(exactLineHeight = 12f))
        val indented = measure(" ", pageBand)
        assertEquals(normal.heights, indented.heights)
        assertEquals(listOf(30f, .5f, 30f), indented.table.columnWidths)
        failure("Cell content width is below the layout minimum", 1f, .5f) { measure("X", pageBand) }
        failure("Cell content width is below the layout minimum", 1f, .5f) {
            measure(" ", pageBand, style.copy(underline = true))
        }
    }

    @Test
    fun `a standalone left aligned picture can use the free right page margin`() {
        fun picture(width: Float, clipped: Boolean = true) =
            PdfImageRun(PdfImage(ByteArray(24), width, 8f)).withLineClipping(clipped)

        fun layoutImage(run: PdfImageRun, alignment: PdfAlignment = PdfAlignment.LEFT, margin: Float = 10f): PageLayout {
            val paragraph = PdfParagraph(listOf(run), format = PdfParagraphFormat(alignment = alignment))
            return PageLayouter.layout(PdfDocument(page, listOf(paragraph)), measurer, permitMarginOverflow = true, rightMarginAllowance = margin)
        }

        val portion = picture(80f).withPadding(PdfMargins(0f, .3f, 0f, 0f))
        val saved = layoutImage(portion).elements.filterIsInstance<PositionedImage>().single()
        assertEquals(10f, saved.x)
        assertEquals(80f, saved.image.width)
        assertTrue(saved.requiresPhysicalBounds)
        assertEquals(85f, layoutImage(picture(85f)).elements.filterIsInstance<PositionedImage>().single().image.width)
        failure("Inline image exceeds physical page width", 91f, 90f) { layoutImage(picture(91f)) }
        failure("Inline image exceeds line width", 81f, 80f) { layoutImage(picture(81f, clipped = false)) }
        failure("Inline image exceeds line width", 81f, 80f) { layoutImage(picture(81f), PdfAlignment.CENTER) }
        failure("Inline image exceeds line width", 81f, 80f) { layoutImage(picture(81f), margin = 0f) }
    }

    @Test
    fun `a standalone body picture can extend past its indent while preserving its width`() {
        fun layout(width: Float, alignment: PdfAlignment, indent: Float): PageLayout {
            val picture = PdfImageRun(PdfImage(ByteArray(24), width, 8f)).withLineClipping(true)
            val paragraph = PdfParagraph(listOf(picture), format = PdfParagraphFormat(alignment = alignment, rightIndent = indent))
            return PageLayouter.layout(PdfDocument(page, listOf(paragraph)), measurer,
                permitMarginOverflow = true, rightMarginAllowance = 10f)
        }

        val centered = layout(60f, PdfAlignment.CENTER, 12f).elements.filterIsInstance<PositionedImage>().single()
        assertEquals(14f, centered.x)
        val overwide = layout(78f, PdfAlignment.CENTER, 12f).elements.filterIsInstance<PositionedImage>().single()
        assertEquals(10f, overwide.x)
        assertEquals(78f, overwide.image.width)
        val justified = layout(85f, PdfAlignment.JUSTIFY, 0f).elements.filterIsInstance<PositionedImage>().single()
        assertEquals(10f, justified.x)
        assertEquals(85f, justified.image.width)
        failure("Inline image exceeds physical page width", 91f, 90f) { layout(91f, PdfAlignment.CENTER, 12f) }
    }

    @Test
    fun `a justified standalone picture keeps its size when only trailing effect space exceeds the line`() {
        val format = PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY)
        val padding = PdfMargins(0f, .125f, .25f, 0f)
        val picture = PdfImageRun(PdfImage(ByteArray(24), 80f, 8f)).withPadding(padding)
        fun layout(vararg runs: PdfInline): PageLayout =
            PageLayouter.layout(PdfDocument(page, listOf(PdfParagraph(runs.toList(), format = format))), measurer)

        val saved = layout(picture).elements.filterIsInstance<PositionedImage>().single()
        val control = layout(picture.withPadding(PdfMargins(0f, 0f, .25f, 0f))).elements.filterIsInstance<PositionedImage>().single()
        assertEquals(control, saved)
        failure("Inline image exceeds line width", 80.25f, 80f) {
            layout(picture.copy(image = PdfImage(ByteArray(24), 80.125f, 8f)))
        }
        failure("Inline image exceeds line width", 80.125f, 80f) {
            layout(picture, PdfTextRun("X", style))
        }
    }

    @Test
    fun `a trailing underscore tab may reach a rounded stop inside the physical page`() {
        fun layoutLeader(stop: Float, margin: Float, vararg following: PdfTextRun): PageLayout {
            val format = PdfParagraphFormat(exactLineHeight = 14f,
                tabs = PdfTabSettings(listOf(PdfTabStop(stop, PdfTabAlignment.LEFT, PdfTabLeader.UNDERSCORE))))
            val block = PdfParagraph(listOf(PdfTab(style)) + following, format = format)
            return PageLayouter.layout(PdfDocument(page, listOf(block)), measurer,
                permitMarginOverflow = margin > 0f, rightMarginAllowance = margin)
        }

        val saved = layoutLeader(80.1f, 10f).elements.filterIsInstance<PositionedText>().single()
        assertEquals("________", saved.text)
        assertEquals(10.05f, saved.x, .001f)
        assertTrue(saved.requiresPhysicalBounds)
        failure("Tab start exceeds line boundary", 80.2f, 80f) { layoutLeader(80.2f, 10f) }
        failure("Tab start exceeds line boundary", 80.1f, 80f) { layoutLeader(80.1f, 0f) }
        failure("Tab start exceeds line boundary", 80.1f, 80f) {
            layoutLeader(80.1f, 10f, PdfTextRun("X", style))
        }
    }

    @Test
    fun `an out of area trailing underscore leader does not print after visible text`() {
        fun printedText(stop: Float): List<String> {
            val settings = PdfTabSettings(listOf(PdfTabStop(stop, PdfTabAlignment.LEFT, PdfTabLeader.UNDERSCORE)))
            val block = PdfParagraph(listOf(PdfTextRun("X", style), PdfTab(style)),
                format = PdfParagraphFormat(exactLineHeight = 14f, tabs = settings))
            return PageLayouter.layout(PdfDocument(page, listOf(block)), measurer,
                permitMarginOverflow = true, rightMarginAllowance = 10f)
                .elements.filterIsInstance<PositionedText>().map { it.text }.filter { it.isNotBlank() }
        }

        assertEquals(listOf("X"), printedText(80.1f))
        assertEquals(listOf("X", "_______"), printedText(80f))
    }

    @Test
    fun `automatic line geometry reports finite limits and nonfinite calculations`() {
        val p = paragraph(format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing()))
        failure("Automatic line height is below minimum", 1f, .5f) {
            PageLayouter.automaticBox(p, TextMeasurer { _, _ -> TextMetrics(1f, .5f, 0f) })
        }
        failure("Automatic line height exceeds layout limit", 15000f, 14400f) {
            PageLayouter.automaticBox(p, TextMeasurer { _, _ -> TextMetrics(1f, 15000f, 0f) })
        }
        failure("Automatic line height is not finite", Float.POSITIVE_INFINITY, 14400f) {
            PageLayouter.automaticBox(p, TextMeasurer { _, _ -> TextMetrics(1f, Float.MAX_VALUE, Float.MAX_VALUE) })
        }
        failure("Automatic line height exceeds layout limit", 20000f, 14400f) {
            PageLayouter.automaticBox(PdfParagraph(listOf(PdfImageRun(PdfImage(ByteArray(24), 1f, 2000f))),
                format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing(10f))), measurer)
        }
    }
}
