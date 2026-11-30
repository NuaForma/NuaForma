package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.pdf.PdfParagraph
import dev.nuaforma.pdf.PdfTab
import dev.nuaforma.pdf.PdfTabAlignment
import dev.nuaforma.pdf.PdfTabStop
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path

class NativeFinalLineTabsTest {
    @TempDir lateinit var temporary: Path

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `final justified lines retain Word tab anchors for every qualified stop and leader`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        support.verify("/final-line-tabs/$paper/",
            if (paper == "a4") listOf("standard", "pdfa-1b", "pdfa-2b", "pdfa-3b") else listOf("standard"),
            Regex("T[0-9]{2}[ABC]|12[0-9]{2},45|67[0-9]{2},90"), 48, normalizeTabLeaders = true)
        support.verify("/final-line-tabs-left-control/$paper/", listOf("standard"),
            Regex("T[0-9]{2}[ABC]|12[0-9]{2},45|67[0-9]{2},90"), 48,
            golden = "/final-line-tabs/$paper/page-1.png", normalizeTabLeaders = true)
    }

    @Test
    fun `numbered left tab stops can be used without creating list labels`() {
        for ((insertTab, count) in listOf("" to 0, "<w:r><w:tab/></w:r>" to 1)) {
            val parts = PdfFixture.parts()
            val path = "word/document.xml"
            parts[path] = parts.getValue(path).decodeToString().replace("<w:p>",
                """<w:p><w:pPr><w:tabs><w:tab w:val="num" w:pos="2600"/></w:tabs></w:pPr>$insertTab""").toByteArray()
            val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
            val paragraph = model.pageSequences.single().blocks.single() as PdfParagraph
            assertNull(paragraph.listLabel)
            assertEquals(listOf(PdfTabStop(130f, PdfTabAlignment.LEFT)), paragraph.format.tabs?.stops)
            assertEquals(count, paragraph.runs.filterIsInstance<PdfTab>().size)
        }
    }
}
