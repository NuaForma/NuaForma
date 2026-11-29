package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationException
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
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
