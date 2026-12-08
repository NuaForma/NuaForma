package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WordSavedTableGridTest {
    private val xml = ConversionXml(GenerationContext())
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    @Test
    fun `only empty unpainted overwide tail cells with matching row metrics are discarded`() {
        val border = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") {
            """<w:$it w:val="single" w:sz="4"/>"""
        }
        val nil = listOf("top", "bottom", "right").joinToString("") { """<w:$it w:val="nil"/>""" }
        val blank = """<w:p><w:pPr><w:spacing w:before="0" w:after="0"/><w:rPr><w:rFonts/><w:sz w:val="22"/></w:rPr></w:pPr></w:p>"""
        val tail = """<w:tc><w:tcPr><w:tcW w:w="1000" w:type="dxa"/><w:tcBorders>$nil</w:tcBorders><w:shd w:val="clear" w:color="auto" w:fill="auto"/></w:tcPr>$blank</w:tc>"""
        val regular = cell(1600) + cell(2400).replace("<w:p/>", blank)
        val source = """<w:tbl xmlns:w="$word"><w:tblPr><w:tblW w:w="5000" w:type="dxa"/><w:tblBorders>$border</w:tblBorders></w:tblPr>
            <w:tblGrid><w:gridCol w:w="1600"/><w:gridCol w:w="2400"/><w:gridCol w:w="1000"/></w:tblGrid>
            <w:tr><w:trPr><w:gridAfter w:val="1"/><w:wAfter w:w="1000" w:type="dxa"/></w:trPr>$regular</w:tr>
            <w:tr>$regular$tail</w:tr></w:tbl>"""
        fun columns(table: XmlElement) = table.elements().single { it.name.localPart == "tblGrid" }.elements().size

        val valid = xml.read(source.toByteArray())
        WordTableOmittedGrid.trimUnpaintedOverwideTail(valid, 230f, 200f)
        assertEquals(2, columns(valid))
        assertEquals(listOf(2, 2), valid.elements().filter { it.name.localPart == "tr" }.map { it.elements().size })
        val differentTail = listOf(
            """w:fill="auto"""" to """w:fill="FF0000"""",
            """w:color="auto"""" to """w:color="FF0000"""",
            """w:val="clear"""" to """w:val="solid"""",
            "<w:tc>" to """<w:tc w:active="1">""",
            "<w:tc>" to "<w:tc>unexpected",
            "</w:tcPr>" to "<w:vMerge/></w:tcPr>",
            "</w:tcPr>" to "<w:gridSpan w:val=\"2\"/></w:tcPr>",
            "</w:tcPr>" to "<w:extra/></w:tcPr>",
            """w:w="1000"""" to """w:w="1001"""",
            "<w:tcBorders>" to """<w:tcBorders extra="1">""",
            """<w:top w:val="nil"/>""" to """<w:top w:val="single"/>""",
            """<w:top w:val="nil"/>""" to """<w:left w:val="nil"/>""",
            """<w:top w:val="nil"/>""" to "",
            "</w:p>" to "<w:r><w:t>Visible</w:t></w:r></w:p>",
            """w:val="22"""" to """w:val="24"""",
            "<w:rFonts/>" to """<w:rFonts w:ascii="New"/>""",
            "</w:rPr>" to "<w:rtl/></w:rPr>",
            "</w:rPr>" to """<w:sz w:val="22"/></w:rPr>""",
        ).map { (before, after) -> source.replace(tail, tail.replaceFirst(before, after)) }
        val differentGrid = listOf(
            "<w:tblPr>" to "<w:tblPr><w:tblLayout w:type=\"fixed\"/>",
            """<w:tblW w:w="5000" w:type="dxa"/>""" to """<w:tblW w:w="5000" w:type="pct"/>""",
            """<w:tblW w:w="5000" w:type="dxa"/>""" to """<w:tblW w:w="5001" w:type="dxa"/>""",
            """<w:gridCol w:w="1600"/>""" to """<w:gridCol w:w="0"/>""",
            """<w:gridCol w:w="1600"/>""" to """<w:gridCol w:w="1600" w:extra="1"/>""",
            """<w:left w:val="single" w:sz="4"/>""" to """<w:left w:val="single" w:sz="8"/>""",
            """<w:left w:val="single" w:sz="4"/>""" to """<w:other w:val="single" w:sz="4"/>""",
            """<w:left w:val="single" w:sz="4"/>""" to """<w:left w:val="double" w:sz="4"/>""",
            "<w:trPr>" to """<w:trPr w:foo="1">""",
            "<w:trPr>" to "<w:trPr><w:cantSplit/>",
            """<w:gridAfter w:val="1"/>""" to """<w:gridAfter w:val="2"/>""",
            """<w:wAfter w:w="1000" w:type="dxa"/>""" to """<w:wAfter w:w="900" w:type="dxa"/>""",
        ).map { (before, after) -> source.replaceFirst(before, after) }
        for ((index, invalid) in (differentTail + differentGrid).withIndex()) {
            assertTrue(source != invalid, "changed saved grid case $index")
            val unchanged = xml.read(invalid.toByteArray())
            WordTableOmittedGrid.trimUnpaintedOverwideTail(unchanged, 230f, 200f)
            assertEquals(3, columns(unchanged), "invalid saved grid case $index")
        }
    }

    @Test
    fun `proportional column scaling requires equal outer spans and consistent complete interior rows`() {
        val heading = row(cell(4800, span = 2))
        val detail = row(cell(2400) + cell(3600))
        val valid = listOf(heading, detail, detail, heading)
        val grid = listOf(96f, 144f)
        assertTrue(WordTableWidths.matchesProportionalPhysicalGrid(valid, grid, 240f))
        assertFalse(WordTableWidths.matchesProportionalPhysicalGrid(valid.drop(1), grid, 240f))
        assertFalse(WordTableWidths.matchesProportionalPhysicalGrid(valid, grid, 241f))
        assertFalse(WordTableWidths.matchesProportionalPhysicalGrid(valid, listOf(96.2f, 143.8f), 240f))
        val narrowInterior = row(cell(1920) + cell(2880))
        assertFalse(WordTableWidths.matchesProportionalPhysicalGrid(listOf(heading, narrowInterior, narrowInterior, heading), grid, 240f))

        for (invalidHeading in listOf(
            row(cell(4800, span = 2), """<w:gridBefore w:val="1"/>"""),
            row(cell(4800, span = 2), """<w:wAfter w:w="20" w:type="dxa"/>"""),
            row(cell(4800, span = 2) + cell(20)),
            row("<w:tc><w:p/></w:tc>"),
            row("<w:tc><w:tcPr/><w:p/></w:tc>"),
            row(cell(4800)),
            row(cell(4800, span = 2, properties = "<w:vMerge/>")),
            row(cell(4800, span = 2).replace("<w:p/>", "<w:tbl/>")),
            row(cell(4800, span = 2, type = "pct")),
            row(cell(4700, span = 2)),
        )) {
            assertFalse(WordTableWidths.matchesProportionalPhysicalGrid(listOf(heading, detail, detail, invalidHeading), grid, 240f))
        }
        for (invalidDetail in listOf(
            row(cell(2400) + cell(3600), """<w:wBefore w:w="30" w:type="dxa"/>"""),
            row(cell(2400)),
            row(cell(2400) + "<w:tc><w:p/></w:tc>"),
            row(cell(2400) + "<w:tc><w:tcPr/><w:p/></w:tc>"),
            row(cell(2400, type = "pct") + cell(3600)),
            row(cell(2400, span = 2) + cell(3600)),
            row(cell(2400, properties = "<w:vMerge/>") + cell(3600)),
            row(cell(2400).replace("<w:p/>", "<w:tbl/>") + cell(3600)),
            row(cell(0) + cell(3600)),
        )) {
            assertFalse(WordTableWidths.matchesProportionalPhysicalGrid(listOf(heading, detail, invalidDetail, heading), grid, 240f))
        }
    }

    @Test
    fun `leading and trailing omissions require the exact saved grid without shifting later cells`() {
        val leading = """<w:gridBefore w:val="1"/><w:wBefore w:w="40" w:type="dxa"/>"""
        val trailing = """<w:gridAfter w:val="1"/><w:wAfter w:w="40" w:type="dxa"/>"""
        val full = row(cell(1840, span = 2))
        val omitted = row(cell(1800), leading)
        assertTrue(WordTableWidths.matchesSavedLeadingOmission(listOf(omitted, full), listOf(2f, 90f)))
        assertFalse(WordTableWidths.matchesSavedLeadingOmission(listOf(omitted), listOf(2f, 90f)))
        assertFalse(WordTableWidths.matchesSavedLeadingOmission(listOf(omitted, full), listOf(2f, 45f, 45f)))
        assertFalse(WordTableWidths.matchesSavedLeadingOmission(listOf(omitted, full), listOf(3f, 89f)))
        for (invalid in listOf(
            leading.replace("w:val=\"1\"", "w:val=\"2\""),
            leading.replace("dxa", "pct"),
            leading.replace("w:w=\"40\"", "w:w=\"39\""),
            leading.substringBefore("<w:wBefore"),
            leading + trailing,
            leading + trailing.substringAfter("/>"),
        )) {
            assertFalse(WordTableWidths.matchesSavedLeadingOmission(listOf(row(cell(1800), invalid), full), listOf(2f, 90f)))
        }
        assertFalse(WordTableWidths.matchesSavedLeadingOmission(listOf(row(cell(900) + cell(900), leading), full), listOf(2f, 90f)))
        assertFalse(WordTableWidths.matchesSavedLeadingOmission(listOf(omitted, row(cell(1840, span = 2), leading)), listOf(2f, 90f)))
        assertFalse(WordTableWidths.matchesSavedLeadingOmission(listOf(omitted, row(cell(1840, span = 2), leading.substringAfter("/>"))), listOf(2f, 90f)))

        val tail = row(cell(1800), trailing)
        assertTrue(WordTableWidths.matchesSavedTrailingOmissions(listOf(full, tail), listOf(90f, 2f)))
        assertFalse(WordTableWidths.matchesSavedTrailingOmissions(listOf(full, tail, full), listOf(90f, 2f)))
        assertFalse(WordTableWidths.matchesSavedTrailingOmissions(listOf(tail, tail), listOf(90f, 2f)))
        assertFalse(WordTableWidths.matchesSavedTrailingOmissions(listOf(full, full), listOf(90f, 2f)))
        assertFalse(WordTableWidths.matchesSavedTrailingOmissions(listOf(full, tail), listOf(85f, 7f)))
        assertFalse(WordTableWidths.matchesSavedTrailingOmissions(listOf(full, row(cell(1800), trailing.replace("dxa", "pct"))), listOf(90f, 2f)))
        assertFalse(WordTableWidths.matchesSavedTrailingOmissions(listOf(full, row(cell(1800), trailing.replace("w:w=\"40\"", "w:w=\"39\""))), listOf(90f, 2f)))
    }

    @Test
    fun `an exact full span cannot hide missing widths or active cell layout`() {
        val grid = listOf(40f, 60f)
        val span = cell(2000, span = 2)
        assertTrue(WordTableWidths.matchesExactSpanningGrid(listOf(row(span)), grid))
        assertFalse(WordTableWidths.matchesExactSpanningGrid(emptyList(), grid))
        for (invalid in listOf(
            row(span, "<w:gridAfter/>"),
            row(span.replace("w:val=\"2\"", "w:val=\"0\"")),
            row(span.replace("w:val=\"2\"", "w:val=\"invalid\"")),
            row(cell(2000, span = 2, properties = "<w:vMerge/>")),
            row(cell(2000, span = 2, properties = "<w:noWrap/>")),
            row(cell(2000, span = 2, properties = "<w:tcBorders/>")),
            row(span.replace("<w:p/>", "<w:tbl/>")),
            row(span.replace("w:w=\"2000\"", "w:w=\"bad\"")),
            row(cell(2000, span = 2, type = "pct")),
            row(cell(1999, span = 2)),
            row(cell(800)),
            row(cell(800) + span),
            row(span.replace(Regex("<w:tcW[^>]*/>"), "")),
        )) {
            assertFalse(WordTableWidths.matchesExactSpanningGrid(listOf(invalid), grid))
        }
    }

    @Test
    fun `legacy omitted cells remain at the saved edge and never resume an earlier grid after omission`() {
        val leading = """<w:gridBefore w:val="1"/><w:wBefore w:w="40" w:type="dxa"/>"""
        val trailing = """<w:gridAfter w:val="1"/><w:wAfter w:w="40" w:type="dxa"/>"""
        val full = row(cell(1840, span = 2))
        val omitted = row(cell(1800), leading)
        val grid = listOf(2f, 90f)
        assertTrue(WordTableWidths.matchesLegacyAnchorLeadingOmissions(listOf(full, omitted, omitted), grid))
        for (invalid in listOf(
            listOf(full),
            listOf(full, full),
            listOf(omitted, full),
            listOf(full, omitted, full),
            listOf(full, row(cell(1800), trailing)),
            listOf(full, row(cell(1800), trailing.substringAfter("/>"))),
            listOf(full, row(cell(1800), leading.replace("dxa", "pct"))),
            listOf(full, row(cell(1800), leading.replace("40", "39"))),
            listOf(full, row(cell(1799), leading)),
        )) {
            assertFalse(WordTableWidths.matchesLegacyAnchorLeadingOmissions(invalid, grid))
        }
        assertFalse(WordTableWidths.matchesLegacyAnchorLeadingOmissions(listOf(full, omitted), listOf(92f)))

        val original = row(cell(800) + cell(1040, span = 2))
        val short = row(cell(800) + cell(1000), trailing)
        val three = listOf(40f, 50f, 2f)
        assertTrue(WordTableWidths.matchesLegacyBorderlessOmissions(listOf(original, short), three))
        for (invalid in listOf(
            listOf(original, original),
            listOf(short, short),
            listOf(original, row(cell(800) + cell(1000), leading)),
            listOf(original, row(cell(800) + cell(1000), trailing.replace("40", "39"))),
            listOf(original, row(cell(800) + cell(1000), trailing.replace("dxa", "pct"))),
            listOf(original, row(cell(800, span = 2) + cell(1000), trailing)),
            listOf(original, row(cell(1800, span = 2), trailing)),
            listOf(original, row(cell(800) + cell(1000, properties = "<w:tcBorders/>"), trailing)),
        )) {
            assertFalse(WordTableWidths.matchesLegacyBorderlessOmissions(invalid, three))
        }
        assertFalse(WordTableWidths.matchesLegacyBorderlessOmissions(listOf(original, short), listOf(40f, 50f, 7f)))
    }

    private fun row(cells: String, properties: String = ""): XmlElement =
        xml.read("""<w:tr xmlns:w="$word"><w:trPr>$properties</w:trPr>$cells</w:tr>""".toByteArray())

    private fun cell(twips: Int, span: Int = 1, type: String = "dxa", properties: String = ""): String {
        val columnSpan = if (span > 1) """<w:gridSpan w:val="$span"/>""" else ""
        return """<w:tc><w:tcPr><w:tcW w:w="$twips" w:type="$type"/>$columnSpan$properties</w:tcPr><w:p/></w:tc>"""
    }
}
