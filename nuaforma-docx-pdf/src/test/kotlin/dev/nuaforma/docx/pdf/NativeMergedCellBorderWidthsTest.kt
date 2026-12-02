package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path

class NativeMergedCellBorderWidthsTest {
    @TempDir lateinit var temporary: Path

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `fixed and automatic merged cells retain their shared border widths and positions`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        fun pdf(layout: String, absentBottom: Boolean) = Loader.loadPDF(support.generate(
            source(support, paper, layout, absentBottom), "standard"))
        for (absentBottom in listOf(false, true)) {
            pdf("fixed", absentBottom).use { fixed ->
                pdf("autofit", absentBottom).use { automatic ->
                    val pattern = Regex("ABOVE_TABLE|AFTER_TABLE|R1_(?:WIDE|LAST)|R2_(?:LEFT|MID|RIGHT)|R3_(?:FIRST|WIDE)")
                    assertEquals(1, automatic.numberOfPages)
                    val markers = support.positions(automatic, pattern)
                    val expected = support.positions(fixed, pattern)
                    assertEquals(9, markers.size)
                    assertEquals(expected, markers)
                    assertEquals(84f, markers.getValue("R2_MID").x - markers.getValue("R2_LEFT").x, .01f)
                    assertEquals(168f, markers.getValue("R1_LAST").x - markers.getValue("R1_WIDE").x, .01f)
                    assertImagesMatch(PDFRenderer(fixed).renderImageWithDPI(0, 144f),
                        PDFRenderer(automatic).renderImageWithDPI(0, 144f)) {
                        pixelTolerance = 0.0
                        allowedDifferentPixelsPercent = 0.0
                        threshold = 1
                    }
                }
            }
        }
    }

    @Test
    fun `conflicting saved automatic widths and mixed colors reject before publishing output`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val fixture = PdfFixture.unzip(source(support, "a4", "autofit", false))
        for (update in listOf<(String) -> String>(
            { it.replaceFirst("""w:type="dxa" w:w="3360"""", """w:type="dxa" w:w="3440"""") },
            { it.replaceFirst("""w:color="000000"""", """w:color="FF0000"""") },
            { it.replace("R2_LEFT", "R2_LEFTVWWWWWWWWWWWWWWWWWWW") },
        )) {
            val output = java.io.ByteArrayOutputStream()
            val modified = fixture.getValue(part).decodeToString().let(update)
            assertNotEquals(fixture.getValue(part).decodeToString(), modified)
            val request = PdfFixture.zip(fixture + (part to modified.toByteArray()))
            val failure = assertThrows(GenerationException::class.java) { support.generate(request, "standard", output) }
            assertEquals(0, output.size())
            assertTrue(failure.diagnostics.isNotEmpty())
        }
    }

    @ParameterizedTest
    @ValueSource(ints = [14, 15])
    fun `darker equal-width edges win on both grid segments below a horizontal merge`(compatibilityMode: Int) {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val parts = PdfFixture.unzip(source(support, "a4", "fixed", false, compatibilityMode))
        val uniform = parts.getValue(part).decodeToString()
            .replace("""w:sz="8"""", """w:sz="4"""").replace("""w:sz="12"""", """w:sz="4"""")
        fun edge(side: String) = """<w:$side w:val="single" w:sz="4" w:color="000000"/>"""
        fun gray(edge: String) = edge.replace("000000", "BFBFBF")
        fun paint(document: String) = Loader.loadPDF(support.generate(
            PdfFixture.zip(parts + (part to document.toByteArray())), "standard",
        )).use { PDFRenderer(it).renderImageWithDPI(0, 144f) }

        val tableEdges = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") { edge(it) }
        for (useDefaults in listOf(false, true)) {
            val base = if (useDefaults) uniform.replaceFirst("<w:tblLayout", "<w:tblBorders>$tableEdges</w:tblBorders><w:tblLayout") else uniform
            val (firstRow, followingRows) = base.split("</w:tr>", limit = 2)
            val (firstCell, followingCells) = followingRows.split("</w:tc>", limit = 2)
            val (secondCell, rest) = followingCells.split("</w:tc>", limit = 2)
            val top = edge("top")
            val bottom = edge("bottom")
            val cellBottom = firstRow.lastIndexOf(bottom, firstRow.indexOf("</w:tc>"))
            val grayBottom = firstRow.replaceRange(cellBottom, cellBottom + bottom.length, gray(bottom))
            val expected = paint(base)
            val variants = listOf(
                grayBottom + "</w:tr>" + firstCell.replaceFirst(top, if (useDefaults) "" else top) + "</w:tc>" + followingCells,
                firstRow + "</w:tr>" + firstCell.replaceFirst(top, gray(top)) + "</w:tc>" +
                    secondCell.replaceFirst(top, gray(top)) + "</w:tc>" + rest,
            )
            for (document in variants) {
                assertNotEquals(base, document)
                assertImagesMatch(expected, paint(document)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
    }

    private fun source(
        support: NativeWordFeatureSupport, paper: String, layout: String, absentBottom: Boolean, compatibilityMode: Int = 15,
    ): ByteArray {
        val parts = PdfFixture.unzip(support.bytes("/passive-office-package/$paper/source.docx")).toMutableMap()
        val part = "word/document.xml"
        val original = parts.getValue(part).decodeToString()
        fun line(text: String) = """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="auto"/></w:pPr>
            <w:r><w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"/><w:sz w:val="22"/></w:rPr><w:t>$text</w:t></w:r></w:p>"""
        fun edge(side: String, eighths: Int) = if (eighths == 0) """<w:$side w:val="nil"/>"""
            else """<w:$side w:val="single" w:sz="$eighths" w:color="000000"/>"""
        fun cell(marker: String, span: Int = 1, left: Int = 4, top: Int = 4, bottom: Int = 4, right: Int = 4): String {
            val width = 1680 * span
            val spanProperty = if (span > 1) """<w:gridSpan w:val="$span"/>""" else ""
            val strokes = edge("top", top) + edge("left", left) + edge("bottom", bottom) + edge("right", right)
            return """<w:tc><w:tcPr><w:tcW w:type="dxa" w:w="$width"/>$spanProperty<w:tcBorders>$strokes</w:tcBorders></w:tcPr>${line(marker)}</w:tc>"""
        }
        fun row(vararg cells: String) = """<w:tr><w:trPr><w:cantSplit/></w:trPr>${cells.joinToString("")}</w:tr>"""
        val table = """<w:tbl><w:tblPr><w:tblW w:w="5040" w:type="dxa"/><w:tblLayout w:type="$layout"/>
            <w:tblCellMar><w:top w:w="80" w:type="dxa"/><w:left w:w="80" w:type="dxa"/>
            <w:bottom w:w="80" w:type="dxa"/><w:right w:w="80" w:type="dxa"/></w:tblCellMar></w:tblPr>
            <w:tblGrid>${"""<w:gridCol w:w="1680"/>""".repeat(3)}</w:tblGrid>"""
        val first = row(cell("R1_WIDE", 2, left = 8, bottom = if (absentBottom) 0 else 12, right = 8), cell("R1_LAST"))
        val leftMarker = if (absentBottom) "R2_LEFT OPEN WORDS MAY WRAP WITH SAVED WIDTH" else "R2_LEFT"
        val middle = row(cell(leftMarker, top = 8), cell("R2_MID", top = 8), cell("R2_RIGHT"))
        val last = row(cell("R3_FIRST", left = 8, bottom = 8), cell("R3_WIDE", 2))
        val body = "<w:body>" + line("ABOVE_TABLE") + table + first + middle + last + "</w:tbl>" + line("AFTER_TABLE")
        parts[part] = (original.substringBefore("<w:body>") + body + "<w:sectPr" + original.substringAfter("<w:sectPr")).toByteArray()
        val settingsPart = "word/settings.xml"
        val settings = parts.getValue(settingsPart).decodeToString()
        val mode = """<w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="$compatibilityMode"/>"""
        parts[settingsPart] = settings.replace(Regex("<w:compatSetting[^>]*w:name=\"compatibilityMode\"[^>]*/>"), "")
            .replace("</w:compat>", "$mode</w:compat>").toByteArray()
        return PdfFixture.zip(parts)
    }
}
