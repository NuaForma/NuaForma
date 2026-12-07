package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTextBox
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class NativeHeaderParagraphFrameTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `inline header groups preserve child coordinates and reserve their scaled advance`() {
        val support = NativeWordFeatureSupport(temporary)
        val source = support.bytes(fixture)
        for (height in listOf(762_000, 889_000)) {
            val edited = group(source, height)
            val document = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(edited)
            val header = requireNotNull(document.flow?.header)
            val frame = header.blocks.filterIsInstance<PdfTextBox>().single()
            val host = header.blocks.filterIsInstance<PdfParagraph>().single()
            val rule = host.lines.single()
            assertEquals(2f, frame.left - document.page.margins.left, .001f)
            assertEquals(80f, frame.width, .001f)
            assertEquals(32f * height / 762_000f, frame.height, .001f)
            assertEquals(120f, rule.toX - rule.fromX, .001f)
            assertEquals(height / 12700f, rule.fromY - frame.top, .001f)
            assertEquals(PdfColor(246, 130, 32), rule.stroke.color)
            assertEquals(height / 12700f + .9f, requireNotNull(host.format.exactLineHeight), .001f)
            assertTrue(host.spaceAfter >= 6f)
            Loader.loadPDF(support.generate(edited, "standard")).use { pdf ->
                assertTrue(PDFTextStripper().getText(pdf).contains("GROUP TITLE"))
                val image = PDFRenderer(pdf).renderImageWithDPI(0, 144f)
                val pixel = java.awt.Color(image.getRGB((2 * (rule.fromX + 30)).toInt(), (2 * rule.fromY).toInt()))
                assertTrue(pixel.red > 200 && pixel.green in 90..175 && pixel.blue < 80)
            }
        }
    }

    @Test
    fun `an active group transform outside the qualified geometry is rejected`() {
        val support = NativeWordFeatureSupport(temporary)
        val source = group(support.bytes(fixture), 762_000)
        val rotated = rewrite(source) { it.replace("<a:xfrm>", """<a:xfrm rot="600000">""") }
        assertThrows(GenerationException::class.java) { support.generate(rotated, "standard") }
    }

    private fun group(source: ByteArray, height: Int): ByteArray = rewrite(source) {
        """
        <w:hdr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
               xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
               xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
               xmlns:wpg="http://schemas.microsoft.com/office/word/2010/wordprocessingGroup"
               xmlns:wsp="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
               xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006">
          <w:p><w:r><mc:AlternateContent><mc:Choice Requires="wpg"><w:drawing><wp:inline>
           <wp:extent cx="1524000" cy="$height"/><wp:effectExtent l="0" t="0" r="0" b="11430"/>
           <wp:docPr id="1" name="Group"/><a:graphic><a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingGroup">
           <wpg:wgp><wpg:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="1524000" cy="$height"/>
           <a:chOff x="0" y="0"/><a:chExt cx="1524000" cy="762000"/></a:xfrm></wpg:grpSpPr>
           <wsp:wsp><wsp:cNvSpPr txBox="1"/><wsp:spPr><a:xfrm><a:off x="25400" y="0"/><a:ext cx="1016000" cy="406400"/></a:xfrm>
           <a:prstGeom prst="rect"/><a:solidFill><a:srgbClr val="FFFFFF"/></a:solidFill></wsp:spPr>
           <wsp:txbx><w:txbxContent><w:p><w:r><w:t>GROUP TITLE</w:t></w:r></w:p></w:txbxContent></wsp:txbx>
           <wsp:bodyPr lIns="0" tIns="0" rIns="0" bIns="0"/></wsp:wsp>
           <wsp:wsp><wsp:spPr><a:xfrm><a:off x="0" y="762000"/><a:ext cx="1524000" cy="0"/></a:xfrm>
           <a:prstGeom prst="line"/><a:ln w="19050"><a:solidFill><a:srgbClr val="F68220"/></a:solidFill></a:ln></wsp:spPr></wsp:wsp>
           </wpg:wgp></a:graphicData></a:graphic></wp:inline></w:drawing></mc:Choice><mc:Fallback/>
          </mc:AlternateContent></w:r></w:p>
        </w:hdr>
        """.trimIndent()
    }

    @Test
    fun `the first header frame uses the header origin before paragraph spacing`() {
        val support = NativeWordFeatureSupport(temporary)
        val relative = support.bytes(fixture)
        val absolute = rewrite(relative) { header ->
            header.replace("""relativeFrom="paragraph"><wp:posOffset>101600""",
                """relativeFrom="page"><wp:posOffset>330200""")
        }
        assertSamePage(support, relative, absolute)
    }

    @Test
    fun `a later fixed header frame uses its unprinted paragraph origin`() {
        val support = NativeWordFeatureSupport(temporary)
        val prefix = """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="exact"/></w:pPr></w:p>"""
        val later = rewrite(support.bytes(fixture)) {
            it.replace("<w:r><w:t>HEADER CONTROL</w:t></w:r>", "").replaceFirst("<w:p>", "$prefix<w:p>")
        }
        val absolute = rewrite(later) {
            it.replace("""relativeFrom="paragraph"><wp:posOffset>101600""",
                """relativeFrom="page"><wp:posOffset>482600""")
        }
        assertSamePage(support, later, absolute)

        val withVisibleHost = rewrite(support.bytes(fixture)) {
            it.replaceFirst("<w:p>", "$prefix<w:p>")
        }
        val output = ByteArrayOutputStream()
        val failure = assertThrows(GenerationException::class.java) {
            support.generate(withVisibleHost, "standard", output)
        }
        assertEquals(0, output.size())
        val diagnostic = failure.diagnostics.single()
        assertEquals(part, diagnostic.part)
        assertTrue(diagnostic.sourceContext?.path.orEmpty().contains("positionV"))
    }

    @Test
    fun `an isolated fixed page frame can carry the saved no-overlap flag`() {
        val support = NativeWordFeatureSupport(temporary)
        val absolute = rewrite(support.bytes(fixture)) {
            it.replace("""relativeFrom="paragraph"><wp:posOffset>101600""",
                """relativeFrom="page"><wp:posOffset>330200""")
                .replace("<w:r><w:t>HEADER CONTROL</w:t></w:r>", "")
        }
        val noOverlap = rewrite(absolute) { it.replace("""allowOverlap="1"""", """allowOverlap="0"""") }
        assertSamePage(support, noOverlap, absolute)
        val nonIsolated = rewrite(noOverlap) { it.replaceFirst("<w:p>", "<w:p/><w:p>") }
        assertThrows(GenerationException::class.java) { support.generate(nonIsolated, "standard") }
    }

    @Test
    fun `an isolated header frame resolves its margin width and page height percentages`() {
        val support = NativeWordFeatureSupport(temporary)
        val absolute = rewrite(support.bytes(fixture)) {
            it.replace("<w:r><w:t>HEADER CONTROL</w:t></w:r>", "")
                .replace("""relativeFrom="paragraph"><wp:posOffset>101600""",
                    """relativeFrom="page"><wp:posOffset>330200""")
                .replace("<wp:posOffset>3175000", "<wp:posOffset>720090")
                .replace("""cx="2286000" cy="508000"""", """cx="6120130" cy="320764"""")
        }
        val relative = rewrite(absolute) {
            val sizing = """<wp14:sizeRelH relativeFrom="margin"><wp14:pctWidth>100000</wp14:pctWidth></wp14:sizeRelH>
                <wp14:sizeRelV relativeFrom="page"><wp14:pctHeight>3000</wp14:pctHeight></wp14:sizeRelV>"""
            it.replace("""<wp:positionH relativeFrom="page"><wp:posOffset>720090</wp:posOffset>""",
                """<wp:positionH relativeFrom="margin"><wp:align>center</wp:align>""")
                .replace("</wp:anchor>", "$sizing</wp:anchor>")
        }
        // The fixed reference rounds the percentage-derived height to a whole EMU.
        assertSamePage(support, relative, absolute, pixelDrift = .001)
    }

    private fun assertSamePage(support: NativeWordFeatureSupport, source: ByteArray, reference: ByteArray, pixelDrift: Double = 0.0) {
        Loader.loadPDF(support.generate(source, "standard")).use { actual ->
            Loader.loadPDF(support.generate(reference, "standard")).use { expected ->
                assertEquals(1, actual.numberOfPages)
                assertEquals(1, expected.numberOfPages)
                assertImagesMatch(PDFRenderer(expected).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = pixelDrift
                    threshold = 1
                }
            }
        }
    }

    private fun rewrite(source: ByteArray, change: (String) -> String): ByteArray {
        val parts = PdfFixture.unzip(source).toMutableMap()
        val original = parts.getValue(part).decodeToString()
        val changed = change(original)
        check(changed != original)
        parts[part] = changed.toByteArray()
        return PdfFixture.zip(parts)
    }

    private companion object {
        const val fixture = "/header-paragraph-frame/a4-relative.docx"
        const val part = "word/header7.xml"
    }
}
