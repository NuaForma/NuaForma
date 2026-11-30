package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativeDocxBookmarksTest {
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val start = """<w:bookmarkStart w:id="1" w:name="Target"/>"""
    private val end = """<w:bookmarkEnd w:id="1"/>"""
    private val text = "<w:r><w:t>Target text</w:t></w:r>"

    private fun normalize(body: String): XmlElement {
        val context = GenerationContext()
        val root = ConversionXml(context).read("""<w:body xmlns:w="$word">$body</w:body>""".toByteArray())
        NativeDocxBookmarks(context).normalize(root, {}, { throw IllegalArgumentException(it) })
        return root
    }

    @Test
    fun `body boundaries preserve paragraph properties text order and the existing paragraph count`() {
        val root = normalize("$start<w:p><w:pPr/>$text</w:p>$end<w:sectPr/>")
        assertEquals(listOf("p", "sectPr"), root.elements().map { it.name.localPart })
        assertEquals(listOf("pPr", "bookmarkStart", "r", "bookmarkEnd"), root.elements().first().elements().map { it.name.localPart })
        val inlineStart = normalize("<w:p>$start$text</w:p>$end<w:sectPr/>")
        assertEquals(listOf("bookmarkStart", "r", "bookmarkEnd"), inlineStart.elements().first().elements().map { it.name.localPart })
    }

    @Test
    fun `table boundary ends and collapsed boundary pairs retain their order without empty paragraphs`() {
        val root = normalize("$start<w:tbl><w:tr><w:tc><w:p>$text</w:p></w:tc></w:tr></w:tbl>$end<w:sectPr/>")
        val paragraph = root.descendants().single { it.name.localPart == "p" }
        assertEquals(listOf("bookmarkStart", "r", "bookmarkEnd"), paragraph.elements().map { it.name.localPart })
        val collapsed = normalize("<w:p>$text</w:p>$start$end<w:p>$text</w:p><w:sectPr/>")
        assertEquals(2, collapsed.elements().count { it.name.localPart == "p" })
        assertEquals(listOf("bookmarkStart", "bookmarkEnd", "r"), collapsed.elements()[1].elements().map { it.name.localPart })
    }

    @Test
    fun `malformed unmatched duplicate and misplaced body boundaries fail at a concrete node`() {
        for (body in listOf("$end<w:p>$text</w:p>", "$start<w:p>$text</w:p>",
            "$start$start<w:p>$text</w:p>$end", "$start<w:p>$text</w:p>$end$end",
            "$start<w:p>$text</w:p>${end.replace("1", "-1")}",
            "${start.replace("/>", " extra=\"1\"/>")}<w:p>$text</w:p>$end",
            "$start<w:p>$text</w:p>${end.replace("/>", ">text</w:bookmarkEnd>")}",
            "<w:p>$start$text</w:p><w:sectPr/>$end",
            "<w:p>$text</w:p>$start$end<w:sectPr/>")) {
            assertThrows(IllegalArgumentException::class.java, { normalize(body) }, body)
        }
    }


    @Test
    fun `original table ending markers are validated without changing valid source`() {
        val context = GenerationContext()
        val xml = ConversionXml(context)
        val body = "<w:p>$start$text</w:p><w:tbl>$end<w:tr><w:tc><w:p>$text</w:p></w:tc></w:tr></w:tbl>"
        val root = xml.read("""<w:body xmlns:w="$word">$body</w:body>""".toByteArray())
        val before = xml.write(root)
        NativeDocxBookmarks(context).validateSource(root, {}, { error(it) })
        assertArrayEquals(before, xml.write(root))
        for (invalid in listOf(end.replace("/>", " extra=\"1\"/>"), end.replace("/>", ">text</w:bookmarkEnd>"))) {
            val changed = xml.read("""<w:body xmlns:w="$word">${body.replace(end, invalid)}</w:body>""".toByteArray())
            var focused: XmlElement? = null
            assertThrows(IllegalArgumentException::class.java) {
                NativeDocxBookmarks(context).validateSource(changed, { focused = it }, { throw IllegalArgumentException(it) })
            }
            assertEquals("bookmarkEnd", focused?.name?.localPart)
        }
    }


    @Test
    fun `a leading cell bookmark end attaches to the existing paragraph and remains a block range`() {
        val context = GenerationContext()
        val xml = ConversionXml(context)
        val body = "<w:p>$start$text</w:p><w:tbl><w:tr><w:tc><w:tcPr/>$end<w:p><w:pPr/>$text</w:p></w:tc></w:tr></w:tbl>"
        val root = xml.read("""<w:body xmlns:w="$word">$body</w:body>""".toByteArray())
        val bookmarks = NativeDocxBookmarks(context)
        val original = xml.write(root)
        bookmarks.validateSource(root, {}, { throw IllegalArgumentException(it) })
        assertArrayEquals(original, xml.write(root))
        assertEquals(setOf("Target"), bookmarks.normalize(root, {}, { throw IllegalArgumentException(it) }))
        val cell = root.descendants().single { it.name.localPart == "tc" }
        assertEquals(listOf("tcPr", "p"), cell.elements().map { it.name.localPart })
        assertEquals(listOf("pPr", "bookmarkEnd", "r"), cell.elements().last().elements().map { it.name.localPart })
        assertThrows(IllegalArgumentException::class.java) {
            normalize(body.replace("$end<w:p><w:pPr/>$text</w:p>", "<w:p><w:pPr/>$text</w:p>$end"))
        }
        assertThrows(IllegalArgumentException::class.java) { normalize(body.replace("$start$text", text)) }
    }

    @Test
    fun `interior cell bookmark ends attach to the preceding paragraph in source order`() {
        val context = GenerationContext()
        val xml = ConversionXml(context)
        val otherStart = """<w:bookmarkStart w:id="2" w:name="Other"/>"""
        val otherEnd = """<w:bookmarkEnd w:id="2"/>"""
        val body = "<w:tbl><w:tr><w:tc><w:tcPr/><w:p>$start$otherStart$text</w:p>$otherEnd$end<w:p>$text</w:p></w:tc></w:tr></w:tbl>"
        val root = xml.read("""<w:body xmlns:w="$word">$body</w:body>""".toByteArray())
        val bookmarks = NativeDocxBookmarks(context)
        val before = xml.write(root)
        bookmarks.validateSource(root, {}, { throw IllegalArgumentException(it) })
        assertArrayEquals(before, xml.write(root))
        assertEquals(setOf("Target", "Other"), bookmarks.normalize(root, {}, { throw IllegalArgumentException(it) }))

        val paragraphs = root.descendants().filter { it.name.localPart == "p" }.toList()
        val first = paragraphs.first().elements()
        assertEquals(listOf("bookmarkStart", "bookmarkStart", "r", "bookmarkEnd", "bookmarkEnd"), first.map { it.name.localPart })
        assertEquals(listOf("2", "1"), first.takeLast(2).map { it.attribute(word, "id") })
        assertEquals(listOf("r"), paragraphs.last().elements().map { it.name.localPart })
        assertThrows(IllegalArgumentException::class.java) {
            normalize(body.replace("$otherEnd$end<w:p>$text</w:p>", "$otherEnd$end<w:tbl/><w:p>$text</w:p>"))
        }
    }


    @Test
    fun `a collapsed boundary between row cells keeps its destination with the next cell`() {
        val cell = "<w:tc><w:tcPr/><w:p><w:pPr/>$text</w:p></w:tc>"
        val row = "<w:tbl><w:tr>$cell$start$end$cell</w:tr></w:tbl>"
        val root = normalize(row)
        val p = root.descendants().filter { it.name.localPart == "p" }.toList()
        assertEquals(listOf("pPr", "r"), p[0].elements().map { it.name.localPart })
        assertEquals(listOf("pPr", "bookmarkStart", "bookmarkEnd", "r"), p[1].elements().map { it.name.localPart })
        assertThrows(IllegalArgumentException::class.java) {
            normalize("<w:tbl><w:tr>$start$cell$end$cell</w:tr></w:tbl>")
        }
        assertThrows(IllegalArgumentException::class.java) {
            normalize("<w:tbl><w:tr>$cell$start$end<w:tc><w:tbl/>$cell</w:tc></w:tr></w:tbl>")
        }
    }

}
