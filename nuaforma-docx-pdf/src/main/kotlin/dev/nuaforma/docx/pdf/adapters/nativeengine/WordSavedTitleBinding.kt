package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName

/** Use the formatted saved runs only when they exactly match the bound built-in document title. */
internal object WordSavedTitleBinding {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val shape = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
    private const val core = "http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
    private const val dublin = "http://purl.org/dc/elements/1.1/"
    private const val coreType = "http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties"
    private const val relations = "http://schemas.openxmlformats.org/package/2006/relationships"
    private const val coreId = "{6C3C8BC8-F283-45AE-878A-BAB7291924A1}"
    private val mapping = """xmlns:([A-Za-z_][A-Za-z0-9._-]{0,31})=(['"])([^'"\s]+)\2""".toRegex()
    private val revision = Regex("[0-9A-Fa-f]{8}")

    fun normalize(root: XmlElement, corePart: () -> XmlElement?, packageRelations: () -> XmlElement?, context: GenerationContext,
        reject: (XmlElement, String) -> Nothing): Boolean {
        if (root.name.namespaceURI != word || root.name.localPart !in setOf("hdr", "ftr")) return false
        val boundTitle by lazy { title(corePart(), packageRelations()) }
        var changed = false
        for (frame in root.descendants().filter { it.name == QName(shape, "txbx") }) {
            context.checkActive()
            val content = frame.one(word, "txbxContent") ?: continue
            val control = content.elements().singleOrNull()?.takeIf { it.name == QName(word, "sdt") } ?: continue
            val properties = control.one(word, "sdtPr") ?: continue
            val binding = properties.one(word, "dataBinding") ?: continue
            if (!bindsTitle(binding)) continue
            val paragraph = savedParagraph(control, properties) ?: reject(binding, "Unsupported saved document title control")
            val title = boundTitle ?: reject(binding, "The bound document title is missing or invalid")
            val saved = paragraph.elements().filter { it.name == QName(word, "r") }.joinToString("") { run ->
                requireNotNull(run.one(word, "t")).text()
            }
            if (saved != title) reject(binding, "The saved document title does not match the bound title")
            content.children[content.children.indexOf(control)] = paragraph
            changed = true
        }
        return changed
    }

    private fun bindsTitle(binding: XmlElement): Boolean {
        if (binding.attribute(word, "storeItemID")?.equals(coreId, ignoreCase = true) != true ||
            !leaf(binding, setOf("storeItemID", "prefixMappings", "xpath"))) return false
        val namespaces = binding.attribute(word, "prefixMappings")?.takeIf { it.length <= 512 }
            ?.trim()?.split(Regex("\\s+"))?.map { mapping.matchEntire(it) ?: return false } ?: return false
        if (namespaces.size != 2 || namespaces.map { it.groupValues[1] }.distinct().size != 2) return false
        val prefixes = namespaces.associate { it.groupValues[3] to it.groupValues[1] }
        val corePrefix = prefixes[core] ?: return false
        val titlePrefix = prefixes[dublin] ?: return false
        return binding.attribute(word, "xpath") == "/$corePrefix:coreProperties[1]/$titlePrefix:title[1]"
    }

    private fun title(corePart: XmlElement?, packageRelations: XmlElement?): String? {
        if (corePart?.name != QName(core, "coreProperties") || packageRelations?.name != QName(relations, "Relationships")) return null
        val relationship = packageRelations.elements().filter { it.attribute("", "Type") == coreType }.singleOrNull() ?: return null
        if (relationship.name != QName(relations, "Relationship") || relationship.attribute("", "Target") != "docProps/core.xml" ||
            relationship.attribute("", "TargetMode") != null || relationship.elements().isNotEmpty()) return null
        val title = corePart.one(dublin, "title") ?: return null
        return title.text().takeIf { title.attributes.isEmpty() && title.elements().isEmpty() && it.length in 1..4096 &&
            it.isNotBlank() && it.none(Char::isISOControl) }
    }

    private fun savedParagraph(control: XmlElement, properties: XmlElement): XmlElement? {
        if (!container(control, setOf("sdtPr", "sdtEndPr", "sdtContent")) ||
            !container(properties, setOf("rPr", "alias", "tag", "id", "dataBinding", "text"))) return null
        if (properties.one(word, "text")?.let { leaf(it, emptySet()) } != true ||
            properties.one(word, "id")?.let { leaf(it, setOf("val")) && it.attribute(word, "val")?.toIntOrNull() != null } != true ||
            control.one(word, "sdtEndPr")?.let { !leaf(it, emptySet()) } == true) return null
        for (name in listOf("alias", "tag")) if (properties.one(word, name)?.let { !leaf(it, setOf("val")) } == true) return null
        val insertion = properties.one(word, "rPr")
        if (insertion?.let { !container(it, setOf("caps", "color")) ||
                it.elements().any { child -> !leaf(child, if (child.name.localPart == "caps") setOf("val") else setOf("val", "themeColor")) }
            } == true) return null
        val content = control.one(word, "sdtContent")?.takeIf { container(it, setOf("p")) } ?: return null
        val paragraph = content.one(word, "p") ?: return null
        val children = paragraph.elements()
        if (!paragraph.text().isBlank() || children.count { it.name == QName(word, "pPr") } > 1 ||
            children.any { it.name !in setOf(QName(word, "pPr"), QName(word, "r")) }) return null
        val runs = children.filter { it.name == QName(word, "r") }
        return paragraph.takeIf { runs.size in 1..64 && runs.all { run ->
            run.attributes.all { (key, value) ->
                key.namespaceURI == word && key.localPart in setOf("rsidR", "rsidRPr") && revision.matches(value)
            } && children(run, setOf("rPr", "t")) && run.one(word, "t")?.let { text ->
                text.elements().isEmpty() && text.attributes.keys.all { it == QName("http://www.w3.org/XML/1998/namespace", "space") }
            } == true && insertion?.elements().orEmpty().all { active ->
                run.one(word, "rPr")?.one(word, active.name.localPart)?.let { stored ->
                    stored.attributes == active.attributes && stored.elements().isEmpty() && stored.text().isBlank()
                } == true
            }
        } }
    }

    private fun leaf(element: XmlElement, names: Set<String>) = element.elements().isEmpty() && element.text().isBlank() &&
        element.attributes.keys.all { it.namespaceURI == word && it.localPart in names }

    private fun container(element: XmlElement, names: Set<String>) = element.attributes.isEmpty() && children(element, names)

    private fun children(element: XmlElement, names: Set<String>): Boolean {
        val children = element.elements()
        return element.text().isBlank() && children.map { it.name }.distinct().size == children.size &&
            children.all { it.name.namespaceURI == word && it.name.localPart in names }
    }

    private fun XmlElement.one(namespace: String, local: String) = elements().singleOrNull { it.name == QName(namespace, local) }
    private fun XmlElement.text() = children.filterIsInstance<XmlText>().joinToString("") { it.text }
}
