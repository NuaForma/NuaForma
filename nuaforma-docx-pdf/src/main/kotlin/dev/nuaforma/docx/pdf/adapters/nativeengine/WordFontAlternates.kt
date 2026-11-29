package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import java.util.Locale
import javax.xml.namespace.QName

/** Resolve a single Word font-table alternate against the caller's configured fonts. */
internal object WordFontAlternates {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    fun read(root: XmlElement?, context: GenerationContext, reject: (XmlElement, String) -> Nothing): Map<String, String> {
        if (root == null) return emptyMap()
        val alternates = linkedMapOf<String, String>()
        val seen = mutableSetOf<String>()
        for (entry in root.elements().filter { it.name == QName(word, "font") }) {
            context.checkActive()
            val primary = entry.attribute(word, "name")?.takeIf { valid(it, 128) }
                ?: reject(entry, "Invalid font-table family")
            val key = primary.lowercase(Locale.ROOT)
            val aliases = entry.elements().filter { it.name == QName(word, "altName") }
            if (!seen.add(key) || aliases.size > 1) reject(entry, "Ambiguous Word alternate font declaration")
            val alias = aliases.singleOrNull() ?: continue
            val alternate = alias.attribute(word, "val")?.takeIf { valid(it, 31) }
            if (alternate == null || alias.attributes.keys != setOf(QName(word, "val")) ||
                alias.elements().isNotEmpty() || alias.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(alias, "Invalid Word alternate font family")
            if (!primary.equals(alternate, ignoreCase = true)) alternates[key] = alternate
        }
        return alternates
    }

    private fun valid(name: String, limit: Int): Boolean = name.length in 1..limit && name.isNotBlank() &&
        name == name.trim() && name.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
}
