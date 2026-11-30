package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName

/** The default, unbound rich-text wrapper has no visible effect on its stored paragraphs. */
internal object WordSavedRichTextBlocks {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val parents = setOf("body", "tc", "txbxContent")

    fun normalizeSource(root: XmlElement, context: GenerationContext): Boolean {
        if (root.name != QName(word, "document")) return false
        var changed = false
        for (owner in root.descendants()) {
            context.checkActive()
            if (owner.name.namespaceURI != word || owner.name.localPart !in parents) continue
            for (wrapper in owner.elements().filter { it.name == QName(word, "sdt") }) {
                val paragraphs = savedParagraphs(wrapper) ?: continue
                val index = owner.children.indexOf(wrapper)
                owner.children.removeAt(index)
                owner.children.addAll(index, paragraphs)
                changed = true
            }
        }
        return changed
    }

    private fun savedParagraphs(control: XmlElement): List<XmlElement>? {
        if (!children(control, setOf("sdtPr", "sdtEndPr", "sdtContent"))) return null
        val properties = control.one("sdtPr") ?: return null
        if (!children(properties, setOf("id", "richText", "rPr"))) return null
        properties.one("rPr")?.let { if (!WordInlineContentControls.insertionStyle(it, savedBodyMetadata = true)) return null }
        val id = properties.one("id") ?: return null
        if (id.attributes.keys != setOf(QName(word, "val")) || id.attribute(word, "val")?.toIntOrNull() == null ||
            id.elements().isNotEmpty() || !blankText(id)) return null
        if (properties.one("richText")?.let { !children(it, emptySet()) } == true ||
            control.one("sdtEndPr")?.let { !endMarker(it) } == true) return null
        val content = control.one("sdtContent") ?: return null
        val paragraphs = content.elements()
        if (content.attributes.isNotEmpty() || !blankText(content) || paragraphs.size !in 1..64 ||
            paragraphs.any { it.name != QName(word, "p") }) return null
        return paragraphs
    }

    private fun endMarker(node: XmlElement): Boolean = children(node, setOf("rPr")) &&
        node.one("rPr")?.let { properties ->
            children(properties, setOf("i", "iCs")) && properties.elements().all { flag ->
                flag.elements().isEmpty() && blankText(flag) && flag.attributes.keys.all { it == QName(word, "val") } &&
                    flag.attribute(word, "val") in setOf(null, "0", "1", "false", "true", "off", "on")
            }
        } != false

    private fun children(node: XmlElement, allowed: Set<String>): Boolean {
        val elements = node.elements()
        return node.attributes.isEmpty() && blankText(node) && elements.map { it.name }.distinct().size == elements.size &&
            elements.all { it.name.namespaceURI == word && it.name.localPart in allowed }
    }

    private fun blankText(node: XmlElement) = node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }
    private fun XmlElement.one(name: String) = elements().singleOrNull { it.name == QName(word, name) }
}
