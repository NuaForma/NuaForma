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

    @Test
    fun `full-width automatic merges use the wider shared rule for row spacing`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val parts = PdfFixture.unzip(source(support, "a4", "autofit", false))
        val document = parts.getValue(part).decodeToString()
        fun edge(side: String, units: Int) = """<w:$side w:val="single" w:sz="$units" w:color="000000"/>"""
        fun text(value: String) = """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="280" w:lineRule="exact"/></w:pPr>
            <w:r><w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"/><w:sz w:val="22"/></w:rPr>
            <w:t>$value</w:t></w:r></w:p>"""
        fun cell(marker: String?, percentage: Int, span: Int, edges: String, verticalMerge: String = ""): String {
            val spanNode = if (span == 1) "" else """<w:gridSpan w:val="$span"/>"""
            val borderNodes = if (edges.isEmpty()) "" else "<w:tcBorders>$edges</w:tcBorders>"
            return """<w:tc><w:tcPr><w:tcW w:w="$percentage" w:type="pct"/>$spanNode$verticalMerge$borderNodes</w:tcPr>${marker?.let(::text) ?: "<w:p/>"}</w:tc>"""
        }
        fun row(vararg cells: String) = """<w:tr><w:trPr><w:cantSplit/><w:trHeight w:val="600" w:hRule="atLeast"/></w:trPr>${cells.joinToString("")}</w:tr>"""
        fun fixture(wideBottom: Boolean, wideTop: Boolean, firstPercent: Int = 1224, right: Int = 4, vertical: Boolean = false): ByteArray {
            val outline = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") { edge(it, 4) }
            val grid = listOf(2560, 2668, 2399, 2829).joinToString("") { """<w:gridCol w:w="$it"/>""" }
            val upper = edge("top", 8) + edge("bottom", if (wideBottom) 8 else 4) + edge("right", right)
            val lower = edge("top", if (wideTop) 8 else 4)
            val first = cell("UPPER0", firstPercent, 1, upper, if (vertical) """<w:vMerge w:val="restart"/>""" else "")
            val second = if (vertical) row(cell(null, 1224, 1, "", "<w:vMerge/>"), cell("LOWER0", 2423, 2, lower),
                cell("LOWER1", 1353, 1, lower)) else row(cell("LOWER0", 2500, 2, lower), cell("LOWER1", 2500, 2, lower))
            val xml = document.substringBefore("<w:body>") + """<w:body><w:tbl><w:tblPr>
                <w:tblW w:w="5000" w:type="pct"/><w:tblBorders>$outline</w:tblBorders><w:tblLayout w:type="autofit"/>
                <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="80" w:type="dxa"/>
                <w:bottom w:w="0" w:type="dxa"/><w:right w:w="80" w:type="dxa"/></w:tblCellMar>
                </w:tblPr><w:tblGrid>$grid</w:tblGrid>
                ${row(first, cell("UPPER1", 2423, 2, upper), cell("UPPER2", 1353, 1, upper))}
                $second</w:tbl>${text("AFTER_TABLE")}
                <w:sectPr><w:pgSz w:w="11906" w:h="16838"/>
                <w:pgMar w:top="720" w:right="720" w:bottom="720" w:left="720" w:header="360" w:footer="360" w:gutter="0"/>
                </w:sectPr></w:body></w:document>"""
            return PdfFixture.zip(parts + (part to xml.toByteArray()))
        }

        fun paint(request: ByteArray) = Loader.loadPDF(support.generate(request, "standard")).use { PDFRenderer(it).renderImageWithDPI(0, 144f) }
        val expected = paint(fixture(wideBottom = true, wideTop = true))
        for ((wideBottom, wideTop) in listOf(true to false, false to true)) {
            assertImagesMatch(expected, paint(fixture(wideBottom, wideTop))) {
                pixelTolerance = 0.0
                allowedDifferentPixelsPercent = 0.0
                threshold = 1
            }
        }
        for (request in listOf(fixture(true, false, firstPercent = 1200), fixture(true, false, right = 8))) {
            val output = java.io.ByteArrayOutputStream()
            assertThrows(GenerationException::class.java) { support.generate(request, "standard", output) }
            assertEquals(0, output.size())
        }
        val merged = paint(fixture(wideBottom = true, wideTop = false, vertical = true))
        fun hasInk(image: java.awt.image.BufferedImage, x: Int) = (132..138).any { row -> (image.getRGB(x, row) and 255) < 64 }
        assertTrue(hasInk(expected, 200))
        assertFalse(hasInk(merged, 200), "The shared horizontal rule must stop before the vertical merge")
        assertTrue(hasInk(merged, 400), "The rule remains visible across the adjacent horizontal merge")
    }

    @Test
    fun `legacy fixed merged grid preserves the real side segments and skips an internal merge edge`() {
        val support = NativeWordFeatureSupport(temporary)
        val source = PdfFixture.unzip(source(support, "a4", "fixed", false, compatibilityMode = 14))
        val part = "word/document.xml"
        val original = source.getValue(part).decodeToString()
        fun edge(side: String, units: Int, color: String = "000000") =
            """<w:$side w:val="single" w:sz="$units" w:color="$color"/>"""
        fun words(marker: String) = """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="exact"/></w:pPr>
            <w:r><w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"/><w:sz w:val="20"/></w:rPr><w:t>$marker</w:t></w:r></w:p>"""
        fun cell(marker: String?, span: Int = 1, merge: String = "", sides: String = ""): String {
            val spanNode = if (span == 1) "" else """<w:gridSpan w:val="$span"/>"""
            val edges = if (sides.isEmpty()) "" else "<w:tcBorders>$sides</w:tcBorders>"
            return """<w:tc><w:tcPr><w:tcW w:w="${1680 * span}" w:type="dxa"/>$spanNode$merge$edges</w:tcPr>${marker?.let(::words) ?: "<w:p/>"}</w:tc>"""
        }
        fun row(vararg cells: String, exception: String = "") =
            """<w:tr>$exception<w:trPr><w:trHeight w:val="600" w:hRule="atLeast"/></w:trPr>${cells.joinToString("")}</w:tr>"""
        fun fixture(secondRight: String, shortException: Int? = null, directBottom: Boolean = true): ByteArray {
            val outline = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") {
                edge(it, if (it.startsWith("inside")) 4 else 12)
            }
            val first = row(cell("ORIGIN", merge = """<w:vMerge w:val="restart"/>"""), cell("UPPER", span = 2))
            val second = row(cell(null, merge = "<w:vMerge/>", sides = secondRight), cell("CENTER"), cell("LOWER"))
            val lastSides = edge("left", 12) + edge("right", 12) + if (directBottom) edge("bottom", 12) else ""
            val rowException = shortException?.let { width ->
                val rules = listOf("top", "left", "bottom", "right").joinToString("") { edge(it, width) }
                "<w:tblPrEx><w:tblBorders>$rules</w:tblBorders></w:tblPrEx>"
            }.orEmpty()
            val third = row(cell("FINAL", span = 3, sides = lastSides), exception = rowException)
            val xml = original.substringBefore("<w:body>") + """<w:body><w:tbl><w:tblPr>
                <w:tblW w:w="0" w:type="auto"/><w:tblInd w:w="0" w:type="dxa"/><w:tblBorders>$outline</w:tblBorders>
                <w:tblLayout w:type="fixed"/><w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>
                <w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar>
                </w:tblPr><w:tblGrid>${"""<w:gridCol w:w="1680"/>""".repeat(3)}</w:tblGrid>
                $first$second$third</w:tbl>${words("AFTER")}
                <w:sectPr><w:pgSz w:w="11906" w:h="16838"/>
                <w:pgMar w:top="720" w:right="720" w:bottom="720" w:left="720" w:header="360" w:footer="360" w:gutter="0"/>
                </w:sectPr></w:body></w:document>"""
            return PdfFixture.zip(source + (part to xml.toByteArray()))
        }

        val wideRight = edge("right", 12)
        Loader.loadPDF(support.generate(fixture(wideRight), "standard")).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            val markers = support.positions(pdf, Regex("ORIGIN|UPPER|CENTER|LOWER|FINAL|AFTER"))
            assertEquals(6, markers.size)
            val image = PDFRenderer(pdf).renderImageWithDPI(0, 288f)
            fun black(x: Int, y: Int) = (image.getRGB(x, y) and 255) < 70
            fun sideWidth(y: Int) = (448..470).count { black(it, y) }
            assertTrue(sideWidth(216) in 1..3, "The merged cell has a thin upper side")
            assertTrue(sideWidth(340) in 4..7, "The continuation widens the lower side only")
            assertFalse((265..276).any { black(280, it) }, "An internal horizontal rule would cut the vertical merge")
            assertTrue((265..276).any { black(720, it) }, "The neighboring cells retain the shared rule")
            Loader.loadPDF(support.generate(fixture(wideRight, shortException = 4), "standard")).use { withException ->
                assertImagesMatch(image, PDFRenderer(withException).renderImageWithDPI(0, 288f)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
        for (request in listOf(fixture(edge("right", 12, "DC1010")), fixture(wideRight, shortException = 8),
            fixture(wideRight, shortException = 4, directBottom = false))) {
            val output = java.io.ByteArrayOutputStream()
            assertThrows(GenerationException::class.java) { support.generate(request, "standard", output) }
            assertEquals(0, output.size())
        }
    }

    @Test
    fun `legacy automatic and fixed table preferences keep the same exact merged grid`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        fun fixture(layout: String, edit: (String) -> String = { it }): ByteArray {
            val parts = PdfFixture.unzip(source(support, "a4", layout, false, compatibilityMode = 14))
            val outline = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") {
                """<w:$it w:val="single" w:sz="4" w:color="000000"/>"""
            }
            val xml = parts.getValue(part).decodeToString()
                .replaceFirst("<w:tblLayout", """<w:tblInd w:w="0" w:type="dxa"/><w:tblBorders>$outline</w:tblBorders><w:tblLayout""")
                .replace("""<w:left w:w="80"""", """<w:left w:w="108"""")
                .replace("""<w:right w:w="80"""", """<w:right w:w="108"""")
            return PdfFixture.zip(parts + (part to edit(xml).toByteArray()))
        }

        fun pdf(request: ByteArray) = Loader.loadPDF(support.generate(request, "standard"))
        pdf(fixture("fixed")).use { fixed ->
            pdf(fixture("autofit")).use { automatic ->
                val markers = Regex("R1_(?:WIDE|LAST)|R2_(?:LEFT|MID|RIGHT)|R3_(?:FIRST|WIDE)")
                assertEquals(7, support.positions(fixed, markers).size)
                assertEquals(support.positions(fixed, markers), support.positions(automatic, markers))
                assertImagesMatch(PDFRenderer(fixed).renderImageWithDPI(0, 144f),
                    PDFRenderer(automatic).renderImageWithDPI(0, 144f)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
        val incompatible = fixture("autofit") {
            it.replaceFirst("""w:type="dxa" w:w="3360"""", """w:type="dxa" w:w="3420"""")
        }
        val output = java.io.ByteArrayOutputStream()
        assertThrows(GenerationException::class.java) { support.generate(incompatible, "standard", output) }
        assertEquals(0, output.size())
    }

    @Test
    fun `legacy fixed merged grid leaves paired interior borders unpainted`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/document.xml"
        val parts = PdfFixture.unzip(source(support, "a4", "fixed", false, compatibilityMode = 14))
        val document = parts.getValue(part).decodeToString()
        fun edge(side: String, units: Int) = """<w:$side w:val="single" w:sz="$units" w:color="000000"/>"""
        fun cell(marker: String, span: Int, visible: List<String> = emptyList(), absent: List<String> = emptyList()): String {
            val spanNode = if (span == 1) "" else """<w:gridSpan w:val="$span"/>"""
            val sides = visible.joinToString("") { edge(it, 12) } + absent.joinToString("") { """<w:$it w:val="nil"/>""" }
            val borders = if (sides.isEmpty()) "" else "<w:tcBorders>$sides</w:tcBorders>"
            return """<w:tc><w:tcPr><w:tcW w:w="${1680 * span}" w:type="dxa"/>$spanNode$borders</w:tcPr><w:p>
                <w:pPr><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="exact"/></w:pPr>
                <w:r><w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"/><w:sz w:val="20"/></w:rPr>
                <w:t>$marker</w:t></w:r></w:p></w:tc>"""
        }
        fun row(vararg cells: String) = """<w:tr><w:trPr><w:trHeight w:val="600" w:hRule="atLeast"/></w:trPr>${cells.joinToString("")}</w:tr>"""
        fun fixture(absentInner: Boolean, paired: Boolean = true): ByteArray {
            fun omit(vararg sides: String) = if (absentInner) sides.toList() else emptyList()
            val outer = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") { edge(it, 4) }
            val top = row(cell("HEADER", 3))
            val upper = row(cell("UPPERL", 2, listOf("top", "left"), if (paired) omit("bottom", "right") else omit("bottom")),
                cell("UPPERR", 1, listOf("top", "right"), omit("bottom", "left")))
            val lower = row(cell("LOWERL", 2, listOf("bottom", "left"), omit("top", "right")),
                cell("LOWERR", 1, listOf("bottom", "right"), omit("top", "left")))
            val xml = document.substringBefore("<w:body>") + """<w:body><w:tbl><w:tblPr>
                <w:tblW w:w="0" w:type="auto"/><w:tblInd w:w="0" w:type="dxa"/><w:tblBorders>$outer</w:tblBorders>
                <w:tblLayout w:type="fixed"/><w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>
                <w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar>
                </w:tblPr><w:tblGrid>${"""<w:gridCol w:w="1680"/>""".repeat(3)}</w:tblGrid>
                $top$upper$lower</w:tbl><w:sectPr><w:pgSz w:w="11906" w:h="16838"/>
                <w:pgMar w:top="720" w:right="720" w:bottom="720" w:left="720" w:header="360" w:footer="360" w:gutter="0"/>
                </w:sectPr></w:body></w:document>"""
            return PdfFixture.zip(parts + (part to xml.toByteArray()))
        }
        fun render(open: Boolean) = Loader.loadPDF(support.generate(fixture(open), "standard")).use { pdf ->
            assertEquals(5, support.positions(pdf, Regex("HEADER|UPPER[LR]|LOWER[LR]")).size)
            PDFRenderer(pdf).renderImageWithDPI(0, 288f)
        }
        val enclosing = render(true)
        val grid = render(false)
        fun black(image: java.awt.image.BufferedImage, x: Int, y: Int) = (image.getRGB(x, y) and 255) < 70
        assertTrue((788..800).any { black(grid, it, 328) })
        assertFalse((788..800).any { black(enclosing, it, 328) })
        assertTrue((381..408).any { black(grid, 420, it) })
        assertFalse((381..408).any { black(enclosing, 420, it) })
        assertTrue((117..129).any { black(enclosing, it, 328) })
        val output = java.io.ByteArrayOutputStream()
        assertThrows(GenerationException::class.java) { support.generate(fixture(absentInner = true, paired = false), "standard", output) }
        assertEquals(0, output.size())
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
