package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import org.apache.pdfbox.Loader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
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

    @Test
    fun `equivalent continuous sections keep inherited footers and paginate ordinary tables`() {
        val support = NativeWordFeatureSupport(temporary)
        val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        fun source(sections: Boolean): ByteArray {
            val parts = PdfFixture.parts()
            parts["word/styles.xml"] = parts.getValue("word/styles.xml").decodeToString()
                .replace("DejaVu Sans", "Liberation Sans").toByteArray()
            val type = """<Override PartName="/word/footer1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/>"""
            parts["[Content_Types].xml"] = parts.getValue("[Content_Types].xml").decodeToString()
                .replace("</Types>", "$type</Types>").toByteArray()
            val relationship = """<Relationship Id="f1" Type="$rel/footer" Target="footer1.xml"/>"""
            parts["word/_rels/document.xml.rels"] = parts.getValue("word/_rels/document.xml.rels").decodeToString()
                .replace("</Relationships>", "$relationship</Relationships>").toByteArray()
            parts["word/footer1.xml"] = """<w:ftr xmlns:w="${PdfFixture.W}">${paragraph("FOOTER")}</w:ftr>""".toByteArray()
            val opening = section(1, 1200, 1200, true)
            val closing = if (sections) opening.replace("""<w:footerReference w:type="default" r:id="f1"/>""", "") else opening
            val rows = (1..55).joinToString("") { i ->
                """<w:tr><w:tc><w:tcPr><w:tcW w:w="4400" w:type="dxa"/></w:tcPr>${paragraph("ROW$i")}</w:tc></w:tr>"""
            }
            val margins = listOf("top", "left", "bottom", "right").joinToString("") {
                """<w:$it w:w="108" w:type="dxa"/>"""
            }
            val table = """<w:tbl><w:tblPr><w:tblW w:w="4400" w:type="dxa"/><w:tblLayout w:type="fixed"/>
                <w:tblCellMar>$margins</w:tblCellMar></w:tblPr><w:tblGrid><w:gridCol w:w="4400"/></w:tblGrid>$rows</w:tbl>"""
            val marker = if (sections) paragraph("", opening) else ""
            parts["word/document.xml"] = """<w:document xmlns:w="${PdfFixture.W}" xmlns:r="$rel"><w:body>
                ${paragraph("OPENING")}$marker$table${paragraph("ENDING")}$closing</w:body></w:document>""".toByteArray()
            return PdfFixture.zip(parts)
        }
        for (profile in listOf("standard", "pdfa-3b")) {
            fun pages(sections: Boolean) = Loader.loadPDF(support.generate(source(sections), profile)).use { pdf ->
                assertTrue(pdf.numberOfPages > 1)
                (1..pdf.numberOfPages).map { page ->
                    org.apache.pdfbox.text.PDFTextStripper().apply { startPage = page; endPage = page }.getText(pdf)
                        .also { assertTrue(it.contains("FOOTER")) }
                }
            }
            assertEquals(pages(false), pages(true))
        }
    }

    @Test
    fun `continuous rotation starts a new physical page on the same paper`() {
        val support = NativeWordFeatureSupport(temporary)
        val markers = Regex("PORTRAIT|LANDSCAPE|RETURN")
        for ((width, height) in listOf(11906 to 16838, 12240 to 15840)) {
            for (profile in listOf("standard", "pdfa-3b")) {
                fun generated(transition: String) = Loader.loadPDF(
                    support.generate(rotatingSource(width, height, transition), profile),
                ).use { pdf ->
                    assertEquals(3, pdf.numberOfPages)
                    val pageSizes = pdf.pages.map { page -> page.mediaBox.width to page.mediaBox.height }
                    val positions = (0 until pdf.numberOfPages).map { index ->
                        val stripper = org.apache.pdfbox.text.PDFTextStripper().apply { startPage = index + 1; endPage = index + 1 }
                        markers.findAll(stripper.getText(pdf)).map { it.value }.toSet()
                    }
                    pageSizes to positions
                }

                val expected = generated("nextPage")
                val actual = generated("continuous")
                assertEquals(expected, actual)
                assertEquals(listOf(width / 20f to height / 20f, height / 20f to width / 20f,
                    width / 20f to height / 20f), actual.first)
                assertEquals(listOf(setOf("PORTRAIT"), setOf("LANDSCAPE"), setOf("RETURN")), actual.second)
            }
        }
    }

    private fun rotatingSource(width: Int, height: Int, transition: String): ByteArray {
        val parts = PdfFixture.parts()
        parts["word/styles.xml"] = parts.getValue("word/styles.xml").decodeToString()
            .replace("DejaVu Sans", "Liberation Sans").toByteArray()
        fun geometry(w: Int, h: Int, start: String, orientation: String) = """
            <w:sectPr><w:type w:val="$start"/><w:pgSz w:w="$w" w:h="$h" w:orient="$orientation"/>
            <w:pgMar w:top="1200" w:right="1200" w:bottom="1200" w:left="1200" w:header="400" w:footer="400"/></w:sectPr>
        """.trimIndent()
        parts["word/document.xml"] = """
            <w:document xmlns:w="${PdfFixture.W}"><w:body>
            ${paragraph("PORTRAIT", geometry(width, height, "nextPage", "portrait"))}
            ${paragraph("LANDSCAPE", geometry(height, width, transition, "landscape"))}
            ${paragraph("RETURN")}${geometry(width, height, transition, "portrait")}
            </w:body></w:document>
        """.trimIndent().toByteArray()
        return PdfFixture.zip(parts)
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
