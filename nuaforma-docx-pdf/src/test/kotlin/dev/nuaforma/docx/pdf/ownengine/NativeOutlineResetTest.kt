package dev.nuaforma.docx.pdf.ownengine

import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfSemanticRole
import dev.nuaforma.pdf.PdfTable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class NativeOutlineResetTest {
    @Test
    fun `direct body level in a cell clears the inherited heading without changing its text styling`() {
        val parts = PdfFixture.parts()
        val styles = "word/styles.xml"
        val headingStyle = """<w:style w:type="paragraph" w:styleId="TableHeading"><w:name w:val="Table Heading"/>
            <w:basedOn w:val="Normal"/><w:pPr><w:outlineLvl w:val="1"/></w:pPr>
            <w:rPr><w:b/></w:rPr></w:style>"""
        parts[styles] = parts.getValue(styles).decodeToString().replace("</w:styles>", "$headingStyle</w:styles>").toByteArray()
        val cell = """<w:tc><w:tcPr><w:tcW w:w="4000" w:type="dxa"/></w:tcPr>
            <w:p><w:pPr><w:pStyle w:val="TableHeading"/>%s</w:pPr><w:r><w:t>Cell text</w:t></w:r></w:p></w:tc>"""
        val table = """<w:tbl><w:tblPr><w:tblW w:w="4000" w:type="dxa"/><w:tblLayout w:type="fixed"/>
            <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:bottom w:w="0" w:type="dxa"/>
            <w:left w:w="108" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="4000"/></w:tblGrid><w:tr>${cell.format("")}</w:tr>
            <w:tr>${cell.format("""<w:outlineLvl w:val="9"/>""")}</w:tr></w:tbl>"""
        val document = "word/document.xml"
        parts[document] = parts.getValue(document).decodeToString().replace("<w:sectPr>", "$table<w:sectPr>").toByteArray()
        val actual = OwnEngineDocxReader("DejaVu Sans").read(PdfFixture.zip(parts)).blocks.filterIsInstance<PdfTable>().single()
        val (heading, body) = actual.rows.map { it.cells.single().blocks.single() as PdfParagraph }
        assertEquals(1, heading.format.outlineLevel)
        assertEquals(PdfSemanticRole.HEADING, heading.semantics?.role)
        assertNull(body.format.outlineLevel)
        assertEquals(PdfSemanticRole.PARAGRAPH, body.semantics?.role)
        assertEquals(heading.runs, body.runs)
    }

    @Test
    fun `a derived body style removes the inherited heading level`() {
        val bytes = requireNotNull(javaClass.getResourceAsStream("/own-engine-references/a4/source.docx")).use { it.readBytes() }
        val parts = PdfFixture.unzip(bytes).toMutableMap()
        val styles = "word/styles.xml"
        val document = "word/document.xml"
        val previous = parts.getValue(document).decodeToString()
        val changed = previous.replaceFirst("<w:pStyle w:val=\"Heading2\"/>", "<w:pStyle w:val=\"BodyFromHeading\"/>")
        check(previous != changed)

        val declaration = """<w:style w:type="paragraph" w:styleId="BodyFromHeading"><w:name w:val="Body From Heading"/><w:basedOn w:val="Heading2"/><w:pPr><w:outlineLvl w:val="9"/></w:pPr></w:style>"""
        val existingStyles = parts.getValue(styles).decodeToString()
        check("</w:styles>" in existingStyles)
        parts[styles] = existingStyles.replace("</w:styles>", declaration + "</w:styles>").toByteArray()
        parts[document] = changed.toByteArray()

        val reader = OwnEngineDocxReader()
        val original = reader.read(bytes).blocks.filterIsInstance<PdfParagraph>()
        val modified = reader.read(PdfFixture.zip(parts)).blocks.filterIsInstance<PdfParagraph>()
        assertEquals(original.size, modified.size)
        assertEquals(original.count { it.format.outlineLevel == 1 } - 1, modified.count { it.format.outlineLevel == 1 })
        assertEquals(original.count { it.format.outlineLevel == 0 }, modified.count { it.format.outlineLevel == 0 })
    }
}
