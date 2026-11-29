package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.PdfFixture
import dev.nuaforma.pdf.PdfImageRun
import dev.nuaforma.pdf.PdfParagraph
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WordPictureTransformTest {
    @Test
    fun `an asymmetric stored transform preserves the outer inline allocation`() {
        val source = requireNotNull(javaClass.getResourceAsStream("/picture-transform/a4-inline.docx")).use { it.readBytes() }
        val document = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(source)
        val picture = document.blocks.filterIsInstance<PdfParagraph>().flatMap { it.runs }.filterIsInstance<PdfImageRun>().single()
        assertEquals(96f, picture.image.width, .001f)
        assertEquals(96f * 96f / 99f, picture.image.height, .001f)
        assertEquals(96f, picture.image.height + picture.padding.bottom, .001f)
    }

    @Test
    fun `a stored crop keeps source fractions while the transformed image fits its inline viewport`() {
        val source = requireNotNull(javaClass.getResourceAsStream("/picture-transform/a4-inline.docx")).use { it.readBytes() }
        val parts = PdfFixture.unzip(source).toMutableMap()
        val name = "word/document.xml"
        val original = parts.getValue(name).decodeToString()
        val changed = original.replace("<a:stretch>", """<a:srcRect l="11000" t="12000" r="13000" b="14000"/><a:stretch>""")
        assertNotEquals(original, changed)
        parts[name] = changed.toByteArray()
        val model = NativeDocxReader(GenerationContext()) { _, _, _ -> "regular" }.read(PdfFixture.zip(parts))
        val run = model.blocks.filterIsInstance<PdfParagraph>().flatMap { it.runs }.filterIsInstance<PdfImageRun>().single()
        assertEquals(96f, run.image.width, .001f)
        assertEquals(96f * 96f / 99f, run.image.height, .001f)
        assertEquals(.11f, run.image.crop.left, .001f)
        assertEquals(.12f, run.image.crop.top, .001f)
        assertEquals(.13f, run.image.crop.right, .001f)
        assertEquals(.14f, run.image.crop.bottom, .001f)
        assertEquals(96f, run.image.height + run.padding.bottom, .001f)
    }

    @Test
    fun `a uniformly resized logo fills its outer inline allocation`() {
        val transform = requireNotNull(WordPictureTransform.fit("1219200", "609600", "1524000", "762000"))
        assertEquals(96f, transform.width, .001f)
        assertEquals(48f, transform.height, .001f)
        assertEquals(0f, transform.blankRight, .001f)
        assertEquals(0f, transform.blankBottom, .001f)
    }

    @Test
    fun `invalid and excessively different dimensions do not qualify for aspect fitting`() {
        val outer = "1219200"
        assertNull(WordPictureTransform.fit(outer, outer, "0", outer))
        assertNull(WordPictureTransform.fit(outer, outer, "not-a-size", outer))
        assertNull(WordPictureTransform.fit(outer, outer, outer, "1524000"))
    }
}
