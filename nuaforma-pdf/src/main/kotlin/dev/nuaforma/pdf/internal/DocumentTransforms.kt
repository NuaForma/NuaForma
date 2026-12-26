package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*

/** Pure immutable reconstruction; traversal order and identities do not depend on physical pages. */
internal object DocumentTransforms {
    enum class Scope { BODY, CELL, FRAME, BAND, NOTE }

    fun map(document: PdfDocument, normalize: Boolean = false,
        paragraph: (PdfParagraph, String, Scope) -> List<PdfParagraph>,
    ): PdfDocument {
        var textSize = 0L

        fun metadata(block: PdfBlock, path: String, role: PdfSemanticRole) = block.semantics ?: if (normalize) PdfBlockSemantics(path, role) else null

        fun image(value: PdfImage, path: String): PdfImage {
            if (!normalize || value.semantics != null) return value
            return value.withSemantics(PdfBlockSemantics(path, PdfSemanticRole.FIGURE))
        }

        fun blocks(values: List<PdfBlock>, path: String, scope: Scope, startIndex: Int = 0): List<PdfBlock> = values.flatMapIndexed { index, block ->
            val key = semanticChildId(path, "b${startIndex + index}")
            when (block) {
                is PdfParagraph -> {
                    val role = when {
                        block.contents != null -> PdfSemanticRole.CONTENTS
                        block.format.outlineLevel != null -> PdfSemanticRole.HEADING
                        else -> PdfSemanticRole.PARAGRAPH
                    }
                    val own = metadata(block, key, role)?.let { if (it.role == PdfSemanticRole.HEADING && it.level == null) it.copy(level = block.format.outlineLevel ?: 0) else it }
                    val input = if (normalize) block.copy(runs = block.runs.mapIndexed { runIndex, run ->
                        if (run is PdfImageRun) run.copy(image = image(run.image, semanticChildId(key, "image$runIndex"))) else run
                    }, anchoredImages = block.anchoredImages.mapIndexed { anchorIndex, anchor ->
                        anchor.copy(image = image(anchor.image, semanticChildId(key, "anchor$anchorIndex"))) }, semantics = own) else block
                    if (input.contents != null && scope != Scope.BODY) unsupported("Contents require a body block")
                    paragraph(input, key, scope).also { output ->
                        textSize += output.sumOf { p -> p.runs.sumOf { when (it) { is PdfTextRun -> it.text.length.toLong(); is PdfConditionalPageNumber -> it.maximumTextLength.toLong(); is PdfPageField -> 4L; else -> 0L } } + (p.listLabel?.value?.text?.length ?: 0) }
                        if (textSize > 100_000) throw PdfRenderException(PdfFailureCode.RESOURCE_LIMIT, "Expanded document text budget exceeded")
                    }
                }
                is PdfImage -> listOf(image(block, key))
                is PdfTextBox -> {
                    if (block.anchorParagraphId != null && scope != Scope.BODY) unsupported("A text frame owner requires body flow")
                    val frameContent = blocks(block.contentBlocks, key, Scope.FRAME)
                    listOf(PdfTextBox(block.left, block.top, block.width, block.height,
                    frameContent.filterIsInstance<PdfParagraph>(), block.anchor, block.rotation,
                    block.padding, block.fill, block.border, block.verticalAlignment, block.wrap, metadata(block, key, PdfSemanticRole.FRAME))
                    .withDrawingOrder(block.drawingOrder).withAutoFit(block.autoFit).withPageAlignment(block.pageAlignment)
                    .withVisibleTextOverflow(block.visibleTextOverflow).withInlineParagraph(block.inlineParagraph, block.inlinePadding)
                    .withWrapPadding(block.wrapPadding).withWrapInsets(block.wrapInsets)
                    .withCornerRadius(block.cornerRadius).withBackgroundPath(block.backgroundPath).withFrameOutline(block.frameOutline)
                    .withAnchorParagraph(block.anchorParagraphId)
                    .withLeadingTable(frameContent.firstOrNull() as? PdfTable).withPictureRightOverflow(block.pictureRightOverflow))
                }
                is PdfTable -> {
                    val flowScope = scope == Scope.BODY || scope == Scope.CELL && block.isPositionedCellTable()
                    if (block.anchoredTopOffset != null && (!flowScope || document.flow == null))
                        unsupported("Floating tables require the main body flow")
                    val rows = block.rows.mapIndexed { rowIndex, row ->
                        PdfTableRow(row.cells.mapIndexed { cellIndex, cell ->
                            cell.withBlocks(blocks(cell.blocks, semanticChildId(key, "r$rowIndex-c$cellIndex"), Scope.CELL))
                        }, row.allowSplit, row.splitOversized, row.minimumHeight)
                            .withOmittedColumns(row.omittedLeadingColumns, row.omittedTrailingColumns)
                            .withMergedCellContinuation(row.continuationParagraph, row.continuationTopBorder)
                            .withExactHeight(row.exactHeight)
                    }
                    listOf(block.withStructure(rows, metadata(block, key, PdfSemanticRole.TABLE)))
                }
            }
        }

        fun band(value: PdfPageBand?, path: String): PdfPageBand? = value?.let {
            PdfPageBand(it.offset, it.maxHeight, blocks(it.blocks, path, Scope.BAND)).let { mapped ->
                when {
                    it.reserveContentSpace -> mapped.withContentReservation(it.minimumBodyOffset)
                        .withSideWrapBottom(it.sideWrapBottom).withLeadingWrapTop(it.leadingWrapTop)
                    it.fixedBodyMargin -> mapped.withFixedBodyMargin()
                    else -> mapped
                }
            }
        }

        fun pair(value: PdfPageBands?, path: String): PdfPageBands? = value?.let {
            PdfPageBands(band(it.header, semanticChildId(path, "header")), band(it.footer, semanticChildId(path, "footer")))
        }

        return PdfDocument(document.pageSequences.mapIndexed { index, sequence ->
            val key = "sequence$index"
            val flow = sequence.flow?.let { PdfFlow(band(it.header, "$key-header"), band(it.footer, "$key-footer"), it.maxPages,
                pair(it.firstPageBands, "$key-first"), pair(it.evenPageBands, "$key-even")) }
            val transformed = mutableListOf<PdfBlock>()
            var start = 0
            val savedContinuationStart = sequence.continuationStartBlock
            var continuationStart: Int? = null
            val marginChanges = sequence.pageMarginChanges.map { change ->
                transformed += blocks(sequence.blocks.subList(start, change.startBlockIndex), key, Scope.BODY, start)
                start = change.startBlockIndex
                change.copy(startBlockIndex = transformed.size)
            }
            if (savedContinuationStart != null && sequence.bodyColumnRegions.isEmpty()) {
                transformed += blocks(sequence.blocks.subList(start, savedContinuationStart), key, Scope.BODY, start)
                start = savedContinuationStart
                continuationStart = transformed.size
            }
            val regions = sequence.bodyColumnRegions.map { columns ->
                transformed += blocks(sequence.blocks.subList(start, columns.firstBlockIndex), key, Scope.BODY, start)
                val mappedStart = transformed.size
                if (columns.firstBlockIndex == savedContinuationStart) continuationStart = mappedStart
                start = columns.endBlockIndex ?: sequence.blocks.size
                transformed += blocks(sequence.blocks.subList(columns.firstBlockIndex, start), key, Scope.BODY, columns.firstBlockIndex)
                columns.copy(firstBlockIndex = mappedStart, endBlockIndex = columns.endBlockIndex?.let { transformed.size })
            }
            if (start == savedContinuationStart) continuationStart = transformed.size
            transformed += blocks(sequence.blocks.subList(start, sequence.blocks.size), key, Scope.BODY, start)
            PdfPageSequence(sequence.page, transformed, flow, sequence.numbering)
                .withPageFrame(sequence.pageFrame).withExactBottomLeadingSuppression(sequence.suppressExactBottomLeading)
                .withStartingPageParity(sequence.startingPageParity)
                .withBodyColumnRegions(regions)
                .withContinuationLayout(sequence.continuationMargins, pair(sequence.continuationBands, "$key-continuation"), continuationStart)
                .withPageMarginChanges(marginChanges)
        }, document.maxPages, document.referenceTargets, document.notes.mapIndexed { index, note ->
            PdfNote(note.id, note.kind, note.number, blocks(note.paragraphs, "note$index", Scope.NOTE).map { it as PdfParagraph }, note.separator)
                .withBlankContinuationNotice(note.blankContinuationNotice)
        })
    }

    fun normalized(document: PdfDocument): PdfDocument = map(document, true) { p, _, _ -> listOf(p) }

    fun bodyParagraphs(document: PdfDocument): List<PdfParagraph> {

        fun collect(block: PdfBlock): Sequence<PdfParagraph> = when (block) {
            is PdfParagraph -> sequenceOf(block)
            is PdfTextBox -> block.contentBlocks.asSequence().flatMap { collect(it) }
            is PdfTable -> block.rows.asSequence().flatMap { it.cells.asSequence() }.flatMap { it.blocks.asSequence() }.flatMap { collect(it) }
            is PdfImage -> emptySequence()
        }

        return document.pageSequences.flatMap { it.blocks.flatMap { block -> collect(block).toList() } }
    }

    private fun unsupported(message: String): Nothing = throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, message)

}
