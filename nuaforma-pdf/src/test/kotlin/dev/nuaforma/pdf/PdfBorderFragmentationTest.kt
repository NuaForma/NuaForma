package dev.nuaforma.pdf

import org.apache.pdfbox.Loader
import org.apache.pdfbox.contentstream.operator.Operator
import org.apache.pdfbox.cos.COSNumber
import org.apache.pdfbox.pdfparser.PDFStreamParser
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PdfBorderFragmentationTest {
    private val stroke=PdfBorder(2f,PdfColor(0,80,140))
    private fun paragraph(text:String)=PdfParagraph(listOf(PdfTextRun(text,PdfTextStyle("regular",10f))),0f,0f,PdfParagraphFormat(exactLineHeight=14f))
    private fun document(custom:Boolean,merged:Boolean,id:String="JOB",split:Boolean=true,alignment:PdfVerticalAlignment=PdfVerticalAlignment.TOP):PdfDocument {
        val edge=PdfEdgeStroke(stroke)
        val policy=if(custom) PdfCellBorders(edge,edge,edge,edge) else null
        fun cell(text:List<String>,span:Int=1,align:PdfVerticalAlignment=PdfVerticalAlignment.TOP)=PdfTableCell(text.map(::paragraph),columnSpan=span,verticalAlignment=align,borders=policy)
        val cells=mutableListOf(cell(listOf(id)),cell((1..46).map {"Line%03d".format(it)},if(merged) 2 else 1,alignment))
        if(!merged) cells+=cell(listOf("DONE"))
        val table=PdfTable(listOf(60f,180f,60f),listOf(
            PdfTableRow(listOf(cell(listOf("Code")),cell(listOf("Header")),cell(listOf("State")))),
            PdfTableRow(cells,allowSplit=split,splitOversized=!split)),border=if(custom) PdfBorder(.5f,PdfColor(184,197,204)) else stroke,repeatedHeaderRows=1)
        return PdfDocument(PdfPage(400f,320f,PdfMargins(20f,20f,20f,20f)),listOf(table),PdfFlow())
    }
    private fun inspect(bytes:ByteArray,id:String="JOB",requireBorders:Boolean=false):List<Triple<String,Float,Float>> = Loader.loadPDF(bytes).use {pdf->
        assertEquals(3,pdf.numberOfPages)
        if(requireBorders) for(page in pdf.pages) {
            val tokens=PDFStreamParser(page).parse()
            val rules=tokens.mapIndexedNotNull {index,value->
                if(value is Operator&&value.name=="re") (index-4 until index).map {(tokens[it] as COSNumber).floatValue()} else null
            }.filter {kotlin.math.abs(it[0]-19f)<.001f&&kotlin.math.abs(it[2]-302f)<.001f&&kotlin.math.abs(it[3]-2f)<.001f}
            assertEquals(3,rules.size,"Every page needs the header opening, fragment opening and fragment closing rules")
        }
        val positions=mutableListOf<Triple<String,Float,Float>>()
        val text=object:PDFTextStripper() {
            override fun processTextPosition(text:TextPosition) {positions+=Triple(text.unicode,text.xDirAdj,text.yDirAdj);super.processTextPosition(text)}
        }.getText(pdf)
        assertEquals(3,Regex("Header").findAll(text).count())
        assertEquals(1,Regex("\\b$id\\b").findAll(text).count())
        for(i in 1..46) assertEquals(1,Regex("Line%03d".format(i)).findAll(text).count())
        positions
    }

    @ParameterizedTest @ValueSource(booleans=[false,true])
    fun `cell borders retain uniform row pagination and every glyph position`(merged:Boolean) {
        val engine=PdfEngine();val fonts=FoundationLetter.fonts()
        val uniform=inspect(engine.render(document(false,merged),fonts))
        val custom=inspect(engine.render(document(true,merged),fonts),requireBorders=true)
        assertEquals(uniform.size,custom.size)
        uniform.zip(custom).forEach {(a,b)->assertEquals(a.first,b.first);assertEquals(a.second,b.second,.001f);assertEquals(a.third,b.third,.001f)}
    }

    @Test fun `custom borders keep continued cells aligned and still reject oversized non-splitting rows`() {
        val engine=PdfEngine();val fonts=FoundationLetter.fonts()
        val top = inspect(engine.render(document(true, false), fonts), requireBorders = true)
        val center = inspect(engine.render(document(true, false, alignment = PdfVerticalAlignment.CENTER), fonts), requireBorders = true)
        assertEquals(top, center)

        val oversized = document(true, false, split = false)
        val failure = assertThrows(PdfRenderException::class.java) { engine.render(oversized, fonts) }
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, failure.code)
        inspect(engine.render(document(false, false, split = false), fonts))
    }

    @Test fun `a heading stays with the first row of a mixed-border table when the whole row fits`() {
        val color = PdfColor(0, 60, 110)
        val thin = PdfEdgeStroke(PdfBorder(.5f, color))
        val thick = PdfEdgeStroke(PdfBorder(1f, color))
        fun cell(marker: String, edge: PdfEdgeStroke, columns: Int = 1) =
            PdfTableCell(listOf(paragraph(marker)), columnSpan = columns, borders = PdfCellBorders(edge, null, edge, null))
        val table = PdfTable(listOf(70f, 90f), listOf(
            PdfTableRow(listOf(cell("First row", thin, 2)), allowSplit = true),
            PdfTableRow(listOf(cell("Left", thick), cell("Right", thick))),
        ), border = null)
        val heading = paragraph("Heading")
        val blocks = listOf(heading.copy(format = heading.format.copy(keepWithNext = true)), table)
        val page = PdfPage(200f, 120f, PdfMargins(20f, 20f, 20f, 20f))

        Loader.loadPDF(PdfEngine().render(PdfDocument(page, blocks, PdfFlow()), FoundationLetter.fonts())).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            val text = PDFTextStripper().getText(pdf)
            assertTrue(text.indexOf("Heading") in 0 until text.indexOf("First row"))
        }
    }

    @Test fun `fixed tables keep vertical merges together and preserve each page edge`() {
        val color = PdfColor(0, 0, 0)
        val thin = PdfEdgeStroke(PdfBorder(.5f, color))
        val thick = PdfEdgeStroke(PdfBorder(1f, color))
        fun cell(text: String, top: PdfEdgeStroke?, bottom: PdfEdgeStroke?, span: Int = 1, columns: Int = 1) =
            PdfTableCell(listOf(paragraph(text)), rowSpan = span, columnSpan = columns, borders = PdfCellBorders(top, thick, bottom, thick))
        fun table(bottom: PdfEdgeStroke?) = PdfTable(
            listOf(70f, 90f),
            listOf(
                PdfTableRow(listOf(cell("FIRST", thick, bottom), cell("ROW", thick, thick)), minimumHeight = 50f),
                PdfTableRow(listOf(cell("SECOND", thin, null), cell("MERGED", thin, thick, span = 2)), minimumHeight = 24f),
                PdfTableRow(listOf(cell("THIRD", null, thick)), minimumHeight = 24f),
                PdfTableRow(listOf(cell("FINAL", null, thin, columns = 2)), minimumHeight = 20f),
            ), border = null,
        )
        val page = PdfPage(200f, 120f, PdfMargins(20f, 20f, 20f, 20f))
        val engine = PdfEngine()
        val fonts = FoundationLetter.fonts()
        Loader.loadPDF(engine.render(PdfDocument(page, listOf(table(thick)), PdfFlow()), fonts)).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val first = PDFTextStripper().apply { endPage = 1 }.getText(pdf)
            assertTrue(first.contains("FIRST"))
            assertFalse(first.contains("MERGED"))
            val second = PDFTextStripper().apply { startPage = 2 }.getText(pdf)
            assertTrue(second.contains("SECOND") && second.contains("THIRD") && second.contains("FINAL"))
            assertEquals(1, Regex("MERGED").findAll(second).count())
            for ((index, width) in listOf(1f, .5f).withIndex()) {
                val tokens = PDFStreamParser(pdf.getPage(index)).parse()
                assertTrue(tokens.indices.any { i ->
                    val operator = tokens[i] as? Operator
                    operator?.name == "re" && i >= 4 &&
                        (tokens[i - 1] as COSNumber).floatValue() == width &&
                        (tokens[i - 2] as COSNumber).floatValue() >= 160f
                })
            }
        }
        val failure = assertThrows(PdfRenderException::class.java) {
            engine.render(PdfDocument(page, listOf(table(null)), PdfFlow()), fonts)
        }
        assertTrue(failure.message.orEmpty().contains("Conflicting custom table borders across pages"))
    }

    @Test
    fun `a page rule at the start of a table row repeats the header on the new page`() {
        fun pageBreak(text: String): PdfParagraph {
            val base = paragraph(text)
            return base.copy(format = base.format.copy(pageBreakBefore = true))
        }

        fun cell(text: String) = PdfTableCell(listOf(paragraph(text)))
        val table = PdfTable(
            listOf(120f, 120f),
            listOf(
                PdfTableRow(listOf(cell("Repeated header"), cell("Amount"))),
                PdfTableRow(listOf(cell("First row"), PdfTableCell(listOf(pageBreak("Second cell"))))),
                PdfTableRow(listOf(PdfTableCell(listOf(pageBreak("Next page")), columnSpan = 2))),
                PdfTableRow(listOf(PdfTableCell(listOf(paragraph("Start"), pageBreak("Second paragraph"))), cell("End"))),
            ),
            border = stroke,
            repeatedHeaderRows = 1,
        )
        val document = PdfDocument(PdfPage(280f, 200f, PdfMargins(20f, 20f, 20f, 20f)), listOf(table), PdfFlow())

        Loader.loadPDF(PdfEngine().render(document, FoundationLetter.fonts())).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val first = PDFTextStripper().apply { endPage = 1 }.getText(pdf)
            val second = PDFTextStripper().apply { startPage = 2 }.getText(pdf)
            assertTrue(first.contains("Repeated header") && first.contains("First row") && first.contains("Second cell"), first)
            assertFalse(first.contains("Next page"))
            assertTrue(second.contains("Repeated header") && second.contains("Next page") && second.contains("Second paragraph"), second)
            assertFalse(second.contains("First row"))
        }
    }

    @Test
    fun `the first cell keeps consecutive body rows together after a repeated header`() {
        fun cell(text: String, keep: Boolean = false): PdfTableCell {
            val base = paragraph(text)
            return PdfTableCell(listOf(base.copy(format = base.format.copy(keepWithNext = keep))))
        }

        val table = PdfTable(
            listOf(120f, 120f),
            listOf(
                PdfTableRow(listOf(cell("Repeated header"), cell("Amount"))),
                PdfTableRow(listOf(cell("First row"), cell("First amount"))),
                PdfTableRow(listOf(cell("Group start", keep = true), cell("Group amount"))),
                PdfTableRow(listOf(cell("Group end"), cell("Final amount"))),
            ),
            cellMargins = PdfMargins(2f, 6f, 2f, 6f),
            border = stroke,
            repeatedHeaderRows = 1,
        )
        val page = PdfPage(280f, 130f, PdfMargins(20f, 20f, 20f, 20f))
        val body = List(3) { paragraph("Filler") } + table

        Loader.loadPDF(PdfEngine().render(PdfDocument(page, body, PdfFlow()), FoundationLetter.fonts())).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val first = PDFTextStripper().apply { endPage = 1 }.getText(pdf)
            val second = PDFTextStripper().apply { startPage = 2 }.getText(pdf)
            assertTrue(first.contains("Repeated header") && first.contains("First row"), first)
            assertFalse(first.contains("Group start"))
            assertTrue(second.contains("Repeated header") && second.contains("Group start") && second.contains("Group end"), second)
        }
    }

    @Test fun `page breaks retain independent column colors and absent horizontal edges`() {
        val green = PdfEdgeStroke(PdfBorder(.5f, PdfColor(29, 79, 43)))
        val teal = PdfEdgeStroke(PdfBorder(.5f, PdfColor(21, 96, 130)))
        val gray = PdfEdgeStroke(PdfBorder(.5f, PdfColor(166, 166, 165)))
        fun cell(marker: String, edge: PdfEdgeStroke, top: Boolean, bottom: Boolean) =
            PdfTableCell(listOf(paragraph(marker)),
                borders = PdfCellBorders(edge.takeIf { top }, gray, edge.takeIf { bottom }, gray))

        val fallback = PdfBorder(.5f, PdfColor(0, 0, 0))
        for ((closed, outline) in listOf(false to null, true to null, false to fallback, true to fallback)) {
            val rows = (1..4).map { row ->
                val top = closed || row == 1
                val bottom = closed || row == 4
                PdfTableRow(listOf(cell("Left$row", green, top, bottom), cell("Right$row", teal, top, bottom)),
                    minimumHeight = 46f)
            }
            val table = if (outline == null) PdfTable(listOf(85f, 85f), rows, border = null)
            else PdfTable(listOf(100f, 100f), rows, border = outline, leftIndent = outline.width / 2f)
                .withRightOverflow(outline.width / 2f)
                .withTextRelativeTopOffset(4.1f)
                .withFullWidthAnchorWrap(true)
            val page = PdfPage(240f, 200f, PdfMargins(20f, 20f, 20f, 20f))
            val blocks = (1..5).map { paragraph("Before$it") } + table
            Loader.loadPDF(PdfEngine().render(PdfDocument(page, blocks, PdfFlow()), FoundationLetter.fonts())).use { pdf ->
                assertEquals(2, pdf.numberOfPages)
                val first = PDFTextStripper().apply { endPage = 1 }.getText(pdf)
                val second = PDFTextStripper().apply { startPage = 2 }.getText(pdf)
                assertTrue("Left1" in first && "Right1" in first && "Left2" !in first)
                for (row in 2..4) assertTrue("Left$row" in second && "Right$row" in second)
            }
        }
    }

    @Test fun `fragment state stays request local with a shared engine and fonts`() {
        val engine=PdfEngine();val fonts=FoundationLetter.fonts();val pool=Executors.newFixedThreadPool(3)
        try {
            val jobs=(0..5).map {i->pool.submit {inspect(engine.render(document(true,i%2==0,"JOB$i"),fonts),"JOB$i",requireBorders=true)}}
            jobs.forEach {it.get(60,TimeUnit.SECONDS)}
        } finally {pool.shutdownNow();assertTrue(pool.awaitTermination(10,TimeUnit.SECONDS))}
    }
}
