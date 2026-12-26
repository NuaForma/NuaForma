package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*

internal object TableLayouter {
    data class Piece(
        val top: Float,
        val height: Float,
        val elements: List<PositionedElement>,
        val leftAlignedTextRight: Float? = null,
        val beginsLaterParagraph: Boolean = false,
    )
    data class CellPicture(val anchor: PdfAnchoredImage, val paragraphTop: Float)
    private data class SideSegment(val top: Float, val bottom: Float, val borders: PdfCellBorders)
    data class Cell(val placement: TablePlacement, val pieces: List<Piece>, val contentHeight: Float, val margins: PdfMargins,
        val widowRanges: List<ClosedFloatingPointRange<Float>>, val rotated: BottomToTopCellText? = null,
        val rectangle: PositionedRectangle? = null, val pictures: List<CellPicture> = emptyList(),
        val paths: List<PositionedRectangle> = emptyList(), val frames: List<PositionedBox> = emptyList(),
        val verticalKeeps: List<ClosedFloatingPointRange<Float>> = emptyList())
    data class Measured(val table: PdfTable, val cells: List<Cell>, val heights: List<Float>, val offsets: List<Float>,
        val topInsets: List<Float>, val customBorders: Boolean, val consistentBorders: Boolean, val closing: Float,
        val keepGroupEnds: List<Int>, val pageBreakRows: Set<Int>, val hasMergedRowGroups: Boolean, val singleCellBorderFlow: Boolean,
        val fittedMixedHorizontalRules: Boolean, val fittedCellOutlineFlow: Boolean, val splitRepeatedOutline: Boolean,
        val bodyPage: PdfPage?, val borderGroup: Any = Any()) {
        val contentEnd: Float get() = offsets.last()
        val height: Float get() = contentEnd + closing
        val frame: Float get() = table.rows.indices.maxOf(::frameAt)

        fun frameFor(cell: Cell) = cell.margins.top + cell.margins.bottom + if (customBorders) topInsets[cell.placement.row] else closing

        fun frameAt(row: Int) = rowCells(row).maxOfOrNull(::frameFor)
            ?: (table.cellMargins.top + table.cellMargins.bottom + if (customBorders) topInsets[row] else closing)

        fun rowCells(index: Int) = cells.filter { it.placement.row == index }

        fun fragmentClosing(row: Int): Float = if (singleCellBorderFlow || fittedMixedHorizontalRules || fittedCellOutlineFlow) {
            table.rows[row].cells.maxOf { it.borders?.bottom?.border?.width ?: 0f }
        } else closing

        fun rowsHeight(first: Int, last: Int): Float =
            if (first == last) heights[first] else offsets[last + 1] - offsets[first]

    }

    fun measure(source: PdfTable, measurer: TextMeasurer, availableWidth: Float, depth: Int = 0, band: Boolean = false,
                bodyPage: PdfPage? = null, allowRowPageBreaks: Boolean = bodyPage != null, frameTable: Boolean = false): Measured {
        require(depth <= 1) { "Only one nested table level is supported" }
        if ((depth > 0 || band) && source.columnWidths.size > 16)
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Wide fixed tables require the main body flow")
        if ((band || depth > 0) && source.requiresWholeNestedRow())
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Splittable rows with nested tables require ordinary body flow")
        if (source.anchoredTopOffset != null && (depth > 0 || band))
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Floating tables require the main body flow")
        if (depth > 0 && source.widthPolicy == PdfTableWidthPolicy.FIT_CONTENTS) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Natural widths in nested tables are not qualified")
        val customBorders = source.rows.any { row -> row.cells.any { it.borders != null } }
        val styles = source.rows.flatMap { it.cells }.flatMap { cell ->
            val exterior = cell.borders?.let { listOfNotNull(it.top, it.right, it.bottom, it.left).map { it.border } }
                ?: listOfNotNull(source.border)
            exterior + cell.continuationSideBorders.flatMap { listOfNotNull(it.left?.border, it.right?.border) }
        }.toSet()
        val consistentBorders = styles.size <= 1
        val complex = depth > 0 || source.rows.any { row -> row.cells.any { cell -> cell.columnSpan != 1 || cell.rowSpan != 1 || cell.blocks.any { it is PdfTable } } }
        val proportionalOutline = customBorders && complex && !consistentBorders && depth == 0 && !band &&
            source.widthPolicy == PdfTableWidthPolicy.AUTO_FIT && source.border == null && styles.map { it.color }.distinct().size == 1 &&
            source.alignment == PdfTableAlignment.LEFT && source.anchoredTopOffset == null && source.preferredWidth?.points != null &&
            source.rows.all { row ->
                row.omittedLeadingColumns == 0 && row.omittedTrailingColumns == 0 && row.continuationParagraph == null &&
                    row.cells.all { cell ->
                        cell.rowSpan == 1 && !cell.protectPreferredWidth && !cell.keepContentUnbroken &&
                            (cell.columnSpan == 1 || cell.columnSpan == source.columnWidths.size) && cell.preferredWidth?.percent != null &&
                            cell.borders?.let { sides ->
                                listOf(sides.top, sides.bottom, sides.left, sides.right).all { it?.lineStyle == PdfLineStyle.SOLID }
                            } == true && cell.blocks.all { it is PdfParagraph }
                    }
            }
        val fittedOutlines = customBorders && !consistentBorders && depth == 0 && !band &&
            (source.widthPolicy == PdfTableWidthPolicy.FIXED || proportionalOutline) &&
            source.border == null && styles.map { it.color }.distinct().size == 1 &&
            source.alignment == PdfTableAlignment.LEFT && source.anchoredTopOffset == null && source.repeatedHeaderRows <= 1 &&
            (proportionalOutline ||
                source.preferredWidth?.points?.let { kotlin.math.abs(it - source.columnWidths.sum()) <= .051f } == true) &&
            styles.all { it.width in 1f..3f } && source.rows.all { row ->
                row.cells.all { cell ->
                    cell.rowSpan == 1 && cell.borders?.let { edges ->
                        (if (proportionalOutline) edges.left?.border == edges.right?.border else edges.left == edges.right) &&
                            listOf(edges.left, edges.right, edges.top, edges.bottom).all {
                            it?.lineStyle == PdfLineStyle.SOLID
                        }
                    } == true
                }
            }
        val narrowTrailingSlot = fittedOutlines && source.columnWidths.last() <= 2f &&
            source.rows.first().omittedTrailingColumns == 0 && source.rows.any { it.omittedTrailingColumns == 1 }
        val completeRepeatedOutline = fittedOutlines && source.repeatedHeaderRows == 1 &&
            source.rows.all { row -> row.omittedLeadingColumns == 0 && row.omittedTrailingColumns == 0 &&
                row.continuationParagraph == null && row.cells.all { cell -> cell.blocks.all { it is PdfParagraph } }
            }
        val independentOutlineHeader = source.repeatedHeaderRows == 1 && source.rows.first().cells.all { cell ->
            cell.rowSpan == 1 && cell.borders?.let { edges ->
                edges.top?.lineStyle == PdfLineStyle.SOLID && edges.bottom?.lineStyle == PdfLineStyle.SOLID
            } == true
        } && styles.all { it.width == .5f || it.width == 1f }
        val splitRepeatedOutline = customBorders && !consistentBorders && depth == 0 && !band && independentOutlineHeader &&
            source.widthPolicy != PdfTableWidthPolicy.FIT_CONTENTS && source.border == null && source.alignment == PdfTableAlignment.LEFT &&
            source.anchoredTopOffset == null && styles.map { it.color }.distinct().size == 1 &&
            source.rows.any { row -> row.cells.any { it.rowSpan > 4 } } && source.rows.all { row ->
                !row.allowSplit && row.exactHeight == null && row.omittedLeadingColumns == 0 && row.omittedTrailingColumns == 0 &&
                    row.continuationParagraph == null && row.cells.isNotEmpty() && row.cells.all { cell ->
                        cell.blocks.all { it is PdfParagraph } && cell.rowSpan <= 8 &&
                            (cell.rowSpan == 1 || canPlaceMergedLabelInFirstFragment(cell)) &&
                            (listOfNotNull(cell.borders) + cell.continuationSideBorders).all { edges ->
                                listOfNotNull(edges.top, edges.right, edges.bottom, edges.left).all { it.lineStyle == PdfLineStyle.SOLID }
                            }
                    }
            }
        val mergedMonoEdges = customBorders && complex && !consistentBorders && depth == 0 && !band && source.widthPolicy != PdfTableWidthPolicy.FIT_CONTENTS &&
            source.border == null && source.alignment != PdfTableAlignment.RIGHT && styles.map { it.color }.distinct().size == 1 &&
            source.rows.all { row -> row.omittedLeadingColumns == 0 &&
                (row.omittedTrailingColumns == 0 || narrowTrailingSlot && row.omittedTrailingColumns == 1) &&
                row.continuationParagraph == null && row.cells.all { cell ->
                    cell.rowSpan <= 4 && (cell.rowSpan == 1 || source.repeatedHeaderRows == 0 || independentOutlineHeader) &&
                        cell.blocks.all { it is PdfParagraph }
                } }
        val savedOmittedGrid = source.hasSavedAutomaticOmittedGrid()
        if (savedOmittedGrid && (depth != 0 || band)) {
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Automatic tables with omitted columns require ordinary body flow")
        }
        val shorterFullSpanGrid = customBorders && complex && !consistentBorders && depth == 0 && !band &&
            source.widthPolicy == PdfTableWidthPolicy.AUTO_FIT && source.alignment == PdfTableAlignment.LEFT &&
            source.preferredWidth == null && source.border != null && source.repeatedHeaderRows == 0 &&
            styles.map { it.color }.distinct().singleOrNull() == source.border.color &&
            source.rows.all { row -> row.omittedLeadingColumns == 0 && row.omittedTrailingColumns == 0 &&
                row.continuationParagraph == null && row.cells.all { it.rowSpan == 1 &&
                    !it.protectPreferredWidth && !it.keepContentUnbroken && it.preferredWidth?.points != null &&
                    it.blocks.all { block -> block is PdfParagraph } }
            } &&
            source.rows.last().cells.singleOrNull()?.let {
                it.columnSpan == source.columnWidths.size && requireNotNull(it.preferredWidth?.points) < source.columnWidths.sum() - .001f
            } == true
        val savedGrid = if ((mergedMonoEdges && !proportionalOutline || splitRepeatedOutline || savedOmittedGrid || shorterFullSpanGrid) &&
            source.widthPolicy == PdfTableWidthPolicy.AUTO_FIT) {
            AutoTableWidths.resolveMixedBorderGrid(source, measurer, availableWidth, savedOmittedGrid, shorterFullSpanGrid)
        } else null
        val table = TableWidthResolver.resolve(savedGrid?.table ?: source, measurer, availableWidth)
        val textRelativeCellFrames = source.textRelativeTopOffset != null && source.widthPolicy == PdfTableWidthPolicy.FIXED
        val horizontalRules = horizontalEdgesOnly(table, depth)
        val horizontalBorders = horizontalRules && styles.map { it.width }.distinct().size == 1
        val fittedMixedHorizontalRules = horizontalRules && !horizontalBorders && !band &&
            table.anchoredTopOffset == null && table.repeatedHeaderRows == 0 &&
            table.preferredWidth?.points?.let { kotlin.math.abs(it - table.columnWidths.sum()) <= .051f } == true &&
            table.rows.all { row -> row.omittedLeadingColumns == 0 && row.omittedTrailingColumns == 0 &&
                row.continuationParagraph == null && row.cells.all { cell ->
                    cell.blocks.all { it is PdfParagraph } &&
                        listOfNotNull(cell.borders?.top, cell.borders?.bottom).all {
                            it.lineStyle == PdfLineStyle.SOLID && it.border.width in .5f..1.5f
                        }
                }
            }
        val savedFullWidthBorderGrid = !consistentBorders && complex && table.border?.let { outline ->
            source.widthPolicy == PdfTableWidthPolicy.FIXED && source.alignment == PdfTableAlignment.LEFT &&
                source.preferredWidth?.points?.let { kotlin.math.abs(it - source.columnWidths.sum()) <= .051f } == true &&
                styles.all { it.color == outline.color && it.width in outline.width..(2 * outline.width) } &&
                table.rows.all { row -> row.cells.isNotEmpty() && row.cells.all { cell ->
                    cell.rowSpan <= 8 && cell.continuationSideBorders.isEmpty() &&
                        cell.borders?.let { edges ->
                            edges.left?.border == outline && edges.right?.border == outline &&
                                listOf(edges.top, edges.bottom, edges.left, edges.right).all { it?.lineStyle == PdfLineStyle.SOLID }
                        } == true
                } }
        } == true
        val separatedHorizontalRows = customBorders && complex && !consistentBorders && depth == 0 && !band &&
            !mergedMonoEdges && source.widthPolicy != PdfTableWidthPolicy.FIT_CONTENTS && source.repeatedHeaderRows == 0 &&
            !horizontalBorders && table.rows.size > 1 && (savedOmittedGrid || shorterFullSpanGrid || savedFullWidthBorderGrid ||
                source.border != null && table.rows.any { row ->
                    val edges = row.cells.firstOrNull()?.borders
                    val stroke = edges?.top
                    stroke != null && stroke.lineStyle == PdfLineStyle.SOLID && stroke.border != source.border &&
                        edges == PdfCellBorders(stroke, stroke, stroke, stroke) &&
                        row.cells.all { it.borders == edges }
                }) && table.rows.all { row ->
                row.omittedLeadingColumns == 0 && (row.omittedTrailingColumns == 0 || savedOmittedGrid) && row.continuationParagraph == null &&
                row.cells.all { (it.rowSpan == 1 || savedFullWidthBorderGrid) && it.borders != null && it.blocks.all { block -> block is PdfParagraph } }
            }
        val equalWidthHorizontalMerges = customBorders && complex && !consistentBorders && depth == 0 && !band &&
            source.widthPolicy == PdfTableWidthPolicy.FIXED && source.repeatedHeaderRows == 0 &&
            table.rows.size > 1 && (styles.map { it.width } + listOfNotNull(source.border?.width)).distinct().size == 1 &&
            table.rows.all { row -> row.omittedLeadingColumns == 0 && row.omittedTrailingColumns == 0 &&
                row.continuationParagraph == null && row.cells.all { cell ->
                    cell.rowSpan == 1 && cell.blocks.all { it is PdfParagraph } &&
                        cell.borders?.let { edges ->
                            listOf(edges.top, edges.right, edges.bottom, edges.left).all { edge ->
                                edge?.lineStyle == PdfLineStyle.SOLID || edge == null && source.border != null
                            }
                        } == true
                }
            }
        val fixedMixedSpanningEdges = customBorders && complex && !consistentBorders && depth == 0 && !band &&
            source.widthPolicy == PdfTableWidthPolicy.FIXED && source.alignment == PdfTableAlignment.LEFT &&
            source.anchoredTopOffset == null && source.repeatedHeaderRows == 0 &&
            table.rows.any { it.omittedTrailingColumns == 1 } && table.rows.any { it.cells.any { cell -> cell.rowSpan > 1 } } &&
            styles.all { it.width in .5f..1f } && styles.map { it.color }.distinct().size <= 2 &&
            table.rows.all { row ->
                row.exactHeight == null && row.omittedLeadingColumns == 0 && row.omittedTrailingColumns <= 1 &&
                    row.continuationParagraph == null && row.cells.all { cell ->
                        cell.rowSpan <= 4 && cell.blocks.all { it is PdfParagraph } &&
                            (listOfNotNull(cell.borders) + cell.continuationSideBorders).all { edges ->
                                listOfNotNull(edges.top, edges.right, edges.bottom, edges.left).all { it.lineStyle == PdfLineStyle.SOLID }
                            }
                    }
            }
        val singleCellBorderFlow = customBorders && !consistentBorders && depth == 0 && !band &&
            supportsSingleCellBorderFlow(table)
        if (customBorders && complex && !consistentBorders && !horizontalBorders && !fittedMixedHorizontalRules &&
            !mergedMonoEdges && !separatedHorizontalRows && !equalWidthHorizontalMerges && !fixedMixedSpanningEdges &&
            !singleCellBorderFlow && !splitRepeatedOutline) {
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Conflicting custom borders with merged or nested cells are not qualified")
        }
        val topInsets = if (separatedHorizontalRows || fittedMixedHorizontalRules) resolvedHorizontalInsets(table) else table.rows.map { row ->
            maxOf(table.border?.width ?: 0f, row.cells.maxOfOrNull { it.borders?.top?.border?.width ?: 0f } ?: 0f)
        }
        val heights = MutableList(table.rows.size) { table.rows[it].exactHeight ?: table.rows[it].minimumHeight ?: 0f }
        fun grow(row: Int, needed: Float) {
            val exact = table.rows[row].exactHeight
            if (exact == null) heights[row] = maxOf(heights[row], needed)
            else if (needed > exact + .001f)
                overflow("Cell content exceeds its fixed row height; required=$needed pt; available=$exact pt")
        }
        val ordinaryParagraphRows = !band && depth == 0 &&
            table.rows.none { row -> row.omittedLeadingColumns != 0 || row.omittedTrailingColumns != 0 ||
                row.cells.any { cell -> cell.blocks.any { it !is PdfParagraph } } }
        val keepGroupEnds = table.rows.indices.toMutableList()
        val placements = table.placements()
        val hasVerticalSpans = placements.any { it.cell.rowSpan > 1 }
        val canBreakBetweenRows = allowRowPageBreaks && ordinaryParagraphRows && source.anchoredTopOffset == null
        val pageBreakRows = if (canBreakBetweenRows) placements.mapNotNullTo(mutableSetOf()) { placement ->
            val first = placement.cell.printableBlocks.firstOrNull() as? PdfParagraph
            placement.row.takeIf { placement.column == 0 && first?.format?.pageBreakBefore == true &&
                it > table.repeatedHeaderRows && placements.none { other -> other.row < it && other.row + other.cell.rowSpan > it } }
        } else emptySet()
        val canKeepParagraphs = ordinaryParagraphRows &&
            if (table.repeatedHeaderRows == 0) !hasVerticalSpans || source.anchoredTopOffset == null
            else canBreakBetweenRows && !hasVerticalSpans
        val hasMergedRowGroups = mergedMonoEdges && table.widthPolicy == PdfTableWidthPolicy.FIXED &&
            (table.repeatedHeaderRows == 0 || independentOutlineHeader) && hasVerticalSpans
        if (hasMergedRowGroups) {
            for (placement in placements) {
                val last = placement.row + placement.cell.rowSpan - 1
                for (row in placement.row until last) keepGroupEnds[row] = maxOf(keepGroupEnds[row], last)
            }
        }
        if (canKeepParagraphs) {
            // A continuation of a vertical merge still owns its column. The first stored cell on that row may be farther right.
            for (placement in placements) {
                if (placement.column != 0 || placement.row == table.rows.lastIndex) continue
                PageLayouter.checkCancellation()
                val leading = placement.cell.printableBlocks.firstOrNull() as? PdfParagraph
                if (leading?.format?.keepWithNext == true && placement.row + 1 !in pageBreakRows)
                    keepGroupEnds[placement.row] = maxOf(keepGroupEnds[placement.row], placement.row + 1)
            }
        }
        // A keep can overlap a merged row boundary. Resolve the whole group after collecting both policies.
        for (row in keepGroupEnds.lastIndex - 1 downTo 0) {
            keepGroupEnds[row] = keepGroupEnds[keepGroupEnds[row]]
        }
        val frame = table.cellMargins.top + table.cellMargins.bottom + (table.border?.width ?: 0f)
        val paddedMarkers = depth == 0 && !band
        // Retain clearance even when a wider neighboring stroke wins edge resolution.
        val markerClearance = if (paddedMarkers) (styles.maxOfOrNull { it.width } ?: 0f) / 2f else 0f
        val cells = placements.map { placement ->
            PageLayouter.checkCancellation()
            val margins = placement.cell.margins ?: table.cellMargins
            val leftMarkerAllowance = if (paddedMarkers) (margins.left - markerClearance).coerceAtLeast(0f) else 0f
            val adjustment = savedGrid?.lineWidthAdjustments?.get(placement.row to placement.column) ?: 0f
            val width = table.columnWidths.subList(placement.column, placement.column + placement.cell.columnSpan).sum() -
                margins.left - margins.right + adjustment
            if (!width.isFinite() || width <= 0f) overflow("Cell margins leave no content width")
            if (placement.cell.textDirection == PdfCellTextDirection.BOTTOM_TO_TOP) {
                if (band || depth != 0 || source.widthPolicy != PdfTableWidthPolicy.FIXED || source.anchoredTopOffset != null)
                    throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Rotated table cells require a fixed ordinary body table")
                val rotated = BottomToTopCellText.measure(placement.cell, width, measurer)
                val length = rotated?.length ?: 0f
                if (placement.cell.rowSpan == 1) grow(placement.row, length + margins.top + margins.bottom +
                    if (customBorders) topInsets[placement.row] else (table.border?.width ?: 0f))
                return@map Cell(placement, emptyList(), length, margins, emptyList(), rotated)
            }
            val pieces = mutableListOf<Piece>()
            val widowRanges = mutableListOf<ClosedFloatingPointRange<Float>>()
            val verticalKeeps = mutableListOf<ClosedFloatingPointRange<Float>>()
            var top = 0f
            var after = 0f
            var positionedNested: Piece? = null
            var keepStart: Float? = null
            var rectangle: PositionedRectangle? = null
            val pictures = mutableListOf<CellPicture>()
            val paths = mutableListOf<PositionedRectangle>()
            val frames = mutableListOf<PositionedBox>()
            val contents = placement.cell.printableBlocks
            val anchoredFrames = mutableMapOf<Int, PdfTextBox>()
            val blocks = if (contents.none { it is PdfTextBox }) contents else buildList {
                for (block in contents) {
                    if (block is PdfTextBox) anchoredFrames[lastIndex] = block else add(block)
                }
            }
            val checksWrappingText = !band && blocks.any { block ->
                block is PdfParagraph && block.anchoredImages.any { it.anchorAtCellContentTop && it.wrap == PdfImageWrap.BOTH }
            }

            fun addPaths(paragraph: PdfParagraph, anchorTop: Float) {
                if (paragraph.cellPaths.isEmpty()) return
                if (depth != 0 || band || bodyPage == null || placement.cell.rowSpan != 1 ||
                    source.repeatedHeaderRows != 0 || source.anchoredTopOffset != null || paragraph.format.textDirection != null)
                    throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Cell-relative paths require an ordinary body table")
                paths += paragraph.cellPaths.map { path ->
                    PositionedRectangle(path.left, anchorTop + path.top, path.width, path.height, path.fill, path.border,
                        fillPath = path.path, drawingOrder = path.drawingOrder)
                }
            }

            for ((blockIndex, block) in blocks.withIndex()) {
                when (block) {
                    is PdfParagraph -> {
                        if (block.runs.any { it is PdfPageBreak })
                            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Inline page breaks inside table cells are not qualified")
                        // Word honors page-break-before only on the first paragraph of the leftmost cell.
                        val pageBreak = block.format.pageBreakBefore && (!canBreakBetweenRows ||
                            placement.column == 0 && blockIndex == 0 && placement.row !in pageBreakRows)
                        if (block.format.keepWithNext && !canKeepParagraphs || pageBreak)
                            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Paragraph pagination rules inside table cells are not qualified")
                        val shapeFree = (if (block.anchoredImages.isEmpty()) block.withCellRectangle(null) else {
                            val bandPictures = band && depth == 0 && block.anchoredImages.all {
                                it.cellRelative && it.wrap == PdfImageWrap.NONE && !it.anchorAtCellContentTop
                            }
                            val leadingCell = blockIndex == 0 && placement.column == 0
                            val bodyPictures = bodyPage != null && depth == 0 &&
                                placement.cell.rowSpan == 1 && source.repeatedHeaderRows == 0 && source.anchoredTopOffset == null &&
                                block.anchoredImages.all { image ->
                                    image.cellRelative && image.link == null && image.wrapInsets == null &&
                                        image.drawingOrder?.layer != PdfDrawingLayer.BACKGROUND &&
                                        (image.wrap == PdfImageWrap.NONE || (leadingCell || image.anchorAtCellContentTop) &&
                                            image.top >= 0f && block.anchoredImages.size == 1)
                                } &&
                                block.cellRectangle == null && block.listLabel == null && block.contents == null && block.lines.isEmpty()
                            if (!bandPictures && !bodyPictures)
                                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Cell pictures require a qualified page-band or body cell")
                            block.copy(anchoredImages = emptyList())
                        }).withCellPaths(emptyList())
                        val blankBandCell = depth == 0 && band && isPlainEmptyParagraph(block)
                        val layoutWidth = if (width >= 1f) width else {
                            if (!blankBandCell) throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW,
                                "Cell content width is below the layout minimum; required=1.0 pt; available=$width pt")
                            // An undecorated blank can retain its line metrics inside a sub-point spacer column.
                            1f
                        }
                        val content = when {
                            blankBandCell -> normalizeBlankBandCell(shapeFree, layoutWidth, measurer)
                            depth == 0 && !band -> wrapOverwideLeadingSpaces(
                                suppressOverwideBlankSpaces(shapeFree, layoutWidth, measurer), layoutWidth, measurer)
                            else -> shapeFree
                        }
                        val cellParagraph = if (band && depth == 0) FlowLayouter.paragraphWithRtlTabPrefix(content, layoutWidth, measurer) else content
                        val p = FlowLayouter.paragraph(cellParagraph, layoutWidth, measurer, previous = blocks.getOrNull(blockIndex - 1) as? PdfParagraph,
                            next = blocks.getOrNull(blockIndex + 1) as? PdfParagraph, owner = block, permitMarginOverflow = true,
                            leftMarkerAllowance = leftMarkerAllowance, fixedBodyCell = !band && depth == 0 &&
                                source.widthPolicy == PdfTableWidthPolicy.FIXED && placement.cell.columnSpan == 1,
                            pageBandCell = band && depth == 0, fixedFrameCell = frameTable)
                        if (p.lines.size > 1 && block.format.keepLines && !canKeepParagraphs)
                            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Paragraph pagination rules inside table cells are not qualified")
                        var before = ParagraphSpacing.before(block, after, blockIndex == 0)
                        positionedNested?.let { occupied ->
                            val paragraphEnd = top + before + p.height() + ParagraphSpacing.after(block, blockIndex == blocks.lastIndex)
                            if (paragraphEnd > occupied.top + .001f) {
                                pieces += occupied
                                top = occupied.top + occupied.height
                                positionedNested = null
                                before = ParagraphSpacing.before(block, 0f, atStart = false)
                            }
                        }
                        top += before
                        val paragraphTop = top
                        if (!band) pictures += block.anchoredImages.map { image ->
                            CellPicture(image, if (image.anchorBeforeParagraphSpacing) paragraphTop - before else paragraphTop)
                        }
                        addPaths(block, paragraphTop)
                        anchoredFrames[blockIndex]?.let { box ->
                            val bleed = (box.border?.width ?: 0f) / 2f
                            val fixedEmptyLeadingCell = textRelativeCellFrames && placement.column == 0 &&
                                placement.cell.columnSpan == 1 && table.rows[placement.row].exactHeight != null &&
                                blocks.size == 1 && isPlainEmptyParagraph(block) && box.top >= bleed &&
                                box.left >= bleed && box.left + box.width + bleed <= width + .001f
                            if (depth != 0 || band || bodyPage == null || placement.cell.rowSpan != 1 ||
                                source.repeatedHeaderRows != 0 || source.anchoredTopOffset != null && !fixedEmptyLeadingCell)
                                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Cell text frames require an ordinary body table")
                            val measured = BoxLayouter.layout(box.positionedInline(bleed, bleed), bodyPage, 0f, measurer)
                            // A cell anchor starts above any space before the owning text.
                            frames += measured.copy(x = box.left, top = paragraphTop - before + box.top)
                        }
                        block.cellRectangle?.let { shape ->
                            val row = table.rows[placement.row]
                            val ordinaryRuns = shapeFree.runs.all {
                                it is PdfTextRun && it.navigation == null || it is PdfLineBreak || it is PdfTab
                            }
                            if (depth != 0 || band || rectangle != null || block.anchoredImages.isNotEmpty() ||
                                placement.cell.columnSpan != 1 || placement.cell.rowSpan != 1 || row.allowSplit || row.splitOversized ||
                                placement.cell.verticalAlignment != PdfVerticalAlignment.TOP || !ordinaryRuns ||
                                block.listLabel != null || block.contents != null || block.format.textDirection != null ||
                                block.background != null || block.pageOffset != null || block.borders != null || block.lines.isNotEmpty())
                                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT,
                                    "Cell-relative rectangles require one ordinary text anchor in an unsplit body cell")
                            val bleed = (shape.border?.width ?: 0f) / 2f
                            val leading = minOf(margins.left + shape.left, shape.top)
                            if (leading < bleed)
                                overflow("Cell rectangle stroke exceeds leading clearance; required=$bleed pt; available=$leading pt")
                            val right = shape.left + shape.width + bleed
                            val room = width + margins.right
                            if (right > room + .001f)
                                overflow("Cell rectangle exceeds horizontal clearance; required=$right pt; available=$room pt")
                            rectangle = PositionedRectangle(shape.left, paragraphTop + shape.top, shape.width, shape.height, shape.fill, shape.border)
                        }
                        for ((index, line) in p.lines.withIndex()) {
                            val textRight = if (checksWrappingText && content.format.alignment == PdfAlignment.LEFT &&
                                content.format.textDirection == null && content.borders == null && content.background == null &&
                                line.all { it is PositionedText && !it.decoration && it.navigation == null &&
                                    it.background == null && it.style.background == null && it.style.runBorder == null &&
                                    !it.style.underline && !it.style.strikethrough }) {
                                line.filterIsInstance<PositionedText>().maxOfOrNull { text ->
                                    val ink = measurer.ink(text.text, text.style)
                                    text.x + maxOf(ink.width, ink.inkRight)
                                }
                            } else null
                            pieces += Piece(top, p.heights[index], line, textRight,
                                beginsLaterParagraph = blockIndex > 0 && index == 0)
                            top += p.heights[index]
                        }
                        if (block.format.keepLines && p.lines.size > 1) {
                            widowRanges += paragraphTop..top
                            if (placement.cell.rowSpan > 1) verticalKeeps += paragraphTop..top
                        } else if (block.format.widowControl && p.lines.size > 1) {
                            widowRanges += paragraphTop..(paragraphTop + p.heights[0] + p.heights[1])
                            if (p.lines.size > 2) widowRanges += (top - p.heights.last() - p.heights[p.heights.lastIndex - 1])..top
                        }
                        if (canKeepParagraphs && block.format.keepWithNext && blocks.getOrNull(blockIndex + 1) is PdfParagraph) {
                            keepStart = keepStart ?: paragraphTop
                        } else {
                            keepStart?.let { start ->
                                val end = if (block.format.keepLines) top else paragraphTop + (p.heights.firstOrNull() ?: 0f)
                                widowRanges += start..end
                            }
                            keepStart = null
                        }
                        after = ParagraphSpacing.after(block, blockIndex == blocks.lastIndex)
                        top += after
                    }
                    is PdfTable -> {
                        if (block.widthPolicy == PdfTableWidthPolicy.FIT_CONTENTS) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Natural widths in nested tables are not qualified")
                        // A nested table's explicit indentation can consume the parent's right
                        // padding, but its border must remain inside the parent cell.
                        val offset = block.textRelativeTopOffset
                        val floating = block.isPositionedCellTable() && depth == 0 && !band && placement.cell.rowSpan == 1 &&
                            placement.cell.verticalAlignment == PdfVerticalAlignment.TOP && !placement.cell.omitTrailingEmptyParagraph &&
                            blocks.count { it is PdfTable } == 1 && blocks.filterIsInstance<PdfParagraph>().all {
                                isPlainEmptyParagraph(it) && it.cellPaths.isEmpty() && it.cellRectangle == null
                            }
                        if (offset != null && !floating)
                            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Positioned nested tables require a blank parent cell")
                        val child = measure(if (floating) block.withTextRelativeTopOffset(null) else block, measurer, width, depth + 1)
                        checkWidth(child.table, width + margins.right, 0f)
                        val elements = mutableListOf<PositionedElement>()
                        slice(child, 0f, child.contentEnd, child.table.leftIndent, 0f, elements)
                        val childTop = top + (offset ?: 0f)
                        val piece = Piece(childTop, child.height, elements)
                        // Complete blank lines can fit above the positioned child inside its cell.
                        if (floating) positionedNested = piece else {
                            pieces += piece
                            top += child.height
                        }
                        after = 0f
                    }
                    is PdfImage -> error("Cell images belong inside paragraphs")
                    is PdfTextBox -> error("Cell frames are measured with their owning paragraph")
                }
            }
            positionedNested?.let {
                pieces += it
                top = maxOf(top, it.top + it.height)
            }
            if (placement.cell.omitTrailingEmptyParagraph) {
                // Word hides the last paragraph mark but retains drawings attached to that location.
                val mark = placement.cell.blocks.last() as PdfParagraph
                addPaths(mark, top + ParagraphSpacing.before(mark, after, atStart = blocks.isEmpty()))
            }
            val cellFrame = margins.top + margins.bottom + if (customBorders) topInsets[placement.row] else (table.border?.width ?: 0f)
            if (placement.cell.rowSpan == 1) {
                val exact = table.rows[placement.row].exactHeight
                if (exact != null && ordinaryParagraphRows && placement.cell.verticalAlignment == PdfVerticalAlignment.TOP &&
                    pictures.isEmpty() && rectangle == null && paths.isEmpty() && frames.isEmpty() && top + cellFrame > exact + .001f) {
                    val available = exact - cellFrame
                    if (top - after <= available + .001f) {
                        // Word suppresses the part of the unpainted final paragraph spacing that cannot fit.
                        top = maxOf(top - after, available)
                    } else if (fitExactRowBlankTail(blocks, pieces, available, measurer) ||
                        source.widthPolicy == PdfTableWidthPolicy.FIXED && placement.cell.columnSpan == 1 &&
                        clipExactRowPicture(blocks, pieces, available)) {
                        top = available
                    }
                }
                grow(placement.row, top + cellFrame)
            }
            Cell(placement, pieces, top, margins, widowRanges.sortedBy { it.start }, rectangle = rectangle, pictures = pictures, paths = paths, frames = frames,
                verticalKeeps = verticalKeeps)
        }.toMutableList()
        val pictures = cells.flatMap(Cell::pictures)
        if (pictures.size > 16)
            throw PdfRenderException(PdfFailureCode.RESOURCE_LIMIT, "Floating cell picture count exceeds the table limit")
        if (pictures.size > 1 && pictures.any { it.anchor.wrap != PdfImageWrap.NONE })
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Several floating pictures in a table require unwrapped anchors")
        for (row in heights.indices) if (heights[row] == 0f) {
            grow(row, if (customBorders) table.cellMargins.top + table.cellMargins.bottom + topInsets[row] else frame)
        }
        for ((cellIndex, cell) in cells.withIndex()) {
            if (cell.placement.cell.rowSpan <= 1) continue
            val start = cell.placement.row
            val end = start + cell.placement.cell.rowSpan
            val cellFrame = cell.margins.top + cell.margins.bottom + if (customBorders) topInsets[cell.placement.row] else (table.border?.width ?: 0f)
            val continuationRow = table.rows[end - 1]
            val continuation = continuationRow.continuationParagraph
            if (cell.placement.cell.rowSpan == 2 && continuation != null) {
                PageLayouter.checkCancellation()
                grow(start, cell.contentHeight + cellFrame)
                val horizontalMargins = cell.margins.left + cell.margins.right
                val verticalMargins = cell.margins.top + cell.margins.bottom
                val markHeight = FlowLayouter.paragraph(continuation, table.columnWidths.sum() - horizontalMargins, measurer).height()
                val markSpace = continuation.spaceBefore + markHeight + continuation.spaceAfter + verticalMargins
                grow(end - 1, markSpace + continuationRow.continuationTopBorder)
                continue
            }
            val rowsHeight = heights.subList(start, end).sum()
            val deficit = cell.contentHeight + cellFrame - rowsHeight
            if (deficit > .001f && ordinaryParagraphRows && table.rows[end - 1].exactHeight != null &&
                table.rows.subList(start, end).all { it.exactHeight != null || it.minimumHeight != null } &&
                cell.placement.cell.verticalAlignment == PdfVerticalAlignment.TOP &&
                cell.pictures.isEmpty() && cell.rectangle == null && cell.paths.isEmpty() && cell.frames.isEmpty()) {
                val pieces = cell.pieces.toMutableList()
                val available = rowsHeight - cellFrame
                if (fitExactRowBlankTail(cell.placement.cell.printableBlocks, pieces, available, measurer) ||
                    table.rows.subList(start, end).all { it.exactHeight != null } &&
                    canPlaceMergedLabelInFirstFragment(cell.placement.cell) &&
                    fitExactMergedTextTail(pieces, available, measurer)) {
                    cells[cellIndex] = cell.copy(pieces = pieces, contentHeight = rowsHeight - cellFrame)
                    continue
                }
            }
            if (deficit > 0f) grow(end - 1, heights[end - 1] + deficit)
        }
        val offsets = mutableListOf(0f)
        heights.forEach { offsets += offsets.last() + it }
        if (textRelativeCellFrames) {
            for (cell in cells) for (frame in cell.frames) {
                val row = cell.placement.row
                val stroke = (frame.box.border?.width ?: 0f) / 2f
                val bottom = offsets[row] + topInsets[row] + cell.margins.top + frame.top +
                    maxOf(frame.box.height, frame.contentHeight) + stroke
                if (bottom > offsets.last() + .001f)
                    overflow("A text frame extends past the floating table; required=$bottom pt; available=${offsets.last()} pt")
            }
        }
        val fittedCellOutlineFlow = mergedMonoEdges && narrowTrailingSlot || completeRepeatedOutline || splitRepeatedOutline
        val terminalClosing = if (customBorders) maxOf(table.border?.width ?: 0f, cells.filter { it.placement.row + it.placement.cell.rowSpan == table.rows.size }.maxOfOrNull { cell ->
            cell.placement.cell.borders?.bottom?.border?.width ?: if (cell.placement.cell.borders == null) table.border?.width ?: 0f else 0f
        } ?: 0f) else table.border?.width ?: 0f
        // At a page break the visible half of the outgoing row's last rule must fit too.
        val closing = if (fittedCellOutlineFlow) maxOf(terminalClosing,
            cells.maxOf { (it.placement.cell.borders?.bottom?.border?.width ?: 0f) / 2f }) else terminalClosing
        return Measured(table, cells, heights, offsets, topInsets, customBorders, consistentBorders, closing, keepGroupEnds, pageBreakRows,
            hasMergedRowGroups, singleCellBorderFlow, fittedMixedHorizontalRules, fittedCellOutlineFlow, splitRepeatedOutline, bodyPage)
    }

    private fun canPlaceMergedLabelInFirstFragment(cell: PdfTableCell): Boolean {
        val paragraph = cell.printableBlocks.singleOrNull() as? PdfParagraph ?: return false
        return cell.verticalAlignment in setOf(PdfVerticalAlignment.CENTER, PdfVerticalAlignment.TOP) &&
            ordinaryMergedParagraph(paragraph)
    }

    private fun ordinaryMergedParagraph(paragraph: PdfParagraph): Boolean =
        paragraph.format.textDirection == null && paragraph.listLabel == null && paragraph.contents == null &&
            paragraph.endDestinations.isEmpty() && paragraph.anchoredImages.isEmpty() && paragraph.cellPaths.isEmpty() &&
            paragraph.cellRectangle == null && paragraph.borders == null && paragraph.background == null &&
            paragraph.lines.isEmpty() && paragraph.runs.all { run ->
                run is PdfTextRun && run.navigation?.link == null && run.semantics == null
            }

    private fun fitExactRowBlankTail(blocks: List<PdfBlock>, pieces: MutableList<Piece>, available: Float,
        measurer: TextMeasurer): Boolean {
        val blank = blocks.lastOrNull() as? PdfParagraph ?: return false
        if (blocks.size < 2 || pieces.size < 2 || !isPlainEmptyParagraph(blank) ||
            blank.format.keepWithNext || blank.format.keepLines || blank.contents != null) return false
        fun unpainted(piece: Piece): Boolean = piece.elements.all { element ->
            element is PositionedText && element.text.isBlank() && element.navigation == null &&
                element.background == null && element.runBorderBox == null && element.span == null && !element.decoration
        }
        if (!unpainted(pieces.last())) return false
        if (blocks.all { it is PdfParagraph && isPlainEmptyParagraph(it) } && pieces.all(::unpainted)) {
            pieces.clear()
            return true
        }
        val lastPaintedIndex = pieces.indexOfLast { !unpainted(it) }
        if (lastPaintedIndex < 0) return false
        val last = pieces[lastPaintedIndex]
        val remaining = available - last.top
        if (remaining <= .001f || remaining < last.height - .5f) return false
        val inkBottom = FlowLayouter.textInkBottom(last.elements, measurer) ?: return false
        if (inkBottom > remaining + .001f || last.elements.any { it !is PositionedText || it.runBorderBox != null }) return false
        // An exact bottom edge can omit trailing blank paragraphs and the unused descent of the last painted line.
        pieces.subList(lastPaintedIndex + 1, pieces.size).clear()
        if (remaining < last.height) pieces[lastPaintedIndex] = last.copy(height = remaining)
        return true
    }

    private fun fitExactMergedTextTail(pieces: MutableList<Piece>, available: Float, measurer: TextMeasurer): Boolean {
        val last = pieces.lastOrNull() ?: return false
        val room = available - last.top
        if (room <= .001f || last.elements.any { it !is PositionedText || it.runBorderBox != null || it.navigation != null })
            return false
        val inkBottom = FlowLayouter.textInkBottom(last.elements, measurer) ?: return false
        if (inkBottom > room + .001f) return false
        // Word retains the fixed merged height when the visible glyphs fit above its lower border.
        if (last.height > room) pieces[pieces.lastIndex] = last.copy(height = room)
        return true
    }

    private fun blankUnadorned(paragraph: PdfParagraph): Boolean = paragraph.listLabel == null &&
        paragraph.format.textDirection == null && paragraph.endDestinations.isEmpty() && paragraph.runs.all { run ->
            run is PdfTextRun && run.text.all { it == ' ' } && run.navigation == null && run.semantics == null &&
                !run.style.underline && !run.style.strikethrough && run.style.background == null
        }

    private fun isPlainEmptyParagraph(paragraph: PdfParagraph): Boolean = blankUnadorned(paragraph) &&
        paragraph.background == null && paragraph.pageOffset == null && paragraph.borders == null &&
        paragraph.lines.isEmpty() && paragraph.anchoredImages.isEmpty()

    private fun normalizeBlankBandCell(paragraph: PdfParagraph, width: Float, measurer: TextMeasurer): PdfParagraph {
        val format = paragraph.format
        val positioned = if (format.leftIndent + format.rightIndent + maxOf(0f, format.firstLineIndent) >= width)
            paragraph.copy(format = format.copy(leftIndent = 0f, rightIndent = 0f, firstLineIndent = 0f)) else paragraph
        return suppressOverwideBlankSpaces(positioned, width, measurer)
    }

    private fun suppressOverwideBlankSpaces(paragraph: PdfParagraph, width: Float, measurer: TextMeasurer): PdfParagraph {
        val format = paragraph.format
        if (paragraph.underlineTrailingSpaces != null || !blankUnadorned(paragraph)) return paragraph
        val available = width - format.leftIndent - format.rightIndent - format.firstLineIndent
        val measured = paragraph.runs.sumOf { measurer.measure((it as PdfTextRun).text, it.style).width.toDouble() }
        return if (measured > available && available > 0f) paragraph.withUnderlineTrailingSpaces(false) else paragraph
    }

    private fun wrapOverwideLeadingSpaces(paragraph: PdfParagraph, width: Float, measurer: TextMeasurer): PdfParagraph {
        val format = paragraph.format
        if (!paragraph.wrapOverwideLeadingSpaces || format.alignment != PdfAlignment.LEFT || format.textDirection != null ||
            paragraph.listLabel != null || paragraph.contents != null || paragraph.background != null || paragraph.borders != null ||
            paragraph.lines.isNotEmpty() || paragraph.endDestinations.isNotEmpty() || paragraph.explicitLineBreaksOnly)
            return paragraph

        val runs = paragraph.runs.filterIsInstance<PdfTextRun>()
        if (runs.size != paragraph.runs.size) return paragraph
        val firstTextIndex = runs.indexOfFirst { run -> run.text.any { it != ' ' } }
        if (firstTextIndex < 0) return paragraph
        val firstText = runs[firstTextIndex]
        val leading = firstText.text.takeWhile { it == ' ' }
        val prefix = runs.take(firstTextIndex) + listOfNotNull(leading.takeIf { it.isNotEmpty() }?.let { firstText.copy(text = it) })
        val style = prefix.firstOrNull()?.style ?: return paragraph
        if (prefix.any { run -> run.navigation != null || run.semantics != null || run.style != style } ||
            style.size != firstText.style.size || style.runBorder != null ||
            style.baselineShift != 0f || style.background != null || style.underline || style.strikethrough)
            return paragraph
        val available = width - format.leftIndent - format.rightIndent - format.firstLineIndent
        if (available <= 0f) return paragraph
        val measured = prefix.sumOf { measurer.measure(it.text, style).width.toDouble() }
        if (measured <= available + .001f || measured > 2f * available) return paragraph

        // Word advances one empty line when an unpainted prefix consumes the entire first line.
        return paragraph.copy(runs = listOf(PdfLineBreak(style), firstText.copy(text = firstText.text.drop(leading.length))) +
            runs.drop(firstTextIndex + 1))
    }

    private fun resolvedHorizontalInsets(table: PdfTable): List<Float> {
        val tops = Array(table.rows.size) { arrayOfNulls<PdfEdgeStroke>(table.columnWidths.size) }
        val bottoms = Array(table.rows.size) { arrayOfNulls<PdfEdgeStroke>(table.columnWidths.size) }
        for (placement in table.placements()) {
            val borders = requireNotNull(placement.cell.borders)
            val lastRow = placement.row + placement.cell.rowSpan - 1
            for (column in placement.column until placement.column + placement.cell.columnSpan) {
                tops[placement.row][column] = borders.top
                bottoms[lastRow][column] = borders.bottom
            }
        }
        return table.rows.indices.map { row ->
            var result = table.border?.width ?: 0f
            for (column in table.columnWidths.indices) {
                val top = tops[row][column]
                val previous = bottoms.getOrNull(row - 1)?.get(column)
                val winner = if (previous != null && (top == null || previous.priority >= top.priority)) previous else top
                result = maxOf(result, winner?.border?.width ?: 0f)
            }
            result
        }
    }

    private fun horizontalEdgesOnly(table: PdfTable, depth: Int): Boolean =
        depth == 0 && table.widthPolicy == PdfTableWidthPolicy.FIXED && table.border == null &&
            table.rows.all { row ->
                row.cells.all { cell ->
                    val borders = cell.borders
                    cell.rowSpan == 1 && borders != null && borders.left == null && borders.right == null &&
                        cell.blocks.none { it is PdfTable }
                }
            }

    fun slice(layout: Measured, from: Float, until: Float, x: Float, top: Float, target: MutableList<PositionedElement>, closeStart: Boolean = false, closeEnd: Boolean = false) {
        val table = layout.table
        for (cell in layout.cells) {
            val start = layout.offsets[cell.placement.row]
            val end = layout.offsets[cell.placement.row + cell.placement.cell.rowSpan]
            val a = maxOf(start, from)
            val b = minOf(end, until)
            if (a >= b - 0.001f) continue
            val alignment = cell.placement.cell.verticalAlignment
            val splitMerge = layout.splitRepeatedOutline && cell.placement.cell.rowSpan > 1 && (a > start + .001f || b < end - .001f)
            if (splitMerge && a <= start + .001f) {
                val required = layout.frameFor(cell) + cell.contentHeight
                val available = b - a
                if (available < required - .001f)
                    overflow("Merged label exceeds its first page fragment; required=$required pt; available=$available pt")
            }
            if (!splitMerge && alignment != PdfVerticalAlignment.TOP && (start < from - .001f || end > until + .001f))
                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Vertical alignment across page fragments is not qualified")
            // Word centers a merged label in its first page fragment; subsequent pages carry only the cell edges and fill.
            val alignedEnd = if (splitMerge) b else end
            val spare = maxOf(0f, alignedEnd - start - layout.frameFor(cell) - cell.contentHeight)
            val shift = verticalShift(alignment, spare)
            val inset = if (layout.customBorders) layout.topInsets[cell.placement.row] else layout.closing
            val contentStart = start + inset + cell.margins.top + shift
            if (cell.verticalKeeps.any { range ->
                    // A boundary may cut the merge after the kept paragraph, but not between its lines.
                    val low = contentStart + range.start + .001f
                    val high = contentStart + range.endInclusive - .001f
                    from > low && from < high || until > low && until < high
                }) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Kept lines in a vertically merged cell cross a page boundary")
            val left = x + table.columnWidths.take(cell.placement.column).sum()
            val width = table.columnWidths.subList(cell.placement.column, cell.placement.column + cell.placement.cell.columnSpan).sum()
            if (layout.customBorders) {
                strokeFrame(layout, cell.placement.cell,
                    PositionedRectangle(left, top + a - from, width, b - a, cell.placement.cell.background, null), top + b - from,
                    a == start || closeStart && a == from, b == end || closeEnd && b == until,
                    if (b == layout.contentEnd || closeEnd && b == until) layout.closing else 0f, target,
                    continuationSegments(layout, cell.placement, a, b))
            } else target += PositionedRectangle(left, top + a - from + layout.closing / 2, width, b - a, cell.placement.cell.background, table.border)
            cell.rotated?.let { rotated ->
                if (a > start + .001f || b < end - .001f)
                    throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Rotated table cells cannot cross a page fragment")
                target += rotated.place(left + cell.margins.left, top + end - from - cell.margins.bottom,
                    end - start - layout.frameFor(cell))
            }
            val flowingMerge = !splitMerge && alignment == PdfVerticalAlignment.TOP && cell.placement.cell.rowSpan > 1 &&
                layout.bodyPage != null && table.repeatedHeaderRows == 0
            val clipMergedText = flowingMerge && canPlaceMergedLabelInFirstFragment(cell.placement.cell)
            val deferParagraph = flowingMerge && cell.placement.cell.printableBlocks.size > 1 &&
                cell.placement.cell.printableBlocks.all { it is PdfParagraph && ordinaryMergedParagraph(it) &&
                    !it.format.keepLines && !it.format.keepWithNext }
            val continuation = if (deferParagraph && from > start + .001f) cell.pieces.indexOfFirst { piece ->
                val y = contentStart + piece.top
                piece.beginsLaterParagraph && y < from - .001f && y + piece.height > from + .001f
            } else -1
            val continuationShift = if (continuation >= 0) {
                val first = cell.pieces[continuation]
                val last = cell.pieces.last()
                val required = last.top + last.height - first.top
                val available = b - from
                if (required > available + .001f)
                    overflow("Merged cell paragraphs exceed the next fragment; required=$required pt; available=$available pt")
                from - contentStart - first.top
            } else 0f
            val fragmentBounds = RectangleClip(left, top + a - from, left + width, top + b - from)
            for ((pieceIndex, piece) in cell.pieces.withIndex()) {
                if (splitMerge && a > start + .001f) break
                val y = contentStart + piece.top + if (continuation >= 0 && pieceIndex >= continuation) continuationShift else 0f
                if (y + piece.height <= from + .001f || y >= until - .001f) continue
                val startsBeforePage = y < from - .001f
                val endsAfterPage = y + piece.height > until + .001f
                if (startsBeforePage || endsAfterPage) {
                    val plainText = piece.elements.all { element ->
                        element is PositionedText && element.navigation == null && !element.decoration &&
                            element.background == null && element.runBorderBox == null &&
                            !element.style.underline && !element.style.strikethrough
                    }
                    // Word starts a following paragraph in the next fragment when its first line does not fit.
                    if (deferParagraph && piece.beginsLaterParagraph && plainText && until < layout.contentEnd - .001f) continue
                    if (!clipMergedText || !plainText || endsAfterPage && until >= layout.contentEnd - .001f)
                        overflow("Merged cell content crosses an unsupported row boundary")
                    // The clipped line belongs to the fragment where it starts.
                    if (startsBeforePage) continue
                }
                target += piece.elements.map { element ->
                    val positioned = translate(element, left + cell.margins.left, top + y - from)
                    if (endsAfterPage && positioned is PositionedText) positioned.copy(clip = fragmentBounds)
                    else clipParagraph(positioned, fragmentBounds)
                }
            }
            if (cell.pictures.isNotEmpty()) {
                if (start < a - .001f)
                    throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "A floating cell picture requires the first row fragment")
                val origin = top + start - from + inset + cell.margins.top + shift
                for (picture in cell.pictures) {
                    target += placePicture(cell, picture, requireNotNull(layout.bodyPage), left, width, origin,
                        top + a - from, top + b - from)
                }
            }
            if (cell.paths.isNotEmpty()) {
                if (start < a - .001f)
                    throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "A floating cell path requires the first row fragment")
                val origin = top + start - from + inset + cell.margins.top + shift
                val page = requireNotNull(layout.bodyPage)
                // An unwrapped path may leave an intact row but must stay on the page owning its paragraph.
                target += if (b >= end - .001f) placePaths(cell, page, left, origin)
                    else placePaths(cell, page, left, origin, top + a - from, top + b - from)
            }
            if (cell.frames.isNotEmpty()) {
                if (start < a - .001f || b < end - .001f)
                    throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "A floating cell text frame requires an intact row")
                val origin = top + start - from + inset + cell.margins.top + shift
                val page = requireNotNull(layout.bodyPage)
                target += cell.frames.map { frame ->
                    val x = left + cell.margins.left + frame.x
                    val y = origin + frame.top
                    val bleed = (frame.box.border?.width ?: 0f) / 2f
                    if (x - bleed < -.001f || x + frame.box.width + bleed > page.width + .001f ||
                        y - bleed < -.001f || y + maxOf(frame.box.height, frame.contentHeight) + bleed > page.height + .001f)
                        throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW, "Floating cell text frame crosses a physical page edge")
                    frame.copy(x = x, top = y)
                }
            }
            cell.rectangle?.let { rectangle ->
                val rectTop = start + inset + cell.margins.top + rectangle.top
                val bleed = (rectangle.border?.width ?: 0f) / 2f
                val above = rectTop - a
                if (above + .001f < bleed)
                    overflow("Cell rectangle stroke exceeds leading clearance; required=$bleed pt; available=$above pt")
                val available = b - cell.margins.bottom - rectTop
                val required = rectangle.height + bleed
                if (required > available + .001f)
                    overflow("Cell rectangle exceeds vertical clearance; required=$required pt; available=$available pt")
                target += rectangle.copy(x = left + cell.margins.left + rectangle.x, top = top + rectTop - from)
            }
        }
    }

    fun canContinueBetweenRows(layout: Measured, row: Int): Boolean {
        val table = layout.table
        if (layout.singleCellBorderFlow) return row in 1 until table.rows.size
        if (layout.fittedMixedHorizontalRules || layout.fittedCellOutlineFlow) {
            return row in (table.repeatedHeaderRows + 1) until table.rows.size &&
                layout.fragmentClosing(row - 1) / 2f <= layout.closing + .001f
        }
        if (layout.hasMergedRowGroups) return row > 0 && canContinueBetweenMergedGroups(layout, row)
        val repeatedHeader = table.repeatedHeaderRows == 1
        if (row <= 0 || table.widthPolicy != PdfTableWidthPolicy.FIXED ||
            table.repeatedHeaderRows != 0 && !repeatedHeader ||
            table.rows.any { it.omittedLeadingColumns != 0 || it.omittedTrailingColumns != 0 } ||
            layout.cells.any { cell -> cell.placement.cell.columnSpan != 1 || cell.placement.cell.rowSpan != 1 ||
                cell.placement.cell.printableBlocks.any { it is PdfTable } }) return false

        val above = layout.rowCells(row - 1)
        val below = layout.rowCells(row)
        // A page break can separate equal or one-sided strokes without mixing colors across columns.
        if (!repeatedHeader && above.size == below.size && above.zip(below).all { (upper, lower) ->
                val upperEdges = upper.placement.cell.borders ?: return@all false
                val lowerEdges = lower.placement.cell.borders ?: return@all false
                val bottom = upperEdges.bottom
                val top = lowerEdges.top
                upper.placement.column == lower.placement.column &&
                    listOfNotNull(bottom, top).all { it.lineStyle == PdfLineStyle.SOLID && it.border.width / 2f <= layout.closing + .001f } &&
                    (bottom == null || top == null || bottom.border == top.border)
            }) return true

        fun border(cell: Cell, top: Boolean): PdfBorder? {
            val edges = cell.placement.cell.borders ?: return table.border
            return (if (top) edges.top else edges.bottom)?.border
        }

        val outline = table.border ?: above.firstOrNull()?.let { border(it, top = false) } ?: return false
        return above.all { border(it, top = false) == outline } && below.all { border(it, top = true) == outline } &&
            (!repeatedHeader || layout.rowCells(0).all { border(it, top = false) == outline })
    }

    private fun canContinueBetweenMergedGroups(layout: Measured, row: Int): Boolean {
        if (layout.keepGroupEnds[row - 1] >= row) return false
        val above = layout.cells.filter { it.placement.row + it.placement.cell.rowSpan == row }
        val below = layout.rowCells(row)
        fun continuous(cells: List<Cell>, select: (PdfCellBorders) -> PdfEdgeStroke?): PdfBorder? {
            if (cells.sumOf { it.placement.cell.columnSpan } != layout.table.columnWidths.size) return null
            val strokes = cells.map { it.placement.cell.borders?.let(select) }
            val first = strokes.firstOrNull() ?: return null
            return first.border.takeIf { stroke ->
                strokes.all { it?.lineStyle == PdfLineStyle.SOLID && it.border == stroke }
            }
        }
        val bottom = continuous(above, PdfCellBorders::bottom) ?: return false
        val top = continuous(below, PdfCellBorders::top) ?: return false
        val headerJoinsBody = layout.table.repeatedHeaderRows == 0 ||
            continuous(layout.rowCells(0), PdfCellBorders::bottom) == top
        return headerJoinsBody && bottom.color == top.color && bottom.width / 2f <= layout.closing + .001f
    }

    fun canFragmentRow(layout: Measured, row: Int): Boolean =
        layout.rowCells(row).none { it.rotated != null || it.frames.isNotEmpty() } &&
            (!layout.customBorders || layout.consistentBorders || layout.singleCellBorderFlow ||
                layout.fittedMixedHorizontalRules || canFragmentFittedOutlineRow(layout, row) || canFragmentUniformRow(layout, row))

    private fun canFragmentFittedOutlineRow(layout: Measured, row: Int): Boolean {
        if (!layout.fittedCellOutlineFlow || layout.table.repeatedHeaderRows != 1) return false
        val cells = layout.rowCells(row)
        return cells.sumOf { it.placement.cell.columnSpan } == layout.table.columnWidths.size &&
            cells.all { cell -> cell.placement.cell.verticalAlignment == PdfVerticalAlignment.TOP &&
                cell.pictures.isEmpty() && cell.paths.isEmpty() && cell.rectangle == null }
    }

    private fun supportsSingleCellBorderFlow(table: PdfTable): Boolean =
        table.widthPolicy == PdfTableWidthPolicy.FIXED && table.repeatedHeaderRows == 0 &&
            table.alignment == PdfTableAlignment.LEFT && table.anchoredTopOffset == null && table.border == null &&
            table.rows.any { row ->
                row.cells.singleOrNull()?.borders?.let { edges ->
                    listOf(edges.top, edges.right, edges.bottom).any { it?.lineStyle == PdfLineStyle.DASHED }
                } == true
            } &&
            table.rows.withIndex().all { (index, row) ->
                val cell = row.cells.singleOrNull() ?: return@all false
                val edges = cell.borders ?: return@all false
                val omitted = row.omittedLeadingColumns
                val leading = omitted == 0 || index == 0 && omitted == 1 && table.columnWidths.first() <= 1f
                leading && row.omittedTrailingColumns == 0 && cell.columnSpan + omitted == table.columnWidths.size &&
                    cell.rowSpan == 1 && cell.continuationSideBorders.isEmpty() && cell.printableBlocks.all { it is PdfParagraph } &&
                    edges.left == edges.right && listOfNotNull(edges.top, edges.right, edges.bottom).all {
                        it.border.width in .24f..1f && it.lineStyle in setOf(PdfLineStyle.SOLID, PdfLineStyle.DASHED)
                    }
            }

    private fun canFragmentUniformRow(layout: Measured, row: Int): Boolean {
        val cells = layout.rowCells(row)
        val outline = layout.table.border ?: cells.firstOrNull()?.placement?.cell?.borders?.top?.border ?: return false
        if (!canContinueBetweenRows(layout, row) ||
            row < layout.table.rows.lastIndex && !canContinueBetweenRows(layout, row + 1)) return false
        return cells.all { cell ->
            val edges = cell.placement.cell.borders
            if (edges == null) layout.table.border == outline
            else listOf(edges.top, edges.right, edges.bottom, edges.left).all { it?.border == outline }
        }
    }

    fun cut(layout: Measured, row: Int, from: Float, limit: Float): Float {
        if (layout.rowCells(row).any { it.frames.isNotEmpty() })
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "A floating cell text frame requires an intact row")
        if (!canFragmentRow(layout, row)) {
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT,
                "Conflicting borders in fragmented rows are not qualified; " +
                    "table row ${row + 1} of ${layout.table.rows.size}; grid columns=${layout.table.columnWidths.size}")
        }
        return contentCut(layout, row, from, limit)
    }

    fun firstFragmentHeight(layout: Measured, row: Int, allowUnequalSingleLineCells: Boolean = false): Float? {
        val cells = layout.rowCells(row)
        val cell = cells.maxByOrNull { it.pieces.size } ?: return null
        val height = layout.heights[row]
        var requiredFirstLine = 0f
        if (cells.size > 1) {
            if (cells.all { it.pieces.size <= 1 }) return height + layout.closing
            // Multiline cells must share a grid. An independent one-line label still has to fit in the first fragment.
            val plainTopAligned = allowUnequalSingleLineCells && cells.all { candidate ->
                candidate.placement.cell.verticalAlignment == PdfVerticalAlignment.TOP && candidate.rotated == null &&
                    candidate.pictures.isEmpty() && candidate.paths.isEmpty() && candidate.rectangle == null
            }
            val compatibleLineGrid = cells.all { candidate ->
                candidate.pieces.withIndex().all { (index, piece) ->
                    val reference = cell.pieces[index]
                    kotlin.math.abs(piece.top - reference.top) <= .001f && kotlin.math.abs(piece.height - reference.height) <= .001f
                } || plainTopAligned && candidate.pieces.size == 1
            }
            if (!compatibleLineGrid) return null
            if (plainTopAligned) requiredFirstLine = cells.maxOf { candidate ->
                candidate.pieces.firstOrNull()?.let { it.top + it.height } ?: 0f
            }
        }
        if (layout.table.rows[row].minimumHeight?.let { it >= height - .001f } == true || cell.pieces.isEmpty())
            return height + layout.closing
        val first = cell.pieces.firstOrNull { it.top + it.height + .001f >= requiredFirstLine } ?: return null
        var end = first.top + first.height
        for (protected in cells.flatMap { it.widowRanges }.sortedBy { it.start }) {
            PageLayouter.checkCancellation()
            if (protected.start > end) break
            if (protected.start < end - .001f && protected.endInclusive > end + .001f)
                end = protected.endInclusive
        }
        if (end <= .001f || contentCut(layout, row, 0f, end) < end - .001f) return null
        return end + layout.frameAt(row) + layout.fragmentClosing(row)
    }

    // The note planner measures whether a row would split without planning or painting its discarded fragment.
    fun canStartRow(layout: Measured, row: Int, limit: Float): Boolean =
        contentCut(layout, row, 0f, limit) > .001f

    private fun contentCut(layout: Measured, row: Int, from: Float, limit: Float): Float {
        var end = minOf(layout.rowCells(row).maxOf { it.contentHeight }, limit)
        var remaining = 20_000
        while (remaining-- > 0) {
            PageLayouter.checkCancellation()
            val backedUp = layout.rowCells(row).minOf { cell -> safeCutBefore(cell, end) }
            if (backedUp == end) return end
            end = backedUp
            if (end <= from + 0.001f) return from
        }
        throw PdfRenderException(PdfFailureCode.RESOURCE_LIMIT, "Row fragmentation budget exceeded")
    }

    private fun safeCutBefore(cell: Cell, cut: Float): Float {
        val betweenPieces = cell.pieces.asSequence()
            .filter { it.top < cut - .001f && it.top + it.height > cut + .001f }.minOfOrNull { it.top }
        val betweenWidows = cell.widowRanges.asSequence()
            .filter { it.start < cut - .001f && it.endInclusive > cut + .001f }.minOfOrNull { it.start }
        return minOf(betweenPieces ?: cut, betweenWidows ?: cut)
    }

    fun fragment(layout: Measured, row: Int, from: Float, until: Float, x: Float, top: Float, target: MutableList<PositionedElement>): Float {
        if (layout.rowCells(row).any { it.frames.isNotEmpty() })
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "A floating cell text frame requires an intact row")
        val table = layout.table
        val height = until - from + layout.frameAt(row)
        for (cell in layout.rowCells(row)) {
            if (cell.rotated != null)
                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Rotated table cells cannot cross a page fragment")
            if (cell.rectangle != null)
                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Cell-relative rectangles cannot cross a page fragment")
            val left = x + table.columnWidths.take(cell.placement.column).sum()
            val width = table.columnWidths.subList(cell.placement.column, cell.placement.column + cell.placement.cell.columnSpan).sum()
            if (layout.customBorders) strokeFrame(layout, cell.placement.cell,
                PositionedRectangle(left, top, width, height, cell.placement.cell.background, null), top + height,
                true, true, layout.fragmentClosing(row), target)
            else target += PositionedRectangle(left, top + layout.closing / 2, width, height, cell.placement.cell.background, table.border)
            // Word aligns a whole cell within the first physical fragment. Split cell content remains top-aligned.
            val spare = if (from <= .001f && cell.contentHeight <= until + .001f)
                maxOf(0f, height - layout.frameFor(cell) - cell.contentHeight) else 0f
            val shift = verticalShift(cell.placement.cell.verticalAlignment, spare)
            for (piece in cell.pieces) {
                if (piece.top < from - 0.001f || piece.top + piece.height > until + 0.001f) continue
                val inset = if (layout.customBorders) layout.topInsets[row] else layout.closing
                target += piece.elements.map { element ->
                    clipParagraph(translate(element, left + cell.margins.left, top + inset + cell.margins.top + piece.top - from + shift),
                        RectangleClip(left, top, left + width, top + height))
                }
            }
            if (cell.pictures.isNotEmpty() && from <= .001f) {
                val inset = if (layout.customBorders) layout.topInsets[row] else layout.closing
                val origin = top + inset + cell.margins.top + shift
                for (picture in cell.pictures)
                    target += placePicture(cell, picture, requireNotNull(layout.bodyPage), left, width, origin, top, top + height)
            }
            if (cell.paths.isNotEmpty() && from <= .001f) {
                val inset = if (layout.customBorders) layout.topInsets[row] else layout.closing
                val origin = top + inset + cell.margins.top + shift
                target += placePaths(cell, requireNotNull(layout.bodyPage), left, origin, top, top + height)
            }
        }
        return height
    }

    private fun placePicture(cell: Cell, picture: CellPicture, page: PdfPage, left: Float, width: Float, origin: Float,
                             fragmentTop: Float, fragmentBottom: Float): PositionedImage {
        val anchor = picture.anchor
        val x = left + cell.margins.left + anchor.left
        val y = (if (anchor.anchorAtCellContentTop) 0f else picture.paragraphTop) + anchor.top
        val bottom = y + anchor.image.height
        val square = anchor.wrap == PdfImageWrap.BOTH
        // A left-overhanging square wrap snaps to Word's print margin. An unwrapped picture keeps its stored offset.
        val imageLeft = if (square) maxOf(x, page.margins.left) else x
        val right = imageLeft + anchor.image.width + if (square) anchor.distances.right else 0f
        val lowerEdge = bottom + if (square) anchor.distances.bottom else 0f
        if (right > left + width + .001f || origin + y < fragmentTop - .001f || origin + lowerEdge > fragmentBottom + .001f)
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Floating cell picture crosses a cell or row-fragment boundary")
        val wrapTop = y - anchor.distances.top
        val clearLeft = imageLeft - anchor.distances.left - left - cell.margins.left
        if (square && cell.pieces.any { piece ->
                piece.top < lowerEdge - .001f && piece.top + piece.height > wrapTop + .001f &&
                    piece.elements.any { element ->
                        when (element) {
                            is PositionedText -> element.text.isNotBlank() || element.decoration
                            // A paragraph fill paints below the foreground picture and takes no horizontal flow space.
                            is PositionedRectangle -> element.paragraph == null || element.border != null || element.fillPath != null
                            else -> true
                        }
                    } && (!anchor.anchorAtCellContentTop || piece.leftAlignedTextRight?.let { it <= clearLeft + .001f } != true)
            }) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "A square-wrapped cell picture intersects printable cell lines")
        return clipAnchoredPicture(anchor, imageLeft, origin + y, page, foreground = true, pageY = false)
            ?: throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW, "Floating cell picture has no area on the physical page")
    }

    private fun placePaths(cell: Cell, page: PdfPage, left: Float, origin: Float, fragmentTop: Float = 0f,
                           fragmentBottom: Float = page.height): List<PositionedRectangle> = cell.paths.map { path ->
        val x = left + cell.margins.left + path.x
        val y = origin + path.top
        if (x < 0f || x + path.width > page.width + .001f || y < maxOf(0f, fragmentTop) - .001f ||
            y + path.height > minOf(page.height, fragmentBottom) + .001f)
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Floating cell path crosses a physical side or row-fragment boundary")
        path.copy(x = x, top = y)
    }

    private fun verticalShift(alignment: PdfVerticalAlignment, spare: Float): Float = when (alignment) {
        PdfVerticalAlignment.TOP -> 0f
        PdfVerticalAlignment.CENTER -> spare / 2
        PdfVerticalAlignment.BOTTOM -> spare
    }

    private fun continuationSegments(layout: Measured, placement: TablePlacement, from: Float, until: Float): List<SideSegment> {
        val edges = placement.cell.continuationSideBorders
        if (edges.isEmpty()) return emptyList()
        return (listOf(requireNotNull(placement.cell.borders)) + edges).mapIndexedNotNull { index, style ->
            val row = placement.row + index
            val start = maxOf(from, layout.offsets[row])
            val end = minOf(until, layout.offsets[row + 1])
            if (end - start <= .001f) null else SideSegment(start - from, end - from, style)
        }
    }

    private fun strokeFrame(layout: Measured, cell: PdfTableCell, frame: PositionedRectangle, bottom: Float,
                            drawTop: Boolean, drawBottom: Boolean, verticalExtra: Float, target: MutableList<PositionedElement>,
                            segments: List<SideSegment> = emptyList()) {
        target += frame
        val uniform = layout.table.border?.let { PdfEdgeStroke(it) }
        val policy = cell.borders ?: PdfCellBorders(uniform, uniform, uniform, uniform)

        fun edge(stroke: PdfEdgeStroke?, x: Float, y: Float, length: Float, horizontal: Boolean) {
            if (stroke != null) target += PositionedTableBorder(x, y, length, horizontal, stroke, layout.borderGroup)
        }

        if (drawTop) edge(policy.top, frame.x, frame.top, frame.width, true)
        if (drawBottom) edge(policy.bottom, frame.x, bottom, frame.width, true)
        if (segments.isEmpty()) {
            edge(policy.left, frame.x, frame.top, frame.height + verticalExtra, false)
            edge(policy.right, frame.x + frame.width, frame.top, frame.height + verticalExtra, false)
        } else for ((index, segment) in segments.withIndex()) {
            val length = segment.bottom - segment.top + if (index == segments.lastIndex) verticalExtra else 0f
            edge(segment.borders.left, frame.x, frame.top + segment.top, length, false)
            edge(segment.borders.right, frame.x + frame.width, frame.top + segment.top, length, false)
        }
    }

    fun checkWidth(table: PdfTable, available: Float, left: Float, physicalRight: Float = available) {
        val right = table.leftIndent + table.columnWidths.sum()
        val limit = minOf(available + table.rightOverflow, physicalRight)
        if (left + table.leftIndent < 0f)
            overflow("Table exceeds its physical left boundary; required=${-table.leftIndent} pt; available=$left pt")
        if (right > limit + 0.01f)
            overflow("Table exceeds its containing width; required=$right pt; available=$limit pt")
        if (table.rightOverflow > 0f) {
            val stroke = maxOf(table.border?.width ?: 0f, table.rows.maxOf { row ->
                row.cells.maxOfOrNull { it.borders?.right?.border?.width ?: 0f } ?: 0f
            }) / 2f
            val strokedRight = right + stroke
            if (strokedRight > physicalRight)
                overflow("Table exceeds its physical right boundary; required=$strokedRight pt; available=$physicalRight pt")
        }
    }

    private fun translate(element: PositionedElement, x: Float, y: Float): PositionedElement = when (element) {
        is PositionedDestination -> element.copy(x = element.x + x, top = element.top + y)
        is PositionedVector -> element.copy(x = element.x + x, top = element.top + y)
        is PositionedStroke -> FlowLayouter.translate(element, x, y)
        is PositionedText -> element.copy(x = element.x + x, baseline = element.baseline + y, clip = element.clip?.translated(x, y))
        is PositionedImage -> element.copy(x = element.x + x, top = element.top + y, clip = element.clip?.translated(x, y))
        is PositionedRectangle -> element.copy(x = element.x + x, top = element.top + y, clip = element.clip?.translated(x, y))
        is PositionedTableBorder -> element.copy(x = element.x + x, top = element.top + y)
        is PositionedBox -> element.copy(x = element.x + x, top = element.top + y)
    }

    private fun clipExactRowPicture(blocks: List<PdfBlock>, pieces: MutableList<Piece>, available: Float): Boolean {
        val paragraph = blocks.singleOrNull() as? PdfParagraph ?: return false
        if (paragraph.runs.singleOrNull() !is PdfImageRun || paragraph.borders != null || paragraph.background != null)
            return false
        val piece = pieces.singleOrNull() ?: return false
        val image = piece.elements.singleOrNull() as? PositionedImage ?: return false
        val remaining = available - piece.top
        if (remaining <= maxOf(0f, image.top) || image.top + image.image.height <= remaining + .001f) return false
        // Word keeps the image scale and clips the bottom at the end of the fixed cell.
        val bounds = RectangleClip(image.x, 0f, image.x + image.image.width, remaining)
        pieces[0] = piece.copy(height = remaining, elements = listOf(image.copy(clip = image.clip?.intersect(bounds) ?: bounds)))
        return true
    }

    private fun overflow(message: String): Nothing = throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW, message)

    private fun clipParagraph(element: PositionedElement, bounds: RectangleClip): PositionedElement =
        if (element is PositionedRectangle && element.paragraph != null)
            element.copy(clip = element.clip?.intersect(bounds) ?: bounds) else element

}
