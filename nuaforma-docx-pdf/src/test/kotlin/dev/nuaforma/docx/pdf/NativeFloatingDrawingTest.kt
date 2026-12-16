package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path

class NativeFloatingDrawingTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `invalid original drawing policies retain source context and publish nothing`() {
        val support = NativeWordFeatureSupport(temporary)
        for ((before, after) in listOf("relativeHeight=\"0\"" to "relativeHeight=\"4294967296\"",
            "relativeHeight=\"0\"" to "relativeHeight=\"-1\"", "locked=\"0\"" to "locked=\"invalid\"",
            "relativeHeight=\"0\"" to "relativeHeight=\"1.5\"", "locked=\"0\"" to "w:locked=\"0\"",
            "allowOverlap=\"1\"" to "allowOverlap=\"0\"", "simplePos=\"0\"" to "simplePos=\"1\"",
            "distL=\"0\"" to "distL=\"1.5\"", "distL=\"0\"" to "distL=\"182880001\""))
            support.rejectChanged("/floating-drawings/control/a4/source.docx", "word/document.xml", "anchor") { it.replaceFirst(before, after) }
        support.rejectChanged("/floating-drawings/metadata-ids/a4/source.docx", "word/document.xml", "anchor") {
            it.replaceFirst("0A1B2C3D", "not-hex")
        }
        support.rejectChanged("/floating-drawings/metadata-ids/a4/source.docx", "word/document.xml", "anchor") {
            it.replaceFirst("wp14:anchorId", "w:anchorId")
        }
        support.rejectChanged("/floating-drawings/control/a4/source.docx", "word/document.xml", "docPr") {
            it.replaceFirst("id=\"1\"", "id=\"-1\"")
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `a cover ending in a hard page break keeps the saved frame placement`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        val source = support.bytes("/floating-drawings/image-over-frame/$paper/source.docx")
        val parts = PdfFixture.unzip(source)
        val original = parts.getValue("word/document.xml").decodeToString()
        val body = original.substringAfter("<w:body>")
        val drawings = Regex("""<(w|ns0):drawing\b.*?</\1:drawing>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(body).map(MatchResult::value).toList()
        assertEquals(2, drawings.size)
        val (width, height) = if (paper == "a4") 11906 to 16838 else 12240 to 15840
        val backdrop = drawings.last()
            .replaceFirst("""behindDoc="0"""", """behindDoc="1"""")
            .replace(Regex("""<ns1:posOffset>[^<]+</ns1:posOffset>"""), "<ns1:posOffset>0</ns1:posOffset>")
            .replace("""cx="2286000"""", """cx="${width * 635}"""")
            .replace("""cy="508000"""", """cy="${height * 635}"""")
        val frame = drawings.first().replace("</w:r></w:p></w:txbxContent>", "<w:t>COVER_FRAME</w:t></w:r></w:p></w:txbxContent>")
        fun document(wrapped: Boolean, pageBreak: Boolean, visibleBorder: Boolean = false,
            pictureBeyondPage: Boolean = false, paragraphRelativePicture: Boolean = false,
            relativeAutofit: Boolean = false, foregroundPicture: Boolean = false): ByteArray {
            var image = if (pictureBeyondPage) backdrop
                .replace("""cx="${width * 635}"""", """cx="${width * 635 + 20_320}"""")
                .replace("""cy="${height * 635}"""", """cy="${height * 635 + 15_240}"""") else backdrop
            if (paragraphRelativePicture) {
                val top = Regex("""<w:pgMar\b[^>]*w:top="([0-9]+)"""").find(body)?.groupValues?.get(1)?.toInt()
                image = image.replace(
                    """<ns1:positionV relativeFrom="page"><ns1:posOffset>0</ns1:posOffset>""",
                    """<ns1:positionV relativeFrom="paragraph"><ns1:posOffset>${-requireNotNull(top) * 635}</ns1:posOffset>""",
                )
            }
            if (foregroundPicture) {
                image = image.replaceFirst("""behindDoc="1"""", """behindDoc="0"""")
                    .replaceFirst("""relativeHeight="10"""", """relativeHeight="4"""")
            }
            var rectangle = if (wrapped) frame.replace("<wp:wrapNone/>", """<wp:wrapSquare wrapText="bothSides"/>""")
                .replace("""<a:off x="0" y="0"/>""", """<a:off x="700000" y="900000"/>""")
                .replace("""<a:ext cx="2286000" cy="508000"/>""", """<a:ext cx="2282000" cy="500000"/>""")
                .replace("<a:noAutofit/>", "")
                .replace("</w:pPr>", """<w:textDirection w:val="btLr"/></w:pPr>""") else frame
            if (relativeAutofit) {
                val wp14 = "http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing"
                val size = """<wp14:sizeRelH xmlns:wp14="$wp14" relativeFrom="margin"><wp14:pctWidth>40000</wp14:pctWidth></wp14:sizeRelH>
                    <wp14:sizeRelV xmlns:wp14="$wp14" relativeFrom="margin"><wp14:pctHeight>20000</wp14:pctHeight></wp14:sizeRelV>""".trimIndent()
                rectangle = rectangle.replace("""positionV relativeFrom="page"""", """positionV relativeFrom="paragraph"""")
                    .replace("<a:noAutofit/>", "<a:spAutoFit/>").replace("</wp:anchor>", "$size</wp:anchor>")
            }
            val end = if (pageBreak) """<w:r><w:br w:type="page"/></w:r>""" else "<w:r><w:t>Live cover text</w:t></w:r>"
            val bookmark = """<w:bookmarkStart w:id="11" w:name="CoverArtwork"/><w:bookmarkEnd w:id="11"/>"""
            val top = if (visibleBorder) """<w:top w:val="single" w:sz="8" w:color="000000"/>""" else """<w:top w:val="nil"/>"""
            val savedBorders = if (wrapped) """<w:pPr><w:pBdr>$top<w:left w:val="nil"/>
                <w:bottom w:val="nil"/><w:right w:val="nil"/><w:between w:val="nil"/></w:pBdr></w:pPr>""" else ""
            val cover = "<w:p>$savedBorders$bookmark<w:r>$image</w:r><w:r>$rectangle</w:r>$end</w:p>"
            val next = """<w:p><w:hyperlink w:anchor="CoverArtwork"><w:r><w:t>NEXT_COVER_PAGE</w:t></w:r></w:hyperlink></w:p>"""
            val xml = original.substringBefore("<w:body>") + "<w:body>" + cover + next + "<w:sectPr>" +
                body.substringAfter("<w:sectPr>")
            return PdfFixture.zip(parts + ("word/document.xml" to xml.toByteArray()))
        }

        fun pixels(source: ByteArray) = Loader.loadPDF(support.generate(source, "standard")).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val destination = pdf.documentCatalog.findNamedDestinationPage(PDNamedDestination("CoverArtwork"))
            assertEquals(0, destination.retrievePageNumber())
            assertTrue(PDFTextStripper().getText(pdf).contains("COVER_FRAME"))
            val renderer = PDFRenderer(pdf)
            (0 until pdf.numberOfPages).map { page ->
                val image = renderer.renderImageWithDPI(page, 72f)
                if (page == 0) {
                    assertEquals(0xffff0000.toInt(), image.getRGB(150, 150))
                    assertEquals(0xff233655.toInt(), image.getRGB(1, 1))
                }
                image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
            }
        }

        pixels(document(false, true)).zip(pixels(document(true, true))).forEach { (expected, actual) ->
            assertArrayEquals(expected, actual)
        }
        val onPage = pixels(document(false, true, pictureBeyondPage = true))
        val atParagraph = pixels(document(false, true, pictureBeyondPage = true, paragraphRelativePicture = true))
        onPage.zip(atParagraph).forEach { (expected, actual) -> assertArrayEquals(expected, actual) }
        val foreground = pixels(document(false, true, pictureBeyondPage = true, paragraphRelativePicture = true, foregroundPicture = true))
        atParagraph.zip(foreground).forEach { (expected, actual) -> assertArrayEquals(expected, actual) }
        assertThrows(GenerationException::class.java) {
            support.generate(document(false, false, pictureBeyondPage = true, foregroundPicture = true), "standard")
        }
        Loader.loadPDF(support.generate(document(false, true, relativeAutofit = true), "standard")).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val stripper = PDFTextStripper().apply { startPage = 1; endPage = 1 }
            assertTrue(stripper.getText(pdf).contains("COVER_FRAME"))
            assertTrue(!stripper.getText(pdf).contains("NEXT_COVER_PAGE"))
        }
        assertThrows(GenerationException::class.java) { support.generate(document(true, false), "standard") }
        assertThrows(GenerationException::class.java) { support.generate(document(true, true, visibleBorder = true), "standard") }
    }

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `floating drawing layers retain Word page content`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        for (variant in listOf("control", "z-forward", "z-reverse", "z-red-front", "z-equal-forward", "z-equal-reverse",
            "tie-ids-swapped", "tie-ids-renumbered", "tie-maximum", "body-behind", "body-above", "metadata-ids", "locked",
            "layout-outside-cell", "distance-unwrapped", "image-body-behind", "image-body-above", "image-over-frame",
            "frame-over-image", "image-tie-after", "frame-tie-after")) {
            val resource = "/floating-drawings/$variant/$paper/"
            val profiles = wordLayoutProfiles(paper == "a4", variant in setOf(
                "control", "z-reverse", "body-behind", "distance-unwrapped", "image-over-frame", "frame-tie-after",
            ))
            support.verify(resource, profiles, Regex("F01_NEXT"), 1)
        }
    }

}
