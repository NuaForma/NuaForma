package dev.nuaforma.pdf

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PdfPositionedModelBoundsTest {
    private val style = PdfTextStyle("regular", 10f)
    private val body = PdfParagraph(listOf(PdfTextRun("Body", style)))
    private val cell = PdfTableCell(listOf(body))
    private val table = PdfTable(listOf(100f), listOf(PdfTableRow(listOf(cell))))
    private val fill = PdfColor(34, 60, 82)

    @Test
    fun `table offset transitions retain only options applicable to the selected anchor`() {
        assertSame(table, table.withPageRelativeTopOffset(null))
        assertSame(table, table.withTextRelativeTopOffset(null))
        assertSame(table, table.withFullWidthAnchorWrap(false))
        assertSame(table, table.withSideAnchorClearance(null))
        val side = table.withTextRelativeTopOffset(12f).withSideAnchorClearance(6f)
        assertSame(side, side.withSideAnchorClearance(6f))
        assertEquals(6f, side.withTextRelativeTopOffset(14f).sideAnchorClearance)
        assertNull(side.withTextRelativeTopOffset(null).sideAnchorClearance)
        assertNull(side.withTextRelativeTopOffset(14f, reserveFlowSpace = true).sideAnchorClearance)
        val page = side.withPageRelativeTopOffset(20f)
        assertTrue(page.fullWidthAnchorWrap)
        assertNull(page.sideAnchorClearance)
        assertNull(page.textRelativeTopOffset)
        assertEquals(20f, page.pageRelativeTopOffset)
        assertSame(page, page.withPageRelativeTopOffset(20f))
        val moved = page.withTextRelativeTopOffset(14f)
        assertTrue(moved.fullWidthAnchorWrap)
        assertNull(moved.pageRelativeTopOffset)
        assertFalse(moved.withTextRelativeTopOffset(14f, reserveFlowSpace = true).fullWidthAnchorWrap)
        assertFalse(moved.withTextRelativeTopOffset(null).fullWidthAnchorWrap)
    }

    @Test
    fun `anchor constraints reject ambiguous layout at model construction`() {
        for (operation in listOf<() -> Unit>(
            { table.withTextRelativeTopOffset(null, reserveFlowSpace = true) },
            { table.withTextRelativeTopOffset(Float.NaN) },
            { table.withTextRelativeTopOffset(-4.01f) },
            { table.withPageRelativeTopOffset(-.01f) },
            { table.withPageRelativeTopOffset(14_401f) },
            { table.withPageRelativeTopOffset(20f).withFullWidthAnchorWrap(false) },
            { table.withFullWidthAnchorWrap(true) },
            { table.withTextRelativeTopOffset(12f, reserveFlowSpace = true).withFullWidthAnchorWrap(true) },
            { table.withSideAnchorClearance(1f) },
            { table.withTextRelativeTopOffset(12f).withSideAnchorClearance(72.01f) },
            { table.withTextRelativeTopOffset(12f).withSideAnchorClearance(-.01f) },
            { table.withTextRelativeTopOffset(12f, reserveFlowSpace = true).withSideAnchorClearance(1f) },
            { table.withPageRelativeTopOffset(20f).withSideAnchorClearance(1f) },
            { table.withTextRelativeTopOffset(12f).withFullWidthAnchorWrap(true).withSideAnchorClearance(1f) },
            { table.withAlignment(PdfTableAlignment.CENTER).withPageRelativeTopOffset(20f) },
            { PdfTable(listOf(100f), listOf(PdfTableRow(listOf(cell))), widthPolicy = PdfTableWidthPolicy.AUTO_FIT)
                .withTextRelativeTopOffset(12f) },
            { PdfTableCell(listOf(body), columnSpan = 0) },
            { PdfTableCell(listOf(body), columnSpan = PdfTable.MAX_FIXED_COLUMNS + 1) },
            { PdfTableCell(listOf(body), rowSpan = 0) },
            { PdfTableCell(listOf(body), rowSpan = 501) },
        )) {
            assertThrows(IllegalArgumentException::class.java) { operation() }
        }
    }

    @Test
    fun `rounded corners and vector frame backgrounds have disjoint fixed geometry requirements`() {
        fun frame(color: PdfColor? = fill, stroke: PdfBorder? = null, wrap: PdfBoxWrap = PdfBoxWrap.NONE,
            rotation: Float = 0f) = PdfTextBox(0f, 0f, 80f, 40f, listOf(body), rotation = rotation,
            fill = color, border = stroke, wrap = wrap)
        val fixed = frame()
        val rounded = fixed.withCornerRadius(20f)
        assertEquals(20f, rounded.cornerRadius)
        assertSame(rounded, rounded.withCornerRadius(20f))
        val path = PdfFillPath(PdfPathPoint(0f, 0f), listOf(
            PdfFillPathSegment.LineTo(PdfPathPoint(80f, 0f)),
            PdfFillPathSegment.LineTo(PdfPathPoint(0f, 40f)),
        ))
        val vector = fixed.withBackgroundPath(path)
        assertSame(path, vector.backgroundPath)
        assertSame(vector, vector.withBackgroundPath(path))
        assertNull(vector.withBackgroundPath(null).backgroundPath)
        val inset = PdfFrameOutline(1f, 1f, 78f, 19f, PdfBorder(1f, fill))
        val wrapped = frame(wrap = PdfBoxWrap.TOP_BOTTOM).withBackgroundPath(path).withFrameOutline(inset)
        assertSame(path, wrapped.backgroundPath)
        assertSame(inset, wrapped.withAnchorParagraph("owner").frameOutline)
        assertThrows(IllegalArgumentException::class.java) {
            wrapped.withFrameOutline(inset.copy(left = 0f))
        }
        for (operation in listOf<() -> Unit>(
            { fixed.withCornerRadius(Float.NaN) },
            { fixed.withCornerRadius(-.01f) },
            { fixed.withCornerRadius(20.01f) },
            { frame(wrap = PdfBoxWrap.BOTH).withCornerRadius(1f) },
            { frame(rotation = 1f).withCornerRadius(1f) },
            { fixed.withAutoFit(PdfTextBoxAutoFit.HEIGHT).withCornerRadius(1f) },
            { frame(color = null).withBackgroundPath(path) },
            { frame(stroke = PdfBorder(1f, fill)).withBackgroundPath(path) },
            { frame(wrap = PdfBoxWrap.BOTH).withBackgroundPath(path) },
            { frame(rotation = 1f).withBackgroundPath(path) },
            { fixed.withAutoFit(PdfTextBoxAutoFit.HEIGHT).withBackgroundPath(path) },
            { rounded.withBackgroundPath(path) },
        )) {
            assertThrows(IllegalArgumentException::class.java) { operation() }
        }
    }

    @Test
    fun `paragraph line grid and compression preserve explicit layout policy through copies`() {
        assertSame(body, body.withLineGridPitch(null))
        assertSame(body, body.withSoftLineBreakJustification(true))
        assertSame(body, body.withJustifiedSpaceCompression(0f))
        assertSame(body, body.withOverwideLeadingSpaceWrapping(false))
        val gridded = body.withLineGridPitch(12f)
        assertSame(gridded, gridded.withLineGridPitch(12f))
        assertEquals(12f, gridded.copy(spaceBefore = 4f).lineGridPitch)
        assertNull(gridded.withLineGridPitch(null).lineGridPitch)
        val qualified = body.copy(format = PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY))
            .withSoftLineBreakJustification(false).withJustifiedSpaceCompression(.1f)
        assertEquals(.1f, qualified.copy(spaceAfter = 4f).justifiedSpaceCompression)
        assertFalse(qualified.copy(spaceAfter = 4f).justifySoftLineBreaks)
        assertTrue(qualified.withSoftLineBreakJustification(true).justifySoftLineBreaks)
        assertTrue(body.withOverwideLeadingSpaceWrapping(true).copy(spaceBefore = 4f).wrapOverwideLeadingSpaces)
        for (invalid in listOf(
            Float.NaN, 0f, .99f, 14_400.01f,
        )) {
            assertThrows(IllegalArgumentException::class.java) { body.withLineGridPitch(invalid) }
        }
        for (format in listOf(
            PdfParagraphFormat(exactLineHeight = 12f),
            PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing(1.15f)),
            PdfParagraphFormat(textDirection = PdfTextDirection.RIGHT_TO_LEFT),
        )) {
            assertThrows(IllegalArgumentException::class.java) { body.copy(format = format).withLineGridPitch(12f) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            body.copy(runs = listOf(PdfPageNumber(style))).withLineGridPitch(12f)
        }
    }
}
