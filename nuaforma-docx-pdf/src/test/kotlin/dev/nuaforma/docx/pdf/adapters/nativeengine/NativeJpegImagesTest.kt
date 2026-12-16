package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.*
import dev.nuaforma.pdf.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.time.Clock
import javax.imageio.ImageIO
import javax.imageio.IIOImage
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageOutputStream

class NativeJpegImagesTest {

    private fun jpeg(progressive: Boolean = false, gray: Boolean = false, noisy: Boolean = false): ByteArray {
        val image = BufferedImage(80, 40, if (gray) BufferedImage.TYPE_BYTE_GRAY else BufferedImage.TYPE_INT_RGB)
        val random = java.util.Random(57)
        for (y in 0 until 40) for (x in 0 until 80) image.setRGB(x, y,
            if (noisy) random.nextInt(0x1000000) else if (x < 40) 0x008b90 else 0x253954)
        val output = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        try {
            MemoryCacheImageOutputStream(output).use { stream ->
                writer.output = stream
                val options = writer.defaultWriteParam
                options.progressiveMode = if (progressive) ImageWriteParam.MODE_DEFAULT else ImageWriteParam.MODE_DISABLED
                writer.write(null, IIOImage(image, null, null), options)
            }
        } finally { image.flush(); writer.dispose() }
        return output.toByteArray()
    }

    @Test
    fun `baseline progressive and grayscale JPEG retain decoded pixels without alpha or metadata`() {
        for (progressive in listOf(false, true)) for (gray in listOf(false, true)) {
            val bytes = jpeg(progressive, gray)
            val normalized = NativeJpegImages(GenerationContext()).decode(bytes, "word/media/logo.jpeg").bytes
            val expected = ImageIO.read(bytes.inputStream())
            val actual = ImageIO.read(normalized.inputStream())
            assertEquals(80, actual.width)
            assertEquals(40, actual.height)
            assertFalse(actual.colorModel.hasAlpha())
            assertArrayEquals(expected.getRGB(0, 0, 80, 40, null, 0, 80), actual.getRGB(0, 0, 80, 40, null, 0, 80))
            assertArrayEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10), normalized.copyOf(8))
        }
    }

    @Test
    fun `Adobe CMYK uses the print profile and rejects ambiguous color markers`() {
        val bytes = requireNotNull(javaClass.getResourceAsStream("/fixtures/native-adobe-cmyk-swatches.jpg"))
            .use { it.readBytes() }
        val part = "word/media/swatches.jpg"
        val image = ImageIO.read(NativeJpegImages(GenerationContext()).decode(bytes, part).bytes.inputStream())
        assertEquals(240, image.width)
        assertEquals(140, image.height)
        assertFalse(image.colorModel.hasAlpha())
        for ((point, expected) in listOf((40 to 35) to Color.WHITE, (120 to 35) to Color(98, 99, 101),
            (200 to 35) to Color(170, 80, 110))) {
            val actual = Color(image.getRGB(point.first, point.second))
            assertTrue(kotlin.math.abs(actual.red - expected.red) <= 2)
            assertTrue(kotlin.math.abs(actual.green - expected.green) <= 2)
            assertTrue(kotlin.math.abs(actual.blue - expected.blue) <= 2)
        }

        val adobe = (0 until bytes.size - 1).first { bytes[it] == 0xff.toByte() && bytes[it + 1] == 0xee.toByte() }
        val adobeLength = ((bytes[adobe + 2].toInt() and 0xff) shl 8) + (bytes[adobe + 3].toInt() and 0xff)
        val noAdobe = bytes.copyOfRange(0, adobe) + bytes.copyOfRange(adobe + 2 + adobeLength, bytes.size)
        val wrongTransform = bytes.copyOf().also { it[adobe + 1 + adobeLength] = 1 }
        for (bad in listOf(noAdobe, wrongTransform)) {
            val error = assertThrows(NativeDocxReadException::class.java) { NativeJpegImages(GenerationContext()).decode(bad, part) }
            assertEquals(part, error.part)
        }
    }

    @Test
    fun `malformed JPEG disguised PNG trailing data and unsupported component counts reject with image part`() {
        val bytes = jpeg()
        val frame = (0 until bytes.size - 1).first { bytes[it] == (-1).toByte() && bytes[it + 1] == 0xc0.toByte() }
        val huffman = (0 until bytes.size - 1).first { bytes[it] == (-1).toByte() && bytes[it + 1] == 0xc4.toByte() }
        for (bad in listOf(byteArrayOf(1, 2, 3, 4), bytes.copyOf(bytes.size - 2), bytes + 0,
            bytes.copyOf().also { it[huffman + 4] = 0x7f },
            bytes.copyOf().also { it[frame + 9] = 4 }, bytes.copyOf().also { it[frame + 4] = 12 })) {
            val error = assertThrows(NativeDocxReadException::class.java) {
                NativeJpegImages(GenerationContext()).decode(bad, "word/media/bad.jpg")
            }
            assertEquals("word/media/bad.jpg", error.part)
            assertTrue(error.sourceContext.explanation.contains("JPEG"))
        }
    }

    @Test
    fun `dimensions and cumulative decoding are bounded before allocation while repeated image is cached`() {
        val bytes = jpeg()
        val frame = (0 until bytes.size - 1).first { bytes[it] == (-1).toByte() && bytes[it + 1] == 0xc0.toByte() }
        val large = bytes.copyOf().also { it[frame + 7] = 0x7f; it[frame + 8] = 0xff.toByte() }
        val oversized = assertThrows(GenerationException::class.java) { NativeJpegImages(GenerationContext()).decode(large, "word/media/huge.jpeg") }
        assertEquals(DiagnosticCodes.RESOURCE_LIMIT_EXCEEDED, oversized.diagnostics.single().code)
        val outputLimited = assertThrows(GenerationException::class.java) {
            NativeJpegImages(GenerationContext(GenerationLimits(maxOutputBytes = 1))).decode(bytes, "word/media/output-limit.jpg")
        }
        assertEquals(DiagnosticCodes.RESOURCE_LIMIT_EXCEEDED, outputLimited.diagnostics.single().code)
        val decoder = NativeJpegImages(GenerationContext(GenerationLimits(maxExpandedBytes = 64_000)))
        val first = decoder.decode(bytes, "word/media/one.jpg")
        assertSame(first, decoder.decode(bytes, "word/media/one.jpg"))
        val exceeded = assertThrows(GenerationException::class.java) { decoder.decode(bytes, "word/media/two.jpg") }
        assertEquals(DiagnosticCodes.RESOURCE_LIMIT_EXCEEDED, exceeded.diagnostics.single().code)
        val repeated = NativeJpegImages(GenerationContext(GenerationLimits(maxExpandedBytes = 64_000)))
        val encodedSize = repeated.decode(bytes, "word/media/repeated.jpg").bytes.size
        val repeatedLimit = assertThrows(GenerationException::class.java) {
            repeat(64_000 / encodedSize) { repeated.decode(bytes, "word/media/repeated.jpg") }
        }
        assertEquals(DiagnosticCodes.RESOURCE_LIMIT_EXCEEDED, repeatedLimit.diagnostics.single().code)
    }

    @Test
    fun `development reports the consumed JPEG pixel budget and the image part`() {
        val bytes = jpeg()
        val limit = GenerationLimits(maxExpandedBytes = 64_000)
        val context = GenerationContext(limit, CancellationToken.NONE, null, Clock.systemUTC(),
            GenerationLogging(LoggingMode.DEVELOPMENT))
        val development = NativeJpegImages(context)
        development.decode(bytes, "word/media/first.jpg")
        val fault = assertThrows(GenerationException::class.java) {
            development.decode(bytes, "word/media/second.jpg")
        }.diagnostics.single()
        assertEquals(RejectionReason.PDF_CONVERSION_BYTE_BUDGET_WAS_EXCEEDED, fault.rejectionReason)
        assertEquals("word/media/second.jpg", fault.part)
        assertEquals("Cumulative JPEG image decoding exceeds its limit (required at least 6400 pixels, available 5333 pixels)",
            fault.sourceContext?.explanation)

        val production = NativeJpegImages(GenerationContext(limit))
        production.decode(bytes, "word/media/first.jpg")
        val redacted = assertThrows(GenerationException::class.java) {
            production.decode(bytes, "word/media/second.jpg")
        }.diagnostics.single()
        assertEquals(fault.rejectionReason, redacted.rejectionReason)
        assertNull(redacted.part)
        assertNull(redacted.sourceContext)
    }

    @Test
    fun `a fitted baseline JPEG remains compressed when its PNG crosses the same byte limit`() {
        val source = jpeg(noisy = true)
        val jfifEnd = 4 + ((source[4].toInt() and 255) * 256 + (source[5].toInt() and 255))
        val comment = "test image comment".toByteArray()
        val bytes = source.copyOfRange(0, jfifEnd) + byteArrayOf(-1, -2, 0, (comment.size + 2).toByte()) +
            comment + source.copyOfRange(jfifEnd, source.size)
        val context = GenerationContext(GenerationLimits(maxOutputBytes = bytes.size.toLong()))
        val decoder = NativeJpegImages(context)
        val raster = decoder.decode(bytes, "word/media/photo.jpg", allowPreservation = true)
        assertNotNull(raster.normalizationFailure)
        assertThrows(GenerationException::class.java) { decoder.decode(bytes, "word/media/photo.jpg") }
        val image = PdfImage.fromBaselineJfif(raster.bytes, 80f, 40f)
        assertArrayEquals(source, image.bytes())

        val page = PdfPage(200f, 200f, PdfMargins(20f, 20f, 20f, 20f))
        val model = PdfDocument(page, listOf(image))
        val pdf = PdfEngine().render(model, emptyList())
        Loader.loadPDF(pdf).use {
            val resources = it.getPage(0).resources
            val xobject = resources.getXObject(resources.xObjectNames.single()) as PDImageXObject
            assertEquals(80, xobject.width)
            assertEquals(40, xobject.height)
            assertArrayEquals(source, xobject.cosObject.createRawInputStream().use { stream -> stream.readBytes() })
        }
        val limited = assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(model, emptyList(), PdfOutputOptions(), PdfRenderControl(maxDecodedImageBytes = 12_799))
        }
        assertEquals(PdfFailureCode.RESOURCE_LIMIT, limited.code)
        assertThrows(IllegalArgumentException::class.java) { PdfImage.fromBaselineJfif(jpeg(progressive = true), 80f, 40f) }
        assertThrows(IllegalArgumentException::class.java) { PdfImage.fromBaselineJfif(source + 0, 80f, 40f) }
    }

    @Test
    fun `cancellation and independent concurrent requests do not share decoded state`() {
        val bytes = jpeg(true)
        val cancelled = GenerationContext(cancellation = CancellationToken { true })
        val error = assertThrows(GenerationException::class.java) { NativeJpegImages(cancelled).decode(bytes, "word/media/logo.jpg") }
        assertEquals(DiagnosticCodes.CANCELLED, error.diagnostics.single().code)
        val cancellation = java.util.concurrent.atomic.AtomicBoolean(false)
        val cached = NativeJpegImages(GenerationContext(cancellation = CancellationToken { cancellation.get() }))
        cached.decode(bytes, "word/media/cached.jpg")
        cancellation.set(true)
        val cachedError = assertThrows(GenerationException::class.java) { cached.decode(bytes, "word/media/cached.jpg") }
        assertEquals(DiagnosticCodes.CANCELLED, cachedError.diagnostics.single().code)
        val tasks = (1..4).map { java.util.concurrent.CompletableFuture.supplyAsync {
            NativeJpegImages(GenerationContext()).decode(bytes, "word/media/logo.jpg")
        } }
        val first = tasks.first().get()
        tasks.drop(1).forEach { assertArrayEquals(first.bytes, it.get().bytes); assertNotSame(first, it.get()) }
    }
}
