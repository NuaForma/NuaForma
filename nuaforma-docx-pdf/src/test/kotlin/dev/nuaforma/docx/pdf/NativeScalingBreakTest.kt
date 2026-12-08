package dev.nuaforma.docx.pdf

import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class NativeScalingBreakTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `malformed scale and unsupported break controls reject their original source without PDF output`() {
        val support = NativeWordFeatureSupport(temporary)
        for (bad in listOf("0", "601", "-80", "80.5", "invalid"))
            support.rejectChanged("/scaling-breaks/scaling/a4/source.docx", "word/document.xml", "w") {
                it.replaceFirst("w:val=\"50\"", "w:val=\"$bad\"")
            }
        for (bad in listOf("<w:w w:val=\"50\"/><w:w w:val=\"80\"/>", "<w:w val=\"50\"/>", "<w:w w:val=\"50\">text</w:w>"))
            support.rejectChanged("/scaling-breaks/scaling/a4/source.docx", "word/document.xml", "w") {
                it.replaceFirst("<w:w w:val=\"50\"/>", bad)
            }
        for (bad in listOf("w:type=\"invalid\"", "type=\"page\"", "w:type=\"page\" w:clear=\"all\"",
            "w:type=\"column\" w:clear=\"all\""))
            support.rejectChanged("/scaling-breaks/middle/a4/source.docx", "word/document.xml", "br") {
                it.replaceFirst("w:type=\"page\"", bad)
            }
        support.rejectChanged("/scaling-breaks/middle/a4/source.docx", "word/document.xml", "br") {
            it.replaceFirst("<w:pPr>", "<w:pPr><w:keepNext/>")
        }
    }

    @Test
    fun `saved page and column breaks do not split an ordinary fixed table cell`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes("/scaling-breaks/middle/a4/source.docx")).toMutableMap()
        val path = "word/document.xml"
        val margins = listOf("top", "left", "bottom", "right").joinToString("") { edge ->
            """<w:$edge w:w="80" w:type="dxa"/>"""
        }
        val table = """<w:tbl><w:tblPr><w:tblW w:w="7200" w:type="dxa"/><w:tblLayout w:type="fixed"/><w:tblCellMar>$margins</w:tblCellMar></w:tblPr><w:tblGrid><w:gridCol w:w="7200"/></w:tblGrid><w:tr><w:tc><w:tcPr><w:tcW w:w="7200" w:type="dxa"/></w:tcPr>"""
        val cell = parts.getValue(path).decodeToString().replaceFirst("<w:body>", "<w:body>$table")
            .replaceFirst("<w:sectPr>", "</w:tc></w:tr></w:tbl><w:sectPr>")
        val pageBreak = """<w:br w:type="page"/>"""
        fun render(source: String): ByteArray {
            parts[path] = source.toByteArray()
            val bytes = ByteArrayOutputStream()
            support.generate(PdfFixture.zip(parts), "standard", bytes)
            return bytes.toByteArray()
        }
        Loader.loadPDF(render(cell.replace(pageBreak, ""))).use { control ->
            assertEquals(1, control.numberOfPages)
            val expected = PDFRenderer(control).renderImageWithDPI(0, 96f)
            for (type in listOf("page", "column")) {
                val marked = cell.replace(pageBreak, """<w:br w:type="$type"/>""")
                Loader.loadPDF(render(marked)).use { actual ->
                    assertEquals(1, actual.numberOfPages)
                    assertImagesMatch(expected, PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                        pixelTolerance = 0.0
                        allowedDifferentPixelsPercent = 0.0
                        threshold = 1
                    }
                }
            }
        }
    }

    @Test
    fun `a standalone page break ends paragraph keep rules at the explicit boundary`() {
        val support = NativeWordFeatureSupport(temporary)
        for (paper in listOf("a4", "letter")) {
            val parts = PdfFixture.unzip(support.bytes("/note-separator-formatting/control/$paper/source.docx")).toMutableMap()
            val path = "word/document.xml"
            val source = parts.getValue(path).decodeToString()
            val prefix = source.substringBefore("<w:body>") + "<w:body>"
            val suffix = "<w:sectPr" + source.substringAfter("<w:sectPr")
            fun paragraph(text: String, keeps: String = "") =
                """<w:p><w:pPr><w:spacing w:line="320" w:lineRule="exact"/>$keeps</w:pPr><w:r><w:t>$text</w:t></w:r></w:p>"""
            fun render(previous: String, boundary: String): ByteArray {
                val pageBreak = """<w:p><w:pPr><w:spacing w:line="320" w:lineRule="exact"/>$boundary</w:pPr><w:r><w:br w:type="page"/></w:r></w:p>"""
                val body = paragraph("PREVIOUS", previous) + pageBreak + paragraph("FOLLOWING") + paragraph("FINAL")
                parts[path] = (prefix + body + suffix).toByteArray()
                return support.generate(PdfFixture.zip(parts), "standard")
            }
            Loader.loadPDF(render("", "")).use { expected ->
                assertEquals(2, expected.numberOfPages)
                val positions = support.positions(expected, Regex("PREVIOUS|FOLLOWING|FINAL"))
                for (previous in listOf("", "<w:keepNext/>")) for (boundary in listOf("<w:keepNext/>", "<w:keepLines/>", "<w:keepLines/><w:keepNext/>")) {
                    Loader.loadPDF(render(previous, boundary)).use { actual ->
                        assertEquals(2, actual.numberOfPages)
                        assertEquals(positions, support.positions(actual, Regex("PREVIOUS|FOLLOWING|FINAL")))
                    }
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `explicit breaks and scaled text retain Word page content`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        val pattern = Regex("[HKCDWSMBERQP][0-9]{2}_(?:START|END|LEFT|BEGIN|INHERITED|RESET|BEFORE|AFTER|NEXT|FIRST|SECOND)")
        for (variant in listOf("scaling", "middle", "start", "end", "consecutive", "empty", "decorated")) {
            val resource = "/scaling-breaks/$variant/$paper/"
            val count = when (variant) { "scaling" -> 26; "middle" -> 3; "empty" -> 1; else -> 2 }
            val pages = when (variant) { "scaling" -> 1; "consecutive" -> 3; else -> 2 }
            val profiles = if (paper == "a4") listOf("standard", "pdfa-1b", "pdfa-2b", "pdfa-3b") else listOf("standard")
            support.verify(resource, profiles, pattern, count, pageCount = pages,
                horizontalTolerance = if (variant == "scaling") .35f else .21f)
        }
    }

}
