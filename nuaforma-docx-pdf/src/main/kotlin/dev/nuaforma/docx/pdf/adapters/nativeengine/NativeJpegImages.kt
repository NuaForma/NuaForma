package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.*
import dev.nuaforma.docx.DocxImages
import dev.nuaforma.docx.pdf.NativeConversionBudget

/** Request-local JPEG decoding, with a bounded fallback when the PNG representation is too large. */
internal class NativeJpegImages(private val context: GenerationContext) {
    data class Raster(val bytes: ByteArray, val normalizationFailure: GenerationException? = null)
    private data class Header(val components: Int, val pixels: Long)

    private val cache = mutableMapOf<String, Raster>()
    private var pixels = 0L
    private var encodedBytes = 0L

    fun decode(bytes: ByteArray, part: String, allowPreservation: Boolean = false): Raster = cache.getOrPut(part) {
        context.checkActive()
        val header = validate(bytes, part)
        try {
            Raster(if (header.components == 4) DocxImages.normalizeCmykJpeg(bytes, context) else DocxImages.normalize(bytes, context))
        }
        catch (error: GenerationException) {
            if (error.diagnostics.any { it.code == DiagnosticCodes.CANCELLED }) throw error
            if (error.diagnostics.none { it.code == DiagnosticCodes.RESOURCE_LIMIT_EXCEEDED }) invalid(part)
            val expanded = context.limits.maxExpandedBytes
            if (header.components != 3 || bytes.size > minOf(expanded / 2, context.limits.maxOutputBytes) ||
                header.pixels > (expanded - bytes.size.toLong() * 2) / 12) throw error
            Raster(bytes, error)
        }
    }.also { raster ->
        context.checkActive()
        if (!allowPreservation) raster.normalizationFailure?.let { throw it }
        NativeConversionBudget.JPEG_RASTER_SIZE.check(context, encodedBytes + raster.bytes.size,
            minOf(16_777_216L, context.limits.maxExpandedBytes), part)
        encodedBytes += raster.bytes.size
    }

    private fun validate(bytes: ByteArray, part: String): Header {
        if (bytes.size !in 4..4_194_304 || byte(bytes, 0) != 255 || byte(bytes, 1) != 216) invalid(part)
        var offset = 2
        var frame = false
        var scan = false
        var components = 0
        var pixelCount = 0L
        var adobeMarkers = 0
        var adobeTransform = -1
        var expectedComponents = false
        while (offset < bytes.size) {
            context.checkActive()
            if (byte(bytes, offset++) != 255) invalid(part)
            while (offset < bytes.size && byte(bytes, offset) == 255) offset++
            if (offset >= bytes.size) invalid(part)
            val marker = byte(bytes, offset++)
            if (marker == 217) {
                if (!frame || !scan || offset != bytes.size) invalid(part)
                if (components == 4 && (adobeMarkers != 1 || adobeTransform !in setOf(0, 2) || !expectedComponents)) invalid(part)
                return Header(components, pixelCount)
            }
            if (marker in 208..216 || marker == 0 || offset > bytes.size - 2) invalid(part)
            val length = (byte(bytes, offset) shl 8) + byte(bytes, offset + 1)
            if (length < 2 || length > bytes.size - offset) invalid(part)
            if (marker in setOf(192, 193, 194)) {
                if (frame || length < 8 || byte(bytes, offset + 2) != 8) invalid(part)
                components = byte(bytes, offset + 7)
                if (components !in setOf(1, 3, 4) || length != 8 + components * 3) invalid(part)
                if (components == 4) {
                    val ids = List(4) { byte(bytes, offset + 8 + it * 3) }
                    expectedComponents = ids == listOf(1, 2, 3, 4) || ids == "CMYK".map(Char::code)
                }
                val height = (byte(bytes, offset + 3) shl 8) + byte(bytes, offset + 4)
                val width = (byte(bytes, offset + 5) shl 8) + byte(bytes, offset + 6)
                val count = width.toLong() * height
                resource(width >= 1 && height >= 1)
                NativeConversionBudget.JPEG_DIMENSION.check(context, maxOf(width, height).toLong(), 8192L, part)
                NativeConversionBudget.JPEG_IMAGE_PIXELS.check(context, count, 16_000_000L, part)
                NativeConversionBudget.JPEG_DECODED_PIXELS.check(context, pixels + count,
                    minOf(16_000_000L, context.limits.maxExpandedBytes / 12), part)
                pixels += count
                pixelCount = count
                frame = true
            } else if (marker == 238 && length >= 7 && String(bytes, offset + 2, 5, Charsets.US_ASCII) == "Adobe") {
                adobeMarkers++
                adobeTransform = if (length == 14) byte(bytes, offset + 13) else -1
            } else if (marker in 192..207 && marker !in setOf(196, 200, 204)) invalid(part)
            offset += length
            if (marker == 218) {
                if (!frame) invalid(part)
                scan = true
                while (offset < bytes.size - 1) {
                    if (offset % 4096 == 0) context.checkActive()
                    if (byte(bytes, offset) == 255) {
                        val next = byte(bytes, offset + 1)
                        if (next == 0 || next in 208..215) { offset += 2; continue }
                        break
                    }
                    offset++
                }
            }
        }
        invalid(part)
    }

    private fun byte(bytes: ByteArray, offset: Int) = bytes[offset].toInt() and 255

    private fun invalid(part: String): Nothing = throw NativeDocxReadException("Unsupported or malformed JPEG image; expected standalone 8-bit grayscale, RGB or qualified Adobe CMYK JPEG", part)

    private fun resource(valid: Boolean) {
        if (!valid) throw GenerationException(listOf(Diagnostic(DiagnosticCodes.RESOURCE_LIMIT_EXCEEDED, RejectionReason.PDF_CONVERSION_BYTE_BUDGET_WAS_EXCEEDED)))
    }
}
