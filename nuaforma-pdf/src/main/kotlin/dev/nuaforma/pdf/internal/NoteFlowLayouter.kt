package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*

/** Greedy note-aware body pagination. Existing measurement, table geometry and page bands are shared. */
internal object NoteFlowLayouter {
    private data class Work(val block: PdfBlock?, val startNotes: PdfNoteSeparator? = null)
    private data class ImageWrap(val edge: Float, val top: Float, val bottom: Float, val textOnRight: Boolean)
    private data class RowFragment(val end: Float, val height: Float, val elements: List<PositionedElement>, val calls: Set<String>)

    fun layout(document: PdfDocument, measurer: TextMeasurer, budget: Int, control: PdfRenderControl,
               nominalBottom: Float = document.page.height - document.page.margins.bottom,
               pageGeometry: ((Int) -> PdfPage)? = null): List<PageLayout> {
        var page = document.page
        val width = page.width - page.margins.left - page.margins.right
        fun physicalBottom() = page.height - page.margins.bottom
        val notes = FootnoteFlow(document, measurer, control)
        val leadingFullWidthFrames = document.blocks.takeWhile { it is PdfTextBox && it.wrap == PdfBoxWrap.TOP_BOTTOM }.size
        val ownedBackgrounds = document.blocks.filterIsInstance<PdfTextBox>()
            .filter { it.anchorParagraphId != null }
            .groupBy { requireNotNull(it.anchorParagraphId) }
        if (ownedBackgrounds.isNotEmpty()) {
            val owners = document.blocks.filterIsInstance<PdfParagraph>().mapNotNull { it.semantics?.id }.groupingBy { it }.eachCount()
            if (document.notes.any { it.kind != PdfNoteKind.FOOTNOTE } || ownedBackgrounds.any { (owner, boxes) -> owners[owner] != 1 || boxes.any { box ->
                    box.wrap != PdfBoxWrap.NONE || box.drawingOrder?.layer != PdfDrawingLayer.BACKGROUND ||
                        box.rotation != 0f || box.border != null || box.autoFit != null || box.inlineParagraph != null ||
                        box.paragraphs.singleOrNull()?.runs?.all { run ->
                            run is PdfTextRun && run.text.isBlank() && run.navigation == null || run is PdfImageRun
                        } != true
                } }) unsupported("Owned frames with notes require one body paragraph and unwrapped background artwork")
        }
        val pages = mutableListOf<MutableList<PositionedElement>>(mutableListOf())
        val geometries = mutableListOf(page)
        var top = page.margins.top
        var after = 0f
        var bodyItems = 0
        var explicitlyStartedPage: Int? = null
        var closed = false
        var endnotes: PdfNoteSeparator? = null
        var imageWrap: ImageWrap? = null
        val measured = java.util.IdentityHashMap<PdfParagraph, FlowLayouter.MeasuredParagraph>()
        val neighbors = java.util.IdentityHashMap<PdfParagraph, Pair<PdfParagraph?, PdfParagraph?>>()

        fun index(values: List<PdfParagraph>) { values.forEachIndexed { n, p -> neighbors[p] = values.getOrNull(n - 1) to values.getOrNull(n + 1) } }

        document.blocks.forEachIndexed { n, b -> if (b is PdfParagraph) neighbors[b] = (document.blocks.getOrNull(n - 1) as? PdfParagraph) to (document.blocks.getOrNull(n + 1) as? PdfParagraph) }
        document.notes.forEach { index(it.paragraphs) }

        fun paragraph(p: PdfParagraph, ordinaryBody: Boolean = endnotes == null) = measured.getOrPut(p) {
            val runs = if (p.hasHandledLeadingPageBreak(ordinaryBody = ordinaryBody)) p.runs.drop(1) else p.runs
            val standalonePicture = ordinaryBody && (runs.singleOrNull() as? PdfImageRun)?.clipToLine == true
            val permitMarginOverflow = p.hangingEastAsianPunctuation || standalonePicture
            FlowLayouter.paragraph(p.copy(runs = runs, anchoredImages = emptyList()), width, measurer,
                previous = neighbors[p]?.first, next = neighbors[p]?.second, owner = p,
                permitMarginOverflow = permitMarginOverflow,
                rightMarginAllowance = if (permitMarginOverflow) page.margins.right else 0f)
        }

        fun closePage() {
            if (!closed) {
                if (imageWrap?.let { it.bottom > notes.bodyBottom + .001f } == true)
                    unsupported("Floating image overlaps the reserved footnote area")
                val images = pages.last().filterIsInstance<PositionedImage>().filter { it.foreground }
                if (images.any { it.x < page.width - page.margins.right && it.x + it.image.width > page.margins.left &&
                    it.top + it.image.height > notes.bodyBottom + .001f }) unsupported("Floating image overlaps the reserved footnote area")
                if (notes.bodyBottom < physicalBottom() - .001f) {
                    val boxes = pages.last().filterIsInstance<PositionedBox>()
                    if (boxes.any { placed ->
                        val box = placed.box
                        val half = (box.border?.width ?: 0f) / 2f
                        box.rotation == 0f && placed.x - half < page.width - page.margins.right &&
                            placed.x + box.width + half > page.margins.left &&
                            placed.top + maxOf(box.height + half, placed.contentHeight) > notes.bodyBottom + .001f
                    }) unsupported("Floating text frame overlaps the reserved footnote area")
                }
                notes.finish(pages.last()); closed = true
            }
        }

        val pageLimit = minOf(requireNotNull(document.flow).maxPages, budget)
        fun followingCapacity(): Float {
            val current = physicalBottom() - page.margins.top
            val following = pageGeometry?.takeIf { pages.size < pageLimit }?.invoke(pages.size) ?: return current
            return maxOf(current, following.height - following.margins.top - following.margins.bottom)
        }

        fun cannotAdvanceEmptyPage() = bodyItems == 0 && !notes.hasPending && followingCapacity() <= physicalBottom() - page.margins.top + .001f

        fun nextPage(explicitBreak: Boolean = false) {
            closePage()
            if (pages.size >= pageLimit) limit()
            pageGeometry?.let { page = it(pages.size); notes.openPage(page) }
            pages += mutableListOf<PositionedElement>()
            geometries += page
            top = page.margins.top; after = 0f; bodyItems = 0; closed = false
            imageWrap = null
            explicitlyStartedPage = pages.lastIndex.takeIf { explicitBreak }
            endnotes?.let { FootnoteFlow.separator(it, true, page, top, pages.last()); top += it.height }
        }

        fun reserve(height: Float, calls: Set<String>, before: Float = 0f): Float {
            var gap = before
            while (!notes.accept(top + gap + height, calls)) {
                control.checkActive()
                // A previous note may need an entire continuation page before a later owning call.
                if (cannotAdvanceEmptyPage()) overflow()
                nextPage(); gap = 0f
            }
            top += gap
            return gap
        }

        val ends = document.notes.filter { it.kind == PdfNoteKind.ENDNOTE }
        val work = document.blocks.map { Work(it) } + if (ends.isEmpty()) emptyList() else
            listOf(Work(null, ends.first().separator)) + ends.flatMap { note -> note.paragraphs.map { Work(it) } }
        val bodyBlocks = work.mapNotNull { it.block }
        var blockIndex = 0
        var protectedThrough = -1
        var repeatHeaderBeforeBody = -1
        for (item in work) {
            control.checkActive()
            if (imageWrap?.let { top >= it.bottom - .001f } == true) imageWrap = null
            item.startNotes?.let { policy ->
                val first = paragraph(ends.first().paragraphs.first(), ordinaryBody = false)
                val count = protectedStart(first)
                reserve(policy.height + first.paragraph.spaceBefore + first.height(0, count), emptySet())
                endnotes = policy
                if (imageWrap != null) unsupported("Image wrapping with notes is not qualified")
                FootnoteFlow.separator(policy, false, page, top, pages.last()); top += policy.height; after = 0f
            }
            val block = item.block ?: continue
            if (block !is PdfParagraph && imageWrap != null)
                unsupported("Image wrapping with notes is not qualified")
            when (block) {
                is PdfParagraph -> {
                    if (block.runs.filterIsInstance<PdfPageBreak>().any { it.destinations.isNotEmpty() })
                        unsupported("Bookmark destinations at page breaks with notes are not qualified")
                    val wrappedImages = block.anchoredImages.filter { it.wrap != PdfImageWrap.NONE }
                    val leadingPageBreak = block.hasHandledLeadingPageBreak(ordinaryBody = endnotes == null)
                    if (leadingPageBreak && endnotes != null) unsupported("Explicit page breaks inside notes are not qualified")
                    if (leadingPageBreak && block.runs.size == 1) {
                        if (blockIndex < bodyBlocks.lastIndex) nextPage(explicitBreak = true)
                        continue
                    }
                    if (leadingPageBreak || block.format.pageBreakBefore && bodyItems > 0) nextPage(explicitBreak = true)
                    var p = paragraph(block)
                    if (p.breakAfter.isNotEmpty() && (block.format.keepWithNext || block.format.keepLines))
                        unsupported("Inline page breaks with paragraph keep rules are not qualified")
                    if (endnotes != null && p.breakAfter.isNotEmpty()) unsupported("Explicit page breaks inside notes are not qualified")
                    val forcedStart = block.format.pageBreakBefore || leadingPageBreak || explicitlyStartedPage == pages.lastIndex
                    var before = ParagraphSpacing.before(block, after, bodyItems == 0, forcedStart)
                    if (endnotes == null && notes.bodyBottom == physicalBottom() && !notes.hasPending && imageWrap == null &&
                        ParagraphSpacing.finalTableMarkFits(bodyBlocks, blockIndex, top + before + p.height(),
                            physicalBottom(), nominalBottom)) continue
                    if (block.format.keepWithNext && blockIndex >= protectedThrough) {
                        val groupBlocks = if (blockIndex < document.blocks.size) document.blocks else bodyBlocks
                        val group = ParagraphKeeps.measure(groupBlocks, blockIndex,
                            { paragraph(groupBlocks[it] as PdfParagraph) }, measurer, width,
                            availableOnCurrentPage = notes.bodyBottom - top - before)
                        if (group != null) {
                            val calls = linkedSetOf<String>()
                            for (index in blockIndex..group.lastIndex) when (val member = bodyBlocks[index]) {
                                is PdfParagraph -> {
                                    val part = paragraph(member)
                                    val lines = if (index == group.lastIndex) protectedStart(part) else part.lines.size
                                    part.lines.take(lines).forEach { calls += NoteResolver.callIds(it) }
                                }
                                is PdfTable -> calls += NoteResolver.callIds(tablePrefix(member, measurer, width, group.repeatHeaderBeforeBody))
                                else -> Unit
                            }
                            if (group.minimum > followingCapacity() + .001f) overflow()
                            reserve(group.minimum, calls, before)
                            // reserve already applies the paragraph's initial gap.
                            before = 0f
                            protectedThrough = group.lastIndex
                            if (group.repeatHeaderBeforeBody) repeatHeaderBeforeBody = group.lastIndex
                        }
                    }
                    val wrap = imageWrap
                    if (wrap?.textOnRight == true && top + before < wrap.bottom - .001f &&
                        top + before + p.height() > wrap.top + .001f) {
                        p = measureBesideImage(block, p, wrap, top + before, page, measurer)
                        if (top + before + p.height() + block.spaceAfter > notes.bodyBottom + .001f)
                            unsupported("A paragraph beside a wrapped image must fit above the footnotes on its page")
                    }
                    var consumed = 0
                    var paragraphPage = pages.lastIndex
                    var onPage = 0
                    while (consumed < p.lines.size) {
                        control.checkActive()
                        if (paragraphPage != pages.lastIndex) { paragraphPage = pages.lastIndex; onPage = 0 }
                        val boundary = p.breakAfter.firstOrNull { it >= consumed }?.plus(1) ?: p.lines.size
                        val left = boundary - consumed
                        val count = when {
                            block.format.keepLines -> left
                            !block.format.widowControl -> 1
                            onPage == 0 && left == 3 -> 3
                            onPage == 0 || left == 2 -> minOf(2, left)
                            else -> 1
                        }
                        val lines = p.lines.subList(consumed, consumed + count)
                        val gap = if (consumed == 0) before else 0f
                        val trailing = if (consumed + count == p.lines.size) block.spaceAfter else 0f
                        if (!notes.accept(top + gap + p.height(consumed, consumed + count) + trailing, lines.flatMap { NoteResolver.callIds(it) }.toSet())) {
                            if (cannotAdvanceEmptyPage()) overflow()
                            nextPage(); before = 0f
                            // Recompute the protected start before any reservation is committed.
                            paragraphPage = pages.lastIndex; onPage = 0
                            continue
                        }
                        val anchorTop = top
                        top += gap
                        if (consumed == 0) {
                            for (background in ownedBackgrounds[block.semantics?.id].orEmpty()) {
                                pages.last() += BoxLayouter.layout(background, page, anchorTop, measurer)
                            }
                        }
                        if (consumed == 0 && block.anchoredImages.isNotEmpty()) {
                            val pictures = if (wrappedImages.isEmpty()) block.anchoredImages else {
                                if (imageWrap?.let { top < it.bottom - .001f } == true || block.anchoredImages.size != 1)
                                    unsupported("Image wrapping with notes is not qualified")
                                val picture = wrappedImages.single()
                                imageWrap = qualifyImageWrap(picture, top, page)
                                if (imageWrap?.textOnRight == true && block.runs.any { run ->
                                        run !is PdfTextRun || run.text.isNotBlank() || run.navigation != null ||
                                            run.style.background != null || run.style.runBorder != null || run.style.underline || run.style.strikethrough
                                    }) unsupported("A left-side wrapped picture in a note document requires an empty anchor")
                                listOf(picture.withWrapInsets(null).copy(wrap = PdfImageWrap.NONE))
                            }
                            pages.last() += PageBandObjects.place(pictures.map { it to top }, emptyList(), 0f, page, measurer, foreground = true)
                        }
                        repeat(count) {
                            val line = p.lines[consumed]
                            val height = p.heights[consumed]
                            imageWrap?.takeIf { !it.textOnRight && top < it.bottom - .001f && top + height > it.top + .001f }?.let {
                                validateBlankImageLine(block, line, it.edge - page.margins.left, measurer)
                            }
                            FlowLayouter.placeLine(line, page.margins.left, top, pages.last())
                            top += height; consumed++; bodyItems++
                        }
                        onPage += count
                        if (consumed - 1 in p.breakAfter) nextPage(explicitBreak = true)
                    }
                    top += block.spaceAfter; after = block.spaceAfter
                }
                is PdfImage -> {
                    if (block.width > width) overflow()
                    reserve(block.height, emptySet())
                    pages.last() += PositionedImage(block, page.margins.left, top); top += block.height; bodyItems++; after = 0f
                }
                is PdfTextBox -> {
                    if (block.anchorParagraphId != null) continue
                    val leadingFrame = blockIndex < leadingFullWidthFrames && block.anchor == PdfBoxAnchor.PAGE &&
                        block.inlineParagraph == null && block.autoFit == null && block.pageAlignment == null && block.rotation == 0f
                    if (block.wrap != PdfBoxWrap.NONE && !leadingFrame) unsupported("Wrapped frames with notes are not qualified")
                    val placed = BoxLayouter.layout(block, page, top, measurer)
                    if (leadingFrame) {
                        val padding = block.wrapPadding
                        val exclusionStart = placed.top - padding.top
                        val previousFrame = pages.last().lastOrNull() as? PositionedBox
                        if (placed.x - padding.left > page.margins.left + .001f ||
                            placed.x + block.width + padding.right < page.width - page.margins.right - .001f ||
                            exclusionStart > top + .001f ||
                            previousFrame?.let { placed.top < it.top + maxOf(it.box.height, it.contentHeight) - .001f } == true)
                            unsupported("Wrapped frames with notes are not qualified")
                        val end = placed.top + maxOf(block.height, placed.contentHeight) + padding.bottom
                        if (end > notes.bodyBottom + .001f) overflow()
                        top = maxOf(top, end)
                        after = 0f
                        bodyItems++
                    }
                    if (block.rotation != 0f && document.notes.any { it.kind == PdfNoteKind.FOOTNOTE } &&
                        placed.x + block.width > page.margins.left && placed.x < page.width - page.margins.right)
                        unsupported("Rotated frames inside the note text area are not qualified")
                    pages.last() += placed
                }
                is PdfTable -> {
                    if (block.requiresWholeNestedRow()) unsupported("Splittable rows with nested tables and notes are not qualified")
                    val offset = block.anchoredTopOffset
                    if (offset != null && !block.reserveAnchoredTableSpace) unsupported("Floating tables with notes are not qualified")
                    val table = TableLayouter.measure(block, measurer, width)
                    TableLayouter.checkWidth(table.table, width, page.margins.left, page.width - page.margins.left)
                    val left = page.margins.left + table.table.leftIndent
                    val complex = block.rows.any { row -> row.cells.any { it.rowSpan > 1 || it.blocks.any { value -> value is PdfTable } } }
                    if (offset != null) {
                        val start = top + offset
                        val height = table.height
                        val elements = mutableListOf<PositionedElement>()
                        TableLayouter.slice(table, 0f, table.contentEnd, left, start, elements)
                        if (NoteResolver.callIds(elements).isNotEmpty())
                            unsupported("Owning note calls inside floating tables are not qualified")
                        val overlaps = pages.last().any { placed ->
                            val vertical = when (placed) {
                                is PositionedBox -> placed.top to (placed.top + maxOf(placed.box.height, placed.contentHeight))
                                is PositionedImage -> if (placed.foreground) placed.top to (placed.top + placed.image.height) else null
                                else -> null
                            }
                            vertical != null && vertical.first < start + height && vertical.second > start
                        }
                        if (overlaps) unsupported("Overlapping floating body objects are not qualified")
                        if (!notes.accept(start + height, emptySet()))
                            throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW,
                                "Floating table exceeds its anchor page; required=$height pt; available=${notes.bodyBottom - start} pt")
                        pages.last().addAll(elements)
                        top = start + height
                        bodyItems++
                        after = 0f
                    } else if (complex) {
                        if (block.rows.any { it.allowSplit }) unsupported("Splitting complex table rows with notes is not qualified")
                        val elements = mutableListOf<PositionedElement>()
                        val height = table.offsets.last() + table.closing
                        TableLayouter.slice(table, 0f, table.offsets.last(), left, top, elements)
                        if (!notes.accept(top + height, NoteResolver.callIds(elements))) unsupported("Paginating spanning or nested tables with notes is not qualified")
                        pages.last().addAll(elements); top += height; bodyItems++; after = 0f
                    } else {
                        val headerHeight = table.offsets[block.repeatedHeaderRows]
                        val header = mutableListOf<PositionedElement>()
                        TableLayouter.slice(table, 0f, headerHeight, left, 0f, header)
                        val headerCalls = NoteResolver.callIds(header)
                        if (headerCalls.isNotEmpty() && (block.repeatedHeaderRows != 1 || !table.consistentBorders ||
                                table.rowCells(0).any { cell -> cell.placement.cell.blocks.any { it !is PdfParagraph } }))
                            unsupported("Owning calls in repeated table headers are not qualified")
                        val repeatedHeader = if (headerCalls.isEmpty()) header else header.map { element ->
                            if (element is PositionedText && element.span?.role == PdfSemanticRole.NOTE_REFERENCE)
                                element.copy(span = null, navigation = null) else element
                        }
                        var needHeader = true
                        var firstHeader = true

                        fun printHeader() {
                            if (!needHeader) return
                            val elements = if (firstHeader) header else repeatedHeader
                            pages.last().addAll(elements.map { FlowLayouter.translate(it, 0f, top) })
                            top += headerHeight
                            needHeader = false
                            firstHeader = false
                        }

                        fun printSplitRow(row: Int) {
                            val end = table.rowCells(row).maxOf { it.contentHeight }
                            var consumed = 0f
                            while (consumed < end - .001f) {
                                control.checkActive()
                                val headerSpace = if (needHeader) headerHeight else 0f
                                val capacity = notes.bodyBottom - top - headerSpace - table.frameAt(row) - table.closing
                                fun fragmentAt(limit: Float): RowFragment? {
                                    val cut = TableLayouter.cut(table, row, consumed, limit)
                                    if (cut <= consumed + .001f) return null
                                    val fragment = mutableListOf<PositionedElement>()
                                    val height = TableLayouter.fragment(table, row, consumed, cut, left, top + headerSpace, fragment)
                                    return RowFragment(cut, height, fragment, NoteResolver.callIds(fragment))
                                }

                                fun reserve(fragment: RowFragment, commit: Boolean = true) =
                                    notes.accept(top + headerSpace + fragment.height + table.closing, fragment.calls, commit)

                                val available = fragmentAt(consumed + maxOf(0f, capacity))
                                val selected = when {
                                    available == null -> null
                                    reserve(available) -> available
                                    available.calls.isEmpty() -> null
                                    else -> {
                                        // Keep the first call with the fragment. Later calls may move with their lines.
                                        val firstCall = DocumentLayouter.texts(available.elements)
                                            .filter { it.span?.role == PdfSemanticRole.NOTE_REFERENCE }
                                            .minBy { it.baseline }.let { requireNotNull(it.span).id }
                                        var low = consumed
                                        var high = available.end
                                        var best: RowFragment? = null
                                        while (high - low > .002f) {
                                            control.checkActive()
                                            val middle = (low + high) / 2f
                                            val candidate = fragmentAt(middle)
                                            if (candidate == null || firstCall !in candidate.calls) low = middle
                                            else if (reserve(candidate, commit = false)) {
                                                best = candidate
                                                low = middle
                                            } else high = candidate.end
                                        }
                                        best?.takeIf { reserve(it) }
                                    }
                                }
                                if (selected != null) {
                                    printHeader()
                                    pages.last().addAll(selected.elements)
                                    top += selected.height
                                    bodyItems++
                                    consumed = selected.end
                                }
                                if (consumed < end - .001f) {
                                    if (cannotAdvanceEmptyPage()) overflow()
                                    nextPage()
                                    needHeader = true
                                }
                            }
                        }

                        if (blockIndex == repeatHeaderBeforeBody || headerCalls.isNotEmpty()) {
                            // Word can keep the heading with the header even when the first body row moves on.
                            val required = headerHeight + table.closing
                            if (blockIndex == repeatHeaderBeforeBody) {
                                if (!notes.accept(top + required, headerCalls)) overflow()
                            } else reserve(required, headerCalls)
                            printHeader()
                            bodyItems++
                        }

                        var index = block.repeatedHeaderRows
                        var unprotectedThrough = -1
                        while (index < block.rows.size) {
                            control.checkActive()
                            var last = if (index <= unprotectedThrough) index else table.keepGroupEnds[index]
                            if (last > index && headerHeight + table.rowsHeight(index, last) + table.closing > followingCapacity() + .001f) {
                                if (bodyItems > 0) { nextPage(); needHeader = true }
                                // The group is larger than the physical page. Start fresh and paginate its rows.
                                unprotectedThrough = last
                                last = index
                            }
                            val rows = mutableListOf<PositionedElement>()
                            TableLayouter.slice(table, table.offsets[index], table.offsets[last + 1], left, 0f, rows,
                                closeStart = index > block.repeatedHeaderRows, closeEnd = last < block.rows.lastIndex)
                            val height = table.rowsHeight(index, last)
                            val calls = NoteResolver.callIds(rows)
                            val sourceRow = block.rows[index]
                            // A row with its call and note can be placed whole even when Word permits it to split.
                            var split = false
                            while (!notes.accept(top + height + table.closing + if (needHeader) headerHeight else 0f, calls)) {
                                val minimumOwnsHeight = sourceRow.minimumHeight?.let { it >= height - .001f } == true
                                if (last == index && sourceRow.allowSplit && !minimumOwnsHeight) {
                                    val headerSpace = if (needHeader) headerHeight else 0f
                                    val available = notes.bodyBottom - top - headerSpace - table.frameAt(index) - table.closing
                                    if (available > .001f && TableLayouter.canStartRow(table, index, available)) {
                                        if (!TableLayouter.canFragmentRow(table, index) || calls.isNotEmpty() &&
                                            (!table.consistentBorders || table.rowCells(index).any { cell ->
                                                cell.placement.cell.verticalAlignment != PdfVerticalAlignment.TOP ||
                                                    cell.pictures.isNotEmpty() || cell.paths.isNotEmpty() || cell.rectangle != null ||
                                                    cell.placement.cell.blocks.any { it !is PdfParagraph }
                                            }))
                                            unsupported("Splitting a table row across pages with notes is not qualified")
                                        printSplitRow(index)
                                        split = true
                                        break
                                    }
                                }
                                if (cannotAdvanceEmptyPage()) overflow()
                                nextPage(); needHeader = true
                            }
                            if (!split) {
                                printHeader()
                                pages.last().addAll(rows.map { FlowLayouter.translate(it, 0f, top) })
                                top += height
                                bodyItems++
                            }
                            index = last + 1
                        }
                        top += table.closing; after = 0f
                    }
                }
            }
            blockIndex++
        }
        endnotes = null
        closePage()
        while (notes.hasPending) { nextPage(); closePage() }
        return pages.mapIndexed { index, elements -> PageLayout(geometries[index], ParagraphLines.connect(elements)) }
    }

    private fun qualifyImageWrap(picture: PdfAnchoredImage, anchorTop: Float, page: PdfPage): ImageWrap {
        if (picture.wrapContour != null) unsupported("Polygon picture wrapping with notes is not qualified")
        val insets = picture.wrapInsets
        val left = picture.left + (insets?.left ?: 0f) - picture.distances.left
        val right = picture.left + picture.image.width - (insets?.right ?: 0f) + picture.distances.right
        val imageTop = picture.top + if (picture.anchor == PdfBoxAnchor.PARAGRAPH) anchorTop else 0f
        val top = imageTop + (insets?.top ?: 0f) - picture.distances.top
        val bottom = imageTop + picture.image.height - (insets?.bottom ?: 0f) + picture.distances.bottom
        val bodyRight = page.width - page.margins.right
        val textOnRight = picture.wrap == PdfImageWrap.BOTH && left <= page.margins.left + .001f &&
            right > page.margins.left + .001f && right < bodyRight - .001f && picture.link == null
        // The right-side policy continues to accept only blank lines in the exclusion.
        val blankLinesOnLeft = picture.anchor == PdfBoxAnchor.PARAGRAPH && left > page.margins.left + .001f &&
            (picture.wrap == PdfImageWrap.LEFT || picture.wrap == PdfImageWrap.BOTH && right >= bodyRight - .001f)
        if (picture.drawingOrder == null || (!textOnRight && !blankLinesOnLeft))
            unsupported("Image wrapping with notes is not qualified")
        if (picture.left + picture.image.width > page.width + .001f || imageTop < -.001f ||
            imageTop + picture.image.height > page.height + .001f)
            unsupported("Anchored image exceeds the physical page")
        if (top < anchorTop - .001f)
            throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW,
                "Wrapped image extends above its anchor paragraph; required=${anchorTop - top} pt; available=0.0 pt")
        val bodyBottom = page.height - page.margins.bottom
        if (bottom > bodyBottom + .001f)
            throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW,
                "Wrapped image exceeds the bottom of the body area; required=${bottom - anchorTop} pt; available=${bodyBottom - anchorTop} pt")
        return ImageWrap(if (textOnRight) right else left, top, bottom, textOnRight)
    }

    private fun measureBesideImage(block: PdfParagraph, ordinary: FlowLayouter.MeasuredParagraph, wrap: ImageWrap,
                                   start: Float, page: PdfPage, measurer: TextMeasurer): FlowLayouter.MeasuredParagraph {
        val format = block.format
        val height = ordinary.lineHeight
        if (block.anchoredImages.isNotEmpty() || block.background != null ||
            (block.borders != null && block.borders != PdfParagraphBorders()) ||
            block.lines.isNotEmpty() || block.listLabel != null || format.textDirection != null ||
            format.keepWithNext || block.runs.any { it !is PdfTextRun } ||
            ordinary.lines.any { NoteResolver.callIds(it).isNotEmpty() })
            unsupported("Text beside a left-side wrapped image with notes requires ordinary lines without note calls")
        if (ordinary.heights.any { it != height }) unsupported("Variable line heights beside wrapped images with notes are not qualified")
        val width = page.width - page.margins.left - page.margins.right
        val left = wrap.edge - page.margins.left
        val measured = FlowLayouter.paragraph(block, width, measurer, owner = block) { index ->
            val lineTop = start + index * height
            if (lineTop < wrap.bottom - .001f && lineTop + height > wrap.top + .001f) ParagraphLineArea(left, width - left)
            else ParagraphLineArea(0f, width)
        }
        if (measured.heights.any { it != height }) unsupported("Variable line heights beside wrapped images with notes are not qualified")
        return measured
    }

    private fun validateBlankImageLine(paragraph: PdfParagraph, line: List<PositionedElement>,
                                       width: Float, measurer: TextMeasurer) {
        if (paragraph.format.alignment != PdfAlignment.LEFT || paragraph.format.textDirection != null ||
            paragraph.format.rightIndent < 0f || paragraph.format.leftIndent < 0f ||
            paragraph.anchoredImages.any { it.wrap == PdfImageWrap.NONE } || paragraph.background != null ||
            paragraph.borders != null || paragraph.listLabel != null || paragraph.lines.isNotEmpty() ||
            line.any { it !is PositionedText || it.text.isNotBlank() || it.decoration || it.navigation != null ||
                it.background != null || it.style.underline || it.style.strikethrough ||
                it.x + measurer.measure(it.text, it.style).width >= width - .001f })
            unsupported("Image wrapping with notes is not qualified")
    }

    private fun protectedStart(p: FlowLayouter.MeasuredParagraph): Int = when {
        p.paragraph.format.keepLines || p.paragraph.format.keepWithNext -> p.lines.size
        !p.paragraph.format.widowControl -> minOf(1, p.lines.size)
        p.lines.size == 3 -> 3
        else -> minOf(2, p.lines.size)
    }

    private fun tablePrefix(table: PdfTable, measurer: TextMeasurer, width: Float, headerOnly: Boolean): List<PositionedElement> {
        val measured = TableLayouter.measure(table, measurer, width)
        val target = mutableListOf<PositionedElement>()
        val last = when {
            headerOnly -> table.repeatedHeaderRows - 1
            table.reserveAnchoredTableSpace -> table.rows.lastIndex
            else -> measured.keepGroupEnds[table.repeatedHeaderRows]
        }
        TableLayouter.slice(measured, 0f, measured.offsets[last + 1], 0f, 0f, target)
        return target
    }

    private fun overflow(): Nothing = throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW, "A protected body/note group does not fit")

    private fun limit(): Nothing = throw PdfRenderException(PdfFailureCode.RESOURCE_LIMIT, "Note document page budget exceeded")

    private fun unsupported(message: String): Nothing = throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, message)

}
