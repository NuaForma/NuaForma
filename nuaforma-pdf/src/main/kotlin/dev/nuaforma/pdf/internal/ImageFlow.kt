package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*

/** Request-local image exclusions; paragraph text is measured against each actual line region. */
internal object ImageFlow {
    data class Exclusion(val left: Float, val top: Float, val right: Float, val bottom: Float, val wrap: PdfImageWrap,
        val polygon: List<Pair<Float, Float>>? = null, val distances: PdfMargins? = null) {

        /** Project the part of a convex contour touching this line, including Word's text clearance. */
        fun horizontalAt(lineTop: Float, lineBottom: Float): Pair<Float, Float> {
            val edges = polygon ?: return left to right
            val padding = requireNotNull(distances)
            val top = lineTop - padding.bottom
            val bottom = lineBottom + padding.top
            var minimum = Float.POSITIVE_INFINITY
            var maximum = Float.NEGATIVE_INFINITY
            fun include(x: Float) {
                minimum = minOf(minimum, x)
                maximum = maxOf(maximum, x)
            }
            for (index in 1 until edges.size) {
                val a = edges[index - 1]
                val b = edges[index]
                if (a.second in top..bottom) include(a.first)
                if (a.second == b.second) continue
                fun cutoff(y: Float) {
                    if (y > minOf(a.second, b.second) && y < maxOf(a.second, b.second))
                        include(a.first + (b.first - a.first) * (y - a.second) / (b.second - a.second))
                }
                cutoff(top)
                cutoff(bottom)
            }
            return if (minimum.isFinite()) minimum - padding.left to maximum + padding.right else left to right
        }
    }
    data class SideTable(val bounds: RectangleClip, val clearance: Float) {
        fun exclusion() = Exclusion(bounds.left - clearance, bounds.top, bounds.right + clearance,
            bounds.bottom, PdfImageWrap.BOTH)
    }
    private data class Slot(val page: Int, val top: Float, val area: ParagraphLineArea)

    fun singlePictureOwner(paragraph: PdfParagraph) = paragraph.runs.singleOrNull() is PdfImageRun && paragraph.listLabel == null

    fun coverTitleBackdrop(paragraph: PdfParagraph, frame: PdfTextBox?, page: PdfPage, top: Float): PdfAnchoredImage? {
        val picture = paragraph.anchoredImages.singleOrNull() ?: return null
        val pictureOrder = picture.drawingOrder ?: return null
        val title = frame ?: return null
        val frameOrder = title.drawingOrder ?: return null
        return picture.takeIf {
            top <= page.margins.top + .001f && title.wrap == PdfBoxWrap.BOTH &&
                title.anchor == PdfBoxAnchor.PARAGRAPH && frameOrder.layer == PdfDrawingLayer.FOREGROUND &&
                pictureOrder.stackingOrder < frameOrder.stackingOrder &&
                picture.anchor == PdfBoxAnchor.PAGE && picture.wrap == PdfImageWrap.NONE && picture.link == null &&
                picture.left == 0f && picture.top == 0f && picture.image.width >= page.width - .001f &&
                picture.image.height >= page.height - .001f && paragraph.listLabel == null &&
                paragraph.runs.all { run -> run is PdfTextRun && run.text.isBlank() && run.navigation == null &&
                    !run.style.underline && !run.style.strikethrough && run.style.background == null && run.style.runBorder == null }
        }
    }

    fun fixedColumnPicture(paragraph: PdfParagraph): PdfAnchoredImage? =
        paragraph.anchoredImages.singleOrNull()?.takeIf { image ->
            !image.cellRelative && image.wrap == PdfImageWrap.NONE && image.anchor == PdfBoxAnchor.PARAGRAPH &&
                image.drawingOrder != null && image.link == null && image.distances == PdfMargins(0f, 0f, 0f, 0f)
        }

    fun fixedColumnPicture(paragraph: PdfParagraph, columns: PdfBodyColumns): PdfAnchoredImage? {
        if (columns.firstWidth == null) return null
        // A break in an open-ended column sequence can anchor the drawing to the previous column.
        if (columns.endBlockIndex == null &&
            (paragraph.format.pageBreakBefore || paragraph.runs.any { it is PdfPageBreak })) return null
        return fixedColumnPicture(paragraph)
    }

    fun fixedColumnPictures(paragraph: PdfParagraph, columns: PdfBodyColumns): List<PdfAnchoredImage> {
        fixedColumnPicture(paragraph, columns)?.let { return listOf(it) }
        val pictures = paragraph.anchoredImages
        if (columns.firstWidth == null || pictures.size !in 1..5 || paragraph.format.pageBreakBefore ||
            paragraph.runs.any { it is PdfPageBreak }) return emptyList()
        return pictures.takeIf { group ->
            group.count { it.anchor == PdfBoxAnchor.PARAGRAPH } <= 1 &&
                group.map { it.drawingOrder }.distinct().size == group.size &&
                group.all { image ->
                    !image.cellRelative && image.wrap == PdfImageWrap.NONE && image.link == null && image.drawingOrder != null &&
                        image.distances == PdfMargins(0f, 0f, 0f, 0f)
                }
        }.orEmpty()
    }

    fun placeFixedColumnPicture(image: PdfAnchoredImage, page: PdfPage, paragraphTop: Float): PositionedImage {
        val top = if (image.anchor == PdfBoxAnchor.PAGE) image.top else paragraphTop + image.top
        if (image.left + image.image.width > page.width + .001f || top + image.image.height > page.height + .001f)
            fail(PdfFailureCode.CONTENT_OVERFLOW, "Anchored image exceeds the physical page")
        if (top < -.001f) return clipAnchoredPicture(image, image.left, top, page, foreground = true, pageY = false)
            ?: fail(PdfFailureCode.CONTENT_OVERFLOW, "Anchored image exceeds the physical page")
        return PositionedImage(image.image, image.left, top, foreground = true, drawingOrder = image.drawingOrder)
    }

    fun paragraph(p: PdfParagraph, page: PdfPage, pages: MutableList<MutableList<PositionedElement>>, initialTop: Float,
                  previousAfter: Float, exclusions: MutableMap<Int, MutableList<Exclusion>>, measurer: TextMeasurer, budget: Int,
                  sideFrames: List<PdfTextBox>, pageGeometry: ((Int) -> PdfPage)? = null,
                  sideTables: Map<Int, List<SideTable>> = emptyMap(), fixedFrame: PdfTextBox? = null,
                  backdropOrnaments: List<PdfTextBox> = emptyList()): Float {
        val pictureOwner = sideFrames.isNotEmpty() && singlePictureOwner(p)
        val hasTabs = p.runs.any { it is PdfTab }
        val mayUseFullWidthTabs = hasTabs && p.runs.all { it is PdfTextRun || it is PdfTab && it.navigation == null }
        val unprintedCenteredLine = p.format.alignment == PdfAlignment.CENTER && p.format.leftIndent == 0f &&
            p.format.rightIndent == 0f && p.format.firstLineIndent == 0f && p.listLabel == null &&
            p.endDestinations.isEmpty() && p.runs.all {
                it is PdfTextRun && it.text.all { char -> char == ' ' } && it.navigation == null && it.semantics == null &&
                    !it.style.underline && !it.style.strikethrough && it.style.background == null && it.style.runBorder == null
            }
        val restriction = when {
            p.format.keepWithNext -> "Keep with next beside a floating image is not qualified"
            p.format.keepLines -> "Keep lines together beside a floating image is not qualified"
            p.format.textDirection == PdfTextDirection.RIGHT_TO_LEFT && !unprintedCenteredLine ->
                "Right-to-left text beside a floating image is not qualified"
            else -> when (p.runs.firstOrNull { it !is PdfTextRun && !(it is PdfTab && mayUseFullWidthTabs) }) {
                is PdfTab -> "Tabs beside a floating image are not qualified"
                is PdfLineBreak, is PdfPageBreak -> "Explicit breaks beside a floating image are not qualified"
                is PdfImageRun -> if (pictureOwner) null else "Inline drawings beside a floating image are not qualified"
                is PdfInlineVector -> "Inline drawings beside a floating image are not qualified"
                is PdfNoteCall, is PdfNoteLabel -> "Note calls or labels beside a floating image are not qualified"
                is PdfPageField, is PdfReferenceField, is PdfSequenceField -> "Field results beside a floating image are not qualified"
                is PdfTextRun, null -> null
            }
        }
        if (restriction != null) fail(PdfFailureCode.UNSUPPORTED_TEXT, restriction)
        if (p.borders != null && p.borders != PdfParagraphBorders() || p.lines.isNotEmpty())
            fail(PdfFailureCode.UNSUPPORTED_TEXT, "Paragraph borders and lines beside floating images are not qualified")
        if (p.background != null && pictureOwner)
            fail(PdfFailureCode.UNSUPPORTED_TEXT, "Paragraph backgrounds on inline picture hosts beside floating images are not qualified")
        val clean = p.copy(spaceBefore = 0f, spaceAfter = 0f, anchoredImages = emptyList(), borders = null, lines = emptyList())
        val width = page.width - page.margins.left - page.margins.right
        val base = FlowLayouter.paragraph(clean, width, measurer)
        val height = base.lineHeight
        if (base.heights.any { it != height })
            fail(PdfFailureCode.UNSUPPORTED_TEXT, "Variable natural line boxes beside floating images are not qualified")
        val before = ParagraphSpacing.before(p, previousAfter, initialTop <= page.margins.top + .001f, p.format.pageBreakBefore)
        var start = initialTop + before
        var anchorPage = pages.lastIndex
        val minimumLines = minOf(base.lines.size, if (p.format.widowControl) 2 else 1)
        val paragraphImages = p.anchoredImages.filter { it.anchor == PdfBoxAnchor.PARAGRAPH }
        val minimumTextHeight = height * minimumLines
        val clearAbovePicture = p.anchoredImages.size == 1 && sideFrames.isEmpty() && sideTables[anchorPage].isNullOrEmpty() &&
            exclusions[anchorPage].orEmpty().none { it.bottom > start + .001f }
        val emptyForegroundOwner = paragraphImages.size == 1 && clearAbovePicture && fixedFrame == null &&
            backdropOrnaments.isEmpty() && FlowLayouter.unprintedBandAnchor(p)
        // A picture sharing a vertical label's anchor uses the same origin before paragraph spacing.
        fun beforeSpacing(image: PdfAnchoredImage) = fixedFrame?.anchor == PdfBoxAnchor.PARAGRAPH || image.anchorBeforeParagraphSpacing

        fun required(paragraphTop: Float, leadingSpace: Float, pageHeight: Float): Float {
            val imageSpace = paragraphImages.maxOfOrNull { image ->
                val top = image.top - if (beforeSpacing(image)) leadingSpace else 0f
                // A fixed foreground ornament on an empty line can also paint outside the body area.
                val layer = image.drawingOrder?.layer
                if (image.wrap == PdfImageWrap.NONE && image.link == null &&
                    (layer == PdfDrawingLayer.BACKGROUND || emptyForegroundOwner && layer == PdfDrawingLayer.FOREGROUND) &&
                    paragraphTop + top + image.image.height <= pageHeight + .001f) return@maxOfOrNull 0f
                // Text can satisfy the initial line requirement above a low picture.
                val textFitsAbove = clearAbovePicture && top - image.distances.top >= minimumTextHeight - .001f
                val textAfterImage = image.wrap == PdfImageWrap.TOP_BOTTOM && !textFitsAbove
                top + image.image.height + image.distances.bottom + if (textAfterImage) minimumTextHeight else 0f
            }
            return maxOf(minimumTextHeight, imageSpace ?: 0f)
        }
        var frameOrigin = initialTop
        val fittedFrames = sideFrames.map { frame ->
            frame.takeIf { it.autoFit == PdfTextBoxAutoFit.HEIGHT }?.let { BoxLayouter.layout(it, page, page.margins.top, measurer) }
        }
        val frameExtent = sideFrames.withIndex().filter { it.value.anchor == PdfBoxAnchor.PARAGRAPH }.maxOfOrNull { (index, frame) ->
            frame.top + (fittedFrames[index]?.box?.height ?: frame.height) + frame.wrapPadding.bottom
        } ?: 0f
        fun geometry(index: Int): PdfPage {
            FlowLayouter.checkPageBudget(index, budget)
            return pageGeometry?.invoke(index) ?: page
        }

        val initialBottom = page.height - page.margins.bottom
        if (pageGeometry == null) {
            val capacity = initialBottom - page.margins.top
            if (required(page.margins.top, 0f, page.height) > capacity + .001f)
                fail(PdfFailureCode.CONTENT_OVERFLOW, "Anchored image and paragraph cannot fit a fresh page")
            if (frameExtent > capacity + .001f) fail(PdfFailureCode.CONTENT_OVERFLOW,
                "Side-wrapped text frame exceeds a fresh body area; required=$frameExtent pt; available=$capacity pt")
        }
        var anchorGeometry = page
        if (start + required(start, start - frameOrigin, page.height) > initialBottom + .001f || frameOrigin + frameExtent > initialBottom + .001f) {
            anchorPage++
            anchorGeometry = geometry(anchorPage)
            start = anchorGeometry.margins.top
            frameOrigin = start
        }
        val bottom = anchorGeometry.height - anchorGeometry.margins.bottom
        if (start + required(start, start - frameOrigin, anchorGeometry.height) > bottom + .001f)
            fail(PdfFailureCode.CONTENT_OVERFLOW, "Anchored image and paragraph cannot fit a fresh page")
        if (frameOrigin + frameExtent > bottom + .001f)
            fail(PdfFailureCode.CONTENT_OVERFLOW, "Side-wrapped text frame exceeds the available body area; " +
                "required=$frameExtent pt; available=${bottom - frameOrigin} pt")
        val placements = p.anchoredImages.map { anchor ->
            val startsInTopMargin = anchor.anchor == PdfBoxAnchor.PARAGRAPH && anchor.wrap == PdfImageWrap.BOTH &&
                anchor.top < 0f && frameOrigin <= anchorGeometry.margins.top + .001f && sideFrames.isEmpty()
            // Word uses the body edge as the anchor origin for this top-margin picture,
            // before applying any leading space to the paragraph's text.
            val y = anchor.top + when {
                anchor.anchor != PdfBoxAnchor.PARAGRAPH -> 0f
                beforeSpacing(anchor) || startsInTopMargin -> frameOrigin
                else -> start
            }
            val outside = anchor.left < -.001f || anchor.left + anchor.image.width > page.width + .001f ||
                y < -.001f || y + anchor.image.height > page.height + .001f
            val position = if (outside) {
                val canClip = y < -.001f && anchor.left >= 0f && anchor.left + anchor.image.width <= page.width + .001f &&
                    anchor.anchor == PdfBoxAnchor.PARAGRAPH && anchor.wrap == PdfImageWrap.NONE &&
                    anchor.drawingOrder != null && anchor.link == null
                if (!canClip) fail(PdfFailureCode.CONTENT_OVERFLOW, "Anchored image exceeds the physical page")
                clipAnchoredPicture(anchor, anchor.left, y, page, foreground = true, pageY = false)
                    ?: fail(PdfFailureCode.CONTENT_OVERFLOW, "Anchored image exceeds the physical page")
            } else PositionedImage(anchor.image, anchor.left, y, foreground = true, drawingOrder = anchor.drawingOrder,
                link = anchor.link, outline = anchor.outline, permitsFixedOverlap = anchor.wrap == PdfImageWrap.NONE && anchor.link == null &&
                    (anchor.drawingOrder?.stackingOrder ?: 0L) > 0L)
            val insets = anchor.wrapInsets
            val polygon = anchor.wrapContour?.points?.map { point ->
                (anchor.left + point.x * anchor.image.width) to (y + point.y * anchor.image.height)
            }
            val savedWrapTop = (polygon?.minOf { it.second } ?: (y + (insets?.top ?: 0f))) - anchor.distances.top
            // A picture anchored to the first body line can paint over the top margin without
            // reserving space above the first line. The same offset partway down a page is ambiguous.
            val wrapsFromTopMargin = startsInTopMargin && y >= 0f && y + anchor.image.height > start
            val wrapTop = if (wrapsFromTopMargin) maxOf(savedWrapTop, start) else savedWrapTop
            val exclusion = Exclusion((polygon?.minOf { it.first } ?: (anchor.left + (insets?.left ?: 0f))) - anchor.distances.left,
                wrapTop,
                (polygon?.maxOf { it.first } ?: (anchor.left + anchor.image.width - (insets?.right ?: 0f))) + anchor.distances.right,
                (polygon?.maxOf { it.second } ?: (y + anchor.image.height - (insets?.bottom ?: 0f))) + anchor.distances.bottom, anchor.wrap,
                polygon, anchor.distances.takeIf { polygon != null })
            if (anchor.wrap != PdfImageWrap.NONE) {
                // A fixed square-wrap picture can start in its owner's leading paragraph spacing.
                // Earlier body lines have already been placed and their layout remains fixed.
                val earliestTop = if (anchor.anchor == PdfBoxAnchor.PAGE && anchor.wrap == PdfImageWrap.BOTH) frameOrigin else start
                if (exclusion.top < earliestTop - .001f)
                    fail(PdfFailureCode.CONTENT_OVERFLOW,
                        "Wrapped image extends above its anchor paragraph; required=${start - exclusion.top} pt; available=${start - earliestTop} pt")
                if (exclusion.bottom > bottom + .001f)
                    fail(PdfFailureCode.CONTENT_OVERFLOW,
                        "Wrapped image exceeds the bottom of the body area; required=${exclusion.bottom - start} pt; available=${bottom - start} pt")
                if (anchor.wrapLimitedToEmptyHost) {
                    val paintsText = p.runs.any { run -> run !is PdfTextRun || run.text.isNotBlank() ||
                        run.style.background != null || run.style.runBorder != null || run.style.strikethrough || run.style.underline }
                    if (p.listLabel != null || paintsText || base.lines.size != 1 || exclusion.bottom > start + height + .001f)
                        fail(PdfFailureCode.UNSUPPORTED_TEXT, "A shaped picture contour reaches outside the empty anchor line")
                }
            }
            position to exclusion
        }
        val existing = pages.getOrNull(anchorPage).orEmpty()
        val preceding = existing.filterIsInstance<PositionedImage>().filter { it.foreground }.toMutableList()
        val precedingFrames = existing.filterIsInstance<PositionedBox>().filter { it.box.wrap == PdfBoxWrap.BOTH }.toMutableList()
        val tables = sideTables[anchorPage].orEmpty()
        for ((image, _) in placements) {
            if (preceding.any { other ->
                    val order = image.drawingOrder
                    val otherOrder = other.drawingOrder
                    val fixedOrder = image.permitsFixedOverlap && other.permitsFixedOverlap && order != null && otherOrder != null &&
                        (order.layer != otherOrder.layer || order.stackingOrder != otherOrder.stackingOrder)
                    !fixedOrder && image.x < other.x + other.image.width - .001f && image.x + image.image.width > other.x + .001f &&
                        image.top < other.top + other.image.height - .001f && image.top + image.image.height > other.top + .001f
                })
                fail(PdfFailureCode.UNSUPPORTED_TEXT, "Overlapping floating image layers are not qualified")
            if (precedingFrames.any { image.paintBounds().overlaps(it.paintBounds()) })
                fail(PdfFailureCode.UNSUPPORTED_TEXT, "A side-wrapped frame overlaps a floating object")
            preceding += image
        }
        val frames = sideFrames.mapIndexed { index, box ->
            val fitted = fittedFrames[index]
            if (fitted != null && anchorGeometry == page && frameOrigin == page.margins.top) fitted
            else BoxLayouter.layout(box, anchorGeometry, frameOrigin, measurer)
        }
        val coverBackdrop = if (anchorPage == 0 &&
            coverTitleBackdrop(p, sideFrames.singleOrNull(), anchorGeometry, frameOrigin) != null)
            placements.single().first else null
        val fixedArtwork = fixedFrame?.let { BoxLayouter.layout(it, anchorGeometry, frameOrigin, measurer) }
        val ornaments = backdropOrnaments.map { BoxLayouter.layout(it, anchorGeometry, frameOrigin, measurer) }
        val frameExclusions = frames.map {
            val bounds = it.paintBounds()
            if (preceding.any { image -> image !== coverBackdrop && bounds.overlaps(image.paintBounds()) } || precedingFrames.any { previous ->
                    bounds.overlaps(previous.paintBounds()) && !separatedTransparentFrameText(previous, it, measurer)
                })
                fail(PdfFailureCode.UNSUPPORTED_TEXT, "A side-wrapped frame overlaps a floating object")
            if (tables.any { bounds.overlaps(it.bounds) })
                fail(PdfFailureCode.UNSUPPORTED_TEXT, "A side-wrapped frame overlaps a floating table")
            precedingFrames += it
            val box = it.box
            val padding = box.wrapPadding
            val insets = box.wrapInsets
            val area = Exclusion(it.x + box.width * (insets?.left ?: 0f) - padding.left,
                it.top + box.height * (insets?.top ?: 0f) - padding.top,
                it.x + box.width * (1f - (insets?.right ?: 0f)) + padding.right,
                it.top + box.height * (1f - (insets?.bottom ?: 0f)) + padding.bottom, PdfImageWrap.BOTH)
            // A small saved top clearance can begin above the anchor without moving previously placed text.
            val precedingClearance = frameOrigin - area.top
            val usable = if (precedingClearance > .001f) {
                val touchesPreviousText = existing.filterIsInstance<PositionedText>().any { text ->
                    val ink = measurer.ink(text.text, text.style)
                    text.x + ink.inkRight > area.left + .001f && text.x + ink.inkLeft < area.right - .001f &&
                        text.baseline + ink.descent > area.top + .001f
                }
                if (box.anchor != PdfBoxAnchor.PARAGRAPH || it.top < frameOrigin - .001f ||
                    precedingClearance > 1.001f || touchesPreviousText)
                    fail(PdfFailureCode.CONTENT_OVERFLOW, "Side-wrapped text frame extends above its anchor paragraph; " +
                        "required=$precedingClearance pt; available=0.0 pt")
                area.copy(top = frameOrigin)
            } else area
            if (usable.bottom > bottom + .001f)
                fail(PdfFailureCode.CONTENT_OVERFLOW, "Side-wrapped text frame exceeds the bottom of the body area; " +
                    "required=${usable.bottom - frameOrigin} pt; available=${bottom - frameOrigin} pt")
            usable
        }
        val newExclusions = placements.map { it.second }.filter { it.wrap != PdfImageWrap.NONE } + frameExclusions
        val local = exclusions.mapValues { it.value.toMutableList() }.toMutableMap()
        local.getOrPut(anchorPage) { mutableListOf() }.addAll(tables.map(SideTable::exclusion) + newExclusions)
        fun placeAnchors(finalPage: Int) {
            while (pages.lastIndex < finalPage) pages += mutableListOf<PositionedElement>()
            pages[anchorPage].addAll(placements.map { it.first })
            pages[anchorPage].addAll(frames)
            if (fixedArtwork != null) pages[anchorPage] += fixedArtwork
            pages[anchorPage].addAll(ornaments)
            exclusions.getOrPut(anchorPage) { mutableListOf() }.addAll(newExclusions)
        }
        if (pictureOwner) {
            val picture = FlowLayouter.translate(base.lines.single().single(), page.margins.left, start) as PositionedImage
            val bounds = picture.clip?.let(picture.paintBounds()::intersect) ?: picture.paintBounds()
            if (local.getValue(anchorPage).any { bounds.overlaps(RectangleClip(it.left, it.top, it.right, it.bottom)) })
                fail(PdfFailureCode.UNSUPPORTED_TEXT, "An inline picture must clear its owning paragraph's side frames")
            placeAnchors(anchorPage)
            pages[anchorPage] += picture
            return start + height + p.spaceAfter
        }
        val canSkipNarrowRegion = p.listLabel == null && !mayUseFullWidthTabs &&
            p.runs.any { it is PdfTextRun && it.text.isNotBlank() }
        val forced = mutableSetOf<Int>()
        var slots = mutableListOf<Slot>()

        fun slot(index: Int): Slot {
            while (slots.size <= index) {
                PageLayouter.checkCancellation()
                if (slots.size >= 100_001) fail(PdfFailureCode.RESOURCE_LIMIT, "Wrapped line budget exceeded")
                var number = slots.lastOrNull()?.page ?: anchorPage
                var y = slots.lastOrNull()?.let { it.top + height } ?: start
                if (slots.size in forced) { number++; y = geometry(number).margins.top }
                while (true) {
                    PageLayouter.checkCancellation()
                    val geometry = geometry(number)
                    if (y + height > geometry.height - geometry.margins.bottom + .001f) {
                        if (y == geometry.margins.top) fail(PdfFailureCode.CONTENT_OVERFLOW, "Wrapped line cannot fit a fresh page")
                        number++
                        y = geometry(number).margins.top
                        continue
                    }
                    val active = local[number].orEmpty().filter { y < it.bottom - .001f && y + height > it.top + .001f }
                    var regions = listOf(page.margins.left to page.width - page.margins.right)
                    for (area in active) {
                        val (obstructionLeft, obstructionRight) = area.horizontalAt(y, y + height)
                        regions = regions.flatMap { (left, right) -> when (area.wrap) {
                            PdfImageWrap.TOP_BOTTOM -> emptyList()
                            PdfImageWrap.LEFT -> listOf(left to minOf(right, obstructionLeft))
                            PdfImageWrap.RIGHT -> listOf(maxOf(left, obstructionRight) to right)
                            PdfImageWrap.LARGEST -> listOf(if (obstructionLeft - left > right - obstructionRight)
                                left to minOf(right, obstructionLeft) else maxOf(left, obstructionRight) to right)
                            PdfImageWrap.BOTH -> listOf(left to minOf(right, obstructionLeft), maxOf(left, obstructionRight) to right)
                            PdfImageWrap.NONE -> listOf(left to right)
                        } }.filter { (left, right) -> right > left + .001f }
                    }
                    val usable = regions.filter { (left, right) ->
                        val usableLeft = maxOf(left, page.margins.left + p.format.leftIndent + maxOf(0f, p.format.firstLineIndent))
                        val usableRight = minOf(right, page.width - page.margins.right - p.format.rightIndent)
                        // Word treats a narrow sliver left by a floating object as closed, even for a short glyph.
                        val narrowed = left > page.margins.left + .001f || right < page.width - page.margins.right - .001f
                        val minimum = if (narrowed && canSkipNarrowRegion) 4f else .001f
                        usableRight - usableLeft > minimum + .001f
                    }
                    if (usable.isNotEmpty()) {
                        slots.addAll(usable.mapIndexed { index, (left, right) ->
                            Slot(number, y, ParagraphLineArea(left - page.margins.left, right - left, index > 0))
                        })
                        break
                    }
                    if (active.isEmpty()) fail(PdfFailureCode.CONTENT_OVERFLOW, "No usable wrapped line area")
                    val nextEnd = active.minOf { it.bottom }
                    y = if (active.any { it.polygon != null }) minOf(y + height, nextEnd) else nextEnd
                }
            }
            return slots[index]
        }

        var measured: FlowLayouter.MeasuredParagraph? = null
        for (attempt in 0 until 64) {
            slots = mutableListOf()
            val candidate = if (mayUseFullWidthTabs) {
                // Tabs retain ordinary paragraph coordinates when no printed line loses horizontal space.
                val indices = base.lines.indices.toList()
                if (indices.any { index -> slot(index).area.let { it.left != 0f || it.width < width - .001f || it.continuesLine } })
                    fail(PdfFailureCode.UNSUPPORTED_TEXT, "Tab stops in a narrowed line beside a floating image are not qualified")
                base.copy(regionIndices = indices)
            } else FlowLayouter.paragraph(clean, width, measurer) { index -> slot(index).area }
            if (candidate.heights.any { it != height })
                fail(PdfFailureCode.UNSUPPORTED_TEXT, "Variable natural line boxes beside floating images are not qualified")
            val regions = requireNotNull(candidate.regionIndices)
            val used = regions.map(::slot)
            val groups = used.withIndex().groupBy { it.value.page }.values.toList()
            val single = if (p.format.widowControl && groups.size > 1) groups.indexOfFirst { group -> group.map { it.value.top }.distinct().size == 1 } else -1
            if (single < 0) { measured = candidate; break }
            val index = if (single == groups.lastIndex) {
                val previous = groups[single - 1]
                previous.first { it.value.top == previous.last().value.top }.index
            } else groups[single].first().index
            if (index == 0 && p.anchoredImages.isNotEmpty()) fail(PdfFailureCode.CONTENT_OVERFLOW, "Image anchor cannot preserve the paragraph widow boundary")
            if (!forced.add(regions[index])) fail(PdfFailureCode.CONTENT_OVERFLOW, "Wrapped paragraph cannot preserve widow control")
        }
        val result = measured ?: fail(PdfFailureCode.CONTENT_OVERFLOW, "Wrapped paragraph layout did not converge")
        val used = requireNotNull(result.regionIndices).map(::slot)
        val finalPage = maxOf(anchorPage, used.lastOrNull()?.page ?: anchorPage)
        placeAnchors(finalPage)
        result.lines.forEachIndexed { index, line ->
            val target = used[index]
            pages[target.page].addAll(line.map { element ->
                when (element) {
                    is PositionedRectangle -> {
                        // Paragraph shading follows the printable region, including Word's normal 1.5 pt edge.
                        val left = maxOf(element.x, target.area.left - ParagraphLines.shadingEdge)
                        val right = minOf(element.x + element.width, target.area.left + target.area.width + ParagraphLines.shadingEdge)
                        FlowLayouter.translate(element.copy(x = left, width = right - left), page.margins.left, target.top)
                    }
                    is PositionedText, is PositionedDestination -> FlowLayouter.translate(element, page.margins.left, target.top)
                    else -> fail(PdfFailureCode.UNSUPPORTED_TEXT, "Unexpected object in wrapped text")
                }
            })
        }
        return (used.lastOrNull()?.let { it.top + height } ?: start) + p.spaceAfter
    }

    private fun PositionedImage.paintBounds(): RectangleClip {
        val stroke = outline?.width ?: 0f
        return RectangleClip(x - stroke, top - stroke, x + image.width + stroke, top + image.height + stroke)
    }

    private fun separatedTransparentFrameText(first: PositionedBox, second: PositionedBox, measurer: TextMeasurer): Boolean {
        fun PositionedBox.isTransparentFixedFrame(): Boolean =
            box.anchor == PdfBoxAnchor.PAGE && box.autoFit == null && box.rotation == 0f &&
                box.fill == null && box.border == null && box.backgroundPath == null && box.drawingOrder != null

        fun PositionedBox.textExtent(): ClosedFloatingPointRange<Float>? {
            var start = Float.POSITIVE_INFINITY
            var end = Float.NEGATIVE_INFINITY
            for (element in elements.drop(1)) {
                if (element is PositionedDestination) continue
                if (element !is PositionedText || element.decoration || element.background != null ||
                    element.runBorderBox != null || element.style.underline || element.style.strikethrough ||
                    element.style.syntheticBold) return null
                if (element.text.isBlank()) continue
                val ink = measurer.ink(element.text, element.style)
                start = minOf(start, top + element.baseline - ink.ascent)
                end = maxOf(end, top + element.baseline + ink.descent)
            }
            return (start..end).takeUnless { it.isEmpty() }
        }

        if (!first.isTransparentFixedFrame() || !second.isTransparentFixedFrame()) return false
        val firstInk = first.textExtent() ?: return false
        val secondInk = second.textExtent() ?: return false
        // Both frames still exclude body flow through their full declared wrap contours.
        return firstInk.endInclusive <= secondInk.start || secondInk.endInclusive <= firstInk.start
    }

    private fun PositionedBox.paintBounds(): RectangleClip {
        val stroke = (box.border?.width ?: 0f) / 2f
        return RectangleClip(x - stroke, top - stroke, x + box.width + stroke, top + maxOf(box.height, contentHeight) + stroke)
    }

    private fun RectangleClip.overlaps(other: RectangleClip): Boolean = intersect(other).let {
        it.right - it.left > .001f && it.bottom - it.top > .001f
    }

    private fun fail(code: PdfFailureCode, message: String): Nothing = throw PdfRenderException(code, message)

}
