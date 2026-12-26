package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import java.util.IdentityHashMap
import javax.xml.namespace.QName

/** Qualify inactive spacing and baseline alignment without inventing script-specific metrics. */
internal class WordAutomaticTextSpacing(private val context: GenerationContext) {
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val names = setOf("autoSpaceDE", "autoSpaceDN", "textAlignment")
    private val parenthesizedLatinWord = Regex("（[A-Za-z0-9]+）")
    private val footnoteWebAddress = Regex("https?://[A-Za-z0-9][A-Za-z0-9._-]*(?:/[A-Za-z0-9._/-]*)?")
    private val spacing = IdentityHashMap<XmlElement, MutableMap<String, Boolean>>()
    var japanesePunctuationCompression: XmlElement? = null
        private set
    var traditionalChinesePunctuationCompression: XmlElement? = null
        private set
    private data class Switch(val part: String, val parent: XmlElement, val node: XmlElement, val enabled: Boolean)

    fun normalize(parts: Map<String, XmlElement>, fieldText: (XmlElement) -> String? = { null },
        eastAsianLanguage: Boolean = false, allowJapanesePunctuation: Boolean = false,
        allowTraditionalChinesePunctuation: Boolean = false,
        failure: (String, XmlElement, String) -> NativeDocxReadException) {
        normalizePunctuationCompression(parts, fieldText, eastAsianLanguage,
            allowJapanesePunctuation, allowTraditionalChinesePunctuation, failure)
        val switches = mutableListOf<Switch>()
        for ((part, root) in parts) for (parent in root.descendants().filter { it.name.namespaceURI == word && it.name.localPart == "pPr" }) {
            val seen = mutableSetOf<String>()
            for (node in parent.elements().filter { it.name.namespaceURI == word && it.name.localPart in names }) {
                context.checkActive()
                val value = node.attribute(word, "val")
                val alignment = node.name.localPart == "textAlignment"
                val values = if (alignment) setOf("auto", "baseline", "top", "center", "bottom")
                    else setOf(null, "1", "0", "true", "false", "on", "off")
                if (!seen.add(node.name.localPart) || node.elements().isNotEmpty() ||
                    node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
                    node.attributes.keys.any { it.namespaceURI != word || it.localPart != "val" } ||
                    value !in values)
                    throw failure(part, node, if (alignment) "Unsupported paragraph text alignment" else "Invalid automatic text spacing switch")
                switches += Switch(part, parent, node, if (alignment) value == "auto" else value !in setOf("0", "false", "off"))
            }
        }
        val enabled = switches.firstOrNull { it.enabled && it.node.name.localPart != "textAlignment" }
        if (enabled != null && containsText(parts.values, fieldText, ::eastAsian))
            throw failure(enabled.part, enabled.node, "Automatic East Asian character spacing is not qualified for this text")
        val alignment = switches.firstOrNull { it.enabled && it.node.name.localPart == "textAlignment" }
        if (alignment != null && (WordAuthoringMetadata.containsComplexText(parts.values) ||
                containsText(parts.values, fieldText) { eastAsian(it) || complexScript(it) }))
            throw failure(alignment.part, alignment.node, "Automatic paragraph text alignment is not qualified for this text")
        val hasExplicitPosition = switches.any {
            it.node.name.localPart == "textAlignment" && it.node.attribute(word, "val") in setOf("top", "center", "bottom")
        }
        for (entry in switches) {
            context.checkActive()
            if (entry.node.name.localPart != "textAlignment") {
                spacing.getOrPut(entry.parent) { mutableMapOf() }[entry.node.name.localPart] = entry.enabled
            }
            // Keep explicit defaults when a child style can cancel an inherited vertical alignment.
            if (!hasExplicitPosition || entry.node.name.localPart != "textAlignment") entry.parent.children.remove(entry.node)
        }
    }

    fun explicitlyDisabled(properties: List<XmlElement>): Boolean = listOf("autoSpaceDE", "autoSpaceDN").all { name ->
        explicitlyDisabled(properties, name)
    }

    fun explicitlyDisabled(properties: List<XmlElement>, name: String): Boolean =
        properties.asReversed().firstNotNullOfOrNull { spacing[it]?.get(name) } == false

    // Fullwidth parentheses separate a Latin abbreviation from the adjacent Han text in Word.
    fun hasParenthesizedLatinWords(text: String): Boolean {
        val remaining = text.replace(parenthesizedLatinWord, "（）")
        return remaining.length < text.length && supportsSimplifiedChineseText(remaining)
    }

    fun supportsSimplifiedChineseText(text: String, allowCurlyQuotes: Boolean = false): Boolean =
        text.isNotEmpty() && text.all {
            simplifiedChineseCharacter(it) ||
                allowCurlyQuotes && WordEastAsianFontSelection.isFrameQuote(it.code)
        }

    fun supportsMixedChineseFootnote(text: String): Boolean {
        val withoutAddresses = text.replace(footnoteWebAddress, "A")
        return withoutAddresses.isNotEmpty() && withoutAddresses.withIndex().all { (index, char) ->
            simplifiedChineseCharacter(char) || asciiLetterOrDigit(char) ||
                char == '/' && withoutAddresses.getOrNull(index - 1)?.let(::asciiLetterOrDigit) == true &&
                    withoutAddresses.getOrNull(index + 1)?.let(::asciiLetterOrDigit) == true
        }
    }

    fun isFootnoteWebAddress(text: String): Boolean = footnoteWebAddress.matches(text)

    private fun simplifiedChineseCharacter(char: Char): Boolean =
        Character.UnicodeScript.of(char.code) == Character.UnicodeScript.HAN || char in "、。，：；（）"

    private fun asciiLetterOrDigit(char: Char): Boolean = char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9'

    private fun normalizePunctuationCompression(parts: Map<String, XmlElement>, fieldText: (XmlElement) -> String?,
        eastAsianLanguage: Boolean, allowJapanesePunctuation: Boolean, allowTraditionalChinesePunctuation: Boolean,
        failure: (String, XmlElement, String) -> NativeDocxReadException) {
        val part = "word/settings.xml"
        val settings = parts[part] ?: return
        val preferences = settings.elements().filter { it.name.namespaceURI == word && it.name.localPart == "characterSpacingControl" }
        val setting = preferences.firstOrNull() ?: return
        context.checkActive()
        val value = setting.attribute(word, "val")
        if (preferences.size != 1 || setting.attributes.size != 1 ||
            value !in setOf("doNotCompress", "compressPunctuation", "compressPunctuationAndJapaneseKana") ||
            setting.elements().isNotEmpty() || setting.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
            throw failure(part, preferences.getOrElse(1) { setting }, "Invalid Word punctuation compression setting")

        fun couldBeCompressed(text: String) = !supportsUniformAlignment(text) || text.any { it == '\u2329' || it == '\u232A' }
        if (value != "doNotCompress") {
            val eastAsianList = parts["word/numbering.xml"]?.descendants()?.any { node ->
                context.checkActive()
                node.name.namespaceURI == word && node.name.localPart == "lvlText" &&
                    node.attribute(word, "val")?.let(::couldBeCompressed) == true
            } == true
            // A saved list definition cannot affect typography if neither the stories nor their styles reference numbering.
            val usesSavedNumbering = eastAsianList && allowJapanesePunctuation && parts.any { (name, root) ->
                name != "word/numbering.xml" && root.descendants().any { node ->
                    context.checkActive()
                    node.name == QName(word, "numId") && node.attribute(word, "val") != "0"
                }
            }
            if (value == "compressPunctuation" && allowJapanesePunctuation && !usesSavedNumbering) {
                japanesePunctuationCompression = setting
            } else if (value == "compressPunctuation" && allowTraditionalChinesePunctuation) {
                traditionalChinesePunctuationCompression = setting
            } else if (value != "compressPunctuation" || eastAsianLanguage || eastAsianList ||
                WordAuthoringMetadata.containsComplexText(parts.values) || containsText(parts.values, fieldText, ::couldBeCompressed))
                throw failure(part, setting, "Active East Asian punctuation compression is not qualified")
        }
        settings.children.remove(setting)
    }

    private fun containsText(roots: Collection<XmlElement>, fieldText: (XmlElement) -> String?, matches: (String) -> Boolean): Boolean {
        val stories = setOf("document", "body", "hdr", "ftr", "footnotes", "endnotes")
        for (root in roots.filter { it.name.namespaceURI == word && it.name.localPart in stories }) for (node in root.descendants()) {
            context.checkActive()
            if (node.children.filterIsInstance<XmlText>().any { matches(it.text) }) return true
            if (node.name.namespaceURI == word && node.name.localPart == "fldSimple" && fieldText(node)?.let(matches) == true) return true
        }
        return false
    }

    fun supportsUniformAlignment(text: String): Boolean = !eastAsian(text) && !complexScript(text)

    private fun complexScript(text: String): Boolean {
        context.checkActive()
        return text.codePoints().anyMatch { code -> Character.isLetter(code) && Character.UnicodeScript.of(code) !in
            setOf(Character.UnicodeScript.LATIN, Character.UnicodeScript.GREEK, Character.UnicodeScript.CYRILLIC) }
    }

    private fun eastAsian(text: String): Boolean {
        context.checkActive()
        return text.codePoints().anyMatch { code ->
            Character.UnicodeScript.of(code) == Character.UnicodeScript.HAN ||
                code in 0x1100..0x11FF || code in 0x2E80..0xA4CF || code in 0xA960..0xA97F ||
                code in 0xAC00..0xD7FF || code in 0xF900..0xFAFF || code in 0xFE10..0xFE6F ||
                code in 0xFF00..0xFFEF || code in 0x16FE0..0x18DFF || code in 0x1AFF0..0x1B2FF || code in 0x1F200..0x1F2FF
        }
    }

}
