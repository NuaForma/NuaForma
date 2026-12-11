package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordInactiveRunPropertiesTest {
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val xml = ConversionXml(GenerationContext())

    private fun root(content: String) = xml.read("""<w:rPr xmlns:w="$word" xmlns:x="urn:other">$content</w:rPr>""".toByteArray())

    private fun reject(node: XmlElement, message: String): Nothing = throw NativeDocxReadException(message, "word/styles.xml")

    @Test
    fun `horizontal scale retains bounded percentage values independently of inactive toggles`() {
        for (value in listOf(1, 50, 80, 100, 125, 600)) {
            val input = root("""<w:w w:val="$value"/>""")
            WordInactiveRunProperties.validateSource(input, ::reject)
            assertEquals(value / 100f, WordInactiveRunProperties.horizontalScale(input.elements().single(), ::reject))
        }
        for (value in listOf("0", "601", "100000", "NaN"))
            assertThrows(NativeDocxReadException::class.java) { WordInactiveRunProperties.validateSource(root("""<w:w w:val="$value"/>"""), ::reject) }
    }

    @Test
    fun `inactive toggles and normal scale remain explicit while on off aliases normalize before binding`() {
        for (value in listOf("0", "false", "off")) {
            val input = root("""<w:dstrike w:val="$value"/><w:w w:val="100"/>""")
            WordInactiveRunProperties.validateSource(input, ::reject)
            input.elements().forEach { WordInactiveRunProperties.requireInactive(it, ::reject) }
            assertEquals(value == "off", WordInactiveRunProperties.normalizeSource(input, ::reject))
            assertFalse(WordInactiveRunProperties.normalizeSource(input, ::reject))
            input.elements().forEach { WordInactiveRunProperties.requireInactive(it, ::reject) }
        }
        val active = root("""<w:dstrike w:val="on"/><w:w w:val="105"/>""")
        WordInactiveRunProperties.validateSource(active, ::reject)
        assertTrue(WordInactiveRunProperties.normalizeSource(active, ::reject))
        for (node in active.elements()) assertThrows(NativeDocxReadException::class.java) { WordInactiveRunProperties.requireInactive(node, ::reject) }
    }

    @Test
    fun `zero positioning does not affect numbering text but other shifts are preserved`() {
        for (value in listOf("0", "+000", "-0")) {
            val properties = """<w:position w:val="$value"/><w:w w:val="100"/>"""
            val input = xml.read("""
                <w:numbering xmlns:w="$word"><w:abstractNum><w:lvl><w:rPr>$properties</w:rPr></w:lvl></w:abstractNum></w:numbering>
            """.trimIndent().toByteArray())
            assertTrue(WordInactiveRunProperties.normalizeSource(input, ::reject))
            val run = input.descendants().single { it.name.localPart == "rPr" }
            assertEquals(listOf("w"), run.elements().map { it.name.localPart })

            val reset = root(properties)
            assertFalse(WordInactiveRunProperties.normalizeSource(reset, ::reject))
            assertEquals(0f, WordInactiveRunProperties.baselinePosition(reset.elements().first(), ::reject))
        }
        val none = root("""<w:em w:val="none"/>""")
        assertTrue(WordInactiveRunProperties.normalizeSource(none, ::reject))
        assertTrue(none.elements().isEmpty())
        val visible = root("""<w:em w:val="dot"/>""")
        assertFalse(WordInactiveRunProperties.normalizeSource(visible, ::reject))
        assertEquals("dot", visible.elements().single().attribute(word, "val"))
        val active = root("""<w:position w:val="-2"/>""")
        assertFalse(WordInactiveRunProperties.normalizeSource(active, ::reject))
        assertEquals("-2", active.elements().single().attribute(word, "val"))
        assertThrows(NativeDocxReadException::class.java) { WordInactiveRunProperties.normalizeSource(root("<w:position/>"), ::reject) }
    }

    @Test
    fun `coincident black numbering shadows preserve only the visible black label ink`() {
        val word14 = "http://schemas.microsoft.com/office/word/2010/wordml"
        val ink = """<w:color w:val="000000"/>"""
        val shadow = """<e:shadow e:blurRad="0" e:dist="0" e:dir="0" e:sx="0" e:sy="0" e:kx="0" e:ky="0" e:algn="none"><e:srgbClr e:val="000000"/></e:shadow>"""
        fun numbering(contents: String) = xml.read(
            """<w:numbering xmlns:w="$word" xmlns:e="$word14"><w:abstractNum><w:lvl><w:rPr>$contents</w:rPr></w:lvl></w:abstractNum></w:numbering>""".toByteArray())
        val accepted = numbering(ink + shadow)
        assertTrue(WordInactiveRunProperties.normalizeSource(accepted, ::reject))
        assertFalse(WordInactiveRunProperties.normalizeSource(accepted, ::reject))
        assertEquals(listOf("color"), accepted.descendants().first { it.name.localPart == "rPr" }.elements().map { it.name.localPart })
        val rejected = listOf(ink + shadow.replace("e:dist=\"0\"", "e:dist=\"1\""),
            ink + shadow.replace("000000", "FF0000"), ink.replace("000000", "FF0000") + shadow,
            shadow, ink + shadow + shadow, ink + shadow.replace("e:ky=", "ky="),
            ink + shadow.replace("<e:srgbClr e:val=\"000000\"/>", """<e:srgbClr e:val="000000"><e:alpha e:val="99999"/></e:srgbClr>"""))
        for (source in rejected) assertFalse(WordInactiveRunProperties.normalizeSource(numbering(source), ::reject), source)
    }

    @Test
    fun `saved black numbering paint normalizes only with the matching coincident shadow`() {
        val word14 = "http://schemas.microsoft.com/office/word/2010/wordml"
        val shadow = """<e:shadow e:blurRad="0" e:dist="0" e:dir="0" e:sx="0" e:sy="0"
            e:kx="0" e:ky="0" e:algn="none"><e:srgbClr e:val="000000"/></e:shadow>"""
        val outline = """<e:textOutline e:w="0" e:cap="rnd" e:cmpd="sng" e:algn="ctr">
            <e:noFill/><e:prstDash e:val="solid"/><e:bevel/></e:textOutline>"""
        val fill = """<e:textFill><e:solidFill><e:srgbClr e:val="000000"/></e:solidFill></e:textFill>"""

        fun numbering(contents: String) = xml.read("""
            <w:numbering xmlns:w="$word" xmlns:e="$word14"><w:abstractNum><w:lvl><w:rPr>$contents</w:rPr></w:lvl>
            </w:abstractNum></w:numbering>
        """.trimIndent().toByteArray())

        val input = numbering(shadow + outline + fill)
        assertTrue(WordInactiveRunProperties.normalizeSource(input, ::reject))
        val properties = input.descendants().single { it.name.localPart == "rPr" }
        val color = properties.elements().single()
        assertEquals("color", color.name.localPart)
        assertEquals("000000", color.attribute(word, "val"))
        assertFalse(WordInactiveRunProperties.normalizeSource(input, ::reject))
        assertThrows(NativeDocxReadException::class.java) {
            WordInactiveRunProperties.normalizeSource(numbering(shadow + outline + fill + fill), ::reject)
        }

        for (source in listOf(
            shadow.replace("e:dist=\"0\"", "e:dist=\"1\"") + outline + fill,
            shadow + outline.replace("e:w=\"0\"", "e:w=\"12700\"") + fill,
            shadow + outline + fill.replace("000000", "AA0000"),
            shadow + outline + fill + """<w:color w:val="AA0000"/>""",
        )) {
            assertFalse(WordInactiveRunProperties.normalizeSource(numbering(source), ::reject))
        }
    }
    @Test
    fun `original invalid namespaces duplicate attributes values and nested content reject`() {
        for (content in listOf("""<w:dstrike w:val="unknown"/>""", """<w:dstrike val="0"/>""",
            """<w:dstrike w:val="0" extra="1"/>""", """<x:dstrike w:val="0"/>""",
            """<w:dstrike w:val="0">text</w:dstrike>""", """<w:dstrike w:val="0"><w:b/></w:dstrike>""",
            """<w:dstrike w:val="0"/><w:dstrike w:val="0"/>""", "<w:w/>", """<w:w w:val="100.0"/>""",
            """<w:w w:val="-100"/>""", """<w:w w:val="1000000"/>""", """<w:w w:val="100"/><w:w w:val="100"/>""",
            "<w:em/>", """<w:em w:val="invalid"/>""", """<w:em w:val="none"><w:b/></w:em>""",
            """<w:em w:val="none"/><w:em w:val="none"/>""")) {
            assertThrows(NativeDocxReadException::class.java) { WordInactiveRunProperties.validateSource(root(content), ::reject) }
        }
    }

    @Test
    fun `invisible run borders preserve equivalent spellings and reject paint or invalid bounds`() {
        fun border(value: String) = WordInactiveRunProperties.runBorder(root(value).elements().single(), false, ::reject)
        border("""<w:bdr w:val="none"/>""")
        border("""<w:bdr w:val="nil" w:sz="96" w:space="31" w:color="auto" w:frame="0" w:shadow="true"/>""")
        border("""<w:bdr w:val="nil" w:sz="0" w:space="0" w:color="aBcD3F" w:frame="false" w:shadow="1"/>""")
        for ((element, reason) in listOf(
            "<x:bdr/>" to "Unsupported run border properties",
            """<w:bdr w:val="none" x:sz="1"/>""" to "Unsupported run border properties",
            """<w:bdr w:val="none" w:other="1"/>""" to "Unsupported run border properties",
            """<w:bdr w:val="none"><w:b/></w:bdr>""" to "Unsupported run border properties",
            """<w:bdr w:val="none">text</w:bdr>""" to "Unsupported run border properties",
            """<w:bdr w:val="single"/>""" to "Visible run borders require a single rule on ordinary body text",
            "<w:bdr/>" to "Visible run borders require a single rule on ordinary body text",
        )) assertEquals(reason, assertThrows(IllegalArgumentException::class.java) { border(element) }.message)
        for (attribute in listOf("sz=\"97\"", "sz=\"-1\"", "sz=\"bad\"", "space=\"32\"", "space=\"-1\"",
            "space=\"bad\"", "color=\"zzz\"", "frame=\"on\"", "shadow=\"off\"")) {
            assertEquals("Invalid run border attributes", assertThrows(IllegalArgumentException::class.java) {
                border("""<w:bdr w:val="none" w:$attribute/>""")
            }.message)
        }
    }

    @Test
    fun `direct run rules retain width color and gap under the qualified profile`() {
        fun border(value: String) = WordInactiveRunProperties.runBorder(root(value).elements().single(), true, ::reject)
        val rule = """<w:bdr w:val="single" w:sz="4" w:color="224488" w:space="1"/>"""
        val result = requireNotNull(border(rule))
        assertEquals(.5f, result.stroke.width)
        assertEquals(dev.nuaforma.pdf.PdfColor(34, 68, 136), result.stroke.color)
        assertEquals(1f, result.gap)
        assertEquals(null, border(rule.replace("single", "nil")))
        for (invalid in listOf(rule.replace("single", "double"), rule.replace("sz=\"4\"", "sz=\"49\""),
            rule.replace("/>", """ w:shadow="1"/>"""))) {
            assertThrows(IllegalArgumentException::class.java) { border(invalid) }
        }
    }

    @Test
    fun `an explicit numbering effect of none is inert and malformed or active effects still fail`() {
        fun numbering(contents: String) = xml.read("""
            <w:numbering xmlns:w="$word" xmlns:x="urn:other"><w:abstractNum><w:lvl><w:rPr>$contents</w:rPr></w:lvl></w:abstractNum></w:numbering>
        """.trimIndent().toByteArray())
        val none = """<w:effect w:val="none"/>"""
        val input = numbering(none)
        assertTrue(WordInactiveRunProperties.normalizeSource(input, ::reject))
        assertFalse(WordInactiveRunProperties.normalizeSource(input, ::reject))
        assertTrue(input.descendants().none { it.name.localPart == "effect" })

        for (invalid in listOf(none + none, "<w:effect/>", none.replace("w:effect", "x:effect"),
            none.replace("/>", " unrelated=\"1\"/>"), none.replace("/>", ">text</w:effect>"),
            none.replace("none", "shimmer"))) {
            assertThrows(NativeDocxReadException::class.java) {
                WordInactiveRunProperties.normalizeSource(numbering(invalid), ::reject)
            }
        }
    }


    @Test
    fun `saved numbering display defaults retain visible effects and malformed duplicates for rejection`() {
        val word14 = "http://schemas.microsoft.com/office/word/2010/wordml"
        val glow = """<x:glow x:rad="0"><x:srgbClr x:val="000000"/></x:glow>"""
        val reflection = """<x:reflection x:blurRad="0" x:stA="0" x:stPos="0" x:endA="0" x:endPos="0"
            x:dist="0" x:dir="0" x:fadeDir="0" x:sx="0" x:sy="0" x:kx="0" x:ky="0" x:algn="none"/>"""
        val scene = """<x:scene3d><x:camera x:prst="orthographicFront"/><x:lightRig x:rig="threePt" x:dir="t">
            <x:rot x:lat="0" x:lon="0" x:rev="0"/></x:lightRig></x:scene3d>"""
        val material = """<x:props3d x:extrusionH="0" x:contourW="0" x:prstMaterial="none"/>"""
        val type = """<x:numForm x:val="default"/><x:numSpacing x:val="default"/><x:stylisticSets/><x:cntxtAlts x:val="0"/>"""
        val exposed = """<w:specVanish w:val="0"/>"""
        fun numbering(content: String) = xml.read("""
            <w:numbering xmlns:w="$word" xmlns:x="$word14"><w:abstractNum><w:lvl><w:rPr>
            $content</w:rPr></w:lvl></w:abstractNum></w:numbering>
        """.trimIndent().toByteArray())
        fun remaining(input: XmlElement) = input.descendants().single { it.name.localPart == "rPr" }.elements().map { it.name.localPart }

        val input = numbering(glow + reflection + material + type + exposed)
        assertTrue(WordInactiveRunProperties.normalizeSource(input, ::reject))
        assertTrue(remaining(input).isEmpty())

        val active = numbering(glow.replace("rad=\"0\"", "rad=\"50000\"") +
            reflection.replace("stA=\"0\"", "stA=\"40000\"") + scene +
            material.replace("extrusionH=\"0\"", "extrusionH=\"100\"") + type + exposed)
        assertTrue(WordInactiveRunProperties.normalizeSource(active, ::reject))
        assertEquals(listOf("glow", "reflection", "scene3d", "props3d"), remaining(active))
        val flatScene = numbering(scene + material)
        assertTrue(WordInactiveRunProperties.normalizeSource(flatScene, ::reject))
        assertTrue(remaining(flatScene).isEmpty())
        for (visibleScene in listOf(scene, scene.replace("orthographicFront", "perspectiveFront") + material,
            scene.replace("rev=\"0\"", "rev=\"60000\"") + material, scene + material.replace("none", "metal"))) {
            val inputWithEffect = numbering(visibleScene)
            assertFalse(WordInactiveRunProperties.normalizeSource(inputWithEffect, ::reject))
            assertTrue("scene3d" in remaining(inputWithEffect))
        }
        val outlineWithoutScene = numbering(material.replace("contourW=\"0\"", "contourW=\"25400\""))
        assertFalse(WordInactiveRunProperties.normalizeSource(outlineWithoutScene, ::reject))
        assertEquals(listOf("props3d"), remaining(outlineWithoutScene))
        assertThrows(NativeDocxReadException::class.java) {
            WordInactiveRunProperties.normalizeSource(numbering(glow + glow), ::reject)
        }
    }

}
