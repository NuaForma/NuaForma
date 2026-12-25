package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import java.util.Locale
import javax.xml.namespace.QName

/** Resolve explicit script theme roles in the regular and high-ANSI run slots. */
internal object WordThemeScriptFonts {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private val localeTag = Regex("[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8}){0,3}")
    private val bidiRoles = setOf("majorBidi", "minorBidi")
    private val eastAsianRoles = setOf("majorEastAsia", "minorEastAsia")
    private val scriptRoles = bidiRoles + eastAsianRoles
    val latinAliases = setOf("majorHAnsi", "minorHAnsi", "majorAscii", "minorAscii")
    private val themeSlots = setOf("asciiTheme", "hAnsiTheme", "eastAsiaTheme", "cstheme")
    private val complexSlots = setOf(QName(word, "eastAsiaTheme"), QName(word, "cstheme"))
    private val explicitTextSlots = setOf("ascii", "hAnsi", "cs")
    private val latinThemeSlots = setOf(QName(word, "asciiTheme"), QName(word, "hAnsiTheme"))
    private val ordinaryScripts = setOf(Character.UnicodeScript.LATIN, Character.UnicodeScript.GREEK,
        Character.UnicodeScript.CYRILLIC, Character.UnicodeScript.ARABIC)

    fun usesThemeFonts(root: XmlElement, context: GenerationContext): Boolean = root.descendants().any { node ->
        context.checkActive()
        node.name == QName(word, "rFonts") && node.attributes.keys.any {
            it.namespaceURI == word && it.localPart in themeSlots
        }
    }

    fun usesScriptRole(root: XmlElement, context: GenerationContext, includeEastAsian: Boolean = true): Boolean {
        val roles = if (includeEastAsian) scriptRoles else bidiRoles
        return root.descendants().any { node ->
            context.checkActive()
            node.name == QName(word, "rFonts") &&
                (node.attribute(word, "asciiTheme") in roles || node.attribute(word, "hAnsiTheme") in roles)
        }
    }

    fun usesBidiRole(root: XmlElement, context: GenerationContext): Boolean = root.descendants().any { node ->
        context.checkActive()
        node.name == QName(word, "rFonts") && listOf("cstheme", "asciiTheme", "hAnsiTheme").any {
            node.attribute(word, it) in bidiRoles
        }
    }

    fun usesEastAsianRole(root: XmlElement, context: GenerationContext): Boolean = root.descendants().any { node ->
        context.checkActive()
        node.name == QName(word, "rFonts") && node.attribute(word, "eastAsiaTheme") in eastAsianRoles
    }

    fun dormantComplexDefaults(parts: Map<String, XmlElement>, context: GenerationContext): List<XmlElement> {
        val defaults = listOf("word/styles.xml", "word/stylesWithEffects.xml").mapNotNull { name ->
            parts[name]?.child("docDefaults")?.child("rPrDefault")?.child("rPr")?.child("rFonts")
        }.filter { fonts -> fonts.attributes.keys.any { it in complexSlots } }
        if (defaults.isEmpty() || defaults.any { fonts ->
                fonts.attribute(word, "cstheme") !in setOf(null, "majorBidi", "minorBidi") ||
                    fonts.attribute(word, "eastAsiaTheme") !in setOf(null, "majorEastAsia", "minorEastAsia", "majorHAnsi", "minorHAnsi")
            }) return emptyList()
        val inactive = parts.values.none { root ->
            root.descendants().any { node ->
                context.checkActive()
                node.name.namespaceURI == word && when (node.name.localPart) {
                    "rFonts" -> node.attributes.any { (key, value) ->
                        key in complexSlots && node !in defaults || key in latinThemeSlots && value in scriptRoles
                    }
                    "rPr" -> (node.enabled("rtl") || node.enabled("cs")) && !node.hasDirectComplexFont()
                    "r", "lvl" -> requiresOtherDefaultFont(node)
                    "fldSimple", "fldChar", "instrText", "sym" -> true
                    else -> false
                }
            }
        }
        return defaults.takeIf { inactive }.orEmpty()
    }

    fun removeDormantComplexSlots(defaults: List<XmlElement>) {
        for (font in defaults) font.attributes.keys.removeAll(complexSlots)
    }

    fun tableEastAsianAliasIsOverridden(paragraph: XmlElement, context: GenerationContext): Boolean =
        tableEastAsianSettingIsOverridden(paragraph, context) { properties ->
            val fonts = properties?.child("rFonts")
            val directRole = fonts?.attribute(word, "eastAsiaTheme")
            if (directRole == null) !fonts?.attribute(word, "eastAsia").isNullOrBlank()
            else directRole in setOf("majorEastAsia", "minorEastAsia")
        }

    fun tableEastAsianLanguageIsOverridden(paragraph: XmlElement, context: GenerationContext): Boolean =
        tableEastAsianSettingIsOverridden(paragraph, context, allowWesternEllipsis = true) { properties ->
            properties?.child("lang")?.attribute(word, "eastAsia")?.lowercase(Locale.ROOT) in setOf("zh-cn", "zh-tw", "ja-jp")
        }

    private fun tableEastAsianSettingIsOverridden(
        paragraph: XmlElement,
        context: GenerationContext,
        allowWesternEllipsis: Boolean = false,
        hasOverride: (XmlElement?) -> Boolean,
    ): Boolean =
        paragraph.descendants().none { node ->
            context.checkActive()
            node.name.namespaceURI == word && when (node.name.localPart) {
                "fldSimple", "fldChar", "instrText", "sym", "footnoteReference", "endnoteReference" -> true
                "r" -> {
                    val text = node.elements().filter { it.name == QName(word, "t") }
                        .flatMap { it.children.filterIsInstance<XmlText>() }
                    val properties = node.child("rPr")
                    val westernEllipsis = allowWesternEllipsis && properties?.child("rFonts")?.usesExplicitWesternFont() == true
                    val mayUseEastAsian = text.any { run ->
                        run.text.any { it.code > 0x7f && (it != '\u2026' || !westernEllipsis) }
                    }
                    mayUseEastAsian && !hasOverride(properties)
                }
                else -> false
            }
        }

    private fun XmlElement.usesExplicitWesternFont(): Boolean {
        val ascii = attribute(word, "ascii")
        val hint = attribute(word, "hint")
        return !ascii.isNullOrBlank() && ascii == attribute(word, "hAnsi") &&
            attributes.keys.none { it in latinThemeSlots } && (hint == null || hint == "default")
    }

    private fun requiresOtherDefaultFont(node: XmlElement): Boolean {
        val properties = node.child("rPr")
        val text = if (node.name.localPart == "lvl") node.child("lvlText")?.attribute(word, "val").orEmpty()
            else node.elements().filter { it.name == QName(word, "t") }
                .flatMap { it.children.filterIsInstance<XmlText>() }.joinToString("") { it.text }
        val inheritsComplexFont = properties?.hasDirectComplexFont() != true
        return text.codePoints().anyMatch { point ->
            val script = Character.UnicodeScript.of(point)
            point in 0x3000..0x303F || point in 0xFE10..0xFE6F || point in 0xFF00..0xFFEF ||
                Character.isLetter(point) && script !in ordinaryScripts ||
                (script == Character.UnicodeScript.ARABIC || Character.getDirectionality(point) == Character.DIRECTIONALITY_ARABIC_NUMBER) &&
                inheritsComplexFont
        }
    }

    private fun XmlElement.hasDirectComplexFont(): Boolean = child("rFonts")?.let { fonts ->
        explicitTextSlots.all { name ->
            fonts.attribute(word, name)?.let { it.isNotBlank() && it.length <= 128 && it.none(Char::isISOControl) } == true
        }
    } == true

    private fun XmlElement.enabled(name: String): Boolean =
        child(name)?.let { it.attribute(word, "val") in setOf(null, "true", "1", "on") } == true

    private fun XmlElement.child(local: String): XmlElement? =
        elements().singleOrNull { it.name == QName(word, local) }

    fun languages(settings: XmlElement?, reject: (XmlElement, String) -> Nothing): Map<String, Locale> =
        languages(settings, false, reject)

    fun languages(settings: XmlElement?, validateBaseLocale: Boolean,
                  reject: (XmlElement, String) -> Nothing): Map<String, Locale> {
        val nodes = settings?.elements().orEmpty().filter { it.name == QName(word, "themeFontLang") }
        if (nodes.size > 1) reject(nodes[1], "Duplicate theme font language settings")
        val node = nodes.singleOrNull() ?: return emptyMap()
        if (node.children.any { it !is XmlText || it.text.isNotBlank() } || node.attributes.keys.any {
                it.namespaceURI != word || it.localPart !in setOf("val", "bidi", "eastAsia")
            }) reject(node, "Invalid theme font language settings")
        if (validateBaseLocale && node.attribute(word, "val")?.let { !localeTag.matches(it) } == true)
            reject(node, "Invalid script theme font locale")
        return node.attributes.entries.filter { it.key.localPart != "val" }.associate { (key, value) ->
            if (!localeTag.matches(value)) reject(node, "Invalid script theme font locale")
            key.localPart to Locale.forLanguageTag(value)
        }
    }

    fun addRoles(family: XmlElement, kind: String, latin: String, languages: Map<String, Locale>,
        target: MutableMap<String, String>, reject: (XmlElement, String) -> Nothing) {
        val entries = family.elements().filter { it.name == QName(drawing, "font") }
        for ((role, setting) in listOf("Bidi" to "bidi", "EastAsia" to "eastAsia")) {
            val locale = languages[setting] ?: continue
            val script = when (locale.language) {
                "ar" -> "Arab".takeIf { role == "Bidi" }
                "he" -> "Hebr".takeIf { role == "Bidi" }
                "zh" -> when {
                    role != "EastAsia" -> null
                    locale.script in setOf("Hans", "Hant") -> locale.script
                    locale.country in setOf("CN", "SG") -> "Hans"
                    locale.country in setOf("HK", "MO", "TW") -> "Hant"
                    else -> null
                }
                "ja" -> "Jpan".takeIf { role == "EastAsia" }
                "ko" -> "Hang".takeIf { role == "EastAsia" }
                else -> null
            }
            if (script != null) {
                val matching = entries.filter { it.attribute("", "script") == script }
                if (matching.size > 1) reject(matching[1], "Duplicate script theme font")
                val selected = matching.singleOrNull() ?: continue
                val typeface = selected.attribute("", "typeface")
                if (selected.elements().isNotEmpty() || selected.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
                    selected.attributes.keys.any { it.namespaceURI.isNotEmpty() || it.localPart !in setOf("script", "typeface") } ||
                    typeface.isNullOrBlank() || typeface.length > 128 || typeface.any(Char::isISOControl))
                    reject(selected, "Invalid script theme font")
                target[kind + role] = typeface
            } else if (locale.language == "en" && locale.script in setOf("", "Latn")) {
                val default = family.elements().singleOrNull { it.name == QName(drawing, if (role == "Bidi") "cs" else "ea") }
                if (default?.attribute("", "typeface") == "") target[kind + role] = latin
            }
        }
    }
}
