package dev.nuaforma.docx.pdf.ownengine

import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class OwnEngineParagraphSpacingTest {
    private val cases = listOf("a4-html", "a4-fixed", "letter-html", "letter-fixed", "legacy-html", "legacy-fixed", "a4-fixed-edges", "legacy-fixed-edges")

    private fun source(name: String) = WordLayoutOracle.resource("/paragraph-spacing/$name/source.docx")

    private fun read(name: String) = OwnEngineDocxReader().read(source(name))

    private fun paragraphs(name: String) = read(name).blocks.filterIsInstance<PdfParagraph>().associateBy {
        it.runs.filterIsInstance<PdfTextRun>().joinToString("") { r -> r.text }.substringBefore(' ')
    }

    @Test fun `automatic flags cascade separately from physical gaps and contextual spacing wins`() {
        val html = paragraphs("a4-html")
        for (id in listOf("A00", "S01", "S02", "D01")) {
            assertEquals(14f, html.getValue(id).spaceBefore, id)
            assertEquals(14f, html.getValue(id).spaceAfter, id)
            assertTrue(html.getValue(id).format.collapseSpacing)
        }
        assertEquals(3f, html.getValue("S03").spaceBefore)
        assertEquals(6f, html.getValue("S03").spaceAfter)
        assertEquals(0f, html.getValue("C01").spaceAfter)
        assertEquals(0f, html.getValue("C02").spaceBefore)
        val fixed = paragraphs("a4-fixed")
        assertEquals(40f, fixed.getValue("A01").spaceBefore)
        assertEquals(40f, fixed.getValue("A02").spaceAfter)
        assertEquals(0f, fixed.getValue("S02").spaceBefore)
        assertEquals(5f, fixed.getValue("D01").spaceBefore)
        assertEquals(10f, fixed.getValue("D01").spaceAfter)
        assertTrue(fixed.values.none { it.format.collapseSpacing })
        assertTrue(html.getValue("P00").spacing.suppressBeforeAtForcedPageStart)
        assertFalse(paragraphs("legacy-html").getValue("P00").spacing.suppressBeforeAtForcedPageStart)
    }

    @Test fun `eight independent Word exports qualify page edges inheritance physical sums and table edges`() {
        for (name in cases) WordLayoutOracle.qualify("paragraph-spacing", name, 2, Regex("^([ABSCMDPT][0-9]{2,3})\\b"),
            listOf("A00" to "B00", "B00" to "A01", "A02" to "B02", "S01" to "S02", "S02" to "S03",
                "C01" to "C02", "D01" to "D02", "M01" to "M02", "P01" to "T000", "T000" to "T001",
                "T002" to "T100", "T102" to "P02"))
    }

    @Test fun `legacy Word preserves same style gaps only inside table cells with the switch enabled`() {
        fun model(mode: String?, enabled: Boolean): PdfDocument {
            val parts = PdfFixture.parts()
            val document = "word/document.xml"
            val styles = "word/styles.xml"
            val relationships = "word/_rels/document.xml.rels"
            val contentTypes = "[Content_Types].xml"
            val contextual = """<w:style w:type="paragraph" w:styleId="ContextProof"><w:name w:val="Context Proof"/>
                <w:basedOn w:val="Normal"/><w:pPr><w:spacing w:before="200" w:after="320" w:line="280" w:lineRule="exact"/>
                <w:contextualSpacing/></w:pPr></w:style>"""
            parts[styles] = parts.getValue(styles).decodeToString().replace("</w:styles>", "$contextual</w:styles>").toByteArray()
            val relation = """<Relationship Id="settings" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/>"""
            parts[relationships] = parts.getValue(relationships).decodeToString()
                .replace("</Relationships>", "$relation</Relationships>").toByteArray()
            val contentType = """<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/>"""
            parts[contentTypes] = parts.getValue(contentTypes).decodeToString().replace("</Types>", "$contentType</Types>").toByteArray()
            val version = mode?.let { """<w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="$it"/>""" }.orEmpty()
            parts["word/settings.xml"] = """<w:settings xmlns:w="${PdfFixture.W}"><w:compat>
                <w:allowSpaceOfSameStyleInTable w:val="$enabled"/>$version</w:compat></w:settings>""".toByteArray()

            fun paragraph(label: String) = """<w:p><w:pPr><w:pStyle w:val="ContextProof"/></w:pPr><w:r><w:t>$label</w:t></w:r></w:p>"""
            val table = """<w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4000"/><w:tblLayout w:type="fixed"/><w:tblCellMar>
                <w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>
                <w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar></w:tblPr>
                <w:tblGrid><w:gridCol w:w="4000"/></w:tblGrid><w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="4000"/></w:tcPr>
                ${paragraph("Cell first")}${paragraph("Cell second")}</w:tc></w:tr></w:tbl>"""
            val original = parts.getValue(document).decodeToString()
            parts[document] = (original.substringBefore("<w:body>") + "<w:body>" + paragraph("Body first") + paragraph("Body second") +
                table + "<w:sectPr>" + original.substringAfter("<w:sectPr>")).toByteArray()
            return OwnEngineDocxReader("DejaVu Sans").read(PdfFixture.zip(parts))
        }

        for (mode in listOf(null, "12", "14", "15")) for (enabled in listOf(true, false)) {
            val pdf = model(mode, enabled)
            val body = pdf.blocks.filterIsInstance<PdfParagraph>()
            val cells = pdf.blocks.filterIsInstance<PdfTable>().single().rows.single().cells.single().blocks.filterIsInstance<PdfParagraph>()
            assertEquals(0f, body[0].spaceAfter)
            assertEquals(0f, body[1].spaceBefore)
            assertEquals(if (enabled && mode != "15") 16f else 0f, cells[0].spaceAfter)
            assertEquals(if (enabled && mode != "15") 10f else 0f, cells[1].spaceBefore)
        }
    }

    @Test fun `invalid flags and line-unit gaps fail instead of changing layout`() {
        for (replacement in listOf("w:beforeAutospacing=\"invalid\"", "w:beforeLines=\"-1\"", "w:afterLines=\"invalid\"")) {
            val bytes = ByteArrayOutputStream().also { buffer -> ZipOutputStream(buffer).use { output ->
                ZipInputStream(source("a4-html").inputStream()).use { input ->
                    while (true) {
                        val entry = input.nextEntry ?: break
                        val content = input.readBytes()
                        output.putNextEntry(ZipEntry(entry.name))
                        output.write(if (entry.name == "word/document.xml") content.decodeToString()
                            .replace("w:beforeAutospacing=\"1\"", replacement).toByteArray() else content)
                        output.closeEntry()
                    }
                }
            } }.toByteArray()
            assertThrows(IllegalArgumentException::class.java) { OwnEngineDocxReader().read(bytes) }
        }
    }

}
