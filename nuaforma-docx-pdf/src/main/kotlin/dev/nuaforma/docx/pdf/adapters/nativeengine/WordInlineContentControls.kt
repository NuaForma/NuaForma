package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName

/** Retain the saved printable contents of qualified, unbound Word controls. */
internal object WordInlineContentControls {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val word14 = "http://schemas.microsoft.com/office/word/2010/wordml"
    private const val relationship = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private val checkboxName = QName(word14, "checkbox")
    private val flags = setOf(null, "0", "1", "false", "true", "off", "on")
    private val revisionIdentifier = Regex("[0-9A-Fa-f]{8}")
    private val paragraphRevisions = setOf("rsidR", "rsidRPr", "rsidRDefault", "rsidP", "rsidDel")
    private val themeFonts = setOf(null, "majorAscii", "minorAscii", "majorHAnsi", "minorHAnsi",
        "majorEastAsia", "minorEastAsia", "majorBidi", "minorBidi")

    fun normalizeSource(root: XmlElement, context: GenerationContext): Boolean {
        if (!root.word("document")) return false
        var changed = false
        for (row in root.descendants().filter { it.word("tr") }) {
            context.checkActive()
            for (control in row.elements().filter { it.word("sdt") }) {
                val cell = printableCheckboxCell(control) ?: continue
                row.children[row.children.indexOf(control)] = cell
                changed = true
            }
        }
        for (owner in root.descendants().filter { it.word("p") || it.word("hyperlink") }) {
            context.checkActive()
            for (control in owner.elements().filter { it.word("sdt") }) {
                val content = printableRuns(control, insideLink = owner.word("hyperlink")) ?: continue
                val index = owner.children.indexOf(control)
                owner.children.removeAt(index)
                owner.children.addAll(index, content)
                changed = true
            }
        }
        return changed
    }

    private fun printableCheckboxCell(control: XmlElement): XmlElement? {
        if (!container(control, setOf("sdtPr", "sdtEndPr", "sdtContent"))) return null
        val props = control.one("sdtPr") ?: return null
        if (!container(props, setOf("id", "rPr"), extension = checkboxName)) return null
        val checkbox = props.elements().singleOrNull { it.name == checkboxName } ?: return null
        val id = props.one("id") ?: return null
        if (!leaf(id, setOf("val")) || id.attribute(word, "val")?.toIntOrNull() == null) return null
        props.one("rPr")?.let { if (!validInsertionStyle(it, savedBodyMetadata = false, allowWeight = true)) return null }
        control.one("sdtEndPr")?.let { if (!leaf(it, emptySet())) return null }
        val content = control.one("sdtContent") ?: return null
        if (!container(content, setOf("tc"))) return null
        val cell = content.one("tc") ?: return null
        if (!container(cell, setOf("tcPr", "p"))) return null
        val paragraph = cell.one("p") ?: return null
        val run = paragraph.one("r") ?: return null
        val children = paragraph.elements()
        if (!printableRun(run) || !whitespace(paragraph) || children.size > 2 ||
            children.any { !it.word("pPr") && it !== run } || paragraph.attributes.any { (name, value) ->
                !revisionIdentifier.matches(value) || when (name.namespaceURI) {
                    word -> name.localPart !in paragraphRevisions
                    word14 -> name.localPart !in setOf("paraId", "textId")
                    else -> true
                }
            }) return null
        return cell.takeIf { WordCheckboxDisplay.preserveGlyph(checkbox, run, requireMatchingState = true) }
    }

    private fun printableRuns(control: XmlElement, insideLink: Boolean): List<XmlElement>? {
        if (!container(control, setOf("sdtPr", "sdtEndPr", "sdtContent"))) return null
        val props = control.one("sdtPr") ?: return null
        val id = props.one("id") ?: return null
        if (!leaf(id, setOf("val")) || id.attribute(word, "val")?.toIntOrNull() == null) return null
        control.one("sdtEndPr")?.let { if (!leaf(it, emptySet())) return null }
        val body = control.one("sdtContent") ?: return null
        if (body.attributes.isNotEmpty() || !whitespace(body)) return null
        val runs = body.elements()

        if (container(props, setOf("id", "tag", "rPr"))) {
            val tag = props.one("tag")
            val insertion = props.one("rPr")
            if (tag != null && (insideLink || insertion != null || !leaf(tag, setOf("val")) ||
                    tag.attribute(word, "val")?.let { it.isNotBlank() && bounded(it) } != true)) return null
            // The insertion style governs future edits; every printed run keeps its stored properties.
            if (insertion != null && !validInsertionStyle(insertion, savedBodyMetadata = true, allowWeight = true)) return null
            return runs.takeIf { items -> items.size <= 64 && items.all { item ->
                if (tag != null) printableRun(item)
                else (!insideLink || !item.word("hyperlink")) && printableUntypedItem(item)
            } }
        }
        if (insideLink) return null

        val combo = props.one("comboBox")
        val checkbox = props.elements().singleOrNull { it.name == checkboxName }
        if ((combo == null) == (checkbox == null) ||
            !container(props, setOf("id", "rPr", "showingPlcHdr", "comboBox"), extension = checkboxName)) return null
        props.one("showingPlcHdr")?.let {
            if (!leaf(it, setOf("val")) || it.attribute(word, "val") !in flags) return null
        }
        props.one("rPr")?.let { if (!validInsertionStyle(it, savedBodyMetadata = false, allowWeight = checkbox != null)) return null }
        if (runs.size !in 1..64 || runs.any { !printableRun(it) }) return null
        if (combo != null && !validChoices(combo)) return null
        if (checkbox != null && (props.one("showingPlcHdr") != null ||
                !WordCheckboxDisplay.preserveGlyph(checkbox, runs.singleOrNull() ?: return null))) return null
        return runs
    }

    private fun printableUntypedItem(item: XmlElement): Boolean = when {
        item.word("proofErr") -> leaf(item, setOf("type")) && item.attribute(word, "type") in
            setOf("spellStart", "spellEnd", "gramStart", "gramEnd")
        item.word("hyperlink") -> whitespace(item) && item.attributes.keys.all {
            it.namespaceURI == relationship && it.localPart == "id" ||
                it.namespaceURI == word && it.localPart in setOf("anchor", "history", "tgtFrame")
        } && item.elements().let { it.size in 1..64 && it.all(::printableRun) }
        else -> printableRun(item, allowSavedPageBreak = true)
    }

    private fun printableRun(run: XmlElement, allowSavedPageBreak: Boolean = false): Boolean {
        val supported = if (allowSavedPageBreak) setOf("rPr", "t", "lastRenderedPageBreak") else setOf("rPr", "t")
        return run.word("r") && container(run, supported, setOf("rsidR", "rsidRPr")) &&
            run.attributes.values.all(revisionIdentifier::matches) && run.one("t") != null &&
            run.one("lastRenderedPageBreak")?.let { leaf(it, emptySet()) } != false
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
        validInsertionStyle(node, savedBodyMetadata, allowWeight = false)

    private fun validInsertionStyle(node: XmlElement, savedBodyMetadata: Boolean, allowWeight: Boolean): Boolean =
        container(node, setOf("rFonts", "sz", "szCs", "color", "lang") + if (allowWeight) setOf("b", "bCs") else emptySet()) &&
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
                "b", "bCs" -> leaf(child, setOf("val")) && child.attribute(word, "val") in flags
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
