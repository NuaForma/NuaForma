package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText

/** Word's editing permissions contribute no ink. The saved DOCX retains the range markers. */
internal object WordEditingPermissions {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val identifier = Regex("[0-9]{1,10}")
    private val bodyFlow = setOf("body", "tbl", "tr", "tc", "p")

    fun omitFromPrintModel(root: XmlElement, context: GenerationContext, reject: (XmlElement) -> Nothing) {
        if (root.name.namespaceURI != word || root.name.localPart != "document") return
        val starts = linkedMapOf<Long, XmlElement>()
        val closed = mutableSetOf<Long>()
        val boundaries = mutableListOf<Pair<XmlElement, XmlElement>>()

        fun inspect(parent: XmlElement, inBodyFlow: Boolean) {
            context.checkActive()
            for (node in parent.elements()) {
                val tag = node.name.localPart
                val wordElement = node.name.namespaceURI == word
                if (tag != "permStart" && tag != "permEnd") {
                    inspect(node, inBodyFlow && wordElement && tag in bodyFlow)
                    continue
                }
                if (!inBodyFlow || parent.name.localPart != "p" || !wordElement || node.elements().isNotEmpty() ||
                    node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) reject(node)
                val id = node.attribute(word, "id")?.takeIf(identifier::matches)?.toLong()
                    ?.takeIf { it <= Int.MAX_VALUE } ?: reject(node)
                if (tag == "permStart") {
                    if (node.attributes.size != 2 || node.attribute(word, "edGrp") != "everyone" ||
                        id in closed || starts.putIfAbsent(id, node) != null) reject(node)
                } else {
                    if (node.attributes.size != 1 || starts.remove(id) == null) reject(node)
                    closed += id
                }
                boundaries += parent to node
            }
        }

        inspect(root, inBodyFlow = true)
        starts.values.firstOrNull()?.let(reject)
        boundaries.forEach { (parent, marker) -> parent.children.remove(marker) }
    }
}
