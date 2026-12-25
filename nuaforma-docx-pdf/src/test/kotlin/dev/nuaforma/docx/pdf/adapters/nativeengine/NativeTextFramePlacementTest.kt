package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.contracts.GenerationLogging
import dev.nuaforma.contracts.LoggingMode
import dev.nuaforma.docx.pdf.NativeWordFeatureSupport
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.contentstream.operator.Operator
import org.apache.pdfbox.pdfparser.PDFStreamParser
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class NativeTextFramePlacementTest {
    private val part = "word/document.xml"
    private val source = requireNotNull(javaClass.getResourceAsStream("/floating-drawings/control/a4/source.docx"))
        .use { PdfFixture.unzip(it.readBytes()) }
    private val document = source.getValue(part).decodeToString()
    private val floating = requireNotNull(Regex("<wp:anchor\\b[^>]*>.*?</wp:anchor>", RegexOption.DOT_MATCHES_ALL).find(document)).value
    private val inline = "<wp:inline>" + floating.substring(floating.indexOf("<wp:extent"))
        .replace("<wp:wrapNone/>", "").replace("</wp:anchor>", "</wp:inline>")

    private fun readModel(xml: String): PdfDocument =
        NativeDocxReader(GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT))) { _, _, _ -> "fixture" }
            .read(PdfFixture.zip(source + (part to xml.toByteArray())))

    private fun read(xml: String): PdfTextBox = readModel(xml).blocks.filterIsInstance<PdfTextBox>().single()

    private fun rejected(xml: String, reason: String) {
        assertNotEquals(document, xml)
        val error = assertThrows(NativeDocxReadException::class.java) { read(xml) }
        assertEquals(reason, error.message)
        assertEquals(part, error.part)
    }

    @Test
    fun `a fixed frame keeps its leading table and subsequent body paragraphs separately`() {
        val margins = listOf("top", "left", "bottom", "right").joinToString("") {
            """<w:$it w:w="40" w:type="dxa"/>"""
        }
        fun cell(text: String) = """<w:tc><w:tcPr><w:tcW w:w="1000" w:type="dxa"/></w:tcPr>
            <w:p><w:r><w:t>$text</w:t></w:r></w:p></w:tc>"""
        val table = """<w:tbl><w:tblPr><w:tblW w:w="2000" w:type="dxa"/><w:tblLayout w:type="fixed"/>
            <w:tblCellMar>$margins</w:tblCellMar></w:tblPr><w:tblGrid><w:gridCol w:w="1000"/><w:gridCol w:w="1000"/></w:tblGrid>
            <w:tr>${cell("Label")}${cell("Value")}</w:tr></w:tbl>"""
        val frame = read(document.replaceFirst("<w:txbxContent>", "<w:txbxContent>$table"))
        assertEquals(listOf(50f, 50f), frame.leadingTable?.columnWidths)
        val cells = requireNotNull(frame.leadingTable).rows.single().cells
        assertEquals(2, cells.size)
        assertEquals(8f, (cells.first().blocks.single() as PdfParagraph).spaceAfter)
        assertEquals(1, frame.paragraphs.size)
    }

    @Test
    fun `an exact frame row keeps multiple paragraphs in the same cell`() {
        val paragraph = """<w:p><w:pPr><w:spacing w:after="0" w:line="220" w:lineRule="exact"/></w:pPr>
            <w:r><w:t>Fixed row text</w:t></w:r></w:p>"""
        val table = """<w:tbl><w:tblPr><w:tblW w:w="2000" w:type="dxa"/><w:tblLayout w:type="fixed"/>
            <w:tblCellMar><w:top w:w="40" w:type="dxa"/><w:left w:w="40" w:type="dxa"/>
            <w:bottom w:w="40" w:type="dxa"/><w:right w:w="40" w:type="dxa"/></w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="2000"/></w:tblGrid><w:tr><w:trPr><w:trHeight w:hRule="exact" w:val="600"/></w:trPr>
            <w:tc><w:tcPr><w:tcW w:w="2000" w:type="dxa"/></w:tcPr>$paragraph$paragraph</w:tc></w:tr></w:tbl>"""
        val frame = read(document.replaceFirst("<w:txbxContent>", "<w:txbxContent>$table"))
        val row = requireNotNull(frame.leadingTable).rows.single()
        assertEquals(32f, requireNotNull(row.exactHeight))
        assertEquals(2, row.cells.single().blocks.size)

        val mergedRows = table
            .replaceFirst("</w:tcPr>", """<w:vMerge w:val="restart"/></w:tcPr>""")
            .replace("</w:tr></w:tbl>", """</w:tr><w:tr><w:trPr><w:trHeight w:hRule="exact" w:val="600"/></w:trPr>
                <w:tc><w:tcPr><w:tcW w:w="2000" w:type="dxa"/><w:vMerge/></w:tcPr><w:p/></w:tc></w:tr></w:tbl>""")
        val merged = read(document.replaceFirst("<w:txbxContent>", "<w:txbxContent>$mergedRows"))
        assertEquals(2, merged.leadingTable?.rows?.first()?.cells?.single()?.rowSpan)

        val withTab = table.replaceFirst("<w:t>Fixed row text</w:t>", "<w:t>Fixed</w:t><w:tab/><w:t>row text</w:t>")
        val tabbedFrame = read(document.replaceFirst("<w:txbxContent>", "<w:txbxContent>$withTab"))
        val tabbedCell = requireNotNull(tabbedFrame.leadingTable).rows.single().cells.single()
        val tabbedParagraph = tabbedCell.blocks.first() as PdfParagraph
        assertEquals(1, tabbedParagraph.runs.count { it is PdfTab })
        assertTrue(tabbedParagraph.breakLongWords)

        val edges = listOf("top", "left", "bottom", "right", "insideH", "insideV").joinToString("") {
            """<w:$it w:val="single" w:sz="4" w:color="000000"/>"""
        }
        val ordinaryBodyTable = mergedRows.replace("""<w:tblLayout w:type="fixed"/>""", "<w:tblBorders>$edges</w:tblBorders>")
        val bodyXml = document.substringBefore("<w:body>") + "<w:body>$ordinaryBodyTable<w:sectPr>" +
            document.substringAfter("<w:sectPr>")
        val settings = "word/settings.xml"
        val modernMode = """<w:compat><w:compatSetting w:name="compatibilityMode"
            w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val patchedSettings = source.getValue(settings).decodeToString().replace("</w:settings>", "$modernMode</w:settings>")
        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "fixture" }
            .read(PdfFixture.zip(source + mapOf(part to bodyXml.toByteArray(), settings to patchedSettings.toByteArray())))
        val bodyTable = model.blocks.filterIsInstance<PdfTable>().single()
        assertEquals(PdfTableWidthPolicy.FIXED, bodyTable.widthPolicy)
        assertEquals(2, bodyTable.rows.first().cells.single().rowSpan)
        assertEquals(listOf(32f, 32f), bodyTable.rows.map { it.exactHeight })
    }

    @Test
    fun `unrotated fixed and autofit frames inherit omitted wrapping and internal margins`() {
        val body = Regex("<wps:bodyPr\\b[^>]*>")
        val explicit = """<wps:bodyPr rot="0" vert="horz" wrap="square" lIns="91440" tIns="45720" rIns="91440" bIns="45720">"""
        for (fit in listOf("noAutofit", "spAutoFit")) {
            val source = document.replace("<a:noAutofit/>", "<a:$fit/>")
            val omitted = read(source.replaceFirst(body, "<wps:bodyPr>"))
            val saved = read(source.replaceFirst(body, explicit))
            assertEquals(PdfMargins(3.6f, 7.2f, 3.6f, 7.2f), omitted.padding)
            assertEquals(saved.padding, omitted.padding)
            assertEquals(saved.autoFit, omitted.autoFit)
            assertEquals(saved.paragraphs.single().runs, omitted.paragraphs.single().runs)
        }
        rejected(document.replaceFirst(body, explicit.replace("square", "none")), "Unsupported text direction")
    }

    @Test
    fun `a fixed first-page side frame measures its percentage width from the text margins`() {
        val relative = """<wp14:sizeRelH xmlns:wp14="http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing" relativeFrom="margin"><wp14:pctWidth>40000</wp14:pctWidth></wp14:sizeRelH>"""
        val anchored = floating.replace("positionH relativeFrom=\"page\"", "positionH relativeFrom=\"margin\"")
            .replace("<wp:posOffset>1270000</wp:posOffset>", "<wp:posOffset>0</wp:posOffset>")
            .replace("<wp:wrapNone/>", """<wp:wrapSquare wrapText="bothSides"/>""")
            .replace("""<a:ext cx="2286000" cy="508000"/>""", """<a:ext cx="2286000" cy="508076"/>""")
            .replace("</wp:anchor>", "$relative</wp:anchor>")
        val xml = document.replace(floating, anchored)
        val model = readModel(xml)
        val box = model.blocks.filterIsInstance<PdfTextBox>().single()
        assertEquals(.4f * (model.page.width - model.page.margins.left - model.page.margins.right), box.width, .001f)
        assertEquals(PdfBoxAnchor.PAGE, box.anchor)
        assertNotNull(box.anchorParagraphId)
        rejected(xml.replace("508076", "509000"), "Inconsistent frame geometry")
    }

    @Test
    fun `an unwrapped paragraph frame uses its relative width while autofitting its text height`() {
        val namespace = "http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing"
        val relativeWidth = """<wp14:sizeRelH xmlns:wp14="$namespace" relativeFrom="margin"><wp14:pctWidth>40000</wp14:pctWidth></wp14:sizeRelH>"""
        val relativeHeight = """<wp14:sizeRelV xmlns:wp14="$namespace" relativeFrom="margin"><wp14:pctHeight>20000</wp14:pctHeight></wp14:sizeRelV>"""
        val anchored = floating.replace("positionV relativeFrom=\"page\"", "positionV relativeFrom=\"paragraph\"")
            .replace("<a:noAutofit/>", "<a:spAutoFit/>")
            .replace("</wp:anchor>", "$relativeWidth$relativeHeight</wp:anchor>")
        val xml = document.replace(floating, anchored)
            .replace("<w:body>", "<w:body><w:p><w:r><w:t>Prior paragraph</w:t></w:r></w:p>")
        val model = readModel(xml)
        val box = model.blocks.filterIsInstance<PdfTextBox>().single()
        assertEquals(.4f * (model.page.width - model.page.margins.left - model.page.margins.right), box.width, .001f)
        assertEquals(40f, box.height, .001f)
        assertEquals(box.height, read(xml.replace("20000</wp14:pctHeight>", "12000</wp14:pctHeight>")).height)
        assertEquals(box.height, read(xml.replace(relativeHeight, "")).height)
        assertEquals(PdfTextBoxAutoFit.HEIGHT, box.autoFit)
        assertEquals(PdfBoxAnchor.PARAGRAPH, box.anchor)
        assertNotNull(box.anchorParagraphId)
        val leading = read(document.replace(floating, anchored))
        assertEquals(box.width, leading.width)
        assertEquals(box.height, leading.height)
        assertEquals(box.anchor, leading.anchor)
        assertNull(leading.anchorParagraphId)
        rejected(xml.replace(relativeWidth, relativeWidth.replace("relativeFrom=\"margin\"", "relativeFrom=\"page\"")),
            "Relative frame sizing requires an unrotated fixed page frame with explicit offsets")
    }

    @Test
    fun `a fixed early text frame can wrap the following text along its left-side contour`() {
        val contour = """<wp:wrapTight wrapText="bothSides"><wp:wrapPolygon><wp:start x="275" y="0"/>
            <wp:lineTo x="275" y="21472"/><wp:lineTo x="21325" y="21472"/><wp:lineTo x="21325" y="0"/>
            <wp:lineTo x="275" y="0"/></wp:wrapPolygon></wp:wrapTight>"""
        val anchor = floating.replace("<wp:posOffset>1270000</wp:posOffset>", "<wp:posOffset>0</wp:posOffset>")
            .replace("<wp:wrapNone/>", contour)
            .replace("""cy="508000"""", """cy="1778000"""")
        val section = requireNotNull(Regex("""<w:sectPr\b.*?</w:sectPr>""", RegexOption.DOT_MATCHES_ALL).find(document)).value
        val story = document.replace(Regex("""<w:body\b.*?</w:body>""", RegexOption.DOT_MATCHES_ALL)) {
            val host = """<w:p><w:r><w:drawing>$anchor</w:drawing></w:r></w:p>"""
            val following = "<w:p><w:r><w:t>Body text beside the saved frame.</w:t></w:r></w:p>".repeat(10)
            "<w:body>$host$following$section</w:body>"
        }

        for (behind in listOf("0", "1")) {
            val model = readModel(story.replace("""behindDoc="0"""", """behindDoc="$behind""""))
            val box = model.blocks.filterIsInstance<PdfTextBox>().single()
            assertEquals(PdfBoxAnchor.PAGE, box.anchor)
            assertEquals(PdfBoxWrap.BOTH, box.wrap)
            assertEquals(PdfDrawingLayer.FOREGROUND, box.drawingOrder?.layer)
            assertNotNull(box.wrapInsets)
            assertTrue(model.blocks.filterIsInstance<PdfParagraph>().any { it.semantics?.id == box.anchorParagraphId })
        }

        val marginStory = story.replace("<w:body>", "<w:body><w:p><w:r><w:t>Earlier body line.</w:t></w:r></w:p>")
            .replace(Regex("""<wp:positionV\b[^>]*>.*?</wp:positionV>"""),
                """<wp:positionV relativeFrom="margin"><wp:posOffset>1524000</wp:posOffset></wp:positionV>""")
        val marginModel = readModel(marginStory)
        val marginFrame = marginModel.blocks.filterIsInstance<PdfTextBox>().single()
        assertEquals(marginModel.page.margins.top + 120f, marginFrame.top, .001f)
        assertEquals(PdfBoxAnchor.PAGE, marginFrame.anchor)
        assertEquals(PdfBoxWrap.BOTH, marginFrame.wrap)
        assertNotNull(marginFrame.anchorParagraphId)
    }

    @Test
    fun `a right aligned full width autofit frame positions its visible right edge at the margin`() {
        val fullWidth = 6_094_730 // Two points narrower than the fixture's text area.
        val anchor = floating.replace("positionH relativeFrom=\"page\"", "positionH relativeFrom=\"margin\"")
            .replace("<wp:posOffset>1270000</wp:posOffset>", "<wp:align>right</wp:align>")
            .replace("positionV relativeFrom=\"page\"", "positionV relativeFrom=\"paragraph\"")
            .replace("cx=\"2286000\"", "cx=\"$fullWidth\"")
            .replace("distL=\"0\"", "distL=\"114300\"")
            .replace("distR=\"0\"", "distR=\"114300\"")
            .replace("<wp:wrapNone/>", """<wp:wrapSquare wrapText="bothSides"/>""")
            .replace("<a:noAutofit/>", "<a:spAutoFit/>")
        fun frame(rightEffect: Int): PdfTextBox {
            val drawing = anchor.replace("r=\"0\" b=\"0\"", "r=\"$rightEffect\" b=\"0\"")
            return read(document.replace(floating, drawing))
        }
        val plain = frame(0)
        val extended = frame(25_400)
        assertEquals(PdfTextBoxAutoFit.HEIGHT, extended.autoFit)
        assertEquals(PdfBoxWrap.TOP_BOTTOM, extended.wrap)
        assertEquals(plain.width, extended.width)
        assertEquals(2f, plain.left - extended.left, .001f)
    }

    @Test
    fun `an overlay on a dedicated picture cover retains only the picture wrapping`() {
        val photoSource = requireNotNull(javaClass.getResourceAsStream("/own-engine-anchored-images/left/source.docx"))
            .use { PdfFixture.unzip(it.readBytes()) }
        val photoDocument = photoSource.getValue(part).decodeToString()
        val section = requireNotNull(Regex("<w:sectPr\\b[^>]*>.*?</w:sectPr>", RegexOption.DOT_MATCHES_ALL).find(photoDocument)).value
        val photo = requireNotNull(Regex("<w:r><w:drawing>.*?</w:drawing></w:r>", RegexOption.DOT_MATCHES_ALL).find(photoDocument)).value
            .replace("cx=\"1219200\" cy=\"1219200\"", "cx=\"7264400\" cy=\"10185400\"")
            .replace(Regex("<wp:wrapSquare[^>]*/>"), """<wp:wrapSquare wrapText="bothSides"/>""")
            .replace(Regex("<wp:positionH[^>]*>.*?</wp:positionH>"), """<wp:positionH relativeFrom="page"><wp:posOffset>0</wp:posOffset></wp:positionH>""")
            .replace(Regex("<wp:positionV[^>]*>.*?</wp:positionV>"), """<wp:positionV relativeFrom="page"><wp:posOffset>0</wp:posOffset></wp:positionV>""")
        val box = floating.replace("positionV relativeFrom=\"page\"", "positionV relativeFrom=\"paragraph\"")
            .replace("<wp:wrapNone/>", """<wp:wrapSquare wrapText="bothSides"/>""")
            .replace("relativeHeight=\"0\"", "relativeHeight=\"262144\"")
        val preamble = photoDocument.substringBefore("<w:body>").replace("<w:document ",
            """<w:document xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape" """)
        fun readCover(extraText: String = "", picture: String = photo, following: String = section, overlay: String = box): PdfDocument {
            val body = "<w:p><w:pPr>$section</w:pPr>$picture<w:r><w:drawing>$overlay</w:drawing></w:r>$extraText</w:p>" +
                "<w:p><w:r><w:t>Second page</w:t></w:r></w:p>$following"
            val xml = "$preamble<w:body>$body</w:body></w:document>"
            return NativeDocxReader(GenerationContext()) { _, _, _ -> "fixture" }
                .read(PdfFixture.zip(photoSource + (part to xml.toByteArray())))
        }

        val cover = readCover().pageSequences.first().blocks
        assertEquals(PdfBoxWrap.NONE, cover.filterIsInstance<PdfTextBox>().single().wrap)
        assertEquals(PdfImageWrap.BOTH, cover.filterIsInstance<PdfParagraph>().single().anchoredImages.single().wrap)
        assertThrows(NativeDocxReadException::class.java) { readCover("<w:r><w:t>Visible cover flow</w:t></w:r>") }

        val backgroundPhoto = photo.replace("behindDoc=\"0\"", "behindDoc=\"1\"")
        val backgroundBox = box.replace("behindDoc=\"0\"", "behindDoc=\"1\"")
            .replace("<a:off x=\"0\" y=\"0\"/>", "<a:off x=\"2831400\" y=\"3094200\"/>")
            .replace("<a:noAutofit/>", "")
            .replace("</w:pPr>", "<w:textDirection w:val=\"btLr\"/></w:pPr>")
        val backgroundCover = readCover(picture = backgroundPhoto, overlay = backgroundBox).pageSequences.first().blocks
        val overlay = backgroundCover.filterIsInstance<PdfTextBox>().single()
        val backdrop = backgroundCover.filterIsInstance<PdfParagraph>().single().anchoredImages.single()
        assertEquals(PdfDrawingLayer.BACKGROUND, overlay.drawingOrder?.layer)
        assertEquals(PdfBoxWrap.NONE, overlay.wrap)
        assertEquals(PdfDrawingLayer.BACKGROUND, backdrop.drawingOrder?.layer)
        assertTrue(requireNotNull(overlay.drawingOrder).stackingOrder > requireNotNull(backdrop.drawingOrder).stackingOrder)
        assertThrows(NativeDocxReadException::class.java) { readCover(picture = photo, overlay = backgroundBox) }

        val fullBleed = photo.replace("cx=\"7264400\" cy=\"10185400\"", "cx=\"7620000\" cy=\"11430000\"")
        val continuous = if (section.contains("<w:type ")) {
            section.replace(Regex("<w:type [^>]*/>"), """<w:type w:val="continuous"/>""")
        } else section.replace("</w:sectPr>", """<w:type w:val="continuous"/></w:sectPr>""")
        val backgroundContinuation = readCover(picture = backgroundPhoto, following = continuous, overlay = backgroundBox)
        assertEquals(2, backgroundContinuation.pageSequences.size)
        assertEquals(PdfImageWrap.NONE, backgroundContinuation.pageSequences.first().blocks
            .filterIsInstance<PdfParagraph>().single().anchoredImages.single().wrap)
        assertTrue(backgroundContinuation.pageSequences.last().blocks.filterIsInstance<PdfParagraph>().single()
            .runs.filterIsInstance<PdfTextRun>().any { it.text == "Second page" })
        for (next in listOf(section, continuous)) {
            val model = readCover(picture = fullBleed, following = next)
            assertEquals(2, model.pageSequences.size)
            val picture = model.pageSequences.first().blocks.filterIsInstance<PdfParagraph>().single().anchoredImages.single()
            assertEquals(PdfBoxAnchor.PAGE, picture.anchor)
            assertEquals(PdfImageWrap.NONE, picture.wrap)
            assertEquals(model.page.width, picture.image.width, .001f)
            assertEquals(model.page.height, picture.image.height, .001f)
        }
        assertThrows(NativeDocxReadException::class.java) {
            readCover(picture = fullBleed.replace("cy=\"11430000\"", "cy=\"10185400\""), following = continuous)
        }
    }

    @Test
    fun `nonvisual frame identity preserves geometry while a hidden frame remains explicit`() {
        val xml = document.replace("<wps:cNvSpPr", """<wps:cNvPr id="1" name="Footer frame" descr="Editing description"/><wps:cNvSpPr""")
        val original = read(document)
        val named = read(xml)
        assertEquals(original.left, named.left)
        assertEquals(original.top, named.top)
        assertEquals(original.paragraphs.single().runs, named.paragraphs.single().runs)
        rejected(xml.replace("id=\"1\" name=\"Footer frame\"", "id=\"1\" name=\"Footer frame\" hidden=\"1\""),
            "Unsupported nonvisual frame properties")
    }

    private fun emptyMarginMarker(horizontal: Long, vertical: Long): String {
        val number = RegexOption.DOT_MATCHES_ALL
        return floating.replace("behindDoc=\"0\"", "behindDoc=\"1\"")
            .replace(Regex("<wp:positionH[^>]*>.*?</wp:positionH>", number),
                """<wp:positionH relativeFrom="margin"><wp:posOffset>$horizontal</wp:posOffset></wp:positionH>""")
            .replace(Regex("<wp:positionV[^>]*>.*?</wp:positionV>", number),
                """<wp:positionV relativeFrom="paragraph"><wp:posOffset>$vertical</wp:posOffset></wp:positionV>""")
            .replace(Regex("<wp:extent[^>]*>"), """<wp:extent cx="304800" cy="393700"/>""")
            .replace("<wp:wrapNone/>", """<wp:wrapSquare wrapText="bothSides" distT="0"/>""")
            .replace(Regex("<wps:spPr>.*?</wps:spPr>", number), """<wps:spPr>
                <a:xfrm><a:off x="5197093" y="3581880"/><a:ext cx="297815" cy="396240"/></a:xfrm>
                <a:prstGeom prst="rect"><a:avLst/></a:prstGeom><a:noFill/><a:ln><a:noFill/></a:ln></wps:spPr>""")
            .replace(Regex("<w:txbxContent>.*?</w:txbxContent>", number),
                """<w:txbxContent><w:p><w:pPr><w:textDirection w:val="btLr"/></w:pPr></w:p></w:txbxContent>""")
    }

    @Test
    fun `a trailing unrotated background frame retains both paragraphs without wrapping an empty mark`() {
        val shape = floating.replace("behindDoc=\"0\"", "behindDoc=\"1\"")
            .replace(Regex("<wp:positionH[^>]*>.*?</wp:positionH>"),
                """<wp:positionH relativeFrom="margin"><wp:posOffset>215900</wp:posOffset></wp:positionH>""")
            .replace(Regex("<wp:positionV[^>]*>.*?</wp:positionV>"),
                """<wp:positionV relativeFrom="paragraph"><wp:posOffset>635000</wp:posOffset></wp:positionV>""")
            .replace("<wp:wrapNone/>", """<wp:wrapSquare wrapText="bothSides" distT="0"/>""")
            .replace("""<a:off x="0" y="0"/>""", """<a:off x="2831400" y="3094200"/>""")
            .replace("<a:noAutofit/>", "")
            .replace(Regex("<w:txbxContent>.*?</w:txbxContent>", RegexOption.DOT_MATCHES_ALL),
                """<w:txbxContent>
                  <w:p><w:pPr><w:textDirection w:val="btLr"/></w:pPr><w:r><w:t>First frame line</w:t></w:r></w:p>
                  <w:p><w:pPr><w:textDirection w:val="btLr"/></w:pPr><w:r><w:t>Second frame line</w:t></w:r></w:p>
                </w:txbxContent>""")
        val tail = "<w:p><w:r><w:drawing>$shape</w:drawing></w:r></w:p>"
        val xml = document.replace("<w:r><w:drawing>$floating</w:drawing></w:r>", "")
            .replace("<w:sectPr>", "$tail<w:sectPr>")
        val model = readModel(xml)
        val frame = model.blocks.filterIsInstance<PdfTextBox>().single()
        assertEquals(PdfBoxAnchor.PARAGRAPH, frame.anchor)
        assertEquals(PdfBoxWrap.NONE, frame.wrap)
        assertEquals(PdfDrawingLayer.BACKGROUND, frame.drawingOrder?.layer)
        assertEquals(model.page.margins.left + 17f, frame.left, .001f)
        assertEquals(50f, frame.top, .001f)
        assertEquals(listOf("First frame line", "Second frame line"), frame.paragraphs.map { paragraph ->
            paragraph.runs.filterIsInstance<PdfTextRun>().joinToString("") { it.text }
        })
        assertThrows(NativeDocxReadException::class.java) {
            readModel(xml.replace("$tail<w:sectPr>", "$tail<w:p><w:r><w:t>More text</w:t></w:r></w:p><w:sectPr>"))
        }
    }

    @Test
    fun `only an empty transparent square wrapped header marker stays outside the print model`() {
        val shape = emptyMarginMarker(0, 0)
        assertTrue(requireNotNull(readHeaderModel(shape).pageSequences.single().flow?.header).blocks.none { it is PdfTextBox })
        assertThrows(NativeDocxReadException::class.java) {
            readHeaderModel(shape.replace("</w:pPr></w:p></w:txbxContent>", "</w:pPr><w:r><w:t>Visible</w:t></w:r></w:p></w:txbxContent>"))
        }
    }

    @Test
    fun `only an unpainted body margin marker outside the text column is omitted`() {
        fun sourceWith(marker: String) = document.replace(floating, marker)
            .replace("<w:body>", "<w:body><w:p><w:r><w:t>Before the anchor</w:t></w:r></w:p>")
        val marker = emptyMarginMarker(-600_000, 4_787_900)
        assertTrue(readModel(sourceWith(marker)).blocks.none { it is PdfTextBox })
        val unsafe = listOf(emptyMarginMarker(-200_000, 4_787_900),
            marker.replace("</w:pPr></w:p></w:txbxContent>", "</w:pPr><w:r><w:t>Visible</w:t></w:r></w:p></w:txbxContent>"),
            marker.replace("<a:noFill/><a:ln>", """<a:solidFill><a:srgbClr val="AA4433"/></a:solidFill><a:ln>"""))
        for (invalid in unsafe) {
            assertNotEquals(marker, invalid)
            assertEquals(part, assertThrows(NativeDocxReadException::class.java) { readModel(sourceWith(invalid)) }.part)
        }
    }

    @Test
    fun `blank full width tight wrapped header paint clips to the physical page`() {
        val multiline = RegexOption.DOT_MATCHES_ALL
        val contour = """<wp:wrapTight wrapText="bothSides"><wp:wrapPolygon><wp:start x="0" y="0"/>
            <wp:lineTo x="0" y="21000"/><wp:lineTo x="21600" y="21000"/><wp:lineTo x="21600" y="0"/>
            <wp:lineTo x="0" y="0"/></wp:wrapPolygon></wp:wrapTight>"""
        val shape = floating.replace("behindDoc=\"0\"", "behindDoc=\"1\"")
            .replace(Regex("<wp:positionH[^>]*>.*?</wp:positionH>", multiline),
                """<wp:positionH relativeFrom="page"><wp:posOffset>-254000</wp:posOffset></wp:positionH>""")
            .replace(Regex("<wp:positionV[^>]*>.*?</wp:positionV>", multiline),
                """<wp:positionV relativeFrom="page"><wp:posOffset>0</wp:posOffset></wp:positionV>""")
            .replace(Regex("<wp:extent[^>]*>"), """<wp:extent cx="9144000" cy="635000"/>""")
            .replace("<wp:wrapNone/>", contour)
            .replace(Regex("<wps:spPr>.*?</wps:spPr>", multiline), """<wps:spPr>
                <a:xfrm><a:off x="0" y="0"/><a:ext cx="9144000" cy="635000"/></a:xfrm>
                <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
                <a:solidFill><a:srgbClr val="0099FF"/></a:solidFill><a:ln><a:noFill/></a:ln></wps:spPr>""")
            .replace(Regex("<w:txbxContent>.*?</w:txbxContent>", multiline), "<w:txbxContent><w:p/></w:txbxContent>")
        val sequence = readHeaderModel(shape).pageSequences.single()
        val frame = requireNotNull(sequence.flow?.header).blocks.filterIsInstance<PdfTextBox>().single()
        assertEquals(PdfBoxAnchor.PAGE, frame.anchor)
        assertEquals(PdfBoxWrap.NONE, frame.wrap)
        assertEquals(0f, frame.left)
        assertEquals(sequence.page.width, frame.width)
        assertEquals(50f, frame.height)
        assertEquals(PdfColor(0, 153, 255), frame.fill)
        assertThrows(NativeDocxReadException::class.java) {
            readHeaderModel(shape.replace("<w:p/></w:txbxContent>", "<w:p><w:r><w:t>Visible</w:t></w:r></w:p></w:txbxContent>"))
        }
        assertThrows(NativeDocxReadException::class.java) { readHeaderModel(shape.replaceFirst("y=\"21000\"", "y=\"20000\"")) }
    }

    private fun readHeaderModel(drawing: String): PdfDocument {
        val preamble = document.substringBefore("<w:body>").replace("<w:document", "<w:hdr").replace("</w:document>", "</w:hdr>")
        val header = "$preamble<w:p><w:r><w:drawing>$drawing</w:drawing></w:r></w:p></w:hdr>"
        val body = document.replaceFirst("<w:sectPr>",
            """<w:sectPr><w:headerReference xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" w:type="default" r:id="emptyMarkerHeader"/>""")
            .replace("<w:pgMar ", "<w:pgMar w:header=\"0\" ")
        val types = source.getValue("[Content_Types].xml").decodeToString().replace("</Types>",
            """<Override PartName="/word/header1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml"/></Types>""")
        val rels = "word/_rels/document.xml.rels"
        val links = source.getValue(rels).decodeToString().replace("</Relationships>",
            """<Relationship Id="emptyMarkerHeader" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/header" Target="header1.xml"/></Relationships>""")
        val parts = source + mapOf(part to body.toByteArray(), "[Content_Types].xml" to types.toByteArray(),
            rels to links.toByteArray(), "word/header1.xml" to header.toByteArray())
        return NativeDocxReader(GenerationContext()) { _, _, _ -> "fixture" }.read(PdfFixture.zip(parts))
    }

    private fun readFooter(footer: String, footerOffset: Int = 420): PdfPageBand? {
        val attributes = document.substringAfter("<w:document").substringBefore(">")
        val parts = source.toMutableMap()
        val types = "[Content_Types].xml"
        val declared = """<Override PartName="/word/footer1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/>"""
        parts[types] = parts.getValue(types).decodeToString().replace("</Types>", "$declared</Types>").toByteArray()
        val relationships = "word/_rels/document.xml.rels"
        val link = """<Relationship Id="shortFooter" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer" Target="footer1.xml"/>"""
        parts[relationships] = parts.getValue(relationships).decodeToString()
            .replace("</Relationships>", "$link</Relationships>").toByteArray()
        val reference = """<w:footerReference xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
            w:type="default" r:id="shortFooter"/>"""
        val section = requireNotNull(Regex("""<w:sectPr\b[^>]*>""").find(document)).value
        parts[part] = document.replaceFirst(section, section + reference)
            .replaceFirst("<w:pgMar ", """<w:pgMar w:footer="$footerOffset" """).toByteArray()
        parts["word/footer1.xml"] = "<w:ftr$attributes>$footer</w:ftr>".toByteArray()
        return NativeDocxReader(GenerationContext()) { _, _, _ -> "fixture" }
            .read(PdfFixture.zip(parts)).flow?.footer
    }

    @Test
    fun `a very short blank footer host does not move its one page-absolute text frame`() {
        val frame = floating.replace(Regex("""(<wp:position[HV] relativeFrom=)"[^"]+""""), """${'$'}1"page"""")
        fun footer(line: Int): PdfPageBand = requireNotNull(readFooter("""<w:p><w:pPr><w:spacing w:line="$line"
            w:lineRule="auto" w:before="0" w:after="0"/></w:pPr><w:r><w:drawing>$frame</w:drawing></w:r></w:p>"""))

        val short = footer(14).blocks.single() as PdfTextBox
        val normal = footer(240).blocks
        val ordinaryFrame = normal.filterIsInstance<PdfTextBox>().single()
        assertEquals(PdfBoxAnchor.PAGE, short.anchor)
        assertEquals(ordinaryFrame.left, short.left)
        assertEquals(ordinaryFrame.top, short.top)
        assertEquals(ordinaryFrame.paragraphs.map { it.runs }, short.paragraphs.map { it.runs })
        assertEquals(1, normal.filterIsInstance<PdfParagraph>().size)
    }

    @Test
    fun `an unprinted one-point footer inside the bottom margin needs no layout box`() {
        fun paragraph(text: String = "", shade: String = "", size: Int = 2) = """<w:p><w:pPr>
            <w:spacing w:line="14" w:lineRule="auto" w:before="0" w:after="0"/>$shade
            <w:rPr><w:sz w:val="$size"/></w:rPr></w:pPr>$text</w:p>"""
        assertNull(readFooter(paragraph()))
        assertNotNull(readFooter(paragraph(text = "<w:r><w:t>Visible footer</w:t></w:r>")))
        assertNotNull(readFooter(paragraph(shade = """<w:shd w:val="clear" w:color="auto" w:fill="FFFF00"/>""")))
        assertNotNull(readFooter(paragraph(size = 22)))
    }

    @Test
    fun `a dedicated inline text frame retains its host paragraph and rejects incompatible shape policies`() {
        val hostStart = "<w:body><w:p>"
        val hostGeometry = "<w:pPr><w:jc w:val=\"center\"/><w:spacing w:line=\"360\" w:lineRule=\"auto\"/></w:pPr>"
        val body = document.replace(floating, inline)
            .replaceFirst(Regex("<w:body><w:p><w:pPr>.*?</w:pPr>"), hostStart + hostGeometry)
            .replaceFirst(Regex("</w:drawing></w:r><w:r>.*?F00_BODY</w:t></w:r>"), "</w:drawing></w:r>")
        val frame = read(body)
        assertEquals(PdfBoxAnchor.PARAGRAPH, frame.anchor)
        assertEquals(180f, frame.width)
        assertEquals(40f, frame.height)
        assertEquals(PdfAlignment.CENTER, frame.inlineParagraph?.format?.alignment)
        assertEquals(1.5f, frame.inlineParagraph?.format?.automaticLineSpacing?.multiple)
        val implicit = read(body.replace("<wps:cNvSpPr txBox=\"1\"/>", "<wps:cNvSpPr/>"))
        assertEquals(frame.paragraphs.single().runs, implicit.paragraphs.single().runs)
        assertEquals(frame.inlineParagraph?.format, implicit.inlineParagraph?.format)
        assertEquals(frame.width, implicit.width)
        assertEquals(frame.height, implicit.height)
        val noBorders = """<w:pBdr><w:top w:val="nil"/><w:bottom w:val="nil"/></w:pBdr>"""
        assertNull(read(body.replace(hostGeometry, hostGeometry.replace("</w:pPr>", "$noBorders</w:pPr>"))).inlineParagraph?.borders)
        val centered = body.replace("anchor=\"t\"", "anchor=\"ctr\"")
        assertEquals(PdfVerticalAlignment.CENTER,
            read(centered.replace("<wps:cNvSpPr txBox=\"1\"/>", "<wps:cNvSpPr/>")).verticalAlignment)
        val direction = """<w:textDirection w:val="btLr"/>"""
        val marked = inline.replaceFirst("<w:pPr>", "<w:pPr>$direction")
        assertEquals(frame.paragraphs.single().runs, read(body.replace(inline, marked)).paragraphs.single().runs)
        rejected(body.replace(inline, marked.replace(direction, direction + direction)), "Duplicate frame paragraph direction")

        val cases = listOf(
            inline.replace("<wp:inline>", "<wp:inline distT=\"1\">") to "Unsupported inline frame distances",
            inline.replace("<wp:inline>", "<wp:inline extra=\"0\">") to "Unsupported inline frame distances",
            inline.replace("<wps:cNvSpPr txBox=\"1\"/>", "<wps:cNvSpPr txBox=\"1\" extra=\"0\"/>") to "Unsupported nonvisual inline frame properties",
            inline.replace("<wps:cNvSpPr txBox=\"1\"/>", "<wps:cNvSpPr txBox=\"1\"><a:spLocks noChangeArrowheads=\"0\"/></wps:cNvSpPr>") to "Unsupported nonvisual inline frame properties",
            inline.replace("<a:xfrm rot=\"0\">", "<a:xfrm rot=\"60000\">") to "Inline text frames require fixed unrotated body geometry",
            inline.replace("<a:noAutofit/>", "<a:spAutoFit/>").replace("wrap=\"square\"", "wrap=\"none\"") to
                "Inline text frames require fixed unrotated body geometry",
        )
        for ((shape, reason) in cases) rejected(body.replace(inline, shape), reason)
        val cachedHeight = inline.replace("<a:noAutofit/>", "<a:spAutoFit/>")
            .replace("""<a:ext cx="2286000" cy="508000"/>""", """<a:ext cx="2286000" cy="127000"/>""")
            .replace(Regex("<a:ln\\b[^>]*>.*?</a:ln>", RegexOption.DOT_MATCHES_ALL), "<a:ln><a:noFill/></a:ln>")
        val measured = read(body.replace(inline, cachedHeight))
        assertEquals(PdfTextBoxAutoFit.HEIGHT, measured.autoFit)
        assertEquals(180f, measured.width)
        assertNotNull(measured.inlineParagraph)
    }

    @Test
    fun `a borderless automatic height frame keeps its explicit horizontal Chinese text`() {
        val text = "中文标题 FrameText 示例"
        val content = """<w:txbxContent><w:p><w:pPr><w:spacing w:line="280" w:lineRule="exact"/></w:pPr>
            <w:r><w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun" w:hint="eastAsia"/>
            <w:sz w:val="20"/></w:rPr><w:t>$text</w:t></w:r></w:p></w:txbxContent>""".trimIndent()
        val frame = inline.replace("<a:noAutofit/>", "<a:spAutoFit/>")
            .replace(Regex("<a:ln\\b[^>]*>.*?</a:ln>", RegexOption.DOT_MATCHES_ALL), "<a:ln><a:noFill/></a:ln>")
            .replace(Regex("<w:txbxContent>.*?</w:txbxContent>", RegexOption.DOT_MATCHES_ALL), content)
        val source = document.replace(floating, frame)
            .replaceFirst(Regex("</w:drawing></w:r><w:r>.*?F00_BODY</w:t></w:r>"), "</w:drawing></w:r>")

        assertEquals(text, read(source).paragraphs.single().runs.filterIsInstance<PdfTextRun>().joinToString("") { it.text })
        val automatic = source.replace("w:line=\"280\" w:lineRule=\"exact\"", "w:line=\"276\" w:lineRule=\"auto\"")
            .replace("Times New Roman", "SimSun")
        val printed = read(automatic).paragraphs.single()
        assertEquals(1.15f, printed.format.automaticLineSpacing?.multiple)
        assertEquals(text, printed.runs.filterIsInstance<PdfTextRun>().joinToString("") { it.text })
        val quotedText = "中文标题\u201C示例\u201D"
        val quoted = read(automatic.replace(text, quotedText)).paragraphs.single()
        assertEquals(quotedText, quoted.runs.filterIsInstance<PdfTextRun>().joinToString("") { it.text })
        assertEquals(PdfEastAsianLineBreakRules(cannotStartLine = "\u201D", cannotEndLine = "\u201C"), quoted.eastAsianLineBreakRules)
        val han = "中文标题示例"
        val separateLatinFace = automatic.replace(text, han)
            .replace("w:ascii=\"SimSun\" w:hAnsi=\"SimSun\"", "w:ascii=\"Times New Roman\" w:hAnsi=\"Times New Roman\"")
            .replace("<w:spacing w:line=\"276\"", "<w:jc w:val=\"both\"/><w:spacing w:line=\"276\"")
        val justified = read(separateLatinFace).paragraphs.single()
        assertEquals(PdfAlignment.JUSTIFY, justified.format.alignment)
        assertTrue(justified.eastAsianCharacterWrapping)
        assertEquals(han, justified.runs.filterIsInstance<PdfTextRun>().joinToString("") { it.text })
        val mixedQuotes = "中文标题\u201C示例\u201D"
        val sourceWithQuotes = separateLatinFace.replace(han, mixedQuotes)
        for (explicitHint in listOf(false, true)) {
            val input = if (explicitHint) sourceWithQuotes else sourceWithQuotes.replace(" w:hint=\"eastAsia\"", "")
            val mixedDocument = NativeDocxReader(GenerationContext()) { family, _, _ -> family.replace(' ', '-') }
                .read(PdfFixture.zip(this.source + (part to input.toByteArray())))
            val mixed = mixedDocument.blocks.filterIsInstance<PdfTextBox>().single().paragraphs.single()
            val quoteRuns = mixed.runs.filterIsInstance<PdfTextRun>()
            assertEquals(mixedQuotes, quoteRuns.joinToString("") { it.text })
            assertEquals(if (explicitHint) listOf("SimSun") else listOf("SimSun", "Times-New-Roman", "SimSun", "Times-New-Roman"),
                quoteRuns.map { it.style.fontId })
            assertEquals(quoted.eastAsianLineBreakRules, mixed.eastAsianLineBreakRules)
        }
        rejected(source.replace("<a:spAutoFit/>", "<a:noAutofit/>"),
            "Non-default font hints require qualified horizontal text or an explicit Hebrew direction")
    }

    @Test
    fun `inline frames keep a leading soft line break and tolerate unpainted terminal space`() {
        val props = """<w:pPr><w:spacing w:before="120" w:after="80" w:line="240" w:lineRule="auto"/></w:pPr>"""
        val plain = document.replace(floating, inline)
            .replaceFirst(Regex("<w:body><w:p><w:pPr>.*?</w:pPr>"), "<w:body><w:p>$props")
            .replaceFirst(Regex("</w:drawing></w:r><w:r>.*?F00_BODY</w:t></w:r>"), "</w:drawing></w:r>")
        val space = """<w:r><w:t xml:space="preserve"> </w:t></w:r>"""
        val decorated = plain.replaceFirst("</w:drawing></w:r>", "</w:drawing></w:r>$space")
        val expected = requireNotNull(read(plain).inlineParagraph)
        val same = requireNotNull(read(decorated).inlineParagraph)
        assertEquals(expected.runs, same.runs)
        assertEquals(expected.spaceBefore, same.spaceBefore)
        assertEquals(expected.spaceAfter, same.spaceAfter)

        val line = """<w:r><w:rPr><w:sz w:val="32"/></w:rPr><w:br/></w:r>"""
        val withBreak = decorated.replaceFirst("<w:r><w:drawing>", "$line<w:r><w:drawing>")
        val blocks = readModel(withBreak).blocks
        val prefix = blocks[0] as PdfParagraph
        val frame = requireNotNull((blocks[1] as PdfTextBox).inlineParagraph)
        assertEquals(16f, prefix.minimumLineStyle?.size)
        assertEquals(6f, prefix.spaceBefore)
        assertEquals(0f, prefix.spaceAfter)
        assertTrue(prefix.format.keepWithNext)
        assertEquals(0f, frame.spaceBefore)
        assertEquals(4f, frame.spaceAfter)

        val underline = """<w:r><w:rPr><w:u w:val="single"/></w:rPr><w:t xml:space="preserve"> </w:t></w:r>"""
        rejected(decorated.replace(space, underline), "Inline text frames require a dedicated body paragraph")
    }

    @Test
    fun `an inline text frame keeps a terminal physical page break after the frame`() {
        val plain = document.replace(floating, inline)
            .replaceFirst(Regex("</w:drawing></w:r><w:r>.*?F00_BODY</w:t></w:r>"), "</w:drawing></w:r>")
        val hardBreak = """<w:r><w:br w:type="page"/></w:r>"""
        val saved = plain.replaceFirst("</w:drawing></w:r>", "</w:drawing></w:r>$hardBreak")
        val blocks = readModel(saved).blocks
        val frame = blocks[0] as PdfTextBox
        val boundary = blocks[1] as PdfParagraph
        assertEquals(read(plain).inlineParagraph?.format, frame.inlineParagraph?.format)
        assertTrue(boundary.runs.single() is PdfPageBreak)
        assertEquals(1f / 240f, boundary.format.automaticLineSpacing?.multiple)
        rejected(saved.replace(hardBreak, hardBreak.replace("page", "column")),
            "Inline text frames require a dedicated body paragraph")
    }

    @Test
    fun `inline text frames next to visible text report the frame rather than a picture property`() {
        val adjacentRun = document.replace(floating, inline)
        val sameRun = adjacentRun.replaceFirst("</w:drawing></w:r><w:r>", "</w:drawing>")
        assertNotEquals(adjacentRun, sameRun)
        for (mixed in listOf(adjacentRun, sameRun)) {
            rejected(mixed, "Inline text frames require a dedicated body paragraph")
        }
    }

    @Test
    fun `anchored shapes preserve text and paint with inactive style references`() {
        val black = """<a:scrgbClr r="0" g="0" b="0"/>"""
        val refs = listOf("lnRef", "fillRef", "effectRef").joinToString("") { """<a:$it idx="0">$black</a:$it>""" }
        val style = """<wps:style>$refs<a:fontRef idx="minor"/></wps:style>"""
        val implicit = document.replace("""<wps:cNvSpPr txBox="1"/>""", "<wps:cNvSpPr/>")
            .replace("<wps:txbx>", "$style<wps:txbx>")
        assertNotEquals(document, implicit)
        val explicit = read(document)
        val themed = implicit.replace(black, """<a:schemeClr val="accent1"/>""")
        for (input in listOf(implicit, themed)) {
            val actual = read(input)
            assertEquals(explicit.paragraphs.map { it.runs }, actual.paragraphs.map { it.runs })
            assertEquals(explicit.paragraphs.map { it.format }, actual.paragraphs.map { it.format })
            assertEquals(explicit.fill, actual.fill)
            assertEquals(explicit.border, actual.border)
            assertEquals(explicit.padding, actual.padding)
            assertEquals(explicit.width, actual.width)
            assertEquals(explicit.height, actual.height)
        }
        rejected(implicit.replaceFirst("""idx="0"""", """idx="1""""), "Unsupported shape content")
        rejected(implicit.replace("<wps:cNvSpPr/>", """<wps:cNvSpPr txBox="0"/>"""), "Text frame required")
    }

    @Test
    fun `transparent fixed text frames retain direct font and color despite a saved dark reference`() {
        val directColor = """<w:color w:val="2865A3"/>"""
        val noPaint = floating.replaceFirst("""<a:solidFill><a:srgbClr val="FF0000"/></a:solidFill>""", "<a:noFill/>")
            .replaceFirst(Regex("""<a:ln\b[^>]*>.*?</a:ln>""", RegexOption.DOT_MATCHES_ALL), "<a:ln><a:noFill/></a:ln>")
            .replaceFirst("</w:rPr></w:r>", "$directColor</w:rPr><w:t>Direct Frame Text</w:t></w:r>")
        val refs = listOf("lnRef", "fillRef", "effectRef").joinToString("") {
            """<a:$it idx="0"><a:schemeClr val="accent1"/></a:$it>"""
        }
        val style = """<wps:style>$refs<a:fontRef idx="minor"><a:schemeClr val="dk1"/></a:fontRef></wps:style>"""
        val saved = noPaint.replace("<wps:txbx>", "$style<wps:txbx>")
        val control = read(document.replace(floating, noPaint))
        val actual = read(document.replace(floating, saved))
        assertNull(actual.fill)
        assertNull(actual.border)
        assertEquals(control.paragraphs.single().runs, actual.paragraphs.single().runs)
        assertEquals(PdfColor(40, 101, 163), (actual.paragraphs.single().runs.single() as PdfTextRun).style.color)

        for (invalid in listOf(saved.replace("Direct Frame Text", "\u05D0"), saved.replace("""val="dk1"""", """val="accent1""""),
            saved.replace("<a:noAutofit/>", "<a:spAutoFit/>"))) {
            rejected(document.replace(floating, invalid), "Unsupported shape content")
        }
    }

    @Test
    fun `explicit fill and Latin run paint take precedence over bounded saved frame references`() {
        val directColor = """<w:color w:val="2865A3"/>"""
        val fill = """<a:solidFill><a:srgbClr val="FF0000"/></a:solidFill>"""
        val painted = floating
            .replaceFirst(Regex("""<a:ln\b[^>]*>.*?</a:ln>""", RegexOption.DOT_MATCHES_ALL), "<a:ln><a:noFill/></a:ln>")
            .replaceFirst("</w:rPr></w:r>", "$directColor</w:rPr><w:t>Direct Frame Text</w:t></w:r>")
        val line = """<a:lnRef idx="0"><a:schemeClr val="accent1"/></a:lnRef>"""
        val fillRef = """<a:fillRef idx="1"><a:schemeClr val="accent1"/></a:fillRef>"""
        val effect = """<a:effectRef idx="0"><a:schemeClr val="accent1"/></a:effectRef>"""
        val font = """<a:fontRef idx="minor"><a:schemeClr val="lt1"/></a:fontRef>"""
        val styled = painted.replace("<wps:txbx>", "<wps:style>$line$fillRef$effect$font</wps:style><wps:txbx>")
        val control = read(document.replace(floating, painted))
        for (reference in listOf("lt1", "dk1")) {
            val actual = read(document.replace(floating, styled.replace("""val="lt1"""", """val="$reference"""")))
            assertEquals(PdfColor(255, 0, 0), actual.fill)
            assertNull(actual.border)
            assertEquals(control.padding, actual.padding)
            assertEquals(control.paragraphs.single().runs, actual.paragraphs.single().runs)
        }
        for (active in listOf(
            styled.replace(fill, "<a:noFill/>"),
            styled.replace("""<a:fillRef idx="1">""", """<a:fillRef idx="4">"""),
            styled.replace("""<a:effectRef idx="0">""", """<a:effectRef idx="1">"""),
        )) {
            rejected(document.replace(floating, active), "Unsupported shape content")
        }
    }

    @Test
    fun `an ordinary text frame follows its owner when that paragraph starts on a new page`() {
        val attached = floating.replace("""positionV relativeFrom="page"""", """positionV relativeFrom="paragraph"""")
        val fit = attached.replace("<a:noAutofit/>", "<a:spAutoFit/>")
            .replace("""cy="508000"""", """cy="635"""").replaceFirst("</w:rPr></w:r>",
                "</w:rPr><w:t>FITTED_FRAME</w:t></w:r>")
        val font = requireNotNull(javaClass.getResourceAsStream("/own-engine-fonts/LiberationSans-Regular.ttf")).use { it.readBytes() }
        for ((drawing, autofit) in listOf(attached to null, fit to PdfTextBoxAutoFit.HEIGHT)) {
            val payload = document.replace(floating, drawing)
                .replace("<w:body>", "<w:body><w:p><w:r><w:t>BEFORE_ANCHOR</w:t></w:r></w:p>")
                .replaceFirst("<w:p><w:pPr>", "<w:p><w:pPr><w:pageBreakBefore/>")
            val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "fixture" }
                .read(PdfFixture.zip(source + (part to payload.toByteArray())))
            val frame = model.blocks.filterIsInstance<PdfTextBox>().single()
            val owner = model.blocks.filterIsInstance<PdfParagraph>().single { it.semantics?.id == frame.anchorParagraphId }
            assertTrue(owner.format.pageBreakBefore)
            assertEquals(autofit, frame.autoFit)
            Loader.loadPDF(PdfEngine().render(model, listOf(PdfFont("fixture", font)))).use { pdf ->
                assertEquals(2, pdf.numberOfPages)
                assertTrue(PDFTextStripper().apply { endPage = 1 }.getText(pdf).contains("BEFORE_ANCHOR"))
                fun rectangles(page: Int) = PDFStreamParser(pdf.getPage(page)).parse().count { it is Operator && it.name == "re" }
                assertEquals(0, rectangles(0))
                assertTrue(rectangles(1) > 0)
                if (autofit != null) assertTrue(PDFTextStripper().apply { startPage = 2 }.getText(pdf).contains("FITTED_FRAME"))
            }
        }
    }

    @Test
    fun `a small DrawingML down arrow keeps the shape and the owning paragraph`() {
        val arrow = floating
            .replace("""positionH relativeFrom="page"""", """positionH relativeFrom="column"""")
            .replace("""positionV relativeFrom="page"""", """positionV relativeFrom="paragraph"""")
            .replace(">1651000</wp:posOffset>", ">152400</wp:posOffset>")
            .replace("""cx="2286000" cy="508000"""", """cx="113030" cy="72390"""")
            .replace("""<wps:cNvSpPr txBox="1"/>""", "<wps:cNvSpPr/>")
            .replace("""prst="rect"""", """prst="downArrow"""")
            .replace(Regex("<wps:txbx>.*?</wps:txbx>", RegexOption.DOT_MATCHES_ALL), "")
        val payload = document.replace(floating, arrow)
        val model = readModel(payload)
        val frame = model.blocks.filterIsInstance<PdfTextBox>().single()
        assertTrue(model.blocks.filterIsInstance<PdfParagraph>().any { it.semantics?.id == frame.anchorParagraphId })
        assertEquals(PdfBoxWrap.NONE, frame.wrap)
        assertEquals(PdfColor(255, 0, 0), frame.fill)
        val outline = requireNotNull(frame.backgroundPath)
        assertEquals(6, outline.segments.size)
        val vertices = listOf(outline.start) + outline.segments.map { it.end }
        assertEquals(8.9f, vertices.maxOf { it.x } - vertices.minOf { it.x }, .001f)
        assertEquals(5.7f, vertices.maxOf { it.y } - vertices.minOf { it.y }, .001f)
        val tip = vertices.maxBy { it.y }
        assertEquals((vertices.maxOf { it.x } + vertices.minOf { it.x }) / 2f, tip.x, .001f)

        val contour = """<wp:wrapThrough wrapText="bothSides"><wp:wrapPolygon edited="0"><wp:start x="0" y="0"/>
            <wp:lineTo x="0" y="21600"/><wp:lineTo x="21600" y="21600"/><wp:lineTo x="21600" y="0"/>
            <wp:lineTo x="0" y="0"/></wp:wrapPolygon></wp:wrapThrough>"""
        val companion = floating.replace(">1270000</wp:posOffset>", ">4953000</wp:posOffset>")
            .replace("""positionV relativeFrom="page"""", """positionV relativeFrom="paragraph"""")
            .replace(">1651000</wp:posOffset>", ">12700</wp:posOffset>")
            .replace("<wp:wrapNone/>", contour)
            .replace("""id="1" name="frame1"""", """id="2" name="frame2"""")
            .replace("""relativeHeight="0"""", """relativeHeight="1"""")
        val combined = document.replace(floating, "$companion</w:drawing></w:r><w:r><w:drawing>$arrow")
        val sharedOwner = readModel(combined)
        val frames = sharedOwner.blocks.filterIsInstance<PdfTextBox>()
        assertEquals(listOf(PdfBoxWrap.BOTH, PdfBoxWrap.NONE), frames.map { it.wrap })
        assertEquals(1, frames.mapNotNull { it.anchorParagraphId }.distinct().size)
        val font = requireNotNull(javaClass.getResourceAsStream("/own-engine-fonts/LiberationSans-Regular.ttf")).use { it.readBytes() }
        Loader.loadPDF(PdfEngine().render(sharedOwner, listOf(PdfFont("fixture", font)))).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            assertTrue(PDFTextStripper().getText(pdf).contains("F00_BODY"))
            val operators = PDFStreamParser(pdf.getPage(0)).parse().filterIsInstance<Operator>()
            assertTrue(operators.count { it.name == "l" } >= 6)
        }

        rejected(payload.replace("""cx="113030"""", """cx="500000""""), "Only small fixed body arrows are qualified")
    }

    @Test
    fun `each ordinary margin frame retains its stored contour and paragraph anchor`() {
        fun drawing(wrap: String) = floating.replace("<wp:posOffset>1270000</wp:posOffset>", "<wp:posOffset>4953000</wp:posOffset>")
            .replace("""positionV relativeFrom="page"""", """positionV relativeFrom="paragraph"""")
            .replace("<wp:posOffset>1651000</wp:posOffset>", "<wp:posOffset>12700</wp:posOffset>")
            .replace("<wp:wrapNone/>", wrap)
        val square = drawing("""<wp:wrapSquare wrapText="bothSides"/>""")
        fun payload(first: String): String {
            val second = square.replace("""id="1" name="frame1"""", """id="2" name="frame2"""")
            return document.replace(floating, first)
                .replace("<w:t xml:space=\"preserve\">F01_NEXT</w:t></w:r>",
                    "<w:t xml:space=\"preserve\">F01_NEXT</w:t></w:r><w:r><w:drawing>$second</w:drawing></w:r>")
        }
        for (variant in listOf("wrapTight", "wrapThrough")) {
            val contour = """<wp:$variant wrapText="bothSides"><wp:wrapPolygon edited="0"><wp:start x="0" y="0"/>
                <wp:lineTo x="0" y="21600"/><wp:lineTo x="21600" y="21600"/><wp:lineTo x="21600" y="0"/>
                <wp:lineTo x="0" y="0"/></wp:wrapPolygon></wp:$variant>"""
            val model = readModel(payload(drawing(contour)))
            val frames = model.blocks.filterIsInstance<PdfTextBox>()
            assertEquals(2, frames.size)
            assertEquals(2, frames.mapNotNull { it.anchorParagraphId }.distinct().size)
            assertTrue(frames.all { it.wrap == PdfBoxWrap.BOTH })
            assertEquals(PdfRectangularWrapInsets(0f, 0f, 0f, 0f), frames.first().wrapInsets)
            val edited = drawing(contour.replace("""edited="0"""", """edited="1""""))
            val failure = assertThrows(NativeDocxReadException::class.java) { readModel(payload(edited)) }
            assertEquals("A shaped wrap contour requires one ordinary body frame", failure.message)
        }
    }

    @Test
    fun `a fixed-width frame at the right margin reserves its measured part of the body line`() {
        fun drawing(position: Int) = floating.replace("<wp:posOffset>1270000</wp:posOffset>", "<wp:posOffset>$position</wp:posOffset>")
            .replace("""positionV relativeFrom="page"""", """positionV relativeFrom="paragraph"""")
            .replace("<wp:posOffset>1651000</wp:posOffset>", "<wp:posOffset>12700</wp:posOffset>")
            .replace("<wp:wrapNone/>", """<wp:wrapSquare wrapText="bothSides"/>""")
            .replaceFirst("</w:rPr></w:r>", "</w:rPr><w:t>FRAME_CONTENT</w:t></w:r>")
        fun payloadFor(frame: String) = document.replace(floating, frame)
            .replace("<w:body>", "<w:body><w:p><w:r><w:t>PRECEDING_LINE</w:t></w:r></w:p>")
        val fixed = drawing(4_953_000)
        val automatic = fixed.replace("<a:noAutofit/>", "<a:spAutoFit/>")
            .replace("""cy="508000"""", """cy="635"""")
        val contour = """<wp:wrapThrough wrapText="bothSides"><wp:wrapPolygon><wp:start x="0" y="0"/>
            <wp:lineTo x="0" y="10800"/><wp:lineTo x="21600" y="10800"/><wp:lineTo x="21600" y="0"/>
            <wp:lineTo x="0" y="0"/></wp:wrapPolygon></wp:wrapThrough>"""
        val cutout = automatic.replace("""<wp:wrapSquare wrapText="bothSides"/>""", contour)
        val behind = cutout.replace("""behindDoc="0"""", """behindDoc="1"""")
        assertNotEquals(cutout, behind)
        val font = requireNotNull(javaClass.getResourceAsStream("/own-engine-fonts/LiberationSans-Regular.ttf")).use { it.readBytes() }
        for (box in listOf(fixed, automatic, cutout, behind)) {
            val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "fixture" }
                .read(PdfFixture.zip(source + (part to payloadFor(box).toByteArray())))
            val frame = model.blocks.filterIsInstance<PdfTextBox>().single()
            assertEquals(390f, frame.left, .001f)
            assertEquals(PdfBoxWrap.BOTH, frame.wrap)
            assertEquals(if (box == fixed) null else PdfTextBoxAutoFit.HEIGHT, frame.autoFit)
            val shaped = box == cutout || box == behind
            assertEquals(if (shaped) PdfRectangularWrapInsets(0f, 0f, .5f, 0f) else null, frame.wrapInsets)
            assertEquals(if (box == behind) PdfDrawingLayer.BACKGROUND else PdfDrawingLayer.FOREGROUND, frame.drawingOrder?.layer)
            assertTrue(model.blocks.filterIsInstance<PdfParagraph>().any { it.semantics?.id == frame.anchorParagraphId })
            Loader.loadPDF(PdfEngine().render(model, listOf(PdfFont("fixture", font)))).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                val text = PDFTextStripper().getText(pdf)
                assertTrue(text.contains("PRECEDING_LINE"))
                assertTrue(text.contains("FRAME_CONTENT"))
                if (shaped) {
                    val preceding = text.indexOf("PRECEDING_LINE")
                    val caption = text.indexOf("FRAME_CONTENT")
                    assertEquals(box == behind, caption < preceding)
                }
            }
        }
        val narrowRight = read(payloadFor(drawing(4_445_000)))
        assertEquals(350f, narrowRight.left, .001f)
        assertEquals(8.6f, narrowRight.wrapPadding.right, .001f)
        assertEquals(PdfBoxWrap.BOTH, narrowRight.wrap)
        assertEquals(18f, read(payloadFor(drawing(4_325_620))).wrapPadding.right, .001f)
        rejected(payloadFor(drawing(4_318_000)), "Square-wrapped text frames must reach a text-area margin")
        rejected(payloadFor(drawing(1_270_000)), "Square-wrapped text frames must reach a text-area margin")
        val left = read(payloadFor(drawing(635_000)))
        assertEquals(50f, left.left, .001f)
        assertEquals(PdfBoxWrap.BOTH, left.wrap)
        assertNotNull(left.anchorParagraphId)
        val savedHeight = """<wp14:sizeRelV xmlns:wp14="http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing" relativeFrom="margin"><wp14:pctHeight>20000</wp14:pctHeight></wp14:sizeRelV>"""
        for ((anchor, x) in listOf(automatic to 390f, automatic.replace("4953000", "635000") to 50f)) {
            val original = read(payloadFor(anchor))
            val restored = read(payloadFor(anchor.replace("</wp:anchor>", "$savedHeight</wp:anchor>")))
            assertEquals(PdfTextBoxAutoFit.HEIGHT, restored.autoFit)
            assertEquals(original.height, restored.height, .001f)
            assertEquals(x, restored.left, .001f)
            assertEquals(original.wrapPadding, restored.wrapPadding)
        }
        val tightNearRight = read(payloadFor(cutout.replace("<wp:posOffset>4953000</wp:posOffset>", "<wp:posOffset>4445000</wp:posOffset>")))
        assertEquals(350f, tightNearRight.left, .001f)
        assertEquals(PdfBoxWrap.BOTH, tightNearRight.wrap)
        assertEquals(0f, tightNearRight.wrapPadding.right, .001f)
        val leftContour = drawing(635_000).replace("""<wp:wrapSquare wrapText="bothSides"/>""", contour
            .replace("10800", "21711").replace("21600", "21553"))
        val saved = read(payloadFor(leftContour))
        assertEquals(PdfBoxWrap.BOTH, saved.wrap)
        assertEquals(50f, saved.left, .001f)
        assertEquals(47f / 21600f, saved.wrapInsets?.right ?: error("Missing contour"), .0001f)
        assertEquals(left.wrapPadding.bottom + saved.height * 111f / 21600f, saved.wrapPadding.bottom, .001f)
        assertNotNull(saved.anchorParagraphId)
        rejected(payloadFor(leftContour.replace("<a:noAutofit/>", "<a:spAutoFit/>")),
            "A saved contour extending beyond its frame requires fixed dimensions")
        rejected(payloadFor(cutout.replace("""x="21600"""", """x="12000"""")), "Wrapped text frame contour must reach a text-area margin")
    }

    @Test
    fun `an empty square-wrapped shape retains its solid theme outline without using its fill reference`() {
        fun colorReference(name: String, index: String, color: String, transform: String = "") =
            """<a:$name idx="$index"><a:schemeClr val="$color">$transform</a:schemeClr></a:$name>"""

        val outline = colorReference("lnRef", "2", "accent1", """<a:shade val="15000"/>""")
        val style = "<wps:style>" + outline + colorReference("fillRef", "1", "accent1") +
            colorReference("effectRef", "0", "accent1") + colorReference("fontRef", "minor", "lt1") + "</wps:style>"
        val rectangle = floating.replace("<wp:posOffset>1270000</wp:posOffset>", "<wp:posOffset>4953000</wp:posOffset>")
            .replace("""positionV relativeFrom="page"""", """positionV relativeFrom="paragraph"""")
            .replace("<wp:posOffset>1651000</wp:posOffset>", "<wp:posOffset>12700</wp:posOffset>")
            .replace("<wp:wrapNone/>", """<wp:wrapSquare wrapText="bothSides"/>""")
            .replace(Regex("""<wps:cNvSpPr\b[^>]*/>"""), "<wps:cNvSpPr/>")
            .replace(Regex("""<a:solidFill>.*?</a:ln>""", RegexOption.DOT_MATCHES_ALL), "<a:noFill/>")
            .replace(Regex("""<wps:txbx>.*?</wps:txbx>""", RegexOption.DOT_MATCHES_ALL), style)
            .replace("<a:noAutofit/>", """<a:prstTxWarp prst="textNoShape"><a:avLst/></a:prstTxWarp><a:noAutofit/>""")
            .replace("<wps:bodyPr ", """<wps:bodyPr fromWordArt="0" """)
        val payload = document.replace(floating, rectangle)
            .replace("<w:body>", "<w:body><w:p><w:r><w:t>BEFORE_OUTLINE</w:t></w:r></w:p>")
        val outlined = readWithThemeOutline(payload, 25_400)
        val box = outlined.blocks.filterIsInstance<PdfTextBox>().single()
        assertEquals(PdfBorder(2f, PdfColor(28, 51, 78)), box.border)
        assertNull(box.fill)
        val placeholder = box.paragraphs.single()
        assertNull(placeholder.background)
        assertNull(placeholder.borders)
        val blank = placeholder.runs.filterIsInstance<PdfTextRun>().single()
        assertTrue(blank.text.isBlank())
        assertNull(blank.style.background)
        assertFalse(blank.style.underline)
        assertEquals(PdfBoxWrap.BOTH, box.wrap)
        val font = requireNotNull(javaClass.getResourceAsStream("/own-engine-fonts/LiberationSans-Regular.ttf")).use { it.readBytes() }
        Loader.loadPDF(PdfEngine().render(outlined, listOf(PdfFont("fixture", font)))).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            assertTrue(PDFStreamParser(pdf.getPage(0)).parse().any { it is Operator && it.name == "re" })
        }
        val unpainted = readWithThemeOutline(payload.replace(outline, colorReference("lnRef", "0", "accent1")), 25_400)
            .blocks.filterIsInstance<PdfTextBox>().single()
        assertNull(unpainted.border)
        assertEquals(PdfBoxWrap.BOTH, unpainted.wrap)
        assertEquals("Dashed frame strokes are not qualified", assertThrows(NativeDocxReadException::class.java) {
            readWithThemeOutline(payload, 25_400, dash = "dash")
        }.message)
    }

    @Test
    fun `a hidden rectangular outline can inherit its inset or override it directly`() {
        val noOutline = "<a:ln><a:noFill/></a:ln>"
        val direct = floating.replaceFirst(Regex("""<a:ln\b[^>]*>.*?</a:ln>""", RegexOption.DOT_MATCHES_ALL), noOutline)
        val insetReference = """<a:lnRef idx="2"><a:schemeClr val="accent1"><a:shade val="50000"/></a:schemeClr></a:lnRef>"""
        val style = """<wps:style>$insetReference
            <a:fillRef idx="0"><a:schemeClr val="accent1"/></a:fillRef>
            <a:effectRef idx="0"><a:schemeClr val="accent1"/></a:effectRef><a:fontRef idx="minor"/></wps:style>"""
        val payload = document.replace(floating, direct.replace("<wps:txbx>", "$style<wps:txbx>"))
        val baseline = read(document.replace(floating, direct))

        for ((width, directWidth) in listOf(12_700 to null, 38_100 to null, 50_800 to 12_700, 50_800 to 0)) {
            val xml = if (directWidth == null) payload else payload.replace(noOutline, """<a:ln w="$directWidth"><a:noFill/></a:ln>""")
            val box = readWithThemeOutline(xml, width).blocks.filterIsInstance<PdfTextBox>().single()
            val inset = (directWidth ?: width) / 25_400f
            assertNull(box.border)
            assertEquals(PdfMargins(baseline.padding.top + inset, baseline.padding.right + inset,
                baseline.padding.bottom + inset, baseline.padding.left + inset), box.padding)
            assertEquals(baseline.paragraphs.single().runs, box.paragraphs.single().runs)
        }

        rejected(payload, "Theme outline requires an embedded document theme")
        rejected(payload.replace(noOutline, """<a:ln><a:solidFill><a:srgbClr val="000000"/></a:solidFill></a:ln>"""),
            "Unsupported shape content")
        rejected(payload.replace("""val="50000"""", """val="100001""""), "Unsupported shape content")
        rejected(payload.replace(noOutline, """<a:ln w="50801"><a:noFill/></a:ln>"""), "Unsupported shape content")
    }

    @Test
    fun `fixed frame theme color fills automatic paint and leaves font selection to Word text styles`() {
        val directStyle = """<w:color w:val="2865A3"/>"""
        val frame = floating.replaceFirst(Regex("""<a:ln\b[^>]*>.*?</a:ln>""", RegexOption.DOT_MATCHES_ALL),
            "<a:ln><a:noFill/></a:ln>")
            .replaceFirst(Regex("""<w:rFonts\b[^>]*/>"""), "")
            .replaceFirst("</w:rPr></w:r>", "$directStyle</w:rPr><w:t>Theme Frame Text</w:t></w:r>")
        val references = listOf("lnRef", "fillRef", "effectRef").joinToString("") {
            """<a:$it idx="0"><a:schemeClr val="accent1"/></a:$it>"""
        }
        val themeStyle = """<wps:style>$references<a:fontRef idx="minor"><a:schemeClr val="lt1"/></a:fontRef></wps:style>"""
        val styled = frame.replace("<wps:txbx>", "$themeStyle<wps:txbx>")
        val baseline = readWithThemeOutline(document.replace(floating, frame), 12_700, fontId = ::testFontId)
        val ordinary = baseline.blocks.filterIsInstance<PdfTextBox>().single().paragraphs.single().runs.single() as PdfTextRun
        for ((foreground, color) in listOf(
            directStyle to PdfColor(40, 101, 163),
            "" to PdfColor(214, 226, 239),
            """<w:color w:val="auto"/>""" to PdfColor(214, 226, 239),
        )) {
            val xml = document.replace(floating, styled.replace(directStyle, foreground))
            val themed = readWithThemeOutline(xml, 12_700, fontId = ::testFontId)
            val run = themed.blocks.filterIsInstance<PdfTextBox>().single().paragraphs.single().runs.single() as PdfTextRun
            assertEquals(ordinary.style.fontId, run.style.fontId)
            assertEquals(ordinary.style.size, run.style.size)
            assertEquals(color, run.style.color)
        }
        rejected(document.replace(floating, styled.replace(directStyle, "")), "Theme color requires an embedded document theme")
    }

    private fun testFontId(family: String, bold: Boolean, italic: Boolean) =
        "${family.filter(Char::isLetterOrDigit)}-$bold-$italic"

    @Test
    fun `fixed frame can paint an inherited outline and height autofit can retain a hidden one`() {
        val noOutline = "<a:ln><a:noFill/></a:ln>"
        val direct = floating.replaceFirst(Regex("""<a:ln\b[^>]*>.*?</a:ln>""", RegexOption.DOT_MATCHES_ALL), noOutline)
        val line = """<a:lnRef idx="2"><a:schemeClr val="accent1"><a:shade val="50000"/></a:schemeClr></a:lnRef>"""
        val style = """<wps:style>$line<a:fillRef idx="0"><a:schemeClr val="accent1"/></a:fillRef>
            <a:effectRef idx="0"><a:schemeClr val="accent1"/></a:effectRef><a:fontRef idx="minor"/></wps:style>"""
        val styled = direct.replace("<wps:txbx>", "$style<wps:txbx>")
        val baseline = read(document.replace(floating, direct))
        val visible = readWithThemeOutline(document.replace(floating, styled.replace(noOutline, "")), 38_100)
            .blocks.filterIsInstance<PdfTextBox>().single()
        assertEquals(PdfBorder(3f, PdfColor(56, 93, 138)), visible.border)
        assertEquals(PdfMargins(baseline.padding.top + 1.5f, baseline.padding.right + 1.5f,
            baseline.padding.bottom + 1.5f, baseline.padding.left + 1.5f), visible.padding)
        assertEquals(baseline.paragraphs.single().runs, visible.paragraphs.single().runs)

        val autofitting = styled.replace("<a:noAutofit/>", "<a:spAutoFit/>")
        val fit = readWithThemeOutline(document.replace(floating, autofitting), 38_100)
            .blocks.filterIsInstance<PdfTextBox>().single()
        assertEquals(PdfTextBoxAutoFit.HEIGHT, fit.autoFit)
        assertNull(fit.border)
        assertEquals(visible.padding, fit.padding)
        rejected(document.replace(floating, autofitting.replace(noOutline, "")), "Unsupported shape content")
        rejected(document.replace(floating, autofitting.replace("""wrap="square"""", """wrap="none"""")), "Unsupported shape content")
    }

    @Test
    fun `fixed frame keeps hidden compound outline clearance and paints an empty themed text box`() {
        val noOutline = "<a:ln><a:noFill/></a:ln>"
        val sourceLine = Regex("""<a:ln\b[^>]*>.*?</a:ln>""", RegexOption.DOT_MATCHES_ALL)
        val ordinary = floating.replaceFirst(sourceLine, noOutline)
        val hidden = """<a:ln w="76200" cmpd="dbl"><a:noFill/><a:miter lim="800000"/><a:headEnd/><a:tailEnd/></a:ln>"""
        val baseline = read(document.replace(floating, ordinary))
        val compound = read(document.replace(floating, ordinary.replace(noOutline, hidden)))
        val padding = baseline.padding
        assertEquals(PdfMargins(padding.top + 3f, padding.right + 3f, padding.bottom + 3f, padding.left + 3f), compound.padding)
        assertNull(compound.border)
        assertEquals(baseline.fill, compound.fill)
        assertEquals(baseline.paragraphs.single().runs, compound.paragraphs.single().runs)
        rejected(document.replace(floating, ordinary.replace(noOutline,
            hidden.replace("<a:noFill/>", """<a:solidFill><a:srgbClr val="000000"/></a:solidFill>"""))),
            "Only centered solid frame strokes are qualified")

        val references = listOf("lnRef", "fillRef", "effectRef").joinToString("") {
            """<a:$it idx="0"><a:schemeClr val="accent1"/></a:$it>"""
        }
        val themeStyle = """<wps:style>$references<a:fontRef idx="minor"><a:schemeClr val="lt1"/></a:fontRef></wps:style>"""
        val empty = ordinary.replace(Regex("""<w:r>.*?</w:r>""", RegexOption.DOT_MATCHES_ALL), "")
            .replace("<wps:txbx>", "$themeStyle<wps:txbx>")
        val qualified = read(document.replace(floating, empty))
        assertEquals(baseline.fill, qualified.fill)
        assertEquals(baseline.padding, qualified.padding)
        assertTrue(qualified.paragraphs.flatMap { it.runs }.filterIsInstance<PdfTextRun>().all { it.text.isBlank() })
    }

    @Test
    fun `rounded shape retains printable corners and adjusts the text rectangle`() {
        val ordinary = read(document)
        val shortSide = minOf(ordinary.width, ordinary.height)
        val baseline = ordinary.padding
        val font = requireNotNull(javaClass.getResourceAsStream("/own-engine-fonts/LiberationSans-Regular.ttf")).use { it.readBytes() }
        val rounded = floating.replace("""prst="rect"""", """prst="roundRect"""")
        for ((adjustment, factor) in listOf(null to 0.16667f, 0 to 0f, 25_000 to .25f)) {
            val shape = if (adjustment == null) rounded else rounded.replace("<a:avLst/>",
                """<a:avLst><a:gd name="adj" fmla="val $adjustment"/></a:avLst>""")
            val xml = document.replace(floating, shape)
            val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "fixture" }
                .read(PdfFixture.zip(source + (part to xml.toByteArray())))
            val box = model.blocks.filterIsInstance<PdfTextBox>().single()
            assertEquals(shortSide * factor, box.cornerRadius, .001f)
            val adjustmentInset = box.cornerRadius * 0.29289f + (ordinary.border?.width ?: 0f) / 2f
            assertEquals(baseline.left + adjustmentInset, box.padding.left, .001f)
            assertEquals(baseline.top + adjustmentInset, box.padding.top, .001f)
            Loader.loadPDF(PdfEngine().render(model, listOf(PdfFont("fixture", font)))).use { pdf ->
                val drawsCurves = PDFStreamParser(pdf.getPage(0)).parse().filterIsInstance<Operator>().any { it.name == "c" }
                assertEquals(factor != 0f, drawsCurves)
            }
        }
        val badFormula = rounded.replace("<a:avLst/>", """<a:avLst><a:gd name="adj" fmla="val 50001"/></a:avLst>""")
        rejected(document.replace(floating, badFormula), "Invalid rounded rectangle corner value")
    }

    @Test
    fun `leading full-width margin boxes preserve host paragraphs and apply Word nonoverlap geometry`() {
        val section = Regex("""<w:sectPr\b[^>]*>.*?</w:sectPr>""", RegexOption.DOT_MATCHES_ALL).find(document)?.value
            ?: error("Missing fixture page geometry")
        fun anchor(id: Int, behind: Boolean, overlap: Boolean, height: Int): String =
            floating.replace(Regex("""<wp:positionH\b[^>]*>.*?</wp:positionH>""", RegexOption.DOT_MATCHES_ALL),
                """<wp:positionH relativeFrom="margin"><wp:align>center</wp:align></wp:positionH>""")
                .replace(Regex("""<wp:positionV\b[^>]*>.*?</wp:positionV>""", RegexOption.DOT_MATCHES_ALL),
                    """<wp:positionV relativeFrom="margin"><wp:align>top</wp:align></wp:positionV>""")
                .replace("<wp:wrapNone/>", """<wp:wrapSquare wrapText="bothSides"/>""")
                .replace(Regex("""cx="[0-9]+" cy="[0-9]+""""), """cx="6604000" cy="${height * 12700}"""")
                .replace(Regex("""\bbehindDoc="[01]""""), """behindDoc="${if (behind) 1 else 0}"""")
                .replace(Regex("""\ballowOverlap="[01]""""), """allowOverlap="${if (overlap) 1 else 0}"""")
                .replace(Regex("""<wp:docPr id="[0-9]+""""), """<wp:docPr id="$id"""")
        val upper = anchor(21, behind = false, overlap = true, height = 60)
        val lower = anchor(22, behind = true, overlap = false, height = 40)
        fun host(drawing: String, text: String = "") = "<w:p><w:r><w:drawing>$drawing</w:drawing></w:r>$text</w:p>"
        val firstHost = host(upper)
        val secondHost = host(lower, "<w:r><w:t>Body after frames</w:t></w:r>")
        val body = Regex("""<w:body>.*?</w:body>""", RegexOption.DOT_MATCHES_ALL)
        val stylesPart = "word/styles.xml"
        val styles = source.getValue(stylesPart).decodeToString()
        val outline = """<w:outlineLvl w:val="0"/>"""
        val inheritedStyle = """<w:style w:type="paragraph" w:styleId="ProbeOutline">
            <w:name w:val="Probe outline"/><w:pPr>$outline</w:pPr></w:style>"""
        for (properties in listOf("", outline, """<w:pStyle w:val="ProbeOutline"/>""")) {
            val leading = firstHost.replaceFirst("<w:p>", "<w:p><w:pPr>$properties</w:pPr>")
            val xml = document.replace(body) { "<w:body>$leading$secondHost$section</w:body>" }
            val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "fixture" }
                .read(PdfFixture.zip(source + mapOf(
                    part to xml.toByteArray(),
                    stylesPart to styles.replace("</w:styles>", "$inheritedStyle</w:styles>").toByteArray(),
                )))
            val frames = model.blocks.take(2).filterIsInstance<PdfTextBox>()
            val (first, second) = frames
            assertEquals(model.page.margins.top, first.top)
            assertEquals(first.top + first.height, second.top)
            assertEquals(first.left, second.left)
            assertEquals(PdfDrawingLayer.BACKGROUND, second.drawingOrder?.layer)
            assertTrue(frames.all { it.anchor == PdfBoxAnchor.PAGE && it.wrap == PdfBoxWrap.TOP_BOTTOM })
            val paragraphs = model.blocks.drop(2).filterIsInstance<PdfParagraph>()
            assertEquals(2, paragraphs.size)
            assertEquals("Body after frames", paragraphs.last().runs.filterIsInstance<PdfTextRun>().single().text)
        }
    }

    @Test
    fun `anchored implicit text frames retain geometry with arrowhead and grouping editing locks`() {
        val nonvisual = Regex("""<wps:cNvSpPr\b[^>]*/>""")
        val baseline = read(document)
        fun input(locks: String) = document.replace(floating,
            floating.replaceFirst(nonvisual, "<wps:cNvSpPr>$locks</wps:cNvSpPr>"))
        for (locks in listOf(
            """<a:spLocks noChangeArrowheads="1"/>""",
            """<a:spLocks noGrp="1"/>""",
            """<a:spLocks noChangeArrowheads="true" noGrp="false"/>""",
        )) {
            val actual = read(input(locks))
            assertEquals(baseline.padding, actual.padding)
            assertEquals(baseline.fill, actual.fill)
            assertEquals(baseline.border, actual.border)
            assertEquals(baseline.anchor, actual.anchor)
            assertEquals(baseline.paragraphs.single().runs, actual.paragraphs.single().runs)
        }
        for (invalid in listOf(
            """<a:spLocks noChangeArrowheads="2"/>""",
            """<a:spLocks noGrp="1"><a:extLst/></a:spLocks>""",
            """<a:spLocks noGrp="1"/><a:spLocks noChangeArrowheads="1"/>""",
        )) rejected(input(invalid), "Text frame required")
    }

    @Test
    fun `a full-width anchored frame can move a spaced body paragraph and its keep group below the frame`(@TempDir temporary: Path) {
        val support = NativeWordFeatureSupport(temporary)
        val section = requireNotNull(Regex("""<w:sectPr\b[^>]*>.*?</w:sectPr>""", RegexOption.DOT_MATCHES_ALL).find(document)).value
        val frame = floating.replace(Regex("""<wp:positionH\b[^>]*>.*?</wp:positionH>"""),
            """<wp:positionH relativeFrom="column"><wp:posOffset>4445</wp:posOffset></wp:positionH>""")
            .replace(Regex("""<wp:positionV\b[^>]*>.*?</wp:positionV>"""),
                """<wp:positionV relativeFrom="paragraph"><wp:posOffset>347345</wp:posOffset></wp:positionV>""")
            .replace(Regex("""cx="[0-9]+" cy="[0-9]+""""), """cx="6832600" cy="508000"""")
            .replace("distT=\"0\"", "distT=\"45720\"").replace("distB=\"0\"", "distB=\"45720\"")
            .replace(Regex("""distL="[0-9]+""""), """distL="114300"""")
            .replace(Regex("""distR="[0-9]+""""), """distR="114300"""")
            .replace("<wp:wrapNone/>", """<wp:wrapSquare wrapText="bothSides"/>""")
            .replaceFirst("</w:rPr></w:r>", "</w:rPr><w:t>FRAME_CAPTION</w:t></w:r>")
        fun paragraph(text: String, before: Int = 0, keep: String = "", drawing: String = "") =
            """<w:p><w:pPr>$keep<w:spacing w:before="$before" w:after="0" w:line="280" w:lineRule="exact"/></w:pPr>
                <w:r><w:t>$text</w:t></w:r>$drawing</w:p>"""
        fun payload(drawing: String, keep: String = ""): String {
            val host = paragraph("OWNING_BODY_TEXT", 400, keep, "<w:r><w:drawing>$drawing</w:drawing></w:r>")
            val body = paragraph("PREVIOUS_BODY_TEXT") + host + paragraph("FOLLOWUP_BODY_TEXT")
            return document.substringBefore("<w:body>") + "<w:body>$body$section</w:body>" + document.substringAfter("</w:body>")
        }
        val font = requireNotNull(javaClass.getResourceAsStream("/own-engine-fonts/LiberationSans-Regular.ttf")).use { it.readBytes() }
        for (keep in listOf("", "<w:keepNext/>")) {
            val xml = payload(frame, keep)
            val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "fixture" }
                .read(PdfFixture.zip(source + (part to xml.toByteArray())))
            val box = model.blocks.filterIsInstance<PdfTextBox>().single()
            assertEquals(PdfBoxWrap.TOP_BOTTOM, box.wrap)
            assertEquals(27.35f, box.top, .01f)
            Loader.loadPDF(PdfEngine().render(model, listOf(PdfFont("fixture", font)))).use { pdf ->
                val text = PDFTextStripper().apply { sortByPosition = true }.getText(pdf)
                assertEquals(1, pdf.numberOfPages)
                assertTrue(text.indexOf("PREVIOUS_BODY_TEXT") in 0 until text.indexOf("FRAME_CAPTION"))
                assertTrue(text.indexOf("FRAME_CAPTION") in 0 until text.indexOf("OWNING_BODY_TEXT"))
                assertTrue(text.indexOf("OWNING_BODY_TEXT") in 0 until text.indexOf("FOLLOWUP_BODY_TEXT"))
                val positions = support.positions(pdf, Regex("FRAME_CAPTION|OWNING_BODY_TEXT"))
                val clearance = positions.getValue("OWNING_BODY_TEXT").y - positions.getValue("FRAME_CAPTION").y
                assertTrue(clearance in 50f..65f, "Owner spacing must be preserved below the frame ($clearance pt)")
            }
        }
        rejected(payload(frame.replace("347345", "38100")),
            "Square-wrapped text frames must reach a text-area margin")
        val topAndBottom = frame.replace("""<wp:wrapSquare wrapText="bothSides"/>""", "<wp:wrapTopAndBottom/>")
            .replace("6832600", "3000000")
        for ((anchor, layer) in listOf(topAndBottom to PdfDrawingLayer.FOREGROUND,
            topAndBottom.replace("behindDoc=\"0\"", "behindDoc=\"1\"") to PdfDrawingLayer.BACKGROUND)) {
            val box = read(payload(anchor))
            assertEquals(PdfBoxWrap.TOP_BOTTOM, box.wrap)
            assertEquals(27.35f, box.top, .01f)
            assertEquals(layer, box.drawingOrder?.layer)
        }
        val grouped = topAndBottom.replace("uri=\"http://schemas.microsoft.com/office/word/2010/wordprocessingShape\"",
            "uri=\"http://schemas.microsoft.com/office/word/2010/wordprocessingGroup\"")
        val failure = assertThrows(NativeDocxReadException::class.java) { read(payload(grouped)) }
        assertEquals("Grouped DrawingML shapes in a text frame are not supported", failure.message)
        assertTrue(failure.sourceContext.path.orEmpty().endsWith("/x:graphic[1]/x:graphicData[1]"))
    }

    private fun readWithThemeOutline(xml: String, width: Int, dash: String = "solid",
        fontId: (String, Boolean, Boolean) -> String = { _, _, _ -> "fixture" }): PdfDocument {
        val themePart = "word/theme/theme1.xml"
        val template = requireNotNull(javaClass.getResourceAsStream("/theme-colors/a4/source.docx")).use { it.readBytes() }
        val line = """<a:ln w="$width" cap="flat" cmpd="sng" algn="ctr"><a:solidFill><a:schemeClr val="phClr"/>""" +
            """</a:solidFill><a:prstDash val="$dash"/></a:ln>"""
        val theme = PdfFixture.unzip(template).getValue(themePart).decodeToString()
            .replace(Regex("""<a:accent1>.*?</a:accent1>""", RegexOption.DOT_MATCHES_ALL), """<a:accent1><a:srgbClr val="4F81BD"/></a:accent1>""")
            .replace(Regex("""<a:lnStyleLst>.*?</a:lnStyleLst>""", RegexOption.DOT_MATCHES_ALL), "<a:lnStyleLst>$line$line$line</a:lnStyleLst>")
        val types = "[Content_Types].xml"
        val type = """<Override PartName="/$themePart" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>"""
        val relationships = "word/_rels/document.xml.rels"
        val link = """<Relationship Id="theme" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="theme/theme1.xml"/>"""
        return NativeDocxReader(GenerationContext(), fontId)
            .read(PdfFixture.zip(source + mapOf(part to xml.toByteArray(), themePart to theme.toByteArray(),
                types to source.getValue(types).decodeToString().replace("</Types>", "$type</Types>").toByteArray(),
                relationships to source.getValue(relationships).decodeToString().replace("</Relationships>", "$link</Relationships>").toByteArray())))
    }

    @Test
    fun `physical frame alignment survives independent horizontal and vertical axes`() {
        fun align(horizontal: String, vertical: String) = document.replace("<wp:posOffset>1270000</wp:posOffset>", "<wp:align>$horizontal</wp:align>")
            .replace("<wp:posOffset>1651000</wp:posOffset>", "<wp:align>$vertical</wp:align>")

        for ((horizontal, vertical) in listOf(
            PdfAlignment.LEFT to PdfVerticalAlignment.TOP,
            PdfAlignment.CENTER to PdfVerticalAlignment.CENTER,
            PdfAlignment.RIGHT to PdfVerticalAlignment.BOTTOM,
        )) {
            val frame = read(align(horizontal.name.lowercase(), vertical.name.lowercase()))
            assertEquals(horizontal, frame.pageAlignment?.horizontal)
            assertEquals(vertical, frame.pageAlignment?.vertical)
            assertEquals(0f, frame.left)
            assertEquals(0f, frame.top)
        }
        rejected(align("inside", "top"), "Unsupported horizontal frame alignment")
        rejected(align("left", "outside"), "Unsupported vertical frame alignment")
        rejected(align("left", "top").replace("<a:xfrm rot=\"0\">", "<a:xfrm rot=\"60000\">"),
            "Physical page alignment requires an unrotated page frame")
    }
}
