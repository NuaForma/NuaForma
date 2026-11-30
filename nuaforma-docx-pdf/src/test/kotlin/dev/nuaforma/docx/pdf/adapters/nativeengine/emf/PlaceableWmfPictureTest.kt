package dev.nuaforma.docx.pdf.adapters.nativeengine.emf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.contracts.GenerationException
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlaceableWmfPictureTest {
    @Test
    fun `filled polygons preserve signed coordinates brush color and an even-odd hole`() {
        val picture = PlaceableWmfPicture(GenerationContext())
        val original = fixture()
        assertNull(picture.decode(original, 50f, 25f, inspect = true))
        val png = requireNotNull(picture.decode(original, 50f, 25f, inspect = false))
        val result = ImageIO.read(ByteArrayInputStream(png))
        try {
            assertEquals(200, result.width)
            assertEquals(100, result.height)
            assertEquals(0xff275425.toInt(), result.getRGB(15, 15))
            assertEquals(0, result.getRGB(100, 50))
        } finally {
            result.flush()
        }
    }

    @Test
    fun `invalid headers records and unsupported graphics commands fail during inspection`() {
        val picture = PlaceableWmfPicture(GenerationContext())
        val malformed = listOf(
            fixture().also { it[20] = 0 },
            fixture(windowY = 49),
            fixture(brushStyle = 2),
            fixture(drawingCode = 0x0626),
            fixture(rightEdge = 91),
            fixture().copyOf(fixture().size - 4),
        )
        for (data in malformed) {
            val error = assertThrows(WmfFailure::class.java) { picture.decode(data, 50f, 25f, inspect = true) }
            assertTrue(error.message.orEmpty().startsWith("WMF: "))
        }
        assertThrows(GenerationException::class.java) { picture.decode(fixture(), 2_000f, 25f, inspect = false) }
    }

    private fun fixture(windowY: Int = 50, brushStyle: Int = 0, drawingCode: Int = 0x0538, rightEdge: Int = 90): ByteArray {
        val records = listOf(
            record(0x0103, 8), record(0x020b, -20, -10), record(0x020c, windowY, 100), record(0x0106, 1),
            record(0x02fc, brushStyle, 0x5427, 0x0025, 0), record(0x012d, 0),
            record(0x02fa, 5, 0, 0, 0, 0), record(0x012d, 1),
            record(drawingCode, 2, 4, 4, -10, -20, rightEdge, -20, rightEdge, 30, -10, 30,
                20, -5, 60, -5, 60, 15, 20, 15),
            record(0x01f0, 0), record(0x01f0, 1), record(0),
        )
        val size = 40 + records.sumOf { it.size }
        val data = buffer(size)
        data.putInt(0x9ac6cdd7.toInt()).putShort(0).putShort(-10).putShort(-20).putShort(90).putShort(30)
            .putShort(288).putInt(0)
        val checksum = (0 until 20 step 2).fold(0) { sum, offset -> sum xor (data.getShort(offset).toInt() and 0xffff) }
        data.putShort(checksum.toShort()).putShort(1).putShort(9).putShort(0x300).putInt((size - 22) / 2)
            .putShort(2).putInt(records.maxOf { it.size } / 2).putShort(0)
        records.forEach { data.put(it) }
        return data.array()
    }

    private fun record(command: Int, vararg values: Int): ByteArray {
        val buffer = buffer(6 + values.size * 2).putInt(3 + values.size).putShort(command.toShort())
        values.forEach { buffer.putShort(it.toShort()) }
        return buffer.array()
    }

    private fun buffer(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
}
