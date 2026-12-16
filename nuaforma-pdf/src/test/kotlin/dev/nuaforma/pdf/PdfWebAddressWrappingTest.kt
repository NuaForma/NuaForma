package dev.nuaforma.pdf

import dev.nuaforma.pdf.internal.DocumentLayouter
import dev.nuaforma.pdf.internal.PositionedText
import dev.nuaforma.pdf.internal.TableLayouter
import dev.nuaforma.pdf.internal.TextMeasurer
import dev.nuaforma.pdf.internal.TextMetrics
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PdfWebAddressWrappingTest {
    private val regular = PdfTextStyle("regular", 12f)
    private val linkStyle = regular.copy(underline = true)
    private val tailStyle = regular.copy(color = PdfColor(80, 30, 20))
    private val measurer = TextMeasurer { text, _ -> TextMetrics(text.length * 6f, 12f, 3f) }
    private val target = PdfTextNavigation(PdfLink.External("https://example.test/short-part"), logicalId = "link")
    private val firstPart = "https://example.test/short-"
    private val suffix = "-final#piece"

    @Test
    fun keepsStylesAndNavigationAcrossAnExistingHyphen() {
        val result = layout(192f, listOf(PdfTextRun("Lead ", regular),
            PdfTextRun(firstPart + "part", linkStyle, target), PdfTextRun(suffix, tailStyle)))
        assertEquals(listOf("Lead " + firstPart, "part" + suffix), lines(result))
        val linked = result.filter { it.navigation?.link != null }
        assertEquals(listOf(firstPart, "part"), linked.map { it.text })
        assertTrue(linked.all { it.navigation == target && it.style == linkStyle })
        assertEquals(listOf(5, 5 + firstPart.length), linked.map { it.logicalOffset })
        assertEquals(tailStyle, result.last().style)
        assertNull(result.last().navigation)
    }

    @Test
    fun retainsFittingAddressesAndBreaksAfterFragmentSeparator() {
        val address = "https://example.test/#longfragment"
        val run = PdfTextRun(address, regular)
        assertEquals(listOf(address), lines(layout(240f, listOf(run))))
        assertEquals(listOf("https://example.test/#", "longfragment"), lines(layout(150f, listOf(run))))
    }

    @Test
    fun oversizedSimplePathBreaksAtExistingCharacterBoundaries() {
        val address = "https://example.test/letters/0123456789.pdf"
        val plain = layout(150f, listOf(PdfTextRun(address, regular)))
        assertEquals(address.chunked(25), lines(plain))
        assertTrue(plain.all { it.navigation == null })

        val nav = PdfTextNavigation(PdfLink.External(address), logicalId = "large-link")
        val linked = layout(150f, listOf(PdfTextRun(address.take(30), linkStyle, nav),
            PdfTextRun(address.drop(30), tailStyle, nav)))
        assertEquals(address.chunked(25), lines(linked))
        assertTrue(linked.all { it.navigation == nav })
        assertEquals(listOf(0, 25, 30), linked.map { it.logicalOffset })
        assertEquals(listOf(linkStyle, linkStyle, tailStyle), linked.map { it.style })
    }

    @Test
    fun `a displayed simple link wraps across fresh lines after preceding prose`() {
        val address = "https://example.test/letters/0123456789.pdf"
        val lead = PdfTextRun("Lead ", regular)
        val nav = PdfTextNavigation(PdfLink.External(address), logicalId = "link-after-prose")
        val linked = layout(150f, listOf(lead, PdfTextRun(address.take(30), linkStyle, nav),
            PdfTextRun(address.drop(30), tailStyle, nav)))
        assertEquals(listOf("Lead") + address.chunked(25), lines(linked))
        val pieces = linked.filter { it.navigation != null }
        assertTrue(pieces.all { it.navigation == nav })
        assertEquals(listOf(5, 30, 35), pieces.map { it.logicalOffset })
        assertEquals(listOf(linkStyle, linkStyle, tailStyle), pieces.map { it.style })
        for (unrelated in listOf(null, target))
            assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) {
                layout(150f, listOf(lead, PdfTextRun(address, linkStyle, unrelated)))
            }.code)
    }

    @Test
    fun percentEncodedPathRetainsTheCompleteVisibleTextAndTarget() {
        val address = "https://example.test/ab%20cd/longpath.pdf"
        val nav = PdfTextNavigation(PdfLink.External(address), logicalId = "escaped-link")
        val linked = layout(150f, listOf(PdfTextRun(address, linkStyle, nav)))
        assertEquals(address.chunked(25), lines(linked))
        assertTrue(linked.all { it.navigation == nav })
        val malformed = address.replace("%20", "%ZZ")
        val error = assertThrows(PdfRenderException::class.java) { layout(150f, listOf(PdfTextRun(malformed, regular))) }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, error.code)
    }

    @Test
    fun visibleLinkCanContinuePastAPreferredBreakOnTheNextLine() {
        val beginning = "https://example.test/short-"
        val tail = "abcdefghijklmnopqrstuvwxyzabcdefghijklmn-tail"
        val address = beginning + tail
        val nav = PdfTextNavigation(PdfLink.External(address), logicalId = "continuation")
        val result = layout(180f, listOf(PdfTextRun(address, linkStyle, nav)))
        assertEquals(listOf(beginning, tail.take(30), tail.drop(30)), lines(result))
        assertEquals(listOf(0, beginning.length, beginning.length + 30), result.map { it.logicalOffset })
        assertTrue(result.all { it.navigation == nav && it.style == linkStyle })
        val unrelatedTarget = PdfTextNavigation(PdfLink.External("https://example.test/other"), logicalId = "different")
        assertThrows(PdfRenderException::class.java) {
            layout(180f, listOf(PdfTextRun(address, linkStyle, unrelatedTarget)))
        }
    }

    @Test
    fun `plain www addresses wrap without creating links or changing visible characters`() {
        val first = "www.example.test/part-"
        val rest = "012345678901234567890123456789012345#tail"
        val result = layout(168f, listOf(PdfTextRun("Lead ", regular), PdfTextRun(first + rest.take(6), linkStyle),
            PdfTextRun(rest.drop(6), tailStyle)))
        assertEquals(listOf("Lead " + first, rest.take(28), rest.drop(28)), lines(result))
        assertTrue(result.all { it.navigation?.link == null })
        assertEquals(listOf(0, 4, 5, 5 + first.length, 5 + first.length + 6, 5 + first.length + 28), result.map { it.logicalOffset })
        assertEquals(listOf(regular, regular, linkStyle, linkStyle, tailStyle, tailStyle), result.map { it.style })
        val malformed = "www..test/" + rest
        assertThrows(PdfRenderException::class.java) { layout(168f, listOf(PdfTextRun(malformed, regular))) }
    }

    @Test
    fun `parenthesized plain URLs keep their punctuation and styles while wrapping`() {
        val first = "(https://example.test/short-"
        val rest = "part-final#piece)"
        val width = ("Lead ".length + first.length) * 6f
        val result = layout(width, listOf(PdfTextRun("Lead ", regular), PdfTextRun(first + "part", regular),
            PdfTextRun(rest.removePrefix("part"), tailStyle)))
        assertEquals(listOf("Lead " + first, rest), lines(result))
        assertEquals("Lead " + first + rest, result.joinToString("") { it.text })
        assertEquals(tailStyle, result.last().style)
        assertTrue(result.all { it.navigation == null })

        for (invalid in listOf(first + rest.dropLast(1), (first + rest).replace("short", "bad%XZ"))) {
            assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) {
                layout(width, listOf(PdfTextRun(invalid, regular)))
            }.code)
        }
    }

    @Test
    fun reportsOverflowWithoutAQualifiedBreak() {
        val ordinary = "non-url-word-with-visible-hyphen"
        val bad = "https://example.test/firstlongpath-last"
        val ordinaryError = assertThrows(PdfRenderException::class.java) {
            layout(144f, listOf(PdfTextRun(ordinary, regular)))
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, ordinaryError.code)
        val addressError = assertThrows(PdfRenderException::class.java) {
            layout(144f, listOf(PdfTextRun(bad, regular)))
        }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, addressError.code)
        val minimumWidth = (bad.lastIndexOf('-') + 1) * 6f
        assertTrue(addressError.message.orEmpty().endsWith("required=$minimumWidth pt; available=144.0 pt"), addressError.message)
    }

    @Test
    fun `oversized addresses in columns retain the original characters and any existing hyperlink`() {
        val address = "https://example.test/abcdefghijklmnopqrstuvwxyzabcdefghij-tail"
        val linked = PdfTextNavigation(PdfLink.External(address), logicalId = "column-link")
        fun columnLayout(value: String, link: PdfTextNavigation?, shaped: Boolean = false): List<PositionedText> {
            val page = PdfPage(380f, 300f, PdfMargins(30f, 30f, 30f, 30f))
            val first = if (shaped) linkStyle.withFontFeatures(PdfFontFeatures(PdfKerning.PAIRS)) else linkStyle
            val body = PdfParagraph(listOf(PdfTextRun("Lead ", regular), PdfTextRun(value.take(32), first, link),
                PdfTextRun(value.drop(32), tailStyle, link)), format = PdfParagraphFormat(exactLineHeight = 20f))
            val sequence = PdfPageSequence(page, listOf(body), PdfFlow()).withBodyColumns(PdfBodyColumns(2, 20f))
            return DocumentLayouter.plain(PdfDocument(listOf(sequence)), measurer, PdfRenderControl()).pages.single().elements
                .filterIsInstance<PositionedText>()
        }
        for ((link, shaped) in listOf(null to false, linked to false, linked to true)) {
            val result = columnLayout(address, link, shaped)
            assertEquals(listOf("Lead") + address.chunked(25), lines(result))
            assertTrue(result.drop(1).all { it.navigation == link })
        }
        val shortPrefix = "https://example.te/#"
        val fragment = "abcdefghijklmnopqrst"
        val linkedFragment = PdfTextNavigation(PdfLink.External(shortPrefix + fragment), logicalId = "column-fragment")
        for (shaped in listOf(false, true)) {
            val result = columnLayout(shortPrefix + fragment, linkedFragment, shaped)
            assertEquals(listOf("Lead " + shortPrefix, fragment), lines(result))
            val linkedRuns = result.filter { it.navigation != null }
            assertEquals(shortPrefix + fragment, linkedRuns.joinToString("") { it.text })
            assertTrue(linkedRuns.all { it.navigation == linkedFragment })
        }
        val invalid = address.replace("abc", "ab%ZZc")
        assertThrows(PdfRenderException::class.java) { columnLayout(invalid, null) }
        assertThrows(PdfRenderException::class.java) { layout(150f, listOf(PdfTextRun(address, regular))) }
    }

    @Test
    fun `a saved borderless grid uses the same address breaks as its cells`() {
        fun measure(address: String, navigation: PdfTextNavigation? = null): List<PositionedText> {
            fun cell(run: PdfTextRun, width: Float, span: Int = 1) = PdfTableCell(
                listOf(PdfParagraph(listOf(run), format = PdfParagraphFormat(exactLineHeight = 20f))),
                columnSpan = span, preferredWidth = PdfPreferredWidth.points(width))
            val label = cell(PdfTextRun("Label", regular), 48f)
            val full = PdfTableRow(listOf(label, cell(PdfTextRun("Full", regular), 179f, span = 2)))
            val short = PdfTableRow(listOf(label, cell(PdfTextRun(address, linkStyle, navigation), 174f))).withOmittedColumns(0, 1)
            val table = PdfTable(listOf(48f, 174f, 5f), listOf(full, short), cellMargins = PdfMargins(0f, 3f, 0f, 3f),
                border = null, widthPolicy = PdfTableWidthPolicy.AUTO_FIT)
            val measured = TableLayouter.measure(table, measurer, 230f)
            assertEquals(table.columnWidths, measured.table.columnWidths)
            return measured.rowCells(1).last().pieces.flatMap { it.elements }.filterIsInstance<PositionedText>()
        }
        val ordinary = firstPart + "numbered-entry"
        assertEquals(ordinary, measure(ordinary).joinToString("") { it.text })
        val displayed = firstPart + "012345678901234567890123456789012345-end"
        val link = PdfTextNavigation(PdfLink.External(displayed), logicalId = "displayed")
        val fragments = measure(displayed, link)
        assertEquals(displayed, fragments.joinToString("") { it.text })
        assertEquals(3, fragments.size)
        assertTrue(fragments.all { it.navigation == link })
        val unrelated = PdfTextNavigation(PdfLink.External(ordinary))
        val failure = assertThrows(PdfRenderException::class.java) { measure(displayed, unrelated) }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, failure.code)
    }

    private fun layout(width: Float, runs: List<PdfTextRun>): List<PositionedText> {
        val page = PdfPage(width + 60f, 300f, PdfMargins(30f, 30f, 30f, 30f))
        val paragraph = PdfParagraph(runs, format = PdfParagraphFormat(exactLineHeight = 20f),
            semantics = PdfBlockSemantics("address"))
        val document = PdfDocument(page, listOf(paragraph), PdfFlow())
        return DocumentLayouter.plain(document, measurer, PdfRenderControl()).pages.single().elements
            .filterIsInstance<PositionedText>()
    }

    private fun lines(items: List<PositionedText>) =
        items.groupBy { it.baseline }.values.map { line -> line.joinToString("") { it.text } }
}
