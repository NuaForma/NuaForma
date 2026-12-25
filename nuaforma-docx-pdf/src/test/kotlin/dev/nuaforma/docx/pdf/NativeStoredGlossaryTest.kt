package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.CleanupPackage
import dev.nuaforma.docx.pdf.adapters.nativeengine.WordGlossaryPlaceholders
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class NativeStoredGlossaryTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `only the cached Word form prompt is printed with its existing runs`() {
        val input = template()
        val support = NativeWordFeatureSupport(temporary)
        Loader.loadPDF(support.generate(input, "standard")).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            assertEquals("BEFORE Choose an appointment AFTER", PDFTextStripper().getText(pdf).trim())
        }
    }

    @Test
    fun `mismatched linked and bound prompts cannot be rendered from cached text`() {
        val support = NativeWordFeatureSupport(temporary)
        val cases = listOf(template(visible = "Different prompt") to "word/glossary/document.xml",
            template(bound = true) to "word/glossary/document.xml",
            template(external = true) to "word/glossary/_rels/document.xml.rels")
        for ((input, part) in cases) {
            val target = ByteArrayOutputStream()
            val error = assertThrows(GenerationException::class.java) { support.generate(input, "standard", target) }
            assertEquals(0, target.size())
            assertEquals(part, error.diagnostics.single().part)
        }
    }

    @Test
    fun `invalid package relationships and catalog entries leave all saved prompts untouched`() {
        val types = "[Content_Types].xml"
        val storyLinks = "word/_rels/document.xml.rels"
        val catalogLinks = "${prefix}_rels/document.xml.rels"
        val catalog = "${prefix}document.xml"
        val overrides = """PartName="/${prefix}document.xml""""
        val id = """Id="rIdGlossary""""
        val cases = listOf(
            change(types, overrides, """PartName="/${prefix}style.xml""""),
            change(types, "</Types>", """<Override $overrides ContentType="application/xml"/></Types>"""),
            change(types, "document.glossary+xml", "document+xml"),
            change(types, overrides, """unexpected="1" $overrides"""),
            change(storyLinks, id, """Id="   """"),
            change(storyLinks, id, """Id="rIdGlossary" TargetMode="External""""),
            change(storyLinks, id, """foreign="yes" $id"""),
            change(storyLinks, "</Relationships>", """<Relationship $id Type="urn:test:other" Target="other.xml"/></Relationships>"""),
            change(storyLinks, "</Relationships>", """<Relationship Id="alias" Type="urn:test:other" Target="./glossary/document.xml"/></Relationships>"""),
            change(catalogLinks, """Id="rId2"""", """Id="rId1""""),
            change(catalogLinks, """Target="styles.xml"""", """Target="./styles.xml""""),
            change(catalogLinks, "<Relationships ", "<Relationships unexpected=\"1\" "),
            change(catalogLinks, "</Relationships>", "Unexpected</Relationships>"),
            change("${prefix}settings.xml", "<w:settings", "<w:unknown"),
            change("${prefix}settings.xml", "/>", "><w:attachedTemplate/></w:settings>"),
            change("${prefix}styles.xml", "/>", """><w:style xmlns:r="$office" r:id="test"/></w:styles>"""),
            change(catalog, "glossaryDocument", "unexpected"),
            change(catalog, "<w:docParts>", "<w:docParts><w:unexpected/>"),
            change(catalog, """<w:docPart>""", """<w:docPart unexpected="1">"""),
            change(catalog, """w:val="SamplePrompt"""", """w:val=" """"),
            change(catalog, """w:val="SamplePrompt"""", """w:val="${"x".repeat(1025)}""""),
            change(catalog, "<w:docPartBody>", "<w:docPartBody><w:tbl/>"),
            change(catalog, "<w:docPartBody>", "<w:docPartBody>Unexpected"),
            change(catalog, "<w:r>", "<w:r><w:fldChar/>"),
            change(catalog, "<w:r>", """<w:r><other:marker xmlns:other="urn:test"/>"""),
            change(catalog, "<w:r>", """<w:r xmlns:r="$office" r:id="test">"""),
            change(catalog, "</w:docParts>", """<w:docPart><w:docPartPr><w:name w:val="SamplePrompt"/></w:docPartPr><w:docPartBody><w:p/></w:docPartBody></w:docPart></w:docParts>"""),
        )
        for (mutate in cases + listOf<(MutableMap<String, ByteArray>) -> Unit>({ it.remove("${prefix}settings.xml") }, { it.remove(storyLinks) })) {
            val archive = archive(mutate)
            assertFalse(WordGlossaryPlaceholders.normalize(archive, GenerationContext()))
            assertTrue(archive.changes.isEmpty())
            assertTrue(archive.parts.containsKey(catalog))
        }
    }

    @Test
    fun `glossary replacement requires valid passive controls and an exact visible cache`() {
        val story = "word/document.xml"
        val name = """<w:docPart w:val="SamplePrompt"/>"""
        val date = Regex("<w:date>.*?</w:date>")
        val controls = listOf(
            "<w:sdt>" to "<w:sdt unexpected=\"1\">",
            "<w:sdtPr>" to "<w:sdtPr>Unexpected",
            "<w:placeholder>" to "<w:placeholder><w:unknown/>",
            """<w:id w:val="42"/>""" to "",
            """w:val="42"""" to """w:val="unassigned"""",
            name to "",
            name to name.replace("SamplePrompt", "MissingPrompt"),
            "<w:showingPlcHdr/>" to "",
        )
        val cases = controls.map { (before, after) -> change(story, before, after) } + listOf(
            change(story, "<w:showingPlcHdr/>", """<w:showingPlcHdr w:val="false"/>"""),
            change(story, "<w:showingPlcHdr/>", """<w:showingPlcHdr unexpected="true"/>"""),
            change(story, "<w:showingPlcHdr/>", "<w:showingPlcHdr>Text</w:showingPlcHdr>"),
            change(story, "<w:sdtEndPr/>", "<w:sdtEndPr><w:rPr><w:object/></w:rPr></w:sdtEndPr>"),
            change(story, "<w:sdtEndPr/>", """<w:sdtEndPr unexpected="1"/>"""),
            change(story, "<w:date>", "<w:date><w:dateFormat w:val=\"yyyy\"/>"),
            change(story, "<w:date>", "<w:date><w:unknown/>"),
            change(story, "<w:date>", "<w:date>Unexpected"),
            change(story, "<w:date>", """<w:date unexpected="1">"""),
            change(story, "<w:date>", "<w:text/><w:date>"),
            change(story, "<w:sdtContent>", """<w:sdtContent unexpected="1">"""),
            change(story, "<w:sdtContent>", "<w:sdtContent>Unexpected"),
            change(story, "<w:sdtContent>", "<w:sdtContent><w:p/>"),
            change(story, "</w:sdtContent>", "<w:r><w:fldChar/></w:r></w:sdtContent>"),
            change(story, "</w:sdtContent>", """<w:r xmlns:r="$office" r:id="associated"/></w:sdtContent>"""),
            change(story, "<w:body>", """<w:body xmlns:r="$office" r:id="rIdGlossary">"""),
            change(story, "<w:p>", "<w:unknown>").let { edit ->
                { parts: MutableMap<String, ByteArray> -> edit(parts); change(story, "</w:p>", "</w:unknown>")(parts) }
            },
        )
        for (mutate in cases) {
            val archive = archive(mutate)
            assertFalse(WordGlossaryPlaceholders.normalize(archive, GenerationContext()))
            assertTrue(archive.changes.isEmpty())
        }
        val prompt = archive { parts ->
            val original = parts.getValue(story).decodeToString()
            parts[story] = original.replace(date, """<w:text w:multiLine="off"/>""").toByteArray()
        }
        assertTrue(WordGlossaryPlaceholders.normalize(prompt, GenerationContext()))
        assertTrue(prompt.root(story)!!.descendants().none { it.name.localPart == "sdt" })
        assertFalse(prompt.parts.containsKey("${prefix}document.xml"))
    }

    @Test
    fun `an unreferenced isolated catalog never contributes its building blocks to the PDF`() {
        val story = "word/document.xml"
        val input = archive { parts ->
            val original = parts.getValue(story).decodeToString()
            parts[story] = original.replace(Regex("<w:sdt>.*?</w:sdt>", RegexOption.DOT_MATCHES_ALL),
                "<w:r><w:t>Actual document text</w:t></w:r>").toByteArray()
        }
        val original = input.bytes()
        val support = NativeWordFeatureSupport(temporary)
        Loader.loadPDF(support.generate(original, "standard")).use { pdf ->
            assertEquals("BEFORE Actual document text AFTER", PDFTextStripper().getText(pdf).trim())
        }
        assertTrue(PdfFixture.unzip(original).containsKey("${prefix}document.xml"))
    }

    @Test
    fun `ordinary table text and matching prompts retain their runs with Word editing decorations`() {
        val story = "word/document.xml"
        val placeholder = """<w:placeholder><w:docPart w:val="SamplePrompt"/></w:placeholder>"""
        val paragraph = """<w:p><w:r><w:t>Filled in</w:t></w:r></w:p>"""
        val tableControl = """<w:sdt><w:sdtPr><w:id w:val="51"/>$placeholder</w:sdtPr>
            <w:sdtContent>$paragraph</w:sdtContent></w:sdt>"""
        val controlDecoration = """<w:alias w:val="Form prompt"/><w:tag w:val="Label"/><w:temporary/>
            <w15:appearance xmlns:w15="http://schemas.microsoft.com/office/word/2012/wordml" w15:val="hidden"/>"""
        val saved = archive { parts ->
            val source = parts.getValue(story).decodeToString()
            parts[story] = source.replace("<w:showingPlcHdr/>", "<w:showingPlcHdr/>$controlDecoration")
                .replace("<w:sectPr>", "<w:tbl><w:tr><w:tc>$tableControl</w:tc></w:tr></w:tbl><w:sectPr>").toByteArray()
        }
        assertTrue(WordGlossaryPlaceholders.normalize(saved, GenerationContext()))
        val root = saved.root(story)!!
        assertFalse(root.descendants().any { it.name.localPart == "sdt" })
        val cell = root.descendants().single { it.name.localPart == "tc" }
        assertEquals("p", cell.elements().single().name.localPart)
        assertTrue(cell.descendants().any { it.name.localPart == "t" })
        assertFalse(saved.parts.containsKey("${prefix}document.xml"))

        val malformed = archive(change(story, "<w:showingPlcHdr/>",
            """<w:showingPlcHdr/><w15:appearance xmlns:w15="http://schemas.microsoft.com/office/word/2012/wordml" w15:val="unknown"/>"""))
        assertFalse(WordGlossaryPlaceholders.normalize(malformed, GenerationContext()))
    }

    private fun archive(mutate: (MutableMap<String, ByteArray>) -> Unit): CleanupPackage {
        val parts = PdfFixture.unzip(template()).toMutableMap()
        mutate(parts)
        return CleanupPackage(PdfFixture.zip(parts), GenerationContext())
    }

    private fun change(part: String, before: String, after: String): (MutableMap<String, ByteArray>) -> Unit = { parts ->
        val original = parts.getValue(part).decodeToString()
        val changed = original.replace(before, after)
        assertNotEquals(original, changed, "$part did not contain $before")
        parts[part] = changed.toByteArray()
    }

    private fun template(visible: String = "Choose an appointment", bound: Boolean = false, external: Boolean = false): ByteArray {
        val parts = PdfFixture.parts()
        val body = "word/document.xml"
        val source = parts.getValue(body).decodeToString()
        val binding = if (bound) """<w:dataBinding w:xpath="/root/value"/>""" else ""
        val control = """<w:sdt><w:sdtPr><w:id w:val="42"/><w:placeholder><w:docPart w:val="SamplePrompt"/></w:placeholder>
            <w:showingPlcHdr/><w:date><w:dateFormat w:val="dd MMMM yyyy"/><w:lid w:val="en-US"/></w:date>$binding
            </w:sdtPr><w:sdtEndPr/><w:sdtContent><w:r><w:rPr><w:i/></w:rPr><w:t>$visible</w:t></w:r></w:sdtContent></w:sdt>"""
        val paragraph = """<w:p><w:r><w:t xml:space="preserve">BEFORE </w:t></w:r>$control
            <w:r><w:t xml:space="preserve"> AFTER</w:t></w:r></w:p>"""
        parts[body] = source.replace(Regex("<w:p>.*?</w:p>", RegexOption.DOT_MATCHES_ALL), paragraph).toByteArray()
        val styles = "word/styles.xml"
        parts[styles] = parts.getValue(styles).decodeToString().replace("DejaVu Sans", "Liberation Sans").toByteArray()

        val auxiliary = linkedMapOf("settings" to "settings", "styles" to "styles", "webSettings" to "webSettings", "fontTable" to "fonts")
        for ((kind, tag) in auxiliary) parts["$prefix$kind.xml"] = """<w:$tag xmlns:w="$word"/>""".toByteArray()
        parts["${prefix}document.xml"] = """<w:glossaryDocument xmlns:w="$word"><w:docParts>
            <w:docPart><w:docPartPr><w:name w:val="SamplePrompt"/></w:docPartPr><w:docPartBody>
            <w:p><w:r><w:t>Choose an appointment</w:t></w:r></w:p></w:docPartBody></w:docPart>
            </w:docParts></w:glossaryDocument>""".toByteArray()
        val links = auxiliary.keys.withIndex().joinToString("") { (index, kind) ->
            val target = if (external && kind == "settings") """Target="urn:local-test:no-resource" TargetMode="External""""
                else """Target="$kind.xml""""
            """<Relationship Id="rId${index + 1}" Type="$office/$kind" $target/>"""
        }
        parts["${prefix}_rels/document.xml.rels"] = """<Relationships xmlns="$relationships">$links</Relationships>""".toByteArray()
        val docRelationships = "word/_rels/document.xml.rels"
        val mainLink = """<Relationship Id="rIdGlossary" Type="$office/glossaryDocument" Target="glossary/document.xml"/>"""
        parts[docRelationships] = parts.getValue(docRelationships).decodeToString()
            .replace("</Relationships>", "$mainLink</Relationships>").toByteArray()
        val types = "[Content_Types].xml"
        val declared = auxiliary.keys.joinToString("") { kind -> contentType("$kind.xml", kind) } +
            contentType("document.xml", "document.glossary")
        parts[types] = parts.getValue(types).decodeToString().replace("</Types>", "$declared</Types>").toByteArray()
        return PdfFixture.zip(parts)
    }

    private fun contentType(file: String, kind: String) =
        """<Override PartName="/$prefix$file" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.$kind+xml"/>"""

    private companion object {
        const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        const val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        const val relationships = "http://schemas.openxmlformats.org/package/2006/relationships"
        const val prefix = "word/glossary/"
    }
}
