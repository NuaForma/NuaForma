package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*

/** Per-call bounded lookahead. The final paragraph may continue after its protected start. */
internal object ParagraphKeeps {
    data class Group(val minimum: Float, val lastIndex: Int, val repeatHeaderBeforeBody: Boolean = false)

    fun measure(blocks: List<PdfBlock>, start: Int, paragraph: (Int) -> FlowLayouter.MeasuredParagraph,
                measurer: TextMeasurer, width: Float, allowSplitTableStart: Boolean = false,
                availableOnCurrentPage: Float? = null, bodyPage: PdfPage? = null, ordinaryBody: Boolean = false): Group? {
        var full = 0f
        var minimum = 0f
        var previousAfter = 0f
        var index = start
        while (index < blocks.size) {
            PageLayouter.checkCancellation()
            when (val block = blocks[index]) {
                is PdfParagraph -> {
                    if (index > start && (block.format.pageBreakBefore || block.hasHandledLeadingPageBreak(ordinaryBody) ||
                            block.runs.singleOrNull() is PdfPageBreak))
                        return if (index > start + 1) Group(minimum, index - 1) else null
                    val measured = paragraph(index)
                    if (measured.breakAfter.isNotEmpty())
                        throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Inline page breaks with paragraph keep rules are not qualified")
                    val before = if (index == start) 0f else if (block.format.collapseSpacing) maxOf(0f, block.spaceBefore - previousAfter) else block.spaceBefore
                    val prefix = full + before
                    val count = measured.lines.size
                    full = prefix + measured.height()
                    val protectedLines = when {
                        block.format.keepLines || block.format.keepWithNext -> count
                        !block.format.widowControl -> minOf(count, 1)
                        count == 3 -> 3 // Neither 1+2 nor 2+1 satisfies widow/orphan control.
                        else -> minOf(count, 2)
                    }
                    minimum = prefix + measured.height(0, protectedLines)
                    if (!block.format.keepWithNext || index == blocks.lastIndex) return if (index == start) null else Group(minimum, index)
                    previousAfter = block.spaceAfter
                    full += block.spaceAfter
                }
                is PdfImage -> return Group(full + block.height, index)
                is PdfTable -> {
                    val containsCellFrames = block.rows.any { row -> row.cells.any { cell -> cell.blocks.any { it is PdfTextBox } } }
                    val measured = TableLayouter.measure(block, measurer, width,
                        bodyPage = bodyPage.takeIf { ordinaryBody && containsCellFrames }, allowRowPageBreaks = ordinaryBody)
                    if (block.reserveAnchoredTableSpace)
                        return Group(full + requireNotNull(block.textRelativeTopOffset) + measured.height, index)
                    if (block.requiresWholeNestedRow()) return Group(full + measured.height, index)
                    val first = block.repeatedHeaderRows
                    val row = block.rows[first]
                    val flatTextTable = measured.cells.all { cell ->
                        cell.placement.cell.rowSpan == 1 && cell.placement.cell.blocks.all { it is PdfParagraph }
                    }
                    if (!allowSplitTableStart && first == 1 && flatTextTable && measured.consistentBorders)
                        return Group(full + measured.offsets[first] + measured.closing, index, repeatHeaderBeforeBody = true)
                    val groupEnd = measured.keepGroupEnds[first]
                    if (groupEnd > first) return Group(full + measured.rowsHeight(first, groupEnd) + measured.closing, index)
                    if (measured.rowCells(first).any { it.frames.isNotEmpty() })
                        return Group(full + measured.offsets[first + 1] + measured.closing, index)
                    if (row.cells.any { it.rowSpan > 1 }) {
                        val atomicStart = first == 0 && allowSplitTableStart && !row.allowSplit && measured.consistentBorders &&
                            row.cells.all { cell -> cell.rowSpan <= 4 && cell.blocks.all { it is PdfParagraph } }
                        if (!atomicStart) unsupported("Keep-with-next at a vertically merged first row is not qualified")
                        // Word keeps the heading with the first row, even when a merged cell continues on the next page.
                    }
                    val height = if (row.allowSplit) {
                        if (!allowSplitTableStart) {
                            val whole = measured.offsets[first + 1] + measured.closing
                            if (first == 0 && flatTextTable && availableOnCurrentPage != null) {
                                if (full + whole <= availableOnCurrentPage + .001f) return Group(full + whole, index)
                                val rowElements = mutableListOf<PositionedElement>()
                                TableLayouter.slice(measured, 0f, measured.offsets[1], 0f, 0f, rowElements)
                                if (NoteResolver.callIds(rowElements).isEmpty()) {
                                    val singleLineRow = measured.rowCells(first).all { cell ->
                                        cell.pieces.size == 1 && cell.rotated == null && cell.rectangle == null &&
                                            cell.pictures.isEmpty() && cell.paths.isEmpty()
                                    }
                                    // A one-line row cannot start with a smaller content fragment. Move it with its heading.
                                    if (singleLineRow) return Group(full + whole, index)
                                    if (measured.consistentBorders && TableLayouter.canFragmentRow(measured, first)) {
                                        TableLayouter.firstFragmentHeight(measured, first, allowUnequalSingleLineCells = true)
                                            ?.let { return Group(full + it, index) }
                                    }
                                }
                            }
                            unsupported("Keep-with-next at splitting table rows with notes is not qualified")
                        }
                        if (first != 0) unsupported("Keep-with-next at a repeating table header is not qualified")
                        if (measured.cells.any { it.placement.cell.rowSpan > 1 })
                            unsupported("Keep-with-next at a splitting table with vertical merges is not qualified")
                        if (measured.customBorders && !measured.consistentBorders) {
                            val offset = block.textRelativeTopOffset
                            val whole = measured.heights[first]
                            if (offset == null && block.anchoredTopOffset == null && flatTextTable && availableOnCurrentPage != null) {
                                val wholeStart = full + whole + measured.closing
                                if (wholeStart <= availableOnCurrentPage + .001f) return Group(wholeStart, index)
                                if (TableLayouter.canFragmentRow(measured, first)) {
                                    TableLayouter.firstFragmentHeight(measured, first)?.let { return Group(full + it, index) }
                                }
                            }
                            val fullWidth = measured.table.leftIndent <= .001f &&
                                measured.table.leftIndent + measured.table.columnWidths.sum() >= width - 1.001f
                            if (block.fullWidthAnchorWrap && offset != null && offset >= 0f && fullWidth && flatTextTable) {
                                val anchoredStart = full + offset + whole + measured.closing
                                // With room for the whole first row, the preceding paragraph does not need a row fragment.
                                if (row.minimumHeight?.let { it >= whole - .001f } == true ||
                                    block.savedCenteredGrid.isNotEmpty() && availableOnCurrentPage != null &&
                                    anchoredStart <= availableOnCurrentPage + .001f) return Group(anchoredStart, index)
                                if (block.savedCenteredGrid.isNotEmpty() && row.minimumHeight != null &&
                                    availableOnCurrentPage != null) {
                                    val minimumStart = full + offset + row.minimumHeight + measured.closing
                                    if (minimumStart > availableOnCurrentPage + .001f) {
                                        // The heading and table move together when even the saved row minimum cannot fit.
                                        return Group(minimumStart, index)
                                    }
                                }
                            }
                            unsupported("Keep-with-next at a splitting row with conflicting table borders is not qualified")
                        }
                        TableLayouter.firstFragmentHeight(measured, first) ?: run {
                            val whole = measured.heights[first] + measured.closing
                            if (availableOnCurrentPage == null || full + whole > availableOnCurrentPage + .001f)
                                unsupported("Keep-with-next requires matching line grids when the first row needs to split")
                            whole
                        }
                    } else measured.offsets[first + 1] + measured.closing
                    return Group(full + height, index)
                }
                is PdfTextBox -> {
                    // Unwrapped floating frames do not reserve body lines, including on pages with notes.
                    if (block.wrap == PdfBoxWrap.NONE && block.inlineParagraph == null) {
                        index++
                        continue
                    }
                    if (bodyPage == null) unsupported()
                    // Other drawings owned by a paragraph do not start a separate flow block.
                    if (block.anchorParagraphId != null) {
                        index++
                        continue
                    }
                    if (block.wrap == PdfBoxWrap.TOP_BOTTOM && block.anchor == PdfBoxAnchor.PARAGRAPH) {
                        // Word can move a full-width wrapped frame to the next page without moving the preceding heading.
                        return if (index > start + 1) Group(minimum, index - 1) else null
                    }
                    val inline = block.inlineParagraph ?: unsupported()
                    if (index > start && inline.format.pageBreakBefore)
                        return if (index > start + 1) Group(minimum, index - 1) else null
                    val before = if (index == start) 0f else ParagraphSpacing.before(inline, previousAfter, false)
                    val line = InlineTextFrameLayout.measure(block, inline, bodyPage, measurer)
                    minimum = full + before + line.height
                    if (!inline.format.keepWithNext || index == blocks.lastIndex)
                        return if (index == start) null else Group(minimum, index)
                    previousAfter = inline.spaceAfter
                    full = minimum + previousAfter
                }
            }
            index++
        }
        return null
    }
    private fun unsupported(message: String = "Unsupported keep-with-next target"): Nothing =
        throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, message)
}


/** A hard break at the very start can put the whole paragraph on the next page. */
internal fun PdfParagraph.hasHandledLeadingPageBreak(ordinaryBody: Boolean = false, unequalColumns: Boolean = false,
    withinImageWrap: Boolean = false): Boolean =
    (runs.firstOrNull() as? PdfPageBreak)?.let { first ->
        val following = runs.drop(1)
        // Word places the label and text together in the destination column when the break comes first.
        val columnList = unequalColumns && first.advancesColumn && first.destinations.isEmpty() && !format.pageBreakBefore &&
            listLabel?.let { it.markerPicture == null && it.markerOutline == null } == true
        val ordinaryText = ordinaryBody && (listLabel == null || columnList) && first.followingParagraphMark == null &&
            (format.automaticLineSpacing != null || format.exactLineHeight != null || minimumLineHeight != null) &&
            background == null && borders == null &&
            following.all { it is PdfTextRun } && following.any { it is PdfTextRun && it.text.isNotBlank() }
        // A standalone break can leave an image-wrapped page without measuring an empty line.
        val breakOnly = ordinaryBody && following.isEmpty() && first.followingParagraphMark == null &&
            (withinImageWrap && !first.advancesColumn ||
                format.automaticLineSpacing?.multiple?.let { it <= .05f } == true && minimumLineHeight == null) &&
            !format.pageBreakBefore && !format.keepWithNext && !format.keepLines && listLabel == null &&
            background == null && borders == null && endDestinations.isEmpty()
        (breakOnly || first.destinations.isNotEmpty() || runs.size > 1 && (format.keepWithNext || format.keepLines || ordinaryText)) &&
            format.textDirection == null && pageOffset == null && anchoredImages.isEmpty() && lines.isEmpty() &&
            (listLabel == null || first.destinations.isEmpty()) && contents == null &&
            following.all { it is PdfTextRun || it is PdfTab || it is PdfLineBreak }
    } == true
