package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.*
import dev.nuaforma.docx.pdf.adapters.nativeengine.WordEditorState
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Path

class NativeIntelligenceMetadataTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun qualifiedEditorStatePreservesPrintedTextAndCleanupBytes() {
        val support = NativeWordFeatureSupport(temporary)
        val control = source(null)
        for (metadata in listOf(empty, observations)) {
            val withMetadata = source(metadata)
            for (profile in listOf("standard", "pdfa-3b")) {
                fun content(bytes: ByteArray) = Loader.loadPDF(support.generate(bytes, profile)).use { pdf ->
                    pdf.numberOfPages to PDFTextStripper().getText(pdf)
                }
                val expected = content(control)
                assertTrue(expected.second.contains("Passive package metadata"))
                assertEquals(expected, content(withMetadata))
            }
            val output = ByteArrayOutputStream()
            val report = support.provider.cleanTemplate(withMetadata.inputStream(), output,
                GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT)))
            assertTrue(report.changes.isEmpty())
            val contents = PdfFixture.unzip(withMetadata)
            val cleaned = PdfFixture.unzip(output.toByteArray())
            assertEquals(contents.keys, cleaned.keys)
            contents.forEach { (name, bytes) -> assertArrayEquals(bytes, cleaned[name], name) }
        }
    }

    @Test
    fun nestedAndForeignEditorContentRejectsAndCanBeCleaned() {
        val support = NativeWordFeatureSupport(temporary)
        val nested = empty.replace("<ai:onDemandWorkflows/>", "<ai:onDemandWorkflows><ai:onDemandWorkflow/></ai:onDemandWorkflows>")
        val foreign = empty.replace("<ai:observations/>", "<observations/>")
        for (xml in listOf(nested, foreign, observations.replace("Rejected", "Apply"),
            observations.replace("_Int_example", "ordinaryBookmark"),
            observations.replace("74B372B9-2EFF-4315-9A3F-32BA87CA82B1", "unrecognized"))) {
            val output = ByteArrayOutputStream()
            val error = assertThrows(GenerationException::class.java) { support.generate(source(xml), "standard", output) }
            assertEquals(0, output.size())
            val diagnostic = error.diagnostics.single()
            assertEquals("word/intelligence2.xml", diagnostic.part)
            assertTrue(diagnostic.sourceContext?.explanation.orEmpty().contains("intelligence metadata"))
        }
        val cleaned = ByteArrayOutputStream()
        val report = support.provider.cleanTemplate(source(nested).inputStream(), cleaned,
            GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT)))
        assertTrue(report.changes.any { it.part == "word/intelligence2.xml" && it.action == TemplateCleanupAction.REMOVE_PART })
        assertFalse(PdfFixture.unzip(cleaned.toByteArray()).containsKey("word/intelligence2.xml"))
        assertTrue(support.generate(cleaned.toByteArray(), "standard").isNotEmpty())
    }

    @Test
    fun `saved review decisions validate attributes containers and state values`() {
        val context = GenerationContext()
        val xml = ConversionXml(context)
        fun validate(source: String) = WordEditorState.validate(xml.read(source.toByteArray()), context) { node, detail ->
            error("${node.name.localPart}: $detail")
        }
        val invalidation = """ai:invalidationBookmarkName="""""
        validate(observations.replace("Rejected", "Reviewed").replace(invalidation, """ai:invalidationBookmarkName="_Int_other""""))
        val cases = listOf(
            Triple("<ai:intelligence ", """<ai:intelligence unexpected="1" """, "intelligence"),
            Triple("<ai:observations>", """<ai:observations unexpected="1">""", "observations"),
            Triple("<ai:observations>", "<ai:observations>unexpected", "observations"),
            Triple("<ai:onDemandWorkflows/>", "<ai:observations/>", "observations"),
            Triple("<ai:bookmark ", """<ai:bookmark unexpected="1" """, "bookmark"),
            Triple(invalidation, """ai:invalidationBookmarkName="invalid"""", "bookmark"),
            Triple("ZXhhbXBsZQ", "!", "bookmark"),
            Triple("style1", "invalid style", "bookmark"),
            Triple("<ai:state ", """<ai:state unexpected="1" """, "bookmark"),
            Triple("""ai:type="style"""", """ai:type="other"""", "bookmark"),
            Triple("""ai:value="Rejected"/>""", """ai:value="Rejected">unexpected</ai:state>""", "bookmark"),
            Triple("<ai:extLst>", """<ai:extLst unexpected="1">""", "intelligenceSettings"),
            Triple("<ext:ext ", """<ext:ext unexpected="1" """, "intelligenceSettings"),
            Triple("<ai:goals ", """<ai:goals unexpected="1" """, "intelligenceSettings"),
            Triple("""ai:version="1"""", """ai:version="2"""", "intelligenceSettings"),
            Triple("""ai:formality="1"""", """ai:formality="2"""", "intelligenceSettings"),
        )
        for ((before, after, element) in cases) {
            val changed = observations.replace(before, after)
            assertNotEquals(observations, changed, before)
            val failure = assertThrows(IllegalStateException::class.java) { validate(changed) }
            assertTrue(failure.message.orEmpty().startsWith("$element:"), failure.message)
        }
    }

    private fun source(metadata: String?): ByteArray {
        val parts = PdfFixture.parts()
        parts["word/document.xml"] = parts.getValue("word/document.xml").decodeToString()
            .replace("Hello {name}", "Passive package metadata").toByteArray()
        parts["word/styles.xml"] = parts.getValue("word/styles.xml").decodeToString()
            .replace("DejaVu Sans", "Liberation Sans").toByteArray()
        if (metadata != null) {
            val entry = """<Override PartName="/word/intelligence2.xml" ContentType="application/vnd.ms-office.intelligence2+xml"/>"""
            val relationship = """<Relationship Id="intelligenceFixture" Type="http://schemas.microsoft.com/office/2020/10/relationships/intelligence" Target="intelligence2.xml"/>"""
            val types = "[Content_Types].xml"
            parts[types] = parts.getValue(types).decodeToString().replace("</Types>", entry + "</Types>").toByteArray()
            val rels = "word/_rels/document.xml.rels"
            parts[rels] = parts.getValue(rels).decodeToString().replace("</Relationships>", relationship + "</Relationships>").toByteArray()
            parts["word/intelligence2.xml"] = metadata.toByteArray()
        }
        return PdfFixture.zip(parts)
    }

    private val empty = """<ai:intelligence xmlns:ai="http://schemas.microsoft.com/office/intelligence/2020/intelligence">""" +
        "<ai:observations/><ai:intelligenceSettings/><ai:onDemandWorkflows/></ai:intelligence>"

    private val observations = """
        <ai:intelligence xmlns:ai="http://schemas.microsoft.com/office/intelligence/2020/intelligence"
          xmlns:ext="http://schemas.microsoft.com/office/2019/extlst">
          <ai:observations>
            <ai:bookmark ai:bookmarkName="_Int_example" ai:invalidationBookmarkName="" ai:hashCode="ZXhhbXBsZQ" ai:id="style1">
              <ai:state ai:type="style" ai:value="Rejected"/>
            </ai:bookmark>
          </ai:observations>
          <ai:intelligenceSettings><ai:extLst><ext:ext uri="74B372B9-2EFF-4315-9A3F-32BA87CA82B1">
            <ai:goals ai:version="1" ai:formality="1"/>
          </ext:ext></ai:extLst></ai:intelligenceSettings>
          <ai:onDemandWorkflows/>
        </ai:intelligence>
    """.trimIndent()
}
