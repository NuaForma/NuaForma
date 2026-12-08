package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.PdfPreferredWidth
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordTableWidthSyntaxTest {
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val xml = ConversionXml(GenerationContext())

    private fun node(value: String, unit: String) = xml.read(
        """<w:tblW xmlns:w="$word" w:w="$value" w:type="$unit"/>""".toByteArray())

    private fun reject(node: XmlElement, message: String): Nothing = throw NativeDocxReadException(message, "word/document.xml")

    @Test
    fun `literal percentages and positive decimal twips preserve qualified Word preferences`() {
        assertEquals(PdfPreferredWidth.percent(100f), WordTableWidths.preferred(node("100%", "pct"), ::reject))
        assertEquals(PdfPreferredWidth.percent(33.3f), WordTableWidths.preferred(node("33.3%", "pct"), ::reject))
        assertEquals(PdfPreferredWidth.percent(33.3f), WordTableWidths.preferred(node("1665.0", "pct"), ::reject))
        assertEquals(PdfPreferredWidth.points(512f), WordTableWidths.preferred(node("10240.0", "dxa"), ::reject))
        assertEquals(PdfPreferredWidth.points(61.4f), WordTableWidths.preferred(node("1228.8", "dxa"), ::reject))
        assertNull(WordTableWidths.preferred(node("0.0", "auto"), ::reject))
        assertNull(WordTableWidths.preferred(node("0", "nil"), ::reject))
    }

    @Test
    fun `canonicalization is idempotent and retains the source caller bytes`() {
        val original = """<w:tblPr xmlns:w="$word"><w:tblW w:w="100%" w:type="pct"/></w:tblPr>""".toByteArray()
        val before = original.copyOf()
        val root = xml.read(original)
        assertTrue(WordTableWidths.normalizeSource(root, ::reject))
        assertEquals("5000", root.elements().single().attribute(word, "w"))
        assertEquals("pct", root.elements().single().attribute(word, "type"))
        assertFalse(WordTableWidths.normalizeSource(root, ::reject))
        assertArrayEquals(before, original)
    }

    @Test
    fun `two identical table layout declarations normalize to one`() {
        for (type in listOf("fixed", "autofit")) {
            val layout = """<w:tblLayout w:type="$type"/>"""
            val root = xml.read("""<w:tblPr xmlns:w="$word">$layout$layout</w:tblPr>""".toByteArray())
            assertTrue(WordTableWidths.normalizeSource(root, ::reject))
            assertEquals(type, root.elements().single().attribute(word, "type"))
            assertFalse(WordTableWidths.normalizeSource(root, ::reject))
        }
    }

    @Test
    fun `consistent flat row preferences can redistribute the same total fixed grid width`() {
        fun row(second: Int, total: Int = 4000, extra: String = ""): XmlElement {
            val cells = listOf(total - second, second).joinToString("") { width ->
                """<w:tc><w:tcPr><w:tcW w:type="dxa" w:w="$width"/>$extra</w:tcPr><w:p/></w:tc>"""
            }
            return xml.read("""<w:tr xmlns:w="$word">$cells</w:tr>""".toByteArray())
        }
        val saved = listOf(100f, 100f)
        val original = row(1400)
        assertEquals(listOf(130f, 70f), WordTableWidths.commonPhysicalGrid(listOf(original, row(1400)), saved))
        assertNull(WordTableWidths.commonPhysicalGrid(listOf(original, row(1600)), saved))
        assertNull(WordTableWidths.commonPhysicalGrid(listOf(row(1400, total = 4100)), saved))
        assertNull(WordTableWidths.commonPhysicalGrid(listOf(row(1400, extra = """<w:gridSpan w:val="2"/>""")), saved))
    }

    @Test
    fun `malformed spellings unsupported precision and out of range values reject before normalization`() {
        for ((value, unit) in listOf("-1" to "dxa", "1e3" to "dxa", ".5" to "dxa", "288000.1" to "dxa",
            "1%" to "dxa", "100.000001%" to "pct", "0.01%" to "pct", "5001.0" to "pct", "0.1" to "auto")) {
            assertThrows(NativeDocxReadException::class.java) { WordTableWidths.preferred(node(value, unit), ::reject) }
        }
        for (content in listOf("""<w:tblW w:w="100%" w:type="pct" extra="1"/>""",
            """<w:tblW w:w="100%" w:type="pct"/><w:tblW w:w="5000" w:type="pct"/>""",
            """<w:tblLayout w:type="fixed"/><w:tblLayout w:type="autofit"/>""",
            """<w:tblLayout w:type="fixed"/><w:tblLayout w:type="fixed" extra="1"/>""",
            """<w:tblW w:w="100%" w:type="pct">text</w:tblW>""")) {
            val root = xml.read("""<w:tblPr xmlns:w="$word">$content</w:tblPr>""".toByteArray())
            assertThrows(NativeDocxReadException::class.java) { WordTableWidths.normalizeSource(root, ::reject) }
        }
    }

    @Test
    fun `saved percentage rows must corroborate every complete cell or span in the grid`() {
        fun row(content: String, properties: String = "") = xml.read(
            """<w:tr xmlns:w="$word">$properties$content</w:tr>""".toByteArray(),
        )
        fun cell(width: String) = """<w:tc><w:tcPr><w:tcW w:type="pct" w:w="$width"/></w:tcPr><w:p/></w:tc>"""
        val first = cell("2000")
        val second = cell("3000")
        val complete = first + second
        val widths = listOf(80f, 120f)
        assertTrue(WordTableWidths.matchesSavedPercentageGrid(listOf(row(complete)), widths))
        assertTrue(WordTableWidths.matchesSavedPercentageGrid(listOf(row(
            cell("5000").replace("</w:tcPr>", """<w:gridSpan w:val="2"/></w:tcPr>"""),
        )), widths))
        val badRows = listOf(
            row(first),
            row(complete + first),
            row(second + first),
            row(complete, "<w:tblPrEx/>"),
            row(complete, """<w:trPr><w:gridAfter w:val="1"/></w:trPr>"""),
            row(first.replace("w:type=\"pct\"", "w:type=\"dxa\"") + second),
            row(first.replace("w:w=\"2000\"", "") + second),
            row(first.replace("<w:p/>", "<w:tbl/>") + second),
            row(first.replace("</w:tcPr>", """<w:gridSpan w:val="3"/></w:tcPr>""") + second),
            row(first.replace("</w:tcPr>", """<w:gridSpan w:val="0"/></w:tcPr>""") + second),
            row(first.replace("</w:tcPr>", """<w:gridSpan w:val="bad"/></w:tcPr>""") + second),
        ) + listOf("0", "5001", "unknown").map { row(cell(it) + second) }
        assertFalse(WordTableWidths.matchesSavedPercentageGrid(emptyList(), widths))
        for (invalid in badRows) {
            assertFalse(WordTableWidths.matchesSavedPercentageGrid(listOf(row(complete), invalid), widths))
        }
    }

    @Test
    fun `a missing saved grid needs equal bounded physical rows`() {
        fun row(widths: List<Int>): XmlElement {
            val cells = widths.joinToString("") { """<w:tc><w:tcPr><w:tcW w:type="dxa" w:w="$it"/></w:tcPr><w:p/></w:tc>""" }
            return xml.read("""<w:tr xmlns:w="$word">$cells</w:tr>""".toByteArray())
        }
        val first = row(listOf(1600, 2400))
        assertEquals(listOf(80f, 120f), WordTableWidths.gridFromPhysicalRows(listOf(first, first)))
        assertNull(WordTableWidths.gridFromPhysicalRows(emptyList()))
        assertNull(WordTableWidths.gridFromPhysicalRows(listOf(row(emptyList()))))
        assertNull(WordTableWidths.gridFromPhysicalRows(listOf(row(List(17) { 200 }))))
        assertNull(WordTableWidths.gridFromPhysicalRows(listOf(row(listOf(144001, 144001)))))
        assertNull(WordTableWidths.gridFromPhysicalRows(listOf(row(listOf(0, 2400)))))
        assertNull(WordTableWidths.gridFromPhysicalRows(listOf(first, row(listOf(2000, 2000)))))
    }

    @Test
    fun `row justification and table cell toggles are normalized only when structurally unambiguous`() {
        fun source(data: String) = xml.read("""<w:root xmlns:w="$word" xmlns:o="urn:other">$data</w:root>""".toByteArray())
        val data = source("""<w:tcPr><w:noWrap w:val="1"/><w:hideMark w:val="off"/></w:tcPr>
            <w:tblPrEx><w:jc w:val="right"/></w:tblPrEx>""")
        assertTrue(WordTableWidths.normalizeSource(data, ::reject))
        val props = data.elements().first().elements()
        assertEquals(listOf("true", "false"), props.map { it.attribute(word, "val") })
        assertFalse(WordTableWidths.normalizeSource(data, ::reject))
        for (markup in listOf(
            """<w:tblPrEx><w:jc w:val="left"/><w:jc w:val="right"/></w:tblPrEx>""",
            """<w:tblPrEx><o:jc w:val="left"/></w:tblPrEx>""",
            """<w:tblPrEx><w:jc w:val="both"/></w:tblPrEx>""",
            """<w:tblPrEx><w:jc w:val="left"><w:foo/></w:jc></w:tblPrEx>""",
            """<w:tcPr><w:noWrap/><w:noWrap w:val="off"/></w:tcPr>""",
            """<w:tcPr><w:hideMark w:val="unknown"/></w:tcPr>""",
            """<w:tcPr><o:hideMark w:val="false"/></w:tcPr>""",
            """<w:tcPr><w:tcW w:type="dxa"/></w:tcPr>""",
            """<w:tcPr><w:tcW w:type="none" w:w="20"/></w:tcPr>""",
            """<w:tcPr><w:tcW w:type="pct" w:w="5001"/></w:tcPr>""",
            """<w:tblPr><w:tblW w:type="pct" w:w="10001"/></w:tblPr>""",
            """<w:tblPr><w:tblLayout w:type="floating"/></w:tblPr>""",
        )) {
            assertThrows(NativeDocxReadException::class.java, {
                WordTableWidths.normalizeSource(source(markup), ::reject)
            }, markup)
        }
        assertEquals(125f, WordTableWidths.overwidePercentage(node("125%", "pct"), ::reject))
        assertNull(WordTableWidths.overwidePercentage(node("100%", "pct"), ::reject))
        assertNull(WordTableWidths.overwidePercentage(node("1500", "dxa"), ::reject))
        assertNull(WordTableWidths.overwidePercentage(null, ::reject))
    }
}
