package dev.nuaforma.docx.pdf

import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class NativeEmptyLegacyBandFrameTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `an empty legacy frame consumes no flow space in a page band`() {
        val support = NativeWordFeatureSupport(temporary)
        val base = PdfFixture.unzip(support.bytes(source))
        val control = base.toMutableMap()
        val framed = base.toMutableMap()
        for ((part, root, marker) in listOf(Triple("word/header1.xml", "hdr", "BAND_HEADER"), Triple("word/footer1.xml", "ftr", "BAND_FOOTER"))) {
            val xml = base.getValue(part).decodeToString()
            control[part] = band(xml, root, marker, "").toByteArray()
            framed[part] = band(xml, root, marker, emptyFrame("")).toByteArray()
        }
        Loader.loadPDF(support.generate(PdfFixture.zip(control), "standard")).use { before ->
            Loader.loadPDF(support.generate(PdfFixture.zip(framed), "standard")).use { after ->
                val markers = Regex("BAND_HEADER|BAND_FOOTER")
                val positions = support.positions(before, markers)
                assertEquals(2, positions.size)
                assertEquals(positions, support.positions(after, markers))
                assertImagesMatch(PDFRenderer(before).renderImageWithDPI(0, 96f), PDFRenderer(after).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0; allowedDifferentPixelsPercent = 0.0; threshold = 1
                }
            }
        }
    }

    @Test
    fun `a legacy frame with text or different geometry remains source-diagnosed`() {
        val support = NativeWordFeatureSupport(temporary)
        for (frame in listOf(emptyFrame("<w:r><w:t>VISIBLE</w:t></w:r>"),
            emptyFrame("").replace("""w:y="1"""", """w:y="120""""))) {
            support.rejectChanged(source, "word/header1.xml", "framePr") { band(it, "hdr", "HEADER", frame) }
        }
    }

    @Test
    fun `an empty transparent footer frame outside the text column leaves exact page pixels`() {
        val support = NativeWordFeatureSupport(temporary)
        val part = "word/footer1.xml"
        val base = PdfFixture.unzip(support.bytes(source))
        val plain = band(base.getValue(part).decodeToString(), "ftr", "VISIBLE_FOOTER", "")
        fun render(footer: String) = Loader.loadPDF(support.generate(PdfFixture.zip(base + (part to footer.toByteArray())), "standard"))
        val anchor = emptyMarginDrawing()
        fun withDrawing(footer: String, drawing: String = anchor) = footer.replace("<w:r><w:t>VISIBLE_FOOTER", "$drawing<w:r><w:t>VISIBLE_FOOTER")
        render(plain).use { control ->
            render(withDrawing(plain)).use { actual ->
                assertImagesMatch(PDFRenderer(control).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0; allowedDifferentPixelsPercent = 0.0; threshold = 1
                }
            }
        }
        for (invalid in listOf(emptyMarginDrawing("<w:r><w:t>Painted text</w:t></w:r>"), emptyMarginDrawing(width = 1_270_000))) {
            support.rejectChanged(source, part, "wrapSquare") { withDrawing(plain, invalid) }
        }
    }

    private fun emptyMarginDrawing(content: String = "", width: Int = 381_000): String =
        """<w:r><w:drawing xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
            xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
            xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
            <wp:anchor distT="0" distB="0" distL="0" distR="0" simplePos="0" relativeHeight="10" behindDoc="0"
                locked="0" layoutInCell="1" allowOverlap="1"><wp:simplePos x="0" y="0"/>
              <wp:positionH relativeFrom="leftMargin"><wp:align>left</wp:align></wp:positionH>
              <wp:positionV relativeFrom="paragraph"><wp:posOffset>635</wp:posOffset></wp:positionV>
              <wp:extent cx="$width" cy="381000"/><wp:effectExtent l="0" t="0" r="4445" b="16510"/>
              <wp:wrapSquare wrapText="bothSides"/><wp:docPr id="72" name="Empty margin shape"/>
              <a:graphic><a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"><wps:wsp>
                <wps:cNvSpPr txBox="1"/><wps:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="$width" cy="381000"/></a:xfrm>
                <a:prstGeom prst="rect"><a:avLst/></a:prstGeom><a:noFill/><a:ln><a:noFill/></a:ln></wps:spPr>
                <wps:txbx><w:txbxContent><w:p>$content</w:p></w:txbxContent></wps:txbx>
                <wps:bodyPr rot="0" vert="horz" wrap="none" lIns="63500" tIns="0" rIns="0" bIns="0" anchor="t" anchorCtr="0">
                  <a:spAutoFit/></wps:bodyPr>
              </wps:wsp></a:graphicData></a:graphic>
            </wp:anchor></w:drawing></w:r>""".trimIndent()

    private fun band(xml: String, root: String, marker: String, prefix: String): String {
        val start = requireNotNull(Regex("(.*?<w:$root\\b[^>]*>)", RegexOption.DOT_MATCHES_ALL).find(xml)).value
        return start + prefix + """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="280" w:lineRule="exact"/></w:pPr>""" +
            "<w:r><w:t>$marker</w:t></w:r></w:p></w:$root>"
    }

    private fun emptyFrame(content: String): String =
        """<w:p><w:pPr><w:pStyle w:val="Normal"/><w:framePr w:wrap="around" w:vAnchor="text" w:hAnchor="margin" w:xAlign="center" w:y="1"/></w:pPr>$content</w:p>"""

    private companion object {
        const val source = "/soft-line-breaks/table-bands/a4/source.docx"
    }
}
