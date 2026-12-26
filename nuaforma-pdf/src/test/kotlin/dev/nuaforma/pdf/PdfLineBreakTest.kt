package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PdfLineBreakTest {
    private val style = PdfTextStyle("regular", 10f)
    private val page = PdfPage(200f, 200f, PdfMargins(10f, 10f, 10f, 10f))
    private val measure = TextMeasurer { text, font ->
        assertFalse(text.contains('\n'))
        TextMetrics(text.length * 10f, font.size * .8f, font.size * .2f)
    }

    private fun paragraph(vararg runs: PdfInline, format: PdfParagraphFormat = PdfParagraphFormat(exactLineHeight = 10f)) =
        PdfParagraph(runs.toList(), 0f, 0f, format)

    private fun layout(p: PdfParagraph) = PageLayouter.layout(PdfDocument(page, listOf(p)), measure)

    @Test
    fun `a nonbreaking space keeps adjacent Han text in the same group across runs`() {
        val style = PdfTextStyle("regular", 10f)
        fun offsets(space: String) = EastAsianLineBreaks.offsets(
            listOf(PdfTextRun("甲乙", style), PdfTextRun(space, style), PdfTextRun("丙丁", style)),
            rules = null, keepNoteWithPrevious = false)
        val ordinary = offsets(" ")
        assertTrue(ordinary[2] && ordinary[3])
        val nonbreaking = offsets("\u00A0")
        assertFalse(nonbreaking[2] || nonbreaking[3])
        assertTrue(nonbreaking[1] && nonbreaking[4])
    }

    @Test
    fun `East Asian space balancing measures and wraps preserved mixed-script text`() {
        val widths = TextMeasurer { value, _ -> TextMetrics(
            value.sumOf { if (it == ' ') 2.5 else 10.0 }.toFloat(), 8f, 2f,
        ) }
        val original = paragraph(PdfTextRun("甲 A B 乙", style)).withEastAsianCharacterWrapping(true)
        val balanced = original.withEastAsianSpaceWidthBalancing(true)
        assertEquals(47.5f, PageLayouter.unwrappedTextWidth(original, widths), .001f)
        assertEquals(52.5f, PageLayouter.unwrappedTextWidth(balanced, widths), .001f)
        assertEquals(52.5f, PageLayouter.intrinsicWidths(balanced, widths).maximum, .001f)
        assertEquals(1, FlowLayouter.paragraph(original, 50f, widths).lines.size)
        assertEquals(2, FlowLayouter.paragraph(balanced, 50f, widths).lines.size)
        assertTrue(balanced.copy(spaceAfter = 2f).balanceEastAsianSpaceWidth)
    }

    @Test
    fun `centered East Asian punctuation shares its bearings after reserving the line ending`() {
        val widths = object : TextMeasurer {
            override fun measure(text: String, style: PdfTextStyle) = this@PdfLineBreakTest.measure.measure(text, style)

            override fun ink(text: String, style: PdfTextStyle): TextMetrics {
                val metrics = measure(text, style)
                return when (text) {
                    "（", "「" -> metrics.copy(inkLeft = 5f)
                    "）", "」" -> metrics.copy(inkRight = 5f)
                    "、" -> metrics.copy(inkLeft = 4f, inkRight = 6f)
                    else -> metrics
                }
            }
        }
        val text = "甲乙（丙）、「丁戊」庚"
        val p = paragraph(PdfTextRun(text, style)).withEastAsianCharacterWrapping(true)
            .withEastAsianPunctuationCompression(true).withCenteredEastAsianPunctuation(true)
        val lines = FlowLayouter.paragraph(p, 80f, widths).lines
        val first = lines.first().filterIsInstance<PositionedText>()
        assertEquals(text.dropLast(1), first.joinToString("") { it.text })
        assertEquals("庚", lines.last().filterIsInstance<PositionedText>().joinToString("") { it.text })
        assertEquals(16.25f, first.first { it.text == "（" }.x - first[0].x, .01f)
        assertEquals(40.625f, first.first { it.text == "、" }.x - first[0].x, .01f)
        assertEquals(75f, first.last().x - first[0].x, .01f)

        val isolatedPair = p.copy(runs = listOf(PdfTextRun("議通知（附錄）請閱", style)))
        val isolatedLines = FlowLayouter.paragraph(isolatedPair, 80f, widths).lines
        assertEquals("議通知（附錄）請", isolatedLines.first().filterIsInstance<PositionedText>().joinToString("") { it.text })
        assertEquals("閱", isolatedLines.last().filterIsInstance<PositionedText>().joinToString("") { it.text })
    }

    @Test
    fun `centered Traditional Chinese interior punctuation stops compression before one full glyph`() {
        val widths = object : TextMeasurer {
            override fun measure(text: String, style: PdfTextStyle) = this@PdfLineBreakTest.measure.measure(text, style)
            override fun ink(text: String, style: PdfTextStyle) = measure(text, style).let { metrics ->
                if (text == "，") metrics.copy(inkLeft = 4f, inkRight = 6f) else metrics
            }
        }
        val content = "甲乙，丙丁，戊己，庚辛，壬癸後文"
        fun firstLine(width: Float, language: String?) = FlowLayouter.paragraph(
            paragraph(PdfTextRun(content, style.copy(languageTag = language)))
                .withEastAsianCharacterWrapping(true)
                .withEastAsianPunctuationCompression(true)
                .withCenteredEastAsianPunctuation(true),
            width, widths).lines.first().filterIsInstance<PositionedText>().joinToString("") { it.text }
        assertEquals(content.take(13), firstLine(126f, "zh-TW"))
        assertEquals(content.take(14), firstLine(133f, "zh-TW"))
        assertEquals(content.take(14), firstLine(126f, null))
    }

    @Test
    fun `a fitted Japanese horizontal bar can stay at the end of a wrapped line`() {
        val ordinary = PdfTextRun("\u2015", style)
        val fitted = PdfTextRun(ordinary.text, style.withEastAsianDashAndEllipsis(true))
        fun offsets(bar: PdfTextRun) = EastAsianLineBreaks.offsets(
            listOf(PdfTextRun("資料一", style), bar, PdfTextRun("Client", style)),
            rules = null, keepNoteWithPrevious = false)
        assertFalse(offsets(ordinary)[4])
        assertTrue(offsets(fitted)[4])
    }

    @Test
    fun `a justified Japanese grid distributes space between the tracked glyphs`() {
        val tracked = style.copy(languageTag = "ja-JP").withCharacterSpacing(1f)
        val p = paragraph(PdfTextRun("甲乙丙丁戊", tracked),
            format = PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY, automaticLineSpacing = PdfAutomaticLineSpacing(1.5f)))
            .withEastAsianCharacterWrapping(true)
        val widths = TextMeasurer { text, font -> TextMetrics(text.length * (font.size + font.characterSpacing), 8f, 2f) }
        val lines = FlowLayouter.paragraph(p, 40f, widths).lines
        val first = lines.first().filterIsInstance<PositionedText>()
        assertEquals("甲乙丙", first.joinToString("") { it.text })
        assertEquals(listOf(0f, 14.5f, 29f), first.map { it.x })
        assertEquals("丁戊", lines.last().filterIsInstance<PositionedText>().joinToString("") { it.text })
    }

    @Test
    fun `automatic grid multiples scale and center each physical line slot`() {
        val p = paragraph(PdfTextRun("first", style), PdfLineBreak(style), PdfTextRun("second", style),
            format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing(1.5f)))
            .withLineGridPitch(18f)
        val result = layout(p)
        assertEquals(2, result.lineBoxes.size)
        val baselines = result.elements.filterIsInstance<PositionedText>().map { it.baseline }
        assertEquals(listOf(26.5f, 53.5f), baselines)
        assertEquals(18f, p.copy().lineGridPitch)
    }

    @Test
    fun `line breaks retain one paragraph and restart text at the continuation indent`() {
        val p = paragraph(PdfTextRun("ab", style), PdfLineBreak(style), PdfTextRun("cd", style),
            format = PdfParagraphFormat(leftIndent = 20f, firstLineIndent = 10f, exactLineHeight = 10f))
        val result = layout(p)
        val text = result.elements.filterIsInstance<PositionedText>()
        assertEquals(listOf("ab", "cd"), text.map { it.text })
        assertEquals(listOf(40f, 30f), text.map { it.x })
        assertEquals(listOf(18f, 28f), text.map { it.baseline })
        assertEquals(2, result.lineBoxes.size)
    }

    @Test
    fun `leading consecutive and trailing controls preserve every empty line`() {
        val result = layout(paragraph(PdfLineBreak(style), PdfTextRun("a", style), PdfLineBreak(style), PdfLineBreak(style)))
        assertEquals(4, result.lineBoxes.size)
        assertEquals(listOf(18f, 28f, 38f, 48f), result.elements.filterIsInstance<PositionedText>().map { it.baseline })
        assertEquals(listOf("", "a", "", ""), result.elements.filterIsInstance<PositionedText>().map { it.text })
        assertEquals(2, layout(paragraph(PdfLineBreak(style))).lineBoxes.size)
    }

    @Test
    fun `only empty lines use break or paragraph-mark metrics like Word`() {
        val p = paragraph(PdfTextRun("a", style), PdfLineBreak(style.copy(size = 20f)), PdfTextRun("b", style),
            format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing()))
        val result = layout(p)
        assertEquals(listOf(10f, 10f), result.lineBoxes.map { it.height })
        assertEquals(listOf("a", "b"), result.elements.filterIsInstance<PositionedText>().map { it.text })
        val empty = paragraph(PdfLineBreak(style.copy(size = 20f)), format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing()))
            .withParagraphMarkStyle(style.copy(size = 12f))
        assertEquals(listOf(20f, 12f), layout(empty).lineBoxes.map { it.height })
        val minimum = p.withMinimumLineStyle(style.copy(size = 20f))
        assertEquals(listOf(20f, 20f), layout(minimum).lineBoxes.map { it.height })
    }

    @Test
    fun `tab alignment and automatic table widths stop at a forced line end`() {
        val p = paragraph(PdfTab(style), PdfTextRun("ab", style), PdfLineBreak(style), PdfTextRun("cdef", style),
            format = PdfParagraphFormat(exactLineHeight = 10f, tabs = PdfTabSettings(listOf(PdfTabStop(50f, PdfTabAlignment.RIGHT)))))
        val texts = layout(p).elements.filterIsInstance<PositionedText>().filter { it.text.isNotBlank() }
        assertEquals(listOf(40f, 10f), texts.map { it.x })
        val widths = PageLayouter.intrinsicWidths(paragraph(PdfTextRun("ab", style), PdfLineBreak(style), PdfTextRun("cdef", style)), measure)
        assertEquals(40f, widths.minimum)
        assertEquals(40f, widths.maximum)
    }

    @Test
    fun `bidi source offsets include the line control and never encode a newline glyph`() {
        val result = layout(paragraph(PdfTextRun("אבג", style), PdfLineBreak(style), PdfTextRun("דהו", style),
            format = PdfParagraphFormat(exactLineHeight = 10f, textDirection = PdfTextDirection.RIGHT_TO_LEFT, alignment = PdfAlignment.RIGHT)))
        val text = result.elements.filterIsInstance<PositionedText>()
        assertEquals(listOf("גבא", "והד"), text.map { it.text })
        assertEquals(listOf(18f, 28f), text.map { it.baseline })
    }

    @Test
    fun `controls are bounded and real PDF output retains content and empty lines`() {
        val many = PdfParagraph(List(1000) { PdfLineBreak(style) })
        assertDoesNotThrow { PdfDocument(page, listOf(many, many)) }
        assertThrows(IllegalArgumentException::class.java) { PdfDocument(page, listOf(many, many, paragraph(PdfLineBreak(style)))) }
        for (p in listOf(paragraph(PdfTextRun("Alpha", style), PdfLineBreak(style), PdfTextRun("Beta", style)), paragraph(PdfLineBreak(style)))) {
            Loader.loadPDF(PdfEngine().render(PdfDocument(page, listOf(p), PdfFlow()), FoundationLetter.fonts())).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                val text = PDFTextStripper().getText(pdf)
                assertFalse(text.contains('\uFFFD'))
                if (p.runs.any { it is PdfTextRun }) assertTrue(text.contains("Alpha") && text.contains("Beta"))
                else assertTrue(text.isBlank())
            }
        }
    }

    @Test
    fun `list labels remain single and natural table width uses the widest explicit line`() {
        val label = PdfListLabel(PdfListValue("list", 0, 1, "1"), style, suffix = PdfListSuffix.SPACE)
        val p = paragraph(PdfTextRun("one", style), PdfLineBreak(style), PdfTextRun("two", style),
            format = PdfParagraphFormat(leftIndent = 20f, firstLineIndent = -20f, exactLineHeight = 10f)).copy(listLabel = label)
        assertEquals(listOf("1", "one", "two"), layout(p).elements.filterIsInstance<PositionedText>().map { it.text })

        fun table(p: PdfParagraph) = PdfTable(listOf(80f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(p))))), widthPolicy = PdfTableWidthPolicy.FIT_CONTENTS)

        val broken = table(paragraph(PdfTextRun("ab", style), PdfLineBreak(style), PdfTextRun("cdef", style)))
        val plain = table(paragraph(PdfTextRun("cdef", style)))
        assertEquals(TableWidthResolver.resolve(plain, measure, 180f).columnWidths, TableWidthResolver.resolve(broken, measure, 180f).columnWidths)
    }

    @Test
    fun `paragraph mark style is immutable and survives every existing copy path`() {
        val original = PdfParagraph(listOf(PdfLineBreak(style)))
        val mark = style.copy(size = 12f)
        val changed = original.withParagraphMarkStyle(mark)
        assertNull(original.paragraphMarkStyle)
        for (copy in listOf(changed.copy(), changed.withSpacing(PdfParagraphSpacing()), changed.withPageOffset(null),
            changed.withMinimumLineStyle(style), changed.withMinimumLineHeight(20f), changed.withUnderlineTrailingSpaces(true)))
            assertSame(mark, copy.paragraphMarkStyle)
        assertNull(changed.withParagraphMarkStyle(null).paragraphMarkStyle)
    }

    @Test
    fun `disabling justification at a soft break leaves automatic line wrapping justified`() {
        val source = paragraph(PdfTextRun("a bb", style), PdfLineBreak(style),
            PdfTextRun("aaa bbb ccc ddd eee fff ggg hhh iii jjj", style),
            format = PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY, automaticLineSpacing = PdfAutomaticLineSpacing()))
            .withLineGridPitch(18f)
        val changed = source.withSoftLineBreakJustification(false).copy().withSpacing(PdfParagraphSpacing())
        fun measured(p: PdfParagraph) = layout(p).elements.filterIsInstance<PositionedText>()
            .filter { it.text.isNotBlank() }.map { Triple(it.text, it.x, it.baseline) }

        val stretched = measured(source)
        val natural = measured(changed)
        assertTrue(source.justifySoftLineBreaks)
        assertFalse(changed.justifySoftLineBreaks)
        assertEquals(18f, changed.lineGridPitch)
        assertEquals(170f, stretched.single { it.first == "bb" }.second)
        assertEquals(30f, natural.single { it.first == "bb" }.second)
        assertEquals(stretched.drop(2), natural.drop(2))
        assertTrue(natural.map { it.third }.distinct().size > 2)
    }

    @Test
    fun `character oriented East Asian lines can break across adjacent styled runs`() {
        val p = paragraph(PdfTextRun("東京都", style), PdfTextRun("（日本語）", style.copy(color = PdfColor(10, 20, 30))),
            format = PdfParagraphFormat(rightIndent = 140f, exactLineHeight = 10f))
        val ordinary = assertThrows(PdfRenderException::class.java) { layout(p) }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, ordinary.code)

        val enabled = p.withEastAsianCharacterWrapping(true).copy(spaceAfter = 0f)
        val lines = layout(enabled).elements.filterIsInstance<PositionedText>().groupBy { it.baseline }.values
            .map { row -> row.joinToString("") { it.text } }
        assertEquals(listOf("東京都（", "日本語）"), lines)
        assertTrue(enabled.eastAsianCharacterWrapping)
        assertEquals(80f, PageLayouter.unwrappedTextWidth(enabled, measure), .01f)
    }

    @Test
    fun `East Asian justification distributes only wrapped lines between consecutive characters`() {
        for (firstLine in listOf("東京都", "東京・")) {
            val source = paragraph(PdfTextRun(firstLine + "日本", style),
                format = PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY, rightIndent = 145f, exactLineHeight = 10f))
                .withEastAsianCharacterWrapping(true)
                .withEastAsianLineBreakRules(PdfEastAsianLineBreakRules(cannotStartLine = "・"))
            val lines = layout(source).elements.filterIsInstance<PositionedText>().groupBy { it.baseline }.values.toList()

            assertEquals(listOf(firstLine, "日本"), lines.map { line -> line.joinToString("") { it.text } })
            assertEquals(25f, lines[0].last().x - lines[0].first().x, .01f)
            assertEquals(10f, lines[1].last().x - lines[1].first().x, .01f)
        }
    }

    @Test
    fun `only the available punctuation side bearings shrink when an East Asian line needs room`() {
        val withInk = object : TextMeasurer {
            override fun measure(text: String, style: PdfTextStyle) = this@PdfLineBreakTest.measure.measure(text, style)

            override fun ink(text: String, style: PdfTextStyle): TextMetrics {
                val metrics = measure(text, style)
                return when (text) {
                    "。" -> metrics.copy(inkRight = 5f)
                    "（" -> metrics.copy(inkLeft = 5f)
                    "・", "：", "；" -> metrics.copy(inkLeft = 2.5f, inkRight = 7.5f)
                    else -> metrics
                }
            }
        }
        fun source(punctuation: Char, enabled: Boolean = true) = paragraph(PdfTextRun("東${punctuation}京", style))
            .withEastAsianCharacterWrapping(true)
            .withEastAsianLineBreakRules(PdfEastAsianLineBreakRules(cannotStartLine = "。：；・", cannotEndLine = "（"))
            .withEastAsianPunctuationCompression(enabled)
        fun lines(p: PdfParagraph, width: Float) = FlowLayouter.paragraph(p, width, withInk).lines
            .map { line -> line.filterIsInstance<PositionedText>() }

        for ((punctuation, position) in listOf('。' to 10f, '（' to 7f, '・' to 8.5f, '：' to 8.5f, '；' to 8.5f)) {
            val enabled = source(punctuation)
            val fitted = lines(enabled, 27f).single()
            assertEquals("東${punctuation}京", fitted.joinToString("") { it.text })
            assertEquals(position, fitted[1].x - fitted[0].x, .01f)
            assertEquals(17f, fitted[2].x - fitted[0].x, .01f)
            assertEquals(20f, lines(enabled, 32f).single().last().x, .01f)
            assertEquals(2, lines(enabled, 24f).size)
            assertEquals(2, lines(source(punctuation, enabled = false), 27f).size)
            assertTrue(enabled.copy(spaceAfter = 2f).eastAsianPunctuationCompression)
            val limited = enabled.withEastAsianPunctuationCompressionFactor(.5f)
            assertEquals(2, lines(limited, 27f).size)
            assertEquals(28f, lines(limited, 28f).single().last().x + 10f, .01f)
            assertEquals(.5f, limited.copy(spaceAfter = 2f).eastAsianPunctuationCompressionFactor)
        }
    }

    @Test
    fun `adjacent East Asian punctuation shares its whitespace with wrapping and compression`() {
        val withInk = object : TextMeasurer {
            override fun measure(text: String, style: PdfTextStyle) = this@PdfLineBreakTest.measure.measure(text, style)

            override fun ink(text: String, style: PdfTextStyle): TextMetrics {
                val metrics = measure(text, style)
                return when (text) {
                    "。", "）" -> metrics.copy(inkRight = 5f)
                    "「", "（" -> metrics.copy(inkLeft = 5f)
                    else -> metrics
                }
            }
        }
        fun source(text: String, kerning: Boolean = true) = paragraph(PdfTextRun(text, style.withEastAsianPunctuationKerning(kerning)))
            .withEastAsianCharacterWrapping(true)
            .withEastAsianLineBreakRules(PdfEastAsianLineBreakRules(cannotStartLine = "。）", cannotEndLine = "「（"))
        fun lines(p: PdfParagraph, width: Float) = FlowLayouter.paragraph(p, width, withInk).lines
            .map { line -> line.filterIsInstance<PositionedText>() }

        assertEquals(2, lines(source("東。）京", kerning = false), 36f).size)
        assertEquals(listOf(0f, 10f, 15f, 25f), lines(source("東。）京"), 36f).single().map { it.x })
        assertEquals(listOf(0f, 10f, 15f, 25f), lines(source("東「（京"), 45f).single().map { it.x })
        assertEquals(listOf("東。）", "京"), lines(source("東。）京"), 34f).map { line -> line.joinToString("") { it.text } })
        val combined = source("東。）京").withEastAsianPunctuationCompression(true)
        assertEquals(listOf(0f, 10f, 15f, 22f), lines(combined, 32f).single().map { it.x })
    }

    @Test
    fun `tracked Japanese closing punctuation keeps half-grid kerning`() {
        val tracked = style.copy(languageTag = "ja-JP").withCharacterSpacing(.6f).withEastAsianPunctuationKerning(true)
        val withInk = object : TextMeasurer {
            override fun measure(text: String, style: PdfTextStyle) =
                this@PdfLineBreakTest.measure.measure(text, style).let { measured ->
                    measured.copy(width = measured.width + text.length * style.characterSpacing)
                }

            override fun ink(text: String, style: PdfTextStyle): TextMetrics {
                val metrics = measure(text, style)
                return if (text == "）") metrics.copy(inkRight = 5f) else metrics
            }
        }
        for (next in listOf('，', '・')) {
            val source = paragraph(PdfTextRun("東）${next}京", tracked)).withEastAsianCharacterWrapping(true)
                .withEastAsianLineBreakRules(PdfEastAsianLineBreakRules(cannotStartLine = "），・"))
            val printed = FlowLayouter.paragraph(source, 60f, withInk).lines.single().filterIsInstance<PositionedText>()
            assertEquals(4, printed.size)
            for ((index, x) in listOf(0f, 10.6f, 15.9f, 26.5f).withIndex()) assertEquals(x, printed[index].x, .001f)
        }
    }

    @Test
    fun `automatic East Asian number gaps stay between words on the same line`() {
        val source = paragraph(PdfTextRun("東12京大", style),
            format = PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY, rightIndent = 145f, exactLineHeight = 10f))
            .withEastAsianCharacterWrapping(true)
            .withEastAsianNumberSpacing(PdfEastAsianNumberSpacing(beforeNumber = 3f, afterNumber = 2f))
        val lines = layout(source).elements.filterIsInstance<PositionedText>().groupBy { it.baseline }.values.toList()

        assertEquals(55f, PageLayouter.unwrappedTextWidth(source, measure), .01f)
        assertEquals(listOf("東", "12"), lines[0].map { it.text })
        assertEquals(15f, lines[0][1].x - lines[0][0].x, .01f)
        assertEquals(listOf("京", "大"), lines[1].map { it.text })
        assertEquals(lines[0][0].x, lines[1][0].x, .01f)
    }

    @Test
    fun `East Asian justification treats a Latin abbreviation as a single word`() {
        val source = paragraph(PdfTextRun("東（", style), PdfTextRun("ABC", style), PdfTextRun("）京都", style),
            format = PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY, rightIndent = 115f, exactLineHeight = 10f))
            .withEastAsianCharacterWrapping(true)
            .withEastAsianLineBreakRules(PdfEastAsianLineBreakRules(cannotStartLine = "）", cannotEndLine = "（"))
        val lines = layout(source).elements.filterIsInstance<PositionedText>().groupBy { it.baseline }.values.toList()

        assertEquals(listOf("東（ABC）", "京都"), lines.map { line -> line.joinToString("") { it.text } })
        assertTrue(lines.first().any { it.text == "ABC" })
        assertEquals(55f, lines.first().last().x - lines.first().first().x, .01f)
    }

    @Test
    fun `a closing parenthesis may hang in the right margin after a justified abbreviation`() {
        val source = paragraph(PdfTextRun("東（", style), PdfTextRun("ABC", style), PdfTextRun("）京都", style),
            format = PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY, exactLineHeight = 10f))
            .withEastAsianCharacterWrapping(true)
            .withEastAsianLineBreakRules(PdfEastAsianLineBreakRules(cannotStartLine = "）", cannotEndLine = "（"))
            .withHangingEastAsianPunctuation(true)

        fun lines(p: PdfParagraph, margin: Float) = FlowLayouter.paragraph(p, 55f, measure,
            permitMarginOverflow = true, rightMarginAllowance = margin, ordinaryBody = true).lines
            .map { line -> line.filterIsInstance<PositionedText>() }

        val hanging = lines(source, 10f)
        assertEquals(listOf("東（ABC）", "京都"), hanging.map { line -> line.joinToString("") { it.text } })
        assertEquals(55f, hanging.first().last().x, .01f)
        assertEquals(lines(source.withHangingEastAsianPunctuation(false), 10f), lines(source, 5f))
    }

    @Test
    fun `only the last Traditional Chinese terminal mark may extend into a justified line margin`() {
        val source = paragraph(PdfTextRun("甲乙丙丁？！後文", style),
            format = PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY, exactLineHeight = 10f))
            .withEastAsianCharacterWrapping(true)
            .withEastAsianLineBreakRules(PdfEastAsianLineBreakRules(cannotStartLine = "？！"))
            .withHangingEastAsianTerminalMarks(true)
        assertTrue(source.copy().hangingEastAsianTerminalMarks)
        fun lines(p: PdfParagraph, width: Float, margin: Float) = FlowLayouter.paragraph(p, width, measure,
            permitMarginOverflow = true, rightMarginAllowance = margin, ordinaryBody = true).lines
            .map { line -> line.filterIsInstance<PositionedText>() }
        val outer = lines(source, 51f, 10f)
        assertEquals(listOf("甲乙丙丁？！", "後文"), outer.map { line -> line.joinToString("") { it.text } })
        assertEquals(51f, outer.first().last().x, .01f)
        val narrow = lines(source, 49f, 10f)
        assertEquals("甲乙丙", narrow.first().joinToString("") { it.text })
        assertEquals(lines(source.withHangingEastAsianTerminalMarks(false), 51f, 10f), lines(source, 51f, 5f))
    }

    @Test
    fun `left aligned Chinese note text can hang a closing stop while keeping its preceding character`() {
        val source = paragraph(PdfTextRun("東京都。", style))
            .withEastAsianCharacterWrapping(true)
            .withEastAsianLineBreakRules(PdfEastAsianLineBreakRules(cannotStartLine = "。"))
            .withHangingEastAsianPunctuation(true)

        fun lines(margin: Float) = FlowLayouter.paragraph(source, 31f, measure,
            permitMarginOverflow = true, rightMarginAllowance = margin).lines
            .map { line -> line.filterIsInstance<PositionedText>().joinToString("") { it.text } }

        assertEquals(listOf("東京都。"), lines(10f))
        assertEquals(listOf("東京", "都。"), lines(0f))
    }

    @Test
    fun `a Chinese footnote marker stays on the same line as the preceding character`() {
        val note = PdfTextRun("1", style, semantics = PdfSpanSemantics("call", PdfSemanticRole.NOTE_REFERENCE, "note"))
        val source = paragraph(PdfTextRun("東京都", style), note, PdfTextRun("。日本", style),
            format = PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY, rightIndent = 145f, exactLineHeight = 10f))
            .withEastAsianCharacterWrapping(true)
            .withEastAsianLineBreakRules(PdfEastAsianLineBreakRules(cannotStartLine = "。"))
        val lines = layout(source).elements.filterIsInstance<PositionedText>().groupBy { it.baseline }.values.toList()

        assertEquals(listOf("東京", "都1。", "日本"), lines.map { line -> line.joinToString("") { it.text } })
        assertEquals(10f, lines[1][1].x - lines[1][0].x, .01f)
    }

    @Test
    fun `a Chinese list can move a footnote marker after a full line without moving the preceding character`() {
        val note = PdfTextRun("1", style, semantics = PdfSpanSemantics("call", PdfSemanticRole.NOTE_REFERENCE, "note"))
        val source = paragraph(PdfTextRun("東京都", style), note, PdfTextRun("。", style),
            format = PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY, leftIndent = 15f, firstLineIndent = -15f,
                rightIndent = 135f, exactLineHeight = 10f))
            .copy(listLabel = PdfListLabel(PdfListValue("list", 0, 1, "•"), style, tabStop = 15f))
            .withEastAsianCharacterWrapping(true)
            .withEastAsianLineBreakRules(PdfEastAsianLineBreakRules(cannotStartLine = "。"))
        val lines = layout(source).elements.filterIsInstance<PositionedText>().groupBy { it.baseline }.values

        assertEquals(listOf("•東京都", "1。"), lines.map { line -> line.joinToString("") { it.text } })
    }

    @Test
    fun `Chinese justification keeps dotted numbers together and stretches the following space once`() {
        val source = paragraph(PdfTextRun("1.1. 中文文字", style),
            format = PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY, rightIndent = 105f, exactLineHeight = 10f))
            .withEastAsianCharacterWrapping(true)
            .withEastAsianNumberSpacing(PdfEastAsianNumberSpacing(0f, 0f))
        val lines = layout(source).elements.filterIsInstance<PositionedText>().groupBy { it.baseline }.values.toList()

        assertEquals(listOf("1.1. 中文", "文字"), lines.map { line -> line.joinToString("") { it.text } })
        val first = lines.first()
        assertEquals("1.1.", first.first().text)
        assertEquals(40f, first[1].x - first[0].x, .01f)
        assertEquals(65f, first.last().x - first[0].x, .01f)
        assertEquals(10f, lines[1].last().x - lines[1].first().x, .01f)
    }

    @Test
    fun `space after a number can wrap an ideograph without adding a gap after a fullwidth colon`() {
        val source = paragraph(PdfTextRun("東：12京王", style),
            format = PdfParagraphFormat(rightIndent = 129f, exactLineHeight = 10f))
            .withEastAsianCharacterWrapping(true)
            .withEastAsianNumberSpacing(PdfEastAsianNumberSpacing(2.5f, 2f))
        val lines = layout(source).elements.filterIsInstance<PositionedText>().groupBy { it.baseline }.values

        assertEquals(62f, PageLayouter.unwrappedTextWidth(source, measure), .01f)
        assertEquals(listOf("東：12", "京王"), lines.map { line -> line.joinToString("") { it.text } })
    }

    @Test
    fun `Han to Latin spacing and number spacing apply independently without a line-start gap`() {
        val source = paragraph(PdfTextRun("甲A乙2丙", style))
            .withEastAsianCharacterWrapping(true)
            .withEastAsianLatinSpacing(PdfEastAsianLatinSpacing(2f, 1f))
            .withEastAsianNumberSpacing(PdfEastAsianNumberSpacing(3f, 1.5f))

        assertEquals(57.5f, PageLayouter.unwrappedTextWidth(source, measure), .01f)
        val lines = FlowLayouter.paragraph(source, 35f, measure).lines.map { it.filterIsInstance<PositionedText>() }
        assertEquals(listOf("甲A乙", "2丙"), lines.map { line -> line.joinToString("") { it.text } })
        assertEquals(12f, lines[0][1].x - lines[0][0].x, .01f)
        assertEquals(lines[0][0].x, lines[1][0].x, .01f)
        assertEquals(11.5f, lines[1][1].x - lines[1][0].x, .01f)
    }

    @Test
    fun `a leading footnote tab can share a line with hanging Chinese punctuation`() {
        val label = PdfTextRun("1", style, semantics = PdfSpanSemantics("note-label", PdfSemanticRole.LABEL))
        val source = paragraph(label, PdfTab(style), PdfTextRun("東京都，", style),
            format = PdfParagraphFormat(exactLineHeight = 10f,
                tabs = PdfTabSettings(listOf(PdfTabStop(15f, PdfTabAlignment.LEFT)), 36f)))
            .withEastAsianCharacterWrapping(true)
            .withEastAsianLineBreakRules(PdfEastAsianLineBreakRules(cannotStartLine = "，"))
            .withHangingEastAsianPunctuation(true)

        val measured = FlowLayouter.paragraph(source, 46f, measure, permitMarginOverflow = true, rightMarginAllowance = 10f)

        assertEquals(1, measured.lines.size)
        assertEquals("1 東京都，", measured.lines.single().filterIsInstance<PositionedText>().joinToString("") { it.text })
    }

    @Test
    fun `justified Chinese lines keep consecutive ellipses together at their original advance`() {
        val source = paragraph(PdfTextRun("東京……日本語", style),
            format = PdfParagraphFormat(alignment = PdfAlignment.JUSTIFY, rightIndent = 125f, exactLineHeight = 10f))
            .withEastAsianCharacterWrapping(true)
            .withEastAsianNumberSpacing(PdfEastAsianNumberSpacing(0f, 0f))
            .withEastAsianLineBreakRules(PdfEastAsianLineBreakRules(cannotStartLine = "…"))
        val lines = layout(source).elements.filterIsInstance<PositionedText>().groupBy { it.baseline }.values.toList()

        assertEquals(listOf("東京……日", "本語"), lines.map { line -> line.joinToString("") { it.text } })
        val consecutive = lines.first().filter { it.text == "…" }
        assertEquals(2, consecutive.size)
        assertEquals(10f, consecutive.last().x - consecutive.first().x, .01f)
    }

    @Test
    fun `ideographic spaces keep their advance in qualified East Asian text`() {
        val ordinary = paragraph(PdfTextRun("A\u3000B", style))
        val unsupported = assertThrows(PdfRenderException::class.java) { layout(ordinary) }
        assertEquals("Unsupported Unicode space U+3000 (IDEOGRAPHIC SPACE)", unsupported.message)

        val value = "東\u3000京"
        val eastAsian = paragraph(PdfTextRun("東\u3000", style), PdfTextRun("京", style.copy(color = PdfColor(10, 20, 30))))
            .withEastAsianCharacterWrapping(true)
        val painted = layout(eastAsian).elements.filterIsInstance<PositionedText>()
        assertEquals(value, painted.joinToString("") { it.text })
        assertEquals(30f, PageLayouter.unwrappedTextWidth(eastAsian, measure), .01f)
        assertEquals(20f, painted.last().x - painted.first().x, .01f)

        val narrow = eastAsian.copy(format = PdfParagraphFormat(rightIndent = 160f, exactLineHeight = 10f))
        val wrapped = layout(narrow).elements.filterIsInstance<PositionedText>()
        assertEquals(listOf("東", "京"), wrapped.map { it.text })
        assertEquals(wrapped.first().x, wrapped.last().x)
        assertTrue(wrapped.last().baseline > wrapped.first().baseline)
    }

    @Test
    fun `custom line start and end rules preserve complete marked groups across styled runs`() {
        val paragraph = paragraph(PdfTextRun("東京都", style), PdfTextRun("（日本語）", style.copy(color = PdfColor(10, 20, 30))),
            format = PdfParagraphFormat(rightIndent = 140f, exactLineHeight = 10f))
            .withEastAsianCharacterWrapping(true)
        val controlled = paragraph.withEastAsianLineBreakRules(PdfEastAsianLineBreakRules("）", "（")).copy(spaceAfter = 0f)

        fun lines(value: PdfParagraph) = layout(value).elements.filterIsInstance<PositionedText>().groupBy { it.baseline }.values
            .map { row -> row.joinToString("") { it.text } }

        assertEquals(listOf("東京都（", "日本語）"), lines(paragraph))
        assertEquals(listOf("東京都", "（日本", "語）"), lines(controlled))
        assertEquals(80f, PageLayouter.unwrappedTextWidth(controlled, measure), .01f)
    }

    @Test
    fun `extra line leading expands natural height without changing preceding glyph advances`() {
        val larger = style.withAdditionalLineLeading(4f).copy()
        assertEquals(4f, larger.additionalLineLeading)
        assertThrows(IllegalArgumentException::class.java) { larger.withAdditionalLineLeading(-1f) }
        fun baselines(face: PdfTextStyle): List<Pair<Float, Float>> {
            val body = paragraph(PdfTextRun("A", face), PdfLineBreak(face), PdfTextRun("B", face),
                format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing()))
            return Loader.loadPDF(PdfEngine().render(PdfDocument(page, listOf(body), PdfFlow()), FoundationLetter.fonts())).use { pdf ->
                val positions = mutableListOf<Pair<Float, Float>>()
                val stripper = object : PDFTextStripper() {
                    override fun processTextPosition(position: TextPosition) {
                        if (position.unicode in setOf("A", "B")) positions += position.xDirAdj to position.yDirAdj
                        super.processTextPosition(position)
                    }
                }
                stripper.getText(pdf)
                positions
            }
        }
        val ordinary = baselines(style)
        val expanded = baselines(larger)
        assertEquals(2, expanded.size)
        assertEquals(ordinary.map { it.first }, expanded.map { it.first })
        assertEquals(2f, expanded[0].second - ordinary[0].second, .02f)
        assertEquals(6f, expanded[1].second - ordinary[1].second, .02f)
    }

    @Test
    fun `automatic cell widths measure simple interior default stops after their text`() {
        val format = PdfParagraphFormat(leftIndent = 10f, firstLineIndent = 2f, rightIndent = 5f,
            tabs = PdfTabSettings(defaultInterval = 30f))
        val body = paragraph(PdfTextRun("AB", style), PdfTab(style), PdfTextRun("Z", style), format = format)
        val width = PageLayouter.intrinsicWidths(body, measure)
        assertEquals(75f, width.minimum)
        assertEquals(75f, width.maximum)
        val text = layout(body).elements.filterIsInstance<PositionedText>()
        assertEquals(70f, text.single { it.text == "Z" }.x)

        val decorated = body.copy(runs = listOf(PdfTextRun("AB", style), PdfTab(style.copy(underline = true)), PdfTextRun("Z", style)))
        val failure = assertThrows(PdfRenderException::class.java) { PageLayouter.intrinsicWidths(decorated, measure) }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, failure.code)
    }
}
