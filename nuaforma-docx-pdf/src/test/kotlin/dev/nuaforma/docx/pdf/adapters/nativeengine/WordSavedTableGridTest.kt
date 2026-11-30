package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WordSavedTableGridTest {
    private val xml = ConversionXml(GenerationContext())
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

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

    private fun row(cells: String, properties: String = ""): XmlElement =
        xml.read("""<w:tr xmlns:w="$word"><w:trPr>$properties</w:trPr>$cells</w:tr>""".toByteArray())

    private fun cell(twips: Int, span: Int = 1, type: String = "dxa", properties: String = ""): String {
        val columnSpan = if (span > 1) """<w:gridSpan w:val="$span"/>""" else ""
        return """<w:tc><w:tcPr><w:tcW w:w="$twips" w:type="$type"/>$columnSpan$properties</w:tcPr><w:p/></w:tc>"""
    }
}
