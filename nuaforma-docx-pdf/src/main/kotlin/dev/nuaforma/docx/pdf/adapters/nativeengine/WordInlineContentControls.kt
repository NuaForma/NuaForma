package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName

/** Retain the saved printable runs of qualified, unbound inline Word controls. */
internal object WordInlineContentControls {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val word14 = "http://schemas.microsoft.com/office/word/2010/wordml"
    private val checkboxName = QName(word14, "checkbox")
    private val flags = setOf(null, "0", "1", "false", "true", "off", "on")
    private val revisionIdentifier = Regex("[0-9A-Fa-f]{8}")
    private val themeFonts = setOf(null, "majorAscii", "minorAscii", "majorHAnsi", "minorHAnsi",
        "majorEastAsia", "minorEastAsia", "majorBidi", "minorBidi")

    fun normalizeSource(root: XmlElement, context: GenerationContext): Boolean {
        if (!root.word("document")) return false
        var changed = false
        for (paragraph in root.descendants().filter { it.word("p") }) {
            context.checkActive()
            for (control in paragraph.elements().filter { it.word("sdt") }) {
                val content = printableRuns(control) ?: continue
                val index = paragraph.children.indexOf(control)
                paragraph.children.removeAt(index)
                paragraph.children.addAll(index, content)
                changed = true
            }
        }
        return changed
    }

    private fun printableRuns(control: XmlElement): List<XmlElement>? {
        if (!container(control, setOf("sdtPr", "sdtEndPr", "sdtContent"))) return null
        val props = control.one("sdtPr") ?: return null
        val combo = props.one("comboBox")
        val checkbox = props.elements().singleOrNull { it.name == checkboxName }
        if ((combo == null) == (checkbox == null) ||
            !container(props, setOf("id", "rPr", "showingPlcHdr", "comboBox"), extension = checkboxName)) return null
        val id = props.one("id") ?: return null
        if (!leaf(id, setOf("val")) || id.attribute(word, "val")?.toIntOrNull() == null) return null
        props.one("showingPlcHdr")?.let {
            if (!leaf(it, setOf("val")) || it.attribute(word, "val") !in flags) return null
        }
        props.one("rPr")?.let { if (!insertionStyle(it)) return null }
        control.one("sdtEndPr")?.let { if (!leaf(it, emptySet())) return null }
        val body = control.one("sdtContent") ?: return null
        if (body.attributes.isNotEmpty() || !whitespace(body)) return null
        val runs = body.elements()
        if (runs.size !in 1..64 || runs.any { run ->
                !run.word("r") || !container(run, setOf("rPr", "t"), setOf("rsidR", "rsidRPr")) ||
                    run.attributes.values.any { !revisionIdentifier.matches(it) } || run.one("t") == null
            }) return null
        if (combo != null && !validChoices(combo)) return null
        if (checkbox != null && (props.one("showingPlcHdr") != null ||
                !WordCheckboxDisplay.preserveGlyph(checkbox, runs.singleOrNull() ?: return null))) return null
        return runs
    }

    private fun validChoices(combo: XmlElement): Boolean {
        if (!attributes(combo, setOf("lastValue")) || !whitespace(combo) ||
            combo.attribute(word, "lastValue")?.let { !bounded(it) } == true) return false
        val entries = combo.elements()
        return entries.size in 1..256 && entries.all {
            it.word("listItem") && leaf(it, setOf("displayText", "value")) &&
                it.attribute(word, "value")?.let(::bounded) == true &&
                it.attribute(word, "displayText")?.let { label -> !bounded(label) } != true
        }
    }

    fun insertionStyle(node: XmlElement, savedBodyMetadata: Boolean = false): Boolean =
        container(node, setOf("rFonts", "sz", "szCs", "color", "lang")) &&
        node.elements().all { child ->
            if (child.word("rFonts")) leaf(child, setOf("ascii", "hAnsi", "eastAsia", "cs", "cstheme")) &&
                child.attributes.isNotEmpty() && child.attributes.values.all { it.isNotBlank() && bounded(it) } &&
                child.attribute(word, "cstheme") in themeFonts
            else when (child.name.localPart) {
                "color" -> leaf(child, if (savedBodyMetadata) setOf("val", "themeColor") else setOf("val")) &&
                    child.attribute(word, "val")?.matches(Regex("[0-9a-fA-F]{6}|auto")) == true &&
                    child.attribute(word, "themeColor")?.let(WordThemeColors::supportsBorderRole) != false
                "lang" -> leaf(child, setOf("val", "eastAsia", "bidi")) && child.attributes.values.all { value ->
                    value.matches(Regex("[A-Za-z0-9-]{1,35}")) || savedBodyMetadata && value == "es-ES_tradnl"
                }
                else -> leaf(child, setOf("val")) && child.attribute(word, "val")?.toIntOrNull() in 1..1638
            }
        }

    private fun bounded(text: String) = text.length <= 1024 && text.none(Char::isISOControl)

    private fun container(node: XmlElement, names: Set<String>, attributeNames: Set<String> = emptySet(),
                          extension: QName? = null): Boolean {
        val children = node.elements()
        return attributes(node, attributeNames) && whitespace(node) && children.all {
            it.name == extension || it.name.namespaceURI == word && it.name.localPart in names
        } &&
            children.map { it.name }.distinct().size == children.size
    }

    private fun leaf(node: XmlElement, names: Set<String>): Boolean =
        attributes(node, names) && node.elements().isEmpty() && whitespace(node)

    private fun attributes(node: XmlElement, names: Set<String>): Boolean =
        node.attributes.keys.all { it.namespaceURI == word && it.localPart in names }

    private fun whitespace(node: XmlElement) = node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }
    private fun XmlElement.one(name: String) = elements().singleOrNull { it.word(name) }
    private fun XmlElement.word(name: String) = this.name == QName(word, name)
}
