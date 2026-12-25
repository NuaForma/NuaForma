package dev.nuaforma.docx.pdf.ownengine

import dev.nuaforma.pdf.*
import dev.nuaforma.contracts.*
import dev.nuaforma.docx.pdf.DocxPdfProvider
import dev.nuaforma.docx.pdf.NativePdfConfiguration
import dev.nuaforma.docx.pdf.NativePdfFont
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class OwnEngineAnchoredImagesTest {
    @TempDir lateinit var temporary: Path
    private fun source(kind: String) = requireNotNull(javaClass.getResourceAsStream("/own-engine-anchored-images/$kind/source.docx")).use { it.readBytes() }
    private fun fonts() = listOf("regular" to "Regular", "bold" to "Bold", "italic" to "Italic").map { (id, face) ->
        PdfFont(id, requireNotNull(javaClass.getResourceAsStream("/own-engine-fonts/LiberationSans-$face.ttf")).use { it.readBytes() })
    }
    private fun rewrite(old: String, replacement: String): ByteArray = rewrite("left") { text ->
        check(text.contains(old))
        text.replace(old, replacement)
    }

    private fun rewrite(kind: String, transform: (String) -> String): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            ZipInputStream(source(kind).inputStream()).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    val bytes = input.readBytes()
                    zip.putNextEntry(ZipEntry(entry.name))
                    zip.write(if (entry.name == "word/document.xml") transform(bytes.decodeToString()).toByteArray() else bytes)
                    zip.closeEntry()
                }
            }
        }
        return output.toByteArray()
    }

    @Test
    fun `blank centered right to left drawing paragraph does not paint its underlined mark`() {
        val source = rewrite("left") { xml ->
            val host = Regex("<w:p(?:\\s[^>]*)?>.*?</w:p>", RegexOption.DOT_MATCHES_ALL)
                .findAll(xml).single { "<wp:anchor" in it.value }
            val drawing = Regex("<w:r><w:drawing>.*?</w:drawing></w:r>", RegexOption.DOT_MATCHES_ALL)
                .find(host.value)!!.value
            xml.replaceRange(host.range, """
                <w:p><w:pPr><w:bidi/><w:jc w:val="center"/><w:rPr><w:u w:val="single"/></w:rPr></w:pPr>
                $drawing</w:p>
            """.trimIndent())
        }
        val model = OwnEngineDocxReader().read(source)
        val paragraph = model.blocks.filterIsInstance<PdfParagraph>().single { it.anchoredImages.isNotEmpty() }
        val blank = paragraph.runs.filterIsInstance<PdfTextRun>().single()
        assertEquals(PdfTextDirection.RIGHT_TO_LEFT, paragraph.format.textDirection)
        assertEquals(" ", blank.text)
        assertFalse(blank.style.underline)
        Loader.loadPDF(PdfEngine().render(model, fonts())).use { pdf ->
            assertEquals(1, (0 until pdf.numberOfPages).sumOf { pdf.getPage(it).resources.xObjectNames.count() })
        }
    }

    @Test
    fun `an embedded picture duotone enters the shared renderer as recolored pixels`() {
        val original = OwnEngineDocxReader().read(source("both-sides"))
        val colored = rewrite("both-sides") { xml ->
            val blip = requireNotNull(Regex("<a:blip\\b[^>]*/>").find(xml))
            xml.replaceRange(blip.range, blip.value.removeSuffix("/>") + """>
                <a:duotone><a:srgbClr val="000000"/><a:srgbClr val="FF0000"/></a:duotone></a:blip>""")
        }
        val model = OwnEngineDocxReader().read(colored)
        fun picture(document: PdfDocument) = document.blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single().image
        assertEquals(picture(original).width, picture(model).width)
        assertEquals(picture(original).height, picture(model).height)
        assertFalse(picture(original).bytes().contentEquals(picture(model).bytes()))
        Loader.loadPDF(PdfEngine().render(model, fonts())).use { pdf ->
            assertTrue(PDFTextStripper().getText(pdf).contains("A001"))
            assertEquals(1, (0 until pdf.numberOfPages).sumOf { pdf.getPage(it).resources.xObjectNames.count() })
        }
    }

    @Test
    fun `body table pictures preserve their signed offsets and Word square wrapping flag`() {
        fun source(wrap: String, bottom: Int = 0) = rewrite("both-sides") { xml ->
            val drawing = requireNotNull(Regex("<w:r><w:drawing>.*?</w:drawing></w:r>", RegexOption.DOT_MATCHES_ALL).find(xml))
            val anchored = drawing.value.replace("""relativeFrom="margin"""", """relativeFrom="column"""")
                .replace(">1524000<", ">-1016000<")
                .replace(Regex("<wp:effectExtent[^>]*/>"), "")
                .replace(Regex("<wp:wrapSquare[^>]*/>"), """<wp:effectExtent l="0" t="0" r="0" b="$bottom"/>$wrap""")
            val table = """
                <w:tbl><w:tblPr><w:tblW w:w="4000" w:type="dxa"/><w:tblLayout w:type="fixed"/>
                <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="108" w:type="dxa"/>
                <w:bottom w:w="0" w:type="dxa"/><w:right w:w="108" w:type="dxa"/></w:tblCellMar></w:tblPr>
                <w:tblGrid><w:gridCol w:w="4000"/></w:tblGrid>
                <w:tr><w:trPr><w:trHeight w:val="2600" w:hRule="atLeast"/></w:trPr>
                <w:tc><w:tcPr><w:tcW w:w="4000" w:type="dxa"/></w:tcPr><w:p>$anchored</w:p></w:tc></w:tr></w:tbl>
            """.trimIndent()
            xml.removeRange(drawing.range).replace("<w:body>", "<w:body>$table")
        }
        val cases = listOf("""<wp:wrapSquare wrapText="bothSides"/>""" to PdfImageWrap.BOTH, "<wp:wrapNone/>" to PdfImageWrap.NONE)
        fun anchor(model: PdfDocument) = (model.blocks.first() as PdfTable).rows.single()
            .cells.single().paragraphs.single().anchoredImages.single()
        for ((wrap, policy) in cases) {
            val model = OwnEngineDocxReader().read(source(wrap))
            val picture = anchor(model)
            if (policy == PdfImageWrap.BOTH) {
                val padded = anchor(OwnEngineDocxReader().read(source(wrap, bottom = 3810)))
                assertEquals(picture.distances, padded.distances)
                assertEquals(picture.top, padded.top)
                assertEquals(picture.image.height, padded.image.height)
                val failure = assertThrows(IllegalArgumentException::class.java) {
                    OwnEngineDocxReader().read(source(wrap, bottom = 6351))
                }
                assertTrue(failure.message.orEmpty().contains("effectExtent/@b"), failure.message)
            }
            assertTrue(picture.cellRelative)
            assertEquals(-80f, picture.left, .001f)
            assertEquals(policy, picture.wrap)
            Loader.loadPDF(PdfEngine().render(model, fonts())).use { pdf ->
                assertEquals(1, pdf.getPage(0).resources.xObjectNames.count())
                assertTrue(PDFTextStripper().getText(pdf).contains("A001"))
            }
        }
    }

    @Test
    fun `a full page cover picture stays behind its independently wrapped title`() {
        val template = rewrite("both-sides") { xml ->
            val saved = requireNotNull(Regex("""<wp:anchor\b.*?</wp:anchor>""", RegexOption.DOT_MATCHES_ALL).find(xml)).value
            val cover = saved.replace("""positionH relativeFrom="margin"""", """positionH relativeFrom="column"""")
                .replace(">1524000</wp:posOffset>", ">-737870</wp:posOffset>")
                .replace(">0</wp:posOffset>", ">-730250</wp:posOffset>")
                .replace("""cx="1219200" cy="1219200"""", """cx="7594600" cy="10719000"""")
                .replace("""<wp:wrapSquare wrapText="bothSides"/>""", "<wp:wrapNone/>")
                .replace("""relativeHeight="0"""", """relativeHeight="1"""")
            val title = """<w:drawing xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
                <wp:anchor distT="0" distB="0" distL="0" distR="0" simplePos="0" relativeHeight="2" behindDoc="0" locked="0" layoutInCell="1" allowOverlap="1">
                <wp:simplePos x="0" y="0"/><wp:positionH relativeFrom="column"><wp:posOffset>4076700</wp:posOffset></wp:positionH>
                <wp:positionV relativeFrom="paragraph"><wp:posOffset>12700</wp:posOffset></wp:positionV>
                <wp:extent cx="2032000" cy="508000"/><wp:effectExtent l="0" t="0" r="0" b="0"/>
                <wp:wrapTight wrapText="bothSides"><wp:wrapPolygon edited="0"><wp:start x="0" y="0"/>
                <wp:lineTo x="0" y="21600"/><wp:lineTo x="21600" y="21600"/><wp:lineTo x="21600" y="0"/>
                <wp:lineTo x="0" y="0"/></wp:wrapPolygon></wp:wrapTight><wp:docPr id="2" name="Title"/>
                <a:graphic><a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
                <wps:wsp><wps:cNvSpPr txBox="1"/><wps:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="2032000" cy="508000"/></a:xfrm>
                <a:prstGeom prst="rect"><a:avLst/></a:prstGeom></wps:spPr>
                <wps:txbx><w:txbxContent><w:p><w:r><w:t>Cover title</w:t></w:r></w:p></w:txbxContent></wps:txbx>
                <wps:bodyPr><a:noAutofit/></wps:bodyPr></wps:wsp></a:graphicData></a:graphic></wp:anchor></w:drawing>"""
            val section = requireNotNull(Regex("<w:sectPr>.*?</w:sectPr>", RegexOption.DOT_MATCHES_ALL).find(xml)).value
            xml.substringBefore("<w:body>") + "<w:body><w:p><w:r><w:drawing>$cover</w:drawing></w:r><w:r>$title</w:r><w:r><w:tab/></w:r></w:p>" +
                "<w:p><w:pPr><w:pageBreakBefore/></w:pPr><w:r><w:t>Second page text</w:t></w:r></w:p>" +
                "$section</w:body></w:document>"
        }
        val model = OwnEngineDocxReader().read(template)
        val picture = model.blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        assertEquals(PdfBoxAnchor.PAGE, picture.anchor)
        assertEquals(PdfImageWrap.NONE, picture.wrap)
        assertEquals(model.page.width, picture.image.width, .001f)
        assertEquals(model.page.height, picture.image.height, .001f)
        Loader.loadPDF(PdfEngine().render(model, fonts())).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            assertTrue(pdf.getPage(0).resources.xObjectNames.any { pdf.getPage(0).resources.isImageXObject(it) })
            assertFalse(pdf.getPage(1).resources.xObjectNames.any { pdf.getPage(1).resources.isImageXObject(it) })
            assertTrue(PDFTextStripper().apply { endPage = 1 }.getText(pdf).contains("Cover title"))
        }
    }

    @Test
    fun `only tiny saved bottom padding can extend column-relative square image wrapping`() {
        fun sourceWithPadding(kind: String, side: String, amount: Int): ByteArray = rewrite(kind) { xml ->
            val effect = Regex("<[A-Za-z][\\w]*:effectExtent\\b[^>]*/>")
            val properties = Regex("<([A-Za-z][\\w]*):docPr\\b").find(xml)!!
            val prefix = properties.groupValues[1]
            val dimensions = listOf("l", "t", "r", "b").joinToString(" ") { name ->
                """$name="${if (name == side) amount else 0}""""
            }
            val padding = "<$prefix:effectExtent $dimensions/>"
            val updated = effect.find(xml)?.let { xml.replaceRange(it.range, padding) }
                ?: xml.replaceRange(properties.range.first, properties.range.first, padding)
            updated.replace("<wp:positionH relativeFrom=\"margin\">", "<wp:positionH relativeFrom=\"column\">")
        }
        fun anchor(bytes: ByteArray) = OwnEngineDocxReader().read(bytes).blocks.filterIsInstance<PdfParagraph>()
            .flatMap { it.anchoredImages }.single()
        val zero = anchor(sourceWithPadding("both-sides", "b", 0))
        val saved = anchor(sourceWithPadding("both-sides", "b", 635))
        assertEquals(zero.distances.bottom + .05f, saved.distances.bottom, .0001f)
        assertEquals(zero.distances.left, saved.distances.left)
        assertEquals(zero.image.width, saved.image.width)
        assertEquals(zero.image.height, saved.image.height)
        assertEquals(zero.image.crop, saved.image.crop)
        assertArrayEquals(zero.image.bytes(), saved.image.bytes())
        val savedRight = anchor(sourceWithPadding("both-sides", "r", 7620))
        assertEquals(zero.distances.right + .6f, savedRight.distances.right, .0001f)
        assertEquals(zero.distances.bottom, savedRight.distances.bottom)
        assertArrayEquals(zero.image.bytes(), savedRight.image.bytes())
        for ((side, amount) in listOf("b" to 636, "l" to 635, "t" to 635, "r" to 12701)) {
            val failure = assertThrows(IllegalArgumentException::class.java) { anchor(sourceWithPadding("both-sides", side, amount)) }
            assertTrue(failure.message.orEmpty().contains("effectExtent/@$side"), failure.message)
        }
        val failure = assertThrows(IllegalArgumentException::class.java) { anchor(sourceWithPadding("left", "b", 635)) }
        assertTrue(failure.message.orEmpty().contains("effectExtent/@b"), failure.message)
    }

    @Test
    fun `redundant square-wrap distances must match the picture anchor`() {
        fun withRepeatedDistances(conflict: Boolean) = rewrite("both-sides") { xml ->
            val anchor = requireNotNull(Regex("<wp:anchor\\b[^>]*>").find(xml)).value
            val attributes = Regex("""dist[TRBL]="[0-9]+"""").findAll(anchor).map { it.value }.toList()
            assertEquals(4, attributes.size)
            val distances = attributes.joinToString(" ") { attribute ->
                if (conflict && attribute.startsWith("distR=")) """distR="123"""" else attribute
            }
            xml.replace(Regex("<wp:wrapSquare[^>]*/>"), """<wp:wrapSquare wrapText="bothSides" $distances/>""")
        }
        fun picture(bytes: ByteArray) = OwnEngineDocxReader().read(bytes).blocks.filterIsInstance<PdfParagraph>()
            .flatMap { it.anchoredImages }.single()

        val original = picture(source("both-sides"))
        val repeated = picture(withRepeatedDistances(conflict = false))
        assertEquals(original.distances, repeated.distances)
        assertEquals(original.wrap, repeated.wrap)
        assertArrayEquals(original.image.bytes(), repeated.image.bytes())
        val exception = assertThrows(IllegalArgumentException::class.java) { picture(withRepeatedDistances(conflict = true)) }
        assertTrue(exception.message.orEmpty().contains("Unsupported square wrapping effect"), exception.message)
    }

    @Test
    fun `centered top and bottom pictures include their right effect when calculating the physical center`() {
        fun picture(right: Int): PdfAnchoredImage {
            val docx = rewrite("top-bottom") { xml ->
                xml.replace(Regex("<wp:positionH[^>]*>.*?</wp:positionH>", RegexOption.DOT_MATCHES_ALL),
                    """<wp:positionH relativeFrom="margin"><wp:align>center</wp:align></wp:positionH>""")
                    .replace("<wp:wrapTopAndBottom/>",
                        """<wp:effectExtent l="0" t="0" r="$right" b="0"/><wp:wrapTopAndBottom/>""")
            }
            return OwnEngineDocxReader().read(docx).blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        }
        val baseline = picture(0)
        val withEffect = picture(4_445)
        assertEquals(baseline.left - .175f, withEffect.left, .001f)
        assertEquals(baseline.top, withEffect.top)
        assertTrue(baseline.anchorBeforeParagraphSpacing)
        assertTrue(withEffect.anchorBeforeParagraphSpacing)
        assertEquals(baseline.distances, withEffect.distances)
        assertArrayEquals(baseline.image.bytes(), withEffect.image.bytes())
        val error = assertThrows(IllegalArgumentException::class.java) { picture(6_351) }
        assertTrue(error.message.orEmpty().contains("effectExtent/@r"), error.message)
    }

    @Test
    fun `a square wrapped body picture resolves its vertical offset from the top margin`() {
        val drawing = rewrite("both-sides") { xml ->
            xml.replace(Regex("<wp:positionV[^>]*>.*?</wp:positionV>", RegexOption.DOT_MATCHES_ALL),
                """<wp:positionV relativeFrom="margin"><wp:posOffset>304800</wp:posOffset></wp:positionV>""")
                .replace("<wp:wrapSquare ", """<wp:effectExtent l="0" t="0" r="2540" b="635"/><wp:wrapSquare """)
        }
        val model = OwnEngineDocxReader().read(drawing)
        val picture = model.blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        val baseline = OwnEngineDocxReader().read(source("both-sides"))
            .blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        assertEquals(PdfBoxAnchor.PAGE, picture.anchor)
        assertEquals(model.page.margins.top + 24f, picture.top, .001f)
        assertEquals(baseline.distances.right + .2f, picture.distances.right, .001f)
        assertEquals(baseline.distances.bottom + .05f, picture.distances.bottom, .001f)
    }

    @Test
    fun `a margin-relative square image can start inside the top margin`() {
        fun drawing(topOffset: Int) = rewrite("both-sides") { xml ->
            val drawing = requireNotNull(Regex("<w:drawing>.*?</w:drawing>", RegexOption.DOT_MATCHES_ALL).find(xml)).value
            val moved = drawing.replace(Regex("<wp:positionH[^>]*>.*?</wp:positionH>", RegexOption.DOT_MATCHES_ALL),
                """<wp:positionH relativeFrom="margin"><wp:posOffset>0</wp:posOffset></wp:positionH>""")
                .replace(Regex("<wp:positionV[^>]*>.*?</wp:positionV>", RegexOption.DOT_MATCHES_ALL),
                    """<wp:positionV relativeFrom="margin"><wp:posOffset>$topOffset</wp:posOffset></wp:positionV>""")
            xml.replace("<w:r>$drawing</w:r>", "").replace("<w:body>", "<w:body><w:p><w:r>$moved</w:r></w:p>")
        }
        val source = drawing(-154_305)
        val model = OwnEngineDocxReader().read(source)
        val image = model.blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        assertEquals(PdfBoxAnchor.PAGE, image.anchor)
        assertEquals(PdfImageWrap.BOTH, image.wrap)
        assertEquals(model.page.margins.top - 12.15f, image.top, .001f)
        assertEquals(12.15f + image.distances.top, requireNotNull(image.wrapInsets).top, .001f)
        Loader.loadPDF(PdfEngine().render(model, fonts())).use { pdf ->
            val text = PDFTextStripper().getText(pdf)
            (1..7).forEach { assertEquals(1, Regex("\\bA%03d\\b".format(java.util.Locale.ROOT, it)).findAll(text).count()) }
        }
        assertThrows(IllegalArgumentException::class.java) { OwnEngineDocxReader().read(drawing(-3_048_000)) }
    }

    @Test
    fun `a square image anchored at the first body line can paint into the top margin`() {
        fun drawing(appendToFirstLine: Boolean) = rewrite("both-sides") { xml ->
            val drawing = requireNotNull(Regex("<w:drawing>.*?</w:drawing>", RegexOption.DOT_MATCHES_ALL).find(xml)).value
            val anchored = drawing.replace(Regex("<wp:positionH[^>]*>.*?</wp:positionH>", RegexOption.DOT_MATCHES_ALL),
                """<wp:positionH relativeFrom="margin"><wp:posOffset>0</wp:posOffset></wp:positionH>""")
                .replace(Regex("<wp:positionV[^>]*>.*?</wp:positionV>", RegexOption.DOT_MATCHES_ALL),
                    """<wp:positionV relativeFrom="paragraph"><wp:posOffset>-55245</wp:posOffset></wp:positionV>""")
                .replace("<wp:wrapSquare ", """<wp:effectExtent l="0" t="0" r="1270" b="6985"/><wp:wrapSquare """)
            if (appendToFirstLine) {
                xml.replace("<w:r>$drawing</w:r>", "").replace("<w:body>",
                    """<w:body><w:p><w:pPr><w:spacing w:before="180"/></w:pPr><w:r>$anchored</w:r></w:p>""")
            } else xml.replace(drawing, anchored)
        }
        val source = OwnEngineDocxReader().read(drawing(appendToFirstLine = true))
        val picture = source.blocks.filterIsInstance<PdfParagraph>().first().anchoredImages.single()
        assertEquals(-4.35f, picture.top, .001f)
        assertEquals(PdfBoxAnchor.PARAGRAPH, picture.anchor)
        Loader.loadPDF(PdfEngine().render(source, fonts())).use { pdf ->
            val text = PDFTextStripper().getText(pdf)
            (1..7).forEach { assertEquals(1, Regex("\\bA%03d\\b".format(java.util.Locale.ROOT, it)).findAll(text).count()) }
        }
        val laterAnchor = OwnEngineDocxReader().read(drawing(appendToFirstLine = false))
        val error = assertThrows(PdfRenderException::class.java) { PdfEngine().render(laterAnchor, fonts()) }
        assertTrue(error.message.orEmpty().contains("above its anchor paragraph"), error.message)
    }

    @Test
    fun `two pictures sharing an empty anchor wrap independently from the top margin`() {
        fun sourceWith(secondEffect: Int) = rewrite("both-sides") { xml ->
            val drawing = requireNotNull(Regex("<w:drawing>.*?</w:drawing>", RegexOption.DOT_MATCHES_ALL).find(xml)).value
            fun picture(id: Int, x: Int, y: Int, bottomEffect: Int): String = drawing
                .replace(Regex("<wp:positionH[^>]*>.*?</wp:positionH>", RegexOption.DOT_MATCHES_ALL),
                    """<wp:positionH relativeFrom="margin"><wp:posOffset>$x</wp:posOffset></wp:positionH>""")
                .replace(Regex("<wp:positionV[^>]*>.*?</wp:positionV>", RegexOption.DOT_MATCHES_ALL),
                    """<wp:positionV relativeFrom="margin"><wp:posOffset>$y</wp:posOffset></wp:positionV>""")
                .replace(Regex("""<wp:docPr id="\d+""""), """<wp:docPr id="$id"""")
                .replace("<wp:wrapSquare ", """<wp:effectExtent l="0" t="0" r="0" b="$bottomEffect"/><wp:wrapSquare """)
            val first = picture(31, -1_270, 304_800, 0)
            val second = picture(32, 5_715, 2_235_200, secondEffect)
            xml.replace("<w:r>$drawing</w:r>", "").replace("<w:body>", "<w:body><w:p><w:r>$first</w:r><w:r>$second</w:r></w:p>")
        }
        val model = OwnEngineDocxReader().read(sourceWith(6_350))
        val (first, second) = model.blocks.filterIsInstance<PdfParagraph>().first().anchoredImages
        assertEquals(PdfBoxAnchor.PAGE, first.anchor)
        assertEquals(PdfBoxAnchor.PAGE, second.anchor)
        assertEquals(PdfImageWrap.BOTH, first.wrap)
        assertEquals(PdfImageWrap.BOTH, second.wrap)
        assertEquals(model.page.margins.left - .1f, first.left, .001f)
        assertEquals(model.page.margins.left + .45f, second.left, .001f)
        assertEquals(model.page.margins.top + 24f, first.top, .001f)
        assertEquals(model.page.margins.top + 176f, second.top, .001f)
        assertEquals(first.distances.bottom + .5f, second.distances.bottom, .001f)
        Loader.loadPDF(PdfEngine().render(model, fonts())).use { pdf ->
            val text = PDFTextStripper().getText(pdf)
            (1..7).forEach { assertEquals(1, Regex("\\bA%03d\\b".format(java.util.Locale.ROOT, it)).findAll(text).count()) }
        }
        assertThrows(IllegalArgumentException::class.java) { OwnEngineDocxReader().read(sourceWith(6_351)) }
    }

    @Test
    fun `a centered behind-text picture uses its outer extent when Word saved small uniform scaling`() {
        fun image(widthAdjustment: Long, heightAdjustment: Long, behindText: Boolean = true): PdfAnchoredImage {
            val drawing = rewrite("both-sides") { xml ->
                val centered = xml.replace(Regex("<wp:positionH[^>]*>.*?</wp:positionH>", RegexOption.DOT_MATCHES_ALL),
                    """<wp:positionH relativeFrom="margin"><wp:align>center</wp:align></wp:positionH>""")
                    .replace(Regex("<wp:positionV[^>]*>.*?</wp:positionV>", RegexOption.DOT_MATCHES_ALL),
                        """<wp:positionV relativeFrom="paragraph"><wp:posOffset>304800</wp:posOffset></wp:positionV>""")
                    .replace(Regex("<wp:wrapSquare[^>]*/>"), "<wp:wrapNone/>")
                    .replace("behindDoc=\"0\"", "behindDoc=\"${if (behindText) 1 else 0}\"")
                val innerSize = Regex("<a:ext cx=\"(\\d+)\" cy=\"(\\d+)\"\\s*/>")
                check(innerSize.containsMatchIn(centered))
                centered.replace(innerSize) { dimensions ->
                    val (width, height) = dimensions.destructured
                    """<a:ext cx="${width.toLong() + widthAdjustment}" cy="${height.toLong() + heightAdjustment}"/>"""
                }
            }
            return OwnEngineDocxReader().read(drawing).blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        }

        val baseline = image(0, 0)
        val slightlyLarger = image((baseline.image.width * 12.7).toLong(), (baseline.image.height * 12.7).toLong())
        assertEquals(PdfDrawingLayer.BACKGROUND, slightlyLarger.drawingOrder?.layer)
        assertEquals(baseline.left, slightlyLarger.left)
        assertEquals(baseline.top, slightlyLarger.top)
        assertEquals(baseline.image.width, slightlyLarger.image.width)
        assertEquals(baseline.image.height, slightlyLarger.image.height)
        assertThrows(IllegalArgumentException::class.java) { image(4000, 0) }
        assertThrows(IllegalArgumentException::class.java) {
            image((baseline.image.width * 12.7).toLong(), (baseline.image.height * 12.7).toLong(), behindText = false)
        }
    }

    @Test
    fun `a first tight picture paints above the margin but only wraps text in the body`() {
        fun sourceWith(topOffset: Int, contourBottom: Int = 21_600, shaped: Boolean = false): ByteArray = rewrite("both-sides") { xml ->
            val drawing = requireNotNull(Regex("<w:drawing>.*?</w:drawing>", RegexOption.DOT_MATCHES_ALL).find(xml)).value
            val tight = drawing
                .replace("behindDoc=\"0\"", "behindDoc=\"1\"")
                .replace(Regex("<wp:positionH[^>]*>.*?</wp:positionH>"),
                    """<wp:positionH relativeFrom="column"><wp:posOffset>-254000</wp:posOffset></wp:positionH>""")
                .replace(Regex("<wp:positionV[^>]*>.*?</wp:positionV>"),
                    """<wp:positionV relativeFrom="margin"><wp:posOffset>$topOffset</wp:posOffset></wp:positionV>""")
                .replace("""<wp:wrapSquare wrapText="bothSides"/>""",
                    """<wp:wrapTight wrapText="bothSides"><wp:wrapPolygon edited="0"><wp:start x="0" y="0"/>
                        <wp:lineTo x="21600" y="0"/><wp:lineTo x="${if (shaped) 19_000 else 21_600}" y="$contourBottom"/>
                        <wp:lineTo x="0" y="$contourBottom"/><wp:lineTo x="0" y="0"/></wp:wrapPolygon></wp:wrapTight>""")
            check(drawing != tight && "<wp:wrapTight " in tight)
            xml.replace("<w:r>$drawing</w:r>", "").replace("<w:body>", "<w:body><w:p><w:r>$tight</w:r></w:p>")
        }
        val model = OwnEngineDocxReader().read(sourceWith(-304_800))
        val first = model.blocks.filterIsInstance<PdfParagraph>().first().anchoredImages.single()
        assertEquals(PdfBoxAnchor.PAGE, first.anchor)
        assertEquals(PdfImageWrap.BOTH, first.wrap)
        assertEquals(model.page.margins.top - 24f, first.top, .001f)
        assertEquals(24f, requireNotNull(first.wrapInsets).top, .001f)
        assertEquals(96f, first.image.height, .001f)
        Loader.loadPDF(PdfEngine().render(model, fonts())).use { pdf ->
            assertEquals(1, pdf.getPage(0).resources.xObjectNames.count())
        }
        assertThrows(IllegalArgumentException::class.java) { OwnEngineDocxReader().read(sourceWith(-1_219_200)) }
        val shortEnvelope = OwnEngineDocxReader().read(sourceWith(-609_600, contourBottom = 11_250, shaped = true))
        val limited = shortEnvelope.blocks.filterIsInstance<PdfParagraph>().first().anchoredImages.single()
        assertTrue(limited.wrapLimitedToEmptyHost)
        assertTrue(limited.copy().wrapLimitedToEmptyHost)
        Loader.loadPDF(PdfEngine().render(shortEnvelope, fonts())).use { assertEquals(1, it.numberOfPages) }
        val longEnvelope = OwnEngineDocxReader().read(sourceWith(-609_600, shaped = true))
        val error = assertThrows(PdfRenderException::class.java) { PdfEngine().render(longEnvelope, fonts()) }
        assertTrue(error.message.orEmpty().contains("outside the empty anchor line"), error.message)
    }

    @Test
    fun `a bottom page picture keeps its print size and wraps only within the body area`() {
        fun sourceWith(effect: Int): ByteArray = rewrite("both-sides") { xml ->
            val drawing = requireNotNull(Regex("<w:drawing>.*?</w:drawing>", RegexOption.DOT_MATCHES_ALL).find(xml)).value
            val bottom = drawing.replace("behindDoc=\"0\"", "behindDoc=\"1\"")
                .replace(Regex("<wp:positionH[^>]*>.*?</wp:positionH>"),
                    """<wp:positionH relativeFrom="page"><wp:align>right</wp:align></wp:positionH>""")
                .replace(Regex("<wp:positionV[^>]*>.*?</wp:positionV>"),
                    """<wp:positionV relativeFrom="page"><wp:align>bottom</wp:align></wp:positionV>""")
                .replace("""cx="1219200" cy="1219200"""", """cx="7560310" cy="4937760"""")
                .replace("""<wp:wrapSquare wrapText="bothSides"/>""",
                    """<wp:effectExtent l="0" t="0" r="$effect" b="0"/>
                        <wp:wrapTight wrapText="bothSides"><wp:wrapPolygon edited="0"><wp:start x="0" y="0"/>
                        <wp:lineTo x="21600" y="0"/><wp:lineTo x="21600" y="21600"/>
                        <wp:lineTo x="0" y="21600"/><wp:lineTo x="0" y="0"/></wp:wrapPolygon></wp:wrapTight>""")
            check("<wp:wrapTight " in bottom)
            xml.replace("<w:r>$drawing</w:r>", "").replace("<w:body>", "<w:body><w:p><w:r>$bottom</w:r></w:p>")
        }
        val model = OwnEngineDocxReader().read(sourceWith(2_540))
        val picture = model.blocks.filterIsInstance<PdfParagraph>().first().anchoredImages.single()
        assertEquals(PdfBoxAnchor.PAGE, picture.anchor)
        assertEquals(PdfImageWrap.BOTH, picture.wrap)
        assertEquals(0f, picture.left, .001f)
        assertEquals(model.page.height - 388.8f, picture.top, .001f)
        assertEquals(model.page.width - .2f, picture.image.width, .001f)
        assertEquals(388.8f, picture.image.height, .001f)
        assertEquals(.2f / model.page.width, picture.image.crop.left, .0001f)
        assertEquals(model.page.margins.bottom + picture.distances.bottom, requireNotNull(picture.wrapInsets).bottom, .001f)
        Loader.loadPDF(PdfEngine().render(model, fonts())).use { pdf ->
            assertEquals(1, pdf.getPage(0).resources.xObjectNames.count())
        }
        assertThrows(IllegalArgumentException::class.java) { OwnEngineDocxReader().read(sourceWith(7_620)) }
    }

    @Test
    fun `margin relative square pictures keep their saved lower wrapping clearance without resizing`() {
        fun picture(effect: Int, right: Int = 2_540, verticalReference: String = "margin"): PdfAnchoredImage {
            val drawing = rewrite("both-sides") { xml ->
                xml.replace(Regex("<wp:positionH[^>]*>.*?</wp:positionH>", RegexOption.DOT_MATCHES_ALL),
                    """<wp:positionH relativeFrom="margin"><wp:posOffset>0</wp:posOffset></wp:positionH>""")
                    .replace(Regex("<wp:positionV[^>]*>.*?</wp:positionV>", RegexOption.DOT_MATCHES_ALL),
                        """<wp:positionV relativeFrom="$verticalReference"><wp:posOffset>304800</wp:posOffset></wp:positionV>""")
                    .replace("<wp:wrapSquare ", """<wp:effectExtent l="0" t="0" r="$right" b="$effect"/><wp:wrapSquare """)
            }
            return OwnEngineDocxReader().read(drawing).blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        }
        val baseline = picture(0)
        val extended = picture(3_810)
        assertEquals(.3f, extended.distances.bottom - baseline.distances.bottom, .001f)
        assertEquals(baseline.image.height, extended.image.height)
        assertEquals(baseline.top, extended.top)
        val combined = picture(5_080, right = 5_080)
        assertEquals(.2f, combined.distances.right - baseline.distances.right, .001f)
        assertEquals(.4f, combined.distances.bottom - baseline.distances.bottom, .001f)
        assertThrows(IllegalArgumentException::class.java) { picture(6_351) }
        assertThrows(IllegalArgumentException::class.java) { picture(3_810, right = 6_351) }

        val paragraphBaseline = picture(0, right = 0, verticalReference = "paragraph")
        val paragraphPicture = picture(1_270, right = 4_445, verticalReference = "paragraph")
        assertEquals(PdfBoxAnchor.PARAGRAPH, paragraphPicture.anchor)
        assertEquals(paragraphBaseline.image.width, paragraphPicture.image.width)
        assertEquals(paragraphBaseline.image.height, paragraphPicture.image.height)
        assertEquals(paragraphBaseline.top, paragraphPicture.top)
        assertEquals(.35f, paragraphPicture.distances.right - paragraphBaseline.distances.right, .001f)
        assertEquals(.1f, paragraphPicture.distances.bottom - paragraphBaseline.distances.bottom, .001f)
        val bottomOnly = picture(5_080, right = 0, verticalReference = "paragraph")
        assertEquals(.4f, bottomOnly.distances.bottom - paragraphBaseline.distances.bottom, .001f)
        assertEquals(paragraphBaseline.distances.right, bottomOnly.distances.right)
        assertEquals(paragraphBaseline.image.height, bottomOnly.image.height)
        assertThrows(IllegalArgumentException::class.java) { picture(12_701, verticalReference = "paragraph") }
    }

    @Test fun `source anchors cropping and region policies retain all report content and embed the image once`() {
        for (kind in listOf("left", "right", "largest", "top-bottom", "page", "boundary", "letter", "crop", "both-sides", "multipage")) {
            val model = OwnEngineDocxReader().read(source(kind))
            val anchor = model.blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
            assertEquals(if (kind == "page") PdfBoxAnchor.PAGE else PdfBoxAnchor.PARAGRAPH, anchor.anchor)
            assertEquals(if (kind == "crop") .2f else 0f, anchor.image.crop.left)
            Loader.loadPDF(PdfEngine().render(model, fonts())).use { pdf ->
                val text = PDFTextStripper().getText(pdf)
                (1..7).forEach { assertEquals(1, Regex("\\bA%03d\\b".format(java.util.Locale.ROOT, it)).findAll(text).count(), kind) }
                assertEquals(1, (0 until pdf.numberOfPages).sumOf { pdf.getPage(it).resources.xObjectNames.count() }, kind)
                assertEquals(if (kind == "letter") 612f else 595.3f, pdf.getPage(0).mediaBox.width, .01f)
                if (kind == "boundary") {
                    assertTrue(pdf.numberOfPages >= 2)
                    assertEquals(0, pdf.getPage(0).resources.xObjectNames.count())
                    assertFalse(PDFTextStripper().apply { endPage = 1 }.getText(pdf).contains("A001"))
                }
            }
        }
    }

    @Test fun `square wrapped pictures remain in the foreground regardless of the saved behind text flag`() {
        val model = OwnEngineDocxReader().read(rewrite("behindDoc=\"0\"", "behindDoc=\"1\""))
        val anchor = model.blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        assertEquals(PdfDrawingLayer.FOREGROUND, anchor.drawingOrder?.layer)
    }

    @Test fun `a rectangular tight body polygon preserves wrapped text and its source picture`() {
        val contour = """<wp:wrapTight wrapText="bothSides"><wp:wrapPolygon edited="0"><wp:start x="0" y="0"/>
            <wp:lineTo x="0" y="21600"/><wp:lineTo x="11000" y="21600"/><wp:lineTo x="21600" y="21600"/>
            <wp:lineTo x="21600" y="0"/><wp:lineTo x="0" y="0"/></wp:wrapPolygon></wp:wrapTight>"""
        fun input(wrap: String, anchorInText: Boolean = false, savedInset: Int? = null) = rewrite("left") { xml ->
            val picture = requireNotNull(Regex("<w:r><w:drawing>.*?</w:drawing></w:r>", RegexOption.DOT_MATCHES_ALL).find(xml))
            val changed = picture.value.replace("""behindDoc="0"""", """behindDoc="1"""")
                .replace(Regex("<wp:wrapSquare[^>]*/>"), wrap).let { anchor ->
                    if (savedInset == null) anchor else {
                        val extent = """<wp:effectExtent l="0" t="0" r="$savedInset" b="$savedInset"/>"""
                        anchor.replace(Regex("<wp:effectExtent[^>]*/>"), "").replace(wrap, extent + wrap)
                    }
                }
            if (anchorInText) return@rewrite xml.replaceRange(picture.range, changed)
            val preceding = xml.lastIndexOf("<w:p>", picture.range.first)
            xml.removeRange(picture.range).let { it.substring(0, preceding) + "<w:p>$changed</w:p>" + it.substring(preceding) }
        }
        val plain = OwnEngineDocxReader().read(input("""<wp:wrapSquare wrapText="bothSides"/>"""))
        val tight = OwnEngineDocxReader().read(input(contour))
        val bound = tight.blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        assertEquals(PdfImageWrap.BOTH, bound.wrap)
        assertEquals(PdfDrawingLayer.FOREGROUND, bound.drawingOrder?.layer)
        assertEquals(PdfMargins(0f, 0f, 0f, 0f), bound.wrapInsets)
        Loader.loadPDF(PdfEngine().render(plain, fonts())).use { expected ->
            Loader.loadPDF(PdfEngine().render(tight, fonts())).use { actual ->
                assertEquals(expected.numberOfPages, actual.numberOfPages)
                for (page in 0 until actual.numberOfPages) assertImagesMatch(
                    PDFRenderer(expected).renderImageWithDPI(page, 96f), PDFRenderer(actual).renderImageWithDPI(page, 96f),
                ) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
        val squeezed = OwnEngineDocxReader().read(input(contour.replace("21600", "20000")))
            .blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        assertEquals(bound.image.width * 1600 / 21600, requireNotNull(squeezed.wrapInsets).right, .0001f)
        assertEquals(bound.image.height * 1600 / 21600, requireNotNull(squeezed.wrapInsets).bottom, .0001f)
        val through = contour.replace("wrapTight", "wrapThrough")
        fun anchoredText(bytes: ByteArray) = OwnEngineDocxReader().read(bytes).blocks.filterIsInstance<PdfParagraph>()
            .single { it.anchoredImages.isNotEmpty() }
        for (polygon in listOf(contour, through)) {
            val wrappedText = anchoredText(input(polygon, anchorInText = true))
            assertTrue(wrappedText.runs.filterIsInstance<PdfTextRun>().any { it.text.isNotBlank() })
            val textAnchor = wrappedText.anchoredImages.single()
            assertEquals(bound.wrap, textAnchor.wrap)
            assertEquals(bound.wrapInsets, textAnchor.wrapInsets)
            assertEquals(bound.drawingOrder?.layer, textAnchor.drawingOrder?.layer)
        }
        val inset = 9_525
        val right = 21_600 - kotlin.math.round(inset * 21_600.0 / (bound.image.width * 12_700f)).toInt()
        val bottom = 21_600 - kotlin.math.round(inset * 21_600.0 / (bound.image.height * 12_700f)).toInt()
        val reduced = contour.replace("""x="21600"""", """x="$right"""").replace("""y="21600"""", """y="$bottom"""")
        val onlyContour = anchoredText(input(reduced, anchorInText = true)).anchoredImages.single()
        val repeatedInset = anchoredText(input(reduced, anchorInText = true, savedInset = inset)).anchoredImages.single()
        assertEquals(onlyContour.wrapInsets, repeatedInset.wrapInsets)
        assertEquals(onlyContour.distances, repeatedInset.distances)
        assertArrayEquals(onlyContour.image.bytes(), repeatedInset.image.bytes())
        assertThrows(IllegalArgumentException::class.java) {
            anchoredText(input(reduced, anchorInText = true, savedInset = inset + 1_270))
        }
        for (polygon in listOf(contour, through)) assertThrows(IllegalArgumentException::class.java) {
            OwnEngineDocxReader().read(input(polygon.replace("x=\"11000\" y=\"21600\"", "x=\"11000\" y=\"16000\"")))
        }
    }

    @Test fun `saved through contours handle rounded coordinates beyond the picture edges`() {
        fun input(left: Int, top: Int, edited: Int = 0, offset: Int = 168_883, right: Int = 21597, bottom: Int = 21578) = rewrite("left") { xml ->
            val contour = """<wp:wrapThrough wrapText="bothSides"><wp:wrapPolygon edited="$edited">
                <wp:start x="$left" y="$top"/><wp:lineTo x="$left" y="$bottom"/><wp:lineTo x="$right" y="$bottom"/>
                <wp:lineTo x="$right" y="$top"/><wp:lineTo x="$left" y="$top"/></wp:wrapPolygon></wp:wrapThrough>"""
            xml.replace(Regex("<wp:wrapSquare[^>]*/>"), contour).replace(
                Regex("(<wp:positionV[^>]*><wp:posOffset>)[^<]+"),
            ) { match -> "${match.groupValues[1]}$offset" }
        }

        fun anchor(bytes: ByteArray) = OwnEngineDocxReader().read(bytes).blocks.filterIsInstance<PdfParagraph>()
            .flatMap { it.anchoredImages }.single()

        val baseline = anchor(input(0, 0))
        val saved = anchor(input(-79, -60))
        assertEquals(PdfImageWrap.BOTH, saved.wrap)
        assertEquals(baseline.wrapInsets, saved.wrapInsets)
        assertEquals(baseline.image.width, saved.image.width)
        assertEquals(baseline.image.height, saved.image.height)
        assertEquals(saved.image.width * 79 / 21600, saved.distances.left - baseline.distances.left, .0001f)
        assertEquals(saved.image.height * 60 / 21600, saved.distances.top - baseline.distances.top, .0001f)
        assertEquals(anchor(input(0, 0, offset = 0)).distances.top, anchor(input(-79, -60, offset = 0)).distances.top)
        assertThrows(IllegalArgumentException::class.java) { anchor(input(-79, -60, edited = 1)) }
        assertThrows(IllegalArgumentException::class.java) { anchor(input(-217, 0)) }
        assertThrows(IllegalArgumentException::class.java) { anchor(input(0, -217)) }

        val full = anchor(input(0, 0, right = 21600, bottom = 21600))
        val extended = anchor(input(0, 0, right = 21629, bottom = 21630))
        assertEquals(full.wrapInsets, extended.wrapInsets)
        assertEquals(full.distances, extended.distances)
        assertThrows(IllegalArgumentException::class.java) { anchor(input(0, 0, edited = 1, right = 21601)) }
        assertThrows(IllegalArgumentException::class.java) { anchor(input(0, 0, bottom = 21817)) }
    }

    @Test fun `a nonwrapping background group and through picture share a printed paragraph anchor`() {
        val background = """
            <w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml" xmlns:w10="urn:schemas-microsoft-com:office:word">
              <v:group coordorigin="0,0" coordsize="1000,1000"
                style="position:absolute;margin-left:72pt;margin-top:0;width:180pt;height:14pt;z-index:-1;mso-position-horizontal-relative:page;mso-position-vertical-relative:text">
                <v:rect style="position:absolute;left:0;top:0;width:800;height:1000" fillcolor="#5cAAB2" stroked="f"/>
                <v:rect style="position:absolute;left:800;top:0;width:200;height:1000" fillcolor="#305b60" stroked="f"/>
                <w10:wrap type="none" anchorx="page"/>
              </v:group>
            </w:pict></w:r>
        """.trimIndent()
        val through = """<wp:wrapThrough wrapText="bothSides"><wp:wrapPolygon edited="0"><wp:start x="0" y="0"/>
            <wp:lineTo x="0" y="21600"/><wp:lineTo x="21600" y="21600"/><wp:lineTo x="21600" y="0"/>
            <wp:lineTo x="0" y="0"/></wp:wrapPolygon></wp:wrapThrough>"""
        val document = rewrite("left") { xml ->
            val drawing = Regex("<w:r><w:drawing>.*?</w:drawing></w:r>", RegexOption.DOT_MATCHES_ALL).find(xml)!!
            val picture = drawing.value.replace(Regex("<wp:wrapSquare[^>]*/>"), through).replace(
                Regex("(<wp:positionV[^>]*><wp:posOffset>)[^<]+"),
            ) { match -> "${match.groupValues[1]}457200" }
            xml.replaceRange(drawing.range, background + picture)
        }
        val model = OwnEngineDocxReader().read(document)
        val owner = model.blocks.filterIsInstance<PdfParagraph>().single { it.anchoredImages.isNotEmpty() }
        val artworks = model.blocks.filterIsInstance<PdfTextBox>()
        assertEquals(2, artworks.size)
        val artwork = artworks.first()
        assertTrue(owner.runs.filterIsInstance<PdfTextRun>().any { it.text.isNotBlank() })
        assertEquals(owner.semantics?.id, artwork.anchorParagraphId)
        assertEquals(PdfDrawingLayer.BACKGROUND, artwork.drawingOrder?.layer)
        assertEquals(PdfBoxWrap.NONE, artwork.wrap)
        assertEquals(PdfColor(92, 170, 178), artwork.fill)
        assertEquals(PdfImageWrap.BOTH, owner.anchoredImages.single().wrap)
        Loader.loadPDF(PdfEngine().render(model, fonts())).use { assertEquals(1, it.numberOfPages) }
    }

    @Test fun `a saved through picture paints its outside outline without expanding text exclusion`() {
        val through = """<wp:wrapThrough wrapText="bothSides"><wp:wrapPolygon edited="0"><wp:start x="0" y="0"/>
            <wp:lineTo x="0" y="21600"/><wp:lineTo x="21600" y="21600"/><wp:lineTo x="21600" y="0"/>
            <wp:lineTo x="0" y="0"/></wp:wrapPolygon></wp:wrapThrough>"""
        fun source(line: String, qualified: Boolean = true, leftEffect: Int = 19_050,
            bottomEffect: Int = 0, bottom: Int = 21600) = rewrite("left") { xml ->
            val drawing = Regex("<w:r><w:drawing>.*?</w:drawing></w:r>", RegexOption.DOT_MATCHES_ALL).find(xml)!!
            val squared = drawing.value.replace(Regex("<wp:effectExtent[^>]*/>"), "")
            val replacement = squared.replace("</pic:spPr>", "$line</pic:spPr>")
                .replace(Regex("<wp:wrapSquare[^>]*/>"), """<wp:effectExtent l="$leftEffect" t="0" r="0" b="$bottomEffect"/>""" +
                    if (qualified) through.replace("""y="21600"""", """y="$bottom"""") else """<wp:wrapSquare wrapText="bothSides"/>""")
            xml.replaceRange(drawing.range, replacement)
        }
        val outline = """<a:ln><a:solidFill><a:srgbClr val="AA4422"/></a:solidFill></a:ln>"""
        val withOutline = OwnEngineDocxReader().read(source(outline))
        val noOutline = OwnEngineDocxReader().read(source("", leftEffect = 0))
        fun anchor(model: PdfDocument) = model.blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        val actual = anchor(withOutline)
        val plain = anchor(noOutline)
        assertEquals(PdfBorder(.75f, PdfColor(170, 68, 34)), actual.outline)
        assertEquals(actual.outline, actual.copy(left = actual.left + 1f).outline)
        assertEquals(plain.distances, actual.distances)
        assertEquals(plain.wrapInsets, actual.wrapInsets)
        assertArrayEquals(plain.image.bytes(), actual.image.bytes())
        val bottomRounding = (19_050 + plain.image.height * 12700 * 199 / 21600).toInt()
        val withSavedPadding = OwnEngineDocxReader().read(source(outline, bottomEffect = bottomRounding, bottom = 21799))
        val padded = anchor(withSavedPadding)
        assertArrayEquals(actual.image.bytes(), padded.image.bytes())
        assertEquals(actual.image.crop, padded.image.crop)
        assertEquals(actual, padded.copy(image = actual.image))
        assertThrows(IllegalArgumentException::class.java) {
            OwnEngineDocxReader().read(source(outline, bottomEffect = bottomRounding + 1270, bottom = 21799))
        }
        Loader.loadPDF(PdfEngine().render(withOutline, fonts())).use { pdf ->
            val rendered = PDFRenderer(pdf).renderImageWithDPI(0, 144f)
            assertTrue((0 until rendered.height).any { row ->
                (0 until rendered.width).any { column -> rendered.getRGB(column, row) and 0xffffff == 0xaa4422 }
            })
        }
        assertThrows(IllegalArgumentException::class.java) { OwnEngineDocxReader().read(source(outline, qualified = false)) }
        assertThrows(IllegalArgumentException::class.java) { OwnEngineDocxReader().read(source(outline, leftEffect = 38_100)) }
    }

    @Test fun `two trailing tight pictures retain their saved geometry without wrapping empty paragraphs`() {
        val contour = """<wp:wrapTight wrapText="bothSides"><wp:wrapPolygon edited="0"><wp:start x="0" y="0"/>
            <wp:lineTo x="0" y="21600"/><wp:lineTo x="21600" y="21600"/>
            <wp:lineTo x="21600" y="0"/><wp:lineTo x="0" y="0"/></wp:wrapPolygon></wp:wrapTight>"""
        fun input(wrap: String, tail: String = "<w:p/>", secondOffset: Int = 1_524_000, marked: Boolean = true) = rewrite("left") { xml ->
            val picture = requireNotNull(Regex("<w:r><w:drawing>.*?</w:drawing></w:r>", RegexOption.DOT_MATCHES_ALL).find(xml))
            val first = picture.value.replace("""behindDoc="0"""", """behindDoc="1"""")
                .replace(Regex("<wp:wrapSquare[^>]*/>"), wrap)
            val second = first.replaceFirst("<wp:posOffset>0", "<wp:posOffset>$secondOffset")
                .replace("""id="1"""", """id="2"""")
                .replace("""relativeHeight="0"""", """relativeHeight="1"""")
            val hostMark = if (marked) """<w:pPr><w:rPr><w:u w:val="single"/></w:rPr></w:pPr>""" else ""
            xml.removeRange(picture.range).replace("<w:sectPr>", "<w:p>$hostMark$first$second</w:p>$tail<w:sectPr>")
        }
        val tight = OwnEngineDocxReader().read(input(contour))
        val images = tight.blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }
        assertEquals(2, images.size)
        assertEquals(120f, images[1].left - images[0].left, .001f)
        assertTrue(images.all { it.wrap == PdfImageWrap.NONE && it.drawingOrder?.layer == PdfDrawingLayer.BACKGROUND })
        val engine = PdfEngine()
        val plain = OwnEngineDocxReader().read(input("<wp:wrapNone/>", marked = false))
        Loader.loadPDF(engine.render(plain, fonts())).use { expected ->
            Loader.loadPDF(engine.render(tight, fonts())).use { actual ->
                assertEquals(1, actual.numberOfPages)
                assertImagesMatch(PDFRenderer(expected).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            OwnEngineDocxReader().read(input(contour, tail = "<w:p><w:r><w:t>Visible text</w:t></w:r></w:p>"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OwnEngineDocxReader().read(input(contour, secondOffset = 127_000))
        }
    }

    @Test fun `unqualified wrapping external images flips and crops reject explicitly`() {
        for ((old, replacement) in listOf(
            "wrapSquare" to "wrapTight", "wrapText=\"largest\"" to "wrapText=\"unknown\"",
            "relativeFrom=\"paragraph\"" to "relativeFrom=\"line\"",
            "<a:xfrm>" to "<a:xfrm flipH=\"1\">", "r:embed=\"logo\"" to "r:link=\"logo\"",
            "<a:stretch>" to "<a:srcRect l=\"90000\" r=\"10000\"/><a:stretch>")) {
            assertThrows(IllegalArgumentException::class.java) { OwnEngineDocxReader().read(rewrite(old, replacement)) }
        }
    }

    @Test fun `registered provider preserves floating images through template processing and independently validates archival output`() {
        val validator = PdfProcessValidator(Path.of(System.getProperty("nuaforma.pdf.validation.java")),
            Files.list(Path.of(System.getProperty("nuaforma.pdf.validation"))).use { paths -> paths.filter { it.toString().endsWith(".jar") }.sorted().toList() }, temporary)
        val provider = DocxPdfProvider(NativePdfConfiguration(fonts().map { NativePdfFont("Liberation Sans", it.id, it.bytes()) }, validator))
        for (kind in listOf("left", "both-sides", "crop")) for (profile in listOf("standard", "pdfa-2b", "pdfa-3b")) {
            val output = ByteArrayOutputStream()
            provider.generate(GenerationRequest(source(kind).inputStream(), GenerationRequirements(FormatRequest(DocumentFormat.DOCX),
                FormatRequest(DocumentFormat.PDF, mapOf("profile" to profile)))), output, GenerationContext())
            Loader.loadPDF(output.toByteArray()).use { pdf ->
                assertEquals(1, pdf.numberOfPages)
                assertEquals(1, pdf.getPage(0).resources.xObjectNames.count())
                val text = PDFTextStripper().getText(pdf)
                assertTrue(text.contains("A001") && text.contains("A007"))
            }
        }
        assertEquals(0L, Files.list(temporary).use { it.count() })
    }
}
