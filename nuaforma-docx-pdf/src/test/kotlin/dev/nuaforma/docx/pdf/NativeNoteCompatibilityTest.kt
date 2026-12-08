package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.*
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import dev.nuaforma.pdf.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

class NativeNoteCompatibilityTest {
    @TempDir lateinit var temporary: Path
    private val word = PdfFixture.W
    private val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private val symbols = listOf("*", "\u2020", "\u2021", "\u00a7")

    private fun source(letter: Boolean, automatic: Boolean): ByteArray {
        val parts = PdfFixture.parts()
        parts["word/styles.xml"] = """<w:styles xmlns:w="$word"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"/><w:sz w:val="22"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:before="0" w:after="0" w:line="320" w:lineRule="exact"/></w:pPr></w:pPrDefault></w:docDefaults><w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/><w:next w:val="NoteText"/></w:style><w:style w:type="paragraph" w:styleId="Heading"><w:name w:val="Heading"/><w:next w:val="Normal"/><w:rPr><w:b/><w:sz w:val="32"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="NoteText"><w:name w:val="Note Text"/><w:basedOn w:val="Normal"/><w:next w:val="Heading"/><w:pPr><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="exact"/><w:widowControl w:val="0"/></w:pPr><w:rPr><w:sz w:val="18"/></w:rPr></w:style><w:style w:type="character" w:styleId="Reference"><w:name w:val="Reference"/><w:rPr><w:vertAlign w:val="superscript"/></w:rPr></w:style></w:styles>""".toByteArray()
        val body = (1..12).joinToString("") { id ->
            val title = if (id == 1 || id == 7) """<w:p><w:pPr><w:pStyle w:val="Heading"/><w:spacing w:line="560" w:lineRule="exact"/>${if (id == 7) "<w:pageBreakBefore/>" else ""}</w:pPr><w:r><w:t>Chicago notes ${if (id == 1) "one" else "two"}</w:t></w:r></w:p>""" else ""
            title + """<w:p><w:r><w:t>CALL${id.toString().padStart(2, '0')}</w:t></w:r><w:r><w:rPr><w:rStyle w:val="Reference"/></w:rPr><w:footnoteReference w:id="$id"/></w:r><w:r><w:t xml:space="preserve"> body retained.</w:t></w:r></w:p>"""
        }
        parts["word/document.xml"] = """<w:document xmlns:w="$word"><w:body>$body<w:sectPr><w:footnotePr><w:numFmt w:val="chicago"/><w:numRestart w:val="continuous"/></w:footnotePr><w:pgSz w:w="${if (letter) 12240 else 11906}" w:h="${if (letter) 15840 else 16838}"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr></w:body></w:document>""".toByteArray()
        val separators = listOf("separator" to -1, "continuationSeparator" to 0).joinToString("") { (type, id) ->
            """<w:footnote w:type="$type" w:id="$id"><w:p><w:pPr><w:spacing w:after="0" w:line="240" w:lineRule="${if (automatic) "auto" else "exact"}"/></w:pPr><w:r><w:$type/></w:r></w:p></w:footnote>"""
        }
        val notes = (1..12).joinToString("") { id ->
            """<w:footnote w:id="$id"><w:p><w:pPr><w:pStyle w:val="NoteText"/></w:pPr><w:r><w:rPr><w:rStyle w:val="Reference"/></w:rPr><w:footnoteRef/></w:r><w:r><w:t xml:space="preserve"> NOTE${id.toString().padStart(2, '0')} preserved.</w:t></w:r></w:p></w:footnote>"""
        }
        parts["word/footnotes.xml"] = """<w:footnotes xmlns:w="$word">$separators$notes</w:footnotes>""".toByteArray()
        parts["word/settings.xml"] = """<w:settings xmlns:w="$word"><w:stylePaneSortMethod w:val="0000"/></w:settings>""".toByteArray()
        parts["word/_rels/document.xml.rels"] = parts.getValue("word/_rels/document.xml.rels").decodeToString().replace("</Relationships>", """<Relationship Id="notes" Type="$office/footnotes" Target="footnotes.xml"/><Relationship Id="settings" Type="$office/settings" Target="settings.xml"/></Relationships>""").toByteArray()
        parts["[Content_Types].xml"] = parts.getValue("[Content_Types].xml").decodeToString().replace("</Types>", """<Override PartName="/word/footnotes.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footnotes+xml"/><Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/></Types>""").toByteArray()
        return PdfFixture.zip(parts)
    }

    private fun provider(): DocxPdfProvider {
        val fonts = listOf("regular" to "Regular", "bold" to "Bold", "italic" to "Italic").map { (face, file) -> NativePdfFont("Liberation Sans", face,
            requireNotNull(javaClass.getResourceAsStream("/own-engine-fonts/LiberationSans-$file.ttf")).use { it.readBytes() }) }
        val validator = PdfProcessValidator(Path.of(System.getProperty("nuaforma.pdf.validation.java")),
            Files.list(Path.of(System.getProperty("nuaforma.pdf.validation"))).use { paths -> paths.filter { it.toString().endsWith(".jar") }.sorted().toList() }, temporary)
        return DocxPdfProvider(NativePdfConfiguration(fonts, validator))
    }

    private fun pdf(provider: DocxPdfProvider, input: ByteArray, profile: String) = ByteArrayOutputStream().also { output ->
        try {
            provider.generate(GenerationRequest(input.inputStream(), GenerationRequirements(FormatRequest(DocumentFormat.DOCX),
                FormatRequest(DocumentFormat.PDF, mapOf("profile" to profile)))), output, GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT)))
        } catch (error: GenerationException) {
            throw AssertionError("$profile: ${error.diagnostics}", error)
        }
    }.toByteArray()

    @Test
    fun `Chicago numbering and existing paragraph styles survive cleanup and all four PDF profiles on A4 and Letter`() {
        val provider = provider()
        val directory = Files.createDirectories(Path.of("build/230-note-compatibility"))
        for (letter in listOf(false, true)) {
            val size = if (letter) "letter" else "a4"
            val input = source(letter, true)
            Files.write(directory.resolve("$size.docx"), input)
            val model = NativeDocxReader(GenerationContext()) { _, bold, _ -> if (bold) "bold" else "regular" }.read(input)
            assertEquals((0..11).map { symbols[it % 4].repeat(it / 4 + 1) }, model.notes.map { it.number.text })
            val paragraphs = model.blocks.filterIsInstance<PdfParagraph>()
            assertEquals("bold", (paragraphs.first().runs.single() as PdfTextRun).style.fontId)
            assertTrue(paragraphs.filter { it.runs.first() is PdfTextRun && (it.runs.first() as PdfTextRun).text.startsWith("CALL") }
                .all { (it.runs.first() as PdfTextRun).style.size == 11f })
            val clean = ByteArrayOutputStream()
            assertTrue(provider.cleanTemplate(input.inputStream(), clean, GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT))).changes.isEmpty())
            assertArrayEquals(input, clean.toByteArray())
            Loader.loadPDF(pdf(provider, source(letter, false), "standard")).use { reference ->
                for (profile in listOf("standard", "pdfa-1b", "pdfa-2b", "pdfa-3b")) {
                    val bytes = pdf(provider, input, profile)
                    Files.write(directory.resolve("$size-$profile.pdf"), bytes)
                    Loader.loadPDF(bytes).use { document ->
                        assertEquals(2, document.numberOfPages)
                        assertEquals(if (letter) 612f else 595.3f, document.getPage(0).mediaBox.width, .1f)
                        val text = PDFTextStripper().getText(document)
                        for (id in 1..12) assertEquals(1, Regex("NOTE${id.toString().padStart(2, '0')}(?![0-9])").findAll(text).count())
                        assertTrue(text.contains("\u2020\u2020\u2020") && text.contains("\u2021\u2021\u2021") && text.contains("\u00a7\u00a7\u00a7"))
                        assertTrue(document.documentCatalog.names.dests.names.keys.containsAll((1..12).flatMap { listOf("source-footnote$it", "source-footnote$it-call") }))
                        assertTrue(document.pages.sumOf { it.annotations.size } >= 24)
                        for (page in 0..1) {
                            val raster = PDFRenderer(document).renderImageWithDPI(page, 96f)
                            assertImagesMatch(PDFRenderer(reference).renderImageWithDPI(page, 96f), raster) {
                                pixelTolerance = 0.0; allowedDifferentPixelsPercent = 0.0; threshold = 1
                            }
                            if (profile == "standard") ImageIO.write(raster, "png", directory.resolve("$size-${page + 1}.png").toFile())
                        }
                    }
                }
            }
        }
        assertEquals(0L, Files.list(temporary).use { it.count() })
    }

    @Test
    fun `short footnotes preserve their labels with automatic hyphenation enabled`() {
        val provider = provider()
        fun sourceWithHyphenation(long: Boolean, manual: Boolean = false, enabled: Boolean = true): ByteArray {
            val parts = PdfFixture.unzip(source(letter = false, automatic = true)).toMutableMap()
            val settings = "word/settings.xml"
            val body = "word/document.xml"
            val footnotes = "word/footnotes.xml"
            val suppress = "<w:suppressAutoHyphens/>"
            parts[settings] = parts.getValue(settings).decodeToString()
                .replace("</w:settings>", if (enabled) "<w:autoHyphenation/></w:settings>" else "</w:settings>").toByteArray()
            parts[body] = parts.getValue(body).decodeToString()
                .replace("</w:pPr>", "$suppress</w:pPr>")
                .replace("<w:p><w:r>", "<w:p><w:pPr>$suppress</w:pPr><w:r>").toByteArray()
            val first = if (long) "analysis ".repeat(80).trimEnd() else "NOTE01 preserved."
            val note = if (manual) "$first</w:t><w:br/><w:t>Second saved line." else first
            parts[footnotes] = parts.getValue(footnotes).decodeToString().replace("NOTE01 preserved.", note).toByteArray()
            return PdfFixture.zip(parts)
        }
        Loader.loadPDF(pdf(provider, source(false, true), "standard")).use { expected ->
            Loader.loadPDF(pdf(provider, sourceWithHyphenation(false), "standard")).use { actual ->
                assertEquals(expected.numberOfPages, actual.numberOfPages)
                assertEquals(PDFTextStripper().getText(expected), PDFTextStripper().getText(actual))
                for (page in 0 until actual.numberOfPages) assertImagesMatch(
                    PDFRenderer(expected).renderImageWithDPI(page, 96f), PDFRenderer(actual).renderImageWithDPI(page, 96f),
                ) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
        Loader.loadPDF(pdf(provider, sourceWithHyphenation(false, manual = true, enabled = false), "standard")).use { expected ->
            Loader.loadPDF(pdf(provider, sourceWithHyphenation(false, manual = true), "standard")).use { actual ->
                assertEquals(PDFTextStripper().getText(expected), PDFTextStripper().getText(actual))
                assertImagesMatch(PDFRenderer(expected).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
        for (manual in listOf(false, true)) {
            val failure = assertThrows(AssertionError::class.java) {
                pdf(provider, sourceWithHyphenation(true, manual = manual), "standard")
            }.cause as GenerationException
            val expected = if (manual) "wrapping between its explicit line breaks" else "must fit on one line"
            assertTrue(failure.diagnostics.single().sourceContext?.explanation.orEmpty().contains(expected)) {
                failure.diagnostics.joinToString { it.sourceContext?.explanation ?: it.message }
            }
        }
    }

    @Test
    fun `section note restart keeps numbering across physical pages in one section`() {
        val provider = provider()
        val directory = Files.createDirectories(Path.of("build/231-section-note-restarts"))
        for (letter in listOf(false, true)) {
            val size = if (letter) "letter" else "a4"
            val parts = PdfFixture.unzip(source(letter, true)).toMutableMap()
            parts["word/document.xml"] = parts.getValue("word/document.xml").decodeToString()
                .replace("w:val=\"continuous\"", "w:val=\"eachSect\"").toByteArray()
            val input = PdfFixture.zip(parts)
            Files.write(directory.resolve("$size.docx"), input)
            val clean = ByteArrayOutputStream()
            assertTrue(provider.cleanTemplate(input.inputStream(), clean,
                GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT))).changes.isEmpty())
            assertArrayEquals(input, clean.toByteArray())
            Loader.loadPDF(pdf(provider, source(letter, true), "standard")).use { reference ->
                for (profile in listOf("standard", "pdfa-1b", "pdfa-2b", "pdfa-3b")) {
                    val bytes = pdf(provider, input, profile)
                    Files.write(directory.resolve("$size-$profile.pdf"), bytes)
                    Loader.loadPDF(bytes).use { document ->
                        assertEquals(2, document.numberOfPages)
                        assertEquals(PDFTextStripper().getText(reference), PDFTextStripper().getText(document))
                        for (page in 0..1) assertImagesMatch(PDFRenderer(reference).renderImageWithDPI(page, 96f),
                            PDFRenderer(document).renderImageWithDPI(page, 96f)) {
                            pixelTolerance = 0.0; allowedDifferentPixelsPercent = 0.0; threshold = 1
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `continuous footnotes follow their section and preserve destinations and numbering`() {
        val provider = provider()
        for (letter in listOf(false, true)) {
            val parts = PdfFixture.unzip(source(letter, true)).toMutableMap()
            val width = if (letter) 12240 else 11906
            val height = if (letter) 15840 else 16838
            fun section(w: Int, h: Int, landscape: Boolean) =
                """<w:sectPr><w:pgSz w:w="$w" w:h="$h"${if (landscape) " w:orient=\"landscape\"" else ""}/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr>"""
            for ((first, second) in listOf(true to true, true to false, false to true)) {
                fun paragraph(text: String, note: Int?) = """<w:p><w:r><w:t>$text</w:t></w:r>${note?.let {
                    """<w:r><w:rPr><w:rStyle w:val="Reference"/></w:rPr><w:footnoteReference w:id="$it"/></w:r>"""
                } ?: ""}</w:p>"""
                val boundary = """<w:p><w:pPr>${section(width, height, false)}</w:pPr></w:p>"""
                val body = paragraph("FIRST_BODY", 1.takeIf { first }) + boundary +
                    paragraph("SECOND_BODY", 2.takeIf { second }) + section(height, width, true)
                parts["word/document.xml"] = """<w:document xmlns:w="$word"><w:body>$body</w:body></w:document>""".toByteArray()
                val input = PdfFixture.zip(parts)
                val profiles = if (first && second) listOf("standard", "pdfa-3b") else listOf("standard")
                for (profile in profiles) Loader.loadPDF(pdf(provider, input, profile)).use { document ->
                    assertEquals(2, document.numberOfPages)
                    val names = document.documentCatalog.names?.dests?.names.orEmpty()
                    for ((index, exists) in listOf(first, second).withIndex()) {
                        val page = document.getPage(index)
                        assertEquals((if (index == 0) width else height) / 20f, page.mediaBox.width, .1f)
                        assertEquals((if (index == 0) height else width) / 20f, page.mediaBox.height, .1f)
                        val text = PDFTextStripper().apply { startPage = index + 1; endPage = index + 1 }.getText(document)
                        assertTrue(text.contains(if (index == 0) "FIRST_BODY" else "SECOND_BODY"))
                        assertEquals(exists, text.contains("NOTE0${index + 1}"))
                        assertFalse(text.contains("NOTE0${2 - index}"))
                        assertEquals(if (exists) 2 else 0, page.annotations.size)
                        for (suffix in listOf("", "-call")) {
                            val destination = names["source-footnote${index + 1}$suffix"]
                            if (exists) assertSame(page.cosObject, destination?.page?.cosObject)
                            else assertNull(destination)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `a section restart preserves the only owning footnote in either section`() {
        val parts = PdfFixture.unzip(source(letter = false, automatic = true)).toMutableMap()
        val sectionGeometry = """<w:pgSz w:w="11906" w:h="16838"/>
            <w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/>"""
        val restart = """<w:footnotePr><w:numRestart w:val="eachSect"/></w:footnotePr>"""
        fun section(policy: String = "") = "<w:sectPr>$policy$sectionGeometry</w:sectPr>"
        val call = """<w:r><w:rPr><w:rStyle w:val="Reference"/></w:rPr><w:footnoteReference w:id="1"/></w:r>"""
        for (beforeBoundary in listOf(true, false)) {
            val first = "<w:p><w:r><w:t>FIRST</w:t></w:r>" + call.takeIf { beforeBoundary }.orEmpty() + "</w:p>"
            val second = "<w:p><w:r><w:t>SECOND</w:t></w:r>" + call.takeUnless { beforeBoundary }.orEmpty() + "</w:p>"
            val content = first + "<w:p><w:pPr>${section()}</w:pPr></w:p>" + second + section(restart)
            parts["word/document.xml"] = """<w:document xmlns:w="$word"><w:body>$content</w:body></w:document>""".toByteArray()
            val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
            assertEquals(2, model.pageSequences.size)
            assertEquals("1", model.notes.single().number.text)
        }
    }

    @Test
    fun `section controls footnote restarts while preserving note identity`() {
        val provider = provider()
        val parts = PdfFixture.unzip(source(letter = false, automatic = true)).toMutableMap()
        val settings = parts.getValue("word/settings.xml").decodeToString()
        fun policy(restart: String) = """<w:footnotePr><w:numRestart w:val="$restart"/></w:footnotePr>"""
        fun section(restart: String?) = "<w:sectPr>" + restart?.let(::policy).orEmpty() +
            """<w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr>"""
        fun paragraph(id: Int) = """<w:p><w:r><w:t>PARAGRAPH$id</w:t></w:r><w:r><w:rPr><w:rStyle w:val="Reference"/></w:rPr><w:footnoteReference w:id="$id"/></w:r></w:p>"""
        for ((global, local, expected) in listOf(
            Triple("continuous", null, listOf("1", "2", "3")),
            Triple("eachSect", null, listOf("1", "2", "3")),
            Triple("continuous", "eachSect", listOf("1", "2", "1")),
            Triple("eachSect", "eachSect", listOf("1", "2", "1")),
            Triple("eachSect", "continuous", listOf("1", "2", "3")),
        )) {
            val body = paragraph(1) + paragraph(2) + "<w:p><w:pPr>${section(null)}</w:pPr></w:p>" + paragraph(3) + section(local)
            parts["word/document.xml"] = """<w:document xmlns:w="$word"><w:body>$body</w:body></w:document>""".toByteArray()
            parts["word/settings.xml"] = settings.replace("</w:settings>", "${policy(global)}</w:settings>").toByteArray()
            val input = PdfFixture.zip(parts)
            val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(input)
            assertEquals(expected, model.notes.map { it.number.text })
            Loader.loadPDF(pdf(provider, input, "pdfa-3b")).use { document ->
                assertEquals(2, document.numberOfPages)
                val destinations = document.documentCatalog.names?.dests?.names.orEmpty()
                for (id in 1..3) {
                    val page = document.getPage(if (id == 3) 1 else 0)
                    assertSame(page.cosObject, destinations["source-footnote$id"]?.page?.cosObject)
                    assertSame(page.cosObject, destinations["source-footnote$id-call"]?.page?.cosObject)
                }
            }
        }
    }

    @Test
    fun `each-page restarts and differing section formats remain explicit source failures`() {
        val original = PdfFixture.unzip(source(false, true)).toMutableMap()
        val xml = original.getValue("word/document.xml").decodeToString()
        val settings = original.getValue("word/settings.xml").decodeToString()
        val section = """<w:sectPr><w:type w:val="nextPage"/><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr>"""
        val sectionLocal = xml.replaceFirst("</w:pPr>", "$section</w:pPr>")
        val global = sectionLocal.replace(Regex("<w:footnotePr>.*?</w:footnotePr>"), "")
        val restarting = settings.replace("</w:settings>", """<w:footnotePr><w:numRestart w:val="eachPage"/></w:footnotePr></w:settings>""")
        val cases = listOf(
            Triple(xml.replace("continuous", "eachPage"), settings, "restarts"),
            Triple(sectionLocal, settings, "document-wide footnote policy"),
            Triple(global, restarting, "restarts"),
            Triple(global.replace("<w:sectPr><w:pgSz", """<w:sectPr><w:footnotePr><w:numRestart w:val="eachPage"/></w:footnotePr><w:pgSz"""),
                settings, "restarts"),
        )
        for ((document, policy, message) in cases) {
            original["word/document.xml"] = document.toByteArray()
            original["word/settings.xml"] = policy.toByteArray()
            val failure = assertThrows(IllegalArgumentException::class.java) {
                NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(original))
            }
            assertTrue(failure.message!!.contains(message), failure.message)
        }
    }

    @Test
    fun `leading hard breaks keep ordinary and grouped paragraphs on the destination page with footnotes`() {
        val provider = provider()
        val parts = PdfFixture.unzip(source(letter = false, automatic = true)).toMutableMap()
        fun call(text: String, note: Int) = """<w:p><w:r><w:t>$text</w:t></w:r><w:r><w:rPr><w:rStyle w:val="Reference"/></w:rPr><w:footnoteReference w:id="$note"/></w:r></w:p>"""
        for (properties in listOf("<w:keepNext/>", "<w:keepLines/>", "", """<w:spacing w:line="280" w:lineRule="exact"/>""")) {
            fun render(inline: Boolean): ByteArray {
                val before = if (inline) "" else "<w:pageBreakBefore/>"
                val breakRun = if (inline) """<w:r><w:br w:type="page"/></w:r>""" else ""
                val second = if (properties == "<w:keepLines/>") "<w:r><w:br/><w:t>SECOND_KEPT_LINE</w:t></w:r>" else ""
                val heading = "<w:p><w:pPr>$properties$before</w:pPr>$breakRun<w:r><w:t>KEPT_HEADING</w:t></w:r>$second</w:p>"
                val section = """<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr>"""
                val body = call("FIRST", 1) + heading + call("SECOND", 2) + section
                parts["word/document.xml"] = """<w:document xmlns:w="$word"><w:body>$body</w:body></w:document>""".toByteArray()
                return pdf(provider, PdfFixture.zip(parts), "pdfa-3b")
            }
            Loader.loadPDF(render(false)).use { reference ->
                Loader.loadPDF(render(true)).use { inline ->
                    assertEquals(2, inline.numberOfPages)
                    for (page in 0..1) {
                        assertImagesMatch(PDFRenderer(reference).renderImageWithDPI(page, 96f),
                            PDFRenderer(inline).renderImageWithDPI(page, 96f)) {
                            pixelTolerance = 0.0
                            allowedDifferentPixelsPercent = 0.0
                            threshold = 1
                        }
                        val contents = PDFTextStripper().apply { startPage = page + 1; endPage = page + 1 }.getText(inline)
                        assertEquals(page == 1, contents.contains("KEPT_HEADING"))
                        assertTrue(contents.contains("NOTE0${page + 1}"))
                        assertFalse(contents.contains("NOTE0${2 - page}"))
                    }
                }
            }
        }
    }

    @Test
    fun `continued Chicago footnotes retain every line once and preserve page ownership`() {
        val parts = PdfFixture.unzip(requireNotNull(javaClass.getResourceAsStream("/own-engine-notes/split-note/source.docx")).use { it.readBytes() }).toMutableMap()
        parts["word/document.xml"] = parts.getValue("word/document.xml").decodeToString().replace("w:val=\"decimal\"", "w:val=\"chicago\"").toByteArray()
        parts["word/footnotes.xml"] = parts.getValue("word/footnotes.xml").decodeToString().replace("w:before=\"0\" w:after=\"0\" w:line=\"240\" w:lineRule=\"exact\"", "w:after=\"0\" w:line=\"240\" w:lineRule=\"auto\"").toByteArray()
        Loader.loadPDF(pdf(provider(), PdfFixture.zip(parts), "standard")).use { document ->
            assertEquals(2, document.numberOfPages)
            val text = PDFTextStripper().getText(document)
            for (id in 1..38) assertEquals(1, Regex("N2\\.${id.toString().padStart(2, '0')}(?![0-9])").findAll(text).count())
            assertTrue(text.contains("\u2020"))
        }
    }

}
