package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName

/** Keep stored page-field runs inside Word's built-in page-number gallery controls. */
internal object WordPageNumberControls {
    private const val WORD = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val galleries = setOf("Page Numbers (Top of Page)", "Page Numbers (Bottom of Page)")
    private val referenceConsumers = setOf("fldSimple", "fldChar", "instrText", "delInstrText", "fldData", "altChunk", "subDoc")
    private val hiddenBookmark = Regex("_[A-Za-z][A-Za-z0-9_]{0,38}")
    private val flags = setOf(null, "0", "1", "false", "true", "off", "on")
    private val hexColor = Regex("[0-9A-Fa-f]{6}")
    private val hexByte = Regex("[0-9A-Fa-f]{2}")
    private val language = Regex("[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8}){0,6}")
    private val themeColors = setOf("dark1", "light1", "dark2", "light2", "accent1", "accent2", "accent3",
        "accent4", "accent5", "accent6", "hyperlink", "followedHyperlink", "background1", "text1", "background2", "text2")

    private class Unqualified : RuntimeException(null, null, false, false)

    private data class Replacement(val parent: XmlElement, val control: XmlElement, val content: XmlElement,
                                   val editorBookmarks: Set<XmlElement>)

    fun noReferenceConsumers(roots: Sequence<XmlElement>, context: GenerationContext): Boolean = roots.none { root ->
        root.descendants().any { node ->
            context.checkActive()
            node.name.namespaceURI == WORD && (node.name.localPart in referenceConsumers || node.isWord("hyperlink") && node.attribute(WORD, "anchor") != null)
        }
    }

    fun normalizeSource(root: XmlElement, mayOmitEditorBookmarks: () -> Boolean = { false }): Boolean {
        if (!root.isWord("hdr") && !root.isWord("ftr")) return false
        fun exclusiveBookmark(start: XmlElement, end: XmlElement): Boolean {
            if (!mayOmitEditorBookmarks()) return false
            val id = start.attribute(WORD, "id")
            val name = start.attribute(WORD, "name")
            return root.descendants().none { marker ->
                (marker.isWord("bookmarkStart") || marker.isWord("bookmarkEnd")) &&
                    marker !== start && marker !== end &&
                    (marker.attribute(WORD, "id") == id || marker.attribute(WORD, "name").equals(name, ignoreCase = true))
            }
        }
        var changed = normalizeChildren(root, inline = false, ::exclusiveBookmark)
        val cells = root.elements().asSequence().filter { it.isWord("tbl") }
            .flatMap { table -> table.elements().asSequence().filter { it.isWord("tr") } }
            .flatMap { row -> row.elements().asSequence().filter { it.isWord("tc") } }
        for (cell in cells) changed = normalizeChildren(cell, inline = false, ::exclusiveBookmark) || changed
        return changed
    }

    private fun normalizeChildren(parent: XmlElement, inline: Boolean,
                                  exclusiveBookmark: (XmlElement, XmlElement) -> Boolean): Boolean {
        var changed = false
        for (child in parent.elements()) {
            if (!inline && child.isWord("p")) {
                changed = normalizeChildren(child, inline = true, exclusiveBookmark) || changed
            } else if (child.isWord("sdt")) {
                changed = normalizeGallery(parent, child, inline, exclusiveBookmark) || changed
            }
        }
        return changed
    }

    private fun normalizeGallery(parent: XmlElement, control: XmlElement, inline: Boolean,
                                 exclusiveBookmark: (XmlElement, XmlElement) -> Boolean): Boolean {
        val replacements = mutableListOf<Replacement>()
        try {
            collectGallery(parent, control, inline, exclusiveBookmark, replacements)
        } catch (_: Unqualified) {
            // Leave unfamiliar controls in the source so the native reader diagnoses them in context.
            return false
        }
        for ((owner, original, content, editorBookmarks) in replacements) {
            val index = owner.children.indexOf(original)
            owner.children.removeAt(index)
            owner.children.addAll(index, content.children.filterNot { it in editorBookmarks })
        }
        return true
    }

    private fun collectGallery(parent: XmlElement, control: XmlElement, inline: Boolean,
                               exclusiveBookmark: (XmlElement, XmlElement) -> Boolean, replacements: MutableList<Replacement>) {
        val content = contentOf(control, inline)
        for (child in content.elements()) {
            if (child.isWord("p")) {
                for (nested in child.elements().filter { it.isWord("sdt") }) {
                    collectGallery(child, nested, inline = true, exclusiveBookmark, replacements)
                }
            } else if (child.isWord("sdt")) {
                collectGallery(content, child, inline, exclusiveBookmark, replacements)
            }
        }
        replacements += Replacement(parent, control, content, editorBookmarks(content, exclusiveBookmark))
    }

    private fun contentOf(control: XmlElement, inline: Boolean): XmlElement {
        val properties = control.elements().firstOrNull { it.isWord("sdtPr") } ?: throw Unqualified()
        val objectType = properties.elements().firstOrNull { it.isWord("docPartObj") } ?: throw Unqualified()
        val gallery = objectType.elements().firstOrNull { it.isWord("docPartGallery") } ?: throw Unqualified()
        if (gallery.attribute(WORD, "val") !in galleries) throw Unqualified()
        children(control, setOf("sdtPr", "sdtEndPr", "sdtContent"))
        children(properties, setOf("rPr", "id", "docPartObj"))
        val id = properties.elements().singleOrNull { it.isWord("id") } ?: throw Unqualified()
        leaf(id, setOf("val"))
        if (id.attribute(WORD, "val")?.toIntOrNull() == null) throw Unqualified()
        children(objectType, setOf("docPartGallery", "docPartUnique"))
        leaf(gallery, setOf("val"))
        objectType.elements().singleOrNull { it.isWord("docPartUnique") }?.let {
            leaf(it, setOf("val"))
            if (it.attribute(WORD, "val") !in flags) throw Unqualified()
        }
        properties.elements().singleOrNull { it.isWord("rPr") }?.let { runMetadata(it) }
        control.elements().singleOrNull { it.isWord("sdtEndPr") }?.let {
            children(it, setOf("rPr"))
            it.elements().singleOrNull()?.let { style -> runMetadata(style, endMarker = true) }
        }
        val result = control.elements().singleOrNull { it.isWord("sdtContent") }
            ?: throw Unqualified()
        val allowed = if (inline) setOf("r", "sdt", "fldSimple") else setOf("p", "sdt", "bookmarkStart", "bookmarkEnd")
        if (result.attributes.isNotEmpty() || result.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
            result.elements().isEmpty() || result.elements().any { it.name.namespaceURI != WORD || it.name.localPart !in allowed })
            throw Unqualified()
        return result
    }

    private fun editorBookmarks(content: XmlElement, exclusiveBookmark: (XmlElement, XmlElement) -> Boolean): Set<XmlElement> {
        val children = content.elements()
        val markers = children.filter { it.isWord("bookmarkStart") || it.isWord("bookmarkEnd") }
        if (markers.isEmpty()) return emptySet()
        if (children.size < 3 || markers.size != 2) throw Unqualified()
        val (start, end) = markers
        if (!start.isWord("bookmarkStart") || !end.isWord("bookmarkEnd") ||
            start !== children.first() || end !== children.last()) throw Unqualified()
        leaf(start, setOf("id", "name", "displacedByCustomXml"))
        leaf(end, setOf("id", "displacedByCustomXml"))
        val id = start.attribute(WORD, "id")
        val name = start.attribute(WORD, "name")
        if (id?.toIntOrNull()?.let { it >= 0 && it.toString() == id } != true || end.attribute(WORD, "id") != id ||
            name == null || !hiddenBookmark.matches(name) ||
            start.attribute(WORD, "displacedByCustomXml") != "prev" || end.attribute(WORD, "displacedByCustomXml") != "next" ||
            !exclusiveBookmark(start, end)) throw Unqualified()
        return markers.toSet()
    }

    private fun runMetadata(node: XmlElement, endMarker: Boolean = false) {
        val insertionProperties = setOf("rFonts", "rStyle", "sz", "szCs", "noProof", "lang")
        children(node, insertionProperties + if (endMarker) setOf("color", "b", "spacing") else setOf("color"))
        for (property in node.elements()) when (property.name.localPart) {
            "rFonts" -> {
                leaf(property, if (endMarker) setOf("ascii", "hAnsi", "eastAsiaTheme", "cstheme") else setOf("ascii", "hAnsi", "cstheme"))
                if (property.attributes.isEmpty() || property.attributes.values.any { it.isBlank() || it.length > 128 })
                    throw Unqualified()
                val scriptTheme = property.attribute(WORD, "cstheme")
                // Word can save this role for the insertion caret even when every retained run has its own formatting.
                if (!endMarker && scriptTheme != null && (scriptTheme != "minorHAnsi" ||
                        property.attribute(WORD, "ascii") == null || property.attribute(WORD, "ascii") != property.attribute(WORD, "hAnsi")))
                    throw Unqualified()
                if (endMarker && (property.attribute(WORD, "eastAsiaTheme") !in setOf(null, "majorHAnsi", "minorHAnsi", "majorEastAsia", "minorEastAsia") ||
                        property.attribute(WORD, "cstheme") !in setOf(null, "majorBidi", "minorBidi")))
                    throw Unqualified()
            }
            "color" -> {
                leaf(property, if (endMarker) setOf("val", "themeColor", "themeTint", "themeShade") else setOf("val", "themeColor"))
                val color = property.attribute(WORD, "val").orEmpty()
                val theme = property.attribute(WORD, "themeColor")
                if (endMarker) {
                    val transforms = listOfNotNull(property.attribute(WORD, "themeTint"), property.attribute(WORD, "themeShade"))
                    if (transforms.size > 1 || transforms.any { !hexByte.matches(it) } || transforms.isNotEmpty() && theme == null)
                        throw Unqualified()
                    if (color != "auto" && !hexColor.matches(color) || theme != null && theme !in themeColors)
                        throw Unqualified()
                } else if (!hexColor.matches(color) || theme != null) throw Unqualified()
            }
            "lang" -> {
                leaf(property, setOf("val", "eastAsia", "bidi"))
                if (property.attributes.isEmpty() || property.attributes.values.any { !language.matches(it) }) throw Unqualified()
            }
            "noProof", "b" -> {
                leaf(property, setOf("val"))
                if (property.attribute(WORD, "val") !in flags) throw Unqualified()
            }
            "spacing" -> {
                leaf(property, setOf("val"))
                if (property.attribute(WORD, "val")?.toIntOrNull() !in -200..200) throw Unqualified()
            }
            "rStyle" -> {
                leaf(property, setOf("val"))
                val value = property.attribute(WORD, "val")
                if (value.isNullOrBlank() || value.length > 128) throw Unqualified()
            }
            else -> {
                leaf(property, setOf("val"))
                if ((property.attribute(WORD, "val")?.toIntOrNull() ?: 0) <= 0)
                    throw Unqualified()
            }
        }
    }

    private fun children(node: XmlElement, names: Set<String>) {
        val properties = node.elements()
        if (node.attributes.isNotEmpty() || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
            properties.any { it.name.namespaceURI != WORD || it.name.localPart !in names } ||
            properties.map { it.name }.distinct().size != properties.size)
            throw Unqualified()
    }

    private fun leaf(node: XmlElement, names: Set<String>) {
        if (node.attributes.keys.any { it.namespaceURI != WORD || it.localPart !in names } ||
            node.elements().isNotEmpty() || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
            throw Unqualified()
    }

    private fun XmlElement.isWord(name: String): Boolean = this.name == QName(WORD, name)

}
