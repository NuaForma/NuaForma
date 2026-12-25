package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfAlignment
import dev.nuaforma.pdf.PdfBoxAnchor
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTextBox
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NativeCellTextFrameTest {
    @Test
    fun `a fixed callout preserves its cell paragraph and column relative positioning`() {
        val cell = read(relativeWidth = 0).rows.single().cells.single()
        assertEquals(2, cell.blocks.size)
        val paragraph = cell.blocks[0] as PdfParagraph
        val frame = cell.blocks[1] as PdfTextBox
        assertEquals("Cell text", paragraph.runs.filterIsInstance<PdfTextRun>().single().text)
        assertEquals("Callout text", frame.paragraphs.single().runs.filterIsInstance<PdfTextRun>().single().text)
        assertEquals(PdfBoxAnchor.PARAGRAPH, frame.anchor)
        assertEquals(28f, frame.left)
        assertEquals(19f, frame.top)
        assertNotNull(frame.backgroundPath)
    }

    @Test
    fun `a frame outside the cell layout cannot silently become an in-cell overlay`() {
        val error = assertThrows(NativeDocxReadException::class.java) { read(layoutInCell = false) }
        assertEquals("Cell text frames require a foreground in-cell anchor without wrapping", error.message)
    }

    @Test
    fun `active relative dimensions are outside the fixed cell frame profile`() {
        val error = assertThrows(NativeDocxReadException::class.java) { read(relativeWidth = 20000) }
        assertEquals("Cell text frames require fixed dimensions", error.message)
    }

    @Test
    fun `Japanese text preserves inherited justification and centering inside the frame`() {
        for ((word, expected) in listOf("both" to PdfAlignment.JUSTIFY, "center" to PdfAlignment.CENTER)) {
            val frame = read(japaneseAlignment = word).rows.single().cells.single().blocks[1] as PdfTextBox
            val paragraph = frame.paragraphs.single()
            assertEquals(expected, paragraph.format.alignment)
            assertTrue(paragraph.eastAsianCharacterWrapping)
            assertEquals("ja-JP", paragraph.runs.filterIsInstance<PdfTextRun>().single().style.languageTag)
        }
    }

    @Test
    fun `narrow Latin text still identifies the paragraph needing mixed-script spacing`() {
        val error = assertThrows(NativeDocxReadException::class.java) {
            read(japaneseAlignment = "both", frameText = "日本ABC語")
        }
        assertEquals("Automatic spacing between East Asian and Latin text is not qualified for this paragraph", error.message)
        assertEquals("word/document.xml", error.part)
    }

    private fun read(layoutInCell: Boolean = true, relativeWidth: Int? = null, japaneseAlignment: String? = null,
        frameText: String = if (japaneseAlignment == null) "Callout text" else "日本語Ａ１資料"): PdfTable {
        val relativeSize = relativeWidth?.let {
            """<wp14:sizeRelH relativeFrom="margin"><wp14:pctWidth>$it</wp14:pctWidth></wp14:sizeRelH>"""
        }.orEmpty()
        val parts = PdfFixture.parts()
        if (japaneseAlignment != null) {
            val styles = "word/styles.xml"
            parts[styles] = parts.getValue(styles).decodeToString()
                .replace("""w:hAnsi="DejaVu Sans"/>""", """w:hAnsi="DejaVu Sans" w:eastAsia="MS Mincho"/>""")
                .replace("<w:sz", """<w:lang w:val="en-US" w:eastAsia="ja-JP"/><w:sz""")
                .replace("</w:style>", """<w:pPr><w:jc w:val="$japaneseAlignment"/></w:pPr></w:style>""")
                .toByteArray()
        }
        parts["word/document.xml"] = """
            <w:document xmlns:w="${PdfFixture.W}"
                xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                xmlns:wp14="http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing"
                xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
              <w:body>
                <w:tbl>
                  <w:tblPr><w:tblW w:w="5600" w:type="dxa"/><w:tblLayout w:type="fixed"/>
                    <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>
                      <w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar>
                  </w:tblPr>
                  <w:tblGrid><w:gridCol w:w="5600"/></w:tblGrid>
                  <w:tr>
                    <w:trPr><w:cantSplit/><w:trHeight w:val="2600" w:hRule="atLeast"/></w:trPr>
                    <w:tc><w:tcPr><w:tcW w:w="5600" w:type="dxa"/></w:tcPr>
                      <w:p>
                        <w:r><w:t>Cell text</w:t></w:r>
                        <w:r><w:rPr><w:rFonts w:hint="eastAsia"/><w:noProof/></w:rPr><w:drawing>
                          <wp:anchor distT="0" distB="0" distL="0" distR="0" simplePos="0" relativeHeight="251658240"
                              behindDoc="0" locked="0" layoutInCell="${if (layoutInCell) 1 else 0}" allowOverlap="1">
                            <wp:simplePos x="0" y="0"/>
                            <wp:positionH relativeFrom="column"><wp:posOffset>355600</wp:posOffset></wp:positionH>
                            <wp:positionV relativeFrom="paragraph"><wp:posOffset>241300</wp:posOffset></wp:positionV>
                            <wp:extent cx="2286000" cy="1016000"/>
                            <wp:effectExtent l="76200" t="76200" r="12700" b="12700"/>
                            <wp:wrapNone/><wp:docPr id="5" name="Callout"/><wp:cNvGraphicFramePr/>
                            <a:graphic><a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
                              <wps:wsp>
                                <wps:cNvSpPr txBox="1"/>
                                <wps:spPr>
                                  <a:xfrm><a:off x="0" y="0"/><a:ext cx="2286000" cy="1016000"/></a:xfrm>
                                  <a:prstGeom prst="wedgeRectCallout"><a:avLst/></a:prstGeom>
                                  <a:solidFill><a:srgbClr val="AABBCC"/></a:solidFill>
                                  <a:ln><a:noFill/></a:ln>
                                </wps:spPr>
                                <wps:txbx><w:txbxContent><w:p><w:r><w:t>$frameText</w:t></w:r></w:p></w:txbxContent></wps:txbx>
                                <wps:bodyPr><a:noAutofit/></wps:bodyPr>
                              </wps:wsp>
                            </a:graphicData></a:graphic>
                            $relativeSize
                          </wp:anchor>
                        </w:drawing></w:r>
                      </w:p>
                    </w:tc>
                  </w:tr>
                </w:tbl>
                <w:sectPr><w:pgSz w:w="12240" w:h="15840"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr>
              </w:body>
            </w:document>
        """.trimIndent().toByteArray()
        return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }
            .read(PdfFixture.zip(parts)).blocks.filterIsInstance<PdfTable>().single()
    }
}
