package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.FlowLayouter
import dev.nuaforma.pdf.internal.PositionedImage
import dev.nuaforma.pdf.internal.PositionedText
import dev.nuaforma.pdf.internal.PositionedVector
import dev.nuaforma.pdf.internal.TableLayouter
import dev.nuaforma.pdf.internal.TextMeasurer
import dev.nuaforma.pdf.internal.TextMetrics
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PdfNumberingTest {
    private fun rule(pattern: String, format: PdfNumberFormat = PdfNumberFormat.DECIMAL, start: Int = 1, restart: Int? = null, legal: Boolean = false) = PdfListLevel(format, pattern, start, restart, legal)
    private fun resolve(levels: List<PdfListLevel>, steps: List<Int>, id: String = "list") = PdfNumbering.resolve(listOf(PdfListDefinition(id, levels)), steps.map { PdfListStep(id, it) }).map { it.text }

    @Test fun `nested counters restart after ancestors while instances remain independent`() {
        val levels = listOf(rule("%1."), rule("%1.%2."), rule("%1.%2.%3."))
        assertEquals(listOf("1.", "1.1.", "1.1.1.", "1.1.2.", "1.2.", "1.2.1.", "2.", "2.1.", "2.1.1."), resolve(levels, listOf(0,1,2,2,1,2,0,1,2)))
        val values = PdfNumbering.resolve(listOf(PdfListDefinition("a", levels), PdfListDefinition("b", levels)), listOf(PdfListStep("a",0),PdfListStep("b",0),PdfListStep("a",0)))
        assertEquals(listOf("1.","1.","2."),values.map { it.text })
        assertEquals(listOf("a","b","a"),values.map { it.instanceId })
    }

    @Test fun `continued instances can share a sequence with explicit restarts`() {
        val a=PdfListDefinition("a",listOf(rule("%1")),"shared")
        val b=PdfListDefinition("b",listOf(rule("%1",start=7)),"shared")
        val steps=listOf(PdfListStep("a",0),PdfListStep("a",0),PdfListStep("b",0,true),PdfListStep("b",0),PdfListStep("a",0))
        assertEquals(listOf("1","2","7","8","9"),PdfNumbering.resolve(listOf(a,b),steps).map { it.text })
    }

    @Test fun `custom restart and never restart preserve qualified counters`() {
        val levels = listOf(rule("%1."),rule("%2)",PdfNumberFormat.LOWER_LETTER),rule("%3)",PdfNumberFormat.LOWER_ROMAN,restart=-1))
        assertEquals(listOf("1.","a)","i)","ii)","2.","a)","iii)"),resolve(levels,listOf(0,1,2,2,0,1,2)))
        val custom= listOf(rule("%1"),rule("%2"),rule("%3",restart=0))
        assertEquals(listOf("1","1","1","2","2","2","1","1"),resolve(custom,listOf(0,1,2,1,2,0,1,2)))
    }

    @Test
    fun `an unnumbered level retains literal punctuation and restarts its descendants`() {
        val levels = listOf(rule("%1."), rule("", PdfNumberFormat.NONE), rule("%1.%2.%3."))
        val steps = listOf(0, 1, 2, 1, 2, 0)
        assertEquals(listOf("1.", "", "1..1.", "", "1..1.", "2."), resolve(levels, steps))
        val literal = levels.toMutableList().apply { set(1, rule("(%2)", PdfNumberFormat.NONE)) }
        assertEquals(listOf("1.", "()", "1..1.", "()", "1..1.", "2."), resolve(literal, steps))
    }

    @Test
    fun `an empty marker reserves its suffix without adding printed text`() {
        val style = PdfTextStyle("regular", 10f)
        val label = PdfListLabel(PdfListValue("list", 0, null, ""), style, tabStop = 36f)
        val paragraph = PdfParagraph(listOf(PdfTextRun("BODY", style)), 0f, 0f,
            PdfParagraphFormat(leftIndent = 36f, firstLineIndent = -12f, exactLineHeight = 16f), label)
        val page = PdfPage(180f, 180f, PdfMargins(20f, 20f, 20f, 20f))
        Loader.loadPDF(PdfEngine().render(PdfDocument(page, listOf(paragraph), PdfFlow()), FoundationLetter.fonts())).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            assertEquals("BODY", PDFTextStripper().getText(pdf).trim())
        }
    }

    @Test
    fun `centering a list glyph preserves the body baseline and list advance`() {
        val style = PdfTextStyle("body", 10f)
        val marker = PdfListLabel(PdfListValue("list", 0, null, "\u2022"), PdfTextStyle("marker", 10f), tabStop = 36f)
        val measure = TextMeasurer { text, font ->
            if (font.fontId == "marker") TextMetrics(text.length * 5f, 9.5f, 2.5f, lineGap = 0f)
            else TextMetrics(text.length * 5f, 8.5f, 2.5f, lineGap = 0f)
        }
        val paragraph = PdfParagraph(listOf(PdfTextRun("Body", style)),
            format = PdfParagraphFormat(leftIndent = 36f, firstLineIndent = -12f), listLabel = marker)
            .withMinimumLineHeight(16f)

        fun positions(block: PdfParagraph) = FlowLayouter.paragraph(block, 150f, measure).lines.single()
            .filterIsInstance<PositionedText>().associateBy { it.text }

        val baseline = positions(paragraph)
        val centered = positions(paragraph.withCenteredListMarker(true).copy())
        assertEquals(baseline.getValue("Body"), centered.getValue("Body"))
        assertEquals(baseline.getValue("\u2022").x, centered.getValue("\u2022").x)
        assertEquals(.5f, centered.getValue("\u2022").baseline - baseline.getValue("\u2022").baseline, .001f)
    }

    @Test
    fun `a consumed stop and a distant ruler stop keep the generated suffix near the list indent`() {
        val style = PdfTextStyle("regular", 10f)
        val marker = "1.1."
        val label = PdfListLabel(PdfListValue("list", 1, null, marker), style, useParagraphTabStops = true)
        val measure = object : TextMeasurer {
            override fun measure(text: String, style: PdfTextStyle) = TextMetrics(text.length * 5f, 8f, 2f)

            override fun ink(text: String, style: PdfTextStyle) =
                measure(text, style).let { if (text == marker) it.copy(inkRight = 17f) else it }
        }

        fun position(vararg stops: Float): Float {
            val format = PdfParagraphFormat(leftIndent = 36f, firstLineIndent = -18f, exactLineHeight = 16f,
                tabs = PdfTabSettings(stops.map { PdfTabStop(it, PdfTabAlignment.LEFT) }))
            val paragraph = PdfParagraph(listOf(PdfTextRun("BODY", style)), format = format, listLabel = label)
            return FlowLayouter.paragraph(paragraph, 520f, measure).lines.single()
                .filterIsInstance<PositionedText>().single { it.text == "BODY" }.x
        }

        assertEquals(36f, position(9f, 450f), .001f)
        assertEquals(54f, position(9f, 54f), .001f)
        assertEquals(450f, position(450f), .001f)
    }

    @Test
    fun `a generated suffix uses the nearest reachable saved or implicit hanging stop`() {
        val style = PdfTextStyle("regular", 10f)
        val measurer = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }
        fun position(marker: String, saved: Float): Float {
            val label = PdfListLabel(PdfListValue("list", 0, null, marker), style,
                useIndentAsImplicitTab = true, useParagraphTabStops = true)
            val format = PdfParagraphFormat(leftIndent = 44f, firstLineIndent = -16f, exactLineHeight = 16f,
                tabs = PdfTabSettings(listOf(PdfTabStop(saved, PdfTabAlignment.LEFT))))
            val paragraph = PdfParagraph(listOf(PdfTextRun("BODY", style)), format = format, listLabel = label)
            return FlowLayouter.paragraph(paragraph, 150f, measurer).lines.single()
                .filterIsInstance<PositionedText>().single { it.text == "BODY" }.x
        }

        assertEquals(44f, position("ii", 64f), .001f)
        assertEquals(64f, position("viii", 64f), .001f)
        assertEquals(41f, position("ii", 41f), .001f)
    }

    @Test
    fun `an outline marker paints at the baseline and keeps its list advance`() {
        val style = PdfTextStyle("regular", 12f)
        val ink = PdfRectangleRun(5.8125f, 7.3125f, PdfBorder(.1875f, PdfColor(0, 0, 0)),
            PdfMargins(0f, .6914f, .09375f, .6973f))
        val label = PdfListLabel(PdfListValue("list", 0, null, "\uF0FF"), style,
            suffix = PdfListSuffix.NOTHING, markerOutline = ink)
        val paragraph = PdfParagraph(listOf(PdfTextRun("BODY", style)), 0f, 0f,
            PdfParagraphFormat(exactLineHeight = 16f), label)
        val measurer = TextMeasurer { text, _ ->
            assertFalse('\uF0FF' in text)
            TextMetrics(text.length * 5f, 9f, 3f)
        }
        val line = FlowLayouter.paragraph(paragraph, 140f, measurer).lines.single()
        val marker = line.filterIsInstance<PositionedVector>().single()
        val body = line.filterIsInstance<PositionedText>().single()
        assertEquals(ink.advanceWidth, body.x - marker.x, .001f)
        assertEquals(body.baseline, marker.top + ink.advanceHeight, .001f)
        val page = PdfPage(180f, 180f, PdfMargins(20f, 20f, 20f, 20f))
        Loader.loadPDF(PdfEngine().render(PdfDocument(page, listOf(paragraph), PdfFlow()), FoundationLetter.fonts())).use { pdf ->
            assertEquals("BODY", PDFTextStripper().getText(pdf).trim())
        }
    }

    @Test
    fun `a picture bullet paints at its raised baseline without a duplicate glyph`() {
        val bodyStyle = PdfTextStyle("regular", 10f)
        val markerStyle = PdfTextStyle("regular", 4.5f, baselineShift = 1f)
        val png = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAYAAAAGCAYAAADgzO9IAAAAFUlEQVR4nGPUbrD4z4AFMGETpJcEABjGAe5vLJIJAAAAAElFTkSuQmCC",
        )
        val list = PdfListLabel(PdfListValue("list", 0, null, "\u2022"), markerStyle, tabStop = 36f,
            markerPicture = PdfImage(png, 2.5f, 2.5f))
        val paragraph = PdfParagraph(listOf(PdfTextRun("BODY", bodyStyle)), 0f, 0f,
            PdfParagraphFormat(leftIndent = 36f, firstLineIndent = -12f, exactLineHeight = 16f), list)
        val measure = TextMeasurer { text, _ ->
            assertFalse('\u2022' in text)
            TextMetrics(text.length * 5f, 8f, 2f)
        }
        val line = FlowLayouter.paragraph(paragraph, 140f, measure).lines.single()
        val marker = line.filterIsInstance<PositionedImage>().single()
        val body = line.filterIsInstance<PositionedText>().single()
        assertEquals(12f, body.x - marker.x, .001f)
        assertEquals(body.baseline - 1f, marker.top + marker.image.height, .001f)
        val page = PdfPage(180f, 180f, PdfMargins(20f, 20f, 20f, 20f))
        Loader.loadPDF(PdfEngine().render(PdfDocument(page, listOf(paragraph), PdfFlow()), FoundationLetter.fonts())).use { pdf ->
            assertEquals("BODY", PDFTextStripper().getText(pdf).trim())
            assertEquals(1, pdf.getPage(0).resources.xObjectNames.count())
        }
    }

    @Test
    fun `legacy cell list tabs split an initial word at the saved stop and continue at the left indent`() {
        val style = PdfTextStyle("regular", 10f)
        val measurer = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }
        fun paragraph(stop: Float, text: String = "Western A") = PdfParagraph(listOf(PdfTextRun(text, style)),
            format = PdfParagraphFormat(exactLineHeight = 14f, firstLineIndent = -25f),
            listLabel = PdfListLabel(PdfListValue("list", 0, 1, "(1)"), style, tabStop = stop, ignoreIndentTab = true))
        fun measure(stop: Float, text: String = "Western A") = FlowLayouter.paragraph(paragraph(stop, text),
            70f, measurer, permitMarginOverflow = true, fixedBodyCell = true).lines.map { line ->
            line.filterIsInstance<PositionedText>()
        }
        val near = measure(60f)
        assertEquals(listOf("(1)", "We"), near[0].map { it.text })
        assertEquals(listOf("stern", " ", "A"), near[1].map { it.text })
        assertEquals(60f, near[0][1].x)
        assertEquals(0f, near[1][0].x)

        val beyond = measure(115f)
        assertEquals(listOf("(1)", "W"), beyond[0].map { it.text })
        assertEquals("estern A", beyond[1].joinToString("") { it.text })
        assertEquals(115f, beyond[0][1].x)
        assertTrue(beyond[0][1].checkHorizontalInk)
        assertEquals(listOf("(1)", "W"), measure(115f, "W").single().map { it.text })
        val error = assertThrows(PdfRenderException::class.java) {
            FlowLayouter.paragraph(paragraph(115f), 70f, measurer, permitMarginOverflow = true)
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)

        val side = PdfTableCell(listOf(PdfParagraph(listOf(PdfTextRun("Side", style)),
            format = PdfParagraphFormat(exactLineHeight = 14f))))
        val merged = PdfTableCell(listOf(paragraph(115f)), rowSpan = 2)
        val mergedGrid = PdfTable(listOf(70f, 130f), listOf(PdfTableRow(listOf(merged, side)), PdfTableRow(listOf(side))),
            cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null)
        val mergedLayout = TableLayouter.measure(mergedGrid, measurer, 200f)
        val mergedTexts = mergedLayout.rowCells(0).first().pieces.first().elements.filterIsInstance<PositionedText>()
        assertEquals(listOf("(1)", "W"), mergedTexts.map { it.text })
        assertEquals(115f, mergedTexts[1].x)

        val source = paragraph(115f, "W")
        val cell = PdfTableCell(listOf(source.copy(format = source.format.copy(firstLineIndent = -18f))))
        val table = PdfTable(listOf(70f), listOf(PdfTableRow(listOf(cell))),
            cellMargins = PdfMargins(0f, 0f, 0f, 0f), border = null)
        val narrowPage = PdfPage(135f, 180f, PdfMargins(20f, 20f, 20f, 20f))
        val physical = assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(PdfDocument(narrowPage, listOf(table), PdfFlow()), FoundationLetter.fonts())
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, physical.code)
        assertTrue(physical.message.orEmpty().contains("physical page"), physical.message)
    }

    @Test fun `letter rollover matches Word repeated letters rather than spreadsheet column names`() {
        assertEquals(listOf("y)","z)","aa)","bb)"),resolve(listOf(rule("%1)",PdfNumberFormat.LOWER_LETTER,25)),List(4){0}))
        assertEquals(listOf("Z","AA","BB"),resolve(listOf(rule("%1",PdfNumberFormat.UPPER_LETTER,26)),List(3){0}))
        assertEquals(listOf("VIII","IX","X","XI"),resolve(listOf(rule("%1",PdfNumberFormat.UPPER_ROMAN,8)),List(4){0}))
        assertEquals(listOf("03","04"),resolve(listOf(rule("%1",PdfNumberFormat.DECIMAL_ZERO,3)),List(2){0}))
        assertEquals(listOf("0","1"),resolve(listOf(rule("%1",start=0)),List(2){0}))
        assertEquals(listOf("I","1.1","1.2"),resolve(listOf(rule("%1",PdfNumberFormat.UPPER_ROMAN),rule("%1.%2",PdfNumberFormat.LOWER_LETTER,legal=true)),listOf(0,1,1)))
    }

    @Test fun `Hebrew list values follow Word numeral construction with a bounded range`() {
        fun numbers(start: Int, count: Int) =
            resolve(listOf(rule("%1)", PdfNumberFormat.HEBREW_NUMERAL, start)), List(count) { 0 })
        assertEquals(listOf("א)", "ב)", "ג)"), numbers(1, 3))
        assertEquals(listOf("יד)", "טו)", "טז)", "יז)"), numbers(14, 4))
        assertEquals(listOf("צט)", "ק)", "קא)"), numbers(99, 3))
        assertThrows(IllegalArgumentException::class.java) { numbers(0, 1) }
        assertThrows(IllegalArgumentException::class.java) { numbers(300, 1) }
    }

    @Test fun `definitions snapshot inputs and returned values cannot be mutated`() {
        val levels=mutableListOf(rule("%1"));val definition=PdfListDefinition("list",levels);levels.clear()
        val values=PdfNumbering.resolve(listOf(definition),listOf(PdfListStep("list",0)))
        assertEquals("1",values.single().text)
        assertThrows(UnsupportedOperationException::class.java) { (definition.levels as MutableList<*>).clear() }
        assertThrows(UnsupportedOperationException::class.java) { (values as MutableList<*>).clear() }
    }

    @Test fun `invalid references patterns impossible formats and budgets fail explicitly`() {
        val invalid = listOf(listOf(rule("%2")) to listOf(0),listOf(rule("%0")) to listOf(0),
            listOf(rule("%1",PdfNumberFormat.LOWER_ROMAN,4000)) to listOf(0),listOf(rule("%1",PdfNumberFormat.LOWER_LETTER,0)) to listOf(0),
            listOf(rule("%1",start=1_000_000)) to listOf(0,0))
        for ((levels,steps) in invalid) assertThrows(IllegalArgumentException::class.java) { resolve(levels,steps) }
        assertThrows(IllegalArgumentException::class.java) { PdfNumbering.resolve(emptyList(),listOf(PdfListStep("missing",0))) }
        assertThrows(IllegalArgumentException::class.java) { resolve(listOf(rule("%1")),List(2001){0}) }
        val bullets=PdfNumbering.resolve(listOf(PdfListDefinition("b",listOf(rule("•",PdfNumberFormat.BULLET)))),listOf(PdfListStep("b",0)))
        assertNull(bullets.single().ordinal)
    }

    @Test
    fun `first visible child bullets initialize parent counters as in Word`() {
        val levels = listOf(rule("%1."), rule("-", PdfNumberFormat.BULLET))
        assertEquals(listOf("-", "-", "2.", "-", "3.", "4."), resolve(levels, listOf(1, 1, 0, 1, 0, 0)))
    }

    @Test
    fun `skipped numeric ancestors begin at declared starts and later visible parents advance as in Word`() {
        val levels = listOf(rule("%1.", start = 3), rule("%1.%2.", start = 5))
        assertEquals(listOf("3.5.", "3.6.", "4.", "4.5.", "5."), resolve(levels, listOf(1, 1, 0, 1, 0)))
        assertEquals(listOf("1.1.1.", "2.", "2.1.1."), resolve(listOf(rule("%1."), rule("%1.%2."), rule("%1.%2.%3.")), listOf(2, 0, 2)))
    }

    @Test fun `labels are separate from body with aligned first and continuation lines and no repeated page label`() {
        val style=PdfTextStyle("regular",10f)
        val label=PdfListLabel(PdfListValue("list",0,10,"10."),style,PdfAlignment.RIGHT,tabStop=36f)
        val p=PdfParagraph(listOf(PdfTextRun((1..8).joinToString(" "){"Q%02dWWWW".format(java.util.Locale.ROOT,it)},style)),0f,0f,
            PdfParagraphFormat(leftIndent=36f,firstLineIndent=-18f,exactLineHeight=14f),label)
        val page=PdfPage(160f,96f,PdfMargins(20f,20f,20f,20f))
        Loader.loadPDF(PdfEngine().render(PdfDocument(page,listOf(p),PdfFlow()),FoundationLetter.fonts())).use { pdf ->
            assertEquals(2,pdf.numberOfPages)
            val strips=(1..2).map { n -> PDFTextStripper().apply { startPage=n;endPage=n }.getText(pdf) }
            assertTrue(strips[0].contains("10."));assertFalse(strips[1].contains("10."))
            val positions=mutableListOf<org.apache.pdfbox.text.TextPosition>()
            object:PDFTextStripper() { override fun processTextPosition(text:org.apache.pdfbox.text.TextPosition) { positions+=text;super.processTextPosition(text) } }.getText(pdf)
            val q=positions.filter { it.unicode=="Q" };assertEquals(8,q.size);assertTrue(q.all { kotlin.math.abs(it.xDirAdj-56f)<.01f })
            assertTrue(positions.first().xDirAdj<38f)
        }
    }

    @Test fun `suffixes and marker bounds are measured without inserting body spaces`() {
        val style=PdfTextStyle("regular",10f)
        for (suffix in PdfListSuffix.entries) {
            val label=PdfListLabel(PdfListValue("a",0,1,"1)"),style,suffix=suffix,tabStop=36f)
            val p=PdfParagraph(listOf(PdfTextRun("Body",style)),0f,0f,PdfParagraphFormat(leftIndent=36f,firstLineIndent=-18f,exactLineHeight=14f),label)
            assertEquals("Body",(p.runs.single() as PdfTextRun).text)
            Loader.loadPDF(PdfEngine().render(PdfDocument(PdfPage(200f,150f,PdfMargins(20f,20f,20f,20f)),listOf(p)),FoundationLetter.fonts())).use { pdf -> assertTrue(PDFTextStripper().getText(pdf).contains("Body")) }
        }
        val bad=PdfParagraph(listOf(PdfTextRun("Body",style)),format=PdfParagraphFormat(exactLineHeight=14f),listLabel=PdfListLabel(PdfListValue("a",0,1,"12345"),style,PdfAlignment.RIGHT))
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW,assertThrows(PdfRenderException::class.java) { PdfEngine().render(PdfDocument(PdfPage(200f,150f,PdfMargins(20f,20f,20f,20f)),listOf(bad)),FoundationLetter.fonts()) }.code)
    }

    @Test fun `labels that overrun their explicit tab advance to the declared default grid`() {
        val style=PdfTextStyle("regular",10f)
        val label=PdfListLabel(PdfListValue("a",0,123,"123."),style,tabStop=36f,defaultTabInterval=24f)
        val p=PdfParagraph(listOf(PdfTextRun("Body",style)),0f,0f,PdfParagraphFormat(leftIndent=36f,firstLineIndent=-18f,exactLineHeight=14f),label)
        Loader.loadPDF(PdfEngine().render(PdfDocument(PdfPage(200f,150f,PdfMargins(20f,20f,20f,20f)),listOf(p)),FoundationLetter.fonts())).use { pdf ->
            var left:Float?=null
            object:PDFTextStripper() { override fun processTextPosition(text:org.apache.pdfbox.text.TextPosition) {if(text.unicode=="B")left=text.xDirAdj;super.processTextPosition(text)} }.getText(pdf)
            assertEquals(68f,requireNotNull(left),.01f)
        }
    }

    @Test
    fun `implicit indent tab is opt in and uses the measured marker before falling back to the grid`() {
        val style = PdfTextStyle("regular", 10f)
        val label = PdfListLabel(PdfListValue("list", 0, 1, "1."), style, defaultTabInterval = 24f)
        val page = PdfPage(200f, 150f, PdfMargins(20f, 20f, 20f, 20f))
        val format = PdfParagraphFormat(leftIndent = 18f, firstLineIndent = -16f, exactLineHeight = 14f)
        fun bodyLeft(marker: PdfListLabel): Float {
            val paragraph = PdfParagraph(listOf(PdfTextRun("Body", style)), format = format, listLabel = marker)
            return Loader.loadPDF(PdfEngine().render(PdfDocument(page, listOf(paragraph)), FoundationLetter.fonts())).use { pdf ->
                var left: Float? = null
                object : PDFTextStripper() {
                    override fun processTextPosition(text: org.apache.pdfbox.text.TextPosition) {
                        if (text.unicode == "B") left = text.xDirAdj
                        super.processTextPosition(text)
                    }
                }.getText(pdf)
                requireNotNull(left)
            }
        }

        assertEquals(44f, bodyLeft(label), .01f)
        val implicit = label.copy(useIndentAsImplicitTab = true)
        assertEquals(38f, bodyLeft(implicit), .01f)
        assertEquals(48f, bodyLeft(implicit.copy(tabStop = 28f)), .01f)
        val overrun = implicit.copy(value = implicit.value.copy(text = "4444."))
        assertEquals(68f, bodyLeft(overrun), .01f)
    }

    @Test fun `cancellation retains interrupt state and labels participate in aggregate text budgets`() {
        try {
            Thread.currentThread().interrupt()
            assertEquals(PdfFailureCode.CANCELLED,assertThrows(PdfRenderException::class.java) { resolve(listOf(rule("%1")),listOf(0)) }.code)
            assertTrue(Thread.currentThread().isInterrupted)
        } finally { Thread.interrupted() }
        val style=PdfTextStyle("regular",10f)
        val label=PdfListLabel(PdfListValue("a",0,1,"1."),style,tabStop=36f)
        val p=PdfParagraph(listOf(PdfTextRun("a".repeat(100_000),style)),listLabel=label)
        assertThrows(IllegalArgumentException::class.java) { PdfDocument(PdfPage(200f,150f,PdfMargins(20f,20f,20f,20f)),listOf(p)) }
        val missing=PdfParagraph(listOf(PdfTextRun("Body",style)),format=PdfParagraphFormat(leftIndent=36f,firstLineIndent=-18f,exactLineHeight=14f),listLabel=label.copy(style=PdfTextStyle("missing",10f)))
        assertEquals(PdfFailureCode.FONT_UNAVAILABLE,assertThrows(PdfRenderException::class.java) {PdfEngine().render(PdfDocument(PdfPage(200f,150f,PdfMargins(20f,20f,20f,20f)),listOf(missing)),FoundationLetter.fonts())}.code)
    }

    @Test fun `numbering and rendering are request local under shared concurrent use`() {
        val engine=PdfEngine();val fonts=FoundationLetter.fonts();val executor=Executors.newFixedThreadPool(4)
        try {
            val jobs=(1..8).map { n -> executor.submit<String> {
                val value=PdfNumbering.resolve(listOf(PdfListDefinition("same",listOf(rule("%1.")))),listOf(PdfListStep("same",0))).single()
                val style=PdfTextStyle("regular",10f)
                val p=PdfParagraph(listOf(PdfTextRun("Request$n",style)),format=PdfParagraphFormat(leftIndent=36f,firstLineIndent=-18f,exactLineHeight=14f),listLabel=PdfListLabel(value,style,tabStop=36f))
                Loader.loadPDF(engine.render(PdfDocument(PdfPage(200f,150f,PdfMargins(20f,20f,20f,20f)),listOf(p)),fonts)).use { PDFTextStripper().getText(it) }
            } }
            jobs.forEachIndexed { i,job -> val text=job.get(30,TimeUnit.SECONDS);assertTrue(text.contains("1."));assertEquals(listOf("Request${i+1}"),Regex("Request\\d+").findAll(text).map { it.value }.toList()) }
        } finally { executor.shutdownNow();assertTrue(executor.awaitTermination(10,TimeUnit.SECONDS)) }
    }
}
