package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import org.apache.pdfbox.Loader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class NativeContinuousSectionTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `continuous tail keeps its narrower body and the current page footer`() {
        val support = NativeWordFeatureSupport(temporary)
        val markers = Regex("FIRSTBODY|TAILBODY|FIRSTFOOTER|TAILFOOTER")
        for (profile in listOf("standard", "pdfa-3b")) {
            fun positions(continuous: Boolean) = Loader.loadPDF(support.generate(source(continuous), profile)).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                support.positions(pdf, markers)
            }
            val expected = positions(continuous = false)
            val actual = positions(continuous = true)
            assertEquals(setOf("FIRSTBODY", "TAILBODY", "FIRSTFOOTER"), actual.keys)
            assertEquals(expected, actual)
            assertEquals(14f, actual.getValue("TAILBODY").x - actual.getValue("FIRSTBODY").x, .1f)
            assertEquals(30f, actual.getValue("TAILBODY").y - actual.getValue("FIRSTBODY").y, .1f)
        }
    }

    @Test
    fun `a continued section requiring a second page publishes no output`() {
        val output = ByteArrayOutputStream()
        assertThrows(GenerationException::class.java) {
            NativeWordFeatureSupport(temporary).generate(source(continuous = true, extra = 60), "standard", output)
        }
        assertEquals(0, output.size())
    }

    private fun source(continuous: Boolean, extra: Int = 0): ByteArray {
        val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val parts = PdfFixture.parts()
        parts["word/styles.xml"] = parts.getValue("word/styles.xml").decodeToString()
            .replace("DejaVu Sans", "Liberation Sans").toByteArray()
        fun append(part: String, closing: String, child: String) {
            parts[part] = parts.getValue(part).decodeToString().replace(closing, child + closing).toByteArray()
        }
        for ((index, text) in listOf("FIRSTFOOTER", "TAILFOOTER").withIndex()) {
            val id = index + 1
            append("[Content_Types].xml", "</Types>", """<Override PartName="/word/footer$id.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/>""")
            append("word/_rels/document.xml.rels", "</Relationships>", """<Relationship Id="f$id" Type="$rel/footer" Target="footer$id.xml"/>""")
            parts["word/footer$id.xml"] = """<w:ftr xmlns:w="${PdfFixture.W}">${paragraph(text)}</w:ftr>""".toByteArray()
        }

        val first = section(1, 1200, 1200, false)
        val tail = section(2, 1480, 1440, true)
        val marker = if (continuous) first else ""
        val inset = if (continuous) "" else """<w:ind w:left="280"/>"""
        val finalSection = if (continuous) tail else first
        val tabLine = """<w:p><w:r><w:tab/><w:t>&#160;</w:t><w:tab/></w:r></w:p>"""
        parts["word/document.xml"] = ("""<w:document xmlns:w="${PdfFixture.W}" xmlns:r="$rel"><w:body>""" +
            paragraph("FIRSTBODY") + paragraph("", marker) + paragraph("TAILBODY", inset) +
            tabLine + paragraph("FILLER").repeat(extra) + finalSection + "</w:body></w:document>").toByteArray()
        return PdfFixture.zip(parts)
    }

    private fun paragraph(text: String, properties: String = ""): String {
        val run = if (text.isEmpty()) "" else "<w:r><w:t>$text</w:t></w:r>"
        return """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="300" w:lineRule="exact"/>$properties</w:pPr>$run</w:p>"""
    }

    private fun section(footer: Int, left: Int, bottom: Int, continuous: Boolean): String {
        val type = if (continuous) """<w:type w:val="continuous"/>""" else ""
        return """<w:sectPr><w:footerReference w:type="default" r:id="f$footer"/>$type<w:pgSz w:w="12240" w:h="15840"/><w:pgMar w:top="1200" w:right="1200" w:bottom="$bottom" w:left="$left" w:header="400" w:footer="400"/></w:sectPr>"""
    }
}
