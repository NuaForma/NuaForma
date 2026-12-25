package dev.nuaforma.docx.pdf.ownengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.pdf.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.*

class OwnEngineHebrewTest {
    private fun resource(name: String) = requireNotNull(javaClass.getResourceAsStream(name)).use { it.readBytes() }
    private fun fixture() = resource("/own-engine-hebrew/source.docx")
    private fun read(bytes: ByteArray = fixture()) = OwnEngineDocxReader().read(bytes)
    private fun text(p: PdfParagraph) = p.runs.filterIsInstance<PdfTextRun>().joinToString("") { it.text }
    private fun fonts() = listOf("regular" to "Regular", "bold" to "Bold", "italic" to "Italic").map { (id, name) ->
        PdfFont(id, resource("/own-engine-fonts/LiberationSans-$name.ttf"))
    }

    @Test fun `explicit source direction survives tables bands wrapping and adjacent Latin lists`() {
        val document = read()
        val paragraphs = document.blocks.filterIsInstance<PdfParagraph>()
        val expected = document.blocks.flatMap { block -> when (block) {
            is PdfParagraph -> listOf(block)
            is PdfTable -> block.rows.flatMap { row -> row.cells.flatMap { it.paragraphs } }
            else -> error("Unexpected proof block")
        } }.joinToString(" ") { text(it) }.replace(Regex("\\s+"), " ").trim()
        assertTrue(paragraphs.filter { p -> text(p).any { it in '\u0590'..'\u05ff' } }.all { it.format.textDirection == PdfTextDirection.RIGHT_TO_LEFT })
        assertTrue(paragraphs.filter { text(it).startsWith("L") }.all { it.format.textDirection == PdfTextDirection.LEFT_TO_RIGHT })
        for (sorted in listOf(false, true)) Loader.loadPDF(PdfEngine().render(document, fonts())).use { pdf ->
            assertEquals(2, pdf.numberOfPages)
            val all = PDFTextStripper().also { it.sortByPosition = sorted }.getText(pdf)
            for (id in listOf("TA", "TB", "LA", "LB", "LC")) assertEquals(1, Regex("\\b$id\\b").findAll(all).count(), id)
            for (value in listOf("שלום עולם.", "עלות 123.45", "כמות 67 יחידות.", "1. LA", "2. LB", "3. LC")) assertTrue(all.contains(value), value)
            for (page in 1..2) assertTrue(all.contains("עמוד $page"))
            val body = object : PDFTextStripper() {
                override fun processTextPosition(position: TextPosition) {
                    if (position.yDirAdj >= 90f && position.yDirAdj < 781.9f) super.processTextPosition(position)
                }
            }.also { it.sortByPosition = sorted }.getText(pdf).replace(Regex("\\s+"), " ").trim()
                .replace(Regex("\\b[123]\\. (?=L[ABC]\\b)"), "")
            assertEquals(expected, body)
        }
    }

    @Test fun `paragraph style direction inherits and direct false overrides it`() {
        val changed = mutate("word/styles.xml") { it.replaceFirst("<w:pPr>", "<w:pPr><w:bidi/>") }
        val ps = read(changed).blocks.filterIsInstance<PdfParagraph>()
        assertEquals(PdfTextDirection.RIGHT_TO_LEFT, ps.first().format.textDirection)
        assertEquals(PdfTextDirection.LEFT_TO_RIGHT, ps.single { text(it).startsWith("LA ") }.format.textDirection)
    }

    @Test fun `explicit Hebrew runs select their own script family without replacing the Latin family`() {
        val modified = mutate("word/document.xml") { it.replace("w:cs=\"Liberation Sans\"", "w:cs=\"Hebrew Reference\"") }
        val model = NativeDocxReader(GenerationContext()) { family, _, _ ->
            when (family) { "Liberation Sans" -> "latin"; "Hebrew Reference" -> "hebrew"; else -> error("Unexpected family") }
        }.read(modified)
        val paragraphs = model.blocks.filterIsInstance<PdfParagraph>()
        val runs = paragraphs.flatMap { it.runs.filterIsInstance<PdfTextRun>() }
        assertTrue(runs.any { it.text.any { character -> character in '\u05d0'..'\u05ea' } && it.style.fontId == "hebrew" })
        assertTrue(runs.filter { it.text.startsWith("L") }.all { it.style.fontId == "latin" })
        assertTrue(runs.none { it.style.fontId == "hebrew" && it.text.any { c -> c in 'A'..'Z' || c in 'a'..'z' } })
    }

    @Test fun `a Hebrew alias in the unused East Asian language slot preserves the Hebrew run`() {
        val original = """<w:lang w:val="he-IL"/>"""
        fun source(alias: String?) = mutate("word/document.xml") { xml ->
            val eastAsian = alias?.let { """ w:eastAsia="$it"""" }.orEmpty()
            xml.replace(original, """<w:lang w:bidi="he-IL"$eastAsian/>""")
        }
        fun runs(bytes: ByteArray) = read(bytes).blocks.filterIsInstance<PdfParagraph>()
            .flatMap { it.runs.filterIsInstance<PdfTextRun>() }
        val baseline = runs(source(null))
        assertTrue(baseline.any { run -> run.style.languageTag == "he-IL" })
        assertEquals(baseline, runs(source("he-IL")))
        val invalid = assertThrows(IllegalArgumentException::class.java) { read(source("ja-JP")) }
        assertTrue(invalid.message.orEmpty().contains("Separate East Asian run language"))
    }

    @Test fun `Hebrew form fillers and paired punctuation retain complex-script styling`() {
        val added = """<w:r><w:rPr><w:rtl/><w:b/><w:bCs/><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"
            w:cs="Liberation Sans"/><w:sz w:val="36"/><w:szCs w:val="36"/><w:lang w:bidi="he-IL"/></w:rPr>
            <w:t xml:space="preserve"> _____________________: &quot;) .[]</w:t></w:r>"""
        val modified = mutate("word/document.xml") { it.replaceFirst("</w:p>", "$added</w:p>") }
        val model = read(modified)
        val heading = model.blocks.filterIsInstance<PdfParagraph>().first()
        assertTrue(text(heading).contains("_____________________:"))
        assertTrue(heading.runs.filterIsInstance<PdfTextRun>().any { "[]" in it.text && it.style.languageTag == "he-IL" })
        Loader.loadPDF(PdfEngine().render(model, fonts())).use { pdf -> assertEquals(2, pdf.numberOfPages) }
    }

    @Test fun `blank and tab-only RTL header lines use the saved complex-script paragraph mark`() {
        val mark = """<w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans" w:cs="Hebrew Reference"/>
            <w:sz w:val="20"/><w:szCs w:val="24"/><w:rtl/></w:rPr>"""
        for (body in listOf("", "<w:r>$mark<w:tab/><w:tab/></w:r>")) {
            val spacer = """<w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="1440"/></w:tabs><w:bidi/>
                <w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="auto"/>$mark</w:pPr>$body</w:p>"""
            val modified = mutate("word/header1.xml") { xml ->
                val root = requireNotNull(Regex("""<w:hdr\b[^>]*>""").find(xml))
                val offset = root.range.last + 1
                xml.substring(0, offset) + spacer + xml.substring(offset)
            }
            val model = NativeDocxReader(GenerationContext()) { family, _, _ ->
                when (family) { "Liberation Sans" -> "latin"; "Hebrew Reference" -> "hebrew"; else -> error("Unexpected family") }
            }.read(modified)
            val band = requireNotNull(model.pageSequences.first().flow?.header)
            val paragraph = band.blocks.first() as PdfParagraph
            assertEquals("hebrew", paragraph.minimumLineStyle?.fontId)
            assertEquals(12f, paragraph.minimumLineStyle?.size)
        }
    }

    @Test fun `RTL header sizing preserves a stored script character style and visible script text`() {
        val style = """<w:style w:type="character" w:styleId="NfHebrewMark"><w:name w:val="Nf Hebrew mark"/>
            <w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans" w:cs="Hebrew Reference"/>
            <w:sz w:val="20"/><w:szCs w:val="24"/></w:rPr></w:style>"""
        val withStyle = mutate("word/styles.xml") { it.replace("</w:styles>", "$style</w:styles>") }
        val printedFace = """<w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans" w:cs="Hebrew Reference"/>
            <w:b w:val="0"/><w:bCs w:val="0"/><w:sz w:val="24"/><w:szCs w:val="24"/><w:rtl/></w:rPr>"""
        val cases = listOf(
            """<w:rPr><w:rStyle w:val="NfHebrewMark"/><w:rtl/></w:rPr>""" to "",
            printedFace to "<w:r>$printedFace<w:tab/><w:t>שלום עולם</w:t></w:r>",
        )
        for ((mark, body) in cases) {
            val addition = """<w:p><w:pPr><w:tabs><w:tab w:val="left" w:pos="1440"/></w:tabs><w:bidi/>
                <w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="auto"/>$mark</w:pPr>$body</w:p>"""
            val modified = mutate("word/header1.xml", withStyle) { xml ->
                val root = requireNotNull(Regex("""<w:hdr\b[^>]*>""").find(xml))
                val offset = root.range.last + 1
                xml.substring(0, offset) + addition + xml.substring(offset)
            }
            val model = NativeDocxReader(GenerationContext()) { family, _, _ ->
                when (family) { "Liberation Sans" -> "latin"; "Hebrew Reference" -> "hebrew"; else -> error("Unexpected family") }
            }.read(modified)
            val band = requireNotNull(model.pageSequences.first().flow?.header)
            val paragraph = band.blocks.first() as PdfParagraph
            assertEquals("hebrew", paragraph.minimumLineStyle?.fontId)
            assertEquals(12f, paragraph.minimumLineStyle?.size)
        }
    }

    @Test fun `explicit Hebrew direction on all signature runs preserves their physical paragraph alignment`() {
        val source = mutate("word/document.xml") { xml ->
            val first = requireNotNull(Regex("<w:p>.*?</w:p>", RegexOption.DOT_MATCHES_ALL).find(xml))
            val signature = """<w:p><w:pPr><w:bidi w:val="0"/><w:jc w:val="right"/></w:pPr>
                <w:r><w:rPr><w:rFonts w:cs="Liberation Sans"/><w:sz w:val="24"/><w:szCs w:val="24"/>
                <w:b w:val="0"/><w:bCs w:val="0"/><w:rtl/></w:rPr>
                <w:t xml:space="preserve"> שלום ____ עולם ___________</w:t></w:r></w:p>"""
            xml.replaceRange(first.range, signature)
        }
        val model = read(source)
        val paragraph = model.blocks.filterIsInstance<PdfParagraph>().first()
        assertEquals(PdfTextDirection.RIGHT_TO_LEFT, paragraph.format.textDirection)
        assertEquals(PdfAlignment.RIGHT, paragraph.format.alignment)
        Loader.loadPDF(PdfEngine().render(model, fonts())).use { pdf -> assertEquals(2, pdf.numberOfPages) }
    }

    @Test fun `Hebrew theme slots use the saved Hebrew face independently of the Western slots`() {
        val parts = PdfFixture.unzip(fixture()).toMutableMap()
        fun insert(part: String, closing: String, entry: String) {
            parts[part] = parts.getValue(part).decodeToString().replace(closing, entry + closing).toByteArray()
        }
        insert("word/settings.xml", "</w:settings>", """<w:themeFontLang w:val="en-US" w:bidi="he-IL"/>""")
        insert("[Content_Types].xml", "</Types>",
            """<Override PartName="/word/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>""")
        insert("word/_rels/document.xml.rels", "</Relationships>",
            """<Relationship Id="theme" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="theme/theme1.xml"/>""")
        parts["word/theme/theme1.xml"] = """<a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="Test">
            <a:themeElements><a:fontScheme name="Test">
              <a:majorFont><a:latin typeface="Liberation Sans"/><a:ea typeface=""/><a:cs typeface=""/></a:majorFont>
              <a:minorFont><a:latin typeface="Liberation Sans"/><a:ea typeface=""/><a:cs typeface=""/>
                <a:font script="Hebr" typeface="Hebrew Reference"/>
              </a:minorFont>
            </a:fontScheme></a:themeElements>
            </a:theme>""".toByteArray()
        val document = "word/document.xml"
        parts[document] = parts.getValue(document).decodeToString().replace(
            """w:cs="Liberation Sans"""", """w:cs="Ignored Fallback" w:cstheme="minorBidi"""").toByteArray()

        val model = NativeDocxReader(GenerationContext()) { family, _, _ ->
            when (family) { "Liberation Sans" -> "latin"; "Hebrew Reference" -> "hebrew"; else -> error("Unexpected family") }
        }.read(PdfFixture.zip(parts))
        val runs = model.blocks.filterIsInstance<PdfParagraph>().flatMap { it.runs.filterIsInstance<PdfTextRun>() }
        assertTrue(runs.any { it.text.any { character -> character in '\u05d0'..'\u05ea' } && it.style.fontId == "hebrew" })
        assertTrue(runs.filter { it.text.startsWith("L") }.all { it.style.fontId == "latin" })

        val invalidTheme = parts.getValue("word/theme/theme1.xml").decodeToString().replace("Hebr", "Arab")
        parts["word/theme/theme1.xml"] = invalidTheme.toByteArray()
        val error = assertThrows(IllegalArgumentException::class.java) {
            NativeDocxReader(GenerationContext()) { _, _, _ -> "latin" }.read(PdfFixture.zip(parts))
        }
        assertTrue(error.message.orEmpty().contains("Unresolved complex-script theme font"))
    }

    @Test fun `explicit Hebrew separators and qualified numeric marks retain the complex-script family and size`() {
        val latin = "Liberation Sans"
        val script = "Hebrew Reference"
        fun source(separator: String, forceRtl: Boolean = true, highAnsi: String = latin) = mutate("word/document.xml") { xml ->
            val rtl = if (forceRtl) "<w:rtl/>" else ""
            val run = """<w:r><w:rPr><w:rFonts w:ascii="$latin" w:hAnsi="$highAnsi" w:cs="$script"/>
                <w:b w:val="0"/><w:bCs w:val="0"/><w:i w:val="0"/><w:iCs w:val="0"/>
                <w:sz w:val="22"/><w:szCs w:val="26"/>$rtl</w:rPr><w:t xml:space="preserve">$separator</w:t></w:r>"""
            xml.replaceFirst("</w:pPr>", "</w:pPr>$run")
        }
        fun model(bytes: ByteArray) = NativeDocxReader(GenerationContext()) { family, _, _ ->
            when (family) { latin -> "latin"; script -> "hebrew"; else -> error("Unexpected family") }
        }.read(bytes).blocks.filterIsInstance<PdfParagraph>().first().runs.filterIsInstance<PdfTextRun>().first()

        for (separator in listOf(" - ", "–", ".", ",", " ", "12.11.2026", "4", "4 – ")) {
            val run = model(source(separator))
            assertEquals(separator, run.text)
            assertEquals("hebrew", run.style.fontId)
            assertEquals(13f, run.style.size)
        }
        for (value in listOf("שלום", "4", "4 – ")) {
            assertEquals(model(source(value)), model(source(value, highAnsi = "Unused High ANSI Face")))
        }
        assertEquals("latin", model(source(" - ", forceRtl = false)).style.fontId)
        for (unsupported in listOf("M", "123", "12.11.26", "12 – ", "4 – M"))
            assertThrows(IllegalArgumentException::class.java) { model(source(unsupported)) }
    }

    @Test fun `ordinary Hebrew body lines measure their own mixed font sizes`() {
        val source = mutate("word/document.xml") { xml ->
            val first = requireNotNull(Regex("<w:p>.*?</w:p>", RegexOption.DOT_MATCHES_ALL).find(xml))
            val added = """<w:r><w:rPr><w:rtl/><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans" w:cs="Liberation Sans"/>
                <w:b/><w:bCs/><w:i w:val="0"/><w:iCs w:val="0"/><w:sz w:val="20"/><w:szCs w:val="20"/></w:rPr>
                <w:t xml:space="preserve"> תוספת</w:t></w:r>"""
            val autospace = """<w:spacing w:line="240" w:lineRule="auto"/>"""
            val mark = """<w:rPr><w:rtl/><w:b/><w:bCs/><w:sz w:val="40"/><w:szCs w:val="40"/></w:rPr>"""
            val changed = first.value.replace("</w:pPr>", "$autospace$mark</w:pPr>").replace("</w:p>", "$added</w:p>")
            xml.replaceRange(first.range, changed)
        }
        val model = read(source)
        val first = model.blocks.filterIsInstance<PdfParagraph>().first()
        assertEquals(listOf(18f, 10f), first.runs.filterIsInstance<PdfTextRun>().map { it.style.size })
        assertNull(first.minimumLineStyle)
        Loader.loadPDF(PdfEngine().render(model, fonts())).use { pdf ->
            val content = PDFTextStripper().getText(pdf)
            assertTrue(content.contains("דוח התקדמות הפרויקט") && content.contains("תוספת"))
        }
    }

    @Test fun `ordinary Hebrew body paragraphs map signed Word indents to physical page sides`() {
        fun indented(right: Int) = read(mutate("word/document.xml") {
            it.replaceFirst("<w:pPr>", """<w:pPr><w:ind w:left="232" w:right="$right"/>""")
        })
        val document = indented(-709)
        val format = document.blocks.filterIsInstance<PdfParagraph>().first().format
        assertEquals(-35.45f, format.leftIndent, .001f)
        assertEquals(11.6f, format.rightIndent, .001f)
        Loader.loadPDF(PdfEngine().render(document, fonts())).use { assertEquals(2, it.numberOfPages) }
        assertEquals(PdfFailureCode.CONTENT_OVERFLOW, assertThrows(PdfRenderException::class.java) {
            PdfEngine().render(indented(-2800), fonts())
        }.code)
    }

    @Test fun `empty right to left body lines measure the complex script mark size and select its face by direction`() {
        for (rtl in listOf(null, "0", "1")) {
            val source = mutate("word/document.xml") { xml ->
                val first = Regex("<w:p>.*?</w:p>", RegexOption.DOT_MATCHES_ALL).find(xml)!!
                val direction = rtl?.let { """<w:rtl w:val="$it"/>""" }.orEmpty()
                val text = first.value.substringBefore("</w:pPr>") + """
                    <w:spacing w:line="480" w:lineRule="auto"/>
                    <w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans" w:cs="Hebrew Reference"/>
                    <w:sz w:val="24"/><w:szCs w:val="32"/>$direction</w:rPr></w:pPr></w:p>
                """.trimIndent()
                xml.replaceRange(first.range, text)
            }
            val first = NativeDocxReader(GenerationContext()) { family, _, _ ->
                when (family) { "Liberation Sans" -> "latin"; "Hebrew Reference" -> "hebrew"; else -> error("Unexpected family") }
            }.read(source).blocks.filterIsInstance<PdfParagraph>().first()
            val mark = first.runs.filterIsInstance<PdfTextRun>().single()
            assertEquals(" ", mark.text)
            assertEquals(if (rtl == "1") "hebrew" else "latin", mark.style.fontId)
            assertEquals(16f, mark.style.size)
            assertEquals(2f, first.format.automaticLineSpacing?.multiple)
        }
    }

    @Test fun `an empty right to left paragraph inherits its complex script line size from defaults`() {
        val withDefaults = mutate("word/styles.xml") { xml ->
            xml.replaceFirst("</w:rPr>", """<w:szCs w:val="32"/></w:rPr>""")
        }
        val source = mutate("word/document.xml", withDefaults) { xml ->
            val first = Regex("<w:p>.*?</w:p>", RegexOption.DOT_MATCHES_ALL).find(xml)!!
            val empty = """<w:p><w:pPr><w:bidi/><w:spacing w:line="240" w:lineRule="auto"/></w:pPr></w:p>"""
            xml.replaceRange(first.range, empty)
        }
        val first = read(source).blocks.filterIsInstance<PdfParagraph>().first()
        val mark = first.runs.filterIsInstance<PdfTextRun>().single()
        assertEquals(" ", mark.text)
        assertEquals(16f, mark.style.size)
        assertEquals(first.minimumLineStyle, mark.style)
    }

    @Test fun `implicit right to left list markers use the paragraph mark complex script face`() {
        val source = mutate("word/document.xml") { xml ->
            xml.replaceRange(Regex("<w:pPr>.*?</w:pPr>", RegexOption.DOT_MATCHES_ALL).find(xml)!!.range, """
                <w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr><w:bidi/>
                <w:spacing w:line="240" w:lineRule="auto"/><w:jc w:val="left"/>
                <w:rPr><w:rFonts w:cs="Hebrew Reference" w:hint="cs"/><w:b w:val="0"/><w:bCs w:val="0"/>
                <w:sz w:val="36"/><w:szCs w:val="36"/></w:rPr></w:pPr>
            """.trimIndent())
        }
        for (format in listOf("decimal", "hebrew1")) {
            for (implicit in listOf(true, false)) {
                val numbered = mutate("word/numbering.xml", source) { xml ->
                    val properties = if (implicit) """<w:rPr><w:rFonts w:hint="default"/></w:rPr>""" else
                        """<w:rPr><w:rFonts w:ascii="Liberation Sans" w:hAnsi="Liberation Sans"/><w:sz w:val="20"/></w:rPr>"""
                    Regex("<w:rPr>.*?</w:rPr>", RegexOption.DOT_MATCHES_ALL).replaceFirst(xml, properties)
                        .replace("w:val=\"decimal\"", "w:val=\"$format\"")
                }
                val first = NativeDocxReader(GenerationContext()) { family, _, _ ->
                    when (family) { "Liberation Sans" -> "latin"; "Hebrew Reference" -> "hebrew"; else -> error("Unexpected family") }
                }.read(numbered).blocks.filterIsInstance<PdfParagraph>().first()
                val label = requireNotNull(first.listLabel)
                assertEquals(if (implicit) "hebrew" else "latin", label.style.fontId)
                assertEquals(if (implicit) 18f else 10f, label.style.size)
                assertNull(first.minimumLineStyle)
                assertTrue(first.runs.filterIsInstance<PdfTextRun>().all { it.style.fontId == "latin" })
            }
        }
    }

    @Test fun `justified Hebrew paragraphs retain their indents and Word soft-break policy`() {
        val source = mutate("word/document.xml") { xml ->
            val first = requireNotNull(Regex("<w:p>.*?</w:p>", RegexOption.DOT_MATCHES_ALL).find(xml))
            val newLine = """<w:r><w:rPr><w:rFonts w:cs="Liberation Sans"/><w:szCs w:val="36"/><w:bCs/><w:iCs w:val="0"/><w:rtl/></w:rPr><w:br/><w:t>שלום עולם</w:t></w:r>"""
            val changed = first.value.replace(Regex("<w:jc[^>]*/>"), "")
                .replace("</w:pPr>", """<w:jc w:val="both"/><w:ind w:left="232" w:right="140"/></w:pPr>""")
                .replace("</w:p>", "$newLine</w:p>")
            xml.replaceRange(first.range, changed)
        }
        val withoutExpansion = mutate("word/settings.xml", source) { xml ->
            if ("<w:compat>" in xml) xml.replaceFirst("<w:compat>", "<w:compat><w:doNotExpandShiftReturn/>")
            else xml.replace("</w:settings>", "<w:compat><w:doNotExpandShiftReturn/></w:compat></w:settings>")
        }
        for ((bytes, expand) in listOf(source to true, withoutExpansion to false)) {
            val model = read(bytes)
            val paragraph = model.blocks.filterIsInstance<PdfParagraph>().first()
            assertEquals(PdfAlignment.JUSTIFY, paragraph.format.alignment)
            assertEquals(7f, paragraph.format.leftIndent, .001f)
            assertEquals(11.6f, paragraph.format.rightIndent, .001f)
            assertEquals(expand, paragraph.justifySoftLineBreaks)
            assertTrue(paragraph.runs.any { it is PdfLineBreak })
            Loader.loadPDF(PdfEngine().render(model, fonts())).use { assertEquals(2, it.numberOfPages) }
        }
    }

    @Test fun `inherited Hebrew proofing language stays separate from the Latin text language`() {
        fun source(language: String) = mutate("word/styles.xml") { it.replaceFirst("</w:rPr>", "$language</w:rPr>") }
        val settings = """<w:lang w:val="en-US" w:eastAsia="en-US" w:bidi="he-IL"/>"""
        val paragraphs = read(source(settings)).blocks.filterIsInstance<PdfParagraph>()
        val runs = paragraphs.flatMap { it.runs.filterIsInstance<PdfTextRun>() }
        val hebrew = runs.filter { run -> run.text.any { it in '\u05d0'..'\u05ea' } }
        val latin = runs.filter { it.text.startsWith("L") }
        assertTrue(hebrew.isNotEmpty() && latin.isNotEmpty())
        assertTrue(hebrew.all { it.style.languageTag == "he-IL" })
        assertTrue(latin.all { it.style.languageTag == "en-US" })
        for (invalid in listOf(settings.replace("he-IL", "ar-SA"), settings.replace("he-IL", "he..IL"),
            settings.replace("w:eastAsia=\"en-US\"", "w:eastAsia=\"ja-JP\""))) {
            assertThrows(IllegalArgumentException::class.java) { read(source(invalid)) }
        }
    }

    @Test fun `explicit Hebrew runs retain their own point size without resizing the Latin text`() {
        fun readSizes(bytes: ByteArray) = read(bytes).blocks.filterIsInstance<PdfParagraph>()
            .flatMap { it.runs.filterIsInstance<PdfTextRun>() }
        val normal = readSizes(fixture())
        val distinct = readSizes(mutate("word/document.xml") {
            it.replace("""<w:szCs w:val="22"/>""", """<w:szCs w:val="26"/>""")
        })
        val sizePairs = normal.zip(distinct).filter { (before, _) -> before.style.size == 11f && before.text.any { it in '\u05d0'..'\u05ea' } }
        assertTrue(sizePairs.isNotEmpty())
        assertTrue(sizePairs.all { (_, after) -> after.style.size == 13f })
        assertEquals(normal.filter { it.text.startsWith("L") }.map { it.style.size },
            distinct.filter { it.text.startsWith("L") }.map { it.style.size })
    }

    @Test fun `complex font hints are redundant when Word explicitly forces Hebrew script selection`() {
        fun model(bytes: ByteArray) = read(bytes).blocks.filterIsInstance<PdfParagraph>()
            .map { p -> p.runs.filterIsInstance<PdfTextRun>() to p.paragraphMarkStyle }
        val hinted = mutate("word/document.xml") {
            Regex("<w:rPr>.*?</w:rPr>", RegexOption.DOT_MATCHES_ALL).replace(it) { properties ->
                properties.value.let { value ->
                    if ("<w:rtl/>" in value) value.replace("""w:cs="Liberation Sans"""", """w:cs="Liberation Sans" w:hint="cs"""")
                    else value
                }
            }
                .replaceFirst("</w:pPr>", """<w:rPr><w:rFonts w:hint="cs"/><w:rtl/></w:rPr></w:pPr>""")
        }
        val explicit = mutate("word/document.xml") {
            it.replaceFirst("</w:pPr>", "<w:rPr><w:rtl/></w:rPr></w:pPr>")
        }
        assertEquals(model(explicit), model(hinted))
        for (invalid in listOf("eastAsia", "unknown")) {
            assertThrows(IllegalArgumentException::class.java) {
                read(mutate("word/document.xml") {
                    it.replaceFirst("""w:cs="Liberation Sans"""", """w:cs="Liberation Sans" w:hint="$invalid"""")
                })
            }
        }
    }

    @Test fun `Hebrew text resolves complex script family size and regular face from document defaults`() {
        val shared = mutate("word/styles.xml") {
            it.replaceFirst("""w:hAnsi="Liberation Sans"/>""", """w:hAnsi="Liberation Sans" w:cs="Liberation Sans"/>""")
                .replaceFirst("</w:rPr>", """<w:szCs w:val="22"/></w:rPr>""")
        }
        val inherited = mutate("word/document.xml", shared) {
            Regex("<w:rPr>.*?</w:rPr>", RegexOption.DOT_MATCHES_ALL).replace(it) { properties ->
                val value = properties.value
                if (listOf("<w:rtl/>", """<w:szCs w:val="22"/>""", """<w:bCs w:val="0"/>""", """<w:iCs w:val="0"/>""").all { tag -> tag in value }) {
                    value.replace(""" w:cs="Liberation Sans"""", "").replace("""<w:szCs w:val="22"/>""", "")
                        .replace("""<w:bCs w:val="0"/>""", "").replace("""<w:iCs w:val="0"/>""", "")
                } else value
            }
        }
        fun styles(source: ByteArray) = read(source).blocks.filterIsInstance<PdfParagraph>()
            .flatMap { it.runs.filterIsInstance<PdfTextRun>() }
            .map { it.text to it.style }
        assertEquals(styles(shared), styles(inherited))
    }

    @Test fun `equal font metrics make a complex script paragraph mark hint passive for visible Hebrew`() {
        fun source(fontHint: String, complexSize: Int = 24) = mutate("word/document.xml") {
            val mark = """<w:rPr><w:rFonts w:cs="Hebrew Reference"$fontHint/><w:b/><w:bCs/>
                <w:sz w:val="24"/><w:szCs w:val="$complexSize"/></w:rPr>""".trimIndent()
            it.replaceFirst("</w:pPr>", """<w:spacing w:line="240" w:lineRule="auto"/>$mark</w:pPr>""")
        }
        fun paragraphs(bytes: ByteArray) = read(bytes).blocks.filterIsInstance<PdfParagraph>()
        val explicit = paragraphs(source(""))
        val hinted = paragraphs(source(""" w:hint="cs""""))
        assertEquals(explicit.map { it.minimumLineStyle }, hinted.map { it.minimumLineStyle })
        assertEquals(explicit.map(::text), hinted.map(::text))
        assertEquals(12f, hinted.first().minimumLineStyle?.size)
        assertThrows(IllegalArgumentException::class.java) { read(source(""" w:hint="cs"""", complexSize = 26)) }
    }

    @Test fun `missing separate fonts and invalid sizes weights and direction reject explicitly`() {
        val cases = listOf<(String) -> String>(
            { it.replace("w:cs=\"Liberation Sans\"", "w:cs=\"Noto Sans Hebrew\"") },
            { it.replace("<w:szCs w:val=\"22\"/>", "<w:szCs w:val=\"0\"/>") },
            { it.replace("<w:bCs/>", "<w:bCs w:val=\"0\"/>") },
            { it.replace("<w:iCs/>", "<w:iCs w:val=\"0\"/>") },
            { it.replace("<w:szCs w:val=\"22\"/>", "") },
            { it.replace(" w:cs=\"Liberation Sans\"", "") },
            { it.replace("שלום עולם.", "שלום NuaForma עולם.") },
            { it.replaceFirst("<w:bidi/>", "<w:bidi><w:t>invalid</w:t></w:bidi>") },
            { it.replaceFirst("<w:bCs/>", "<w:bCs><w:b/></w:bCs>") },
            { it.replaceFirst("<w:rtl/>", "<w:rtl w:val=\"0\"/>") },
            { it.replaceFirst("<w:bidi/>", "<w:bidi w:val=\"maybe\"/>") }
        )
        for (change in cases) assertThrows(IllegalArgumentException::class.java) { read(mutate("word/document.xml", change)) }
    }

    @Test fun `forced complex-script overrides on fields and neutral-only runs reject`() {
        assertThrows(IllegalArgumentException::class.java) {
            read(mutate("word/footer1.xml") { it.replace("<w:rtl w:val=\"0\"/>", "<w:rtl/>") })
        }
        assertThrows(IllegalArgumentException::class.java) {
            read(mutate("word/document.xml") { it.replace("שלום עולם. המסמכים נבדקו והפרויקט מתקדם לפי התכנון.", "123.45") })
        }
    }

    private fun mutate(part: String, change: (String) -> String): ByteArray = mutate(part, fixture(), change)

    private fun mutate(part: String, source: ByteArray, change: (String) -> String): ByteArray {
        val result = ByteArrayOutputStream()
        ZipOutputStream(result).use { output -> ZipInputStream(source.inputStream()).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break; val bytes = input.readBytes()
                output.putNextEntry(ZipEntry(entry.name))
                output.write(if (entry.name == part) change(bytes.toString(Charsets.UTF_8)).also {
                    require(it != bytes.toString(Charsets.UTF_8))
                }.toByteArray(Charsets.UTF_8) else bytes)
                output.closeEntry()
            }
        } }
        return result.toByteArray()
    }
}
