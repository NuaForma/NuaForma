package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText

/** A paragraph mark's highlight is editing formatting, not a background for its visible runs. */
internal object WordParagraphMark {
    private const val WORD = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val colors = setOf("none", "black", "blue", "cyan", "green", "magenta", "red", "yellow", "white",
        "darkBlue", "darkCyan", "darkGreen", "darkMagenta", "darkRed", "darkYellow", "darkGray", "lightGray")

    fun metricProperties(property: XmlElement, hebrewText: Boolean = false,
                         validate: (XmlElement, Boolean) -> Unit): XmlElement {
        val highlights = property.elements().filter { it.name.namespaceURI == WORD && it.name.localPart == "highlight" }
        val passiveScriptHint = if (hebrewText) hebrewMarkFonts(property) else null
        if (highlights.isEmpty() && passiveScriptHint == null) return property
        for (node in highlights) validate(node, highlights.size == 1 && node.attributes.size == 1 &&
            node.attribute(WORD, "val") in colors && node.elements().isEmpty() &&
            node.children.filterIsInstance<XmlText>().all { it.text.isBlank() })
        return XmlElement(property.name, property.attributes, property.namespaces).also { copy ->
            copy.children += property.children.filterNot { it in highlights }.map { child ->
                if (child === passiveScriptHint) {
                    val original = requireNotNull(passiveScriptHint)
                    val attributes = original.attributes.filterKeys { it.localPart != "hint" }.toMutableMap()
                    XmlElement(original.name, attributes, original.namespaces, original.children.toMutableList())
                } else child
            }
        }
    }

    /** In a nonempty Hebrew paragraph this equal-size, equal-weight mark hint updates editor state. */
    private fun hebrewMarkFonts(property: XmlElement): XmlElement? {
        val fields = property.elements().filterNot { it.name.namespaceURI == WORD && it.name.localPart == "highlight" }
        if (fields.size != 5 || fields.any { it.name.namespaceURI != WORD } ||
            fields.map { it.name.localPart }.toSet() != setOf("rFonts", "b", "bCs", "sz", "szCs")) return null
        val byName = fields.associateBy { it.name.localPart }
        fun value(name: String) = byName.getValue(name).attribute(WORD, "val")
        if (value("b") != value("bCs") || value("sz") != value("szCs")) return null
        val fonts = byName.getValue("rFonts")
        if (fonts.attributes.size != 2 || fonts.attribute(WORD, "hint") != "cs" ||
            fonts.attribute(WORD, "cs").isNullOrBlank()) return null
        return fonts
    }

}
