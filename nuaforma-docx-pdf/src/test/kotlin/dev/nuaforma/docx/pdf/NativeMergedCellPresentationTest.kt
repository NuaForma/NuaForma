package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.image.comparison.kotlin.assertImagesMatch
import dev.nuaforma.pdf.PdfTable
import org.apache.pdfbox.contentstream.operator.Operator
import org.apache.pdfbox.cos.COSNumber
import org.apache.pdfbox.pdfparser.PDFStreamParser
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path

class NativeMergedCellPresentationTest {
    @TempDir lateinit var temporary: Path

    @ParameterizedTest
    @ValueSource(strings = ["a4", "letter"])
    fun `merged cell retains visible text and fills the whole merge from the originating cell`(paper: String) {
        val support = NativeWordFeatureSupport(temporary)
        fun render(origin: Boolean, continuation: Boolean, shade: String?) =
            Loader.loadPDF(support.generate(source(support, paper, origin, continuation, shade), "standard"))
        render(false, false, "1ED5AA").use { control ->
            val expected = PDFRenderer(control).renderImageWithDPI(0, 96f)
            val text = PDFTextStripper().getText(control)
            assertTrue(text.contains("MERGE_BODY") && text.contains("RIGHT_TWO") && text.contains("AFTER_TABLE"))
            val cases = listOf(Triple(true, false, null), Triple(false, true, "DD5577"), Triple(true, true, "FFFFFF"))
            for ((origin, continuation, shade) in cases) {
                render(origin, continuation, shade).use { actual ->
                    assertEquals(1, actual.numberOfPages)
                    assertEquals(text, PDFTextStripper().getText(actual))
                    assertImagesMatch(expected, PDFRenderer(actual).renderImageWithDPI(0, 96f)) {
                        pixelTolerance = 0.0
                        allowedDifferentPixelsPercent = 0.0
                        threshold = 1
                    }
                }
            }
        }
    }

    @Test
    fun `merged edges keep the first top the last bottom and both distinct physical row sides`() {
        val support = NativeWordFeatureSupport(temporary)
        val template = source(support, "a4", true, true, null, separateEdges = true)
        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "fixture" }.read(template)
        val cell = model.blocks.filterIsInstance<PdfTable>().single().rows.first().cells.first()
        val borders = requireNotNull(cell.borders)
        assertEquals(.5f, borders.top?.border?.width)
        assertEquals(1.5f, borders.bottom?.border?.width)
        assertEquals(.5f, borders.left?.border?.width)
        assertEquals(1.5f, cell.continuationSideBorders.single().left?.border?.width)
        assertNull(cell.continuationSideBorders.single().right)

        Loader.loadPDF(support.generate(template, "standard")).use { pdf ->
            val tokens = PDFStreamParser(pdf.getPage(0)).parse()
            val verticalWidths = tokens.windowed(5).mapNotNull { args ->
                if ((args.last() as? Operator)?.name != "re") return@mapNotNull null
                val width = (args[2] as? COSNumber)?.floatValue() ?: return@mapNotNull null
                val height = (args[3] as? COSNumber)?.floatValue() ?: return@mapNotNull null
                width.takeIf { it in .4f..1.6f && height > 6f }
            }
            assertTrue(.5f in verticalWidths && 1.5f in verticalWidths)
        }
    }

    @ParameterizedTest
    @ValueSource(ints = [3, 4])
    fun `three or four vertically merged rows keep their visible text and individual side edges`(rows: Int) {
        val support = NativeWordFeatureSupport(temporary)
        val template = source(support, "a4", true, true, null, separateEdges = true, rows = rows)
        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "fixture" }.read(template)
        val cell = model.blocks.filterIsInstance<PdfTable>().single().rows.first().cells.first()
        assertEquals(rows, cell.rowSpan)
        assertEquals(listOf(1.5f, 1f, 1.5f).take(rows - 1),
            cell.continuationSideBorders.map { it.left?.border?.width })
        assertEquals(if (rows == 3) 1f else 1.5f, cell.borders?.bottom?.border?.width)
        Loader.loadPDF(support.generate(template, "standard")).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            val text = PDFTextStripper().getText(pdf)
            for (label in listOf("MERGE_BODY", "RIGHT_ONE", "RIGHT_TWO", "RIGHT_THREE", "AFTER_TABLE")) {
                assertTrue(text.contains(label), label)
            }
            assertEquals(rows == 4, text.contains("RIGHT_FOUR"))
        }
    }

    private fun source(
        support: NativeWordFeatureSupport, paper: String, origin: Boolean, continuation: Boolean,
        shade: String?, separateEdges: Boolean = false, rows: Int = 2,
    ): ByteArray {
        val parts = PdfFixture.unzip(support.bytes("/passive-office-package/$paper/source.docx")).toMutableMap()
        val original = parts.getValue("word/document.xml").decodeToString()
        fun paragraph(text: String, hidden: Boolean = false): String {
            val size = if (hidden) 72 else 22
            val line = if (text.isEmpty()) "" else """<w:r><w:rPr><w:sz w:val="22"/></w:rPr><w:t>$text</w:t></w:r>"""
            return """<w:p><w:pPr><w:spacing w:before="0" w:after="0" w:line="240" w:lineRule="auto"/>
                <w:rPr><w:sz w:val="$size"/></w:rPr></w:pPr>$line</w:p>"""
        }
        fun paint(color: String?) = color?.let { """<w:shd w:val="clear" w:color="auto" w:fill="$it"/>""" }.orEmpty()
        fun cell(text: String, merge: String = "", color: String? = null, hidden: Boolean = false, edgeWidth: Int = 12): String {
            val mark = if (hidden) "<w:hideMark/>" else ""
            val alignment = if (merge.isNotEmpty()) """<w:vAlign w:val="center"/>""" else ""
            fun edge(name: String, eighths: Int) = """<w:$name w:val="single" w:sz="$eighths" w:color="000000"/>"""
            val declared = when {
                !separateEdges || merge.isEmpty() -> ""
                merge.contains("restart") -> edge("top", 4) + edge("left", 4) + edge("right", 4)
                else -> edge("left", edgeWidth) + edge("bottom", edgeWidth)
            }
            val edges = if (declared.isEmpty()) "" else "<w:tcBorders>$declared</w:tcBorders>"
            return """<w:tc><w:tcPr><w:tcW w:type="dxa" w:w="2160"/>$merge$edges${paint(color)}$alignment$mark</w:tcPr>
                ${paragraph(text, hidden)}</w:tc>"""
        }
        val table = """<w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="4320"/><w:tblLayout w:type="fixed"/>
            <w:tblCellMar><w:top w:type="dxa" w:w="0"/><w:left w:type="dxa" w:w="0"/>
            <w:bottom w:type="dxa" w:w="0"/><w:right w:type="dxa" w:w="0"/></w:tblCellMar></w:tblPr>
            <w:tblGrid><w:gridCol w:w="2160"/><w:gridCol w:w="2160"/></w:tblGrid>"""
        val first = """<w:tr>${cell("MERGE_BODY", """<w:vMerge w:val="restart"/>""", "1ED5AA", origin)}${cell("RIGHT_ONE")}</w:tr>"""
        val second = """<w:tr>${cell("", "<w:vMerge/>", shade, continuation)}${cell("RIGHT_TWO")}</w:tr>"""
        val additionalRows = listOf("THREE", "FOUR").take(rows - 2).mapIndexed { index, number ->
            val edgeWidth = if (index == 0) 8 else 12
            "<w:tr>${cell("", "<w:vMerge/>", shade, continuation, edgeWidth)}${cell("RIGHT_$number")}</w:tr>"
        }.joinToString("")
        val body = "<w:body>" + paragraph("BEFORE_TABLE") + table + first + second + additionalRows + "</w:tbl>" + paragraph("AFTER_TABLE")
        parts["word/document.xml"] = (original.substringBefore("<w:body>") + body +
            "<w:sectPr" + original.substringAfter("<w:sectPr")).toByteArray()
        val settings = parts.getValue("word/settings.xml").decodeToString()
        val mode = """<w:compatSetting w:uri="http://schemas.microsoft.com/office/word" w:name="compatibilityMode" w:val="15"/>"""
        parts["word/settings.xml"] = settings.replace(Regex("<w:compatSetting[^>]*w:name=\"compatibilityMode\"[^>]*/>"), "")
            .replace("</w:compat>", "$mode</w:compat>").toByteArray()
        return PdfFixture.zip(parts)
    }
}
