package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.CleanupPackage
import dev.nuaforma.docx.pdf.adapters.nativeengine.WordInactiveTaskPane
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class NativeInactiveTaskPaneTest {
    @TempDir lateinit var temporary: Path
    private val source = PdfFixture.unzip(requireNotNull(javaClass.getResourceAsStream("/theme-colors/a4/source.docx")).use { it.readBytes() })
    private val folder = "word/webextensions/"
    private val packageLinks = "_rels/.rels"
    private val pane = "${folder}taskpanes.xml"
    private val addIn = "${folder}webextension1.xml"
    private val paneLinks = "${folder}_rels/taskpanes.xml.rels"
    private val linksNamespace = "http://schemas.openxmlformats.org/package/2006/relationships"
    private val relationshipType = "http://schemas.microsoft.com/office/2011/relationships"

    private fun template(): Map<String, ByteArray> {
        val parts = source.toMutableMap()
        fun append(part: String, close: String, markup: String) {
            val current = parts.getValue(part).decodeToString()
            parts[part] = current.replace(close, markup + close).toByteArray()
        }
        append("[Content_Types].xml", "</Types>",
            """<Override PartName="/$pane" ContentType="application/vnd.ms-office.webextensiontaskpanes+xml"/>
                <Override PartName="/$addIn" ContentType="application/vnd.ms-office.webextension+xml"/>""")
        append(packageLinks, "</Relationships>",
            """<Relationship Id="rIdPane" Type="$relationshipType/webextensiontaskpanes" Target="$pane"/>""")
        parts[paneLinks] = """
            <Relationships xmlns="$linksNamespace">
              <Relationship Id="rIdAddIn" Type="$relationshipType/webextension" Target="webextension1.xml"/>
            </Relationships>
        """.trimIndent().toByteArray()
        parts[pane] = """
            <taskpanes xmlns="http://schemas.microsoft.com/office/webextensions/taskpanes/2010/11"
                xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <taskpane dockstate="right" visibility="0" width="350" row="0"><webextensionref r:id="rIdAddIn"/></taskpane>
            </taskpanes>
        """.trimIndent().toByteArray()
        parts[addIn] = """
            <webextension xmlns="http://schemas.microsoft.com/office/webextensions/webextension/2010/11"
                id="{11111111-2222-3333-4444-555555555555}">
              <reference id="DummyStoreEntry" version="1.0.0.0" store="en-US" storeType="OMEX"/>
              <alternateReferences><reference id="DummyStoreEntry" version="1.0.0.0" store="" storeType="OMEX"/></alternateReferences>
              <properties/><bindings/><snapshot/>
            </webextension>
        """.trimIndent().toByteArray()
        return parts
    }

    @Test
    fun `a hidden unbound Office task pane leaves the rendered pages intact`() {
        val support = NativeWordFeatureSupport(temporary)
        val original = PdfFixture.zip(template())
        val archive = CleanupPackage(original, GenerationContext())
        assertTrue(WordInactiveTaskPane.normalize(archive, GenerationContext()))
        assertEquals(source.keys, archive.parts.keys)
        assertArrayEquals(source.getValue("word/document.xml"), archive.parts.getValue("word/document.xml"))
        Loader.loadPDF(support.generate(PdfFixture.zip(source), "standard")).use { expected ->
            Loader.loadPDF(support.generate(original, "standard")).use { actual ->
                assertEquals(expected.numberOfPages, actual.numberOfPages)
                for (page in 0 until actual.numberOfPages) {
                    assertImagesMatch(PDFRenderer(expected).renderImageWithDPI(page, 96f), PDFRenderer(actual).renderImageWithDPI(page, 96f)) {
                        pixelTolerance = 0.0; allowedDifferentPixelsPercent = 0.0; threshold = 1
                    }
                }
            }
        }
    }

    @Test
    fun `visible linked or bound task panes are not eligible as metadata`() {
        for ((file, before, after) in listOf(
            Triple(pane, "visibility=\"0\"", "visibility=\"1\""),
            Triple(pane, "r:id=\"rIdAddIn\"", "r:id=\"Missing\""),
            Triple(addIn, "<bindings/>", "<bindings><binding/></bindings>"),
            Triple(addIn, "<properties/>", "<properties><property/></properties>"),
            Triple(addIn, "<snapshot/>", "<snapshot>active</snapshot>"),
            Triple(addIn, "storeType=\"OMEX\"", "storeType=\"FileSystem\""),
            Triple(paneLinks, "Target=\"webextension1.xml\"", "Target=\"https://example.invalid/manifest.xml\" TargetMode=\"External\""),
            Triple(packageLinks, "Id=\"rIdPane\"", "Id=\"rIdPane\" TargetMode=\"External\""),
            Triple(pane, "<taskpanes ", """<taskpanes mode="1" """),
            Triple(pane, "</taskpanes>", "unexpected</taskpanes>"),
            Triple(pane, """dockstate="right"""", """dockstate="top""""),
            Triple(pane, """row="0"""", """row="1""""),
            Triple(pane, """width="350"""", """width="2049""""),
            Triple(pane, """width="350"""", """width="auto""""),
            Triple(pane, "<taskpane ", """<taskpane mode="1" """),
            Triple(pane, "</taskpane>", "unexpected</taskpane>"),
            Triple(pane, "<webextensionref ", """<webextensionref mode="1" """),
            Triple(pane, """<webextensionref r:id="rIdAddIn"/>""", """<webextensionref r:id="rIdAddIn">text</webextensionref>"""),
            Triple(pane, """<webextensionref r:id="rIdAddIn"/>""", """<webextensionref r:id="rIdAddIn"><document/></webextensionref>"""),
            Triple(paneLinks, "<Relationships ", """<Relationships mode="1" """),
            Triple(paneLinks, "</Relationships>", "unexpected</Relationships>"),
            Triple(paneLinks, "Id=\"rIdAddIn\"", "Id=\"  \""),
            Triple(addIn, "11111111-2222-3333-4444-555555555555", "invalid"),
            Triple(addIn, "</webextension>", "unexpected</webextension>"),
            Triple(addIn, "<bindings/>", "<bindings/><bindings/>"),
            Triple(addIn, "<bindings/>", """<bindings xmlns="urn:other"/>"""),
            Triple(addIn, "<alternateReferences>", """<alternateReferences mode="1">"""),
            Triple(addIn, "</alternateReferences>", "unexpected</alternateReferences>"),
            Triple(addIn, "</alternateReferences>",
                """<reference id="DummyStoreEntry" version="1.0.0.0" store="" storeType="OMEX"/>""".repeat(4) + "</alternateReferences>"),
            Triple(addIn, "id=\"DummyStoreEntry\"", "id=\"store entry\""),
            Triple(addIn, """version="1.0.0.0"""", """version="current""""),
            Triple(addIn, """store="en-US"""", """store="en US""""),
            Triple("[Content_Types].xml", """PartName="/$addIn"""", """PartName="/${folder}webextension2.xml""""),
            Triple("[Content_Types].xml", """ContentType="application/vnd.ms-office.webextension+xml"""", """ContentType="application/xml""""),
        )) {
            val parts = template().toMutableMap()
            val markup = parts.getValue(file).decodeToString()
            assertTrue(before in markup)
            parts[file] = markup.replace(before, after).toByteArray()
            val archive = CleanupPackage(PdfFixture.zip(parts), GenerationContext())
            assertFalse(WordInactiveTaskPane.normalize(archive, GenerationContext()))
            assertTrue(archive.changes.isEmpty())
        }
    }
}
