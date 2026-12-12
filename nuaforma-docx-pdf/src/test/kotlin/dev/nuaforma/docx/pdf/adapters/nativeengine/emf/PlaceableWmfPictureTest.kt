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
    fun `a saturated placement hint uses the bounded drawing window and saved null pen`() {
        val picture = PlaceableWmfPicture(GenerationContext())
        val preamble = listOf(record(0x020b, -2050, -10), record(0x020c, 50, 100))
        val fill = record(0x0324, 4, -10, -20, 90, -20, 90, 30, -10, 30)
        val drawing = records().take(6) + listOf(
            record(0x02fa, 0, 1, 0, 0, 0), record(0x012d, 1),
            record(0x0209, 0, 0), record(0x0201, 65535, 255), record(0x0102, 2), record(0x0104, 13),
            record(0x001e), record(0x02fa, 5, 1, 0, 0, 0), record(0x012d, 2), fill, record(0x0127, -1), record(0),
        )
        fun data(records: List<ByteArray> = preamble + drawing, referenceTop: Short = Short.MAX_VALUE): ByteArray =
            file(records).also {
                val header = ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN)
                header.putShort(8, referenceTop).putShort(12, referenceTop).putShort(32, 3)
                header.putShort(20, checksum(header))
            }
        assertNull(picture.decode(data(), 50f, 25f, inspect = true))
        val png = requireNotNull(picture.decode(data(), 50f, 25f, inspect = false))
        assertEquals(0xff275425.toInt(), ImageIO.read(ByteArrayInputStream(png)).getRGB(100, 50))
        for (invalid in listOf(
            data(referenceTop = 500),
            data(listOf(preamble.first(), record(0x020c, 50, 99)) + drawing),
            data(preamble + drawing.map { if (it === fill) record(0x0324, 3, 91, -20, 20, 10, 0, 0) else it }),
            data(preamble + drawing.map { if (it === fill) record(0x012d, 1) else it }.dropLast(2) + listOf(fill, record(0x0127, -1), record(0))),
        )) assertThrows(WmfFailure::class.java) { picture.decode(invalid, 50f, 25f, inspect = true) }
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

    @Test
    fun `header bounds and record sizes reject inconsistent metafile inventories`() {
        val picture = PlaceableWmfPicture(GenerationContext())
        for ((offset, value, detail) in listOf(
            Triple(4, 1, "Invalid placeable header signature or reserved fields"),
            Triple(10, -10, "Invalid placeable frame dimensions: width=0, height=50; each must be in 1..32767"),
            Triple(12, -20, "Invalid placeable frame dimensions: width=100, height=0; each must be in 1..32767"),
            Triple(14, 0, "Invalid placeable coordinate units"),
            Triple(16, 1, "Invalid placeable header signature or reserved fields"),
        )) {
            val data = fixture()
            val header = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            header.putShort(offset, value.toShort())
            header.putShort(20, checksum(header))
            val failure = assertThrows(WmfFailure::class.java) { picture.decode(data, 50f, 25f, inspect = true) }
            assertEquals("WMF: $detail", failure.message)
        }
        val checksumError = assertThrows(WmfFailure::class.java) {
            picture.decode(fixture().also { it[20] = (it[20].toInt() xor 1).toByte() }, 50f, 25f, inspect = true)
        }
        assertEquals("WMF: Placeable header checksum does not match", checksumError.message)
        for ((offset, value) in listOf(22 to 2, 24 to 10, 26 to 0x100, 28 to 1, 32 to 0, 34 to 2, 38 to 1)) {
            val data = fixture()
            ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putShort(offset, value.toShort())
            val failure = assertThrows(WmfFailure::class.java) { picture.decode(data, 50f, 25f, inspect = true) }
            assertEquals("WMF: Invalid standard header", failure.message)
        }
        val records = records().toMutableList()
        for (recordWords in listOf(2, Int.MAX_VALUE)) {
            val data = file(records)
            ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putInt(40, recordWords)
            val failure = assertThrows(WmfFailure::class.java) { picture.decode(data, 50f, 25f, inspect = true) }
            assertTrue(failure.message.orEmpty().contains("Invalid record size"))
        }
        val beyondEof = file(records + listOf(record(0)))
        val failure = assertThrows(WmfFailure::class.java) { picture.decode(beyondEof, 50f, 25f, inspect = true) }
        assertTrue(failure.message.orEmpty().contains("Invalid end record"))
    }

    @Test
    fun `record playback requires a complete object table and bounded closed polygons`() {
        val picture = PlaceableWmfPicture(GenerationContext())
        val invalid = listOf(
            Triple(0, record(0x0103, 7), "anisotropic mapping"),
            Triple(0, record(0x020b, -20, -10), "Window origin"),
            Triple(1, record(0x020b, -20, -11), "Window origin"),
            Triple(2, record(0x020c, 50, 99), "Window size"),
            Triple(3, record(0x0106, 3), "fill rule"),
            Triple(4, record(0x02fc, 0, 0x5427, 256, 0), "solid brushes"),
            Triple(4, record(0x02fc, 0, 0x5427, 0x25, 1), "solid brushes"),
            Triple(5, record(0x012d, 1), "Unknown graphics object"),
            Triple(6, record(0x02fa, 4, 0, 0, 0, 0), "null pens"),
            Triple(6, record(0x02fa, 5, 1, 0, 0, 0), "null pens"),
            Triple(7, record(0x012d, 2), "graphics object index"),
            Triple(7, record(0x012d, 0), "filled-polygon state"),
            Triple(8, record(0x0538, 0, 0), "polygon count"),
            Triple(8, record(0x0538, 1, 2, 0, 0, 1, 1), "polygon point inventory"),
            Triple(8, record(0x0538, 1, 3, 0, 0, 1, 1), "polygon point inventory"),
            Triple(8, record(0x0538, 1, 3, 0, 31, 1, 1, 0, 0), "leaves its placeable frame"),
        )
        for ((index, command, detail) in invalid) {
            val data = file(records().toMutableList().apply { this[index] = command })
            val failure = assertThrows(WmfFailure::class.java) { picture.decode(data, 50f, 25f, inspect = true) }
            assertTrue(failure.message.orEmpty().contains(detail), failure.message)
        }
        val winding = file(records().toMutableList().apply { this[3] = record(0x0106, 2) })
        val rendered = requireNotNull(picture.decode(winding, 50f, 25f, inspect = false))
        assertEquals(0xff275425.toInt(), ImageIO.read(ByteArrayInputStream(rendered)).getRGB(100, 50))
        for ((width, height) in listOf(Float.NaN to 25f, 50f to Float.POSITIVE_INFINITY, 50f to 0f, 800f to 800f)) {
            assertThrows(GenerationException::class.java) { picture.decode(fixture(), width, height, inspect = true) }
        }
    }

    private fun fixture(windowY: Int = 50, brushStyle: Int = 0, drawingCode: Int = 0x0538, rightEdge: Int = 90): ByteArray {
        return file(records(windowY, brushStyle, drawingCode, rightEdge))
    }

    private fun records(windowY: Int = 50, brushStyle: Int = 0, drawingCode: Int = 0x0538, rightEdge: Int = 90) =
        listOf(
            record(0x0103, 8), record(0x020b, -20, -10), record(0x020c, windowY, 100), record(0x0106, 1),
            record(0x02fc, brushStyle, 0x5427, 0x0025, 0), record(0x012d, 0),
            record(0x02fa, 5, 0, 0, 0, 0), record(0x012d, 1),
            record(drawingCode, 2, 4, 4, -10, -20, rightEdge, -20, rightEdge, 30, -10, 30,
                20, -5, 60, -5, 60, 15, 20, 15),
            record(0x01f0, 0), record(0x01f0, 1), record(0),
        )
    private fun file(records: List<ByteArray>): ByteArray {
        val size = 40 + records.sumOf { it.size }
        val data = buffer(size)
        data.putInt(0x9ac6cdd7.toInt()).putShort(0).putShort(-10).putShort(-20).putShort(90).putShort(30)
            .putShort(288).putInt(0)
        data.putShort(checksum(data)).putShort(1).putShort(9).putShort(0x300).putInt((size - 22) / 2)
            .putShort(2).putInt(records.maxOf { it.size } / 2).putShort(0)
        records.forEach { data.put(it) }
        return data.array()
    }

    private fun checksum(data: ByteBuffer): Short =
        (0 until 20 step 2).fold(0) { sum, offset -> sum xor (data.getShort(offset).toInt() and 0xffff) }.toShort()

    private fun record(command: Int, vararg values: Int): ByteArray {
        val buffer = buffer(6 + values.size * 2).putInt(3 + values.size).putShort(command.toShort())
        values.forEach { buffer.putShort(it.toShort()) }
        return buffer.array()
    }

    private fun buffer(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
}
