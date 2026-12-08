package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfBorder
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfRunBorder
import javax.xml.namespace.QName

/** Source-shape guards for run scaling, baseline shifts, double strike and emphasis. */
internal object WordInactiveRunProperties {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val word14 = "http://schemas.microsoft.com/office/word/2010/wordml"
    private val names = setOf("dstrike", "w", "position", "em")
    private val zeroShadowParameters = setOf("blurRad", "dist", "dir", "sx", "sy", "kx", "ky")
        .associate { QName(word14, it) to "0" } + (QName(word14, "algn") to "none")

    fun validateSource(root: XmlElement, reject: (XmlElement, String) -> Nothing) {
        for (properties in root.descendants().filter { it.name.namespaceURI == word && it.name.localPart == "rPr" }) {
            if (root.name == QName(word, "numbering")) {
                val fills = properties.elements().filter { it.name == QName(word14, "textFill") }
                if (fills.size > 1) reject(fills[1], "Duplicate original Word numbering text fill")
                WordNumberingDisplayDefaults.validateSource(properties, reject)
                val effects = properties.elements().filter { it.name.localPart == "effect" }
                if (effects.size > 1) reject(effects[1], "Duplicate original Word numbering effect")
                for (effect in effects) {
                    val value = effect.attribute(word, "val")
                    if (effect.name != QName(word, "effect") || effect.attributes.keys != setOf(QName(word, "val")) ||
                        value.isNullOrBlank() || effect.elements().isNotEmpty() ||
                        effect.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) {
                        reject(effect, "Invalid original Word numbering effect")
                    }
                    if (value != "none") reject(effect, "Active Word numbering effects are not qualified")
                }
            }
            for (name in names) {
                val nodes = properties.elements().filter { it.name.localPart == name }
                if (nodes.size > 1) reject(nodes[1], "Duplicate inactive run property")
                nodes.forEach { validateShape(it, reject) }
            }
        }
    }

    /** JAXB boolean binding does not preserve Word's on/off aliases without canonicalization. */
    fun normalizeSource(root: XmlElement, reject: (XmlElement, String) -> Nothing): Boolean {
        validateSource(root, reject)
        var changed = removeCoincidentNumberShadows(root)
        for (properties in root.descendants().filter { it.name.namespaceURI == word && it.name.localPart == "rPr" }) {
            val baseline = properties.elements().singleOrNull { it.name.localPart == "position" }
            if (root.name == QName(word, "numbering") && baseline != null &&
                baseline.attribute(word, "val")?.toIntOrNull() == 0) {
                properties.children.remove(baseline)
                changed = true
            }
            if (root.name == QName(word, "numbering")) {
                if (WordNumberingDisplayDefaults.normalize(properties)) changed = true
                val effect = properties.elements().singleOrNull { it.name == QName(word, "effect") }
                if (effect != null) {
                    properties.children.remove(effect)
                    changed = true
                }
            }
            val emphasis = properties.elements().singleOrNull { it.name.localPart == "em" }
            if (emphasis != null && emphasis.attribute(word, "val") == "none") {
                properties.children.remove(emphasis)
                changed = true
            }
            for (node in properties.elements().filter { it.name.localPart == "dstrike" }) {
                val canonical = when (node.attribute(word, "val")) { "off" -> "false"; "on" -> "true"; else -> null }
                if (canonical != null) {
                    node.attributes[QName(word, "val")] = canonical
                    changed = true
                }
            }
        }
        return changed
    }

    private fun removeCoincidentNumberShadows(root: XmlElement): Boolean {
        if (root.name != QName(word, "numbering")) return false
        var changed = false
        for (level in root.descendants().filter { it.name == QName(word, "lvl") }) {
            val properties = level.elements().singleOrNull { it.name == QName(word, "rPr") } ?: continue
            val inks = properties.elements().filter { it.name == QName(word, "color") }
            val plainBlackInk = inks.singleOrNull()?.let { ink ->
                ink.attributes == mapOf(QName(word, "val") to "000000") && ink.elements().isEmpty() &&
                    ink.children.filterIsInstance<XmlText>().all { it.text.isBlank() }
            } == true
            val savedPaint = if (inks.isEmpty()) savedBlackNumberPaint(properties) else emptyList()
            if (!plainBlackInk && savedPaint.isEmpty()) continue
            val shadow = properties.elements().singleOrNull { it.name == QName(word14, "shadow") } ?: continue
            if (shadow.attributes != zeroShadowParameters ||
                shadow.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) continue
            val color = shadow.elements().singleOrNull() ?: continue
            if (color.name != QName(word14, "srgbClr") || color.attributes != mapOf(QName(word14, "val") to "000000") ||
                color.elements().isNotEmpty() || color.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) continue
            properties.children.remove(shadow)
            if (savedPaint.isNotEmpty()) {
                properties.children.removeAll(savedPaint.toSet())
                properties.children += XmlElement(QName(word, "color", "w"),
                    linkedMapOf(QName(word, "val", "w") to "000000"))
            }
            changed = true
        }
        return changed
    }

    private fun savedBlackNumberPaint(properties: XmlElement): List<XmlElement> {
        fun shape(node: XmlElement, name: String, attributes: Map<String, String> = emptyMap()): Boolean =
            node.name == QName(word14, name) && node.attributes == attributes.mapKeys { QName(word14, it.key) } &&
                node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }

        val fill = properties.elements().singleOrNull { it.name == QName(word14, "textFill") } ?: return emptyList()
        val solid = fill.elements().singleOrNull() ?: return emptyList()
        val rgb = solid.elements().singleOrNull() ?: return emptyList()
        if (!shape(fill, "textFill") || !shape(solid, "solidFill") ||
            !shape(rgb, "srgbClr", mapOf("val" to "000000")) || rgb.elements().isNotEmpty()) return emptyList()
        val outline = properties.elements().singleOrNull { it.name == QName(word14, "textOutline") } ?: return emptyList()
        if (!shape(outline, "textOutline", mapOf("w" to "0", "cap" to "rnd", "cmpd" to "sng", "algn" to "ctr")) ||
            outline.elements().size != 3) return emptyList()
        val (none, dash, join) = outline.elements()
        if (!shape(none, "noFill") || !shape(dash, "prstDash", mapOf("val" to "solid")) ||
            !shape(join, "bevel") || listOf(none, dash, join).any { it.elements().isNotEmpty() }) return emptyList()
        return listOf(outline, fill)
    }

    private fun validateShape(node: XmlElement, reject: (XmlElement, String) -> Nothing) {
        if (node.name.namespaceURI != word || node.name.localPart !in names ||
            node.attributes.keys.any { it.namespaceURI != word || it.localPart != "val" } ||
            node.elements().isNotEmpty() || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
            reject(node, "Invalid inactive run property structure")
        val raw = node.attribute(word, "val")
        if (node.name.localPart == "dstrike") {
            if (raw != null && raw !in setOf("0", "false", "off", "1", "true", "on"))
                reject(node, "Invalid original double-strike toggle")
        } else if (node.name.localPart == "em") {
            if (raw !in setOf("none", "dot", "comma", "circle", "underDot"))
                reject(node, "Invalid original emphasis mark")
        } else if (node.name.localPart == "position") {
            if (raw == null || !raw.matches(Regex("[+-]?[0-9]{1,10}")) || raw.toIntOrNull() == null)
                reject(node, "Invalid original run baseline position")
        } else if (raw == null || !raw.matches(Regex("[0-9]{1,6}")) || raw.toIntOrNull() !in 1..600)
            reject(node, "Invalid original horizontal text scale")
    }

    fun requireInactive(node: XmlElement, reject: (XmlElement, String) -> Nothing) {
        validateShape(node, reject)
        when (node.name.localPart) {
            "dstrike" -> if (node.attribute(word, "val") !in setOf("0", "false", "off"))
                reject(node, "Active double-strike is not qualified")
            "w" -> if (node.attribute(word, "val") != "100")
                reject(node, "Non-default horizontal text scaling is not qualified")
        }
    }

    fun runBorder(node: XmlElement, allowVisible: Boolean, reject: (XmlElement, String) -> Nothing): PdfRunBorder? {
        if (node.name != QName(word, "bdr") || node.attributes.keys.any {
                it.namespaceURI != word || it.localPart !in setOf("val", "color", "sz", "space", "frame", "shadow")
            } || node.elements().isNotEmpty() || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
            reject(node, "Unsupported run border properties")
        val kind = node.attribute(word, "val")
        val invisible = kind in setOf("none", "nil")
        if (!invisible && (!allowVisible || kind != "single"))
            reject(node, "Visible run borders require a single rule on ordinary body text")
        val size = node.attribute(word, "sz")
        val space = node.attribute(word, "space")
        val color = node.attribute(word, "color")
        if ((size != null && size.toIntOrNull() !in 0..96) ||
            (space != null && space.toIntOrNull() !in 0..31) ||
            (color != null && color != "auto" && !color.matches(Regex("[0-9A-Fa-f]{6}"))) ||
            listOf("frame", "shadow").any { node.attribute(word, it) !in setOf(null, "0", "1", "false", "true") })
            reject(node, "Invalid run border attributes")
        if (invisible) return null
        val eighths = size?.toIntOrNull()?.takeIf { it in 2..48 } ?: reject(node, "Run border width requires 2 to 48 eighths of a point")
        if (listOf("frame", "shadow").any { node.attribute(word, it) in setOf("1", "true") })
            reject(node, "Run border frames and shadows are not qualified")
        val rgb = color?.takeUnless { it == "auto" }?.toInt(16) ?: 0
        return PdfRunBorder(PdfBorder(eighths / 8f, PdfColor(rgb shr 16, rgb shr 8 and 255, rgb and 255)),
            space?.toFloatOrNull() ?: 0f)
    }

    fun baselinePosition(node: XmlElement, reject: (XmlElement, String) -> Nothing): Float {
        validateShape(node, reject)
        val value = node.attribute(word, "val")?.toIntOrNull()
        if (node.name.localPart != "position" || value !in -400..400)
            reject(node, "Word baseline position must be within 200 points")
        return requireNotNull(value) / 2f
    }

    fun horizontalScale(node: XmlElement, reject: (XmlElement, String) -> Nothing): Float {
        validateShape(node, reject)
        val value = node.attribute(word, "val")?.toIntOrNull()
        if (node.name.localPart != "w" || value == null || value !in 1..600)
            reject(node, "Horizontal text scale must be between 1 and 600 percent")
        return value / 100f
    }

}
