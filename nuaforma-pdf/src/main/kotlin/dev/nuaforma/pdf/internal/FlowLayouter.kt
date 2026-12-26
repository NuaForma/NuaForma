package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*

/** Exact-line experimental flow with bounded table spans, nesting and row fragmentation. */
internal object FlowLayouter {
    private data class PlacedBodyLine(val top: Float, val height: Float, val firstElement: Int)
    internal data class ContinuationGeometry(val blockIndex: Int, val page: (Int) -> PdfPage, val started: (Int) -> Unit)

    internal data class MeasuredParagraph(val paragraph: PdfParagraph, val lines: List<List<PositionedElement>>, val lineHeight: Float,
        val heights: List<Float> = List(lines.size) { lineHeight }, val breakAfter: Set<Int> = emptySet(), val regionIndices: List<Int>? = null,
        val columnBreakAfter: Set<Int> = emptySet()) {
        private val offsets = heights.runningFold(0f) { sum, value -> sum + value }

        fun height(from: Int = 0, until: Int = lines.size): Float = offsets[until] - offsets[from]

    }

    fun layout(document: PdfDocument, measurer: TextMeasurer, pageBudget: Int = document.maxPages,
        suppressExactBottomLeading: Boolean = false,
        nominalBottom: Float = document.page.height - document.page.margins.bottom,
        initialGeometry: ((Int) -> PdfPage)? = null,
        columnRegions: List<PdfBodyColumns> = emptyList(),
        continuations: List<ContinuationGeometry> = emptyList()): List<PageLayout> {
        val policy = requireNotNull(document.flow)
        val continuationsByBlock = continuations.associateBy(ContinuationGeometry::blockIndex)
        val continuationsByPage = java.util.TreeMap<Int, ContinuationGeometry>()
        val pageGeometry = if (continuations.isEmpty()) initialGeometry else {
            val opening = requireNotNull(initialGeometry)
            val resolve: (Int) -> PdfPage = { index -> continuationsByPage.floorEntry(index)?.value?.page?.invoke(index) ?: opening(index) }
            resolve
        }
        var page = document.page
        val fullWidth = page.width - page.margins.left - page.margins.right
        val regionsByStart = columnRegions.associateBy(PdfBodyColumns::firstBlockIndex)
        val regionBoundaries = columnRegions.flatMap { listOfNotNull(it.firstBlockIndex, it.endBlockIndex) }.toSet()
        fun regionFor(index: Int) = columnRegions.firstOrNull {
            index in it.firstBlockIndex until (it.endBlockIndex ?: document.blocks.size)
        }
        var width = fullWidth
        var columnIndex = 0
        var bottom = page.height - page.margins.bottom
        val pages = mutableListOf<MutableList<PositionedElement>>(mutableListOf())
        var top = page.margins.top
        var columnTop = top
        var completedColumnBottom = top
        var columnStartPage = 0
        var activeColumns: PdfBodyColumns? = null
        var returnedToFullWidth = false
        var keepFollowingOnSamePage = false
        var after = 0f
        var explicitlyStartedPage: Int? = null
        val exclusions = mutableMapOf<Int, MutableList<Pair<Float, Float>>>()
        val paragraphFrameExclusions = mutableMapOf<Int, MutableList<Pair<Float, Float>>>()
        val paragraphCache = mutableMapOf<Int, MeasuredParagraph>()
        val floating = mutableMapOf<Int, MutableList<ImageFlow.Exclusion>>()
        val floatingTables = mutableMapOf<Int, MutableList<Pair<Float, Float>>>()
        val pageAnchoredTables = mutableMapOf<Int, MutableList<Pair<Float, Float>>>()
        val blankPageTables = mutableMapOf<Int, MutableList<Pair<Float, Float>>>()
        val pageAnchoredTablePaint = mutableMapOf<Int, MutableList<IntRange>>()
        val wrappingTables = mutableMapOf<Int, MutableList<Pair<Float, Float>>>()
        val sideTables = mutableMapOf<Int, MutableList<ImageFlow.SideTable>>()
        val trackPageTableLines = document.blocks.any { it is PdfTable &&
            (it.pageRelativeTopOffset != null || it.reflowEarlierText) }
        val placedBodyLines = mutableListOf<PlacedBodyLine>()
        var bodyLinePage = -1
        val attachedFrames = document.blocks.filterIsInstance<PdfTextBox>()
            .filter { it.anchorParagraphId != null && it.wrap != PdfBoxWrap.TOP_BOTTOM }
            .groupBy { requireNotNull(it.anchorParagraphId) }
        if (attachedFrames.isNotEmpty()) {
            val anchors = document.blocks.filterIsInstance<PdfParagraph>().mapNotNull { it.semantics?.id }
                .groupingBy { it }.eachCount()
            if (attachedFrames.keys.any { owner -> anchors[owner] != 1 })
                fail(PdfFailureCode.UNSUPPORTED_TEXT, "A text frame requires one owning body paragraph")
        }

        fun textLeft(): Float = activeColumns?.let { it.leftEdge(page) + it.offset(page, columnIndex) } ?: page.margins.left

        fun checkFloatingTableOverlap(y: Float, height: Float) {
            if (floatingTables[pages.lastIndex].orEmpty().any { (start, end) -> y < end - .001f && y + height > start + .001f })
                fail(PdfFailureCode.UNSUPPORTED_TEXT, "Body content beside a floating table requires text wrapping")
        }

        fun placeBodyLine(line: List<PositionedElement>, y: Float, height: Float) {
            if (pages.lastIndex in floatingTables && line.any { item ->
                    when (item) {
                        is PositionedText -> item.text.isNotBlank() || item.style.background != null || item.style.underline || item.style.strikethrough
                        is PositionedDestination -> false
                        else -> true
                    }
                }) checkFloatingTableOverlap(y, height)
            val elements = pages.last()
            val first = elements.size
            placeLine(line, textLeft(), y, elements, bodyBottom = bottom)
            if (trackPageTableLines && first < elements.size) {
                if (bodyLinePage != pages.lastIndex) {
                    bodyLinePage = pages.lastIndex
                    placedBodyLines.clear()
                }
                placedBodyLines += PlacedBodyLine(y, height, first)
            }
        }

        fun plainBodyText(item: PositionedElement) = item is PositionedText && !item.decoration && item.navigation == null &&
            item.background == null && item.style.background == null && item.style.runBorder == null && item.pageOffset == null &&
            !item.style.underline && !item.style.strikethrough

        fun displaceBodyText(elements: MutableList<PositionedElement>, firstElement: Int, displacement: Float,
            stationaryPaint: List<IntRange> = emptyList()) {
            for (index in firstElement until elements.size) {
                if (stationaryPaint.any { index in it }) continue
                val text = elements[index] as PositionedText
                elements[index] = text.copy(baseline = text.baseline + displacement)
            }
            if (bodyLinePage == pages.lastIndex) for (index in placedBodyLines.indices) {
                val line = placedBodyLines[index]
                if (line.firstElement >= firstElement) placedBodyLines[index] = line.copy(top = line.top + displacement)
            }
            top += displacement
        }

        fun measureParagraph(index: Int, textPage: PdfPage?, block: PdfParagraph = document.blocks[index] as PdfParagraph): MeasuredParagraph {
            val columns = regionFor(index)
            val currentColumn = columns?.takeIf { textPage != null && it == activeColumns && it.firstWidth != null }
            // Negative paragraph indents can reach the gutter or the outer page margin without moving either column.
            val leftClearance = currentColumn?.let { if (columnIndex == 0) textLeft() else it.gap } ?: 0f
            val rightClearance = currentColumn?.let {
                if (columnIndex == it.count - 1) page.width - textLeft() - requireNotNull(textPage).width else it.gap
            } ?: 0f
            ParagraphBounds.check(block, textPage ?: page, allowFlowRightOverhang = textPage == null,
                leftClearance = leftClearance, rightClearance = rightClearance)
            val unanchored = if (textPage != null && columns != null && ImageFlow.fixedColumnPictures(block, columns).isNotEmpty())
                block.copy(anchoredImages = emptyList()) else block
            val content = when {
                block.hasHandledLeadingPageBreak(ordinaryBody = true, unequalColumns = textPage != null && columns?.firstWidth != null) ->
                    unanchored.copy(runs = block.runs.drop(1))
                block.isFixedPictureKeepTarget() -> unanchored.copy(anchoredImages = emptyList())
                block.lines.any { it.paragraphWrap != null } -> block.copy(lines = emptyList())
                textPage == null && inlinePictureFitsBodyEdge(block, fullWidth) ->
                    unanchored.copy(format = unanchored.format.copy(rightIndent = 0f))
                else -> unanchored
            }
            val previous = document.blocks.getOrNull(index - 1).takeUnless {
                index in regionBoundaries
            } as? PdfParagraph
            val next = document.blocks.getOrNull(index + 1).takeUnless {
                index + 1 in regionBoundaries
            } as? PdfParagraph
            val inline = if (textPage == null) paragraphWithRtlTabPrefix(content, fullWidth, measurer) else content
            val measured = paragraph(inline, textPage?.width ?: fullWidth, measurer, previous, next, permitMarginOverflow = textPage == null,
                rightMarginAllowance = if (textPage == null) page.margins.right else 0f, ordinaryBody = true, columnBody = textPage != null)
            val columnOverhang = currentColumn != null && (block.format.rightIndent < 0f ||
                block.format.leftIndent + minOf(0f, block.format.firstLineIndent) < 0f)
            return if (columnOverhang || ParagraphBounds.hasRightOverhang(block, page)) measured.copy(lines = measured.lines.map { line ->
                line.map { element -> if (element is PositionedText) element.copy(checkHorizontalInk = true) else element }
            }) else measured
        }

        fun measuredAt(index: Int) = paragraphCache.getOrPut(index) {
            val columnPage = regionFor(index)?.let { PdfPage(it.width(page, 0), page.height, page.margins.copy(left = 0f, right = 0f)) }
            measureParagraph(index, columnPage)
        }

        var protectedThrough = -1

        fun nextPage(explicitBreak: Boolean = false, advanceColumn: Boolean = false) {
            val columns = activeColumns
            if ((!explicitBreak || advanceColumn) && columns != null && columnIndex + 1 < columns.count) {
                completedColumnBottom = maxOf(completedColumnBottom, top)
                columnIndex++
                top = columnTop
                after = 0f
                explicitlyStartedPage = null
                return
            }
            if (keepFollowingOnSamePage)
                fail(PdfFailureCode.UNSUPPORTED_TEXT, "Changing page-band offsets after continuous columns requires the remaining body to fit on that page")
            checkPageBudget(pages.size, minOf(policy.maxPages, pageBudget))
            pageGeometry?.let { page = it(pages.size); bottom = page.height - page.margins.bottom }
            pages += mutableListOf<PositionedElement>()
            columnIndex = 0
            top = page.margins.top
            columnTop = top
            completedColumnBottom = top
            after = 0f
            explicitlyStartedPage = pages.lastIndex.takeIf { explicitBreak }
        }

        fun fits(height: Float) = top + height <= bottom + 0.001f

        fun balancedBottom(columns: PdfBodyColumns): Float {
            val end = requireNotNull(columns.endBlockIndex)
            val start = columns.firstBlockIndex
            val ordinaryLines = "Balanced columns require ordinary lines with qualified line heights, spacing and keep rules"
            data class BalanceLine(val height: Float, val canEndColumn: Boolean)
            val lineBoxes = mutableListOf<BalanceLine>()
            var precedingAfter = after
            for (index in start until end) {
                PageLayouter.checkCancellation()
                val block = document.blocks[index] as? PdfParagraph ?: fail(PdfFailureCode.UNSUPPORTED_TEXT, ordinaryLines)
                if (block.format.keepWithNext || block.format.pageBreakBefore || block.background != null || block.borders != null ||
                    block.anchoredImages.isNotEmpty() || block.lines.isNotEmpty() || block.listLabel != null ||
                    block.contents != null || block.semantics?.id in attachedFrames ||
                    block.runs.any { it !is PdfTextRun && it !is PdfLineBreak })
                    fail(PdfFailureCode.UNSUPPORTED_TEXT, ordinaryLines)
                val measured = measuredAt(index)
                if (block.format.keepLines && measured.lines.size > 1)
                    fail(PdfFailureCode.UNSUPPORTED_TEXT, ordinaryLines)
                val before = ParagraphSpacing.before(block, precedingAfter, index == start && top <= page.margins.top + .001f)
                for ((line, height) in measured.heights.withIndex()) {
                    val remainingLines = measured.heights.lastIndex - line
                    val endsParagraph = remainingLines == 0
                    val firstGap = if (line == 0) before else 0f
                    val lastGap = if (endsParagraph) block.spaceAfter else 0f
                    val canEndColumn = endsParagraph || !block.format.widowControl || line >= 1 && remainingLines >= 2
                    lineBoxes += BalanceLine(height + firstGap + lastGap, canEndColumn)
                }
                precedingAfter = block.spaceAfter
            }
            // Balance the complete height, counting paragraph gaps once and respecting widow rules.
            val half = lineBoxes.sumOf { it.height.toDouble() } / 2
            var used = 0.0
            for (line in lineBoxes) {
                used += line.height
                if (used >= half && line.canEndColumn) break
            }
            val required = used.toFloat()
            if (!fits(required))
                fail(PdfFailureCode.CONTENT_OVERFLOW,
                    "Balanced columns exceed the available body area; required=${required} pt; available=${bottom - top} pt")
            return top + required
        }

        fun freshHeight(required: Float = 0f): Float {
            val current = bottom - page.margins.top
            if (required <= current || pageGeometry == null || pages.size >= minOf(policy.maxPages, pageBudget)) return current
            val next = pageGeometry(pages.size)
            return maxOf(current, next.height - next.margins.top - next.margins.bottom)
        }

        fun keepBefore(index: Int, before: Float): Float {
            if (index < protectedThrough) return before
            val group = ParagraphKeeps.measure(document.blocks, index, ::measuredAt, measurer, width,
                allowSplitTableStart = true, availableOnCurrentPage = bottom - top - before, bodyPage = page, ordinaryBody = true) ?: return before
            if (group.minimum > freshHeight(group.minimum) + .001f) overflow()
            protectedThrough = group.lastIndex
            if (fits(before + group.minimum)) return before
            nextPage()
            return 0f
        }

        fun avoid(height: Float) {
            while (true) {
                top = WrappedFrameParagraphs.firstClearPosition(exclusions[pages.lastIndex].orEmpty(), top, height)
                if (!fits(height)) { nextPage(); continue }
                return
            }
        }

        for ((blockIndex, block) in document.blocks.withIndex()) {
            PageLayouter.checkCancellation()
            continuationsByBlock[blockIndex]?.let { continuation ->
                val emptyPage = pages.last().isEmpty() && top == page.margins.top && after == 0f
                val firstContinuationPage = if (emptyPage) pages.lastIndex else pages.size
                continuationsByPage[firstContinuationPage] = continuation
                continuation.started(firstContinuationPage)
                if (emptyPage) {
                    page = requireNotNull(pageGeometry).invoke(pages.lastIndex)
                    top = page.margins.top
                    bottom = page.height - page.margins.bottom
                }
            }
            val endingColumns = activeColumns?.takeIf { it.endBlockIndex == blockIndex }
            if (endingColumns != null) {
                if (columnStartPage != pages.lastIndex)
                    fail(PdfFailureCode.UNSUPPORTED_TEXT, "A continuous column region that returns to full width must fit on one page")
                // Both columns occupy the same vertical band, even if the second ends sooner.
                top = maxOf(top, completedColumnBottom)
                after = 0f
                width = fullWidth
                columnIndex = 0
                activeColumns = null
                if (endingColumns.balance) bottom = page.height - page.margins.bottom
                returnedToFullWidth = true
                keepFollowingOnSamePage = endingColumns.keepFollowingBlocksOnSamePage
            }
            regionsByStart[blockIndex]?.let { openingColumns ->
                activeColumns = openingColumns
                returnedToFullWidth = false
                width = openingColumns.width(page, 0)
                if (top >= bottom - .001f) nextPage(explicitBreak = true)
                columnTop = top
                completedColumnBottom = top
                columnStartPage = pages.lastIndex
                if (openingColumns.balance) bottom = balancedBottom(openingColumns)
            }
            val columns = activeColumns
            val inColumns = columns != null
            when (block) {
                is PdfTextBox -> {
                    block.anchorParagraphId?.let { owner ->
                        if (block.wrap == PdfBoxWrap.TOP_BOTTOM && document.blocks.getOrNull(blockIndex + 1)?.semantics?.id != owner)
                            fail(PdfFailureCode.UNSUPPORTED_TEXT, "A full-width text frame must precede its owning paragraph")
                    }
                    if (block.anchorParagraphId != null && block.wrap != PdfBoxWrap.TOP_BOTTOM) continue
                    if (block.wrap == PdfBoxWrap.BOTH)
                        fail(PdfFailureCode.UNSUPPORTED_TEXT, "Side-wrapped text frames require a body paragraph anchor")
                    val inline = block.inlineParagraph
                    if (inline != null) {
                        val format = inline.format
                        if (exclusions[pages.lastIndex].orEmpty().isNotEmpty() || floating[pages.lastIndex].orEmpty().isNotEmpty())
                            fail(PdfFailureCode.UNSUPPORTED_TEXT, "Inline frames combined with other wrapping objects are not qualified")
                        if (format.pageBreakBefore && top > page.margins.top + .001f) nextPage()
                        val fitted = InlineTextFrameLayout.fit(block, page, measurer)
                        val line = InlineTextFrameLayout.measure(fitted, inline, page, measurer)
                        if (line.height > freshHeight(line.height) + .001f) overflow()
                        var before = ParagraphSpacing.before(inline, after, top <= page.margins.top + .001f, format.pageBreakBefore)
                        if (format.keepWithNext) before = keepBefore(blockIndex, before)
                        if (!fits(before + line.height)) {
                            nextPage()
                            before = ParagraphSpacing.before(inline, 0f, true, true)
                            if (!fits(before + line.height)) overflow()
                        }
                        top += before
                        val atLine = fitted.positionedInline(line.left, top + line.top)
                        val placed = BoxLayouter.layout(atLine, page, top, measurer, inlineBodyNavigation = true)
                        checkFloatingTableOverlap(top, maxOf(line.height, placed.top - top + placed.contentHeight))
                        pages.last() += placed
                        after = inline.spaceAfter
                        top += line.height + after
                        continue
                    }
                    val fitted = if (block.wrap == PdfBoxWrap.TOP_BOTTOM && block.autoFit == PdfTextBoxAutoFit.HEIGHT) {
                        val minimumTop = maxOf(0f, (block.border?.width ?: 0f) / 2f - block.top)
                        BoxLayouter.layout(block, page, minimumTop, measurer)
                    } else null
                    if (block.wrap == PdfBoxWrap.TOP_BOTTOM) {
                        val height = fitted?.box?.height ?: block.height
                        val trailingEdge = block.top + height + block.wrapPadding.bottom
                        if (block.anchor == PdfBoxAnchor.PARAGRAPH) {
                            if (trailingEdge > freshHeight(trailingEdge)) overflow()
                            if (!fits(trailingEdge)) nextPage()
                        } else if (block.top - block.wrapPadding.top < top - .001f || trailingEdge > bottom) overflow()
                    }
                    val placed = fitted?.let { BoxLayouter.placeAtParagraph(it, page, top) }
                        ?: BoxLayouter.layout(block, page, top, measurer)
                    if (block.rotation != 0f && pages.lastIndex in floatingTables)
                        fail(PdfFailureCode.UNSUPPORTED_TEXT, "Rotated frames beside floating tables are not qualified")
                    checkFloatingTableOverlap(placed.top, maxOf(fitted?.box?.height ?: block.height, placed.contentHeight))
                    pages.last() += placed
                    if (block.wrap == PdfBoxWrap.TOP_BOTTOM) {
                        val interval = (placed.top - block.wrapPadding.top) to
                            (placed.top + placed.box.height + block.wrapPadding.bottom)
                        exclusions.getOrPut(pages.lastIndex) { mutableListOf() } += interval
                        if (block.anchor == PdfBoxAnchor.PARAGRAPH)
                            paragraphFrameExclusions.getOrPut(pages.lastIndex) { mutableListOf() } += interval
                    }
                }
                is PdfParagraph -> {
                    if (block.runs.any { it is PdfPageField }) fail(PdfFailureCode.UNSUPPORTED_TEXT, "Page fields are supported only in page bands")
                    val format = block.format
                    val leadingPageBreak = block.hasHandledLeadingPageBreak(
                        ordinaryBody = true, unequalColumns = columns?.firstWidth != null,
                        withinImageWrap = !inColumns && floating[pages.lastIndex].orEmpty().any { top < it.bottom - .001f })
                    val frames = attachedFrames[block.semantics?.id].orEmpty()
                    val sideFrames = frames.filter { it.wrap == PdfBoxWrap.BOTH }
                    val columnPictures = if (columns != null) ImageFlow.fixedColumnPictures(block, columns) else emptyList()
                    val pictureLabel = frames.singleOrNull()?.takeIf { frame ->
                        val image = ImageFlow.fixedColumnPicture(block)
                        val order = frame.drawingOrder
                        image?.drawingOrder?.layer == PdfDrawingLayer.FOREGROUND &&
                            order?.layer == PdfDrawingLayer.FOREGROUND && order.stackingOrder != image.drawingOrder.stackingOrder &&
                            frame.isQuarterTurnParagraphLabel &&
                            frame.padding == PdfMargins(0f, 0f, 0f, 0f) &&
                            (!inColumns || columnPictures.size == 1) &&
                            !format.pageBreakBefore && !format.keepLines && !format.keepWithNext
                    }
                    val pageArtwork = frames.singleOrNull()?.takeIf { frame ->
                        (returnedToFullWidth || columnPictures.isNotEmpty()) && frame.anchor == PdfBoxAnchor.PAGE && frame.wrap == PdfBoxWrap.NONE &&
                            frame.backgroundPath != null && frame.drawingOrder != null && block.anchoredImages.isNotEmpty() &&
                            block.anchoredImages.all { image ->
                                (image.anchor == PdfBoxAnchor.PAGE || columnPictures.isNotEmpty()) &&
                                    image.wrap == PdfImageWrap.NONE && image.link == null &&
                                    image.distances == PdfMargins(0f, 0f, 0f, 0f) && image.drawingOrder != null &&
                                    image.drawingOrder != frame.drawingOrder
                            }
                    }
                    val pictureOwner = ImageFlow.singlePictureOwner(block)
                    val backdropOrnaments = frames.takeIf { group ->
                        val backdrop = block.anchoredImages.singleOrNull()
                        !inColumns && backdrop?.drawingOrder?.layer == PdfDrawingLayer.BACKGROUND &&
                            backdrop.anchor == PdfBoxAnchor.PARAGRAPH && backdrop.wrap == PdfImageWrap.NONE && backdrop.link == null &&
                            group.isNotEmpty() && group.map(PdfTextBox::drawingOrder).distinct().size == group.size &&
                            group.all { frame ->
                                frame.drawingOrder?.layer == PdfDrawingLayer.FOREGROUND && frame.anchor == PdfBoxAnchor.PARAGRAPH &&
                                    frame.wrap == PdfBoxWrap.NONE && frame.backgroundPath != null && frame.autoFit == null &&
                                    frame.inlineParagraph == null && frame.paragraphs.all { paragraph ->
                                        paragraph.runs.all { run -> run is PdfTextRun && run.text.isBlank() && run.navigation == null }
                                    }
                            }
                    }.orEmpty()
                    val wrappedPictureBackdrops = frames.takeIf { group ->
                        val picture = block.anchoredImages.singleOrNull()
                        !inColumns && picture?.drawingOrder?.layer == PdfDrawingLayer.FOREGROUND &&
                            picture.anchor == PdfBoxAnchor.PARAGRAPH && picture.wrap == PdfImageWrap.BOTH &&
                            picture.wrapInsets != null && picture.link == null && group.size in 1..16 &&
                            group.map(PdfTextBox::drawingOrder).distinct().size == group.size &&
                            group.all { frame ->
                                frame.drawingOrder?.layer == PdfDrawingLayer.BACKGROUND && frame.anchor == PdfBoxAnchor.PARAGRAPH &&
                                    frame.wrap == PdfBoxWrap.NONE && frame.autoFit == null && frame.inlineParagraph == null &&
                                    frame.paragraphs.singleOrNull()?.runs?.singleOrNull().let { run ->
                                        when (run) {
                                            is PdfTextRun -> run.text.isBlank() && run.navigation == null && frame.backgroundPath != null
                                            is PdfImageRun -> run.clipToLine &&
                                                run.image.width <= frame.width && run.image.height <= frame.height
                                            else -> false
                                        }
                                    }
                            }
                    }.orEmpty()
                    val contourOrnaments = if (!inColumns && sideFrames.size == 1 && block.anchoredImages.isEmpty()) {
                        val companions = frames.filterNot { it.wrap == PdfBoxWrap.BOTH }
                        companions.takeIf { group ->
                            group.size in 1..2 && frames.all { it.drawingOrder?.layer == PdfDrawingLayer.FOREGROUND } &&
                                frames.map(PdfTextBox::drawingOrder).distinct().size == frames.size &&
                                group.all { frame ->
                                    frame.anchor == PdfBoxAnchor.PARAGRAPH && frame.wrap == PdfBoxWrap.NONE &&
                                        frame.backgroundPath != null && frame.autoFit == null && frame.inlineParagraph == null &&
                                        frame.width <= 34f && frame.height <= 34f && frame.paragraphs.all { paragraph ->
                                            paragraph.runs.all { run -> run is PdfTextRun && run.text.isBlank() && run.navigation == null }
                                        }
                                }
                        }.orEmpty()
                    } else emptyList()
                    val marginPictureWithFrame = sideFrames.singleOrNull()?.anchor == PdfBoxAnchor.PAGE &&
                        block.anchoredImages.singleOrNull()?.wrapLimitedToEmptyHost == true &&
                        top <= page.margins.top + .001f
                    val coverTitle = !inColumns && pages.lastIndex == 0 &&
                        ImageFlow.coverTitleBackdrop(block, sideFrames.singleOrNull(), page, top) != null
                    if (sideFrames.isNotEmpty() && (frames.size != sideFrames.size + contourOrnaments.size || sideFrames.size > 2 ||
                            format.keepWithNext || format.keepLines ||
                            format.textDirection != null || !pictureOwner && block.runs.any { it !is PdfTextRun }))
                        fail(PdfFailureCode.UNSUPPORTED_TEXT, "Side-wrapped text frames require one ordinary body paragraph")
                    if (frames.isNotEmpty() && (block.runs.any { it is PdfPageBreak } ||
                            block.anchoredImages.isNotEmpty() && !marginPictureWithFrame && !coverTitle && pictureLabel == null &&
                                pageArtwork == null && backdropOrnaments.isEmpty() && wrappedPictureBackdrops.isEmpty() ||
                            exclusions[pages.lastIndex].orEmpty().any { top < it.second - .001f } ||
                            sideFrames.isEmpty() && floating[pages.lastIndex].orEmpty().any { top < it.bottom - .001f }))
                        fail(PdfFailureCode.UNSUPPORTED_TEXT, "Owned text frames require ordinary paragraph flow")
                    if (!leadingPageBreak && block.runs.filterIsInstance<PdfPageBreak>().any { it.destinations.isNotEmpty() })
                        fail(PdfFailureCode.UNSUPPORTED_TEXT, "Bookmark destinations require an ordinary leading page break")
                    if (leadingPageBreak) {
                        if (exclusions[pages.lastIndex].orEmpty().any { top < it.second - .001f })
                            fail(PdfFailureCode.UNSUPPORTED_TEXT, "Inline page breaks with wrapped frames are not qualified")
                        val firstBreak = block.runs.first() as PdfPageBreak
                        val destinations = firstBreak.destinations
                        if (destinations.isNotEmpty()) {
                            val spacing = ParagraphSpacing.before(block, after, top <= page.margins.top + .001f, format.pageBreakBefore)
                            val x = textLeft() + format.leftIndent + format.firstLineIndent
                            pages.last() += PositionedDestination(destinations, x, minOf(bottom, top + spacing))
                        }
                        if (block.runs.size == 1) {
                            if (blockIndex < document.blocks.lastIndex) nextPage(explicitBreak = true, advanceColumn = firstBreak.advancesColumn)
                            continue
                        }
                        nextPage(explicitBreak = true, advanceColumn = firstBreak.advancesColumn)
                    } else if (format.pageBreakBefore && (columnIndex > 0 || top > page.margins.top + .001f)) nextPage(explicitBreak = true)
                    if (ParagraphBounds.hasRightOverhang(block, page) && (sideFrames.isNotEmpty() || floating[pages.lastIndex].orEmpty().any { top < it.bottom - .001f } ||
                            exclusions[pages.lastIndex].orEmpty().any { top < it.second - .001f }))
                        fail(PdfFailureCode.CONTENT_OVERFLOW, "Paragraph indentation exceeds the physical page")
                    val wrappedLines = block.lines.filter { it.paragraphWrap != null }
                    if (wrappedLines.isNotEmpty()) {
                        val line = wrappedLines.singleOrNull()
                        val blankHost = block.runs.all { run -> run is PdfTextRun && run.text.isBlank() &&
                            run.navigation == null && !run.style.underline && !run.style.strikethrough &&
                            run.style.background == null && run.style.runBorder == null }
                        if (line == null || block.lines.size != 1 || frames.isNotEmpty() ||
                            format.keepLines || format.keepWithNext || blockIndex <= protectedThrough ||
                            format.textDirection != null || block.borders != null || block.background != null ||
                            block.endDestinations.isNotEmpty() || block.pageOffset != null || block.listLabel != null ||
                            block.anchoredImages.isNotEmpty() || exclusions[pages.lastIndex].orEmpty().any { it.second > top + .001f } ||
                            floating[pages.lastIndex].orEmpty().any { it.bottom > top + .001f } ||
                            floatingTables[pages.lastIndex].orEmpty().any { it.second > top + .001f })
                            fail(PdfFailureCode.UNSUPPORTED_TEXT, "A wrapped line requires a separate body paragraph without other floating content")
                        val columnRegion = columns?.let {
                            PdfPage(it.width(page, columnIndex), page.height, page.margins.copy(left = 0f, right = 0f))
                        }
                        if (columnRegion != null) {
                            val left = textLeft()
                            val origin = if (line.pageX) 0f else left
                            if (minOf(line.fromX, line.toX) + origin < left - .001f ||
                                maxOf(line.fromX, line.toX) + origin > left + columnRegion.width + .001f)
                                fail(PdfFailureCode.UNSUPPORTED_TEXT, "A wrapped line in columns must stay within its anchor column")
                        }
                        val measured = if (columnRegion == null) measuredAt(blockIndex) else measureParagraph(blockIndex, columnRegion)
                        val before = ParagraphSpacing.before(block, after, top <= page.margins.top + .001f)
                        val origin = top + before
                        val wrap = requireNotNull(line.paragraphWrap)
                        if (!blankHost) {
                            // A rule below the complete host paragraph only obstructs later body text.
                            val exclusion = (top + wrap.top) to (top + wrap.bottom)
                            val textEnd = origin + measured.height()
                            if (columnRegion != null || measured.breakAfter.isNotEmpty() ||
                                measured.lines.any { elements -> elements.any { !plainBodyText(it) } } ||
                                textEnd > exclusion.first + .001f)
                                fail(PdfFailureCode.UNSUPPORTED_TEXT, "A wrapped line must clear the text of its owning paragraph")
                            if (maxOf(textEnd, exclusion.second) > bottom + .001f)
                                fail(PdfFailureCode.CONTENT_OVERFLOW, "Wrapped line and its anchor need to fit on one page; " +
                                    "required=${maxOf(textEnd, exclusion.second) - top} pt; available=${bottom - top} pt")
                            pages.last() += translate(ParagraphLines.drawing(line, 0f), textLeft(), top)
                            var textTop = origin
                            for ((index, elements) in measured.lines.withIndex()) {
                                val lineHeight = measured.heights[index]
                                placeBodyLine(elements, textTop, lineHeight)
                                textTop += lineHeight
                            }
                            exclusions.getOrPut(pages.lastIndex) { mutableListOf() } += exclusion
                            top = textEnd + block.spaceAfter
                            after = block.spaceAfter
                            continue
                        }
                        val height = measured.heights.singleOrNull()
                            ?: fail(PdfFailureCode.UNSUPPORTED_TEXT, "Wrapped lines require one blank host line")
                        val markFitsAbove = before + height <= wrap.top + .001f
                        // When only the blank mark fits above the stroke, Word clears the following line in this column.
                        val next = document.blocks.getOrNull(blockIndex + 1) as? PdfParagraph
                        val clearAfterMark = columnRegion != null && columns.firstWidth != null && markFitsAbove &&
                            block.spaceAfter == 0f && blockIndex + 1 < (columns.endBlockIndex ?: document.blocks.size) && next != null &&
                            !next.format.pageBreakBefore && next.lines.isEmpty() && next.anchoredImages.isEmpty() &&
                            next.runs.all { it is PdfTextRun } &&
                            before + height + measureParagraph(blockIndex + 1, columnRegion).heights.first() > wrap.top + .001f
                        val wrapOrigin = if (clearAfterMark) top else origin
                        val exclusion = (wrapOrigin + wrap.top) to (wrapOrigin + wrap.bottom)
                        val textTop = if (markFitsAbove && (columnRegion == null || clearAfterMark)) origin else exclusion.second
                        val requiredBottom = maxOf(textTop + height, exclusion.second)
                        if (requiredBottom > bottom + .001f)
                            fail(PdfFailureCode.CONTENT_OVERFLOW, "Wrapped line and its anchor need to fit on one page; " +
                                "required=${requiredBottom - top} pt; available=${bottom - top} pt")
                        // The stroke is anchored before leading paragraph spacing. Wrapping shifts the host's line box.
                        pages.last() += translate(ParagraphLines.drawing(line, 0f), textLeft(), top)
                        placeBodyLine(measured.lines.single(), textTop, height)
                        if (columnRegion == null) exclusions.getOrPut(pages.lastIndex) { mutableListOf() } += exclusion
                        top = if (clearAfterMark) requiredBottom else textTop + height + block.spaceAfter
                        after = block.spaceAfter
                        continue
                    }
                    val movedPastFloatingTail = if ((format.keepWithNext || format.keepLines) && frames.isEmpty() && sideFrames.isEmpty() &&
                        block.anchoredImages.isEmpty() && sideTables[pages.lastIndex].isNullOrEmpty() &&
                        exclusions[pages.lastIndex].isNullOrEmpty()) {
                        val obstruction = floating[pages.lastIndex].orEmpty().filter { area ->
                            area.bottom >= bottom - .001f && area.top < bottom &&
                                (area.wrap == PdfImageWrap.TOP_BOTTOM || area.wrap == PdfImageWrap.BOTH &&
                                    area.left <= page.margins.left + .001f && area.right >= page.width - page.margins.right - .001f)
                        }.minOfOrNull { it.top }
                        obstruction != null && run {
                            val firstLineTop = top + ParagraphSpacing.before(block, after, top <= page.margins.top + .001f)
                            val firstLineBottom = firstLineTop + measuredAt(blockIndex).heights.first()
                            obstruction < firstLineBottom - .001f
                        }
                    } else false
                    // Measure the keep group on the next page when its first line has no usable area here.
                    val needsPageForInlinePicture = !inColumns && frames.isEmpty() && block.anchoredImages.isEmpty() &&
                        sideTables[pages.lastIndex].isNullOrEmpty() && pageAnchoredTables[pages.lastIndex].isNullOrEmpty() &&
                        exclusions[pages.lastIndex].isNullOrEmpty() && inlinePictureBlockedByFloatingImage(
                            block, page, top, after, floating[pages.lastIndex].orEmpty()) { measuredAt(blockIndex) }
                    if (movedPastFloatingTail || needsPageForInlinePicture) nextPage()
                    if (sideFrames.isNotEmpty() || block.anchoredImages.isNotEmpty() && columnPictures.isEmpty() ||
                        floating[pages.lastIndex].orEmpty().any { top < it.bottom - .001f }) {
                        val anchorPage = pages.lastIndex
                        val blankTables = blankPageTables[anchorPage].orEmpty()
                        val terminalPicture = blockIndex == document.blocks.lastIndex && unprintedBandAnchor(block)
                        val coveredBlankTables = if (blankTables.isEmpty() || sideFrames.isNotEmpty() || inColumns || !terminalPicture) emptyList()
                            else coveredBlankPageTables(block, page, top, after, blankTables)
                        if (sideTables[anchorPage].orEmpty().size != floatingTables[anchorPage].orEmpty().size - coveredBlankTables.size ||
                            pages.lastIndex in sideTables && block.anchoredImages.isNotEmpty())
                            fail(PdfFailureCode.UNSUPPORTED_TEXT, "Images beside floating tables are not qualified")
                        val earlierWrap = exclusions[anchorPage].orEmpty().filterNot { it in coveredBlankTables }
                        if (earlierWrap.any { top < it.second - .001f })
                            fail(PdfFailureCode.UNSUPPORTED_TEXT, "Combining image and text-frame wrapping is not qualified")
                        val imageOwner = if (earlierWrap.isEmpty() || block.anchoredImages.isEmpty()) block else {
                            val before = ParagraphSpacing.before(block, after, top <= page.margins.top + .001f)
                            block.copy(anchoredImages = block.anchoredImages.map { image ->
                                if (image.wrap == PdfImageWrap.NONE) image
                                else {
                                    if (image.wrap != PdfImageWrap.TOP_BOTTOM || image.anchor != PdfBoxAnchor.PARAGRAPH ||
                                        image.top - image.distances.top <= before + .001f)
                                        fail(PdfFailureCode.UNSUPPORTED_TEXT,
                                            "A picture after earlier wrapping must leave room above its wrap interval")
                                    image.withAnchorBeforeParagraphSpacing(true)
                                }
                            })
                        }
                        val result = ImageFlow.paragraph(imageOwner, page, pages, top, after, floating, measurer,
                            minOf(policy.maxPages, pageBudget), sideFrames, pageGeometry, sideTables, pictureLabel ?: pageArtwork,
                            backdropOrnaments + wrappedPictureBackdrops + contourOrnaments)
                        if (coveredBlankTables.isNotEmpty()) pageAnchoredTables[anchorPage]?.removeAll(coveredBlankTables)
                        if (pageGeometry != null) {
                            page = pageGeometry(pages.lastIndex)
                            bottom = page.height - page.margins.bottom
                        }
                        top = result
                        after = block.spaceAfter
                        continue
                    }
                    if (columns?.firstWidth != null) {
                        val terminal = (block.runs.lastOrNull() as? PdfPageBreak)?.takeIf {
                            !leadingPageBreak && it.advancesColumn && it.followingParagraphMark != null
                        }
                        val interior = block.runs.drop(if (leadingPageBreak) 1 else 0).dropLast(if (terminal == null) 0 else 1)
                        val innerBreak = interior.withIndex().singleOrNull { it.value is PdfPageBreak }
                        val splitAt = innerBreak?.takeIf { marker ->
                            val pageBreak = marker.value as PdfPageBreak
                            terminal == null && !leadingPageBreak && marker.index in 1 until block.runs.lastIndex &&
                                pageBreak.advancesColumn && pageBreak.followingParagraphMark == null && !format.keepLines &&
                                block.listLabel == null && block.borders == null && block.background == null && block.contents == null &&
                                block.endDestinations.isEmpty() && block.anchoredImages.isEmpty() && block.lines.isEmpty() && frames.isEmpty() &&
                                interior.all { it is PdfTextRun || it is PdfTab || it is PdfPageBreak }
                        }?.index
                        if (format.keepWithNext || splitAt == null && interior.any { it is PdfPageBreak } ||
                            terminal != null && (format.keepLines || block.borders != null || block.background != null ||
                                block.endDestinations.isNotEmpty()))
                            fail(PdfFailureCode.UNSUPPORTED_TEXT, "Unequal columns require whole paragraphs without chained keep or internal breaks")
                        val firstPart = if (splitAt == null) block else block.copy(runs = block.runs.take(splitAt))
                        var failedAtFreshFirstColumn = false
                        while (true) {
                            PageLayouter.checkCancellation()
                            val region = PdfPage(columns.width(page, columnIndex), page.height, page.margins.copy(left = 0f, right = 0f))
                            val measured = measureParagraph(blockIndex, region, firstPart)
                            val forcedStart = format.pageBreakBefore || leadingPageBreak || explicitlyStartedPage == pages.lastIndex
                            val spacing = ParagraphSpacing.before(block, after, top <= page.margins.top + .001f, forcedStart)
                            val end = if (terminal == null) measured.lines.size else {
                                val breakAt = measured.columnBreakAfter.singleOrNull()
                                if (breakAt != measured.lines.lastIndex - 1 || measured.breakAfter.size != 1)
                                    fail(PdfFailureCode.UNSUPPORTED_TEXT, "A terminal column break requires one following paragraph mark")
                                measured.lines.lastIndex
                            }
                            val standaloneBreak = terminal != null && interior.isEmpty()
                            val sourceSpacing = if (standaloneBreak) 0f else spacing
                            val required = sourceSpacing + measured.height(0, end)
                            if (fits(required)) {
                                for (image in columnPictures) {
                                    pages.last() += ImageFlow.placeFixedColumnPicture(image, page, top)
                                }
                                for (frame in frames) {
                                    val placed = BoxLayouter.layout(frame, page, top, measurer)
                                    checkFloatingTableOverlap(placed.top, maxOf(frame.height, placed.contentHeight))
                                    pages.last() += placed
                                }
                                top += sourceSpacing
                                for (i in 0 until end) {
                                    val height = measured.heights[i]
                                    placeBodyLine(measured.lines[i], top, height)
                                    top += height
                                }
                                if (terminal != null) {
                                    nextPage(explicitBreak = true, advanceColumn = true)
                                    // The before-spacing of a break-only paragraph follows its mark.
                                    val markSpacing = if (standaloneBreak) ParagraphSpacing.before(block, 0f, atStart = true) else 0f
                                    val markHeight = markSpacing + measured.heights[end]
                                    if (!fits(markHeight))
                                        fail(PdfFailureCode.CONTENT_OVERFLOW, "Column break paragraph mark does not fit; " +
                                            "required=${markHeight} pt; available=${bottom - top} pt")
                                    top += markHeight
                                } else if (splitAt != null) {
                                    nextPage(explicitBreak = true, advanceColumn = true)
                                    val continuation = block.copy(runs = block.runs.drop(splitAt + 1), format = format.copy(firstLineIndent = 0f))
                                    val destination = PdfPage(columns.width(page, columnIndex), page.height, page.margins.copy(left = 0f, right = 0f))
                                    val continued = measureParagraph(blockIndex, destination, continuation)
                                    val requiredContinuation = continued.height()
                                    if (!fits(requiredContinuation))
                                        fail(PdfFailureCode.CONTENT_OVERFLOW, "Column break continuation exceeds remaining area height; " +
                                            "required=$requiredContinuation pt; available=${bottom - top} pt")
                                    for ((i, line) in continued.lines.withIndex()) {
                                        val height = continued.heights[i]
                                        placeBodyLine(line, top, height)
                                        top += height
                                    }
                                }
                                top += block.spaceAfter
                                after = block.spaceAfter
                                break
                            }
                            if (!format.keepLines && fits(spacing + measured.heights.first()))
                                fail(PdfFailureCode.UNSUPPORTED_TEXT, "A paragraph split across unequal columns is not qualified")
                            if (top <= page.margins.top + .001f) {
                                if (columnIndex == 1 && failedAtFreshFirstColumn)
                                    fail(PdfFailureCode.CONTENT_OVERFLOW, "A whole paragraph exceeds the available unequal column height; " +
                                        "required=$required pt; available=${bottom - top} pt")
                                if (columnIndex == 0) failedAtFreshFirstColumn = true
                            }
                            nextPage()
                        }
                        continue
                    }
                    val measured = measuredAt(blockIndex)
                    val reserved = exclusions[pages.lastIndex].orEmpty()
                    val activeFrame = reserved.any { top < it.second - .001f }
                    val widowControl = format.widowControl && !activeFrame
                    val precedingFrame = document.blocks.getOrNull(blockIndex - 1) as? PdfTextBox
                    if (precedingFrame?.wrap == PdfBoxWrap.TOP_BOTTOM && precedingFrame.anchorParagraphId != null) {
                        val spacing = ParagraphSpacing.before(block, after, top <= page.margins.top + .001f)
                        val firstHeight = if (format.keepLines) measured.height() else measured.heights.first()
                        val clear = WrappedFrameParagraphs.firstClearPosition(reserved, top + spacing, firstHeight)
                        // Word reapplies the owner's leading space when the anchor pushes its first line down.
                        if (clear > top + spacing + .001f) {
                            if (clear + spacing + firstHeight > bottom + .001f)
                                fail(PdfFailureCode.UNSUPPORTED_TEXT, "Spacing below a full-width text frame must fit on its anchor page")
                            top = clear
                        }
                    }
                    if (activeFrame && (format.keepWithNext || format.keepLines || format.widowControl && measured.lines.size > 1)) {
                        val last = WrappedFrameParagraphs.lastIfFits(document.blocks, blockIndex, top, after,
                            page.margins.top, bottom, reserved, ::measuredAt)
                            ?: fail(PdfFailureCode.UNSUPPORTED_TEXT, "Paragraph keep rules with wrapped frames require the group to fit on the current page")
                        protectedThrough = maxOf(protectedThrough, last)
                    }
                    val forcedStart = format.pageBreakBefore || leadingPageBreak || explicitlyStartedPage == pages.lastIndex
                    var before = if (movedPastFloatingTail) 0f
                        else ParagraphSpacing.before(block, after, top <= page.margins.top + .001f, forcedStart)
                    if (frames.isEmpty() && !activeFrame && ParagraphSpacing.finalTableMarkFits(document.blocks, blockIndex,
                            top + before + measured.height(), bottom, nominalBottom)) continue
                    if (measured.breakAfter.isNotEmpty()) {
                        if (activeFrame)
                            fail(PdfFailureCode.UNSUPPORTED_TEXT, "Inline page breaks with wrapped frames are not qualified")
                        if (format.keepWithNext || format.keepLines)
                            fail(PdfFailureCode.UNSUPPORTED_TEXT, "Inline page breaks with paragraph keep rules are not qualified")
                        if (!fits(before + measured.heights.first())) nextPage() else top += before
                        var consumed = 0
                        while (consumed < measured.lines.size) {
                            PageLayouter.checkCancellation()
                            val boundary = measured.breakAfter.firstOrNull { it >= consumed }?.plus(1) ?: measured.lines.size
                            while (consumed < boundary) {
                                var count = 0
                                while (consumed + count < boundary && measured.height(consumed, consumed + count + 1) <= bottom - top + .001f) count++
                                val left = boundary - consumed
                                if (format.widowControl && count < left && left - count == 1) count--
                                val minimum = if (format.widowControl) minOf(2, left) else 1
                                if (count < minimum) {
                                    if (top <= page.margins.top + .001f) overflow()
                                    nextPage(); continue
                                }
                                repeat(count) {
                                    PageLayouter.checkCancellation()
                                    placeBodyLine(measured.lines[consumed], top, measured.heights[consumed])
                                    top += measured.heights[consumed++]
                                }
                                if (consumed < boundary) nextPage()
                            }
                            if (consumed - 1 in measured.breakAfter &&
                                (consumed < measured.lines.size || blockIndex < document.blocks.lastIndex))
                                nextPage(explicitBreak = true, advanceColumn = consumed - 1 in measured.columnBreakAfter)
                        }
                        after = if (measured.lines.lastIndex in measured.breakAfter) 0f else block.spaceAfter
                        top += after
                        continue
                    }
                    if (format.keepWithNext) before = keepBefore(blockIndex, before)
                    if (format.keepLines) {
                        val contentHeight = measured.height()
                        if (contentHeight > freshHeight(contentHeight) + .001f) overflow()
                        if (activeFrame) {
                            top = WrappedFrameParagraphs.firstClearPosition(reserved, top + before, contentHeight) - before
                        } else if (!fits(before + contentHeight)) {
                            nextPage()
                            before = 0f
                        }
                    }
                    val anchorPage = pages.lastIndex
                    val anchorTop = top
                    var placedFrames = false
                    fun placeOwnedLine(line: List<PositionedElement>, y: Float, height: Float) {
                        if (!placedFrames && frames.isNotEmpty()) {
                            val frameTop = if (pages.lastIndex == anchorPage) anchorTop else page.margins.top
                            for (frame in frames) {
                                val box = BoxLayouter.layout(frame, page, frameTop, measurer)
                                checkFloatingTableOverlap(box.top, maxOf(frame.height, box.contentHeight))
                                pages.last() += box
                            }
                            placedFrames = true
                        }
                        placeBodyLine(line, y, height)
                    }

                    val compactHeight = if (columns?.balance != true && blockIndex > protectedThrough && exclusions[pages.lastIndex].isNullOrEmpty())
                        naturalHeightAtPageEnd(measured) else null
                    if (compactHeight != null && !fits(before + measured.heights.first()) && fits(before + compactHeight)) {
                        placeOwnedLine(measured.lines.single(), top + before, compactHeight)
                        top = bottom
                        after = block.spaceAfter
                        continue
                    }
                    val compactExact = columns?.balance != true && suppressExactBottomLeading && format.exactLineHeight != null && format.textDirection == null &&
                        blockIndex > protectedThrough && !format.keepLines && !format.keepWithNext && !activeFrame && frames.isEmpty() &&
                        block.borders == null && block.background == null && block.lines.isEmpty() && block.listLabel == null
                    fun inkFits(index: Int, available: Float): Boolean = compactExact &&
                        textInkBottom(measured.lines[index], measurer)?.let { it <= available + .001f } == true
                    if (!fits(before + measured.heights.first()) && !inkFits(0, bottom - top - before)) {
                        // A one-point final paragraph mark has no ink and can fit inside the saved bottom margin
                        // even when an empty footer reserves a little extra body space.
                        val trailingBlankMark = pageBudget == 1 && blockIndex == document.blocks.lastIndex && columns == null &&
                            frames.isEmpty() && !activeFrame && !forcedStart && before == 0f && block.spaceAfter == 0f &&
                            block.minimumLineStyle?.size == 1f && block.anchoredImages.isEmpty() && block.pageOffset == null &&
                            measured.lines.size == 1 && top + measured.height() <= nominalBottom + .001f && unprintedBandAnchor(block)
                        if (trailingBlankMark) continue
                        nextPage()
                    } else top += before
                    if (!widowControl || format.keepLines) {
                        for ((lineIndex, line) in measured.lines.withIndex()) {
                            val lineHeight = measured.heights[lineIndex]
                            if (lineHeight > freshHeight(lineHeight)) overflow()
                            if (!fits(lineHeight) && inkFits(lineIndex, bottom - top)) {
                                placeOwnedLine(line, top, bottom - top)
                                top = bottom
                            } else {
                                avoid(lineHeight)
                                placeOwnedLine(line, top, lineHeight)
                                top += lineHeight
                            }
                        }
                    } else {
                        var consumed = 0
                        while (consumed < measured.lines.size) {
                            PageLayouter.checkCancellation()
                            val left = measured.lines.size - consumed
                            var count = 0
                            while (count < left && measured.height(consumed, consumed + count + 1) <= bottom - top + .001f) count++
                            val extra = consumed + count
                            val compacted = count < left && compactExact && inkFits(extra, bottom - top - measured.height(consumed, extra))
                            if (compacted) count++
                            if (count < left && left - count == 1) count--
                            if (count < minOf(2, left)) {
                                if (top <= page.margins.top + .001f) overflow()
                                nextPage(); continue
                            }
                            repeat(count) {
                                val height = if (compacted && consumed == extra) bottom - top else measured.heights[consumed]
                                placeOwnedLine(measured.lines[consumed], top, height)
                                top += height
                                consumed++
                            }
                            if (consumed < measured.lines.size) nextPage()
                        }
                    }
                    top += block.spaceAfter
                    after = block.spaceAfter
                }
                is PdfImage -> {
                    if (floating[pages.lastIndex].orEmpty().any { top < it.bottom }) fail(PdfFailureCode.UNSUPPORTED_TEXT, "Inline block images beside floating images are not qualified")
                    if (block.width > width || block.height > freshHeight(block.height)) overflow()
                    avoid(block.height)
                    if (!fits(block.height)) nextPage()
                    checkFloatingTableOverlap(top, block.height)
                    pages.last() += PositionedImage(block, page.margins.left, top)
                    top += block.height
                    after = 0f
                }
                is PdfTable -> {
                    if (floating[pages.lastIndex].orEmpty().any { top < it.bottom }) fail(PdfFailureCode.UNSUPPORTED_TEXT, "Tables beside floating images are not qualified")
                    val wrapping = wrappingTables[pages.lastIndex].orEmpty()
                    val frameExclusions = exclusions[pages.lastIndex].orEmpty().filter { it !in wrapping && top < it.second - .001f }
                    if (frameExclusions.isNotEmpty() && (block.anchoredTopOffset != null ||
                            !paragraphFrameExclusions[pages.lastIndex].orEmpty().containsAll(frameExclusions)))
                        fail(PdfFailureCode.UNSUPPORTED_TEXT, "A table next to an active wrapped frame is not qualified")
                    val measured = TableLayouter.measure(block, measurer, width, bodyPage = page)
                    TableLayouter.checkWidth(measured.table, width, page.margins.left, page.width - page.margins.left)
                    if (block.anchoredTopOffset == null) {
                        for ((start, end) in (wrapping + frameExclusions).sortedBy { it.first }) {
                            if (top >= end - .001f || top + measured.height <= start + .001f) continue
                            if (measured.heights.size > 1 && top + measured.heights.first() + measured.closing <= start + .001f) {
                                val objectType = if ((start to end) in frameExclusions) "a wrapped frame" else "an anchored table"
                                fail(PdfFailureCode.UNSUPPORTED_TEXT, "Tables split around $objectType are not qualified")
                            }
                            top = end
                            after = 0f
                        }
                    }
                    val wholeNestedRow = block.requiresWholeNestedRow()
                    if (wholeNestedRow && !fits(measured.height))
                        fail(PdfFailureCode.CONTENT_OVERFLOW,
                            "Nested table row needs whole placement; required=${measured.height} pt; available=${bottom - top} pt")
                    val offset = block.anchoredTopOffset
                    var initialAnchorOffset = 0f
                    if (offset != null) {
                        val height = measured.contentEnd + measured.closing
                        val anchorLeftAllowance = when {
                            block.pageRelativeTopOffset != null -> .501f
                            block.fullWidthAnchorWrap -> (measured.table.border?.width ?: 0f) / 2f + .001f
                            else -> .001f
                        }
                        val spansFullWidth = measured.table.leftIndent <= anchorLeftAllowance &&
                            measured.table.leftIndent + measured.table.columnWidths.sum() >= width - 1.001f
                        val previous = if (offset < 0f) document.blocks.getOrNull(blockIndex - 1) as? PdfParagraph else null
                        val emptyAnchor = previous != null && previous.listLabel == null && previous.anchoredImages.isEmpty() &&
                            previous.lines.isEmpty() && previous.borders == null && previous.background == null &&
                            previous.pageOffset == null && previous.endDestinations.isEmpty() && previous.runs.all { run ->
                                run is PdfTextRun && run.text.isBlank() && run.navigation == null &&
                                    !run.style.underline && !run.style.strikethrough && run.style.background == null && run.style.runBorder == null
                            }
                        // Only the single exact blank line can use the dedicated anchor relocation below.
                        val reflowEarlierText = block.reflowEarlierText && (!emptyAnchor ||
                            previous?.format?.exactLineHeight == null || -offset > measuredAt(blockIndex - 1).height() + .001f)
                        val start = if (block.pageRelativeTopOffset != null) {
                            val clearPageStart = offset >= 1f && policy.bands.isEmpty() &&
                                (offset + height <= page.margins.top + .001f || pages.last().all { item ->
                                    item is PositionedText && item.text.isBlank() && !item.decoration &&
                                        item.navigation == null && item.background == null && item.style.background == null &&
                                        item.style.runBorder == null && !item.style.underline && !item.style.strikethrough
                                })
                            if (offset < top - .001f && !clearPageStart) {
                                val intrusion = offset + height - page.margins.top
                                val canReserveBodySpace = offset >= 1f && spansFullWidth && policy.bands.isEmpty() && pageGeometry == null &&
                                    activeColumns == null && floatingTables[pages.lastIndex].orEmpty().all { (_, end) -> end <= offset + .001f } &&
                                    exclusions[pages.lastIndex].orEmpty().all { it in wrapping }
                                val reservesPageTop = canReserveBodySpace && offset <= page.margins.top + .001f && intrusion > 0f
                                val firstAffected = if (canReserveBodySpace && offset > page.margins.top + .001f &&
                                    bodyLinePage == pages.lastIndex) placedBodyLines.indexOfFirst { line ->
                                    line.top < offset + height - .001f && line.top + line.height > offset + .001f
                                } else -1
                                val firstLine = placedBodyLines.getOrNull(firstAffected)
                                val precedingBody = pages.last()
                                val stationaryPaint = pageAnchoredTablePaint[pages.lastIndex].orEmpty()
                                val usesParagraphSpacing = canReserveBodySpace && firstLine == null &&
                                    bodyLinePage == pages.lastIndex && after > 0f && offset >= top - after - .001f &&
                                    offset + height <= bottom + .001f && placedBodyLines.lastOrNull()?.let { line ->
                                        line.top + line.height <= offset + .001f &&
                                            (line.firstElement until precedingBody.size).all { index ->
                                                stationaryPaint.any { index in it } || plainBodyText(precedingBody[index])
                                            }
                                    } == true
                                // The whole first line is displaced when a full-width table occupies the page top.
                                if (reservesPageTop && top + intrusion > bottom + .001f) nextPage()
                                else if (reservesPageTop && precedingBody.all(::plainBodyText)) {
                                    displaceBodyText(precedingBody, 0, intrusion)
                                } else if (usesParagraphSpacing) {
                                    // The fixed anchor occupies only the trailing gap, so preceding lines stay put.
                                    top = maxOf(top, offset + height)
                                    after = 0f
                                } else if (firstLine != null &&
                                    (firstLine.firstElement until precedingBody.size).all { index ->
                                        stationaryPaint.any { index in it } || plainBodyText(precedingBody[index])
                                    }) {
                                    val displacement = offset + height - firstLine.top
                                    if (top + displacement > bottom + .001f) nextPage()
                                    else displaceBodyText(precedingBody, firstLine.firstElement, displacement, stationaryPaint)
                                } else fail(PdfFailureCode.UNSUPPORTED_TEXT, "Page-relative tables require a position at or below preceding body flow")
                            }
                            offset
                        } else if (reflowEarlierText) {
                            val candidate = top + offset
                            val firstLine = if (bodyLinePage == pages.lastIndex) placedBodyLines.firstOrNull { line ->
                                line.top < candidate + height - .001f && line.top + line.height > candidate + .001f
                            } else null
                            val elements = pages.last()
                            if (!spansFullWidth || policy.bands.isNotEmpty() || pageGeometry != null || activeColumns != null ||
                                candidate < 1f || floatingTables[pages.lastIndex].orEmpty().isNotEmpty() ||
                                exclusions[pages.lastIndex].orEmpty().isNotEmpty() ||
                                firstLine == null && elements.isNotEmpty() ||
                                firstLine != null && !elements.subList(firstLine.firstElement, elements.size).all(::plainBodyText))
                                fail(PdfFailureCode.UNSUPPORTED_TEXT, "An upward wrapping table requires unobstructed ordinary body text")
                            val displacement = firstLine?.let { candidate + height - it.top } ?: 0f
                            if (maxOf(top + displacement, candidate + height) > bottom + .001f) {
                                nextPage()
                                (top + offset).takeIf { it >= 1f }
                                    ?: fail(PdfFailureCode.UNSUPPORTED_TEXT, "An upward wrapping table exceeds the physical page")
                            } else {
                                if (firstLine != null) displaceBodyText(elements, firstLine.firstElement, displacement)
                                candidate
                            }
                        } else if (block.fullWidthAnchorWrap && floatingTables[pages.lastIndex].orEmpty().size == wrapping.size) {
                            WrappedFrameParagraphs.firstClearPosition(wrapping, top + offset, height)
                        } else top + offset
                        val relocatedBlankHeight = if (offset < 0f && !reflowEarlierText) {
                            if (!emptyAnchor || start < page.margins.top - .001f ||
                                -offset > measuredAt(blockIndex - 1).height() + .001f ||
                                exclusions[pages.lastIndex].orEmpty().any { (left, right) -> start < right - .001f && start + height > left + .001f })
                                fail(PdfFailureCode.UNSUPPORTED_TEXT, "An upward floating table offset requires clear space in its blank anchor paragraph")
                            if (block.fullWidthAnchorWrap) {
                                val blank = requireNotNull(previous)
                                if (blank.format.exactLineHeight == null || blank.spaceBefore != 0f || blank.spaceAfter != 0f ||
                                    blank.format.keepLines || blank.format.keepWithNext || blank.format.pageBreakBefore ||
                                    activeColumns != null || start + height + measuredAt(blockIndex - 1).height() > bottom + .001f)
                                    fail(PdfFailureCode.UNSUPPORTED_TEXT, "An upward wrapping table requires one exact blank anchor line on the same page")
                                measuredAt(blockIndex - 1).height()
                            } else 0f
                        } else 0f
                        val available = bottom - start
                        val existing = floatingTables[pages.lastIndex].orEmpty()
                        // A nonoverlapping text-relative table that fills the column uses ordinary row
                        // pagination at the page edge. Its saved offset applies only to its first fragment.
                        val canContinueRows = block.fullWidthAnchorWrap && block.pageRelativeTopOffset == null &&
                            offset >= 0f && spansFullWidth
                        if (height > available + .001f && !block.reserveAnchoredTableSpace && !canContinueRows) {
                            fail(PdfFailureCode.CONTENT_OVERFLOW, "Floating table exceeds its anchor page; required=$height pt; available=$available pt")
                        }
                        fun intersects(top: Float, bottom: Float) = top < start + height - .001f && bottom > start + .001f
                        val artworkOverlaps = pages.last().any { item ->
                            when (item) {
                                is PositionedBox -> intersects(item.top, item.top + maxOf(item.box.height, item.contentHeight))
                                is PositionedImage -> intersects(maxOf(item.top, item.clip?.top ?: item.top),
                                    minOf(item.top + item.image.height, item.clip?.bottom ?: item.top + item.image.height))
                                is PositionedStroke -> item.layer != StrokeLayer.FLOW &&
                                    intersects(minOf(item.top, item.endY) - item.stroke.extent / 2f,
                                        maxOf(item.top, item.endY) + item.stroke.extent / 2f)
                                else -> false
                            }
                        }
                        if (artworkOverlaps || existing.isNotEmpty() && (!block.fullWidthAnchorWrap || existing.size != wrapping.size ||
                                existing.any { (left, right) -> intersects(left, right) }))
                            fail(PdfFailureCode.UNSUPPORTED_TEXT, "Overlapping floating body objects are not qualified")
                        if (height <= available + .001f) {
                            val left = page.margins.left + measured.table.leftIndent
                            val pageElements = pages.last()
                            val firstPaint = pageElements.size
                            TableLayouter.slice(measured, 0f, measured.contentEnd, left, start, pageElements)
                            val exclusion = start to start + height
                            floatingTables.getOrPut(pages.lastIndex) { mutableListOf() } += exclusion
                            if (block.pageRelativeTopOffset != null) {
                                pageAnchoredTables.getOrPut(pages.lastIndex) { mutableListOf() } += exclusion
                                if (isUnpaintedPageTable(block))
                                    blankPageTables.getOrPut(pages.lastIndex) { mutableListOf() } += exclusion
                                if (block.fullWidthAnchorWrap)
                                    pageAnchoredTablePaint.getOrPut(pages.lastIndex) { mutableListOf() } += firstPaint until pageElements.size
                            }
                            block.sideAnchorClearance?.let { clearance ->
                                val right = left + measured.table.columnWidths.sum()
                                if (left - clearance <= page.margins.left + .001f || right + clearance < page.width - page.margins.right - .001f)
                                    fail(PdfFailureCode.UNSUPPORTED_TEXT, "A side-wrapped table must reach the right text margin")
                                val bounds = RectangleClip(left, start, right, start + height)
                                sideTables.getOrPut(pages.lastIndex) { mutableListOf() } += ImageFlow.SideTable(bounds, clearance)
                            }
                            if (block.fullWidthAnchorWrap) {
                                // The qualified Word anchors reserve at least one point of side clearance.
                                if (!spansFullWidth)
                                    fail(PdfFailureCode.UNSUPPORTED_TEXT, "A full-width wrapping table must cover the text column")
                                wrappingTables.getOrPut(pages.lastIndex) { mutableListOf() } += exclusion
                                exclusions.getOrPut(pages.lastIndex) { mutableListOf() } += exclusion
                            }
                            if (block.reserveAnchoredTableSpace) {
                                top = start + height
                                after = 0f
                            }
                            if (relocatedBlankHeight != 0f) {
                                // The wrapping table displaces the blank line that would have intersected its body.
                                top = start + height + relocatedBlankHeight
                                after = 0f
                            }
                            continue
                        }
                        top = start
                        initialAnchorOffset = offset
                    }

                    checkFloatingTableOverlap(top, measured.contentEnd + measured.closing)
                    val headerHeight = measured.offsets[block.repeatedHeaderRows]
                    fun freshData(required: Float = 0f) = freshHeight(headerHeight + required) - headerHeight
                    val frame = measured.frame + measured.closing
                    if (freshData(frame + .001f) <= frame) overflow()
                    if (block.rows.drop(block.repeatedHeaderRows).any {
                            val minimum = (it.minimumHeight ?: 0f) + measured.closing
                            minimum > freshData(minimum) + .001f
                        }) overflow()
                    val left = page.margins.left + measured.table.leftIndent

                    fun headers() {
                        TableLayouter.slice(measured, 0f, headerHeight, left, top, pages.last())
                        top += headerHeight
                    }

                    var index = block.repeatedHeaderRows
                    val first = measured.heights[index]
                    val firstRow = block.rows[index]
                    val minimumOwnsFirstHeight = firstRow.minimumHeight?.let { it >= first - .001f } == true
                    val firstSplittable = !wholeNestedRow && firstRow.allowSplit && !minimumOwnsFirstHeight &&
                        measured.cells.none { it.placement.cell.rowSpan > 1 } &&
                        TableLayouter.canFragmentRow(measured, index)
                    val firstFits = if (firstSplittable) {
                        val capacity = bottom - top - headerHeight - measured.frameAt(index) - measured.closing
                        TableLayouter.cut(measured, index, 0f, maxOf(0f, capacity)) > .001f
                    } else fits(headerHeight + minOf(first, freshData() - measured.closing) + measured.closing)
                    val firstKeepEnd = measured.keepGroupEnds[index]
                    val initialFits = if (firstKeepEnd == index) firstFits else
                        fits(headerHeight + measured.rowsHeight(index, firstKeepEnd) + measured.closing)
                    if (!initialFits || !firstRow.allowSplit && first > freshData(first) && top > page.margins.top + 0.001f) {
                        if (firstKeepEnd == index || top > page.margins.top + .001f) {
                            nextPage()
                            top += initialAnchorOffset
                            if (initialAnchorOffset > 0f && !fits(headerHeight + measured.closing + measured.frameAt(index)))
                                fail(PdfFailureCode.CONTENT_OVERFLOW, "Floating table exceeds its anchor page; required=${headerHeight + measured.closing + measured.frameAt(index)} pt; available=${bottom - top} pt")
                        }
                    }
                    headers()
                    val tableStartPage = pages.size
                    val conflictingBorders = measured.customBorders && !measured.consistentBorders
                    var matchedBorderBreaks = 0
                    var unprotectedThrough = -1
                    while (index < block.rows.size) {
                        PageLayouter.checkCancellation()
                        if (index in measured.pageBreakRows && top > page.margins.top + headerHeight + .001f) {
                            if (conflictingBorders) {
                                if (!TableLayouter.canContinueBetweenRows(measured, index))
                                    fail(PdfFailureCode.UNSUPPORTED_TEXT, "Conflicting custom table borders across a requested page break are not qualified")
                                matchedBorderBreaks++
                            }
                            nextPage(explicitBreak = true)
                            headers()
                        }
                        val keepEnd = measured.keepGroupEnds[index]
                        if (index > unprotectedThrough && keepEnd > index) {
                            val groupHeight = measured.rowsHeight(index, keepEnd) + measured.closing
                            if (!fits(groupHeight) && top > page.margins.top + headerHeight + .001f) {
                                if (conflictingBorders && TableLayouter.canContinueBetweenRows(measured, index)) matchedBorderBreaks++
                                nextPage(); headers()
                                continue
                            }
                            // An oversized group starts on a fresh page and then follows normal row pagination.
                            if (groupHeight > freshData(groupHeight) + .001f) {
                                if (measured.hasMergedRowGroups)
                                    fail(PdfFailureCode.UNSUPPORTED_TEXT, "Merged row group exceeds a fresh page with conflicting borders")
                                unprotectedThrough = keepEnd
                            }
                        }
                        val row = block.rows[index]
                        val height = measured.heights[index]
                        if (fits(height + measured.closing)) {
                            val start = index
                            var sum = 0f
                            while (index < block.rows.size) {
                                PageLayouter.checkCancellation()
                                if (index > start && index in measured.pageBreakRows) break
                                val last = if (index <= unprotectedThrough) index else measured.keepGroupEnds[index]
                                val candidate = measured.rowsHeight(index, last)
                                if (!fits(sum + candidate + measured.closing)) break
                                sum += candidate
                                index = last + 1
                            }
                            TableLayouter.slice(measured, measured.offsets[start], measured.offsets[index], left, top, pages.last(), closeStart = start > block.repeatedHeaderRows, closeEnd = index < block.rows.size)
                            top += sum
                            continue
                        }
                        val minimumOwnsHeight = row.minimumHeight?.let { it >= height - .001f } == true
                        val wholeRow = height + measured.closing
                        if (conflictingBorders && wholeRow <= freshData(wholeRow) && TableLayouter.canContinueBetweenRows(measured, index)) {
                            val capacity = bottom - top - measured.frameAt(index) - measured.fragmentClosing(index)
                            val noPieceFits = measured.rowCells(index).all { cell ->
                                cell.pieces.none { piece -> piece.top + piece.height <= capacity + .001f }
                            }
                            val belowFirstFragmentMinimum = measured.fittedCellOutlineFlow &&
                                row.minimumHeight?.let { bottom - top - measured.fragmentClosing(index) < it - .001f } == true
                            if (!row.allowSplit || minimumOwnsHeight || noPieceFits || belowFirstFragmentMinimum) {
                                nextPage()
                                headers()
                                matchedBorderBreaks++
                                continue
                            }
                        }
                        if ((!row.allowSplit || minimumOwnsHeight) && wholeRow <= freshData(wholeRow)) { nextPage(); headers(); continue }
                        if (measured.customBorders && !row.allowSplit) fail(PdfFailureCode.UNSUPPORTED_TEXT, "Oversized non-splitting custom-border rows are not qualified")
                        if (!row.allowSplit && !row.splitOversized) overflow()
                        if (measured.cells.any { it.placement.cell.rowSpan > 1 }) overflow()
                        if (!row.allowSplit && top > page.margins.top + headerHeight + 0.001f) { nextPage(); headers() }
                        val end = measured.rowCells(index).maxOf { it.contentHeight }
                        var consumed = 0f
                        while (consumed < end - 0.001f) {
                            val capacity = bottom - top - measured.frameAt(index) - measured.fragmentClosing(index)
                            val cut = TableLayouter.cut(measured, index, consumed, consumed + maxOf(0f, capacity))
                            if (cut <= consumed + 0.001f) {
                                if (top <= page.margins.top + headerHeight + 0.001f) overflow()
                                nextPage()
                                headers()
                                if (conflictingBorders) matchedBorderBreaks++
                                continue
                            }
                            top += TableLayouter.fragment(measured, index, consumed, cut, left, top, pages.last())
                            consumed = cut
                            if (consumed < end - 0.001f) {
                                nextPage()
                                headers()
                                if (conflictingBorders) matchedBorderBreaks++
                            }
                        }
                        index++
                    }
                    top += measured.closing
                    if (conflictingBorders && pages.size - tableStartPage != matchedBorderBreaks)
                        fail(PdfFailureCode.UNSUPPORTED_TEXT, "Conflicting custom table borders across pages are not qualified")
                    after = 0f
                }
            }
        }
        return pages.mapIndexed { index, elements ->
            val anchored = pageAnchoredTables[index].orEmpty()
            if (anchored.isNotEmpty() && elements.any { item -> overlapsPageAnchoredTable(item, anchored) })
                fail(PdfFailureCode.UNSUPPORTED_TEXT, "Overlapping floating body objects are not qualified")
            PageLayout(pageGeometry?.invoke(index) ?: page, ParagraphLines.connect(elements))
        }
    }

    private fun isUnpaintedPageTable(table: PdfTable): Boolean {
        if (!table.fullWidthAnchorWrap || table.border != null || table.repeatedHeaderRows != 0) return false
        val row = table.rows.singleOrNull() ?: return false
        val cell = row.cells.singleOrNull() ?: return false
        val paragraph = cell.printableBlocks.singleOrNull() as? PdfParagraph ?: return false
        return row.continuationParagraph == null && cell.borders == null && cell.background == null &&
            cell.rowSpan == 1 && cell.columnSpan == 1 && paragraph.anchoredImages.isEmpty() &&
            paragraph.cellPaths.isEmpty() && paragraph.cellRectangle == null && unprintedBandAnchor(paragraph)
    }

    internal fun paragraphWithRtlTabPrefix(paragraph: PdfParagraph, width: Float, measurer: TextMeasurer): PdfParagraph {
        val format = paragraph.format
        if (format.textDirection != PdfTextDirection.RIGHT_TO_LEFT || paragraph.runs.firstOrNull() !is PdfTab ||
            paragraph.listLabel != null || paragraph.anchoredImages.isNotEmpty() || paragraph.lines.isNotEmpty() ||
            paragraph.background != null || paragraph.borders != null || paragraph.endDestinations.isNotEmpty()) return paragraph
        val tabs = paragraph.runs.takeWhile { it is PdfTab }.filterIsInstance<PdfTab>()
        if (tabs.any { it.navigation != null || it.style.underline || it.style.strikethrough ||
                it.style.background != null || it.style.runBorder != null }) return paragraph
        val tail = paragraph.runs.drop(tabs.size)
        if (tail.any { it !is PdfTextRun || it.navigation != null || it.semantics != null }) return paragraph
        val ruler = format.tabs ?: PdfTabSettings()
        if (ruler.stops.any { it.leader != PdfTabLeader.NONE || it.alignment == PdfTabAlignment.DECIMAL }) return paragraph
        var distance = format.rightIndent + format.firstLineIndent
        var alignment = PdfTabAlignment.LEFT
        for (tab in tabs) {
            val stop = ruler.stops.firstOrNull { it.position > distance + .001f }
            distance = stop?.position ?: (kotlin.math.floor((distance + .001f) / ruler.defaultInterval) + 1) * ruler.defaultInterval
            alignment = stop?.alignment ?: PdfTabAlignment.LEFT
        }
        // Word measures the ruler from the right margin for these ordinary RTL prefixes.
        val printedWidth = tail.filterIsInstance<PdfTextRun>().sumOf { measurer.measure(it.text, it.style).width.toDouble() }.toFloat()
        val right = distance - when (alignment) {
            PdfTabAlignment.CENTER -> printedWidth / 2f
            PdfTabAlignment.RIGHT -> printedWidth
            else -> 0f
        }
        if (right < 0f || width - right - printedWidth < -.001f)
            fail(PdfFailureCode.CONTENT_OVERFLOW, "RTL tab field exceeds the available body width; " +
                "required=${maxOf(distance, right + printedWidth)} pt; available=$width pt")
        val minimumStyle = paragraph.minimumLineStyle ?: tabs.map(PdfTab::style).maxBy(PdfTextStyle::size)
        return paragraph.copy(runs = tail.ifEmpty { listOf(PdfTextRun(" ", minimumStyle)) },
            format = format.copy(alignment = PdfAlignment.RIGHT, leftIndent = 0f, rightIndent = right,
                firstLineIndent = 0f, tabs = null)).withMinimumLineStyle(minimumStyle).withExplicitLineBreaksOnly(true)
    }

    private fun inlinePictureFitsBodyEdge(paragraph: PdfParagraph, bodyWidth: Float): Boolean {
        val picture = paragraph.runs.singleOrNull() as? PdfImageRun ?: return false
        val format = paragraph.format
        if (!picture.clipToLine || format.alignment != PdfAlignment.LEFT || format.rightIndent <= 0f ||
            format.leftIndent != 0f || format.firstLineIndent != 0f || format.textDirection != null ||
            paragraph.listLabel != null || paragraph.anchoredImages.isNotEmpty() || paragraph.lines.isNotEmpty() ||
            paragraph.borders != null || paragraph.background != null || paragraph.endDestinations.isNotEmpty()) return false
        val width = picture.image.width + picture.padding.left + picture.padding.right
        // Word keeps an isolated inline picture inside the body even when the text indent is narrower.
        return width > bodyWidth - format.rightIndent + .001f && width <= bodyWidth + .001f
    }

    private fun inlinePictureBlockedByFloatingImage(
        paragraph: PdfParagraph,
        page: PdfPage,
        top: Float,
        previousAfter: Float,
        exclusions: List<ImageFlow.Exclusion>,
        measured: () -> MeasuredParagraph,
    ): Boolean {
        val picture = paragraph.runs.singleOrNull() as? PdfImageRun ?: return false
        if (!picture.clipToLine || paragraph.listLabel != null || paragraph.format.keepWithNext ||
            paragraph.format.keepLines || paragraph.format.textDirection != null ||
            paragraph.lines.isNotEmpty() || paragraph.borders != null || paragraph.background != null ||
            paragraph.endDestinations.isNotEmpty()) return false
        val obstruction = exclusions.filter { it.bottom > top + .001f }.singleOrNull() ?: return false
        if (obstruction.wrap != PdfImageWrap.BOTH || obstruction.polygon != null) return false
        val lineTop = top + ParagraphSpacing.before(paragraph, previousAfter, top <= page.margins.top + .001f)
        val left = page.margins.left + paragraph.format.leftIndent + maxOf(0f, paragraph.format.firstLineIndent)
        val right = page.width - page.margins.right - paragraph.format.rightIndent
        val availableAtSides = maxOf(obstruction.left - left, right - obstruction.right)
        if (picture.image.width <= availableAtSides + .001f) return false
        val height = measured().heights.singleOrNull() ?: return false
        val bodyBottom = page.height - page.margins.bottom
        return lineTop + height > obstruction.top + .001f && lineTop < obstruction.bottom - .001f &&
            obstruction.bottom + height > bodyBottom + .001f
    }

    private fun coveredBlankPageTables(paragraph: PdfParagraph, page: PdfPage, top: Float, after: Float,
                                       blankTables: List<Pair<Float, Float>>): List<Pair<Float, Float>> {
        val picture = paragraph.anchoredImages.singleOrNull() ?: return emptyList()
        if (picture.anchor != PdfBoxAnchor.PARAGRAPH || picture.wrap != PdfImageWrap.BOTH || picture.top < 0f ||
            picture.wrapContour != null || picture.link != null) return emptyList()
        val insets = picture.wrapInsets
        val left = picture.left + (insets?.left ?: 0f) - picture.distances.left
        val right = picture.left + picture.image.width - (insets?.right ?: 0f) + picture.distances.right
        if (left > page.margins.left + .001f || right < page.width - page.margins.right - .001f) return emptyList()
        val before = if (picture.anchorBeforeParagraphSpacing) 0f else
            ParagraphSpacing.before(paragraph, after, top <= page.margins.top + .001f, paragraph.format.pageBreakBefore)
        val origin = top + before + picture.top
        val wrapTop = origin + (insets?.top ?: 0f) - picture.distances.top
        val wrapBottom = origin + picture.image.height - (insets?.bottom ?: 0f) + picture.distances.bottom
        // The picture already excludes every line that the unpainted table could displace.
        return blankTables.filter { (start, end) -> wrapTop <= start + .001f && wrapBottom >= end - .001f }
    }

    private fun overlapsPageAnchoredTable(item: PositionedElement, anchors: List<Pair<Float, Float>>): Boolean {
        fun intersects(top: Float, bottom: Float): Boolean = anchors.any { (start, end) ->
            top < end - .001f && bottom > start + .001f
        }
        return when (item) {
            is PositionedBox -> {
                val height = maxOf(item.box.height, item.contentHeight)
                val bleed = if (item.box.rotation == 0f) 0f else item.box.width / 2f + height / 2f
                intersects(item.top - bleed, item.top + height + bleed)
            }
            is PositionedImage -> intersects(maxOf(item.top, item.clip?.top ?: item.top),
                minOf(item.top + item.image.height, item.clip?.bottom ?: item.top + item.image.height))
            is PositionedStroke -> item.layer != StrokeLayer.FLOW &&
                intersects(minOf(item.top, item.endY) - item.stroke.extent / 2f, maxOf(item.top, item.endY) + item.stroke.extent / 2f)
            is PositionedRectangle -> item.drawingOrder != null && intersects(item.top, item.top + item.height)
            else -> false
        }
    }

    fun decorate(layouts: List<PageLayout>, policy: PdfFlow, firstPageNumber: Int, totalPages: Int, measurer: TextMeasurer,
        numbering: PdfPageNumbering = PdfPageNumbering(),
        bandsAt: (Int, Int) -> PdfPageBands = { index, number -> PageBandReservation.selected(policy, index, number) },
    ): List<PageLayout> {
        require(totalPages in 1..32 && firstPageNumber >= 0 && firstPageNumber + layouts.size - 1 <= 9_999 && layouts.size <= totalPages)
        return layouts.mapIndexed { index, layout ->
            PageLayouter.checkCancellation()
            val page = layout.page
            val decorated = mutableListOf<PositionedElement>()
            val number = firstPageNumber + index
            val selected = bandsAt(index, number)
            selected.header?.let { band(it, false, page, number, totalPages, layouts.size, measurer, decorated, numbering) }
            selected.footer?.let { band(it, true, page, number, totalPages, layouts.size, measurer, decorated, numbering) }
            decorated += layout.elements
            PageLayout(page, decorated.toList())
        }
    }

    /** Automatic extra leading can end at the body edge when a simple line fits in its natural box. */
    private fun PdfParagraph.isFixedPictureKeepTarget(): Boolean {
        val picture = anchoredImages.singleOrNull() ?: return false
        // A fixed unwrapped picture is painted by ImageFlow on its anchor page and takes no flow space.
        return picture.anchor == PdfBoxAnchor.PAGE && picture.wrap == PdfImageWrap.NONE &&
            !format.keepWithNext && !format.keepLines && format.textDirection == null &&
            listLabel == null && borders == null && lines.isEmpty() && background == null &&
            runs.all { it is PdfTextRun }
    }

    internal fun textInkBottom(elements: List<PositionedElement>, measurer: TextMeasurer): Float? {
        val runs = elements.filterIsInstance<PositionedText>()
        if (runs.size != elements.size || runs.any { it.decoration || it.background != null || it.style.underline || it.style.strikethrough }) return null
        return runs.asSequence().filter { it.text.isNotBlank() }
            .maxOfOrNull { it.baseline + measurer.ink(it.text, it.style).descent }
    }

    internal fun checkPageBudget(index: Int, maximum: Int) {
        if (index >= maximum)
            fail(PdfFailureCode.RESOURCE_LIMIT, "Page budget exceeded; required at least ${index + 1} pages; available=$maximum pages")
    }

    private fun naturalHeightAtPageEnd(measured: MeasuredParagraph): Float? {
        val paragraph = measured.paragraph
        val multiple = paragraph.format.automaticLineSpacing?.multiple ?: return null
        if (multiple <= 1f || measured.lines.size != 1 || paragraph.format.keepLines || paragraph.format.keepWithNext ||
            paragraph.borders != null || paragraph.background != null || paragraph.lines.isNotEmpty() ||
            paragraph.listLabel != null || paragraph.runs.any { it !is PdfTextRun || it.style.background != null })
            return null
        return measured.heights.single() / multiple
    }

    internal fun paragraph(p: PdfParagraph, width: Float, measurer: TextMeasurer, previous: PdfParagraph? = null, next: PdfParagraph? = null, owner: PdfParagraph = p,
        permitMarginOverflow: Boolean = false, rightMarginAllowance: Float = 0f,
        leftMarkerAllowance: Float = 0f, fixedBodyCell: Boolean = false, ordinaryBody: Boolean = false,
        columnBody: Boolean = false, pageBandCell: Boolean = false, fixedFrameCell: Boolean = false,
        lineArea: ((Int) -> ParagraphLineArea)? = null): MeasuredParagraph {
        if (p.anchoredImages.isNotEmpty()) fail(PdfFailureCode.UNSUPPORTED_TEXT, "Anchored images are supported only in body paragraphs")
        if (p.format.automaticLineSpacing == null && p.minimumLineHeight == null && p.format.exactLineHeight == null)
            fail(PdfFailureCode.UNSUPPORTED_TEXT, "Paginated proof requires an explicit line spacing policy")
        val normalized = p.copy(spaceBefore = 0f, spaceAfter = 0f, borders = null, lines = emptyList()).withBackground(null)
        val local = PageLayouter.layout(PdfDocument(PdfPage(width, 14_400f, PdfMargins(0f, 0f, 0f, 0f)), listOf(normalized)),
            measurer, lineArea, measurement = true, permitMarginOverflow = permitMarginOverflow,
            rightMarginAllowance = rightMarginAllowance, leftMarkerAllowance = leftMarkerAllowance, fixedBodyCell = fixedBodyCell,
            ordinaryBody = ordinaryBody, columnBody = columnBody, pageBandCell = pageBandCell, fixedFrameCell = fixedFrameCell)
        val heights = local.lineBoxes.map { it.height }
        val height = heights.firstOrNull() ?: p.format.exactLineHeight ?: PageLayouter.automaticBox(p, measurer)?.first
            ?: fail(PdfFailureCode.UNSUPPORTED_TEXT, "Paragraph line metrics are unavailable")
        val uniform = heights.all { it == height }
        val lines = local.lineBoxes.mapIndexed { index, box ->
            val origin = if (uniform) index * height else box.top
            local.elements.subList(box.from, box.until).map { translate(it, 0f, -origin) }
        }
        return ParagraphLines.decorate(p, lines, height, width, previous, next, owner, heights)
            .copy(breakAfter = local.lineBoxes.indices.filter { local.lineBoxes[it].pageBreakAfter }.toSet(),
                regionIndices = lineArea?.let { local.lineBoxes.map(MeasuredLineBox::regionIndex) },
                columnBreakAfter = local.lineBoxes.indices.filter { local.lineBoxes[it].columnBreakAfter }.toSet())
    }

    private fun band(band: PdfPageBand, footer: Boolean, page: PdfPage, number: Int, totalPages: Int, sequencePages: Int,
        measurer: TextMeasurer, target: MutableList<PositionedElement>, numbering: PdfPageNumbering) {
        val margin = if (band.fixedBodyMargin) page.height else if (footer) page.margins.bottom else page.margins.top
        if (!band.reserveContentSpace && !band.fixedBodyMargin && band.offset + band.maxHeight > margin + 0.001f) overflow()
        val content = bandContent(band, page, number, totalPages, sequencePages, measurer, footer, numbering)
        val (elements, height) = content
        val required = if (band.reserveContentSpace) band.offset + height else PageBandObjects.occupied(band, footer, page, content)
        if (required > margin + .001f) overflow()
        val offset = if (footer) page.height - band.offset - height else band.offset
        target += ParagraphLines.connect(elements).map { translate(it, 0f, offset) }
    }

    internal fun bandContent(band: PdfPageBand, page: PdfPage, number: Int, totalPages: Int, sequencePages: Int,
        measurer: TextMeasurer, footer: Boolean = false, numbering: PdfPageNumbering = PdfPageNumbering()): Pair<List<PositionedElement>, Float> {
        val width = page.width - page.margins.left - page.margins.right
        val onlyParagraph = band.blocks.singleOrNull() as? PdfParagraph
        if (band.reserveContentSpace && onlyParagraph != null && onlyParagraph.anchoredImages.isEmpty()) {
            val height = compressedEmptyBandHeight(onlyParagraph, measurer)
            if (height != null) {
                ParagraphBounds.check(onlyParagraph, page)
                return emptyList<PositionedElement>() to height
            }
        }
        val elements = mutableListOf<PositionedElement>()
        var top = 0f
        var after = 0f

        fun resolve(p: PdfParagraph) = p.copy(runs = p.runs.mapNotNull { when (it) {
            is PdfPageNumber -> PdfTextRun(numbering.label(number), it.style)
            is PdfConditionalPageNumber -> {
                if (numbering.format != PdfNumberFormat.DECIMAL)
                    fail(PdfFailureCode.UNSUPPORTED_TEXT, "Conditional page fields require decimal page numbering")
                val value = if ((number == it.page) == it.showNumberOnMatch)
                    it.prefix + numbering.label(number) + it.suffix else it.otherText
                value.takeIf(String::isNotEmpty)?.let { text -> PdfTextRun(text, it.style) }
            }
            is PdfPageCount -> PdfTextRun(totalPages.toString(), it.style)
            is PdfSequencePageCount -> PdfTextRun(sequencePages.toString(), it.style)
            else -> it
        } })

        fun resolveTable(table: PdfTable): PdfTable {
            val rows = table.rows.map { row ->
                val cells = row.cells.map { cell ->
                    cell.withBlocks(cell.blocks.map { block ->
                        when (block) {
                            // Page bands repeat as complete units, so body paragraph splitting rules do not apply.
                            is PdfParagraph -> resolve(block).copy(format = block.format.copy(
                                keepWithNext = false, keepLines = false, widowControl = false))
                            is PdfTable -> resolveTable(block)
                            is PdfImage -> block
                            is PdfTextBox -> error("Frame in table")
                        }
                    })
                }
                PdfTableRow(cells, row.allowSplit, row.splitOversized, row.minimumHeight).withExactHeight(row.exactHeight)
                    .withOmittedColumns(row.omittedLeadingColumns, row.omittedTrailingColumns)
                        .withMergedCellContinuation(row.continuationParagraph, row.continuationTopBorder)
            }
            return PdfTable(table.columnWidths, rows, table.cellMargins, table.border, table.repeatedHeaderRows,
                table.leftIndent, table.widthPolicy, table.semantics, table.preferredWidth)
                .withRightOverflow(table.rightOverflow).withAlignment(table.alignment)
        }

        val floatingImages = mutableListOf<Pair<PdfAnchoredImage, Float>>()
        val cellPictures = mutableListOf<PageBandObjects.CellPicture>()
        val floatingBoxes = mutableListOf<Pair<PdfTextBox, Float>>()
        val compressedHostHeight = if (band.reserveContentSpace) compressedFixedArtworkHeight(band, measurer) else null
        val wrappedFooterPicture = if (footer && band.reserveContentSpace && band.blocks.size == 2) {
            val owner = band.blocks.first() as? PdfParagraph
            val following = band.blocks.last() as? PdfParagraph
            owner?.anchoredImages?.singleOrNull()?.takeIf { image ->
                image.anchor == PdfBoxAnchor.PARAGRAPH && image.wrap == PdfImageWrap.BOTH && image.top >= 0f &&
                    image.wrapInsets == null && image.distances.top == 0f && image.link == null &&
                    image.drawingOrder?.layer == PdfDrawingLayer.FOREGROUND &&
                    image.left - image.distances.left <= page.margins.left + .001f &&
                    image.left + image.image.width + image.distances.right >= page.width - page.margins.right - .001f &&
                    unprintedBandAnchor(owner, allowNilBorders = true) &&
                    following?.let { unprintedBandAnchor(it, allowNilBorders = true) && it.anchoredImages.isEmpty() } == true
            }
        } else null
        val wrappedHeaderFrame = (band.blocks.firstOrNull() as? PdfTextBox)?.takeIf { box ->
            !footer && band.reserveContentSpace && band.blocks.size == 2 &&
                box.anchor == PdfBoxAnchor.PAGE && box.wrap == PdfBoxWrap.BOTH &&
                box.drawingOrder?.layer == PdfDrawingLayer.BACKGROUND &&
                box.autoFit != PdfTextBoxAutoFit.WIDTH_AND_HEIGHT && box.pageAlignment == null &&
                box.left <= page.margins.left + .001f && box.left + box.width >= page.width - page.margins.right - .001f &&
                (band.blocks.last() as? PdfParagraph)?.let { unprintedBandAnchor(it) } == true
        }
        var headerFrameReservation = 0f
        val startsWithBackdrop = !footer && band.blocks.takeWhile { it is PdfTextBox }.filterIsInstance<PdfTextBox>()
            .any { PageBandObjects.isHeaderBackdrop(it, band.offset, page) }
        var measuredHeaderText = false
        for ((blockIndex, block) in band.blocks.withIndex()) {
            PageLayouter.checkCancellation()
            when (block) {
                is PdfTextBox -> {
                    if (block.anchorParagraphId != null) fail(PdfFailureCode.UNSUPPORTED_TEXT, "A text frame owner requires body flow")
                    if (block.inlineParagraph != null) fail(PdfFailureCode.UNSUPPORTED_TEXT, "Inline text frames require ordinary body flow")
                    val resolved = PdfTextBox(block.left, block.top, block.width, block.height, block.paragraphs.map(::resolve),
                        block.anchor, block.rotation, block.padding, block.fill, block.border, block.verticalAlignment,
                        if (block === wrappedHeaderFrame) PdfBoxWrap.NONE else block.wrap, block.semantics)
                        .withDrawingOrder(block.drawingOrder).withAutoFit(block.autoFit).withPageAlignment(block.pageAlignment)
                        .withVisibleTextOverflow(block.visibleTextOverflow)
                        .withCornerRadius(block.cornerRadius)
                        .withBackgroundPath(block.backgroundPath).withFrameOutline(block.frameOutline)
                    if (block === wrappedHeaderFrame) {
                        val fitted = if (resolved.autoFit == null) resolved else
                            BoxLayouter.layout(resolved, page, band.offset, measurer).box
                        val bottom = fitted.top + fitted.height + block.wrapPadding.bottom
                        if (bottom > page.margins.top + .001f)
                            fail(PdfFailureCode.CONTENT_OVERFLOW, "The square-wrapped header frame exceeds the top margin")
                        headerFrameReservation = maxOf(0f, bottom - band.offset)
                        floatingBoxes += fitted to top
                    } else floatingBoxes += resolved to top
                }
                is PdfParagraph -> {
                    if (block.format.pageBreakBefore) fail(PdfFailureCode.UNSUPPORTED_TEXT, "Page breaks inside page bands are unsupported")
                    if (block.runs.any { it is PdfPageBreak }) fail(PdfFailureCode.UNSUPPORTED_TEXT, "Inline page breaks inside page bands are not qualified")
                    ParagraphBounds.check(block, page)
                    if (compressedHostHeight != null) {
                        floatingImages += block.anchoredImages.map { it to top }
                        top += compressedHostHeight
                        continue
                    }
                    val marginAllowance = if (block.anchoredImages.isEmpty()) page.margins.right else 0f
                    val resolved = resolve(block).copy(anchoredImages = emptyList())
                    val rtlTabPrefix = if (block.anchoredImages.isEmpty()) paragraphWithRtlTabPrefix(resolved, width, measurer) else resolved
                    val p = paragraph(rtlTabPrefix, width, measurer,
                        previous = band.blocks.getOrNull(blockIndex - 1) as? PdfParagraph,
                        next = band.blocks.getOrNull(blockIndex + 1) as? PdfParagraph, owner = block,
                        rightMarginAllowance = marginAllowance, permitMarginOverflow = rtlTabPrefix !== resolved)
                    val beforeSpacing = top
                    top += ParagraphSpacing.before(block, after, blockIndex == 0)
                    val wrapStart = band.leadingWrapTop
                    if (!footer && wrapStart != null &&
                        block.lines.all { it.pageX && it.pageY && it.drawingOrder?.groupMemberOrder != null } &&
                        unprintedBandAnchor(block.copy(lines = emptyList()))) {
                        val absoluteTop = band.offset + top
                        val lineEnd = absoluteTop + (p.heights.firstOrNull() ?: 0f)
                        if (wrapStart < lineEnd && band.minimumBodyOffset > absoluteTop)
                            top = band.minimumBodyOffset - band.offset
                    }
                    if (blockIndex == 1 && wrappedFooterPicture != null) {
                        val imageBottom = floatingImages.single().second + wrappedFooterPicture.top +
                            wrappedFooterPicture.image.height + wrappedFooterPicture.distances.bottom
                        top = maxOf(top, imageBottom)
                    }
                    val anchorTop = if (startsWithBackdrop && !measuredHeaderText) beforeSpacing else top
                    floatingImages += block.anchoredImages.map { it to anchorTop }
                    measuredHeaderText = true
                    for ((index, line) in p.lines.withIndex()) { placeLine(line, page.margins.left, top, elements); top += p.heights[index] }
                    top += block.spaceAfter
                    after = block.spaceAfter
                }
                is PdfTable -> {
                    val measured = TableLayouter.measure(resolveTable(block), measurer, width, band = true)
                    val tableLeft = page.margins.left + measured.table.leftIndent
                    val clippedRules = PageBandObjects.extendsToPhysicalRight(block, measured.table, tableLeft, page.width)
                    val rightLimit = if (clippedRules) tableLeft + measured.table.columnWidths.sum() else page.width
                    TableLayouter.checkWidth(measured.table, width, page.margins.left, rightLimit - page.margins.left)
                    for (cell in measured.cells) {
                        val column = cell.placement.column
                        val row = cell.placement.row
                        val left = tableLeft + measured.table.columnWidths.take(column).sum() + cell.margins.left
                        val cellTop = top + measured.offsets[row] + cell.margins.top +
                            if (measured.customBorders) measured.topInsets[row] else (measured.table.border?.width ?: 0f)
                        val pictures = cell.placement.cell.printableBlocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }
                        pictures.forEach { cellPictures += PageBandObjects.CellPicture(it, left, cellTop) }
                    }
                    if (clippedRules) {
                        val intact = mutableListOf<PositionedElement>()
                        TableLayouter.slice(measured, 0f, measured.contentEnd, tableLeft, top, intact)
                        elements += PageBandObjects.clipHorizontalTablePaint(intact, page.width)
                    } else TableLayouter.slice(measured, 0f, measured.contentEnd, tableLeft, top, elements)
                    top += measured.height
                    after = 0f
                }
                is PdfImage -> {
                    if (block.width > width) overflow()
                    elements += PositionedImage(block, page.margins.left, top); top += block.height; after = 0f
                }
            }
        }
        val headerOwner = band.blocks.singleOrNull() as? PdfParagraph
        val wrappedHeader = floatingImages.singleOrNull()?.takeIf { (image, _) ->
            !footer && band.reserveContentSpace && image.wrap == PdfImageWrap.TOP_BOTTOM &&
                image.anchor == PdfBoxAnchor.PARAGRAPH && image.link == null &&
                image.drawingOrder?.layer != PdfDrawingLayer.BACKGROUND &&
                headerOwner?.let { unprintedBandAnchor(it) } == true
        }
        wrappedHeader?.first?.let { image ->
            // The empty anchor paragraph occupies its usual line below a top-and-bottom picture.
            top += maxOf(0f, image.top + image.image.height + image.distances.bottom)
        }
        top += headerFrameReservation
        if (top > band.maxHeight + 0.001f) overflow()
        val origin = if (footer) page.height - band.offset - top else band.offset
        // A fixed picture's exclusion below both the text area and footer cannot change either flow.
        val footerTextEnd = maxOf(origin + top, page.height - page.margins.bottom)
        val pictures = if (wrappedHeader != null) {
            listOf(wrappedHeader.first.copy(wrap = PdfImageWrap.NONE) to wrappedHeader.second)
        } else if (footer) floatingImages.map { (image, ownerTop) ->
            if (image === wrappedFooterPicture || image.anchor == PdfBoxAnchor.PAGE && image.wrap == PdfImageWrap.BOTH &&
                image.wrapInsets == null && image.top - image.distances.top >= footerTextEnd)
                image.copy(wrap = PdfImageWrap.NONE) to ownerTop
            else image to ownerTop
        } else floatingImages
        elements += PageBandObjects.place(pictures, floatingBoxes, origin, page, measurer, header = !footer, cellPictures = cellPictures)
        if (!band.reserveContentSpace && PageBandObjects.occupied(band, footer, page, elements to top) > band.offset + band.maxHeight + .001f) overflow()
        return elements to top
    }

    private fun compressedFixedArtworkHeight(band: PdfPageBand, measurer: TextMeasurer): Float? {
        val owner = band.blocks.lastOrNull() as? PdfParagraph ?: return null
        val frames = band.blocks.dropLast(1)
        if (owner.minimumLineHeight != null || frames.isEmpty() && owner.anchoredImages.isEmpty()) return null
        if (frames.any { it !is PdfTextBox || it.anchor != PdfBoxAnchor.PAGE || it.wrap != PdfBoxWrap.NONE ||
                it.drawingOrder?.layer != PdfDrawingLayer.BACKGROUND }) return null
        if (owner.anchoredImages.any { image ->
                image.anchor != PdfBoxAnchor.PAGE || image.wrap != PdfImageWrap.NONE || image.link != null ||
                    image.drawingOrder?.layer != PdfDrawingLayer.BACKGROUND
            }) return null
        return compressedEmptyBandHeight(owner, measurer)
    }

    private fun compressedEmptyBandHeight(paragraph: PdfParagraph, measurer: TextMeasurer): Float? {
        val multiple = paragraph.format.automaticLineSpacing?.multiple ?: return null
        if (multiple >= 1f || paragraph.format.pageBreakBefore || paragraph.format.textDirection != null ||
            paragraph.spaceBefore != 0f || paragraph.spaceAfter != 0f ||
            paragraph.lineGridPitch != null || paragraph.format.outlineLevel != null || !unprintedBandAnchor(paragraph)) return null
        val run = paragraph.runs.singleOrNull() as? PdfTextRun ?: return null
        if (run.semantics != null || paragraph.minimumLineStyle?.let { it != run.style } == true) return null
        val metrics = measurer.measure("", run.style)
        val height = (metrics.naturalAscent + metrics.naturalDescent + metrics.lineGap) * multiple
        // The empty band still reserves its actual height, without emitting a visible line box.
        return height.takeIf { it > 0f && it < 1f }
    }

    internal fun unprintedBandAnchor(paragraph: PdfParagraph, allowNilBorders: Boolean = false): Boolean =
        paragraph.background == null && (paragraph.borders == null || allowNilBorders && paragraph.borders == PdfParagraphBorders()) &&
            paragraph.lines.isEmpty() &&
            paragraph.listLabel == null && paragraph.contents == null && paragraph.endDestinations.isEmpty() &&
            paragraph.runs.all { run -> run is PdfTextRun && run.text.all { it == ' ' } && run.navigation == null &&
                run.style.background == null && !run.style.underline && !run.style.strikethrough && run.style.runBorder == null }

    internal fun placeLine(line: List<PositionedElement>, x: Float, top: Float, target: MutableList<PositionedElement>,
        bodyBottom: Float = Float.POSITIVE_INFINITY) {
        target += line.map { element ->
            val translated = translate(element, x, top)
            val image = (translated as? PositionedImage)?.takeIf { it.clipAtBodyBottom } ?: return@map translated
            val clip = image.clip?.takeIf { it.bottom > bodyBottom } ?: return@map image
            image.copy(clip = clip.copy(bottom = bodyBottom))
        }
    }

    internal fun translate(element: PositionedElement, x: Float, y: Float): PositionedElement = when (element) {
        is PositionedDestination -> element.copy(x = element.x + x, top = element.top + y)
        is PositionedVector -> element.copy(x = element.x + x, top = element.top + y)
        is PositionedStroke -> element.copy(x = element.x + if (element.pageX) 0f else x, endX = element.endX + if (element.pageX) 0f else x,
            top = element.top + if (element.pageY) 0f else y, endY = element.endY + if (element.pageY) 0f else y)
        is PositionedText -> element.copy(x = element.x + x, baseline = element.baseline + y, clip = element.clip?.translated(x, y))
        is PositionedImage -> element.copy(x = element.x + x, top = element.top + if (element.pageY) 0f else y,
            clip = element.clip?.translated(x, if (element.pageY) 0f else y))
        is PositionedRectangle -> element.copy(x = element.x + x, top = element.top + y, clip = element.clip?.translated(x, y))
        is PositionedTableBorder -> element.copy(x = element.x + x, top = element.top + y)
        is PositionedBox -> element.copy(x = element.x + x, top = element.top + if (element.pageY) 0f else y)
    }

    private fun overflow(): Nothing = fail(PdfFailureCode.CONTENT_OVERFLOW, "Content exceeds the paginated proof's page, row or band area")

    private fun fail(code: PdfFailureCode, message: String): Nothing = throw PdfRenderException(code, message)

}
