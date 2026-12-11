package dev.nuaforma.docx.pdf.adapters.nativeengine.emf

import dev.nuaforma.contracts.Diagnostic
import dev.nuaforma.contracts.DiagnosticCodes
import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.contracts.RejectionReason
import java.awt.Color
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil

internal class WmfFailure(message: String) : IllegalArgumentException("WMF: $message")

/** Bounded playback of filled polygons from a placeable Windows metafile. */
internal class PlaceableWmfPicture(private val context: GenerationContext) {
    private enum class ObjectType { BRUSH, NULL_PEN }
    private data class DrawingObject(val type: ObjectType, val color: Color? = null)
    private data class Frame(val left: Int, val top: Int, val width: Int, val height: Int)

    fun decode(bytes: ByteArray, width: Float, height: Float, inspect: Boolean): ByteArray? {
        verify(bytes.size in 46..4_194_304 && bytes.size % 2 == 0, "Invalid file size")
        val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val frame = readFrame(input)
        val objectCount = input.word(32)
        val maxRecord = input.getInt(34)
        verify(input.word(22) == 1 && input.word(24) == 9 && input.word(26) == 0x300 &&
            input.getInt(28).toLong() * 2 + 22 == bytes.size.toLong() && objectCount in 1..32 &&
            maxRecord in 3..(bytes.size - 40) / 2 && input.word(38) == 0, "Invalid standard header")

        val pixelWidth = ceil(width.toDouble() * 4).toLong()
        val pixelHeight = ceil(height.toDouble() * 4).toLong()
        resource(width.isFinite() && height.isFinite() && pixelWidth in 1..4096 && pixelHeight in 1..4096 &&
            pixelWidth * pixelHeight <= minOf(4_194_304L, context.limits.maxExpandedBytes / 4))
        val image = if (inspect) null else BufferedImage(pixelWidth.toInt(), pixelHeight.toInt(), BufferedImage.TYPE_INT_ARGB)
        val graphics = image?.createGraphics()?.apply {
            setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            scale(pixelWidth.toDouble() / frame.width, pixelHeight.toDouble() / frame.height)
            translate(-frame.left.toDouble(), -frame.top.toDouble())
        }
        try {
            verify(play(input, frame, objectCount, maxRecord, graphics), "Missing end record or filled geometry")
            return image?.let { EmfPng.encode(it, context) }
        } finally {
            graphics?.dispose()
            image?.flush()
        }
    }

    private fun readFrame(input: ByteBuffer): Frame {
        val left = input.getShort(6).toInt()
        val top = input.getShort(8).toInt()
        val width = input.getShort(10).toInt() - left
        val height = input.getShort(12).toInt() - top
        val checksum = (0 until 20 step 2).fold(0) { value, offset -> value xor input.word(offset) }
        verify(input.getInt(0) == 0x9ac6cdd7.toInt() && input.word(4) == 0 && input.getInt(16) == 0,
            "Invalid placeable header signature or reserved fields")
        verify(checksum == input.word(20), "Placeable header checksum does not match")
        verify(input.word(14) in 1..14_400, "Invalid placeable coordinate units")
        verify(width in 1..32_767 && height in 1..32_767,
            "Invalid placeable frame dimensions: width=$width, height=$height; each must be in 1..32767")
        return Frame(left, top, width, height)
    }

    private fun play(input: ByteBuffer, frame: Frame, objectCount: Int, maxRecord: Int, graphics: Graphics2D?): Boolean {
        val objects = arrayOfNulls<DrawingObject>(objectCount)
        var brush = -1
        var pen = -1
        var mapMode = false
        var origin = false
        var extent = false
        var winding = Path2D.WIND_EVEN_ODD
        var offset = 40
        var records = 0
        var points = 0
        while (offset < input.limit()) {
            context.checkActive()
            resource(++records <= 2_048)
            verify(offset + 6 <= input.limit(), "Truncated record")
            val words = input.getInt(offset)
            val code = input.word(offset + 4)
            fun check(valid: Boolean, message: String) = verify(valid, "$message (record $code at $offset)")
            check(words in 3..maxRecord && words <= (input.limit() - offset) / 2, "Invalid record size")
            fun param(index: Int): Int = input.word(offset + 6 + index * 2)
            fun point(index: Int): Int = input.getShort(offset + 6 + index * 2).toInt()
            val next = offset + words * 2
            when (code) {
                0x0000 -> {
                    check(words == 3 && next == input.limit(), "Invalid end record")
                    return points > 0
                }
                0x0103 -> {
                    check(words == 4 && !mapMode && param(0) == 8, "Only one anisotropic mapping is qualified")
                    mapMode = true
                }
                0x020b -> {
                    check(words == 5 && mapMode && !origin && point(0) == frame.top && point(1) == frame.left, "Window origin differs from the frame")
                    origin = true
                }
                0x020c -> {
                    check(words == 5 && mapMode && !extent && point(0) == frame.height && point(1) == frame.width, "Window size differs from the frame")
                    extent = true
                }
                0x0106 -> {
                    check(words == 4 && param(0) in 1..2, "Invalid polygon fill rule")
                    winding = if (param(0) == 1) Path2D.WIND_EVEN_ODD else Path2D.WIND_NON_ZERO
                }
                0x02fc, 0x02fa -> {
                    val index = objects.indexOfFirst { it == null }
                    check(index >= 0, "Graphics object table is full")
                    objects[index] = if (code == 0x02fc) {
                        check(words == 7 && param(0) == 0 && param(3) == 0 && param(2) <= 255, "Only solid brushes are qualified")
                        DrawingObject(ObjectType.BRUSH, Color(param(1) and 255, param(1) ushr 8, param(2)))
                    } else {
                        check(words == 8 && param(0) == 5 && (1..4).all { param(it) == 0 }, "Only null pens are qualified")
                        DrawingObject(ObjectType.NULL_PEN)
                    }
                }
                0x012d, 0x01f0 -> {
                    check(words == 4 && param(0) in objects.indices, "Invalid graphics object index")
                    val index = param(0)
                    val selected = objects[index] ?: throw WmfFailure("Unknown graphics object (record $code at $offset)")
                    if (code == 0x01f0) {
                        objects[index] = null
                        if (brush == index) brush = -1
                        if (pen == index) pen = -1
                    } else if (selected.type == ObjectType.BRUSH) brush = index else pen = index
                }
                0x0538 -> {
                    check(words >= 5 && origin && extent && brush >= 0 && pen >= 0, "Incomplete filled-polygon state")
                    val polygons = param(0)
                    check(polygons in 1..256 && polygons < words - 3, "Invalid polygon count")
                    val lengths = (1..polygons).map(::param)
                    val count = lengths.sum()
                    check(lengths.all { it >= 3 } && words == 4 + polygons + count * 2, "Invalid polygon point inventory")
                    points += count
                    resource(points <= 32_000)
                    var index = 1 + polygons
                    val path = graphics?.let { Path2D.Double(winding) }
                    for (length in lengths) {
                        context.checkActive()
                        repeat(length) { position ->
                            val x = point(index++)
                            val y = point(index++)
                            if (x !in frame.left..frame.left + frame.width || y !in frame.top..frame.top + frame.height)
                                throw WmfFailure("Polygon leaves its placeable frame (record $code at $offset)")
                            if (position == 0) path?.moveTo(x.toDouble(), y.toDouble()) else path?.lineTo(x.toDouble(), y.toDouble())
                        }
                        path?.closePath()
                    }
                    if (graphics != null && path != null) {
                        graphics.color = requireNotNull(objects[brush]?.color)
                        graphics.fill(path)
                    }
                }
                else -> throw WmfFailure("Unsupported drawing or state command (record $code at $offset)")
            }
            offset = next
        }
        return false
    }

    private fun ByteBuffer.word(offset: Int): Int = getShort(offset).toInt() and 0xffff

    private fun verify(valid: Boolean, message: String) {
        if (!valid) throw WmfFailure(message)
    }

    private fun resource(valid: Boolean) {
        if (!valid) throw GenerationException(listOf(Diagnostic(DiagnosticCodes.RESOURCE_LIMIT_EXCEEDED,
            RejectionReason.PDF_CONVERSION_BYTE_BUDGET_WAS_EXCEEDED)))
    }
}
