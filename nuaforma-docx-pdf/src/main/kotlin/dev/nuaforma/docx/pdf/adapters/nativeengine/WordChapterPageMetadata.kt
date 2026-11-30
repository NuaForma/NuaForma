package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import java.util.Locale

/** A saved chapter-number preference has no prefix to display without a possible heading. */
internal object WordChapterPageMetadata {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val separators = setOf(null, "hyphen", "period", "colon", "emDash", "enDash")
    private val allLevels = (1..9).toSet()
    private val builtInNames = allLevels.associateBy { "heading$it" }

    fun supportsSeparator(value: String?): Boolean = value in separators

    fun possibleLevels(parts: Collection<XmlElement>, context: GenerationContext): Set<Int> {
        val levels = mutableSetOf<Int>()
        for (root in parts) for (node in root.descendants()) {
            context.checkActive()
            if (node.name.namespaceURI != word) continue
            val level = when (node.name.localPart) {
                "outlineLvl" -> node.attribute(word, "val")?.toIntOrNull()?.takeIf { it in 0..8 }?.plus(1)
                "styleLink", "numStyleLink" -> return allLevels
                "style" -> builtInLevel(node.attribute(word, "styleId"))
                "pStyle" -> if (root.name.localPart == "numbering") return allLevels else builtInLevel(node.attribute(word, "val"))
                "name" -> builtInLevel(node.attribute(word, "val"))
                else -> null
            }
            if (level != null) levels += level
        }
        return levels
    }

    private fun builtInLevel(value: String?): Int? =
        value?.filterNot(Char::isWhitespace)?.lowercase(Locale.ROOT)?.let(builtInNames::get)
}
