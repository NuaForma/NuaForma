package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*

/** Request-local intrinsic measurement and bounded preferred-width negotiation. */
internal object AutoTableWidths {
    private data class Constraint(val placement: TablePlacement, val minimum: Float, val maximum: Float,
                                  val widestDottedFiller: Float, val savedSpanPicture: Boolean)

    fun resolve(table: PdfTable, measurer: TextMeasurer, availableWidth: Float): PdfTable {
        val available = minOf(14_400f, availableWidth - table.leftIndent + table.rightOverflow)
        if (!available.isFinite() || available <= 0f) overflow()
        val constraints = constraints(table, measurer, 0)
        if (constraints.any { it.savedSpanPicture } && savedPictureGridFits(table, constraints, available))
            return fixedTable(table, table.columnWidths)
        val padding = table.cellMargins.left + table.cellMargins.right
        val variedMargins = table.rows.any { row -> row.cells.any { it.margins != null && it.margins != table.cellMargins } }
        val minimum = MutableList(table.columnWidths.size) { if (variedMargins) .01f else padding + .01f }
        val maximum = minimum.toMutableList()
        for (constraint in constraints.sortedBy { it.placement.cell.columnSpan }) {
            satisfy(minimum, constraint.placement, constraint.minimum, table.columnWidths)
            satisfy(maximum, constraint.placement, constraint.maximum, table.columnWidths)
        }
        maximum.indices.forEach { maximum[it] = maxOf(maximum[it], minimum[it]) }
        val minimumWidth = minimum.sum()
        if (minimumWidth > available + .001f) return savedGridWithWrappedWords(table, minimumWidth, available)
        val hasPercent = constraints.any { it.placement.cell.preferredWidth?.percent != null }
        val physical = preferred(table.preferredWidth, availableWidth)
        val reference = minOf(available, physical ?: if (hasPercent) available else maximum.sum())
        val preferred = minimum.toMutableList()
        val protected = minimum.toMutableList()
        val specified = BooleanArray(minimum.size)
        for (constraint in constraints) {
            val placement = constraint.placement
            val value = preferred(placement.cell.preferredWidth, reference) ?: continue
            satisfy(preferred, placement, value, table.columnWidths)
            if (placement.cell.protectPreferredWidth) satisfy(protected, placement, value, table.columnWidths)
            for (column in placement.column until placement.column + placement.cell.columnSpan) specified[column] = true
        }
        for (column in preferred.indices) if (!specified[column]) preferred[column] = maximum[column]
        val protectedWidth = protected.sum()
        val conflictingSpan = physical != null && protectedWidth > reference + .01f && constraints.any {
                it.placement.cell.protectPreferredWidth && it.placement.cell.columnSpan > 1
        }
        val widths = if (conflictingSpan) {
            if (!savedProtectedGridFits(table, constraints, available))
                unsupported("Competing column widths exceed the preferred size of a protected merged cell table")
            table.columnWidths
        } else {
            val fillerWidth = constraints.maxOfOrNull { it.widestDottedFiller } ?: 0f
            val target = minOf(available, maxOf(protectedWidth, physical ?: preferred.sum(), fillerWidth))
            if (protectedWidth > target) fit(protected, minimum, target) else fit(preferred, protected, target)
        }
        return fixedTable(table, widths)
    }

    private fun fixedTable(table: PdfTable, widths: List<Float>): PdfTable =
        PdfTable(widths, table.rows, table.cellMargins, table.border, table.repeatedHeaderRows,
            table.leftIndent, semantics = table.semantics, preferredWidth = table.preferredWidth)
            .withRightOverflow(table.rightOverflow).withAlignment(table.alignment)

    private fun savedPictureGridFits(table: PdfTable, constraints: List<Constraint>, available: Float): Boolean =
        table.columnWidths.sum() <= available + .001f && constraints.all { constraint ->
            val placement = constraint.placement
            val cell = placement.cell
            val saved = table.columnWidths.subList(placement.column, placement.column + cell.columnSpan).sum()
            cell.rowSpan == 1 && cell.printableBlocks.all { it is PdfParagraph } && constraint.maximum <= saved + .001f &&
                cell.preferredWidth?.points?.let { kotlin.math.abs(it - saved) <= .05f } == true
        }

    private fun savedProtectedGridFits(table: PdfTable, constraints: List<Constraint>, available: Float): Boolean {
        val preferred = table.preferredWidth?.points ?: return false
        val width = table.columnWidths.sum()
        if (table.rightOverflow <= 0f || table.leftIndent >= 0f || table.alignment != PdfTableAlignment.LEFT ||
            width > available + .001f || kotlin.math.abs(width - preferred) > .05f) return false
        return constraints.all { constraint ->
            val placement = constraint.placement
            val cell = placement.cell
            val saved = table.columnWidths.subList(placement.column, placement.column + cell.columnSpan).sum()
            val specified = cell.preferredWidth?.points
            cell.rowSpan == 1 && cell.blocks.all { it is PdfParagraph } && constraint.minimum <= saved + .001f &&
                (specified?.let { kotlin.math.abs(it - saved) <= .05f }
                    ?: (cell.columnSpan == table.columnWidths.size && cell.preferredWidth == null))
        }
    }

    data class SavedGrid(val table: PdfTable, val lineWidthAdjustments: Map<Pair<Int, Int>, Float>)

    /** A decorated span can reuse an internally consistent saved grid while each cell fits it. */
    fun resolveMixedBorderGrid(table: PdfTable, measurer: TextMeasurer, availableWidth: Float,
                               hasOmittedSlot: Boolean = false, hasShorterLastSpan: Boolean = false): SavedGrid {
        val width = table.columnWidths.sum()
        val available = availableWidth - table.leftIndent + table.rightOverflow
        if (width > available + .001f) overflow(width, available)
        val requested = table.preferredWidth?.points
        if (requested == null && !hasOmittedSlot && !hasShorterLastSpan || requested != null && kotlin.math.abs(requested - width) > .01f)
            unsupported("Mixed borders on merged automatic cells require compatible saved widths")
        val adjustments = mutableMapOf<Pair<Int, Int>, Float>()
        for (constraint in constraints(table, measurer, 0, breakWebAddresses = hasOmittedSlot && table.border == null)) {
            val cell = constraint.placement
            val saved = table.columnWidths.subList(cell.column, cell.column + cell.cell.columnSpan).sum()
            val preferred = cell.cell.preferredWidth?.points
            val shorterLastSpan = hasShorterLastSpan && cell.row == table.rows.lastIndex &&
                cell.cell.columnSpan == table.columnWidths.size && preferred != null && preferred < saved - .001f
            if (!shorterLastSpan && (preferred == null || kotlin.math.abs(preferred - saved) > .01f))
                unsupported("Mixed borders on merged automatic cells require compatible saved widths")
            val excess = constraint.minimum - saved
            if (excess > .001f) {
                val margin = (cell.cell.margins ?: table.cellMargins).right
                // Word saves column widths in twentieths of a point. Fit that rounding difference
                // inside existing right cell padding without moving the saved strokes or other cells.
                if (excess > .025f || excess > margin) overflow(constraint.minimum, saved)
                adjustments[cell.row to cell.column] = excess
            }
        }
        val fixed = PdfTable(table.columnWidths, table.rows, table.cellMargins, table.border, table.repeatedHeaderRows,
            table.leftIndent, semantics = table.semantics, preferredWidth = table.preferredWidth)
            .withRightOverflow(table.rightOverflow).withAlignment(table.alignment)
        return SavedGrid(fixed, adjustments)
    }

    private fun savedGridWithWrappedWords(table: PdfTable, minimum: Float, available: Float): PdfTable {
        val row = table.rows.singleOrNull() ?: overflow(minimum, available)
        if (table.alignment != PdfTableAlignment.LEFT || table.columnWidths.sum() > available + .001f ||
            row.cells.any { cell ->
                cell.columnSpan != 1 || cell.rowSpan != 1 || cell.protectPreferredWidth || cell.keepContentUnbroken ||
                    cell.printableBlocks.any { it !is PdfParagraph || !it.breakLongWords }
            }) overflow(minimum, available)
        return PdfTable(table.columnWidths, table.rows, table.cellMargins, table.border, table.repeatedHeaderRows,
            table.leftIndent, semantics = table.semantics, preferredWidth = table.preferredWidth)
            .withRightOverflow(table.rightOverflow).withAlignment(table.alignment)
    }

    private fun preferred(value: PdfPreferredWidth?, reference: Float): Float? = value?.let {
        it.points ?: reference * requireNotNull(it.percent) / 100f
    }

    private fun constraints(table: PdfTable, measurer: TextMeasurer, depth: Int, breakWebAddresses: Boolean = false): List<Constraint> {
        if (depth > 1) unsupported("Only one nested table level is supported")
        return table.placements().map { placement ->
            PageLayouter.checkCancellation()
            val margins = placement.cell.margins ?: table.cellMargins
            val padding = margins.left + margins.right
            var minimum = 0f
            var maximum = 0f
            var widestDottedFiller = 0f
            var savedSpanPicture = false
            val reflowFillers = depth == 0 && table.columnWidths.size == 1 && !placement.cell.keepContentUnbroken &&
                !placement.cell.protectPreferredWidth
            for (block in placement.cell.printableBlocks) {
                val widths = when (block) {
                    is PdfParagraph -> {
                        val savedPicture = pictureFitsSavedSpan(table, placement, block, padding, depth)
                        if (savedPicture) savedSpanPicture = true
                        val terminalTab = fittingTerminalTab(table, placement, block, padding)
                        val text = when {
                            savedPicture -> block.copy(anchoredImages = emptyList())
                            terminalTab != null -> block.copy(runs = block.runs.dropLast(1))
                            else -> block
                        }
                        val result = PageLayouter.intrinsicWidths(text, measurer, reflowFillers, breakWebAddresses)
                        if (result.widestDottedFiller > 0f) widestDottedFiller = maxOf(widestDottedFiller, result.widestDottedFiller + padding)
                        maxOf(result.minimum, terminalTab ?: 0f) to maxOf(result.maximum, terminalTab ?: 0f)
                    }
                    is PdfTable -> {
                        if (block.widthPolicy == PdfTableWidthPolicy.FIXED) block.columnWidths.sum().let { it to it }
                        else {
                            val nested = constraints(block, measurer, depth + 1)
                            val variedMargins = block.rows.any { row -> row.cells.any { it.margins != null && it.margins != block.cellMargins } }
                            val low = MutableList(block.columnWidths.size) { if (variedMargins) .01f else block.cellMargins.left + block.cellMargins.right + .01f }
                            val high = low.toMutableList()
                            for (item in nested.sortedBy { it.placement.cell.columnSpan }) {
                                satisfy(low, item.placement, item.minimum, block.columnWidths)
                                satisfy(high, item.placement, item.maximum, block.columnWidths)
                            }
                            low.sum() to maxOf(low.sum(), high.sum())
                        }
                    }
                    is PdfTextBox -> 0f to 0f
                    is PdfImage -> unsupported("Unsupported automatic table cell block")
                }
                minimum = maxOf(minimum, if (placement.cell.keepContentUnbroken) widths.second else widths.first)
                maximum = maxOf(maximum, widths.second)
            }
            if (!minimum.isFinite() || !maximum.isFinite() || minimum + padding > 14_400f) overflow()
            Constraint(placement, minimum + padding + .001f, maximum + padding + .001f, widestDottedFiller, savedSpanPicture)
        }
    }

    private fun fittingTerminalTab(table: PdfTable, placement: TablePlacement, paragraph: PdfParagraph, padding: Float): Float? {
        val format = paragraph.format
        val stop = format.tabs?.stops?.singleOrNull() ?: return null
        val tab = paragraph.runs.lastOrNull() as? PdfTab ?: return null
        if (stop.alignment != PdfTabAlignment.LEFT || stop.leader != PdfTabLeader.NONE || tab.navigation != null ||
            tab.style.background != null || tab.style.underline || tab.style.strikethrough || tab.style.runBorder != null ||
            format.alignment != PdfAlignment.LEFT || format.textDirection != null || format.rightIndent < 0f ||
            format.leftIndent + format.firstLineIndent < 0f || paragraph.eastAsianCharacterWrapping ||
            paragraph.listLabel != null || paragraph.anchoredImages.isNotEmpty()) return null
        val text = paragraph.runs.dropLast(1)
        if (text.any { it !is PdfTextRun || it.navigation != null } || text.none { it is PdfTextRun && it.text.isNotBlank() }) return null
        val saved = table.columnWidths.subList(placement.column, placement.column + placement.cell.columnSpan).sum()
        val preferred = placement.cell.preferredWidth?.points ?: return null
        val required = stop.position + format.rightIndent
        // The saved cell has room for this unpainted stop. Keep the stop in layout and preserve its clearance if the grid contracts.
        return required.takeIf { kotlin.math.abs(preferred - saved) <= .051f && it + padding <= minOf(preferred, saved) }
    }

    private fun pictureFitsSavedSpan(table: PdfTable, placement: TablePlacement, paragraph: PdfParagraph,
                                    padding: Float, depth: Int): Boolean {
        val picture = paragraph.anchoredImages.singleOrNull() ?: return false
        val width = table.preferredWidth?.points ?: return false
        val cell = placement.cell
        // Word's full-width cell fixes the available width independently of its blank picture anchor.
        if (depth != 0 || placement.column != 0 || cell.columnSpan != table.columnWidths.size || cell.rowSpan != 1 ||
            cell.preferredWidth?.points != width || kotlin.math.abs(table.columnWidths.sum() - width) > .05f ||
            !picture.cellRelative || picture.wrap != PdfImageWrap.BOTH || picture.left < 0f || picture.top < 0f ||
            picture.link != null || picture.wrapInsets != null || !FlowLayouter.unprintedBandAnchor(paragraph.withBackground(null))) return false
        val required = picture.left + picture.image.width + picture.distances.right
        return required + padding <= width + .001f
    }

    private fun satisfy(widths: MutableList<Float>, placement: TablePlacement, required: Float, weights: List<Float>) {
        val columns = placement.column until placement.column + placement.cell.columnSpan
        val deficit = required - columns.sumOf { widths[it].toDouble() }.toFloat()
        if (deficit <= 0f) return
        val weight = columns.sumOf { weights[it].toDouble() }.toFloat()
        for (column in columns) widths[column] += deficit * if (weight > 0f) weights[column] / weight else 1f / placement.cell.columnSpan
    }

    private fun fit(preferred: List<Float>, minimum: List<Float>, target: Float): List<Float> {
        val total = preferred.sum()
        val base = minimum.sum()
        if (total > target) {
            val scale = if (total > base) (target - base) / (total - base) else 0f
            return preferred.indices.map { minimum[it] + (preferred[it] - minimum[it]) * maxOf(0f, scale) }
        }
        val extra = target - total
        return preferred.map { it + extra * if (total > 0f) it / total else 1f / preferred.size }
    }

    private fun overflow(required: Float? = null, available: Float? = null): Nothing {
        val detail = if (required != null && available != null) "; required=$required pt; available=$available pt" else ""
        throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW, "Automatic table minimum widths exceed the containing width or layout limit$detail")
    }

    private fun unsupported(message: String): Nothing = throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, message)

}
