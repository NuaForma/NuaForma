package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.*

internal const val enSpace = '\u2002'
private const val ideographicSpace = '\u3000'

internal data class TextMetrics(val width: Float, val ascent: Float, val descent: Float, val naturalAscent: Float = ascent,
    val naturalDescent: Float = descent, val lineGap: Float = 0f, val inkLeft: Float = 0f, val inkRight: Float = width)
internal fun interface TextMeasurer {

    fun measure(text: String, style: PdfTextStyle): TextMetrics

    fun ink(text: String, style: PdfTextStyle): TextMetrics = measure(text, style)

    fun punctuationInk(text: String, style: PdfTextStyle): TextMetrics = ink(text, style)

    fun gap(before: String, spaces: String, after: String, style: PdfTextStyle): TextMetrics = measure(spaces, style)

}
internal sealed interface PositionedElement
internal data class PositionedDestination(val targets: List<PdfDestination>, val x: Float, val top: Float,
    val pageOffset: PdfParagraphPageOffset? = null) : PositionedElement
internal data class PositionedVector(val run: PdfInlineVector, val x: Float, val top: Float,
    val pageOffset: PdfParagraphPageOffset? = null) : PositionedElement
internal enum class StrokeLayer { FLOW, BACKGROUND, FOREGROUND }
internal data class PositionedStroke(val x: Float, val top: Float, val endX: Float, val endY: Float, val stroke: PdfLineStroke,
    val pageX: Boolean = false, val pageY: Boolean = false, val layer: StrokeLayer = StrokeLayer.FLOW,
    val joinOwner: PdfParagraph? = null, val joinFollowing: PdfParagraph? = null, val pageOffset: PdfParagraphPageOffset? = null,
    val drawingOrder: PdfDrawingOrder? = null, val clipAtPageEdge: Boolean = false) : PositionedElement
internal data class TabLinkArea(val offset: Float, val width: Float)
internal data class TextBackground(val width: Float, val ascent: Float, val height: Float, val offset: Float = 0f)
internal data class PositionedText(val text: String, val style: PdfTextStyle, val x: Float, val baseline: Float, val decoration: Boolean = false, val navigation: PdfTextNavigation? = null, val logicalOwner: String? = null, val span: PdfSpanSemantics? = null, val logicalOffset: Int? = null, val pageOffset: PdfParagraphPageOffset? = null, val trailingDecorationWidth: Float? = null, val requiresPhysicalBounds: Boolean = false, val background: TextBackground? = null,
    val physicalLeftOverhang: Float? = null, val tabLinkArea: TabLinkArea? = null, val checkHorizontalInk: Boolean = false,
    val runBorderBox: TextBackground? = null, val clip: RectangleClip? = null) : PositionedElement
internal data class PositionedImage(val image: PdfImage, val x: Float, val top: Float, val foreground: Boolean = false,
    val pageOffset: PdfParagraphPageOffset? = null, val pageY: Boolean = false, val requiresPhysicalBounds: Boolean = false,
    val clip: RectangleClip? = null, val drawingOrder: PdfDrawingOrder? = null, val link: PdfLink.External? = null,
    val headerUnderlay: Boolean = false, val clipAtBodyBottom: Boolean = false, val permitsFixedOverlap: Boolean = false,
    val outline: PdfBorder? = null) : PositionedElement
internal data class RectangleClip(val left: Float, val top: Float, val right: Float, val bottom: Float) {

    fun translated(x: Float, y: Float) = RectangleClip(left + x, top + y, right + x, bottom + y)

    fun intersect(other: RectangleClip) = RectangleClip(maxOf(left, other.left), maxOf(top, other.top), minOf(right, other.right), minOf(bottom, other.bottom))

}

internal data class PositionedRectangle(val x: Float, val top: Float, val width: Float, val height: Float, val fill: PdfColor?, val border: PdfBorder?,
    val paragraph: PdfParagraph? = null, val first: Boolean = false, val following: PdfParagraph? = null,
    val pageOffset: PdfParagraphPageOffset? = null, val clip: RectangleClip? = null, val cornerRadius: Float = 0f,
    val fillPath: PdfFillPath? = null, val drawingOrder: PdfDrawingOrder? = null) : PositionedElement
internal data class PositionedTableBorder(val x: Float, val top: Float, val length: Float, val horizontal: Boolean, val stroke: PdfEdgeStroke, val group: Any) : PositionedElement
internal data class PositionedBox(val box: PdfTextBox, val x: Float, val top: Float, val elements: List<PositionedElement>, val pageY: Boolean = false,
    val contentHeight: Float = box.height, val headerBackdrop: Boolean = false, val textClipTop: Float? = null, val pictureRightClearance: Float = 0f) : PositionedElement
internal data class ParagraphLineArea(val left: Float, val width: Float, val continuesLine: Boolean = false)
internal data class MeasuredLineBox(val from: Int, val until: Int, val top: Float, val height: Float,
    val pageBreakAfter: Boolean = false, val regionIndex: Int = 0, val columnBreakAfter: Boolean = false)
internal data class PageLayout(
    val page: PdfPage,
    val elements: List<PositionedElement>,
    val lineBoxes: List<MeasuredLineBox> = emptyList(),
    val pageFrame: PdfPageFrame? = null,
)

internal object PageLayouter {
    private const val softHyphen = '\u00AD'
    private val wordFragments = Regex(" +|$enSpace+|$ideographicSpace+|$softHyphen|[^ $enSpace$ideographicSpace$softHyphen]+")
    private fun Char.isBreakSpace() = this == ' ' || this == enSpace || this == ideographicSpace
    private val simpleScripts = setOf(Character.UnicodeScript.LATIN, Character.UnicodeScript.GREEK, Character.UnicodeScript.CYRILLIC, Character.UnicodeScript.COMMON)
    private val unshapedForbiddenTypes = setOf(Character.FORMAT.toInt(), Character.SURROGATE.toInt(), Character.UNASSIGNED.toInt(), Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt())

    fun layout(document: PdfDocument, measurer: TextMeasurer, lineArea: ((Int) -> ParagraphLineArea)? = null, measurement: Boolean = false,
        permitMarginOverflow: Boolean = false, rightMarginAllowance: Float = 0f, leftMarkerAllowance: Float = 0f,
        fixedBodyCell: Boolean = false, ordinaryBody: Boolean = false, columnBody: Boolean = false,
        pageBandCell: Boolean = false, fixedFrameCell: Boolean = false): PageLayout {
        val page = document.page
        val width = page.width - page.margins.left - page.margins.right
        val bottom = page.height - page.margins.bottom
        var top = page.margins.top
        var previousAfter = 0f
        val elements = mutableListOf<PositionedElement>()
        val lineBoxes = mutableListOf<MeasuredLineBox>()
        for ((blockIndex, block) in document.blocks.withIndex()) {
            checkCancellation()
            when (block) {
                is PdfTextBox -> {
                    if (block.anchorParagraphId != null)
                        throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "A text frame owner requires paginated body flow")
                    if (block.wrap != PdfBoxWrap.NONE) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Wrapped frames require the paginated profile")
                    val placed = BoxLayouter.layout(block, page, top, measurer)
                    elements += placed
                }
                is PdfTable -> throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW, "Tables require the paginated profile")
                is PdfImage -> {
                    if (block.width > width) overflow("Image exceeds area width", block.width, width)
                    if (top + block.height > bottom) overflow("Image exceeds remaining area height", block.height, bottom - top)
                    elements += PositionedImage(block, page.margins.left, top)
                    top += block.height
                    previousAfter = 0f
                }
                is PdfParagraph -> {
                    if (!measurement && block.runs.any { it is PdfPageBreak })
                        throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Inline page breaks require body pagination")
                    if (!measurement) ParagraphBounds.check(block, page)
                    val paragraphStart = elements.size
                    if (block.cellRectangle != null) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT,
                        "Cell-relative rectangles require an ordinary body table")
                    if (block.cellPaths.isNotEmpty()) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT,
                        "Cell-relative paths require an ordinary body table")
                    if (block.anchoredImages.isNotEmpty()) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Anchored images require body pagination")
                    if (block.format.pageBreakBefore && elements.isNotEmpty()) overflow("Page break requires another layout area", 2f, 1f, "areas")
                    val format = block.format
                    val label = block.listLabel
                    val standalonePictureMayUsePageWidth = permitMarginOverflow && rightMarginAllowance > 0f &&
                        (block.runs.singleOrNull() as? PdfImageRun)?.clipToLine == true && block.endDestinations.isEmpty() &&
                        label == null && lineArea == null && format.textDirection == null &&
                        when (format.alignment) {
                            PdfAlignment.LEFT -> format.rightIndent == 0f
                            PdfAlignment.JUSTIFY -> format.rightIndent >= 0f
                            PdfAlignment.CENTER -> format.rightIndent > 0f
                            PdfAlignment.RIGHT -> false
                        }
                    val rtlList = label != null && format.textDirection == PdfTextDirection.RIGHT_TO_LEFT
                    val rtlBodyIndent = label == null && format.textDirection == PdfTextDirection.RIGHT_TO_LEFT &&
                        permitMarginOverflow && lineArea == null
                    val rtlBodyDestinations = ordinaryBody && rtlBodyIndent
                    val rtlDotFiller = ordinaryBody && rtlBodyIndent && block.runs.isNotEmpty() &&
                        block.runs.all { run -> run is PdfTextRun && run.navigation == null && run.semantics == null &&
                            run.text.all { it == '.' } && !run.style.fontFeatures.active && run.style.runBorder == null }
                    if (format.textDirection != null && block.runs.filterIsInstance<PdfTextRun>().any { run ->
                            run.semantics != null || run.navigation?.let { it.link != null || !rtlBodyDestinations } == true
                        })
                        throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Bidi navigation is not qualified")
                    val rtlJustification = format.alignment == PdfAlignment.JUSTIFY && format.textDirection != null
                    if (rtlJustification) {
                        val textRuns = block.runs.filterIsInstance<PdfTextRun>()
                        val unsupported = when {
                            format.textDirection != PdfTextDirection.RIGHT_TO_LEFT -> "Left-to-right bidi justification is not qualified"
                            lineArea != null -> "Bidi justification next to floating content is not qualified"
                            block.runs.any { it !is PdfTextRun && it !is PdfLineBreak } ->
                                "Bidi justification with inline objects or tabs is not qualified"
                            textRuns.any { run -> run.style.thickUnderline || run.style.underlinePattern != PdfUnderlinePattern.SOLID ||
                                run.style.background != null || run.style.runBorder != null } ->
                                "Bidi justification with this inline formatting is not qualified"
                            textRuns.any { run -> run.text.any { it != ' ' } &&
                                (run.text != "\u00A0" || run.style.underline || run.style.strikethrough) } &&
                                !rtlDotFiller && textRuns.none { run -> run.text.any { it in '\u05D0'..'\u05EA' } } ->
                                "Bidi justification for this script is not qualified"
                            else -> null
                        }
                        if (unsupported != null) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, unsupported)
                    }
                    if (format.textDirection == PdfTextDirection.RIGHT_TO_LEFT && (block.runs.any { it is PdfTextRun && it.style.characterSpacing != 0f } ||
                            block.listLabel?.style?.characterSpacing?.let { it != 0f } == true))
                        throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "RTL character spacing is not qualified")
                    val automaticSpacing = format.automaticLineSpacing != null || block.minimumLineHeight != null || block.lineGridPitch != null
                    val shiftedPicture = block.runs.filterIsInstance<PdfImageRun>().singleOrNull()?.takeIf { it.baselineShift != 0f }
                    val automaticShiftedPicture = automaticSpacing && shiftedPicture != null && ordinaryBody &&
                        format.automaticLineSpacing != null && block.minimumLineHeight == null && block.lineGridPitch == null &&
                        format.textDirection == null && label == null && lineArea == null && block.runs.firstOrNull() === shiftedPicture &&
                        block.runs.drop(1).all { it is PdfTextRun || it is PdfTab } && block.runs.any { it is PdfTextRun && it.text.isNotBlank() }
                    val exactShiftedPicture = format.exactLineHeight != null && !automaticSpacing
                    if (block.runs.any { it is PdfImageRun && it.baselineShift != 0f &&
                            (!it.clipToLine || !exactShiftedPicture && !automaticShiftedPicture) })
                        throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Inline image baseline positioning requires a qualified clipped line")
                    val rtlBandCell = pageBandCell && label == null && format.textDirection == PdfTextDirection.RIGHT_TO_LEFT
                    val ordinaryHebrewMetrics = automaticSpacing &&
                        (ordinaryBody && (rtlBodyIndent || rtlList && lineArea == null) || rtlBandCell) &&
                        block.lineGridPitch == null && block.runs.all { run ->
                            run is PdfTextRun && run.style.runBorder == null && run.style.baselineShift == 0f
                        } && block.runs.filterIsInstance<PdfTextRun>().any { run -> run.text.any { it in '\u05D0'..'\u05EA' } }
                    if (automaticSpacing && format.textDirection != null && !ordinaryHebrewMetrics)
                        automaticBox(block, measurer, allowMixed = false)
                    if (format.textDirection != null && block.runs.any { it !is PdfTextRun && it !is PdfLineBreak })
                        throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Bidi tabs and inline images are not qualified")
                    if (format.textDirection == PdfTextDirection.RIGHT_TO_LEFT && !rtlList && !rtlBodyIndent && format.firstLineIndent != 0f)
                        throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "RTL first-line indentation is not qualified")
                    val embeddedLatin = if (format.textDirection != null) {
                        val points = block.runs.filterIsInstance<PdfTextRun>().joinToString("") { it.text }.codePoints().toArray()
                        val hebrew = points.any { Character.UnicodeScript.of(it) == Character.UnicodeScript.HEBREW }
                        val latin = points.any { Character.getDirectionality(it) == Character.DIRECTIONALITY_LEFT_TO_RIGHT }
                        val isolatedHebrewSignature = ordinaryBody && format.textDirection == PdfTextDirection.LEFT_TO_RIGHT && points.any { it == '_'.code } &&
                            format.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.RIGHT, PdfAlignment.CENTER) &&
                            label == null && lineArea == null && block.runs.all { it is PdfTextRun } &&
                            points.all { it in 0x05D0..0x05EA || it <= 0x7F && it.toChar() in " _.,:" }
                        if (hebrew && (format.textDirection != PdfTextDirection.RIGHT_TO_LEFT && !isolatedHebrewSignature ||
                                latin && !BidiLine.supportsEmbeddedLatinLetter(points)))
                            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Mixed Hebrew and LTR text is not qualified for logical extraction")
                        hebrew && latin
                    } else false
                    val alignedList = ordinaryBody && lineArea == null && format.textDirection == null &&
                        block.runs.all { it is PdfTextRun }
                    if (label != null && !rtlList && !alignedList && format.alignment !in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY))
                        throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "List body alignment is outside the qualified profile")
                    val markerText = label?.let { if (rtlList) rtlMarkerText(it) else it.value.text }
                    val marker = markerText?.let {
                        requireSupportedText(it, bidi = rtlList)
                        measureListMarker(requireNotNull(label), it, measurer)
                    }
                    val markerAnchor = if (rtlList) width - format.rightIndent - format.firstLineIndent else format.leftIndent + format.firstLineIndent
                    val anchorFactor = when {
                        rtlList || label?.alignment == PdfAlignment.RIGHT -> 1f
                        label?.alignment == PdfAlignment.CENTER -> .5f
                        else -> 0f
                    }
                    val markerLeft = markerAnchor - (marker?.width ?: 0f) * anchorFactor
                    val markerEnd = markerLeft + (marker?.width ?: 0f)
                    val rtlListCanUseMargins = rtlList && ordinaryBody && permitMarginOverflow && lineArea == null
                    val rtlListUsesMargins = rtlListCanUseMargins && (format.leftIndent < 0f || markerEnd > width + .001f)
                    val rtlTextEdge = if (rtlList) {
                        val number = requireNotNull(label)
                        val marginAllowance = if (rtlListCanUseMargins) rightMarginAllowance else 0f
                        if ((format.alignment != PdfAlignment.RIGHT && !rtlJustification) || lineArea != null || format.rightIndent < 0f ||
                            format.leftIndent < 0f && !rtlListCanUseMargins || format.firstLineIndent >= 0f ||
                            markerEnd > width + marginAllowance + .001f)
                            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "RTL list geometry is outside the qualified profile")
                        val markerDistance = width - markerLeft
                        val rulerStop = if (number.useParagraphTabStops || rtlListUsesMargins && markerEnd > width + .001f)
                            format.tabs?.stops?.firstOrNull {
                                it.position > markerDistance + .001f && it.alignment == PdfTabAlignment.LEFT && it.leader == PdfTabLeader.NONE
                            }?.position else null
                        val stop = rulerStop ?: number.tabStop ?:
                            format.rightIndent.takeIf { number.useIndentAsImplicitTab && !number.ignoreIndentTab }
                        val indent = stop?.takeIf { it > markerDistance + .001f }
                            ?: ((kotlin.math.floor(markerDistance / number.defaultTabInterval) + 1) * number.defaultTabInterval)
                        width - indent
                    } else if (rtlBodyIndent) width - format.rightIndent - format.firstLineIndent else null
                    // Word can place a left-aligned marker in the margin even in a justified item.
                    // The item starts at its indent when the marker fits before it.
                    val marginMarker = permitMarginOverflow && lineArea == null && format.textDirection == null &&
                        format.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) && label?.alignment == PdfAlignment.LEFT &&
                        label.suffix == PdfListSuffix.TAB && markerLeft < -.001f && markerEnd <= format.leftIndent + .001f
                    val paddedMarker = leftMarkerAllowance > 0f && markerLeft < -.001f && lineArea == null &&
                        format.textDirection == null && format.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) &&
                        label != null && label.alignment in setOf(PdfAlignment.CENTER, PdfAlignment.RIGHT) &&
                        label.suffix == PdfListSuffix.TAB && label.tabStop == null &&
                        !label.style.underline && !label.style.strikethrough && label.style.background == null &&
                        measurer.ink(label.value.text, label.style).let { ink ->
                            markerLeft + minOf(0f, ink.inkLeft) >= -leftMarkerAllowance - .001f &&
                                markerLeft + maxOf(ink.width, ink.inkRight) <= format.leftIndent + .001f
                        }
                    if (label != null && markerLeft < -.001f && !marginMarker && !paddedMarker)
                        overflow("List marker exceeds left boundary", -markerLeft, leftMarkerAllowance)
                    if (label != null && !rtlList && markerEnd > width - format.rightIndent + .001f) overflow("List marker exceeds right boundary", markerEnd, width - format.rightIndent)
                    val firstTextLeft = if (rtlList || rtlBodyIndent) format.leftIndent else if (label == null) {
                        format.leftIndent + format.firstLineIndent
                    } else when (label.suffix) {
                        PdfListSuffix.NOTHING -> markerEnd
                        PdfListSuffix.SPACE -> markerEnd + measurer.measure(" ", label.style).width
                        PdfListSuffix.TAB -> {
                            val paragraphStops = if (label.useParagraphTabStops) format.tabs?.stops.orEmpty() else emptyList()
                            val paragraphStop = paragraphStops.firstOrNull {
                                it.position > markerEnd + .001f && it.alignment == PdfTabAlignment.LEFT && it.leader == PdfTabLeader.NONE
                            }?.position
                            // A far body-text stop after a consumed left stop does not pull the generated suffix across the line.
                            val farBodyStop = paragraphStop != null && paragraphStop - markerEnd > 2 * label.defaultTabInterval &&
                                paragraphStops.any { it.position <= markerEnd + .001f && it.alignment == PdfTabAlignment.LEFT }
                            val indentStop = format.leftIndent.takeIf {
                                farBodyStop && it > markerLeft && markerText != null &&
                                    markerLeft + measurer.ink(markerText, label.style).inkRight <= it + .001f
                            }
                            val stop = label.tabStop ?: format.leftIndent.takeIf { label.useIndentAsImplicitTab && !label.ignoreIndentTab }
                            val rulerStop = paragraphStop.takeUnless { farBodyStop }
                            // An implicit hanging indent participates in the ruler without replacing manual tab stops.
                            val firstStop = if (label.tabStop == null && rulerStop != null && stop != null && stop > markerEnd + .001f)
                                minOf(rulerStop, stop) else rulerStop
                            if ((marginMarker || paddedMarker) && !label.ignoreIndentTab) format.leftIndent
                            else firstStop ?: indentStop ?: stop?.takeIf { it > markerEnd + .001f }
                                ?: ((kotlin.math.floor(markerEnd / label.defaultTabInterval) + 1) * label.defaultTabInterval)
                        }
                    }
                    top += ParagraphSpacing.before(block, previousAfter, top <= page.margins.top + .001f)
                    val frame = ParagraphLines.frame(block, document.blocks.getOrNull(blockIndex - 1) as? PdfParagraph, document.blocks.getOrNull(blockIndex + 1) as? PdfParagraph)
                    top += frame.before
                    val paragraphTop = top
                    val paragraphElementStart = elements.size
                    val paragraphLineStart = lineBoxes.size
                    var firstLine = true
                    var lineIndex = 0

                    val wholeLine = ParagraphLineArea(0f, width)
                    fun area() = lineArea?.invoke(lineIndex) ?: wholeLine

                    if (label != null && lineArea != null) {
                        val (left, span) = area()
                        // A right-side exclusion can narrow the line without moving its list label or tab stop.
                        if (left > .001f || maxOf(markerEnd, firstTextLeft) >= span - .001f)
                            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "List label or suffix tab is outside the initial text region beside a floating image")
                    }

                    fun lineLeft(): Float {
                        val desired = if (firstLine) firstTextLeft else format.leftIndent
                        return if (lineArea == null) desired else maxOf(area().left, desired)
                    }

                    var rightTabEdge: Float? = null
                    var consumedRightEdgeStop: Float? = null

                    fun lineEdge(): Float {
                        val paragraphEdge = if (firstLine && rtlTextEdge != null) rtlTextEdge else width - format.rightIndent
                        return if (lineArea == null) paragraphEdge else minOf(area().left + area().width, paragraphEdge)
                    }

                    fun availableWidth(): Float {
                        val edge = lineEdge()
                        return maxOf(edge, rightTabEdge ?: edge) - lineLeft()
                    }

                    val legacyListTab = fixedBodyCell && lineArea == null && label?.ignoreIndentTab == true &&
                        label.suffix == PdfListSuffix.TAB && label.tabStop == firstTextLeft && !label.highlightSuffix &&
                        format.alignment == PdfAlignment.LEFT && format.textDirection == null &&
                        format.leftIndent == 0f && format.rightIndent == 0f && !block.explicitLineBreaksOnly &&
                        block.runs.all { it is PdfTextRun && !it.style.fontFeatures.active } &&
                        (block.runs.first() as PdfTextRun).text.first() != ' '
                    if (availableWidth() <= 0 && !legacyListTab)
                        overflow("Line start leaves no content width", lineLeft(), lineLeft() + availableWidth())
                    if (width - format.leftIndent - format.rightIndent <= 0) overflow("Paragraph indents leave no content width", format.leftIndent + format.rightIndent, width)
                    var line = mutableListOf<Fragment>()
                    var lineWidth = 0f
                    var lineContainsAnchoredTab = false
                    val spaces = mutableListOf<Fragment>()
                    val defaultTabHyphenation = label == null && lineArea == null &&
                        format.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) && format.tabs?.stops.isNullOrEmpty() &&
                        block.runs.none { run ->
                            run is PdfTab && (run.navigation != null || run.style.underline || run.style.strikethrough)
                        }
                    val justifyAfterDefaultTab = defaultTabHyphenation && format.alignment == PdfAlignment.JUSTIFY &&
                        format.textDirection == null && !block.eastAsianCharacterWrapping &&
                        block.runs.all { it is PdfTextRun || it is PdfTab || it is PdfLineBreak }
                    val scriptSpacing = scriptSpacing(block)
                    val containsLatinWord = block.eastAsianCharacterWrapping && format.alignment == PdfAlignment.JUSTIFY &&
                        block.runs.any { run -> run is PdfTextRun && run.text.any(EastAsianLineBreaks::isAsciiLetter) }
                    val firstGridTracking = (block.runs.firstOrNull() as? PdfTextRun)?.style?.characterSpacing ?: 0f
                    val trackedJapaneseJustification = format.automaticLineSpacing?.multiple == 1.5f &&
                        firstGridTracking > 0f && firstGridTracking <= 2f &&
                        block.runs.all { run -> run is PdfTextRun && run.style.languageTag == "ja-JP" &&
                            run.style.characterSpacing == firstGridTracking && run.text.all {
                                EastAsianLineBreaks.hasWideAdvance(it.code)
                            }
                        }
                    val justifyEastAsian = block.eastAsianCharacterWrapping && format.textDirection == null &&
                        format.alignment == PdfAlignment.JUSTIFY &&
                        block.runs.all { run -> run is PdfTextRun &&
                            run.text.all { !it.isSurrogate() && (EastAsianLineBreaks.canJustifyCharacter(it.code) ||
                                run.semantics?.role == PdfSemanticRole.NOTE_REFERENCE && it in '0'..'9' ||
                                containsLatinWord && (EastAsianLineBreaks.isAsciiLetter(it) || it in '0'..'9') ||
                                block.centeredEastAsianPunctuation && (it == ' ' || it == '\u00A0' || EastAsianLineBreaks.isDashOrEllipsis(it.code)) ||
                                scriptSpacing?.numbers != null && (it in '0'..'9' || it in ". …")) } &&
                            !run.style.fontFeatures.active && (run.style.characterSpacing == 0f || trackedJapaneseJustification) &&
                            run.style.runBorder == null }
                    val compressEastAsianPunctuation = block.eastAsianPunctuationCompression &&
                        block.eastAsianCharacterWrapping && format.textDirection == null &&
                        (label == null || block.centeredEastAsianPunctuation && label.value.level == 0 &&
                            label.alignment == PdfAlignment.LEFT && label.suffix == PdfListSuffix.TAB &&
                            label.markerPicture == null && label.markerOutline == null) &&
                        format.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) &&
                        block.runs.all { it is PdfTextRun || it is PdfLineBreak }
                    val words = words(block.runs, measurer, format.textDirection != null, block.eastAsianCharacterWrapping,
                        defaultTabHyphenation, block.eastAsianLineBreakRules, keepNoteWithPrevious = label == null,
                        compressEastAsianPunctuation = compressEastAsianPunctuation,
                        balanceEastAsianSpaceWidth = block.balanceEastAsianSpaceWidth,
                        centeredPunctuation = block.centeredEastAsianPunctuation)
                    // Keep the original groups for line breaking, including punctuation kept with neighboring characters.
                    val groups = if (justifyEastAsian) words.map { word -> word.flatMap { fragment ->
                        if (fragment.text.length <= 1 || fragment.text.all { it in '0'..'9' || it == '.' } ||
                            containsLatinWord && fragment.text.all { EastAsianLineBreaks.isAsciiLetter(it) || it in '0'..'9' } ||
                            fragment.text.all { it == '…' } ||
                            block.balanceEastAsianSpaceWidth && fragment.text.all { it == ' ' }) listOf(fragment)
                        else fragment.text.mapIndexed { index, character ->
                            val text = character.toString()
                            fragment.copy(text = text, metrics = measurer.measure(text, requireNotNull(fragment.style)),
                                sourceStart = fragment.sourceStart + index)
                        }
                    } } else words
                    val tabCount = block.runs.count { it is PdfTab }
                    val rightTabFields = format.alignment == PdfAlignment.RIGHT && format.textDirection == null &&
                        label == null && lineArea == null && tabCount in 1..2 &&
                        block.runs.all { it is PdfTextRun || it is PdfTab } &&
                        format.tabs?.stops?.map { it.alignment } == listOf(PdfTabAlignment.CENTER, PdfTabAlignment.RIGHT)
                    val centeredTabFields = format.alignment == PdfAlignment.CENTER && format.textDirection == null &&
                        label == null && lineArea == null && tabCount in 1..2 &&
                        block.runs.all { it is PdfTextRun || it is PdfTab } &&
                        format.tabs?.stops?.map { it.alignment } == listOf(PdfTabAlignment.CENTER, PdfTabAlignment.RIGHT) &&
                        format.tabs.stops.all { it.leader == PdfTabLeader.NONE }
                    val alignedLeadingTab = format.alignment in setOf(PdfAlignment.CENTER, PdfAlignment.RIGHT) &&
                        format.textDirection == null && label == null && lineArea == null && format.tabs?.stops.isNullOrEmpty() &&
                        block.runs.firstOrNull() is PdfTab && run {
                            val leadingTabs = block.runs.takeWhile { it is PdfTab }.filterIsInstance<PdfTab>()
                            leadingTabs.size < block.runs.size && block.runs.drop(leadingTabs.size).all { it is PdfTextRun } &&
                                leadingTabs.all { tab ->
                                    tab.navigation == null && !tab.style.underline && !tab.style.strikethrough && tab.style.background == null
                                }
                        }
                    val rightTrailingTabs = format.alignment == PdfAlignment.RIGHT && format.textDirection == null &&
                        label == null && lineArea == null && format.tabs?.stops.isNullOrEmpty() &&
                        block.runs.lastOrNull() is PdfTab && run {
                            val trailing = block.runs.takeLastWhile { it is PdfTab }.filterIsInstance<PdfTab>()
                            trailing.size < block.runs.size && block.runs.dropLast(trailing.size).all { it is PdfTextRun } &&
                                trailing.all { tab -> tab.navigation == null && !tab.style.underline &&
                                    !tab.style.strikethrough && tab.style.background == null && tab.style.runBorder == null }
                        }
                    var alignedFieldIndex = 0
                    val plainTrailingTabs = format.alignment == PdfAlignment.LEFT && block.runs.any { it is PdfTab } &&
                        format.tabs?.stops.orEmpty().all { stop ->
                            stop.leader == PdfTabLeader.NONE && (stop.alignment == PdfTabAlignment.LEFT ||
                                stop.alignment == PdfTabAlignment.RIGHT && stop.position <= width + .001f)
                        }
                    val lastVisibleGroup = if (plainTrailingTabs) groups.indexOfLast { group ->
                        group.any { fragment ->
                            val style = fragment.style
                            style == null || style.underline || style.strikethrough || style.background != null ||
                                fragment.navigation != null || (fragment.tab == null && (fragment.text.isEmpty() || fragment.text.any { it != ' ' }))
                        }
                    } else groups.lastIndex
                    val multiplePlainTrailingTabs = plainTrailingTabs && label == null && lineArea == null &&
                        groups.subList(lastVisibleGroup + 1, groups.size).count { it.singleOrNull()?.tab != null } > 1
                    val paragraphBidi = format.textDirection?.let { direction ->
                        val text = block.runs.joinToString("") { when (it) { is PdfTextRun -> it.text; is PdfLineBreak -> "\n"; else -> "" } }
                        java.text.Bidi(text, if (direction == PdfTextDirection.RIGHT_TO_LEFT) java.text.Bidi.DIRECTION_RIGHT_TO_LEFT else java.text.Bidi.DIRECTION_LEFT_TO_RIGHT)
                    }

                    fun tabbedSpaceCompression(): Float {
                        if (!justifyAfterDefaultTab || lineContainsAnchoredTab) return 0f
                        val lastTab = line.indexOfLast { it.tab != null }
                        if (lastTab < 1 || line[lastTab - 1].tab == null) return 0f
                        val gaps = (line.drop(lastTab + 1).dropWhile { it.text.isBlank() } + spaces)
                            .filter { it.text.isNotEmpty() && it.text.all { character -> character == ' ' } }
                        if (gaps.any { gap ->
                            gap.navigation != null || gap.style?.let { style ->
                                style.underline || style.strikethrough || style.background != null || style.runBorder != null
                            } != false
                        }) return 0f
                        return (gaps.minOfOrNull { it.metrics.width / it.text.length } ?: 0f) * gaps.sumOf { it.text.length } * .15f
                    }

                    fun fitsByCompressingTabbedSpaces(word: List<Fragment>, excess: Float): Boolean =
                        !block.explicitLineBreaksOnly && excess <= tabbedSpaceCompression() + .001f && word.all { fragment ->
                            fragment.navigation == null && fragment.style?.let { style ->
                                style.runBorder == null && !style.underline && !style.strikethrough && style.background == null
                            } == true
                        }

                    val canCompressJustifiedSpaces = block.justifiedSpaceCompression > 0f &&
                        format.alignment == PdfAlignment.JUSTIFY && lineArea == null &&
                        (format.textDirection == null || rtlJustification) &&
                        (label == null || label.useParagraphTabStops || rtlList) &&
                        !block.explicitLineBreaksOnly && block.runs.all { run ->
                            run is PdfTextRun && run.navigation == null && run.style.runBorder == null &&
                                !run.style.underline && !run.style.strikethrough && run.style.background == null
                        }

                    fun fitsByCompressingJustifiedSpaces(excess: Float): Boolean {
                        if (!canCompressJustifiedSpaces || line.isEmpty()) return false
                        val gaps = (line.asSequence().dropWhile { it.text.all { char -> char == ' ' } } + spaces.asSequence())
                            .filter { it.text.isNotEmpty() && it.text.all { char -> char == ' ' } }.toList()
                        val smallestSpace = gaps.minOfOrNull { it.metrics.width / it.text.length } ?: return false
                        return excess <= smallestSpace * gaps.sumOf { it.text.length } * block.justifiedSpaceCompression + .001f
                    }

                    fun flush(justify: Boolean = false, terminal: Boolean = false, explicitBreak: Boolean = false,
                        compressSpaces: Boolean = false) {
                        if (line.isEmpty()) return
                        val excess = lineWidth - availableWidth()
                        if (compressEastAsianPunctuation && excess > .001f) {
                            val capacity = punctuationCapacity(line, atLineStart = true)
                            val lineEndCapacity = if (block.centeredEastAsianPunctuation)
                                line.last().punctuationAllowance?.trailing ?: 0f else 0f
                            val limit = punctuationCompressionLimit(block, capacity, lineEndCapacity, line.asSequence())
                            if (excess <= limit + .001f && capacity > 0f) {
                                val lineEndReduction = minOf(excess, lineEndCapacity)
                                val remainingCapacity = capacity - lineEndCapacity
                                val fraction = if (remainingCapacity > 0f)
                                    minOf((excess - lineEndReduction) / remainingCapacity, 1f) else 0f
                                for ((index, fragment) in line.withIndex()) {
                                    val allowance = fragment.punctuationAllowance ?: continue
                                    val leading = if (index == 0) 0f else allowance.leading * fraction
                                    val trailing = if (index == line.lastIndex && lineEndCapacity > 0f)
                                        lineEndReduction else allowance.trailing * fraction
                                    val reduction = leading + trailing
                                    line[index] = fragment.copy(paintOffset = fragment.paintOffset - leading,
                                        metrics = fragment.metrics.copy(width = fragment.metrics.width - reduction))
                                    lineWidth -= reduction
                                }
                            }
                        }
                        if (block.explicitLineBreaksOnly && !terminal && !explicitBreak) {
                            val message = if (block.runs.any { it is PdfLineBreak }) "Text requires wrapping between its explicit line breaks"
                                else "Text that must fit on one line requires wrapping"
                            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, message)
                        }
                        if ((rightTabFields || rightTrailingTabs) && !terminal)
                            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Right-aligned tab fields require a single line")
                        if (centeredTabFields && !terminal)
                            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Centered tab fields require a single line")
                        val deferredListLabel = label != null && line.all { it.lineBreak != null } && line.any { it.pageBreak }
                        if (justify && lineContainsAnchoredTab && format.alignment == PdfAlignment.JUSTIFY)
                            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Right, centered or decimal tabs in non-final justified lines are not qualified")
                        val automatic = if (automaticSpacing) {
                            val lineRuns = line.filter { it.lineBreak == null }.ifEmpty { line }.map { fragment ->
                                fragment.lineBreak ?: fragment.vector ?: fragment.image?.let { image ->
                                    PdfImageRun(image).withPadding(fragment.imagePadding ?: PdfMargins(0f, 0f, 0f, 0f)).withLineClipping(fragment.imageClipToLine)
                                        .withBaselineShift(fragment.imageBaselineShift)
                                } ?: PdfTextRun(fragment.text, requireNotNull(fragment.style))
                            }
                            val tabbedPicture = lineRuns.filterIsInstance<PdfImageRun>().singleOrNull()?.takeIf {
                                line.any { it.tab != null } && line.all { fragment ->
                                    val tab = fragment.tab
                                    fragment.image != null || tab != null && fragment.navigation == null && !fragment.decoration &&
                                        !tab.style.underline && !tab.style.strikethrough && tab.style.background == null ||
                                        tab == null && fragment.text.isNotEmpty() && fragment.text.all { it == ' ' } &&
                                        fragment.navigation == null && !fragment.decoration && fragment.style?.let { style ->
                                            !style.underline && !style.strikethrough && style.background == null &&
                                                style.runBorder == null && style.baselineShift == 0f
                                        } == true
                                }
                            }
                            val metricRuns = if (tabbedPicture == null) lineRuns else listOf(tabbedPicture)
                            val lineParagraph = block.copy(runs = metricRuns, listLabel = block.listLabel.takeIf { firstLine })
                            val measuredLine = if (lineRuns.singleOrNull() is PdfHorizontalRuleRun && block.minimumLineStyle == null) {
                                // An object by itself uses the bottom of the paragraph mark's line box.
                                lineParagraph.withMinimumLineStyle(block.paragraphMarkStyle ?: block.runs.filterIsInstance<PdfTextRun>().firstOrNull()?.style)
                            } else lineParagraph
                            val tabFont = if (tabbedPicture == null) null else line.firstNotNullOf { it.tab?.style }
                            naturalLineBox(measuredLine, measurer, allowMixed = true, tabbedPictureFont = tabFont)
                        } else null
                        val lineStart = elements.size
                        val metricLine = if (automatic != null) line.filter { it.image != null || it.vector != null ||
                            it.lineBreak != null || it.text.any { character -> !character.isBreakSpace() } }.ifEmpty { line } else line
                        val markerUsesBodyBox = automatic != null && label != null && !block.listMarkerAffectsLineHeight &&
                            label.markerPicture == null && label.markerOutline == null
                        val markerMetrics = marker.takeIf { firstLine && !markerUsesBodyBox }
                        val ascent = maxOf(metricLine.maxOf { if (automatic == null) it.metrics.ascent else it.metrics.naturalAscent },
                            (if (automatic == null) markerMetrics?.ascent else markerMetrics?.naturalAscent) ?: 0f)
                        val descent = maxOf(metricLine.maxOf { if (automatic == null) it.metrics.descent else it.metrics.naturalDescent },
                            (if (automatic == null) markerMetrics?.descent else markerMetrics?.naturalDescent) ?: 0f)
                        val height = automatic?.first ?: format.exactLineHeight ?: (ascent + descent) * 1.2f
                        val availableHeight = bottom - top
                        if (height > availableHeight + .001f)
                            overflow("Line box exceeds remaining area height", height, availableHeight)
                        val baseline = top + (automatic?.second ?: format.exactLineHeight?.times(0.8f) ?: ascent)

                        fun background(style: PdfTextStyle, advance: Float, offset: Float = 0f): TextBackground? {
                            if (style.background == null || advance <= 0f) return null
                            if (!style.backgroundUsesFontMetrics) return TextBackground(advance, baseline - top, height, offset)
                            val text = measurer.measure("", style)
                            val above = text.naturalAscent + text.lineGap
                            val naturalHeight = above + text.naturalDescent
                            if (!above.isFinite() || !naturalHeight.isFinite() || naturalHeight <= 0f)
                                throw PdfRenderException(PdfFailureCode.INVALID_RESOURCE, "Text background requires natural font metrics")
                            return TextBackground(advance, above, naturalHeight, offset)
                        }

                        val paddedInlineImages = format.exactLineHeight != null && block.runs.any {
                            it is PdfImageRun && (it.padding != PdfMargins(0f, 0f, 0f, 0f) || it.clipToLine)
                        } && block.runs.all { it is PdfTextRun || it is PdfTab || it is PdfLineBreak || it is PdfPageBreak || it is PdfImageRun }
                        val whitespaceInk = automatic != null && line.any { it.image == null && it.vector == null && it.lineBreak == null &&
                            it.text.all { character -> character.isBreakSpace() } && (it.metrics.naturalAscent > ascent || it.metrics.naturalDescent > descent) }
                        val deferInkBounds = paddedInlineImages || automaticShiftedPicture || whitespaceInk || (measurement && format.exactLineHeight != null && !automaticSpacing ||
                            (format.automaticLineSpacing?.multiple ?: 1f) < 1f) &&
                            block.runs.all { it is PdfTextRun || it is PdfTab || it is PdfLineBreak }
                        if (!deferInkBounds && baseline - ascent < page.margins.top - 0.01f) overflow("Line ascent exceeds space above baseline", ascent, baseline - page.margins.top)
                        if (!deferInkBounds && baseline + descent > bottom + 0.01f) overflow("Line descent exceeds space below baseline", descent, bottom - baseline)
                        val remaining = (availableWidth() - lineWidth).let { remaining ->
                            // Word aligns an overwide standalone picture to the left edge of the line.
                            if (standalonePictureMayUsePageWidth || line.singleOrNull()?.vector is PdfHorizontalRuleRun)
                                maxOf(0f, remaining) else remaining
                        }
                        val alignmentOffset = when (format.alignment) {
                            PdfAlignment.LEFT, PdfAlignment.JUSTIFY -> 0f
                            PdfAlignment.CENTER -> remaining / 2
                            PdfAlignment.RIGHT -> remaining
                        }
                        val prefix = markerText.orEmpty().length + if (markerText.isNullOrEmpty() || label.suffix == PdfListSuffix.NOTHING) 0 else 1
                        if (firstLine && label != null && !markerText.isNullOrEmpty() && !deferredListLabel) {
                            val markerX = page.margins.left + area().left + markerLeft + if (alignedList) alignmentOffset else 0f
                            val outline = label.markerOutline
                            val picture = label.markerPicture
                            val markerBaseline = if (block.centeredListMarker && picture == null && outline == null) {
                                val body = metricLine.firstOrNull { it.style != null && it.text.isNotBlank() }?.metrics
                                val mark = requireNotNull(marker)
                                if (body == null) baseline else {
                                    val center = (body.naturalAscent - body.naturalDescent -
                                        mark.naturalAscent + mark.naturalDescent) / 2f
                                    if (!center.isFinite()) throw PdfRenderException(PdfFailureCode.INVALID_RESOURCE,
                                        "Centered list glyph requires natural font metrics")
                                    baseline - center
                                }
                            } else baseline
                            elements += if (picture != null)
                                PositionedImage(picture, markerX, baseline - label.style.baselineShift - picture.height, requiresPhysicalBounds = true)
                            else if (outline != null) PositionedVector(outline, markerX, baseline - outline.advanceHeight)
                            else PositionedText(markerText, label.style, markerX, markerBaseline, logicalOwner = block.semantics?.id,
                                span = block.semantics?.let { PdfSpanSemantics(semanticChildId(it.id, "label"), PdfSemanticRole.LABEL) },
                                logicalOffset = block.semantics?.let { 0 },
                                requiresPhysicalBounds = deferInkBounds || markerUsesBodyBox || block.centeredListMarker,
                                background = background(label.style, if (label.highlightSuffix) firstTextLeft - markerLeft else requireNotNull(marker).width),
                                physicalLeftOverhang = (-markerLeft).takeIf { marginMarker }, checkHorizontalInk = paddedMarker || rtlListUsesMargins)
                        }
                        var x = page.margins.left + lineLeft() + alignmentOffset
                        val lastTab = line.indexOfLast { it.tab != null }
                        val firstContent = line.indices.firstOrNull { index ->
                            index > lastTab && line[index].lineBreak == null && line[index].text.any { !it.isBreakSpace() }
                        } ?: line.size
                        val lastContent = line.indexOfLast { it.lineBreak == null && it.text.any { char -> !char.isBreakSpace() } }
                        val shrinkTabbedSpaces = remaining < 0f && -remaining <= tabbedSpaceCompression() + .001f
                        val shrinkJustifiedSpaces = remaining < 0f && canCompressJustifiedSpaces
                        val stretch = if (shrinkTabbedSpaces || shrinkJustifiedSpaces ||
                            justify && !justifyEastAsian && format.alignment == PdfAlignment.JUSTIFY && (remaining > 0f || compressSpaces))
                            line.mapIndexed { index, fragment -> if (index > firstContent && index < lastContent &&
                                fragment.style?.runBorder == null && fragment.text.all { it == ' ' }) fragment.text.length else 0 }
                            else List(line.size) { 0 }
                        val spaceCount = stretch.sum()
                        val extraPerSpace = if (spaceCount == 0) 0f else remaining / spaceCount
                        val characterBoundaries = if (justify && justifyEastAsian && remaining > 0f) line.zipWithNext().map { (left, right) ->
                            when {
                                right.semantics?.role == PdfSemanticRole.NOTE_REFERENCE -> 0
                                right.text.isNotEmpty() && right.text.all { it == ' ' } -> 0
                                left.text.isNotEmpty() && left.text.all { it == ' ' } -> 2
                                left.text.lastOrNull()?.let { marker ->
                                    (marker == '…' || block.centeredEastAsianPunctuation && marker == '—') &&
                                        marker == right.text.firstOrNull() &&
                                        (left.style?.eastAsianDashAndEllipsis != true || right.style?.eastAsianDashAndEllipsis != true)
                                } == true -> 0
                                left.text.lastOrNull()?.isDigit() == true && right.text.firstOrNull()?.isDigit() == true -> 0
                                else -> 1
                            }
                        } else emptyList()
                        val scriptGapTotal = if (scriptSpacing == null) 0f else line.sumOf { it.leadingScriptGap.toDouble() }.toFloat()
                        // Expand the script transitions before distributing any remaining space across characters.
                        val scriptExpansion = if (characterBoundaries.isNotEmpty()) minOf(scriptGapTotal, remaining) else 0f
                        val gapExpansionFraction = if (scriptGapTotal > 0f) scriptExpansion / scriptGapTotal else 0f
                        val characterGapCount = characterBoundaries.sum()
                        val extraPerCharacter = if (characterGapCount > 0) (remaining - scriptExpansion) / characterGapCount else 0f
                        if (rtlJustification && spaceCount == 0) x += remaining
                        val lineStartX = x
                        if (line.all { it.lineBreak != null }) {
                            elements += PositionedText("", requireNotNull(line.first().style), x, baseline)
                        } else if (paragraphBidi != null) {
                            val slices = line.filter { it.lineBreak == null }.map { LogicalTextSlice(it.text, requireNotNull(it.style), it.sourceStart) }
                            if (embeddedLatin) {
                                val points = slices.joinToString("") { it.text }.codePoints().toArray()
                                if (points.any { Character.getDirectionality(it) == Character.DIRECTIONALITY_LEFT_TO_RIGHT } &&
                                    !BidiLine.supportsEmbeddedLatinLetter(points))
                                    throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "A Latin letter at a Hebrew line edge is not qualified")
                            }
                            // Justified gaps belong to logical source positions even after visual reordering.
                            val gapWidths = if (rtlJustification && spaceCount > 0) line.indices
                                .filter { stretch[it] > 0 }.associate { line[it].sourceStart to stretch[it] * extraPerSpace }
                            else emptyMap()
                            val destinations = if (rtlBodyDestinations) line.asSequence()
                                .filter { it.navigation != null && it.text.isNotBlank() }.distinctBy { it.navigation }
                                .associate { it.sourceStart to it.navigation }
                            else emptyMap()
                            for (run in BidiLine.visualRuns(paragraphBidi, slices, measurer)) {
                                val expansion = gapWidths[run.sourceStart]
                                val width = measurer.measure(run.text, run.style).width + (expansion ?: 0f)
                                elements += PositionedText(run.text, run.style, x, baseline, navigation = destinations[run.sourceStart],
                                    logicalOwner = block.semantics?.id, logicalOffset = block.semantics?.let { run.sourceStart + prefix },
                                    requiresPhysicalBounds = deferInkBounds,
                                    trailingDecorationWidth = expansion?.let { width }, background = background(run.style, width),
                                    checkHorizontalInk = rtlListUsesMargins)
                                x += width
                            }
                        } else for ((fragmentIndex, fragment) in line.withIndex()) {
                            if (fragment.lineBreak != null) continue
                            x += fragment.leadingScriptGap * (1f + gapExpansionFraction)
                            val extra = stretch[fragmentIndex] * extraPerSpace +
                                characterBoundaries.getOrElse(fragmentIndex) { 0 } * extraPerCharacter
                            val vector = fragment.vector
                            if (vector is PdfHorizontalRuleRun) {
                                val ink = vector.ink
                                val inkX = x + (ink?.left ?: 0f)
                                val inkY = baseline - (ink?.rise ?: 0f)
                                elements += PositionedStroke(inkX, inkY, inkX + (ink?.length ?: vector.width), inkY, vector.stroke)
                            }
                            else if (vector != null) elements += PositionedVector(vector, x, baseline - vector.advanceHeight)
                            else if (fragment.image != null) elements += PositionedImage(fragment.image,
                                x + (fragment.imagePadding?.left ?: 0f),
                                baseline - fragment.imageBaselineShift - fragment.image.height - (fragment.imagePadding?.bottom ?: 0f),
                                requiresPhysicalBounds = deferInkBounds || fragment.imagePadding?.let { it != PdfMargins(0f, 0f, 0f, 0f) } == true || fragment.imageClipToLine,
                                clip = if (fragment.imageClipToLine && (format.exactLineHeight != null || fragment.imageBaselineShift != 0f))
                                    RectangleClip(x + (fragment.imagePadding?.left ?: 0f), top,
                                        x + (fragment.imagePadding?.left ?: 0f) + fragment.image.width, top + height) else null,
                                clipAtBodyBottom = fragment.imageBaselineShift < 0f)
                            else {
                                val style = requireNotNull(fragment.style)
                                val tabUnderline = fragment.tab != null && style.underline
                                val displayStyle = if (tabUnderline) style.copy(underline = false) else style
                                elements += PositionedText(fragment.text, displayStyle, x + fragment.paintOffset, baseline,
                                    fragment.decoration, fragment.navigation, block.semantics?.id, fragment.semantics,
                                    block.semantics?.takeUnless { fragment.decoration || fragment.text.isEmpty() }?.let { fragment.sourceStart + prefix },
                                    trailingDecorationWidth = if (extra > 0f) fragment.metrics.width + extra else null,
                                    requiresPhysicalBounds = deferInkBounds || (rightTabEdge ?: width) > width + .001f,
                                    background = if (style.runBorder == null) background(style, fragment.metrics.width + extra, -fragment.paintOffset)
                                        else background(style, fragment.metrics.width - 2f * fragment.paintOffset),
                                    runBorderBox = style.runBorder?.let { border ->
                                        val half = border.stroke.width / 2f
                                        val above = minOf(baseline - top, fragment.metrics.naturalAscent + border.gap + border.stroke.width) - half
                                        val below = minOf(top + height - baseline, fragment.metrics.naturalDescent + border.gap + border.stroke.width) - half
                                        TextBackground(fragment.metrics.width - border.stroke.width, above,
                                            above + below, half - fragment.paintOffset)
                                    },
                                    tabLinkArea = fragment.tab?.navigation?.let { TabLinkArea(-fragment.paintOffset, fragment.metrics.width) },
                                    checkHorizontalInk = legacyListTab && firstLine && (rightTabEdge ?: width) > width + .001f)
                                if (tabUnderline && fragment.metrics.width > 0f) {
                                    elements += PositionedText("", style.withStrikethrough(false), x, baseline, decoration = true,
                                        trailingDecorationWidth = fragment.metrics.width, requiresPhysicalBounds = deferInkBounds)
                                }
                            }
                            x += fragment.metrics.width + extra
                        }
                        if (terminal && block.endDestinations.isNotEmpty()) {
                            val blank = line.all { it.text.isBlank() && it.tab == null && it.image == null && it.vector == null }
                            elements += PositionedDestination(block.endDestinations, if (blank) lineStartX else x, top)
                        }
                        if (block.underlineTrailingSpaces == true) {
                            if (paragraphBidi != null && spaces.any { it.style?.let { style -> style.underline || style.strikethrough } == true })
                                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Bidi trailing-space decoration is not qualified")
                            val edge = page.margins.left + lineLeft() + availableWidth()
                            for (space in spaces) {
                                val length = minOf(space.metrics.width, maxOf(0f, edge - x))
                                if (space.style?.let { it.underline || it.strikethrough } == true && length > 0f)
                                    elements += PositionedText(" ", requireNotNull(space.style), x, baseline, decoration = true, trailingDecorationWidth = length, requiresPhysicalBounds = deferInkBounds)
                                x += space.metrics.width
                            }
                        }
                        val hardBreak = line.firstNotNullOfOrNull(Fragment::hardBreak)
                        lineBoxes += MeasuredLineBox(lineStart, elements.size, top, height, hardBreak != null, lineIndex,
                            hardBreak?.advancesColumn == true)
                        top += height
                        line = mutableListOf()
                        lineWidth = 0f
                        lineContainsAnchoredTab = false
                        rightTabEdge = null
                        consumedRightEdgeStop = null
                        firstLine = firstLine && deferredListLabel
                        lineIndex++
                    }

                    fun placeSoftHyphenWord(fragments: List<Fragment>): List<Fragment> {
                        if (fragments.none { it.discretionaryHyphen }) return fragments
                        val lastText = fragments.indexOfLast { !it.discretionaryHyphen }
                        var start = 0
                        var remaining = fragments.sumOf { it.metrics.width.toDouble() }.toFloat()
                        while (start <= lastText) {
                            checkCancellation()
                            val spacesWidth = spaces.sumOf { it.metrics.width.toDouble() }.toFloat()
                            val room = availableWidth() - lineWidth - spacesWidth
                            if (remaining <= room + .001f || fitsByCompressingTabbedSpaces(fragments, remaining - room)) break
                            val compression = if (format.alignment == PdfAlignment.JUSTIFY &&
                                fragments.any { it.automaticBreak } && lineArea == null && line.any { it.text.isNotBlank() }) {
                                // Word can fit a later dictionary break by reducing plain interword spaces.
                                val gaps = (line.dropWhile { it.text.all { c -> c == ' ' } } + spaces)
                                    .filter { it.text.isNotEmpty() && it.text.all { c -> c == ' ' } }
                                if (gaps.any { it.style?.let { style -> style.underline || style.strikethrough || style.background != null } == true }) 0f
                                else (gaps.minOfOrNull { it.metrics.width / it.text.length } ?: 0f) * gaps.sumOf { it.text.length } * .15f
                            } else 0f
                            var width = 0f
                            var prefixWidth = 0f
                            var selected = -1
                            var hyphen: Fragment? = null
                            for (index in start until lastText) {
                                checkCancellation()
                                val fragment = fragments[index]
                                width += fragment.metrics.width
                                if (width > room + compression + .001f) break
                                if (!fragment.discretionaryHyphen || width <= 0f) continue
                                val paint = measurer.measure("-", requireNotNull(fragment.style))
                                val candidateRoom = room + if (fragment.automaticBreak) compression else 0f
                                if (width + paint.width <= candidateRoom + .001f) {
                                    selected = index
                                    prefixWidth = width
                                    hyphen = fragment.copy(text = "-", metrics = paint)
                                }
                            }
                            if (hyphen == null) {
                                if (line.isEmpty()) break
                                flush(justify = true)
                                spaces.clear()
                                continue
                            }
                            line += spaces
                            spaces.clear()
                            line += fragments.subList(start, selected).filterNot { it.discretionaryHyphen }
                            line += hyphen
                            lineWidth += spacesWidth + prefixWidth + hyphen.metrics.width
                            flush(justify = true, compressSpaces = hyphen.automaticBreak && prefixWidth + hyphen.metrics.width > room)
                            remaining -= prefixWidth
                            start = selected + 1
                        }
                        return fragments.subList(start, fragments.size).filterNot { it.discretionaryHyphen }
                    }

                    fun ordinaryWebAddress(word: List<Fragment>): Boolean = lineArea == null && label == null &&
                        format.textDirection == null && block.runs.none { it is PdfTab } && webAddressFragments(word)

                    fun placeWebAddress(word: List<Fragment>, wordWidth: Float, spaceWidth: Float): Boolean {
                        if (lineWidth + spaceWidth + wordWidth <= availableWidth() + .001f || !ordinaryWebAddress(word)) return false
                        val runs = word.map { it.text to requireNotNull(it.style) }
                        val breaks = WebAddressBreaks.of(runs, measurer) ?: return false
                        val canSplitCharacters = breaks.plainWww || displaysWebLink(word)
                        var gap = spaceWidth
                        while (breaks.hasMore) {
                            val available = availableWidth() - lineWidth - gap
                            val preferred = breaks.take(available)
                            val slices = if (preferred.isEmpty() && line.isEmpty() && canSplitCharacters)
                                breaks.takeCharacters(available) else preferred
                            if (slices.isEmpty()) {
                                if (line.isEmpty())
                                    overflow("Web address exceeds line width at a supported break", breaks.minimumWidth(), availableWidth() - gap)
                                flush(justify = true)
                                spaces.clear()
                                gap = 0f
                                continue
                            }
                            line += spaces
                            spaces.clear()
                            val parts = slices.map { slice -> word[slice.run].withSlice(slice) }
                            line += parts
                            lineWidth += gap + parts.sumOf { it.metrics.width.toDouble() }.toFloat()
                            gap = 0f
                            if (breaks.hasMore) flush(justify = true)
                        }
                        return true
                    }

                    fun placeSplitWord(word: List<Fragment>, breaks: LongWordBreaks, preferCurrentLine: Boolean = false): Boolean {
                        var preferredOnly = preferCurrentLine
                        while (breaks.hasMore) {
                            checkCancellation()
                            val gap = spaces.sumOf { it.metrics.width.toDouble() }.toFloat()
                            val slices = breaks.next(availableWidth() - lineWidth - gap, preferredOnly = preferredOnly)
                            if (slices.isEmpty()) return false
                            line += spaces
                            lineWidth += gap
                            spaces.clear()
                            val parts = slices.map { slice -> word[slice.run].withSlice(slice) }
                            line += parts
                            lineWidth += parts.sumOf { it.metrics.width.toDouble() }.toFloat()
                            if (breaks.hasMore) flush(justify = true)
                            preferredOnly = false
                        }
                        return true
                    }

                    fun placeTab(control: PdfTab, groupIndex: Int) {
                        if (!rightTabFields && !centeredTabFields && !alignedLeadingTab && !rightTrailingTabs &&
                            format.alignment !in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY))
                            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Tab paragraphs require left alignment or qualified justification")
                        line += spaces; lineWidth += spaces.sumOf { it.metrics.width.toDouble() }.toFloat(); spaces.clear()
                        val settings = format.tabs ?: PdfTabSettings()
                        var cursor = lineLeft() + lineWidth
                        val followingGroups = groups.subList(groupIndex + 1, groups.size)
                        val fieldGroups = followingGroups.takeWhile { group -> group.none { it.tab != null || it.lineBreak != null } }
                        val following = fieldGroups.flatten()
                        // Plain en spaces at the end of the paragraph do not anchor the visible tab field in Word.
                        val measuredField = if (fieldGroups.size == followingGroups.size) following.dropLastWhile { fragment ->
                            fragment.text.isNotEmpty() && fragment.text.all { it == enSpace } && fragment.navigation == null &&
                                fragment.style?.let { !it.underline && !it.strikethrough && it.background == null } == true
                        } else following
                        val payloadWidth = measuredField.sumOf { it.metrics.width.toDouble() }.toFloat()
                        var decimalWidth = 0f
                        var decimalPrefix = DecimalTabs.prefixLength(measuredField.joinToString("") { it.text }, settings)
                        for (fragment in measuredField) {
                            if (decimalPrefix < fragment.text.length) {
                                if (decimalPrefix > 0) decimalWidth += measurer.measure(fragment.text.take(decimalPrefix), requireNotNull(fragment.style)).width
                                break
                            }
                            decimalWidth += fragment.metrics.width
                            decimalPrefix -= fragment.text.length
                        }
                        val settingsRightEdge = settings.stops.lastOrNull()?.position
                        val roundedStop = consumedRightEdgeStop?.takeIf { it == settingsRightEdge }
                        consumedRightEdgeStop = null
                        val plainTab = control.navigation == null && !control.style.underline &&
                            !control.style.strikethrough && control.style.background == null
                        val physicalRight = width + rightMarginAllowance
                        val previousEdgeStop = roundedStop?.takeIf { stop ->
                            plainTab && payloadWidth > 0f && following.all { it.style != null && it.navigation == null } &&
                                line.all { fragment ->
                                    val style = fragment.tab?.style
                                    style != null && fragment.navigation == null && !fragment.decoration &&
                                        !style.underline && !style.strikethrough && style.background == null
                                } &&
                                nextDefaultTab(stop, settings.defaultInterval) + payloadWidth <= physicalRight + .001f
                        }
                        val stopCursor = maxOf(cursor, previousEdgeStop ?: cursor)
                        val explicit = settings.stops.firstOrNull { it.position > stopCursor + .001f }
                        if ((rightTabFields || centeredTabFields) && explicit != settings.stops[alignedFieldIndex++]) {
                            val message = when {
                                rightTabFields && tabCount == 1 -> "A single right-aligned tab field requires the explicit center stop"
                                rightTabFields -> "Right-aligned tab fields require both explicit stops"
                                else -> "Centered tab fields require their explicit stops in order"
                            }
                            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, message)
                        }
                        val position = explicit?.position ?: if (firstLine && defaultTabHyphenation &&
                            format.textDirection == null && !block.eastAsianCharacterWrapping) {
                            defaultTabFieldStart(format, stopCursor, settings.defaultInterval, 1)
                        } else nextDefaultTab(stopCursor, settings.defaultInterval)
                        val alignment = explicit?.alignment ?: PdfTabAlignment.LEFT
                        val leader = explicit?.leader ?: PdfTabLeader.NONE
                        val paragraphEdge = width - format.rightIndent
                        val areaEdge = area().let { (left, span) -> minOf(width, left + span) }
                        val useRightEdge = position > width + .001f && alignment != PdfTabAlignment.LEFT
                        val alignedStart = if (useRightEdge) {
                            lineEdge() - payloadWidth
                        } else {
                            position - when (alignment) {
                                PdfTabAlignment.LEFT -> 0f
                                PdfTabAlignment.RIGHT -> payloadWidth
                                PdfTabAlignment.CENTER -> payloadWidth / 2
                                PdfTabAlignment.DECIMAL -> decimalWidth
                            }
                        }
                        var fieldEdge = when {
                            useRightEdge -> lineEdge()
                            alignment == PdfTabAlignment.RIGHT && position <= areaEdge + .001f ->
                                maxOf(paragraphEdge, position)
                            else -> paragraphEdge
                        }
                        // Word shifts a centered or decimal field left when its full text fits between the cursor and the edge.
                        // Keep preceding content and continue to reject fields that cannot fit in the available interval.
                        val lastStart = fieldEdge - payloadWidth
                        fun startAtCursor(): Float {
                            val ordinary = format.alignment == PdfAlignment.LEFT &&
                                alignment in setOf(PdfTabAlignment.CENTER, PdfTabAlignment.DECIMAL)
                            val candidate = if (ordinary && lastStart >= cursor - .001f)
                                minOf(alignedStart, lastStart) else alignedStart
                            return maxOf(cursor, candidate)
                        }
                        var start = startAtCursor()
                        val anchored = alignment != PdfTabAlignment.LEFT
                        val ordinaryEdge = format.alignment == PdfAlignment.LEFT && lineArea == null &&
                            format.rightIndent == 0f && rightMarginAllowance > 0f && plainTab && leader == PdfTabLeader.NONE
                        if (ordinaryEdge && explicit != null && explicit.position == settingsRightEdge &&
                            alignment == PdfTabAlignment.RIGHT && payloadWidth == 0f &&
                            position in paragraphEdge - .001f..paragraphEdge + .051f) {
                            // A final right stop within the Word grid's edge rounding is consumed when capped to the line.
                            consumedRightEdgeStop = position
                        }
                        if (previousEdgeStop != null && explicit == null && start > paragraphEdge)
                            fieldEdge = start + payloadWidth
                        if (anchored && start + payloadWidth > fieldEdge + .001f &&
                            explicit != null && format.alignment == PdfAlignment.LEFT && lineArea == null &&
                            following.all { it.style != null } && line.any { it.text.isNotBlank() }) {
                            if (useRightEdge) {
                                // An explicit right stop beyond the text area can continue into the physical right margin.
                                if (alignment == PdfTabAlignment.RIGHT && rightMarginAllowance > 0f &&
                                    position <= width + rightMarginAllowance + .001f) {
                                    fieldEdge = minOf(width + rightMarginAllowance, start + payloadWidth)
                                }
                            } else {
                                // An in-bounds stop can move its intact field to the following line.
                                flush(justify = false)
                                cursor = lineLeft()
                                start = startAtCursor()
                            }
                        }
                        lineContainsAnchoredTab = lineContainsAnchoredTab || anchored
                        val nextControl = followingGroups.getOrNull(fieldGroups.size)?.singleOrNull()
                        val continuesToManualBreak = nextControl?.lineBreak != null && !nextControl.pageBreak
                        val paintedAtParagraphEnd = nextControl == null && control.style.background != null
                        if (start > fieldEdge + .001f && explicit == null && settings.stops.isEmpty() &&
                            defaultTabHyphenation && format.textDirection == null && !block.eastAsianCharacterWrapping &&
                            !block.explicitLineBreaksOnly && control.style.runBorder == null &&
                            line.none { it.tab != null } && line.any { it.text.isNotBlank() } &&
                            (continuesToManualBreak || paintedAtParagraphEnd || following.any { it.text.isNotBlank() }) &&
                            following.all { it.style != null && it.navigation == null }) {
                            // Move an overflowing default tab and its field before handling any following break.
                            val next = nextDefaultTab(format.leftIndent, settings.defaultInterval)
                            if (next <= fieldEdge + .001f) {
                                flush()
                                cursor = lineLeft()
                                start = next
                            }
                        }
                        val unpaintedTrailingTab = !anchored && cursor <= fieldEdge + .001f &&
                            leader == PdfTabLeader.NONE && control.navigation == null &&
                            !control.style.underline && !control.style.strikethrough && control.style.background == null
                        if (start > fieldEdge + .001f && unpaintedTrailingTab) {
                            if (multiplePlainTrailingTabs && groupIndex > lastVisibleGroup && line.isNotEmpty()) {
                                // A plain sequence resumes at the first available stop on the next line.
                                flush(justify = false)
                                cursor = lineLeft()
                                val next = settings.stops.firstOrNull { it.position > cursor + .001f }?.position
                                    ?: nextDefaultTab(cursor, settings.defaultInterval)
                                start = if (next <= fieldEdge + .001f) next else cursor
                            } else if (groupIndex == groups.lastIndex) {
                                start = cursor
                            }
                        }
                        if (start > fieldEdge + .001f && explicit != null && explicit.position == settingsRightEdge &&
                            alignment == PdfTabAlignment.LEFT && leader == PdfTabLeader.UNDERSCORE && plainTab &&
                            format.alignment == PdfAlignment.LEFT && format.textDirection == null && format.rightIndent == 0f &&
                            control.style.runBorder == null && lineArea == null && rightMarginAllowance > 0f &&
                            groupIndex == groups.lastIndex && start <= fieldEdge + .125f && start <= physicalRight) {
                            // At the rounded edge Word keeps the leader on a blank line and drops it after text.
                            if (line.any { it.text.isNotBlank() && !it.decoration }) start = cursor
                            else fieldEdge = start
                        }
                        if (start > fieldEdge + .001f) overflow("Tab start exceeds line boundary", start, fieldEdge)
                        if (alignment != PdfTabAlignment.LEFT && start + payloadWidth > fieldEdge + .001f)
                            overflow("Aligned tab content exceeds line boundary", start + payloadWidth, fieldEdge)
                        if (fieldEdge > paragraphEdge) rightTabEdge = maxOf(rightTabEdge ?: paragraphEdge, fieldEdge)
                        val gap = maxOf(0f, start - cursor)
                        val symbol = when (leader) { PdfTabLeader.NONE -> " "; PdfTabLeader.DOT -> "."; PdfTabLeader.HYPHEN -> "-"; PdfTabLeader.UNDERSCORE -> "_" }
                        val metrics = measurer.measure(symbol, control.style)
                        val count = if (leader == PdfTabLeader.NONE) 1 else kotlin.math.floor(gap / metrics.width).toInt()
                        if (count > 4096) throw PdfRenderException(PdfFailureCode.RESOURCE_LIMIT, "Tab leader budget exceeded")
                        val text = if (count > 0) symbol.repeat(count) else " "
                        val offset = if (leader == PdfTabLeader.NONE || count == 0) 0f else (gap - count * metrics.width) / 2
                        line += Fragment(text, control.style, metrics.copy(width = gap), tab = control,
                            navigation = control.navigation, paintOffset = offset, decoration = leader != PdfTabLeader.NONE)
                        lineWidth += gap
                    }

                    for ((groupIndex, originalWord) in groups.withIndex()) {
                        val word = placeSoftHyphenWord(originalWord)
                        if (word.isEmpty()) continue
                        checkCancellation()
                        val lineBreak = word.singleOrNull()?.lineBreak
                        if (lineBreak != null) {
                            line += spaces
                            lineWidth += spaces.sumOf { it.metrics.width.toDouble() }.toFloat()
                            spaces.clear()
                            line += word
                            flush(justify = !word.single().pageBreak && block.justifySoftLineBreaks, explicitBreak = true)
                            continue
                        }
                        val control = word.singleOrNull()?.tab
                        if (control != null) {
                            placeTab(control, groupIndex)
                            continue
                        }
                        if (word.all { fragment -> fragment.text.all { it.isBreakSpace() } }) {
                            spaces += word
                            continue
                        }
                        val inlineImage = word.singleOrNull()?.takeIf { it.image != null }
                        val measuredWidth = word.sumOf { it.metrics.width.toDouble() }.toFloat()
                        // A dedicated picture can fill its line even if saved trailing effect space extends past it.
                        val excessPictureWidth = measuredWidth - availableWidth()
                        val trimPictureEffect = inlineImage != null && excessPictureWidth > .001f && excessPictureWidth <= .5f &&
                            block.runs.singleOrNull() is PdfImageRun && lineArea == null && label == null &&
                            (format.alignment == PdfAlignment.LEFT || format.alignment == PdfAlignment.JUSTIFY) &&
                            requireNotNull(inlineImage.image).width + requireNotNull(inlineImage.imagePadding).left <= availableWidth() + .001f
                        val wordWidth = if (trimPictureEffect) availableWidth() else measuredWidth
                        val scriptGap = if (spaces.isEmpty()) scriptGap(scriptSpacing, line.lastOrNull(), word.firstOrNull()) else 0f
                        var spaceWidth = spaces.sumOf { it.metrics.width.toDouble() }.toFloat() + scriptGap
                        if (line.isEmpty() && firstLine && label == null && lineArea == null &&
                            format.alignment == PdfAlignment.LEFT && inlineImage == null && !block.explicitLineBreaksOnly &&
                            spaceWidth <= availableWidth() + .001f && wordWidth <= availableWidth() + .001f &&
                            spaceWidth + wordWidth > availableWidth() + .001f && spaces.any { enSpace in it.text } &&
                            spaces.all { fragment ->
                                fragment.navigation == null && fragment.style?.let { style ->
                                    !style.underline && !style.strikethrough && style.background == null && style.runBorder == null
                                } == true
                            }) {
                            // Word wraps a word after a line occupied only by leading fixed-width spaces.
                            line += spaces
                            lineWidth = spaceWidth
                            spaces.clear()
                            spaceWidth = 0f
                            flush()
                        }
                        val remainingBeforeWrap = availableWidth() - lineWidth - spaceWidth
                        if (wordWidth > remainingBeforeWrap + .001f && word.any { fragment ->
                            fragment.style?.runBorder != null &&
                                (wordWidth > availableWidth() + .001f || ' ' in fragment.text.trim())
                        }) overflow("A run border cannot span physical lines", wordWidth, remainingBeforeWrap.coerceAtLeast(0f))
                        if (legacyListTab && firstLine && line.isEmpty() && spaces.isEmpty() && wordWidth > availableWidth() + .001f) {
                            // A stored cell list tab leaves room for as many initial glyphs as fit.
                            // Word places one even if the tab reaches beyond the cell's right edge.
                            val breaks = LongWordBreaks(word.map { it.text to requireNotNull(it.style) }, measurer)
                            do {
                                val parts = breaks.next(availableWidth(), atLeastOne = firstLine)
                                    .map { slice -> word[slice.run].withSlice(slice) }
                                line += parts
                                lineWidth = parts.sumOf { it.metrics.width.toDouble() }.toFloat()
                                if (firstLine && lineWidth > availableWidth()) rightTabEdge = lineLeft() + lineWidth
                                if (breaks.hasMore) flush()
                            } while (breaks.hasMore)
                            continue
                        }
                        val addressTooWideForColumn = columnBody && format.textDirection == null &&
                            wordWidth > width - format.leftIndent - format.rightIndent + .001f &&
                            word.all { it.style != null && it.navigation?.destinations.isNullOrEmpty() } &&
                            WebAddressBreaks.isExplicitAddress(word.map { it.text })
                        if (!block.breakLongWords && !addressTooWideForColumn && placeWebAddress(word, wordWidth, spaceWidth)) continue
                        val excess = wordWidth - remainingBeforeWrap
                        if (compressEastAsianPunctuation && excess > .001f) {
                            val capacity = punctuationCapacity(line, atLineStart = true) +
                                punctuationCapacity(word, atLineStart = line.isEmpty() && spaces.isEmpty())
                            val lineEndCapacity = word.last().punctuationAllowance?.trailing ?: 0f
                            val limit = punctuationCompressionLimit(block, capacity, lineEndCapacity, line.asSequence() + word.asSequence())
                            if (excess <= limit + .001f) {
                                line += spaces
                                spaces.clear()
                                line += if (scriptGap > 0f) listOf(word.first().copy(leadingScriptGap = scriptGap)) + word.drop(1) else word
                                lineWidth += spaceWidth + wordWidth
                                continue
                            }
                        }
                        if ((block.hangingEastAsianPunctuation || block.hangingEastAsianTerminalMarks) &&
                            (justifyEastAsian || format.alignment == PdfAlignment.LEFT) &&
                            permitMarginOverflow && lineArea == null &&
                            label == null && line.isNotEmpty() && spaces.isEmpty() && scriptGap == 0f && excess > .001f &&
                            (line.none { it.tab != null } || format.alignment == PdfAlignment.LEFT &&
                                line.getOrNull(1)?.tab != null && line.first().semantics?.role == PdfSemanticRole.LABEL &&
                                line.count { it.tab != null } == 1 && format.tabs?.stops?.all { it.alignment == PdfTabAlignment.LEFT } == true)) {
                            val lastFragment = word.lastOrNull()
                            val closing = lastFragment?.text?.lastOrNull()
                            val hangingPunctuation = block.hangingEastAsianPunctuation &&
                                (closing == '）' || closing == '。' || format.alignment == PdfAlignment.LEFT && closing == '，')
                            val hangingTerminalMark = block.hangingEastAsianTerminalMarks && (closing == '？' || closing == '！')
                            if (lastFragment?.style != null && (hangingPunctuation || hangingTerminalMark)) {
                                val hangingWidth = if (lastFragment.text.length == 1) lastFragment.metrics.width
                                    else measurer.measure(requireNotNull(closing).toString(), lastFragment.style).width
                                if (excess <= hangingWidth + .001f &&
                                    hangingWidth <= rightMarginAllowance + format.rightIndent + .001f) {
                                    // The rest of the grouped word must fit. Justification excludes its hanging glyph.
                                    line += word
                                    lineWidth += wordWidth - hangingWidth
                                    val terminal = groupIndex == groups.lastIndex
                                    flush(justify = justifyEastAsian && !terminal, terminal = terminal)
                                    continue
                                }
                            }
                        }
                        // A small trailing glyph bearing can reach past the edge without painting outside it.
                        val finalWordFitsByInk = excess > .001f && excess <= .25f &&
                            permitMarginOverflow && lineArea == null && !lineContainsAnchoredTab &&
                            label == null && format.alignment == PdfAlignment.LEFT && format.textDirection == null &&
                            format.firstLineIndent < 0f && block.endDestinations.isEmpty() && spaces.isNotEmpty() &&
                            block.runs.count { it is PdfTab } == 1 && block.runs.all { run ->
                                (run is PdfTab && run.navigation == null) || (run is PdfTextRun && run.navigation == null)
                            } && groups.subList(groupIndex + 1, groups.size).all { trailing ->
                                trailing.all { fragment -> fragment.text.isNotEmpty() && fragment.text.all { it == ' ' } }
                            } &&
                            word.singleOrNull()?.let { fragment ->
                                val style = fragment.style
                                style != null && style.background == null && style.runBorder == null &&
                                    !style.underline && !style.strikethrough &&
                                    measurer.ink(fragment.text, style).inkRight <= remainingBeforeWrap + .001f
                            } == true
                        val exceedsRoom = excess > .001f && !finalWordFitsByInk &&
                            !fitsByCompressingTabbedSpaces(word, excess) && !fitsByCompressingJustifiedSpaces(excess)
                        val movesToNextLine = line.isNotEmpty() && exceedsRoom
                        val addressBreaks = if (movesToNextLine && addressTooWideForColumn && !block.breakLongWords)
                            LongWordBreaks(word.map { it.text to requireNotNull(it.style) }, measurer, columnAddress = true)
                        else null
                        if (addressBreaks != null && placeSplitWord(word, addressBreaks, preferCurrentLine = true)) continue
                        if (movesToNextLine && fixedFrameCell && block.breakLongWords && availableWidth() < wordWidth &&
                            ordinaryWebAddress(word) && WebAddressBreaks.isExplicitAddress(word.map { it.text })) {
                            // Word keeps a URL's prefix beside preceding cell text when a path break fits.
                            val breaks = LongWordBreaks(word.map { it.text to requireNotNull(it.style) }, measurer, columnAddress = true)
                            if (placeSplitWord(word, breaks, preferCurrentLine = true)) continue
                        }
                        if (movesToNextLine && columnBody && lineArea == null && label == null && format.textDirection == null &&
                            wordWidth <= width - format.leftIndent - format.rightIndent + .001f &&
                            word.any { '-' in it.text } &&
                            block.runs.none { it is PdfTab } && block.endDestinations.isEmpty() &&
                            word.all { fragment ->
                                fragment.navigation == null && fragment.semantics == null && !fragment.decoration &&
                                    fragment.style?.let { !it.fontFeatures.active && it.runBorder == null } == true
                            }) {
                            val literalHyphens = LongWordBreaks.columnCompoundBreaks(word.joinToString("") { it.text })
                            if (literalHyphens.isNotEmpty()) {
                                val breaks = LongWordBreaks(word.map { it.text to requireNotNull(it.style) }, measurer,
                                    literalHyphens = literalHyphens)
                                if (placeSplitWord(word, breaks, preferCurrentLine = true)) continue
                            }
                        }
                        if (movesToNextLine) {
                            flush(justify = true)
                            spaces.clear()
                        }
                        if (lineArea != null && line.isEmpty() && spaces.isEmpty()) {
                            // A word that cannot occupy an empty continuation region starts in the next row.
                            while (area().continuesLine && wordWidth > availableWidth() + .001f) {
                                checkCancellation()
                                lineIndex++
                            }
                        }
                        val oversizedWord = wordWidth > availableWidth() + .001f
                        val bodyPicture = inlineImage != null && standalonePictureMayUsePageWidth && line.isEmpty() && spaces.isEmpty()
                        val leadingRule = word.singleOrNull()?.vector as? PdfHorizontalRuleRun
                        val ruleWithinPage = leadingRule != null && firstLine && line.isEmpty() && spaces.isEmpty() &&
                            label == null && lineArea == null && rightMarginAllowance > 0f &&
                            wordWidth <= width + rightMarginAllowance - lineLeft() + .001f
                        if (oversizedWord && bodyPicture) {
                            val pageWidth = width + rightMarginAllowance - lineLeft()
                            if (wordWidth > pageWidth + .001f)
                                overflow("Inline image exceeds physical page width", wordWidth, pageWidth)
                        }
                        val simpleWebPath = oversizedWord && !block.breakLongWords && line.isEmpty() && spaces.isEmpty() &&
                            ordinaryWebAddress(word) && (!movesToNextLine || displaysWebLink(word)) &&
                            WebAddressBreaks.isSimplePath(word.map { it.text })
                        val filler = if (oversizedWord) {
                            if (rtlDotFiller) word.joinToString("") { it.text }.indices else fillerRange(word, format.textDirection)
                        } else null
                        // A narrow line beside a drawing can break an otherwise ordinary word that fits the full line.
                        val wrappedLatinWord = oversizedWord && lineArea != null && line.isEmpty() && spaces.isEmpty() &&
                            label == null && format.textDirection == null && !area().continuesLine &&
                            wordWidth <= width - format.leftIndent - format.rightIndent + .001f &&
                            word.all { fragment ->
                                val text = if (fragment === word.last()) fragment.text.removeSuffix(".") else fragment.text
                                fragment.navigation == null && fragment.semantics == null && !fragment.decoration &&
                                    fragment.style?.let { it.runBorder == null && (!it.fontFeatures.active || word.size == 1) } == true &&
                                    text.isNotEmpty() && text.all {
                                        Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN || it in '0'..'9' || it == '-'
                                    }
                            }
                        if (oversizedWord && inlineImage == null &&
                            (block.breakLongWords || wrappedLatinWord || simpleWebPath || addressTooWideForColumn || filler != null)) {
                            if (format.textDirection != null && !rtlDotFiller || word.any { it.style == null || it.text.isEmpty() })
                                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Long-word breaking with bidi or inline objects is not qualified")
                            val leadingWidth = spaces.sumOf { it.metrics.width.toDouble() }.toFloat()
                            if (leadingWidth >= availableWidth())
                                overflow("Word and leading spaces exceed line width", leadingWidth + wordWidth, availableWidth())
                            val breaks = addressBreaks ?: LongWordBreaks(word.map { it.text to requireNotNull(it.style) }, measurer, filler,
                                columnAddress = addressTooWideForColumn)
                            placeSplitWord(word, breaks)
                            continue
                        }
                        if (!bodyPicture && !ruleWithinPage) {
                            if (!movesToNextLine && exceedsRoom)
                                overflow(if (inlineImage == null) "Word and leading spaces exceed line width" else "Inline image exceeds line width",
                                    spaceWidth + wordWidth, availableWidth())
                            if (oversizedWord) overflow(if (inlineImage == null) "Word width exceeds line width" else "Inline image exceeds line width",
                                wordWidth, availableWidth())
                        }
                        line += spaces
                        lineWidth += spaces.sumOf { it.metrics.width.toDouble() }.toFloat()
                        spaces.clear()
                        if (trimPictureEffect) {
                            val picture = requireNotNull(inlineImage)
                            line += picture.copy(metrics = picture.metrics.copy(width = wordWidth))
                        } else if (scriptGap > 0f && !movesToNextLine) {
                            line += word.first().copy(leadingScriptGap = scriptGap)
                            line.addAll(word.drop(1))
                            lineWidth += scriptGap
                        } else line += word
                        lineWidth += wordWidth
                    }
                    groups.lastOrNull()?.singleOrNull()?.takeIf { it.lineBreak != null && !it.pageBreak }?.let { last ->
                        val mark = block.paragraphMarkStyle ?: requireNotNull(last.style)
                        line += last.copy(style = mark, lineBreak = PdfLineBreak(mark))
                    }
                    (block.runs.lastOrNull() as? PdfPageBreak)?.followingParagraphMark?.let { mark ->
                        line += Fragment("", mark, TextMetrics(0f, 0f, 0f), lineBreak = PdfLineBreak(mark))
                    }
                    if (line.isEmpty() && spaces.isNotEmpty()) {
                        if (block.underlineTrailingSpaces == null) {
                            if (spaces.sumOf { it.metrics.width.toDouble() } > availableWidth())
                                overflow("Whitespace exceeds line width", spaces.sumOf { it.metrics.width.toDouble() }.toFloat(), availableWidth())
                            line += spaces
                            lineWidth = spaces.sumOf { it.metrics.width.toDouble() }.toFloat()
                        } else {
                            line += spaces.map { space -> space.copy(text = " ",
                                style = requireNotNull(space.style).copy(underline = false).withStrikethrough(false),
                                metrics = space.metrics.copy(width = 0f)) }
                        }
                    }
                    flush(terminal = true)
                    // A lowered picture can extend into a later line of its own paragraph.
                    for (index in paragraphElementStart until elements.size) {
                        val picture = elements[index] as? PositionedImage ?: continue
                        val clip = picture.clip?.takeIf { picture.clipAtBodyBottom } ?: continue
                        val bottom = minOf(top, picture.top + picture.image.height)
                        if (bottom > clip.bottom) elements[index] = picture.copy(clip = clip.copy(bottom = bottom))
                    }
                    val strokes = mutableListOf<PositionedElement>()
                    ParagraphLines.strokes(block, frame, width, paragraphTop, top - paragraphTop, true, true, strokes)
                    val decorations = strokes.map { FlowLayouter.translate(it, page.margins.left, 0f) }
                    val fills = decorations.filterIsInstance<PositionedRectangle>().filter { it.paragraph != null }
                    if (fills.isNotEmpty()) {
                        elements.addAll(paragraphElementStart, fills)
                        for (index in paragraphLineStart until lineBoxes.size) {
                            val box = lineBoxes[index]
                            lineBoxes[index] = box.copy(from = box.from + fills.size, until = box.until + fills.size)
                        }
                    }
                    elements += decorations.filterNot { it is PositionedRectangle && it.paragraph != null }
                    val remainingAfterContent = bottom - top
                    top += frame.after
                    if (top > bottom + .001f) overflow("Paragraph border spacing exceeds remaining height", frame.after, remainingAfterContent)
                    top += block.spaceAfter
                    previousAfter = block.spaceAfter
                    for (index in paragraphStart until elements.size) elements[index] = ParagraphPageOffsets.mark(elements[index], block.pageOffset)
                }
            }
        }
        return PageLayout(page, ParagraphLines.connect(elements), lineBoxes.toList())
    }

    internal fun automaticBox(p: PdfParagraph, measurer: TextMeasurer, allowMixed: Boolean = true): Pair<Float, Float>? =
        naturalLineBox(p, measurer, allowMixed, tabbedPictureFont = null)

    private fun rtlMarkerText(label: PdfListLabel): String {
        val text = label.value.text
        val suffix = text.lastOrNull()?.takeIf { it == ')' || it == '.' }
        val token = if (suffix == null) text else text.dropLast(1)
        val hebrew = token.isNotEmpty() && token.all { it in 'א'..'ת' }
        // Separators between decimal groups stay in the left-to-right number, unlike a trailing suffix.
        val decimal = token.split('.').all { group -> group.isNotEmpty() && group.all { it in '0'..'9' } }
        if ((!hebrew && !decimal) || token.length > 8 || label.alignment != PdfAlignment.LEFT ||
            label.suffix != PdfListSuffix.TAB || label.highlightSuffix || label.style.background != null)
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "RTL list marker is outside the qualified profile")
        val visualSuffix = when (suffix) { ')' -> "("; '.' -> "."; else -> "" }
        return visualSuffix + if (hebrew) token.reversed() else token
    }

    private fun naturalLineBox(p: PdfParagraph, measurer: TextMeasurer, allowMixed: Boolean,
        tabbedPictureFont: PdfTextStyle?,
    ): Pair<Float, Float>? {
        val minimumHeight = p.minimumLineHeight
        val multiple = p.format.automaticLineSpacing?.multiple ?: if (minimumHeight != null || p.lineGridPitch != null) 1f else return null
        val imagesOnly = p.runs.size <= 2 && p.runs.all { it is PdfImageRun }
        val vectorsOnly = p.runs.all { it is PdfInlineVector }
        val objectHeight = when {
            imagesOnly -> p.runs.maxOf {
                it as PdfImageRun
                it.image.height + it.padding.top + it.padding.bottom
            }
            vectorsOnly -> p.runs.maxOf { (it as PdfInlineVector).advanceHeight }
            else -> null
        }
        if (objectHeight != null) {
            val minimum = (p.minimumLineStyle ?: tabbedPictureFont)?.let { measurer.measure("", it) }
            val fontBaseline = (minimum?.naturalAscent ?: 0f) + (minimum?.lineGap ?: 0f)
            // Word places a standalone inline shape at the bottom of the paragraph-mark box.
            // A paragraph with visible text retains its ordinary text baseline below.
            val baseline = maxOf(objectHeight, fontBaseline + if (vectorsOnly) minimum?.naturalDescent ?: 0f else 0f)
            // An unprinted paragraph mark supplies a minimum box, not extra descent below a taller image.
            val fontHeight = fontBaseline + (minimum?.naturalDescent ?: 0f)
            val naturalHeight = maxOf(baseline, fontHeight)
            val spacingMetrics = p.pictureSpacingStyle.takeIf { imagesOnly }?.let { measurer.measure("", it) }
            val spacingHeight = spacingMetrics?.let { it.naturalAscent + it.naturalDescent + it.lineGap }
                ?: fontHeight.takeIf { tabbedPictureFont != null }
            // Extra spacing can follow the text line height while the picture retains its full height.
            val spaced = if (spacingHeight != null && multiple >= 1f)
                naturalHeight + (multiple - 1f) * spacingHeight else naturalHeight * multiple
            val height = maxOf(spaced, minimumHeight ?: 0f)
            val snappedHeight = lineGridHeight(height, p.lineGridPitch)
            checkAutomaticHeight(snappedHeight, naturalHeight)
            val minimumShift = if (minimumHeight != null) height - naturalHeight else 0f
            // Word centers an inline picture within the next full grid slot without rescaling its pixels.
            return snappedHeight to (baseline + minimumShift + (snappedHeight - height) / 2f)
        }
        val metricRuns = if (p.runs.any { it is PdfTextRun && it.text.any { character -> !character.isBreakSpace() } })
            p.runs.filterNot { it is PdfTextRun && it.text.all { character -> character.isBreakSpace() } } else p.runs
        val mixedImage = if (metricRuns.size > 1 && metricRuns.all { it is PdfTextRun || it is PdfImageRun })
            metricRuns.filterIsInstance<PdfImageRun>().singleOrNull() else null
        val styles = metricRuns.mapNotNull { when (it) {
            is PdfInlineVector -> null
            is PdfImageRun -> if (it === mixedImage) null else throw PdfRenderException(
                PdfFailureCode.UNSUPPORTED_TEXT, "Automatic inline image spacing is not qualified")
            is PdfTextRun -> it.style; is PdfTab -> it.style; is PdfLineBreak -> it.style; is PdfPageBreak -> it.style; is PdfPageField -> it.style
            else -> throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Automatic inline image spacing is not qualified")
        } } + listOfNotNull(p.listLabel?.takeIf {
            it.markerPicture == null && (p.listMarkerAffectsLineHeight || it.markerOutline != null)
        }?.style)
        val metrics = styles.map { style ->
            val measured = measurer.measure("", style)
            style.runBorder?.let { border ->
                val padding = border.gap + border.stroke.width
                measured.copy(naturalAscent = measured.naturalAscent + padding,
                    naturalDescent = measured.naturalDescent + padding)
            } ?: measured
        }
        if (metrics.any { !it.naturalAscent.isFinite() || !it.naturalDescent.isFinite() || !it.lineGap.isFinite() })
            throw PdfRenderException(PdfFailureCode.INVALID_RESOURCE, "Natural font line metrics are unavailable")
        if (!allowMixed) {
            val ordinary = metrics.filterIndexed { index, _ -> styles[index].baselineShift == 0f }.ifEmpty { metrics }
            if (ordinary.map { Triple(it.naturalAscent, it.naturalDescent, it.lineGap) }.distinct().size > 1)
                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Mixed bidi natural line boxes are not qualified")
        }
        // The caller supplies the actual physical line. Never reuse a paragraph-wide maximum
        // when wrapped lines contain different sizes, faces or raised note markers.
        val minimum = p.minimumLineStyle?.let { measurer.measure("", it) }
        if (minimum != null && (!minimum.naturalAscent.isFinite() || !minimum.naturalDescent.isFinite() || !minimum.lineGap.isFinite()))
            throw PdfRenderException(PdfFailureCode.INVALID_RESOURCE, "Minimum line metrics are unavailable")
        val all = metrics + listOfNotNull(minimum)
        val vectorHeight = p.runs.filterIsInstance<PdfInlineVector>().maxOfOrNull { it.advanceHeight } ?: 0f
        val imageHeight = mixedImage?.let { it.image.height + it.padding.top + it.padding.bottom } ?: 0f
        if (mixedImage != null && (mixedImage.baselineShift != 0f || multiple > 1f && p.lineGridPitch == null)) {
            val textAscent = all.maxOf { it.naturalAscent + it.lineGap }
            val textDescent = all.maxOf { it.naturalDescent }
            val textHeight = textAscent + textDescent
            // Word scales the text leading around the picture but keeps its saved size and signed offset.
            val availableAscent = imageHeight + mixedImage.baselineShift + minOf(0f, multiple - 1f) * textAscent
            val baseline = maxOf(textAscent, availableAscent)
            // Text and a lowered picture share the same space below the baseline.
            val unscaledAscent = maxOf(textAscent, imageHeight + mixedImage.baselineShift)
            val unscaledDescent = maxOf(textDescent, -mixedImage.baselineShift)
            val unscaledHeight = unscaledAscent + unscaledDescent
            val height = unscaledHeight + (multiple - 1f) * textHeight
            checkAutomaticHeight(height, unscaledHeight * minOf(1f, multiple))
            return height to baseline
        }
        val pictureMarker = p.listLabel?.takeIf { it.markerPicture != null }?.let(::pictureMarkerMetrics)
        val ascent = maxOf(all.maxOfOrNull { it.naturalAscent + it.lineGap } ?: 0f, vectorHeight, imageHeight, pictureMarker?.ascent ?: 0f)
        val descent = maxOf(all.maxOfOrNull { it.naturalDescent } ?: 0f, pictureMarker?.descent ?: 0f)
        val naturalHeight = ascent + descent
        val gridHeight = lineGridHeight(naturalHeight, p.lineGridPitch)
        val spacedHeight = gridHeight * multiple
        val height = maxOf(spacedHeight, minimumHeight ?: 0f)
        checkAutomaticHeight(height, naturalHeight * minOf(1f, multiple))
        val gridLeading = if (p.lineGridPitch == null) 0f else (spacedHeight - naturalHeight) / 2f
        return height to (ascent * minOf(1f, multiple) + gridLeading + if (minimumHeight != null) height - gridHeight else 0f)
    }

    private fun lineGridHeight(height: Float, pitch: Float?): Float =
        if (pitch == null) height else kotlin.math.ceil(height / pitch - .0001f) * pitch

    internal fun unwrappedTextWidth(paragraph: PdfParagraph, measurer: TextMeasurer): Float =
        maximumLineWidth(words(paragraph.runs, measurer, false, paragraph.eastAsianCharacterWrapping,
            eastAsianRules = paragraph.eastAsianLineBreakRules, balanceEastAsianSpaceWidth = paragraph.balanceEastAsianSpaceWidth),
            scriptSpacing(paragraph))

    internal data class IntrinsicWidths(val minimum: Float, val maximum: Float, val widestDottedFiller: Float)

    internal fun intrinsicWidths(paragraph: PdfParagraph, measurer: TextMeasurer, breakDottedFillers: Boolean = false,
                                 breakWebAddresses: Boolean = false): IntrinsicWidths {
        if (paragraph.anchoredImages.isNotEmpty())
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Automatic table widths with tabs or floating images are not qualified")
        val tabIndex = paragraph.runs.indexOfFirst { it is PdfTab }
        if (tabIndex >= 0) {
            blankTabWidths(paragraph, tabIndex)?.let { return it }
            simpleInteriorTabWidths(paragraph, tabIndex, measurer)?.let { return it }
        }
        val runs = if (tabIndex >= 0) automaticTableTextRuns(paragraph) else paragraph.runs
        val groups = words(runs, measurer, paragraph.format.textDirection != null, paragraph.eastAsianCharacterWrapping,
            eastAsianRules = paragraph.eastAsianLineBreakRules, keepNoteWithPrevious = paragraph.listLabel == null,
            balanceEastAsianSpaceWidth = paragraph.balanceEastAsianSpaceWidth)
        var widestDottedFiller = 0f
        val minimum = groups.filter { group -> group.any { fragment -> fragment.text.any { !it.isBreakSpace() } } }.maxOfOrNull { group ->
            val full = group.sumOf { it.metrics.width.toDouble() }.toFloat()
            val filler = if (breakDottedFillers) fillerRange(group, paragraph.format.textDirection, includeUnderscores = false) else null
            when {
                group.any { it.discretionaryHyphen } -> minOf(full, discretionaryMinimumWidth(group, measurer))
                filler != null -> {
                    widestDottedFiller = maxOf(widestDottedFiller, full)
                    LongWordBreaks(group.map { it.text to requireNotNull(it.style) }, measurer, filler).maximumUnbreakableWidth
                }
                breakWebAddresses && tabIndex < 0 && paragraph.listLabel == null && paragraph.format.textDirection == null &&
                    !paragraph.breakLongWords -> minOf(full, minimumWebAddressWidth(group, measurer) ?: full)
                else -> full
            }
        } ?: 0f
        val indent = paragraph.format.leftIndent + paragraph.format.rightIndent + maxOf(0f, paragraph.format.firstLineIndent)
        val label = paragraph.listLabel?.let { measureListMarker(it, it.value.text, measurer).width } ?: 0f
        return IntrinsicWidths(maxOf(0f, minimum + indent + label),
            maxOf(0f, maximumLineWidth(groups, scriptSpacing(paragraph)) + indent + label),
            if (widestDottedFiller == 0f) 0f else widestDottedFiller + indent + label)
    }

    private fun webAddressFragments(word: List<Fragment>): Boolean = word.all {
        it.style != null && !it.style.fontFeatures.active && it.style.characterSpacing == 0f &&
            it.navigation?.destinations?.isNotEmpty() != true
    }

    private fun displaysWebLink(word: List<Fragment>): Boolean {
        val link = word.first().navigation?.link as? PdfLink.External ?: return false
        return word.all { it.navigation?.link == link } && word.joinToString("") { it.text } == link.uri
    }

    private fun minimumWebAddressWidth(word: List<Fragment>, measurer: TextMeasurer): Float? {
        if (!webAddressFragments(word)) return null
        val runs = word.map { it.text to requireNotNull(it.style) }
        val address = WebAddressBreaks.of(runs, measurer) ?: return null
        return if (address.plainWww || displaysWebLink(word)) LongWordBreaks(runs, measurer).maximumUnbreakableWidth
            else address.widestSegment()
    }

    private fun pictureMarkerMetrics(label: PdfListLabel): TextMetrics {
        val picture = requireNotNull(label.markerPicture)
        return TextMetrics(picture.width, maxOf(0f, picture.height + label.style.baselineShift),
            maxOf(0f, -label.style.baselineShift))
    }

    private fun measureListMarker(label: PdfListLabel, text: String, measurer: TextMeasurer): TextMetrics {
        if (label.markerPicture != null) return pictureMarkerMetrics(label)
        val outline = label.markerOutline
        if (outline != null) {
            val metrics = measurer.measure("", label.style)
            return metrics.copy(width = outline.advanceWidth, inkLeft = outline.clearance.left,
                inkRight = outline.clearance.left + outline.width)
        }
        try {
            return measurer.measure(text, label.style)
        } catch (error: PdfRenderException) {
            val point = text.singleOrNull()?.code
            if (error.code != PdfFailureCode.MISSING_GLYPH || point == null || point !in 0xE000..0xF8FF) throw error
            val hex = point.toString(16).uppercase(java.util.Locale.ROOT)
            throw PdfRenderException(PdfFailureCode.MISSING_GLYPH, "The supplied font cannot encode list marker U+$hex", label.style.fontId)
        }
    }

    private fun discretionaryMinimumWidth(word: List<Fragment>, measurer: TextMeasurer): Float {
        val lastText = word.indexOfLast { !it.discretionaryHyphen }
        var width = 0f
        var minimum = 0f
        for ((index, fragment) in word.withIndex()) {
            checkCancellation()
            if (!fragment.discretionaryHyphen) {
                width += fragment.metrics.width
            } else if (width > 0f && index < lastText) {
                val hyphen = measurer.measure("-", requireNotNull(fragment.style)).width
                minimum = maxOf(minimum, width + hyphen)
                width = 0f
            }
        }
        return maxOf(minimum, width)
    }

    private fun fillerRange(word: List<Fragment>, direction: PdfTextDirection?, includeUnderscores: Boolean = true): IntRange? {
        if (direction != null || word.any {
                it.style == null || it.style.fontFeatures.active || it.navigation?.link != null || it.semantics != null ||
                    it.tab != null || it.lineBreak != null || it.text.isEmpty()
            }) return null
        val text = word.joinToString("") { it.text }
        if (word.any { it.navigation != null }) {
            // A bookmarked dot leader can wrap, but its destination belongs to the first slice only.
            return text.indices.takeIf { text.length >= 3 && text.all { it == '.' || it == '\u2026' } }
        }
        return (if (includeUnderscores) LongWordBreaks.underscoreFiller(text) else null)
            ?: LongWordBreaks.dottedFiller(text)
    }

    private fun nextDefaultTab(cursor: Float, interval: Float): Float =
        (kotlin.math.floor((cursor + .001f) / interval) + 1) * interval

    private fun defaultTabFieldStart(format: PdfParagraphFormat, cursor: Float, interval: Float, tabs: Int): Float {
        // The first default tab before a hanging indent lands at that indent, then resumes the ordinary grid.
        val first = if (format.firstLineIndent < 0f && cursor < format.leftIndent - .001f) format.leftIndent
            else nextDefaultTab(cursor, interval)
        return if (tabs == 1) first else nextDefaultTab(first, interval) + (tabs - 2) * interval
    }

    private fun blankTabWidths(paragraph: PdfParagraph, tabIndex: Int): IntrinsicWidths? {
        val format = paragraph.format
        val settings = format.tabs ?: PdfTabSettings()
        val firstLineLeft = format.leftIndent + format.firstLineIndent
        if (tabIndex != 0 || paragraph.listLabel != null || paragraph.eastAsianCharacterWrapping ||
            format.alignment !in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) || format.textDirection != null ||
            firstLineLeft < 0f || format.rightIndent < 0f) return null
        val tabs = paragraph.runs.filterIsInstance<PdfTab>()
        if (tabs.size != paragraph.runs.size || tabs.any { tab ->
                tab.navigation != null || tab.style.underline || tab.style.strikethrough || tab.style.runBorder != null
            }) return null
        if (settings.stops.isNotEmpty()) {
            val stop = settings.stops.singleOrNull() ?: return null
            if (tabs.size != 1 || tabs.single().style.background != null ||
                stop.alignment != PdfTabAlignment.LEFT || stop.leader != PdfTabLeader.NONE || stop.position <= firstLineLeft + .001f)
                return null
            // Word sizes an automatic cell to its explicit stop even when the only tab is unpainted.
            val width = stop.position + format.rightIndent
            return IntrinsicWidths(width, width, 0f)
        }
        val lastPaintedTab = tabs.indexOfLast { it.style.background != null }
        val end = if (lastPaintedTab < 0) firstLineLeft
            else defaultTabFieldStart(format, firstLineLeft, settings.defaultInterval, lastPaintedTab + 1)
        val width = end + format.rightIndent
        return IntrinsicWidths(width, width, 0f)
    }

    private fun simpleInteriorTabWidths(paragraph: PdfParagraph, index: Int, measurer: TextMeasurer): IntrinsicWidths? {
        val runs = paragraph.runs
        if (index >= runs.lastIndex || paragraph.eastAsianCharacterWrapping) return null
        val format = paragraph.format
        val left = format.leftIndent + format.firstLineIndent
        val settings = format.tabs ?: PdfTabSettings()
        val tabs = runs.drop(index).takeWhile { it is PdfTab }.filterIsInstance<PdfTab>()
        if (format.alignment !in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) || format.textDirection != null || settings.stops.isNotEmpty() ||
            left < 0 || format.rightIndent < 0 || tabs.any { tab ->
                tab.navigation != null || tab.style.underline || tab.style.strikethrough
            }) return null
        val prefix = runs.subList(0, index)
        val suffix = runs.subList(index + tabs.size, runs.size)
        val tabField = suffix.takeWhile { it !is PdfLineBreak }
        val remainingLines = suffix.drop(tabField.size)

        fun isPlainField(runs: List<PdfInline>, requireText: Boolean = true): Boolean = runs.all {
            it is PdfTextRun && it.navigation == null && it.semantics == null && softHyphen !in it.text
        } && (!requireText || runs.any { (it as PdfTextRun).text.isNotBlank() })

        if (!isPlainField(prefix, requireText = false) || !isPlainField(tabField) || remainingLines.isNotEmpty() &&
            (format.leftIndent < 0f || !isPlainField(remainingLines.filterNot { it is PdfLineBreak }))) return null

        fun groups(runs: List<PdfInline>): List<List<Fragment>> =
            words(runs, measurer, bidi = false, eastAsianWrap = false)

        val cursor = left + maximumLineWidth(groups(prefix))
        val tabStart = if (paragraph.listLabel == null) defaultTabFieldStart(format, cursor, settings.defaultInterval, tabs.size)
            else nextDefaultTab(cursor, settings.defaultInterval) + (tabs.size - 1) * settings.defaultInterval
        val fieldGroups = groups(tabField)
        val tabbedWidth = tabStart + maximumLineWidth(fieldGroups)
        if (format.leftIndent < 0f) {
            val width = tabbedWidth + format.rightIndent
            return IntrinsicWidths(width, width, 0f)
        }
        val continuedGroups = groups(remainingLines)
        // After the tab, ordinary text can wrap at word boundaries and keep the continuation indent.
        fun advance(group: List<Fragment>): Float = group.sumOf { it.metrics.width.toDouble() }.toFloat()

        val firstPrintable = fieldGroups.indexOfFirst { group -> group.any { fragment -> fragment.text.isNotBlank() } }
        val firstWord = fieldGroups.take(firstPrintable + 1).sumOf { advance(it).toDouble() }.toFloat()
        fun widestWord(groups: List<List<Fragment>>): Float = groups
            .filter { group -> group.any { fragment -> fragment.text.isNotBlank() } }
            .maxOfOrNull(::advance) ?: 0f

        val afterTab = fieldGroups.drop(firstPrintable + 1)
        val minimumTabbed = minOf(tabbedWidth, maxOf(tabStart + firstWord, format.leftIndent + widestWord(afterTab)))
        val minimumContinued = if (continuedGroups.isEmpty()) 0f else format.leftIndent + widestWord(continuedGroups)
        val maximumContinued = if (continuedGroups.isEmpty()) 0f else format.leftIndent + maximumLineWidth(continuedGroups)
        val minimum = maxOf(minimumTabbed, minimumContinued)
        val maximum = maxOf(tabbedWidth, maximumContinued)
        return IntrinsicWidths(minimum + format.rightIndent, maximum + format.rightIndent, 0f)
    }

    private fun automaticTableTextRuns(paragraph: PdfParagraph): List<PdfInline> {
        val runs = paragraph.runs.dropLastWhile { it is PdfTab }
        val lastTextIndex = runs.indexOfLast { it !is PdfTextRun || it.text.isNotBlank() }
        val last = runs.getOrNull(lastTextIndex) as? PdfTextRun
        val format = paragraph.format
        // Plain terminal default tabs add no intrinsic printable content.
        // Preserve the controls and intervening spaces for the resolved line's width check.
        if (last == null || format.alignment != PdfAlignment.LEFT || format.textDirection != null ||
            !format.tabs?.stops.isNullOrEmpty() || runs.any { it is PdfTab } || last.style.underline ||
            last.style.strikethrough || last.style.background != null ||
            runs.subList(lastTextIndex + 1, runs.size).any { (it as PdfTextRun).style != last.style } ||
            paragraph.runs.subList(runs.size, paragraph.runs.size).any { (it as PdfTab).style != last.style })
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT,
                "Automatic table widths require plain terminal tabs or consecutive interior default tabs with optional background shading")
        return runs
    }

    private data class EastAsianSpacing(val numbers: PdfEastAsianNumberSpacing?, val latin: PdfEastAsianLatinSpacing?)

    private fun scriptSpacing(paragraph: PdfParagraph): EastAsianSpacing? {
        if (!paragraph.eastAsianCharacterWrapping || paragraph.format.textDirection != null) return null
        val numbers = paragraph.eastAsianNumberSpacing
        val latin = paragraph.eastAsianLatinSpacing
        return if (numbers == null && latin == null) null else EastAsianSpacing(numbers, latin)
    }

    private fun scriptGap(spacing: EastAsianSpacing?, left: Fragment?, right: Fragment?): Float {
        if (spacing == null) return 0f
        val before = left?.text?.lastOrNull() ?: return 0f
        val after = right?.text?.firstOrNull() ?: return 0f
        val beforeIsEastAsian = EastAsianLineBreaks.isUnshapedScript(Character.UnicodeScript.of(before.code))
        val afterIsEastAsian = EastAsianLineBreaks.isUnshapedScript(Character.UnicodeScript.of(after.code))
        return when {
            before in '0'..'9' && afterIsEastAsian -> spacing.numbers?.afterNumber ?: 0f
            after in '0'..'9' && beforeIsEastAsian -> spacing.numbers?.beforeNumber ?: 0f
            EastAsianLineBreaks.isAsciiLetter(before) && afterIsEastAsian -> spacing.latin?.afterLatin ?: 0f
            EastAsianLineBreaks.isAsciiLetter(after) && beforeIsEastAsian -> spacing.latin?.beforeLatin ?: 0f
            else -> 0f
        }
    }

    private fun maximumLineWidth(groups: List<List<Fragment>>, spacing: EastAsianSpacing? = null): Float {
        var line = 0f
        var widest = 0f
        var previous: Fragment? = null
        for (group in groups) {
            checkCancellation()
            if (group.any { it.lineBreak != null }) {
                widest = maxOf(widest, line)
                line = 0f
                previous = null
            } else {
                line += group.sumOf { it.metrics.width.toDouble() }.toFloat() + scriptGap(spacing, previous, group.firstOrNull())
                previous = group.lastOrNull()
            }
        }
        return maxOf(widest, line)
    }

    private data class Fragment(val text: String, val style: PdfTextStyle?, val metrics: TextMetrics, val image: PdfImage? = null,
        val tab: PdfTab? = null, val paintOffset: Float = 0f, val decoration: Boolean = false, val sourceStart: Int = 0,
        val navigation: PdfTextNavigation? = null, val semantics: PdfSpanSemantics? = null, val vector: PdfInlineVector? = null,
        val lineBreak: PdfLineBreak? = null, val hardBreak: PdfPageBreak? = null, val imagePadding: PdfMargins? = null,
        val imageClipToLine: Boolean = false, val automaticBreak: Boolean = false, val imageBaselineShift: Float = 0f,
        val leadingScriptGap: Float = 0f, val punctuationAllowance: EastAsianPunctuation.Allowance? = null) {
        val pageBreak: Boolean get() = hardBreak != null
        val discretionaryHyphen: Boolean get() = text.length == 1 && text[0] == softHyphen

        fun withSlice(slice: TextRunSlice) = copy(
            text = text.substring(slice.from, slice.until), metrics = slice.metrics, sourceStart = sourceStart + slice.from,
            navigation = if (slice.from == 0 || navigation?.destinations.isNullOrEmpty()) navigation else {
                navigation.link?.let { PdfTextNavigation(it, logicalId = navigation.logicalId) }
            },
        )
    }

    private fun punctuationCompressionLimit(paragraph: PdfParagraph, capacity: Float, lineEndCapacity: Float,
                                            fragments: Sequence<Fragment>): Float {
        if (!paragraph.centeredEastAsianPunctuation) return capacity * paragraph.eastAsianPunctuationCompressionFactor
        val interiorCapacity = capacity - lineEndCapacity
        // An isolated pair ending the line can use both bearings. Allow for Word's twip-rounded advance at that edge.
        if (lineEndCapacity > 0f && interiorCapacity <= lineEndCapacity + .001f)
            return capacity * paragraph.eastAsianPunctuationCompressionFactor + .1f
        val interiorFraction = if (lineEndCapacity == 0f) .825f else .75f
        val bearingLimit = lineEndCapacity + interiorCapacity * interiorFraction
        val lineLimit = if (lineEndCapacity == 0f) {
            minOf(bearingLimit, centeredTraditionalInteriorLimit(fragments) ?: bearingLimit)
        } else bearingLimit
        return lineLimit * paragraph.eastAsianPunctuationCompressionFactor
    }

    private fun centeredTraditionalInteriorLimit(fragments: Sequence<Fragment>): Float? {
        var count = 0
        var size = 0f
        for (fragment in fragments) {
            if (fragment.punctuationAllowance == null) continue
            val style = fragment.style ?: return null
            val character = fragment.text.singleOrNull() ?: return null
            if (character !in "、。，．" ||
                style.languageTag !in setOf("zh-TW", "zh-HK", "zh-MO") || style.size !in 8f..18f ||
                kotlin.math.abs(fragment.metrics.width - style.size) > .15f ||
                count != 0 && size != style.size) return null
            size = style.size
            count++
        }
        // Word limits the aggregate reduction to less than one full-width glyph when every mark is interior.
        // Leave two twips for Word's rounding at the boundary.
        return if (count > 0) size * count / (count + 1) - .1f else null
    }

    private fun punctuationCapacity(line: List<Fragment>, atLineStart: Boolean): Float =
        line.withIndex().sumOf { (index, fragment) ->
            fragment.punctuationAllowance?.total(first = index == 0 && atLineStart)?.toDouble() ?: 0.0
        }.toFloat()

    private fun words(runs: List<PdfInline>, measurer: TextMeasurer, bidi: Boolean, eastAsianWrap: Boolean,
                      defaultTabHyphenation: Boolean = false, eastAsianRules: PdfEastAsianLineBreakRules? = null,
                      keepNoteWithPrevious: Boolean = true,
                      compressEastAsianPunctuation: Boolean = false,
                      balanceEastAsianSpaceWidth: Boolean = false, centeredPunctuation: Boolean = false): List<List<Fragment>> {
        val groups = mutableListOf<MutableList<Fragment>>()
        var sourceOffset = 0
        var previousSpace: Boolean? = null
        var sawSoftHyphen = false
        val shaped = shapingRuns(runs)
        val horizontalEastAsian = eastAsianWrap && !bidi && shaped.none { run ->
            run is PdfTextRun && (softHyphen in run.text || run.style.fontFeatures.active &&
                (run.style.fontFeatures.standardLigatures || run.text.any {
                    !EastAsianLineBreaks.isAsciiLetter(it) && it !in '0'..'9' && it != '-'
                }))
        }
        val breaks = if (horizontalEastAsian) EastAsianLineBreaks.offsets(shaped, eastAsianRules, keepNoteWithPrevious) else null
        val punctuationCache by lazy(LazyThreadSafetyMode.NONE) {
            mutableMapOf<Pair<String, PdfTextStyle>, EastAsianPunctuation.Allowance>()
        }
        val terminalBorderSpaces by lazy(LazyThreadSafetyMode.NONE) { terminalBorderedSpaces(shaped) }
        for ((runIndex, run) in shaped.withIndex()) {
            if (run is PdfPageField) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Page fields require page-band resolution")
            if (run is PdfReferenceField || run is PdfSequenceField) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "References require document-wide resolution")
            if (run is PdfNoteCall || run is PdfNoteLabel) throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Notes require document-wide resolution")
            if (run is PdfLineBreak || run is PdfPageBreak) {
                val style = if (run is PdfLineBreak) run.style else (run as PdfPageBreak).style
                measurer.measure("", style)
                groups += mutableListOf(Fragment("\n", style, TextMetrics(0f, 0f, 0f), sourceStart = sourceOffset,
                    lineBreak = PdfLineBreak(style), hardBreak = run as? PdfPageBreak))
                previousSpace = null
                sourceOffset++
                continue
            }
            if (run is PdfTab) {
                groups += mutableListOf(Fragment("\t", run.style, TextMetrics(0f, 0f, 0f), tab = run))
                previousSpace = null
                sourceOffset++
                continue
            }
            if (run is PdfInlineVector) {
                groups += mutableListOf(Fragment("\uFFFC", null, TextMetrics(run.advanceWidth, run.advanceHeight, 0f), vector = run))
                previousSpace = null
                sourceOffset++
                continue
            }
            if (run is PdfImageRun) {
                groups += mutableListOf(Fragment("\uFFFC", null, TextMetrics(run.image.width + run.padding.left + run.padding.right,
                    run.image.height + run.padding.top + run.padding.bottom, 0f), run.image, imagePadding = run.padding,
                    imageClipToLine = run.clipToLine, imageBaselineShift = run.baselineShift))
                previousSpace = null
                sourceOffset++
                continue
            }
            run as PdfTextRun
            val trackedJapaneseKerning = run.style.eastAsianPunctuationKerning && run.style.languageTag == "ja-JP" &&
                run.style.characterSpacing > 0f
            val untrackedPunctuation = run.style.characterSpacing == 0f &&
                (compressEastAsianPunctuation || run.style.eastAsianPunctuationKerning)
            val trimPunctuation = (untrackedPunctuation || trackedJapaneseKerning) &&
                horizontalEastAsian && run.navigation == null && run.style.runBorder == null && run.style.baselineShift == 0f &&
                !run.style.underline && !run.style.strikethrough && run.style.background == null
            if (enSpace in run.text && (bidi || horizontalEastAsian || run.style.fontFeatures.active ||
                    run.style.characterSpacing != 0f || run.style.runBorder != null))
                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "An en space with shaping, tracking or run borders is not qualified")
            if (softHyphen in run.text && (bidi || runs.any { it is PdfTextRun && it.style.fontFeatures.active } ||
                    runs.any { it is PdfTab } || run.navigation?.destinations?.isNotEmpty() == true))
                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Discretionary hyphens with bidi, tabs, shaping or destinations are not qualified")
            requireSupportedText(if (softHyphen in run.text) run.text.replace(softHyphen.toString(), "") else run.text,
                bidi, horizontalEastAsian)
            val border = run.style.runBorder
            if (border != null && run.text.isNotEmpty()) {
                val blank = run.text.all { it == ' ' }
                if (bidi || horizontalEastAsian || run.navigation != null || run.semantics != null ||
                    run.text.isBlank() && !blank || blank && (run.style.underline || run.style.strikethrough || run.style.fontFeatures.active) ||
                    softHyphen in run.text || run.style.baselineShift != 0f)
                    throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Run borders require ordinary inline text")
                val trailing = blank && terminalBorderSpaces[runIndex]
                val style = if (trailing) run.style.withRunBorder(null).withBackground(null) else run.style
                val padding = if (trailing) 0f else border.gap + border.stroke.width
                val metrics = measurer.measure(if (trailing) "" else run.text, style)
                if (!metrics.naturalAscent.isFinite() || !metrics.naturalDescent.isFinite())
                    throw PdfRenderException(PdfFailureCode.INVALID_RESOURCE, "Run borders require natural font metrics")
                if (previousSpace != blank) groups += mutableListOf<Fragment>()
                groups.last() += Fragment(run.text, style, metrics.copy(width = metrics.width + 2f * padding),
                    paintOffset = padding, sourceStart = sourceOffset)
                previousSpace = blank
                sourceOffset += run.text.length
                continue
            }
            for (match in wordFragments.findAll(run.text)) {
                val space = match.value[0].isBreakSpace()
                val end = match.range.last + 1
                var start = match.range.first
                while (start < end) {
                    val boundary = breaks?.nextSetBit(sourceOffset + start + 1) ?: -1
                    var limit = if (boundary < 0) end else minOf(end, boundary - sourceOffset)
                    val punctuation = if (trimPunctuation && !space) EastAsianPunctuation.of(run.text[start], centeredPunctuation) else null
                    if (punctuation != null) limit = start + 1
                    else if (trimPunctuation && !space) {
                        val next = (start + 1 until limit).firstOrNull { EastAsianPunctuation.of(run.text[it], centeredPunctuation) != null }
                        if (next != null) limit = next
                    }
                    if (horizontalEastAsian && run.style.eastAsianDashAndEllipsis && !space) {
                        val dashOrEllipsis = (start until limit).firstOrNull {
                            EastAsianLineBreaks.isDashOrEllipsis(run.text[it].code)
                        }
                        if (dashOrEllipsis != null) limit = if (dashOrEllipsis == start) start + 1 else dashOrEllipsis
                    }
                    val text = run.text.substring(start, limit)
                    if (space != previousSpace || breaks?.get(sourceOffset + start) == true) groups += mutableListOf<Fragment>()
                    val discretionary = text.length == 1 && text[0] == softHyphen
                    if (discretionary) sawSoftHyphen = true
                    val metrics = if (discretionary) TextMetrics(0f, 0f, 0f) else measurer.measure(text, run.style)
                    val allowance = punctuation?.let { kind -> punctuationCache.getOrPut(text to run.style) {
                        kind.allowance(metrics.width, measurer.punctuationInk(text, run.style))
                    } }
                    groups.last() += Fragment(text, run.style, metrics, sourceStart = sourceOffset + start,
                        navigation = run.navigation, semantics = run.semantics, punctuationAllowance = allowance)
                    previousSpace = space
                    start = limit
                }
            }
            sourceOffset += run.text.length
        }
        if (horizontalEastAsian && shaped.any { it is PdfTextRun && it.style.eastAsianPunctuationKerning }) {
            for (group in groups) {
                kernEastAsianPunctuation(group)
                // A tracked glyph can use its bearings for a contextual pair, but not for line compression.
                for (index in group.indices) {
                    val fragment = group[index]
                    if (fragment.punctuationAllowance != null && (fragment.style?.characterSpacing ?: 0f) > 0f)
                        group[index] = fragment.copy(punctuationAllowance = null)
                }
            }
        }
        for (index in 1 until groups.lastIndex) {
            val gap = groups[index].singleOrNull() ?: continue
            val style = gap.style ?: continue
            if (!style.fontFeatures.active || gap.text.any { it != ' ' }) continue
            val previous = groups[index - 1].lastOrNull() ?: continue
            val next = groups[index + 1].firstOrNull() ?: continue
            if (previous.style == style && next.style == style && previous.tab == null && next.tab == null && previous.lineBreak == null && next.lineBreak == null) {
                groups[index][0] = gap.copy(metrics = measurer.gap(previous.text, gap.text, next.text, style))
            }
        }
        if (horizontalEastAsian && balanceEastAsianSpaceWidth) balanceEastAsianSpaces(groups)
        if (!bidi && !horizontalEastAsian && (defaultTabHyphenation || shaped.none { it is PdfTab })) {
            for ((index, group) in groups.withIndex()) {
                val automatic = automaticBreaks(group, measurer) ?: continue
                groups[index] = automatic
                sawSoftHyphen = true
            }
        }
        if (!sawSoftHyphen) return groups
        val printable = groups.filterNot { group -> group.all { it.discretionaryHyphen } }
        if (printable.isNotEmpty()) return printable

        // A paragraph of invisible controls still contributes a blank line.
        val first = groups.first().first()
        val style = requireNotNull(first.style).copy(underline = false).withStrikethrough(false).withBackground(null)
        return listOf(listOf(Fragment(" ", style, measurer.measure("", style))))
    }

    private fun balanceEastAsianSpaces(groups: List<MutableList<Fragment>>) {
        for (index in 1 until groups.lastIndex) {
            val spaces = groups[index]
            if (spaces.any { fragment -> fragment.text.isEmpty() || fragment.text.any { it != ' ' } }) continue
            val previous = groups[index - 1].lastOrNull()?.text.orEmpty()
            val next = groups[index + 1].firstOrNull()?.text.orEmpty()
            val leftIsWide = previous.isNotEmpty() && EastAsianLineBreaks.hasWideAdvance(previous.codePointBefore(previous.length))
            val rightIsWide = next.isNotEmpty() && EastAsianLineBreaks.hasWideAdvance(next.codePointAt(0))
            if (!leftIsWide && !rightIsWide) continue
            for (spaceIndex in spaces.indices) {
                val space = spaces[spaceIndex]
                val style = requireNotNull(space.style)
                if (style.characterSpacing != 0f || style.horizontalScale != 1f) continue
                spaces[spaceIndex] = space.copy(metrics = space.metrics.copy(width = space.text.length * style.size / 2f))
            }
        }
    }

    private fun kernEastAsianPunctuation(group: MutableList<Fragment>) {
        for (index in 1 until group.size) {
            val left = group[index - 1]
            val right = group[index]
            val leftStyle = left.style ?: continue
            val rightStyle = right.style ?: continue
            val leftAllowance = left.punctuationAllowance ?: continue
            val rightAllowance = right.punctuationAllowance ?: continue
            if (!leftStyle.eastAsianPunctuationKerning || !rightStyle.eastAsianPunctuationKerning ||
                leftStyle.fontId != rightStyle.fontId || leftStyle.size != rightStyle.size ||
                leftStyle.horizontalScale != rightStyle.horizontalScale ||
                leftStyle.characterSpacing != rightStyle.characterSpacing) continue
            val before = EastAsianPunctuation.of(left.text.single())
            val after = EastAsianPunctuation.of(right.text.single())
            val trackedJapanesePair = leftStyle.characterSpacing > 0f && leftStyle.languageTag == "ja-JP" &&
                rightStyle.languageTag == "ja-JP" && before == EastAsianPunctuation.CLOSING && right.text == "・"
            if (before?.kernsWith(after) != true && !trackedJapanesePair) continue
            val nominalHalfAdvance = (leftStyle.size * leftStyle.horizontalScale + leftStyle.characterSpacing) / 2f
            val reduction = minOf(nominalHalfAdvance, leftAllowance.trailing + rightAllowance.leading)
            val trailing = minOf(reduction, leftAllowance.trailing)
            val leading = reduction - trailing
            group[index - 1] = left.copy(metrics = left.metrics.copy(width = left.metrics.width - trailing),
                punctuationAllowance = leftAllowance.copy(trailing = leftAllowance.trailing - trailing))
            group[index] = right.copy(metrics = right.metrics.copy(width = right.metrics.width - leading),
                paintOffset = right.paintOffset - leading,
                punctuationAllowance = rightAllowance.copy(leading = rightAllowance.leading - leading))
        }
    }

    private fun terminalBorderedSpaces(runs: List<PdfInline>): java.util.BitSet {
        val terminal = java.util.BitSet()
        var visibleAfter = false
        for (index in runs.indices.reversed()) {
            checkCancellation()
            when (val run = runs[index]) {
                is PdfLineBreak, is PdfPageBreak -> visibleAfter = false
                is PdfTextRun -> if (run.text.any { it != ' ' }) visibleAfter = true
                    else if (!visibleAfter && run.style.runBorder != null) terminal.set(index)
                else -> visibleAfter = true
            }
        }
        return terminal
    }

    private fun automaticBreaks(group: List<Fragment>, measurer: TextMeasurer): MutableList<Fragment>? {
        val policy = group.firstOrNull()?.style?.automaticHyphenation ?: return null
        if (group.any { fragment ->
            val style = fragment.style ?: return@any true
            style.automaticHyphenation != policy || style.fontFeatures.active ||
                style.runBorder != null || style.baselineShift != 0f || fragment.navigation?.link != null ||
                fragment.semantics != null || fragment.discretionaryHyphen || fragment.lineBreak != null
        }) return null
        val text = group.joinToString("") { it.text }
        val first = text.indexOfFirst(Char::isLetter)
        val last = text.indexOfLast(Char::isLetter)
        if (first < 0 || text.take(first).any { it !in "([{„“’" } ||
            text.drop(last + 1).any { it !in ".,:;!?)]}“”’" }) return null
        val points = when (policy.language) {
            PdfHyphenationLanguage.GERMAN_1996 -> GermanHyphenation.breaks(text.substring(first, last + 1), policy.allowCapitals)
        }
        if (points.isEmpty()) return null
        val result = mutableListOf<Fragment>()
        var point = 0
        var position = 0
        for (fragment in group) {
            val style = requireNotNull(fragment.style)
            val end = position + fragment.text.length
            var start = 0
            fun append(until: Int) {
                val value = fragment.text.substring(start, until)
                result += fragment.copy(text = value, metrics = measurer.measure(value, style),
                    sourceStart = fragment.sourceStart + start)
            }
            while (point < points.size && first + points[point] <= end) {
                val limit = first + points[point++] - position
                if (start < limit) append(limit)
                result += Fragment(softHyphen.toString(), style, TextMetrics(0f, 0f, 0f),
                    sourceStart = fragment.sourceStart + limit, automaticBreak = true)
                start = limit
            }
            if (start < fragment.text.length) append(fragment.text.length)
            position = end
        }
        return result
    }

    private fun shapingRuns(runs: List<PdfInline>): List<PdfInline> {
        fun joinsAdjacentText(run: PdfTextRun): Boolean = run.style.fontFeatures.active || run.style.runBorder != null
        if (runs.none { it is PdfTextRun && joinsAdjacentText(it) }) return runs
        val result = mutableListOf<PdfInline>()
        var pending: PdfTextRun? = null
        val text = StringBuilder()

        fun flush() {
            pending?.let { result += it.copy(text = text.toString()) }
            pending = null
            text.setLength(0)
        }

        for (run in runs) {
            checkCancellation()
            if (run is PdfTextRun && joinsAdjacentText(run)) {
                val previous = pending
                if (previous != null && (previous.style != run.style || previous.navigation != run.navigation || previous.semantics != run.semantics)) {
                    if (run.style.runBorder != null && previous.style.runBorder == run.style.runBorder)
                        throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "A shared run border requires matching text styles")
                    flush()
                }
                if (pending == null) pending = run
                text.append(run.text)
            } else {
                flush()
                result += run
            }
        }
        flush()
        return result
    }

    fun requireSupportedText(text: String, bidi: Boolean = false, horizontalEastAsian: Boolean = false) {
        text.codePoints().forEach { point ->
            val script = Character.UnicodeScript.of(point)
            val category = Character.getType(point)
            val eastAsianSpace = horizontalEastAsian && point == ideographicSpace.code
            val unsupportedWhitespace = point != 32 && point != enSpace.code && !eastAsianSpace && Character.isWhitespace(point)
            if (unsupportedWhitespace && category == Character.SPACE_SEPARATOR.toInt()) {
                val code = point.toString(16).uppercase().padStart(4, '0')
                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Unsupported Unicode space U+$code (${Character.getName(point)})")
            }
            val privateGlyph = category == Character.PRIVATE_USE.toInt() && point in 0xE000..0xF8FF
            if ((script !in simpleScripts && !privateGlyph &&
                    !(horizontalEastAsian && EastAsianLineBreaks.isUnshapedScript(script)) &&
                    !(bidi && script == Character.UnicodeScript.HEBREW && point !in 0xFB1D..0xFB4F)) ||
                Character.isISOControl(point) || category in unshapedForbiddenTypes ||
                unsupportedWhitespace) {
                throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Text requires unsupported shaping or control handling")
            }
        }
    }

    private fun checkAutomaticHeight(height: Float, naturalHeight: Float) {
        if (!height.isFinite()) overflow("Automatic line height is not finite", height, 14_400f)
        if (height < 1f) overflow("Automatic line height is below minimum", 1f, height)
        if (height > 14_400f) overflow("Automatic line height exceeds layout limit", height, 14_400f)
        if (height < naturalHeight) overflow("Automatic line height is below natural content height", naturalHeight, height)
    }

    private fun overflow(reason: String, required: Float, available: Float, unit: String = "pt"): Nothing =
        throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW, "$reason; required=$required $unit; available=$available $unit")

    internal fun checkCancellation() {
        if (Thread.currentThread().isInterrupted) throw PdfRenderException(PdfFailureCode.CANCELLED, "PDF rendering cancelled")
    }

}
