package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class NativeIndependentTableEdgesTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `direct absent sides keep the other visible edges inherited from the table style`() {
        val support = NativeWordFeatureSupport(temporary)
        val original = PdfFixture.unzip(support.bytes(source))
        val base = original.getValue(part).decodeToString()
        val styleParts = setOf("word/styles.xml", "word/stylesWithEffects.xml")
        val styles = original.filterKeys { it in styleParts }.mapValues { (_, value) ->
            val definition = """<w:style w:type="table" w:styleId="SparseEdges"><w:name w:val="Sparse Edges"/>""" +
                "<w:tblPr>" + tableBorders(borderNames.toSet()) + "</w:tblPr></w:style>"
            value.decodeToString().replace("</w:styles>", definition + "</w:styles>").toByteArray()
        }
        val settingsPart = "word/settings.xml"
        val settings = original.getValue(settingsPart).decodeToString().replace("""w:val="14"/>""", """w:val="15"/>""")

        fun image(styled: Boolean) = Loader.loadPDF(support.generate(
            PdfFixture.zip(original + styles + (settingsPart to settings.toByteArray()) + (part to fixture(base, styled).toByteArray())),
            "standard",
        )).use { PDFRenderer(it).renderImageWithDPI(0, 96f) }

        assertImagesMatch(image(false), image(true)) {
            pixelTolerance = 0.0
            allowedDifferentPixelsPercent = 0.0
            threshold = 1
        }
    }

    @Test
    fun `complete centered cell outlines override matching inherited sparse table rules`() {
        val support = NativeWordFeatureSupport(temporary)
        val stroke = """w:val="single" w:sz="4" w:space="0" w:color="auto""""
        fun rule(name: String) = "<w:$name $stroke/>"
        val outline = listOf("top", "left", "bottom", "right")
        val cellBorders = outline.joinToString("", transform = ::rule)

        for (paper in listOf("a4", "letter")) {
            val original = PdfFixture.unzip(support.bytes("/theme-colors/$paper/source.docx"))
            val settings = "word/settings.xml"
            val base = original.getValue(part).decodeToString()
            fun render(inherited: Boolean, left: String = cellBorders, widthOffset: Int = 0, insideVertical: String = "",
                heading: Boolean = false, spanning: Boolean = false, automaticCell: Boolean = false,
                vertical: Boolean = false, continuation: String = "", narrowPage: Boolean = false,
                fitted: Boolean = false) = support.generate(PdfFixture.zip(
                original.mapValues { (name, bytes) ->
                    when (name) {
                        "word/styles.xml", "word/stylesWithEffects.xml" -> {
                            val tableRules = "<w:tblBorders>$cellBorders${rule("insideH")}$insideVertical</w:tblBorders>"
                            val style = """<w:style w:type="table" w:styleId="CellOutline"><w:name w:val="Cell Outline"/>""" +
                                "<w:tblPr>" + (if (inherited) tableRules else "") + "</w:tblPr>" +
                                """<w:tblStylePr w:type="firstCol"><w:rPr><w:b/></w:rPr></w:tblStylePr></w:style>"""
                            bytes.decodeToString().replace("</w:styles>", "$style</w:styles>").toByteArray()
                        }
                        settings -> bytes.decodeToString().replace("""w:val="14"/>""", """w:val="15"/>""").toByteArray()
                        part -> {
                            fun bordered(marker: String, width: Int, edges: String = cellBorders, span: Int = 1) = cell(marker)
                                .replace("2500", "$width")
                                .let { if (width == 0) it.replace("w:type=\"dxa\"", "w:type=\"auto\"") else it }
                                .let { if (span > 1) it.replace("</w:tcPr>", """<w:gridSpan w:val="$span"/></w:tcPr>""") else it }
                                .replace("</w:tcPr>", "<w:tcBorders>$edges</w:tcBorders></w:tcPr>")
                            val widths = if (spanning) listOf(1600, 1700, 1900, 2000, 1400) else listOf(3400, 5200)
                            val preferences = if (fitted) widths.map { it + 8 } else widths
                            val first = if (heading || spanning) bordered("FULL_HEADING", preferences.sum(), left, widths.size)
                            else bordered("TOP_LEFT", 3400 + widthOffset, left) + bordered("TOP_RIGHT", 5200, cellBorders)
                            val rows = if (spanning) {
                                fun verticalCell(cell: String, merge: String) = cell.replace("</w:tcPr>",
                                    """<w:vMerge w:val="$merge"/><w:hideMark/></w:tcPr>""")
                                fun individualRow(automatic: Boolean, continued: Boolean = false) = preferences.withIndex().joinToString("") { (index, width) ->
                                    if (continued && index == 0) verticalCell(bordered(continuation, if (automatic) 0 else width), "continue")
                                    else bordered("CELL_$index", if (automatic && index == 1) 0 else width)
                                }
                                val leading = bordered("LEFT", preferences.first())
                                val partial = (if (vertical) verticalCell(leading, "restart") else leading) +
                                    bordered("MERGED", preferences.subList(1, 4).sum() + widthOffset, span = 3) +
                                    bordered("RIGHT", preferences.last())
                                "<w:tr>$partial</w:tr><w:tr>${individualRow(automaticCell, vertical)}</w:tr><w:tr>${individualRow(false)}</w:tr>"
                            } else "<w:tr>" + bordered("LOWER_LEFT", 3400 + widthOffset) + bordered("LOWER_RIGHT", 5200) + "</w:tr>"
                            val columns = widths.joinToString("") { """<w:gridCol w:w="$it"/>""" }
                            val table = """<w:tbl><w:tblPr><w:tblStyle w:val="CellOutline"/><w:tblW w:type="auto" w:w="0"/>""" +
                                """<w:jc w:val="center"/><w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>""" +
                                """<w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar>""" +
                                """<w:tblLook w:val="0680"/></w:tblPr>""" +
                                "<w:tblGrid>$columns</w:tblGrid><w:tr>$first</w:tr>$rows</w:tbl>"
                            val section = base.substringAfter("<w:sectPr>").let { source ->
                                if (!narrowPage) source else Regex("""w:(left|right)="\d+"""").replace(source) { margin ->
                                    val value = if (paper == "a4") 1648 else 1815
                                    """w:${margin.groupValues[1]}="$value""""
                                }
                            }
                            (base.substringBefore("<w:body>") + "<w:body>$table<w:sectPr>" + section).toByteArray()
                        }
                        else -> bytes
                    }
                },
            ), "standard")
            fun image(data: ByteArray) = Loader.loadPDF(data).use { PDFRenderer(it).renderImageWithDPI(0, 96f) }
            assertImagesMatch(image(render(false)), image(render(true))) {
                pixelTolerance = 0.0
                allowedDifferentPixelsPercent = 0.0
                threshold = 1
            }
            assertImagesMatch(image(render(false, widthOffset = 120)),
                image(render(true, widthOffset = 120, insideVertical = """<w:insideV w:val="nil"/>"""))) {
                pixelTolerance = 0.0
                allowedDifferentPixelsPercent = 0.0
                threshold = 1
            }
            val explicitlyBlack = cellBorders.replace("""w:color="auto"""", """w:color="000000"""")
            assertImagesMatch(image(render(false, heading = true)),
                image(render(true, left = explicitlyBlack, heading = true))) {
                pixelTolerance = 0.0
                allowedDifferentPixelsPercent = 0.0
                threshold = 1
            }
            val spanningReference = image(render(false, spanning = true))
            for (automatic in listOf(false, true)) {
                assertImagesMatch(spanningReference, image(render(true, spanning = true, automaticCell = automatic))) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
            val mismatchedSpan = assertThrows(GenerationException::class.java) { render(true, spanning = true, widthOffset = 120) }
            assertTrue(mismatchedSpan.diagnostics.single().sourceContext?.explanation.orEmpty().contains("independent visibility"))
            assertImagesMatch(image(render(false, spanning = true, vertical = true)),
                image(render(true, spanning = true, vertical = true, automaticCell = true))) {
                pixelTolerance = 0.0
                allowedDifferentPixelsPercent = 0.0
                threshold = 1
            }
            val printedContinuation = assertThrows(GenerationException::class.java) {
                render(true, spanning = true, vertical = true, continuation = "EXTRA_TEXT")
            }
            assertTrue(printedContinuation.diagnostics.single().sourceContext?.explanation.orEmpty().contains("merged cells"))
            assertImagesMatch(image(render(true, spanning = true, vertical = true, narrowPage = true)),
                image(render(true, spanning = true, vertical = true, automaticCell = true, narrowPage = true, fitted = true))) {
                pixelTolerance = 0.0
                allowedDifferentPixelsPercent = 0.0
                threshold = 1
            }
            for (unmatched in listOf(cellBorders.replace(rule("left"), ""), cellBorders.replace("sz=\"4", "sz=\"6"))) {
                val rejected = assertThrows(GenerationException::class.java) { render(true, unmatched) }
                assertTrue(rejected.diagnostics.single().sourceContext?.explanation.orEmpty().contains("independent visibility"))
            }
        }
    }

    @Test
    fun `explicit full-width percentage grid preserves borders and alignment of merged source cells`() {
        val support = NativeWordFeatureSupport(temporary)
        val original = PdfFixture.unzip(support.bytes(source))
        val base = original.getValue(part).decodeToString()
        val settingsPart = "word/settings.xml"
        val settings = original.getValue(settingsPart).decodeToString().replace("""w:val="14"/>""", """w:val="15"/>""")
        val sides = listOf("top", "left", "bottom", "right")
        fun border(side: String, width: Int, line: String = "single") = """<w:$side w:val="$line" w:sz="$width" w:color="auto"/>"""
        fun image(outline: String?, continuationAlignment: String, complete: Boolean = true) = Loader.loadPDF(support.generate(
            PdfFixture.zip(original + (settingsPart to settings.toByteArray()) + (part to run {
                fun rowCell(marker: String, percent: Int, span: Int = 1, merge: String = "", alignment: String = ""): String {
                    val edges = sides.filter { complete || marker != "HEADING" || it != "top" }.joinToString("") {
                        border(it, if (it == "left" && marker == "THIRD") 4 else 6)
                    }
                    val spanProperty = if (span == 1) "" else """<w:gridSpan w:val="$span"/>"""
                    val mergeProperty = if (merge.isEmpty()) "" else """<w:vMerge w:val="$merge"/>"""
                    val alignProperty = if (alignment.isEmpty()) "" else """<w:vAlign w:val="$alignment"/>"""
                    return cell(marker).replace("""w:w="2500" w:type="dxa"""", """w:w="$percent" w:type="pct"""")
                        .replace("</w:tcPr>", "$spanProperty$mergeProperty<w:tcBorders>$edges</w:tcBorders>$alignProperty</w:tcPr>")
                }
                val rules = outline?.let { kind -> "<w:tblBorders>${sides.joinToString("") { border(it, 6, kind) }}</w:tblBorders>" }.orEmpty()
                val margins = sides.joinToString("") { side ->
                    val width = if (side == "left" || side == "right") 108 else 0
                    """<w:$side w:w="$width" w:type="dxa"/>"""
                }
                val table = """<w:tbl><w:tblPr><w:tblW w:w="5000" w:type="pct"/>$rules<w:tblCellMar>$margins</w:tblCellMar></w:tblPr>""" +
                    """<w:tblGrid>${"<w:gridCol w:w=\"3210\"/>".repeat(3)}</w:tblGrid>""" +
                    "<w:tr>${rowCell("HEADING", 5000, 3)}</w:tr>" +
                    "<w:tr>${rowCell("OWNER", 1667, merge = "restart", alignment = "center")}${rowCell("SPANNED", 3333, 2)}</w:tr>" +
                    "<w:tr>${rowCell("", 1667, merge = "continue", alignment = continuationAlignment)}" +
                    "${rowCell("SECOND", 1667)}${rowCell("THIRD", 1666)}</w:tr></w:tbl>"
                (base.substringBefore("<w:body>") + "<w:body>$table<w:sectPr>" + base.substringAfter("<w:sectPr>")).toByteArray()
            })), "standard",
        )).use { PDFRenderer(it).renderImageWithDPI(0, 96f) }
        val reference = image(null, "center")
        for (outer in listOf("single", "outset")) {
            assertImagesMatch(reference, image(outer, "bottom")) {
                pixelTolerance = 0.0
                allowedDifferentPixelsPercent = 0.0
                threshold = 1
            }
        }
        val missing = assertThrows(GenerationException::class.java) { image("outset", "center", complete = false) }
        assertTrue(missing.diagnostics.single().sourceContext?.explanation.orEmpty().contains("independent visibility"))
    }

    @Test
    fun `empty cells retain inherited margins when visible bordered cells declare their margins`() {
        val support = NativeWordFeatureSupport(temporary)
        for (paper in listOf("a4", "letter")) {
            val original = PdfFixture.unzip(support.bytes("/theme-colors/$paper/source.docx"))
            val settings = "word/settings.xml"
            val base = original.getValue(part).decodeToString()
            val borders = tableBorders(borderNames.toSet())
            fun margins(name: String, horizontal: Int) = "<w:$name>" +
                listOf("top", "left", "bottom", "right").joinToString("") { side ->
                    val width = if (side in setOf("left", "right")) horizontal else 0
                    """<w:$side w:w="$width" w:type="dxa"/>"""
                } + "</w:$name>"
            val inherited = listOf("top", "left", "bottom", "right").joinToString("") { """<w:$it w:val="none"/>""" }
            fun render(explicitTableMargins: Boolean, blank: Boolean = true): ByteArray {
                val tableMargins = if (explicitTableMargins) margins("tblCellMar", 10) else ""
                val left = """<w:tc><w:tcPr><w:tcW w:w="2500" w:type="dxa"/><w:tcBorders>$inherited</w:tcBorders></w:tcPr>""" +
                    (if (blank) "<w:p/>" else "<w:p><w:r><w:t>VISIBLE</w:t></w:r></w:p>") + "</w:tc>"
                val right = cell("PADDED_TEXT").replace("</w:tcPr>", margins("tcMar", 120) + "</w:tcPr>")
                val grid = """<w:tblGrid><w:gridCol w:w="2500"/><w:gridCol w:w="2500"/></w:tblGrid>"""
                val rows = "<w:tr>$left$right</w:tr>".repeat(2)
                val table = """<w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="5000"/>$borders$tableMargins</w:tblPr>$grid$rows</w:tbl>"""
                val document = base.substringBefore("<w:body>") + "<w:body>$table<w:sectPr>" + base.substringAfter("<w:sectPr>")
                val modern = original.getValue(settings).decodeToString().replace("""w:val="14"/>""", """w:val="15"/>""")
                return support.generate(PdfFixture.zip(original + (settings to modern.toByteArray()) + (part to document.toByteArray())),
                    "standard")
            }
            fun image(bytes: ByteArray) = Loader.loadPDF(bytes).use { PDFRenderer(it).renderImageWithDPI(0, 96f) }
            assertImagesMatch(image(render(true)), image(render(false))) {
                pixelTolerance = 0.0
                allowedDifferentPixelsPercent = 0.0
                threshold = 1
            }
            val error = assertThrows(GenerationException::class.java) { render(false, blank = false) }
            assertTrue(error.diagnostics.single().sourceContext?.explanation.orEmpty().contains("Explicit cell margins"))
        }
    }

    private fun fixture(xml: String, styled: Boolean): String {
        val style = if (styled) """<w:tblStyle w:val="SparseEdges"/>""" else ""
        val borders = if (styled) """<w:tblBorders><w:left w:val="none"/><w:right w:val="none"/></w:tblBorders>"""
            else tableBorders(setOf("top", "bottom", "insideH", "insideV"))
        val table = """<w:tbl><w:tblPr>$style<w:tblW w:type="dxa" w:w="5000"/>$borders<w:tblLayout w:type="fixed"/>""" +
            """<w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>""" +
            """<w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar></w:tblPr>""" +
            """<w:tblGrid><w:gridCol w:w="2500"/><w:gridCol w:w="2500"/></w:tblGrid><w:tr>""" +
            cell("GRID_LEFT") + cell("GRID_RIGHT") + "</w:tr><w:tr>" +
            cell("BOTTOM_LEFT") + cell("BOTTOM_RIGHT") + "</w:tr></w:tbl>"
        return xml.substringBefore("<w:body>") + "<w:body>$table<w:sectPr>" + xml.substringAfter("<w:sectPr>")
    }

    private fun tableBorders(visible: Set<String>): String =
        "<w:tblBorders>" + borderNames.joinToString("") { name ->
            if (name in visible) """<w:$name w:val="single" w:sz="4" w:color="000000"/>""" else """<w:$name w:val="nil"/>"""
        } + "</w:tblBorders>"

    private fun cell(text: String): String =
        """<w:tc><w:tcPr><w:tcW w:w="2500" w:type="dxa"/></w:tcPr>""" +
            """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="280" w:lineRule="exact"/></w:pPr>""" +
            "<w:r><w:t>$text</w:t></w:r></w:p></w:tc>"

    private companion object {
        const val source = "/theme-colors/a4/source.docx"
        const val part = "word/document.xml"
        val borderNames = listOf("top", "left", "bottom", "right", "insideH", "insideV")
    }
}
