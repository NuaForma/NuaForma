package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.contracts.GenerationLogging
import dev.nuaforma.contracts.LoggingMode
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.pdf.PdfBodyColumns
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfPageBreak
import dev.nuaforma.pdf.PdfPageNumber
import dev.nuaforma.pdf.PdfTextBox
import dev.nuaforma.pdf.PdfPageSequence
import dev.nuaforma.pdf.PdfParagraph
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordSectionMetadataTest {
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val xml = ConversionXml(GenerationContext())

    private fun source(content: String) = xml.read("<w:sectPr xmlns:w=\"$word\" xmlns:x=\"urn:unknown\">$content<w:pgSz w:w=\"11906\" w:h=\"16838\"/></w:sectPr>".toByteArray())

    private fun rejected(content: String) = assertThrows(NativeDocxReadException::class.java) {
        WordSectionMetadata.validateSource(source(content)) { _, message -> throw NativeDocxReadException(message, "word/document.xml") }
    }

    @Test
    fun `original valid section settings remain byte equivalent before serialization`() {
        for (start in listOf("nextPage", "continuous", "oddPage", "evenPage", "nextColumn")) {
            val root = source("<w:type w:val=\"$start\"/><w:formProt w:val=\"true\"/>")
            val original = xml.write(root)
            WordSectionMetadata.validateSource(root) { _, message -> throw NativeDocxReadException(message, "word/document.xml") }
            assertArrayEquals(original, xml.write(root))
        }
    }

    @Test
    fun `every qualified protection spelling is inert in the private render view`() {
        for (value in listOf(null, "0", "1", "false", "true", "off", "on")) {
            val root = source("<w:type w:val=\"continuous\"/><w:formProt${value?.let { " w:val=\"$it\"" }.orEmpty()}/>")
            WordSectionMetadata.normalizeForms(root) { _, message -> throw NativeDocxReadException(message, "word/document.xml") }
            assertEquals(listOf("type", "pgSz"), root.elements().map { it.name.localPart })
            assertEquals("continuous", root.elements().first().attribute(word, "val"))
            assertEquals("11906", root.elements().last().attribute(word, "w"))
        }
    }

    @Test
    fun `unknown malformed or duplicate protection settings reject`() {
        for (content in listOf("<x:formProt w:val=\"1\"/>", "<w:formProt w:val=\"yes\"/>", "<w:formProt w:val=\"TRUE\"/>", "<w:formProt x:val=\"1\"/>",
            "<w:formProt extra=\"1\"/>", "<w:formProt>text</w:formProt>", "<w:formProt><w:b/></w:formProt>",
            "<w:formProt/><w:formProt w:val=\"0\"/>")) rejected(content)
    }

    @Test
    fun `missing unknown or ambiguous section start metadata rejects`() {
        for (content in listOf("<x:type w:val=\"continuous\"/>", "<w:type/>", "<w:type w:val=\"continuous\" extra=\"1\"/>", "<w:type x:val=\"continuous\"/>",
            "<w:type w:val=\"unknown\"/>", "<w:type w:val=\"continuous\">text</w:type>",
            "<w:type w:val=\"continuous\"/><w:type w:val=\"nextPage\"/>")) rejected(content)
    }

    @Test
    fun `column diagnostics identify the column setting rather than the whole section`() {
        fun read(columns: String): PdfBodyColumns? {
            val parts = PdfFixture.parts()
            val name = "word/document.xml"
            parts[name] = parts.getValue(name).decodeToString().replace("</w:sectPr>", "$columns</w:sectPr>").toByteArray()
            val context = GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT))
            return NativeDocxReader(context) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).pageSequences.single().bodyColumns
        }

        assertNull(read("""<w:cols w:num="1" w:sep="0"/>"""))
        assertNull(read("""<w:cols w:equalWidth="0"><w:col w:w="9360"/></w:cols>"""))
        assertNull(read("""<w:cols w:num="1" w:equalWidth="0"><w:col w:w="9359"/></w:cols>"""))
        assertEquals(PdfBodyColumns(2, 18f), read("""<w:cols w:num="2" w:space="360"/>"""))
        assertEquals(PdfBodyColumns(3, 0f), read("""<w:cols w:num="3" w:space="0" w:equalWidth="on"/>"""))
        assertEquals(PdfBodyColumns(2, 20f, firstWidth = 150f),
            read("""<w:cols w:num="2" w:equalWidth="0"><w:col w:w="3000" w:space="400"/><w:col w:w="5960"/></w:cols>"""))
        val cases = mapOf(
            """<w:cols w:num="2" w:sep="1" w:equalWidth="0"><w:col w:w="3000" w:space="400"/><w:col w:w="5960"/></w:cols>""" to
                "Multiple text columns in a Word section are not supported",
            """<w:cols w:num="2" w:equalWidth="0"><w:col w:w="3000" w:space="400"/><w:col w:w="4960"/></w:cols>""" to
                "Saved column widths and gap do not match the page body",
            """<w:cols w:num="2"/>""" to "Multiple text columns in a Word section are not supported",
            """<w:cols w:num="2" w:equalWidth="0"><w:col w:w="4000"/><w:col w:w="5000"/></w:cols>""" to
                "Multiple text columns in a Word section are not supported",
            """<w:cols w:num="1" w:equalWidth="0"><w:col w:w="5000"/></w:cols>""" to
                "One saved column must match the page body width",
            """<w:cols w:num="1" w:equalWidth="0"><w:col w:w="9360" w:space="200"/></w:cols>""" to
                "Custom Word section column settings are not supported",
            "<w:cols/><w:cols/>" to "Invalid Word section column settings"
        )
        for ((columns, message) in cases) {
            val error = assertThrows(NativeDocxReadException::class.java) { read(columns) }
            assertEquals(message, error.message)
            assertEquals("word/document.xml", error.part)
            assertEquals("cols", error.sourceRoute.last().first.localPart)
        }
    }

    @Test
    fun `a blank continuous section marker does not consume a line before the columns`() {
        val parts = PdfFixture.parts()
        val name = "word/document.xml"
        val source = parts.getValue(name).decodeToString()
        val geometry = requireNotNull(Regex("<w:sectPr>.*?</w:sectPr>", RegexOption.DOT_MATCHES_ALL).find(source)).value
        val prefix = """<w:p><w:r><w:t>Full width opening</w:t></w:r></w:p>"""
        val blank = """<w:p><w:pPr><w:keepNext/><w:spacing w:line="280" w:lineRule="exact"/>$geometry</w:pPr></w:p>"""
        val columns = geometry.replace("<w:sectPr>", """<w:sectPr><w:type w:val="continuous"/>""")
            .replace("</w:sectPr>", """<w:cols w:num="2" w:space="360"/></w:sectPr>""")
        parts[name] = source.replaceFirst(geometry, columns).replaceFirst("<w:body>", "<w:body>$prefix$blank").toByteArray()
        val sequence = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).pageSequences.single()
        assertEquals(2, sequence.blocks.size)
        assertEquals(PdfBodyColumns(2, 18f, firstBlockIndex = 1), sequence.bodyColumns)
    }

    @Test
    fun `continuous column tails are independent on either side of a next-page boundary`() {
        val parts = PdfFixture.parts()
        val name = "word/document.xml"
        val source = parts.getValue(name).decodeToString()
        val geometry = requireNotNull(Regex("<w:sectPr>.*?</w:sectPr>", RegexOption.DOT_MATCHES_ALL).find(source)).value
        val columns = geometry.replace("<w:sectPr>", """<w:sectPr><w:type w:val="continuous"/>""")
            .replace("</w:sectPr>",
                """<w:cols w:num="2" w:equalWidth="0"><w:col w:w="3000" w:space="400"/><w:col w:w="5960"/></w:cols></w:sectPr>""")
        val nextPage = geometry.replace("<w:sectPr>", """<w:sectPr><w:type w:val="nextPage"/>""")

        fun group(title: String, prefix: String): String = """
            <w:p><w:r><w:t>$title</w:t></w:r></w:p><w:p><w:pPr>$prefix</w:pPr></w:p>
            <w:p><w:r><w:t>Left</w:t></w:r></w:p>
            <w:p><w:r><w:br w:type="column"/><w:t>Right</w:t></w:r></w:p>
        """.trimIndent()

        val body = "<w:body>${group("First", geometry)}<w:p><w:pPr>$columns</w:pPr></w:p>${group("Second", nextPage)}$columns</w:body>"
        parts[name] = source.replace(Regex("<w:body>.*?</w:body>", RegexOption.DOT_MATCHES_ALL)) { body }.toByteArray()
        val sequences = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).pageSequences
        assertEquals(2, sequences.size)
        assertEquals(List(2) { PdfBodyColumns(2, 20f, firstBlockIndex = 1, firstWidth = 150f) },
            sequences.map { it.bodyColumns })
        assertEquals(listOf(3, 3), sequences.map { it.blocks.size })
    }

    @Test
    fun `an interior full-width continuous section keeps the page without printing its empty mark`() {
        val parts = PdfFixture.parts()
        val name = "word/document.xml"
        val source = parts.getValue(name).decodeToString()
        val geometry = requireNotNull(Regex("<w:sectPr>.*?</w:sectPr>", RegexOption.DOT_MATCHES_ALL).find(source)).value
        val continuous = geometry.replace("<w:sectPr>", """<w:sectPr><w:type w:val="continuous"/>""")
        val body = """<w:body>
            <w:p><w:r><w:t>Previous page</w:t></w:r></w:p><w:p><w:pPr>$geometry</w:pPr></w:p>
            <w:p><w:r><w:t>Before</w:t></w:r></w:p><w:p><w:pPr>$geometry</w:pPr></w:p>
            <w:p><w:r><w:t>After</w:t></w:r></w:p><w:p><w:pPr>$continuous</w:pPr></w:p>
            <w:p><w:r><w:t>Next page</w:t></w:r></w:p>$geometry</w:body>"""
        fun read(content: String): List<PdfPageSequence> {
            parts[name] = source.replace(Regex("<w:body>.*?</w:body>", RegexOption.DOT_MATCHES_ALL)) { content }.toByteArray()
            return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).pageSequences
        }
        val sequences = read(body)
        assertEquals(3, sequences.size)
        assertEquals(listOf("Before", "After"), sequences[1].blocks.map { block ->
            (block as PdfParagraph).runs.filterIsInstance<dev.nuaforma.pdf.PdfTextRun>().joinToString("") { it.text }
        })
        val vertical = body.replace(continuous, continuous.replace("""w:top="1440"""", """w:top="1560""""))
        val continuation = read(vertical)[1]
        assertEquals(72f, continuation.page.margins.top)
        assertEquals(78f, continuation.continuationMargins?.top)
        assertEquals(1, continuation.continuationStartBlock)
        val horizontal = body.replace(continuous, continuous.replace("""w:left="1440"""", """w:left="1560""""))
        assertThrows(NativeDocxReadException::class.java) { read(horizontal) }
    }

    @Test
    fun `equal columns at the start of a page balance before a continuous return to full width`() {
        val parts = PdfFixture.parts()
        val name = "word/document.xml"
        val source = parts.getValue(name).decodeToString()
        val geometry = requireNotNull(Regex("<w:sectPr>.*?</w:sectPr>", RegexOption.DOT_MATCHES_ALL).find(source)).value
        val columns = geometry.replace("</w:sectPr>", """<w:cols w:num="2" w:space="400"/></w:sectPr>""")
        val continuous = geometry.replace("<w:sectPr>", """<w:sectPr><w:type w:val="continuous"/>""")
        val blocks = (1..5).joinToString("") { index -> "<w:p><w:r><w:t>Line $index</w:t></w:r></w:p>" }
        fun read(tail: String): PdfPageSequence {
            val body = """<w:body>$blocks<w:p><w:pPr>$columns</w:pPr></w:p>
                <w:p><w:r><w:t>Full width</w:t></w:r></w:p>$tail</w:body>"""
            parts[name] = source.replace(Regex("<w:body>.*?</w:body>", RegexOption.DOT_MATCHES_ALL)) { body }.toByteArray()
            return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).pageSequences.single()
        }
        val balanced = read(continuous)
        assertEquals(6, balanced.blocks.size)
        assertEquals(PdfBodyColumns(2, 20f, endBlockIndex = 5, balance = true), balanced.bodyColumns)
        val differentMargins = continuous.replace("""w:left="1440"""", """w:left="1000"""")
        assertNotEquals(continuous, differentMargins)
        assertEquals("Balanced columns require matching page geometry and inherited page bands",
            assertThrows(NativeDocxReadException::class.java) { read(differentMargins) }.message)
    }

    @Test
    fun `a continuous two-column region can return to full-width text on its page`() {
        val parts = PdfFixture.parts()
        val name = "word/document.xml"
        val source = parts.getValue(name).decodeToString()
        val geometry = requireNotNull(Regex("<w:sectPr>.*?</w:sectPr>", RegexOption.DOT_MATCHES_ALL).find(source)).value
        val continuous = geometry.replace("<w:sectPr>", """<w:sectPr><w:type w:val="continuous"/>""")
        val columns = continuous.replace("</w:sectPr>",
            """<w:cols w:num="2" w:equalWidth="0"><w:col w:w="3000" w:space="400"/><w:col w:w="5960"/></w:cols></w:sectPr>""")
        val content = """<w:body><w:p><w:r><w:t>Before</w:t></w:r></w:p><w:p><w:pPr>$geometry</w:pPr></w:p>
            <w:p><w:r><w:t>Left</w:t></w:r></w:p><w:p><w:pPr><w:spacing w:lineRule="exact" w:line="280"/></w:pPr>
            <w:r><w:br w:type="column"/><w:t>Right</w:t></w:r></w:p><w:p><w:pPr>$columns</w:pPr></w:p>
            <w:p><w:r><w:t>After</w:t></w:r></w:p>$continuous</w:body>"""
        parts[name] = source.replace(Regex("<w:body>.*?</w:body>", RegexOption.DOT_MATCHES_ALL)) { content }.toByteArray()
        val sequence = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).pageSequences.single()
        assertEquals(4, sequence.blocks.size)
        val expectedColumns = PdfBodyColumns(2, 20f, firstBlockIndex = 1, firstWidth = 150f, endBlockIndex = 3)
        assertEquals(expectedColumns, sequence.bodyColumns)

        val pageBreak = geometry.replace("<w:sectPr>", """<w:sectPr><w:type w:val="nextPage"/>""")
        val prefix = """<w:p><w:r><w:t>Previous page</w:t></w:r></w:p><w:p><w:pPr>$geometry</w:pPr></w:p>"""
        val suffix = """<w:p><w:pPr>$continuous</w:pPr></w:p><w:p><w:r><w:t>Next page</w:t></w:r></w:p>$pageBreak</w:body>"""
        val surrounded = content.replaceFirst(geometry, pageBreak).replace("<w:body>", "<w:body>$prefix")
            .replace("$continuous</w:body>", suffix)
        parts[name] = source.replace(Regex("<w:body>.*?</w:body>", RegexOption.DOT_MATCHES_ALL)) { surrounded }.toByteArray()
        val sequences = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).pageSequences
        assertEquals(listOf(null, expectedColumns, null), sequences.map { it.bodyColumns })
        assertEquals(4, sequences[1].blocks.size)

        val edges = listOf("top", "left", "bottom", "right").joinToString("") {
            """<w:$it w:val="single" w:sz="8" w:space="18" w:color="3692A6"/>"""
        }
        val borders = """<w:pgBorders w:offsetFrom="page">$edges</w:pgBorders>"""
        val framed = content.replace("</w:sectPr>", "$borders</w:sectPr>")
            .replaceFirst("</w:sectPr>", """<w:pgNumType w:start="31"/></w:sectPr>""")
        fun withFrame(markup: String): PdfPageSequence {
            parts[name] = source.replace(Regex("<w:body>.*?</w:body>", RegexOption.DOT_MATCHES_ALL)) { markup }.toByteArray()
            return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).pageSequences.single()
        }
        val decorated = withFrame(framed)
        assertEquals(expectedColumns, decorated.bodyColumns)
        assertEquals(31, decorated.numbering.start)
        assertEquals(PdfColor(54, 146, 166), decorated.pageFrame?.border?.color)
        val alternateBandMargins = Regex("""<w:sectPr><w:type w:val="continuous"/>.*?</w:sectPr>""", RegexOption.DOT_MATCHES_ALL)
        val differentOffsets = alternateBandMargins.replace(framed) { continuousSection ->
            continuousSection.value.replaceFirst("<w:pgMar ", """<w:pgMar w:header="420" w:footer="1500" """)
        }
        assertNotEquals(framed, differentOffsets)
        assertEquals(decorated.page, withFrame(differentOffsets).page)
        assertEquals(decorated.bodyColumns, withFrame(differentOffsets).bodyColumns)
        assertThrows(NativeDocxReadException::class.java) {
            withFrame(framed.replaceFirst(borders, borders.replace("3692A6", "000000")))
        }

        val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val footer = "word/footer1.xml"
        parts[footer] = """
            <w:ftr xmlns:w="$word" xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
                xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
              <w:p><w:r><w:drawing>
                <wp:anchor distT="0" distB="0" distL="0" distR="0" simplePos="0" relativeHeight="1" behindDoc="0"
                    locked="0" layoutInCell="1" allowOverlap="1">
                  <wp:simplePos x="0" y="0"/>
                  <wp:positionH relativeFrom="page"><wp:posOffset>914400</wp:posOffset></wp:positionH>
                  <wp:positionV relativeFrom="page"><wp:posOffset>9334500</wp:posOffset></wp:positionV>
                  <wp:extent cx="635000" cy="279400"/><wp:effectExtent l="0" t="0" r="0" b="0"/>
                  <wp:wrapNone/><wp:docPr id="1" name="Page number"/>
                  <a:graphic><a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingShape">
                    <wps:wsp><wps:cNvSpPr txBox="1"/><wps:spPr>
                      <a:xfrm><a:off x="0" y="0"/><a:ext cx="635000" cy="279400"/></a:xfrm>
                      <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
                    </wps:spPr><wps:txbx><w:txbxContent><w:p>
                      <w:pPr><w:spacing w:before="0" w:after="0" w:lineRule="exact" w:line="240"/></w:pPr>
                      <w:fldSimple w:instr="PAGE"><w:r><w:t>31</w:t></w:r></w:fldSimple>
                    </w:p></w:txbxContent></wps:txbx>
                    <wps:bodyPr rot="0" vert="horz" wrap="square" lIns="0" rIns="0" tIns="0" bIns="0"><a:noAutofit/></wps:bodyPr>
                    </wps:wsp>
                  </a:graphicData></a:graphic>
                </wp:anchor>
              </w:drawing></w:r></w:p>
            </w:ftr>
        """.trimIndent().toByteArray()
        val rels = "word/_rels/document.xml.rels"
        parts[rels] = parts.getValue(rels).decodeToString().replace("</Relationships>",
            """<Relationship Id="relFooter" Type="$office/footer" Target="footer1.xml"/></Relationships>""").toByteArray()
        val types = "[Content_Types].xml"
        parts[types] = parts.getValue(types).decodeToString().replace("</Types>",
            """<Override PartName="/$footer" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/></Types>""")
            .toByteArray()
        val withFooter = framed.replace("<w:pgMar ", """<w:pgMar w:footer="720" """).replaceFirst("<w:sectPr>",
            """<w:sectPr><w:footerReference xmlns:r="$office" w:type="default" r:id="relFooter"/>""")
        val sequenceWithFooter = withFrame(withFooter)
        val footerFrame = sequenceWithFooter.flow?.footer?.blocks.orEmpty().filterIsInstance<PdfTextBox>().single()
        assertTrue(footerFrame.paragraphs.single().runs.single() is PdfPageNumber)
        assertEquals(31, sequenceWithFooter.numbering.start)
    }

    @Test
    fun `a standalone break and an unpainted rotation boundary start one new page`() {
        val parts = PdfFixture.parts()
        val part = "word/document.xml"
        val document = parts.getValue(part).decodeToString()
        val body = Regex("<w:body>.*?</w:body>", RegexOption.DOT_MATCHES_ALL)
        val section = requireNotNull(Regex("<w:sectPr>.*?</w:sectPr>", RegexOption.DOT_MATCHES_ALL).find(document)).value
        fun geometry(wide: Boolean): String {
            val size = if (wide) """w:w="15840" w:h="12240" w:orient="landscape""""
                else """w:w="12240" w:h="15840""""
            return section.replace(Regex("<w:pgSz\\b[^>]*/>"), "<w:pgSz $size/>")
        }
        val pageBreak = """<w:p><w:r><w:br w:type="page"/></w:r></w:p>"""
        val portrait = "<w:p><w:r><w:t>Opening</w:t></w:r></w:p>$pageBreak" +
            "<w:p><w:r><w:t>Second portrait page</w:t></w:r></w:p>"
        val closing = "<w:p><w:pPr>${geometry(false)}</w:pPr></w:p>"
        val landscape = "<w:p><w:r><w:t>Landscape page</w:t></w:r></w:p>${geometry(true)}"
        val xml = document.replace(body) { "<w:body>$portrait$pageBreak$closing$landscape</w:body>" }
        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }
            .read(PdfFixture.zip(parts + (part to xml.toByteArray())))
        assertEquals(2, model.pageSequences.size)
        val (first, second) = model.pageSequences
        assertTrue(first.page.width < first.page.height)
        assertTrue(second.page.width > second.page.height)
        assertEquals(3, first.blocks.size)
        assertEquals(1, first.blocks.filterIsInstance<PdfParagraph>().sumOf { p -> p.runs.count { it is PdfPageBreak } })

        val square = landscape.replace("""w:h="12240" w:orient="landscape"""", """w:h="15840"""")
        val squareXml = document.replace(body) { "<w:body>$portrait$pageBreak$closing$square</w:body>" }
        val squareModel = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }
            .read(PdfFixture.zip(parts + (part to squareXml.toByteArray())))
        assertEquals(2, squareModel.pageSequences.first().blocks.filterIsInstance<PdfParagraph>()
            .sumOf { p -> p.runs.count { it is PdfPageBreak } })
    }

    @Test
    fun `successive continuous column sections retain each explicit width and boundary`() {
        val parts = PdfFixture.parts()
        val name = "word/document.xml"
        val source = parts.getValue(name).decodeToString()
        val body = Regex("<w:body>.*?</w:body>", RegexOption.DOT_MATCHES_ALL)
        val geometry = requireNotNull(Regex("<w:sectPr>.*?</w:sectPr>", RegexOption.DOT_MATCHES_ALL).find(source)).value
        val continuous = geometry.replace("<w:sectPr>", """<w:sectPr><w:type w:val="continuous"/>""")
        fun end(properties: String) = "<w:p><w:pPr>$properties</w:pPr></w:p>"
        fun columns(left: Int) = continuous.replace("</w:sectPr>",
            """<w:cols w:num="2" w:equalWidth="0"><w:col w:w="$left" w:space="400"/><w:col w:w="${8960 - left}"/></w:cols></w:sectPr>""")
        fun text(value: String) = "<w:p><w:r><w:t>$value</w:t></w:r></w:p>"
        fun nextColumn(value: String) = """<w:p><w:r><w:br w:type="column"/><w:t>$value</w:t></w:r></w:p>"""

        for (middle in listOf("", text("Between") + end(continuous))) {
            val content = "<w:body>" + text("Before") + end(geometry) + text("LeftOne") + nextColumn("RightOne") +
                end(columns(3000)) + middle + text("LeftTwo") + nextColumn("RightTwo") + end(columns(5000)) +
                text("After") + continuous + "</w:body>"
            parts[name] = source.replace(body) { content }.toByteArray()
            val sequence = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).pageSequences.single()
            val secondStart = if (middle.isEmpty()) 3 else 4
            assertEquals(secondStart + 3, sequence.blocks.size)
            assertEquals(listOf(PdfBodyColumns(2, 20f, 1, 150f, 3), PdfBodyColumns(2, 20f, secondStart, 250f, secondStart + 2)),
                sequence.bodyColumnRegions)

            val changedTail = continuous.replace(Regex("w:top=\"[0-9]+\""), "w:top=\"1800\"")
                .replace(Regex("w:left=\"[0-9]+\""), "w:left=\"1439\"")
            val changedBody = content.removeSuffix("$continuous</w:body>") + "$changedTail</w:body>"
            parts[name] = source.replace(body) { changedBody }.toByteArray()
            val changed = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).pageSequences.single()
            assertEquals(sequence.bodyColumnRegions, changed.bodyColumnRegions)
            assertEquals(sequence.page.margins.copy(top = 90f), changed.continuationMargins)
            assertEquals(secondStart + 2, changed.continuationStartBlock)
        }
    }

    @Test
    fun `balanced opening columns can return to full width before an open ended column region`() {
        val parts = PdfFixture.parts()
        val name = "word/document.xml"
        val source = parts.getValue(name).decodeToString()
        val body = Regex("<w:body>.*?</w:body>", RegexOption.DOT_MATCHES_ALL)
        val geometry = requireNotNull(Regex("<w:sectPr>.*?</w:sectPr>", RegexOption.DOT_MATCHES_ALL).find(source)).value
        val continuous = geometry.replace("<w:sectPr>", """<w:sectPr><w:type w:val="continuous"/>""")
        val opening = geometry.replace("</w:sectPr>", """<w:cols w:num="2" w:space="360"/></w:sectPr>""")
        val finalSection = continuous.replace("</w:sectPr>", """<w:cols w:num="3" w:space="360"/></w:sectPr>""")
        fun end(properties: String) = "<w:p><w:pPr>$properties</w:pPr></w:p>"
        fun text(value: String) = "<w:p><w:r><w:t>$value</w:t></w:r></w:p>"
        fun read(tail: String, middle: String = continuous): PdfPageSequence {
            val content = "<w:body>" + (1..4).joinToString("") { text("Opening $it") } + end(opening) +
                text("Full width") + end(middle) + text("Terminal columns") + tail + "</w:body>"
            parts[name] = source.replace(body) { content }.toByteArray()
            return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).pageSequences.single()
        }

        val sequence = read(finalSection)
        assertEquals(6, sequence.blocks.size)
        assertEquals(listOf(PdfBodyColumns(2, 18f, endBlockIndex = 4, balance = true), PdfBodyColumns(3, 18f, 5)),
            sequence.bodyColumnRegions)
        fun changedMargins(section: String) = section.replace(Regex("""w:left="[0-9]+""""), """w:left="1200"""")
            .replace(Regex("""w:top="[0-9]+""""), """w:top="1140"""")
        val moved = read(changedMargins(finalSection))
        val terminal = moved.bodyColumnRegions.last()
        assertEquals(60f, terminal.leftMargin)
        assertEquals(sequence.page.margins.right, terminal.rightMargin)
        assertEquals(sequence.page.margins.copy(top = 57f), moved.continuationMargins)
        assertEquals(terminal.firstBlockIndex, moved.continuationStartBlock)

        val failure = assertThrows(NativeDocxReadException::class.java) { read(finalSection, changedMargins(continuous)) }
        assertTrue(failure.message.orEmpty().contains("compatible page geometry"))
    }

    @Test
    fun `only text at a continuous column boundary counts as a numbered item`() {
        val parts = PdfFixture.parts()
        val name = "word/document.xml"
        val document = parts.getValue(name).decodeToString()
        val geometry = requireNotNull(Regex("<w:sectPr>.*?</w:sectPr>", RegexOption.DOT_MATCHES_ALL).find(document)).value
        val columns = geometry.replace("<w:sectPr>", """<w:sectPr><w:type w:val="continuous"/>""")
            .replace("</w:sectPr>", """<w:cols w:num="2" w:space="360"/></w:sectPr>""")
        val num = """<w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr>"""
        val styles = parts.getValue("word/styles.xml").decodeToString().replace("</w:styles>",
            """<w:style w:type="paragraph" w:styleId="Probe"><w:name w:val="Probe"/>
                <w:pPr>$num<w:outlineLvl w:val="0"/></w:pPr></w:style></w:styles>""")
        parts["word/styles.xml"] = styles.toByteArray()
        parts["word/numbering.xml"] = """<w:numbering xmlns:w="$word">
          <w:abstractNum w:abstractNumId="1"><w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/>
            <w:lvlText w:val="%1."/><w:pPr><w:ind w:left="720" w:hanging="360"/></w:pPr></w:lvl></w:abstractNum>
          <w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num></w:numbering>""".toByteArray()
        val relations = "word/_rels/document.xml.rels"
        parts[relations] = parts.getValue(relations).decodeToString().replace("</Relationships>",
            """<Relationship Id="numbering" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering" Target="numbering.xml"/></Relationships>""").toByteArray()
        val types = "[Content_Types].xml"
        parts[types] = parts.getValue(types).decodeToString().replace("</Types>",
            """<Override PartName="/word/numbering.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml"/></Types>""").toByteArray()
        for (markerProperties in listOf(num, """<w:pStyle w:val="Probe"/>""")) {
            for (visible in listOf(false, true)) {
                val prefix = """<w:p><w:r><w:t>Opening</w:t></w:r></w:p>"""
                val text = if (visible) """<w:r><w:t>Section item</w:t></w:r>""" else ""
                val mark = """<w:p><w:pPr>$markerProperties$geometry</w:pPr>$text</w:p>"""
                val item = """<w:p><w:pPr>$num</w:pPr><w:r><w:t>Column item</w:t></w:r></w:p>"""
                parts[name] = document.replace(Regex("""<w:body>.*?</w:body>""", RegexOption.DOT_MATCHES_ALL)) {
                    "<w:body>$prefix$mark$item$columns</w:body>"
                }.toByteArray()
                val sequence = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).pageSequences.single()
                assertEquals(if (visible) 2 else 1, sequence.bodyColumns?.firstBlockIndex)
                val labels = sequence.blocks.filterIsInstance<PdfParagraph>().mapNotNull { it.listLabel?.value?.text }
                assertEquals(if (visible) listOf("1.", "2.") else listOf("1."), labels)
            }
        }
    }

    @Test
    fun `a blank final column paragraph retains its line without an unprinted right overhang`() {
        val name = "word/document.xml"
        fun read(content: String): List<PdfParagraph> {
            val parts = PdfFixture.parts()
            val source = parts.getValue(name).decodeToString()
            val paragraph = """<w:p><w:pPr><w:spacing w:line="280" w:lineRule="exact"/><w:ind w:right="-285"/></w:pPr>$content</w:p>"""
            parts[name] = source.replaceFirst("<w:sectPr>", "$paragraph<w:sectPr>")
                .replaceFirst("</w:sectPr>", """<w:cols w:num="2" w:space="360"/></w:sectPr>""").toByteArray()
            return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
                .pageSequences.single().blocks.filterIsInstance<PdfParagraph>()
        }
        val blank = read("")
        assertEquals(2, blank.size)
        assertEquals(14f, blank.last().format.exactLineHeight)
        assertEquals(0f, blank.last().format.rightIndent)
        assertEquals(-14.25f, read("<w:r><w:t>Visible</w:t></w:r>").last().format.rightIndent)
    }

    @Test
    fun `Word column breaks use a column region and keep the terminal paragraph mark`() {
        fun read(columns: String): List<PdfPageBreak> {
            val parts = PdfFixture.parts()
            val name = "word/document.xml"
            val document = parts.getValue(name).decodeToString()
            val input = """<w:p><w:r><w:t>Starting text</w:t><w:br w:type="column"/><w:t>Across</w:t>
                <w:br w:type="page"/><w:t>Next page</w:t><w:br w:type="column"/></w:r></w:p>"""
            parts[name] = document.replaceFirst("<w:sectPr>", "$input<w:sectPr>")
                .replaceFirst("</w:sectPr>", "$columns</w:sectPr>").toByteArray()
            val result = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
            return (result.blocks.last() as PdfParagraph).runs.filterIsInstance<PdfPageBreak>()
        }

        assertEquals(listOf(false, false, false), read("").map { it.advancesColumn })
        val breaks = read("""<w:cols w:num="2" w:space="360"/>""")
        assertEquals(listOf(true, false, true), breaks.map { it.advancesColumn })
        assertEquals(listOf(false, false, true), breaks.map { it.followingParagraphMark != null })
    }
}
