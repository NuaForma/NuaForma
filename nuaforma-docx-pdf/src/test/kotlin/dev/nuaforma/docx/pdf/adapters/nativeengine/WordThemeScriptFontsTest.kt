package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTextRun
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordThemeScriptFontsTest {
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private fun parse(text: String) = ConversionXml(GenerationContext()).read(text.toByteArray())
    private fun fail(node: XmlElement, detail: String): Nothing = error("${node.name.localPart}: $detail")

    @Test
    fun `explicit script facenames match the selected Word role and locale`() {
        val family = parse("""<a:majorFont xmlns:a="$drawing"><a:latin typeface="Latin"/><a:cs typeface=""/>
            <a:font script="Arab" typeface="Arabic"/><a:font script="Hebr" typeface="Hebrew"/>
            <a:font script="Hans" typeface="Simplified"/><a:font script="Hant" typeface="Traditional"/></a:majorFont>""")
        for ((bidi, eastAsia, expectedBidi, expectedEastAsia) in listOf(
            listOf("ar-SA", "zh-CN", "Arabic", "Simplified"),
            listOf("he-IL", "zh-TW", "Hebrew", "Traditional"),
            listOf("en-US", "zh-Hans-SG", "Latin", "Simplified"),
        )) {
            val settings = parse("""<w:settings xmlns:w="$word"><w:themeFontLang w:val="en-US" w:bidi="$bidi" w:eastAsia="$eastAsia"/></w:settings>""")
            val target = mutableMapOf<String, String>()
            WordThemeScriptFonts.addRoles(family, "major", "Latin", WordThemeScriptFonts.languages(settings, ::fail), target, ::fail)
            assertEquals(mapOf("majorBidi" to expectedBidi, "majorEastAsia" to expectedEastAsia), target)
        }
    }

    @Test
    fun `Word selects the theme font for East Asian text before its direct family`() {
        val source = requireNotNull(javaClass.getResourceAsStream("/theme-colors/a4/source.docx")).use { it.readBytes() }
        val parts = PdfFixture.unzip(source)
        val document = "word/document.xml"
        val settings = "word/settings.xml"
        val theme = "word/theme/theme1.xml"
        val original = parts.getValue(document).decodeToString()
        val originalTheme = parts.getValue(theme).decodeToString()
        val family = """<a:fontScheme name="Script test"><a:majorFont><a:latin typeface="Arial"/><a:ea typeface=""/>
            <a:cs typeface=""/><a:font script="Hans" typeface="SimSun"/><a:font script="Hant" typeface="MS Gothic"/>
            <a:font script="Jpan" typeface="MS Gothic"/></a:majorFont>
            <a:minorFont><a:latin typeface="Arial"/><a:ea typeface=""/><a:cs typeface=""/>
            <a:font script="Hans" typeface="MS Gothic"/></a:minorFont></a:fontScheme>"""
        val scheme = Regex("""<a:fontScheme\b[^>]*>.*?</a:fontScheme>""", RegexOption.DOT_MATCHES_ALL)
        fun readParagraphs(locale: String, role: String, regularRole: String?, text: String = "abc中文",
                           compression: String? = null, inheritedJapaneseFace: String? = null): List<PdfParagraph> {
            val aliases = regularRole?.let { """ w:asciiTheme="$it" w:hAnsiTheme="$it"""" }.orEmpty()
            val font = if (inheritedJapaneseFace == null)
                """<w:rFonts w:ascii="Arial" w:hAnsi="Arial"$aliases w:eastAsia="Direct" w:eastAsiaTheme="$role"/>"""
            else """<w:rFonts w:hint="eastAsia"/>"""
            val runLocale = if (compression == null && inheritedJapaneseFace == null) "zh-CN" else locale
            val center = if (inheritedJapaneseFace == null) "" else """<w:jc w:val="center"/>"""
            val run = """<w:p><w:pPr><w:spacing w:line="360" w:lineRule="exact"/>$center</w:pPr>
                <w:r><w:rPr>$font<w:sz w:val="22"/><w:lang w:val="en-US" w:eastAsia="$runLocale"/></w:rPr>
                <w:t>$text</w:t></w:r></w:p>"""
            val body = original.substringBefore("<w:body>") + "<w:body>$run<w:sectPr" + original.substringAfter("<w:sectPr")
            val compressionXml = compression?.let { """<w:characterSpacingControl w:val="$it"/>""" }.orEmpty()
            val compatibility = compression?.let {
                """<w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="14"/></w:compat>"""
            }.orEmpty()
            val language = """<w:settings xmlns:w="$word">$compressionXml<w:themeFontLang w:val="en-US" w:eastAsia="$locale"/>
                $compatibility</w:settings>"""
            val japaneseTheme = inheritedJapaneseFace?.let { family.replace("""script="Jpan" typeface="MS Gothic"""", """script="Jpan" typeface="$it"""") }
                ?: family
            val configuredTheme = originalTheme.replaceFirst(scheme, japaneseTheme)
            assertNotEquals(originalTheme, configuredTheme)
            val configured = parts + mapOf(
                document to body.toByteArray(), settings to language.toByteArray(), theme to configuredTheme.toByteArray(),
            )
            val finalParts = if (inheritedJapaneseFace == null) configured else {
                val styles = "word/styles.xml"
                val originalStyles = configured.getValue(styles).decodeToString()
                val defaults = """<w:rPrDefault><w:rPr><w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:eastAsiaTheme="$role"/>
                    <w:lang w:val="en-US" w:eastAsia="$locale"/></w:rPr></w:rPrDefault>"""
                val saved = originalStyles.replaceFirst(Regex("""<w:rPrDefault>.*?</w:rPrDefault>""", RegexOption.DOT_MATCHES_ALL), defaults)
                assertNotEquals(originalStyles, saved)
                configured + (styles to saved.toByteArray())
            }
            val model = NativeDocxReader(GenerationContext()) { name, _, _ ->
                if (name == "ＭＳ ゴシック") "ms-gothic" else name.lowercase().replace(' ', '-')
            }
                .read(PdfFixture.zip(finalParts))
            return model.blocks.filterIsInstance<PdfParagraph>()
        }
        fun read(locale: String, role: String = "majorEastAsia", regularRole: String? = null): List<Pair<String, String>> =
            readParagraphs(locale, role, regularRole).flatMap { it.runs.filterIsInstance<PdfTextRun>() }
                .map { it.text to it.style.fontId }
        for ((locale, selected) in listOf("zh-CN" to "simsun", "zh-TW" to "ms-gothic", "ja-JP" to "ms-gothic")) {
            assertEquals(listOf("abc" to "arial", "中文" to selected), read(locale))
        }
        assertEquals(listOf("abc" to "arial", "中文" to "ms-gothic"), read("zh-CN", "minorEastAsia"))
        assertEquals(listOf("abc" to "ms-gothic", "中文" to "ms-gothic"),
            read("ja-JP", regularRole = "majorEastAsia"))
        assertThrows(NativeDocxReadException::class.java) { read("ja-JP", regularRole = "majorBidi") }
        assertThrows(NativeDocxReadException::class.java) { read("zh-CN", regularRole = "majorEastAsia") }
        assertEquals("Unresolved East Asian theme font", assertThrows(NativeDocxReadException::class.java) {
            read("ja-JP", "minorEastAsia")
        }.message)
        assertThrows(NativeDocxReadException::class.java) { read("ja-JP", "majorHAnsi") }

        fun japanese(text: String, control: String) = readParagraphs("ja-JP", "majorEastAsia", null, text, control).single()
        val compressed = japanese("日本語。資料", "compressPunctuation")
        assertTrue(compressed.eastAsianCharacterWrapping)
        assertTrue(compressed.eastAsianPunctuationCompression)
        assertTrue(compressed.eastAsianLineBreakRules?.cannotStartLine?.contains('。') == true)
        assertFalse(japanese("日本語資料", "compressPunctuation").eastAsianPunctuationCompression)
        assertThrows(NativeDocxReadException::class.java) { japanese("日本語。資料", "compressPunctuationAndJapaneseKana") }
        for (punctuation in "：；") {
            val paragraph = japanese("日本語${punctuation}資料", "compressPunctuation")
            assertTrue(paragraph.eastAsianPunctuationCompression)
            assertTrue(paragraph.eastAsianLineBreakRules?.cannotStartLine?.contains(punctuation) == true)
        }
        assertThrows(NativeDocxReadException::class.java) { japanese("日本語？！", "compressPunctuation") }

        for (faceName in listOf("MS Gothic", "ＭＳ ゴシック")) {
            val inherited = readParagraphs("ja-JP", "majorEastAsia", null, "日本語資料", inheritedJapaneseFace = faceName).single()
            assertTrue(inherited.eastAsianCharacterWrapping)
            assertEquals("ms-gothic", inherited.runs.filterIsInstance<PdfTextRun>().single().style.fontId)
        }
        assertThrows(NativeDocxReadException::class.java) {
            readParagraphs("ja-JP", "majorEastAsia", null, "日本語資料", inheritedJapaneseFace = "MS PGothic")
        }
    }

    @Test
    fun `ambiguous active theme declarations fail with the responsible node`() {
        val settings = parse("""<w:settings xmlns:w="$word"><w:themeFontLang w:bidi="ar-SA"/></w:settings>""")
        val family = parse("""<a:majorFont xmlns:a="$drawing"><a:latin typeface="Latin"/>
            <a:font script="Arab" typeface="First"/><a:font script="Arab" typeface="Second"/></a:majorFont>""")
        val error = assertThrows(IllegalStateException::class.java) {
            WordThemeScriptFonts.addRoles(family, "major", "Latin", WordThemeScriptFonts.languages(settings, ::fail), mutableMapOf(), ::fail)
        }
        assertEquals("font: Duplicate script theme font", error.message)
        val invalid = parse("""<w:settings xmlns:w="$word"><w:themeFontLang w:bidi="invalid language"/></w:settings>""")
        assertEquals("themeFontLang: Invalid script theme font locale", assertThrows(IllegalStateException::class.java) {
            WordThemeScriptFonts.languages(invalid, ::fail)
        }.message)
        val role = """<w:r xmlns:w="$word"><w:rPr><w:rFonts w:asciiTheme="majorBidi"/></w:rPr></w:r>"""
        assertTrue(WordThemeScriptFonts.usesScriptRole(parse(role), GenerationContext()))
        assertFalse(WordThemeScriptFonts.usesScriptRole(parse(role.replace("majorBidi", "majorAscii")), GenerationContext()))
    }

    @Test
    fun `all theme font slots prevent treating a script locale as inert`() {
        val direct = """<w:rFonts xmlns:w="$word" w:ascii="Arial" w:hAnsi="Arial" w:cs="Arial" w:eastAsia="Arial"/>"""
        assertFalse(WordThemeScriptFonts.usesThemeFonts(parse(direct), GenerationContext()))
        for (slot in listOf("asciiTheme", "hAnsiTheme", "cstheme", "eastAsiaTheme")) {
            val active = direct.replace("/>", """ w:$slot="minorHAnsi"/>""")
            assertTrue(WordThemeScriptFonts.usesThemeFonts(parse(active), GenerationContext()))
        }
        val invalid = parse("""<w:settings xmlns:w="$word"><w:themeFontLang w:val="invalid locale" w:bidi="he-IL"/></w:settings>""")
        assertEquals(setOf("bidi"), WordThemeScriptFonts.languages(invalid, ::fail).keys)
        assertThrows(IllegalStateException::class.java) { WordThemeScriptFonts.languages(invalid, true, ::fail) }
    }

    @Test
    fun `script theme defaults are dormant only when Arabic runs use direct fonts`() {
        val saved = """<w:styles xmlns:w="$word"><w:docDefaults><w:rPrDefault><w:rPr>
            <w:rFonts w:asciiTheme="minorHAnsi" w:hAnsiTheme="minorHAnsi" w:eastAsiaTheme="minorHAnsi" w:cstheme="minorBidi"/>
            </w:rPr></w:rPrDefault></w:docDefaults></w:styles>"""
        val explicit = """<w:rFonts w:ascii="Arial" w:hAnsi="Arial" w:cs="Arial"/>"""
        val run = """<w:r><w:rPr>$explicit<w:rtl/></w:rPr><w:t>العربية</w:t></w:r>"""
        fun defaults(contents: String, styles: XmlElement = parse(saved)): List<XmlElement> {
            val document = parse("""<w:document xmlns:w="$word"><w:body><w:p>$contents</w:p></w:body></w:document>""")
            return WordThemeScriptFonts.dormantComplexDefaults(mapOf("word/styles.xml" to styles, "word/document.xml" to document),
                GenerationContext())
        }
        val slots = defaults(run + "<w:r><w:t>Latin</w:t></w:r>")
        val fonts = slots.single()
        WordThemeScriptFonts.removeDormantComplexSlots(slots)
        assertEquals(setOf("asciiTheme", "hAnsiTheme"), fonts.attributes.keys.map { it.localPart }.toSet())
        for (contents in listOf(
            run.replace(explicit, ""),
            run.replace("العربية", "العربية 中文"),
            run + """<w:r><w:rPr><w:rFonts w:hAnsiTheme="minorEastAsia"/></w:rPr><w:t>Example</w:t></w:r>""",
            run + """<w:fldSimple w:instr="DOCPROPERTY Example"/>""",
        )) assertTrue(defaults(contents).isEmpty())
        val activeDefault = saved.replace("w:asciiTheme=\"minorHAnsi\"", "w:asciiTheme=\"minorBidi\"")
        assertTrue(defaults(run, parse(activeDefault)).isEmpty())
    }

    @Test
    fun `a table font alias remains active when any printed run can inherit it`() {
        fun overridden(runs: String) = WordThemeScriptFonts.tableEastAsianAliasIsOverridden(
            parse("""<w:p xmlns:w="$word">$runs</w:p>"""), GenerationContext())
        val direct = """<w:r><w:rPr><w:rFonts w:eastAsia="SimSun"/></w:rPr><w:t>中文</w:t></w:r>"""
        val latin = """<w:r><w:t>Latin content</w:t></w:r>"""
        assertTrue(overridden(direct + latin))
        assertTrue(overridden(direct.replace("""w:eastAsia="SimSun"""", """w:eastAsiaTheme="minorEastAsia"""")))
        assertFalse(overridden(direct + """<w:r><w:t>追加</w:t></w:r>"""))
        assertFalse(overridden(direct.replace("""w:eastAsia="SimSun"""", """w:eastAsiaTheme="minorHAnsi"""")))
        assertFalse(overridden(direct + """<w:r><w:sym w:font="Symbol" w:char="F041"/></w:r>"""))
    }

    @Test
    fun `a table language is dormant when each East Asian run carries its own language`() {
        fun overridden(runs: String) = WordThemeScriptFonts.tableEastAsianLanguageIsOverridden(
            parse("""<w:p xmlns:w="$word">$runs</w:p>"""), GenerationContext())
        val direct = """<w:r><w:rPr><w:lang w:eastAsia="zh-CN"/></w:rPr><w:t>中文</w:t></w:r>"""
        assertTrue(overridden(direct + """<w:r><w:t>Latin content</w:t></w:r>"""))
        assertFalse(overridden(direct + """<w:r><w:t>追加</w:t></w:r>"""))
        assertFalse(overridden(direct.replace("zh-CN", "en-US")))
        assertFalse(overridden(direct + """<w:fldSimple w:instr="DOCPROPERTY Example"/>"""))
    }

    @Test
    fun `a Western ellipsis in explicit Latin slots leaves the table language dormant`() {
        fun paragraph(text: String, hint: String = "") = parse(
            """<w:p xmlns:w="$word"><w:r><w:rPr><w:rFonts w:ascii="Arial" w:hAnsi="Arial" $hint/></w:rPr>
                <w:t>$text</w:t></w:r></w:p>""")
        val context = GenerationContext()
        val western = paragraph("12.5…33.2")
        assertTrue(WordThemeScriptFonts.tableEastAsianLanguageIsOverridden(western, context))
        assertTrue(WordThemeScriptFonts.tableEastAsianLanguageIsOverridden(paragraph("…", """w:hint="default""""), context))
        assertFalse(WordThemeScriptFonts.tableEastAsianLanguageIsOverridden(paragraph("文字…"), context))
        assertFalse(WordThemeScriptFonts.tableEastAsianLanguageIsOverridden(paragraph("…", """w:hint="eastAsia""""), context))
        assertFalse(WordThemeScriptFonts.tableEastAsianAliasIsOverridden(western, context))
    }

    @Test
    fun `localized Office Chinese names retain the same qualified line metrics`() {
        for ((localized, canonical) in listOf("华文楷体" to "STKaiti", "华文细黑" to "STXihei", "楷体" to "KaiTi")) {
            assertTrue(WordEastAsianFontSelection.isQualifiedFace(localized))
            assertEquals(WordEastAsianFontSelection.officeChineseLeading(canonical, 11f),
                WordEastAsianFontSelection.officeChineseLeading(localized, 11f))
        }
    }

    @Test
    fun `missing and mismatched locales do not select a script or override explicit defaults`() {
        val family = parse("""<a:minorFont xmlns:a="$drawing"><a:latin typeface="Latin"/><a:cs typeface="Explicit"/>
            <a:ea typeface=""/><a:font script="Hans" typeface="Simplified"/><a:font script="Hant" typeface="Traditional"/>
            <a:font script="Jpan" typeface="Japanese"/><a:font script="Hang" typeface="Korean"/></a:minorFont>""")
        for ((bidi, eastAsia, expected) in listOf(
            Triple("ja-JP", "en-Latn-US", "Latin"),
            Triple("ko-KR", "zh-MO", "Traditional"),
            Triple("zh-Hans", "zh-SG", "Simplified"),
            Triple("en-Latn-US", "ja-JP", "Japanese"),
            Triple("en-US", "ko-KR", "Korean"),
            Triple("en-US", "zh", null),
            Triple("en-US", "ar-SA", null),
            Triple("en-US", "he-IL", null),
            Triple("en-US", "en-Cyrl", null),
            Triple("fr-FR", "fr-FR", null),
        )) {
            val settings = parse("""<w:settings xmlns:w="$word"><w:themeFontLang w:bidi="$bidi" w:eastAsia="$eastAsia"/></w:settings>""")
            val target = mutableMapOf<String, String>()
            WordThemeScriptFonts.addRoles(family, "minor", "Latin", WordThemeScriptFonts.languages(settings, ::fail), target, ::fail)
            assertEquals(expected?.let { mapOf("minorEastAsia" to it) }.orEmpty(), target, "$bidi / $eastAsia")
        }
        assertTrue(WordThemeScriptFonts.languages(null, ::fail).isEmpty())
        val emptySettings = parse("""<w:settings xmlns:w="$word"><w:other/></w:settings>""")
        assertTrue(WordThemeScriptFonts.languages(emptySettings, ::fail).isEmpty())
    }

    @Test
    fun `malformed settings and typefaces fail at the exact script declaration`() {
        for ((content, detail) in listOf(
            "<w:themeFontLang/><w:themeFontLang/>" to "Duplicate theme font language settings",
            "<w:themeFontLang>visible</w:themeFontLang>" to "Invalid theme font language settings",
            "<w:themeFontLang><w:other/></w:themeFontLang>" to "Invalid theme font language settings",
            "<w:themeFontLang invalid=\"1\"/>" to "Invalid theme font language settings",
            "<w:themeFontLang w:other=\"en-US\"/>" to "Invalid theme font language settings",
        )) {
            val settings = parse("""<w:settings xmlns:w="$word">$content</w:settings>""")
            val error = assertThrows(IllegalStateException::class.java) { WordThemeScriptFonts.languages(settings, ::fail) }
            assertEquals("themeFontLang: $detail", error.message)
        }
        val settings = parse("""<w:settings xmlns:w="$word"><w:themeFontLang w:bidi="ar-SA"/></w:settings>""")
        val languages = WordThemeScriptFonts.languages(settings, ::fail)
        for (font in listOf(
            """<a:font script="Arab"/>""",
            """<a:font script="Arab" typeface=" "/>""",
            """<a:font script="Arab" typeface="${"x".repeat(129)}"/>""",
            """<a:font script="Arab" typeface="Invalid&#x9;face"/>""",
            """<a:font script="Arab" typeface="Valid" a:foreign="1"/>""",
            """<a:font script="Arab" typeface="Valid" foreign="1"/>""",
            """<a:font script="Arab" typeface="Valid">Text</a:font>""",
            """<a:font script="Arab" typeface="Valid"><a:other/></a:font>""",
        )) {
            val family = parse("""<a:minorFont xmlns:a="$drawing">$font</a:minorFont>""")
            val error = assertThrows(IllegalStateException::class.java) {
                WordThemeScriptFonts.addRoles(family, "minor", "Latin", languages, mutableMapOf(), ::fail)
            }
            assertEquals("font: Invalid script theme font", error.message)
        }
    }
}
