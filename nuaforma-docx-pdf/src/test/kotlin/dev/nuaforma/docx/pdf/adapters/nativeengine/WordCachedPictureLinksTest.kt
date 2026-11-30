package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WordCachedPictureLinksTest {
    private val context = GenerationContext()
    private val xml = ConversionXml(context)
    private val rels = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private val imagePart = "word/media/chart.png"

    @Test
    fun `a single email content ID is detached while the embedded bitmap and picture metadata remain`() {
        val document = xml.read(document().toByteArray())
        val graph = xml.read(relationships().toByteArray())

        assertTrue(WordCachedPictureLinks.normalize(document, graph, setOf(imagePart), context))

        val blip = document.descendants().single { it.name.localPart == "blip" }
        assertEquals("rEmbedded", blip.attribute(rels, "embed"))
        assertEquals("print", blip.attribute("", "cstate"))
        assertEquals("extLst", blip.elements().single().name.localPart)
        assertEquals(listOf("rEmbedded", "rOther"), graph.elements().map { it.attribute("", "Id") })
        assertFalse(WordCachedPictureLinks.normalize(document, graph, setOf(imagePart), context))
    }

    @Test
    fun `unresolved and shared references retain every source relationship`() {
        val source = document()
        val graph = relationships()
        val fixtures = listOf(
            Triple(source.replace(" r:embed=\"rEmbedded\"", ""), graph, setOf(imagePart)),
            Triple(source, graph, emptySet()),
            Triple(source, graph.replace("cid:chart@example.invalid", "https://example.invalid/chart.png"), setOf(imagePart)),
            Triple(source.replace("wp:inline", "wp:anchor"), graph, setOf(imagePart)),
            Triple(source.replace("</w:body>", "<w:hyperlink r:id=\"rLinked\"/></w:body>"), graph, setOf(imagePart)),
            Triple(source, graph.replace("Id=\"rOther\"", "Id=\"rLinked\""), setOf(imagePart)),
            Triple(source, graph.replace("media/chart.png", "../media/chart.png"), setOf(imagePart)),
            Triple(source, graph.replace("""Id="rLinked"""", """Id="rLinked" unexpected="1""""), setOf(imagePart)),
            Triple(source, graph.replace("""Id="rLinked"""", """Id="rLinked" xmlns:r="$rels" r:unexpected="1""""), setOf(imagePart)),
            Triple(source, graph.replace("""Id="rLinked" Type="$rels/image"""", """Id="rLinked" Type="$rels/hyperlink""""), setOf(imagePart)),
            Triple(source, graph.replace("""Target="cid:chart@example.invalid"/>""", """Target="cid:chart@example.invalid"><Unexpected/></Relationship>"""), setOf(imagePart)),
            Triple(source, graph.replace("""Target="cid:chart@example.invalid"/>""", """Target="cid:chart@example.invalid">Unexpected</Relationship>"""), setOf(imagePart)),
            Triple(source, graph.replace("""Id="rEmbedded"""", """Id="rEmbedded" TargetMode="External""""), setOf(imagePart)),
            Triple(source, graph.replace("""Target="media/chart.png"""", ""), setOf(imagePart)),
            Triple(source, graph.replace("cid:chart@example.invalid", "cid: missing@invalid"), setOf(imagePart)),
            Triple(source.replace("<a:graphicData>", "<a:graphicData ignored=\"1\">").replace("<pic:pic>", "<pic:pic><pic:blipFill/>"), graph, setOf(imagePart)),
        )
        for ((doc, relationships, parts) in fixtures) {
            val parsed = xml.read(doc.toByteArray())
            val parsedGraph = xml.read(relationships.toByteArray())
            assertFalse(WordCachedPictureLinks.normalize(parsed, parsedGraph, parts, context))
            assertEquals(3, parsedGraph.elements().size)
            assertEquals("rLinked", parsed.descendants().single { it.name.localPart == "blip" }.attribute(rels, "link"))
        }
    }

    private fun document() = """
        <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
            xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
            xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
            xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture" xmlns:r="$rels">
          <w:body><w:p><w:r><w:drawing><wp:inline><a:graphic><a:graphicData><pic:pic><pic:blipFill>
            <a:blip r:embed="rEmbedded" r:link="rLinked" cstate="print"><a:extLst/></a:blip>
          </pic:blipFill></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p></w:body>
        </w:document>
    """.trimIndent()

    private fun relationships() = """
        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
          <Relationship Id="rEmbedded" Type="$rels/image" Target="media/chart.png"/>
          <Relationship Id="rLinked" Type="$rels/image" TargetMode="External" Target="cid:chart@example.invalid"/>
          <Relationship Id="rOther" Type="$rels/image" Target="media/unused.png"/>
        </Relationships>
    """.trimIndent()
}
