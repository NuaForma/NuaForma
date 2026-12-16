package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfLink
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativeExternalHyperlinkFragmentTest {
    private fun read(address: String, fragment: String?, targetFrame: String = "", empty: Boolean = false,
                     includeTarget: Boolean = true): PdfTextRun {
        val parts = PdfFixture.parts()
        val relationships = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val relPart = "word/_rels/document.xml.rels"
        val link = """<Relationship Id="weblink" Type="$relationships/hyperlink" Target="$address" TargetMode="External"/>"""
        parts[relPart] = parts.getValue(relPart).decodeToString().replace("</Relationships>", "$link</Relationships>").toByteArray()
        val documentPart = "word/document.xml"
        val run = "<w:r><w:rPr><w:b/></w:rPr><w:t>Hello {name}</w:t></w:r>"
        val anchor = fragment?.let { """ w:anchor="$it"""" }.orEmpty()
        val identifier = if (includeTarget) """ r:id="weblink"""" else ""
        val markup = """<w:hyperlink xmlns:r="$relationships"$identifier$anchor$targetFrame>${if (empty) "" else run}</w:hyperlink>"""
        val replacement = if (empty) markup + run else markup
        parts[documentPart] = parts.getValue(documentPart).decodeToString().replace(run, replacement).toByteArray()
        val document = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
        return (document.blocks.single() as PdfParagraph).runs.filterIsInstance<PdfTextRun>().single()
    }

    @Test
    fun `a saved empty external link contributes no printable run`() {
        val label = read("https://example.test/report", null, empty = true)
        assertEquals("Hello {name}", label.text)
        assertEquals(null, label.navigation)
        assertThrows(NativeDocxReadException::class.java) { read("file:///local", null, empty = true) }
        assertThrows(NativeDocxReadException::class.java) { read("https://example.test/report", "chapter", empty = true) }
        assertThrows(NativeDocxReadException::class.java) {
            read("https://example.test/report", null, """ w:tgtFrame="_blank"""", empty = true)
        }
    }

    @Test
    fun `a targetless Word wrapper keeps its printable text without creating a link`() {
        val label = read("https://example.test/report", null, includeTarget = false)
        assertEquals("Hello {name}", label.text)
        assertEquals(null, label.navigation)
        assertThrows(NativeDocxReadException::class.java) {
            read("https://example.test/report", null, includeTarget = false, targetFrame = """ w:tgtFrame="_blank"""")
        }
    }

    @Test
    fun wordExternalFragmentsRemainPartOfTheExternalDestination() {
        val address = "https://example.test/report?x=1"
        for ((fragment, suffix) in listOf("chapter" to "#chapter", "a%20b" to "#a%20b", "café noir" to "#caf%C3%A9%20noir",
            "a#b" to "#a%23b", "a/b?c=d&amp;e" to "#a/b?c=d&e", "" to "")) {
            val label = read(address, fragment)
            assertEquals("Hello {name}", label.text)
            assertEquals(PdfLink.External(address + suffix), label.navigation?.link)
        }
        assertEquals(PdfLink.External("$address#saved"), read("$address#saved", "other").navigation?.link)
        assertEquals(PdfLink.External("mailto:example@example.test#chapter"),
            read("mailto:example@example.test", "chapter").navigation?.link)
    }

    @Test
    fun malformedOrUnboundedFragmentsKeepTheExistingUriRestrictions() {
        val address = "https://example.test/report"
        for ((base, fragment) in listOf(address to "&#xA;", address to "a".repeat(2_050),
            "file:///local" to "chapter", "https://user:pass@example.test/" to "chapter")) {
            assertThrows(NativeDocxReadException::class.java) { read(base, fragment) }
        }
    }

    @Test
    fun `standard web target frames retain the same link and do not change scheme rules`() {
        val address = "https://example.test/report"
        for (frame in listOf("_blank", "_self")) {
            val declaration = """ w:tgtFrame="$frame""""
            val linked = read(address, "chapter", declaration)
            assertEquals(PdfLink.External("$address#chapter"), linked.navigation?.link)
            assertThrows(NativeDocxReadException::class.java) { read("mailto:example@example.test", "chapter", declaration) }
            assertThrows(NativeDocxReadException::class.java) { read("file:///local", "chapter", declaration) }
        }
        for (frame in listOf("", "custom", "_blank&#xA;", "_blank".repeat(60))) {
            val error = assertThrows(NativeDocxReadException::class.java) {
                read(address, "chapter", """ w:tgtFrame="$frame"""")
            }
            assertEquals("Unsupported hyperlink target frame", error.message)
        }
    }

}
