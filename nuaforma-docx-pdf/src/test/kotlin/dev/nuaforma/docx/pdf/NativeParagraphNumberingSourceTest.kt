package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.*
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class NativeParagraphNumberingSourceTest {
    @TempDir lateinit var temporary: Path
    private val sourcePath = "/word-numbering-style/inherited-without-effects/a4/source.docx"
    private val disabledHeading = "/word-numbering-style/heading-direct-zero/a4/source.docx"

    @Test
    fun `hidden empty marks consume numbers and keep outlines without printing a line`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes(disabledHeading))
        val part = "word/document.xml"
        val original = parts.getValue(part).decodeToString()
        val numbering = """<w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr>"""
        fun paragraph(text: String = "", mark: String = "", numbered: Boolean = true): String {
            val listProperties = if (numbered) numbering + """<w:outlineLvl w:val="0"/>""" else ""
            val content = if (text.isEmpty()) "" else """<w:r><w:t>$text</w:t></w:r>"""
            return """<w:p><w:pPr>$listProperties<w:spacing w:line="320" w:lineRule="exact"/>$mark</w:pPr>$content</w:p>"""
        }
        fun render(middle: String) = Loader.loadPDF(support.generate(PdfFixture.zip(parts + (part to (
            original.substringBefore("<w:body>") + "<w:body>" + paragraph("First heading") + middle +
                paragraph("Following heading") + "<w:sectPr>" + original.substringAfter("<w:sectPr>")).toByteArray())), "pdfa-3b"))
        val hidden = "<w:rPr><w:vanish/></w:rPr>"
        val shown = """<w:rPr><w:vanish w:val="0"/></w:rPr>"""
        val pattern = Regex("Following *heading")
        val stripper = PDFTextStripper()
        for (nextBlank in listOf("", paragraph(numbered = false))) {
            render(nextBlank).use { control ->
                render(paragraph(mark = hidden, numbered = false) + nextBlank).use { hiddenBlank ->
                    assertEquals(stripper.getText(control), stripper.getText(hiddenBlank))
                    assertEquals(support.positions(control, pattern), support.positions(hiddenBlank, pattern))
                }
                render(paragraph(mark = hidden) + paragraph(mark = hidden) + nextBlank).use { hiddenHeadings ->
                    val text = stripper.getText(hiddenHeadings)
                    assertTrue(Regex("4\\.\\s+Following").containsMatchIn(text), text)
                    assertFalse(text.contains("2.") || text.contains("3."), text)
                    assertEquals(support.positions(control, pattern), support.positions(hiddenHeadings, pattern))
                    assertEquals(listOf("1. First heading", "2.", "3.", "4. Following heading"),
                        hiddenHeadings.documentCatalog.documentOutline.children().map { it.title })
                }
            }
        }
        render(paragraph(mark = shown) + paragraph("Visible text", hidden)).use { visible ->
            val text = stripper.getText(visible)
            assertTrue(text.contains("2.") && text.contains("Visible text"), text)
        }
    }

    @Test
    fun disabledDirectNumberingIgnoresAnInactiveListLevel() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes(disabledHeading)).toMutableMap()
        val body = parts.getValue("word/document.xml").decodeToString()
        val original = """<w:numPr><w:ilvl w:val="0"/></w:numPr>"""
        val disabled = """<w:numId w:val="0"/>"""
        fun source(level: String): ByteArray {
            val changed = body.replaceFirst(original, "<w:numPr>$level$disabled</w:numPr>")
            assertNotEquals(body, changed)
            parts["word/document.xml"] = changed.toByteArray()
            return PdfFixture.zip(parts)
        }
        for (profile in listOf("standard", "pdfa-3b")) {
            fun render(bytes: ByteArray) = Loader.loadPDF(support.generate(bytes, profile)).use { pdf ->
                PDFTextStripper().getText(pdf) to support.positions(pdf, Regex("N[0-9]{2}"))
            }
            val control = render(source(""))
            assertEquals(3, control.second.size)
            assertEquals(control, render(source("""<w:ilvl w:val="12"/>""")))
        }
        val source = source("""<w:ilvl w:val="12"/>""")
        val cleaned = ByteArrayOutputStream()
        val report = support.provider.cleanTemplate(source.inputStream(), cleaned,
            GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT)))
        assertTrue(report.changes.isEmpty())
        assertArrayEquals(PdfFixture.unzip(source).getValue("word/document.xml"),
            PdfFixture.unzip(cleaned.toByteArray()).getValue("word/document.xml"))
    }

    @Test
    fun activeOrUnboundedLevelsStillRejectAtTheirOriginalLocation() {
        val support = NativeWordFeatureSupport(temporary)
        val source = """<w:numPr><w:ilvl w:val="0"/></w:numPr>"""
        for ((number, level) in listOf(1 to 12, 0 to 1_000_001)) {
            support.rejectChanged(disabledHeading, "word/document.xml", "ilvl") {
                it.replaceFirst(source, """<w:numPr><w:ilvl w:val="$level"/><w:numId w:val="$number"/></w:numPr>""")
            }
        }
    }

    @Test
    fun `invalid original numbering cannot disappear through binding when no effects cache exists`() {
        val support = NativeWordFeatureSupport(temporary)
        for ((before, after, element) in listOf(
            Triple("<w:numPr><w:ilvl w:val=\"1\"/>", "<w:numPr unexpected=\"1\"><w:ilvl w:val=\"1\"/>", "numPr"),
            Triple("<w:ilvl w:val=\"1\"/>", "<w:ilvl w:val=\"1\" unexpected=\"1\"/>", "ilvl"),
            Triple("<w:ilvl w:val=\"1\"/>", "<w:ilvl w:val=\"1\"/><w:ilvl w:val=\"2\"/>", "ilvl"),
            Triple("<w:ilvl w:val=\"1\"/>", "<w:ilvl w:val=\"1\">{hidden</w:ilvl>", "ilvl"),
            Triple("<w:numId w:val=\"1\"/>", "<w:numId w:val=\"1e3\"/>", "numId"))) {
            support.rejectChanged(sourcePath, "word/styles.xml", element) { it.replaceFirst(before, after) }
        }
    }

    @Test
    fun `cleanup removes an invalid property attribute while retaining valid inherited numbering`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes(sourcePath)).toMutableMap()
        val original = parts.getValue("word/styles.xml").decodeToString()
        val changed = original.replaceFirst("<w:numPr><w:ilvl w:val=\"1\"/>", "<w:numPr unexpected=\"1\"><w:ilvl w:val=\"1\"/>")
        assertNotEquals(original, changed)
        parts["word/styles.xml"] = changed.toByteArray()
        val context = GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT))
        val output = ByteArrayOutputStream()
        val report = support.provider.cleanTemplate(PdfFixture.zip(parts).inputStream(), output, context)
        assertEquals(1, report.changes.size)
        assertEquals(TemplateCleanupAction.REMOVE_ATTRIBUTE, report.changes.single().action)
        assertEquals("word/styles.xml", report.changes.single().part)
        val cleaned = PdfFixture.unzip(output.toByteArray())
        val root = ConversionXml(context).readPart(cleaned.getValue("word/styles.xml"), "word/styles.xml")
        val properties = root.descendants().single { it.name.localPart == "numPr" && it.elements().any { child -> child.name.localPart == "ilvl" } }
        assertTrue(properties.attributes.isEmpty())
        val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        assertEquals("1", properties.elements().single { it.name.localPart == "ilvl" }.attribute(word, "val"))
        assertEquals("1", properties.elements().single { it.name.localPart == "numId" }.attribute(word, "val"))
        for ((part, bytes) in parts) if (part != "word/styles.xml") assertArrayEquals(bytes, cleaned[part], part)
        assertTrue(support.generate(output.toByteArray(), "standard").isNotEmpty())
    }

    @Test
    fun `nested marker text in a formatting property is a source error rather than an expression`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes(sourcePath)).toMutableMap()
        parts["word/styles.xml"] = parts.getValue("word/styles.xml").decodeToString()
            .replaceFirst("<w:ilvl w:val=\"1\"/>", "<w:ilvl w:val=\"1\"><w:t>{hidden</w:t></w:ilvl>").toByteArray()
        val output = ByteArrayOutputStream()
        val failure = assertThrows(GenerationException::class.java) { support.generate(PdfFixture.zip(parts), "standard", output) }
        assertEquals(0, output.size())
        assertEquals(DiagnosticCodes.UNSUPPORTED_INPUT, failure.diagnostics.single().code)
        assertEquals("word/styles.xml", failure.diagnostics.single().part)
        assertTrue(failure.diagnostics.single().sourceContext?.path.orEmpty().endsWith("ilvl[1]"))
    }
}
