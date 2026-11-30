package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName

/** An inline picture can retain a locally embedded copy alongside an email content ID. */
internal object WordCachedPictureLinks {
    const val documentPart = "word/document.xml"
    const val relationshipsPart = "word/_rels/document.xml.rels"
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val picture = "http://schemas.openxmlformats.org/drawingml/2006/picture"
    private const val wordDrawing = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private const val officeRels = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val packageRels = "http://schemas.openxmlformats.org/package/2006/relationships"
    private val link = QName(officeRels, "link")
    private val embed = QName(officeRels, "embed")
    private val id = Regex("[A-Za-z_][A-Za-z0-9_.-]{0,127}")
    private val contentId = Regex("cid:[A-Za-z0-9._%+-]{1,128}@[A-Za-z0-9.-]{1,128}")
    private val imagePart = Regex("media/[A-Za-z0-9_. ()-]{1,220}\\.(?:png|jpg|jpeg)", RegexOption.IGNORE_CASE)

    fun normalize(document: XmlElement?, relationships: XmlElement?, parts: Set<String>, context: GenerationContext): Boolean {
        if (document?.name != QName(word, "document") || relationships?.name != QName(packageRels, "Relationships")) return false
        val byId = relationships.elements().groupBy { it.attribute("", "Id") }
        val candidates = byId.values.mapNotNull { entries ->
            entries.singleOrNull()?.takeIf { it.imageRelationship() && it.attribute("", "TargetMode") == "External" &&
                it.attribute("", "Target")?.matches(contentId) == true }
        }.associateBy { requireNotNull(it.attribute("", "Id")) }
        if (candidates.isEmpty()) return false

        val references = mutableMapOf<String, Int>()
        val embeddedCopies = mutableMapOf<String, XmlElement>()
        for (node in document.descendants()) {
            context.checkActive()
            for ((name, value) in node.attributes) if (name.namespaceURI == officeRels && value in candidates) {
                references[value] = references.getOrDefault(value, 0) + 1
            }
            if (node.name != QName(wordDrawing, "inline")) continue
            val blip = node.child(drawing, "graphic")?.child(drawing, "graphicData")?.child(picture, "pic")
                ?.child(picture, "blipFill")?.child(drawing, "blip") ?: continue
            val linkedId = blip.attributes[link]?.takeIf(candidates::containsKey) ?: continue
            val embedded = byId[blip.attributes[embed]]?.singleOrNull() ?: continue
            val target = embedded.attribute("", "Target") ?: continue
            if (embedded.imageRelationship() && embedded.attribute("", "TargetMode") in setOf(null, "Internal") &&
                target.matches(imagePart) && "word/$target" in parts) embeddedCopies[linkedId] = blip
        }
        var changed = false
        for ((linkedId, blip) in embeddedCopies) if (references[linkedId] == 1) {
            context.checkActive()
            blip.attributes.remove(link)
            relationships.children.remove(candidates.getValue(linkedId))
            changed = true
        }
        return changed
    }

    private fun XmlElement.imageRelationship(): Boolean = name == QName(packageRels, "Relationship") &&
        attribute("", "Id")?.matches(id) == true && attribute("", "Type") == "$officeRels/image" &&
        attributes.keys.all { it.namespaceURI.isEmpty() && it.localPart in setOf("Id", "Type", "Target", "TargetMode") } &&
        elements().isEmpty() && children.filterIsInstance<XmlText>().all { it.text.isBlank() }

    private fun XmlElement.child(namespace: String, local: String): XmlElement? =
        elements().singleOrNull { it.name == QName(namespace, local) }
}
