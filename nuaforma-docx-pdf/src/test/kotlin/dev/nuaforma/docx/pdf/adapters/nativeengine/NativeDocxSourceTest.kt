package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.pdf.PdfParagraph
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativeDocxSourceTest {

    @Test
    fun `unsupported ZIP entry identifies the actual package part without inventing a paragraph`() {
        val bytes = java.io.ByteArrayOutputStream().also { output ->
            java.util.zip.ZipOutputStream(output).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("word/media/image1.avif"))
                zip.write(byteArrayOf(1, 2, 3))
                zip.closeEntry()
            }
        }.toByteArray()
        val context = GenerationContext(dev.nuaforma.contracts.GenerationLogging(dev.nuaforma.contracts.LoggingMode.DEVELOPMENT))
        val error = assertThrows(NativeDocxReadException::class.java) {
            NativeDocxReader(context) { _, _, _ -> fail("Package rejection must precede font resolution") }.read(bytes)
        }
        assertEquals("word/media/image1.avif", error.part)
        assertEquals("Unsupported package part", error.sourceContext.explanation)
        assertNull(error.documentLocation)
        assertNull(error.location)
        assertNull(error.sourceContext.path)
    }

    @Test fun `block errors excerpt their own content rather than an unrelated first paragraph`() {
        val context = GenerationContext(dev.nuaforma.contracts.GenerationLogging(dev.nuaforma.contracts.LoggingMode.DEVELOPMENT))
        val xml = ConversionXml(context).read("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>Unrelated first paragraph</w:t></w:r></w:p><w:sdt><w:sdtContent><w:p><w:r><w:t>Actual control content</w:t></w:r></w:p></w:sdtContent></w:sdt></w:body></w:document>""".toByteArray())
        val source = NativeDocxSource(context)
        source.index(xml, "word/document.xml")
        source.current = xml.descendants().single { it.name.localPart == "sdt" }
        val error = source.failure("Unsupported document feature", "package")
        assertEquals("Actual control content", error.sourceContext.excerpt)
        assertTrue(error.sourceContext.path?.endsWith("/w:sdt[1]") == true)
        assertNull(error.documentLocation)
    }

    @Test
    fun `numbering 3D text effects identify the rejected element in the numbering part`() {
        val context = GenerationContext(dev.nuaforma.contracts.GenerationLogging(dev.nuaforma.contracts.LoggingMode.DEVELOPMENT))
        val xml = ConversionXml(context).read("""
            <w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                xmlns:w14="http://schemas.microsoft.com/office/word/2010/wordml" xmlns:foreign="urn:foreign">
                <w:abstractNum><w:lvl><w:rPr><w14:scene3d/><w14:props3d/><foreign:scene3d/></w:rPr></w:lvl></w:abstractNum>
            </w:numbering>
        """.trimIndent().toByteArray())
        val source = NativeDocxSource(context)
        val part = "word/numbering.xml"
        source.index(xml, part)
        val generic = "Unsupported document feature"
        val effects = xml.descendants().filter { it.name.localPart in setOf("scene3d", "props3d") }.toList()
        for (effect in effects.take(2)) {
            source.current = effect
            val error = source.failure(generic, "package")
            assertEquals(part, error.part)
            assertEquals("Word list numbering uses an unsupported 3D text effect", error.sourceContext.explanation)
            assertTrue(error.sourceContext.path.orEmpty().endsWith("/w:rPr[1]/x:${effect.name.localPart}[1]"))
        }
        source.current = effects.last()
        assertEquals(generic, source.failure(generic, "package").sourceContext.explanation)
    }

    @Test fun `nested table row cell and header coordinates identify actual nodes`() {
        for (part in listOf("word/document.xml", "word/header1.xml", "word/footer1.xml")) {
            val context = GenerationContext(dev.nuaforma.contracts.GenerationLogging(dev.nuaforma.contracts.LoggingMode.DEVELOPMENT))
            val xml = ConversionXml(context).read(("<w:root xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
                "<w:p><w:r><w:t>First</w:t></w:r></w:p><w:tbl><w:tr><w:tc><w:p><w:pPr><w:pBdr/></w:pPr><w:r><w:t>Target</w:t></w:r></w:p></w:tc></w:tr></w:tbl></w:root>").toByteArray())
            val source = NativeDocxSource(context)
            source.index(xml, part)
            source.current = xml.descendants().single { it.name.localPart == "pBdr" }
            val error = source.failure("Unsupported document feature", "package")
            assertEquals(part, error.part)
            assertEquals("paragraph:2", error.documentLocation)
            assertEquals("/w:root[1]/w:tbl[1]/w:tr[1]/w:tc[1]/w:p[1]/w:pPr[1]/w:pBdr[1]", error.sourceContext.path)
            assertEquals("Target", error.sourceContext.excerpt)
            assertTrue(error.location!!.startsWith("xml:1:"))
        }
    }

    @Test fun `style errors have no invented paragraph and secret excerpts are redacted`() {
        val context = GenerationContext(dev.nuaforma.contracts.GenerationLogging(dev.nuaforma.contracts.LoggingMode.DEVELOPMENT))
        val xml = ConversionXml(context).read("""<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:style><w:pPr><w:pBdr/></w:pPr></w:style></w:styles>""".toByteArray())
        val source = NativeDocxSource(context)
        source.index(xml, "word/styles.xml")
        source.current = xml.descendants().single { it.name.localPart == "pBdr" }
        val error = source.failure("Unsupported document feature", "package")
        assertNull(error.documentLocation)
        assertEquals("word/styles.xml", error.part)
        assertTrue(error.sourceContext.path?.contains("/w:style[1]/") == true)
        val sensitive = dev.nuaforma.contracts.DocumentSourceContext("Unsupported formatting", "/w:p[1]", "w:p", "password PRIVATE_VALUE")
        assertEquals("[redacted expression]", sensitive.excerpt)
    }
    @Test fun `unmapped native failures retain the concrete reason without fabricated coordinates`() {
        val error = NativeDocxReadException("Custom footnote marks are unsupported", "word/footnotes.xml")
        assertEquals("Custom footnote marks are unsupported", error.sourceContext.explanation)
        assertNull(error.sourceContext.path)
        assertNull(error.sourceContext.construct)
        assertNull(error.documentLocation)
        assertNull(error.location)
        assertEquals("", error.sourceContext.excerpt)
    }

    @Test
    fun `a same-size paragraph mark leaves single-face printed body line metrics to the text`() {
        fun paragraph(markSize: Int, text: String) = """<w:p><w:pPr>
            <w:spacing w:line="259" w:lineRule="auto"/>
            <w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri"/><w:sz w:val="$markSize"/></w:rPr>
            </w:pPr>$text</w:p>"""
        fun textRun(family: String, text: String) = """<w:r><w:rPr>
            <w:rFonts w:ascii="$family" w:hAnsi="$family"/><w:sz w:val="24"/>
            </w:rPr>$text</w:r>"""
        val ordinary = textRun("Arial", "<w:t>Visible text</w:t>")
        val parts = PdfFixture.parts()
        val document = "word/document.xml"
        val source = parts.getValue(document).decodeToString()
        val body = paragraph(24, ordinary) + paragraph(36, ordinary) + paragraph(24, "") +
            paragraph(24, textRun("Arial", "<w:t>Text before break</w:t><w:br/>")) +
            paragraph(24, ordinary + textRun("Calibri", "<w:t> Mixed face</w:t>"))
        parts[document] = source.replace(Regex("""<w:p>.*?</w:p>"""), body).toByteArray()
        val model = NativeDocxReader(GenerationContext()) { family, _, _ -> family.lowercase() }
            .read(PdfFixture.zip(parts)).blocks.filterIsInstance<PdfParagraph>()
        assertEquals(5, model.size)
        assertNull(model[0].minimumLineStyle)
        assertEquals(18f, model[1].minimumLineStyle?.size)
        assertEquals("calibri", model[2].minimumLineStyle?.fontId)
        assertEquals("calibri", model[3].paragraphMarkStyle?.fontId)
        assertEquals("calibri", model[4].minimumLineStyle?.fontId)
    }

    @Test
    fun `absent font family identifies the source run before looking up a font`() {
        val parts = PdfFixture.parts()
        val styles = "word/styles.xml"
        val xml = parts.getValue(styles).decodeToString()
        val withoutFamily = xml.replace(Regex("""<w:rFonts\b[^>]*/>"""), "")
        assertNotEquals(xml, withoutFamily)
        parts[styles] = withoutFamily.toByteArray()
        val theme = "word/theme/theme1.xml"
        val template = requireNotNull(javaClass.getResourceAsStream("/theme-colors/a4/source.docx")).use { it.readBytes() }
        parts[theme] = PdfFixture.unzip(template).getValue(theme)
        val types = "[Content_Types].xml"
        val type = """<Override PartName="/$theme" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>"""
        parts[types] = parts.getValue(types).decodeToString().replace("</Types>", "$type</Types>").toByteArray()
        val relationships = "word/_rels/document.xml.rels"
        val link = """<Relationship Id="theme" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="theme/theme1.xml"/>"""
        parts[relationships] = parts.getValue(relationships).decodeToString()
            .replace("</Relationships>", "$link</Relationships>").toByteArray()
        val context = GenerationContext(dev.nuaforma.contracts.GenerationLogging(dev.nuaforma.contracts.LoggingMode.DEVELOPMENT))
        val error = assertThrows(NativeDocxReadException::class.java) {
            NativeDocxReader(context) { _, _, _ -> fail("There is no source family to resolve") }
                .read(PdfFixture.zip(parts))
        }
        assertEquals("Text requires a font family from its run, style or document defaults", error.message)
        assertEquals("word/document.xml", error.part)
        assertEquals("paragraph:1", error.documentLocation)
        assertEquals("w:r", error.sourceContext.construct)
    }

}
