package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName

/** Selects the Word whitespace policy for ordinary text and saved tracked spans. */
internal object WordTextWhitespace {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val xml = "http://www.w3.org/XML/1998/namespace"

    fun validateSource(root: XmlElement, context: GenerationContext, reject: (XmlElement, String) -> Nothing) {
        for (node in root.descendants()) {
            context.checkActive()
            if (node.name.namespaceURI != word || node.name.localPart != "t") continue
            if (node.attributes.keys.any { it.namespaceURI != xml || it.localPart != "space" } ||
                node.attribute(xml, "space") !in setOf(null, "default", "preserve") || node.elements().isNotEmpty())
                reject(node, "Invalid original Word text whitespace policy")
        }
    }

    fun visible(node: XmlElement, text: String): String = if (node.attribute(xml, "space") == "preserve") text else text.trim(' ', '\t', '\r', '\n')

    /**
     * Word can save manually positioned text as several tightly tracked runs. With no
     * explicit XML whitespace policy, the ASCII separators at their joins still print.
     */
    fun storedSpanEdges(paragraph: XmlElement): Map<XmlElement, String> {
        val runs = paragraph.elements().filterNot { it.name == QName(word, "pPr") }
        if (runs.size < 4) return emptyMap()
        var tracked = 0
        val texts = runs.map { run ->
            if (run.name != QName(word, "r")) return emptyMap()
            val properties = run.elements().singleOrNull { it.name == QName(word, "rPr") }
            if (properties?.elements()?.any {
                    it.name == QName(word, "spacing") && it.attribute(word, "val")?.toIntOrNull()?.let { units -> units != 0 } == true
                } == true)
                tracked++
            val node = run.elements().filterNot { it === properties }.singleOrNull()
                ?.takeIf { it.name == QName(word, "t") } ?: return emptyMap()
            val text = node.children.filterIsInstance<XmlText>().joinToString("") { it.text }
            if (text.isEmpty() || text.any { it == '\t' || it == '\r' || it == '\n' }) return emptyMap()
            node to text
        }
        val firstText = texts.indexOfFirst { (_, text) -> text.isNotBlank() }
        val lastText = texts.indexOfLast { (_, text) -> text.isNotBlank() }
        if (tracked < 2 || firstText < 0 || lastText <= firstText) return emptyMap()
        val result = mutableMapOf<XmlElement, String>()
        for (index in firstText..lastText) {
            val (node, text) = texts[index]
            if (node.attribute(xml, "space") != null) continue
            val retained = when (index) {
                firstText -> text.trimStart(' ')
                lastText -> text.trimEnd(' ')
                else -> text
            }
            if (retained.trim(' ') != retained) result[node] = retained
        }
        return result.takeIf { it.size >= 2 }.orEmpty()
    }
}
