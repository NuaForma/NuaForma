package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName

/** Use only existing printable controls whose placeholder text agrees with an isolated Word glossary. */
internal object WordGlossaryPlaceholders {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val word15 = "http://schemas.microsoft.com/office/word/2012/wordml"
    private val controlColor = QName(word15, "color")
    private val controlAppearance = QName(word15, "appearance")
    private val controlDecorations = setOf(controlColor, controlAppearance)
    private val placeholderProperties = setOf("id", "rPr", "placeholder", "showingPlcHdr", "text", "date", "temporary", "alias", "tag")
    private val savedTableControlProperties = setOf("id", "rPr", "placeholder")
    private const val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val relationship = "http://schemas.openxmlformats.org/package/2006/relationships"
    private const val types = "http://schemas.openxmlformats.org/package/2006/content-types"
    private const val prefix = "word/glossary/"
    private const val glossary = "${prefix}document.xml"
    private const val glossaryRelationships = "${prefix}_rels/document.xml.rels"
    private const val mainRelationships = "word/_rels/document.xml.rels"
    private const val contentTypes = "[Content_Types].xml"
    private val leafTypes = mapOf("styles" to "styles", "settings" to "settings", "fontTable" to "fonts", "webSettings" to "webSettings")
    private val mimeTypes = leafTypes.keys.associate { "$it.xml" to "application/vnd.openxmlformats-officedocument.wordprocessingml.$it+xml" } +
        ("document.xml" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document.glossary+xml")
    private val stories = setOf("document", "hdr", "ftr", "footnotes", "endnotes")
    private val dateMetadata = setOf("dateFormat", "lid", "storeMappedDataAs", "calendar")
    private val activeContent = setOf("object", "altChunk", "attachedTemplate", "dataBinding", "subDoc", "instrText", "fldSimple", "fldChar", "drawing", "pict", "sdt")
    private val passiveInsertionStyle = setOf("rPr", "rFonts", "rStyle", "sz", "szCs", "color", "b", "bCs", "i", "iCs", "noProof", "lang", "spacing", "strike", "dstrike", "u")
    private val enabled = setOf(null, "1", "true", "on")
    private val disabled = setOf("0", "false", "off")

    fun normalize(archive: CleanupPackage, context: GenerationContext): Boolean {
        val names = archive.parts.keys.filter { it.startsWith(prefix) }.toSet()
        if (names.isEmpty()) return false
        val related = leafTypes.keys.map { "$prefix$it.xml" }.toSet()
        if (names != related + setOf(glossary, glossaryRelationships)) return false
        val records = archive.root(contentTypes) ?: return false
        val parts = names - glossaryRelationships
        val declaredNames = parts.mapTo(mutableSetOf()) { "/$it" }
        val overrides = records.elements().filter { it.attribute("", "PartName") in declaredNames }
        if (records.name != QName(types, "Types") || overrides.size != parts.size ||
            overrides.map { it.attribute("", "PartName") }.toSet().size != parts.size || overrides.any { descriptor ->
                descriptor.name != QName(types, "Override") || descriptor.attributes.keys != setOf(QName("PartName"), QName("ContentType")) ||
                    !descriptor.blankLeaf() || descriptor.attribute("", "ContentType") != mimeTypes[descriptor.attribute("", "PartName")?.substringAfterLast('/')]
            }) return false
        val main = archive.root(mainRelationships) ?: return false
        val owned = main.elements().filter { it.attribute("", "Type") == "$office/glossaryDocument" }
        val link = owned.singleOrNull()?.takeIf { it.relationship("glossaryDocument", "glossary/document.xml") } ?: return false
        val linkId = requireNotNull(link.attribute("", "Id"))
        if (main.name != QName(relationship, "Relationships") || main.elements().count { it.attribute("", "Id") == linkId } != 1) return false
        val links = archive.root(glossaryRelationships) ?: return false
        if (links.name != QName(relationship, "Relationships") || links.attributes.isNotEmpty() || !links.blankText() ||
            links.elements().size != leafTypes.size || links.elements().map { it.attribute("", "Id") }.distinct().size != leafTypes.size ||
            !leafTypes.keys.all { kind -> links.elements().count { it.relationship(kind, "$kind.xml") } == 1 }) return false
        for ((kind, expected) in leafTypes) {
            val root = archive.root("$prefix$kind.xml") ?: return false
            if (!root.isWord(expected) || root.descendants().any { node ->
                    context.checkActive()
                    node.name.namespaceURI == word && node.name.localPart in activeContent || node.attributes.keys.any { it.namespaceURI == office }
                }) return false
        }
        val catalog = archive.root(glossary) ?: return false
        val entries = catalog.one("docParts")?.elements() ?: return false
        if (!catalog.isWord("glossaryDocument") || !catalog.blankText() || catalog.elements().size != 1 || entries.size !in 1..64) return false
        val saved = linkedMapOf<String, String>()
        for (entry in entries) {
            context.checkActive()
            if (!entry.isWord("docPart") || !entry.completeChildren(setOf("docPartPr", "docPartBody"))) return false
            val properties = entry.one("docPartPr") ?: return false
            val key = properties.one("name")?.attribute(word, "val")?.takeIf(::bounded) ?: return false
            val body = entry.one("docPartBody") ?: return false
            if (body.elements().isEmpty() || body.elements().any { !it.isWord("p") } || !body.blankText() ||
                entry.descendants().any { node ->
                    context.checkActive()
                    node.name.namespaceURI != word || node.name.localPart in activeContent || node.attributes.keys.any { it.namespaceURI == office }
                }) return false
            if (saved.put(key, body.printableText()) != null) return false
        }
        for (file in archive.parts.keys.filter { it.endsWith(".rels") && it != glossaryRelationships }) {
            val root = archive.root(file) ?: return false
            if (root.elements().any { it !== link && it.attribute("", "Target")?.lowercase()?.contains("glossary/") == true }) return false
        }
        data class Edit(val file: String, val owner: XmlElement, val control: XmlElement, val blocks: List<XmlElement>)
        val edits = mutableListOf<Edit>()
        for (file in archive.parts.keys.filter { it.startsWith("word/") && !it.startsWith(prefix) && it.endsWith(".xml") }) {
            val root = archive.root(file) ?: continue
            if (root.name.namespaceURI != word || root.name.localPart !in stories) continue
            for (owner in root.descendants()) {
                context.checkActive()
                if (owner.attributes.any { it.key.namespaceURI == office && it.value == linkId && file == "word/document.xml" }) return false
                for (control in owner.elements().filter { it.isWord("sdt") }) {
                    val properties = control.one("sdtPr") ?: continue
                    val placeholder = properties.one("placeholder") ?: continue
                    val replacement = qualifiedContent(owner, control, properties, placeholder, saved, context) ?: return false
                    edits += Edit(file, owner, control, replacement)
                }
            }
        }
        for ((file, owner, control, replacement) in edits.asReversed()) {
            val index = owner.children.indexOf(control)
            owner.children.removeAt(index)
            owner.children.addAll(index, replacement)
            archive.touch(file)
        }
        for (descriptor in overrides) records.children.remove(descriptor)
        archive.touch(contentTypes)
        archive.unlink(mainRelationships, main, link, null, "Retained the saved visible Word glossary placeholders")
        for (part in parts) archive.remove(part, "Excluded an isolated Word building-block catalog from the PDF input")
        return true
    }

    private fun qualifiedContent(owner: XmlElement, control: XmlElement, properties: XmlElement, placeholder: XmlElement,
        saved: Map<String, String>, context: GenerationContext): List<XmlElement>? {
        if (!control.completeChildren(setOf("sdtPr", "sdtEndPr", "sdtContent")) ||
            !properties.completeChildren(placeholderProperties, controlDecorations) ||
            !placeholder.completeChildren(setOf("docPart"))) return null
        properties.elements().singleOrNull { it.name == controlColor }?.let { color ->
            if (!color.validValue() || color.attribute(word, "val")?.matches(Regex("[0-9a-fA-F]{6}|auto")) != true) return null
        }
        properties.elements().singleOrNull { it.name == controlAppearance }?.let { appearance ->
            if (!appearance.blankLeaf() || appearance.attributes.keys != setOf(QName(word15, "val")) ||
                appearance.attribute(word15, "val") !in setOf("boundingBox", "tags", "hidden")) return null
        }
        if (listOf("alias", "tag").any { name -> properties.one(name)?.validValue() == false }) return null
        properties.one("temporary")?.let { marker ->
            if (!marker.blankLeaf() || marker.attributes.isNotEmpty()) return null
        }
        val id = properties.one("id") ?: return null
        if (!id.validValue() || id.attribute(word, "val")?.toIntOrNull() == null) return null
        val reference = placeholder.one("docPart")?.takeIf { it.validValue() }?.attribute(word, "val") ?: return null
        val value = saved[reference] ?: return null
        val visible = properties.one("showingPlcHdr")
        if (visible == null) {
            // A plain wrapper in a table cell can hold saved content without showing its configured prompt.
            if (!owner.isWord("tc") || !properties.completeChildren(savedTableControlProperties)) return null
        } else if (!visible.blankLeaf() || visible.attributes.keys.any { it != QName(word, "val") } ||
            visible.attribute(word, "val") !in enabled) return null
        properties.one("text")?.let { if (!it.blankLeaf() || it.attributes.keys.any { attr -> attr != QName(word, "multiLine") } ||
            it.attribute(word, "multiLine") !in (enabled + disabled)) return null }
        properties.one("date")?.let { date ->
            if (properties.one("text") != null || date.attributes.keys.any { it != QName(word, "fullDate") } ||
                !date.blankText() || date.elements().map { it.name }.distinct().size != date.elements().size ||
                date.elements().any { it.name.namespaceURI != word || it.name.localPart !in dateMetadata || !it.validValue() }) return null
        }
        for (format in listOfNotNull(properties.one("rPr"), control.one("sdtEndPr"))) {
            if (format.attributes.isNotEmpty() || !format.blankText() || format.descendants().drop(1).any { node ->
                    context.checkActive()
                    node.name.namespaceURI != word || node.name.localPart !in passiveInsertionStyle || node.attributes.keys.any { it.namespaceURI != word }
                }) return null
        }
        val content = control.one("sdtContent") ?: return null
        val child = when {
            owner.isWord("p") -> "r"
            owner.isWord("tr") -> "tc"
            owner.name.namespaceURI == word && owner.name.localPart in setOf("body", "tc", "txbxContent", "hdr", "ftr") -> "p"
            else -> return null
        }
        if (content.attributes.isNotEmpty() || !content.blankText() || content.elements().size !in 1..64 ||
            content.elements().any { !it.isWord(child) } || content.descendants().any { node ->
                context.checkActive()
                node.name.namespaceURI == word && node.name.localPart in activeContent || node.attributes.keys.any { it.namespaceURI == office }
            }) return null
        val printed = content.printableText()
        if (visible == null && printed.isBlank() || visible != null && printed != value) return null
        return content.elements()
    }

    private fun XmlElement.relationship(kind: String, target: String): Boolean = name == QName(relationship, "Relationship") &&
        attributes.keys.all { it.namespaceURI.isEmpty() && it.localPart in setOf("Id", "Type", "Target", "TargetMode") } &&
        attribute("", "Id")?.let(::bounded) == true && attribute("", "Type") == "$office/$kind" && attribute("", "Target") == target &&
        attribute("", "TargetMode") in setOf(null, "Internal") && blankLeaf()

    private fun XmlElement.completeChildren(allowed: Set<String>, extensions: Set<QName> = emptySet()): Boolean =
        attributes.isEmpty() && blankText() && elements().map { it.name }.distinct().size == elements().size &&
            elements().all { it.name in extensions || it.name.namespaceURI == word && it.name.localPart in allowed }
    private fun XmlElement.printableText(): String = descendants().filter { it.isWord("t") }
        .flatMap { it.children.filterIsInstance<XmlText>() }.joinToString("") { it.text }
    private fun XmlElement.blankLeaf(): Boolean = elements().isEmpty() && blankText()
    private fun XmlElement.blankText(): Boolean = children.filterIsInstance<XmlText>().all { it.text.isBlank() }
    private fun XmlElement.validValue(): Boolean = attributes.keys == setOf(QName(word, "val")) && blankLeaf() && attribute(word, "val")?.let(::bounded) == true
    private fun XmlElement.one(name: String): XmlElement? = elements().singleOrNull { it.isWord(name) }
    private fun XmlElement.isWord(name: String): Boolean = this.name == QName(word, name)
    private fun bounded(text: String): Boolean = text.length in 1..1024 && text.isNotBlank() && text.none(Char::isISOControl)
}
