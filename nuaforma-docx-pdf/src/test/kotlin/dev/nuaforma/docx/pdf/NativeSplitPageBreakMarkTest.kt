package dev.nuaforma.docx.pdf

import org.apache.pdfbox.Loader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class NativeSplitPageBreakMarkTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `Word terminal page break carries its paragraph mark onto the next page`() {
        val support = NativeWordFeatureSupport(temporary)
        val words = Regex("BEFORE_BREAK|AFTER_BREAK|AFTER_PARAGRAPH")
        for ((middle, mode) in listOf(false to 12, true to 12, false to 15)) {
            val positions = listOf(false, true).map { split ->
                Loader.loadPDF(support.generate(fixture(split, middle, mode), "pdfa-3b")).use { pdf ->
                    assertEquals(2, pdf.numberOfPages)
                    support.positions(pdf, words)
                }
            }
            assertEquals(positions[0].getValue("1:BEFORE_BREAK").x, positions[1].getValue("1:BEFORE_BREAK").x)
            if (middle || mode == 15) assertEquals(positions[0], positions[1])
            else {
                val advance = positions[1].getValue("2:AFTER_BREAK").y - positions[0].getValue("2:AFTER_BREAK").y
                assertTrue(advance in 21f..22f, "Expected the height of the 16-point paragraph mark, got $advance")
            }
        }
    }

    @Test
    fun `a compressed standalone break advances the page without inserting a line`() {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(fixture(split = false, middle = false, mode = 15)).toMutableMap()
        val xml = parts.getValue("word/document.xml").decodeToString()
        val before = "<w:p><w:r><w:t>BEFORE_BREAK</w:t></w:r></w:p>"
        val after = "<w:r><w:t>AFTER_BREAK</w:t></w:r>"
        val compressed = """<w:p><w:pPr><w:spacing w:after="200" w:line="2" w:lineRule="auto"/></w:pPr>
            <w:r><w:br w:type="page"/></w:r></w:p><w:p>$after</w:p>"""
        val explicit = "<w:p><w:pPr><w:pageBreakBefore/></w:pPr>$after</w:p>"
        val positions = listOf(explicit, compressed).map { variant ->
            val body = xml.substringBefore("<w:body>") + "<w:body>" + before + variant + "<w:sectPr>" + xml.substringAfter("<w:sectPr>")
            parts["word/document.xml"] = body.toByteArray()
            Loader.loadPDF(support.generate(PdfFixture.zip(parts), "standard")).use { pdf ->
                assertEquals(2, pdf.numberOfPages)
                support.positions(pdf, Regex("BEFORE_BREAK|AFTER_BREAK"))
            }
        }
        assertEquals(setOf("1:BEFORE_BREAK", "2:AFTER_BREAK"), positions.first().keys)
        assertEquals(positions.first(), positions.last())
    }

    private fun fixture(split: Boolean, middle: Boolean, mode: Int): ByteArray = PdfFixture.zip(PdfFixture.parts().apply {
        val before = """<w:r><w:t>BEFORE_BREAK</w:t><w:br w:type="page"/></w:r>"""
        val after = "<w:r><w:t>AFTER_BREAK</w:t></w:r>"
        val paragraph = """<w:p><w:pPr><w:spacing w:before="0" w:after="0"/>
            <w:rPr><w:sz w:val="32"/></w:rPr></w:pPr>$before${if (middle) after else ""}</w:p>"""
        val following = if (middle) "<w:r><w:t>AFTER_PARAGRAPH</w:t></w:r>" else after
        this["word/document.xml"] = """<w:document xmlns:w="${PdfFixture.W}"><w:body>$paragraph
            <w:p><w:pPr><w:spacing w:before="0" w:after="0"/></w:pPr>$following</w:p>
            <w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134"/>
            </w:sectPr></w:body></w:document>""".toByteArray()
        this["word/styles.xml"] = getValue("word/styles.xml").decodeToString()
            .replace("DejaVu Sans", "Liberation Sans").replace("w:val=\"22\"", "w:val=\"20\"").toByteArray()
        this["word/settings.xml"] = """<w:settings xmlns:w="${PdfFixture.W}"><w:compat>
            <w:displayHangulFixedWidth/><w:splitPgBreakAndParaMark w:val="${if (split) 1 else 0}"/>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="$mode"/>
            </w:compat></w:settings>""".toByteArray()
        this["word/_rels/document.xml.rels"] = getValue("word/_rels/document.xml.rels").decodeToString()
            .replace("</Relationships>", """<Relationship Id="settings"
                Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/></Relationships>""")
            .toByteArray()
        this["[Content_Types].xml"] = getValue("[Content_Types].xml").decodeToString()
            .replace("</Types>", """<Override PartName="/word/settings.xml"
                ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/></Types>""").toByteArray()
    })
}
