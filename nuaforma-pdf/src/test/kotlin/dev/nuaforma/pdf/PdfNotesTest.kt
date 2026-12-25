package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class PdfNotesTest {
    private val style = PdfTextStyle("regular", 10f)
    private val marker = style.copy(size = 6f, baselineShift = 3f)
    private val noteStyle = style.copy(size = 9f)
    private val page = PdfPage(320f, 360f, PdfMargins(20f, 20f, 20f, 20f))
    private fun p(runs: List<PdfInline>, height: Float = 14f, after: Float = 4f) = PdfParagraph(runs, spaceAfter = after,
        format = PdfParagraphFormat(exactLineHeight = height))
    private fun text(value: String) = p(listOf(PdfTextRun(value, style)))
    private fun note(id: String, kind: PdfNoteKind, number: Int = 1, extra: Int = 0): PdfNote {
        val paragraphs = listOf(p(listOf(PdfNoteLabel(marker), PdfTextRun(" Note $id", noteStyle)), 12f, 0f)) +
            (1..extra).map { p(listOf(PdfTextRun("$id-line-$it", noteStyle)), 12f, 0f) }
        return PdfNote(id, kind, PdfListValue("notes", 0, number, number.toString()), paragraphs, PdfNoteSeparator(width = 100f))
    }
    private val measure = TextMeasurer { value, style -> TextMetrics(value.length * style.size / 2f,
        style.size * .8f + style.baselineShift, style.size * .2f - style.baselineShift) }

    @Test fun `an unpainted final table mark fits in the footer reservation after earlier footnotes`() {
        val foot = note("first", PdfNoteKind.FOOTNOTE)
        val owner = p(listOf(PdfTextRun("Owner", style), PdfNoteCall("call", foot.id, marker), PdfPageBreak(style)), after = 0f)
        val smallPage = page.copy(height = 180f)
        val footer = PdfPageBand(25f, 20f, listOf(p(listOf(PdfTextRun("Footer", style)), after = 0f))).withContentReservation()
        val table = PdfTable(listOf(160f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(text("Table")))),
            minimumHeight = 107.2f)), border = null)
        for ((end, count) in listOf(text(" ") to 2, text("Visible") to 3)) {
            val document = PdfDocument(smallPage, listOf(owner, table, end), PdfFlow(footer = footer), notes = listOf(foot))
            Loader.loadPDF(PdfEngine().render(document, FoundationLetter.fonts())).use { pdf ->
                assertEquals(count, pdf.numberOfPages)
                val first = PDFTextStripper().apply { endPage = 1 }.getText(pdf)
                assertTrue(first.contains("Note first"))
            }
        }
    }

    @Test fun `a heading background moves with its owning footnote call`() {
        val foot = note("foot", PdfNoteKind.FOOTNOTE)
        val owner = p(listOf(PdfTextRun("Owner", style), PdfNoteCall("call", foot.id, marker)))
            .copy(semantics = PdfBlockSemantics("owner", PdfSemanticRole.PARAGRAPH))
        val blank = p(listOf(PdfTextRun(" ", PdfTextStyle("regular", 1f))), height = 3f, after = 0f)
        val background = PdfTextBox(24f, 0f, 70f, 12f, listOf(blank), PdfBoxAnchor.PARAGRAPH,
            padding = PdfMargins(0f, 0f, 0f, 0f), fill = PdfColor(92, 170, 178))
            .withAnchorParagraph("owner").withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.BACKGROUND))
        val smallPage = page.copy(height = 170f)
        val body = List(6) { text("Filler") } + listOf(background, owner)
        val document = PdfDocument(smallPage, body, PdfFlow(), notes = listOf(foot))
        val layout = ReferenceLayouter.layout(document, measure, PdfRenderControl())
        assertEquals(2, layout.pages.size)
        assertTrue(layout.pages.first().elements.none { it is PositionedBox })
        val finalPage = layout.pages.last()
        val painted = finalPage.elements.filterIsInstance<PositionedBox>().single()
        assertEquals(smallPage.margins.top, painted.top, .001f)
        assertTrue(DocumentLayouter.texts(finalPage.elements).any { it.text == "Owner" })
        assertTrue(DocumentLayouter.texts(finalPage.elements).any {
            it.navigation?.destinations?.any { destination -> destination.name == foot.id } == true
        })
    }

    @Test fun `footnotes use the header and footer reservation of their physical page`() {
        val firstNote = note("first", PdfNoteKind.FOOTNOTE)
        val secondNote = note("second", PdfNoteKind.FOOTNOTE, number = 2)
        val opening = p(listOf(PdfTextRun("Opening", style), PdfNoteCall("opening-call", firstNote.id, marker)))
        val following = p(listOf(PdfPageBreak(style), PdfTextRun("Following", style),
            PdfNoteCall("following-call", secondNote.id, marker)))
        val firstHeader = PdfPageBand(10f, 90f, listOf(text("Header"))).withContentReservation(80f)
        val firstFooter = PdfPageBand(10f, 90f, listOf(text("Footer"))).withContentReservation(50f)
        val flow = PdfFlow(firstPageBands = PdfPageBands(firstHeader, firstFooter))
        val document = PdfDocument(page, listOf(opening, following), flow, notes = listOf(firstNote, secondNote))
        val layout = ReferenceLayouter.layout(document, measure, PdfRenderControl())
        assertEquals(2, layout.pages.size)
        assertEquals(listOf(80f, 20f), layout.pages.map { it.page.margins.top })
        assertEquals(listOf(50f, 20f), layout.pages.map { it.page.margins.bottom })

        fun noteBaseline(index: Int, id: String) = DocumentLayouter.texts(layout.pages[index].elements).single {
            it.navigation?.destinations?.any { destination -> destination.name == id } == true
        }.baseline
        assertEquals(30f, noteBaseline(1, secondNote.id) - noteBaseline(0, firstNote.id), .001f)
    }

    @Test fun `footnotes and endnotes retain stable structure correct references raised glyphs and real backlinks`() {
        val foot = note("foot", PdfNoteKind.FOOTNOTE)
        val end = note("end", PdfNoteKind.ENDNOTE)
        val body = p(listOf(PdfTextRun("Body", style), PdfNoteCall("foot-call", foot.id, marker),
            PdfTextRun(" and end", style), PdfNoteCall("end-call", end.id, marker)))
        val repeated = p(listOf(PdfTextRun("Again ", style), PdfReferenceField("cite", PdfReferenceKind.TEXT, style, foot.labelTarget),
            PdfTextRun(" total ", style), PdfReferenceField("total", PdfReferenceKind.TOTAL_PAGES, style)))
        val document = PdfDocument(page, listOf(body, repeated, text("Last body line")), PdfFlow(), notes = listOf(foot, end))
        val composed = ReferenceLayouter.layout(document, measure, PdfRenderControl())
        assertEquals(1, composed.pages.size)
        assertEquals("1", composed.fieldValues["cite"])
        val nodes = requireNotNull(composed.structure).nodes.associateBy { it.id }
        assertEquals(PdfSemanticRole.NOTE, nodes.getValue("foot").role)
        assertEquals("foot", nodes.getValue("foot-call").targetId)
        assertEquals(PdfSemanticRole.NOTE_REFERENCE, nodes.getValue("foot-call").role)
        assertEquals(1, composed.identities.distinct().size)
        val placed = DocumentLayouter.texts(composed.pages.single().elements).toList()
        val bodyEnd = placed.single { it.text == "Last" }.baseline
        val footStart = placed.filter { it.logicalOwner?.startsWith("note0-") == true }.minOf { it.baseline }
        val endStart = placed.filter { it.logicalOwner?.startsWith("note1-") == true }.minOf { it.baseline }
        assertTrue(bodyEnd < endStart && endStart < footStart)
        Loader.loadPDF(PdfEngine().render(document, FoundationLetter.fonts())).use { pdf ->
            val text = PDFTextStripper().getText(pdf)
            assertTrue(text.contains("Note foot")); assertTrue(text.contains("Note end")); assertTrue(text.contains("Again 1 total 1"))
            assertTrue(pdf.documentCatalog.names.dests.names.keys.containsAll(listOf("foot", "end", "foot-call", "end-call", foot.labelTarget)))
            assertTrue(pdf.getPage(0).annotations.size >= 5)
        }
        assertTrue(body.runs.any { it is PdfNoteCall })
        assertTrue(foot.paragraphs.first().runs.first() is PdfNoteLabel)
    }

    @Test fun `a measured blank continuation notice reserves space below footnotes`() {
        val original = note("notice", PdfNoteKind.FOOTNOTE)
        val blank = p(listOf(PdfTextRun(" ", style)), height = 12f, after = 3f)
        val body = p(listOf(PdfTextRun("Owner", style), PdfNoteCall("call", original.id, marker)))
        fun footBaseline(foot: PdfNote): Float {
            val document = PdfDocument(page, listOf(body), PdfFlow(), notes = listOf(foot))
            val layout = ReferenceLayouter.layout(document, measure, PdfRenderControl()).pages.single()
            return DocumentLayouter.texts(layout.elements).single {
                it.navigation?.destinations?.any { destination -> destination.name == foot.id } == true
            }.baseline
        }
        val withNotice = original.withBlankContinuationNotice(blank)
        assertSame(blank, withNotice.blankContinuationNotice)
        assertNull(original.blankContinuationNotice)
        assertEquals(15f, footBaseline(original) - footBaseline(withNotice), .001f)
        assertThrows(IllegalArgumentException::class.java) { original.withBlankContinuationNotice(text("visible")) }
        assertThrows(IllegalArgumentException::class.java) { note("end", PdfNoteKind.ENDNOTE).withBlankContinuationNotice(blank) }
    }

    @Test fun `long footnotes continue without duplicated labels dropped lines or extra blank pages`() {
        val foot = note("long", PdfNoteKind.FOOTNOTE, extra = 34)
        val small = PdfPage(320f, 180f, page.margins)
        val document = PdfDocument(small, listOf(p(listOf(PdfTextRun("Owner", style), PdfNoteCall("call", foot.id, marker))), text("END")), PdfFlow(), notes = listOf(foot))
        val composed = ReferenceLayouter.layout(document, measure, PdfRenderControl())
        assertTrue(composed.pages.size >= 4)
        val painted = composed.pages.flatMap { DocumentLayouter.texts(it.elements).toList() }
        assertEquals(1, painted.count { it.span?.id == foot.labelTarget })
        assertEquals(34, painted.count { it.text.startsWith("long-line-") })
        assertTrue(composed.pages.all { DocumentLayouter.texts(it.elements).any() })
        assertTrue(composed.pages.drop(1).any { page -> page.elements.filterIsInstance<PositionedRectangle>().any { it.width == 280f } })
        val first = composed.pages.first().elements.filterIsInstance<PositionedRectangle>().single()
        assertEquals(100f, first.width)
        Loader.loadPDF(PdfEngine().render(document, FoundationLetter.fonts())).use { pdf ->
            val text = PDFTextStripper().getText(pdf)
            for (index in 1..34) assertEquals(1, Regex("long-line-$index(?![0-9])").findAll(text).count())
            assertTrue(text.contains("END"))
        }
    }

    @Test fun `orphan nested duplicate missing and misplaced owning calls reject explicitly`() {
        val foot = note("one", PdfNoteKind.FOOTNOTE)
        val call = PdfNoteCall("call", foot.id, marker)
        val cases = listOf(
            PdfDocument(page, listOf(p(listOf(call))), PdfFlow()),
            PdfDocument(page, listOf(text("No call")), PdfFlow(), notes = listOf(foot)),
            PdfDocument(page, listOf(p(listOf(call, call.copy(id = "again")))), PdfFlow(), notes = listOf(foot)),
            PdfDocument(page, listOf(p(listOf(PdfNoteLabel(marker)))), PdfFlow()),
            PdfDocument(page, listOf(p(listOf(call))), notes = listOf(foot)),
            PdfDocument(page, listOf(text("Body")), PdfFlow(header = PdfPageBand(0f, 16f, listOf(p(listOf(call))))), notes = listOf(foot)),
        )
        for (document in cases) assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
            ReferenceLayouter.layout(document, measure, PdfRenderControl())
        }.code)
        assertThrows(IllegalArgumentException::class.java) {
            PdfNote("nested", PdfNoteKind.FOOTNOTE, foot.number, listOf(p(listOf(PdfNoteLabel(marker), call))))
        }
    }

    @Test fun `image wrapping preserves pictures over blank lines without changing footnotes`() {
        val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAACklEQVR4nGNgAAAAAgAB48oBWQAAAABJRU5ErkJggg==")
        val picture = PdfAnchoredImage(PdfImage(png, 60f, 18f), 250f, 1f, wrap = PdfImageWrap.BOTH)
            .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 1))
        val foot = note("wrapped", PdfNoteKind.FOOTNOTE)
        val call = p(listOf(PdfTextRun("Owner", style), PdfNoteCall("wrap-call", foot.id, marker)))
        fun layout(image: PdfAnchoredImage, next: PdfParagraph) = ReferenceLayouter.layout(
            PdfDocument(page, listOf(call, text(" ").copy(anchoredImages = listOf(image)), next, text("After")),
                PdfFlow(), notes = listOf(foot)), measure, PdfRenderControl()).pages.single()

        val unwrapped = layout(picture.copy(wrap = PdfImageWrap.NONE), text(" "))
        val wrapped = layout(picture, text(" "))
        fun painted(page: PageLayout) = page.elements.map { element ->
            when (element) {
                is PositionedText -> element.copy(navigation = null)
                is PositionedImage -> element.copy(image = picture.image)
                else -> element
            }
        }
        assertEquals(painted(unwrapped), painted(wrapped))
        val placedPicture = wrapped.elements.filterIsInstance<PositionedImage>().single()
        assertEquals(250f, placedPicture.x)
        assertArrayEquals(png, placedPicture.image.bytes())
        assertThrows(PdfRenderException::class.java) { layout(picture, text("This line would need wrap layout")) }
        assertThrows(PdfRenderException::class.java) { layout(picture.copy(left = 190f), text(" ")) }
    }

    @Test fun `body lines narrow beside a left-side image while an earlier footnote stays reserved`() {
        val foot = note("wrapped-left", PdfNoteKind.FOOTNOTE)
        val owner = p(listOf(PdfTextRun("Owner", style), PdfNoteCall("left-call", foot.id, marker)))
        val picture = PdfAnchoredImage(PdfImage(ByteArray(24), 60f, 30f), 17f, 40f,
            anchor = PdfBoxAnchor.PAGE, wrap = PdfImageWrap.BOTH)
            .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 1))
        val anchor = text(" ").copy(anchoredImages = listOf(picture))
        val words = (1..16).joinToString(" ") { "word${it.toString().padStart(2, '0')}" }
        fun layout(content: PdfParagraph, extraNotes: List<PdfNote> = emptyList()) = ReferenceLayouter.layout(
            PdfDocument(page, listOf(owner, anchor, content), PdfFlow(), notes = listOf(foot) + extraNotes), measure,
            PdfRenderControl()).pages.single().elements

        val elements = layout(text(words))
        val placedPicture = elements.filterIsInstance<PositionedImage>().single()
        assertEquals(17f, placedPicture.x)
        assertEquals(40f, placedPicture.top)
        val text = DocumentLayouter.texts(elements).toList()
        val wrappedWords = text.filter { it.text.contains("word") }
        assertEquals(77f, wrappedWords.first().x, .001f)
        val lastLine = wrappedWords.filter { it.baseline == wrappedWords.last().baseline }
        assertEquals(page.margins.left, lastLine.first().x, .001f)
        val extracted = wrappedWords.joinToString(" ") { it.text }
        for (index in 1..16) assertEquals(1, Regex("word${index.toString().padStart(2, '0')}").findAll(extracted).count())
        val note = text.single { it.navigation?.destinations?.any { destination -> destination.name == foot.id } == true }
        assertTrue(note.baseline > wrappedWords.last().baseline)
        val laterNote = note("inside-wrap", PdfNoteKind.FOOTNOTE, number = 2)
        val failure = assertThrows(PdfRenderException::class.java) {
            layout(p(listOf(PdfTextRun(words, style), PdfNoteCall("inside-wrap-call", laterNote.id, marker))), listOf(laterNote))
        }
        assertEquals("Text beside a left-side wrapped image with notes requires ordinary lines without note calls", failure.message)
    }

    @Test fun `wrapped image overflow reports the available body space with footnotes`() {
        val foot = note("overflow", PdfNoteKind.FOOTNOTE)
        val owner = p(listOf(PdfTextRun("Owner", style), PdfNoteCall("overflow-call", foot.id, marker)))
        val cases = mapOf(
            -7f to "Wrapped image extends above its anchor paragraph; required=7.0 pt; available=0.0 pt",
            282f to "Wrapped image exceeds the bottom of the body area; required=312.0 pt; available=302.0 pt",
        )
        for ((top, message) in cases) {
            val picture = PdfAnchoredImage(PdfImage(ByteArray(24), 60f, 30f), 17f, top, wrap = PdfImageWrap.BOTH)
                .withDrawingOrder(PdfDrawingOrder(PdfDrawingLayer.FOREGROUND, 1))
            val anchor = text(" ").copy(anchoredImages = listOf(picture))
            val document = PdfDocument(page, listOf(owner, anchor), PdfFlow(), notes = listOf(foot))

            val failure = assertThrows(PdfRenderException::class.java) {
                ReferenceLayouter.layout(document, measure, PdfRenderControl())
            }
            assertEquals(PdfFailureCode.CONTENT_OVERFLOW, failure.code)
            assertEquals(message, failure.message)
        }
    }

    @Test fun `a reserved floating table stays between its body neighbors and above their footnote`() {
        val foot = note("float", PdfNoteKind.FOOTNOTE)
        val call = PdfNoteCall("float-call", foot.id, marker)
        fun table(content: PdfParagraph, reserves: Boolean) =
            PdfTable(listOf(270f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(content))))), leftIndent = 5f)
                .withTextRelativeTopOffset(6f, reserves)
        val body = p(listOf(PdfTextRun("BEFORE", style), call))
        val following = text("AFTER")
        val document = PdfDocument(page, listOf(body, table(text("TABLE"), true), following), PdfFlow(), notes = listOf(foot))
        val placed = ReferenceLayouter.layout(document, measure, PdfRenderControl()).pages.single()
        val words = DocumentLayouter.texts(placed.elements).toList()
        val before = words.single { it.text == "BEFORE" }
        val cell = words.single { it.text == "TABLE" }
        val after = words.single { it.text == "AFTER" }
        val note = words.single { it.navigation?.destinations?.any { destination -> destination.name == foot.id } == true }
        assertTrue(before.baseline < cell.baseline && cell.baseline < after.baseline && after.baseline < note.baseline)
        assertEquals(31f, cell.x, .002f)

        val unreserved = PdfDocument(page, listOf(body, table(text("TABLE"), false)), PdfFlow(), notes = listOf(foot))
        val ownCall = PdfDocument(page, listOf(text("BEFORE"), table(body, true)), PdfFlow(), notes = listOf(foot))
        for ((invalid, cause) in listOf(unreserved to "Floating tables with notes are not qualified",
            ownCall to "Owning note calls inside floating tables are not qualified")) {
            val error = assertThrows(PdfRenderException::class.java) { ReferenceLayouter.layout(invalid, measure, PdfRenderControl()) }
            assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, error.code)
            assertEquals(cause, error.message)
        }
    }

    @Test fun `a kept heading can reserve a whole split-enabled first row alongside its footnote`() {
        val foot = note("keep", PdfNoteKind.FOOTNOTE)
        val caption = PdfParagraph(listOf(PdfTextRun("CAPTION", style)),
            format = PdfParagraphFormat(exactLineHeight = 14f, keepWithNext = true))
        val firstCell = p(listOf(PdfTextRun("ROW", style), PdfNoteCall("keep-call", foot.id, marker)))
        val row = PdfTableRow(listOf(PdfTableCell(listOf(firstCell))), allowSplit = true)
        val table = PdfTable(listOf(200f), listOf(row))
        val document = PdfDocument(page, listOf(caption, table, text("AFTER")), PdfFlow(), notes = listOf(foot))
        val placed = ReferenceLayouter.layout(document, measure, PdfRenderControl()).pages.single()
        val words = DocumentLayouter.texts(placed.elements).toList()
        fun baseline(value: String) = words.single { it.text == value }.baseline
        assertTrue(baseline("CAPTION") < baseline("ROW") && baseline("ROW") < baseline("AFTER"))
        assertTrue(words.any { it.navigation?.destinations?.any { destination -> destination.name == foot.id } == true })
    }

    @Test fun `a kept heading can stay with a repeated table header before the first body row moves`() {
        val note = note("kept-header", PdfNoteKind.FOOTNOTE)
        val row = PdfTableRow(listOf(PdfTableCell(listOf(p(listOf(PdfTextRun("ROW", style)), 46f, 0f)))), allowSplit = true)
        val header = PdfTableRow(listOf(PdfTableCell(listOf(p(listOf(PdfTextRun("HEADER", style)), after = 0f)))))
        val table = PdfTable(listOf(160f), listOf(header, row), repeatedHeaderRows = 1)
        val pages = keptTablePages(table, note)
        assertEquals(2, pages.size)
        assertTrue(pages[0].containsAll(listOf("HEAD", "HEADER", "kept-header")), pages.toString())
        assertFalse("ROW" in pages[0])
        assertEquals(listOf("HEADER", "ROW"), pages[1])
    }

    @Test fun `a kept heading can start a splitting first row without moving the preceding footnote`() {
        val note = note("kept-fragment", PdfNoteKind.FOOTNOTE)
        val lines = (1..5).map { p(listOf(PdfTextRun("LINE$it", style)), after = 0f) }
        val row = PdfTableRow(listOf(PdfTableCell(lines)), allowSplit = true)
        val pages = keptTablePages(PdfTable(listOf(160f), listOf(row)), note)
        assertEquals(2, pages.size)
        assertTrue(pages[0].containsAll(listOf("HEAD", "LINE1", "kept-fragment")), pages.toString())
        assertTrue("LINE5" in pages[1])
        assertEquals((1..5).map { "LINE$it" }, pages.flatten().filter { it.startsWith("LINE") })
    }

    @Test fun `a kept heading moves with an indivisible first line without moving the preceding footnote`() {
        val note = note("kept-single-row", PdfNoteKind.FOOTNOTE)
        val firstCell = p(listOf(PdfTextRun("ROW", style)), 52f, 0f)
        val row = PdfTableRow(listOf(PdfTableCell(listOf(firstCell), columnSpan = 2)), allowSplit = true)
        val table = PdfTable(listOf(80f, 80f), listOf(row))
        val pages = keptTablePages(table, note)
        assertEquals(2, pages.size)
        assertTrue(pages[0].containsAll(listOf("OWNER", "kept-single-row")))
        assertFalse("HEAD" in pages[0])
        assertEquals(listOf("HEAD", "ROW"), pages[1])
    }

    @Test fun `a kept first row with a shorter cell can start beside the preceding footnote`() {
        val note = note("kept-unequal", PdfNoteKind.FOOTNOTE)
        val shorter = p(listOf(PdfTextRun("SHORT", style)), 10f, 0f)
        val longer = (1..5).map { p(listOf(PdfTextRun("LONG$it", style)), 14f, 0f) }
        val row = PdfTableRow(listOf(PdfTableCell(listOf(shorter)), PdfTableCell(longer)), allowSplit = true)
        val pages = keptTablePages(PdfTable(listOf(80f, 80f), listOf(row)), note)
        assertEquals(2, pages.size)
        assertTrue(pages[0].containsAll(listOf("HEAD", "SHORT", "LONG1", "kept-unequal")))
        assertFalse("SHORT" in pages[1])
        assertEquals((1..5).map { "LONG$it" }, pages.flatten().filter { it.startsWith("LONG") })
    }

    @Test fun `a tall single-line cell keeps the heading with enough lines of the adjacent cell`() {
        val note = note("kept-tall-label", PdfNoteKind.FOOTNOTE)
        val label = p(listOf(PdfTextRun("LABEL", style)), 33f, 0f)
        val longer = (1..5).map { p(listOf(PdfTextRun("LONG$it", style)), 14f, 0f) }
        val row = PdfTableRow(listOf(PdfTableCell(listOf(label)), PdfTableCell(longer)), allowSplit = true)
        val pages = keptTablePages(PdfTable(listOf(80f, 80f), listOf(row)), note)
        assertEquals(2, pages.size)
        assertTrue("kept-tall-label" in pages.first())
        val heading = pages.single { "HEAD" in it }
        assertTrue(heading.containsAll(listOf("LABEL", "LONG1", "LONG2", "LONG3")))
        assertEquals((1..5).map { "LONG$it" }, pages.flatten().filter { it.startsWith("LONG") })
    }

    private fun keptTablePages(table: PdfTable, note: PdfNote): List<List<String>> {
        val owner = p(listOf(PdfTextRun("OWNER", style), PdfNoteCall("owner", note.id, marker)), after = 0f)
        val filler = p(listOf(PdfTextRun("FILLER", style)), 28f, 0f)
        val heading = PdfParagraph(listOf(PdfTextRun("HEAD", style)), format = PdfParagraphFormat(exactLineHeight = 14f, keepWithNext = true))
        val document = PdfDocument(page.copy(height = 160f), listOf(owner, filler, heading, table), PdfFlow(), notes = listOf(note))
        return ReferenceLayouter.layout(document, measure, PdfRenderControl()).pages.map { placed ->
            DocumentLayouter.texts(placed.elements).map { it.text.trim() }.filter(String::isNotEmpty).toList()
        }
    }

    @Test fun `a repeated header paints its footnote mark again but owns the note only once`() {
        val note = note("header-footnote", PdfNoteKind.FOOTNOTE)
        val headerText = p(listOf(PdfTextRun("HEADER", style), PdfNoteCall("header-call", note.id, marker)), after = 0f)
        val header = PdfTableRow(listOf(PdfTableCell(listOf(headerText))))
        val rows = (1..14).map { index -> PdfTableRow(listOf(PdfTableCell(listOf(text("ROW$index"))))) }
        val table = PdfTable(listOf(160f), listOf(header) + rows, repeatedHeaderRows = 1)
        val heading = PdfParagraph(listOf(PdfTextRun("HEAD", style)), format = PdfParagraphFormat(exactLineHeight = 14f, keepWithNext = true))
        val document = PdfDocument(page.copy(height = 170f), listOf(heading, table), PdfFlow(), notes = listOf(note))
        val composed = ReferenceLayouter.layout(document, measure, PdfRenderControl())
        val pages = composed.pages.map { DocumentLayouter.texts(it.elements).toList() }
        assertTrue(pages.size > 1)
        assertTrue(pages.all { placements -> placements.count { it.text == "HEADER" } == 1 })
        assertEquals(1, pages.first().count { it.span?.role == PdfSemanticRole.NOTE_REFERENCE })
        assertTrue(pages.first().any { it.text == "header-footnote" })
        for (page in pages.drop(1)) {
            val label = page[page.indexOfFirst { it.text == "HEADER" } + 1]
            assertEquals("1", label.text)
            assertNull(label.navigation)
            assertNull(label.span)
            assertFalse(page.any { it.text == "header-footnote" })
        }
        Loader.loadPDF(PdfEngine().render(document, FoundationLetter.fonts())).use { pdf ->
            val names = pdf.documentCatalog.names.dests.names
            assertEquals(0, names.getValue("header-call").retrievePageNumber())
            assertEquals(0, names.getValue(note.id).retrievePageNumber())
        }
    }

    @Test fun `a split row reserves a footnote only on the page containing its owning line`() {
        for (owner in listOf(0, 5)) {
            val foot = note("row-note", PdfNoteKind.FOOTNOTE)
            val lines = (0..6).map { index ->
                val runs = listOf(PdfTextRun("LINE$index", style)) + listOfNotNull(PdfNoteCall("row-call", foot.id, marker).takeIf { index == owner })
                p(runs, after = 0f)
            }
            val table = PdfTable(listOf(160f), listOf(PdfTableRow(listOf(PdfTableCell(lines)), allowSplit = true)))
            val filler = p(listOf(PdfTextRun("FILLER", style)), 60f, 0f)
            val document = PdfDocument(page.copy(height = 160f), listOf(filler, table), PdfFlow(), notes = listOf(foot))
            val pages = ReferenceLayouter.layout(document, measure, PdfRenderControl()).pages.map { placed ->
                DocumentLayouter.texts(placed.elements).map { it.text.trim() }.toList()
            }
            assertEquals(2, pages.size, pages.toString())
            val owningPage = if (owner == 0) 0 else 1
            assertTrue("LINE$owner" in pages[owningPage], pages.toString())
            assertTrue("row-note" in pages[owningPage], pages.toString())
            assertFalse("row-note" in pages[1 - owningPage], pages.toString())
            assertEquals((0..6).map { "LINE$it" }, pages.flatten().filter { it.startsWith("LINE") })
        }
    }

    @Test fun `a split row can place its first note now and a later note with the continuation`() {
        val first = note("first-row-note", PdfNoteKind.FOOTNOTE, number = 1)
        val second = note("second-row-note", PdfNoteKind.FOOTNOTE, number = 2)
        val lines = listOf(
            p(listOf(PdfTextRun("LINE1", style), PdfNoteCall("first-call", first.id, marker)), after = 0f),
            p(listOf(PdfTextRun("LINE2", style), PdfNoteCall("second-call", second.id, marker)), after = 0f),
        ) + (3..6).map { p(listOf(PdfTextRun("LINE$it", style)), after = 0f) }
        val table = PdfTable(listOf(160f), listOf(PdfTableRow(listOf(PdfTableCell(lines)), allowSplit = true)))
        val filler = p(listOf(PdfTextRun("FILLER", style)), 60f, 0f)
        val document = PdfDocument(page.copy(height = 160f), listOf(filler, table), PdfFlow(), notes = listOf(first, second))
        val pages = ReferenceLayouter.layout(document, measure, PdfRenderControl()).pages.map { placed ->
            DocumentLayouter.texts(placed.elements).map { it.text.trim() }.toList()
        }
        assertEquals(2, pages.size, pages.toString())
        assertTrue(pages[0].containsAll(listOf("LINE1", "first-row-note")), pages.toString())
        assertFalse("second-row-note" in pages[0])
        assertTrue(pages[1].containsAll(listOf("LINE2", "second-row-note")), pages.toString())
        assertFalse("first-row-note" in pages[1])
    }

    @Test fun `concurrent note plans and source numbers stay private to each render`() {
        val engine = PdfEngine()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val results = pool.invokeAll((1..8).map { number -> Callable {
                val foot = note("private", PdfNoteKind.FOOTNOTE, number)
                val document = PdfDocument(page, listOf(p(listOf(PdfTextRun("Owner", style), PdfNoteCall("call", foot.id, marker)))), PdfFlow(), notes = listOf(foot))
                Loader.loadPDF(engine.render(document, FoundationLetter.fonts())).use { pdf ->
                    assertTrue(PDFTextStripper().getText(pdf).contains("Note private"))
                    assertEquals(0, pdf.documentCatalog.names.dests.names.getValue("private").retrievePageNumber())
                }
                assertEquals(number.toString(), foot.number.text)
                number
            } })
            assertEquals((1..8).toList(), results.map { it.get() })
        } finally { pool.shutdownNow() }
    }

    @Test fun `atomic table rows repeat headers and retain notes on the owning row page`() {
        val foot = note("table-note", PdfNoteKind.FOOTNOTE, extra = 2)
        val header = PdfTableRow(listOf(PdfTableCell(listOf(text("Header")))))
        val rows = (1..10).map { index -> PdfTableRow(listOf(PdfTableCell(listOf(
            if (index == 5) p(listOf(PdfTextRun("Owner row 5", style), PdfNoteCall("row-call", foot.id, marker))) else text("Row $index")))), splitOversized = true) }
        val table = PdfTable(listOf(280f), listOf(header) + rows, repeatedHeaderRows = 1)
        val document = PdfDocument(PdfPage(320f, 220f, page.margins), listOf(table, text("END")), PdfFlow(), notes = listOf(foot))
        val layout = ReferenceLayouter.layout(document, measure, PdfRenderControl())
        assertTrue(layout.pages.size >= 2)
        val owning = layout.pages.indexOfFirst { DocumentLayouter.texts(it.elements).any { text -> text.span?.id == "row-call" } }
        assertTrue(DocumentLayouter.texts(layout.pages[owning].elements).any { it.navigation?.destinations?.any { d -> d.name == foot.id } == true })
        assertTrue(layout.pages.take(layout.pages.size - 1).all { DocumentLayouter.texts(it.elements).any { text -> text.text == "Header" } })
        val texts = layout.pages.flatMap { DocumentLayouter.texts(it.elements).toList() }
        assertEquals(1, texts.count { it.span?.id == "row-call" })
        assertTrue(texts.any { it.text == "END" })
    }

    @Test
    fun aSplittableRowWithoutAnOwningNoteCanStayOnTheCurrentPage() {
        val foot = note("whole-table-note", PdfNoteKind.FOOTNOTE)
        val owner = p(listOf(PdfTextRun("Owner", style), PdfNoteCall("whole-row-call", foot.id, marker)))
        val row = PdfTableRow(listOf(PdfTableCell(listOf(text("Whole row")))), allowSplit = true)
        val document = PdfDocument(page, listOf(owner, PdfTable(listOf(280f), listOf(row)), text("End")), PdfFlow(), notes = listOf(foot))
        val layout = ReferenceLayouter.layout(document, measure, PdfRenderControl())
        val painted = DocumentLayouter.texts(layout.pages.single().elements).toList()
        assertTrue(painted.joinToString("") { it.text }.replace(" ", "").contains("Wholerow"))
        assertTrue(painted.any { it.text == "End" })
        assertEquals(1, painted.count { it.span?.id == "whole-row-call" })
        assertTrue(painted.any { item -> item.navigation?.destinations?.any { it.name == foot.id } == true })
    }

    @Test
    fun aRowThatCouldSplitAroundAFootnoteStartsOnTheCurrentPage() {
        val foot = note("split-table-note", PdfNoteKind.FOOTNOTE)
        val owner = p(listOf(PdfTextRun("Owner", style), PdfNoteCall("split-row-call", foot.id, marker)))
        val row = PdfTableRow(listOf(PdfTableCell((1..4).map { text("Section-$it") })), allowSplit = true)
        val document = PdfDocument(PdfPage(320f, 135f, page.margins),
            listOf(owner, PdfTable(listOf(280f), listOf(row))), PdfFlow(), notes = listOf(foot))
        val layout = ReferenceLayouter.layout(document, measure, PdfRenderControl())
        assertEquals(2, layout.pages.size)
        val first = DocumentLayouter.texts(layout.pages.first().elements).toList()
        val last = DocumentLayouter.texts(layout.pages.last().elements).toList()
        assertTrue(first.any { it.text == "Section-1" })
        assertTrue(first.any { item -> item.navigation?.destinations?.any { it.name == foot.id } == true })
        assertTrue(last.any { it.text == "Section-4" })
    }

    @Test
    fun anUnsplitTableRowCanOwnItsFootnoteWhenBothFit() {
        val foot = note("note-in-row", PdfNoteKind.FOOTNOTE)
        val owner = p(listOf(PdfTextRun("Owner", style), PdfNoteCall("same-row-note", foot.id, marker)))
        val row = PdfTableRow(listOf(PdfTableCell(listOf(owner))), allowSplit = true)
        val document = PdfDocument(page, listOf(PdfTable(listOf(280f), listOf(row)), text("End")),
            PdfFlow(), notes = listOf(foot))
        val layout = ReferenceLayouter.layout(document, measure, PdfRenderControl())
        val painted = DocumentLayouter.texts(layout.pages.single().elements).toList()
        assertTrue(painted.any { it.text == "Owner" })
        assertTrue(painted.any { it.text == "End" })
        assertEquals(1, painted.count { it.span?.id == "same-row-note" })
        assertTrue(painted.any { item -> item.navigation?.destinations?.any { it.name == foot.id } == true })
    }

    @Test
    fun noteLookaheadCanMeasureRowGeometryWithIndependentBorderStrokes() {
        val thin = PdfEdgeStroke(PdfBorder(.5f, PdfColor(0, 0, 0)))
        val broad = PdfEdgeStroke(PdfBorder(1f, PdfColor(0, 0, 0)))
        val edges = PdfCellBorders(thin, broad, thin, broad)
        val table = PdfTable(listOf(280f), listOf(PdfTableRow(
            listOf(PdfTableCell(listOf(text("First line"), text("Second line")), borders = edges)), allowSplit = true)))
        val measured = TableLayouter.measure(table, measure, 280f)
        assertFalse(TableLayouter.canStartRow(measured, 0, 6f))
        assertTrue(TableLayouter.canStartRow(measured, 0, 19f))
        val error = assertThrows(PdfRenderException::class.java) { TableLayouter.cut(measured, 0, 0f, 19f) }
        assertEquals("Conflicting borders in fragmented rows are not qualified; table row 1 of 1; grid columns=1", error.message)
    }

    @Test
    fun `table headings repeat on row continuations while existing footnotes stay on their owner page`() {
        val foot = note("reserved", PdfNoteKind.FOOTNOTE)
        val owner = p(listOf(PdfTextRun("Owner", style), PdfNoteCall("reserved-call", foot.id, marker)))
        val row = PdfTableRow(listOf(PdfTableCell((1..6).map { text("Row-$it") })), allowSplit = true)
        val outline = PdfBorder(.5f, PdfColor(3, 167, 131))
        val standardEdge = PdfEdgeStroke(outline)
        val headerSide = PdfEdgeStroke(PdfBorder(.5f, PdfColor(255, 255, 255)))
        val headerEdges = PdfCellBorders(standardEdge, headerSide, standardEdge, standardEdge)
        val header = PdfTableRow(listOf(PdfTableCell(listOf(text("Heading")), borders = headerEdges)))
        val table = PdfTable(listOf(280f), listOf(header, row), border = outline, repeatedHeaderRows = 1)
        val document = PdfDocument(PdfPage(320f, 168f, page.margins), listOf(owner, table), PdfFlow(), notes = listOf(foot))
        val layout = ReferenceLayouter.layout(document, measure, PdfRenderControl())

        assertEquals(2, layout.pages.size)
        val first = DocumentLayouter.texts(layout.pages.first().elements).toList()
        val second = DocumentLayouter.texts(layout.pages.last().elements).toList()
        assertTrue(first.any { it.text == "Heading" })
        assertTrue(second.any { it.text == "Heading" })
        assertTrue(first.any { it.text == "Row-1" })
        assertTrue(second.any { it.text == "Row-6" })
        assertTrue(first.any { item -> item.navigation?.destinations?.any { it.name == foot.id } == true })
        assertEquals((1..6).map { "Row-$it" }, (first + second).map { it.text }.filter { it.startsWith("Row-") })
    }

    @Test fun `paragraph keeps move their note with the heading and long endnotes finish after the body`() {
        val foot = note("kept", PdfNoteKind.FOOTNOTE)
        val end = note("long-end", PdfNoteKind.ENDNOTE, extra = 31)
        val small = PdfPage(320f, 180f, page.margins)
        val heading = PdfParagraph(listOf(PdfTextRun("Heading", style)), format = PdfParagraphFormat(exactLineHeight = 14f, keepWithNext = true))
        val owner = p(listOf(PdfTextRun("Owner", style), PdfNoteCall("kept-call", foot.id, marker), PdfNoteCall("end-call", end.id, marker)))
        val document = PdfDocument(small, (1..6).map { text("Filler $it") } + listOf(heading, owner, text("END")), PdfFlow(), notes = listOf(foot, end))
        val layout = ReferenceLayouter.layout(document, measure, PdfRenderControl())
        val pages = layout.pages.map { DocumentLayouter.texts(it.elements).toList() }
        val ownerPage = pages.indexOfFirst { list -> list.any { it.span?.id == "kept-call" } }
        assertTrue(ownerPage > 0)
        assertTrue(pages[ownerPage].any { it.text == "Heading" })
        assertTrue(pages[ownerPage].any { it.navigation?.destinations?.any { d -> d.name == foot.id } == true })
        val endPage = pages.indexOfFirst { list -> list.any { it.text == "END" } }
        val firstEndnotePage = pages.indexOfFirst { list -> list.any { it.navigation?.destinations?.any { d -> d.name == end.id } == true } }
        assertTrue(firstEndnotePage >= endPage)
        assertEquals(31, pages.flatten().count { it.text.startsWith("long-end-line-") })
        assertTrue(pages.all { it.isNotEmpty() })
    }

    @Test fun `impossible protected fragments page budgets and unsupported table combinations fail boundedly`() {
        val foot = note("protected", PdfNoteKind.FOOTNOTE, extra = 4)
        val owner = p(listOf(PdfTextRun("Owner", style), PdfNoteCall("call", foot.id, marker)))
        val protected = PdfNote(foot.id, foot.kind, foot.number, foot.paragraphs.map { paragraph ->
            PdfParagraph(paragraph.runs, format = paragraph.format.copy(keepWithNext = true))
        }, foot.separator)
        val short = PdfPage(320f, 80f, page.margins)
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) {
            ReferenceLayouter.layout(PdfDocument(short, listOf(owner), PdfFlow(), notes = listOf(protected)), measure, PdfRenderControl())
        }.code)
        assertEquals(PdfFailureCode.RESOURCE_LIMIT, assertThrows(PdfRenderException::class.java) {
            ReferenceLayouter.layout(PdfDocument(PdfPage(320f, 100f, page.margins), listOf(owner), PdfFlow(maxPages = 1), notes = listOf(foot)), measure, PdfRenderControl())
        }.code)
        val split = PdfTable(listOf(280f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(owner) +
            (1..8).map { text("Long row $it") }, verticalAlignment = PdfVerticalAlignment.CENTER)), allowSplit = true)))
        val repeated = PdfTable(listOf(280f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(owner)))),
            PdfTableRow(listOf(PdfTableCell(listOf(text("Second header"))))),
            PdfTableRow(listOf(PdfTableCell(listOf(text("Data")))))), repeatedHeaderRows = 2)
        for ((paper, table) in listOf(PdfPage(320f, 135f, page.margins) to split, page to repeated)) {
            assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
                ReferenceLayouter.layout(PdfDocument(paper, listOf(table), PdfFlow(), notes = listOf(foot)), measure, PdfRenderControl())
            }.code)
        }
        val cancelled = PdfRenderControl(checkpoint = Runnable { throw PdfRenderException(PdfFailureCode.CANCELLED, "Test cancellation") })
        assertEquals(PdfFailureCode.CANCELLED, assertThrows(PdfRenderException::class.java) {
            ReferenceLayouter.layout(PdfDocument(page, listOf(owner), PdfFlow(), notes = listOf(foot)), measure, cancelled)
        }.code)
    }

    @Test fun `ordinary images margin frames and whole nested tables coexist with notes without losing content`() {
        val foot = note("objects", PdfNoteKind.FOOTNOTE)
        val owner = p(listOf(PdfTextRun("Owner", style), PdfNoteCall("call", foot.id, marker)))
        val frame = PdfTextBox(3f, 50f, 14f, 18f, listOf(p(listOf(PdfTextRun("X", style)), after = 0f)),
            PdfBoxAnchor.PAGE, padding = PdfMargins(0f, 0f, 0f, 0f))
        val image = PdfImage(FoundationLetter.resource("/fixtures/nuaforma-icon-transparent.png"), 20f, 20f)
        val inner = PdfTable(listOf(240f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(text("Nested")))))))
        val outer = PdfTable(listOf(280f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(inner))))))
        val kept = PdfParagraph(listOf(PdfTextRun("Table heading", style)), format = PdfParagraphFormat(exactLineHeight = 14f, keepWithNext = true))
        val atomic = PdfTable(listOf(280f), listOf(PdfTableRow(listOf(PdfTableCell(listOf(text("Atomic")))))))
        val document = PdfDocument(page, listOf(owner, frame, image, outer, kept, atomic, text("END")), PdfFlow(), notes = listOf(foot))
        val layout = ReferenceLayouter.layout(document, measure, PdfRenderControl())
        val elements = layout.pages.flatMap { it.elements }
        val text = layout.pages.flatMap { DocumentLayouter.texts(it.elements).toList() }.joinToString(" ") { it.text }.replace(Regex("\\s+"), " ")
        assertTrue(listOf("Nested", "Atomic", "END", "Note objects", "X").all { text.contains(it) }, text)
        assertEquals(1, elements.count { it is PositionedImage })
        assertEquals(1, elements.count { it is PositionedBox })
        for (bad in listOf(
            PdfTextBox(30f, page.height - page.margins.bottom - 18f, 100f, 30f,
                listOf(text("Overlap")), PdfBoxAnchor.PAGE),
            PdfTextBox(30f, 0f, 100f, 30f, listOf(text("Wrapped")), wrap = PdfBoxWrap.TOP_BOTTOM),
        )) assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
            ReferenceLayouter.layout(PdfDocument(page, listOf(owner, bad), PdfFlow(), notes = listOf(foot)), measure, PdfRenderControl())
        }.code)
    }

    @Test fun `a centered oversized picture keeps its width in a body with footnotes`() {
        val foot = note("picture", PdfNoteKind.FOOTNOTE)
        val owner = p(listOf(PdfTextRun("Owner", style), PdfNoteCall("call", foot.id, marker)))
        val width = page.width - page.margins.left - page.margins.right
        val image = PdfImage(ByteArray(24), width, 16f)
        val picture = PdfParagraph(listOf(PdfImageRun(image).withLineClipping(true)),
            format = PdfParagraphFormat(exactLineHeight = 18f, alignment = PdfAlignment.CENTER, rightIndent = 20f))
        val document = PdfDocument(page, listOf(owner, picture), PdfFlow(), notes = listOf(foot))
        val elements = ReferenceLayouter.layout(document, measure, PdfRenderControl()).pages.single().elements
        val painted = elements.filterIsInstance<PositionedImage>().single()
        assertEquals(page.margins.left, painted.x)
        assertEquals(width, painted.image.width)
        val text = DocumentLayouter.texts(elements).joinToString(" ") { it.text }.replace(Regex("\\s+"), " ")
        assertTrue(text.contains("Note picture"), text)
    }

    @Test fun `note paragraph keeps and widows prevent isolated continuation lines`() {
        val owner = p(listOf(PdfTextRun("Owner", style), PdfNoteCall("call", "paragraph-note", marker)))
        val first = p(listOf(PdfNoteLabel(marker), PdfTextRun(" Label", noteStyle)), 12f, 0f)
        val words = (1..24).joinToString(" ") { "token${it.toString().padStart(2, '0')}" }
        for (keep in listOf(false, true)) {
            val paragraph = PdfParagraph(listOf(PdfTextRun(words, noteStyle)), spaceAfter = 0f,
                format = PdfParagraphFormat(exactLineHeight = 12f, keepLines = keep, widowControl = !keep))
            val foot = PdfNote("paragraph-note", PdfNoteKind.FOOTNOTE, PdfListValue("notes", 0, 1, "1"), listOf(first, paragraph), PdfNoteSeparator(width = 100f))
            val document = PdfDocument(PdfPage(320f, 120f, page.margins), listOf(owner, text("END")), PdfFlow(), notes = listOf(foot))
            val layout = ReferenceLayouter.layout(document, measure, PdfRenderControl())
            val fragments = layout.pages.map { page -> DocumentLayouter.texts(page.elements).filter { it.logicalOwner == "note0-b1" }.toList() }.filter { it.isNotEmpty() }
            assertTrue(fragments.all { it.map { text -> text.baseline }.distinct().size >= 2 })
            if (keep) assertEquals(1, fragments.size)
            val text = fragments.flatten().joinToString(" ") { it.text }
            for (index in 1..24) assertEquals(1, Regex("token${index.toString().padStart(2, '0')}(?![0-9])").findAll(text).count())
        }
        val foot = note("paragraph-note", PdfNoteKind.FOOTNOTE)
        assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) {
            ReferenceLayouter.layout(PdfDocument(PdfPage(130f, 160f, page.margins), listOf(owner), PdfFlow(), notes = listOf(foot)), measure, PdfRenderControl())
        }.code)
    }
}
