package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class WordEditingPermissionsTest {
    private val context = GenerationContext()
    private val start = """<w:permStart w:id="1" w:edGrp="everyone"/>"""
    private val end = """<w:permEnd w:id="1"/>"""

    private fun root(body: String) = ConversionXml(context).read(
        """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:x="urn:foreign"><w:body>$body</w:body></w:document>""".toByteArray())

    @Test
    fun `a paired editing range leaves the surrounding body paragraphs and runs in order`() {
        val document = root("""<w:p><w:r/>$start<w:r/></w:p><w:p><w:r/>$end<w:r/></w:p>""")
        WordEditingPermissions.omitFromPrintModel(document, context) { error(it.name.localPart) }
        assertEquals(listOf(listOf("r", "r"), listOf("r", "r")),
            document.elements().single().elements().map { paragraph -> paragraph.elements().map { it.name.localPart } })
    }

    @Test
    fun `malformed foreign misplaced and unpaired editing ranges are rejected before removal`() {
        val invalid = listOf(
            "<w:p>$start</w:p>", "<w:p>$end</w:p>", "<w:p>$end$start</w:p>",
            "<w:p>$start$start$end</w:p>", "<w:p>$start$end$start$end</w:p>",
            "<w:p>${start.replace("everyone", "contributors")}$end</w:p>",
            "<w:p>${start.replace("w:permStart", "x:permStart")}$end</w:p>",
            "<w:p>${start.replace("w:id", "x:id")}$end</w:p>",
            "<w:p>${start.replace("1", "2147483648")}$end</w:p>",
            "<w:p>${start.replace("/>", "><w:r/></w:permStart>")}$end</w:p>",
            "$start<w:p>$end</w:p>",
            "<w:p>$start<w:r><w:txbxContent><w:p>$end</w:p></w:txbxContent></w:r></w:p>",
        )
        for (body in invalid) {
            val document = root(body)
            val before = document.descendants().toList()
            assertThrows(IllegalArgumentException::class.java) {
                WordEditingPermissions.omitFromPrintModel(document, context) { throw IllegalArgumentException(it.name.localPart) }
            }
            assertEquals(before, document.descendants().toList())
        }
    }
}
