package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.*
import dev.nuaforma.docx.DeploymentFonts
import dev.nuaforma.docx.OpenTypeFontNames
import dev.nuaforma.docx.pdf.internal.PdfFontMetadata
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path

/** Metadata-only SFNTs expose identity selection; renderable fonts are covered by the real provider suite. */
class NativeFontFamilyIdentityTest {
    @TempDir lateinit var temporary: Path

    private fun nameTable(family: String, typographic: String, style: String, postScript: String? = null): ByteArray {
        val values = listOf(1 to family, 2 to "Regular", 16 to typographic, 17 to style) +
            listOfNotNull(postScript?.let { 6 to it })
        val encoded = values.map { it.second.toByteArray(Charsets.UTF_16BE) }
        val strings = 6 + values.size * 12
        val bytes = ByteArray(strings + encoded.sumOf { it.size })
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        buffer.putShort(2, values.size.toShort()); buffer.putShort(4, strings.toShort())
        var offset = 0
        for ((index, value) in values.withIndex()) {
            val at = 6 + index * 12
            buffer.putShort(at, 3); buffer.putShort(at + 2, 1); buffer.putShort(at + 4, 1033)
            buffer.putShort(at + 6, value.first.toShort()); buffer.putShort(at + 8, encoded[index].size.toShort())
            buffer.putShort(at + 10, offset.toShort()); encoded[index].copyInto(bytes, strings + offset); offset += encoded[index].size
        }
        return bytes
    }

    private fun font(names: ByteArray): ByteArray {
        val bytes = ByteArray(144 + names.size)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        buffer.putInt(0, 0x00010000); buffer.putShort(4, 2)
        "OS/2".toByteArray().copyInto(bytes, 12); buffer.putInt(20, 44); buffer.putInt(24, 100)
        "name".toByteArray().copyInto(bytes, 28); buffer.putInt(36, 144); buffer.putInt(40, names.size)
        buffer.putShort(44, 4); buffer.putShort(52, 8)
        names.copyInto(bytes, 144)
        return bytes
    }

    @ParameterizedTest
    @ValueSource(strings = ["Light", "Display", "Condensed", "Black"])
    fun `deployment and PDF declarations agree on exact extended family identity`(variant: String) {
        val family = "Example $variant"
        val names = nameTable(family, "Example", variant)
        val bytes = font(names)
        val before = bytes.clone()
        val expected = setOf(family)
        assertEquals(expected, OpenTypeFontNames.families(names))
        assertEquals(expected, PdfFontMetadata.read(bytes).families)
        assertEquals("regular", PdfFontMetadata.read(bytes).face)
        assertDoesNotThrow { NativePdfFont(family, "regular", bytes) }
        assertThrows(IllegalArgumentException::class.java) { NativePdfFont("Example", "regular", bytes) }
        Files.write(temporary.resolve("variant.ttf"), bytes)
        val deployment = DeploymentFonts.load(emptyList(), temporary)
        assertEquals(expected, deployment.catalog.fonts.map { it.family }.toSet())
        assertEquals(listOf("regular"), deployment.catalog.fonts.map { it.face })
        assertArrayEquals(before, bytes)
    }

    @Test
    fun `mounted standard and display fonts coexist without false identity conflicts`() {
        Files.write(temporary.resolve("base.ttf"), font(nameTable("Example", "Example", "Regular")))
        Files.write(temporary.resolve("display.ttf"), font(nameTable("Example Display", "Example", "Display")))
        val deployment = DeploymentFonts.load(emptyList(), temporary)
        val events = mutableListOf<GenerationLogEvent>()
        deployment.reportFailures(GenerationLogging(LoggingMode.DEVELOPMENT, sink = GenerationLogSink { events += it }))
        assertTrue(events.none { it.code == "MOUNTED_FONT_REJECTED" }, events.map { it.code }.toString())
        assertEquals(setOf("Example" to "regular", "Example Display" to "regular"), deployment.catalog.fonts.map { it.family to it.face }.toSet())
        val sources = deployment.sourcesFor(setOf("Example", "Example Display"), emptySet())
        assertEquals(2, sources.size)
        val fonts = deployment.catalog.fonts.map { declaration ->
            val bytes = sources.getValue(requireNotNull(declaration.resource)).openStream().use { it.readBytes() }
            NativePdfFont(declaration.family, declaration.face, bytes)
        }
        assertEquals(2, NativePdfConfiguration(fonts).fonts.size)
    }

    @Test
    fun `an exact PostScript spelling selects the same registered font in PDF rendering`() {
        val support = NativeWordFeatureSupport(temporary)
        Loader.loadPDF(support.generate(template("Liberation Sans"), "standard")).use { direct ->
            Loader.loadPDF(support.generate(template("LiberationSans"), "standard")).use { alias ->
                assertEquals(1, alias.numberOfPages)
                assertImagesMatch(PDFRenderer(direct).renderImageWithDPI(0, 96f), PDFRenderer(alias).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
        val missing = assertThrows(GenerationException::class.java) {
            support.generate(template("Liberation Serif Unrelated"), "standard")
        }
        assertEquals(RejectionReason.USED_FONT_FACE_UNAVAILABLE, missing.diagnostics.single().rejectionReason)
    }

    @Test
    fun `a localized family can request synthetic bold from the registered regular font`() {
        val support = NativeWordFeatureSupport(temporary)
        val family = "Liberation Sans"
        val alias = "本地化字族"
        val names = nameTable(family, alias, "Regular", "LiberationSans")
        val bytes = support.bytes("/own-engine-fonts/LiberationSans-Regular.ttf")
        val tables = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val entry = (0 until tables.getShort(4).toInt()).map { 12 + it * 16 }
            .single { tables.getInt(it) == 0x6E616D65 }
        require(names.size <= tables.getInt(entry + 12))
        names.copyInto(bytes, tables.getInt(entry + 8))
        tables.putInt(entry + 12, names.size)
        val configured = NativeWordFeatureSupport(temporary, listOf(NativePdfFont(family, "regular", bytes)))

        Loader.loadPDF(configured.generate(template(family), "standard")).use { direct ->
            Loader.loadPDF(configured.generate(template(alias), "standard")).use { localized ->
                assertImagesMatch(PDFRenderer(direct).renderImageWithDPI(0, 96f), PDFRenderer(localized).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
    }

    @Test
    fun `an explicit full name resolves only the requested bold face`() {
        val support = NativeWordFeatureSupport(temporary)
        val name = "Liberation Sans Bold"
        val source = PdfFixture.unzip(template("Liberation Sans")).mapValues { (part, bytes) ->
            if (part == "word/document.xml") bytes.decodeToString().replace("<w:b/>",
                """<w:rFonts w:ascii="$name" w:hAnsi="$name"/><w:b/>""").toByteArray() else bytes
        }
        Loader.loadPDF(support.generate(template("Liberation Sans"), "standard")).use { direct ->
            Loader.loadPDF(support.generate(PdfFixture.zip(source), "standard")).use { alias ->
                assertEquals(1, alias.numberOfPages)
                assertImagesMatch(PDFRenderer(direct).renderImageWithDPI(0, 96f), PDFRenderer(alias).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
        val wrongFace = source.mapValues { (part, bytes) ->
            if (part == "word/document.xml") bytes.decodeToString().replace("<w:b/>", "<w:i/>").toByteArray() else bytes
        }
        val missing = assertThrows(GenerationException::class.java) {
            support.generate(PdfFixture.zip(wrongFace), "standard")
        }
        assertEquals(RejectionReason.USED_FONT_FACE_UNAVAILABLE, missing.diagnostics.single().rejectionReason)
    }

    @Test
    fun `explicit Word alternate selection uses available faces and reports the chosen family in development`() {
        val support = NativeWordFeatureSupport(temporary)
        val events = mutableListOf<GenerationLogEvent>()
        val requested = "Synthetic Missing Family"
        val source = template(requested, "Liberation Sans")
        fun output(input: ByteArray, enabled: Any?, mode: LoggingMode = LoggingMode.DEVELOPMENT): ByteArray {
            val destination = java.io.ByteArrayOutputStream()
            val logging = GenerationLogging(mode, sink = GenerationLogSink { events += it })
            val options = mapOf("profile" to "standard", "wordFontAlternates" to enabled)
            support.provider.generate(GenerationRequest(input.inputStream(), GenerationRequirements(
                FormatRequest(DocumentFormat.DOCX), FormatRequest(DocumentFormat.PDF, options))), destination, GenerationContext(logging))
            return destination.toByteArray()
        }

        assertEquals(RejectionReason.USED_FONT_FACE_UNAVAILABLE,
            assertThrows(GenerationException::class.java) { output(source, false) }.diagnostics.single().rejectionReason)
        assertEquals(RejectionReason.USED_FONT_FACE_UNAVAILABLE,
            assertThrows(GenerationException::class.java) { support.generate(source, "standard") }.diagnostics.single().rejectionReason)
        assertThrows(GenerationException::class.java) { output(source, "true") }
        Loader.loadPDF(output(source, true)).use { chosen ->
            Loader.loadPDF(support.generate(template("Liberation Sans"), "standard")).use { direct ->
                assertImagesMatch(PDFRenderer(direct).renderImageWithDPI(0, 96f), PDFRenderer(chosen).renderImageWithDPI(0, 96f)) {
                    pixelTolerance = 0.0
                    allowedDifferentPixelsPercent = 0.0
                    threshold = 1
                }
            }
        }
        assertTrue(events.any { it.code == "NATIVE_PDF_DECLARED_FONT_ALTERNATE" &&
            it.text.contains(requested) && it.text.contains("Liberation Sans") && it.text.contains("bold") })
        events.clear()
        output(source, true, LoggingMode.PRODUCTION)
        assertTrue(events.any { it.code == "NATIVE_PDF_DECLARED_FONT_ALTERNATE_USED" })
        assertTrue(events.none { it.text.contains(requested) || it.text.contains("Liberation Sans") })
        events.clear()
        output(template("Liberation Sans", "Unregistered Alternate"), true)
        assertTrue(events.none { it.code == "NATIVE_PDF_DECLARED_FONT_ALTERNATE_USED" })
        assertEquals(RejectionReason.USED_FONT_FACE_UNAVAILABLE,
            assertThrows(GenerationException::class.java) { output(template(requested, "Unregistered Alternate"), true) }
                .diagnostics.single().rejectionReason)
    }

    private fun template(name: String, alternate: String? = null): ByteArray {
        val parts = PdfFixture.parts()
        val styles = "word/styles.xml"
        val document = "word/document.xml"
        parts[styles] = parts.getValue(styles).decodeToString().replace("DejaVu Sans", name).toByteArray()
        parts[document] = parts.getValue(document).decodeToString().replace("Hello {name}", "Font identity proof").toByteArray()
        if (alternate != null) {
            val type = """<Override PartName="/word/fontTable.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.fontTable+xml"/>"""
            val link = """<Relationship Id="fonts" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/fontTable" Target="fontTable.xml"/>"""
            val types = "[Content_Types].xml"
            val relations = "word/_rels/document.xml.rels"
            parts[types] = parts.getValue(types).decodeToString().replace("</Types>", "$type</Types>").toByteArray()
            parts[relations] = parts.getValue(relations).decodeToString().replace("</Relationships>", "$link</Relationships>").toByteArray()
            parts["word/fontTable.xml"] = """<w:fonts xmlns:w="${PdfFixture.W}"><w:font w:name="$name">
                <w:altName w:val="$alternate"/></w:font></w:fonts>""".toByteArray()
        }
        return PdfFixture.zip(parts)
    }
}
