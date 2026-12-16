package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.PdfMargins
import dev.nuaforma.pdf.PdfRectangularWrapInsets
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WordImageWrapContourTest {
    private val xml = ConversionXml(GenerationContext())
    private val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private val rectangle = """<wp:wrapPolygon edited="0"><wp:start x="1000" y="1200"/>
        <wp:lineTo x="1000" y="4800"/><wp:lineTo x="15000" y="4800"/>
        <wp:lineTo x="15000" y="1200"/><wp:lineTo x="1000" y="1200"/></wp:wrapPolygon>"""

    private fun read(content: String, side: String = "bothSides"): XmlElement =
        xml.read("""<wp:wrapTight xmlns:wp="$wp" wrapText="$side">$content</wp:wrapTight>""".toByteArray())

    private fun bottom(markup: XmlElement): Float = WordImageWrapContour.bottom(markup) { _, message ->
        throw IllegalArgumentException(message)
    }

    @Test
    fun measuredContourUsesTheImageCoordinateScale() {
        assertEquals(4800f / 21600f, bottom(read(rectangle)), .0001f)
    }

    @Test
    fun incorrectNamespaceGeometryAndScopeAreRejected() {
        for (markup in listOf(read(rectangle, "left"),
            read(rectangle.replace("4800", "21601")),
            read(rectangle.replace("""<wp:lineTo x="1000" y="1200"/>""", "")),
            read(rectangle.replace("""edited="0"""", """edited="other"""")),
            read(rectangle.replace("""<wp:lineTo x="15000" y="4800"/>""", """<wp:start x="15000" y="4800"/>""")))) {
            assertThrows(IllegalArgumentException::class.java) { bottom(markup) }
        }
    }

    private val vertices = listOf(2160 to 4320, 19440 to 4320, 19440 to 17280, 2160 to 17280, 2160 to 4320)
    private val source = wrap(vertices)

    @Test
    fun `wrapping margins and bottom are independent of contour winding and start position`() {
        val reordered = vertices.drop(1) + vertices[1]
        for (points in listOf(vertices, vertices.reversed(), reordered)) {
            val node = xml.read(wrap(points).toByteArray())
            assertEquals(PdfMargins(10f, 10f, 10f, 10f), WordImageWrapContour.rectangle(node, 100f, 50f, ::reject))
            assertEquals(.8f, WordImageWrapContour.bottom(node, ::reject))
        }
    }

    @Test
    fun `closed nonrectangular contours remain usable only for measuring their bottom`() {
        val triangle = listOf(2160 to 4320, 19440 to 4320, 2160 to 17280, 2160 to 4320)
        val node = xml.read(wrap(triangle).toByteArray())
        assertEquals(.8f, WordImageWrapContour.bottom(node, ::reject))
        assertRejected(wrap(triangle), "rectangular outline")
        assertRejected(wrap(vertices + vertices.drop(1)), "rectangular outline")
        assertRejected(wrap(listOf(0 to 0, 0 to 100, 0 to 200, 0 to 0)), "rectangular outline")
    }

    @Test
    fun `a saved convex body picture can extend slightly past its left edge`() {
        val points = listOf(4000 to 1200, 13000 to 1200, 21000 to 17000, -200 to 17000, 4000 to 1200)
        val saved = wrap(points).replace("""edited="true"""", """edited="0"""")
        val contour = requireNotNull(WordImageWrapContour.convexBodyPicture(xml.read(saved.toByteArray()), ::reject))
        assertEquals(-200f / 21600f, contour.points.minOf { it.x }, .0001f)
        assertEquals(17000f / 21600f, contour.points.maxOf { it.y }, .0001f)
        assertEquals(null, WordImageWrapContour.convexBodyPicture(read(rectangle), ::reject))
        for (invalid in listOf(wrap(points), saved.replace("-200", "-217"), saved.replace("21000", "21601"))) {
            assertThrows(NativeDocxReadException::class.java) {
                WordImageWrapContour.convexBodyPicture(xml.read(invalid.toByteArray()), ::reject)
            }
        }
    }

    @Test
    fun `only saved rectangular frame contours can extend slightly beyond the nominal extent`() {
        fun rectangle(left: Int, right: Int) =
            wrap(listOf(left to 0, right to 0, right to 21711, left to 21711, left to 0))
        val saved = rectangle(0, 21623).replace("""edited="true"""", """edited="0"""")
        val node = xml.read(saved.toByteArray())
        val frame = WordImageWrapContour.frameRectangle(node, ::reject)
        assertEquals(PdfRectangularWrapInsets(0f, 0f, 0f, 0f), frame.insets)
        assertEquals(23f / 21600f, frame.extraRight, .0001f)
        assertEquals(111f / 21600f, frame.extraBottom, .0001f)
        assertThrows(NativeDocxReadException::class.java) { WordImageWrapContour.rectangle(node, 100f, 50f, ::reject) }
        for (invalid in listOf(rectangle(0, 21623), saved.replace("21623", "21817"),
            rectangle(200, 21623).replace("""edited="true"""", """edited="0""""))) {
            val invalidNode = xml.read(invalid.toByteArray())
            assertThrows(NativeDocxReadException::class.java) { WordImageWrapContour.frameRectangle(invalidNode, ::reject) }
        }
    }

    @Test
    fun `malformed wrapping records fail with their contour-specific diagnostic`() {
        val polygon = "<wp:wrapPolygon edited=\"true\">"
        val first = "<wp:start x=\"2160\" y=\"4320\"/>"
        val invalid = listOf(
            source.replace("wrapText=", "other=") to "wrapping properties",
            source.replace("bothSides", "left") to "wrapping properties",
            source.replace(">$polygon", ">text$polygon") to "wrapping properties",
            source.replaceFirst(">"," extra=\"0\">") to "wrapping properties",
            wrap(emptyList()).replace("$polygon</wp:wrapPolygon>", "") to "wrapping contour",
            source.replace("wp:wrapPolygon", "f:wrapPolygon") to "wrapping contour",
            source.replace("wp:wrapPolygon", "wp:polygon") to "wrapping contour",
            source.replace("edited=", "f:edited=") to "wrapping contour",
            source.replace("edited=", "newName=") to "wrapping contour",
            source.replace("edited=\"true\"", "edited=\"maybe\"") to "wrapping contour",
            source.replace(polygon, "$polygon text") to "wrapping contour",
            wrap(vertices.take(3)) to "point count",
            wrap(List(129) { 0 to 0 }) to "point count",
            source.replace(first, first.replace("wp:start", "f:start")) to "contour vertex",
            source.replace(first, first.replace("wp:start", "wp:lineTo")) to "contour vertex",
            source.replace(first, first.replace(" y=\"4320\"", "")) to "contour vertex",
            source.replace(first, first.replace("/>", "><wp:lineTo/></wp:start>")) to "contour vertex",
            source.replace(first, first.replace("/>", ">text</wp:start>")) to "contour vertex",
            source.replace(first, first.replace("2160", "-1")) to "exceeds the image extent",
            source.replace(first, first.replace("2160", "21601")) to "exceeds the image extent",
            source.replace(first, first.replace("2160", "text")) to "exceeds the image extent",
            source.replace(first, first.replace("x=", "f:x=")) to "exceeds the image extent",
            wrap(vertices.dropLast(1)) to "closed polygon",
            wrap(listOf(0 to 0, 1 to 0, 1 to 0, 0 to 0)) to "closed polygon",
        )
        for ((value, message) in invalid) {
            assertTrue(value != source, message)
            assertRejected(value, message)
        }
    }

    private fun assertRejected(source: String, message: String) {
        val node = xml.read(source.toByteArray())
        val error = assertThrows(NativeDocxReadException::class.java) {
            WordImageWrapContour.rectangle(node, 100f, 50f, ::reject)
        }
        assertTrue(error.message.orEmpty().contains(message), error.message)
    }

    private fun wrap(points: List<Pair<Int, Int>>): String {
        val elements = points.mapIndexed { index, (x, y) ->
            val name = if (index == 0) "start" else "lineTo"
            """<wp:$name x="$x" y="$y"/>"""
        }.joinToString("")
        return """<wp:wrapTight xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
            xmlns:f="urn:foreign" wrapText="bothSides"><wp:wrapPolygon edited="true">$elements</wp:wrapPolygon></wp:wrapTight>"""
    }

    private fun reject(node: XmlElement, message: String): Nothing =
        throw NativeDocxReadException(message, node.name.localPart)
}
