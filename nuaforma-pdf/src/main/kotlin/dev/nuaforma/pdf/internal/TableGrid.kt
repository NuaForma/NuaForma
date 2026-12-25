package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*

internal data class TablePlacement(val row: Int, val column: Int, val cell: PdfTableCell)
internal fun PdfTable.placements(): List<TablePlacement> {
    val occupied = Array(rows.size) { BooleanArray(columnWidths.size) }
    val result = mutableListOf<TablePlacement>()
    val fixedGeometry = widthPolicy == PdfTableWidthPolicy.FIXED || hasSavedAutomaticOmittedGrid()
    rows.forEachIndexed { rowIndex, row ->
        val first = row.omittedLeadingColumns
        val end = columnWidths.size - row.omittedTrailingColumns
        require(first < end && (first == 0 && end == columnWidths.size || fixedGeometry)) {
            "Omitted columns require a nonempty fixed table grid"
        }
        var column = first
        for (cell in row.cells) {
            while (column < end && occupied[rowIndex][column]) column++
            require(column + cell.columnSpan <= end && rowIndex + cell.rowSpan <= rows.size) { "Cell span exceeds grid" }
            require(rowIndex >= repeatedHeaderRows || rowIndex + cell.rowSpan <= repeatedHeaderRows) { "Cell span crosses header boundary" }
            for (r in rowIndex until rowIndex + cell.rowSpan) for (c in column until column + cell.columnSpan) {
                require(!occupied[r][c]) { "Overlapping cell spans" }
                occupied[r][c] = true
            }
            result += TablePlacement(rowIndex, column, cell)
            column += cell.columnSpan
        }
        require(occupied[rowIndex].indices.all { index -> occupied[rowIndex][index] == (index in first until end) }) {
            if (first == 0 && end == columnWidths.size) "Uncovered table grid" else "Table grid occupancy conflicts with omitted columns"
        }
    }
    if (rows.any { it.allowSplit }) {
        val unsafeNesting = result.any { placement ->
            placement.cell.blocks.any { block ->
                block is PdfTable && (rows[placement.row].allowSplit || !block.isPositionedCellTable())
            }
        }
        require(result.none { it.cell.rowSpan > 1 } &&
            (!unsafeNesting || requiresWholeNestedRow())) {
            "Combined split/merged/nested rows are outside the trial profile"
        }
    }
    return result
}

internal fun PdfTable.isPositionedCellTable(): Boolean =
    fullWidthAnchorWrap && textRelativeTopOffset?.let { it in 0f..48f } == true && widthPolicy == PdfTableWidthPolicy.FIXED &&
        alignment == PdfTableAlignment.LEFT &&
        rows.singleOrNull()?.cells?.singleOrNull()?.let { inner -> inner.blocks.all { it is PdfParagraph } } == true

internal fun PdfTable.requiresWholeNestedRow(): Boolean {
    if (rows.singleOrNull()?.allowSplit != true || widthPolicy != PdfTableWidthPolicy.FIXED ||
        repeatedHeaderRows != 0 || anchoredTopOffset != null) return false
    val child = rows.single().cells.flatMap { it.blocks.filterIsInstance<PdfTable>() }.singleOrNull()
    return child?.widthPolicy == PdfTableWidthPolicy.FIXED
}


internal fun PdfTable.hasSavedAutomaticOmittedGrid(): Boolean =
    widthPolicy == PdfTableWidthPolicy.AUTO_FIT && preferredWidth == null && repeatedHeaderRows == 0 &&
        alignment == PdfTableAlignment.LEFT && rows.size >= 2 && columnWidths.size >= 2 &&
        (if (border == null) hasBorderlessTrailingOmissions() else rows.withIndex().all { (index, row) ->
            row.omittedLeadingColumns == 0 && row.omittedTrailingColumns == if (index == 0) 1 else 0
        }) && rows.all { row -> row.continuationParagraph == null &&
            row.cells.all { it.rowSpan == 1 && !it.protectPreferredWidth && !it.keepContentUnbroken &&
                it.preferredWidth?.points != null && it.blocks.all { block -> block is PdfParagraph } }
        }

private fun PdfTable.hasBorderlessTrailingOmissions(): Boolean =
    columnWidths.size == 3 && columnWidths.last() in .05f..6f &&
        rows.any { it.omittedTrailingColumns == 0 } && rows.any { it.omittedTrailingColumns == 1 } &&
        rows.all { row ->
            row.omittedLeadingColumns == 0 && row.omittedTrailingColumns in 0..1 && row.cells.size == 2 &&
                row.cells[0].columnSpan == 1 && row.cells[1].columnSpan == 2 - row.omittedTrailingColumns &&
                row.cells.all { it.borders == null }
        }
