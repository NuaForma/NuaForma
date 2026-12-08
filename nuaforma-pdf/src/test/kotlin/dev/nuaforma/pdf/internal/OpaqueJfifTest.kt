package dev.nuaforma.pdf.internal

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class OpaqueJfifTest {
    private val source = ByteArrayOutputStream().also {
        ImageIO.write(BufferedImage(13, 9, BufferedImage.TYPE_INT_RGB), "jpeg", it)
    }.toByteArray()

    @Test
    fun `eligible JFIF preserves image dimensions and strips non-rendering metadata`() {
        val metadata = listOf(0xE1, 0xED, 0xFE).flatMap { marker -> listOf(0xFF, marker, 0, 3, 0x41) }
            .map(Int::toByte).toByteArray()
        val afterJfif = 2 + 2 + segmentLength(2)
        val withMetadata = source.copyOfRange(0, afterJfif) + metadata + source.copyOfRange(afterJfif, source.size)
        val result = OpaqueJfif.read(withMetadata)
        assertEquals(OpaqueJfif.Dimensions(13, 9), result.dimensions)
        assertArrayEquals(source, result.bytes)
    }

    @Test
    fun `only baseline JFIF with the expected components and a complete scan is eligible for passthrough`() {
        val app = segment(0xE0)
        val frame = segment(0xC0)
        val scan = segment(0xDA)
        val cases = mapOf(
            "missing start marker" to changed(1, 0),
            "missing segment marker" to changed(app, 0),
            "short segment length" to changed(app + 3, 1),
            "incorrect JFIF identity" to changed(app + 4, 'X'.code),
            "invalid JFIF version" to changed(app + 9, 0),
            "unsupported JFIF density unit" to changed(app + 11, 3),
            "thumbnail width" to changed(app + 16, 1),
            "thumbnail height" to changed(app + 17, 1),
            "progressive frame" to changed(frame + 1, 0xC2),
            "non-eight-bit frame" to changed(frame + 4, 12),
            "zero width" to changed(frame + 8, 0),
            "zero height" to changed(frame + 6, 0),
            "missing color component" to changed(frame + 9, 2),
            "unexpected color component" to changed(frame + 10, 4),
            "scan lists wrong components" to changed(scan + 5, 5),
            "scan starts at an unsupported coefficient" to changed(scan + 11, 1),
            "scan stops at an unsupported coefficient" to changed(scan + 12, 31),
            "unexpected scan approximation" to changed(scan + 13, 1),
            "missing end marker" to source.copyOf(source.size - 2),
            "wrong end marker" to changed(source.lastIndex, 0xD5),
            "trailing bytes" to source + byteArrayOf(0),
        )
        for ((description, bytes) in cases) {
            assertThrows(IllegalArgumentException::class.java, { OpaqueJfif.read(bytes) }, description)
        }
    }

    private fun changed(index: Int, value: Int) = source.copyOf().apply { this[index] = value.toByte() }

    private fun segment(marker: Int): Int {
        var index = 2
        while ((source[index + 1].toInt() and 255) != marker) {
            index += 2 + segmentLength(index)
        }
        return index
    }

    private fun segmentLength(index: Int) =
        (source[index + 2].toInt() and 255) * 256 + (source[index + 3].toInt() and 255)
}
