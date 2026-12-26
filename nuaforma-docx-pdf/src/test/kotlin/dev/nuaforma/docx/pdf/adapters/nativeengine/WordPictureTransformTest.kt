package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfAlignment
import dev.nuaforma.pdf.PdfImageRun
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordPictureTransformTest {
    @Test
    fun `an asymmetric stored transform preserves the outer inline allocation`() {
        val source = requireNotNull(javaClass.getResourceAsStream("/picture-transform/a4-inline.docx")).use { it.readBytes() }
        val document = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(source)
        val picture = document.blocks.filterIsInstance<PdfParagraph>().flatMap { it.runs }.filterIsInstance<PdfImageRun>().single()
        assertEquals(96f, picture.image.width, .001f)
        assertEquals(96f * 96f / 99f, picture.image.height, .001f)
        assertEquals(96f, picture.image.height + picture.padding.bottom, .001f)
    }

    @Test
    fun `a stored crop keeps source fractions while the transformed image fits its inline viewport`() {
        val source = requireNotNull(javaClass.getResourceAsStream("/picture-transform/a4-inline.docx")).use { it.readBytes() }
        val parts = PdfFixture.unzip(source).toMutableMap()
        val name = "word/document.xml"
        val original = parts.getValue(name).decodeToString()
        val changed = original.replace("<a:stretch>", """<a:srcRect l="11000" t="12000" r="13000" b="14000"/><a:stretch>""")
        assertNotEquals(original, changed)
        parts[name] = changed.toByteArray()
        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
        val run = model.blocks.filterIsInstance<PdfParagraph>().flatMap { it.runs }.filterIsInstance<PdfImageRun>().single()
        assertEquals(96f, run.image.width, .001f)
        assertEquals(96f * 96f / 99f, run.image.height, .001f)
        assertEquals(.11f, run.image.crop.left, .001f)
        assertEquals(.12f, run.image.crop.top, .001f)
        assertEquals(.13f, run.image.crop.right, .001f)
        assertEquals(.14f, run.image.crop.bottom, .001f)
        assertEquals(96f, run.image.height + run.padding.bottom, .001f)
    }

    @Test
    fun `a centered paragraph keeps its trailing picture and saved line spacing`() {
        val source = requireNotNull(javaClass.getResourceAsStream("/picture-transform/a4-inline.docx")).use { it.readBytes() }
        val parts = PdfFixture.unzip(source)
        val part = "word/document.xml"
        val original = parts.getValue(part).decodeToString()
        val options = RegexOption.DOT_MATCHES_ALL
        val drawing = requireNotNull(Regex("""<w:drawing>.*?</w:drawing>""", options).find(original)).value
        val section = requireNotNull(Regex("""<w:sectPr\b.*?</w:sectPr>""", options).find(original)).value
        val paragraph = """<w:p><w:pPr><w:spacing w:line="360" w:lineRule="auto"/><w:jc w:val="center"/></w:pPr>
            <w:r><w:t>Centered inline picture</w:t></w:r><w:r>$drawing</w:r></w:p>"""
        val xml = original.substringBefore("<w:body>") + "<w:body>$paragraph$section</w:body></w:document>"
        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }
            .read(PdfFixture.zip(parts + (part to xml.toByteArray())))
        val body = model.blocks.filterIsInstance<PdfParagraph>().single()
        assertEquals(PdfAlignment.CENTER, body.format.alignment)
        assertEquals(1.5f, body.format.automaticLineSpacing?.multiple)
        assertNotNull(body.pictureSpacingStyle)
        assertEquals("Centered inline picture", (body.runs.first() as PdfTextRun).text)
        assertInstanceOf(PdfImageRun::class.java, body.runs.last())
    }

    @Test
    fun `an inherited spacing multiple keeps the same separate font metrics as direct image spacing`() {
        val source = requireNotNull(javaClass.getResourceAsStream("/picture-transform/a4-inline.docx")).use { it.readBytes() }
        val parts = PdfFixture.unzip(source)
        val document = "word/document.xml"
        val styles = "word/styles.xml"
        val original = parts.getValue(document).decodeToString()
        val options = RegexOption.DOT_MATCHES_ALL
        val drawing = requireNotNull(Regex("""<w:drawing>.*?</w:drawing>""", options).find(original)).value
            .replace(Regex("""cy="[0-9]+"""") , """cy="8623300"""")
        val section = requireNotNull(Regex("""<w:sectPr\b.*?</w:sectPr>""", options).find(original)).value
        val spacing = """<w:spacing w:line="276" w:lineRule="auto"/>"""
        val inherited = """<w:style w:type="paragraph" w:styleId="ImageLeading">
            <w:name w:val="Image Leading"/><w:pPr>$spacing</w:pPr></w:style>"""
        val declared = parts.getValue(styles).decodeToString().replace("</w:styles>", "$inherited</w:styles>")
        assertTrue(declared.contains("ImageLeading"))
        fun read(properties: String): PdfParagraph {
            val paragraph = "<w:p><w:pPr>$properties</w:pPr><w:r>$drawing</w:r></w:p>"
            val xml = original.substringBefore("<w:body>") + "<w:body>$paragraph$section</w:body></w:document>"
            return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }
                .read(PdfFixture.zip(parts + (document to xml.toByteArray()) + (styles to declared.toByteArray())))
                .blocks.filterIsInstance<PdfParagraph>().single()
        }
        val immediate = read(spacing)
        val throughStyle = read("""<w:pStyle w:val="ImageLeading"/>""")
        assertEquals(1.15f, throughStyle.format.automaticLineSpacing?.multiple)
        assertNotNull(throughStyle.pictureSpacingStyle)
        assertEquals(immediate.pictureSpacingStyle, throughStyle.pictureSpacingStyle)
    }

    @Test
    fun `a fixed-height body cell preserves a single inline picture`() {
        val source = requireNotNull(javaClass.getResourceAsStream("/picture-transform/a4-inline.docx")).use { it.readBytes() }
        val parts = PdfFixture.unzip(source)
        val part = "word/document.xml"
        val original = parts.getValue(part).decodeToString()
        val options = RegexOption.DOT_MATCHES_ALL
        val drawing = requireNotNull(Regex("""<w:drawing>.*?</w:drawing>""", options).find(original)).value
        val section = requireNotNull(Regex("""<w:sectPr\b.*?</w:sectPr>""", options).find(original)).value
        val cell = """<w:p><w:pPr><w:jc w:val="right"/></w:pPr><w:r>$drawing</w:r></w:p>"""
        val table = """<w:tbl><w:tblPr><w:tblW w:w="4000" w:type="dxa"/><w:tblLayout w:type="fixed"/>
            <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="0" w:type="dxa"/>
            <w:bottom w:w="0" w:type="dxa"/><w:right w:w="0" w:type="dxa"/></w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="4000"/></w:tblGrid><w:tr><w:trPr><w:trHeight w:hRule="exact" w:val="3000"/></w:trPr>
            <w:tc><w:tcPr><w:tcW w:w="4000" w:type="dxa"/></w:tcPr>$cell</w:tc></w:tr></w:tbl>"""
        fun read(content: String): PdfTable {
            val xml = original.substringBefore("<w:body>") + "<w:body>$content$section</w:body></w:document>"
            return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }
                .read(PdfFixture.zip(parts + (part to xml.toByteArray()))).blocks.filterIsInstance<PdfTable>().single()
        }
        val row = read(table).rows.single()
        assertNotNull(row.exactHeight)
        assertFalse(row.allowSplit)
        val paragraph = row.cells.single().blocks.single() as PdfParagraph
        assertEquals(PdfAlignment.RIGHT, paragraph.format.alignment)
        assertEquals(96f, (paragraph.runs.single() as PdfImageRun).image.width, .001f)
        assertThrows(NativeDocxReadException::class.java) {
            read(table.replace(cell, cell.replace("</w:p>", "<w:r><w:t>Caption</w:t></w:r></w:p>")))
        }
    }

    @Test
    fun `a uniformly resized logo fills its outer inline allocation`() {
        val transform = requireNotNull(WordPictureTransform.fit("1219200", "609600", "1524000", "762000"))
        assertEquals(96f, transform.width, .001f)
        assertEquals(48f, transform.height, .001f)
        assertEquals(0f, transform.blankRight, .001f)
        assertEquals(0f, transform.blankBottom, .001f)
    }

    @Test
    fun `whole EMU rounding does not leave blank space in a uniformly resized picture`() {
        val rounded = requireNotNull(WordPictureTransform.fit("2400001", "1600001", "3000000", "2000000"))
        assertEquals(2400001f / 12_700f, rounded.width)
        assertEquals(1600001f / 12_700f, rounded.height)
        assertEquals(0f, rounded.blankRight)
        assertEquals(0f, rounded.blankBottom)

        val asymmetric = requireNotNull(WordPictureTransform.fit("2400001", "1600040", "3000000", "2000000"))
        assertTrue(asymmetric.blankBottom > .003f)
        assertEquals(0f, asymmetric.blankRight)
    }

    @Test
    fun `invalid and excessively different dimensions do not qualify for aspect fitting`() {
        val outer = "1219200"
        assertNull(WordPictureTransform.fit(outer, outer, "0", outer))
        assertNull(WordPictureTransform.fit(outer, outer, "not-a-size", outer))
        assertNull(WordPictureTransform.fit(outer, outer, outer, "1524000"))
    }
}
