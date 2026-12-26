package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*

internal data class DocumentLayout(
    val pages: List<PageLayout>, val displayNumbers: List<Int>, val displayLabels: List<String>,
    val structure: PdfLogicalStructure? = null, val identities: List<List<String>> = emptyList(),
    val fieldValues: Map<String, String> = emptyMap(),
    val sequenceCounts: Map<String, Int> = emptyMap(),
)

/** Body pagination and page-band resolution shared by ordinary and iterated documents. */
internal object DocumentLayouter {
    private data class Pass(val layout: DocumentLayout, val sequences: List<Triple<Int, Int, Int>>,
                            val pageSpecificBands: List<Boolean>, val firstContinuationPages: List<Int?>,
                            val marginChangesByPage: List<Map<Int, PdfMargins>>)

    fun plain(document: PdfDocument, measurer: TextMeasurer, control: PdfRenderControl): DocumentLayout {
        if (document.pageSequences.none { sequence -> sequence.pageBands.any { it.reserveContentSpace } })
            return decorate(plainPass(document, measurer, control, null), document, measurer)
        var estimate: DocumentLayout? = null
        repeat(8) {
            control.checkActive()
            val actual = plainPass(document, measurer, control, estimate)
            val stable = document.pageSequences.indices.all { index ->
                val (offset, count, start) = actual.sequences[index]
                val sequence = document.pageSequences[index]
                if (actual.pageSpecificBands[index]) (0 until count).all { local ->
                    val useContinuation = actual.firstContinuationPages[index]?.let { local >= it }
                        ?: (sequence.continuationStartBlock == null && local > 0)
                    val margins = actual.marginChangesByPage[index].entries.lastOrNull { (page, _) -> page <= local }
                        ?.value?.takeUnless { actual.firstContinuationPages[index]?.let { local >= it } == true }
                    PageBandReservation.page(sequence, index, start, actual.layout, measurer, local, useContinuation, margins) ==
                        actual.layout.pages[offset + local].page
                } else PageBandReservation.page(sequence, index, start, actual.layout, measurer) == actual.layout.pages[offset].page
            }
            if (stable) return decorate(actual, document, measurer)
            estimate = actual.layout
        }
        throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW, "Page-band reservation did not converge")
    }

    private fun plainPass(document: PdfDocument, measurer: TextMeasurer, control: PdfRenderControl, estimate: DocumentLayout?): Pass {
        val layouts = mutableListOf<PageLayout>()
        val displayNumbers = mutableListOf<Int>()
        val displayLabels = mutableListOf<String>()
        val sequences = mutableListOf<Triple<Int, Int, Int>>()
        val pageSpecificBands = mutableListOf<Boolean>()
        val firstContinuationPages = mutableListOf<Int?>()
        val marginChangesByPage = mutableListOf<Map<Int, PdfMargins>>()
        var next = 1
        for ((sequenceIndex, sequence) in document.pageSequences.withIndex()) {
            control.checkActive()
            val requestedParity = sequence.startingPageParity
            val padContinuedNumbering = sequences.isNotEmpty() && requestedParity != null &&
                (next % 2 == 0) != (requestedParity == PdfPageParity.EVEN)
            val start = sequence.numbering.start ?: (next + if (padContinuedNumbering) 1 else 0)
            if (padContinuedNumbering || sequences.isNotEmpty() && sequence.numbering.alignParity && start % 2 != next % 2) {
                layouts += PageLayout(sequence.page, emptyList())
                displayNumbers += 0
                displayLabels += "0"
            }
            val remaining = document.maxPages - layouts.size
            if (remaining <= 0) limit("Document page budget exceeded")
            val notes = NoteResolver.forPageSequence(document, sequence)
            val columnRegions = sequence.bodyColumnRegions
            if (columnRegions.size > 1 || columnRegions.any { it.leftMargin != null }) {
                val boundedUnequalColumns = columnRegions.all { it.firstWidth != null && it.endBlockIndex != null }
                val owners = sequence.blocks.withIndex().mapNotNull { (index, block) ->
                    (block as? PdfParagraph)?.semantics?.id?.let { it to index }
                }.toMap()
                fun regionAt(index: Int) = columnRegions.firstOrNull { region ->
                    index in region.firstBlockIndex until (region.endBlockIndex ?: sequence.blocks.size)
                }
                val unsupported = sequence.blocks.withIndex().any { (index, block) ->
                    val region = regionAt(index)
                    when (block) {
                        is PdfParagraph -> {
                            val fullWidth = boundedUnequalColumns && region == null
                            val fixedImages = if (fullWidth) block.anchoredImages.all { it.wrap == PdfImageWrap.NONE }
                                else boundedUnequalColumns && region != null && ImageFlow.fixedColumnPictures(block, region).isNotEmpty()
                            block.pageOffset != null || block.lines.any { !fullWidth || it.paragraphWrap != null } ||
                                block.anchoredImages.isNotEmpty() && !fixedImages ||
                                block.format.textDirection == PdfTextDirection.RIGHT_TO_LEFT ||
                                !fullWidth && block.runs.any { it is PdfImageRun }
                        }
                        is PdfTable -> block.anchoredTopOffset != null || region != null
                        is PdfTextBox -> {
                            val pageFixed = block.anchorParagraphId == null && block.anchor == PdfBoxAnchor.PAGE && block.rotation == 0f
                            val owned = block.anchorParagraphId?.let(owners::get)?.let(::regionAt) == region &&
                                (block.anchor == PdfBoxAnchor.PARAGRAPH || block.backgroundPath != null)
                            !boundedUnequalColumns || block.wrap != PdfBoxWrap.NONE || block.autoFit != null ||
                                block.inlineParagraph != null || block.drawingOrder == null || region != null && !pageFixed && !owned
                        }
                        is PdfImage -> !boundedUnequalColumns || region != null
                    }
                }
                if (notes.isNotEmpty() || unsupported)
                    throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Successive column regions require ordinary body text")
            }
            val columns = sequence.bodyColumns
            if (columns != null) {
                val end = columns.endBlockIndex ?: sequence.blocks.size
                val open = sequence.blocks.subList(0, end)
                val columnOwners = if (columns.firstWidth != null)
                    open.drop(columns.firstBlockIndex).filterIsInstance<PdfParagraph>().mapNotNull { it.semantics?.id }.toSet()
                else emptySet()
                val unsupported = open.withIndex().firstOrNull { (index, block) ->
                    val eligible = when (block) {
                        is PdfParagraph -> {
                            val withinColumns = index >= columns.firstBlockIndex
                            val leadingImage = block.runs.firstOrNull() as? PdfImageRun
                            val clippedColumnImage = withinColumns && columns.firstWidth != null && leadingImage?.clipToLine == true &&
                                block.anchoredImages.isEmpty() && block.lines.isEmpty() && block.listLabel == null &&
                                (block.format.exactLineHeight != null ||
                                    leadingImage.baselineShift != 0f && block.format.automaticLineSpacing != null) &&
                                block.runs.drop(1).all { it is PdfTextRun || it is PdfTab }
                            block.pageOffset == null &&
                                (block.lines.isEmpty() || withinColumns && block.lines.singleOrNull()?.paragraphWrap != null) &&
                                block.format.textDirection != PdfTextDirection.RIGHT_TO_LEFT &&
                                (clippedColumnImage || block.runs.none { it is PdfImageRun }) &&
                                (block.anchoredImages.isEmpty() || withinColumns && ImageFlow.fixedColumnPictures(block, columns).isNotEmpty())
                        }
                        is PdfTextBox -> index >= columns.firstBlockIndex && block.anchorParagraphId in columnOwners &&
                            (block.anchor == PdfBoxAnchor.PARAGRAPH || block.anchor == PdfBoxAnchor.PAGE && block.backgroundPath != null) &&
                            block.wrap == PdfBoxWrap.NONE &&
                            block.autoFit == null && block.drawingOrder != null
                        else -> false
                    }
                    !eligible
                }
                if (notes.isNotEmpty())
                    throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Body columns do not support page notes")
                if (unsupported != null) {
                    val withinColumns = unsupported.index >= columns.firstBlockIndex
                    val message = when (val block = unsupported.value) {
                        is PdfTextBox -> if (withinColumns) "A fixed frame in columns requires a qualified paragraph owner"
                            else "A text frame before continuous columns requires qualified full-width placement"
                        is PdfParagraph -> when {
                            block.anchoredImages.isNotEmpty() -> "An anchored picture in a column sequence requires qualified placement"
                            block.runs.any { it is PdfImageRun } -> "An inline picture in a column sequence requires qualified line geometry"
                            block.format.textDirection == PdfTextDirection.RIGHT_TO_LEFT -> "Right-to-left paragraph flow in body columns is not qualified"
                            else -> "Body columns require ordinary text or qualified drawings"
                        }
                        else -> "Body columns require ordinary text or qualified drawings"
                    }
                    throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, message)
                }
            }
            val specific = sequence.flow?.let { flow ->
                (flow.firstPageBands != null || flow.evenPageBands != null) && flow.bands.any { it.reserveContentSpace }
            } == true
            val measured = mutableMapOf<Triple<Int, Boolean, PdfMargins?>, PdfPage>()
            fun measurePage(local: Int, useContinuation: Boolean, margins: PdfMargins? = null): PdfPage =
                measured.getOrPut(Triple(local, useContinuation, margins)) {
                    PageBandReservation.page(sequence, sequenceIndex, start, estimate, measurer, local, useContinuation, margins)
                }
            val specificGeometry = specific || sequence.continuationMargins != null || sequence.continuationBands != null ||
                sequence.pageMarginChanges.isNotEmpty()
            val geometry: ((Int) -> PdfPage)? = if (specificGeometry) {
                { local -> measurePage(local, sequence.continuationStartBlock == null && local > 0) }
            } else null
            var firstContinuationPage: Int? = null
            val intermediateMargins = linkedMapOf<Int, PdfMargins>()
            val closingContinuation = sequence.continuationStartBlock?.let { block ->
                FlowLayouter.ContinuationGeometry(block, { local -> measurePage(local, true) }, { firstContinuationPage = it })
            }
            val continuations = sequence.pageMarginChanges.map { change ->
                FlowLayouter.ContinuationGeometry(change.startBlockIndex, { local -> measurePage(local, false, change.margins) },
                    { local -> intermediateMargins[local] = change.margins })
            } + listOfNotNull(closingContinuation)
            if (continuations.isNotEmpty() && notes.isNotEmpty())
                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Continuation margins with page notes are not qualified")
            val page = geometry?.invoke(0) ?: PageBandReservation.page(sequence, sequenceIndex, start, estimate, measurer)
            sequence.blocks.filterIsInstance<PdfParagraph>().forEach {
                ParagraphBounds.check(it, page, allowFlowRightOverhang = sequence.flow != null && notes.isEmpty())
            }
            notes.forEach { note -> note.paragraphs.forEach { ParagraphBounds.check(it, page) } }
            val single = PdfDocument(page, sequence.blocks, sequence.flow, document.referenceTargets, notes)
            val nominalBottom = sequence.page.height - sequence.page.margins.bottom
            val pages = when {
                notes.isNotEmpty() -> NoteFlowLayouter.layout(single, measurer, remaining, control, nominalBottom, geometry)
                sequence.flow == null -> listOf(PageLayouter.layout(single, measurer))
                else -> FlowLayouter.layout(single, measurer, remaining, sequence.suppressExactBottomLeading, nominalBottom,
                    geometry, columnRegions, continuations)
            }
            if (start !in 0..9_999 || start + pages.size - 1 > 9_999) limit("Page-number range exceeded")
            sequences += Triple(layouts.size, pages.size, start)
            pageSpecificBands += specificGeometry
            firstContinuationPages += firstContinuationPage
            marginChangesByPage += intermediateMargins
            layouts += pages
            displayNumbers += pages.indices.map { start + it }
            displayLabels += pages.indices.map { sequence.numbering.label(start + it) }
            next = start + pages.size
        }
        return Pass(DocumentLayout(layouts, displayNumbers, displayLabels,
            sequenceCounts = sequences.withIndex().associate { (index, entry) -> "sequence$index" to entry.second }), sequences,
            pageSpecificBands, firstContinuationPages, marginChangesByPage)
    }

    private fun decorate(pass: Pass, document: PdfDocument, measurer: TextMeasurer): DocumentLayout {
        val layouts = pass.layout.pages.toMutableList()
        for ((index, sequence) in document.pageSequences.withIndex()) {
            val (offset, count, start) = pass.sequences[index]
            sequence.flow?.let { policy ->
                val continuationPage = pass.firstContinuationPages[index]
                val decorated = FlowLayouter.decorate(layouts.subList(offset, offset + count), policy, start, layouts.size, measurer,
                    sequence.numbering) { local, number ->
                    val continuation = sequence.continuationBands.takeIf { continuationPage != null && local >= continuationPage }
                    continuation ?: PageBandReservation.selected(policy, local, number)
                }
                for ((local, layout) in decorated.withIndex()) layouts[offset + local] = layout
            }
            sequence.pageFrame?.let { frame ->
                for (local in 0 until count) {
                    val applies = when (frame.display) {
                        PdfPageFrameDisplay.ALL -> true
                        PdfPageFrameDisplay.FIRST -> local == 0
                        PdfPageFrameDisplay.EXCEPT_FIRST -> local > 0
                    }
                    if (applies) layouts[offset + local] = layouts[offset + local].copy(pageFrame = frame)
                }
            }
        }
        return pass.layout.copy(pages = layouts.mapIndexed { index, layout ->
            ParagraphPageOffsets.resolve(layout, index + 1).also { PhysicalTextBounds.check(it, measurer) }
        })
    }

    fun texts(elements: List<PositionedElement>): Sequence<PositionedText> = elements.asSequence().flatMap {
        when (it) { is PositionedText -> sequenceOf(it); is PositionedBox -> texts(it.elements); else -> emptySequence() }
    }

    fun placedTargets(layout: DocumentLayout): Map<String, String> {
        val result = linkedMapOf<String, String>()
        for ((index, page) in layout.pages.withIndex()) {
            val number = layout.displayLabels[index]
            for (text in texts(page.elements)) if (text.text.isNotBlank()) {
                text.logicalOwner?.let { result.putIfAbsent(it, number) }
                text.span?.let { result.putIfAbsent(it.id, number) }
                text.navigation?.destinations?.forEach { result.putIfAbsent(it.name, number) }
            }
            for (anchor in page.elements.filterIsInstance<PositionedDestination>())
                anchor.targets.forEach { result.putIfAbsent(it.name, number) }
        }
        return result
    }

    fun validatePlacedLinks(layout: DocumentLayout) {
        val destinations = buildSet {
            for (page in layout.pages) {
                texts(page.elements).filter { it.text.isNotBlank() }.forEach { text ->
                    text.navigation?.destinations?.forEach { add(it.name) }
                }
                for (anchor in page.elements.filterIsInstance<PositionedDestination>())
                    anchor.targets.forEach { add(it.name) }
            }
        }
        for (page in layout.pages) for (text in texts(page.elements)) {
            val target = (text.navigation?.link as? PdfLink.Internal)?.destination ?: continue
            if (target !in destinations) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Internal navigation target is not placed")
        }
    }

    private fun limit(message: String): Nothing = throw PdfRenderException(PdfFailureCode.RESOURCE_LIMIT, message)

}
