package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.DocumentFormat
import dev.nuaforma.contracts.FormatRequest
import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.contracts.GenerationOptions
import dev.nuaforma.contracts.GenerationRequest
import dev.nuaforma.contracts.GenerationRequirements
import dev.nuaforma.contracts.TextWatermark
import dev.nuaforma.docx.DocxProvider
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfBoxAnchor
import dev.nuaforma.pdf.PdfDrawingLayer
import dev.nuaforma.pdf.PdfEngine
import dev.nuaforma.pdf.PdfFont
import dev.nuaforma.pdf.PdfImageWrap
import dev.nuaforma.pdf.PdfParagraph
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Font
import java.io.ByteArrayOutputStream

class WordVmlWatermarksTest {
    private val parts = PdfFixture.unzip(resource("/floating-drawings/control/a4/source.docx"))
    private val font = resource("/own-engine-fonts/LiberationSans-Regular.ttf")

    @Test
    fun `a centered WordArt watermark paints behind the body at its declared opacity`() {
        val source = source(mark())
        val model = reader().read(source, { family, bold, italic ->
            assertEquals("Liberation Sans", family)
            assertFalse(bold || italic)
            Font.createFont(Font.TRUETYPE_FONT, font.inputStream())
        })
        val picture = requireNotNull(model.flow?.header).blocks.filterIsInstance<PdfParagraph>().single().anchoredImages.single()
        assertEquals(PdfBoxAnchor.PAGE, picture.anchor)
        assertEquals(PdfImageWrap.NONE, picture.wrap)
        assertEquals(PdfDrawingLayer.BACKGROUND, picture.drawingOrder?.layer)
        val engine = PdfEngine()
        val fonts = listOf(PdfFont("regular", font))
        Loader.loadPDF(engine.render(model, fonts)).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            assertEquals("VISIBLE_BODY", PDFTextStripper().getText(pdf).trim())
            val rendered = PDFRenderer(pdf).renderImageWithDPI(0, 72f)
            assertTrue((150 until 450).any { x -> (220 until 600).any { y ->
                val rgb = rendered.getRGB(x, y) and 0xffffff
                rgb == 0xdfdfdf || rgb == 0xe0e0e0
            } })
        }
    }

    @Test
    fun `source inspection validates the Word watermark without loading its font`() {
        val saved = mark().replace("o:spt=\"136\"", "o:spt=\"136.0\"").replace("<w:pict>",
            """<w:pict xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml" w14:anchorId="AD12EF09">""")
        val model = reader().read(source(saved), imageFonts = { _, _, _ -> error("Inspections must not load fonts") }, inspectImages = true)
        assertEquals(1, requireNotNull(model.flow?.header).blocks.filterIsInstance<PdfParagraph>().single().anchoredImages.size)
        for (markup in listOf(mark().replace("sum #0 0 10800", "sum #0 0 10000"),
            mark().replace("z-index:-251658752", "z-index:251658752"), mark().replace("opacity=\".5\"", "opacity=\"1.5\""))) {
            val error = assertThrows(NativeDocxReadException::class.java) { reader().read(source(markup), inspectImages = true) }
            assertEquals("word/header1.xml", error.part)
        }
    }

    @Test
    fun `WordArt source inspection reports why a saved watermark is outside the profile`() {
        val saved = mark()
        val mutations = listOf(
            """<w:pict>""" to """<w:pict w:unknown="1">""",
            "</v:shapetype>" to "</v:shapetype><v:rect/>",
            """adj="10800"""" to """adj="10000"""",
            """o:spt="136"""" to """o:spt="137"""",
            """textpathok="t"""" to """textpathok="f"""",
            """fitshape="t"""" to """fitshape="f"""",
            """xrange="6629,14971"""" to """xrange="0,14971"""",
            """shapetype="t"""" to """shapetype="f"""",
            """id="Watermark"""" to """id=" """",
            """id="Watermark"""" to """id="${"W".repeat(129)}"""",
            "<v:shape " to """<v:shape alt="Unexpected" """,
            """stroked="f"""" to """stroked="t"""",
            """o:allowincell="f"""" to """o:allowincell="t"""",
            """fillcolor="silver"""" to """fillcolor="blue"""",
            "position:absolute" to "position:relative",
            "margin-top:0" to "margin-top:0;margin-top:1",
            "width:461.85pt" to "width:1in",
            "height:197.95pt" to "height:700pt",
            "rotation:315" to "rotation:30",
            "</v:shape>" to "<v:rect/></v:shape>",
            """<v:fill opacity=".5"/>""" to """<v:fill opacity=".5"><v:shadow/></v:fill>""",
            """anchory="margin"""" to """anchory="page"""",
            """opacity=".5"""" to """opacity=".001"""",
            """string="DRAFT"""" to """string=" """",
            """string="DRAFT"""" to """string="${"A".repeat(129)}"""",
            """string="DRAFT"""" to """string="Héllo"""",
            "font-size:1pt" to "font-size:2pt",
        )
        for ((original, replacement) in mutations) {
            val modified = saved.replaceFirst(original, replacement)
            val failure = assertThrows(NativeDocxReadException::class.java, {
                reader().read(source(modified), inspectImages = true)
            }, replacement)
            assertEquals("word/header1.xml", failure.part)
        }
    }

    @Test
    fun `a generated Word watermark in an existing header keeps its tint and rotation`() {
        val marked = generated(TextWatermark("REVIEW", "#C02040", .6, 90.0))
        val mark = reader().read(marked, { _, _, _ -> Font.createFont(Font.TRUETYPE_FONT, font.inputStream()) })
        val bytes = PdfEngine().render(mark, listOf(PdfFont("regular", font)))
        Loader.loadPDF(bytes).use { pdf ->
            assertEquals("VISIBLE_BODY", PDFTextStripper().getText(pdf).trim())
            val image = PDFRenderer(pdf).renderImageWithDPI(0, 72f)
            val color = 0xd9798c
            val painted = (0 until image.width).flatMap { x ->
                (0 until image.height).mapNotNull { y ->
                    (x to y).takeIf { image.getRGB(x, y) and 0xffffff == color }
                }
            }
            assertTrue(painted.isNotEmpty())
            assertTrue(painted.maxOf { it.second } - painted.minOf { it.second } >
                3 * (painted.maxOf { it.first } - painted.minOf { it.first }))
        }
    }

    @Test
    fun `a fully transparent generated Word watermark needs no font and adds no image`() {
        val marked = generated(TextWatermark("REVIEW", "#C02040", 0.0, 90.0))
        val model = reader().read(marked, { _, _, _ -> error("An invisible mark must not request its font") })
        val header = requireNotNull(model.flow?.header)
        assertTrue(header.blocks.filterIsInstance<PdfParagraph>().all { it.anchoredImages.isEmpty() })
    }

    private fun generated(watermark: TextWatermark): ByteArray = ByteArrayOutputStream().use { output ->
        val format = FormatRequest(DocumentFormat.DOCX)
        val requirements = GenerationRequirements(format, format, GenerationOptions(watermark))
        DocxProvider().generate(GenerationRequest(source("").inputStream(), requirements), output, GenerationContext())
        output.toByteArray()
    }

    private fun reader() = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }

    private fun source(watermark: String): ByteArray {
        val document = "word/document.xml"
        val typePart = "[Content_Types].xml"
        val relsPart = "word/_rels/document.xml.rels"
        val original = parts.getValue(document).decodeToString()
        val section = requireNotNull(Regex("""<w:sectPr\b[^>]*>.*?</w:sectPr>""", RegexOption.DOT_MATCHES_ALL).find(original)).value
        val reference = """<w:headerReference w:type="default" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" r:id="watermarkHeader"/>"""
        val headerSection = section.replace("<w:sectPr>", "<w:sectPr>$reference").replace("<w:pgMar ", "<w:pgMar w:header=\"100\" ")
        val body = """<w:p><w:r><w:t>VISIBLE_BODY</w:t></w:r></w:p>"""
        val replaced = original.substringBefore("<w:body>") + "<w:body>$body$headerSection</w:body>" + original.substringAfter("</w:body>")
        val type = """<Override PartName="/word/header1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml"/>"""
        val link = """<Relationship Id="watermarkHeader" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/header" Target="header1.xml"/>"""
        val header = """<w:hdr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
            xmlns:v="urn:schemas-microsoft-com:vml" xmlns:o="urn:schemas-microsoft-com:office:office" xmlns:w10="urn:schemas-microsoft-com:office:word">
            <w:p><w:pPr><w:spacing w:after="0"/><w:rPr><w:sz w:val="2"/></w:rPr></w:pPr><w:r>$watermark</w:r></w:p></w:hdr>"""
        return PdfFixture.zip(parts + mapOf(document to replaced.toByteArray(), "word/header1.xml" to header.toByteArray(),
            typePart to parts.getValue(typePart).decodeToString().replace("</Types>", "$type</Types>").toByteArray(),
            relsPart to parts.getValue(relsPart).decodeToString().replace("</Relationships>", "$link</Relationships>").toByteArray()))
    }

    private fun mark(): String = """<w:pict>
        <v:shapetype id="_x0000_t136" coordsize="21600,21600" o:spt="136" adj="10800" path="m@7,l@8,m@5,21600l@6,21600e">
          <v:formulas><v:f eqn="sum #0 0 10800"/><v:f eqn="prod #0 2 1"/><v:f eqn="sum 21600 0 @1"/><v:f eqn="sum 0 0 @2"/>
          <v:f eqn="sum 21600 0 @3"/><v:f eqn="if @0 @3 0"/><v:f eqn="if @0 21600 @1"/><v:f eqn="if @0 0 @2"/>
          <v:f eqn="if @0 @4 21600"/><v:f eqn="mid @5 @6"/><v:f eqn="mid @8 @5"/><v:f eqn="mid @7 @8"/>
          <v:f eqn="mid @6 @7"/><v:f eqn="sum @6 0 @5"/></v:formulas>
          <v:path textpathok="t" o:connecttype="custom" o:connectlocs="@9,0;@10,10800;@11,21600;@12,10800" o:connectangles="270,180,90,0"/>
          <v:textpath on="t" fitshape="t"/><v:handles><v:h position="#0,bottomRight" xrange="6629,14971"/></v:handles>
          <o:lock v:ext="edit" text="t" shapetype="t"/>
        </v:shapetype>
        <v:shape id="Watermark" type="#_x0000_t136" o:allowincell="f" fillcolor="silver" stroked="f"
          style="position:absolute;margin-left:0;margin-top:0;width:461.85pt;height:197.95pt;rotation:315;z-index:-251658752;mso-position-horizontal:center;mso-position-horizontal-relative:margin;mso-position-vertical:center;mso-position-vertical-relative:margin">
          <v:fill opacity=".5"/><v:textpath string="DRAFT" style="font-family:&quot;Liberation Sans&quot;;font-size:1pt"/>
          <w10:wrap anchorx="margin" anchory="margin"/>
        </v:shape></w:pict>"""

    private fun resource(path: String): ByteArray = requireNotNull(javaClass.getResourceAsStream(path)).use { it.readBytes() }
}
