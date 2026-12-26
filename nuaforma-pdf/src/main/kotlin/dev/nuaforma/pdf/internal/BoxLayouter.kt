package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*
import kotlin.math.*

internal object BoxLayouter {

    fun layout(box: PdfTextBox, page: PdfPage, paragraphTop: Float, measurer: TextMeasurer,
        inlineBodyNavigation: Boolean = false, pageBand: Boolean = false): PositionedBox {
        if (box.inlineParagraph != null)
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Inline text frames require ordinary body flow")
        val sideFrameLinks = box.anchor == PdfBoxAnchor.PARAGRAPH && box.wrap == PdfBoxWrap.BOTH &&
            box.anchorParagraphId != null && box.autoFit == null && box.drawingOrder?.layer == PdfDrawingLayer.FOREGROUND
        if (box.paragraphs.any { paragraph ->
                paragraph.endDestinations.isNotEmpty() || paragraph.runs.any { run ->
                    when (run) {
                        is PdfTextRun -> run.navigation?.let { link ->
                            val heading = paragraph.semantics
                            val headingTargets = box.anchor == PdfBoxAnchor.PAGE && box.autoFit == null && link.link == null &&
                                heading?.role == PdfSemanticRole.HEADING && link.destinations.isNotEmpty() &&
                                link.destinations.all { target -> target.title == null || target.name == heading.id }
                            box.rotation != 0f || box.anchor != PdfBoxAnchor.PAGE && !sideFrameLinks ||
                                !inlineBodyNavigation && !headingTargets &&
                                    (link.link !is PdfLink.External || link.destinations.isNotEmpty())
                        } ?: false
                        is PdfTab -> run.navigation != null
                        else -> false
                    }
                }
            }) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Navigation in text frames is not qualified")
        val halfStroke = (box.border?.width ?: 0f) / 2
        val fixedPosition = if (box.autoFit == null) locate(box, page, paragraphTop, halfStroke) else null
        val padding = if (box.autoFit == null) box.padding else box.padding.let {
            PdfMargins(it.top + halfStroke, it.right + halfStroke, it.bottom + halfStroke, it.left + halfStroke)
        }
        val width = if (box.autoFit == PdfTextBoxAutoFit.WIDTH_AND_HEIGHT) naturalWidth(box, measurer)
            else box.width - padding.left - padding.right
        if (box.autoFit != null) {
            val minimum = padding.left + padding.right + .001f
            if (width < .001f) overflow("Text frame padding leaves no usable width", minimum, box.width)
            val required = width + padding.left + padding.right
            if (required > page.width + .001f) overflow("Auto-fitted text frame exceeds page width", required, page.width)
        }
        val pictureClearance = if (box.pictureRightOverflow > 0f && !pageBand && fixedPosition != null &&
            box.anchor == PdfBoxAnchor.PAGE && box.pageAlignment == null && box.wrap == PdfBoxWrap.NONE &&
            box.rotation == 0f && box.leadingTable == null) {
            val first = box.paragraphs.first()
            val picture = first.runs.singleOrNull() as? PdfImageRun
            if (picture?.clipToLine == true && first.format.alignment == PdfAlignment.LEFT &&
                first.format.textDirection == null && first.format.leftIndent == 0f && first.format.rightIndent == 0f &&
                first.format.firstLineIndent == 0f && !first.hasVisualDecorations() && first.listLabel == null &&
                first.endDestinations.isEmpty() && box.paragraphs.drop(1).all(::unpaintedFrameTail)) {
                val required = picture.image.width + picture.padding.left + picture.padding.right - width
                val available = minOf(box.pictureRightOverflow, page.width - fixedPosition.first - box.width + padding.right)
                required.takeIf { it > .001f && it <= available + .001f } ?: 0f
            } else 0f
        } else 0f
        val leadingTable = box.leadingTable?.let { table ->
            if (pageBand || box.autoFit != null || box.rotation != 0f || box.wrap != PdfBoxWrap.NONE ||
                table.widthPolicy != PdfTableWidthPolicy.FIXED || table.anchoredTopOffset != null ||
                table.repeatedHeaderRows != 0 || table.alignment != PdfTableAlignment.LEFT)
                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Tables in text frames require fixed, unwrapped body geometry")
            val plainCells = table.rows.all { row -> row.cells.all { cell -> cell.printableBlocks.all { block ->
                block is PdfParagraph && block.anchoredImages.isEmpty() && block.endDestinations.isEmpty() &&
                    !block.format.pageBreakBefore && block.runs.none { it is PdfPageBreak || it is PdfPageField ||
                        it is PdfNoteCall || it is PdfReferenceField || it is PdfSequenceField }
            } } }
            if (!plainCells) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "A frame table requires cells with ordinary paragraphs")
            TableLayouter.measure(table, measurer, width, depth = 1, frameTable = true)
        }
        val tableHeight = leadingTable?.height ?: 0f
        val fixedSideText = box.wrap == PdfBoxWrap.BOTH && box.anchorParagraphId != null && box.autoFit == null &&
            box.verticalAlignment == PdfVerticalAlignment.TOP && box.paragraphs.all { paragraph ->
                !paragraph.hasVisualDecorations() && paragraph.listLabel == null && paragraph.format.textDirection == null &&
                    paragraph.runs.all { it is PdfTextRun && it.style.runBorder == null || it is PdfLineBreak }
            }
        val fixedFullWidthText = box.wrap == PdfBoxWrap.TOP_BOTTOM && box.anchor == PdfBoxAnchor.PAGE &&
            box.autoFit == null && box.rotation == 0f && box.pageAlignment == null &&
            box.left - box.wrapPadding.left <= page.margins.left + .001f &&
            box.left + box.width + box.wrapPadding.right >= page.width - page.margins.right - .001f &&
            box.paragraphs.all { paragraph ->
                !paragraph.hasVisualDecorations() && paragraph.listLabel == null && paragraph.format.textDirection == null &&
                    paragraph.runs.all { it is PdfTextRun && it.style.runBorder == null }
            }
        // The fixed top-aligned rectangle stays the same when its saved text ends in unpainted paragraphs.
        val paragraphs = if (box.wrap == PdfBoxWrap.BOTH && box.anchor == PdfBoxAnchor.PARAGRAPH &&
            box.anchorParagraphId != null && box.autoFit == null && box.verticalAlignment == PdfVerticalAlignment.TOP) {
            box.paragraphs.dropLastWhile(::unpaintedFrameTail).ifEmpty { box.paragraphs.take(1) }
        } else box.paragraphs
        val canClipTrailingSpace = box.autoFit == PdfTextBoxAutoFit.HEIGHT && box.wrap == PdfBoxWrap.NONE &&
            box.anchor == PdfBoxAnchor.PARAGRAPH && box.rotation == 0f && box.verticalAlignment == PdfVerticalAlignment.TOP &&
            box.pageAlignment == null && box.border == null && box.backgroundPath == null &&
            paragraphs.lastOrNull()?.let { paragraph ->
                !paragraph.hasVisualDecorations() && paragraph.listLabel == null &&
                    paragraph.runs.all { it is PdfTextRun && it.style.runBorder == null }
            } == true
        var used = tableHeight
        var after = 0f
        var finalLineHeight = 0f
        for ((index, p) in paragraphs.withIndex()) {
            PageLayouter.checkCancellation()
            if (p.runs.any { it is PdfPageBreak }) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Inline page breaks inside frames are not qualified")
            if (p.format.pageBreakBefore) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Page breaks inside frames are unsupported")
            if (p.runs.any { it is PdfPageField }) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Frame page fields are unsupported")
            val measured = FlowLayouter.paragraph(p, width + pictureClearance, measurer, previous = paragraphs.getOrNull(index - 1),
                next = paragraphs.getOrNull(index + 1))
            val last = index == paragraphs.lastIndex
            val trailing = if (last && fixedSideText) 0f else p.spaceAfter
            used += ParagraphSpacing.before(p, after, index == 0 && leadingTable == null) + measured.height() + trailing
            after = trailing
            if (fixedSideText && last) finalLineHeight = measured.heights.lastOrNull() ?: 0f
        }
        // Preserve the saved frame extent unless only its last paragraph's spacing would cross the page edge.
        if (canClipTrailingSpace && after > 0f) {
            val availableHeight = page.height - (paragraphTop + box.top)
            val excessHeight = used + padding.top + padding.bottom + .001f - availableHeight
            if (excessHeight > 0f && excessHeight <= after) used -= excessHeight
        }
        val resolved = if (box.autoFit == null) box else {
            val fitWidth = maxOf(1f, width + padding.left + padding.right)
            val fitHeight = maxOf(1f, used + padding.top + padding.bottom + .001f)
            if (fitHeight > page.height) overflow("Auto-fitted text frame exceeds page height", fitHeight, page.height)
            if (fitWidth > page.width) overflow("Auto-fitted text frame exceeds page width", fitWidth, page.width)
            box.resolvedSize(fitWidth, fitHeight)
        }
        val (x, y) = fixedPosition ?: locate(resolved, page, paragraphTop, halfStroke)
        val available = resolved.height - padding.top - padding.bottom
        val excess = used > available + .001f
        // Word starts overfull fixed text at the top. Unpainted leading and paragraph spacing can exceed the inset.
        val checkFinalInk = excess && (fixedFullWidthText || fixedSideText && used - available < finalLineHeight)
        if (excess && !resolved.visibleTextOverflow && !checkFinalInk) overflow("Text exceeds frame content height", used, available)
        val contentBottom = padding.top + used
        val visibleWrappedOverflow = resolved.wrap == PdfBoxWrap.TOP_BOTTOM &&
            resolved.anchor == PdfBoxAnchor.PARAGRAPH && resolved.verticalAlignment == PdfVerticalAlignment.TOP
        if (excess && resolved.wrap == PdfBoxWrap.TOP_BOTTOM && !visibleWrappedOverflow && !checkFinalInk && contentBottom > resolved.height + .001f)
            overflow("Text leaves the fixed wrapped frame rectangle", contentBottom, resolved.height)
        // Keep the frame rectangle (and its text-wrap contour) fixed even when text paints below it.
        val layoutHeight = when {
            excess && resolved.wrap == PdfBoxWrap.NONE -> contentBottom
            excess && visibleWrappedOverflow -> maxOf(contentBottom, resolved.height)
            else -> resolved.height
        }
        if (excess && y + layoutHeight > page.height + .001f)
            overflow("Text below the frame exceeds the physical page", layoutHeight, page.height - y)
        val extra = if (excess) 0f else when (resolved.verticalAlignment) {
            PdfVerticalAlignment.TOP -> 0f
            PdfVerticalAlignment.CENTER -> (available - used) / 2
            PdfVerticalAlignment.BOTTOM -> available - used
        }
        val measurementHeight = if (checkFinalInk) maxOf(layoutHeight, contentBottom) else layoutHeight
        val localPage = PdfPage(resolved.width + pictureClearance, measurementHeight, padding.copy(top = padding.top + extra + tableHeight, bottom = 0f))
        val exactLabel = resolved.isQuarterTurnParagraphLabel && resolved.paragraphs.singleOrNull()?.let { label ->
            label.format.exactLineHeight != null && label.runs.all { it is PdfTextRun }
        } == true
        val exactBandText = pageBand && resolved.anchor == PdfBoxAnchor.PAGE && resolved.wrap == PdfBoxWrap.NONE &&
            resolved.rotation == 0f && resolved.autoFit == null && resolved.verticalAlignment == PdfVerticalAlignment.TOP &&
            resolved.paragraphs.any { it.format.exactLineHeight != null } && resolved.paragraphs.all { paragraph ->
                paragraph.listLabel == null && paragraph.format.textDirection == null && !paragraph.hasVisualDecorations() &&
                    paragraph.runs.all { run -> run is PdfTextRun || run is PdfTab || run is PdfLineBreak }
            }
        if (exactLabel) ParagraphBounds.check(resolved.paragraphs.single(), localPage)
        if (exactBandText) resolved.paragraphs.forEach { ParagraphBounds.check(it, localPage) }
        val local = PageLayouter.layout(PdfDocument(localPage, paragraphs), measurer, measurement = exactLabel || exactBandText)
        if (exactLabel) PhysicalTextBounds.check(local, measurer)
        val textClipTop = if (exactBandText) {
            val textTop = localPage.margins.top
            val clipped = local.elements.filterIsInstance<PositionedText>().any { text ->
                text.requiresPhysicalBounds && text.text.isNotBlank() &&
                    text.baseline - measurer.ink(text.text, text.style).ascent < textTop - .001f
            }
            PhysicalTextBounds.check(local, measurer, clippedAtTop = clipped)
            textTop.takeIf { clipped }
        } else null
        if (checkFinalInk && (FlowLayouter.textInkBottom(local.elements, measurer) ?: Float.POSITIVE_INFINITY) > padding.top + available + .001f)
            overflow("Text exceeds frame content height", used, available)
        val outline = PositionedRectangle(0f, 0f, resolved.width, resolved.height, resolved.fill, resolved.border,
            cornerRadius = resolved.cornerRadius, fillPath = resolved.backgroundPath)
        val innerOutline = resolved.frameOutline?.let {
            PositionedRectangle(it.left, it.top, it.width, it.height, fill = null, border = it.border)
        }
        val tableElements = mutableListOf<PositionedElement>()
        leadingTable?.let { measured ->
            TableLayouter.slice(measured, 0f, measured.contentEnd, padding.left + measured.table.leftIndent,
                padding.top + extra, tableElements)
        }
        val elements = listOfNotNull(outline, innerOutline) + tableElements + local.elements
        return PositionedBox(resolved, x, y, elements, contentHeight = layoutHeight, textClipTop = textClipTop,
            pictureRightClearance = pictureClearance)
    }

    fun placeAtParagraph(frame: PositionedBox, page: PdfPage, paragraphTop: Float): PositionedBox {
        val (left, top) = locate(frame.box, page, paragraphTop, (frame.box.border?.width ?: 0f) / 2f)
        return frame.copy(x = left, top = top)
    }

    private fun locate(box: PdfTextBox, page: PdfPage, paragraphTop: Float, halfStroke: Float): Pair<Float, Float> {
        val horizontal = box.pageAlignment?.horizontal
        val vertical = box.pageAlignment?.vertical
        val x = when (horizontal) {
            PdfAlignment.LEFT -> 0f
            PdfAlignment.CENTER -> (page.width - box.width) / 2
            PdfAlignment.RIGHT -> page.width - box.width
            else -> box.left
        }
        val y = when (vertical) {
            PdfVerticalAlignment.TOP -> 0f
            PdfVerticalAlignment.CENTER -> (page.height - box.height) / 2
            PdfVerticalAlignment.BOTTOM -> page.height - box.height
            null -> box.top + if (box.anchor == PdfBoxAnchor.PARAGRAPH) paragraphTop else 0f
        }
        val angle = Math.toRadians(box.rotation.toDouble())
        val dx = (abs(cos(angle)) * box.width + abs(sin(angle)) * box.height) / 2
        val dy = (abs(sin(angle)) * box.width + abs(cos(angle)) * box.height) / 2
        // The physical page clips the outward half of a stroke explicitly aligned to that edge.
        val minX = if (horizontal == PdfAlignment.LEFT) 0f else halfStroke
        val maxX = page.width - if (horizontal == PdfAlignment.RIGHT) 0f else halfStroke
        val minY = if (vertical == PdfVerticalAlignment.TOP) 0f else halfStroke
        val maxY = page.height - if (vertical == PdfVerticalAlignment.BOTTOM) 0f else halfStroke
        val midX = x + box.width / 2
        val midY = y + box.height / 2
        if (midX - dx < minX - .001 || midX + dx > maxX + .001)
            overflow("Text frame crosses a physical page side", (2 * dx).toFloat(), 2 * minOf(midX - minX, maxX - midX))
        if (midY - dy < minY - .001 || midY + dy > maxY + .001)
            overflow("Text frame crosses the physical page top or bottom", (2 * dy).toFloat(), 2 * minOf(midY - minY, maxY - midY))
        return x to y
    }

    private fun naturalWidth(box: PdfTextBox, measurer: TextMeasurer): Float {
        val widths = box.paragraphs.map { paragraph ->
            val format = paragraph.format
            if (paragraph.listLabel != null || paragraph.runs.any { it !is PdfTextRun } ||
                format.textDirection != null ||
                format.leftIndent != 0f || format.rightIndent != 0f || format.firstLineIndent != 0f ||
                paragraph.hasVisualDecorations())
                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Unwrapped autofit requires ordinary unindented frame text")
            paragraph.runs.sumOf { run ->
                PageLayouter.checkCancellation()
                val text = run as PdfTextRun
                measurer.measure(text.text, text.style).width.toDouble()
            }.toFloat()
        }
        return maxOf(.001f, widths.max() + .001f)
    }

    private fun unpaintedFrameTail(paragraph: PdfParagraph): Boolean =
        !paragraph.hasVisualDecorations() && paragraph.listLabel == null && paragraph.endDestinations.isEmpty() &&
            paragraph.anchoredImages.isEmpty() && paragraph.cellPaths.isEmpty() && paragraph.contents == null &&
            paragraph.pageOffset == null && !paragraph.format.pageBreakBefore &&
            !paragraph.format.keepWithNext && !paragraph.format.keepLines &&
            paragraph.runs.all { run ->
                run is PdfTextRun && run.text.all { it == ' ' } && run.navigation == null &&
                    !run.style.underline && !run.style.strikethrough && run.style.background == null && run.style.runBorder == null
            }

    private fun PdfParagraph.hasVisualDecorations() = borders != null || background != null || lines.isNotEmpty()

    private fun overflow(reason: String, required: Float, available: Float): Nothing =
        throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW, "$reason; required=$required pt; available=$available pt")

}
