package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReadException
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.pdf.PdfBlock
import dev.nuaforma.pdf.PdfDrawingLayer
import dev.nuaforma.pdf.PdfImageRun
import dev.nuaforma.pdf.PdfImageWrap
import dev.nuaforma.pdf.PdfLineBreak
import dev.nuaforma.pdf.PdfPageNumber
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTab
import dev.nuaforma.pdf.PdfTabAlignment
import dev.nuaforma.pdf.PdfTabStop
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class NativeLegacyPageBandTest {
    private val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private val kinds = "application/vnd.openxmlformats-officedocument.wordprocessingml"

    @Test
    fun `center and right footer PAGE frames use the margin independently of the empty anchor indent`() {
        val tail = """<w:p><w:pPr><w:ind w:right="360"/></w:pPr></w:p>"""
        val center = pageFrame("center", """<w:r><w:fldChar w:fldCharType="separate"/></w:r><w:r><w:t>99</w:t></w:r>""")
        val right = pageFrame("right")
        for ((frames, stops) in listOf(
            center to listOf(PdfTabStop(234f, PdfTabAlignment.CENTER)),
            right to listOf(PdfTabStop(467.875f, PdfTabAlignment.RIGHT)),
            right + center to listOf(PdfTabStop(234f, PdfTabAlignment.CENTER), PdfTabStop(467.875f, PdfTabAlignment.RIGHT)),
        )) {
            val paragraph = paragraphs(band("footer", frames + tail), "footer").single()
            assertEquals(stops, paragraph.format.tabs?.stops)
            assertEquals(0f, paragraph.format.rightIndent)
            assertEquals(stops.size, paragraph.runs.filterIsInstance<PdfPageNumber>().size)
        }
        val visible = """<w:p><w:r><w:t>Footer text</w:t></w:r></w:p>"""
        for (unsupported in listOf(center, center + center + tail, center + visible, center.replace(" PAGE ", " NUMPAGES ") + tail)) {
            val error = assertThrows(NativeDocxReadException::class.java) { paragraphs(band("footer", unsupported), "footer") }
            assertEquals("word/footer1.xml", error.part)
        }
    }

    @Test
    fun `a saved blank page band beyond the margin still reserves its line height`() {
        val blank = """<w:p><w:pPr><w:spacing w:line="276" w:lineRule="exact"/></w:pPr></w:p>"""
        for ((band, margin) in listOf("header" to "top", "footer" to "bottom")) {
            val parts = band(band, blank)
            val document = "word/document.xml"
            val xml = parts.getValue(document).decodeToString()
            parts[document] = xml.replace(Regex("""w:$margin="[0-9]+""""), """w:$margin="280"""").toByteArray()
            val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
            val flow = requireNotNull(model.pageSequences.single().flow)
            val saved = requireNotNull(if (band == "header") flow.header else flow.footer)
            assertEquals(18f, saved.offset)
            assertEquals(true, saved.reserveContentSpace)
            assertEquals(13.8f, (saved.blocks.single() as PdfParagraph).format.exactLineHeight)
        }
    }

    @Test
    fun `standalone inline band pictures preserve a terminal soft break without admitting adjacent text`() {
        val pictureFixture = requireNotNull(javaClass.getResourceAsStream("/image-compression-states/a4/source.docx")).use { it.readBytes() }
        val original = PdfFixture.unzip(pictureFixture)
        val body = original.getValue("word/document.xml").decodeToString()
        val picture = requireNotNull(Regex("<w:drawing>.*?</w:drawing>", RegexOption.DOT_MATCHES_ALL).find(body)).value
        val imageId = requireNotNull(Regex("""r:embed="([^"]+)"""").find(picture)).groupValues[1]
        val originalRel = original.getValue("word/_rels/document.xml.rels").decodeToString()
        val imageRelationship = requireNotNull(Regex("""<Relationship\b[^>]*/>""").findAll(originalRel)
            .firstOrNull { """Id="$imageId"""" in it.value }).value
        val imageTarget = requireNotNull(Regex("""Target="([^"]+)"""").find(imageRelationship)).groupValues[1]
        for (side in listOf("header", "footer")) for (inTable in listOf(false, true)) {
            val pictureRun = """<w:r>$picture</w:r>"""
            val softBreak = """<w:r><w:br w:type="textWrapping"/></w:r>"""
            val followingText = """<w:r><w:t>Unqualified text</w:t></w:r>"""
            val paragraph = "<w:p>$pictureRun$softBreak</w:p>"
            val content = if (inTable) """
                <w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="5000"/><w:tblLayout w:type="fixed"/>
                <w:tblCellMar><w:top w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="108"/>
                <w:bottom w:type="dxa" w:w="0"/><w:left w:type="dxa" w:w="108"/></w:tblCellMar></w:tblPr>
                <w:tblGrid><w:gridCol w:w="5000"/></w:tblGrid><w:tr><w:tc><w:tcPr><w:tcW w:type="dxa" w:w="5000"/></w:tcPr>
                $paragraph</w:tc></w:tr></w:tbl>""".trimIndent() else paragraph
            val parts = band(side, content)
            val image = "word/$imageTarget"
            parts[image] = original.getValue(image)
            val imageType = requireNotNull(Regex("""<Default\b[^>]*ContentType="image/png"[^>]*/>""")
                .find(original.getValue("[Content_Types].xml").decodeToString())).value
            parts["[Content_Types].xml"] = parts.getValue("[Content_Types].xml").decodeToString()
                .replace("</Types>", "$imageType</Types>").toByteArray()
            parts["word/_rels/${side}1.xml.rels"] = """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    $imageRelationship
                </Relationships>""".trimIndent().toByteArray()
            val top = blocks(parts, side).single()
            val block = (if (top is PdfTable) top.rows.single().cells.single().blocks.single() else top) as PdfParagraph
            assertEquals(2, block.runs.size)
            assertInstanceOf(PdfImageRun::class.java, block.runs.first())
            assertInstanceOf(PdfLineBreak::class.java, block.runs.last())
            val path = "word/${side}1.xml"
            parts[path] = parts.getValue(path).decodeToString().replace("</w:p>", "$followingText</w:p>").toByteArray()
            val error = assertThrows(NativeDocxReadException::class.java) { blocks(parts, side) }
            assertEquals(path, error.part)
        }
    }

    @Test
    fun `a single unpainted tab can share an isolated header picture above the body margin`() {
        val fixture = requireNotNull(javaClass.getResourceAsStream("/own-engine-anchored-images/left/source.docx"))
            .use { PdfFixture.unzip(it.readBytes()) }
        val body = fixture.getValue("word/document.xml").decodeToString()
        val drawing = requireNotNull(Regex("<w:drawing>.*?</w:drawing>", RegexOption.DOT_MATCHES_ALL).find(body)).value
            .replace("""behindDoc="0"""", """behindDoc="1"""")
            .replace("""relativeFrom="paragraph"""", """relativeFrom="page"""")
        val imagePart = fixture.keys.single { it.startsWith("word/media/") }
        val properties = """<w:pPr><w:tabs><w:tab w:val="left" w:pos="1000"/></w:tabs></w:pPr>"""

        fun source(contourHeight: Int, tail: String): Map<String, ByteArray> {
            val contour = """<wp:wrapTight wrapText="bothSides"><wp:wrapPolygon edited="0">
                <wp:start x="0" y="0"/><wp:lineTo x="0" y="$contourHeight"/>
                <wp:lineTo x="21600" y="$contourHeight"/><wp:lineTo x="21600" y="0"/>
                <wp:lineTo x="0" y="0"/></wp:wrapPolygon></wp:wrapTight>""".trimIndent()
            val picture = drawing.replace(Regex("<wp:wrapSquare[^>]*/>"), contour)
            val parts = band("header", "<w:p>$properties<w:r>$picture</w:r>$tail</w:p>")
            parts[imagePart] = fixture.getValue(imagePart)
            val types = "[Content_Types].xml"
            parts[types] = parts.getValue(types).decodeToString().replace("</Types>",
                """<Default Extension="png" ContentType="image/png"/></Types>""").toByteArray()
            val header = "word/header1.xml"
            parts[header] = parts.getValue(header).decodeToString().replace("<w:hdr ",
                """<w:hdr xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture" """).toByteArray()
            parts["word/_rels/header1.xml.rels"] = """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="logo" Type="$rel/image" Target="${imagePart.removePrefix("word/")}"/>
                </Relationships>""".trimIndent().toByteArray()
            return parts
        }

        val tab = "<w:r><w:tab/></w:r>"
        val paragraph = paragraphs(source(10800, tab), "header").single()
        assertInstanceOf(PdfTab::class.java, paragraph.runs.single())
        val image = paragraph.anchoredImages.single()
        assertEquals(PdfImageWrap.NONE, image.wrap)
        assertEquals(PdfDrawingLayer.BACKGROUND, image.drawingOrder?.layer)
        assertThrows(NativeDocxReadException::class.java) { paragraphs(source(21600, tab), "header") }
        assertThrows(NativeDocxReadException::class.java) {
            paragraphs(source(10800, "<w:r><w:t>Visible overlap</w:t></w:r>"), "header")
        }
    }

    @Test
    fun `visual RTL band tables reverse cells and retain the two outer pictures`() {
        val fixture = requireNotNull(javaClass.getResourceAsStream("/own-engine-anchored-images/left/source.docx"))
            .use { PdfFixture.unzip(it.readBytes()) }
        val body = fixture.getValue("word/document.xml").decodeToString()
        val drawing = requireNotNull(Regex("<w:drawing>.*?</w:drawing>", RegexOption.DOT_MATCHES_ALL).find(body)).value
            .replace("""behindDoc="0"""", """behindDoc="1"""")
            .replace("""relativeFrom="margin"""", """relativeFrom="column"""")
            .replace("1219200", "406400")
            .replace(Regex("<wp:wrapSquare[^>]*/>"), "<wp:wrapNone/>")
        val second = drawing.replace("""id="1"""", """id="2"""")
            .replace("""relativeHeight="0"""", """relativeHeight="1"""")
        val imagePart = fixture.keys.single { it.startsWith("word/media/") }
        fun source(compose: (String) -> String = { it }): Map<String, ByteArray> {
            fun cell(width: Int, label: String, image: String = "") = """
                <w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/></w:tcPr>
                $image<w:p><w:r><w:t>$label</w:t></w:r></w:p></w:tc>""".trimIndent()
            val first = cell(1600, "Logical first", "<w:p><w:r>$drawing</w:r></w:p>")
            val middle = cell(4800, "Middle")
            val last = cell(1200, "Logical last", "<w:p><w:r>$second</w:r></w:p>")
            val table = """
                <w:tbl><w:tblPr><w:bidiVisual/><w:tblW w:w="7600" w:type="dxa"/><w:jc w:val="center"/>
                <w:tblLayout w:type="fixed"/><w:tblCellMar><w:top w:w="0" w:type="dxa"/>
                <w:left w:w="108" w:type="dxa"/><w:bottom w:w="0" w:type="dxa"/>
                <w:right w:w="108" w:type="dxa"/></w:tblCellMar></w:tblPr>
                <w:tblGrid><w:gridCol w:w="1600"/><w:gridCol w:w="4800"/><w:gridCol w:w="1200"/></w:tblGrid>
                <w:tr>$first$middle$last</w:tr></w:tbl>""".trimIndent()
            val parts = band("header", compose(table))
            parts[imagePart] = fixture.getValue(imagePart)
            val types = "[Content_Types].xml"
            parts[types] = parts.getValue(types).decodeToString().replace("</Types>",
                """<Default Extension="png" ContentType="image/png"/></Types>""").toByteArray()
            val header = "word/header1.xml"
            parts[header] = parts.getValue(header).decodeToString().replace("<w:hdr ",
                """<w:hdr xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture" """).toByteArray()
            parts["word/_rels/header1.xml.rels"] = """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="logo" Type="$rel/image" Target="${imagePart.removePrefix("word/")}"/>
                </Relationships>""".trimIndent().toByteArray()
            return parts
        }
        val table = blocks(source(), "header").single() as PdfTable
        assertEquals(listOf(60f, 240f, 80f), table.columnWidths)
        val cells = table.rows.single().cells
        assertEquals(listOf("Logical last", "Middle", "Logical first"), cells.map {
            (it.blocks.last() as PdfParagraph).runs.filterIsInstance<PdfTextRun>().single().text
        })
        val images = cells.flatMap { it.blocks.filterIsInstance<PdfParagraph>() }.flatMap { it.anchoredImages }
        assertEquals(2, images.size)
        assertEquals(listOf(1L, 0L), images.map { it.drawingOrder?.stackingOrder })
        val wide = blocks(source { it.replace("""w:w="4800"""", """w:w="6800"""")
            .replace("""w:w="7600"""", """w:w="9600"""") }, "header").single() as PdfTable
        assertEquals(6f, wide.rightOverflow)
        assertThrows(NativeDocxReadException::class.java) {
            blocks(source { it.replace("""w:w="4800"""", """w:w="9600"""")
                .replace("""w:w="7600"""", """w:w="12400"""") }, "header")
        }
        assertThrows(NativeDocxReadException::class.java) {
            blocks(source { it.replace("""w:val="center"""", """w:val="left"""") }, "header")
        }
        assertThrows(NativeDocxReadException::class.java) {
            blocks(source { it.replace("""behindDoc="1"""", """behindDoc="0"""") }, "header")
        }
    }

    private fun pageFrame(alignment: String, cache: String = "") = """
        <w:p><w:pPr><w:framePr w:wrap="around" w:vAnchor="text" w:hAnchor="margin" w:y="1" w:xAlign="$alignment"/></w:pPr>
        <w:r><w:fldChar w:fldCharType="begin"/></w:r><w:r><w:instrText> PAGE </w:instrText></w:r>$cache
        <w:r><w:fldChar w:fldCharType="end"/></w:r></w:p>""".trimIndent()

    private fun band(side: String, body: String): MutableMap<String, ByteArray> {
        val parts = PdfFixture.parts()
        val document = "word/document.xml"
        val type = if (side == "header") "hdr" else "ftr"
        val part = "${side}1.xml"
        parts[document] = parts.getValue(document).decodeToString()
            .replace("<w:sectPr>", """<w:sectPr><w:${side}Reference xmlns:r="$rel" w:type="default" r:id="band"/>""")
            .replace("<w:pgMar ", """<w:pgMar w:header="360" w:footer="360" """).toByteArray()
        val relations = "word/_rels/document.xml.rels"
        parts[relations] = parts.getValue(relations).decodeToString().replace("</Relationships>",
            """<Relationship Id="band" Type="$rel/$side" Target="$part"/></Relationships>""").toByteArray()
        val types = "[Content_Types].xml"
        parts[types] = parts.getValue(types).decodeToString().replace("</Types>",
            """<Override PartName="/word/$part" ContentType="$kinds.$side+xml"/></Types>""").toByteArray()
        parts["word/$part"] = """
            <w:$type xmlns:w="${PdfFixture.W}" xmlns:r="$rel" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing">
                $body
            </w:$type>""".trimIndent().toByteArray()
        return parts
    }

    private fun paragraphs(parts: Map<String, ByteArray>, side: String) = blocks(parts, side).map { it as PdfParagraph }

    private fun blocks(parts: Map<String, ByteArray>, side: String): List<PdfBlock> {
        val document = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
        val flow = requireNotNull(document.pageSequences.single().flow)
        return requireNotNull(if (side == "header") flow.header else flow.footer).blocks
    }
}
