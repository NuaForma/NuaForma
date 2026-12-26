package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import javax.xml.namespace.QName

class WordPictureMetadataTest {

    private fun picture(locks: String = "", fill: String = "", extension: String = "") = ConversionXml(GenerationContext()).read(
        """<pic:pic xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:a14="http://schemas.microsoft.com/office/drawing/2010/main"><pic:nvPicPr><pic:cNvPicPr>$locks</pic:cNvPicPr></pic:nvPicPr><pic:blipFill><a:blip>$extension</a:blip></pic:blipFill><pic:spPr>$fill</pic:spPr></pic:pic>""".toByteArray())

    private fun normalize(locks: String = "", fill: String = "", extension: String = "") = picture(locks, fill, extension).also {
        WordPictureMetadata.normalize(it) { _, message -> throw NativeDocxReadException(message, "word/document.xml") }
    }

    private fun dpi(value: String) = """<a:extLst><a:ext uri="{28A0092B-C50C-407e-A947-70E740481C1C}"><a14:useLocalDpi val="$value"/></a:ext></a:extLst>"""

    @Test
    fun `editing locks and explicit no fill or no line have no rendering properties`() {
        for (value in listOf("1", "0", "true", "false")) {
            val root = normalize("""<a:picLocks noChangeAspect="$value" noCrop="$value"/>""",
                """<a:noFill/><a:ln w="20116800" cap="rnd" cmpd="dbl" algn="ctr"><a:noFill/></a:ln>""", dpi(value))
            assertFalse(root.descendants().any { it.name.localPart in setOf("picLocks", "noFill", "ln", "extLst") })
        }
        for (style in listOf("", """w="0" cap="flat" cmpd="sng" algn="in"""", """cap="sq" cmpd="thickThin"""",
            """cmpd="thinThick"""", """cmpd="tri""""))
            assertFalse(normalize(fill = "<a:ln $style><a:noFill/></a:ln>").descendants().any { it.name.localPart == "ln" })
    }

    @Test
    fun `local DPI metadata can omit the optional boolean value`() {
        val explicit = normalize(extension = dpi("true"))
        val implicit = normalize(extension = dpi("true").replace(" val=\"true\"", ""))
        assertEquals(explicit.descendants().map { it.name }.toList(), implicit.descendants().map { it.name }.toList())
        assertFalse(implicit.descendants().any { it.name.localPart == "extLst" })
    }

    @Test
    fun `unknown locks invalid booleans bounds and nested passive content are rejected`() {
        for (locks in listOf("""<a:picLocks noCrop="yes"/>""", """<a:picLocks noTextEdit="true"/>""",
            "<a:picLocks/><a:picLocks/>", "<a:picLocks>text</a:picLocks>", "<a:picLocks><a:noFill/></a:picLocks>"))
            assertThrows(NativeDocxReadException::class.java) { normalize(locks) }
        for (fill in listOf("<a:noFill/><a:noFill/>", """<a:noFill extra="1"/>""", "<a:noFill>text</a:noFill>",
            """<a:ln w="20116801"><a:noFill/></a:ln>""", """<a:ln w="-1"><a:noFill/></a:ln>""",
            """<a:ln cap="bad"><a:noFill/></a:ln>""", """<a:ln a:w="1"><a:noFill/></a:ln>""", """<a:ln unexpected="1"><a:noFill/></a:ln>"""))
            assertThrows(NativeDocxReadException::class.java) { normalize(fill = fill) }
        assertThrows(NativeDocxReadException::class.java) { normalize(extension = dpi("yes")) }
        assertThrows(NativeDocxReadException::class.java) { normalize(extension = dpi("1").replace("val=\"1\"", "val=\"1\" extra=\"x\"")) }
        assertThrows(NativeDocxReadException::class.java) { normalize(extension = dpi("1").replace("<a14:useLocalDpi", "<a14:unknown")) }
    }

    @Test
    fun `empty outlines on unstyled pictures have no paint while styled or attributed lines remain qualified separately`() {
        assertFalse(normalize(fill = "<a:ln/>").descendants().any { it.name.localPart == "ln" })
        assertThrows(NativeDocxReadException::class.java) { normalize(fill = "<a:ln/><a:ln/>") }
        for (outline in listOf("<a:ln w=\"0\"/>", "<a:ln>text</a:ln>", "<a:ln><a:solidFill/></a:ln>")) {
            assertTrue(normalize(fill = outline).descendants().any { it.name.localPart == "ln" })
        }
        val styled = picture(fill = "<a:ln/>")
        styled.children += XmlElement(QName(styled.name.namespaceURI, "style"))
        WordPictureMetadata.normalize(styled) { _, message -> fail(message) }
        assertTrue(styled.descendants().any { it.name.localPart == "ln" })
    }

    @Test
    fun `unknown extensions and visible line fills remain for strict source rejection`() {
        val unknown = dpi("0").replace("28A0092B", "00000000")
        val root = normalize(fill = "<a:ln><a:solidFill/></a:ln>", extension = unknown)
        assertTrue(root.descendants().any { it.name.localPart == "extLst" })
        assertTrue(root.descendants().any { it.name.localPart == "solidFill" })
        val duplicate = normalize(extension = dpi("0").replace("</a:extLst>", "<a:ext uri=\"unknown\"/></a:extLst>"))
        assertTrue(duplicate.descendants().any { it.name.localPart == "extLst" })
    }


    @Test
    fun `inactive saved colors are ignored when the picture has neither an active fill nor an active outline`() {
        val fill = """<a:ext uri="{909E8E84-426E-40DD-AFC4-6F175D3DCCD1}"><a14:hiddenFill>
            <a:solidFill><a:srgbClr val="D52C81"/></a:solidFill></a14:hiddenFill></a:ext>""".trimIndent()
        val outline = """<a:ext uri="{91240B29-F687-4F45-9708-019B960494DF}"><a14:hiddenLine w="9525">
            <a:solidFill><a:srgbClr val="000000"/></a:solidFill><a:miter lim="800000"/>
            <a:headEnd/><a:tailEnd/></a14:hiddenLine></a:ext>""".trimIndent()
        val active = """<a:solidFill><a:srgbClr val="000000"/></a:solidFill>"""
        val passive = """<a:noFill/><a:ln w="9525"><a:noFill/></a:ln>"""
        val saved = "<a:extLst>$fill$outline</a:extLst>"
        assertTrue(normalize(fill = passive + saved).descendants().none { it.name.localPart == "extLst" })
        for (unsupported in listOf(
            "<a:noFill/><a:ln>$active</a:ln>$saved",
            "$active<a:ln><a:noFill/></a:ln>$saved",
            passive + saved.replace("</a:extLst>", "<a:ext uri=\"unknown\"/></a:extLst>"),
        )) assertThrows(NativeDocxReadException::class.java) { normalize(fill = unsupported) }
    }

    @Test
    fun `validated empty picture effects have no print behavior`() {
        val saved = """<a:extLst><a:ext uri="{AF507438-7753-43E0-B8FC-AC1667EBCBE1}">
            <a14:hiddenEffects><a:effectLst/></a14:hiddenEffects></a:ext></a:extLst>""".trimIndent()
        for (markup in listOf("<a:effectLst/>", "<a:effectLst/>" + saved)) {
            assertFalse(normalize(fill = markup).descendants().any { it.name.localPart in setOf("effectLst", "extLst") })
        }
        val visible = "<a:effectLst><a:outerShdw/></a:effectLst>"
        assertTrue(normalize(fill = visible).descendants().any { it.name.localPart == "outerShdw" })
        assertThrows(NativeDocxReadException::class.java) { normalize(fill = visible + saved) }
    }

    private fun shadow(attributes: String = "") =
        """<a:extLst><a:ext uri="{53640926-AAD7-44D8-BBD7-CCE9431645EC}"><a14:shadowObscured $attributes/></a:ext></a:extLst>"""

    @Test
    fun `saved shadow occlusion flags have no paint without an actual shadow`() {
        for (flag in listOf(shadow(), shadow("val=\"1\""), shadow("val=\"false\""))) {
            assertFalse(normalize(fill = "<a:noFill/>" + flag).descendants().any { it.name.localPart == "extLst" })
        }
        for (effect in listOf("<a:effectLst><a:outerShdw/></a:effectLst>", "<a:effectDag/>")) {
            assertTrue(normalize(fill = effect + shadow()).descendants().any { it.name.localPart == "extLst" })
        }
        assertTrue(normalize(fill = shadow().replace("</a:extLst>", "<a:ext uri=\"unknown\"/></a:extLst>"))
            .descendants().any { it.name.localPart == "extLst" })
    }

    @Test
    fun `case-variant shadow flag pair is passive only without a shadow`() {
        val extension = shadow().substringAfter("<a:extLst>").substringBefore("</a:extLst>")
        val caseVariant = extension.replace("44D8", "44d8")
        val pair = "<a:extLst>$extension$caseVariant</a:extLst>"
        assertFalse(normalize(fill = pair).descendants().any { it.name.localPart == "extLst" })

        for (invalid in listOf(
            "<a:extLst>$extension$extension</a:extLst>",
            "<a:extLst>$extension$caseVariant$extension</a:extLst>",
            pair.replaceFirst("shadowObscured ", "shadowObscured val=\"0\" "),
            "<a:effectLst/>$pair",
            "<a:effectDag/>$pair",
        )) assertThrows(NativeDocxReadException::class.java) { normalize(fill = invalid) }
    }

    @Test
    fun `malformed shadow flags remain distinguishable from passive picture metadata`() {
        val flags = listOf(shadow("val=\"unchecked\""), shadow("a14:val=\"true\""),
            shadow().replace("a14:shadowObscured", "a:shadowObscured"),
            shadow().replace("53640926", "12345678"), shadow() + shadow())
        for (flag in flags) assertThrows(NativeDocxReadException::class.java) { normalize(fill = flag) }
    }

    @Test
    fun `a present empty stretch and an empty fill rectangle both cover the picture`() {
        for (metadata in listOf("<a:stretch/>", "<a:stretch><a:fillRect/></a:stretch>")) {
            val root = storyWithStretch(metadata)
            WordPictureMetadata.validateSource(root) { _, message -> fail(message) }
            val fill = root.elements().single()
            assertEquals("stretch", fill.elements().single().name.localPart)
        }
    }

    @Test
    fun `source inspection detects duplicate stretches before XML normalization`() {
        val values = listOf("", "<a:stretch/><a:stretch/>",
            "<a:stretch><a:fillRect/><a:fillRect/></a:stretch>",
            """<a:stretch><a:fillRect l="5000"/></a:stretch>""")
        for (metadata in values) assertThrows(NativeDocxReadException::class.java) {
            WordPictureMetadata.validateSource(storyWithStretch(metadata)) { _, message ->
                throw NativeDocxReadException(message, "word/document.xml")
            }
        }
    }

    private fun storyWithStretch(metadata: String) = ConversionXml(GenerationContext()).read(
        """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><pic:blipFill>$metadata</pic:blipFill></w:document>""".toByteArray())

    private fun storyBlip(name: String, attributes: String) = ConversionXml(GenerationContext()).read(
        """<w:$name xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><a:blip r:embed="image" $attributes/></w:$name>""".toByteArray())

    @Test
    fun `qualified compression states remain unchanged in each supported story root`() {
        for (name in listOf("document", "hdr", "ftr", "footnotes", "endnotes")) for (state in listOf("none", "email", "screen", "print", "hqprint")) {
            val root = storyBlip(name, "cstate=\"$state\"")
            val blip = root.elements().single()
            val original = blip.attributes.toMap()
            WordPictureMetadata.validateSource(root) { _, message -> fail(message) }
            assertEquals(original, blip.attributes)
        }
    }

    @Test
    fun `original invalid compression states unknown attributes and linked pictures are rejected before binding`() {
        for (attributes in listOf("cstate=\"unknown\"", "cstate=\"Print\"", "cstate=\"\"", "a:cstate=\"print\"",
            "extra=\"1\"", "r:link=\"external\"")) {
            val root = storyBlip("document", attributes)
            assertThrows(NativeDocxReadException::class.java) {
                WordPictureMetadata.validateSource(root) { node, message ->
                    assertEquals("blip", node.name.localPart)
                    throw NativeDocxReadException(message, "word/document.xml")
                }
            }
        }
        val theme = ConversionXml(GenerationContext()).read(
            """<a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><a:blip cstate="print"/></a:theme>""".toByteArray())
        WordPictureMetadata.validateSource(theme) { _, message -> fail(message) }
    }

    private val svgExtension = """<a:ext uri="{96DAC541-7B7A-43D3-8B79-37D633B846F1}"><s:svgBlip r:embed="vector"/></a:ext>"""

    private fun originalBlip(extension: String = svgExtension, fallback: String = """r:embed="raster"""") =
        ConversionXml(GenerationContext()).read("""
            <a:blip xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
              xmlns:s="http://schemas.microsoft.com/office/drawing/2016/SVG/main"
              xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" $fallback>
              <a:extLst>$extension</a:extLst>
            </a:blip>
            """.trimIndent().toByteArray())

    @Test
    fun `SVG reference owns its exact extension without dropping sibling metadata`() {
        val other = """<a:ext uri="unknown"/>"""
        for (sibling in listOf("", other)) {
            val source = originalBlip(svgExtension + sibling)
            val reference = requireNotNull(WordPictureMetadata.svgReference(source) { _, reason -> fail(reason) })
            assertEquals("vector", reference.relationship)
            reference.consume(source)
            assertEquals(if (sibling.isEmpty()) emptyList<String>() else listOf("unknown"),
                source.elements().flatMap { it.elements() }.map { it.attribute("", "uri") })
            assertNull(WordPictureMetadata.svgReference(source) { _, reason -> fail(reason) })
        }
    }

    @Test
    fun `malformed SVG extensions and invalid fallback ownership report precise causes`() {
        fun rejected(extension: String, reason: String, fallback: String = """r:embed="raster"""") {
            val problem = assertThrows(IllegalArgumentException::class.java) {
                WordPictureMetadata.svgReference(originalBlip(extension, fallback)) { _, message -> throw IllegalArgumentException(message) }
            }
            assertEquals(reason, problem.message)
        }
        for (invalid in listOf(svgExtension + svgExtension, "text$svgExtension", svgExtension.replace("a:ext", "a:other"),
            svgExtension.replace("{96DAC541-7B7A-43D3-8B79-37D633B846F1}", "unknown"),
            svgExtension.replace("<a:ext ", "<a:ext unexpected=\"1\" "), svgExtension.replace("<s:svgBlip", "text<s:svgBlip"))) {
            rejected(invalid, "Invalid original SVG picture extension")
        }
        for (invalid in listOf(svgExtension.replace("<s:svgBlip r:embed=\"vector\"/>", ""),
            svgExtension.replace("s:svgBlip", "a:svgBlip"), svgExtension.replace("<s:svgBlip ", "<s:svgBlip other=\"1\" "),
            svgExtension.replace("r:embed=\"vector\"/>", "r:embed=\"vector\">text</s:svgBlip>"))) {
            rejected(invalid, "Invalid original embedded SVG reference")
        }
        for (invalid in listOf(svgExtension.replace("r:embed", "r:link"), svgExtension.replace("vector", " ")))
            rejected(invalid, "An SVG picture requires an internal embedded reference")
        for (fallback in listOf("", """r:embed=" """", """r:embed="vector""""))
            rejected(svgExtension, "An SVG picture requires a distinct embedded raster fallback", fallback)
    }

    @Test
    fun `valid drawing creation identifiers and decorative metadata are removed together`() {
        val creation = """<a:ext uri="{FF2B5EF4-FFF2-40B4-BE49-F238E27FC236}">
            <a16:creationId id="{01234567-89AB-CDEF-0123-456789ABCDEF}"/></a:ext>"""
        val decorative = """<a:ext uri="{C183D7F6-B498-43B3-948B-1728B52AA6E4}">
            <adec:decorative val="1"/></a:ext>"""
        fun inline(properties: String) = ConversionXml(GenerationContext()).read("""
            <wp:inline xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
                xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                xmlns:a16="http://schemas.microsoft.com/office/drawing/2014/main"
                xmlns:adec="http://schemas.microsoft.com/office/drawing/2017/decorative">
                <wp:docPr id="4" name="proof"><a:extLst>$properties</a:extLst></wp:docPr>
            </wp:inline>""".trimIndent().toByteArray())
        fun omit(root: XmlElement) = WordPictureMetadata.normalize(root) { _, message ->
            throw NativeDocxReadException(message, "word/document.xml")
        }

        val known = inline(creation + decorative)
        omit(known)
        val props = known.elements().single()
        assertEquals("4", props.attribute("", "id"))
        assertTrue(props.elements().isEmpty())

        val unrelated = inline("""<a:ext uri="unknown"/>""")
        omit(unrelated)
        assertEquals(1, unrelated.elements().single().elements().size)
        for (invalid in listOf(creation.replace("456789ABCDEF", "invalid"), creation + creation,
            creation + """<a:ext uri="unknown"/>""", creation.replace("a16:creationId", "a:creationId"))) {
            assertThrows(NativeDocxReadException::class.java) { omit(inline(invalid)) }
        }
    }
}
