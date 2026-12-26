package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.contracts.GenerationLogging
import dev.nuaforma.contracts.LoggingMode
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReadException
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.pdf.PdfAlignment
import dev.nuaforma.pdf.PdfFontFeatures
import dev.nuaforma.pdf.PdfKerning
import dev.nuaforma.pdf.PdfEastAsianNumberSpacing
import dev.nuaforma.pdf.PdfLineBreak
import dev.nuaforma.pdf.PdfLink
import dev.nuaforma.pdf.PdfNoteCall
import dev.nuaforma.pdf.PdfPageBreak
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativeEastAsianTextProfileTest {
    @Test
    fun `MS Gothic keeps its Word line leading and enables character wrapping in a left aligned body paragraph`() {
        val ordinary = read("MS Gothic", "left", "東京都の日本語です。")
        assertTrue(ordinary.eastAsianCharacterWrapping)
        assertEquals(3.256f, (ordinary.runs.single() as PdfTextRun).style.additionalLineLeading, .001f)

        val latin = read("MS Gothic", "left", "Reference")
        assertFalse(latin.eastAsianCharacterWrapping)
        assertEquals(3.256f, (latin.runs.single() as PdfTextRun).style.additionalLineLeading, .001f)

        assertFalse(read("MS Gothic", "both", "東京都").eastAsianCharacterWrapping)
        assertFalse(read("DejaVu Sans", "left", "東京都").eastAsianCharacterWrapping)
    }

    @Test
    fun `legacy width balancing is inactive when East Asian text contains no visible spaces`() {
        val expected = read("MS Gothic", "left", "資料、確認します。")
        val balanced = read("MS Gothic", "left", "資料、確認します。", balance = true)
        val expectedRun = expected.runs.single() as PdfTextRun
        val actualRun = balanced.runs.single() as PdfTextRun
        assertEquals(expectedRun.text, actualRun.text)
        assertEquals(expectedRun.style, actualRun.style)
        assertEquals(expected.eastAsianCharacterWrapping, balanced.eastAsianCharacterWrapping)
        for (separator in listOf(" ", "\u00A0", "\u3000")) {
            val failure = assertThrows(NativeDocxReadException::class.java) {
                read("MS Gothic", "left", "資料${separator}確認します。", balance = true)
            }
            assertEquals("word/settings.xml", failure.part)
        }
    }

    @Test
    fun `custom line start and end rules are applied to matching tagged horizontal text`() {
        val saved = """<w:noLineBreaksAfter w:lang="zh-CN" w:val="（"/><w:noLineBreaksBefore w:lang="zh-CN" w:val="）"/>"""
        val language = """<w:rPr><w:rFonts w:ascii="MS Gothic" w:hAnsi="MS Gothic" w:eastAsia="MS Gothic"/>
            <w:lang w:val="zh-CN" w:eastAsia="zh-CN"/></w:rPr>""".trimIndent()
        val text = "北京市（教育資料）"
        val wrapped = read("MS Gothic", "left", text, settings = saved, runProperties = language)
        assertTrue(wrapped.eastAsianCharacterWrapping)
        assertEquals("（", wrapped.eastAsianLineBreakRules?.cannotEndLine)
        assertEquals("）", wrapped.eastAsianLineBreakRules?.cannotStartLine)
        val disabled = read("MS Gothic", "left", text, settings = saved, runProperties = language,
            paragraphProperties = """<w:kinsoku w:val="false"/>""")
        assertTrue(disabled.eastAsianCharacterWrapping)
        assertNull(disabled.eastAsianLineBreakRules)

        assertThrows(NativeDocxReadException::class.java) {
            read("MS Gothic", "left", text, settings = saved)
        }
        assertThrows(NativeDocxReadException::class.java) {
            read("MS Gothic", "left", text, settings = saved, runProperties = language.replace(""" w:eastAsia="MS Gothic"""", ""))
        }
        assertThrows(NativeDocxReadException::class.java) {
            read("MS Gothic", "left", text, settings = saved.replace("zh-CN\" w:val=\"）", "ja-JP\" w:val=\"）"),
                runProperties = language)
        }
        assertThrows(NativeDocxReadException::class.java) {
            read("MS Gothic", "both", text, settings = saved, runProperties = language)
        }
    }

    @Test
    fun `a saved East Asian language inherited by matching direct fonts keeps custom line breaking`() {
        val rules = """<w:noLineBreaksAfter w:lang="zh-CN" w:val="（"/><w:noLineBreaksBefore w:lang="zh-CN" w:val="）"/>"""
        val fonts = """<w:rFonts w:ascii="STXihei" w:hAnsi="STXihei" w:eastAsia="STXihei"/>"""
        val language = """<w:lang w:val="en-US" w:eastAsia="zh-CN"/>"""
        val sample = "甲乙丙丁）资料甲（乙丙丁）"
        val baseline = read("STXihei", "left", sample, settings = rules, runProperties = "<w:rPr>$fonts$language</w:rPr>")
        val inherited = read("STXihei", "left", sample, settings = rules, runProperties = "<w:rPr>$fonts</w:rPr>",
            defaultEastAsianLanguage = "zh-CN")
        assertEquals(baseline.runs, inherited.runs)
        assertEquals(baseline.eastAsianLineBreakRules, inherited.eastAsianLineBreakRules)
        assertEquals("）", inherited.eastAsianLineBreakRules?.cannotStartLine)
        assertThrows(NativeDocxReadException::class.java) {
            read("STXihei", "left", sample, settings = rules, runProperties = "<w:rPr>$fonts</w:rPr>",
                defaultEastAsianLanguage = "ja-JP")
        }
    }

    @Test
    fun `separate East Asian font slots split a mixed text run on an exact body line`() {
        val fonts = """<w:rPr><w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:eastAsia="MS Gothic"/></w:rPr>"""
        val exactLine = """<w:spacing w:line="360" w:lineRule="exact"/>"""
        val text = "Ref01東京都（資料）End01"
        val body = read("Arial", "left", text, runProperties = fonts, paragraphProperties = exactLine)
        assertTrue(body.eastAsianCharacterWrapping)
        val runs = body.runs.filterIsInstance<PdfTextRun>()
        assertEquals(listOf("Ref01", "東京都（資料）", "End01"), runs.map { it.text })
        assertEquals(listOf("Arial", "MS-Gothic", "Arial"), runs.map { it.style.fontId })
        assertEquals("Arial", (read("Arial", "left", "Reference", runProperties = fonts).runs.single() as PdfTextRun).style.fontId)
        val automatic = read("Arial", "left", text, runProperties = fonts)
        assertTrue(automatic.eastAsianCharacterWrapping)
        assertEquals(runs.map { it.style.fontId }, automatic.runs.filterIsInstance<PdfTextRun>().map { it.style.fontId })
        assertThrows(NativeDocxReadException::class.java) {
            read("Arial", "left", text, runProperties = fonts,
                paragraphProperties = """<w:spacing w:line="360" w:lineRule="auto"/>""")
        }
    }

    @Test
    fun `qualified Office Chinese faces follow their saved font slot and hint`() {
        val text = "Ref01中国文字End01"
        val exact = """<w:spacing w:line="360" w:lineRule="exact"/>"""
        val automatic = """<w:spacing w:line="276" w:lineRule="auto"/>"""
        for (family in listOf("KaiTi", "STKaiti", "STXihei")) {
            val mixed = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="$family"/>
                <w:lang w:val="en-US" w:eastAsia="zh-CN"/></w:rPr>"""
            for (spacing in listOf(exact, automatic)) {
                val paragraph = read("Times New Roman", "center", text, runProperties = mixed, paragraphProperties = spacing)
                assertTrue(paragraph.eastAsianCharacterWrapping)
                val runs = paragraph.runs.filterIsInstance<PdfTextRun>()
                assertEquals(listOf("Times-New-Roman", family, "Times-New-Roman"), runs.map { it.style.fontId })
                assertEquals(spacing == automatic, runs[1].style.additionalLineLeading > 0f)
            }
            val bold = read("Times New Roman", "center", text,
                runProperties = mixed.replace("</w:rPr>", "<w:b/></w:rPr>"), paragraphProperties = automatic)
            assertTrue(bold.runs.filterIsInstance<PdfTextRun>()[1].style.additionalLineLeading > 0f)
            val hinted = mixed.replace("Times New Roman", family).replace(""" w:eastAsia="$family"""", """ w:eastAsia="$family" w:hint="eastAsia"""")
            val paragraph = read(family, "left", text, runProperties = hinted)
            assertTrue(paragraph.eastAsianCharacterWrapping)
            assertTrue(paragraph.runs.filterIsInstance<PdfTextRun>().all { it.style.fontId == family })
        }
    }

    @Test
    fun `Chinese character indents use inherited and printed sizes instead of their saved fallback`() {
        val fonts = """<w:rPr><w:rFonts w:ascii="SimSun" w:hAnsi="SimSun" w:eastAsia="SimSun"/>
            <w:sz w:val="24"/></w:rPr>"""
        val exact = """<w:spacing w:line="360" w:lineRule="exact"/>"""
        val sample = "甲乙丙丁资料附录甲乙丙丁"
        fun format(indent: String, run: String = fonts) = read("SimSun", "left", sample, runProperties = run,
            paragraphProperties = "$exact<w:ind $indent/>").format

        val first = format("""w:left="960" w:firstLineChars="100" w:firstLine="480"""")
        assertEquals(48f, first.leftIndent)
        assertEquals(12f, first.firstLineIndent)
        val hanging = format("""w:left="960" w:hangingChars="200" w:hanging="480"""")
        assertEquals(24f, hanging.leftIndent)
        assertEquals(-24f, hanging.firstLineIndent)
        val left = format("""w:leftChars="400" w:left="960" w:hangingChars="200"""")
        assertEquals(68f, left.leftIndent)
        assertEquals(-24f, left.firstLineIndent)
        val differentSize = format("""w:leftChars="400" w:firstLineChars="200"""",
            fonts.replace("w:val=\"24\"", "w:val=\"32\""))
        assertEquals(44f, differentSize.leftIndent)
        assertEquals(32f, differentSize.firstLineIndent)
        assertThrows(NativeDocxReadException::class.java) {
            format("""w:firstLineChars="100" w:hangingChars="200"""")
        }
    }

    @Test
    fun `a line-only grid preserves the printed glyph size for character indentation`() {
        val settings = """<w:themeFontLang w:val="en-US" w:eastAsia="zh-TW"/>
            <w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val runs = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="PMingLiU"/>
            <w:lang w:eastAsia="zh-TW"/><w:sz w:val="28"/></w:rPr>"""
        val indent = """<w:spacing w:lineRule="auto" w:line="240"/><w:ind w:firstLineChars="200" w:firstLine="100"/>"""
        fun paragraph(grid: String) = read("Times New Roman", "both", "\u8cc7\u6599\u6587\u4ef6",
            settings = settings, runProperties = runs, paragraphProperties = indent, sectionProperties = grid,
            defaultEastAsian = "PMingLiU", defaultComplexFont = "Times New Roman")
        val rendered = paragraph("""<w:docGrid w:type="lines" w:linePitch="360"/>""")
        assertEquals(28f, rendered.format.firstLineIndent)
        assertEquals(18f, rendered.lineGridPitch)
        assertThrows(NativeDocxReadException::class.java) {
            paragraph("""<w:docGrid w:type="linesAndChars" w:linePitch="360" w:charSpace="2446"/>""")
        }
    }

    @Test
    fun `a blank unpainted line retains its physical fallback for character indentation`() {
        val grid = """<w:docGrid w:type="lines" w:linePitch="360"/>"""
        val spacing = """<w:spacing w:lineRule="auto" w:line="240"/>"""
        fun paragraph(characters: String) = read("Times New Roman", "both", "", sectionProperties = grid,
            paragraphProperties = spacing + """<w:ind w:firstLineChars="$characters" w:firstLine="480"/>""")
        val blank = paragraph("200")
        assertEquals(24f, blank.format.firstLineIndent)
        assertEquals(18f, blank.lineGridPitch)
        assertTrue(blank.runs.filterIsInstance<PdfTextRun>().all { it.text.isBlank() })
        assertThrows(NativeDocxReadException::class.java) { paragraph("4001") }
    }

    @Test
    fun `horizontal SimSun body text enables East Asian wrapping on automatic and exact lines`() {
        val text = "東京都（資料）"
        val exactLine = """<w:spacing w:line="480" w:lineRule="exact"/>"""
        val defaultLeading = """<w:spacing w:line="276" w:lineRule="auto"/>"""
        for (spacing in listOf("", defaultLeading, exactLine)) {
            val paragraph = read("SimSun", "left", text, paragraphProperties = spacing)
            assertTrue(paragraph.eastAsianCharacterWrapping)
            val run = paragraph.runs.single() as PdfTextRun
            assertEquals(text, run.text)
            assertEquals("SimSun", run.style.fontId)
        }
        assertThrows(NativeDocxReadException::class.java) {
            read("SimSun", "left", "$text ABC", paragraphProperties = defaultLeading)
        }
        assertThrows(NativeDocxReadException::class.java) {
            read("SimSun", "left", text, paragraphProperties = defaultLeading.replace("276", "300"))
        }
    }

    @Test
    fun `separate Chinese language remains scoped to East Asian text`() {
        val properties = """<w:rPr><w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:eastAsia="MS Gothic"/>
            <w:lang w:val="en-US" w:eastAsia="zh-CN"/></w:rPr>""".trimIndent()
        val paragraph = read("Arial", "left", "Ref01東京都（資料）End01", runProperties = properties)
        val runs = paragraph.runs.filterIsInstance<PdfTextRun>()
        assertEquals(listOf("Ref01", "東京都（資料）", "End01"), runs.map { it.text })
        assertEquals(listOf("en-US", "zh-CN", "en-US"), runs.map { it.style.languageTag })
    }

    @Test
    fun `Japanese and Traditional Chinese retain their language and parenthesis line breaks`() {
        for (locale in listOf("ja-JP", "zh-TW")) {
            val properties = """<w:rPr><w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:eastAsia="MS Gothic"/>
                <w:lang w:val="en-US" w:eastAsia="$locale"/></w:rPr>""".trimIndent()
            val text = "Ref01東京都（資料）End01"
            val paragraph = read("Arial", "left", text, runProperties = properties)
            val runs = paragraph.runs.filterIsInstance<PdfTextRun>()
            assertEquals(listOf("en-US", locale, "en-US"), runs.map { it.style.languageTag })
            assertEquals("（", paragraph.eastAsianLineBreakRules?.cannotEndLine)
            assertEquals("）", paragraph.eastAsianLineBreakRules?.cannotStartLine)
            assertEquals(paragraph.eastAsianLineBreakRules, read("Arial", "left", text, runProperties = properties,
                paragraphProperties = "<w:kinsoku/>").eastAsianLineBreakRules)
            assertNull(read("Arial", "left", text, runProperties = properties,
                paragraphProperties = """<w:kinsoku w:val="false"/>""").eastAsianLineBreakRules)
        }
    }

    @Test
    fun `explicit East Asian hint keeps unambiguous ASCII and East Asian font slots`() {
        val fonts = """<w:rPr><w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:eastAsia="MS Gothic"/></w:rPr>"""
        val hinted = fonts.replace("/></w:rPr>", """ w:hint="eastAsia"/></w:rPr>""")
        val sample = "Ref01東京都（資料）End01"
        val plain = read("Arial", "left", sample, runProperties = fonts)
        val withHint = read("Arial", "left", sample, runProperties = hinted)
        assertEquals(plain.runs, withHint.runs)
        assertTrue(withHint.eastAsianCharacterWrapping)
        assertThrows(NativeDocxReadException::class.java) {
            read("Arial", "left", "Réf東京都", runProperties = hinted)
        }
    }

    @Test
    fun `a duplicate English East Asian locale stays passive without East Asian text`() {
        val language = """<w:rPr><w:lang w:val="en-US" w:eastAsia="en-US"/></w:rPr>"""
        val sample = "Example \u0645"
        val paragraph = read("Arial", "left", sample, runProperties = language)
        assertEquals("en-US", (paragraph.runs.single() as PdfTextRun).style.languageTag)
        assertThrows(NativeDocxReadException::class.java) {
            read("Arial", "left", sample, runProperties = language.replace("w:eastAsia=\"en-US\"", "w:eastAsia=\"ja-JP\""))
        }
    }

    @Test
    fun `horizontal character grid tracking remains active when paragraph line snapping is disabled`() {
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val text = "東京都（資料）"
        val snapped = read("MS Gothic", "left", text, sectionProperties = grid)
        val unsnapped = read("MS Gothic", "left", text, sectionProperties = grid,
            paragraphProperties = """<w:snapToGrid w:val="false"/>""")
        assertEquals(17.4f, snapped.lineGridPitch)
        assertNull(unsnapped.lineGridPitch)
        for (paragraph in listOf(snapped, unsnapped)) {
            assertTrue(paragraph.eastAsianCharacterWrapping)
            val style = (paragraph.runs.single() as PdfTextRun).style
            assertEquals(3435f / 4096f, style.characterSpacing)
        }
        assertThrows(NativeDocxReadException::class.java) {
            read("MS Gothic", "left", text, sectionProperties = grid,
                runProperties = """<w:rPr><w:snapToGrid w:val="false"/></w:rPr>""")
        }
    }

    @Test
    fun `modern character-grid tracking preserves centered bold Gothic and right-aligned Mincho`() {
        val options = """<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val gothic = """<w:rPr><w:rFonts w:ascii="MS Gothic" w:hAnsi="MS Gothic" w:eastAsia="MS Gothic"/>
            <w:b/><w:kern w:val="0"/><w:sz w:val="32"/><w:lang w:eastAsia="zh-TW"/></w:rPr>"""
        val heading = read("MS Gothic", "center", "日本語資料", settings = options, sectionProperties = grid,
            runProperties = gothic, japaneseFontHasPairPositioning = false)
        val mincho = """<w:rPr><w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:eastAsia="MS Mincho"/>
            <w:lang w:eastAsia="ja-JP"/></w:rPr>"""
        val signature = read("Arial", "right", "　　資料（案）", settings = options, sectionProperties = grid,
            runProperties = mincho)
        assertEquals(PdfAlignment.CENTER, heading.format.alignment)
        assertEquals(PdfAlignment.RIGHT, signature.format.alignment)
        for (paragraph in listOf(heading, signature)) {
            assertEquals(17.4f, paragraph.lineGridPitch)
            assertTrue(paragraph.eastAsianCharacterWrapping)
            assertTrue(paragraph.runs.filterIsInstance<PdfTextRun>().all { it.style.characterSpacing == 3435f / 4096f })
        }
    }

    @Test
    fun `right-aligned Japanese grid text ignores kerning only when its font has no pair positioning`() {
        val options = """<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        for ((face, locale) in listOf("MS Gothic" to "zh-TW", "MS Mincho" to "ja-JP")) {
            val text = "　　資料案　　"
            val properties = """<w:rPr><w:rFonts w:ascii="$face" w:hAnsi="$face" w:eastAsia="$face"/>
                <w:kern w:val="2"/><w:lang w:eastAsia="$locale"/></w:rPr>"""
            fun qualified(fontHasPairs: Boolean) = read(face, "right", text, settings = options, sectionProperties = grid,
                runProperties = properties, japaneseFontHasPairPositioning = fontHasPairs)
            val actual = qualified(false)
            assertEquals(PdfAlignment.RIGHT, actual.format.alignment)
            assertTrue(actual.eastAsianCharacterWrapping)
            assertEquals(text, actual.runs.filterIsInstance<PdfTextRun>().joinToString("") { it.text })
            assertTrue(actual.runs.filterIsInstance<PdfTextRun>().all { it.style.fontFeatures.kerning == PdfKerning.NONE })
            assertThrows(NativeDocxReadException::class.java) { qualified(true) }
        }
    }

    @Test
    fun `modern Traditional Chinese Ming text preserves line leading and punctuation compression`() {
        val settings = """<w:characterSpacingControl w:val="compressPunctuation"/>
            <w:themeFontLang w:val="en-US" w:eastAsia="zh-TW"/>
            <w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val runs = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="PMingLiU"/>
            <w:lang w:eastAsia="zh-TW"/><w:sz w:val="22"/></w:rPr>"""
        fun paragraph(preferences: String, inCell: Boolean = false, locale: String = "zh-TW") =
            read("Times New Roman", if (inCell) "both" else "left", "資料（案）、「文件」", settings = preferences,
                runProperties = runs.replace("zh-TW", locale), defaultEastAsian = "PMingLiU",
                defaultComplexFont = "Times New Roman", inCell = inCell)
        for (inCell in listOf(false, true)) {
            val active = paragraph(settings, inCell)
            val disabled = paragraph(settings.replace("compressPunctuation", "doNotCompress"), inCell)
            val hongKong = paragraph(settings, inCell, "zh-HK")
            assertEquals("zh-HK", (hongKong.runs.single() as PdfTextRun).style.languageTag)
            assertTrue(hongKong.eastAsianPunctuationCompression)
            assertTrue(active.eastAsianCharacterWrapping)
            assertTrue(active.eastAsianPunctuationCompression)
            assertFalse(disabled.eastAsianPunctuationCompression)
            assertEquals(1f, active.eastAsianPunctuationCompressionFactor)
            assertEquals(3.3f, (active.runs.single() as PdfTextRun).style.additionalLineLeading, .001f)
        }
        assertThrows(NativeDocxReadException::class.java) {
            paragraph(settings.replace("compressPunctuation", "compressPunctuationAndJapaneseKana"))
        }
    }

    @Test
    fun `modern character-grid headings preserve single-line justification and centered text`() {
        val options = """<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val gothic = """<w:rPr><w:rFonts w:ascii="MS Gothic" w:hAnsi="MS Gothic" w:eastAsia="MS Gothic"/>
            <w:b/><w:kern w:val="2"/><w:lang w:eastAsia="ja-JP"/></w:rPr>"""
        val mincho = """<w:rPr><w:rFonts w:ascii="MS Mincho" w:hAnsi="MS Mincho" w:eastAsia="MS Mincho"/>
            <w:kern w:val="2"/><w:lang w:eastAsia="zh-TW"/></w:rPr>"""
        val justified = read("MS Gothic", "both", "日本語資料", settings = options, sectionProperties = grid,
            runProperties = gothic, japaneseFontHasPairPositioning = false)
        val centered = read("MS Mincho", "center", "資料説明", settings = options, sectionProperties = grid,
            runProperties = mincho, japaneseFontHasPairPositioning = false)
        assertEquals(PdfAlignment.JUSTIFY, justified.format.alignment)
        assertTrue(justified.explicitLineBreaksOnly)
        val regular = gothic.replace("<w:b/>", "")
        for ((saved, alignment) in listOf("both" to PdfAlignment.JUSTIFY, "left" to PdfAlignment.LEFT)) {
            val text = read("MS Gothic", saved, "日本語資料。", settings = options, sectionProperties = grid,
                runProperties = regular, japaneseFontHasPairPositioning = false)
            assertEquals(alignment, text.format.alignment)
            assertEquals(alignment == PdfAlignment.JUSTIFY, text.explicitLineBreaksOnly)
            assertEquals(PdfFontFeatures(), (text.runs.single() as PdfTextRun).style.fontFeatures)
        }
        assertEquals(PdfAlignment.CENTER, centered.format.alignment)
        assertTrue(centered.eastAsianCharacterWrapping)
        assertThrows(NativeDocxReadException::class.java) {
            read("MS Mincho", "center", "資料説明", settings = options, sectionProperties = grid, runProperties = mincho)
        }
    }

    @Test
    fun `a blank justified paragraph keeps its vertical grid without character advances`() {
        val settings = """<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val blank = read("MS Gothic", "both", "", settings = settings, sectionProperties = grid,
            paragraphProperties = """<w:spacing w:lineRule="auto" w:line="240"/>""",
            defaultEastAsian = "MS Gothic", defaultEastAsianLanguage = "ja-JP", japaneseFontHasPairPositioning = false)
        assertEquals(PdfAlignment.JUSTIFY, blank.format.alignment)
        assertEquals(17.4f, requireNotNull(blank.lineGridPitch), .001f)
        assertTrue(blank.runs.all { it is PdfTextRun && it.text.isBlank() && it.style.characterSpacing == 0f })
    }

    @Test
    fun `Traditional Chinese Ming text preserves minimum line height with an explicit baseline`() {
        val settings = """<w:characterSpacingControl w:val="compressPunctuation"/>
            <w:themeFontLang w:val="en-US" w:eastAsia="zh-TW"/>
            <w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val runs = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="PMingLiU"/>
            <w:lang w:eastAsia="zh-TW"/><w:sz w:val="22"/></w:rPr>"""
        fun paragraph(alignment: String) = read("Times New Roman", "both", "資料（案）、「文件」", settings = settings,
            runProperties = runs, paragraphProperties = """<w:spacing w:line="360" w:lineRule="atLeast"/>$alignment""",
            defaultEastAsian = "PMingLiU", defaultComplexFont = "Times New Roman")
        for (alignment in listOf("", """<w:textAlignment w:val="baseline"/>""")) {
            val result = paragraph(alignment)
            assertEquals(18f, result.minimumLineHeight)
            assertTrue(result.eastAsianCharacterWrapping)
            assertTrue(result.eastAsianPunctuationCompression)
        }
        assertThrows(NativeDocxReadException::class.java) {
            paragraph("""<w:textAlignment w:val="center"/>""")
        }
    }

    @Test
    fun `modern Japanese character grids retain centered cell labels and Mincho indentation`() {
        val settings = """<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val gothic = """<w:rPr><w:rFonts w:ascii="MS Gothic" w:hAnsi="MS Gothic" w:eastAsia="MS Gothic" w:hint="eastAsia"/>
            <w:b/><w:kern w:val="2"/><w:lang w:eastAsia="ja-JP"/></w:rPr>"""
        val cell = read("MS Gothic", "center", "東 京 日 本", settings = settings, sectionProperties = grid,
            runProperties = gothic, inCell = true, cellVerticalAlignment = "center", japaneseFontHasPairPositioning = false)
        assertEquals(PdfAlignment.CENTER, cell.format.alignment)
        assertTrue(cell.eastAsianCharacterWrapping)
        assertEquals("東 京 日 本", cell.runs.filterIsInstance<PdfTextRun>().joinToString("") { it.text })
        val mincho = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="MS Mincho"/>
            <w:kern w:val="2"/><w:lang w:eastAsia="ja-JP"/></w:rPr>"""
        val heading = read("Times New Roman", "both", "\u3000\u3000資料説明", settings = settings, sectionProperties = grid,
            runProperties = mincho, japaneseFontHasPairPositioning = false)
        assertEquals(PdfAlignment.JUSTIFY, heading.format.alignment)
        assertTrue(heading.explicitLineBreaksOnly)
        assertEquals("\u3000\u3000資料説明", heading.runs.filterIsInstance<PdfTextRun>().joinToString("") { it.text })
    }

    @Test
    fun `Japanese grid text preserves Kana and a zero minimum in a vertically centered cell`() {
        val settings = """<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val gothic = """<w:rPr><w:rFonts w:ascii="MS Gothic" w:hAnsi="MS Gothic" w:eastAsia="MS Gothic" w:hint="eastAsia"/>
            <w:kern w:val="2"/><w:lang w:eastAsia="ja-JP"/></w:rPr>"""
        val cell = read("MS Gothic", "both", "日本語の資料", settings = settings, sectionProperties = grid,
            runProperties = gothic, paragraphProperties = """<w:spacing w:line="0" w:lineRule="atLeast"/>""",
            inCell = true, cellVerticalAlignment = "center", japaneseFontHasPairPositioning = false)
        assertEquals(1f, cell.format.automaticLineSpacing?.multiple)
        assertNull(cell.minimumLineHeight)
        assertTrue(cell.eastAsianCharacterWrapping)
        val mincho = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="MS Mincho"/>
            <w:kern w:val="2"/><w:lang w:eastAsia="ja-JP"/></w:rPr>"""
        val text = "\u3000\u3000説明の資料"
        val body = read("Times New Roman", "both", text, settings = settings, sectionProperties = grid,
            runProperties = mincho, japaneseFontHasPairPositioning = false)
        assertEquals(text, body.runs.filterIsInstance<PdfTextRun>().joinToString("") { it.text })
        assertTrue(body.explicitLineBreaksOnly)
    }

    @Test
    fun `uniform underlined Traditional Ming headings keep their punctuation on one line`() {
        val settings = """<w:characterSpacingControl w:val="compressPunctuation"/>
            <w:themeFontLang w:val="en-US" w:eastAsia="zh-TW"/>
            <w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val runs = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="PMingLiU"/>
            <w:b/><w:bCs/><w:u w:val="single"/><w:lang w:eastAsia="zh-TW"/><w:sz w:val="22"/></w:rPr>"""
        fun paragraph(properties: String) = read("Times New Roman", "both", "資料說明：文件附件", settings = settings,
            runProperties = properties, defaultEastAsian = "PMingLiU", defaultComplexFont = "Times New Roman")
        val heading = paragraph(runs)
        assertTrue(heading.explicitLineBreaksOnly)
        assertFalse(heading.eastAsianPunctuationCompression)
        val style = heading.runs.filterIsInstance<PdfTextRun>().single().style
        assertTrue(style.underline)
        val metrics = requireNotNull(style.underlineMetrics)
        assertEquals(2.04f, metrics.descent * style.size, .001f)
        assertEquals(.6f, metrics.thickness * style.size, .001f)
        assertEquals(metrics, style.copy().underlineMetrics)
        assertThrows(NativeDocxReadException::class.java) {
            paragraph(runs.replace("w:val=\"single\"", "w:val=\"dotted\""))
        }
    }

    @Test
    fun `short shaded Traditional Ming headings keep their shading and punctuation`() {
        val settings = """<w:characterSpacingControl w:val="compressPunctuation"/>
            <w:themeFontLang w:val="en-US" w:eastAsia="zh-TW"/>
            <w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val runs = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="PMingLiU"/>
            <w:lang w:eastAsia="zh-TW"/><w:b/><w:sz w:val="28"/><w:shd w:val="clear" w:color="auto" w:fill="B6D7EF"/></w:rPr>"""
        val heading = read("Times New Roman", "both", "\u8cc7\u6599\uff08\u6587\u4ef6\uff09", settings = settings,
            runProperties = runs, paragraphProperties = """<w:outlineLvl w:val="1"/><w:spacing w:lineRule="auto" w:line="240"/>""",
            sectionProperties = """<w:docGrid w:type="lines" w:linePitch="360"/>""",
            defaultEastAsian = "PMingLiU", defaultComplexFont = "Times New Roman", bookmark = "ShadedHeading")
        assertTrue(heading.explicitLineBreaksOnly)
        assertFalse(heading.eastAsianPunctuationCompression)
        val runsWithShading = heading.runs.filterIsInstance<PdfTextRun>()
        assertTrue(runsWithShading.all { it.style.background != null && it.style.backgroundUsesFontMetrics })
        assertEquals(listOf("ShadedHeading"), runsWithShading.flatMap { it.navigation?.destinations.orEmpty() }.map { it.name })

        val font = runs.replace("""<w:shd w:val="clear" w:color="auto" w:fill="B6D7EF"/>""", "")
        val partial = read("Times New Roman", "both", "\u8cc7\u6599\uff1a", settings = settings,
            runProperties = font, paragraphProperties = """<w:spacing w:lineRule="auto" w:line="240"/>""",
            sectionProperties = """<w:docGrid w:type="lines" w:linePitch="360"/>""",
            defaultEastAsian = "PMingLiU", defaultComplexFont = "Times New Roman",
            trailingRuns = """<w:r>$runs<w:t>&#x6587;&#x4EF6;</w:t></w:r>""")
        val partialRuns = partial.runs.filterIsInstance<PdfTextRun>()
        assertTrue(partial.explicitLineBreaksOnly)
        assertFalse(partialRuns.first().style.backgroundUsesFontMetrics)
        assertTrue(partialRuns.last().style.backgroundUsesFontMetrics)
    }

    @Test
    fun `a line grid spacing rejection identifies the affected paragraph`() {
        val error = assertThrows(NativeDocxReadException::class.java) {
            read("DejaVu Sans", "left", "Grid example",
                sectionProperties = """<w:docGrid w:type="lines" w:linePitch="360"/>""",
                paragraphProperties = """<w:spacing w:line="360" w:lineRule="auto"/>""",
                context = GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT)))
        }
        assertEquals("Document line grid requires ordinary single-spaced body text", error.message)
        assertEquals("paragraph:1", error.documentLocation)
        assertEquals("word/document.xml", error.part)
        assertEquals("w:p", error.sourceContext.construct)
        assertEquals("/w:document[1]/w:body[1]/w:p[1]", error.sourceContext.path)
    }

    @Test
    fun `a hard page break keeps Traditional Ming character layout in a line grid`() {
        val settings = """<w:themeFontLang w:val="en-US" w:eastAsia="zh-TW"/>
            <w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val runs = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="PMingLiU"/>
            <w:lang w:eastAsia="zh-TW"/><w:sz w:val="24"/></w:rPr>"""
        val rendered = read("Times New Roman", "both", "\u8cc7\u6599", settings = settings, runProperties = runs,
            paragraphProperties = """<w:spacing w:lineRule="auto" w:line="240"/>""",
            sectionProperties = """<w:docGrid w:type="lines" w:linePitch="360"/>""",
            defaultEastAsian = "PMingLiU", defaultComplexFont = "Times New Roman",
            trailingRuns = """<w:r><w:br w:type="page"/></w:r><w:r>$runs<w:t>&#x6587;&#x4EF6;</w:t></w:r>""")
        assertTrue(rendered.eastAsianCharacterWrapping)
        assertTrue(rendered.explicitLineBreaksOnly)
        assertEquals(1, rendered.runs.count { it is PdfPageBreak })
        assertEquals(18f, rendered.lineGridPitch)
    }

    @Test
    fun `a Traditional Ming grid keeps the explicit font choice for ellipsis and em dash`() {
        val settings = """<w:themeFontLang w:val="en-US" w:eastAsia="zh-TW"/>
            <w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val normal = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="PMingLiU"/>
            <w:lang w:eastAsia="zh-TW"/><w:sz w:val="24"/></w:rPr>"""
        val hinted = normal.replace("""w:eastAsia="PMingLiU"/>""", """w:eastAsia="PMingLiU" w:hint="eastAsia"/>""")
        fun paragraph(text: String, extra: String = "") = read("Times New Roman", "both", text, settings = settings,
            runProperties = normal, paragraphProperties = """<w:spacing w:lineRule="auto" w:line="240"/>""",
            sectionProperties = """<w:docGrid w:type="lines" w:linePitch="360"/>""",
            defaultEastAsian = "PMingLiU", defaultComplexFont = "Times New Roman", trailingRuns = extra)
        val western = paragraph("資料……——文字")
        assertTrue(western.eastAsianCharacterWrapping)
        assertEquals(listOf("PMingLiU", "Times-New-Roman", "PMingLiU"),
            western.runs.filterIsInstance<PdfTextRun>().map { it.style.fontId })
        assertFalse(western.runs.filterIsInstance<PdfTextRun>().any { it.style.eastAsianDashAndEllipsis })
        val eastern = paragraph("資料", """<w:r>$hinted<w:t>&#x2026;&#x2026;&#x2014;&#x2014;</w:t></w:r>
            <w:r>$normal<w:t>&#x6587;&#x5B57;</w:t></w:r>""")
        assertTrue(eastern.eastAsianCharacterWrapping)
        val fullwidth = eastern.runs.filterIsInstance<PdfTextRun>().single { it.text == "……——" }.style
        assertTrue(eastern.runs.filterIsInstance<PdfTextRun>().all { it.style.fontId == "PMingLiU" })
        assertTrue(fullwidth.eastAsianDashAndEllipsis)
        assertTrue(fullwidth.copy(size = 14f).eastAsianDashAndEllipsis)
        assertNotEquals(fullwidth, fullwidth.withEastAsianDashAndEllipsis(false))
    }

    @Test
    fun `a level-zero Wingdings bullet keeps Traditional Ming punctuation and its hanging indent`() {
        val settings = """<w:characterSpacingControl w:val="compressPunctuation"/>
            <w:themeFontLang w:val="en-US" w:eastAsia="zh-TW"/>
            <w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val runs = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="PMingLiU"/>
            <w:lang w:eastAsia="zh-TW"/><w:sz w:val="22"/></w:rPr>"""
        val options = """<w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr>"""
        val list = """<w:abstractNum w:abstractNumId="0"><w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="bullet"/>
            <w:lvlText w:val="&#xF06C;"/><w:lvlJc w:val="left"/><w:pPr><w:ind w:left="360" w:hanging="360"/></w:pPr>
            <w:rPr><w:rFonts w:ascii="Wingdings" w:hAnsi="Wingdings" w:hint="default"/></w:rPr></w:lvl></w:abstractNum>
            <w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num>"""
        fun paragraph(numbering: String, indentation: String = "", inherited: Boolean = false) = read("Times New Roman", "both", "資料（案）、「文件」", settings = settings,
            runProperties = runs, paragraphProperties = options + indentation, numbering = numbering,
            defaultEastAsian = "PMingLiU", defaultComplexFont = "Times New Roman",
            paragraphStyleProperties = if (inherited) """<w:ind w:left="720"/>""" else null)
        val rendered = paragraph(list, inherited = true)
        assertTrue(rendered.eastAsianCharacterWrapping)
        assertTrue(rendered.eastAsianPunctuationCompression)
        assertEquals(18f, rendered.format.leftIndent, .001f)
        assertTrue(rendered.explicitLineBreaksOnly)
        assertTrue(requireNotNull(rendered.listLabel).useIndentAsImplicitTab)
        val direct = paragraph(list, """<w:ind w:left="480"/>""", inherited = true)
        assertEquals(24f, direct.format.leftIndent, .001f)
        assertTrue(requireNotNull(direct.listLabel).useIndentAsImplicitTab)
        assertThrows(NativeDocxReadException::class.java) {
            paragraph(list.replace("&#xF06C;", "o"))
        }
    }

    @Test
    fun `Japanese grids preserve the middle dot and fullwidth parentheses`() {
        val settings = """<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val gothic = """<w:rPr><w:rFonts w:ascii="MS Gothic" w:hAnsi="MS Gothic" w:eastAsia="MS Gothic" w:hint="eastAsia"/>
            <w:kern w:val="2"/><w:lang w:eastAsia="ja-JP"/></w:rPr>"""
        val cellText = "日本語・資料"
        val cell = read("MS Gothic", "both", cellText, settings = settings, sectionProperties = grid,
            runProperties = gothic, paragraphProperties = """<w:spacing w:line="0" w:lineRule="atLeast"/>""",
            inCell = true, cellVerticalAlignment = "center", japaneseFontHasPairPositioning = false)
        assertEquals(cellText, cell.runs.filterIsInstance<PdfTextRun>().single().text)
        assertTrue(cell.eastAsianCharacterWrapping)

        val mincho = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="MS Mincho"/>
            <w:kern w:val="2"/><w:lang w:eastAsia="ja-JP"/></w:rPr>"""
        val heading = "\u3000\u3000説明（資料）"
        val body = read("Times New Roman", "both", heading, settings = settings, sectionProperties = grid,
            runProperties = mincho, japaneseFontHasPairPositioning = false)
        assertEquals(heading, body.runs.filterIsInstance<PdfTextRun>().single().text)
        assertTrue(body.explicitLineBreaksOnly)
    }

    @Test
    fun `balanced Japanese grids keep the middle dot full-width`() {
        val settings = """<w:compat><w:balanceSingleByteDoubleByteWidth/>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val gothic = """<w:rPr><w:rFonts w:ascii="MS Gothic" w:hAnsi="MS Gothic" w:eastAsia="MS Gothic" w:hint="eastAsia"/>
            <w:kern w:val="2"/><w:lang w:eastAsia="ja-JP"/></w:rPr>"""
        val text = "日本語・資料"
        val cell = read("MS Gothic", "both", text, settings = settings, sectionProperties = grid,
            runProperties = gothic, paragraphProperties = """<w:spacing w:line="0" w:lineRule="atLeast"/>""",
            inCell = true, cellVerticalAlignment = "center", japaneseFontHasPairPositioning = false)
        val printed = cell.runs.filterIsInstance<PdfTextRun>().single()
        assertEquals(text, printed.text)
        assertEquals(3435f / 4096f, printed.style.characterSpacing)
    }

    @Test
    fun `a justified Japanese grid heading keeps separate Latin tracking when automatic spacing is off`() {
        val settings = """<w:compat><w:balanceSingleByteDoubleByteWidth/>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val font = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="MS Mincho"/>
            <w:kern w:val="2"/><w:lang w:eastAsia="ja-JP"/></w:rPr>"""
        val later = """<w:r>$font<w:t>ZX-ABC</w:t></w:r><w:r>$font<w:t>レール）</w:t></w:r>"""
        val spacing = """<w:autoSpaceDE w:val="0"/><w:autoSpaceDN w:val="0"/>"""
        fun paragraph(options: String) = read("Times New Roman", "both", "資料（文書，", settings = settings,
            sectionProperties = grid, runProperties = font, paragraphProperties = options, defaultEastAsian = "MS Mincho",
            defaultEastAsianLanguage = "ja-JP", japaneseFontHasPairPositioning = false, trailingRuns = later)
        val heading = paragraph(spacing)
        assertTrue(heading.explicitLineBreaksOnly)
        val parts = heading.runs.filterIsInstance<PdfTextRun>()
        assertEquals(3435f / 4096f, parts.first().style.characterSpacing)
        assertEquals(3435f / 8192f, parts.single { it.text == "ZX-ABC" }.style.characterSpacing)
        assertThrows(NativeDocxReadException::class.java) { paragraph("") }
    }

    @Test
    fun `Japanese fonts preserve right-aligned cell grids and Chinese Mincho headings`() {
        val settings = """<w:compat><w:balanceSingleByteDoubleByteWidth/><w:adjustLineHeightInTable/>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val gothic = """<w:rPr><w:rFonts w:ascii="MS Gothic" w:hAnsi="MS Gothic" w:eastAsia="MS Gothic" w:hint="eastAsia"/>
            <w:kern w:val="2"/><w:lang w:eastAsia="zh-TW"/></w:rPr>"""
        val right = read("MS Gothic", "right", "日本語　　資料", settings = settings, sectionProperties = grid,
            runProperties = gothic, inCell = true, cellVerticalAlignment = "center", japaneseFontHasPairPositioning = false,
            additionalCellParagraphProperties = """<w:wordWrap w:val="0"/>""")
        assertEquals(PdfAlignment.RIGHT, right.format.alignment)
        assertTrue(right.eastAsianCharacterWrapping)
        assertNull(right.lineGridPitch)

        val mincho = """<w:rPr><w:rFonts w:ascii="MS Mincho" w:hAnsi="MS Mincho" w:eastAsia="MS Mincho"/>
            <w:kern w:val="2"/><w:lang w:eastAsia="zh-CN"/></w:rPr>"""
        val body = read("MS Mincho", "both", "３．資料", settings = settings, sectionProperties = grid,
            runProperties = mincho, japaneseFontHasPairPositioning = false)
        assertTrue(body.explicitLineBreaksOnly)
        assertEquals(3435f / 4096f, (body.runs.single() as PdfTextRun).style.characterSpacing)
    }

    @Test
    fun `balanced Gothic cells keep the gaps around half width numbers`() {
        val settings = """<w:themeFontLang w:val="en-US" w:eastAsia="ja-JP"/>
            <w:compat><w:balanceSingleByteDoubleByteWidth/><w:adjustLineHeightInTable/>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val run = """<w:rPr><w:rFonts w:ascii="MS Gothic" w:hAnsi="MS Gothic" w:eastAsia="MS Gothic" w:hint="eastAsia"/>
            <w:lang w:eastAsia="zh-TW"/><w:sz w:val="24"/></w:rPr>"""
        fun paragraph(properties: String, extraSettings: String = "") = read("MS Gothic", "both", "\u65e5\u672c\uff1a\u306f",
            settings = settings + extraSettings,
            sectionProperties = grid, runProperties = run, paragraphProperties = properties,
            defaultEastAsian = "MS Gothic", defaultEastAsianLanguage = "zh-TW", inCell = true,
            cellVerticalAlignment = "center", defaultComplexFont = "Times New Roman", japaneseFontHasPairPositioning = false,
            trailingRuns = """<w:r>$run<w:t>12</w:t></w:r><w:r>$run<w:t>&#x8CC7;&#x6599;</w:t></w:r>""",
            additionalCellParagraphProperties = "")
        val rendered = paragraph("")
        val gap = (12f + 3435f / 4096f) / 4f
        assertEquals(PdfEastAsianNumberSpacing(gap, gap), rendered.eastAsianNumberSpacing)
        val digitStyle = rendered.runs.filterIsInstance<PdfTextRun>().single { it.text == "12" }.style
        assertEquals(3435f / 8192f, digitStyle.characterSpacing)
        val disabled = paragraph("""<w:autoSpaceDN w:val="0"/>""")
        assertNull(disabled.eastAsianNumberSpacing)
        val compressed = paragraph("", """<w:characterSpacingControl w:val="compressPunctuation"/>""")
        assertEquals(rendered.runs, compressed.runs)
        assertFalse(compressed.eastAsianPunctuationCompression)
    }

    @Test
    fun `Chinese Mincho circles and ideographic spaces occupy full width grid positions`() {
        val settings = """<w:compat><w:balanceSingleByteDoubleByteWidth/>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val run = """<w:rPr><w:rFonts w:ascii="MS Mincho" w:hAnsi="MS Mincho" w:eastAsia="MS Mincho" w:hint="eastAsia"/>
            <w:lang w:eastAsia="zh-CN"/><w:sz w:val="24"/></w:rPr>"""
        val rendered = read("MS Mincho", "both", "\u3000\u25cb\u8cc7\u6599", settings = settings,
            sectionProperties = grid, runProperties = run,
            defaultEastAsian = "MS Mincho", defaultEastAsianLanguage = "ja-JP", japaneseFontHasPairPositioning = false)
        assertTrue(rendered.explicitLineBreaksOnly)
        assertTrue(rendered.runs.filterIsInstance<PdfTextRun>().all { it.style.characterSpacing == 3435f / 4096f })
    }

    @Test
    fun `Mincho grids keep kana and fullwidth wave symbols with the surrounding Han`() {
        val settings = """<w:themeFontLang w:val="en-US" w:eastAsia="ja-JP"/>
            <w:characterSpacingControl w:val="compressPunctuation"/><w:compat><w:balanceSingleByteDoubleByteWidth/>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        for (locale in listOf("ja-JP", "zh-CN", "zh-TW")) {
            val font = """<w:rPr><w:rFonts w:ascii="MS Mincho" w:hAnsi="MS Mincho" w:eastAsia="MS Mincho" w:hint="eastAsia"/>
                <w:lang w:eastAsia="$locale"/><w:sz w:val="24"/></w:rPr>"""
            val rendered = read("MS Mincho", "both", "\u3000\u8cc7\u6599\u306f\uff5e\u25cb\uff08\u6848\uff09",
                settings = settings, sectionProperties = grid, runProperties = font,
                defaultEastAsian = "MS Mincho", defaultEastAsianLanguage = "ja-JP", defaultComplexFont = "Times New Roman", japaneseFontHasPairPositioning = false)
            assertTrue(rendered.eastAsianCharacterWrapping)
            assertTrue(rendered.explicitLineBreaksOnly)
            assertFalse(rendered.eastAsianPunctuationCompression)
            assertTrue(rendered.runs.filterIsInstance<PdfTextRun>().all { it.style.characterSpacing == 3435f / 4096f })
        }
    }

    @Test
    fun `a centered Gothic label keeps its matching physical cell width when table width is automatic`() {
        val settings = """<w:compat><w:balanceSingleByteDoubleByteWidth/>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val run = """<w:rPr><w:rFonts w:ascii="MS Gothic" w:hAnsi="MS Gothic" w:eastAsia="MS Gothic"/>
            <w:lang w:eastAsia="ja-JP"/><w:sz w:val="22"/></w:rPr>"""
        fun paragraph(text: String, implicit: Boolean, leading: String = "") = read("MS Gothic", "both", text, settings = settings,
            sectionProperties = grid, runProperties = run, defaultEastAsian = "MS Gothic", defaultEastAsianLanguage = "ja-JP",
            inCell = true, cellVerticalAlignment = "center", japaneseFontHasPairPositioning = false, implicitCellLayout = implicit,
            leadingRuns = leading)
        val fixed = paragraph("\u6587\u4ef6\u3000\u306e\u8cc7\u6599", false)
        val printed = paragraph("\u6587\u4ef6\u3000\u306e\u8cc7\u6599", true)
        assertEquals(fixed.runs, printed.runs)
        assertTrue(printed.eastAsianCharacterWrapping)
        assertTrue(printed.explicitLineBreaksOnly)
        val savedPageBreaks = """<w:r><w:br w:type="page"/></w:r>""".repeat(2)
        assertEquals(printed.runs, paragraph("\u6587\u4ef6\u3000\u306e\u8cc7\u6599", true, savedPageBreaks).runs)
        assertThrows(NativeDocxReadException::class.java) { paragraph("\u6587\u4ef6 name", true) }
    }

    @Test
    fun `a saved Gothic spanning grid keeps centered labels and empty merged cells`() {
        val settings = """<w:characterSpacingControl w:val="compressPunctuation"/><w:themeFontLang w:val="en-US" w:eastAsia="ja-JP"/>
            <w:compat><w:balanceSingleByteDoubleByteWidth/><w:adjustLineHeightInTable/>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val run = """<w:rPr><w:rFonts w:ascii="MS Gothic" w:hAnsi="MS Gothic" w:eastAsia="MS Gothic"/>
            <w:b/><w:lang w:eastAsia="ja-JP"/><w:sz w:val="22"/></w:rPr>"""
        val emptySpan = """<w:tc><w:tcPr><w:tcW w:w="3200" w:type="dxa"/><w:gridSpan w:val="2"/>
            <w:vAlign w:val="center"/></w:tcPr><w:p/></w:tc>"""
        fun paragraph(implicit: Boolean, remaining: String = emptySpan, label: String = "製品安全管理規定（社内向け）") =
            read("MS Gothic", "center", label, settings = settings, sectionProperties = grid, runProperties = run,
            defaultEastAsian = "MS Gothic", defaultEastAsianLanguage = "ja-JP", inCell = true, cellColumns = 3,
            leadingCellColumns = 1, cellVerticalAlignment = "center", japaneseFontHasPairPositioning = false,
            implicitCellLayout = implicit, remainingCellMarkup = remaining, defaultComplexFont = "Times New Roman",
            paragraphProperties = """<w:spacing w:lineRule="atLeast" w:line="0"/>""")
        val fixed = paragraph(false)
        val saved = paragraph(true)
        assertEquals(fixed.runs, saved.runs)
        assertEquals(PdfAlignment.CENTER, saved.format.alignment)
        assertTrue(saved.eastAsianCharacterWrapping)
        assertFalse(saved.eastAsianPunctuationCompression)
        assertNull(saved.lineGridPitch)
        assertThrows(NativeDocxReadException::class.java) { paragraph(true, emptySpan.replace("3200", "3199")) }
        assertThrows(NativeDocxReadException::class.java) { paragraph(true, label = "資料"+ "A".repeat(80)) }
    }

    @Test
    fun `a vertically centered Gothic cell spans columns in an exact saved character grid`() {
        val settings = """<w:themeFontLang w:val="en-US" w:eastAsia="ja-JP"/>
            <w:compat><w:adjustLineHeightInTable/><w:balanceSingleByteDoubleByteWidth/>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val run = """<w:rPr><w:rFonts w:ascii="MS Gothic" w:hAnsi="MS Gothic" w:eastAsia="MS Gothic"/>
            <w:kern w:val="0"/><w:sz w:val="22"/><w:lang w:eastAsia="ja-JP"/></w:rPr>"""
        fun paragraph(text: String, language: String) = read("MS Gothic", "both", text, settings = settings,
            sectionProperties = grid, runProperties = run.replace("ja-JP", language),
            paragraphProperties = """<w:spacing w:line="360" w:lineRule="auto"/>${run.replace("ja-JP", language)}""",
            defaultEastAsian = "MS Gothic", defaultEastAsianLanguage = "ja-JP", defaultComplexFont = "Times New Roman",
            inCell = true, implicitCellLayout = true, cellColumns = 3, leadingCellColumns = 2,
            cellVerticalAlignment = "center", japaneseFontHasPairPositioning = false)
        listOf(paragraph("参考資料のご案内", "ja-JP"), paragraph("担当者\u3000\u3000氏名", "zh-TW")).forEach { result ->
            assertEquals(17.4f, result.lineGridPitch)
            assertEquals(1.5f, result.format.automaticLineSpacing?.multiple)
            assertTrue(result.eastAsianCharacterWrapping)
            assertEquals(3435f / 4096f, result.runs.filterIsInstance<PdfTextRun>().single().style.characterSpacing)
        }
    }

    @Test
    fun `a left aligned Mincho grid keeps the hanging indent and half width Latin advance`() {
        val settings = """<w:themeFontLang w:val="en-US" w:eastAsia="ja-JP"/>
            <w:characterSpacingControl w:val="compressPunctuation"/><w:compat><w:balanceSingleByteDoubleByteWidth/>
                <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="333" w:charSpace="2446"/>"""
        val font = """<w:rPr><w:rFonts w:ascii="MS Mincho" w:hAnsi="MS Mincho" w:eastAsia="MS Mincho"/>
            <w:lang w:eastAsia="ja-JP"/><w:sz w:val="24"/></w:rPr>"""
        val hinted = font.replace("""w:eastAsia="MS Mincho"/>""", """w:eastAsia="MS Mincho" w:hint="eastAsia"/>""")
        fun paragraph(disableSpacing: Boolean): PdfParagraph {
            val spacing = if (disableSpacing) """<w:autoSpaceDE w:val="0"/><w:autoSpaceDN w:val="0"/>""" else ""
            return read("MS Mincho", "left", "\uff11\uff09\u6587\u4ef6\uff0c", settings = settings,
                sectionProperties = grid, runProperties = font,
                paragraphProperties = spacing + """<w:ind w:leftChars="100" w:left="756" w:hangingChars="200" w:hanging="504"/>""",
                defaultEastAsian = "MS Mincho", defaultEastAsianLanguage = "ja-JP", defaultComplexFont = "Times New Roman",
                japaneseFontHasPairPositioning = false,
                trailingRuns = """<w:r>$hinted<w:t>PDF-X</w:t></w:r><w:r>$font<w:t>&#x8CC7;&#x6599;&#x30FB;&#x6848;</w:t></w:r>""")
        }
        val printed = paragraph(true)
        assertTrue(printed.eastAsianCharacterWrapping)
        assertEquals(-2f * (12f + 2446f / 4096f), printed.format.firstLineIndent, .001f)
        val western = printed.runs.filterIsInstance<PdfTextRun>().single { it.text == "PDF-X" }
        assertEquals(2446f / 8192f, western.style.characterSpacing, .001f)
        assertThrows(NativeDocxReadException::class.java) { paragraph(false) }
    }

    @Test
    fun `one and a half spacing keeps the line grid in an ordinary Gothic cell`() {
        val settings = """<w:themeFontLang w:val="en-US" w:eastAsia="ja-JP"/>
            <w:compat><w:adjustLineHeightInTable/>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val run = """<w:rPr><w:rFonts w:ascii="MS Gothic" w:hAnsi="MS Gothic" w:eastAsia="MS Gothic"/>
            <w:sz w:val="22"/><w:lang w:eastAsia="ja-JP"/></w:rPr>"""
        val paragraph = read("MS Gothic", "left", "連絡先の資料", settings = settings, sectionProperties = grid,
            runProperties = run, paragraphProperties = """<w:spacing w:line="360" w:lineRule="auto"/>""",
            defaultEastAsian = "MS Gothic", defaultEastAsianLanguage = "ja-JP", defaultComplexFont = "Times New Roman",
            inCell = true, japaneseFontHasPairPositioning = false)
        assertEquals(17.4f, paragraph.lineGridPitch)
        assertEquals(1.5f, paragraph.format.automaticLineSpacing?.multiple)
        assertTrue(paragraph.eastAsianCharacterWrapping)
    }

    @Test
    fun `a short Latin label uses half tracking in a justified Gothic grid cell`() {
        val settings = """<w:themeFontLang w:val="en-US" w:eastAsia="ja-JP"/>
            <w:compat><w:adjustLineHeightInTable/><w:balanceSingleByteDoubleByteWidth/>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val run = """<w:rPr><w:rFonts w:ascii="MS Gothic" w:hAnsi="MS Gothic" w:eastAsia="MS Gothic"/>
            <w:kern w:val="0"/><w:sz w:val="22"/><w:lang w:eastAsia="ja-JP"/></w:rPr>"""
        fun paragraph(text: String) = read("MS Gothic", "both", text, settings = settings, sectionProperties = grid,
            runProperties = run, paragraphProperties = """<w:spacing w:line="360" w:lineRule="auto"/>""",
            defaultEastAsian = "MS Gothic", defaultEastAsianLanguage = "ja-JP", defaultComplexFont = "Times New Roman",
            inCell = true, japaneseFontHasPairPositioning = false)
        val label = paragraph("REF:")
        assertEquals(17.4f, label.lineGridPitch)
        assertEquals(3435f / 8192f, label.runs.filterIsInstance<PdfTextRun>().single().style.characterSpacing)
        assertThrows(NativeDocxReadException::class.java) { paragraph("LONG".repeat(12)) }
    }

    @Test
    fun `a hinted Japanese horizontal bar uses the Mincho character grid's full advance`() {
        val settings = """<w:themeFontLang w:val="en-US" w:eastAsia="ja-JP"/>
            <w:compat><w:balanceSingleByteDoubleByteWidth/>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="333" w:charSpace="2446"/>"""
        val font = """<w:rPr><w:rFonts w:ascii="MS Mincho" w:hAnsi="MS Mincho" w:eastAsia="MS Mincho"/>
            <w:sz w:val="24"/><w:lang w:eastAsia="ja-JP"/></w:rPr>"""
        val hinted = font.replace("""w:eastAsia="MS Mincho"/>""", """w:eastAsia="MS Mincho" w:hint="eastAsia"/>""")
        val paragraph = read("MS Mincho", "left", "資料", settings = settings, sectionProperties = grid, runProperties = font,
            defaultEastAsian = "MS Mincho", defaultEastAsianLanguage = "ja-JP", defaultComplexFont = "Times New Roman",
            paragraphProperties = """<w:autoSpaceDE w:val="0"/><w:autoSpaceDN w:val="0"/>""",
            japaneseFontHasPairPositioning = false,
            trailingRuns = """<w:r>$hinted<w:t>&#x2015;</w:t></w:r><w:r>$font<w:t>Client</w:t></w:r>""")
        val runs = paragraph.runs.filterIsInstance<PdfTextRun>()
        val bar = runs.single { it.text == "\u2015" }.style
        assertEquals("MS-Mincho", bar.fontId)
        assertEquals(2446f / 4096f, bar.characterSpacing)
        assertEquals(2446f / 8192f, runs.single { it.text == "Client" }.style.characterSpacing)
        assertTrue(paragraph.eastAsianCharacterWrapping)
    }

    @Test
    fun `a justified Mincho grid keeps character-based hanging indentation`() {
        val settings = """<w:themeFontLang w:val="en-US" w:eastAsia="ja-JP"/>
            <w:compat><w:balanceSingleByteDoubleByteWidth/><w:compatSetting w:name="compatibilityMode"
                w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="333" w:charSpace="2446"/>"""
        val font = """<w:rPr><w:rFonts w:ascii="MS Mincho" w:hAnsi="MS Mincho" w:eastAsia="MS Mincho"/>
            <w:lang w:eastAsia="zh-CN"/><w:sz w:val="24"/></w:rPr>"""
        val width = (12f + 2446f / 4096f) * 2f
        fun paragraph(indent: String) = read("MS Mincho", "both", "\u3000\u8cc7\u6599\uff5e\u25cb\u6848",
            settings = settings, sectionProperties = grid, runProperties = font, paragraphProperties = indent,
            defaultEastAsian = "MS Mincho", defaultEastAsianLanguage = "ja-JP", defaultComplexFont = "Times New Roman",
            japaneseFontHasPairPositioning = false)
        val hanging = paragraph("""<w:ind w:left="900" w:hangingChars="200" w:hanging="100"/>""")
        assertEquals(width, hanging.format.leftIndent, .001f)
        assertEquals(-width, hanging.format.firstLineIndent, .001f)
        val first = paragraph("""<w:ind w:firstLineChars="200" w:firstLine="100"/>""")
        assertEquals(width, first.format.firstLineIndent, .001f)
        assertTrue(hanging.explicitLineBreaksOnly)
    }

    @Test
    fun `an exact Gothic grid line keeps the reference mark in either East Asian slot`() {
        val settings = """<w:themeFontLang w:val="en-US" w:eastAsia="ja-JP"/>
            <w:compat><w:balanceSingleByteDoubleByteWidth/><w:compatSetting w:name="compatibilityMode"
                w:uri="http://schemas.microsoft.com/office/word" w:val="15"/></w:compat>"""
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val spacing = """<w:spacing w:lineRule="exact" w:line="400"/>"""
        val text = "\u203b\u6587\u4ef6\u306f\u8cc7\u6599"
        for (locale in listOf("ja-JP", "zh-TW")) {
            val font = """<w:rPr><w:rFonts w:ascii="MS Gothic" w:hAnsi="MS Gothic" w:eastAsia="MS Gothic"
                w:hint="eastAsia"/><w:lang w:eastAsia="$locale"/><w:sz w:val="22"/></w:rPr>"""
            val rendered = read("MS Gothic", "both", text, settings = settings, sectionProperties = grid,
                paragraphProperties = spacing, runProperties = font, defaultEastAsian = "MS Gothic",
                defaultEastAsianLanguage = "ja-JP", defaultComplexFont = "Times New Roman", japaneseFontHasPairPositioning = false)
            assertTrue(rendered.eastAsianCharacterWrapping)
            assertEquals(text, rendered.runs.filterIsInstance<PdfTextRun>().joinToString("") { it.text })
            assertTrue(rendered.runs.filterIsInstance<PdfTextRun>().all { it.style.characterSpacing == 3435f / 4096f })
        }
    }

    @Test
    fun `table cell tracking and line snapping are independent`() {
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val text = "東京都（資料）"
        val ordinary = read("MS Gothic", "left", text, sectionProperties = grid, inCell = true)
        val snapped = read("MS Gothic", "left", text, sectionProperties = grid, inCell = true,
            settings = "<w:compat><w:adjustLineHeightInTable/></w:compat>")
        assertNull(ordinary.lineGridPitch)
        assertEquals(17.4f, snapped.lineGridPitch)
        for (paragraph in listOf(ordinary, snapped)) {
            assertTrue(paragraph.eastAsianCharacterWrapping)
            assertEquals(3435f / 4096f, (paragraph.runs.single() as PdfTextRun).style.characterSpacing)
        }
    }

    @Test
    fun `modern width balancing halves grid tracking only for half-width text`() {
        val grid = """<w:docGrid w:type="linesAndChars" w:linePitch="348" w:charSpace="3435"/>"""
        val options = """<w:compat><w:balanceSingleByteDoubleByteWidth/>
            <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>
            </w:compat>""".trimIndent()
        val tracking = 3435f / 4096f
        for (inCell in listOf(false, true)) {
            val mixed = read("MS Gothic", "left", "甲 A 乙　B", settings = options, sectionProperties = grid, inCell = inCell)
            val runs = mixed.runs.filterIsInstance<PdfTextRun>()
            assertEquals(listOf("甲", " A ", "乙　", "B"), runs.map { it.text })
            assertEquals(listOf(tracking, tracking / 2f, tracking, tracking / 2f), runs.map { it.style.characterSpacing })
        }
        val ordinary = read("MS Gothic", "left", "ASCII only", settings = options, sectionProperties = grid)
        assertEquals(tracking / 2f, (ordinary.runs.single() as PdfTextRun).style.characterSpacing)
        assertThrows(NativeDocxReadException::class.java) {
            read("MS Gothic", "left", "甲 A 乙", settings = options.replace("w:val=\"15\"", "w:val=\"14\""), sectionProperties = grid)
        }
    }

    @Test
    fun `an unused East Asian default does not prevent an explicit supported run font`() {
        val fonts = """<w:rPr><w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:eastAsia="MS Gothic"/></w:rPr>"""
        val exactLine = """<w:spacing w:line="360" w:lineRule="exact"/>"""
        val text = "Ref01東京都（資料）End01"
        val expected = read("Arial", "left", text, runProperties = fonts, paragraphProperties = exactLine)
        val actual = read("Arial", "left", text, runProperties = fonts, paragraphProperties = exactLine,
            defaultEastAsian = "Candara")
        assertEquals(expected.runs, actual.runs)
        val active = assertThrows(NativeDocxReadException::class.java) {
            read("Arial", "left", text, paragraphProperties = exactLine, defaultEastAsian = "Candara")
        }
        assertTrue(active.message.orEmpty().contains("used by visible text"))
        val activeSpacing = assertThrows(NativeDocxReadException::class.java) {
            read("Arial", "left", text, runProperties = fonts, paragraphProperties = exactLine, defaultEastAsian = "SimSun")
        }
        assertTrue(activeSpacing.message.orEmpty().contains("Automatic spacing"))
    }

    @Test
    fun `a Chinese heading preserves its bookmark on only the first font segment`() {
        val paragraph = read("Times New Roman", "left", "甲乙 2026",
            runProperties = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="STXihei"/>
                <w:b/><w:sz w:val="24"/><w:lang w:val="en-GB" w:eastAsia="zh-CN"/></w:rPr>""".trimIndent(),
            paragraphProperties = """<w:spacing w:line="276" w:lineRule="auto"/><w:rPr><w:sz w:val="32"/></w:rPr>""",
            bookmark = "ProbeSection")
        val runs = paragraph.runs.filterIsInstance<PdfTextRun>()
        assertEquals(listOf("STXihei", "Times-New-Roman"), runs.map { it.style.fontId })
        assertEquals(listOf("ProbeSection"), runs.first().navigation?.destinations?.map { it.name })
        assertNull(runs.last().navigation)
        assertNull(paragraph.minimumLineStyle)
    }

    @Test
    fun `single-spaced SimSun and Times New Roman use their respective text runs`() {
        val rules = """<w:noLineBreaksAfter w:lang="zh-CN" w:val="（"/><w:noLineBreaksBefore w:lang="zh-CN" w:val="）"/>"""
        val fonts = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
            <w:sz w:val="24"/><w:lang w:val="en-GB" w:eastAsia="zh-CN"/></w:rPr>""".trimIndent()
        val spacing = """<w:spacing w:line="240" w:lineRule="auto"/>"""
        fun mixed(text: String, properties: String = spacing) = read("Times New Roman", "left", text, runProperties = fonts,
            paragraphProperties = properties, settings = rules, defaultEastAsian = "STKaiti")
        val paragraph = mixed("甲乙 Latin 甲乙")
        val runs = paragraph.runs.filterIsInstance<PdfTextRun>()
        assertEquals(listOf("SimSun", "Times-New-Roman", "SimSun"), runs.map { it.style.fontId })
        assertTrue(paragraph.eastAsianCharacterWrapping)
        assertEquals("）", paragraph.eastAsianLineBreakRules?.cannotStartLine)
        assertThrows(NativeDocxReadException::class.java) { mixed("甲乙Latin甲乙") }
        val defaultLeading = mixed("甲乙 Latin 甲乙", spacing.replace("240", "276"))
        assertEquals(1.15f, defaultLeading.format.automaticLineSpacing?.multiple)
        assertTrue(defaultLeading.eastAsianCharacterWrapping)
        val noAutomaticSpacing = """<w:autoSpaceDE w:val="0"/><w:autoSpaceDN w:val="0"/>"""
        val adjacent = mixed("甲乙Latin甲乙", spacing + noAutomaticSpacing)
        assertEquals(listOf("甲乙", "Latin", "甲乙"), adjacent.runs.filterIsInstance<PdfTextRun>().map { it.text })
        assertTrue(adjacent.explicitLineBreaksOnly)
    }

    @Test
    fun `a full-row span wraps Chinese text with its own face`() {
        val fonts = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="STXihei"/>
            <w:sz w:val="22"/><w:lang w:eastAsia="zh-CN"/></w:rPr>"""
        for ((mode, hideMark) in listOf(14 to false, 14 to true, 15 to false, 15 to true)) {
            val compatibility = """<w:compat><w:compatSetting w:name="compatibilityMode"
                w:uri="http://schemas.microsoft.com/office/word" w:val="$mode"/></w:compat>"""
            val cell = read("Times New Roman", "left", "甲乙丙丁中文", settings = compatibility,
                runProperties = fonts, inCell = true, cellColumns = 3, hideCellMark = hideMark)
            assertTrue(cell.eastAsianCharacterWrapping)
            val style = (cell.runs.single() as PdfTextRun).style
            assertEquals("STXihei", style.fontId)
            assertEquals(if (mode == 14) .01f else 0f, style.characterSpacing)
            assertEquals(if (mode == 14) "、。" else null, cell.eastAsianLineBreakRules?.cannotStartLine)
        }
    }

    @Test
    fun `Chinese paragraphs keep their Latin abbreviations inside fullwidth parentheses`() {
        val fonts = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
            <w:sz w:val="24"/><w:lang w:val="en-GB" w:eastAsia="zh-CN"/></w:rPr>""".trimIndent()

        fun mixed(text: String) = read("Times New Roman", "both", text, runProperties = fonts,
            paragraphProperties = """<w:spacing w:line="240" w:lineRule="auto"/>""", defaultEastAsian = "STKaiti")

        val paragraph = mixed("甲乙（ABC）甲乙。")
        val runs = paragraph.runs.filterIsInstance<PdfTextRun>()
        assertEquals(listOf("甲乙（", "ABC", "）甲乙。"), runs.map { it.text })
        assertEquals(listOf("SimSun", "Times-New-Roman", "SimSun"), runs.map { it.style.fontId })
        assertTrue(paragraph.eastAsianCharacterWrapping)
        assertFalse(paragraph.explicitLineBreaksOnly)
        assertEquals("（", paragraph.eastAsianLineBreakRules?.cannotEndLine)
        assertThrows(NativeDocxReadException::class.java) { mixed("甲乙ABC甲乙。") }
    }

    @Test
    fun `justified Chinese body text keeps its line rules and punctuation overflow preference`() {
        val fonts = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
            <w:sz w:val="24"/><w:lang w:val="en-GB" w:eastAsia="zh-CN"/></w:rPr>""".trimIndent()

        fun chinese(punctuation: String) = read("Times New Roman", "both", "甲乙，丙丁。",
            runProperties = fonts, defaultEastAsian = "STKaiti",
            paragraphProperties = """<w:spacing w:line="240" w:lineRule="auto"/>$punctuation""")

        val ordinary = chinese("")
        val disabled = chinese("""<w:overflowPunct w:val="0"/>""")
        assertTrue(ordinary.eastAsianCharacterWrapping)
        assertEquals("、。，：；）", ordinary.eastAsianLineBreakRules?.cannotStartLine)
        assertTrue(ordinary.hangingEastAsianPunctuation)
        assertTrue(disabled.eastAsianCharacterWrapping)
        assertFalse(disabled.hangingEastAsianPunctuation)
    }

    @Test
    fun `single-spaced bold body text keeps the separate SimSun font`() {
        val paragraph = read("Times New Roman", "both", "甲乙：丙丁。",
            defaultEastAsian = "STKaiti",
            runProperties = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
                <w:b/><w:sz w:val="24"/><w:lang w:val="en-GB" w:eastAsia="zh-CN"/></w:rPr>""".trimIndent(),
            paragraphProperties = """<w:spacing w:line="240" w:lineRule="auto"/>""")

        assertTrue(paragraph.eastAsianCharacterWrapping)
        assertEquals("SimSun", paragraph.runs.filterIsInstance<PdfTextRun>().single().style.fontId)
    }

    @Test
    fun `Chinese body quotations use the Latin face and follow the Chinese break rules`() {
        val paragraph = read("Times New Roman", "both", "甲乙“丙丁”甲乙。",
            defaultEastAsian = "STKaiti",
            runProperties = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
                <w:sz w:val="24"/><w:lang w:val="en-GB" w:eastAsia="zh-CN"/></w:rPr>""".trimIndent(),
            paragraphProperties = """<w:spacing w:line="240" w:lineRule="auto"/>""",
            settings = """<w:noLineBreaksAfter w:lang="zh-CN" w:val="“"/><w:noLineBreaksBefore w:lang="zh-CN" w:val="”"/>""")

        assertTrue(paragraph.eastAsianCharacterWrapping)
        assertEquals(listOf("SimSun", "Times-New-Roman", "SimSun", "Times-New-Roman", "SimSun"),
            paragraph.runs.filterIsInstance<PdfTextRun>().map { it.style.fontId })
        assertEquals("“", paragraph.eastAsianLineBreakRules?.cannotEndLine)
        assertEquals("”", paragraph.eastAsianLineBreakRules?.cannotStartLine)
    }

    @Test
    fun `an East Asian run hint preserves the inherited Chinese font slot`() {
        fun chinese(hint: String) = read("Candara", "both", "甲乙丙丁。",
            defaultEastAsian = "STKaiti", defaultEastAsianLanguage = "zh-CN",
            runProperties = """<w:rPr>$hint<w:sz w:val="24"/></w:rPr>""",
            paragraphProperties = """<w:spacing w:line="240" w:lineRule="auto"/>""",
            settings = """<w:noLineBreaksAfter w:lang="zh-CN" w:val="（"/><w:noLineBreaksBefore w:lang="zh-CN" w:val="。"/>""")

        val hinted = chinese("""<w:rFonts w:hint="eastAsia"/>""")
        val inherited = chinese("")
        assertTrue(hinted.eastAsianCharacterWrapping)
        assertEquals(inherited.runs, hinted.runs)
        assertEquals("。", hinted.eastAsianLineBreakRules?.cannotStartLine)
        assertEquals("STKaiti", hinted.runs.filterIsInstance<PdfTextRun>().single().style.fontId)
    }

    @Test
    fun `a justified Chinese list keeps its marker and character wrapping`() {
        val paragraph = chineseList("甲乙丙丁。", withFootnote = false)

        assertTrue(paragraph.eastAsianCharacterWrapping)
        assertEquals("1.", paragraph.listLabel?.value?.text)
        assertEquals(48.2f, paragraph.format.leftIndent, .001f)
        assertEquals(-22.7f, paragraph.format.firstLineIndent, .001f)
    }

    @Test
    fun `a justified Chinese list keeps its footnote and parenthesized Latin text`() {
        val paragraph = chineseList("甲乙（ABC）丙丁", withFootnote = true)

        assertTrue(paragraph.eastAsianCharacterWrapping)
        assertEquals("1.", paragraph.listLabel?.value?.text)
        assertEquals(listOf("甲乙（", "ABC", "）丙丁"), paragraph.runs.filterIsInstance<PdfTextRun>().map { it.text })
        assertTrue(paragraph.runs.last() is PdfNoteCall)
    }

    @Test
    fun `a Chinese Symbol list uses the direct hanging indent when no list tab was saved`() {
        val paragraph = read("Times New Roman", "both", "甲乙丙丁。",
            settings = """<w:compat><w:compatSetting w:name="compatibilityMode"
                w:uri="http://schemas.microsoft.com/office/word" w:val="14"/></w:compat>""".trimIndent(),
            defaultEastAsian = "STKaiti", defaultEastAsianLanguage = "zh-CN",
            runProperties = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
                <w:sz w:val="24"/></w:rPr>""".trimIndent(),
            paragraphProperties = """<w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr>
                <w:overflowPunct w:val="0"/><w:spacing w:line="240" w:lineRule="auto"/>
                <w:ind w:left="964" w:hanging="454"/>""".trimIndent(),
            numbering = """<w:abstractNum w:abstractNumId="0"><w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="bullet"/>
                <w:lvlText w:val="&#xF0B7;"/><w:lvlJc w:val="left"/><w:pPr><w:ind w:left="720" w:hanging="360"/></w:pPr>
                <w:rPr><w:rFonts w:ascii="Symbol" w:hAnsi="Symbol"/></w:rPr></w:lvl></w:abstractNum>
                <w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num>""".trimIndent())

        val label = requireNotNull(paragraph.listLabel)
        assertTrue(paragraph.eastAsianCharacterWrapping)
        assertTrue(label.useIndentAsImplicitTab)
        assertNull(label.tabStop)
        assertEquals(48.2f, paragraph.format.leftIndent, .001f)
    }

    @Test
    fun `a Chinese footnote keeps its font slots and hanging tab`() {
        val note = read("Times New Roman", "left", "Footnote reference", defaultEastAsian = "STKaiti",
            defaultEastAsianLanguage = "zh-CN",
            settings = """<w:noLineBreaksAfter w:lang="zh-CN" w:val="（"/>
                <w:noLineBreaksBefore w:lang="zh-CN" w:val="。：）.:"/>""".trimIndent(),
            noteParagraph = """<w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/>
                <w:ind w:left="284" w:hanging="284"/></w:pPr>
                <w:r><w:footnoteRef/></w:r><w:r><w:tab/></w:r>
                <w:r><w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun" w:hint="eastAsia"/>
                <w:sz w:val="18"/></w:rPr><w:t>甲乙X/2048丙丁2024年（https://example.invalid/a_b/）。</w:t></w:r></w:p>""".trimIndent())

        assertTrue(note.eastAsianCharacterWrapping)
        assertTrue(note.hangingEastAsianPunctuation)
        assertEquals(14.2f, note.format.tabs?.stops?.single()?.position)
        val runs = note.runs.filterIsInstance<PdfTextRun>()
        assertEquals(listOf("X/2048", "2024", "https://example.invalid/a_b/"),
            runs.filter { it.style.fontId == "Times-New-Roman" }.map { it.text })
        assertEquals("。：）.:", note.eastAsianLineBreakRules?.cannotStartLine)
        assertEquals(2.25f, note.eastAsianLatinSpacing?.beforeLatin)
        assertEquals(1.8f, note.eastAsianNumberSpacing?.afterNumber)
    }

    @Test
    fun `a Chinese footnote keeps an inline web address clickable`() {
        val uri = "https://example.invalid/note/"
        val note = read("Times New Roman", "left", "Footnote reference", defaultEastAsian = "STKaiti",
            defaultEastAsianLanguage = "zh-CN", footnoteWebAddress = uri,
            settings = """<w:noLineBreaksAfter w:lang="zh-CN" w:val="（"/>
                <w:noLineBreaksBefore w:lang="zh-CN" w:val="。：）.:"/>""".trimIndent(),
            noteParagraph = """<w:p><w:pPr><w:spacing w:line="240" w:lineRule="auto"/></w:pPr>
                <w:r><w:footnoteRef/></w:r><w:r><w:rPr><w:rFonts w:ascii="Times New Roman"
                w:hAnsi="Times New Roman" w:eastAsia="SimSun"/><w:sz w:val="18"/></w:rPr><w:t>甲乙（</w:t></w:r>
                <w:hyperlink r:id="noteLink"><w:r><w:rPr><w:sz w:val="18"/><w:u w:val="single"/></w:rPr>
                <w:t>$uri</w:t></w:r></w:hyperlink>
                <w:r><w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
                <w:sz w:val="18"/></w:rPr><w:t>）。</w:t></w:r></w:p>""".trimIndent())

        val anchor = note.runs.filterIsInstance<PdfTextRun>().single { it.navigation?.link != null }
        assertTrue(note.eastAsianCharacterWrapping)
        assertEquals(uri, anchor.text)
        assertEquals(PdfLink.External(uri), anchor.navigation?.link)
        assertTrue(anchor.style.underline)
    }

    @Test
    fun `an empty Chinese paragraph retains the automatic height of its explicit mark font`() {
        fun emptyMark(family: String): PdfTextRun = read("Times New Roman", "both", "",
            defaultEastAsian = "STKaiti", defaultEastAsianLanguage = "zh-CN",
            paragraphProperties = """<w:spacing w:line="240" w:lineRule="auto"/>
                <w:rPr><w:rFonts w:ascii="$family" w:hAnsi="$family" w:eastAsia="$family"/>
                <w:b/><w:sz w:val="24"/></w:rPr>""".trimIndent()).runs.single() as PdfTextRun

        assertEquals(3.8844f, emptyMark("STXihei").style.additionalLineLeading, .001f)
        assertEquals(12f * 184f / 220f, requireNotNull(emptyMark("SimSun").style.lineMetricSize), .001f)
        assertEquals(0f, emptyMark("Times New Roman").style.additionalLineLeading)
    }

    private fun chineseList(sample: String, withFootnote: Boolean): PdfParagraph =
        read("Times New Roman", "both", sample,
            defaultEastAsian = "STKaiti", defaultEastAsianLanguage = "zh-CN",
            runProperties = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
                <w:sz w:val="24"/></w:rPr>""".trimIndent(),
            paragraphProperties = """<w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr>
                <w:overflowPunct w:val="0"/><w:spacing w:line="240" w:lineRule="auto"/>
                <w:ind w:left="964" w:hanging="454"/>""".trimIndent(),
            numbering = """<w:abstractNum w:abstractNumId="0"><w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="decimal"/>
                <w:lvlText w:val="%1."/><w:lvlJc w:val="left"/></w:lvl></w:abstractNum>
                <w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num>""".trimIndent(),
            withFootnote = withFootnote)

    @Test
    fun `an unmerged Chinese cell retains its visible font when the cell mark is hidden`() {
        val compatibility = """<w:compat><w:compatSetting w:name="compatibilityMode"
            w:uri="http://schemas.microsoft.com/office/word" w:val="14"/></w:compat>"""
        val fonts = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="STXihei"/>
            <w:b/><w:sz w:val="22"/><w:lang w:eastAsia="zh-CN"/></w:rPr>"""
        fun header(hideMark: Boolean, vertical: String? = null) =
            read("Times New Roman", "left", "甲乙丙丁中文", settings = compatibility,
                runProperties = fonts, inCell = true, hideCellMark = hideMark, cellVerticalAlignment = vertical)

        val visible = header(false)
        val hidden = header(true)
        assertTrue(hidden.eastAsianCharacterWrapping)
        assertEquals(visible.runs, hidden.runs)
        assertEquals("STXihei", (hidden.runs.single() as PdfTextRun).style.fontId)
        val centered = header(true, "center")
        assertTrue(centered.eastAsianCharacterWrapping)
        assertEquals(hidden.runs, centered.runs)
        assertThrows(NativeDocxReadException::class.java) { header(true, "bottom") }
    }

    @Test
    fun `a Chinese header retains its face when its cell spans part of the row`() {
        val compatibility = """<w:compat><w:compatSetting w:name="compatibilityMode"
            w:uri="http://schemas.microsoft.com/office/word" w:val="14"/></w:compat>"""
        val fonts = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="STXihei"/>
            <w:b/><w:sz w:val="22"/><w:lang w:eastAsia="zh-CN"/></w:rPr>"""
        for (hideMark in listOf(false, true)) {
            val span = read("Times New Roman", "left", "甲乙丙丁中文", settings = compatibility, runProperties = fonts,
                inCell = true, cellColumns = 3, hideCellMark = hideMark, leadingCellColumns = 2)
            assertTrue(span.eastAsianCharacterWrapping)
            assertEquals("STXihei", (span.runs.single() as PdfTextRun).style.fontId)
        }
    }

    @Test
    fun `a Chinese cell measures its first line indent from the printed font size`() {
        val compatibility = """<w:compat><w:compatSetting w:name="compatibilityMode"
            w:uri="http://schemas.microsoft.com/office/word" w:val="14"/></w:compat>"""
        val fonts = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
            <w:sz w:val="20"/><w:lang w:eastAsia="zh-CN"/></w:rPr>"""
        fun cell(indent: String, sample: String = "中文") = read("Times New Roman", "left", sample, settings = compatibility,
            runProperties = fonts, paragraphProperties = indent, inCell = true, hideCellMark = true)

        assertEquals(10f, cell("""<w:ind w:firstLineChars="100" w:firstLine="480"/>""").format.firstLineIndent)
        assertEquals(20f, cell("""<w:ind w:firstLineChars="200" w:firstLine="200"/>""").format.firstLineIndent)
        assertThrows(NativeDocxReadException::class.java) {
            cell("""<w:ind w:firstLineChars="100" w:firstLine="200"/>""", "Latin")
        }
        assertThrows(NativeDocxReadException::class.java) { cell("""<w:ind w:leftChars="100"/>""") }
    }

    @Test
    fun `soft breaks preserve the original font across the lines of a Chinese cell`() {
        val compatibility = """<w:compat><w:compatSetting w:name="compatibilityMode"
            w:uri="http://schemas.microsoft.com/office/word" w:val="14"/></w:compat>"""
        val fonts = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="STXihei"/>
            <w:b/><w:sz w:val="20"/><w:lang w:eastAsia="zh-CN"/></w:rPr>"""
        fun cell(marker: String) = read("Times New Roman", "center", "中文</w:t>$marker<w:t>文字",
            settings = compatibility, runProperties = fonts, inCell = true, hideCellMark = true, cellVerticalAlignment = "center")

        for (marker in listOf("<w:br/>", """<w:br w:type="textWrapping"/>""", "<w:cr/>")) {
            val paragraph = cell(marker)
            val runs = paragraph.runs
            assertInstanceOf(PdfLineBreak::class.java, runs[1])
            assertEquals(listOf("中文", "文字"), runs.filterIsInstance<PdfTextRun>().map { it.text })
            assertTrue(runs.filterIsInstance<PdfTextRun>().all { it.style.fontId == "STXihei" })
            assertEquals("、。", paragraph.eastAsianLineBreakRules?.cannotStartLine)
        }
        fun separate(markerFonts: String) = cell("</w:r><w:r>$markerFonts<w:br/></w:r><w:r>$fonts")
        val hinted = fonts.replace("""w:eastAsia="STXihei"/>""", """w:eastAsia="STXihei" w:hint="eastAsia"/>""")
        assertEquals(separate(fonts).runs, separate(hinted).runs)
        assertThrows(NativeDocxReadException::class.java) {
            separate(hinted.replace("""w:hAnsi="Times New Roman"""", """w:hAnsi="Courier New""""))
        }
        assertThrows(NativeDocxReadException::class.java) { cell("""<w:br w:type="page"/>""") }
        assertThrows(NativeDocxReadException::class.java) { cell("""<w:br w:clear="all"/>""") }
    }

    @Test
    fun `standalone Chinese punctuation uses the same cell font with or without an East Asian hint`() {
        val compatibility = """<w:compat><w:compatSetting w:name="compatibilityMode"
            w:uri="http://schemas.microsoft.com/office/word" w:val="14"/></w:compat>"""
        val fonts = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
            <w:sz w:val="20"/><w:lang w:eastAsia="zh-CN"/></w:rPr>"""
        val hinted = fonts.replace("""w:eastAsia="SimSun"/>""", """w:eastAsia="SimSun" w:hint="eastAsia"/>""")
        fun cell(punctuation: String, punctuationFonts: String) = read("Times New Roman", "left",
            "中文</w:t></w:r><w:r>$punctuationFonts<w:t>$punctuation</w:t></w:r><w:r>$fonts<w:t>文字",
            settings = compatibility, runProperties = fonts, inCell = true, hideCellMark = true)

        for (punctuation in listOf("、", "。")) {
            val runs = cell(punctuation, hinted).runs.filterIsInstance<PdfTextRun>()
            assertEquals(cell(punctuation, fonts).runs, runs)
            assertEquals("SimSun", runs.single { it.text == punctuation }.style.fontId)
        }
        assertThrows(NativeDocxReadException::class.java) { cell("、é", hinted) }
        assertThrows(NativeDocxReadException::class.java) {
            cell("、", hinted.replace("""w:hAnsi="Times New Roman"""", """w:hAnsi="Courier New""""))
        }
    }

    @Test
    fun `justified Chinese table text preserves a numbered prefix and uses East Asian wrapping`() {
        val compatibility = """<w:compat><w:compatSetting w:name="compatibilityMode"
            w:uri="http://schemas.microsoft.com/office/word" w:val="14"/></w:compat>"""
        val fonts = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
            <w:sz w:val="20"/><w:lang w:eastAsia="zh-CN"/></w:rPr>"""
        val paragraph = read("Times New Roman", "both", "1.1. 中文：中，文字", settings = compatibility, runProperties = fonts,
            paragraphProperties = """<w:spacing w:line="240" w:lineRule="auto"/>""", inCell = true, hideCellMark = true)
        assertTrue(paragraph.eastAsianCharacterWrapping)
        assertEquals(PdfEastAsianNumberSpacing(2.5f, 2f), paragraph.eastAsianNumberSpacing)
        assertEquals("、。，：）…", paragraph.eastAsianLineBreakRules?.cannotStartLine)
        assertEquals(listOf("Times-New-Roman", "SimSun"), paragraph.runs.filterIsInstance<PdfTextRun>().map { it.style.fontId })

        fun left(kinsoku: String) = read("Times New Roman", "left", "中文：中，文字", settings = compatibility,
            runProperties = fonts, paragraphProperties = """<w:spacing w:line="240" w:lineRule="auto"/>$kinsoku""",
            inCell = true, hideCellMark = true)
        assertEquals("、。，：）…", left("").eastAsianLineBreakRules?.cannotStartLine)
        assertNull(left("""<w:kinsoku w:val="false"/>""").eastAsianLineBreakRules)
    }

    @Test
    fun `Chinese table lines keep parentheses and ellipses beside their neighboring text`() {
        val compatibility = """<w:compat><w:compatSetting w:name="compatibilityMode"
            w:uri="http://schemas.microsoft.com/office/word" w:val="14"/></w:compat>"""
        val fonts = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
            <w:sz w:val="20"/><w:lang w:eastAsia="zh-CN"/></w:rPr>"""
        val paragraph = read("Times New Roman", "both", "中文字（文字）……中文", settings = compatibility, runProperties = fonts,
            paragraphProperties = """<w:spacing w:line="240" w:lineRule="auto"/>""", inCell = true, hideCellMark = true)

        assertTrue(paragraph.eastAsianCharacterWrapping)
        assertEquals("（", paragraph.eastAsianLineBreakRules?.cannotEndLine)
        assertEquals("、。，：）…", paragraph.eastAsianLineBreakRules?.cannotStartLine)
        assertEquals("Times-New-Roman", paragraph.runs.filterIsInstance<PdfTextRun>().single { it.text == "……" }.style.fontId)
    }

    @Test
    fun `centered SimSun cells keep their alignment and automatic spaces around dates`() {
        val compatibility = """<w:compat><w:compatSetting w:name="compatibilityMode"
            w:uri="http://schemas.microsoft.com/office/word" w:val="14"/></w:compat>"""
        val fonts = """<w:rPr><w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
            <w:sz w:val="20"/><w:lang w:eastAsia="zh-CN"/></w:rPr>"""
        val cell = read("Times New Roman", "center", "2026年12月", settings = compatibility, runProperties = fonts,
            paragraphProperties = """<w:spacing w:line="240" w:lineRule="auto"/>""", inCell = true, hideCellMark = true)

        assertTrue(cell.eastAsianCharacterWrapping)
        assertEquals(PdfAlignment.CENTER, cell.format.alignment)
        assertEquals(PdfEastAsianNumberSpacing(2.5f, 2f), cell.eastAsianNumberSpacing)
    }

    @Test
    fun `an inherited Mincho cell keeps its circle glyph and its bookmark in the same centered line`() {
        val compatibility = """<w:compat><w:compatSetting w:name="compatibilityMode"
            w:uri="http://schemas.microsoft.com/office/word" w:val="14"/></w:compat>"""
        val cell = read("Times New Roman", "center", "○日本語資料", settings = compatibility,
            runProperties = """<w:rPr><w:rFonts w:hint="eastAsia"/></w:rPr>""",
            paragraphProperties = """<w:spacing w:line="240" w:lineRule="auto"/>""",
            defaultEastAsian = "MS Mincho", defaultEastAsianLanguage = "ja-JP", inCell = true, bookmark = "JapaneseCell")

        assertTrue(cell.eastAsianCharacterWrapping)
        assertEquals(PdfAlignment.CENTER, cell.format.alignment)
        val run = cell.runs.filterIsInstance<PdfTextRun>().single()
        assertEquals("○日本語資料", run.text)
        assertEquals("MS-Mincho", run.style.fontId)
        assertEquals(listOf("JapaneseCell"), run.navigation?.destinations?.map { it.name })
    }

    @Test
    fun `ordinary Mincho text keeps Word punctuation pairs without using nonexistent font kerning`() {
        val compatibility = """<w:compat><w:compatSetting w:name="compatibilityMode" w:val="14"
            w:uri="http://schemas.microsoft.com/office/word"/><w:compatSetting w:name="enableOpenTypeFeatures" w:val="1"
            w:uri="http://schemas.microsoft.com/office/word"/></w:compat>"""
        fun mincho(text: String, hasPairPositioning: Boolean) = read("Times New Roman", "left", text, settings = compatibility,
            runProperties = """<w:rPr><w:rFonts w:hint="eastAsia"/><w:kern w:val="2"/></w:rPr>""",
            paragraphProperties = """<w:spacing w:line="240" w:lineRule="auto"/>""",
            defaultEastAsian = "MS Mincho", defaultEastAsianLanguage = "ja-JP", inCell = true,
            japaneseFontHasPairPositioning = hasPairPositioning)

        assertTrue(mincho("日本語資料", false).eastAsianCharacterWrapping)
        assertThrows(NativeDocxReadException::class.java) { mincho("日本語資料", true) }
        val supported = mincho("日本語。）資料", false)
        assertTrue(supported.eastAsianCharacterWrapping)
        assertTrue(supported.runs.filterIsInstance<PdfTextRun>().single().style.eastAsianPunctuationKerning)
        val failure = assertThrows(NativeDocxReadException::class.java) { mincho("日本語。（資料）", false) }
        assertEquals("Kerning of adjacent Japanese punctuation requires a qualified layout", failure.message)
    }

    private fun read(family: String, alignment: String, sample: String, balance: Boolean = false,
        settings: String = "", runProperties: String = "", paragraphProperties: String = "",
        defaultEastAsian: String? = null, sectionProperties: String = "", inCell: Boolean = false,
        defaultEastAsianLanguage: String? = null, bookmark: String? = null,
        cellColumns: Int = 1, hideCellMark: Boolean = false, leadingCellColumns: Int = cellColumns,
        cellVerticalAlignment: String? = null, numbering: String? = null, withFootnote: Boolean = false,
        noteParagraph: String? = null, footnoteWebAddress: String? = null,
        japaneseFontHasPairPositioning: Boolean = true, defaultComplexFont: String? = null,
        trailingRuns: String = "", paragraphStyleProperties: String? = null,
        additionalCellParagraphProperties: String? = null, implicitCellLayout: Boolean = false,
        leadingRuns: String = "", remainingCellMarkup: String? = null, context: GenerationContext = GenerationContext()): PdfParagraph {
        val parts = PdfFixture.parts()
        val styles = "word/styles.xml"
        val storedFont = parts.getValue(styles).decodeToString().replace("DejaVu Sans", family).let { contents ->
            if (paragraphStyleProperties == null) contents else contents.replace("</w:styles>",
                """<w:style w:type="paragraph" w:styleId="ProbeStyle"><w:pPr>$paragraphStyleProperties</w:pPr></w:style></w:styles>""")
        }
        val fontStyle = defaultEastAsian?.let {
            val complexFont = defaultComplexFont?.let { " w:cs=\"$it\"" }.orEmpty()
            storedFont.replaceFirst("""w:hAnsi="$family"/>""", """w:hAnsi="$family" w:eastAsia="$it"$complexFont/>""")
        } ?: storedFont
        parts[styles] = (defaultEastAsianLanguage?.let {
            fontStyle.replace("</w:rPr></w:rPrDefault>",
                """<w:lang w:val="en-US" w:eastAsia="$it"/></w:rPr></w:rPrDefault>""")
        } ?: fontStyle).toByteArray()
        val document = "word/document.xml"
        val start = bookmark?.let { """<w:bookmarkStart w:id="7" w:name="$it"/>""" }.orEmpty()
        val end = bookmark?.let { """<w:bookmarkEnd w:id="7"/>""" }.orEmpty()
        val hasFootnote = withFootnote || noteParagraph != null
        val call = if (hasFootnote) """<w:r><w:rPr><w:vertAlign w:val="superscript"/></w:rPr>
            <w:footnoteReference w:id="1"/></w:r>""" else ""
        val style = if (paragraphStyleProperties == null) "" else """<w:pStyle w:val="ProbeStyle"/>"""
        val paragraph = """<w:p><w:pPr>$style<w:jc w:val="$alignment"/>$paragraphProperties</w:pPr>
            $start$leadingRuns<w:r>$runProperties<w:t>$sample</w:t></w:r>$trailingRuns$call$end</w:p>""".trimIndent()
        val edges = listOf("top", "bottom", "left", "right").joinToString("") { """<w:$it w:type="dxa" w:w="0"/>""" }
        val grid = """<w:gridCol w:w="${4800 / cellColumns}"/>""".repeat(cellColumns)
        val span = if (leadingCellColumns == 1) "" else """<w:gridSpan w:val="$leadingCellColumns"/>"""
        val leadingWidth = 4800 / cellColumns * leadingCellColumns
        val remaining = remainingCellMarkup ?: if (leadingWidth == 4800) "" else
            """<w:tc><w:tcPr><w:tcW w:w="${4800 - leadingWidth}" w:type="dxa"/></w:tcPr><w:p/></w:tc>"""
        val paragraphs = paragraph + additionalCellParagraphProperties?.let { extra ->
            paragraph.replace("</w:pPr>", "$extra</w:pPr>")
        }.orEmpty()
        val mark = if (hideCellMark) "<w:hideMark/>" else ""
        val vertical = cellVerticalAlignment?.let { """<w:vAlign w:val="$it"/>""" }.orEmpty()
        val tableWidth = if (implicitCellLayout) """<w:tblW w:w="0" w:type="auto"/>"""
            else """<w:tblW w:w="4800" w:type="dxa"/><w:tblLayout w:type="fixed"/>"""
        val block = if (!inCell) paragraph else """<w:tbl><w:tblPr>$tableWidth
            <w:tblCellMar>$edges</w:tblCellMar></w:tblPr><w:tblGrid>$grid</w:tblGrid>
            <w:tr><w:tc><w:tcPr><w:tcW w:w="$leadingWidth" w:type="dxa"/>$span$vertical$mark</w:tcPr>$paragraphs</w:tc>$remaining</w:tr></w:tbl>"""
        parts[document] = parts.getValue(document).decodeToString()
            .replace(Regex("<w:p>.*?</w:p>", RegexOption.DOT_MATCHES_ALL), block)
            .replace("</w:sectPr>", "$sectionProperties</w:sectPr>").toByteArray()
        if (balance || settings.isNotEmpty()) {
            val types = "[Content_Types].xml"
            val relations = "word/_rels/document.xml.rels"
            parts[types] = parts.getValue(types).decodeToString().replace("</Types>",
                """<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/></Types>""").toByteArray()
            parts[relations] = parts.getValue(relations).decodeToString().replace("</Relationships>",
                """<Relationship Id="settings" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/></Relationships>""").toByteArray()
            val compatibility = if (balance) "<w:compat><w:balanceSingleByteDoubleByteWidth/></w:compat>" else ""
            parts["word/settings.xml"] = """<w:settings xmlns:w="${PdfFixture.W}">$settings$compatibility</w:settings>""".toByteArray()
        }
        if (numbering != null) {
            val types = "[Content_Types].xml"
            val relations = "word/_rels/document.xml.rels"
            parts[types] = parts.getValue(types).decodeToString().replace("</Types>",
                """<Override PartName="/word/numbering.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml"/></Types>""").toByteArray()
            parts[relations] = parts.getValue(relations).decodeToString().replace("</Relationships>",
                """<Relationship Id="numbering" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering" Target="numbering.xml"/></Relationships>""").toByteArray()
            parts["word/numbering.xml"] = """<w:numbering xmlns:w="${PdfFixture.W}">$numbering</w:numbering>""".toByteArray()
        }
        if (hasFootnote) {
            val types = "[Content_Types].xml"
            val relations = "word/_rels/document.xml.rels"
            parts[types] = parts.getValue(types).decodeToString().replace("</Types>",
                """<Override PartName="/word/footnotes.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footnotes+xml"/></Types>""").toByteArray()
            parts[relations] = parts.getValue(relations).decodeToString().replace("</Relationships>",
                """<Relationship Id="notes" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footnotes" Target="footnotes.xml"/></Relationships>""").toByteArray()
            val note = noteParagraph ?: """<w:p><w:r><w:footnoteRef/></w:r><w:r><w:t xml:space="preserve"> Note</w:t></w:r></w:p>"""
            val officeRelations = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
            parts["word/footnotes.xml"] = """<w:footnotes xmlns:w="${PdfFixture.W}" xmlns:r="$officeRelations">
                <w:footnote w:id="1">$note</w:footnote></w:footnotes>""".trimIndent().toByteArray()
            if (footnoteWebAddress != null) {
                parts["word/_rels/footnotes.xml.rels"] = """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="noteLink" Type="$officeRelations/hyperlink" Target="$footnoteWebAddress" TargetMode="External"/>
                    </Relationships>""".trimIndent().toByteArray()
            }
        }
        val documentModel = NativeDocxReader(context, { familyName, _, _ -> familyName.replace(' ', '-') },
            syntheticBold = { _, _, _ -> false }, roundedSquareFallback = { null }, registerAlternates = null,
            hasJapanesePairPositioning = { _, _, _, _ -> japaneseFontHasPairPositioning })
            .read(PdfFixture.zip(parts))
        if (noteParagraph != null) return documentModel.notes.single().paragraphs.single()
        val result = documentModel.blocks.single()
        if (!inCell) return result as PdfParagraph
        val paragraphsInCell = (result as PdfTable).rows.single().cells.first().blocks
        if (additionalCellParagraphProperties == null) return paragraphsInCell.single() as PdfParagraph
        assertEquals(2, paragraphsInCell.size)
        val first = paragraphsInCell.first() as PdfParagraph
        val second = paragraphsInCell.last() as PdfParagraph
        assertEquals(first.format.alignment, second.format.alignment)
        assertTrue(second.eastAsianCharacterWrapping)
        return first
    }
}
