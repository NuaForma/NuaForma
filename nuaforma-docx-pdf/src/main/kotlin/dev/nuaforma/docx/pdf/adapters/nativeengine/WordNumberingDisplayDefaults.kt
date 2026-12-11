package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName

/** Accept only Word's saved defaults that contribute no marker paint or nondefault typography. */
internal object WordNumberingDisplayDefaults {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val word14 = "http://schemas.microsoft.com/office/word/2010/wordml"
    private val kinds = setOf("glow", "reflection", "scene3d", "props3d", "numForm", "numSpacing",
        "stylisticSets", "cntxtAlts", "specVanish")
    private val transparentReflection = setOf("blurRad", "stA", "stPos", "endA", "endPos", "dist",
        "dir", "fadeDir", "sx", "sy", "kx", "ky").associateWith { "0" } + ("algn" to "none")

    fun validateSource(properties: XmlElement, reject: (XmlElement, String) -> Nothing) {
        val defaults = properties.elements().filter { it.name.localPart in kinds }.groupBy { it.name.localPart }
        for ((name, declarations) in defaults) {
            if (declarations.size > 1) reject(declarations[1], "Duplicate original Word numbering display setting")
            val node = declarations.single()
            val namespace = if (name == "specVanish") word else word14
            if (node.name.namespaceURI != namespace) reject(node, "Invalid numbering display setting namespace")
        }
    }

    fun normalize(properties: XmlElement): Boolean {
        val elements = properties.elements()
        val scene = elements.singleOrNull { it.name == QName(word14, "scene3d") }
        val material = elements.singleOrNull { it.name == QName(word14, "props3d") }
        val flatMaterial = material?.let {
            leaf(it, "props3d", mapOf("extrusionH" to "0", "contourW" to "0", "prstMaterial" to "none"))
        } == true
        // Word paints this view as flat glyph outlines. Preserve the same label as searchable text.
        val flatScene = flatMaterial && scene?.let(::isFlatFrontScene) == true
        val defaults = elements.filter { node ->
            if (node.name == QName(word, "specVanish")) {
                node.attributes == mapOf(QName(word, "val") to "0") && node.elements().isEmpty() && noText(node)
            } else when (node.name.localPart) {
                "glow" -> shape(node, "glow", mapOf("rad" to "0")) &&
                    node.elements().singleOrNull()?.let { leaf(it, "srgbClr", mapOf("val" to "000000")) } == true
                "reflection" -> leaf(node, "reflection", transparentReflection)
                "scene3d" -> flatScene && node === scene
                "props3d" -> flatMaterial && node === material && (scene == null || flatScene)
                "numForm", "numSpacing" -> leaf(node, node.name.localPart, mapOf("val" to "default"))
                "stylisticSets" -> leaf(node, "stylisticSets")
                "cntxtAlts" -> leaf(node, "cntxtAlts", mapOf("val" to "0"))
                else -> false
            }
        }
        return properties.children.removeAll(defaults.toSet())
    }

    private fun isFlatFrontScene(scene: XmlElement): Boolean {
        if (!shape(scene, "scene3d") || scene.elements().size != 2) return false
        val (camera, lightRig) = scene.elements()
        return leaf(camera, "camera", mapOf("prst" to "orthographicFront")) &&
            shape(lightRig, "lightRig", mapOf("rig" to "threePt", "dir" to "t")) &&
            lightRig.elements().singleOrNull()?.let { leaf(it, "rot", mapOf("lat" to "0", "lon" to "0", "rev" to "0")) } == true
    }

    private fun leaf(node: XmlElement, name: String, attributes: Map<String, String> = emptyMap()): Boolean =
        shape(node, name, attributes) && node.elements().isEmpty()

    private fun shape(node: XmlElement, name: String, attributes: Map<String, String> = emptyMap()): Boolean =
        node.name == QName(word14, name) && node.attributes == attributes.mapKeys { QName(word14, it.key) } && noText(node)

    private fun noText(node: XmlElement): Boolean = node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }
}
