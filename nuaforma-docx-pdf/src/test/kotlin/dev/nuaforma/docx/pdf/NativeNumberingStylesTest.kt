package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.*
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.pdf.PdfParagraph
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.concurrent.Executors

class NativeNumberingStylesTest {
    @TempDir lateinit var temporary: Path

    private val levels = linkedMapOf(
        "control0" to 0, "control1" to 1, "control2" to 2, "definition-link" to 0,
        "inherited-unlinked-ilvl1" to 1, "associated1-agreed" to 1, "associated1-mismatch" to 0,
        "direct0-associated1" to 0, "direct2-associated1" to 2, "base1-derived2" to 2,
        "base1-derived-absent" to 1, "base1-derived-id-only" to 1, "base1-derived-level-only" to 2,
        "direct-id-only-style1" to 1, "direct-level-only-style1" to 2, "associated1-style-id-only" to 0,
        "associated1-direct-id-style0" to 0, "associated-no-style-numbering-direct-id" to 0,
        "associated-no-numbering-anywhere" to null, "associated-style-level-only-direct-id" to 1,
        "associated-style-id-only-direct-level" to 2, "associated-style-level1-direct-disable" to null,
        "associated-style-level1-direct-instance2" to 1, "custom-outline-absent" to 0,
        "custom-outline-zero" to 0, "custom-outline-one" to 1, "heading-absent" to 0,
        "heading-zero" to 0, "heading-one" to 1, "heading-direct-zero" to 0,
        "missing-style" to 0, "non-numbering-style" to 0, "inherited-without-effects" to 1,
    )

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `definition links inheritance direct overrides and outline styles match actual Word`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        for ((kind, level) in levels) {
            val control = if (level == null) "associated-no-numbering-anywhere" else "control$level"
            val profiles = if (paper == "a4" && kind in setOf("definition-link", "base1-derived2", "inherited-without-effects"))
                listOf("standard", "pdfa-1b", "pdfa-2b", "pdfa-3b") else listOf("standard")
            support.verify("/word-numbering-style/$kind/$paper/", profiles, Regex("N[0-9]{2}"), 3,
                golden = "/word-numbering-style/$control/$paper/page-1.png")
        }
    }

    @Test
    fun `numbering levels and counters are request local and unused definition fonts are inactive`() {
        val support = NativeWordFeatureSupport(temporary)
        val sources = levels.keys.associateWith { support.bytes("/word-numbering-style/$it/a4/source.docx") }
        val originals = sources.mapValues { it.value.copyOf() }
        val executor = Executors.newFixedThreadPool(4)
        try {
            val tasks = (0 until 2).flatMap { levels.entries.toList() }.map { (kind, expected) ->
                executor.submit {
                    val model = NativeDocxReader(GenerationContext(), { family, _, _ ->
                        assertEquals("Liberation Sans", family)
                        "fixture"
                    }).read(sources.getValue(kind))
                    val labels = model.blocks.filterIsInstance<PdfParagraph>().mapNotNull { it.listLabel?.value }
                    if (expected == null) assertTrue(labels.isEmpty(), kind) else {
                        assertEquals(listOf(expected, expected, expected), labels.map { it.level }, kind)
                        assertEquals(listOf("1.", "2.", "3."), labels.map { it.text }, kind)
                    }
                }
            }
            tasks.forEach { it.get() }
        } finally {
            executor.shutdownNow()
        }
        for ((kind, bytes) in sources) assertArrayEquals(originals.getValue(kind), bytes, kind)
    }

    @ParameterizedTest
    @ValueSource(strings = ["decimal", "lowerRoman", "upperRoman", "lowerLetter", "upperLetter", "bullet"])
    fun `numbered markers and saved Symbol bullets use the appropriate paragraph mark font`(format: String) {
        val support = NativeWordFeatureSupport(temporary)
        val parts = PdfFixture.unzip(support.bytes("/passive-print-metadata/numbering-name/control/a4/source.docx"))
        val document = parts.getValue("word/document.xml").decodeToString()
        val originalStyles = parts.getValue("word/styles.xml").decodeToString()
        val inheritedIndent = if (format in setOf("bullet", "decimal", "lowerRoman", "upperRoman"))
            """<w:pPr><w:ind w:left="627" w:hanging="361"/></w:pPr>""" else ""
        val styles = originalStyles.replace("</w:styles>", """
            <w:style w:type="paragraph" w:styleId="MarkerTitle">
              <w:name w:val="MarkerTitle"/>$inheritedIndent
              <w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri"/><w:b/><w:sz w:val="74"/></w:rPr>
            </w:style></w:styles>
        """.trimIndent())
        val mark = """<w:rPr><w:rFonts w:ascii="Arial" w:hAnsi="Arial"/><w:b w:val="0"/><w:sz w:val="22"/></w:rPr>"""
        val markerText = if (format == "bullet") "&#xF0B7;" else "%1."
        val section = requireNotNull(Regex("""<w:sectPr\b.*?</w:sectPr>""", RegexOption.DOT_MATCHES_ALL).find(document)).value
        fun paragraph(direct: String, level: String, modern: Boolean = false) = run {
            val item = """<w:p><w:pPr><w:pStyle w:val="MarkerTitle"/>
                <w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr>$direct</w:pPr>
                <w:r>$mark<w:t>Numbered line</w:t></w:r></w:p>"""
            val body = document.replace(Regex("""<w:body\b.*?</w:body>""", RegexOption.DOT_MATCHES_ALL)) {
                "<w:body>$item$section</w:body>"
            }
            val numbering = """<w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:abstractNum w:abstractNumId="1"><w:lvl w:ilvl="0"><w:start w:val="1"/><w:numFmt w:val="$format"/>
              <w:lvlText w:val="$markerText"/><w:lvlJc w:val="left"/>
              <w:pPr><w:ind w:left="567" w:hanging="567"/></w:pPr>$level</w:lvl></w:abstractNum>
              <w:num w:numId="1"><w:abstractNumId w:val="1"/></w:num>
              </w:numbering>""".trimIndent()
            val settings = if (!modern) emptyMap() else mapOf("word/settings.xml" to """
                <w:settings xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word"
                    w:val="15"/></w:compat>
                </w:settings>""".trimIndent().toByteArray())
            val source = PdfFixture.zip(parts + mapOf("word/styles.xml" to styles.toByteArray(),
                "word/document.xml" to body.toByteArray(), "word/numbering.xml" to numbering.toByteArray()) + settings)
            val model = NativeDocxReader(GenerationContext()) { family, bold, _ ->
                family.lowercase() + if (bold) "-bold" else "-regular"
            }.read(source)
            model.blocks.filterIsInstance<PdfParagraph>().single()
        }
        fun marker(direct: String, level: String) = requireNotNull(paragraph(direct, level).listLabel).style

        if (format == "bullet") {
            val symbolMark = mark.replace("Arial", "Symbol")
            val fontProperties = listOf("", """<w:rPr><w:rFonts w:hint="default"/></w:rPr>""",
                """<w:rPr><w:rFonts w:ascii="Symbol" w:hAnsi="Symbol"/></w:rPr>""")
            for (properties in fontProperties) {
                val bullet = marker(symbolMark, properties)
                assertEquals(11f, bullet.size)
                assertEquals("symbol-regular", bullet.fontId)
            }
            assertEquals("calibri-bold", marker(mark, "").fontId)
            val specified = marker(symbolMark, """<w:rPr><w:rFonts w:ascii="Verdana" w:hAnsi="Verdana"/></w:rPr>""")
            assertEquals("verdana-bold", specified.fontId)
            val tab = """<w:tabs><w:tab w:val="left" w:pos="568"/></w:tabs>"""
            val implicit = paragraph("""$tab<w:ind w:hanging="361"/>$symbolMark""", "")
            assertEquals(28.35f, implicit.format.leftIndent, .001f)
            assertEquals(-18.05f, implicit.format.firstLineIndent, .001f)
            assertTrue(requireNotNull(implicit.listLabel).useParagraphTabStops)
            val styleDefault = paragraph("""<w:ind w:hanging="361"/>$symbolMark""", "")
            assertEquals(31.35f, styleDefault.format.leftIndent, .001f)
            assertFalse(requireNotNull(styleDefault.listLabel).useParagraphTabStops)
            val repeatedLevel = paragraph("""$tab<w:ind w:left="567" w:hanging="567"/>$symbolMark""", "")
            assertFalse(requireNotNull(repeatedLevel.listLabel).useParagraphTabStops)
            val directIndent = paragraph("""<w:ind w:left="2161"/>$symbolMark""", "")
            assertEquals(108.05f, directIndent.format.leftIndent, .001f)
            return
        }

        val direct = marker(mark, "")
        assertEquals(11f, direct.size)
        assertEquals("arial-regular", direct.fontId)
        val inherited = marker("", "")
        assertEquals(37f, inherited.size)
        assertEquals("calibri-bold", inherited.fontId)
        val sizeOnly = marker("""<w:rPr><w:sz w:val="22"/></w:rPr>""", "")
        assertEquals(inherited, sizeOnly)
        val sizeOverride = marker(mark, """<w:rPr><w:sz w:val="28"/></w:rPr>""")
        assertEquals(14f, sizeOverride.size)
        assertEquals("arial-regular", sizeOverride.fontId)
        val faceOverride = marker(mark, """<w:rPr><w:rFonts w:ascii="Verdana" w:hAnsi="Verdana"/></w:rPr>""")
        assertEquals(11f, faceOverride.size)
        assertEquals("verdana-regular", faceOverride.fontId)
        if (format == "decimal") {
            val saved = paragraph("""<w:tabs><w:tab w:val="left" w:pos="568"/></w:tabs>
                <w:ind w:hanging="361"/><w:jc w:val="left"/>$mark""", "")
            assertEquals(28.35f, saved.format.leftIndent, .001f)
            assertEquals(-18.05f, saved.format.firstLineIndent, .001f)
            assertTrue(requireNotNull(saved.listLabel).useParagraphTabStops)

            val manual = paragraph("""<w:tabs><w:tab w:val="left" w:pos="680"/></w:tabs>
                <w:ind w:hanging="361"/><w:jc w:val="left"/>$mark""", "")
            assertEquals(31.35f, manual.format.leftIndent, .001f)
            assertFalse(requireNotNull(manual.listLabel).useParagraphTabStops)
            val modern = paragraph("""<w:tabs><w:tab w:val="left" w:pos="680"/></w:tabs>
                <w:ind w:firstLine="5"/>$mark""", "", modern = true)
            assertEquals(.25f, modern.format.firstLineIndent, .001f)
            assertEquals(34f, modern.format.tabs?.stops?.single()?.position)
            assertTrue(requireNotNull(modern.listLabel).useParagraphTabStops)
            val exact = paragraph("""<w:tabs><w:tab w:val="left" w:pos="567"/></w:tabs>
                <w:ind w:left="567" w:hanging="361"/><w:jc w:val="left"/>$mark""", "")
            assertFalse(requireNotNull(exact.listLabel).useParagraphTabStops)
        }
        if (format in setOf("lowerRoman", "upperRoman")) {
            val anchored = paragraph("""<w:tabs><w:tab w:val="left" w:pos="690"/></w:tabs>
                <w:ind w:right="200" w:firstLine="0"/>$mark""", "", modern = true)
            assertEquals(28.35f, anchored.format.leftIndent, .001f)
            assertEquals(0f, anchored.format.firstLineIndent, .001f)
            assertTrue(requireNotNull(anchored.listLabel).useParagraphTabStops)

            val hanging = paragraph("""<w:tabs><w:tab w:val="left" w:pos="2100"/></w:tabs>
                <w:ind w:left="887" w:hanging="284"/>$mark""", "", modern = true)
            assertTrue(requireNotNull(hanging.listLabel).useIndentAsImplicitTab)
            assertFalse(requireNotNull(hanging.listLabel).useParagraphTabStops)
        }
    }

    @Test
    fun `inert names do not activate templates or disappear from cleanup output`() {
        val support = NativeWordFeatureSupport(temporary)
        val context = GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT))
        for (kind in listOf("definition-link", "missing-style", "non-numbering-style", "inherited-without-effects")) {
            val source = support.bytes("/word-numbering-style/$kind/a4/source.docx")
            val output = ByteArrayOutputStream()
            assertTrue(support.provider.cleanTemplate(source.inputStream(), output, context).changes.isEmpty(), kind)
            val original = PdfFixture.unzip(source)
            val cleaned = PdfFixture.unzip(output.toByteArray())
            assertEquals(original.keys, cleaned.keys)
            original.forEach { (part, bytes) -> assertArrayEquals(bytes, cleaned[part], "$kind/$part") }
            assertTrue(support.generate(output.toByteArray(), "standard").isNotEmpty())
        }
    }

    @Test
    fun `malformed links and active redirection fail with original numbering locations`() {
        val support = NativeWordFeatureSupport(temporary)
        val source = "/word-numbering-style/definition-link/a4/source.docx"
        val original = PdfFixture.unzip(support.bytes(source)).getValue("word/numbering.xml").decodeToString()
        val link = Regex("<w:styleLink[^>]*/>").find(original)!!.value
        for ((replacement, element) in listOf(
            "<w:styleLink/>" to "styleLink",
            "<w:styleLink w:val=\"\"/>" to "styleLink",
            "$link$link" to "styleLink",
            "<w:styleLink w:val=\"List\" unexpected=\"1\"/>" to "styleLink",
            "<w:styleLink w:val=\"List\"><w:t>{hidden</w:t></w:styleLink>" to "styleLink",
            "<w:numStyleLink w:val=\"List\"/>" to "numStyleLink")) {
            support.rejectChanged(source, "word/numbering.xml", element) { it.replace(link, replacement) }
        }
        support.rejectChanged("/word-numbering-style/inherited-without-effects/a4/source.docx", "word/styles.xml", "ilvl") {
            it.replaceFirst("<w:ilvl w:val=\"1\"/>", "<w:ilvl w:val=\"9\"/>")
        }
    }
}
