package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName

/** Retain the checkbox glyph and its effective saved font slot in the PDF source. */
internal object WordCheckboxDisplay {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val word14 = "http://schemas.microsoft.com/office/word/2010/wordml"
    private val booleanValues = setOf(null, "0", "1", "false", "true", "off", "on")
    private val hexCode = Regex("[0-9A-Fa-f]{4}")
    private val qualifiedGlyphs = setOf('\u2610', '\u2612')

    fun preserveGlyph(checkbox: XmlElement, run: XmlElement, requireMatchingState: Boolean = false): Boolean {
        if (checkbox.attributes.isNotEmpty() || !whitespace(checkbox)) return false
        val policy = checkbox.elements()
        val expected = setOf("checked", "checkedState", "uncheckedState")
        if (policy.size != expected.size || policy.map { it.name.localPart }.toSet() != expected ||
            policy.any { it.name.namespaceURI != word14 || it.elements().isNotEmpty() || !whitespace(it) }) return false
        val checked = policy.single { it.name.localPart == "checked" }
        if (checked.attributes.keys.any { it != QName(word14, "val") } || checked.attribute(word14, "val") !in booleanValues)
            return false
        val codes = policy.filter { it !== checked }.associate { state ->
            if (state.attributes.keys.any { it.namespaceURI != word14 || it.localPart !in setOf("val", "font") }) return false
            if (state.attribute(word14, "font")?.let(::isTypeface) != true) return false
            val glyph = state.attribute(word14, "val")?.takeIf(hexCode::matches)?.toInt(16)?.toChar() ?: return false
            state.name.localPart to glyph
        }
        val text = run.one("t") ?: return false
        val glyph = text.children.singleOrNull().let { it as? XmlText }?.text?.singleOrNull() ?: return false
        if (glyph !in codes.values || codes.values.any { it !in qualifiedGlyphs }) return false
        if (requireMatchingState) {
            val state = if (checked.attribute(word14, "val") in setOf("0", "false", "off")) "uncheckedState" else "checkedState"
            if (glyph != codes[state]) return false
        }
        val fonts = run.one("rPr")?.one("rFonts") ?: return false
        if (fonts.elements().isNotEmpty() || !whitespace(fonts) || fonts.attributes.keys.any {
                it.namespaceURI != word || it.localPart !in setOf("ascii", "hAnsi", "eastAsia", "cs", "hint")
            }) return false
        if (fonts.attributes.any { (name, value) -> name.localPart != "hint" && !isTypeface(value) }) return false
        val ascii = fonts.attribute(word, "ascii")
        val highAnsi = fonts.attribute(word, "hAnsi")
        if (ascii == null || ascii != highAnsi) return false
        val family = when (fonts.attribute(word, "hint")) {
            null, "default" -> highAnsi
            "eastAsia" -> fonts.attribute(word, "eastAsia") ?: return false
            else -> return false
        }
        fonts.attributes.clear()
        fonts.attributes[QName(word, "ascii", "w")] = family
        fonts.attributes[QName(word, "hAnsi", "w")] = family
        return true
    }

    private fun isTypeface(value: String) = value.isNotBlank() && value.length <= 128 && value.none(Char::isISOControl)
    private fun whitespace(node: XmlElement) = node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }
    private fun XmlElement.one(name: String) = elements().singleOrNull { it.name == QName(word, name) }
}
