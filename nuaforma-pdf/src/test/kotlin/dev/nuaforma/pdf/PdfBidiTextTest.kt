package dev.nuaforma.pdf

import org.apache.pdfbox.Loader
import org.apache.pdfbox.contentstream.operator.Operator
import org.apache.pdfbox.cos.COSNumber
import org.apache.pdfbox.pdfparser.PDFStreamParser
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PdfBidiTextTest {
    private val style = PdfTextStyle("regular", 11f, languageTag = "he-IL")
    private fun paragraph(text: String, direction: PdfTextDirection? = PdfTextDirection.RIGHT_TO_LEFT) =
        PdfParagraph(listOf(PdfTextRun(text, style)), 0f, 0f,
            PdfParagraphFormat(alignment = PdfAlignment.RIGHT, exactLineHeight = 18f, textDirection = direction))
    private fun document(p: PdfParagraph, width: Float = 400f) =
        PdfDocument(PdfPage(width, 240f, PdfMargins(20f, 20f, 20f, 20f)), listOf(p), PdfFlow())
    private fun extract(p: PdfParagraph, sorted: Boolean = false, width: Float = 400f) =
        Loader.loadPDF(PdfEngine().render(document(p, width), FoundationLetter.fonts())).use { pdf ->
            PDFTextStripper().also { it.sortByPosition = sorted }.getText(pdf).trim().replace(Regex("\\s+"), " ")
        }

    @Test fun `Hebrew with numbers keeps logical copy order in both extraction modes`() {
        for (text in listOf("שלום עולם 123", "מחיר 123.45 עבור 67 יחידות")) {
            val direction = PdfTextDirection.RIGHT_TO_LEFT
            assertEquals(text, extract(paragraph(text, direction)))
            assertEquals(text, extract(paragraph(text, direction), true))
        }
    }

    @Test fun `an RTL body bookmark retains its destination and logical text order`() {
        val plain = paragraph("שלום עולם")
        val bookmark = PdfTextNavigation(destinations = listOf(PdfDestination("RtlHeading", "RTL heading")))
        val marked = plain.copy(runs = listOf(PdfTextRun("שלום עולם", style, bookmark)))
        assertEquals(extract(plain), extract(marked))
        val bytes = PdfEngine().render(document(marked), FoundationLetter.fonts())
        Loader.loadPDF(bytes).use { pdf ->
            assertEquals(setOf("RtlHeading"), pdf.documentCatalog.names.dests.names.keys)
            assertEquals("RTL heading", pdf.documentCatalog.documentOutline.firstChild.title)
            assertTrue(pdf.getPage(0).annotations.isEmpty())
        }
        val link = PdfTextNavigation(PdfLink.External("https://example.test"))
        val failure = assertThrows(PdfRenderException::class.java) {
            extract(plain.copy(runs = listOf(PdfTextRun("שלום עולם", style, link))))
        }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, failure.code)
    }

    @Test fun `an RTL dotted form line wraps without losing or reordering marks`() {
        val dots = ".".repeat(404)
        val plain = paragraph(dots)
        val justified = plain.copy(format = plain.format.copy(alignment = PdfAlignment.JUSTIFY))
        val bytes = PdfEngine().render(document(justified, 180f), FoundationLetter.fonts())
        Loader.loadPDF(bytes).use { pdf ->
            val lines = PDFTextStripper().getText(pdf).lineSequence().filter { it.isNotBlank() }.toList()
            assertTrue(lines.size > 1)
            assertEquals(dots, lines.joinToString(""))
        }
    }

    @Test fun `an explicitly LTR signature line retains isolated Hebrew and neutral form marks`() {
        val text = "_________ שלום עולם _____________"
        val signature = paragraph(text, PdfTextDirection.LEFT_TO_RIGHT)
        val extracted = extract(signature)
        assertTrue(extracted.contains("שלום עולם"))
        assertEquals(text.count { it == '_' }, extracted.count { it == '_' })
        val failure = assertThrows(PdfRenderException::class.java) {
            extract(paragraph("Latin שלום", PdfTextDirection.LEFT_TO_RIGHT))
        }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, failure.code)
    }

    @Test fun `paragraph bidi context survives wrapping and mixed face boundaries`() {
        val text = "שלום עולם מסמך בעברית עם טקסט נוסף לצורך בדיקת גלישת שורות והמשך העבודה"
        val p = paragraph(text)
        assertEquals(text, extract(p, width = 180f))
        val mixed = PdfParagraph(listOf(PdfTextRun("שלום ", style), PdfTextRun("עולם ", style.copy(fontId = "bold")), PdfTextRun("123", style)),
            0f, 0f, p.format)
        assertEquals("שלום עולם 123", extract(mixed))
    }

    @Test fun `Hebrew paired brackets paint in their visual direction and copy in logical order`() {
        for (text in listOf("שלום (עולם) בדיקה", "(שלום עולם)", "שלום (עולם 123) בדיקה", "שלום [עולם 123] בדיקה", "[שלום עולם]")) {
            assertEquals(text, extract(paragraph(text)))
            assertEquals(text, extract(paragraph(text), sorted = true))
        }
    }

    @Test fun `a single Latin letter embedded within Hebrew copies in logical order`() {
        for (text in listOf("שלוםA עולם", "שלום A עולם", "שלום Aעולם")) {
            assertEquals(text, extract(paragraph(text)))
            assertEquals(text, extract(paragraph(text), sorted = true))
        }
        val wrapsAtLetter = paragraph("שלוםשלוםשלום A עולםעולםעולם")
        val error = assertThrows(PdfRenderException::class.java) {
            extract(wrapsAtLetter, width = 130f)
        }
        assertEquals("A Latin letter at a Hebrew line edge is not qualified", error.message)
    }

    @Test fun `unsupported direction controls marks and mirroring fail explicitly`() {
        for (text in listOf("שָׁלוֹם", "مرحبا", "שלום <עולם>", "שלום\u200F", "\uFB1D", "שלום NuaForma עולם", "HEA שלום", "שלום Мир", "שלום Αθήνα")) {
            assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
                PdfEngine().render(document(paragraph(text)), FoundationLetter.fonts())
            }.code, text)
        }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(document(paragraph("שלום", null)), FoundationLetter.fonts())
        }.code)
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(document(paragraph("שלום", PdfTextDirection.LEFT_TO_RIGHT)), FoundationLetter.fonts())
        }.code)
        val p = paragraph("שלום")
        assertEquals("שלום", extract(p.copy(format = p.format.copy(firstLineIndent = 10f))))
        assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(document(PdfParagraph(p.runs + PdfTab(style), format = p.format)), FoundationLetter.fonts())
        }
        assertThrows(PdfRenderException::class.java) {
            val image = PdfImage(FoundationLetter.resource("/fixtures/nuaforma-icon-transparent.png"), 12f, 12f)
            PdfEngine().render(document(PdfParagraph(p.runs + PdfImageRun(image), format = p.format)), FoundationLetter.fonts())
        }
        assertThrows(PdfRenderException::class.java) {
            val label = PdfListLabel(PdfListValue("rtl", 0, 1, "1."), style)
            PdfEngine().render(document(PdfParagraph(p.runs, format = p.format, listLabel = label)), FoundationLetter.fonts())
        }
    }

    @Test fun `ordinary leading tabs resolve Hebrew text from the right margin with Word alignment`() {
        val text = "שלום עולם"
        val body = paragraph(text)
        val starts = mutableListOf<Float>()
        val ends = mutableListOf<Float>()
        for (alignment in listOf(PdfTabAlignment.LEFT, PdfTabAlignment.CENTER, PdfTabAlignment.RIGHT)) {
            val p = body.copy(runs = listOf(PdfTab(style), PdfTab(style)) + body.runs,
                format = body.format.copy(rightIndent = 130f, firstLineIndent = -130f,
                    tabs = PdfTabSettings(listOf(PdfTabStop(40f), PdfTabStop(130f, alignment)))))
            val glyphs = mutableListOf<org.apache.pdfbox.text.TextPosition>()
            Loader.loadPDF(PdfEngine().render(document(p), FoundationLetter.fonts())).use { pdf ->
                val extracted = object : PDFTextStripper() {
                    override fun processTextPosition(text: org.apache.pdfbox.text.TextPosition) {
                        if (text.unicode.any { it != ' ' }) glyphs += text
                        super.processTextPosition(text)
                    }
                }.getText(pdf).trim()
                assertEquals(text, extracted)
            }
            starts += glyphs.minOf { it.xDirAdj }
            ends += glyphs.maxOf { it.xDirAdj + it.widthDirAdj }
        }
        assertEquals(250f, ends[0], .05f)
        assertEquals(250f, (starts[1] + ends[1]) / 2f, .05f)
        assertEquals(250f, starts[2], .05f)
    }

    @Test fun `a right-leading label and its mirrored punctuation retain the Word hanging tab`() {
        val p = paragraph("שלום עולם")
        val label = PdfListLabel(PdfListValue("rtl", 0, 15, "טו)"), style)
        val listed = p.copy(format = p.format.copy(rightIndent = 36f, firstLineIndent = -18f), listLabel = label)
        val positions = mutableListOf<org.apache.pdfbox.text.TextPosition>()
        Loader.loadPDF(PdfEngine().render(document(listed), FoundationLetter.fonts())).use { pdf ->
            object : PDFTextStripper() {
                override fun processTextPosition(text: org.apache.pdfbox.text.TextPosition) {
                    positions += text
                    super.processTextPosition(text)
                }
            }.getText(pdf)
        }
        val marker = positions.filter { it.xDirAdj > 344f }.sortedBy { it.xDirAdj }
        assertEquals(listOf("(", "ו", "ט"), marker.map { it.unicode })
        assertEquals(362f, marker.maxOf { it.xDirAdj + it.widthDirAdj }, .05f)
        assertEquals(344f, positions.filterNot { it in marker }.maxOf { it.xDirAdj + it.widthDirAdj }, .05f)
        assertTrue(marker.all { it.yDirAdj == positions.last().yDirAdj })
    }

    @Test fun `RTL decimal outline markers retain group order and mirror only the trailing punctuation`() {
        val paragraph = paragraph("שלום עולם")
        for ((logical, visual) in listOf("4.10" to "4.10", "4.10)" to "(4.10", "4.10." to ".4.10")) {
            val label = PdfListLabel(PdfListValue("rtl", 1, 10, logical), style)
            val listed = paragraph.copy(format = paragraph.format.copy(rightIndent = 72f, firstLineIndent = -36f), listLabel = label)
            val positions = mutableListOf<org.apache.pdfbox.text.TextPosition>()
            Loader.loadPDF(PdfEngine().render(document(listed), FoundationLetter.fonts())).use { pdf ->
                object : PDFTextStripper() {
                    override fun processTextPosition(text: org.apache.pdfbox.text.TextPosition) {
                        positions += text
                        super.processTextPosition(text)
                    }
                }.getText(pdf)
            }
            val marker = positions.filter { it.xDirAdj > 308f }.sortedBy { it.xDirAdj }
            assertEquals(visual, marker.joinToString("") { it.unicode })
            assertEquals(344f, marker.maxOf { it.xDirAdj + it.widthDirAdj }, .05f)
            assertEquals(308f, positions.filterNot { it in marker }.maxOf { it.xDirAdj + it.widthDirAdj }, .05f)
        }
    }

    @Test fun `RTL decimal list text observes stored hanging indents and explicit ruler stops`() {
        val paragraph = paragraph("שלום עולם")
        for ((implicit, explicitStop, rightEdge) in listOf(
            Triple(false, null, 344f), Triple(true, null, 337.5f), Triple(false, 40f, 340f),
        )) {
            val label = PdfListLabel(PdfListValue("rtl", 0, 4, "4."), style,
                useIndentAsImplicitTab = implicit, useParagraphTabStops = explicitStop != null)
            val ruler = explicitStop?.let { PdfTabSettings(listOf(PdfTabStop(it))) }
            val listed = paragraph.copy(format = paragraph.format.copy(rightIndent = 42.5f, firstLineIndent = -21.25f, tabs = ruler),
                listLabel = label)
            val letters = mutableListOf<org.apache.pdfbox.text.TextPosition>()
            Loader.loadPDF(PdfEngine().render(document(listed), FoundationLetter.fonts())).use { pdf ->
                object : PDFTextStripper() {
                    override fun processTextPosition(text: org.apache.pdfbox.text.TextPosition) {
                        if (text.unicode.any { it in 'א'..'ת' }) letters += text
                        super.processTextPosition(text)
                    }
                }.getText(pdf)
            }
            assertEquals(rightEdge, letters.maxOf { it.xDirAdj + it.widthDirAdj }, .05f)
        }
    }

    @Test fun `opted-in Hebrew justification can compress spaces to keep a nearly fitting line intact`() {
        val text = "שלום עולם מסמך בעברית"
        val plain = paragraph(text)
        val justified = plain.copy(format = plain.format.copy(alignment = PdfAlignment.JUSTIFY))
        val available = org.apache.pdfbox.pdmodel.PDDocument().use { pdf ->
            val ttf = FoundationLetter.resource("/fonts/LiberationSans-Regular.ttf")
            val face = org.apache.pdfbox.pdmodel.font.PDType0Font.load(pdf, ttf.inputStream())
            face.getStringWidth(text) * style.size / 1000f - .4f
        }
        fun lines(paragraph: PdfParagraph) = Loader.loadPDF(PdfEngine().render(
            document(paragraph, available + 40f), FoundationLetter.fonts())).use { pdf ->
            PDFTextStripper().getText(pdf).lineSequence().filter { it.isNotBlank() }.toList()
        }
        assertEquals(2, lines(justified).size)
        assertEquals(listOf(text), lines(justified.withJustifiedSpaceCompression(.10f)))
    }

    @Test fun `a justified Hebrew list keeps its marker and right-aligns the final line`() {
        val content = "שלום עולם מסמך בעברית עם טקסט נוסף לצורך בדיקת גלישת שורות והמשך העבודה ".repeat(2).trim()
        val p = paragraph(content)
        val label = PdfListLabel(PdfListValue("rtl", 0, 15, "טו)"), style)
        val listed = p.copy(format = p.format.copy(alignment = PdfAlignment.JUSTIFY, rightIndent = 36f, firstLineIndent = -18f),
            listLabel = label)
        val positions = mutableListOf<org.apache.pdfbox.text.TextPosition>()
        Loader.loadPDF(PdfEngine().render(document(listed, 260f), FoundationLetter.fonts())).use { pdf ->
            object : PDFTextStripper() {
                override fun processTextPosition(text: org.apache.pdfbox.text.TextPosition) {
                    if (text.unicode.any { !it.isWhitespace() }) positions += text
                    super.processTextPosition(text)
                }
            }.getText(pdf)
        }
        val lines = positions.groupBy { it.yDirAdj }.toSortedMap().values.toList()
        assertTrue(lines.size >= 3)
        val marker = lines.first().filter { it.xDirAdj > 204f }.sortedBy { it.xDirAdj }
        assertEquals(listOf("(", "ו", "ט"), marker.map { it.unicode })
        assertEquals(222f, marker.maxOf { it.xDirAdj + it.widthDirAdj }, .05f)
        assertEquals(20f, lines.first().minOf { it.xDirAdj }, .05f)
        assertEquals(204f, lines.last().maxOf { it.xDirAdj + it.widthDirAdj }, .05f)
    }

    @Test fun `solid decoration spans expanded spaces in justified Hebrew text`() {
        val text = "שלום עולם מסמך בעברית עם טקסט נוסף לצורך בדיקת גלישת שורות והמשך העבודה"
        val base = paragraph(text)
        val justified = base.copy(format = base.format.copy(alignment = PdfAlignment.JUSTIFY))
        val fonts = FoundationLetter.fonts()
        val engine = PdfEngine()
        for (paint in listOf(style.copy(underline = true), style.withStrikethrough(true))) {
            val decorated = justified.copy(runs = listOf(PdfTextRun(text, paint)))
            assertEquals(text, extract(decorated, width = 180f))
            Loader.loadPDF(engine.render(document(decorated, 180f), fonts)).use { pdf ->
                val tokens = PDFStreamParser(pdf.getPage(0)).parse()
                val bars = tokens.mapIndexedNotNull { index, token ->
                    if (token is Operator && token.name == "re")
                        (index - 4 until index).map { (tokens[it] as COSNumber).floatValue() }
                    else null
                }
                val firstLine = bars.groupBy { it[1] }.maxBy { it.key }.value.sortedBy { it[0] }
                assertEquals(20f, firstLine.first()[0], .02f)
                assertEquals(160f, firstLine.last()[0] + firstLine.last()[2], .02f)
                for ((left, right) in firstLine.zipWithNext()) assertEquals(left[0] + left[2], right[0], .02f)
            }
        }
        val dotted = style.copy(underline = true).withUnderlinePattern(PdfUnderlinePattern.DOTTED)
        val unsupported = justified.copy(runs = listOf(PdfTextRun(text, dotted)))
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
            engine.render(document(unsupported), fonts)
        }.code)
    }

    @Test fun `empty right to left justified lines retain their height`() {
        val following = paragraph("שלום עולם")
        val engine = PdfEngine()
        val fonts = FoundationLetter.fonts()

        fun position(runs: List<PdfInline>, alignment: PdfAlignment): Pair<Float, Float> {
            val blank = PdfParagraph(runs, 0f, 0f, following.format.copy(alignment = alignment))
            val paper = PdfDocument(document(following).page, listOf(blank, following), PdfFlow())
            return Loader.loadPDF(engine.render(paper, fonts)).use { pdf ->
                val positions = mutableListOf<org.apache.pdfbox.text.TextPosition>()
                object : PDFTextStripper() {
                    override fun processTextPosition(text: org.apache.pdfbox.text.TextPosition) {
                        if (text.unicode.any { it in '\u05D0'..'\u05EA' }) positions += text
                        super.processTextPosition(text)
                    }
                }.getText(pdf)
                positions.first().let { it.xDirAdj to it.yDirAdj }
            }
        }

        for (runs in listOf(listOf(PdfTextRun(" ", style)), listOf(PdfTextRun("\u00A0", style)),
            listOf(PdfLineBreak(style), PdfTextRun("  ", style)))) {
            assertEquals(position(runs, PdfAlignment.RIGHT), position(runs, PdfAlignment.JUSTIFY))
        }
        val tabs = following.copy(runs = listOf(PdfTextRun("שלום", style), PdfTab(style)),
            format = following.format.copy(alignment = PdfAlignment.JUSTIFY))
        val error = assertThrows(PdfRenderException::class.java) { engine.render(document(tabs), fonts) }
        assertEquals("Bidi justification with inline objects or tabs is not qualified", error.message)
    }

    @Test fun `Hebrew list line height follows the largest face used on the line`() {
        val format = paragraph("שלום").format.copy(alignment = PdfAlignment.JUSTIFY, exactLineHeight = null,
            automaticLineSpacing = PdfAutomaticLineSpacing(), rightIndent = 36f, firstLineIndent = -18f)
        val label = PdfListLabel(PdfListValue("rtl", 0, 1, "1."), style)
        val fonts = FoundationLetter.fonts()
        val engine = PdfEngine()
        fun positions(size: Float): List<org.apache.pdfbox.text.TextPosition> {
            val item = PdfParagraph(listOf(PdfTextRun("שלום ", style), PdfTextRun("עולם", style.copy(size = size))),
                0f, 0f, format, listLabel = label)
            val following = paragraph("בדיקה")
            val paper = PdfDocument(document(item).page, listOf(item, following), PdfFlow())
            return Loader.loadPDF(engine.render(paper, fonts)).use { pdf ->
                val found = mutableListOf<org.apache.pdfbox.text.TextPosition>()
                object : PDFTextStripper() {
                    override fun processTextPosition(text: org.apache.pdfbox.text.TextPosition) {
                        if (text.unicode.any { it in '\u05D0'..'\u05EA' }) found += text
                        super.processTextPosition(text)
                    }
                }.getText(pdf)
                found
            }
        }

        val uniform = positions(11f).groupBy { it.yDirAdj }.toSortedMap()
        val mixed = positions(16f).groupBy { it.yDirAdj }.toSortedMap()
        assertEquals(2, mixed.size)
        assertEquals(listOf(8, 5), mixed.values.map { it.size })
        assertTrue(mixed.firstKey() > uniform.firstKey())
        assertTrue(mixed.lastKey() > uniform.lastKey())
        assertEquals(344f, mixed.getValue(mixed.firstKey()).maxOf { it.xDirAdj + it.widthDirAdj }, .05f)
    }

    @Test fun `mixed Hebrew faces share the natural baseline in a page band cell`() {
        val page = PdfPage(400f, 240f, PdfMargins(80f, 20f, 20f, 20f))
        val body = paragraph("Ordinary body", null)
        val fonts = FoundationLetter.fonts()
        val engine = PdfEngine()
        for (alignment in listOf(PdfAlignment.RIGHT, PdfAlignment.JUSTIFY)) {
            val format = PdfParagraphFormat(alignment, automaticLineSpacing = PdfAutomaticLineSpacing(),
                textDirection = PdfTextDirection.RIGHT_TO_LEFT)
            val hebrew = PdfParagraph(listOf(PdfTextRun("שלום ", style), PdfTextRun("עולם", style.copy(size = 15f))),
                0f, 0f, format)
            val table = PdfTable(listOf(160f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(hebrew))))))
            val paper = PdfDocument(page, listOf(body), PdfFlow(header = PdfPageBand(10f, 60f, listOf(table))))
            Loader.loadPDF(engine.render(paper, fonts)).use { pdf ->
                val positions = mutableListOf<org.apache.pdfbox.text.TextPosition>()
                object : PDFTextStripper() {
                    override fun processTextPosition(text: org.apache.pdfbox.text.TextPosition) {
                        if (text.unicode.any { it in '\u05D0'..'\u05EA' }) positions += text
                        super.processTextPosition(text)
                    }
                }.getText(pdf)
                assertEquals(8, positions.size)
                assertEquals(1, positions.map { it.yDirAdj }.distinct().size)
                assertEquals(setOf(11f, 15f), positions.map { it.fontSize }.toSet())
                assertTrue(positions.first().yDirAdj in 10f..70f)
            }
        }
    }

    @Test fun `Hebrew list text and marker can reach their physical page margins`() {
        val text = "שלום עולם מסמך בעברית עם טקסט נוסף לצורך בדיקת גלישת שורות והמשך העבודה ".repeat(2).trim()
        val base = paragraph(text)
        val tabs = PdfTabSettings(listOf(PdfTabStop(4.55f, PdfTabAlignment.LEFT)))
        val format = base.format.copy(alignment = PdfAlignment.JUSTIFY, leftIndent = -12f,
            rightIndent = 8f, firstLineIndent = -18f, tabs = tabs)
        val label = PdfListLabel(PdfListValue("rtl", 0, 1, "1."), style)
        val listed = base.copy(format = format, listLabel = label)
        val engine = PdfEngine()
        val fonts = FoundationLetter.fonts()

        Loader.loadPDF(engine.render(document(listed), fonts)).use { pdf ->
            val positions = mutableListOf<org.apache.pdfbox.text.TextPosition>()
            object : PDFTextStripper() {
                override fun processTextPosition(text: org.apache.pdfbox.text.TextPosition) {
                    if (text.unicode.any { it.isLetterOrDigit() }) positions += text
                    super.processTextPosition(text)
                }
            }.getText(pdf)
            val first = positions.groupBy { it.yDirAdj }.toSortedMap().values.first()
            val textPositions = first.filter { it.unicode.any(Char::isLetter) }
            assertEquals(8f, textPositions.minOf { it.xDirAdj }, .05f)
            assertEquals(375.45f, textPositions.maxOf { it.xDirAdj + it.widthDirAdj }, .05f)
            assertTrue(first.single { it.unicode == "1" }.xDirAdj > 380f)
        }

        for (offPage in listOf(format.copy(leftIndent = -21f), format.copy(firstLineIndent = -30f))) {
            val error = assertThrows(PdfRenderException::class.java) {
                engine.render(document(listed.copy(format = offPage)), fonts)
            }
            assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)
        }
    }

    @Test fun `shared engine isolates Hebrew numbers under concurrency`() {
        val pool = Executors.newFixedThreadPool(4)
        val engine = PdfEngine(); val fonts = FoundationLetter.fonts()
        try {
            val jobs = (1..12).map { n -> pool.submit<String> {
                val text = "שלום עולם $n"
                Loader.loadPDF(engine.render(document(paragraph(text)), fonts)).use {
                    PDFTextStripper().getText(it).trim()
                }
            } }
            jobs.forEachIndexed { i, job -> assertEquals("שלום עולם ${i + 1}", job.get(30, TimeUnit.SECONDS)) }
        } finally { pool.shutdownNow(); assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS)) }
    }
}
