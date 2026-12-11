package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfInline
import dev.nuaforma.pdf.PdfLink
import dev.nuaforma.pdf.PdfReferenceField
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativeBookmarkLinkTest {
    private fun inlines(anchor: String, runs: String, target: String = "ActualTarget"): List<PdfInline> {
        val parts = PdfFixture.parts()
        val original = "<w:r><w:rPr><w:b/></w:rPr><w:t>Hello {name}</w:t></w:r>"
        val bookmark = """<w:bookmarkStart w:id="1" w:name="$target"/><w:r><w:t>Target</w:t></w:r><w:bookmarkEnd w:id="1"/>"""
        val link = """<w:hyperlink w:anchor="$anchor">$runs</w:hyperlink>"""
        val path = "word/document.xml"
        val source = parts.getValue(path).decodeToString()
        require(source.contains(original))
        parts[path] = source.replace(original, bookmark + link).toByteArray()
        val document = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
        return (document.blocks.single() as PdfParagraph).runs
    }

    private fun read(anchor: String, runs: String, target: String = "ActualTarget"): List<PdfTextRun> =
        inlines(anchor, runs, target).filterIsInstance<PdfTextRun>()

    @Test
    fun missingOrdinaryBookmarkRetainsTheVisibleRun() {
        val runs = """<w:r><w:rPr><w:u w:val="single"/></w:rPr><w:t>Link label</w:t></w:r>"""
        val label = read("MissingBookmark", runs).last()
        assertEquals("Link label", label.text)
        assertEquals(true, label.style.underline)
        assertNull(label.navigation)
    }

    @Test
    fun caseInsensitiveExistingBookmarkUsesTheOriginalDestinationName() {
        val label = read("actualtarget", "<w:r><w:t>Link label</w:t></w:r>").last()
        assertEquals(PdfLink.Internal("ActualTarget"), label.navigation?.link)
    }

    @Test
    fun exclamationPointInBookmarkUsesTheOriginalDestinationName() {
        val label = read("target!1", "<w:r><w:t>Link label</w:t></w:r>", "Target!1").last()
        assertEquals(PdfLink.Internal("Target!1"), label.navigation?.link)
    }

    @Test
    fun malformedBookmarkReportsTheBookmarkElement() {
        val failure = assertThrows(NativeDocxReadException::class.java) {
            read("target?1", "<w:r><w:t>Link label</w:t></w:r>", "Target?1")
        }
        assertEquals("Invalid bookmark destination name", failure.message)
    }

    @Test
    fun missingBookmarkPrintsAnErrorInsteadOfItsStalePageNumber() {
        val field = """<w:fldSimple w:instr="PAGEREF MissingBookmark \h"><w:r><w:t>999</w:t></w:r></w:fldSimple>"""
        val error = read("missingbookmark", field).last()
        assertEquals("Error! Bookmark not defined.", error.text)
        assertNull(error.navigation)
    }

    @Test
    fun missingBookmarkDoesNotQualifyAFieldForAnotherTarget() {
        val field = """<w:fldSimple w:instr="PAGEREF ActualTarget \h"><w:r><w:t>1</w:t></w:r></w:fldSimple>"""
        val failure = assertThrows(NativeDocxReadException::class.java) { read("MissingBookmark", field) }
        assertEquals("An unresolved hyperlink can only contain a page reference to the same bookmark", failure.message)
    }

    @Test
    fun pageReferenceAndHyperlinkResolveTheirBookmarkCaseIndependently() {
        val field = """<w:fldSimple w:instr="PAGEREF ACTUALTARGET \h"><w:r><w:t>999</w:t></w:r></w:fldSimple>"""
        val reference = inlines("actualtarget", field).filterIsInstance<PdfReferenceField>().single()
        assertEquals("ActualTarget", reference.target)
        assertEquals(PdfLink.Internal("ActualTarget"), reference.navigation?.link)
    }

    @Test
    fun paragraphReferencesUseResolvedNumberingForAllThreeWordContexts() {
        fun fields(target: String) = listOf("r", "w", "n").joinToString("") { policy ->
            """<w:fldSimple w:instr="REF $target \$policy \h"><w:r><w:t>999</w:t></w:r></w:fldSimple>"""
        }

        fun paragraph(text: String, level: Int? = null, name: String? = null, id: Int = 1): String {
            val counters = level?.let { """<w:pPr><w:numPr><w:ilvl w:val="$it"/><w:numId w:val="1"/></w:numPr></w:pPr>""" }.orEmpty()
            val content = if (name == null) text else """<w:bookmarkStart w:id="$id" w:name="$name"/>$text<w:bookmarkEnd w:id="$id"/>"""
            return "<w:p>$counters$content</w:p>"
        }

        val source = paragraph("<w:r><w:t>Top</w:t></w:r>", 0) +
            paragraph("<w:r><w:t>Child</w:t></w:r>", 1) +
            paragraph("<w:r><w:t>Target</w:t></w:r>", 2, "Numbered") +
            paragraph(fields("Numbered"), 2) + paragraph(fields("Numbered"), 1) +
            paragraph(fields("Numbered")) +
            paragraph("<w:r><w:t>Unnumbered</w:t></w:r>", name = "Plain", id = 2) +
            paragraph(fields("Plain")) + paragraph(fields("Missing"))
        for ((patterns, expected) in listOf(
            listOf("%1.", "%2.", "%3.") to listOf("1", "1.1"),
            listOf("%1.", "%1.%2.", "%1.%2.%3.") to listOf("1.1.1", "1.1.1"),
        )) {
            val parts = PdfFixture.parts()
            val levels = patterns.mapIndexed { level, pattern ->
                """<w:lvl w:ilvl="$level"><w:start w:val="1"/><w:numFmt w:val="decimal"/><w:lvlText w:val="$pattern"/></w:lvl>"""
            }.joinToString("")
            parts["word/numbering.xml"] = """<w:numbering xmlns:w="${PdfFixture.W}">
                <w:abstractNum w:abstractNumId="0">$levels</w:abstractNum>
                <w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num></w:numbering>""".toByteArray()
            parts["word/document.xml"] = parts.getValue("word/document.xml").decodeToString()
                .replace(Regex("<w:p>.*?</w:p>")) { source }.toByteArray()
            parts["word/_rels/document.xml.rels"] = parts.getValue("word/_rels/document.xml.rels").decodeToString()
                .replace("</Relationships>", """<Relationship Id="numbering" Target="numbering.xml"
                    Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering"/></Relationships>""").toByteArray()
            parts["[Content_Types].xml"] = parts.getValue("[Content_Types].xml").decodeToString()
                .replace("</Types>", """<Override PartName="/word/numbering.xml"
                    ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml"/></Types>""").toByteArray()
            val paragraphs = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }
                .read(PdfFixture.zip(parts)).blocks.filterIsInstance<PdfParagraph>()
            fun runs(index: Int) = paragraphs[index].runs.filterIsInstance<PdfTextRun>()
            val current = if (patterns[2] == "%3.") "1" else "1.1.1"
            for ((index, relative) in expected.withIndex()) {
                assertEquals(listOf(relative, "1.1.1", current), runs(3 + index).map { it.text })
                assertEquals(List(3) { "Numbered" }, runs(3 + index).map { (it.navigation?.link as? PdfLink.Internal)?.destination })
            }
            assertEquals(listOf("1.1.1", "1.1.1", current), runs(5).map { it.text })
            assertEquals(List(3) { "0" }, runs(7).map { it.text })
            assertEquals(List(3) { "Error! Bookmark not defined." }, runs(8).map { it.text })
            assertEquals(List(3) { null }, runs(8).map { it.navigation?.link })
        }
    }

    @Test
    fun simpleAndComplexHyperlinkFieldsRetainTheirVisibleTextAndStyling() {
        val href = "https://example.org/reference#details"
        val label = """<w:r><w:rPr><w:b/></w:rPr><w:t xml:space="preserve">Link </w:t></w:r>
            <w:r><w:rPr><w:u w:val="single"/></w:rPr><w:t>label</w:t></w:r>"""
        val instruction = "HYPERLINK &quot;$href&quot; \\* MERGEFORMAT"
        fun readField(field: String): List<PdfTextRun> {
            val parts = PdfFixture.parts()
            val path = "word/document.xml"
            val source = parts.getValue(path).decodeToString()
            parts[path] = source.replace("<w:r><w:rPr><w:b/></w:rPr><w:t>Hello {name}</w:t></w:r>", field).toByteArray()
            val document = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
            return (document.blocks.single() as PdfParagraph).runs.filterIsInstance<PdfTextRun>()
        }
        fun control(type: String) = """<w:r><w:fldChar w:fldCharType="$type"/></w:r>"""
        val simple = """<w:fldSimple w:instr="$instruction">$label</w:fldSimple>"""
        val complex = control("begin") + "<w:r><w:instrText>$instruction</w:instrText></w:r>" +
            control("separate") + label + control("end")
        for (field in listOf(simple, complex)) {
            val runs = readField(field)
            assertEquals(listOf("Link ", "label"), runs.map { it.text })
            assertEquals(listOf(false, true), runs.map { it.style.underline })
            assertEquals(List(2) { PdfLink.External(href) }, runs.map { it.navigation?.link })
            assertEquals(1, runs.map { requireNotNull(it.navigation?.logicalId) }.distinct().size)
        }
        val failure = assertThrows(NativeDocxReadException::class.java) { readField(simple.replace(href, "file:///placeholder.docx")) }
        assertEquals("Unsupported hyperlink scheme; use HTTP, HTTPS, mailto or tel", failure.message)
    }
}
