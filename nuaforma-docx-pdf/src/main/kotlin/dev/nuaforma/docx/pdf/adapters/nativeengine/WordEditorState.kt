package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName

/** Validate saved Word Editor review decisions that do not change document content. */
internal object WordEditorState {
    private const val editor = "http://schemas.microsoft.com/office/intelligence/2020/intelligence"
    private const val extensions = "http://schemas.microsoft.com/office/2019/extlst"
    private const val editorGoals = "74B372B9-2EFF-4315-9A3F-32BA87CA82B1"
    private val containers = listOf("observations", "intelligenceSettings", "onDemandWorkflows")
    private val bookmarkName = Regex("_Int_[A-Za-z0-9_]{1,123}")
    private val hashCode = Regex("[A-Za-z0-9+/]{8,64}={0,2}")
    private val observationId = Regex("[A-Za-z0-9._-]{1,128}")

    fun validate(root: XmlElement, context: GenerationContext, reject: (XmlElement, String) -> Nothing) {
        val diagnostic = WordAuxiliaryParts.INTELLIGENCE_DIAGNOSTIC
        if (root.name != QName(editor, "intelligence") || root.attributes.isNotEmpty() || !root.blankText()) reject(root, diagnostic)
        var previous = -1
        for (child in root.elements()) {
            context.checkActive()
            val index = containers.indexOf(child.name.localPart)
            if (index <= previous || child.name.namespaceURI != editor || child.attributes.isNotEmpty() || !child.blankText())
                reject(child, "$diagnostic: invalid editor container")
            previous = index
            val entries = child.elements()
            if (entries.isEmpty()) continue
            when (child.name.localPart) {
                "observations" -> {
                    if (entries.size > 128) reject(child, "$diagnostic: too many saved observations")
                    for (entry in entries) {
                        context.checkActive()
                        if (!reviewDecision(entry)) reject(entry, "$diagnostic: unsupported saved review decision")
                    }
                }
                "intelligenceSettings" -> if (!savedGoals(entries)) reject(child, "$diagnostic: unsupported writing goals")
                else -> reject(child, "$diagnostic: unsupported editor workflow")
            }
        }
    }

    private fun reviewDecision(entry: XmlElement): Boolean {
        if (entry.name != QName(editor, "bookmark") || !entry.blankText() ||
            entry.attributes.keys.any { it.namespaceURI != editor || it.localPart !in setOf("bookmarkName", "invalidationBookmarkName", "hashCode", "id") } ||
            entry.value("bookmarkName")?.matches(bookmarkName) != true ||
            entry.value("invalidationBookmarkName")?.let { it.isNotEmpty() && !it.matches(bookmarkName) } == true ||
            entry.value("hashCode")?.matches(hashCode) != true || entry.value("id")?.matches(observationId) != true) return false
        val state = entry.elements().singleOrNull() ?: return false
        return state.name == QName(editor, "state") && state.leaf() &&
            state.attributes.keys == setOf(QName(editor, "type"), QName(editor, "value")) &&
            state.value("type") == "style" && state.value("value") in setOf("Rejected", "Reviewed")
    }

    private fun savedGoals(entries: List<XmlElement>): Boolean {
        val list = entries.singleOrNull() ?: return false
        if (list.name != QName(editor, "extLst") || list.attributes.isNotEmpty() || !list.blankText()) return false
        val extension = list.elements().singleOrNull() ?: return false
        if (extension.name != QName(extensions, "ext") || extension.attributes.keys != setOf(QName("uri")) ||
            !editorGoals.equals(extension.attribute("", "uri"), ignoreCase = true) || !extension.blankText()) return false
        val goals = extension.elements().singleOrNull() ?: return false
        return goals.name == QName(editor, "goals") && goals.leaf() &&
            goals.attributes.keys == setOf(QName(editor, "version"), QName(editor, "formality")) &&
            goals.value("version") == "1" && goals.value("formality") == "1"
    }

    private fun XmlElement.value(name: String) = attribute(editor, name)
    private fun XmlElement.blankText() = children.filterIsInstance<XmlText>().all { it.text.isBlank() }
    private fun XmlElement.leaf() = elements().isEmpty() && blankText()
}
