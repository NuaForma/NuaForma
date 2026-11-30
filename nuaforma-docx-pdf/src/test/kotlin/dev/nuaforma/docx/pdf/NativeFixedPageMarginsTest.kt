package dev.nuaforma.docx.pdf

import org.apache.pdfbox.Loader
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class NativeFixedPageMarginsTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `signed top and bottom margins preserve the Word body bounds independently of bands`() {
        val support = NativeWordFeatureSupport(temporary)
        for (paper in listOf("a4", "letter")) for (edge in listOf("header", "footer")) {
            fun render(fixed: Boolean) = Loader.loadPDF(support.generate(template(support, paper, edge, fixed), "standard"))
            render(true).use { fixed -> render(false).use { reserved ->
                assertEquals(2, fixed.numberOfPages)
                assertEquals(2, reserved.numberOfPages)
                val labels = Regex("(?:BODY|HEADER|FOOTER)_[0-9]+")
                val at = support.positions(fixed, labels)
                val usual = support.positions(reserved, labels)
                val expected = if (paper == "a4") 40 else 37
                assertEquals(expected, at.keys.count { it.startsWith("1:BODY_") })
                assertEquals(expected - 2, usual.keys.count { it.startsWith("1:BODY_") })
                if (edge == "header") {
                    assertEquals(36.5f, usual.getValue("1:BODY_01").y - at.getValue("1:BODY_01").y, .05f)
                    assertEquals(usual.getValue("1:HEADER_3"), at.getValue("1:HEADER_3"))
                } else {
                    assertEquals(usual.getValue("1:BODY_01"), at.getValue("1:BODY_01"))
                    assertEquals(usual.getValue("1:FOOTER_1"), at.getValue("1:FOOTER_1"))
                }
            } }
        }
    }

    private fun template(support: NativeWordFeatureSupport, paper: String, edge: String, fixed: Boolean): ByteArray {
        val parts = PdfFixture.unzip(support.bytes("/soft-line-breaks/table-bands/$paper/source.docx")).toMutableMap()
        val document = parts.getValue("word/document.xml").decodeToString()
        val body = (1..41).joinToString("") { paragraph("BODY_" + it.toString().padStart(2, '0')) }
        val margin = if (fixed) -760 else 760
        val top = if (edge == "header") margin else 1440
        val bottom = if (edge == "footer") margin else 1440
        val section = "<w:sectPr" + document.substringAfterLast("<w:sectPr")
        val margins = """<w:pgMar w:top="$top" w:bottom="$bottom" w:left="1440" w:right="1440" w:header="410" w:footer="410" w:gutter="0"/>"""
        parts["word/document.xml"] = (document.substringBefore("<w:body>") + "<w:body>" + body +
            section.replaceFirst(Regex("<w:pgMar\\b.*?/>", RegexOption.DOT_MATCHES_ALL), margins)).toByteArray()
        for ((band, root) in listOf("header" to "hdr", "footer" to "ftr")) {
            val part = "word/${band}1.xml"
            val original = parts.getValue(part).decodeToString()
            val opening = requireNotNull(Regex("(?s).*?<w:$root\\b[^>]*>").find(original)).value
            val contents = (1..if (band == edge) 3 else 1).joinToString("") { paragraph(band.uppercase() + "_$it") }
            parts[part] = (opening + contents + "</w:$root>").toByteArray()
        }
        return PdfFixture.zip(parts)
    }

    private fun paragraph(label: String): String =
        """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="360" w:lineRule="exact"/></w:pPr>""" +
            """<w:r><w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"/><w:sz w:val="22"/></w:rPr>""" +
            """<w:t>$label</w:t></w:r></w:p>"""
}
