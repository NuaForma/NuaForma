package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.PageLayouter
import dev.nuaforma.pdf.internal.PositionedText
import dev.nuaforma.pdf.internal.TextMeasurer
import dev.nuaforma.pdf.internal.TextMetrics
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PdfTabsTest {
    private val style=PdfTextStyle("regular",10f)
    private val fonts=FoundationLetter.fonts()
    private val page=PdfPage(260f,160f,PdfMargins(20f,20f,20f,20f))
    private fun p(runs:List<PdfInline>,settings:PdfTabSettings=PdfTabSettings())=PdfParagraph(runs,0f,0f,PdfParagraphFormat(exactLineHeight=14f,tabs=settings))
    private fun positions(pdf:org.apache.pdfbox.pdmodel.PDDocument):List<TextPosition> {
        val positions=mutableListOf<TextPosition>()
        object:PDFTextStripper() {override fun processTextPosition(text:TextPosition) {positions+=text;super.processTextPosition(text)}}.getText(pdf)
        return positions
    }

    @Test fun `tab settings snapshot and sort stops and reject invalid defaults`() {
        val stops=mutableListOf(PdfTabStop(100f),PdfTabStop(36f));val settings=PdfTabSettings(stops);stops.clear()
        assertEquals(listOf(36f,100f),settings.stops.map {it.position})
        assertThrows(UnsupportedOperationException::class.java) {(settings.stops as MutableList<*>).clear()}
        assertThrows(IllegalArgumentException::class.java) {PdfTabSettings(listOf(PdfTabStop(36f),PdfTabStop(36f)))}
        assertThrows(IllegalArgumentException::class.java) {PdfTabSettings(defaultInterval=0f)}
        assertThrows(IllegalArgumentException::class.java) {PdfTabSettings(decimalSeparator=";")}
        assertThrows(IllegalArgumentException::class.java) {PdfTabStop(Float.NaN)}
    }

    @Test fun `left right center and decimal alignment use actual glyph positions`() {
        for (kind in PdfTabAlignment.entries) {
            val block=p(listOf(PdfTextRun("L",style),PdfTab(style),PdfTextRun("123,45",style)),PdfTabSettings(listOf(PdfTabStop(100f,kind)),decimalSeparator=","))
            Loader.loadPDF(PdfEngine().render(PdfDocument(page,listOf(block)),fonts)).use {pdf ->
                val chars=positions(pdf).filter {it.unicode !in listOf("L"," ")}
                val actual=when(kind) {
                    PdfTabAlignment.LEFT->chars.first().xDirAdj
                    PdfTabAlignment.RIGHT->chars.last().xDirAdj+chars.last().widthDirAdj
                    PdfTabAlignment.CENTER->(chars.first().xDirAdj+chars.last().xDirAdj+chars.last().widthDirAdj)/2
                    PdfTabAlignment.DECIMAL->chars.single {it.unicode==","}.xDirAdj
                }
                assertEquals(120f,actual,.02f,kind.name)
            }
        }
    }

    @Test fun `decimal tabs without a separator align the full value before the stop`() {
        val block=p(listOf(PdfTextRun("L",style),PdfTab(style),PdfTextRun("7",style)),PdfTabSettings(listOf(PdfTabStop(100f,PdfTabAlignment.DECIMAL)),decimalSeparator=","))
        Loader.loadPDF(PdfEngine().render(PdfDocument(page,listOf(block)),fonts)).use {pdf ->
            val seven=positions(pdf).single {it.unicode=="7"};assertEquals(120f,seven.xDirAdj+seven.widthDirAdj,.02f)
        }
    }

    @Test fun `consecutive default tabs advance without inserting source spaces`() {
        val block=p(listOf(PdfTab(style),PdfTab(style),PdfTextRun("Body",style)))
        Loader.loadPDF(PdfEngine().render(PdfDocument(page,listOf(block)),fonts)).use {pdf ->assertEquals(92f,positions(pdf).single {it.unicode=="B"}.xDirAdj,.02f)}
        assertEquals(2,block.runs.count {it is PdfTab})
    }

    @Test
    fun `en spaces contribute to explicit and default tab positioning`() {
        val measure = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        fun layout(tabs: Int, settings: PdfTabSettings, trailing: String = ""): Map<String, PositionedText> {
            val runs = listOf(PdfTextRun("A\u2002\u2002", style)) + List(tabs) { PdfTab(style) } + PdfTextRun("B\u2002C$trailing", style)
            return PageLayouter.layout(PdfDocument(page, listOf(p(runs, settings))), measure)
                .elements.filterIsInstance<PositionedText>().associateBy { it.text }
        }
        val repeated = layout(5, PdfTabSettings(defaultInterval = 20f))
        assertEquals(120f, repeated.getValue("B").x, .001f)
        assertEquals(130f, repeated.getValue("C").x, .001f)
        for (trailing in listOf("", "\u2002\u2002\u2002")) {
            val right = layout(1, PdfTabSettings(listOf(PdfTabStop(100f, PdfTabAlignment.RIGHT))), trailing)
            assertEquals(105f, right.getValue("B").x, .001f)
            assertEquals(115f, right.getValue("C").x, .001f)
            val center = layout(1, PdfTabSettings(listOf(PdfTabStop(100f, PdfTabAlignment.CENTER))), trailing)
            assertEquals(112.5f, center.getValue("B").x, .001f)
            assertEquals(122.5f, center.getValue("C").x, .001f)
        }
    }

    @Test
    fun `the first default tab before a hanging indent lands at that indent`() {
        val format = PdfParagraphFormat(leftIndent = 20f, firstLineIndent = -20f, exactLineHeight = 14f,
            tabs = PdfTabSettings(defaultInterval = 24f))
        val tab = PdfTab(style.withBackground(PdfColor(219, 229, 241)))
        val metrics = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }
        fun fieldStart(prefix: String, tabs: Int, paragraphFormat: PdfParagraphFormat = format): Float {
            val runs = listOf(PdfTextRun(prefix, style)) + List(tabs) { tab } + PdfTextRun("Field", style)
            return PageLayouter.layout(PdfDocument(page, listOf(PdfParagraph(runs, format = paragraphFormat))), metrics)
                .elements.filterIsInstance<PositionedText>().single { it.text == "Field" }.x
        }
        assertEquals(40f, fieldStart("A", 1), .001f)
        assertEquals(44f, fieldStart("A", 2), .001f)
        assertEquals(44f, fieldStart("MMMM", 1), .001f)
        assertEquals(35f, fieldStart("A", 1, format.copy(tabs = PdfTabSettings(listOf(PdfTabStop(15f))))), .001f)
    }

    @Test
    fun `a default tab beyond the right edge moves with its text and paint`() {
        val narrow = PdfPage(150f, 160f, page.margins)
        val prefix = "M".repeat(20)
        val shade = PdfColor(219, 229, 241)
        val runs = listOf(PdfTextRun(prefix, style), PdfTab(style.withBackground(shade)), PdfTextRun("Field", style))
        val metrics = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }
        for (alignment in listOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY)) {
            val format = PdfParagraphFormat(alignment = alignment, exactLineHeight = 14f,
                tabs = PdfTabSettings(defaultInterval = 24f))
            val elements = PageLayouter.layout(PdfDocument(narrow, listOf(PdfParagraph(runs, format = format))), metrics)
                .elements.filterIsInstance<PositionedText>()
            assertEquals(listOf(prefix, "Field"), elements.filter { it.text.isNotBlank() }.map { it.text })
            val tab = elements.single { it.background != null }
            val field = elements.single { it.text == "Field" }
            assertEquals(20f, tab.x, .001f)
            assertEquals(44f, field.x, .001f)
            assertEquals(tab.baseline, field.baseline, .001f)
            assertEquals(14f, field.baseline - elements.first().baseline, .001f)
        }
    }

    @Test
    fun `a shaded terminal default tab beyond the right edge keeps its continuation line`() {
        val narrow = PdfPage(150f, 160f, page.margins)
        val first = PdfTextRun("M".repeat(20), style)
        val shade = PdfColor(219, 229, 241)
        val tab = PdfTab(style.withBackground(shade))
        val format = PdfParagraphFormat(exactLineHeight = 14f, tabs = PdfTabSettings(defaultInterval = 24f))
        val metrics = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }
        val elements = PageLayouter.layout(PdfDocument(narrow, listOf(PdfParagraph(listOf(first, tab), format = format))), metrics)
            .elements.filterIsInstance<PositionedText>()
        val paint = elements.single { it.background != null }
        assertEquals(20f, paint.x, .001f)
        assertEquals(24f, paint.background!!.width, .001f)
        assertEquals(14f, paint.baseline - elements.first().baseline, .001f)
    }

    @Test
    fun `a default tab that wraps before a manual break keeps the following text on its own line`() {
        val narrow = PdfPage(150f, 160f, page.margins)
        val first = PdfTextRun("M".repeat(20), style)
        val format = PdfParagraphFormat(exactLineHeight = 14f, tabs = PdfTabSettings(defaultInterval = 24f))
        val metrics = TextMeasurer { text, _ -> TextMetrics(text.length * 5f, 8f, 2f) }
        for (shade in listOf(null, PdfColor(219, 229, 241))) {
            val tab = PdfTab(style.withBackground(shade))
            val runs = listOf(first, tab, PdfTextRun("  ", style), PdfLineBreak(style), PdfTextRun("Next", style))
            val texts = PageLayouter.layout(PdfDocument(narrow, listOf(PdfParagraph(runs, format = format))), metrics)
                .elements.filterIsInstance<PositionedText>()
            val last = texts.single { it.text == "Next" }
            assertEquals(20f, last.x, .001f)
            assertEquals(28f, last.baseline - texts.first().baseline, .001f)
            assertEquals(if (shade == null) 0 else 1, texts.count { it.background != null })
        }
    }

    @Test
    fun `default leading tabs participate in centered and right aligned line width`() {
        val engine = PdfEngine()
        val mark = PdfTextRun("Body", style)
        fun start(block: PdfParagraph): Float = Loader.loadPDF(engine.render(PdfDocument(page, listOf(block)), fonts)).use {
            positions(it).single { position -> position.unicode == "B" }.xDirAdj
        }
        for (alignment in listOf(PdfAlignment.CENTER, PdfAlignment.RIGHT)) {
            for (interval in listOf(12f, 36f)) {
                val control = p(listOf(mark), PdfTabSettings(defaultInterval = interval))
                val format = control.format.copy(alignment = alignment, leftIndent = 7.2f)
                val plain = control.copy(format = format)
                for (count in 1..3) {
                    val prefixed = plain.copy(runs = List(count) { PdfTab(style) } + mark)
                    val extra = if (alignment == PdfAlignment.CENTER) (interval * count - 7.2f) / 2f else 0f
                    assertEquals(start(plain) + extra, start(prefixed), .02f)
                }
                val nonleading = listOf(PdfTextRun("First", style), PdfTab(style), mark)
                val decorated = listOf(PdfTab(style), PdfTab(style.copy(underline = true)), mark)
                for (runs in listOf(nonleading, decorated)) {
                    val error = assertThrows(PdfRenderException::class.java) { start(plain.copy(runs = runs)) }
                    assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, error.code)
                }
            }
        }
    }

    @Test
    fun `plain trailing default tabs retain their advances in right-aligned text`() {
        val text = PdfTextRun("Sign here", style)
        val format = PdfParagraphFormat(alignment = PdfAlignment.RIGHT, exactLineHeight = 14f,
            tabs = PdfTabSettings(defaultInterval = 35.4f))
        val metrics = TextMeasurer { value, _ -> TextMetrics(value.length * 5f, 8f, 2f) }
        fun position(runs: List<PdfInline>): PositionedText =
            PageLayouter.layout(PdfDocument(page, listOf(PdfParagraph(runs, format = format))), metrics)
                .elements.filterIsInstance<PositionedText>().first { it.text.isNotBlank() }
        val oneTab = position(listOf(text, PdfTab(style)))
        val twoTabs = position(listOf(text, PdfTab(style), PdfTab(style)))
        assertEquals(35.4f, oneTab.x - twoTabs.x, .001f)
        assertEquals(oneTab.baseline, twoTabs.baseline)
        assertThrows(PdfRenderException::class.java) {
            position(listOf(text, PdfTab(style.copy(underline = true))))
        }
    }

    @Test fun `left tab content wraps and paginates with ordinary continuation indentation`() {
        val text=(1..8).joinToString(" "){"Q%02dWWWW".format(java.util.Locale.ROOT,it)}
        val block=p(listOf(PdfTextRun("L",style),PdfTab(style),PdfTextRun(text,style)),PdfTabSettings(listOf(PdfTabStop(60f))))
        Loader.loadPDF(PdfEngine().render(PdfDocument(PdfPage(160f,96f,page.margins),listOf(block),PdfFlow()),fonts)).use {pdf ->
            assertEquals(2,pdf.numberOfPages)
            val all=PDFTextStripper().getText(pdf)
            for(i in 1..8)assertEquals(1,Regex("Q%02dWWWW".format(java.util.Locale.ROOT,i)).findAll(all).count())
            val q=positions(pdf).filter {it.unicode=="Q"};assertEquals(80f,q[0].xDirAdj,.02f);assertEquals(20f,q[1].xDirAdj,.02f)
        }
    }

    @Test fun `leaders have artifact markup embedded fonts and preserve body text`() {
        for(leader in listOf(PdfTabLeader.DOT,PdfTabLeader.HYPHEN,PdfTabLeader.UNDERSCORE)) {
            val block=p(listOf(PdfTextRun("Label",style),PdfTab(style),PdfTextRun("Value",style)),PdfTabSettings(listOf(PdfTabStop(180f,PdfTabAlignment.RIGHT,leader))))
            Loader.loadPDF(PdfEngine().render(PdfDocument(page,listOf(block)),fonts)).use {pdf ->
                val content=pdf.getPage(0).contents.use {it.readBytes().toString(Charsets.ISO_8859_1)}
                assertTrue(Regex("/Artifact\\s+BMC").containsMatchIn(content));assertTrue(content.contains("EMC"))
                assertTrue(PDFTextStripper().getText(pdf).contains("Value"))
                assertTrue(pdf.getPage(0).resources.fontNames.all {pdf.getPage(0).resources.getFont(it).isEmbedded})
            }
        }
    }

    @Test fun `oversized aligned fields and tab or leader resource excess fail explicitly`() {
        val tooWide=p(listOf(PdfTextRun("Label",style),PdfTab(style),PdfTextRun("W".repeat(30),style)),PdfTabSettings(listOf(PdfTabStop(50f,PdfTabAlignment.RIGHT))))
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW,assertThrows(PdfRenderException::class.java) {PdfEngine().render(PdfDocument(page,listOf(tooWide)),fonts)}.code)
        assertThrows(IllegalArgumentException::class.java) {p(List(33){PdfTab(style)})}
        assertThrows(IllegalArgumentException::class.java) {PdfDocument(page,List(667){p(List(3){PdfTab(style)})})}
        val small=PdfTextStyle("regular",1f)
        val huge=p(listOf(PdfTextRun("L",small),PdfTab(small),PdfTextRun("V",small)),PdfTabSettings(listOf(PdfTabStop(10_000f,PdfTabAlignment.RIGHT,PdfTabLeader.DOT))))
        assertEquals(PdfFailureCode.RESOURCE_LIMIT,assertThrows(PdfRenderException::class.java) {PdfEngine().render(PdfDocument(PdfPage(14_400f,200f,page.margins),listOf(huge)),fonts)}.code)
        val many=p(listOf(PdfTextRun("L",small),PdfTab(small),PdfTextRun("V",small)),PdfTabSettings(listOf(PdfTabStop(1100f,PdfTabAlignment.RIGHT,PdfTabLeader.DOT))))
        assertEquals(PdfFailureCode.RESOURCE_LIMIT,assertThrows(PdfRenderException::class.java) {PdfEngine().render(PdfDocument(PdfPage(1200f,1000f,page.margins),List(40){many}),fonts)}.code)
    }

    @Test fun `shared settings and engine retain request text under concurrent tab rendering`() {
        val engine=PdfEngine();val settings=PdfTabSettings(listOf(PdfTabStop(180f,PdfTabAlignment.RIGHT,PdfTabLeader.DOT)))
        val executor=Executors.newFixedThreadPool(4)
        try {
            val jobs=(1..8).map {n->executor.submit<String> {
                val block=p(listOf(PdfTextRun("Label",style),PdfTab(style),PdfTextRun("Request$n",style)),settings)
                Loader.loadPDF(engine.render(PdfDocument(page,listOf(block)),fonts)).use {PDFTextStripper().getText(it)}
            }}
            jobs.forEachIndexed {i,job->assertEquals(listOf("Request${i+1}"),Regex("Request\\d+").findAll(job.get(30,TimeUnit.SECONDS)).map {it.value}.toList())}
        } finally {executor.shutdownNow();assertTrue(executor.awaitTermination(10,TimeUnit.SECONDS))}
    }
}
