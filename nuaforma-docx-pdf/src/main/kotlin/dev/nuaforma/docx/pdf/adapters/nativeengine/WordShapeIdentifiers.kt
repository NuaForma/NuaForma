package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText

/** Validate the saved shape IDs and qualified editor preferences without changing existing VML objects. */
internal class WordShapeIdentifiers(private val context: GenerationContext) {
    private val office = "urn:schemas-microsoft-com:office:office"
    private val vml = "urn:schemas-microsoft-com:vml"
    private val pointInset = Regex("(?:[0-9]{1,3}(?:\\.[0-9]{1,4})?|\\.[0-9]{1,4})pt")
    private val menuRgb = Regex("#[0-9A-Fa-f]{6}")
    private val menuNames = setOf("black", "white", "red", "green", "blue", "yellow", "gray", "silver",
        "maroon", "purple", "fuchsia", "lime", "olive", "navy", "teal", "aqua")

    fun validate(root: XmlElement, noLegacyBandShapes: () -> Boolean, reject: () -> Nothing) {
        if (root.attributes.isNotEmpty() || !whitespace(root)) reject()
        val seen = mutableSetOf<String>()
        for (child in root.elements()) {
            context.checkActive()
            if (child.name.namespaceURI != office || !seen.add(child.name.localPart)) reject()
            when (child.name.localPart) {
                "shapedefaults" -> {
                    attributes(child, setOf("spidmax"), reject)
                    val children = child.elements()
                    if (children.size > 1) reject()
                    children.singleOrNull()?.let { preference ->
                        if (preference.name.namespaceURI == vml && preference.name.localPart == "textbox") {
                            textboxInsets(preference, reject)
                            if (!noLegacyBandShapes()) reject()
                        } else strokeMenu(preference, reject)
                    }
                    child.attribute("", "spidmax")?.let { if (!identifier(it)) reject() }
                }
                "shapelayout" -> {
                    attributes(child, emptySet(), reject)
                    if (child.elements().size > 1) reject()
                    for (map in child.elements()) {
                        if (map.name.namespaceURI != office || map.name.localPart != "idmap") reject()
                        attributes(map, setOf("data"), reject)
                        if (map.elements().isNotEmpty()) reject()
                        map.attribute("", "data")?.let { data ->
                            if (data.length > 703) reject()
                            val ids = data.split(',')
                            if (ids.size > 64 || ids.any { !identifier(it) } || ids.map { it.toLong() }.distinct().size != ids.size) reject()
                        }
                    }
                }
                else -> reject()
            }
        }
    }

    private fun textboxInsets(node: XmlElement, reject: () -> Nothing) {
        if (!whitespace(node) || node.elements().isNotEmpty() || node.attributes.size != 1) reject()
        val values = node.attribute("", "inset")?.split(',') ?: reject()
        if (values.size != 4 || values.any { !pointInset.matches(it) || it.removeSuffix("pt").toDouble() !in 0.0..144.0 }) reject()
    }

    private fun strokeMenu(node: XmlElement, reject: () -> Nothing) {
        if (node.name.namespaceURI != office || node.name.localPart != "colormenu" || node.elements().isNotEmpty()) reject()
        attributes(node, setOf("strokecolor"), reject)
        val color = node.attribute("", "strokecolor") ?: reject()
        if (color !in menuNames && !menuRgb.matches(color)) reject()
    }

    private fun attributes(node: XmlElement, names: Set<String>, reject: () -> Nothing) {
        if (!whitespace(node) || node.attributes.keys.any {
            !(it.namespaceURI.isEmpty() && it.localPart in names || it.namespaceURI == vml && it.localPart == "ext")
        } || node.attribute(vml, "ext") !in setOf(null, "edit")) reject()
    }

    private fun identifier(value: String) = value.matches(Regex("[0-9]{1,10}")) && value.toLongOrNull() in 0L..2_147_483_647L

    private fun whitespace(node: XmlElement) = node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }
}
