package dev.nuaforma.docx.pdf.ownengine

import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReadException
import dev.nuaforma.pdf.PdfEngine
import dev.nuaforma.pdf.PdfFont
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfSemanticRole
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativeCustomContentsTest {
    private fun source(paper: String, selector: String, additionalBody: String = ""): ByteArray {
        val original = requireNotNull(javaClass.getResourceAsStream("/own-engine-references/$paper/source.docx")).use { it.readBytes() }
        val parts = PdfFixture.unzip(original).toMutableMap()
        val document = "word/document.xml"
        val xml = parts.getValue(document).decodeToString()
        val heading = """<w:p><w:pPr><w:pStyle w:val="Heading1"/><w:pageBreakBefore/></w:pPr><w:r><w:t>Ordinary Heading</w:t></w:r></w:p>"""
        val first = """<w:p><w:pPr><w:pStyle w:val="OtherDetail"/><w:pageBreakBefore/></w:pPr><w:r><w:t>Custom Entry</w:t></w:r></w:p>"""
        val inherited = """<w:p><w:pPr><w:pStyle w:val="DerivedDetail"/></w:pPr><w:r><w:t>Derived Detail</w:t></w:r></w:p>"""
        val marker = """<w:p><w:fldSimple w:instr="$selector"><w:r><w:t>STALE TABLE</w:t></w:r></w:fldSimple></w:p>"""
        parts[document] = (xml.substringBefore("<w:body>") + "<w:body>" + marker + first + inherited + heading + additionalBody +
            "<w:sectPr>" + xml.substringAfter("<w:sectPr>")).toByteArray()
        val styles = "word/styles.xml"
        val custom = """<w:style w:type="paragraph" w:styleId="OtherDetail"><w:name w:val="Other Detail"/><w:basedOn w:val="Normal"/></w:style>"""
        val subtype = """<w:style w:type="paragraph" w:styleId="DerivedDetail"><w:name w:val="Derived Detail"/><w:basedOn w:val="OtherDetail"/></w:style>"""
        parts[styles] = parts.getValue(styles).decodeToString().replace("</w:styles>", "$custom$subtype</w:styles>").toByteArray()
        return PdfFixture.zip(parts)
    }

    private fun fonts() = listOf("regular" to "Regular", "bold" to "Bold", "italic" to "Italic").map { (id, face) ->
        PdfFont(id, requireNotNull(javaClass.getResourceAsStream("/own-engine-fonts/LiberationSans-$face.ttf")).use { it.readBytes() })
    }

    @Test
    fun `contents select the effective paragraph style without adding a PDF heading`() {
        for (paper in listOf("a4", "letter")) for (both in listOf(false, true)) {
            val outline = if (both) """\o &quot;1-1&quot;""" else ""
            val model = OwnEngineDocxReader().read(source(paper, """TOC $outline \h \t &quot;other detail;2&quot;"""))
            val paragraphs = model.blocks.filterIsInstance<PdfParagraph>()
            val contents = requireNotNull(paragraphs.first().contents)
            val custom = requireNotNull(paragraphs[1].semantics)
            val heading = requireNotNull(paragraphs[3].semantics)
            assertEquals(PdfSemanticRole.PARAGRAPH, custom.role)
            assertEquals(PdfSemanticRole.HEADING, heading.role)
            assertEquals(if (both) mapOf(custom.id to 1, heading.id to 0) else mapOf(custom.id to 1), contents.entryLevels)

            Loader.loadPDF(PdfEngine().render(model, fonts())).use { pdf ->
                assertEquals(3, pdf.numberOfPages)
                val text = PDFTextStripper().apply { endPage = 1 }.getText(pdf)
                assertTrue(text.contains("Custom Entry") && text.contains('2'))
                assertEquals(both, text.contains("Ordinary Heading"))
                assertFalse(text.contains("Derived Detail") || text.contains("STALE TABLE"))
                val destinations = pdf.documentCatalog.names.dests.names
                assertEquals(1, destinations.getValue(custom.id).retrievePageNumber())
                assertEquals(2, destinations.getValue(heading.id).retrievePageNumber())
                assertEquals("Ordinary Heading", pdf.documentCatalog.documentOutline.firstChild.title)
                assertTrue(pdf.getPage(0).annotations.isNotEmpty())
            }
        }
    }

    @Test
    fun `contents use style levels before direct outlines and honor the direct outline switch`() {
        fun outlined(text: String, style: String = "", level: Int? = null): String {
            val outline = level?.let { """<w:outlineLvl w:val="$it"/>""" }.orEmpty()
            val declared = style.takeIf { it.isNotEmpty() }?.let { """<w:pStyle w:val="$it"/>""" }.orEmpty()
            return """<w:p><w:pPr>$declared$outline</w:pPr><w:r><w:t>$text</w:t></w:r></w:p>"""
        }
        val body = outlined("Direct One", level = 0) + outlined("Style Two Direct One", "Heading2", 0) +
            outlined("Direct Two", level = 1)
        val reader = OwnEngineDocxReader()
        for (maximum in 1..2) for (includeDirect in listOf(false, true)) {
            val directSwitch = if (includeDirect) """\u""" else ""
            val model = reader.read(source("a4", """TOC \o &quot;1-$maximum&quot; \h $directSwitch""", body))
            val paragraphs = model.blocks.filterIsInstance<PdfParagraph>()
            val expected = buildMap {
                put(requireNotNull(paragraphs[3].semantics).id, 0)
                if (includeDirect) put(requireNotNull(paragraphs[4].semantics).id, 0)
                if (maximum == 2) put(requireNotNull(paragraphs[5].semantics).id, 1)
                if (maximum == 2 && includeDirect) put(requireNotNull(paragraphs[6].semantics).id, 1)
            }
            assertEquals(expected, requireNotNull(paragraphs.first().contents).entryLevels)
            assertEquals(0, paragraphs[5].semantics?.level)
        }
    }

    @Test
    fun `blank styled headings keep their body formatting without becoming entries`() {
        val style = """<w:pPr><w:pStyle w:val="Heading2"/></w:pPr>"""
        val blankHeadings = "<w:p>$style</w:p>" + """<w:p>$style<w:r><w:t xml:space="preserve">  </w:t></w:r></w:p>""" +
            "<w:p>$style<w:r><w:br/></w:r></w:p>"
        val directBody = """<w:p><w:pPr><w:outlineLvl w:val="0"/></w:pPr><w:r><w:t>Direct Body Heading</w:t></w:r></w:p>"""
        val model = OwnEngineDocxReader().read(source("a4", """TOC \o &quot;1-2&quot;""", blankHeadings + directBody))
        val paragraphs = model.blocks.filterIsInstance<PdfParagraph>()
        assertEquals(8, paragraphs.size)
        assertEquals(listOf(1, 1, 1), paragraphs.subList(4, 7).map { it.semantics?.level })
        assertEquals(mapOf(requireNotNull(paragraphs[3].semantics).id to 0), paragraphs.first().contents?.entryLevels)
        Loader.loadPDF(PdfEngine().render(model, fonts())).use { pdf ->
            val text = PDFTextStripper().apply { endPage = 1 }.getText(pdf)
            assertTrue(text.contains("Ordinary Heading"), text)
            assertFalse(text.contains("Direct Body Heading"), text)
        }
    }

    @Test
    fun `custom contents preserve the page sequence line spacing policy`() {
        val parts = PdfFixture.unzip(source("a4", """TOC \t &quot;Other Detail;2&quot;""")).toMutableMap()
        val relationships = "word/_rels/document.xml.rels"
        val settingsRelation = """<Relationship Id="rIdSpacingSettings" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/>"""
        parts[relationships] = parts.getValue(relationships).decodeToString()
            .replace("</Relationships>", "$settingsRelation</Relationships>").toByteArray()
        val types = "[Content_Types].xml"
        val settingsType = """<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/>"""
        parts[types] = parts.getValue(types).decodeToString().replace("</Types>", "$settingsType</Types>").toByteArray()
        parts["word/settings.xml"] = """<w:settings xmlns:w="${PdfFixture.W}"><w:compat><w:suppressBottomSpacing/></w:compat></w:settings>""".toByteArray()
        val model = OwnEngineDocxReader().read(PdfFixture.zip(parts))
        assertTrue(model.pageSequences.single().suppressExactBottomLeading)
        assertNotNull(model.blocks.filterIsInstance<PdfParagraph>().first().contents)
    }

    @Test
    fun `contents capitalization keeps page numbers and heading text in their original formatting`() {
        for (paper in listOf("a4", "letter")) for (property in listOf("caps", "smallCaps")) {
            val selector = """TOC \o &quot;1-1&quot; \h"""
            val parts = PdfFixture.unzip(source(paper, selector)).toMutableMap()
            val styles = "word/styles.xml"
            val original = parts.getValue(styles).decodeToString()
            val tocStyle = Regex("""<w:style\b[^>]*w:styleId="TOC1"[^>]*>.*?</w:style>""", RegexOption.DOT_MATCHES_ALL)
            assertNotNull(tocStyle.find(original))
            parts[styles] = original.replace(tocStyle) { match ->
                val format = """<w:$property/>"""
                if (match.value.contains("<w:rPr>")) match.value.replace("<w:rPr>", "<w:rPr>$format")
                else match.value.replace("</w:style>", "<w:rPr>$format</w:rPr></w:style>")
            }.toByteArray()

            val model = OwnEngineDocxReader().read(PdfFixture.zip(parts))
            Loader.loadPDF(PdfEngine().render(model, fonts())).use { pdf ->
                val positions = mutableListOf<TextPosition>()
                val contents = object : PDFTextStripper() {
                    override fun writeString(text: String, textPositions: List<TextPosition>) {
                        positions += textPositions
                        super.writeString(text, textPositions)
                    }
                }.apply { endPage = 1 }.getText(pdf)
                assertTrue(contents.replace(Regex("""\s+"""), "").contains("ORDINARYHEADING"), contents)
                val first = positions.first { it.unicode == "O" }.fontSizeInPt
                val lower = positions.first { it.unicode == "R" }.fontSizeInPt
                val number = positions.last { it.unicode == "3" }.fontSizeInPt
                assertEquals(first, number)
                if (property == "smallCaps") assertTrue(lower < first) else assertEquals(first, lower)
                assertTrue(pdf.getPage(0).annotations.isNotEmpty())
                assertEquals("Ordinary Heading", pdf.documentCatalog.documentOutline.firstChild.title)
            }
        }
    }

    @Test
    fun `unknown paragraph styles and used entry levels without formatting reject`() {
        val reader = OwnEngineDocxReader()
        assertThrows(NativeDocxReadException::class.java) {
            reader.read(source("a4", """TOC \t &quot;Missing,1&quot;"""))
        }
        assertThrows(NativeDocxReadException::class.java) {
            reader.read(source("a4", """TOC \o &quot;1-2&quot; \t &quot;Other Detail,9&quot;"""))
        }
    }
}
