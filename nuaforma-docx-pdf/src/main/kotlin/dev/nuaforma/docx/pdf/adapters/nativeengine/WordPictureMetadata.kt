package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName

/** Only known nonprinting picture metadata is omitted from this request's rendering view. */
internal object WordPictureMetadata {
    private const val A = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val PIC = "http://schemas.openxmlformats.org/drawingml/2006/picture"
    private const val A14 = "http://schemas.microsoft.com/office/drawing/2010/main"
    private const val SHADOW_FLAG = "{53640926-AAD7-44D8-BBD7-CCE9431645EC}"
    private const val DPI = "{28A0092B-C50C-407e-A947-70E740481C1C}"
    private const val WP = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private const val A16 = "http://schemas.microsoft.com/office/drawing/2014/main"
    private const val CREATION_URI = "{FF2B5EF4-FFF2-40B4-BE49-F238E27FC236}"
    private val drawingIdentifier = Regex("\\{[0-9A-Fa-f]{8}(?:-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}\\}")
    private const val DECORATIVE = "http://schemas.microsoft.com/office/drawing/2017/decorative"
    private const val DECORATIVE_URI = "{C183D7F6-B498-43B3-948B-1728B52AA6E4}"
    private const val SVG = "http://schemas.microsoft.com/office/drawing/2016/SVG/main"
    private const val SVG_URI = "{96DAC541-7B7A-43D3-8B79-37D633B846F1}"
    private val locks = setOf("noGrp", "noSelect", "noRot", "noChangeAspect", "noMove", "noResize", "noEditPoints",
        "noAdjustHandles", "noChangeArrowheads", "noChangeShapeType", "noCrop")
    private val booleans = setOf("0", "1", "false", "true")

    private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private val compressionStates = setOf("none", "email", "screen", "print", "hqprint")

    fun compressionState(name: QName, value: String): Boolean =
        name.namespaceURI.isEmpty() && name.localPart == "cstate" && value in compressionStates

    fun validateSource(root: XmlElement, reject: (XmlElement, String) -> Nothing) {
        if (root.name.namespaceURI != W || root.name.localPart !in setOf("document", "hdr", "ftr", "footnotes", "endnotes")) return
        for (node in root.descendants().filter { it.isName(WP, "docPr") || it.isName(PIC, "cNvPr") }) passivePropertyList(node, reject)
        for (node in root.descendants().filter { it.isName(PIC, "spPr") }) {
            inactiveShadowList(node, reject)
            WordFramePaint.passivePaintMetadata(node, reject)
        }
        for (node in root.descendants().filter { it.isName(PIC, "blipFill") }) requireFullStretch(node, reject)
        for (node in root.descendants().filter { it.isName(A, "blip") }) {
            val valid = node.attributes.all { (name, value) ->
                name.namespaceURI == R && name.localPart == "embed" || compressionState(name, value)
            }
            if (!valid) reject(node, "Unsupported original embedded image attribute or compression state")
            svgReference(node, reject)
        }
    }

    fun normalize(root: XmlElement, reject: (XmlElement, String) -> Nothing) {
        for (properties in root.elements().filter { it.isName(WP, "docPr") }) {
            passivePropertyList(properties, reject)?.let { properties.children.remove(it) }
        }
        val pictures = root.descendants().filter { it.isName(PIC, "pic") }.toList()
        for (picture in pictures) for (parent in picture.descendants().toList()) {
            when {
                parent.isName(PIC, "cNvPr") -> passivePropertyList(parent, reject)?.let { parent.children.remove(it) }
                parent.isName(PIC, "cNvPicPr") -> pictureLocks(parent, reject)
                parent.isName(PIC, "spPr") -> {
                    inactiveShadowList(parent, reject)?.let { parent.children.remove(it) }
                    val savedPaint = WordFramePaint.passivePaintMetadata(parent, reject)
                    parent.children.removeAll(savedPaint)
                    noFill(parent, picture.elements().none { it.isName(PIC, "style") }, reject)
                }
                parent.isName(A, "blip") -> localDpi(parent, reject)
            }
        }
    }

    private fun passivePropertyList(parent: XmlElement, reject: (XmlElement, String) -> Nothing): XmlElement? {
        val lists = parent.elements().filter { it.isName(A, "extLst") }
        for (list in lists) {
            val extensions = list.elements()
            val identifiers = extensions.map { it.attribute("", "uri")?.uppercase(java.util.Locale.ROOT) }
            if (identifiers.none { it == DECORATIVE_URI || it == CREATION_URI }) continue
            requireNode(list, lists.size == 1 && identifiers.size in 1..2 && identifiers.distinct().size == identifiers.size &&
                identifiers.all { it == DECORATIVE_URI || it == CREATION_URI } && list.attributes.isEmpty() &&
                list.children.filterIsInstance<XmlText>().all { it.text.isBlank() }, reject)
            for ((extension, identifier) in extensions.zip(identifiers)) {
                val flag = extension.elements().singleOrNull()
                val expected = if (identifier == CREATION_URI) QName(A16, "creationId") else QName(DECORATIVE, "decorative")
                requireNode(extension, extension.isName(A, "ext") && extension.attributes.size == 1 &&
                    extension.children.filterIsInstance<XmlText>().all { it.text.isBlank() } && flag?.name == expected, reject)
                requireNotNull(flag)
                val value = if (identifier == CREATION_URI) flag.attribute("", "id")?.let(drawingIdentifier::matches) == true
                    else flag.attribute("", "val") in booleans
                requireNode(flag, flag.attributes.size == 1 && value && empty(flag), reject)
            }
            return list
        }
        return null
    }

    fun requireFullStretch(fill: XmlElement, reject: (XmlElement, String) -> Nothing) {
        val extent = fill.elements().singleOrNull { it.isName(A, "stretch") }
            ?: reject(fill, "Missing or duplicate picture stretch")
        val rectangle = extent.elements().singleOrNull()
        if (extent.attributes.isNotEmpty() || extent.elements().size > 1 ||
            extent.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
            rectangle != null && !rectangle.isName(A, "fillRect"))
            reject(extent, "Unsupported picture stretch")
        if (rectangle != null && (rectangle.attributes.isNotEmpty() || !empty(rectangle)))
            reject(rectangle, "Inset image fill rectangles are not qualified")
    }

    private fun inactiveShadowList(parent: XmlElement, reject: (XmlElement, String) -> Nothing): XmlElement? {
        val lists = parent.elements().filter { it.isName(A, "extLst") }
        val candidates = lists.flatMap { list -> list.elements().map { list to it } }.filter { (_, entry) ->
            entry.attribute("", "uri")?.equals(SHADOW_FLAG, ignoreCase = true) == true ||
                entry.elements().any { it.isName(A14, "shadowObscured") }
        }
        if (candidates.isEmpty()) return null
        val list = candidates.first().first
        val hasEffects = parent.elements().any { it.isName(A, "effectLst") || it.isName(A, "effectDag") }
        val savedCasePair = candidates.size == 2 && !hasEffects && list.elements().size == 2 &&
            candidates.map { (_, entry) -> entry.attribute("", "uri") }.distinct().size == 2
        requireNode(list, lists.size == 1 && (candidates.size == 1 || savedCasePair) && list.attributes.isEmpty() &&
            list.children.filterIsInstance<XmlText>().all { it.text.isBlank() }, reject)
        for ((_, entry) in candidates) {
            val flag = entry.elements().singleOrNull()
            requireNode(entry, entry.isName(A, "ext") && entry.attributes.size == 1 &&
                entry.attribute("", "uri")?.equals(SHADOW_FLAG, ignoreCase = true) == true &&
                entry.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                flag != null && flag.isName(A14, "shadowObscured"), reject)
            requireNode(requireNotNull(flag), empty(flag) &&
                (flag.attributes.isEmpty() || !savedCasePair && flag.attributes.size == 1 && flag.attribute("", "val") in booleans), reject)
        }
        // The flag only controls occlusion of an existing shadow. Other extensions or effects still require support.
        return list.takeIf { list.elements().size == candidates.size && !hasEffects }
    }

    private fun pictureLocks(parent: XmlElement, reject: (XmlElement, String) -> Nothing) {
        val nodes = parent.elements().filter { it.isName(A, "picLocks") }
        for (node in nodes) {
            requireNode(node, nodes.size == 1 && empty(node) && node.attributes.all { (key, value) ->
                key.namespaceURI.isEmpty() && key.localPart in locks && value in booleans }, reject)
            parent.children.remove(node)
        }
    }

    private fun noFill(parent: XmlElement, hasNoPictureStyle: Boolean, reject: (XmlElement, String) -> Nothing) {
        val elements = parent.elements()
        val fills = elements.filter { it.isName(A, "noFill") }
        for (node in fills) {
            requireNode(node, fills.size == 1 && node.attributes.isEmpty() && empty(node), reject)
            parent.children.remove(node)
        }
        val lines = elements.filter { it.isName(A, "ln") }
        for (line in lines) {
            if (hasNoPictureStyle && line.attributes.isEmpty() && empty(line)) {
                requireNode(line, lines.size == 1, reject)
                parent.children.remove(line)
                continue
            }
            val children = line.elements()
            val fill = children.firstOrNull { it.isName(A, "noFill") } ?: continue
            if (children.any { it.name.namespaceURI != A || it.name.localPart !in invisibleLineElements }) continue
            requireNode(line, lines.size == 1 && children.map { it.name.localPart }.distinct().size == children.size &&
                line.attributes.all { (key, value) -> key.namespaceURI.isEmpty() && lineAttribute(key.localPart, value) } &&
                line.children.filterIsInstance<XmlText>().all { it.text.isBlank() }, reject)
            requireNode(fill, fill.attributes.isEmpty() && empty(fill), reject)
            for (child in children.filterNot { it === fill }) requireNode(child, invisibleLineDecoration(child), reject)
            parent.children.remove(line)
        }
    }

    private val invisibleLineElements = setOf("noFill", "miter", "headEnd", "tailEnd")

    private fun invisibleLineDecoration(node: XmlElement): Boolean {
        if (!empty(node)) return false
        return when (node.name.localPart) {
            "miter" -> node.attributes.all { (name, value) -> name.namespaceURI.isEmpty() && name.localPart == "lim" && value == "800000" }
            "headEnd", "tailEnd" -> node.attributes.all { (name, value) ->
                name.namespaceURI.isEmpty() && when (name.localPart) {
                    "type" -> value == "none"
                    "w", "len" -> value == "med"
                    else -> false
                }
            }
            else -> false
        }
    }

    private fun lineAttribute(name: String, value: String): Boolean = when (name) {
        "w" -> value.toLongOrNull()?.let { it in 0..20_116_800L } == true
        "cap" -> value in setOf("rnd", "sq", "flat")
        "cmpd" -> value in setOf("sng", "dbl", "thickThin", "thinThick", "tri")
        "algn" -> value in setOf("ctr", "in")
        else -> false
    }

    data class SvgReference(val relationship: String, private val list: XmlElement, private val extension: XmlElement) {
        fun consume(blip: XmlElement) {
            list.children.remove(extension)
            if (list.elements().isEmpty()) blip.children.remove(list)
        }
    }

    fun svgReference(blip: XmlElement, reject: (XmlElement, String) -> Nothing): SvgReference? {
        val lists = blip.elements().filter { it.isName(A, "extLst") }
        val extensions = lists.flatMap { list -> list.elements().map { list to it } }.filter { (_, entry) ->
            entry.attribute("", "uri")?.equals(SVG_URI, ignoreCase = true) == true ||
                entry.elements().any { it.isName(SVG, "svgBlip") }
        }
        if (extensions.isEmpty()) return null
        val (list, extension) = extensions.first()
        if (extensions.size != 1 || lists.size != 1 || list.attributes.isNotEmpty() ||
            list.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
            !extension.isName(A, "ext") || extension.attributes.size != 1 ||
            extension.attribute("", "uri")?.equals(SVG_URI, ignoreCase = true) != true ||
            extension.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
            reject(extension, "Invalid original SVG picture extension")
        val svg = extension.elements().singleOrNull()
        if (svg == null || !svg.isName(SVG, "svgBlip") || svg.attributes.size != 1 || !empty(svg))
            reject(svg ?: extension, "Invalid original embedded SVG reference")
        val relationship = svg.attribute(R, "embed")?.takeIf { it.isNotBlank() }
            ?: reject(svg, "An SVG picture requires an internal embedded reference")
        val fallback = blip.attribute(R, "embed")
        if (fallback.isNullOrBlank() || fallback == relationship)
            reject(blip, "An SVG picture requires a distinct embedded raster fallback")
        return SvgReference(relationship, list, extension)
    }

    private fun localDpi(parent: XmlElement, reject: (XmlElement, String) -> Nothing) {
        val lists = parent.elements().filter { it.isName(A, "extLst") }
        for (list in lists) {
            val extension = list.elements().singleOrNull() ?: continue
            // Unknown extensions remain in the source view and are rejected by the normal profile.
            if (!extension.isName(A, "ext") || extension.attribute("", "uri")?.equals(DPI, ignoreCase = true) != true) continue
            requireNode(list, lists.size == 1 && list.attributes.isEmpty() &&
                list.children.filterIsInstance<XmlText>().all { it.text.isBlank() }, reject)
            val dpi = extension.elements().singleOrNull()
            requireNode(extension, extension.attributes.size == 1 && extension.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                dpi != null && dpi.isName(A14, "useLocalDpi"), reject)
            requireNotNull(dpi)
            // An omitted val uses the standard's true default for this editing/compression flag.
            val supportedValue = dpi.attributes.isEmpty() || dpi.attributes.size == 1 && dpi.attribute("", "val") in booleans
            requireNode(dpi, supportedValue && empty(dpi), reject)
            parent.children.remove(list)
        }
    }

    private fun XmlElement.isName(namespace: String, local: String) = name.namespaceURI == namespace && name.localPart == local

    private fun empty(node: XmlElement) = node.elements().isEmpty() && node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }

    private fun requireNode(node: XmlElement, valid: Boolean, reject: (XmlElement, String) -> Nothing) {
        if (!valid) reject(node, "Invalid passive picture metadata: ${node.name.localPart.take(64)}")
    }

}
