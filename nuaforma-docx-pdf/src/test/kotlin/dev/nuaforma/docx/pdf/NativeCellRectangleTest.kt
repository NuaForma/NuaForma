package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class NativeCellRectangleTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `a cell-relative rectangle changes drawing coordinates without changing paragraph flow`() {
        val support = NativeWordFeatureSupport(temporary)
        val marker = Regex("(?:FIRST_CELL|SECOND_CELL|AFTER_TABLE)")
        fun pdf(shape: String) = Loader.loadPDF(support.generate(fixture(support, shape), "standard"))

        val positions = pdf("").use { support.positions(it, marker) }
        assertEquals(3, positions.size)
        fun bounds(left: Int) = pdf(rectangle(left = left)).use { document ->
            assertEquals(positions, support.positions(document, marker))
            paintBounds(PDFRenderer(document).renderImageWithDPI(0, 144f))
        }
        val first = bounds(3)
        assertEquals(first.mapIndexed { index, value -> if (index % 2 == 0) value + 4 else value }, bounds(5))
        assertEquals(first.mapIndexed { index, value -> if (index % 2 == 0) value - 8 else value }, bounds(-1))
        // The centered one-point stroke covers half a point on each side of the fill.
        assertTrue(first[2] - first[0] in 32..35, "Unexpected painted width in $first")
        assertTrue(first[3] - first[1] in 24..27, "Unexpected painted height in $first")
    }

    @Test
    fun `page-relative or out-of-row rectangles publish no output`() {
        val support = NativeWordFeatureSupport(temporary)
        val invalidAnchors = listOf(
            rectangle().replace("relativeFrom=\"paragraph\"", "relativeFrom=\"page\"") to "column and paragraph offsets",
            rectangle().replace("<wp14:pctWidth>0", "<wp14:pctWidth>10000") to "Nonzero relative sizing",
            rectangle().replace("lastClr=\"000000\"", "lastClr=\"123456\"") to "Unsupported table-cell rectangle system color",
            rectangle().replace("<w:noProof/>", "<w:noProof/><w:b/>") to "Only inline images",
            rectangle(top = 120) to "rectangle exceeds vertical clearance; required=",
            rectangle(left = -100) to "rectangle stroke exceeds leading clearance; required=",
        )
        for ((invalid, reason) in invalidAnchors) {
            val output = ByteArrayOutputStream()
            val failure = assertThrows(GenerationException::class.java) { support.generate(fixture(support, invalid), "standard", output) }
            val explanation = failure.diagnostics.single().sourceContext?.explanation.orEmpty()
            assertTrue(explanation.contains(reason), "Unexpected source explanation: $explanation")
            assertEquals(0, output.size())
        }
    }

    @Test
    fun `a leading rectangle follows a nonfinal paragraph without moving text in the same or following paragraph`() {
        val support = NativeWordFeatureSupport(temporary)
        val marker = Regex("ANCHOR_LINE|FIRST_CELL|SECOND_CELL|AFTER_TABLE")
        val anchorText = """<w:r><w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"/>
            <w:sz w:val="22"/></w:rPr><w:t>ANCHOR_LINE</w:t></w:r>"""
        fun pdf(content: String) = Loader.loadPDF(support.generate(fixture(support, content, leading = true), "standard"))
        for (text in listOf("", anchorText)) {
            val expected = pdf(text).use { support.positions(it, marker) }
            assertEquals(if (text.isEmpty()) 3 else 4, expected.size)
            pdf(rectangle(left = 85) + text).use { document ->
                assertEquals(expected, support.positions(document, marker))
                val ink = paintBounds(PDFRenderer(document).renderImageWithDPI(0, 144f))
                assertTrue(ink[0] in 247..257, "Unexpected horizontal rectangle position: $ink")
                assertTrue(ink[1] < expected.getValue("FIRST_CELL").y * 2, "The rectangle follows its own earlier paragraph")
            }
        }
        val output = ByteArrayOutputStream()
        assertThrows(GenerationException::class.java) {
            support.generate(fixture(support, anchorText + rectangle(left = 85), leading = true), "standard", output)
        }
        assertEquals(0, output.size())
    }

    private fun paintBounds(image: BufferedImage): List<Int> {
        val points = (0 until 210).flatMap { row -> (0 until 350).mapNotNull { column ->
            if ((image.getRGB(column, row) and 0xffffff) == 0x7f00aa) column to row else null
        } }
        return listOf(points.minOf { it.first }, points.minOf { it.second }, points.maxOf { it.first }, points.maxOf { it.second })
    }

    private fun fixture(support: NativeWordFeatureSupport, shape: String, leading: Boolean = false): ByteArray {
        val part = "word/document.xml"
        val parts = PdfFixture.unzip(support.bytes("/passive-office-package/a4/source.docx"))
        val original = parts.getValue(part).decodeToString()
        val exact = """<w:pPr><w:spacing w:before="0" w:after="0" w:line="280" w:lineRule="exact"/></w:pPr>"""
        fun text(value: String) = """<w:p>$exact<w:r><w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"/>
            <w:sz w:val="22"/></w:rPr><w:t>$value</w:t></w:r></w:p>"""
        val anchorParagraph = "<w:p>$exact$shape</w:p>"
        val firstCell = if (leading) anchorParagraph + text("FIRST_CELL") else text("FIRST_CELL") + anchorParagraph
        val body = """<w:body><w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="5000"/>
            <w:tblLayout w:type="fixed"/><w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="80" w:type="dxa"/>
            <w:bottom w:w="0" w:type="dxa"/><w:right w:w="80" w:type="dxa"/></w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="2500"/><w:gridCol w:w="2500"/></w:tblGrid>
            <w:tr><w:trPr><w:trHeight w:hRule="atLeast" w:val="1200"/></w:trPr>
            <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2500"/></w:tcPr>$firstCell</w:tc>
            <w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2500"/></w:tcPr>${text("SECOND_CELL")}</w:tc></w:tr></w:tbl>
            ${text("AFTER_TABLE")}<w:sectPr><w:pgSz w:w="11906" w:h="16838"/>
            <w:pgMar w:top="720" w:right="720" w:bottom="720" w:left="720" w:header="360" w:footer="360" w:gutter="0"/>
            </w:sectPr></w:body></w:document>"""
        return PdfFixture.zip(parts + (part to (original.substringBefore("<w:body>") + body).toByteArray()))
    }

    private fun rectangle(left: Int = 3, top: Int = 3) = """<w:r><w:rPr><w:noProof/></w:rPr><w:drawing
        xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
        xmlns:wp14="http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing"
        xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
        xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
        <wp:anchor simplePos="0" relativeHeight="1" behindDoc="0" locked="0" layoutInCell="1" allowOverlap="1">
        <wp:simplePos x="0" y="0"/><wp:positionH relativeFrom="column"><wp:posOffset>${left * 12700}</wp:posOffset></wp:positionH>
        <wp:positionV relativeFrom="paragraph"><wp:posOffset>${top * 12700}</wp:posOffset></wp:positionV>
        <wp:extent cx="228600" cy="177800"/><wp:wrapNone/><wp:docPr id="25" name="Rectangle"/><wp:cNvGraphicFramePr/>
        <a:graphic><a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"><wps:wsp><wps:cNvSpPr/>
        <wps:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="228600" cy="177800"/></a:xfrm>
        <a:prstGeom prst="rect"><a:avLst/></a:prstGeom><a:solidFill><a:srgbClr val="7F00AA"/></a:solidFill>
        <a:ln w="12700"><a:solidFill><a:sysClr val="windowText" lastClr="000000"/></a:solidFill></a:ln></wps:spPr>
        <wps:bodyPr rot="0" fromWordArt="0"><a:prstTxWarp prst="textNoShape"><a:avLst/></a:prstTxWarp><a:noAutofit/></wps:bodyPr>
        </wps:wsp></a:graphicData></a:graphic>
        <wp14:sizeRelH relativeFrom="margin"><wp14:pctWidth>0</wp14:pctWidth></wp14:sizeRelH>
        <wp14:sizeRelV relativeFrom="margin"><wp14:pctHeight>0</wp14:pctHeight></wp14:sizeRelV>
        </wp:anchor></w:drawing></w:r>"""
}
