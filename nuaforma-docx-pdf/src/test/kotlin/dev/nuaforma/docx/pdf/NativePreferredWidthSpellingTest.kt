package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReadException
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.pdf.PdfTable
import dev.nuaforma.pdf.PdfTableWidthPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path

class NativePreferredWidthSpellingTest {
    @TempDir lateinit var temporary: Path

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `percent decimal and fractional spellings retain existing qualified table pixels`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        for (variant in listOf("percent", "decimal", "fraction")) support.verify("/preferred-width-spellings/$variant/$paper/",
            if (variant == "percent") listOf("standard", "pdfa-1b", "pdfa-2b", "pdfa-3b") else listOf("standard"),
            Regex("(?!)"), 0, golden = "/preferred-table-widths/$paper/page-1.png")
    }

    @Test
    fun `overwide table percentages keep a corroborated grid within physical margins`() {
        val support = NativeWordFeatureSupport(temporary)
        val base = PdfFixture.unzip(support.bytes("/passive-print-metadata/numbering-name/control/a4/source.docx"))
        val settings = """<w:settings xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
            <w:compat><w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>
            </w:compat></w:settings>""".trimIndent().toByteArray()
        fun read(twips: Int, percent: Int, cellPercent: Int = 2500): PdfTable {
            val cell = """<w:tc><w:tcPr><w:tcW w:w="$cellPercent" w:type="pct"/></w:tcPr>
                <w:p><w:r><w:t>Content</w:t></w:r></w:p></w:tc>"""
            val document = """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>
                <w:tbl><w:tblPr><w:tblW w:w="$percent" w:type="pct"/><w:tblInd w:w="-200" w:type="dxa"/>
                <w:tblCellMar><w:top w:w="0" w:type="dxa"/><w:left w:w="100" w:type="dxa"/>
                <w:bottom w:w="0" w:type="dxa"/><w:right w:w="100" w:type="dxa"/></w:tblCellMar></w:tblPr>
                <w:tblGrid><w:gridCol w:w="$twips"/><w:gridCol w:w="$twips"/></w:tblGrid><w:tr>$cell$cell</w:tr></w:tbl>
                <w:sectPr><w:pgSz w:w="12240" w:h="15840"/><w:pgMar w:top="1440" w:right="1620" w:bottom="1440" w:left="1620"/>
                </w:sectPr></w:body></w:document>""".trimIndent()
            val parts = base + mapOf("word/document.xml" to document.toByteArray(), "word/settings.xml" to settings)
            return NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts)).blocks.single() as PdfTable
        }

        val wide = read(5400, 6000)
        assertEquals(listOf(270f, 270f), wide.columnWidths)
        assertEquals(PdfTableWidthPolicy.FIXED, wide.widthPolicy)
        assertEquals(80f, wide.rightOverflow, .001f)
        assertThrows(NativeDocxReadException::class.java) { read(5200, 6000) }
        assertThrows(NativeDocxReadException::class.java) { read(5400, 6000, 2400) }
        assertThrows(NativeDocxReadException::class.java) { read(8550, 9500) }
    }

    @Test
    fun `invalid percent precision and units keep original width diagnostics`() {
        val support = NativeWordFeatureSupport(temporary)
        for (replacement in listOf("w:w=\"0.01%\" w:type=\"pct\"", "w:w=\"80%\" w:type=\"dxa\"",
            "w:w=\"100.01%\" w:type=\"pct\"")) {
            support.rejectChanged("/preferred-width-spellings/percent/a4/source.docx", "word/document.xml", "tblW") {
                it.replaceFirst(Regex("w:w=\"[0-9.]+%\" w:type=\"pct\""), replacement)
            }
        }
    }

}
