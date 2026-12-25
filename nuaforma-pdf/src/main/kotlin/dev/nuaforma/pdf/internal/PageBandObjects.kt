package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Floating page-band objects keep physical coordinates independently of the band's text origin. */
internal object PageBandObjects {
    data class CellPicture(val picture: PdfAnchoredImage, val left: Float, val top: Float)

    fun place(images: List<Pair<PdfAnchoredImage, Float>>, boxes: List<Pair<PdfTextBox, Float>>,
              origin: Float, page: PdfPage, measurer: TextMeasurer, foreground: Boolean = false,
              header: Boolean = false, cellPictures: List<CellPicture> = emptyList()): List<PositionedElement> {
        val result = mutableListOf<PositionedElement>()
        for ((image, paragraphTop) in images) {
            PageLayouter.checkCancellation()
            if (image.wrap != PdfImageWrap.NONE) unsupported("Wrapped floating images in page bands are not qualified")
            val top = image.top + if (image.anchor == PdfBoxAnchor.PARAGRAPH) origin + paragraphTop else 0f
            val outside = image.left < 0f || image.left + image.image.width > page.width + .001f ||
                top < -.001f || top + image.image.height > page.height + .001f
            val picture = if (outside) {
                if (image.anchor != PdfBoxAnchor.PARAGRAPH || image.link != null || image.drawingOrder == null) overflow()
                clipAnchoredPicture(image, image.left, top, page, foreground, pageY = true) ?: overflow()
            } else PositionedImage(image.image, image.left, top, foreground = foreground, pageY = true,
                drawingOrder = image.drawingOrder, link = image.link, outline = image.outline)
            result += picture
        }
        for ((anchor, baseLeft, baseTop) in cellPictures) {
            PageLayouter.checkCancellation()
            result += (clipAnchoredPicture(anchor, baseLeft + anchor.left, origin + baseTop + anchor.top, page,
                foreground = false, pageY = true) ?: overflow())
        }
        val backdrop = if (header) boxes.singleOrNull { (box, paragraphTop) ->
            paragraphTop == 0f && isHeaderBackdrop(box, origin, page)
        } else null
        for (entry in boxes) {
            val (box, paragraphTop) = entry
            PageLayouter.checkCancellation()
            if (box.wrap != PdfBoxWrap.NONE) unsupported("Wrapped text frames in page bands are not qualified")
            result += if (entry === backdrop) paintHeaderBackdrop(box, origin, page)
                else BoxLayouter.layout(box, page, origin + paragraphTop, measurer, pageBand = true).copy(pageY = true)
        }
        // In Word a full-page header picture stays within its story's stack, underneath body content.
        val cover = if (header && boxes.isEmpty() && images.all { (image, _) ->
            image.anchor == PdfBoxAnchor.PAGE && image.drawingOrder != null
        } && cellPictures.all { it.picture.drawingOrder != null }) result.filterIsInstance<PositionedImage>().singleOrNull { pageCover(it, page) } else null
        val bounds = result.map(::bounds)
        for (index in bounds.indices) for (other in 0 until index) {
            val a = bounds[index]; val b = bounds[other]
            if (cover != null && (result[index] === cover || result[other] === cover) ||
                (result[index] as? PositionedBox)?.headerBackdrop == true ||
                (result[other] as? PositionedBox)?.headerBackdrop == true) continue
            if (a[0] < b[2] - .001f && a[2] > b[0] + .001f && a[1] < b[3] - .001f && a[3] > b[1] + .001f) {
                val supported = if (header) explicitHeaderStack(result[index], result[other])
                    else explicitFooterArtworkStack(result[index], result[other])
                if (!supported) unsupported("Overlapping floating page-band objects are not qualified")
            }
        }
        return if (cover == null) result else result.map { (it as PositionedImage).copy(headerUnderlay = true) }
    }

    private fun explicitHeaderStack(first: PositionedElement, second: PositionedElement): Boolean {
        fun order(element: PositionedElement) = when (element) {
            is PositionedImage -> element.drawingOrder.takeIf { element.link == null }
            is PositionedBox -> element.box.drawingOrder
            else -> null
        }
        val a = order(first) ?: return false
        val b = order(second) ?: return false
        return a.layer != b.layer || a.stackingOrder != b.stackingOrder ||
            a.tieBreak == b.tieBreak && a.groupMemberOrder != null && b.groupMemberOrder != null &&
            a.groupMemberOrder != b.groupMemberOrder
    }

    private fun explicitFooterArtworkStack(first: PositionedElement, second: PositionedElement): Boolean {
        if (first is PositionedImage && second is PositionedImage) {
            val a = first.drawingOrder ?: return false
            val b = second.drawingOrder ?: return false
            // Children of a saved picture group share its layer and stack position.
            return first.link == null && second.link == null && a.layer == b.layer &&
                a.stackingOrder == b.stackingOrder && a.tieBreak != b.tieBreak
        }
        val firstBox = first as? PositionedBox ?: return false
        val secondBox = second as? PositionedBox ?: return false
        val (artwork, label) = if (firstBox.box.backgroundPath != null) firstBox to secondBox else secondBox to firstBox
        val below = artwork.box.drawingOrder ?: return false
        val above = label.box.drawingOrder ?: return false
        if (artwork.box.backgroundPath == null || label.box.fill != null || label.box.border != null ||
            artwork.box.anchor != PdfBoxAnchor.PAGE || label.box.anchor != PdfBoxAnchor.PAGE ||
            label.box.rotation != 0f || label.box.autoFit != null ||
            below.layer != PdfDrawingLayer.BACKGROUND || above.layer != below.layer || above.stackingOrder <= below.stackingOrder)
            return false
        val outer = bounds(artwork)
        val inner = bounds(label)
        return inner[0] >= outer[0] - .001f && inner[1] >= outer[1] - .001f &&
            inner[2] <= outer[2] + .001f && inner[3] <= outer[3] + .001f
    }

    /** A saved full-page-width, horizontal-rule table may print beyond the paper, as Word does. */
    fun extendsToPhysicalRight(source: PdfTable, measured: PdfTable, left: Float, pageWidth: Float): Boolean {
        val extension = left + measured.columnWidths.sum() - pageWidth
        if (extension <= .01f || extension > 24f || left !in 0f..2f || source.leftIndent >= 0f ||
            source.widthPolicy != PdfTableWidthPolicy.FIXED || source.alignment != PdfTableAlignment.LEFT ||
            source.rightOverflow <= 0f || source.rows.size != 1 || source.border != null) return false
        return source.rows.single().cells.all { cell ->
            cell.columnSpan == 1 && cell.rowSpan == 1 &&
                cell.borders?.let { it.left == null && it.right == null } != false &&
                cell.printableBlocks.all { it is PdfParagraph && it.background == null && it.lines.isEmpty() &&
                    it.borders == null && it.endDestinations.isEmpty() &&
                    it.runs.all { run -> when (run) {
                        is PdfTextRun -> run.navigation?.link == null && run.style.background == null
                        is PdfTab -> run.navigation == null
                        is PdfLineBreak, is PdfPageField -> true
                        else -> false
                    } }
                }
        }
    }

    // Preserve the table grid and text alignment. The page crop handles text, while the
    // border renderer receives only visible portions of the rules and background fills.
    fun clipHorizontalTablePaint(elements: List<PositionedElement>, width: Float): List<PositionedElement> =
        elements.mapNotNull { element ->
            when (element) {
                is PositionedRectangle -> minOf(element.width, width - element.x).takeIf { it > .001f }
                    ?.let { element.copy(width = it) }
                is PositionedTableBorder -> if (element.horizontal) minOf(element.length, width - element.x)
                    .takeIf { it > .001f }?.let { element.copy(length = it) } else element
                is PositionedText -> {
                    if (element.navigation?.destinations?.isNotEmpty() == true && (element.x < 0f || element.x >= width))
                        throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW,
                            "Page-band bookmark falls outside the physical page; required=${element.x} pt; available=$width pt")
                    element
                }
                else -> element
            }
        }

    fun occupied(band: PdfPageBand, footer: Boolean, page: PdfPage, content: Pair<List<PositionedElement>, Float>): Float {
        var required = band.offset + content.second
        for (element in content.first) {
            if (element is PositionedImage && element.headerUnderlay && pageCover(element, page) ||
                element is PositionedBox && element.headerBackdrop) continue
            if (element is PositionedImage && element.pageY || element is PositionedBox && element.pageY) {
                val bounds = bounds(element)
                required = maxOf(required, if (footer) page.height - bounds[1] else bounds[3])
            }
        }
        return required
    }

    fun isHeaderBackdrop(box: PdfTextBox, headerOrigin: Float, page: PdfPage): Boolean {
        val top = headerOrigin + box.top
        val bottom = top + box.height
        return box.anchor == PdfBoxAnchor.PARAGRAPH && box.drawingOrder?.layer == PdfDrawingLayer.BACKGROUND &&
            box.wrap == PdfBoxWrap.NONE && box.rotation == 0f && box.autoFit == null && box.border == null && box.cornerRadius == 0f &&
            box.fill != null && box.backgroundPath == null && (box.semantics == null || box.semantics.role == PdfSemanticRole.FRAME &&
                box.semantics.parentId == null) && box.left in -72f..0f && top in -1f..0f &&
            box.left + box.width in (page.width - .001f)..(page.width + 72f) && bottom in 1f..(page.height / 4f) &&
            box.paragraphs.all { p -> p.background == null && p.borders == null && p.anchoredImages.isEmpty() &&
                p.lines.isEmpty() && p.endDestinations.isEmpty() && p.contents == null && p.listLabel == null &&
                p.runs.all { it is PdfTextRun && it.text.isBlank() && it.navigation == null &&
                    !it.style.underline && !it.style.strikethrough && it.style.background == null }
            }
    }

    private fun paintHeaderBackdrop(box: PdfTextBox, origin: Float, page: PdfPage): PositionedBox {
        val height = origin + box.top + box.height
        val clipped = PdfTextBox(0f, 0f, page.width, height, box.paragraphs, PdfBoxAnchor.PAGE, padding = PdfMargins(0f, 0f, 0f, 0f), fill = box.fill)
            .withDrawingOrder(box.drawingOrder)
        return PositionedBox(clipped, 0f, 0f, listOf(PositionedRectangle(0f, 0f, page.width, height, box.fill, null)),
            pageY = true, headerBackdrop = true)
    }

    private fun pageCover(image: PositionedImage, page: PdfPage): Boolean =
        image.link == null && image.x <= 2f && image.top <= 2f &&
            image.x + image.image.width >= page.width - 2f && image.top + image.image.height >= page.height - 2f

    private fun bounds(element: PositionedElement): FloatArray = when (element) {
        is PositionedImage -> floatArrayOf(element.x, element.top, element.x + element.image.width, element.top + element.image.height)
        is PositionedBox -> {
            val angle = Math.toRadians(element.box.rotation.toDouble())
            val dx = ((abs(cos(angle)) * element.box.width + abs(sin(angle)) * element.box.height) / 2).toFloat()
            val dy = ((abs(sin(angle)) * element.box.width + abs(cos(angle)) * element.box.height) / 2).toFloat()
            val stroke = (element.box.border?.width ?: 0f) / 2
            val x = element.x + element.box.width / 2; val y = element.top + element.box.height / 2
            val boxBottom = y + dy + stroke
            val printedBottom = if (element.contentHeight > element.box.height)
                maxOf(boxBottom, element.top + element.contentHeight) else boxBottom
            floatArrayOf(x - dx - stroke, y - dy - stroke, x + dx + stroke, printedBottom)
        }
        else -> error("Not a floating page-band object")
    }

    private fun unsupported(message: String): Nothing = throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, message)

    private fun overflow(): Nothing = throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW, "Floating page-band object exceeds the physical page")

}
