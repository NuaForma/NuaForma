package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import kotlin.math.abs

/** Qualifies omitted edge slots whose specified widths agree with the original physical grid. */
internal object WordTableOmittedGrid {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private data class EdgeWidth(val amount: Int, val percentage: Boolean, val source: XmlElement)

    fun validateSource(root: XmlElement, reject: (XmlElement, String) -> Nothing) {
        for (node in root.descendants().filter { it.name.namespaceURI == word && it.name.localPart == "trPr" }) {
            side(node, "Before", reject)
            side(node, "After", reject)
        }
    }

    fun read(properties: XmlElement?, widths: List<Float>, allowTrailingPercentage: Boolean = false,
             reject: (XmlElement, String) -> Nothing): Pair<Int, Int> {
        if (properties == null) return 0 to 0
        val (leading, before) = side(properties, "Before", reject)
        val (trailing, after) = side(properties, "After", reject)
        if (leading + trailing >= widths.size) reject(properties, "Omitted columns leave no table cells")
        before?.let { if (abs(it.amount / 20f - widths.take(leading).sum()) > .001f)
            reject(it.source, "Leading omission width differs from the declared table grid") }
        after?.let { width ->
            val trailingWidth = widths.takeLast(trailing).sum()
            if (width.percentage) {
                if (!allowTrailingPercentage || abs(width.amount - 5_000.0 * trailingWidth / widths.sum()) > .501)
                    reject(width.source, "Trailing omission percentage differs from the qualified fixed table grid")
            } else if (abs(width.amount / 20f - trailingWidth) > .001f) {
                reject(width.source, "Trailing omission width differs from the declared table grid")
            }
        }
        return leading to trailing
    }

    private fun side(properties: XmlElement, edge: String, reject: (XmlElement, String) -> Nothing): Pair<Int, EdgeWidth?> {
        fun node(name: String, allowed: Set<String>): XmlElement? {
            val entries = properties.elements().filter { it.name.localPart == name }
            if (entries.size > 1) reject(entries[1], "Duplicate table grid omission")
            val selected = entries.singleOrNull() ?: return null
            if (selected.name.namespaceURI != word || selected.elements().isNotEmpty() ||
                selected.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
                selected.attributes.keys.any { it.namespaceURI != word || it.localPart !in allowed })
                reject(selected, "Invalid table grid omission")
            return selected
        }

        val count = node("grid$edge", setOf("val"))?.let { value ->
            value.attribute(word, "val")?.toIntOrNull()?.takeIf { it in 0..15 }
                ?: reject(value, "Invalid omitted table-column count")
        } ?: 0
        val width = node("w$edge", setOf("type", "w"))?.let { value ->
            val type = value.attribute(word, "type")
            val percentage = edge == "After" && type == "pct"
            val maximum = if (percentage) 5_000 else 288_000
            val amount = value.attribute(word, "w")?.toIntOrNull()
            if ((!percentage && type != "dxa") || amount == null || amount !in 0..maximum || (count == 0) != (amount == 0))
                reject(value, "Omitted column width requires a matching physical grid edge")
            EdgeWidth(amount, percentage, value)
        }
        return count to width
    }
}
