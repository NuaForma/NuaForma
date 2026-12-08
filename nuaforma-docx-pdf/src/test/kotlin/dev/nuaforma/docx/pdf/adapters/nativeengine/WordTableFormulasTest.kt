package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class WordTableFormulasTest {
    private val context = GenerationContext()
    private val xml = ConversionXml(context)
    private val namespace = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val grid = "<w:tblGrid><w:gridCol/><w:gridCol/><w:gridCol/></w:tblGrid>"

    private fun cell(text: String) = "<w:tc><w:p><w:r><w:t>$text</w:t></w:r></w:p></w:tc>"

    private fun field(instruction: String) = """<w:fldSimple w:instr="$instruction"><w:r><w:t>9999</w:t></w:r></w:fldSimple>"""

    private fun table(rows: String, columns: String = grid) = "<w:tbl>$columns$rows</w:tbl>"

    private fun row(vararg cells: String) = cells.joinToString("", "<w:tr>", "</w:tr>")

    private fun body(content: String) = xml.read("""<w:body xmlns:w="$namespace">$content</w:body>""".toByteArray())

    private fun formulas(root: XmlElement, decimal: String = ".", focus: (XmlElement) -> Unit = {}) =
        WordTableFormulas(root, decimal, context, focus) { throw IllegalArgumentException(it) }

    @Test
    fun `locale grouping cached dependencies empty input and half-up number pictures are independent`() {
        val source = body(table(
            row(cell("1.234,555"), cell("-10,1"), "<w:tc><w:p>${field("=sum(left)")}</w:p></w:tc>") +
                row(cell("label"), cell(""), "<w:tc><w:p>${field("""=C1+B2 \# &quot;€#.##0,00&quot;""")}</w:p></w:tc>") +
                row(cell("label"), cell(""), "<w:tc><w:p>${field("=SUM(LEFT)")}</w:p></w:tc>"),
        ))
        val fields = source.descendants().filter { it.name.localPart == "fldSimple" }.toList()
        val focus = mutableListOf<XmlElement>()
        val reader = formulas(source, ",", focus::add)
        assertEquals("€1.224,46", reader.render(fields[1]))
        assertEquals(fields[1], focus.last())
        assertEquals("1224,455", reader.render(fields[0]))
        assertEquals("0", reader.render(fields[2]))
    }

    @Test
    fun `unsupported number formats merged references and active operands are rejected`() {
        val cases = listOf(
            Triple(cell("3"), "=C2 + B1", grid),
            Triple(cell("3"), "=D1 + B1", grid),
            Triple(cell("3"), """=SUM(LEFT) \# &quot;0.##&quot;""", grid),
            Triple(cell("3"), "=SUM(LEFT)", ""),
            Triple(cell("3"), "=SUM(LEFT)", "<w:tblGrid><w:gridCol/></w:tblGrid>"),
            Triple(cell("3").replace("<w:tc>", "<w:tc><w:tcPr><w:vMerge/></w:tcPr>"), "=SUM(LEFT)", grid),
            Triple(cell("3").replace("<w:tc>", "<w:tc><w:tcPr><w:hMerge/></w:tcPr>"), "=SUM(LEFT)", grid),
            Triple(cell("3").replace("<w:tc>", "<w:tc><w:tcPr><w:gridSpan w:val=\"2\"/></w:tcPr>"), "=SUM(LEFT)", grid),
            Triple(cell("8%"), "=A1 + B1", grid),
            Triple(cell("1,23"), "=A1 + B1", grid),
            Triple(cell("3").replace("</w:tc>", "<w:p/></w:tc>"), "=A1 + B1", grid),
            Triple(cell("3").replace("</w:r>", "<w:drawing/></w:r>"), "=A1 + B1", grid),
            Triple(cell("3").replace("</w:p>", "<w:hyperlink/></w:p>"), "=A1 + B1", grid),
        )
        for ((operand, instruction, columns) in cases) {
            val root = body(table(row(operand, cell("2"), "<w:tc><w:p>${field(instruction)}</w:p></w:tc>"), columns))
            val target = root.descendants().single { it.name.localPart == "fldSimple" }
            assertThrows(IllegalArgumentException::class.java, { formulas(root).render(target) }, "$operand $instruction")
        }
    }
}
