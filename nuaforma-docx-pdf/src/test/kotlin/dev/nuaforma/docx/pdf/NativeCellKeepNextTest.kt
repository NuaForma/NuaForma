package dev.nuaforma.docx.pdf

import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class NativeCellKeepNextTest {

    @TempDir lateinit var temporary: Path

    @Test
    fun `the leading cell determines whether an indivisible row stays with its successor`() {
        val support = NativeWordFeatureSupport(temporary)
        for ((paper, leadingHeight) in listOf("a4" to 11400, "letter" to 10400)) {
            val parts = PdfFixture.unzip(support.bytes("/note-separator-formatting/control/$paper/source.docx")).toMutableMap()
            val path = "word/document.xml"
            val document = parts.getValue(path).decodeToString()
            fun cell(text: String, keep: Boolean): String {
                val option = if (keep) "<w:keepNext/>" else ""
                return """<w:tc><w:tcPr><w:tcW w:w="3000" w:type="dxa"/></w:tcPr><w:p><w:pPr>$option</w:pPr><w:r><w:t>$text</w:t></w:r></w:p></w:tc>"""
            }
            for (keep in listOf("none", "middle", "last", "first", "visible")) {
                val rows = (1..4).joinToString("") { index ->
                    val flag = index == 2 && keep in setOf("middle", "visible") || index == 4 && keep == "last"
                    val first = cell("ROW_$index", index == 2 && keep == "first")
                    val second = cell(if (keep == "visible") "RIGHT_$index" else "", flag)
                    """<w:tr><w:trPr><w:cantSplit/><w:trHeight w:val="1000" w:hRule="atLeast"/></w:trPr>$first$second</w:tr>"""
                }
                val margins = listOf("top" to 0, "left" to 80, "bottom" to 0, "right" to 80).joinToString("") {
                    (side, width) -> """<w:$side w:w="$width" w:type="dxa"/>"""
                }
                val table = """<w:tbl><w:tblPr><w:tblW w:w="6000" w:type="dxa"/><w:tblLayout w:type="fixed"/><w:tblCellMar>$margins</w:tblCellMar></w:tblPr><w:tblGrid><w:gridCol w:w="3000"/><w:gridCol w:w="3000"/></w:tblGrid>$rows</w:tbl>"""
                val leading = """<w:p><w:pPr><w:spacing w:line="$leadingHeight" w:lineRule="exact"/></w:pPr><w:r><w:t>BEFORE</w:t></w:r></w:p>"""
                val trailing = "<w:p><w:r><w:t>AFTER</w:t></w:r></w:p>"
                val before = document.substringBefore("<w:body>") + "<w:body>"
                parts[path] = (before + leading + table + trailing + "<w:sectPr" + document.substringAfter("<w:sectPr")).toByteArray()
                val source = PdfFixture.zip(parts)
                val output = ByteArrayOutputStream()
                support.generate(source, "standard", output)
                Loader.loadPDF(output.toByteArray()).use { pdf ->
                    assertEquals(2, pdf.numberOfPages)
                    val expected = if (keep == "first") listOf(listOf("ROW_1"), listOf("ROW_2", "ROW_3", "ROW_4"))
                        else listOf(listOf("ROW_1", "ROW_2"), listOf("ROW_3", "ROW_4"))
                    for (page in 1..2) {
                        val text = PDFTextStripper().apply { startPage = page; endPage = page }.getText(pdf)
                        assertEquals(expected[page - 1], Regex("ROW_[1-4]").findAll(text).map { it.value }.toList())
                    }
                }
            }
        }
    }

    @Test
    fun `a vertically merged leading cell owns the keep boundary`() {
        val support = NativeWordFeatureSupport(temporary)
        fun rows(leadingKeep: Boolean, continuationNeighborKeep: Boolean): String {
            val keep = "<w:keepNext/>"
            val merged = text("<w:t>BETA</w:t><w:br/><w:t>SECOND</w:t>",
                "<w:keepLines/>" + if (leadingKeep) keep else "", runXml = true)
            return tableRow(cell(text("ALPHA"), 4500), cell(text("SIDE"), 4500), minimumHeight = 800) +
                tableRow(cell(merged, 4500, merge = "restart"),
                    cell(text("SIDE"), 4500), minimumHeight = 800) +
                tableRow(cell("<w:p/>", 4500, merge = "continue"),
                    cell(text("GAMMA", if (continuationNeighborKeep) keep else ""), 4500), minimumHeight = 800) +
                tableRow(cell(text("DELTA"), 9000, span = 2), minimumHeight = 520)
        }
        val labels = Regex("ALPHA|BETA|GAMMA|DELTA|SECOND")
        assertEquals(listOf(listOf("ALPHA", "BETA", "SECOND"), listOf("DELTA", "GAMMA")),
            pages(support, table(listOf(4500, 4500), rows(false, false)), 637, labels))
        assertEquals(listOf(listOf("ALPHA"), listOf("BETA", "DELTA", "GAMMA", "SECOND")),
            pages(support, table(listOf(4500, 4500), rows(true, false)), 637, labels))
        assertEquals(listOf(listOf("ALPHA", "BETA", "GAMMA", "SECOND"), listOf("DELTA")),
            pages(support, table(listOf(4500, 4500), rows(false, true)), 592, labels))
    }

    @Test
    fun `a spanning paragraph honors keep lines without clipping its neighboring cell`() {
        val support = NativeWordFeatureSupport(temporary)
        fun contents(keep: Boolean): String {
            val flags = """<w:widowControl w:val="0"/>""" + if (keep) "<w:keepLines/>" else ""
            val lines = """<w:t>ONE</w:t><w:br/><w:t>TWO</w:t><w:br/><w:t>THREE</w:t>"""
            return table(listOf(3000, 3000, 3000), tableRow(
                cell(text(lines, flags, lineHeight = 400, runXml = true), 6000, span = 2),
                cell(text("NEIGHBOR", lineHeight = 400), 3000)))
        }
        val labels = Regex("ONE|TWO|THREE|NEIGHBOR")
        assertEquals(listOf(listOf("NEIGHBOR", "ONE", "TWO"), listOf("THREE")), pages(support, contents(false), 675, labels))
        assertEquals(listOf(emptyList<String>(), listOf("NEIGHBOR", "ONE", "THREE", "TWO")),
            pages(support, contents(true), 675, labels))
    }

    private fun text(value: String, flags: String = "", lineHeight: Int = 240, runXml: Boolean = false): String {
        val content = if (runXml) value else "<w:t>$value</w:t>"
        return """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="$lineHeight" w:lineRule="exact"/>$flags</w:pPr><w:r>$content</w:r></w:p>"""
    }

    private fun cell(contents: String, width: Int, span: Int = 1, merge: String? = null): String {
        val spanning = if (span > 1) """<w:gridSpan w:val="$span"/>""" else ""
        val merging = if (merge == null) "" else """<w:vMerge w:val="$merge"/>"""
        return """<w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/>$spanning$merging</w:tcPr>$contents</w:tc>"""
    }

    private fun tableRow(vararg cells: String, minimumHeight: Int? = null): String {
        val height = if (minimumHeight == null) "" else
            """<w:trPr><w:cantSplit/><w:trHeight w:val="$minimumHeight" w:hRule="atLeast"/></w:trPr>"""
        return "<w:tr>$height${cells.joinToString("")}</w:tr>"
    }

    private fun table(widths: List<Int>, rows: String): String {
        val grid = widths.joinToString("") { """<w:gridCol w:w="$it"/>""" }
        val margins = listOf("top" to 0, "left" to 108, "bottom" to 0, "right" to 108).joinToString("") { (side, width) ->
            """<w:$side w:w="$width" w:type="dxa"/>"""
        }
        return """<w:tbl><w:tblPr><w:tblW w:w="${widths.sum()}" w:type="dxa"/><w:tblLayout w:type="fixed"/>
            <w:tblCellMar>$margins</w:tblCellMar></w:tblPr><w:tblGrid>$grid</w:tblGrid>$rows</w:tbl>"""
    }

    private fun pages(support: NativeWordFeatureSupport, table: String, padding: Int, labels: Regex): List<List<String>> {
        val parts = PdfFixture.parts()
        parts["word/styles.xml"] = parts.getValue("word/styles.xml").decodeToString().replace("DejaVu Sans", "Liberation Sans").toByteArray()
        parts["word/document.xml"] = """<w:document xmlns:w="${PdfFixture.W}"><w:body>
            ${text("BEFORE", lineHeight = padding * 20)}$table${text("AFTER")}<w:sectPr>
            <w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1200" w:right="1200" w:bottom="1200" w:left="1200"/>
            </w:sectPr></w:body></w:document>""".toByteArray()
        return Loader.loadPDF(support.generate(PdfFixture.zip(parts), "standard")).use { pdf ->
            (1..pdf.numberOfPages).map { page ->
                val text = PDFTextStripper().apply { startPage = page; endPage = page }.getText(pdf)
                labels.findAll(text).map { it.value }.sorted().toList()
            }
        }
    }

}
