package dev.nuaforma.pdf

import java.util.Collections
import dev.nuaforma.pdf.internal.placements
import dev.nuaforma.pdf.internal.OpaqueJfif

/** Bounded document model. Parsers and source-format semantics belong to format adapters. */
class PdfDocument @JvmOverloads constructor(pageSequences: List<PdfPageSequence>, val maxPages: Int = 32, referenceTargets: List<PdfReferenceTarget> = emptyList(), notes: List<PdfNote> = emptyList()) {
    val notes: List<PdfNote> = Collections.unmodifiableList(ArrayList(notes))
    val referenceTargets: List<PdfReferenceTarget> = Collections.unmodifiableList(ArrayList(referenceTargets))
    val pageSequences: List<PdfPageSequence> = Collections.unmodifiableList(ArrayList(pageSequences)).also {
        require(it.size in 1..32) { "A document needs 1 to 32 page sequences" }
    }

    /** Existing single-policy construction retains its original page budget and layout path. */
    @JvmOverloads constructor(page: PdfPage, blocks: List<PdfBlock>, flow: PdfFlow? = null, referenceTargets: List<PdfReferenceTarget> = emptyList(), notes: List<PdfNote> = emptyList()) :
        this(listOf(PdfPageSequence(page, blocks, flow)), flow?.maxPages ?: 1, referenceTargets, notes)

    /** First-sequence views retained for existing callers; use pageSequences for the whole document. */
    val page: PdfPage get() = pageSequences.first().page
    val blocks: List<PdfBlock> get() = pageSequences.first().blocks
    val flow: PdfFlow? get() = pageSequences.first().flow

    init {
        require(maxPages in 1..32 && this.pageSequences.size <= maxPages) { "Invalid document page budget" }
        require(this.pageSequences.sumOf { it.blocks.size } <= 1_000) { "Document block budget exceeded" }
        require(allParagraphs().sumOf { it.runs.sumOf { run -> when (run) { is PdfTextRun -> run.text.length.toLong(); is PdfLineBreak, is PdfPageBreak -> 1L; is PdfConditionalPageNumber -> run.maximumTextLength.toLong(); is PdfPageNumber -> 4L; is PdfPageField -> 2L; else -> 0L } } + (it.listLabel?.value?.text?.length ?: 0) } <= 100_000) {
            "Document text exceeds the foundation limit"
        }
        require(allParagraphs().sumOf { it.runs.count { run -> run is PdfTab } } <= 2_000) { "Tab control budget exceeded" }
        require(allParagraphs().sumOf { it.runs.count { run -> run is PdfLineBreak } } <= 2_000) { "Line break control budget exceeded" }
        require(allParagraphs().sumOf { it.runs.count { run -> run is PdfPageBreak } } <= 2_000) { "Page break control budget exceeded" }
        require(allParagraphs().count { it.cellRectangle != null } <= 256) { "Table-cell rectangle budget exceeded" }
        require(allParagraphs().sumOf { it.cellPaths.size } <= 256) { "Table-cell path budget exceeded" }
        require(this.referenceTargets.size <= 1_000 && this.referenceTargets.map { it.name }.distinct().size == this.referenceTargets.size) { "Duplicate or excessive reference targets" }
        require(this.referenceTargets.sumOf { it.runs.size } <= 10_000 && this.referenceTargets.sumOf { it.runs.filterIsInstance<PdfTextRun>().sumOf { run -> run.text.length.toLong() } } <= 100_000) { "Reference-range budget exceeded" }
        require(this.notes.size <= 500 && this.notes.map { it.id }.distinct().size == this.notes.size) { "Duplicate or excessive notes" }
        require(this.notes.groupBy { it.kind }.values.all { group -> group.map { it.separator }.distinct().size == 1 }) { "A note kind needs one separator policy" }
        val fields = allParagraphs().flatMap { it.runs }.mapNotNull { when (it) { is PdfReferenceField -> it.id; is PdfSequenceField -> it.id; is PdfNoteCall -> it.id; else -> null } }
        require(fields.size <= 1_000 && fields.distinct().size == fields.size) { "Duplicate or excessive field identities" }
    }

    internal fun validateNavigation(allowUnresolved: Boolean = false) {
        val paragraphs = allParagraphs()
        val navigation = paragraphs.flatMap { it.runs }.mapNotNull { when (it) {
            is PdfTextRun -> it.navigation; is PdfReferenceField -> it.navigation; is PdfSequenceField -> it.navigation; is PdfNoteCall -> it.navigation; is PdfNoteLabel -> it.navigation; else -> null
        } }
        require(navigation.size <= 2_000) { "Navigation budget exceeded" }
        val pageBreaks = paragraphs.flatMap { it.runs.filterIsInstance<PdfPageBreak>() }
        val destinations = (navigation.flatMap { it.destinations } + paragraphs.flatMap { it.endDestinations } +
            pageBreaks.flatMap { it.destinations }).map { it.name }
        require(destinations.size <= 1_000 && destinations.distinct().size == destinations.size) { "Duplicate or excessive destinations" }
        val names = destinations.toSet()
        require(allowUnresolved || navigation.mapNotNull { it.link as? PdfLink.Internal }.all { it.destination in names }) { "Missing internal destination" }
    }

    internal fun allParagraphs(): List<PdfParagraph> {

        val main = pageSequences.asSequence().flatMap { sequence ->
            (sequence.blocks + sequence.pageBands.flatMap { it.blocks }).asSequence()
        }
            .flatMap { it.nestedParagraphs() }
        return (main + notes.asSequence().flatMap { it.paragraphs.asSequence() }).take(2_001).toList().also { require(it.size <= 2_000) { "Paragraph budget exceeded" } }
    }

}

internal fun PdfBlock.nestedParagraphs(depth: Int = 0): Sequence<PdfParagraph> = when (this) {
    is PdfParagraph -> sequenceOf(this)
    is PdfImage -> emptySequence()
    is PdfTextBox -> contentBlocks.asSequence().flatMap { it.nestedParagraphs(depth) }
    is PdfTable -> {
        require(depth < 2) { "Only one nested table level is supported" }
        rows.asSequence().flatMap { row -> row.cells.asSequence().flatMap { cell -> cell.blocks.asSequence().flatMap { it.nestedParagraphs(depth + 1) } } }
    }
}

/** Vertical margins used by new physical pages after flow reaches the given body block. */
data class PdfPageMarginChange(val startBlockIndex: Int, val margins: PdfMargins)

/** A resolved physical page policy over a content range. Every sequence starts on a fresh page.
 * Adapters resolve source section/master inheritance before constructing these immutable ranges.
 */
class PdfPageSequence private constructor(
    val page: PdfPage, blocks: List<PdfBlock>, val flow: PdfFlow?,
    val numbering: PdfPageNumbering, val pageFrame: PdfPageFrame?, val suppressExactBottomLeading: Boolean,
    val startingPageParity: PdfPageParity?, bodyColumnRegions: List<PdfBodyColumns>, val continuationMargins: PdfMargins?,
    val continuationStartBlock: Int?, val continuationBands: PdfPageBands?,
    pageMarginChanges: List<PdfPageMarginChange> = emptyList(),
) {
    @JvmOverloads
    constructor(page: PdfPage, blocks: List<PdfBlock>, flow: PdfFlow? = null,
        numbering: PdfPageNumbering = PdfPageNumbering()) : this(page, blocks, flow, numbering, null, false, null, emptyList(), null, null, null)

    val blocks: List<PdfBlock> = Collections.unmodifiableList(ArrayList(blocks))
    val bodyColumnRegions: List<PdfBodyColumns> = Collections.unmodifiableList(ArrayList(bodyColumnRegions))
    val pageMarginChanges: List<PdfPageMarginChange> = Collections.unmodifiableList(ArrayList(pageMarginChanges))
    val bodyColumns: PdfBodyColumns? get() = bodyColumnRegions.singleOrNull()
    internal val pageBands: List<PdfPageBand> get() = flow?.bands.orEmpty() +
        listOfNotNull(continuationBands?.header, continuationBands?.footer)

    init {
        require(this.blocks.size in 1..1_000) { "A page sequence needs 1 to 1000 blocks" }
        require(startingPageParity == null || numbering.start == null) { "Starting parity requires continued page numbering" }
        require(this.bodyColumnRegions.size <= 16) { "A page sequence supports up to 16 column regions" }
        for (columns in this.bodyColumnRegions) {
            require(flow != null) { "Body columns require paginated flow" }
            require((0 until columns.count).all { columns.width(page, it) >= 1f }) { "Column gaps leave no body width" }
            require(columns.firstBlockIndex in this.blocks.indices) { "Columns must start at a body block" }
            require(columns.endBlockIndex == null || columns.endBlockIndex in this.blocks.indices) {
                "Columns must end before a following body block"
            }
        }
        require(this.bodyColumnRegions.zipWithNext().all { (left, right) ->
            left.endBlockIndex != null && left.endBlockIndex <= right.firstBlockIndex && !left.keepFollowingBlocksOnSamePage
        }) { "Column regions must be ordered and disjoint" }
        continuationMargins?.let {
            require((this.bodyColumnRegions.isNotEmpty() || continuationStartBlock != null) &&
                it.left == page.margins.left && it.right == page.margins.right && it.top + it.bottom < page.height) {
                "Continuation margins change only vertical geometry within a page sequence"
            }
        }
        require(continuationBands == null || continuationStartBlock != null && this.bodyColumnRegions.isEmpty()) {
            "Continuation page bands require a full-width continuation block"
        }
        require(continuationStartBlock == null || (continuationMargins != null || continuationBands != null) && flow != null &&
            continuationStartBlock in 1 until this.blocks.size &&
            (this.bodyColumnRegions.isEmpty() || this.bodyColumnRegions.last().let {
                it.firstBlockIndex == continuationStartBlock && it.endBlockIndex == null ||
                    it.endBlockIndex == continuationStartBlock
            })) {
            "A continuation block requires a full-width section or a boundary of the final column region"
        }
        require(this.pageMarginChanges.size <= 16 && (this.pageMarginChanges.isEmpty() ||
            flow != null && this.bodyColumnRegions.isEmpty() &&
                this.pageMarginChanges.zipWithNext().all { (left, right) -> left.startBlockIndex < right.startBlockIndex } &&
                this.pageMarginChanges.all { change ->
                    change.startBlockIndex in 1 until (continuationStartBlock ?: this.blocks.size) &&
                        change.margins.left == page.margins.left && change.margins.right == page.margins.right &&
                        change.margins.top + change.margins.bottom < page.height
                })) {
            "Page margin changes require ordered full-width body blocks and unchanged horizontal margins"
        }
        pageFrame?.let { frame ->
            val (top, right, bottom, left) = frame.offsets
            require(top + bottom + 2 * frame.extent < page.height &&
                left + right + 2 * frame.extent < page.width) { "Page frame leaves no interior" }
        }
    }

    fun withPageFrame(frame: PdfPageFrame?): PdfPageSequence =
        PdfPageSequence(page, blocks, flow, numbering, frame, suppressExactBottomLeading, startingPageParity, bodyColumnRegions,
            continuationMargins, continuationStartBlock, continuationBands, pageMarginChanges)

    /** Allow exact-height body lines to retain their ink at a page edge without unused trailing leading. */
    fun withExactBottomLeadingSuppression(enabled: Boolean): PdfPageSequence =
        PdfPageSequence(page, blocks, flow, numbering, pageFrame, enabled, startingPageParity, bodyColumnRegions,
            continuationMargins, continuationStartBlock, continuationBands, pageMarginChanges)

    /** Continue the displayed numbering, inserting a blank page if needed to reach the given parity. */
    fun withStartingPageParity(parity: PdfPageParity?): PdfPageSequence =
        PdfPageSequence(page, blocks, flow, numbering, pageFrame, suppressExactBottomLeading, parity, bodyColumnRegions,
            continuationMargins, continuationStartBlock, continuationBands, pageMarginChanges)

    /** Flow ordinary body text down columns from left to right on each page. */
    fun withBodyColumns(columns: PdfBodyColumns?): PdfPageSequence = withBodyColumnRegions(listOfNotNull(columns))

    /** Place successive, nonoverlapping column regions in the same body flow. */
    fun withBodyColumnRegions(regions: List<PdfBodyColumns>): PdfPageSequence =
        PdfPageSequence(page, blocks, flow, numbering, pageFrame, suppressExactBottomLeading, startingPageParity, regions,
            continuationMargins.takeIf { regions.isNotEmpty() || continuationStartBlock != null }, continuationStartBlock,
            continuationBands, pageMarginChanges)

    /** Use these vertical margins after the physical page shared by full-width and column content. */
    fun withContinuationMargins(margins: PdfMargins?): PdfPageSequence =
        withContinuationMargins(margins, null)

    /** Use these vertical margins when starting pages after reaching the continuation block. */
    fun withContinuationMargins(margins: PdfMargins?, startBlockIndex: Int?): PdfPageSequence =
        withContinuationLayout(margins, continuationBands.takeIf { startBlockIndex != null }, startBlockIndex)

    /** Switch the margins and page bands on physical pages starting at or after the continuation. */
    fun withContinuationLayout(margins: PdfMargins?, bands: PdfPageBands?, startBlockIndex: Int?): PdfPageSequence =
        PdfPageSequence(page, blocks, flow, numbering, pageFrame, suppressExactBottomLeading, startingPageParity, bodyColumnRegions,
            margins, startBlockIndex, bands, pageMarginChanges)

    /** Change the vertical margins on new physical pages within continuous full-width flow. */
    fun withPageMarginChanges(changes: List<PdfPageMarginChange>): PdfPageSequence =
        PdfPageSequence(page, blocks, flow, numbering, pageFrame, suppressExactBottomLeading, startingPageParity, bodyColumnRegions,
            continuationMargins, continuationStartBlock, continuationBands, changes)
}

enum class PdfPageParity { ODD, EVEN }

/** Body columns with a gap in points. Two columns may have an explicit first width. */
data class PdfBodyColumns @JvmOverloads constructor(
    val count: Int,
    val gap: Float,
    val firstBlockIndex: Int = 0,
    val firstWidth: Float? = null,
    /** Exclusive end of a column region followed by full-width paragraphs. */
    val endBlockIndex: Int? = null,
    /** Require the following full-width blocks to finish on the column region's physical page. */
    val keepFollowingBlocksOnSamePage: Boolean = false,
    /** Balance a bounded region of uniform lines before returning to full width. */
    val balance: Boolean = false,
    /** Optional physical margins for this region while sharing a page with another section. */
    val leftMargin: Float? = null,
    val rightMargin: Float? = null,
) {
    init {
        require(endBlockIndex == null || endBlockIndex > firstBlockIndex) { "An empty column region is invalid" }
        require(!keepFollowingBlocksOnSamePage || endBlockIndex != null) { "A page constraint requires a return to full-width flow" }
        require(count in 2..3 && gap.isFinite() && gap >= 0f && firstBlockIndex >= 0) { "Invalid body columns" }
        require(firstWidth == null || count == 2 && firstWidth.isFinite() && firstWidth >= 1f) { "Invalid first column width" }
        require((leftMargin == null) == (rightMargin == null) &&
            listOfNotNull(leftMargin, rightMargin).all { it.isFinite() && it >= 0f }) { "Invalid column region margins" }
        require(!balance || count == 2 && firstWidth == null && endBlockIndex != null) {
            "Balanced columns require a bounded region with two equal widths"
        }
    }

    @Deprecated("Retained for previously compiled callers", level = DeprecationLevel.HIDDEN)
    fun copy(count: Int = this.count, gap: Float = this.gap, firstBlockIndex: Int = this.firstBlockIndex): PdfBodyColumns =
        PdfBodyColumns(count, gap, firstBlockIndex, firstWidth, endBlockIndex, keepFollowingBlocksOnSamePage, balance,
            leftMargin, rightMargin)

    @Deprecated("Retained for previously compiled callers", level = DeprecationLevel.HIDDEN)
    fun copy(count: Int = this.count, gap: Float = this.gap, firstBlockIndex: Int = this.firstBlockIndex,
        firstWidth: Float? = this.firstWidth): PdfBodyColumns =
        PdfBodyColumns(count, gap, firstBlockIndex, firstWidth, endBlockIndex, keepFollowingBlocksOnSamePage, balance,
            leftMargin, rightMargin)

    @Deprecated("Retained for previously compiled callers", level = DeprecationLevel.HIDDEN)
    fun copy(count: Int = this.count, gap: Float = this.gap, firstBlockIndex: Int = this.firstBlockIndex,
        firstWidth: Float? = this.firstWidth, endBlockIndex: Int? = this.endBlockIndex): PdfBodyColumns =
        PdfBodyColumns(count, gap, firstBlockIndex, firstWidth, endBlockIndex, keepFollowingBlocksOnSamePage, balance,
            leftMargin, rightMargin)

    @Deprecated("Retained for previously compiled callers", level = DeprecationLevel.HIDDEN)
    fun copy(count: Int = this.count, gap: Float = this.gap, firstBlockIndex: Int = this.firstBlockIndex,
        firstWidth: Float? = this.firstWidth, endBlockIndex: Int? = this.endBlockIndex,
        keepFollowingBlocksOnSamePage: Boolean = this.keepFollowingBlocksOnSamePage): PdfBodyColumns =
        PdfBodyColumns(count, gap, firstBlockIndex, firstWidth, endBlockIndex, keepFollowingBlocksOnSamePage, balance,
            leftMargin, rightMargin)

    @Deprecated("Retained for previously compiled callers", level = DeprecationLevel.HIDDEN)
    fun copy(count: Int = this.count, gap: Float = this.gap, firstBlockIndex: Int = this.firstBlockIndex,
        firstWidth: Float? = this.firstWidth, endBlockIndex: Int? = this.endBlockIndex,
        keepFollowingBlocksOnSamePage: Boolean = this.keepFollowingBlocksOnSamePage, balance: Boolean = this.balance): PdfBodyColumns =
        PdfBodyColumns(count, gap, firstBlockIndex, firstWidth, endBlockIndex, keepFollowingBlocksOnSamePage, balance,
            leftMargin, rightMargin)

    internal fun leftEdge(page: PdfPage): Float = leftMargin ?: page.margins.left

    internal fun width(page: PdfPage, index: Int): Float {
        val content = page.width - leftEdge(page) - (rightMargin ?: page.margins.right) - (count - 1) * gap
        return firstWidth?.let { if (index == 0) it else content - it } ?: content / count
    }

    internal fun offset(page: PdfPage, index: Int): Float = index * (width(page, 0) + gap)
}

/** Null start continues preceding display numbers. Optional padding matches the preceding numbering parity.
 * Padding uses the new sequence's page geometry and has no bands or sequence-page contribution.
 */
data class PdfPageNumbering @JvmOverloads constructor(
    val start: Int? = null, val alignParity: Boolean = false, val format: PdfNumberFormat = PdfNumberFormat.DECIMAL,
) {
    init {
        require(start == null || start in 0..9_999) { "Invalid page-number start" }
        require(!alignParity || start != null) { "Parity alignment requires an explicit start" }
        require(format in setOf(PdfNumberFormat.DECIMAL, PdfNumberFormat.LOWER_ROMAN, PdfNumberFormat.UPPER_ROMAN)) {
            "Unsupported page-number format"
        }
        require(format == PdfNumberFormat.DECIMAL || start == null || start in 1..3999) { "Invalid Roman page-number start" }
    }

    internal fun label(number: Int): String {
        if (format != PdfNumberFormat.DECIMAL && number !in 1..3999)
            throw PdfRenderException(PdfFailureCode.RESOURCE_LIMIT, "Roman page-number range exceeded")
        return PdfNumbering.format(number, format)
    }
}

/** Optional bounded pagination; omitting this retains the original single-page overflow behavior. */
data class PdfFlow @JvmOverloads constructor(
    val header: PdfPageBand? = null, val footer: PdfPageBand? = null, val maxPages: Int = 32,
    val firstPageBands: PdfPageBands? = null, val evenPageBands: PdfPageBands? = null,
) {
    init { require(maxPages in 1..32) { "Invalid page budget" } }
    internal val bands: List<PdfPageBand> get() = listOfNotNull(header, footer, firstPageBands?.header, firstPageBands?.footer, evenPageBands?.header, evenPageBands?.footer)
}

/** Null policy means shared bands; an explicit empty pair means no header/footer on that variant. */
data class PdfPageBands @JvmOverloads constructor(val header: PdfPageBand? = null, val footer: PdfPageBand? = null)

/** Header offset is from page top; footer offset is from page bottom. */
class PdfPageBand private constructor(
    val offset: Float, val maxHeight: Float, blocks: List<PdfBlock>, val reserveContentSpace: Boolean,
    val fixedBodyMargin: Boolean, val minimumBodyOffset: Float, val sideWrapBottom: Float, val leadingWrapTop: Float?,
) {
    constructor(offset: Float, maxHeight: Float, blocks: List<PdfBlock>) : this(offset, maxHeight, blocks, false, false, 0f, 0f, null)

    val blocks: List<PdfBlock> = Collections.unmodifiableList(ArrayList(blocks))

    /** Reserve measured band content in the body area while retaining the physical edge offset. */
    fun withContentReservation(): PdfPageBand = withContentReservation(minimumBodyOffset)

    /** Reserve band content and a fixed distance from the same page edge, such as a drawing's wrap bounds. */
    fun withContentReservation(minimumBodyOffset: Float): PdfPageBand =
        PdfPageBand(offset, maxHeight, blocks, true, false, minimumBodyOffset, sideWrapBottom, leadingWrapTop)

    /** Check that header artwork with side wrapping clears the first printable body content. */
    fun withSideWrapBottom(offset: Float): PdfPageBand =
        PdfPageBand(this.offset, maxHeight, blocks, true, false, minimumBodyOffset, offset, leadingWrapTop)

    /** Move unprinted header lines below full-width artwork where their line boxes intersect its wrap area. */
    fun withLeadingWrapTop(top: Float?): PdfPageBand =
        PdfPageBand(offset, maxHeight, blocks, true, false, minimumBodyOffset, sideWrapBottom, top)

    /** Keep the corresponding body margin fixed even where it overlaps the band. */
    fun withFixedBodyMargin(): PdfPageBand = PdfPageBand(offset, maxHeight, blocks, false, true, 0f, 0f, null)

    init {
        require(offset.isFinite() && offset >= 0 && maxHeight.isFinite() && maxHeight > 0) { "Invalid page band" }
        require(minimumBodyOffset.isFinite() && minimumBodyOffset in 0f..offset + maxHeight) {
            "Invalid page-band body offset"
        }
        require(sideWrapBottom.isFinite() && sideWrapBottom in 0f..offset + maxHeight) {
            "Invalid page-band wrap bottom"
        }
        require(leadingWrapTop == null || leadingWrapTop.isFinite() && leadingWrapTop >= 0f &&
            leadingWrapTop < minimumBodyOffset) { "Invalid page-band leading wrap" }
        require(this.blocks.size in 1..32) { "Invalid page-band block count" }
    }
}

data class PdfBorder(val width: Float, val color: PdfColor) {
    init { require(width.isFinite() && width in 0.1f..6f) { "Invalid border width" } }
}

/** An edge with neutral conflict precedence; its border width is the whole occupied stroke. */
class PdfEdgeStroke private constructor(
    val border: PdfBorder, val priority: Long, val lineStyle: PdfLineStyle, val joinsCompoundCorner: Boolean,
) {

    @JvmOverloads
    constructor(border: PdfBorder, priority: Long = 0) : this(border, priority, PdfLineStyle.SOLID, false)

    /** A compound edge includes both bands and the intervening clearance in its border width. */
    fun withLineStyle(style: PdfLineStyle): PdfEdgeStroke = PdfEdgeStroke(border, priority, style,
        joinsCompoundCorner && style == PdfLineStyle.THIN_THICK_SMALL_GAP)

    /** Let matching thin/thick edges join bands at their common top-left corner. */
    fun withJoinedCompoundCorner(enabled: Boolean): PdfEdgeStroke =
        PdfEdgeStroke(border, priority, lineStyle, enabled)

    fun copy(border: PdfBorder = this.border, priority: Long = this.priority): PdfEdgeStroke =
        PdfEdgeStroke(border, priority, lineStyle, joinsCompoundCorner)

    operator fun component1(): PdfBorder = border
    operator fun component2(): Long = priority

    init {
        require(priority >= 0) { "Invalid edge priority" }
        require(!joinsCompoundCorner || lineStyle == PdfLineStyle.THIN_THICK_SMALL_GAP) { "Invalid compound corner style" }
        require(lineStyle == PdfLineStyle.SOLID || lineStyle == PdfLineStyle.DASHED && border.width <= 4f ||
            lineStyle == PdfLineStyle.DOUBLE && border.width >= .3f ||
            (lineStyle == PdfLineStyle.THIN_THICK_SMALL_GAP || lineStyle == PdfLineStyle.THICK_THIN_SMALL_GAP) &&
            border.width >= 3 * COMPOUND_BORDER_SMALL_GAP) { "Invalid table edge stroke" }
    }

    override fun equals(other: Any?): Boolean = other is PdfEdgeStroke &&
        border == other.border && priority == other.priority && lineStyle == other.lineStyle &&
            joinsCompoundCorner == other.joinsCompoundCorner

    override fun hashCode(): Int {
        val base = 31 * border.hashCode() + priority.hashCode()
        val styled = if (lineStyle == PdfLineStyle.SOLID) base else 31 * base + lineStyle.hashCode()
        return if (joinsCompoundCorner) 31 * styled + true.hashCode() else styled
    }

    override fun toString(): String =
        "PdfEdgeStroke(border=$border, priority=$priority, lineStyle=$lineStyle" +
            (if (joinsCompoundCorner) ", joinsCompoundCorner=true)" else ")")
}

/** Resolved cell edges. Null edges have no stroke; a null cell policy inherits the table border. */
data class PdfCellBorders @JvmOverloads constructor(
    val top: PdfEdgeStroke? = null, val right: PdfEdgeStroke? = null,
    val bottom: PdfEdgeStroke? = null, val left: PdfEdgeStroke? = null,
)

/** The direction of a cell's contents is independent of the physical table grid. */
enum class PdfCellTextDirection { HORIZONTAL, BOTTOM_TO_TOP }

class PdfTableCell private constructor(
    blocks: List<PdfBlock>, val background: PdfColor?, val columnSpan: Int, val rowSpan: Int,
    val verticalAlignment: PdfVerticalAlignment, val borders: PdfCellBorders?,
    val preferredWidth: PdfPreferredWidth?, private val layoutOptions: CellLayoutOptions,
) {
    private data class CellLayoutOptions(val margins: PdfMargins?, val protectPreferredWidth: Boolean = false,
        val omitTrailingEmptyParagraph: Boolean = false, val keepContentUnbroken: Boolean = false,
        val continuationSideBorders: List<PdfCellBorders> = emptyList(),
        val textDirection: PdfCellTextDirection = PdfCellTextDirection.HORIZONTAL)

    @JvmOverloads constructor(blocks: List<PdfBlock>, background: PdfColor? = null, columnSpan: Int = 1, rowSpan: Int = 1,
        verticalAlignment: PdfVerticalAlignment = PdfVerticalAlignment.TOP, borders: PdfCellBorders? = null,
        preferredWidth: PdfPreferredWidth? = null,
    ) : this(blocks, background, columnSpan, rowSpan, verticalAlignment, borders, preferredWidth, CellLayoutOptions(null))

    constructor(blocks: List<PdfBlock>, background: PdfColor? = null, columnSpan: Int = 1, rowSpan: Int = 1,
        verticalAlignment: PdfVerticalAlignment = PdfVerticalAlignment.TOP, borders: PdfCellBorders? = null,
        preferredWidth: PdfPreferredWidth? = null, margins: PdfMargins?,
    ) : this(blocks, background, columnSpan, rowSpan, verticalAlignment, borders, preferredWidth, CellLayoutOptions(margins))

    val margins: PdfMargins? = layoutOptions.margins

    val textDirection: PdfCellTextDirection = layoutOptions.textDirection

    fun withTextDirection(direction: PdfCellTextDirection): PdfTableCell =
        if (direction == textDirection) this else PdfTableCell(blocks, background, columnSpan, rowSpan, verticalAlignment,
            borders, preferredWidth, layoutOptions.copy(textDirection = direction))

    /** Give this cell's physical preference priority when an automatic grid must shrink. */
    val protectPreferredWidth: Boolean = layoutOptions.protectPreferredWidth

    /** Exclude a trailing empty paragraph from printable cell bounds. */
    val omitTrailingEmptyParagraph: Boolean = layoutOptions.omitTrailingEmptyParagraph

    fun withProtectedPreferredWidth(enabled: Boolean): PdfTableCell =
        if (enabled == protectPreferredWidth) this else PdfTableCell(blocks, background, columnSpan, rowSpan, verticalAlignment,
            borders, preferredWidth, layoutOptions.copy(protectPreferredWidth = enabled))

    fun withOmittedTrailingEmptyParagraph(enabled: Boolean): PdfTableCell =
        if (enabled == omitTrailingEmptyParagraph) this else PdfTableCell(blocks, background, columnSpan, rowSpan, verticalAlignment,
            borders, preferredWidth, layoutOptions.copy(omitTrailingEmptyParagraph = enabled))

    /** Use the natural unbroken line width when negotiating an automatic grid. */
    val keepContentUnbroken: Boolean = layoutOptions.keepContentUnbroken

    fun withUnbrokenContent(enabled: Boolean): PdfTableCell =
        if (enabled == keepContentUnbroken) this else PdfTableCell(blocks, background, columnSpan, rowSpan, verticalAlignment,
            borders, preferredWidth, layoutOptions.copy(keepContentUnbroken = enabled))

    /** Optional side strokes for each row below the starting row of a vertically merged cell. */
    val continuationSideBorders: List<PdfCellBorders> = layoutOptions.continuationSideBorders

    /** Empty restores the starting row's side strokes throughout the merged cell. */
    fun withContinuationSideBorders(edges: List<PdfCellBorders>): PdfTableCell {
        require(edges.isEmpty() || borders != null && edges.size == rowSpan - 1 && edges.all { it.top == null && it.bottom == null }) {
            "Continuation borders require left and right edges for each following row"
        }
        if (edges == continuationSideBorders) return this
        return PdfTableCell(blocks, background, columnSpan, rowSpan, verticalAlignment, borders, preferredWidth,
            layoutOptions.copy(continuationSideBorders = Collections.unmodifiableList(ArrayList(edges))))
    }

    internal fun withBlocks(blocks: List<PdfBlock>): PdfTableCell = PdfTableCell(
        blocks, background, columnSpan, rowSpan, verticalAlignment, borders, preferredWidth,
        layoutOptions,
    )

    val blocks: List<PdfBlock> = Collections.unmodifiableList(ArrayList(blocks))
    val paragraphs: List<PdfParagraph> get() = blocks.filterIsInstance<PdfParagraph>()
    internal val printableBlocks: List<PdfBlock> = if (omitTrailingEmptyParagraph && this.blocks.isNotEmpty())
        this.blocks.subList(0, this.blocks.lastIndex) else this.blocks
    init {
        require(this.blocks.size in 1..128 && this.blocks.none { it is PdfImage }) { "Invalid cell blocks" }
        require(this.blocks.withIndex().all { (index, block) ->
            block !is PdfTextBox || index > 0 && this.blocks[index - 1] is PdfParagraph &&
                textDirection == PdfCellTextDirection.HORIZONTAL && block.anchor == PdfBoxAnchor.PARAGRAPH &&
                block.anchorParagraphId == null && block.wrap == PdfBoxWrap.NONE && block.rotation == 0f &&
                block.autoFit == null && block.inlineParagraph == null && block.pageAlignment == null &&
                block.leadingTable == null && block.drawingOrder?.layer != PdfDrawingLayer.BACKGROUND
        }) { "A cell text frame must be fixed and follow its owning paragraph" }
        require(columnSpan in 1..PdfTable.MAX_FIXED_COLUMNS && rowSpan in 1..500) { "Invalid cell span" }
        require(!protectPreferredWidth || rowSpan == 1 && (preferredWidth?.points ?: 0f) > 0f) {
            "Protected cell width requires a positive physical preference within one row"
        }
        require(!keepContentUnbroken || columnSpan == 1 && rowSpan == 1 && this.blocks.all { it is PdfParagraph }) {
            "Unbroken automatic cell content requires unmerged paragraphs"
        }
        if (omitTrailingEmptyParagraph) {
            val end = this.blocks.lastOrNull() as? PdfParagraph
            require(end != null && end.listLabel == null && end.contents == null && end.background == null && end.cellRectangle == null &&
                end.borders == null && end.lines.isEmpty() && end.anchoredImages.isEmpty() &&
                !end.format.pageBreakBefore &&
                end.runs.all { it is PdfTextRun && it.text.all { c -> c == ' ' } &&
                    it.navigation == null && it.style.background == null && !it.style.underline && !it.style.strikethrough }) {
                "Only a plain trailing empty table paragraph can be omitted"
            }
        }
        require(margins == null || listOf(margins.top, margins.right, margins.bottom, margins.left).all { it <= 14_400f }) { "Cell margins exceed the layout limit" }
    }
}

/** Optional physical row-advance floor in points, including the cell frame; null retains natural sizing. */
class PdfTableRow private constructor(cells: List<PdfTableCell>, val allowSplit: Boolean,
    val splitOversized: Boolean, val minimumHeight: Float?, val omittedLeadingColumns: Int, val omittedTrailingColumns: Int,
    val continuationParagraph: PdfParagraph?, val continuationTopBorder: Float, val exactHeight: Float?) {
    @JvmOverloads
    constructor(cells: List<PdfTableCell>, allowSplit: Boolean = false, splitOversized: Boolean = false,
        minimumHeight: Float? = null) : this(cells, allowSplit, splitOversized, minimumHeight, 0, 0, null, 0f, null)

    /** Keep a row at its physical height when all its content fits without clipping. */
    fun withExactHeight(points: Float?): PdfTableRow =
        if (points == exactHeight) this else PdfTableRow(cells, allowSplit, splitOversized,
            minimumHeight, omittedLeadingColumns, omittedTrailingColumns, continuationParagraph, continuationTopBorder, points)

    /** The omitted slots reserve their physical grid width without owning a cell. */
    fun withOmittedColumns(leading: Int, trailing: Int): PdfTableRow =
        if (leading == omittedLeadingColumns && trailing == omittedTrailingColumns) this
        else PdfTableRow(cells, allowSplit, splitOversized, minimumHeight, leading, trailing,
            continuationParagraph, continuationTopBorder, exactHeight)

    /** Preserve the blank line and top clearance of a row covered by a vertical merge. */
    fun withMergedCellContinuation(paragraph: PdfParagraph?, topBorder: Float): PdfTableRow =
        PdfTableRow(cells, allowSplit, splitOversized, minimumHeight, omittedLeadingColumns, omittedTrailingColumns,
            paragraph, topBorder, exactHeight)

    val cells: List<PdfTableCell> = Collections.unmodifiableList(ArrayList(cells))
    init {
        require(this.cells.size in 0..PdfTable.MAX_FIXED_COLUMNS) { "Invalid column count" }
        require(omittedLeadingColumns in 0..15 && omittedTrailingColumns in 0..15 &&
            omittedLeadingColumns + omittedTrailingColumns <= 15) { "Invalid omitted table-column count" }
        require(continuationTopBorder.isFinite() && continuationTopBorder in 0f..6f &&
            (continuationParagraph != null || continuationTopBorder == 0f)) { "Invalid merged continuation border" }
        require(continuationParagraph == null || cells.isEmpty() && !allowSplit &&
            continuationParagraph.runs.all { it is PdfTextRun && it.text.isBlank() } &&
            continuationParagraph.endDestinations.isEmpty() && continuationParagraph.anchoredImages.isEmpty() &&
            continuationParagraph.contents == null && continuationParagraph.listLabel == null &&
            continuationParagraph.background == null && continuationParagraph.borders == null && continuationParagraph.lines.isEmpty()) {
            "A merged row continuation must be blank and owned by its origin cell"
        }
        require(minimumHeight == null || minimumHeight.isFinite() && minimumHeight in 0f..14_400f) { "Invalid minimum row height" }
        require(exactHeight == null || exactHeight.isFinite() && exactHeight in 0f..14_400f &&
            !allowSplit && !splitOversized && (minimumHeight ?: 0f) <= exactHeight) { "Invalid exact row height" }
    }
}

/** FIXED retains the grid; FIT_CONTENTS is unwrapped; AUTO_FIT negotiates preferences and wrapping. */
enum class PdfTableWidthPolicy { FIXED, FIT_CONTENTS, AUTO_FIT }

enum class PdfTableAlignment { LEFT, CENTER, RIGHT }

class PdfTable private constructor(
    columnWidths: List<Float>, rows: List<PdfTableRow>,
    val cellMargins: PdfMargins, val border: PdfBorder?,
    val repeatedHeaderRows: Int, val leftIndent: Float,
    val widthPolicy: PdfTableWidthPolicy, override val semantics: PdfBlockSemantics?,
    val preferredWidth: PdfPreferredWidth?, private val overflow: TableOptions,
) : PdfBlock {
    private data class TableOptions(val right: Float, val alignment: PdfTableAlignment = PdfTableAlignment.LEFT,
        val textRelativeTopOffset: Float? = null, val reserveAnchoredTableSpace: Boolean = false,
        val fullWidthAnchorWrap: Boolean = false, val pageRelativeTopOffset: Float? = null,
        val sideAnchorClearance: Float? = null, val reflowEarlierText: Boolean = false,
        val savedCenteredGrid: List<Float> = emptyList())

    @JvmOverloads constructor(
        columnWidths: List<Float>, rows: List<PdfTableRow>,
        cellMargins: PdfMargins = PdfMargins(4f, 6f, 4f, 6f),
        border: PdfBorder? = PdfBorder(0.5f, PdfColor(184, 197, 204)),
        repeatedHeaderRows: Int = 0, leftIndent: Float = 0f,
        widthPolicy: PdfTableWidthPolicy = PdfTableWidthPolicy.FIXED,
        semantics: PdfBlockSemantics? = null, preferredWidth: PdfPreferredWidth? = null,
    ) : this(columnWidths, rows, cellMargins, border, repeatedHeaderRows, leftIndent,
        widthPolicy, semantics, preferredWidth, TableOptions(0f))

    /** Additional right-margin space in points; physical page and parent-cell bounds still apply. */
    val rightOverflow: Float = overflow.right
    val alignment: PdfTableAlignment = overflow.alignment
    /** Top offset in points from body flow. */
    val textRelativeTopOffset: Float? = overflow.textRelativeTopOffset

    /** Top of a full-width floating table, measured from the physical page edge in points. */
    val pageRelativeTopOffset: Float? = overflow.pageRelativeTopOffset

    internal val anchoredTopOffset: Float? = pageRelativeTopOffset ?: textRelativeTopOffset

    /** Keep following body content below the anchored table rather than flowing independently of its height. */
    val reserveAnchoredTableSpace: Boolean = overflow.reserveAnchoredTableSpace

    /** A positioned table covering the body column may admit flow above and below it. */
    val fullWidthAnchorWrap: Boolean = overflow.fullWidthAnchorWrap
    internal val reflowEarlierText: Boolean = overflow.reflowEarlierText

    /** Symmetric side clearance in points for text flowing beside a positioned table. */
    val sideAnchorClearance: Float? = overflow.sideAnchorClearance

    /** Alignment is resolved after width negotiation; leftIndent remains an offset from that origin. */
    fun withAlignment(value: PdfTableAlignment): PdfTable = PdfTable(columnWidths, rows, cellMargins, border,
        repeatedHeaderRows, leftIndent, widthPolicy, semantics, preferredWidth, overflow.copy(alignment = value))

    fun withRightOverflow(points: Float): PdfTable = PdfTable(columnWidths, rows, cellMargins, border,
        repeatedHeaderRows, leftIndent, widthPolicy, semantics, preferredWidth, overflow.copy(right = points))

    fun withTextRelativeTopOffset(points: Float?): PdfTable =
        withTextRelativeTopOffset(points, reserveAnchoredTableSpace && points != null)

    fun withTextRelativeTopOffset(points: Float?, reserveFlowSpace: Boolean): PdfTable {
        require(points != null || !reserveFlowSpace) { "Flow space requires a positioned table" }
        if (pageRelativeTopOffset == null && points == textRelativeTopOffset && reserveFlowSpace == reserveAnchoredTableSpace) return this
        return PdfTable(columnWidths, rows, cellMargins, border, repeatedHeaderRows, leftIndent, widthPolicy,
            semantics, preferredWidth, overflow.copy(textRelativeTopOffset = points, reserveAnchoredTableSpace = reserveFlowSpace,
                fullWidthAnchorWrap = fullWidthAnchorWrap && points != null && !reserveFlowSpace, pageRelativeTopOffset = null,
                sideAnchorClearance = sideAnchorClearance.takeIf { points != null && !reserveFlowSpace },
                reflowEarlierText = reflowEarlierText && points != null && points < 0f && !reserveFlowSpace))
    }

    fun withPageRelativeTopOffset(points: Float?): PdfTable {
        if (points == pageRelativeTopOffset && textRelativeTopOffset == null) return this
        return PdfTable(columnWidths, rows, cellMargins, border, repeatedHeaderRows, leftIndent, widthPolicy,
            semantics, preferredWidth, overflow.copy(textRelativeTopOffset = null, reserveAnchoredTableSpace = false,
                fullWidthAnchorWrap = points != null, pageRelativeTopOffset = points, sideAnchorClearance = null, reflowEarlierText = false))
    }

    fun withFullWidthAnchorWrap(enabled: Boolean): PdfTable {
        if (enabled == fullWidthAnchorWrap) return this
        return PdfTable(columnWidths, rows, cellMargins, border, repeatedHeaderRows, leftIndent, widthPolicy,
            semantics, preferredWidth, overflow.copy(fullWidthAnchorWrap = enabled, reflowEarlierText = enabled && reflowEarlierText))
    }

    /** Position a full-width wrapping table relative to the body flow in points. */
    fun withFullWidthAnchorWrap(points: Float): PdfTable = withFullWidthAnchorWrap(points, reflowEarlierText = false)

    /** Allow an upward wrapping table to clear body text already placed on the same page. */
    fun withFullWidthAnchorWrap(points: Float, reflowEarlierText: Boolean): PdfTable = PdfTable(columnWidths, rows, cellMargins, border,
        repeatedHeaderRows, leftIndent, widthPolicy, semantics, preferredWidth,
        overflow.copy(textRelativeTopOffset = points, reserveAnchoredTableSpace = false, fullWidthAnchorWrap = true,
            pageRelativeTopOffset = null, sideAnchorClearance = null, reflowEarlierText = reflowEarlierText))

    fun withSideAnchorClearance(points: Float?): PdfTable {
        if (points == sideAnchorClearance) return this
        return PdfTable(columnWidths, rows, cellMargins, border, repeatedHeaderRows, leftIndent, widthPolicy,
            semantics, preferredWidth, overflow.copy(sideAnchorClearance = points))
    }

    /** Retain the saved grid of a centered floating table if its preferred columns cannot fit the text. */
    fun withSavedCenteredGrid(widths: List<Float>): PdfTable {
        require(fullWidthAnchorWrap && textRelativeTopOffset != null && !reflowEarlierText &&
            widths.size == columnWidths.size && widths.all { it.isFinite() && it > 0f } &&
            widths.sum() in columnWidths.sum()..14_400f) { "Invalid saved centered table grid" }
        return PdfTable(columnWidths, rows, cellMargins, border, repeatedHeaderRows, leftIndent, widthPolicy,
            semantics, preferredWidth, overflow.copy(savedCenteredGrid = widths.toList()))
    }

    internal val savedCenteredGrid: List<Float> get() =
        overflow.savedCenteredGrid.takeIf { fullWidthAnchorWrap && textRelativeTopOffset != null && !reflowEarlierText }.orEmpty()

    internal fun useSavedCenteredGrid(): PdfTable {
        val extra = (savedCenteredGrid.sum() - columnWidths.sum()) / 2f
        return PdfTable(savedCenteredGrid, rows, cellMargins, border, repeatedHeaderRows, leftIndent - extra, widthPolicy,
            semantics, preferredWidth, overflow.copy(right = rightOverflow + extra, savedCenteredGrid = emptyList()))
    }

    internal fun withStructure(rows: List<PdfTableRow>, semantics: PdfBlockSemantics?): PdfTable =
        PdfTable(columnWidths, rows, cellMargins, border, repeatedHeaderRows, leftIndent, widthPolicy, semantics, preferredWidth, overflow)

    val columnWidths: List<Float> = Collections.unmodifiableList(ArrayList(columnWidths))
    val rows: List<PdfTableRow> = Collections.unmodifiableList(ArrayList(rows))

    companion object {
        const val MAX_FIXED_COLUMNS = 20
        const val MAX_GRID_SLOTS = 8_000
    }

    init {
        val variedMargins = this.rows.any { row -> row.cells.any { it.margins != null && it.margins != cellMargins } }
        val maximumColumns = if (widthPolicy == PdfTableWidthPolicy.FIXED) MAX_FIXED_COLUMNS else 16
        require(this.columnWidths.size in 1..maximumColumns && this.columnWidths.all {
            it.isFinite() && when {
                widthPolicy == PdfTableWidthPolicy.AUTO_FIT -> it in 0f..14_400f
                variedMargins || widthPolicy == PdfTableWidthPolicy.FIXED -> it > 0f
                else -> it > cellMargins.left + cellMargins.right
            }
        }) { "Invalid table widths" }
        require(this.rows.size in 1..500) { "Invalid table rows" }
        require(this.rows.size <= MAX_GRID_SLOTS / this.columnWidths.size) { "Table grid budget exceeded" }
        require(repeatedHeaderRows in 0..minOf(4, this.rows.size - 1)) { "Invalid repeated table headers" }
        require(leftIndent.isFinite() && leftIndent in -14_400f..14_400f) { "Invalid table indentation" }
        require(rightOverflow.isFinite() && rightOverflow in 0f..14_400f) { "Invalid right table overflow" }
        val minimumAnchorOffset = when {
            pageRelativeTopOffset != null || reserveAnchoredTableSpace || sideAnchorClearance != null -> 0f
            fullWidthAnchorWrap -> -72f
            else -> -4f
        }
        require(anchoredTopOffset == null || anchoredTopOffset.isFinite() && anchoredTopOffset in minimumAnchorOffset..14_400f &&
            widthPolicy == PdfTableWidthPolicy.FIXED && alignment == PdfTableAlignment.LEFT) {
            if (pageRelativeTopOffset != null) "Invalid page-relative table position" else "Invalid text-relative table position"
        }
        require(pageRelativeTopOffset == null || fullWidthAnchorWrap) { "A page-relative table requires full-width wrapping" }
        require(!fullWidthAnchorWrap || anchoredTopOffset != null && !reserveAnchoredTableSpace) {
            "Full-width anchor wrap requires positioned flow without reserved height"
        }
        require(!reflowEarlierText || fullWidthAnchorWrap && textRelativeTopOffset != null && textRelativeTopOffset < 0f) {
            "Reflow of earlier body text requires a negative text-relative wrapping table position"
        }
        require(sideAnchorClearance == null || sideAnchorClearance in 0f..72f && textRelativeTopOffset != null &&
            !reserveAnchoredTableSpace && !fullWidthAnchorWrap) { "Side wrapping requires a text-relative table and bounded clearance" }
        if (this.rows.any { it.continuationParagraph != null }) {
            val origin = this.rows.first().cells.singleOrNull()
            require(this.columnWidths.size == 1 && this.rows.size == 2 && this.rows.last().continuationParagraph != null &&
                origin?.rowSpan == 2 && origin.verticalAlignment == PdfVerticalAlignment.TOP &&
                origin.blocks.all { it is PdfParagraph } && repeatedHeaderRows == 0) {
                "A measured vertical continuation requires one top-aligned cell spanning two rows"
            }
        }
        val grid = placements()
        val horizontalMargins = cellMargins.left + cellMargins.right
        if (widthPolicy == PdfTableWidthPolicy.FIXED && !variedMargins && this.columnWidths.any { it <= horizontalMargins }) {
            // A saved grid column can be narrower than the margins when it is always inside a spanning cell.
            require(grid.all { placement ->
                val end = placement.column + placement.cell.columnSpan
                this.columnWidths.subList(placement.column, end).sum() > horizontalMargins
            }) { "Invalid table widths" }
        }
    }


}

data class PdfMargins(val top: Float, val right: Float, val bottom: Float, val left: Float) {
    init { require(listOf(top, right, bottom, left).all { it.isFinite() && it >= 0 }) { "Margins must be finite and nonnegative" } }
}

/** Dimensions are in points, with a top-left content origin. */
data class PdfPage(val width: Float, val height: Float, val margins: PdfMargins) {
    init {
        require(width.isFinite() && height.isFinite() && width in 1f..14_400f && height in 1f..14_400f) { "Invalid page dimensions" }
        require(margins.left + margins.right < width && margins.top + margins.bottom < height) { "Margins leave no content area" }
    }
}

sealed interface PdfBlock { val semantics: PdfBlockSemantics? get() = null }

enum class PdfBoxAnchor { PAGE, PARAGRAPH }
enum class PdfBoxWrap { NONE, TOP_BOTTOM, BOTH }

/** Insets from a frame's measured outer rectangle for text wrapping, as fractions of its width or height. */
data class PdfRectangularWrapInsets(val top: Float, val right: Float, val bottom: Float, val left: Float) {
    init {
        require(listOf(top, right, bottom, left).all { it.isFinite() && it >= 0f } &&
            left + right < 1f && top + bottom < 1f) { "Frame wrap insets leave no exclusion area" }
    }
}

/** Size an unrotated frame after template evaluation. */
enum class PdfTextBoxAutoFit { HEIGHT, WIDTH_AND_HEIGHT }

/** Optional alignment to a physical page edge after the frame dimensions are known. */
data class PdfTextBoxPageAlignment(
    val horizontal: PdfAlignment?,
    val vertical: PdfVerticalAlignment?,
) {
    init {
        require(horizontal != null || vertical != null) { "Select a page alignment axis" }
        require(horizontal != PdfAlignment.JUSTIFY) { "Physical horizontal alignment cannot be justified" }
    }
}
enum class PdfVerticalAlignment { TOP, CENTER, BOTTOM }

/** Positioned on the anchor's page; clockwise rotation is around the frame center. */
/** A stroked rectangle within a text frame, measured from the frame's upper-left corner. */
data class PdfFrameOutline(val left: Float, val top: Float, val width: Float, val height: Float, val border: PdfBorder) {
    init {
        require(left in 0f..14_400f && top in 0f..14_400f && width in .1f..14_400f && height in .1f..14_400f) {
            "Invalid frame outline bounds"
        }
    }
}

class PdfTextBox private constructor(
    val left: Float, val top: Float, val width: Float, val height: Float,
    paragraphs: List<PdfParagraph>, val anchor: PdfBoxAnchor,
    val rotation: Float, val padding: PdfMargins,
    val fill: PdfColor?, val border: PdfBorder?,
    val verticalAlignment: PdfVerticalAlignment,
    val wrap: PdfBoxWrap,
    override val semantics: PdfBlockSemantics?,
    val drawingOrder: PdfDrawingOrder?,
    val autoFit: PdfTextBoxAutoFit?,
    val pageAlignment: PdfTextBoxPageAlignment?,
    val visibleTextOverflow: Boolean,
    val inlineParagraph: PdfParagraph?,
    val inlinePadding: PdfMargins,
    val wrapPadding: PdfMargins,
    /** Semantic ID of the body paragraph that determines the anchor page and vertical origin. */
    val anchorParagraphId: String?,
    val wrapInsets: PdfRectangularWrapInsets? = null,
    val cornerRadius: Float = 0f,
    val backgroundPath: PdfFillPath? = null,
    val leadingTable: PdfTable? = null,
    val pictureRightOverflow: Float = 0f,
    val frameOutline: PdfFrameOutline? = null,
) : PdfBlock {

    @JvmOverloads constructor(left: Float, top: Float, width: Float, height: Float,
        paragraphs: List<PdfParagraph>, anchor: PdfBoxAnchor = PdfBoxAnchor.PARAGRAPH,
        rotation: Float = 0f, padding: PdfMargins = PdfMargins(3f, 6f, 3f, 6f),
        fill: PdfColor? = null, border: PdfBorder? = null,
        verticalAlignment: PdfVerticalAlignment = PdfVerticalAlignment.TOP, wrap: PdfBoxWrap = PdfBoxWrap.NONE,
        semantics: PdfBlockSemantics? = null,
    ) : this(left, top, width, height, paragraphs, anchor, rotation, padding, fill, border, verticalAlignment, wrap, semantics, null, null, null, false, null, noInlinePadding, noInlinePadding, null)

    fun withDrawingOrder(order: PdfDrawingOrder?): PdfTextBox = PdfTextBox(left, top, width, height, paragraphs,
        anchor, rotation, padding, fill, border, verticalAlignment, wrap, semantics, order, autoFit, pageAlignment, visibleTextOverflow, inlineParagraph, inlinePadding, wrapPadding, anchorParagraphId, wrapInsets, cornerRadius, backgroundPath, leadingTable, pictureRightOverflow, frameOutline)

    fun withAutoFit(mode: PdfTextBoxAutoFit?): PdfTextBox = PdfTextBox(left, top, width, height, paragraphs,
        anchor, rotation, padding, fill, border, verticalAlignment, wrap, semantics, drawingOrder, mode, pageAlignment, visibleTextOverflow, inlineParagraph, inlinePadding, wrapPadding, anchorParagraphId, wrapInsets, cornerRadius, backgroundPath, leadingTable, pictureRightOverflow, frameOutline)

    fun withPageAlignment(alignment: PdfTextBoxPageAlignment?): PdfTextBox = PdfTextBox(left, top, width, height, paragraphs,
        anchor, rotation, padding, fill, border, verticalAlignment, wrap, semantics, drawingOrder, autoFit, alignment, visibleTextOverflow, inlineParagraph, inlinePadding, wrapPadding, anchorParagraphId, wrapInsets, cornerRadius, backgroundPath, leadingTable, pictureRightOverflow, frameOutline)

    /** Permit text beyond the frame's inner padding when its placement can safely retain the overflow. */
    fun withVisibleTextOverflow(enabled: Boolean): PdfTextBox = PdfTextBox(left, top, width, height, paragraphs,
        anchor, rotation, padding, fill, border, verticalAlignment, wrap, semantics, drawingOrder, autoFit, pageAlignment, enabled, inlineParagraph, inlinePadding, wrapPadding, anchorParagraphId, wrapInsets, cornerRadius, backgroundPath, leadingTable, pictureRightOverflow, frameOutline)

    /** Additional clearance around the frame's text exclusion, in points. */
    fun withWrapPadding(padding: PdfMargins): PdfTextBox = PdfTextBox(left, top, width, height, paragraphs,
        anchor, rotation, this.padding, fill, border, verticalAlignment, wrap, semantics, drawingOrder, autoFit,
        pageAlignment, visibleTextOverflow, inlineParagraph, inlinePadding, padding, anchorParagraphId, wrapInsets, cornerRadius, backgroundPath, leadingTable, pictureRightOverflow, frameOutline)

    fun withWrapInsets(insets: PdfRectangularWrapInsets?): PdfTextBox = if (insets == wrapInsets) this else
        PdfTextBox(left, top, width, height, paragraphs, anchor, rotation, padding, fill, border, verticalAlignment,
            wrap, semantics, drawingOrder, autoFit, pageAlignment, visibleTextOverflow, inlineParagraph, inlinePadding,
            wrapPadding, anchorParagraphId, insets, cornerRadius, backgroundPath, leadingTable, pictureRightOverflow, frameOutline)

    fun withAnchorParagraph(id: String?): PdfTextBox = if (id == anchorParagraphId) this else
        PdfTextBox(left, top, width, height, paragraphs, anchor, rotation, padding, fill, border, verticalAlignment,
            wrap, semantics, drawingOrder, autoFit, pageAlignment, visibleTextOverflow, inlineParagraph, inlinePadding, wrapPadding, id, wrapInsets, cornerRadius, backgroundPath, leadingTable, pictureRightOverflow, frameOutline)

    /** The radius of the outer frame corners in points. */
    fun withCornerRadius(radius: Float): PdfTextBox = if (radius == cornerRadius) this else
        PdfTextBox(left, top, width, height, paragraphs, anchor, rotation, padding, fill, border, verticalAlignment,
            wrap, semantics, drawingOrder, autoFit, pageAlignment, visibleTextOverflow, inlineParagraph, inlinePadding,
            wrapPadding, anchorParagraphId, wrapInsets, radius, backgroundPath, leadingTable, pictureRightOverflow, frameOutline)

    /** Paint an opaque outline instead of a rectangular background, clipped to the fixed frame. */
    fun withBackgroundPath(path: PdfFillPath?): PdfTextBox = if (path == backgroundPath) this else
        PdfTextBox(left, top, width, height, paragraphs, anchor, rotation, padding, fill, border, verticalAlignment,
            wrap, semantics, drawingOrder, autoFit, pageAlignment, visibleTextOverflow, inlineParagraph, inlinePadding,
            wrapPadding, anchorParagraphId, wrapInsets, cornerRadius, path, leadingTable, pictureRightOverflow, frameOutline)

    /** Paint an independent rectangular outline inside this fixed frame. */
    fun withFrameOutline(outline: PdfFrameOutline?): PdfTextBox = if (outline == frameOutline) this else
        PdfTextBox(left, top, width, height, paragraphs, anchor, rotation, padding, fill, border, verticalAlignment,
            wrap, semantics, drawingOrder, autoFit, pageAlignment, visibleTextOverflow, inlineParagraph, inlinePadding,
            wrapPadding, anchorParagraphId, wrapInsets, cornerRadius, backgroundPath, leadingTable, pictureRightOverflow, outline)

    /** A table printed before the frame's paragraphs. */
    fun withLeadingTable(table: PdfTable?): PdfTextBox = if (table == leadingTable) this else
        PdfTextBox(left, top, width, height, paragraphs, anchor, rotation, padding, fill, border, verticalAlignment,
            wrap, semantics, drawingOrder, autoFit, pageAlignment, visibleTextOverflow, inlineParagraph, inlinePadding,
            wrapPadding, anchorParagraphId, wrapInsets, cornerRadius, backgroundPath, table, pictureRightOverflow, frameOutline)

    /** Saved clearance to the right of a fixed frame for a standalone picture, in points. */
    fun withPictureRightOverflow(points: Float): PdfTextBox = if (points == pictureRightOverflow) this else
        PdfTextBox(left, top, width, height, paragraphs, anchor, rotation, padding, fill, border, verticalAlignment,
            wrap, semantics, drawingOrder, autoFit, pageAlignment, visibleTextOverflow, inlineParagraph, inlinePadding,
            wrapPadding, anchorParagraphId, wrapInsets, cornerRadius, backgroundPath, leadingTable, points, frameOutline)

    internal val contentBlocks: List<PdfBlock>
        get() = leadingTable?.let { listOf(it) + paragraphs } ?: paragraphs

    internal fun resolvedSize(width: Float, height: Float): PdfTextBox = PdfTextBox(left, top, width, height, paragraphs,
        anchor, rotation, padding, fill, border, verticalAlignment, wrap, semantics, drawingOrder, null, pageAlignment, visibleTextOverflow, inlineParagraph, inlinePadding, wrapPadding, anchorParagraphId, wrapInsets, cornerRadius, backgroundPath, leadingTable, pictureRightOverflow, frameOutline)

    private companion object {
        val noInlinePadding = PdfMargins(0f, 0f, 0f, 0f)
    }

    /** A fixed-width body text frame occupying the only inline position in its paragraph. */
    @JvmOverloads
    fun withInlineParagraph(paragraph: PdfParagraph?, padding: PdfMargins = noInlinePadding): PdfTextBox =
        PdfTextBox(left, top, width, height, paragraphs, anchor, rotation, this.padding, fill, border, verticalAlignment,
            wrap, semantics, drawingOrder, autoFit, pageAlignment, visibleTextOverflow, paragraph, padding, wrapPadding, anchorParagraphId, wrapInsets, cornerRadius, backgroundPath, leadingTable, pictureRightOverflow, frameOutline)

    internal fun positionedInline(left: Float, top: Float): PdfTextBox =
        PdfTextBox(left, top, width, height, paragraphs, PdfBoxAnchor.PAGE, rotation, padding, fill, border,
            verticalAlignment, wrap, semantics, drawingOrder, autoFit, null, visibleTextOverflow, null, noInlinePadding, noInlinePadding, null,
            cornerRadius = cornerRadius, backgroundPath = backgroundPath, leadingTable = leadingTable, pictureRightOverflow = pictureRightOverflow, frameOutline = frameOutline)

    val paragraphs: List<PdfParagraph> = Collections.unmodifiableList(ArrayList(paragraphs))
    internal val isQuarterTurnParagraphLabel: Boolean
        get() = anchor == PdfBoxAnchor.PARAGRAPH && wrap == PdfBoxWrap.NONE && autoFit == null &&
            rotation in setOf(-90f, 90f) && fill == null && border == null && backgroundPath == null

    init {
        require(listOf(left, top, width, height, rotation).all { it.isFinite() }) { "Invalid frame geometry" }
        require(left in -14_400f..14_400f && top in -14_400f..14_400f && width in 1f..14_400f && height in 1f..14_400f && rotation in -360f..360f) { "Invalid frame bounds" }
        require(padding.left + padding.right < width && padding.top + padding.bottom < height) { "Frame padding leaves no content area" }
        require(this.paragraphs.size in 1..128) { "Invalid frame paragraph count" }
        require(pictureRightOverflow.isFinite() && pictureRightOverflow in 0f..1f) { "Invalid frame picture clearance" }
        require(wrap == PdfBoxWrap.NONE || rotation == 0f && top >= 0) { "Unsupported frame wrapping policy" }
        require(autoFit == null || rotation == 0f &&
            (wrap == PdfBoxWrap.NONE || autoFit == PdfTextBoxAutoFit.HEIGHT &&
                (wrap == PdfBoxWrap.BOTH || wrap == PdfBoxWrap.TOP_BOTTOM && anchor == PdfBoxAnchor.PARAGRAPH))) {
            "Unsupported frame autofit geometry"
        }
        require((wrap == PdfBoxWrap.BOTH || wrapPadding.left == 0f && wrapPadding.right == 0f) &&
            (wrapPadding == noInlinePadding || wrap != PdfBoxWrap.NONE) &&
            wrapPadding.top + height + wrapPadding.bottom <= 14_400f &&
            wrapPadding.left + width + wrapPadding.right <= 14_400f) { "Invalid frame wrap clearance" }
        require(wrapInsets == null || wrap == PdfBoxWrap.BOTH) { "Frame wrap insets require side wrapping" }
        require(cornerRadius.isFinite() && cornerRadius in 0f..minOf(width, height) / 2f &&
            (cornerRadius == 0f || wrap == PdfBoxWrap.NONE && autoFit == null && rotation == 0f)) {
            "Rounded frames require fixed unrotated geometry with no text wrapping around the frame"
        }
        require(backgroundPath == null || fill != null && autoFit == null && rotation == 0f && cornerRadius == 0f &&
            (wrap == PdfBoxWrap.NONE || wrap == PdfBoxWrap.TOP_BOTTOM && anchor == PdfBoxAnchor.PARAGRAPH)) {
            "A filled path requires a fixed unrotated frame without side wrapping or a corner radius"
        }
        frameOutline?.let { outline ->
            val bleed = outline.border.width / 2f
            require(autoFit == null && rotation == 0f && inlineParagraph == null && wrap != PdfBoxWrap.BOTH &&
                outline.left >= bleed - .001f && outline.top >= bleed - .001f &&
                outline.left + outline.width + bleed <= width + .001f && outline.top + outline.height + bleed <= height + .001f) {
                "The outline must fit inside a fixed unrotated frame"
            }
        }
        if (backgroundPath != null && border != null) {
            val inset = border.width / 2f
            fun withinStrokeBounds(point: PdfPathPoint): Boolean =
                point.x >= inset - .001f && point.x <= width - inset + .001f &&
                    point.y >= inset - .001f && point.y <= height - inset + .001f
            require(withinStrokeBounds(backgroundPath.start) && backgroundPath.segments.all { segment ->
                withinStrokeBounds(segment.end) && (segment !is PdfFillPathSegment.CubicTo ||
                    withinStrokeBounds(segment.firstControl) && withinStrokeBounds(segment.secondControl))
            }) { "A path stroke must fit inside the frame bounds" }
        }
        require(inlineParagraph == null || anchor == PdfBoxAnchor.PARAGRAPH && left == 0f && top == 0f &&
            wrap == PdfBoxWrap.NONE && rotation == 0f && pageAlignment == null &&
            (autoFit == null || autoFit == PdfTextBoxAutoFit.HEIGHT && border == null && cornerRadius == 0f &&
                backgroundPath == null && verticalAlignment == PdfVerticalAlignment.TOP) &&
            (!visibleTextOverflow || verticalAlignment == PdfVerticalAlignment.TOP)) {
            "Inline text frames require fixed unrotated geometry"
        }
        require(inlineParagraph == null || inlineParagraph.listLabel == null && inlineParagraph.anchoredImages.isEmpty() &&
            inlineParagraph.runs.all { it is PdfTextRun && it.text.isBlank() } &&
            inlineParagraph.endDestinations.isEmpty() && inlineParagraph.background == null &&
            inlineParagraph.borders == null && inlineParagraph.lines.isEmpty() && inlineParagraph.contents == null) {
            "Inline text frames require an otherwise empty paragraph"
        }
        require(!visibleTextOverflow || autoFit == null && rotation == 0f &&
            (wrap == PdfBoxWrap.NONE || wrap == PdfBoxWrap.TOP_BOTTOM && anchor == PdfBoxAnchor.PARAGRAPH &&
                verticalAlignment == PdfVerticalAlignment.TOP)) {
            "Visible text overflow requires an unrotated fixed text frame"
        }
        anchorParagraphId?.let {
            requireSemanticId(it)
            val fixedPageArtwork = wrap == PdfBoxWrap.NONE && backgroundPath != null
            require((anchor == PdfBoxAnchor.PARAGRAPH || wrap == PdfBoxWrap.BOTH && autoFit == null || fixedPageArtwork) &&
                (rotation == 0f || isQuarterTurnParagraphLabel) &&
                autoFit != PdfTextBoxAutoFit.WIDTH_AND_HEIGHT && inlineParagraph == null) {
                "A body paragraph anchor requires a supported text frame with a fixed width"
            }
        }
        require(pageAlignment == null || anchor == PdfBoxAnchor.PAGE && wrap == PdfBoxWrap.NONE && rotation == 0f) {
            "Physical page alignment requires an unrotated page frame"
        }
    }
}

enum class PdfAlignment { LEFT, CENTER, RIGHT, JUSTIFY }

/** Physical geometry and body-flow keep rules; exact line boxes use an experimental 80% baseline.
 * Keep flags default off in the neutral model; readers resolve their source-format defaults.
 */
data class PdfParagraphFormat @JvmOverloads constructor(
    val alignment: PdfAlignment = PdfAlignment.LEFT,
    val leftIndent: Float = 0f,
    val rightIndent: Float = 0f,
    val firstLineIndent: Float = 0f,
    val exactLineHeight: Float? = null,
    val collapseSpacing: Boolean = false,
    val keepWithNext: Boolean = false,
    val keepLines: Boolean = false,
    val widowControl: Boolean = false,
    val pageBreakBefore: Boolean = false,
    val outlineLevel: Int? = null,
    val tabs: PdfTabSettings? = null,
    val automaticLineSpacing: PdfAutomaticLineSpacing? = null,
    /** Explicit bidi base direction; null preserves the original simple-text profile. */
    val textDirection: PdfTextDirection? = null,
) {
    init {
        require(exactLineHeight == null || automaticLineSpacing == null) { "Conflicting line policies" }
        require(outlineLevel == null || outlineLevel in 0..8) { "Invalid outline level" }
        require(listOf(leftIndent, rightIndent).all { it.isFinite() && it in -14_400f..14_400f }) { "Invalid paragraph indentation" }
        require(firstLineIndent.isFinite() && firstLineIndent in -14_400f..14_400f) { "Invalid first-line indentation" }
        require(exactLineHeight == null || exactLineHeight.isFinite() && exactLineHeight in 1f..14_400f) { "Invalid exact line height" }
    }
}

sealed interface PdfInline
/** Inline object padding contributes to advance and line metrics without stretching its pixels. */
class PdfImageRun private constructor(val image: PdfImage, val padding: PdfMargins, val clipToLine: Boolean,
    val baselineShift: Float) : PdfInline {

    constructor(image: PdfImage) : this(image, PdfMargins(0f, 0f, 0f, 0f), false, 0f)

    fun withPadding(padding: PdfMargins): PdfImageRun = PdfImageRun(image, padding, clipToLine, baselineShift)

    /** Limit painting to an exact line box while retaining source pixels and layout advances. */
    fun withLineClipping(enabled: Boolean): PdfImageRun = PdfImageRun(image, padding, enabled, baselineShift)

    /** Move the picture above or below the baseline in a clipped line. Positive values raise the picture. */
    fun withBaselineShift(points: Float): PdfImageRun =
        if (points == baselineShift) this else PdfImageRun(image, padding, clipToLine, points)

    fun copy(image: PdfImage = this.image): PdfImageRun = PdfImageRun(image, padding, clipToLine, baselineShift)

    operator fun component1(): PdfImage = image

    override fun equals(other: Any?): Boolean = other is PdfImageRun && image == other.image && padding == other.padding &&
        clipToLine == other.clipToLine && baselineShift == other.baselineShift

    override fun hashCode(): Int {
        val hash = if (padding == PdfMargins(0f, 0f, 0f, 0f)) image.hashCode() else 31 * image.hashCode() + padding.hashCode()
        val clipped = if (clipToLine) 31 * hash + true.hashCode() else hash
        return if (baselineShift == 0f) clipped else 31 * clipped + baselineShift.hashCode()
    }

    override fun toString(): String = "PdfImageRun(image=$image" +
        (if (padding == PdfMargins(0f, 0f, 0f, 0f)) "" else ", padding=$padding") +
        (if (clipToLine) ", clipToLine=true" else "") + (if (baselineShift == 0f) "" else ", baselineShift=$baselineShift") + ")"

    init {
        require(image.width + padding.left + padding.right <= 14_400f && image.height + padding.top + padding.bottom <= 14_400f) { "Inline image padding exceeds layout limits" }
        require(baselineShift in -200f..200f) { "Invalid inline image baseline shift" }
    }

}
/** Decimal fields resolved after body pagination, within fixed reserved page bands. */
sealed interface PdfPageField : PdfInline { val style: PdfTextStyle }
data class PdfPageNumber(override val style: PdfTextStyle) : PdfPageField
data class PdfPageCount(override val style: PdfTextStyle) : PdfPageField
data class PdfSequencePageCount(override val style: PdfTextStyle) : PdfPageField

/** In a page band, choose between a decorated decimal page number and literal text. */
data class PdfConditionalPageNumber(
    override val style: PdfTextStyle,
    val page: Int,
    val showNumberOnMatch: Boolean,
    val prefix: String,
    val suffix: String,
    val otherText: String,
) : PdfPageField {
    init {
        require(page in 0..9_999 && prefix.length + suffix.length <= 80 && otherText.length <= 80 &&
            listOf(prefix, suffix, otherText).none { it.any(Char::isISOControl) }) { "Invalid conditional page field" }
    }

    internal val maximumTextLength: Int get() = maxOf(prefix.length + 5 + suffix.length, otherText.length)
}

/** Prohibit specific characters at the start or end of an automatically wrapped East Asian line. */
data class PdfEastAsianLineBreakRules(val cannotStartLine: String = "", val cannotEndLine: String = "") {
    init {
        require(listOf(cannotStartLine, cannotEndLine).all { list ->
            list.length <= 512 && list.codePoints().noneMatch { point ->
                Character.isISOControl(point) || Character.isWhitespace(point) || point in 0xD800..0xDFFF
            }
        }) { "Invalid East Asian line-break characters" }
    }

    private val starts = cannotStartLine.codePoints().toArray().toSet()
    private val ends = cannotEndLine.codePoints().toArray().toSet()

    internal fun permitsBoundary(left: Int, right: Int): Boolean = left !in ends && right !in starts
}

/** Automatic spacing in points at the boundary between East Asian text and an ASCII number. */
data class PdfEastAsianNumberSpacing(val beforeNumber: Float, val afterNumber: Float) {
    init {
        require(beforeNumber in 0f..72f && afterNumber in 0f..72f) { "Invalid East Asian number spacing" }
    }
}

/** Automatic spacing in points at the boundary between East Asian text and a Latin letter. */
data class PdfEastAsianLatinSpacing(val beforeLatin: Float, val afterLatin: Float) {
    init {
        require(beforeLatin in 0f..72f && afterLatin in 0f..72f) { "Invalid East Asian Latin spacing" }
    }
}

class PdfParagraph private constructor(
    runs: List<PdfInline>,
    val spaceBefore: Float,
    val spaceAfter: Float,
    val format: PdfParagraphFormat,
    val listLabel: PdfListLabel?,
    anchoredImages: List<PdfAnchoredImage>,
    override val semantics: PdfBlockSemantics?,
    val contents: PdfContents?,
    decoration: Decoration,
) : PdfBlock {
    private data class Decoration(val borders: PdfParagraphBorders?, val lines: List<PdfLineDrawing>,
        val spacing: PdfParagraphSpacing = PdfParagraphSpacing(), val pageOffset: PdfParagraphPageOffset? = null,
        val minimumLineStyle: PdfTextStyle? = null, val minimumLineHeight: Float? = null,
        val underlineTrailingSpaces: Boolean? = null, val paragraphMarkStyle: PdfTextStyle? = null,
        val breakLongWords: Boolean = false, val background: PdfColor? = null,
        val endDestinations: List<PdfDestination> = emptyList(), val lineGridPitch: Float? = null,
        val justifySoftLineBreaks: Boolean = true, val eastAsianCharacterWrapping: Boolean = false,
        val explicitLineBreaksOnly: Boolean = false, val cellRectangle: PdfCellRectangle? = null,
        val pictureSpacingStyle: PdfTextStyle? = null, val justifiedSpaceCompression: Float = 0f,
        val wrapOverwideLeadingSpaces: Boolean = false, val cellPaths: List<PdfCellPath> = emptyList(),
        val listMarkerAffectsLineHeight: Boolean = true, val eastAsianLineBreakRules: PdfEastAsianLineBreakRules? = null,
        val eastAsianNumberSpacing: PdfEastAsianNumberSpacing? = null,
        val eastAsianLatinSpacing: PdfEastAsianLatinSpacing? = null,
        val inlineFrameMarginOverflow: Boolean = false, val hangingEastAsianPunctuation: Boolean = false,
        val hangingEastAsianTerminalMarks: Boolean = false,
        val centeredListMarker: Boolean = false, val eastAsianPunctuationCompression: Boolean = false,
        val eastAsianPunctuationCompressionFactor: Float = 1f, val balanceEastAsianSpaceWidth: Boolean = false,
        val centeredEastAsianPunctuation: Boolean = false)
    /** Original constructors and Kotlin default-argument bridge remain binary compatible. */
    @JvmOverloads constructor(runs: List<PdfInline>, spaceBefore: Float = 0f, spaceAfter: Float = 8f,
        format: PdfParagraphFormat = PdfParagraphFormat(), listLabel: PdfListLabel? = null,
        anchoredImages: List<PdfAnchoredImage> = emptyList(), semantics: PdfBlockSemantics? = null, contents: PdfContents? = null,
    ) : this(runs, spaceBefore, spaceAfter, format, listLabel, anchoredImages, semantics, contents, Decoration(null, emptyList()))

    @JvmOverloads constructor(runs: List<PdfInline>, spaceBefore: Float = 0f, spaceAfter: Float = 8f,
        format: PdfParagraphFormat = PdfParagraphFormat(), listLabel: PdfListLabel? = null,
        anchoredImages: List<PdfAnchoredImage> = emptyList(), semantics: PdfBlockSemantics? = null, contents: PdfContents? = null,
        borders: PdfParagraphBorders?, lines: List<PdfLineDrawing> = emptyList(),
    ) : this(runs, spaceBefore, spaceAfter, format, listLabel, anchoredImages, semantics, contents, Decoration(borders, lines))

    private val decoration = decoration.copy(
        lines = Collections.unmodifiableList(ArrayList(decoration.lines)),
        endDestinations = Collections.unmodifiableList(ArrayList(decoration.endDestinations)),
        cellPaths = Collections.unmodifiableList(ArrayList(decoration.cellPaths)),
    )

    val borders: PdfParagraphBorders? = decoration.borders
    val spacing: PdfParagraphSpacing = decoration.spacing
    val pageOffset: PdfParagraphPageOffset? = decoration.pageOffset
    val minimumLineStyle: PdfTextStyle? = decoration.minimumLineStyle
    val pictureSpacingStyle: PdfTextStyle? = decoration.pictureSpacingStyle
    val minimumLineHeight: Float? = decoration.minimumLineHeight
    val underlineTrailingSpaces: Boolean? = decoration.underlineTrailingSpaces
    val paragraphMarkStyle: PdfTextStyle? = decoration.paragraphMarkStyle
    val breakLongWords: Boolean = decoration.breakLongWords

    /** Optional vertical pitch for natural line boxes, in points. */
    val lineGridPitch: Float? = decoration.lineGridPitch

    fun withLineGridPitch(points: Float?): PdfParagraph =
        if (points == lineGridPitch) this else withDecoration(decoration.copy(lineGridPitch = points))

    /** Whether a soft line break expands the preceding line in a justified paragraph. */
    val justifySoftLineBreaks: Boolean = decoration.justifySoftLineBreaks

    fun withSoftLineBreakJustification(enabled: Boolean): PdfParagraph =
        if (enabled == justifySoftLineBreaks) this else withDecoration(decoration.copy(justifySoftLineBreaks = enabled))

    /** Maximum fraction of an ordinary interword space that a justified line may remove to fit. */
    val justifiedSpaceCompression: Float = decoration.justifiedSpaceCompression

    fun withJustifiedSpaceCompression(fraction: Float): PdfParagraph =
        if (fraction == justifiedSpaceCompression) this else withDecoration(decoration.copy(justifiedSpaceCompression = fraction))

    /** Let an overwide undecorated space prefix occupy one empty line in an ordinary body table cell. */
    val wrapOverwideLeadingSpaces: Boolean = decoration.wrapOverwideLeadingSpaces

    fun withOverwideLeadingSpaceWrapping(enabled: Boolean): PdfParagraph =
        if (enabled == wrapOverwideLeadingSpaces) this else withDecoration(decoration.copy(wrapOverwideLeadingSpaces = enabled))

    /** Let a single inline frame use the right margin while its geometry fits on the physical page. */
    internal val inlineFrameMarginOverflow: Boolean = decoration.inlineFrameMarginOverflow

    fun withInlineFrameMarginOverflow(enabled: Boolean): PdfParagraph =
        if (enabled == inlineFrameMarginOverflow) this else withDecoration(decoration.copy(inlineFrameMarginOverflow = enabled))

    /** Allow horizontal line breaks between full-width East Asian characters. */
    val eastAsianCharacterWrapping: Boolean = decoration.eastAsianCharacterWrapping

    fun withEastAsianCharacterWrapping(enabled: Boolean): PdfParagraph =
        if (enabled == eastAsianCharacterWrapping) this else withDecoration(decoration.copy(eastAsianCharacterWrapping = enabled))

    val eastAsianLineBreakRules: PdfEastAsianLineBreakRules? = decoration.eastAsianLineBreakRules

    fun withEastAsianLineBreakRules(rules: PdfEastAsianLineBreakRules?): PdfParagraph =
        if (rules == eastAsianLineBreakRules) this else withDecoration(decoration.copy(eastAsianLineBreakRules = rules))

    /** Allow fullwidth punctuation side bearings to shrink when an East Asian line needs room. */
    val eastAsianPunctuationCompression: Boolean = decoration.eastAsianPunctuationCompression

    fun withEastAsianPunctuationCompression(enabled: Boolean): PdfParagraph =
        if (enabled == eastAsianPunctuationCompression) this else withDecoration(decoration.copy(eastAsianPunctuationCompression = enabled))

    /** Fraction of the available punctuation side bearings that may be removed. */
    val eastAsianPunctuationCompressionFactor: Float = decoration.eastAsianPunctuationCompressionFactor

    fun withEastAsianPunctuationCompressionFactor(factor: Float): PdfParagraph {
        require(factor in 0f..1f) { "East Asian punctuation compression factor must be in 0..1" }
        return if (factor == eastAsianPunctuationCompressionFactor) this
            else withDecoration(decoration.copy(eastAsianPunctuationCompressionFactor = factor))
    }

    /** Compress centered comma and period glyphs on both sides and trim line endings first. */
    val centeredEastAsianPunctuation: Boolean = decoration.centeredEastAsianPunctuation

    fun withCenteredEastAsianPunctuation(enabled: Boolean): PdfParagraph =
        if (enabled == centeredEastAsianPunctuation) this else withDecoration(decoration.copy(centeredEastAsianPunctuation = enabled))

    /** Give ordinary spaces between or beside East Asian glyphs a half-em advance. */
    val balanceEastAsianSpaceWidth: Boolean = decoration.balanceEastAsianSpaceWidth

    fun withEastAsianSpaceWidthBalancing(enabled: Boolean): PdfParagraph =
        if (enabled == balanceEastAsianSpaceWidth) this else withDecoration(decoration.copy(balanceEastAsianSpaceWidth = enabled))

    val eastAsianNumberSpacing: PdfEastAsianNumberSpacing? = decoration.eastAsianNumberSpacing

    fun withEastAsianNumberSpacing(value: PdfEastAsianNumberSpacing?): PdfParagraph =
        if (value == eastAsianNumberSpacing) this else withDecoration(decoration.copy(eastAsianNumberSpacing = value))

    val eastAsianLatinSpacing: PdfEastAsianLatinSpacing? = decoration.eastAsianLatinSpacing

    fun withEastAsianLatinSpacing(value: PdfEastAsianLatinSpacing?): PdfParagraph =
        if (value == eastAsianLatinSpacing) this else withDecoration(decoration.copy(eastAsianLatinSpacing = value))

    /** Permit a fullwidth closing parenthesis or ideographic period to hang at a wrapped East Asian line edge. */
    val hangingEastAsianPunctuation: Boolean = decoration.hangingEastAsianPunctuation

    fun withHangingEastAsianPunctuation(enabled: Boolean): PdfParagraph =
        if (enabled == hangingEastAsianPunctuation) this else withDecoration(decoration.copy(hangingEastAsianPunctuation = enabled))

    /** Permit a fullwidth question or exclamation mark to hang at a wrapped East Asian line edge. */
    val hangingEastAsianTerminalMarks: Boolean = decoration.hangingEastAsianTerminalMarks

    fun withHangingEastAsianTerminalMarks(enabled: Boolean): PdfParagraph =
        if (enabled == hangingEastAsianTerminalMarks) this
        else withDecoration(decoration.copy(hangingEastAsianTerminalMarks = enabled))

    /** Require each explicit line to fit without additional wrapping, including resolved fields. */
    val explicitLineBreaksOnly: Boolean = decoration.explicitLineBreaksOnly

    fun withExplicitLineBreaksOnly(required: Boolean): PdfParagraph =
        if (required == explicitLineBreaksOnly) this else withDecoration(decoration.copy(explicitLineBreaksOnly = required))

    private fun withDecoration(value: Decoration): PdfParagraph =
        PdfParagraph(runs, spaceBefore, spaceAfter, format, listLabel, anchoredImages, semantics, contents, value)

    /** Opaque paragraph decoration, separate from individual run backgrounds. */
    val background: PdfColor? = decoration.background

    fun withBackground(color: PdfColor?): PdfParagraph = withDecoration(decoration.copy(background = color))

    /** A decorative rectangle anchored to the first line of this paragraph in a table cell. */
    val cellRectangle: PdfCellRectangle? get() = decoration.cellRectangle

    fun withCellRectangle(rectangle: PdfCellRectangle?): PdfParagraph =
        if (rectangle == cellRectangle) this else withDecoration(decoration.copy(cellRectangle = rectangle))

    val cellPaths: List<PdfCellPath> get() = decoration.cellPaths

    fun withCellPaths(paths: List<PdfCellPath>): PdfParagraph =
        if (paths == cellPaths) this else withDecoration(decoration.copy(cellPaths = paths))

    val listMarkerAffectsLineHeight: Boolean get() = decoration.listMarkerAffectsLineHeight

    /** Keep the painted marker on the text baseline while letting the body text determine its line box. */
    fun withListMarkerAffectsLineHeight(enabled: Boolean): PdfParagraph =
        if (enabled == listMarkerAffectsLineHeight) this else withDecoration(decoration.copy(listMarkerAffectsLineHeight = enabled))

    /** Align the list glyph to the vertical center of the first text line. */
    val centeredListMarker: Boolean get() = decoration.centeredListMarker

    fun withCenteredListMarker(enabled: Boolean): PdfParagraph =
        if (enabled == centeredListMarker) this else withDecoration(decoration.copy(centeredListMarker = enabled))

    /** Break an oversized unshaped word at grapheme boundaries after ordinary wrapping. */
    fun withLongWordBreaking(enabled: Boolean): PdfParagraph = withDecoration(decoration.copy(breakLongWords = enabled))

    /** Font metrics for an implicit empty final line following a line break. */
    fun withParagraphMarkStyle(style: PdfTextStyle?): PdfParagraph = withDecoration(decoration.copy(paragraphMarkStyle = style))

    /** Explicit trailing-space decoration; null keeps the paragraph's normal behavior. */
    fun withUnderlineTrailingSpaces(enabled: Boolean?): PdfParagraph = withDecoration(decoration.copy(underlineTrailingSpaces = enabled))

    /** Minimum natural line height in points; null retains the original line-spacing policy. */
    fun withMinimumLineHeight(points: Float?): PdfParagraph = withDecoration(decoration.copy(minimumLineHeight = points))

    /** Additive immutable policy; existing public constructors retain their binary descriptors. */
    fun withSpacing(spacing: PdfParagraphSpacing): PdfParagraph = copy(spacing = spacing)

    fun withPageOffset(offset: PdfParagraphPageOffset?): PdfParagraph = copy(pageOffset = offset)

    /** Nonprinting font metrics can establish a minimum automatic line box without styling the text. */
    fun withMinimumLineStyle(style: PdfTextStyle?): PdfParagraph = withDecoration(decoration.copy(minimumLineStyle = style))

    /** Use these text metrics to measure extra spacing after a standalone inline picture. */
    fun withPictureSpacingStyle(style: PdfTextStyle?): PdfParagraph = withDecoration(decoration.copy(pictureSpacingStyle = style))

    fun copy(runs: List<PdfInline> = this.runs, spaceBefore: Float = this.spaceBefore, spaceAfter: Float = this.spaceAfter,
        format: PdfParagraphFormat = this.format, listLabel: PdfListLabel? = this.listLabel,
        anchoredImages: List<PdfAnchoredImage> = this.anchoredImages, semantics: PdfBlockSemantics? = this.semantics,
        contents: PdfContents? = this.contents, borders: PdfParagraphBorders? = this.borders, lines: List<PdfLineDrawing> = this.lines,
        spacing: PdfParagraphSpacing = this.spacing, pageOffset: PdfParagraphPageOffset? = this.pageOffset,
    ): PdfParagraph = PdfParagraph(runs, spaceBefore, spaceAfter, format, listLabel, anchoredImages, semantics, contents,
        decoration.copy(borders = borders, lines = lines, spacing = spacing, pageOffset = pageOffset))

    /** Anchors names at the end of the final laid-out line without adding visible content. */
    val endDestinations: List<PdfDestination> = this.decoration.endDestinations

    fun withEndDestinations(destinations: List<PdfDestination>): PdfParagraph =
        withDecoration(decoration.copy(endDestinations = destinations))

    val runs: List<PdfInline> = Collections.unmodifiableList(ArrayList(runs))
    val anchoredImages: List<PdfAnchoredImage> = Collections.unmodifiableList(ArrayList(anchoredImages))
    val lines: List<PdfLineDrawing> = this.decoration.lines
    init {
        require(endDestinations.size <= 32 && endDestinations.map { it.name }.distinct().size == endDestinations.size) {
            "Invalid paragraph-end navigation anchors"
        }
        require(endDestinations.isEmpty() || contents == null && format.textDirection == null) {
            "Paragraph-end navigation requires ordinary left-to-right text"
        }
        require(minimumLineHeight == null || minimumLineHeight.isFinite() && minimumLineHeight in 0f..14_400f) { "Invalid minimum line height" }
        require(minimumLineHeight == null || format.exactLineHeight == null && format.automaticLineSpacing == null) { "Conflicting minimum line policy" }
        require(justifiedSpaceCompression in 0f..0.5f) { "Invalid justified space compression" }
        if (lineGridPitch != null) {
            val multiple = format.automaticLineSpacing?.multiple ?: 1f
            val standalonePicture = (this.runs.singleOrNull() as? PdfImageRun)?.let {
                multiple == 1f && anchoredImages.isEmpty() && it.baselineShift == 0f &&
                    it.padding.top == 0f && it.padding.bottom == 0f
            } == true
            require(lineGridPitch.isFinite() && lineGridPitch in 1f..14_400f &&
                format.exactLineHeight == null && multiple >= 1f && contents == null && format.textDirection == null &&
                (standalonePicture || this.runs.all {
                    it is PdfTextRun || it is PdfTab || it is PdfLineBreak ||
                        it is PdfPageBreak && !it.advancesColumn && it.followingParagraphMark == null
                })) {
                "Vertical line grids require ordinary natural-height text or a standalone inline picture"
            }
        }
        require(pageOffset == null || format.leftIndent + pageOffset.x >= 0 && format.rightIndent - pageOffset.x >= 0 &&
            format.leftIndent + format.firstLineIndent + pageOffset.x >= 0) { "Alternating offset exceeds paragraph indentation" }
        require(this.lines.size <= 32) { "Paragraph line budget exceeded" }
        require(cellPaths.size <= 8 && (cellPaths.isEmpty() || cellRectangle == null)) { "Invalid table-cell path inventory" }
        require(contents == null || borders == null && this.lines.isEmpty() && background == null && cellRectangle == null && cellPaths.isEmpty()) { "Contents markers cannot hide decorations" }
        require(this.anchoredImages.size <= 8) { "Anchored image budget exceeded" }
        require(this.runs.size in 1..1_000) { "A paragraph needs 1 to 1000 runs" }
        require(this.runs.count { it is PdfTab } <= 32) { "Paragraph tab budget exceeded" }
        require(spaceBefore.isFinite() && spaceAfter.isFinite() && spaceBefore in 0f..14_400f && spaceAfter in 0f..14_400f) { "Invalid paragraph spacing" }
        require(contents == null || this.runs.all { it is PdfTextRun && it.text.isBlank() } && listLabel == null && this.anchoredImages.isEmpty()) { "Contents markers cannot hide ordinary content" }
        require(contents == null || semantics == null || semantics.role == PdfSemanticRole.CONTENTS) { "Contents markers require contents semantics" }
        require(semantics == null || semantics.role in setOf(PdfSemanticRole.PARAGRAPH, PdfSemanticRole.HEADING, PdfSemanticRole.CAPTION, PdfSemanticRole.CONTENTS, PdfSemanticRole.CONTENTS_ENTRY)) { "Invalid paragraph semantics" }
    }
}

data class PdfColor(val red: Int, val green: Int, val blue: Int) {
    init { require(red in 0..255 && green in 0..255 && blue in 0..255) { "RGB components must be between 0 and 255" } }
}

/** Immutable value style. Explicit copy/components preserve the original six-property JVM API. */
enum class PdfUnderlinePattern { SOLID, DOTTED }

/** Underline descent from the baseline to its top edge, and thickness, in fractions of the font size. */
data class PdfUnderlineMetrics(val descent: Float, val thickness: Float) {
    init {
        require(descent in 0f..1f && thickness in .001f..1f && descent + thickness <= 1f) { "Invalid underline metrics" }
    }
}

/** An inline border around a group of text with a gap in PDF points. */
data class PdfRunBorder(val stroke: PdfBorder, val gap: Float = 0f) {
    init { require(gap.isFinite() && gap in 0f..31f) { "Invalid run border spacing" } }
}

enum class PdfHyphenationLanguage { GERMAN_1996 }

/** Optional word-break dictionary and uppercase policy for ordinary text. */
data class PdfAutomaticHyphenation(val language: PdfHyphenationLanguage, val allowCapitals: Boolean = true)

class PdfTextStyle private constructor(
    val fontId: String,
    val size: Float,
    val color: PdfColor,
    val languageTag: String?,
    val underline: Boolean,
    /** Positive values raise glyphs relative to the paragraph baseline; units are PDF points. */
    val baselineShift: Float,
    private val decoration: Decoration,
) {
    private data class Decoration(
        val strike: Boolean = false,
        val features: PdfFontFeatures = PdfFontFeatures(),
        val syntheticBold: Boolean = false,
        val characterSpacing: Float = 0f,
        val background: PdfColor? = null,
        val backgroundUsesFontMetrics: Boolean = false,
        val horizontalScale: Float = 1f,
        val lineMetricSize: Float? = null,
        val additionalLineLeading: Float = 0f,
        val underlineColor: PdfColor? = null,
        val thickUnderline: Boolean = false,
        val underlinePattern: PdfUnderlinePattern = PdfUnderlinePattern.SOLID,
        val underlineMetrics: PdfUnderlineMetrics? = null,
        val runBorder: PdfRunBorder? = null,
        val automaticHyphenation: PdfAutomaticHyphenation? = null,
        val eastAsianPunctuationKerning: Boolean = false,
        val eastAsianDashAndEllipsis: Boolean = false,
    )
    val strikethrough: Boolean get() = decoration.strike
    val fontFeatures: PdfFontFeatures get() = decoration.features

    /** Tighten adjacent fullwidth opening or closing punctuation by their unused ink bearings. */
    val eastAsianPunctuationKerning: Boolean get() = decoration.eastAsianPunctuationKerning

    fun withEastAsianPunctuationKerning(enabled: Boolean): PdfTextStyle =
        if (enabled == eastAsianPunctuationKerning) this else PdfTextStyle(fontId, size, color, languageTag, underline, baselineShift,
            decoration.copy(eastAsianPunctuationKerning = enabled))

    /** Distribute justification space between fullwidth dash and ellipsis glyphs. */
    val eastAsianDashAndEllipsis: Boolean get() = decoration.eastAsianDashAndEllipsis

    fun withEastAsianDashAndEllipsis(enabled: Boolean): PdfTextStyle =
        if (enabled == eastAsianDashAndEllipsis) this else PdfTextStyle(fontId, size, color, languageTag, underline, baselineShift,
            decoration.copy(eastAsianDashAndEllipsis = enabled))

    val syntheticBold: Boolean get() = decoration.syntheticBold

    /** Additional advance after each text character, in points; zero retains natural spacing. */
    val characterSpacing: Float get() = decoration.characterSpacing

    /** Opaque background behind the run's horizontal advance. */
    val background: PdfColor? get() = decoration.background

    /** Size the background using the font's natural metrics instead of the physical line box. */
    val backgroundUsesFontMetrics: Boolean get() = decoration.backgroundUsesFontMetrics

    fun withFontMetricBackground(enabled: Boolean): PdfTextStyle =
        if (enabled == backgroundUsesFontMetrics) this else PdfTextStyle(fontId, size, color, languageTag, underline, baselineShift,
            decoration.copy(backgroundUsesFontMetrics = enabled))

    /** Horizontal glyph and natural advance scale; point-based tracking and kerning remain separate. */
    val horizontalScale: Float get() = decoration.horizontalScale

    /** Optional nominal font size used for natural line metrics, in PDF points. */
    val lineMetricSize: Float? get() = decoration.lineMetricSize

    /** Extra natural line height in points, distributed equally above and below the baseline. */
    val additionalLineLeading: Float get() = decoration.additionalLineLeading

    /** An explicit underline color, or null to follow the text ink. */
    val underlineColor: PdfColor? get() = decoration.underlineColor

    /** A heavier painted underline with its top closer to the baseline. */
    val thickUnderline: Boolean get() = decoration.thickUnderline

    fun withThickUnderline(enabled: Boolean): PdfTextStyle =
        if (enabled == thickUnderline) this else PdfTextStyle(fontId, size, color, languageTag, underline, baselineShift,
            decoration.copy(thickUnderline = enabled))

    /** Pattern painted when underlining is enabled. */
    val underlinePattern: PdfUnderlinePattern get() = decoration.underlinePattern

    fun withUnderlinePattern(pattern: PdfUnderlinePattern): PdfTextStyle =
        if (pattern == underlinePattern) this else PdfTextStyle(fontId, size, color, languageTag, underline, baselineShift,
            decoration.copy(underlinePattern = pattern))

    /** Explicit underline geometry, or null to use the font metrics. */
    val underlineMetrics: PdfUnderlineMetrics? get() = decoration.underlineMetrics

    fun withUnderlineMetrics(metrics: PdfUnderlineMetrics?): PdfTextStyle =
        if (metrics == underlineMetrics) this else PdfTextStyle(fontId, size, color, languageTag, underline, baselineShift,
            decoration.copy(underlineMetrics = metrics))

    val automaticHyphenation: PdfAutomaticHyphenation? get() = decoration.automaticHyphenation

    fun withAutomaticHyphenation(policy: PdfAutomaticHyphenation?): PdfTextStyle =
        if (policy == automaticHyphenation) this else PdfTextStyle(fontId, size, color, languageTag, underline, baselineShift,
            decoration.copy(automaticHyphenation = policy))

    val runBorder: PdfRunBorder? get() = decoration.runBorder

    fun withRunBorder(border: PdfRunBorder?): PdfTextStyle =
        if (border == runBorder) this else PdfTextStyle(fontId, size, color, languageTag, underline, baselineShift,
            decoration.copy(runBorder = border))

    fun withUnderlineColor(color: PdfColor?): PdfTextStyle =
        if (color == underlineColor) this else PdfTextStyle(fontId, size, this.color, languageTag, underline, baselineShift,
            decoration.copy(underlineColor = color))

    fun withLineMetricSize(points: Float?): PdfTextStyle = PdfTextStyle(fontId, size, color, languageTag, underline, baselineShift,
        decoration.copy(lineMetricSize = points))

    fun withAdditionalLineLeading(points: Float): PdfTextStyle =
        if (points == additionalLineLeading) this else PdfTextStyle(fontId, size, color, languageTag, underline, baselineShift,
            decoration.copy(additionalLineLeading = points))

    fun withHorizontalScale(factor: Float): PdfTextStyle = PdfTextStyle(fontId, size, color, languageTag, underline, baselineShift,
        decoration.copy(horizontalScale = factor))

    fun withBackground(color: PdfColor?): PdfTextStyle = PdfTextStyle(fontId, size, this.color, languageTag, underline, baselineShift,
        decoration.copy(background = color))

    @JvmOverloads
    constructor(fontId: String, size: Float, color: PdfColor = PdfColor(0, 0, 0), languageTag: String? = null,
                underline: Boolean = false, baselineShift: Float = 0f) :
        this(fontId, size, color, languageTag, underline, baselineShift, Decoration())

    constructor(fontId: String, size: Float, color: PdfColor, languageTag: String?, underline: Boolean,
                baselineShift: Float, strikethrough: Boolean) :
        this(fontId, size, color, languageTag, underline, baselineShift, Decoration(strikethrough))

    fun withStrikethrough(value: Boolean): PdfTextStyle = PdfTextStyle(fontId, size, color, languageTag, underline, baselineShift, decoration.copy(strike = value))

    fun withFontFeatures(features: PdfFontFeatures): PdfTextStyle = PdfTextStyle(fontId, size, color, languageTag, underline, baselineShift, decoration.copy(features = features))

    /** Explicit fill-and-stroke emboldening; advances and font bytes remain unchanged. */
    fun withSyntheticBold(enabled: Boolean): PdfTextStyle = PdfTextStyle(fontId, size, color, languageTag, underline, baselineShift, decoration.copy(syntheticBold = enabled))

    fun withCharacterSpacing(points: Float): PdfTextStyle = PdfTextStyle(fontId, size, color, languageTag, underline, baselineShift,
        decoration.copy(characterSpacing = if (points == 0f) 0f else points))

    /** Keep Kotlin's original copy and copy$default descriptors, retaining additional decorations. */
    fun copy(fontId: String = this.fontId, size: Float = this.size, color: PdfColor = this.color,
             languageTag: String? = this.languageTag, underline: Boolean = this.underline,
             baselineShift: Float = this.baselineShift): PdfTextStyle =
        PdfTextStyle(fontId, size, color, languageTag, underline, baselineShift, decoration)

    operator fun component1(): String = fontId

    operator fun component2(): Float = size

    operator fun component3(): PdfColor = color

    operator fun component4(): String? = languageTag

    operator fun component5(): Boolean = underline

    operator fun component6(): Float = baselineShift

    operator fun component7(): Boolean = strikethrough

    operator fun component8(): PdfFontFeatures = fontFeatures

    override fun equals(other: Any?): Boolean = other is PdfTextStyle && fontId == other.fontId &&
        java.lang.Float.compare(size, other.size) == 0 && color == other.color && languageTag == other.languageTag &&
        underline == other.underline && java.lang.Float.compare(baselineShift, other.baselineShift) == 0 && strikethrough == other.strikethrough && fontFeatures == other.fontFeatures && syntheticBold == other.syntheticBold && java.lang.Float.compare(characterSpacing, other.characterSpacing) == 0 && background == other.background && horizontalScale == other.horizontalScale && lineMetricSize == other.lineMetricSize &&
        backgroundUsesFontMetrics == other.backgroundUsesFontMetrics &&
        additionalLineLeading == other.additionalLineLeading && underlineColor == other.underlineColor &&
        thickUnderline == other.thickUnderline && underlinePattern == other.underlinePattern &&
        underlineMetrics == other.underlineMetrics && runBorder == other.runBorder &&
        automaticHyphenation == other.automaticHyphenation && eastAsianDashAndEllipsis == other.eastAsianDashAndEllipsis

    override fun hashCode(): Int {
        var result = fontId.hashCode()
        result = 31 * result + size.hashCode(); result = 31 * result + color.hashCode()
        result = 31 * result + (languageTag?.hashCode() ?: 0); result = 31 * result + underline.hashCode()
        result = 31 * result + baselineShift.hashCode()
        if (strikethrough) result = 31 * result + true.hashCode()
        if (fontFeatures.active) result = 31 * result + fontFeatures.hashCode()
        if (characterSpacing != 0f) result = 31 * result + characterSpacing.hashCode()
        if (background != null) result = 31 * result + background.hashCode()
        if (backgroundUsesFontMetrics) result = 31 * result + true.hashCode()
        if (eastAsianDashAndEllipsis) result = 31 * result + true.hashCode()
        if (horizontalScale != 1f) result = 31 * result + horizontalScale.hashCode()
        if (lineMetricSize != null) result = 31 * result + lineMetricSize.hashCode()
        if (additionalLineLeading != 0f) result = 31 * result + additionalLineLeading.hashCode()
        if (underlineColor != null) result = 31 * result + underlineColor.hashCode()
        if (thickUnderline) result = 31 * result + true.hashCode()
        if (underlinePattern != PdfUnderlinePattern.SOLID) result = 31 * result + underlinePattern.hashCode()
        if (underlineMetrics != null) result = 31 * result + underlineMetrics.hashCode()
        if (runBorder != null) result = 31 * result + runBorder.hashCode()
        if (automaticHyphenation != null) result = 31 * result + automaticHyphenation.hashCode()
        return if (syntheticBold) 31 * result + true.hashCode() else result
    }

    override fun toString(): String = "PdfTextStyle(fontId=$fontId, size=$size, color=$color, languageTag=$languageTag, underline=$underline, baselineShift=$baselineShift" +
        (if (strikethrough) ", strikethrough=true" else "") + (if (fontFeatures.active) ", fontFeatures=$fontFeatures" else "") + (if (syntheticBold) ", syntheticBold=true" else "") + (if (characterSpacing != 0f) ", characterSpacing=$characterSpacing" else "") + (background?.let { ", background=$it" } ?: "") + (if (horizontalScale != 1f) ", horizontalScale=$horizontalScale" else "") + (lineMetricSize?.let { ", lineMetricSize=$it" } ?: "") +
        (if (backgroundUsesFontMetrics) ", backgroundUsesFontMetrics=true" else "") +
        (if (eastAsianDashAndEllipsis) ", eastAsianDashAndEllipsis=true" else "") +
        (if (additionalLineLeading != 0f) ", additionalLineLeading=$additionalLineLeading" else "") +
        (underlineMetrics?.let { ", underlineMetrics=$it" } ?: "") +
        (runBorder?.let { ", runBorder=$it" } ?: "") + (automaticHyphenation?.let { ", automaticHyphenation=$it" } ?: "") + ")"

    init {
        require(languageTag == null || languageTag.length <= 64 && languageTag.matches(Regex("[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8})*"))) { "Invalid text language tag" }
        require(fontId.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "Invalid font ID" }
        require(size.isFinite() && size in 1f..200f) { "Invalid font size" }
        require(lineMetricSize?.let { it.isFinite() && it in 1f..200f } != false) { "Invalid line metric size" }
        require(additionalLineLeading.isFinite() && additionalLineLeading in 0f..200f) { "Invalid additional line leading" }
        require(baselineShift.isFinite() && baselineShift in -200f..200f) { "Invalid baseline shift" }
        require(characterSpacing.isFinite() && characterSpacing in -14_400f..14_400f) { "Invalid character spacing" }
        require(horizontalScale.isFinite() && horizontalScale in .01f..6f) { "Invalid horizontal text scale" }
    }
}

data class PdfTextRun @JvmOverloads constructor(val text: String, val style: PdfTextStyle, val navigation: PdfTextNavigation? = null, val semantics: PdfSpanSemantics? = null) : PdfInline {
    init {
        require(text.isNotEmpty() && text.length <= 100_000) { "A text run must contain bounded nonempty text" }
        require(navigation?.destinations.isNullOrEmpty() || text.isNotBlank()) { "Destination requires visible text" }
    }
}

/** Caller-supplied standalone TrueType font. IDs never select files or host font families. */
enum class PdfFontEmbedding { SUBSET, FULL }

class PdfFont @JvmOverloads constructor(val id: String, bytes: ByteArray, val embedding: PdfFontEmbedding = PdfFontEmbedding.SUBSET) {
    private val content: ByteArray
    init {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "Invalid font ID" }
        require(bytes.size in 1..8_388_608) { "Font exceeds the foundation limit" }
        content = bytes.copyOf()
    }

    fun bytes(): ByteArray = content.copyOf()

    internal val byteSize: Int get() = content.size
}

/** Embedded raster bytes and explicit physical dimensions; no external resource lookup. */
class PdfImage private constructor(
    private val content: ByteArray, val width: Float, val height: Float, val crop: PdfImageCrop,
    override val semantics: PdfBlockSemantics?, private val pixelDimensions: Pair<Int, Int>?,
    private val imageIdentity: Any,
) : PdfBlock {
    @get:JvmSynthetic
    internal val rasterIdentity: Any get() = imageIdentity

    @get:JvmSynthetic
    internal val jpegDimensions: Pair<Int, Int>? get() = pixelDimensions

    @JvmOverloads
    constructor(bytes: ByteArray, width: Float, height: Float, crop: PdfImageCrop = PdfImageCrop(), semantics: PdfBlockSemantics? = null) :
        this(copyPng(bytes), width, height, crop, semantics, null, Any())

    companion object {
        private fun copyPng(bytes: ByteArray): ByteArray {
            require(bytes.size in 24..4_194_304) { "PNG exceeds the foundation limit" }
            return bytes.copyOf()
        }

        /** Preserve a bounded, opaque baseline JFIF raster while stripping non-image metadata. */
        @JvmStatic
        @JvmOverloads
        fun fromBaselineJfif(bytes: ByteArray, width: Float, height: Float, crop: PdfImageCrop = PdfImageCrop()): PdfImage {
            val jpeg = OpaqueJfif.read(bytes)
            return PdfImage(jpeg.bytes, width, height, crop, null, jpeg.dimensions.width to jpeg.dimensions.height, Any())
        }
    }

    init {
        require(width.isFinite() && height.isFinite() && width in 1f..14_400f && height in 1f..14_400f) { "Invalid image dimensions" }
    }

    fun bytes(): ByteArray = content.copyOf()

    /** Place the same embedded raster at a new physical size and source crop. */
    fun withPlacement(width: Float, height: Float, crop: PdfImageCrop): PdfImage =
        if (width == this.width && height == this.height && crop == this.crop) this
        else PdfImage(content, width, height, crop, semantics, pixelDimensions, imageIdentity)

    /** Crop amounts are measured in physical points of the current image. */
    fun withPhysicalCrop(left: Float, top: Float, right: Float, bottom: Float): PdfImage {
        require(listOf(left, top, right, bottom).all { it.isFinite() && it >= 0f }) { "Invalid physical image crop" }
        if (left == 0f && top == 0f && right == 0f && bottom == 0f) return this
        val horizontal = (1.0 - crop.left - crop.right) / width
        val vertical = (1.0 - crop.top - crop.bottom) / height
        return PdfImage(content, width - left - right, height - top - bottom,
            PdfImageCrop((crop.top + top * vertical).toFloat(), (crop.right + right * horizontal).toFloat(),
                (crop.bottom + bottom * vertical).toFloat(), (crop.left + left * horizontal).toFloat()),
            semantics, pixelDimensions, imageIdentity)
    }

    internal fun withSemantics(value: PdfBlockSemantics): PdfImage =
        PdfImage(content, width, height, crop, value, pixelDimensions, imageIdentity)

    internal val byteSize: Int get() = content.size

}
