package dev.nuaforma.pdf

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PdfRectangleGeometryTest {
    private val ink = PdfColor(0, 0, 0)
    private val cell = PdfCellRectangle(-5f, 4f, 18f, 14f, ink, null)
    private val inline = PdfRectangleRun(18f, 14f, PdfBorder(1f, ink), PdfMargins(1f, 2f, 3f, 4f))

    @Test
    fun `inline rectangle advance includes every side of its clearance`() {
        assertEquals(24f, inline.advanceWidth)
        assertEquals(18f, inline.advanceHeight)
        assertEquals(1_000f, inline.copy(width = 994f).advanceWidth)
        assertEquals(1_000f, inline.copy(height = 996f).advanceHeight)
        for (invalid in listOf(
            { inline.copy(width = Float.NaN) }, { inline.copy(height = Float.POSITIVE_INFINITY) },
            { inline.copy(width = .09f) }, { inline.copy(height = .09f) },
            { inline.copy(width = 994.01f) }, { inline.copy(height = 996.01f) },
        )) {
            assertEquals("Invalid inline rectangle size",
                assertThrows(IllegalArgumentException::class.java) { invalid() }.message)
        }
    }

    @Test
    fun `cell rectangles require bounded coordinates and visible paint`() {
        assertEquals(-14_400f, cell.copy(left = -14_400f).left)
        assertEquals(14_400f, cell.copy(top = 14_400f).top)
        val border = PdfBorder(1f, ink)
        assertEquals(border, cell.copy(fill = null, border = border).border)
        for (invalid in listOf(
            { cell.copy(left = Float.NaN) }, { cell.copy(left = -14_401f) }, { cell.copy(left = 14_401f) },
            { cell.copy(top = Float.NaN) }, { cell.copy(top = -.01f) }, { cell.copy(top = 14_401f) },
            { cell.copy(width = Float.NaN) }, { cell.copy(width = .09f) }, { cell.copy(width = 1_000.01f) },
            { cell.copy(height = Float.NaN) }, { cell.copy(height = .09f) }, { cell.copy(height = 1_000.01f) },
            { cell.copy(fill = null) },
        )) {
            assertEquals("Invalid table-cell rectangle",
                assertThrows(IllegalArgumentException::class.java) { invalid() }.message)
        }
    }
}
