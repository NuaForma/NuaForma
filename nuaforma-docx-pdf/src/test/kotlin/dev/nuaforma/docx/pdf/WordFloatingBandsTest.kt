package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.*
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReadException
import dev.nuaforma.pdf.*
import dev.nuaforma.docx.pdf.adapters.nativeengine.EmfFixture
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.*

class WordFloatingBandsTest {
    @TempDir lateinit var temporary: Path

    private fun resource(name: String) = requireNotNull(javaClass.getResourceAsStream(name)).use { it.readBytes() }

    private fun context() = GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT))

    private fun parts(bytes: ByteArray): MutableMap<String, ByteArray> = linkedMapOf<String, ByteArray>().also { result ->
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) { val entry = zip.nextEntry ?: break; result[entry.name] = zip.readBytes() }
        }
    }

    private fun zip(parts: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { zip -> parts.forEach { (name, bytes) ->
            zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
        } }
    }.toByteArray()

    private fun anchor(inline: String, x: Int, y: Int, id: Int): String {
        val content = inline.substringAfter('>').substringBeforeLast("</wp:inline>")
            .replace(Regex("<wp:docPr id=\"[^\"]+\""), "<wp:docPr id=\"$id\"")
            .replace("<wp:docPr", "<wp:wrapNone/><wp:docPr")
        return """<wp:anchor distT="0" distB="0" distL="0" distR="0" simplePos="0" relativeHeight="0" behindDoc="0" locked="0" layoutInCell="1" allowOverlap="1"><wp:simplePos x="0" y="0"/><wp:positionH relativeFrom="page"><wp:posOffset>${x * 12700}</wp:posOffset></wp:positionH><wp:positionV relativeFrom="page"><wp:posOffset>${y * 12700}</wp:posOffset></wp:positionV>$content<wp14:sizeRelH xmlns:wp14="http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing" relativeFrom="margin"><wp14:pctWidth>0</wp14:pctWidth></wp14:sizeRelH><wp14:sizeRelV xmlns:wp14="http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing" relativeFrom="margin"><wp14:pctHeight>0</wp14:pctHeight></wp14:sizeRelV></wp:anchor>"""
    }

    private fun source(kind: String): ByteArray {
        val entries = parts(resource("/word-compatibility/$kind/source.docx"))
        val width = if (kind == "letter") 612 else 595
        val height = if (kind == "letter") 792 else 842
        val inline = Regex("<wp:inline[^>]*>.*?</wp:inline>", RegexOption.DOT_MATCHES_ALL)
        for ((band, y) in listOf("header" to 28, "footer" to height - 50)) {
            val name = "word/${band}1.xml"
            entries[name] = inline.replace(entries.getValue(name).decodeToString()) {
                anchor(it.value, width - 140, y, if (band == "header") 1001 else 1002)
            }.toByteArray()
        }
        val bodyImage = inline.find(resource("/word-compatibility/$kind/source.docx").let(::parts).getValue("word/header1.xml").decodeToString())!!.value
        val bodyDrawing = anchor(bodyImage.replace("emfLogo", "bodyLogo"), width - 140, 120, 1003)
        val prefix = "<w:p><w:pPr><w:rPr><w:highlight w:val=\"yellow\"/></w:rPr></w:pPr><w:r><w:drawing>$bodyDrawing</w:drawing></w:r></w:p>"
        entries["word/document.xml"] = entries.getValue("word/document.xml").decodeToString().replace("<w:body>", "<w:body>$prefix").toByteArray()
        entries["word/_rels/document.xml.rels"] = entries.getValue("word/_rels/document.xml.rels").decodeToString().replace("</Relationships>",
            "<Relationship Id=\"bodyLogo\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"media/header.emf\"/></Relationships>").toByteArray()
        return zip(entries)
    }

    private fun provider(): NativeDocxPdfProvider {
        val fonts = listOf("regular" to "Regular", "bold" to "Bold", "italic" to "Italic", "boldItalic" to "BoldItalic").map { (face, file) ->
            NativePdfFont("Liberation Sans", face, resource("/own-engine-fonts/LiberationSans-$file.ttf"))
        }
        val validator = PdfProcessValidator(Path.of(System.getProperty("nuaforma.pdf.validation.java")),
            Files.list(Path.of(System.getProperty("nuaforma.pdf.validation"))).use { files -> files.filter { it.toString().endsWith(".jar") }.sorted().toList() }, temporary)
        return NativeDocxPdfProvider(NativePdfConfiguration(fonts, validator))
    }

    @Test
    fun `a blank header preserves its visible tight picture and clips a fully off-page copy`() {
        val entries = parts(resource("/word-compatibility/a4/source.docx"))
        val part = "word/header1.xml"
        val original = entries.getValue(part).decodeToString()
        val inline = requireNotNull(Regex("<wp:inline[^>]*>.*?</wp:inline>", RegexOption.DOT_MATCHES_ALL).find(original)).value
        val root = original.substringBefore("<w:p")
        val bodyPart = "word/document.xml"
        entries[bodyPart] = entries.getValue(bodyPart).decodeToString()
            .replace("""w:header="0"""", """w:header="600"""").toByteArray()
        val contour = """<wp:wrapTight wrapText="bothSides"><wp:wrapPolygon edited="0"><wp:start x="0" y="0"/>
            <wp:lineTo x="21600" y="0"/><wp:lineTo x="21600" y="21600"/>
            <wp:lineTo x="0" y="21600"/><wp:lineTo x="0" y="0"/></wp:wrapPolygon></wp:wrapTight>"""
        fun run(x: Int, y: Int, id: Int): String {
            val drawing = anchor(inline.replace("""cy="635000"""", """cy="381000""""), x, y, id)
                .replace("positionH relativeFrom=\"page\"", "positionH relativeFrom=\"column\"")
                .replace("positionV relativeFrom=\"page\"", "positionV relativeFrom=\"paragraph\"")
                .replace("behindDoc=\"0\"", "behindDoc=\"1\"")
                .replace("<wp:wrapNone/>", contour)
            return "<w:r><w:drawing>$drawing</w:drawing></w:r>"
        }
        fun read(visibleY: Int): PdfDocument {
            entries[part] = ("$root<w:p>" + run(320, visibleY, 1001) + run(700, -8, 1004) + "</w:p></w:hdr>").toByteArray()
            return NativeDocxReader(context()) { _, _, _ -> "regular" }.read(zip(entries))
        }
        val document = read(-9)
        val header = requireNotNull(document.flow?.header)
        val picture = header.blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        assertEquals(document.page.margins.left + 320f, picture.left, .001f)
        assertEquals(header.offset - 9f, picture.top, .001f)
        assertEquals(PdfBoxAnchor.PAGE, picture.anchor)
        assertEquals(PdfImageWrap.NONE, picture.wrap)
        assertThrows(NativeDocxReadException::class.java) { read(49) }
    }

    private fun standardPdf(bytes: ByteArray, provider: NativeDocxPdfProvider): ByteArray {
        val output = ByteArrayOutputStream()
        provider.generate(GenerationRequest(bytes.inputStream(), GenerationRequirements(FormatRequest(DocumentFormat.DOCX),
            FormatRequest(DocumentFormat.PDF, mapOf("profile" to "standard")))), output, context())
        return output.toByteArray()
    }

    private fun sameRenderedPages(expected: ByteArray, actual: ByteArray) {
        Loader.loadPDF(expected).use { before -> Loader.loadPDF(actual).use { after ->
            assertEquals(before.numberOfPages, after.numberOfPages)
            assertEquals(PDFTextStripper().getText(before), PDFTextStripper().getText(after))
            for (page in 0 until before.numberOfPages) {
                assertImagesMatch(PDFRenderer(before).renderImageWithDPI(page, 96f), PDFRenderer(after).renderImageWithDPI(page, 96f), "Word metadata page ${page + 1}") {
                    pixelTolerance = 0.0; allowedDifferentPixelsPercent = 0.0; threshold = 1
                }
            }
        } }
    }

    @Test
    fun `style revision identifiers stay in the original template and cannot change rendered pages`() {
        val provider = provider()
        for (kind in listOf("a4", "letter")) {
            val baseline = source(kind)
            val entries = parts(baseline)
            val styles = entries.getValue("word/styles.xml").decodeToString()
            assertFalse(styles.contains("<w:rsid"))
            entries["word/styles.xml"] = styles.replace("</w:style>", """<w:rsid w:val="3E412d01"/></w:style>""").toByteArray()
            val input = zip(entries)
            val cleaned = ByteArrayOutputStream()
            val report = provider.cleanTemplate(input.inputStream(), cleaned, context())
            assertTrue(report.changes.isEmpty(), report.changes.toString())
            assertArrayEquals(input, cleaned.toByteArray())
            assertArrayEquals(entries.getValue("word/styles.xml"), parts(cleaned.toByteArray()).getValue("word/styles.xml"))
            sameRenderedPages(standardPdf(baseline, provider), standardPdf(cleaned.toByteArray(), provider))
        }
    }

    @Test
    fun `unsupported nested drawing effects identify their element and cleanup keeps body and footer logos`() {
        val baseline = source("a4")
        val provider = provider()
        val expected = standardPdf(baseline, provider)
        val effect = """<a:effectLst><a:outerShdw blurRad="63500" dist="25400" dir="5400000"><a:srgbClr val="000000"/></a:outerShdw></a:effectLst>"""
        for (part in listOf("word/document.xml", "word/footer1.xml")) {
            val entries = parts(baseline)
            val xml = entries.getValue(part).decodeToString()
            assertTrue(xml.contains("</pic:spPr>"))
            entries[part] = xml.replace("</pic:spPr>", "$effect</pic:spPr>").toByteArray()
            val input = zip(entries)
            val error = assertThrows(NativeDocxReadException::class.java) { NativeDocxReader(context()) { _, _, _ -> "regular" }.read(input) }
            assertEquals(part, error.part)
            assertTrue(error.sourceContext.path!!.endsWith("effectLst[1]"), error.sourceContext.path)
            assertTrue(error.sourceContext.explanation.contains("effectLst/outerShdw"), error.sourceContext.explanation)
            assertTrue(error.location!!.startsWith("xml:"))
            val production = assertThrows(NativeDocxReadException::class.java) { NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input) }
            assertNull(production.sourceContext.path)
            val output = ByteArrayOutputStream()
            assertThrows(GenerationException::class.java) { provider.generate(GenerationRequest(input.inputStream(), GenerationRequirements(
                FormatRequest(DocumentFormat.DOCX), FormatRequest(DocumentFormat.PDF, mapOf("profile" to "standard")))), output, context()) }
            assertEquals(0, output.size())
            val cleaned = ByteArrayOutputStream()
            val report = provider.cleanTemplate(input.inputStream(), cleaned, context())
            assertEquals(1, report.changes.size, report.changes.toString())
            assertEquals(TemplateCleanupAction.REMOVE_ELEMENT, report.changes.single().action)
            assertEquals(part, report.changes.single().part)
            assertTrue(report.changes.single().location!!.endsWith("effectLst[1]"))
            assertFalse(parts(cleaned.toByteArray()).getValue(part).decodeToString().contains("outerShdw"))
            sameRenderedPages(expected, standardPdf(cleaned.toByteArray(), provider))
        }
    }

    @Test
    fun `unsupported image attributes identify the property and cleanup removes only that attribute`() {
        val baseline = source("a4")
        val provider = provider()
        val cases = listOf(Triple("word/document.xml", "<a:xfrm>", "rot"),
            Triple("word/footer1.xml", "<a:xfrm>", "flipH"),
            Triple("word/footer1.xml", "<a:blip ", "link"))
        val expected = standardPdf(baseline, provider)
        for ((part, marker, attribute) in cases) {
            val entries = parts(baseline)
            val xml = entries.getValue(part).decodeToString()
            assertTrue(xml.contains(marker))
            val replacement = if (attribute == "link") """<a:blip r:link="PRIVATE_EXTERNAL_TARGET" """ else """<a:xfrm $attribute="${if (attribute == "flipH") "true" else "60000"}">"""
            entries[part] = xml.replace(marker, replacement).toByteArray()
            val input = zip(entries)
            val error = assertThrows(NativeDocxReadException::class.java) { NativeDocxReader(context()) { _, _, _ -> "regular" }.read(input) }
            assertEquals(part, error.part)
            assertTrue(error.sourceContext.explanation.contains("/@$attribute"), error.sourceContext.explanation)
            assertFalse(error.sourceContext.explanation.contains("PRIVATE_EXTERNAL_TARGET"))
            assertEquals(attribute, error.unsupportedAttributes.single().localPart)
            val cleaned = ByteArrayOutputStream()
            val report = provider.cleanTemplate(input.inputStream(), cleaned, context())
            assertEquals(1, report.changes.size, report.changes.toString())
            assertEquals(TemplateCleanupAction.REMOVE_ATTRIBUTE, report.changes.single().action)
            sameRenderedPages(expected, standardPdf(cleaned.toByteArray(), provider))
        }
    }

    @Test
    fun `unsupported image geometry points at the failed property without losing drawing provenance`() {
        for ((before, after, element) in listOf(
            Triple("""<a:prstGeom prst="rect">""", """<a:prstGeom prst="ellipse">""", "prstGeom"),
            Triple("<a:fillRect/>", """<a:fillRect l="1000"/>""", "fillRect"),
            Triple("""<a:off x="0" y="0"/>""", """<a:off x="12700" y="0"/>""", "off"),
            Triple("""<a:ext cx="1270000" cy="635000"/>""", """<a:ext cx="1540000" cy="635000"/>""", "ext"))) {
            val entries = parts(source("a4"))
            val body = entries.getValue("word/document.xml").decodeToString()
            assertTrue(body.contains(before))
            entries["word/document.xml"] = body.replace(before, after).toByteArray()
            val error = assertThrows(NativeDocxReadException::class.java, {
                NativeDocxReader(context()) { _, _, _ -> "regular" }.read(zip(entries))
            }, after)
            assertEquals("word/document.xml", error.part)
            assertTrue(error.sourceContext.path!!.endsWith("$element[1]"), error.sourceContext.path)
            assertTrue(error.sourceContext.path!!.contains("drawing[1]"))
        }
    }

    @Test
    fun `cleanup removes a malformed optional effect extent as a whole rather than leaving required attributes missing`() {
        val baseline = source("a4")
        val entries = parts(baseline)
        val part = "word/footer1.xml"
        val footer = entries.getValue(part).decodeToString().replace(Regex("<wp:effectExtent\b[^>]*/>"), "")
        entries[part] = footer.replace("<wp:docPr", """<wp:effectExtent l="invalid" t="0" r="0" b="0"/><wp:docPr""").toByteArray()
        val input = zip(entries)
        val error = assertThrows(NativeDocxReadException::class.java) { NativeDocxReader(context()) { _, _, _ -> "regular" }.read(input) }
        assertTrue(error.sourceContext.path!!.endsWith("effectExtent[1]"))
        assertTrue(error.sourceContext.explanation.contains("effectExtent/@l"))
        assertTrue(error.unsupportedAttributes.isEmpty())
        val provider = provider()
        val cleaned = ByteArrayOutputStream()
        val report = provider.cleanTemplate(input.inputStream(), cleaned, context())
        assertEquals(1, report.changes.size, report.changes.toString())
        assertEquals(TemplateCleanupAction.REMOVE_ELEMENT, report.changes.single().action)
        assertFalse(parts(cleaned.toByteArray()).getValue(part).decodeToString().contains("effectExtent"))
        sameRenderedPages(standardPdf(baseline, provider), standardPdf(cleaned.toByteArray(), provider))
    }

    @Test
    fun `Word picture locks DPI metadata no fill and described EMF logos survive cleanup on A4 and Letter`() {
        val provider = provider()
        for (kind in listOf("a4", "letter")) {
            val baseline = source(kind)
            val entries = parts(baseline)
            for (part in listOf("word/document.xml", "word/header1.xml", "word/footer1.xml")) {
                val original = entries.getValue(part).decodeToString()
                val extended = original.replace(Regex("<a:blip([^>]*?)/>"), "<a:blip$1></a:blip>").replace("<pic:cNvPicPr/>", """<pic:cNvPicPr><a:picLocks noChangeAspect="1" noCrop="false"/></pic:cNvPicPr>""")
                    .replace("</a:blip>", """<a:extLst><a:ext uri="{28A0092B-C50C-407e-A947-70E740481C1C}"><a14:useLocalDpi xmlns:a14="http://schemas.microsoft.com/office/drawing/2010/main" val="0"/></a:ext></a:extLst></a:blip>""")
                    .replace("<pic:spPr>", """<pic:spPr><a:noFill/><a:ln w="12700"><a:noFill/></a:ln>""")
                assertNotEquals(original, extended)
                assertTrue(extended.contains("picLocks"), extended.take(300))
                assertTrue(extended.contains("useLocalDpi"))
                entries[part] = extended.toByteArray()
            }
            for (part in entries.keys.filter { it.endsWith(".emf") }) {
                entries[part] = EmfFixture.withHeader(entries.getValue(part), 88, "Synthetic application\u0000Large and small logo description")
            }
            val input = zip(entries)
            val cleaned = ByteArrayOutputStream()
            val report = provider.cleanTemplate(input.inputStream(), cleaned, context())
            assertTrue(report.changes.isEmpty(), report.changes.toString())
            assertArrayEquals(input, cleaned.toByteArray())
            sameRenderedPages(standardPdf(baseline, provider), standardPdf(cleaned.toByteArray(), provider))
        }
    }

    @Test
    fun `unterminated EMF descriptions retain both logos relationships and notes through cleanup and PDF`() {
        val provider = provider()
        for (kind in listOf("a4", "letter")) {
            val baseline = source(kind)
            val entries = parts(baseline)
            val media = entries.keys.filter { it.endsWith(".emf") }
            assertEquals(2, media.size)
            for ((index, part) in media.withIndex()) {
                entries[part] = EmfFixture.withHeader(entries.getValue(part), if (index == 0) 88 else 108,
                    "Synthetic application\u0000${if (index == 0) "Large logo" else "Small footer logo"}", terminate = false)
            }
            val input = zip(entries)
            val cleaned = ByteArrayOutputStream()
            val report = provider.cleanTemplate(input.inputStream(), cleaned, context())
            assertTrue(report.changes.isEmpty(), report.changes.toString())
            assertArrayEquals(input, cleaned.toByteArray())
            val retained = parts(cleaned.toByteArray())
            for (part in media + listOf("word/_rels/document.xml.rels", "word/_rels/header1.xml.rels",
                "word/_rels/footer1.xml.rels", "word/footnotes.xml")) {
                assertArrayEquals(entries.getValue(part), retained.getValue(part), part)
            }
            val expected = standardPdf(baseline, provider)
            sameRenderedPages(expected, standardPdf(input, provider))
            sameRenderedPages(expected, standardPdf(cleaned.toByteArray(), provider))
        }
    }

    @Test
    fun `out of bounds description still rejects either logo without publishing a partial PDF`() {
        val provider = provider()
        val baseline = source("a4")
        val media = parts(baseline).keys.filter { it.endsWith(".emf") }
        assertEquals(2, media.size)
        for (part in media) {
            val entries = parts(baseline)
            val invalid = EmfFixture.withHeader(entries.getValue(part), 108, "No terminator", terminate = false)
            val header = java.nio.ByteBuffer.wrap(invalid).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            header.putInt(64, header.getInt(4) - 2)
            entries[part] = invalid
            val input = zip(entries)
            val output = ByteArrayOutputStream()
            val error = assertThrows(GenerationException::class.java) {
                provider.generate(GenerationRequest(input.inputStream(), GenerationRequirements(FormatRequest(DocumentFormat.DOCX),
                    FormatRequest(DocumentFormat.PDF, mapOf("profile" to "standard")))), output, context())
            }
            assertTrue(error.diagnostics.any { it.code == DiagnosticCodes.UNSUPPORTED_INPUT })
            assertEquals(0, output.size())
            val cleaned = ByteArrayOutputStream()
            val report = provider.cleanTemplate(input.inputStream(), cleaned, context())
            assertTrue(report.changes.any { it.action == TemplateCleanupAction.REMOVE_PART && it.part == part })
            val remaining = parts(cleaned.toByteArray())
            assertFalse(remaining.containsKey(part))
            assertTrue(remaining.containsKey(media.single { it != part }))
            assertTrue(remaining.containsKey("word/footer1.xml"))
            assertTrue(remaining.containsKey("word/footnotes.xml"))
        }
    }

    @Test
    fun `unknown BLIP extensions and malformed local DPI remain strict in both logo stories`() {
        for (part in listOf("word/document.xml", "word/footer1.xml")) for ((uri, value) in listOf(
            "{00000000-C50C-407e-A947-70E740481C1C}" to "0", "{28A0092B-C50C-407e-A947-70E740481C1C}" to "yes")) {
            val entries = parts(source("a4"))
            val original = entries.getValue(part).decodeToString()
            val extension = """<a:extLst><a:ext uri="$uri"><a14:useLocalDpi xmlns:a14="http://schemas.microsoft.com/office/drawing/2010/main" val="$value"/></a:ext></a:extLst>"""
            entries[part] = original.replace(Regex("<a:blip([^>]*?)/>"), "<a:blip$1>$extension</a:blip>").toByteArray()
            val error = assertThrows(NativeDocxReadException::class.java) { NativeDocxReader(context()) { _, _, _ -> "regular" }.read(zip(entries)) }
            assertEquals(part, error.part)
            assertTrue(error.sourceContext.path!!.contains("drawing[1]"))
        }
    }

    @Test
    fun `solid and null extended pens retain both logos notes and byte identical cleanup on A4 and Letter`() {
        val provider = provider()
        for (kind in listOf("a4", "letter")) for (invisible in listOf(false, true)) {
            val baseline = parts(source(kind))
            val entries = baseline.toMutableMap()
            val media = entries.keys.filter { it.endsWith(".emf") }
            assertEquals(2, media.size)
            for (part in media) {
                assertArrayEquals(EmfFixture.logo(), entries.getValue(part))
                val cleanPen = EmfFixture.extendedPen()
                if (!invisible) baseline[part] = EmfFixture.logoWithPen(cleanPen)
                val pen = if (invisible) EmfFixture.extendedPen(style = 5, brush = 1, color = -1) else cleanPen.copyOf()
                java.nio.ByteBuffer.wrap(pen).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
                    putInt(12, Int.MIN_VALUE); putInt(20, -1); putInt(44, -1)
                }
                // The 216-byte header places this pen record at the reported offset 252.
                entries[part] = EmfFixture.withHeader(EmfFixture.logoWithPen(pen), 108,
                    "Synthetic pen metadata".padEnd(54, 'X'), terminate = false)
            }
            val input = zip(entries)
            val cleaned = ByteArrayOutputStream()
            val report = provider.cleanTemplate(input.inputStream(), cleaned, context())
            assertTrue(report.changes.isEmpty(), report.changes.joinToString { it.reason })
            assertArrayEquals(input, cleaned.toByteArray())
            val remaining = parts(cleaned.toByteArray())
            for (part in media + listOf("word/_rels/document.xml.rels", "word/_rels/header1.xml.rels",
                "word/_rels/footer1.xml.rels", "word/footnotes.xml")) {
                assertArrayEquals(entries.getValue(part), remaining.getValue(part), part)
            }
            val expected = standardPdf(zip(baseline), provider)
            sameRenderedPages(expected, standardPdf(input, provider))
            sameRenderedPages(expected, standardPdf(cleaned.toByteArray(), provider))
        }
    }

    @Test
    fun `actual pattern and bitmap pen failures identify the rejected logo and emit no partial PDF`() {
        val provider = provider()
        val baseline = source("a4")
        val media = parts(baseline).keys.filter { it.endsWith(".emf") }
        assertEquals(2, media.size)
        val cases = listOf(Triple(36, 2, "BrushStyle=2 (BS_HATCHED)"), Triple(16, 40, "cbBmi=40"),
            Triple(24, 4, "cbBits=4"), Triple(36, 1, "BS_NULL requires PS_NULL"))
        for (part in media) for ((offset, value, reason) in cases) {
            val entries = parts(baseline)
            val pen = EmfFixture.extendedPen()
            java.nio.ByteBuffer.wrap(pen).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(offset, value)
            entries[part] = EmfFixture.withHeader(EmfFixture.logoWithPen(pen), 108,
                "Synthetic pen metadata".padEnd(54, 'X'), terminate = false)
            val input = zip(entries)
            val error = assertThrows(NativeDocxReadException::class.java) { NativeDocxReader(context()) { _, _, _ -> "regular" }.read(input) }
            assertEquals(part, error.part)
            assertTrue(error.sourceContext.explanation.contains(reason), error.sourceContext.explanation)
            assertTrue(error.sourceContext.explanation.contains("record 95 at 252"))
            val output = ByteArrayOutputStream()
            assertThrows(GenerationException::class.java) {
                provider.generate(GenerationRequest(input.inputStream(), GenerationRequirements(FormatRequest(DocumentFormat.DOCX),
                    FormatRequest(DocumentFormat.PDF, mapOf("profile" to "standard")))), output, context())
            }
            assertEquals(0, output.size())
            val cleaned = ByteArrayOutputStream()
            val report = provider.cleanTemplate(input.inputStream(), cleaned, context())
            val removed = report.changes.single { it.action == TemplateCleanupAction.REMOVE_PART && it.part == part }
            assertTrue(removed.reason.contains(reason), removed.reason)
            assertTrue(removed.reason.contains("record 95 at 252"), removed.reason)
            val remaining = parts(cleaned.toByteArray())
            assertTrue(remaining.containsKey(media.single { it != part }))
            assertTrue(remaining.containsKey("word/footer1.xml"))
            assertTrue(remaining.containsKey("word/footnotes.xml"))
        }
    }

    @Test
    fun `unwrapped body art cannot cover reserved footnotes or publish a partial PDF`() {
        val entries = parts(source("a4"))
        entries["word/document.xml"] = entries.getValue("word/document.xml").decodeToString()
            .replace("<wp:posOffset>${120 * 12700}</wp:posOffset>", "<wp:posOffset>${760 * 12700}</wp:posOffset>").toByteArray()
        val output = ByteArrayOutputStream()
        val error = assertThrows(GenerationException::class.java) {
            provider().generate(GenerationRequest(zip(entries).inputStream(), GenerationRequirements(FormatRequest(DocumentFormat.DOCX),
                FormatRequest(DocumentFormat.PDF, mapOf("profile" to "standard")))), output, context())
        }
        assertTrue(error.diagnostics.any { it.code == DiagnosticCodes.UNSUPPORTED_INPUT })
        assertEquals(0, output.size())
        assertEquals(0L, Files.list(temporary).use { it.count() })
    }

    @Test
    fun `numbering marks preserve supported label highlights without coloring body text`() {
        for (color in listOf("none", "yellow")) {
            val entries = parts(resource("/own-engine-lists/source.docx"))
            entries["word/document.xml"] = entries.getValue("word/document.xml").decodeToString().replace("<w:numPr>",
                "<w:rPr><w:highlight w:val=\"$color\"/></w:rPr><w:numPr>").toByteArray()
            val model = NativeDocxReader(context()) { _, _, _ -> "regular" }.read(zip(entries))
            val labels = model.blocks.filterIsInstance<PdfParagraph>().mapNotNull { it.listLabel }
            assertTrue(labels.isNotEmpty())
            val yellow = PdfColor(255, 255, 0)
            val highlighted = labels.filter { it.style.background != null }
            assertEquals(if (color == "yellow") 74 else 0, highlighted.size)
            assertTrue(highlighted.all { it.style.background == yellow && it.highlightSuffix })
            assertFalse(model.blocks.filterIsInstance<PdfParagraph>().flatMap { it.runs }.filterIsInstance<PdfTextRun>()
                .any { it.style.background == yellow })
        }
    }

    @Test
    fun `footer text frame resolves repeated page fields without removing its surrounding story`() {
        val entries = parts(source("a4"))
        val frame = """<w:p><w:r><w:pict xmlns:v="urn:schemas-microsoft-com:vml"><v:rect id="footerBox" style="position:absolute;margin-left:300pt;margin-top:780pt;width:110pt;height:24pt;mso-position-horizontal-relative:page;mso-position-vertical-relative:page;v-text-anchor:top" filled="f" stroked="f"><v:textbox inset="0pt,0pt,0pt,0pt"><w:txbxContent><w:p><w:r><w:t xml:space="preserve">BOX PAGE </w:t></w:r><w:fldSimple w:instr="PAGE"><w:r><w:t>1</w:t></w:r></w:fldSimple></w:p></w:txbxContent></v:textbox></v:rect></w:pict></w:r></w:p>"""
        entries["word/footer1.xml"] = entries.getValue("word/footer1.xml").decodeToString().replace("</w:ftr>", frame + "</w:ftr>").toByteArray()
        val source = zip(entries)
        val provider = provider()
        val cleaned = ByteArrayOutputStream()
        val report = provider.cleanTemplate(source.inputStream(), cleaned, context())
        assertTrue(report.changes.isEmpty(), report.changes.joinToString { "${it.part} ${it.location} ${it.reason}" })
        val output = ByteArrayOutputStream()
        provider.generate(GenerationRequest(cleaned.toByteArray().inputStream(), GenerationRequirements(FormatRequest(DocumentFormat.DOCX),
            FormatRequest(DocumentFormat.PDF, mapOf("profile" to "standard")))), output, context())
        Loader.loadPDF(output.toByteArray()).use { pdf ->
            for (index in 0 until pdf.numberOfPages) {
                val text = PDFTextStripper().apply { startPage = index + 1; endPage = index + 1 }.getText(pdf)
                assertTrue(text.contains("BOX PAGE ${index + 1}"), text)
                assertTrue(text.contains("FOOTER logo retained"))
            }
        }
        val folder = Files.createDirectories(Path.of("build/word-floating-bands/frame"))
        Files.write(folder.resolve("source.docx"), source)
        Files.write(folder.resolve("actual.pdf"), output.toByteArray())
    }

    @Test
    fun `floating stories retain archival transparency policy and independent validation`() {
        val provider = provider()
        val source = source("a4")
        for (profile in listOf("pdfa-2b", "pdfa-3b")) {
            val output = ByteArrayOutputStream()
            provider.generate(GenerationRequest(source.inputStream(), GenerationRequirements(FormatRequest(DocumentFormat.DOCX),
                FormatRequest(DocumentFormat.PDF, mapOf("profile" to profile)))), output, context())
            Loader.loadPDF(output.toByteArray()).use { pdf -> assertTrue(PDFTextStripper().getText(pdf).contains("FOOTER logo retained")) }
        }
        val output = ByteArrayOutputStream()
        assertThrows(GenerationException::class.java) {
            provider.generate(GenerationRequest(source.inputStream(), GenerationRequirements(FormatRequest(DocumentFormat.DOCX),
                FormatRequest(DocumentFormat.PDF, mapOf("profile" to "pdfa-1b")))), output, context())
        }
        assertEquals(0, output.size())
    }

    @Test
    fun `passive template cleanup detaches only its reference and keeps literal markers and band relationships`() {
        val entries = parts(source("a4"))
        val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val packageRel = "http://schemas.openxmlformats.org/package/2006/relationships"
        val settings = entries["word/settings.xml"]?.decodeToString() ?: "<w:settings xmlns:w=\"$word\"/>"
        entries["word/settings.xml"] = settings.replace(Regex("/>\\s*$"), "></w:settings>").let { text ->
            val end = text.lastIndexOf("</w:settings>")
            text.substring(0, end) + "<w:attachedTemplate xmlns:r=\"$office\" r:id=\"template\"/>" + text.substring(end)
        }.toByteArray()
        if (!entries.getValue("[Content_Types].xml").decodeToString().contains("/word/settings.xml")) {
            entries["[Content_Types].xml"] = entries.getValue("[Content_Types].xml").decodeToString().replace("</Types>",
                "<Override PartName=\"/word/settings.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml\"/></Types>").toByteArray()
        }
        entries["word/_rels/settings.xml.rels"] = """<Relationships xmlns="$packageRel"><Relationship Id="template" Type="$office/attachedTemplate" TargetMode="External" Target="https://example.invalid/private-template.dotx"/></Relationships>""".toByteArray()
        if (!entries.getValue("word/_rels/document.xml.rels").decodeToString().contains("Target=\"settings.xml\"")) {
            entries["word/_rels/document.xml.rels"] = entries.getValue("word/_rels/document.xml.rels").decodeToString().replace("</Relationships>",
                "<Relationship Id=\"settings\" Type=\"$office/settings\" Target=\"settings.xml\"/></Relationships>").toByteArray()
        }
        entries["word/document.xml"] = entries.getValue("word/document.xml").decodeToString().replace("SIGNED INDENTS", "{customer.name}").toByteArray()
        val cleaned = ByteArrayOutputStream()
        val report = provider().cleanTemplate(zip(entries).inputStream(), cleaned, context())
        val result = parts(cleaned.toByteArray())
        assertFalse(result.getValue("word/settings.xml").decodeToString().contains("attachedTemplate"))
        assertTrue(result.getValue("word/document.xml").decodeToString().contains("{customer.name}"))
        for (name in listOf("word/footer1.xml", "word/header1.xml", "word/_rels/footer1.xml.rels", "word/footnotes.xml")) {
            assertArrayEquals(entries.getValue(name), result.getValue(name), name)
        }
        assertTrue(report.changes.any { it.part == "word/_rels/settings.xml.rels" })
        assertFalse(report.changes.any { it.part == "word/footer1.xml" })
    }

    @Test
    fun `relative sizing and wrapping do not silently broaden the image profile`() {
        for ((old, replacement) in listOf(
            "<wp14:pctWidth>0</wp14:pctWidth>" to "<wp14:pctWidth>100001</wp14:pctWidth>",
            "<wp14:pctHeight>0</wp14:pctHeight>" to "<wp14:pctHeight>-1</wp14:pctHeight>",
            "relativeFrom=\"margin\"><wp14:pctWidth>" to "relativeFrom=\"unknown\"><wp14:pctWidth>",
            "<wp:wrapNone/>" to "<wp:wrapSquare wrapText=\"largest\"/>")) {
            val entries = parts(source("a4"))
            entries["word/footer1.xml"] = entries.getValue("word/footer1.xml").decodeToString().replace(old, replacement).toByteArray()
            assertThrows(NativeDocxReadException::class.java) { NativeDocxReader(context()) { _, _, _ -> "regular" }.read(zip(entries)) }
        }
    }

    @Test
    fun `body picture respects both relative size limits and preserves its aspect ratio`() {
        val entries = parts(source("a4"))
        val body = entries.getValue("word/document.xml").decodeToString()
        val scaled = body.replace("<wp14:pctWidth>0", "<wp14:pctWidth>15000")
            .replace("<wp14:pctHeight>0", "<wp14:pctHeight>2500")
        assertNotEquals(body, scaled)
        entries["word/document.xml"] = scaled.toByteArray()

        val reader = NativeDocxReader(context()) { _, _, _ -> "regular" }
        val document = reader.read(zip(entries))
        val image = document.pageSequences.first().blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        val page = document.page
        val width = (page.width - page.margins.left - page.margins.right) * .15f
        val height = (page.height - page.margins.top - page.margins.bottom) * .025f
        assertEquals(minOf(width, height * 2), image.image.width, .01f)
        assertEquals(image.image.width / 2, image.image.height, .01f)

        entries["word/document.xml"] = scaled.replace("<wp:positionV relativeFrom=\"page\">",
            "<wp:positionV relativeFrom=\"paragraph\">").toByteArray()
        val error = assertThrows(NativeDocxReadException::class.java) {
            NativeDocxReader(context()) { _, _, _ -> "regular" }.read(zip(entries))
        }
        assertEquals("word/document.xml", error.part)
        assertEquals("Relative image sizing requires a page-fixed unwrapped picture with explicit offsets", error.message)
    }

    @Test
    fun `page anchored body backdrops retain only their visible area`() {
        for (paper in listOf("a4", "letter")) {
            val entries = parts(resource("/floating-drawings/image-body-behind/$paper/source.docx"))
            val part = "word/document.xml"
            val raw = entries.getValue(part).decodeToString()
            val offset = Regex("""(<[\w]+:positionV relativeFrom="page"><[\w]+:posOffset>)-?\d+""")
            assertEquals(1, offset.findAll(raw).count())
            val nominal = NativeDocxReader(context()) { _, _, _ -> "regular" }.read(zip(entries))
                .blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
            entries[part] = raw.replace(offset) { it.groupValues[1] + "-152400" }.toByteArray()

            val clipped = NativeDocxReader(context()) { _, _, _ -> "regular" }.read(zip(entries))
                .blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
            assertEquals(0f, clipped.top, .01f)
            assertEquals(nominal.left, clipped.left, .01f)
            assertEquals(nominal.image.width, clipped.image.width, .01f)
            assertEquals(nominal.image.height - 12f, clipped.image.height, .01f)
            assertEquals(nominal.drawingOrder, clipped.drawingOrder)

            entries[part] = raw.replace(offset) { it.groupValues[1] + "-520700" }.toByteArray()
            val unseen = assertThrows(NativeDocxReadException::class.java) {
                NativeDocxReader(context()) { _, _, _ -> "regular" }.read(zip(entries))
            }
            assertEquals("Anchored picture has no usable area inside the page", unseen.message)
            assertEquals(part, unseen.part)
        }
    }

    @Test
    fun `fixed band pictures retain Word page-top alignment and top-margin offsets`() {
        val entries = parts(source("a4"))
        val part = "word/header1.xml"
        val original = entries.getValue(part).decodeToString()
        val position = Regex("""<wp:positionV relativeFrom="page"><wp:posOffset>-?\d+</wp:posOffset></wp:positionV>""")
        val effect = Regex("""(<wp:effectExtent\b[^>]*\bt=")(-?\d+)""")
        assertEquals(1, position.findAll(original).count())
        val top = effect.find(original)?.groupValues?.get(2) ?: "0"
        fun image(reference: String, placement: String, behind: Boolean = true): PdfAnchoredImage {
            val drawing = """<wp:positionV relativeFrom="$reference">$placement</wp:positionV>"""
            entries[part] = original.replace(position, drawing).replace("""behindDoc="0"""",
                """behindDoc="${if (behind) 1 else 0}"""").toByteArray()
            return NativeDocxReader(context()) { _, _, _ -> "regular" }.read(zip(entries))
                .flow!!.header!!.blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        }
        fun samePicture(expected: PdfAnchoredImage, actual: PdfAnchoredImage) {
            assertEquals(expected.anchor, actual.anchor)
            assertEquals(expected.top, actual.top)
            assertEquals(expected.left, actual.left)
            assertEquals(expected.image.height, actual.image.height)
            assertEquals(expected.image.crop, actual.image.crop)
        }
        samePicture(image("page", "<wp:posOffset>$top</wp:posOffset>"), image("page", "<wp:align>top</wp:align>"))
        samePicture(image("page", "<wp:posOffset>-76200</wp:posOffset>"), image("topMargin", "<wp:posOffset>-76200</wp:posOffset>"))
        assertThrows(NativeDocxReadException::class.java) { image("page", "<wp:align>center</wp:align>") }
        assertThrows(NativeDocxReadException::class.java) { image("page", "<wp:align>top</wp:align>", behind = false) }
    }

    @Test
    fun `an unwrapped footer picture can use the body margin as its vertical origin`() {
        val entries = parts(source("a4"))
        val part = "word/footer1.xml"
        val footer = entries.getValue(part).decodeToString()
        val position = Regex("""<wp:positionV relativeFrom="page"><wp:posOffset>(-?\d+)</wp:posOffset></wp:positionV>""")
        val original = requireNotNull(position.find(footer))
        fun read() = NativeDocxReader(context()) { _, _, _ -> "regular" }.read(zip(entries)).pageSequences.first()
        fun picture(sequence: PdfPageSequence) = requireNotNull(sequence.flow?.footer).blocks
            .filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()

        val page = read()
        val reference = picture(page)
        val absoluteSource = zip(entries)
        val relative = original.groupValues[1].toLong() - kotlin.math.round(page.page.margins.top * 12700f).toLong()
        entries[part] = footer.replace(position,
            """<wp:positionV relativeFrom="margin"><wp:posOffset>$relative</wp:posOffset></wp:positionV>""").toByteArray()
        val actual = picture(read())
        assertEquals(reference.anchor, actual.anchor)
        assertEquals(reference.left, actual.left, .001f)
        assertEquals(reference.top, actual.top, .001f)
        assertEquals(reference.image.height, actual.image.height, .001f)
        val provider = provider()
        sameRenderedPages(standardPdf(absoluteSource, provider), standardPdf(zip(entries), provider))
    }

    @Test
    fun `only fixed square footer wrapping below both text areas is inert`() {
        val entries = parts(source("a4"))
        val part = "word/footer1.xml"
        val footer = entries.getValue(part).decodeToString()
        val source = NativeDocxReader(context()) { _, _, _ -> "regular" }.read(zip(entries)).pageSequences.first()
        val logo = requireNotNull(source.flow?.footer).blocks.filterIsInstance<PdfParagraph>()
            .flatMap { it.anchoredImages }.single()
        val body = "word/document.xml"
        val margins = Regex("""<w:pgMar\b[^>]*/>""")
        entries[body] = entries.getValue(body).decodeToString().replace(margins) {
            it.value.replace(Regex("""w:footer="[0-9]+""""), """w:footer="1200"""")
                .replace(Regex("""w:bottom="[0-9]+""""), """w:bottom="1600"""")
        }.toByteArray()
        val position = Regex("""<wp:positionV relativeFrom="page"><wp:posOffset>-?\d+</wp:posOffset></wp:positionV>""")
        fun input(top: Float, wrapped: Boolean, distance: Int = 0, effect: String = ""): ByteArray {
            val relative = kotlin.math.round((top - source.page.margins.top) * 12700).toLong()
            var xml = footer.replace(position,
                """<wp:positionV relativeFrom="margin"><wp:posOffset>$relative</wp:posOffset></wp:positionV>""")
            if (wrapped) xml = xml.replace("<wp:wrapNone/>", """<wp:wrapSquare wrapText="bothSides"/>""")
                .replace("<wp:anchor distT=\"0\"", "<wp:anchor distT=\"${distance * 12700}\"")
            if (effect.isNotEmpty()) xml = xml.replace(Regex("""<wp:effectExtent\b[^>]*/>"""), "")
                .replaceFirst("<wp:docPr", "<wp:effectExtent $effect/><wp:docPr")
            return zip(entries + (part to xml.toByteArray()))
        }

        val provider = provider()
        val below = source.page.height - maxOf(logo.image.height + 2f, 20f)
        assertTrue(below > source.page.height - 60f)
        sameRenderedPages(standardPdf(input(below, false), provider), standardPdf(input(below, true), provider))
        val withoutPicture = footer.replace(Regex("<w:drawing>.*?</w:drawing>", RegexOption.DOT_MATCHES_ALL), "")
        assertNotEquals(footer, withoutPicture)
        val absent = zip(entries + (part to withoutPicture.toByteArray()))
        sameRenderedPages(standardPdf(absent, provider), standardPdf(input(source.page.height + 10f, true), provider))
        assertTrue(logo.image.height > 8f)
        val nearEdge = source.page.height - 8f
        val cropped = input(nearEdge, true)
        sameRenderedPages(standardPdf(input(nearEdge, false), provider), standardPdf(cropped, provider))
        val croppedFooter = requireNotNull(NativeDocxReader(context()) { _, _, _ -> "regular" }.read(cropped).flow?.footer)
        val visible = croppedFooter.blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        assertEquals(nearEdge, visible.top, .001f)
        assertEquals(8f, visible.image.height, .001f)
        for (invalid in listOf(input(source.page.height - 66f, true), input(below, true, distance = 50))) {
            val failure = assertThrows(GenerationException::class.java) { standardPdf(invalid, provider) }
            assertTrue(failure.diagnostics.single().sourceContext?.explanation.orEmpty().contains("Wrapped floating images"))
        }
        fun footerEffect(value: String): PdfAnchoredImage {
            val footer = NativeDocxReader(context()) { _, _, _ -> "regular" }.read(input(below, true, effect = value), inspectImages = true)
                .pageSequences.first().flow?.footer
            return requireNotNull(footer).blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        }
        val noEffect = footerEffect("""l="0" t="0" r="0" b="0"""")
        val bottomRounding = footerEffect("""l="0" t="0" r="0" b="6350"""")
        assertEquals(noEffect.top, bottomRounding.top)
        assertEquals(noEffect.left, bottomRounding.left)
        assertEquals(.5f, bottomRounding.distances.bottom - noEffect.distances.bottom, .001f)
        for ((side, value) in listOf(
            "l" to """l="1" t="0" r="0" b="0"""",
            "t" to """l="0" t="1" r="0" b="0"""",
            "r" to """l="0" t="0" r="1" b="0"""",
            "b" to """l="0" t="0" r="0" b="6351"""",
        )) {
            val error = assertThrows(NativeDocxReadException::class.java) { footerEffect(value) }
            assertEquals("Unsupported anchored image effectExtent/@$side", error.message)
        }
    }

    @Test
    fun `a margin-relative body logo preserves only its supported square wrapping clearance`() {
        val entries = parts(source("a4"))
        val part = "word/document.xml"
        val document = entries.getValue(part).decodeToString()
        val anchor = Regex("""<wp:anchor\b[^>]*>.*?</wp:anchor>""", RegexOption.DOT_MATCHES_ALL).find(document)!!.value
        val square = anchor.replace("<wp:wrapNone/>", """<wp:wrapSquare wrapText="bothSides"/>""")
            .replace(Regex("""<wp14:sizeRel[HV]\b[^>]*>.*?</wp14:sizeRel[HV]>"""), "")
            .replace(Regex("""<wp:positionV relativeFrom="page"><wp:posOffset>-?\d+</wp:posOffset></wp:positionV>"""),
                """<wp:positionV relativeFrom="margin"><wp:posOffset>609600</wp:posOffset></wp:positionV>""")
            .replace(Regex("""<wp:effectExtent\b[^>]*/>"""), "")
        fun read(padding: String, edit: (String) -> String = { it }): Pair<PdfPage, PdfAnchoredImage> {
            val drawing = edit(square.replaceFirst("<wp:docPr", "<wp:effectExtent $padding/><wp:docPr"))
            val patched = document.replaceFirst(anchor, drawing)
            val native = NativeDocxReader(context()) { _, _, _ -> "regular" }.read(
                zip(entries + (part to patched.toByteArray())), inspectImages = true,
            )
            val picture = native.blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.first()
            return native.page to picture
        }
        val (page, logo) = read("""l="0" t="0" r="6350" b="6350"""")
        assertEquals(page.margins.top + 48f, logo.top, .001f)
        assertEquals(.5f, logo.distances.right, .001f)
        assertEquals(.5f, logo.distances.bottom, .001f)
        for ((side, padding) in listOf(
            "l" to """l="1" t="0" r="0" b="0"""",
            "t" to """l="0" t="1" r="0" b="0"""",
            "r" to """l="0" t="0" r="12701" b="0"""",
            "b" to """l="0" t="0" r="0" b="6351"""",
        )) {
            val error = assertThrows(NativeDocxReadException::class.java) { read(padding) }
            assertEquals("Unsupported anchored image effectExtent/@$side", error.message)
        }
        val error = assertThrows(NativeDocxReadException::class.java) {
            read("""l="0" t="0" r="0" b="0"""") { it.replace(">609600<", ">-1<") }
        }
        assertEquals("Margin-relative body picture requires a nonnegative offset", error.message)
    }

    @Test
    fun `page band clips a partly visible picture but rejects off-page body art and invisible band art`() {
        val entries = parts(source("a4"))
        val footer = entries.getValue("word/footer1.xml").decodeToString()
        val body = entries.getValue("word/document.xml").decodeToString()
        val original = "<wp:posOffset>5778500</wp:posOffset>"
        assertTrue(footer.contains(original))
        assertTrue(body.contains(original))
        fun footerPicture(entries: Map<String, ByteArray>): PdfAnchoredImage {
            val document = NativeDocxReader(context()) { _, _, _ -> "regular" }.read(zip(entries))
            val band = requireNotNull(document.pageSequences.first().flow?.footer)
            return band.blocks.filterIsInstance<PdfParagraph>().flatMap { it.anchoredImages }.single()
        }

        val nominal = footerPicture(entries)
        val partial = "<wp:posOffset>-127000</wp:posOffset>"
        entries["word/footer1.xml"] = footer.replace(original, partial).toByteArray()

        val image = footerPicture(entries)
        assertEquals(0f, image.left, .01f)
        assertEquals(nominal.image.width - 10f, image.image.width, .01f)
        assertEquals(nominal.image.height, image.image.height, .01f)

        entries["word/document.xml"] = body.replace(original, partial).toByteArray()
        val bodyError = assertThrows(NativeDocxReadException::class.java) {
            NativeDocxReader(context()) { _, _, _ -> "regular" }.read(zip(entries))
        }
        assertEquals("Anchored image exceeds the physical page width", bodyError.message)

        entries["word/document.xml"] = body.toByteArray()
        entries["word/footer1.xml"] = footer.replace(original, "<wp:posOffset>-1397000</wp:posOffset>").toByteArray()
        val footerError = assertThrows(NativeDocxReadException::class.java) {
            NativeDocxReader(context()) { _, _, _ -> "regular" }.read(zip(entries))
        }
        assertEquals("Anchored picture has no usable area inside the page", footerError.message)
    }

    @Test
    fun `cleanup preserves floating body and band logos paragraph marks and real notes through PDF generation`() {
        val provider = provider()
        for (kind in listOf("a4", "letter")) {
            val source = source(kind)
            val cleaned = ByteArrayOutputStream()
            val report = provider.cleanTemplate(source.inputStream(), cleaned, context())
            assertTrue(report.changes.isEmpty(), report.changes.joinToString { "${it.part} ${it.location} ${it.reason}" })
            assertArrayEquals(source, cleaned.toByteArray())
            val output = ByteArrayOutputStream()
            provider.generate(GenerationRequest(cleaned.toByteArray().inputStream(), GenerationRequirements(FormatRequest(DocumentFormat.DOCX),
                FormatRequest(DocumentFormat.PDF, mapOf("profile" to "standard"))), emptyMap<String, Any?>()), output, context())
            val folder = Files.createDirectories(Path.of("build/word-floating-bands/$kind"))
            Files.write(folder.resolve("source.docx"), source)
            Files.write(folder.resolve("actual.pdf"), output.toByteArray())
            Loader.loadPDF(output.toByteArray()).use { pdf ->
                val text = PDFTextStripper().getText(pdf)
                assertTrue(text.contains("Een korte toelichting bij de eerste verwijzing."))
                assertTrue(text.contains("END De laatste alinea"))
                assertTrue(pdf.numberOfPages >= 2)
                assertEquals(pdf.numberOfPages, Regex("HEADER logo retained").findAll(text).count())
                assertEquals(pdf.numberOfPages, Regex("FOOTER logo retained").findAll(text).count())
                for (index in 0 until pdf.numberOfPages) {
                    val image = PDFRenderer(pdf).renderImageWithDPI(index, 72f)
                    val x = if (kind == "letter") 612 - 140 else 595 - 140
                    assertEquals(java.awt.Color(16, 112, 176).rgb, image.getRGB(x + 50, 50), "header logo page ${index + 1}")
                    assertEquals(java.awt.Color(16, 112, 176).rgb, image.getRGB(x + 20, image.height - 40), "footer logo page ${index + 1}")
                }
            }
        }
    }

    @Test
    fun `unknown anchor children identify the actual child and cleanup retains footer text and notes`() {
        val entries = parts(source("a4"))
        entries["word/footer1.xml"] = entries.getValue("word/footer1.xml").decodeToString().replace("</wp:anchor>",
            "<wp:unknownEffect/></wp:anchor>").toByteArray()
        val error = assertThrows(NativeDocxReadException::class.java) { NativeDocxReader(context()) { _, _, _ -> "regular" }.read(zip(entries)) }
        assertEquals("word/footer1.xml", error.part)
        assertTrue(error.sourceContext.path!!.endsWith("unknownEffect[1]"))
        val cleaned = ByteArrayOutputStream()
        val report = provider().cleanTemplate(zip(entries).inputStream(), cleaned, context())
        assertFalse(report.changes.any { it.action == TemplateCleanupAction.REMOVE_PART && it.part == "word/footer1.xml" })
        assertTrue(parts(cleaned.toByteArray()).getValue("word/footer1.xml").decodeToString().contains("FOOTER logo retained"))
        assertTrue(parts(cleaned.toByteArray()).containsKey("word/footnotes.xml"))
    }

}
