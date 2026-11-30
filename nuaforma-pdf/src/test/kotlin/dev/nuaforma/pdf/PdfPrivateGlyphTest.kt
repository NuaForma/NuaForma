package dev.nuaforma.pdf

import org.apache.fontbox.ttf.TTFParser
import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.RandomAccessReadBuffer
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PdfPrivateGlyphTest {
    private val privateText = "\uF003\uF004\uF00C\uF00D"
    private val aliases = "\u2709\u2665\u2713\u00D7"

    private fun resource(name: String) = requireNotNull(javaClass.getResourceAsStream("/fonts/$name")).use { it.readBytes() }

    private fun missingPrivateGlyph(): String = TTFParser().parse(RandomAccessReadBuffer(resource("FontAwesomeFree-Solid.ttf"))).use { font ->
        val lookup = font.unicodeCmapLookup
        (0xE000..0xF8FF).first { lookup.getGlyphId(it) == 0 }.toChar().toString()
    }

    private fun fonts(embedding: PdfFontEmbedding = PdfFontEmbedding.SUBSET) = listOf(
        PdfFont("symbols", resource("FontAwesomeFree-Solid.ttf"), embedding), PdfFont("regular", resource("LiberationSans-Regular.ttf")))

    private fun document(text: String) = PdfDocument(PdfPage(300f, 200f, PdfMargins(20f, 20f, 20f, 20f)),
        listOf(PdfParagraph(listOf(PdfTextRun("Before ", PdfTextStyle("regular", 11f)), PdfTextRun(text, PdfTextStyle("symbols", 16f)),
            PdfTextRun(" after", PdfTextStyle("regular", 11f))), format = PdfParagraphFormat(exactLineHeight = 24f))))

    @Test
    fun `private use characters and assigned aliases have identical physical glyphs without modifying the font`() {
        TTFParser().parse(RandomAccessReadBuffer(resource("FontAwesomeFree-Solid.ttf"))).use { font ->
            val lookup = font.unicodeCmapLookup
            for ((private, assigned) in privateText.zip(aliases)) {
                val glyph = lookup.getGlyphId(private.code)
                assertTrue(glyph > 0)
                assertEquals(glyph, lookup.getGlyphId(assigned.code))
            }
        }
    }

    @Test
    fun `subset and full embedding preserve original private text and match assigned alias pixels`() {
        val engine = PdfEngine()
        for (embedding in PdfFontEmbedding.entries) {
            val fonts = fonts(embedding)
            Loader.loadPDF(engine.render(document(aliases), fonts)).use { control ->
                Loader.loadPDF(engine.render(document(privateText), fonts)).use { actual ->
                    assertEquals("Before $privateText after", PDFTextStripper().getText(actual).trim())
                    assertEquals(1, actual.numberOfPages)
                    assertTrue(actual.getPage(0).resources.fontNames.all { actual.getPage(0).resources.getFont(it).isEmbedded })
                    assertImagesMatch(PDFRenderer(control).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                        pixelTolerance = 0.0; allowedDifferentPixelsPercent = 0.0; threshold = 1
                    }
                }
            }
        }
    }

    @Test
    fun `missing private glyphs do not activate fallback and unsupported controls scripts and supplementary private use still reject`() {
        val engine = PdfEngine()
        assertEquals(PdfFailureCode.MISSING_GLYPH, assertThrows(PdfRenderException::class.java) { engine.render(document(missingPrivateGlyph()), fonts()) }.code)
        for (text in listOf("\u200D", "\u0378", "\u0301", String(Character.toChars(0xF0000)), String(Character.toChars(0x100000)))) {
            assertEquals(PdfFailureCode.UNSUPPORTED_TEXT, assertThrows(PdfRenderException::class.java) { engine.render(document(text), fonts()) }.code)
        }
    }

    @Test
    fun `assigned and private aliases coexist in either order without losing their logical characters`() {
        val engine = PdfEngine()
        for (embedding in PdfFontEmbedding.entries) for (text in listOf("$privateText$aliases", "$aliases$privateText")) {
            Loader.loadPDF(engine.render(document(text), fonts(embedding))).use { pdf ->
                assertEquals("Before $text after", PDFTextStripper().getText(pdf).trim())
            }
        }
    }

    @Test
    fun `watermark private glyphs do not overwrite assigned body aliases of the same font`() {
        for (embedding in PdfFontEmbedding.entries) {
            val bytes = PdfEngine().render(document(aliases), fonts(embedding), PdfOutputOptions(), PdfRenderControl(),
                PdfWatermark(privateText, "symbols", opacity = .3f, rotation = 0f))
            Loader.loadPDF(bytes).use { pdf ->
                val text = PDFTextStripper().getText(pdf)
                assertTrue(text.contains(privateText))
                assertTrue(text.contains("Before $aliases after"))
            }
        }
    }

    @Test
    fun `shared engine resolves private glyph subsets independently for concurrent callers`() {
        val engine = PdfEngine()
        val fonts = fonts()
        val pool = Executors.newFixedThreadPool(3)
        try {
            val jobs = privateText.map { glyph -> pool.submit<String> {
                Loader.loadPDF(engine.render(document(glyph.toString()), fonts)).use { PDFTextStripper().getText(it).trim() }
            } }
            assertEquals(privateText.map { "Before $it after" }, jobs.map { it.get(30, TimeUnit.SECONDS) })
        } finally {
            pool.shutdownNow()
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        }
    }


    @Test
    fun `natural and minimum line boxes measure actual symbol fonts without a printable space`() {
        TTFParser().parse(RandomAccessReadBuffer(resource("FontAwesomeFree-Solid.ttf"))).use { font ->
            assertEquals(0, font.unicodeCmapLookup.getGlyphId(' '.code))
        }
        val engine = PdfEngine()
        for (embedding in PdfFontEmbedding.entries) for (minimum in listOf<Float?>(null, 32f)) {

            fun natural(text: String): PdfDocument {
                val original = document(text)
                val paragraph = (original.blocks.single() as PdfParagraph).copy(
                    format = if (minimum == null) PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing()) else PdfParagraphFormat())
                    .withMinimumLineStyle(PdfTextStyle("symbols", 16f)).withMinimumLineHeight(minimum)
                return PdfDocument(original.page, listOf(paragraph))
            }

            Loader.loadPDF(engine.render(natural(aliases), fonts(embedding))).use { control ->
                Loader.loadPDF(engine.render(natural(privateText), fonts(embedding))).use { actual ->
                    assertEquals("Before $privateText after", PDFTextStripper().getText(actual).trim())
                    assertImagesMatch(PDFRenderer(control).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                        pixelTolerance = 0.0; allowedDifferentPixelsPercent = 0.0; threshold = 1
                    }
                }
            }
        }
    }

    @Test
    fun `unprinted symbol paragraph marks establish natural minimum boxes for text and vectors`() {
        val style = PdfTextStyle("regular", 11f)
        val minimum = PdfTextStyle("symbols", 22f)
        val format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing())
        val vector = PdfVectorRun(PdfVector(listOf(PdfVectorPath(listOf(PdfVectorPoint(100, 100), PdfVectorPoint(900, 900))))),
            12f, 12f, PdfColor(0, 139, 144))
        val paragraphs = listOf(
            PdfParagraph(listOf(PdfTextRun("Body", style)), format = format).withMinimumLineStyle(minimum),
            PdfParagraph(listOf(vector), format = format).withMinimumLineStyle(minimum))
        val doc = PdfDocument(PdfPage(300f, 200f, PdfMargins(20f, 20f, 20f, 20f)), paragraphs)
        Loader.loadPDF(PdfEngine().render(doc, fonts())).use { pdf ->
            assertEquals("Body", PDFTextStripper().getText(pdf).trim())
            assertEquals(1, pdf.numberOfPages)
        }
        val unavailable = paragraphs.first().withMinimumLineStyle(PdfTextStyle("unavailable", 22f))
        assertEquals(PdfFailureCode.FONT_UNAVAILABLE, assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(PdfDocument(doc.page, listOf(unavailable)), fonts())
        }.code)
    }

    @Test
    fun `symbol list labels use natural metrics while actual printed spaces still require their glyph`() {
        val style = PdfTextStyle("symbols", 16f)
        val format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing(), leftIndent = 40f, firstLineIndent = -20f)

        fun list(suffix: PdfListSuffix) = PdfDocument(PdfPage(300f, 200f, PdfMargins(20f, 20f, 20f, 20f)),
            listOf(PdfParagraph(listOf(PdfTextRun("Item", PdfTextStyle("regular", 11f))), format = format,
                listLabel = PdfListLabel(PdfListValue("symbols", 0, null, privateText.take(1)), style, suffix = suffix))))

        for (suffix in listOf(PdfListSuffix.TAB, PdfListSuffix.NOTHING)) {
            Loader.loadPDF(PdfEngine().render(list(suffix), fonts())).use { pdf ->
                val text = PDFTextStripper().getText(pdf)
                assertTrue(text.contains(privateText.take(1)) && text.contains("Item"))
            }
        }
        assertEquals(PdfFailureCode.MISSING_GLYPH, assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(list(PdfListSuffix.SPACE), fonts())
        }.code)
        assertEquals(PdfFailureCode.MISSING_GLYPH, assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(document(privateText + " "), fonts())
        }.code)
    }


    @Test
    fun `symbol cmap space keeps its advance glyph and ordinary logical character`() {
        val engine = PdfEngine()
        for (embedding in PdfFontEmbedding.entries) {
            val fonts = listOf(PdfFont("symbols", legacySymbolFont(), embedding),
                PdfFont("regular", resource("LiberationSans-Regular.ttf")))
            val logical = " \uF071 "
            val encoded = "\uF020\uF071\uF020"
            Loader.loadPDF(engine.render(document(encoded), fonts)).use { control ->
                Loader.loadPDF(engine.render(document(logical), fonts)).use { actual ->
                    val selected = StringBuilder()
                    val stripper = object : PDFTextStripper() {
                        override fun processTextPosition(position: org.apache.pdfbox.text.TextPosition) {
                            selected.append(position.unicode)
                            super.processTextPosition(position)
                        }
                    }
                    stripper.getText(actual)
                    assertEquals("Before  \uF071  after", selected.toString())
                    assertImagesMatch(PDFRenderer(control).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                        pixelTolerance = 0.0
                        allowedDifferentPixelsPercent = 0.0
                        threshold = 1
                    }
                }
            }
        }
    }

    @Test
    fun `legacy symbol ASCII aliases preserve the intended glyph and its original logical character`() {
        val engine = PdfEngine()
        for (embedding in PdfFontEmbedding.entries) {
            val fonts = listOf(PdfFont("symbols", legacySymbolFont(), embedding),
                PdfFont("regular", resource("LiberationSans-Regular.ttf")))
            Loader.loadPDF(engine.render(document("\uF071\uF020\uF071"), fonts)).use { expected ->
                Loader.loadPDF(engine.render(document("q q"), fonts)).use { actual ->
                    val extracted = PDFTextStripper().getText(actual)
                    assertTrue(extracted.contains("q q"), extracted)
                    assertFalse(extracted.contains('\uF071'), extracted)
                    assertImagesMatch(PDFRenderer(expected).renderImageWithDPI(0, 96f), PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                        pixelTolerance = 0.0
                        allowedDifferentPixelsPercent = 0.0
                        threshold = 1
                    }
                }
            }
            val error = assertThrows(PdfRenderException::class.java) { engine.render(document("z"), fonts) }
            assertEquals(PdfFailureCode.MISSING_GLYPH, error.code)
        }
    }

    @Test
    fun `a symbol cmap cannot use a printed private glyph as a space`() {
        val fonts = listOf(PdfFont("symbols", legacySymbolFont(visibleSpace = true)),
            PdfFont("regular", resource("LiberationSans-Regular.ttf")))
        val error = assertThrows(PdfRenderException::class.java) { PdfEngine().render(document(" \uF071 "), fonts) }
        assertEquals(PdfFailureCode.MISSING_GLYPH, error.code)
    }

    private fun legacySymbolFont(visibleSpace: Boolean = false): ByteArray {
        val bytes = resource("LiberationSans-Regular.ttf")
        val ids = TTFParser().parse(RandomAccessReadBuffer(bytes)).use { font ->
            val lookup = font.unicodeCmapLookup
            listOf(lookup.getGlyphId(if (visibleSpace) 'Q'.code else ' '.code), lookup.getGlyphId('I'.code))
        }
        assertTrue(ids.all { it > 0 })
        val font = ByteBuffer.wrap(bytes)
        val directories = (0 until (font.getShort(4).toInt() and 0xFFFF)).map { 12 + it * 16 }

        fun record(name: String) = directories.single { bytes.copyOfRange(it, it + 4).decodeToString() == name }

        val cmap = record("cmap")
        val offset = font.getInt(cmap + 8)
        val length = font.getInt(cmap + 12)
        val replacement = ByteBuffer.allocate(52)
        replacement.putShort(0).putShort(1).putShort(3).putShort(0).putInt(12)
        // Format 4 with two Windows symbol codepoint mappings and the mandatory end marker.
        replacement.putShort(4).putShort(40).putShort(0).putShort(6).putShort(4).putShort(1).putShort(2)
        val points = listOf(0xF020, 0xF071, 0xFFFF)
        for (point in points) replacement.putShort(point.toShort())
        replacement.putShort(0)
        for (point in points) replacement.putShort(point.toShort())
        for ((point, glyph) in points.zip(ids + 0)) replacement.putShort((glyph - point).toShort())
        repeat(points.size) { replacement.putShort(0) }
        assertEquals(replacement.capacity(), replacement.position())
        assertTrue(length >= replacement.capacity())
        bytes.fill(0, offset, offset + length)
        replacement.array().copyInto(bytes, offset)
        font.putInt(cmap + 12, replacement.capacity())
        val tableSum = (0 until replacement.capacity() step 4).fold(0) { sum, byte -> sum + replacement.getInt(byte) }
        font.putInt(cmap + 4, tableSum)
        val adjustment = font.getInt(record("head") + 8) + 8
        font.putInt(adjustment, 0)
        val checksum = (0..bytes.size - 4 step 4).fold(0) { sum, byte -> sum + font.getInt(byte) }
        font.putInt(adjustment, 0xB1B0AFBAu.toInt() - checksum)
        return bytes
    }

}
