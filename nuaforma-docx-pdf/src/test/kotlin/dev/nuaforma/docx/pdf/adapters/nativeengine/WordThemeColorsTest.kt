package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.pdf.PdfColor
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordThemeColorsTest {
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private val xml = ConversionXml(GenerationContext())
    private val palette = linkedMapOf("dk1" to "000000", "lt1" to "FFFFFF", "dk2" to "204060", "lt2" to "FFEEDD",
        "accent1" to "156082", "accent2" to "C0504D", "accent3" to "4F81BD", "accent4" to "70AD47",
        "accent5" to "ED7D31", "accent6" to "A5A5A5", "hlink" to "0000FF", "folHlink" to "800080")

    private fun root(content: String) = xml.read(content.toByteArray())

    private fun theme(entries: String = palette.entries.joinToString("") { (name, value) -> "<a:$name><a:srgbClr val=\"$value\"/></a:$name>" }) =
        root("<a:theme xmlns:a=\"$drawing\"><a:themeElements><a:clrScheme name=\"Qualified\">$entries</a:clrScheme></a:themeElements></a:theme>")

    private fun color(properties: String) = root("<w:color xmlns:w=\"$word\" xmlns:x=\"urn:unknown\" $properties/>")

    private fun colors(theme: dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement? = theme()) = WordThemeColors(theme) { _, message ->
        throw NativeDocxReadException(message, "word/theme/theme1.xml")
    }

    private fun rgb(value: String) = PdfColor(value.substring(0, 2).toInt(16), value.substring(2, 4).toInt(16), value.substring(4, 6).toInt(16))

    private fun close(expected: String, actual: PdfColor) {
        val reference = rgb(expected)
        assertTrue(kotlin.math.abs(reference.red - actual.red) <= 1 && kotlin.math.abs(reference.green - actual.green) <= 1 &&
            kotlin.math.abs(reference.blue - actual.blue) <= 1, "$expected versus $actual")
    }

    @Test
    fun `all qualified roles resolve the palette rather than a stale RGB cache`() {
        val colors = colors()
        val aliases = mapOf("text1" to "dk1", "background1" to "lt1", "text2" to "dk2", "background2" to "lt2",
            "dark1" to "dk1", "light1" to "lt1", "dark2" to "dk2", "light2" to "lt2", "hyperlink" to "hlink", "followedHyperlink" to "folHlink") +
            (1..6).associate { "accent$it" to "accent$it" }
        for ((role, entry) in aliases) for (cache in listOf("", "w:val=\"FF00FF\"", "w:val=\"auto\""))
            assertEquals(rgb(palette.getValue(entry)), colors.resolve(color("w:themeColor=\"$role\" $cache")))
        assertEquals(rgb("123456"), colors.resolve(color("w:val=\"123456\"")))
        assertEquals(rgb("123456"), colors.resolve(color("w:val=\"123456\" w:themeColor=\"none\"")))
    }

    @Test
    fun `Word HSL examples tint precedence and endpoint identities are bounded`() {
        val colors = colors()
        close("943634", colors.resolve(color("w:themeColor=\"accent2\" w:themeShade=\"BF\"")))
        close("95B3D7", colors.resolve(color("w:themeColor=\"accent3\" w:themeTint=\"99\"")))
        close("45B0E1", colors.resolve(color("w:themeColor=\"accent1\" w:themeTint=\"99\" w:themeShade=\"BF\"")))
        for (role in palette.keys.filter { it.startsWith("accent") }) {
            for (name in listOf("themeTint", "themeShade"))
                assertEquals(rgb(palette.getValue(role)), colors.resolve(color("w:themeColor=\"$role\" w:$name=\"FF\"")))
            assertEquals(rgb("FFFFFF"), colors.resolve(color("w:themeColor=\"$role\" w:themeTint=\"00\"")))
            assertEquals(rgb("000000"), colors.resolve(color("w:themeColor=\"$role\" w:themeShade=\"00\"")))
        }
    }

    @Test
    fun `malformed or unresolved run colors reject instead of using a cache`() {
        val colors = colors()
        for (properties in listOf("w:themeColor=\"accent7\" w:val=\"123456\"", "w:themeColor=\"accent1\" x:val=\"123456\"",
            "w:themeColor=\"accent1\" w:themeTint=\"1\"", "w:themeColor=\"accent1\" w:themeTint=\"GG\"",
            "w:themeColor=\"accent1\" w:themeShade=\"-1\"", "w:themeTint=\"99\" w:val=\"123456\"",
            "w:themeColor=\"none\" w:themeTint=\"99\" w:val=\"123456\"", "w:val=\"12345\""))
            assertThrows(NativeDocxReadException::class.java) { colors.resolve(color(properties)) }
        assertEquals(PdfColor(0, 0, 0), colors(null).resolve(color("w:val=\"auto\"")))
    }

    @Test
    fun `missing theme uses Word's built-in palette for ordinary text and table shading`() {
        val colors = colors(null)
        val expected = mapOf("text1" to "000000", "background1" to "FFFFFF", "text2" to "0E2841", "background2" to "E8E8E8",
            "accent1" to "156082", "accent2" to "E97132", "accent3" to "196B24", "accent4" to "0F9ED5",
            "accent5" to "A02B93", "accent6" to "4EA72E", "hyperlink" to "467886", "followedHyperlink" to "96607D")
        for ((role, value) in expected)
            assertEquals(rgb(value), colors.resolve(color("w:themeColor=\"$role\" w:val=\"ABCDEF\"")))
        assertEquals(rgb("000000"), colors.resolve(color("w:themeColor=\"accent1\" w:themeShade=\"00\"")))
        val fill = root("""<w:shd xmlns:w="$word" w:val="clear" w:color="auto" w:fill="FCFCFC" w:themeFill="text2" w:themeFillTint="33"/>""")
        val shaded = requireNotNull(colors.cellFill(fill))
        close("B7D4EF", shaded)
        assertThrows(NativeDocxReadException::class.java) {
            colors.drawingColor(color("w:themeColor=\"accent1\""), "accent1", 100_000, 0)
        }
        assertThrows(NativeDocxReadException::class.java) {
            colors.borderColor(color("w:themeColor=\"accent1\""), "accent1")
        }
    }

    @Test
    fun `missing duplicate transformed and nonstandard system palette entries reject`() {
        for (entries in listOf("", "<a:accent1><a:srgbClr val=\"123456\"/></a:accent1>".repeat(2),
            "<a:accent1><a:srgbClr val=\"123456\"><a:alpha val=\"50000\"/></a:srgbClr></a:accent1>",
            "<a:accent1><a:schemeClr val=\"accent2\"/></a:accent1>",
            "<a:accent1><a:sysClr val=\"windowText\" lastClr=\"123456\"/></a:accent1>"))
            assertThrows(NativeDocxReadException::class.java) { colors(theme(entries)).resolve(color("w:themeColor=\"accent1\"")) }
        val system = colors(theme("<a:dk1><a:sysClr val=\"windowText\" lastClr=\"000000\"/></a:dk1><a:lt1><a:sysClr val=\"window\" lastClr=\"FFFFFF\"/></a:lt1>"))
        assertEquals(rgb("000000"), system.resolve(color("w:themeColor=\"text1\"")))
        assertEquals(rgb("FFFFFF"), system.resolve(color("w:themeColor=\"background1\"")))
    }

    @Test
    fun `original source validation is read only and rejects duplicate themed colors`() {
        val node = root("<w:rPr xmlns:w=\"$word\"><w:color w:themeColor=\"accent1\" w:val=\"FF00FF\"/></w:rPr>")
        val original = xml.write(node)
        WordThemeColors.validateSource(node) { _, message -> throw NativeDocxReadException(message, "word/styles.xml") }
        assertArrayEquals(original, xml.write(node))
        val palette = theme()
        val originalPalette = xml.write(palette)
        WordThemeColors.validateSource(palette) { _, message -> throw NativeDocxReadException(message, "word/theme/theme1.xml") }
        assertArrayEquals(originalPalette, xml.write(palette))
        for (broken in listOf(theme(""), theme("<a:accent1><a:srgbClr val=\"123456\"/></a:accent1>".repeat(12))))
            assertThrows(NativeDocxReadException::class.java) {
                WordThemeColors.validateSource(broken) { _, message -> throw NativeDocxReadException(message, "word/theme/theme1.xml") }
            }
        for (content in listOf("<w:color w:themeColor=\"accent1\" extra=\"1\"/>",
            "<w:color w:themeColor=\"accent1\"><w:b/></w:color>", "<w:color w:themeColor=\"accent1\"/>".repeat(2)))
            assertThrows(NativeDocxReadException::class.java) {
                WordThemeColors.validateSource(root("<w:rPr xmlns:w=\"$word\">$content</w:rPr>")) { _, message ->
                    throw NativeDocxReadException(message, "word/styles.xml")
                }
            }
    }

    @Test
    fun `independent palettes retain their own colors across interleaved resolution`() {
        val first = colors()
        val second = colors(theme("<a:accent1><a:srgbClr val=\"663399\"/></a:accent1>"))
        repeat(20) {
            assertEquals(rgb("156082"), first.resolve(color("w:themeColor=\"accent1\"")))
            assertEquals(rgb("663399"), second.resolve(color("w:themeColor=\"accent1\"")))
        }
    }

    private fun fill(properties: String) = root("""<w:shd xmlns:w="$word" xmlns:x="urn:unknown" w:val="clear" w:color="auto" $properties/>""")

    @Test
    fun `a cell fill without a pattern is equivalent to an explicit clear background`() {
        val colors = colors()
        val implicit = root("""<w:shd xmlns:w="$word" w:fill="263747"/>""")
        assertEquals(colors.cellFill(fill("w:fill=\"263747\"")), colors.cellFill(implicit))
        for (properties in listOf("w:fill=\"auto\"", "w:fill=\"1234\"", "w:fill=\"263747\" w:color=\"auto\"")) {
            val incomplete = root("""<w:shd xmlns:w="$word" $properties/>""")
            assertThrows(NativeDocxReadException::class.java) { colors.cellFill(incomplete) }
        }
    }

    @Test
    fun `cell fills prefer the actual theme and Word none removes the fill instead of using its cache`() {
        val selected = theme(palette.entries.joinToString("") { (name, value) ->
            "<a:$name><a:srgbClr val=\"${if (name == "dk2") "1F497D" else value}\"/></a:$name>"
        })
        val colors = colors(selected)
        for ((shade, expected) in listOf("D9" to "D9D9D9", "A6" to "A6A6A6", "F2" to "F2F2F2")) {
            assertEquals(rgb(expected), colors.cellFill(fill("w:fill=\"FF0000\" w:themeFill=\"background1\" w:themeFillShade=\"$shade\"")))
        }
        assertEquals(rgb("8DB3E2"), colors.cellFill(fill("w:fill=\"FF0000\" w:themeFill=\"text2\" w:themeFillTint=\"66\"")))
        assertNull(colors.cellFill(fill("w:fill=\"336699\" w:themeFill=\"none\"")))
        assertEquals(rgb("336699"), colors.resolve(color("w:val=\"336699\" w:themeColor=\"none\"")))
        assertEquals(rgb("123456"), colors.cellFill(fill("w:fill=\"123456\"")))
        assertNull(colors.cellFill(fill("w:fill=\"auto\"")))
    }

    @Test
    fun `clear conditional cell fills ignore validated saved foreground themes`() {
        val background = """w:val="clear" w:fill="FFFFFF" w:themeFill="accent1" w:themeFillTint="88""""
        val saved = """w:color="FF0000" w:themeColor="accent2" w:themeTint="A2""""
        fun cell(attributes: String) = root("""<w:shd xmlns:w="$word" $attributes/>""")
        val colors = colors()
        assertEquals(colors.cellFill(cell("""$background w:color="auto"""")), colors.cellFill(cell("$background $saved")))
        val reject: (dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement, String) -> Nothing = { _, message ->
            throw NativeDocxReadException(message, "word/styles.xml")
        }
        val conditional = root("""<w:styles xmlns:w="$word"><w:style w:type="table"><w:tblStylePr w:type="band1Vert">""" +
            """<w:tcPr><w:shd $background $saved/></w:tcPr></w:tblStylePr></w:style></w:styles>""")
        val original = xml.write(conditional)
        WordThemeColors.validateSource(conditional, reject)
        assertArrayEquals(original, xml.write(conditional))
        for (attributes in listOf("$background ${saved.replace("accent2", "unknown")}",
            "$background ${saved.replace("A2", "GG")}", "${background.replace("clear", "pct20")} $saved")) {
            assertThrows(NativeDocxReadException::class.java) { colors.cellFill(cell(attributes)) }
        }
        assertThrows(NativeDocxReadException::class.java) { WordThemeColors.validateTableShading(cell("$background $saved"), reject) }
    }

    @Test
    fun `solid cell shading covers the cached background with the explicit foreground`() {
        val cells = colors()
        val blue = """<w:shd xmlns:w="$word" w:val="solid" w:color="247DA1" w:fill="E6B640"/>"""
        val black = """<w:shd xmlns:w="$word" w:val="solid" w:color="000000" w:fill="FFFFFF"/>"""
        assertEquals(rgb("247DA1"), cells.cellFill(root(blue)))
        assertEquals(rgb("000000"), cells.cellFill(root(black)))
        for (shade in listOf(blue, black)) {
            val source = root("""<w:tcPr xmlns:w="$word">$shade</w:tcPr>""")
            val original = xml.write(source)
            WordThemeColors.validateSource(source) { _, message -> fail(message) }
            assertArrayEquals(original, xml.write(source))
        }
        val reject: (dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement, String) -> Nothing = { _, message ->
            throw NativeDocxReadException(message, "word/document.xml")
        }
        assertThrows(NativeDocxReadException::class.java) { WordThemeColors.validateTableShading(root(blue), reject) }
        for (shade in listOf(blue.replace("247DA1", "auto"), blue.replace("E6B640", "broken"),
            blue.replace("/>", """ w:themeFill="background1"/>"""), blue.replace("/>", "><w:b/></w:shd>"))) {
            val source = root("""<w:tcPr xmlns:w="$word">$shade</w:tcPr>""")
            assertThrows(NativeDocxReadException::class.java) { WordThemeColors.validateSource(source, reject) }
            assertThrows(NativeDocxReadException::class.java) { cells.cellFill(root(shade)) }
        }
    }

    @Test
    fun percentageCellShadingUsesWordRgbBlends() {
        val colors = colors()
        fun shading(kind: String, foreground: String = "auto", background: String = "auto", extra: String = "") =
            root("""<w:shd xmlns:w="$word" w:val="$kind" w:color="$foreground" w:fill="$background" $extra/>""")
        for ((percent, luminance) in mapOf(5 to 242, 10 to 229, 20 to 204, 25 to 191, 50 to 127, 75 to 64)) {
            assertEquals(PdfColor(luminance, luminance, luminance), colors.cellFill(shading("pct$percent")))
        }
        assertEquals(PdfColor(214, 201, 178), colors.cellFill(shading("pct20", "314978", "FFE9C1")))
        assertEquals(PdfColor(217, 217, 217), colors.cellFill(shading("pct15", "auto", "FFFFFF")))
        for (element in listOf(shading("pct99"), shading("pct20", "broken"), shading("pct20", extra = "w:themeFill=\"accent1\"")))
            assertThrows(NativeDocxReadException::class.java) { colors.cellFill(element) }
        assertThrows(NativeDocxReadException::class.java) {
            WordThemeColors.validateTableShading(shading("pct20")) { _, message ->
                throw NativeDocxReadException(message, "word/document.xml")
            }
        }
    }

    @Test
    fun `invalid original cell theme attributes and duplicate fills reject explicitly`() {
        for (properties in listOf("w:themeFill=\"unknown\"", "w:themeFill=\"background1\" extra=\"1\"",
            "x:themeFill=\"background1\"", "w:themeFill=\"background1\" w:themeFillShade=\"GG\"",
            "w:themeFill=\"none\" w:themeFillTint=\"99\"", "w:themeFillTint=\"99\"",
            "w:themeFill=\"background1\" w:fill=\"invalid\"")) {
            val element = fill(properties)
            assertThrows(NativeDocxReadException::class.java) { colors().cellFill(element) }
            val propertiesRoot = root("""<w:tcPr xmlns:w="$word" xmlns:x="urn:unknown"><w:shd w:val="clear" w:color="auto" $properties/></w:tcPr>""")
            assertThrows(NativeDocxReadException::class.java) {
                WordThemeColors.validateSource(propertiesRoot) { _, message -> throw NativeDocxReadException(message, "word/styles.xml") }
            }
        }
        val duplicates = root("""<w:tcPr xmlns:w="$word"><w:shd w:val="clear" w:color="auto" w:themeFill="background1"/><w:shd w:val="clear" w:color="auto" w:fill="123456"/></w:tcPr>""")
        assertThrows(NativeDocxReadException::class.java) {
            WordThemeColors.validateSource(duplicates) { _, message -> throw NativeDocxReadException(message, "word/styles.xml") }
        }
    }


    @Test
    fun `paragraph and run shading preserve RGB foregrounds and measured percentage blends`() {
        val colors = colors()
        fun shading(kind: String, foreground: String = "auto", background: String = "auto", extra: String = "") =
            """<w:shd w:val="$kind" w:color="$foreground" w:fill="$background" $extra/>"""
        val samples = listOf(
            shading("solid", "03A783") to PdfColor(3, 167, 131),
            shading("pct20") to PdfColor(204, 204, 204),
            shading("pct15", "auto", "FFFFFF") to PdfColor(217, 217, 217),
            shading("pct20", "314978", "FFE9C1") to PdfColor(214, 201, 178),
        )
        val reject = { _: dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement, message: String ->
            throw NativeDocxReadException(message, "word/document.xml")
        }
        for ((shade, color) in samples) {
            val paragraph = root("""<w:pPr xmlns:w="$word">$shade</w:pPr>""")
            WordRunBackground.validateSource(paragraph, GenerationContext(), reject)
            assertEquals(color, colors.runFill(paragraph.elements().single()))
            val run = root("""<w:rPr xmlns:w="$word">$shade</w:rPr>""")
            WordRunBackground.validateSource(run, GenerationContext(), reject)
            assertEquals(color, colors.runFill(run.elements().single()))
        }
        for (shade in listOf(shading("pct99"), shading("solid"), shading("pct20", extra = "w:themeFill=\"background1\""))) {
            val paragraph = root("""<w:pPr xmlns:w="$word">$shade</w:pPr>""")
            assertThrows(NativeDocxReadException::class.java) {
                WordRunBackground.validateSource(paragraph, GenerationContext(), reject)
            }
        }
    }
}
