package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import java.util.Locale
import javax.xml.namespace.QName

/** Retain Word's saved formatting for qualified controls bound to local, built-in properties. */
internal object WordSavedPropertyBinding {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val shape = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
    private const val core = "http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
    private const val dublin = "http://purl.org/dc/elements/1.1/"
    private const val coreType = "http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties"
    private const val relations = "http://schemas.openxmlformats.org/package/2006/relationships"
    private const val coreId = "{6C3C8BC8-F283-45AE-878A-BAB7291924A1}"
    private const val extended = "http://schemas.openxmlformats.org/officeDocument/2006/extended-properties"
    private const val extendedType = "http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties"
    private const val extendedId = "{6668398D-A668-4E3E-A5EB-62B293D839F1}"
    private const val word15 = "http://schemas.microsoft.com/office/word/2012/wordml"
    private const val datastore = "http://schemas.openxmlformats.org/officeDocument/2006/customXml"
    private val datastorePart = Regex("(?i:customXml/itemProps[1-9][0-9]?\\.xml)")

    private data class Property(
        val id: String,
        val part: String,
        val relationship: String,
        val root: QName,
        val value: QName,
        val contentType: String,
    )
    private val titleProperty = Property(
        coreId, "docProps/core.xml", coreType, QName(core, "coreProperties"), QName(dublin, "title"),
        "application/vnd.openxmlformats-package.core-properties+xml",
    )
    private val companyProperty = Property(
        extendedId, "docProps/app.xml", extendedType, QName(extended, "Properties"), QName(extended, "Company"),
        "application/vnd.openxmlformats-officedocument.extended-properties+xml",
    )
    private val builtInProperties = listOf(titleProperty, companyProperty)
    private val bodyControlParents = setOf("body", "sdtContent", "p")
    private val contentTypesName = "http://schemas.openxmlformats.org/package/2006/content-types"
    private val insertionFormatting = setOf("rStyle", "rFonts", "caps", "color", "sz", "szCs", "rtl", "lang", "b", "bCs", "i", "iCs")
    private val mapping = """xmlns:([A-Za-z_][A-Za-z0-9._-]{0,31})=(['"])([^'"\s]+)\2""".toRegex()
    private val revision = Regex("[0-9A-Fa-f]{8}")

    fun normalize(root: XmlElement, corePart: () -> XmlElement?, packageRelations: () -> XmlElement?, context: GenerationContext,
        reject: (XmlElement, String) -> Nothing): Boolean {
        if (root.name.namespaceURI != word || root.name.localPart !in setOf("hdr", "ftr")) return false
        val boundTitle by lazy { propertyValue(titleProperty, corePart(), packageRelations())?.takeIf(String::isNotBlank) }
        var changed = false
        for (frame in root.descendants().filter { it.name == QName(shape, "txbx") }) {
            context.checkActive()
            val content = frame.one(word, "txbxContent") ?: continue
            val control = content.elements().singleOrNull()?.takeIf { it.name == QName(word, "sdt") } ?: continue
            val properties = control.one(word, "sdtPr") ?: continue
            val binding = properties.one(word, "dataBinding") ?: continue
            if (!binds(binding, titleProperty)) continue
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

    fun normalizeDocument(archive: CleanupPackage, context: GenerationContext,
        reject: (XmlElement, String) -> Nothing): Boolean {
        val part = "word/document.xml"
        val root = archive.root(part)?.takeIf { it.name == QName(word, "document") } ?: return false
        val body = root.one(word, "body") ?: return false
        val candidates = body.descendants().filter { parent ->
            context.checkActive()
            parent.name.namespaceURI == word && parent.name.localPart in bodyControlParents
        }.flatMap { parent ->
            parent.elements().asSequence().filter { it.name == QName(word, "sdt") }.map { parent to it }
        }.toList()
        val storeIds by lazy {
            archive.parts.keys.filter { datastorePart.matches(it) }.mapNotNull { name ->
                archive.root(name)?.attribute(datastore, "itemID")?.lowercase(Locale.ROOT)
            }.toSet()
        }
        var changed = false
        for ((parent, control) in candidates) {
            context.checkActive()
            val properties = control.one(word, "sdtPr") ?: continue
            val binding = properties.one(word, "dataBinding") ?: continue
            val property = builtInProperties.firstOrNull { binds(binding, it) } ?: continue
            if (property.id.lowercase(Locale.ROOT) in storeIds)
                reject(binding, "A built-in document property has a competing custom XML store")
            val saved = savedBodyContent(control, properties, inline = parent.name.localPart == "p")
                ?: reject(binding, "Unsupported saved document-property control")
            val value = propertyValue(property, archive.root(property.part), archive.root("_rels/.rels"))
                ?.takeIf { declaredPropertyType(property, archive.root("[Content_Types].xml")) }
                ?: reject(binding, "The bound document property is missing or invalid")
            if (!matchesSavedText(saved, properties, value))
                reject(binding, "Saved document-property text does not match the bound value or placeholder")
            val position = parent.children.indexOf(control)
            parent.children.removeAt(position)
            parent.children.addAll(position, saved)
            changed = true
        }
        if (changed) archive.touch(part)
        return changed
    }

    private fun declaredPropertyType(property: Property, types: XmlElement?): Boolean {
        if (types?.name != QName(contentTypesName, "Types")) return false
        val override = types.elements().filter { it.attribute("", "PartName") == "/${property.part}" }.singleOrNull()
        return override?.name == QName(contentTypesName, "Override") &&
            override.attribute("", "ContentType") == property.contentType
    }

    private fun matchesSavedText(saved: List<XmlElement>, properties: XmlElement, value: String): Boolean {
        val text = saved.asSequence().flatMap { it.descendants() }.filter { it.name == QName(word, "t") }
            .joinToString("") { it.text() }
        if (text.isBlank() || text.length > 4096 || text.any(Char::isISOControl)) return false
        val showingPlaceholder = properties.one(word, "showingPlcHdr")
            ?.let { it.attribute(word, "val") in setOf(null, "1", "on", "true") } == true
        return if (showingPlaceholder) value.isEmpty() && properties.one(word, "placeholder") != null else text == value
    }

    private fun savedBodyContent(control: XmlElement, properties: XmlElement, inline: Boolean): List<XmlElement>? {
        val elements = properties.elements()
        val placeholder = properties.one(word, "placeholder")
        val appearance = elements.singleOrNull { it.name == QName(word15, "appearance") }
        if (!container(control, setOf("sdtPr", "sdtEndPr", "sdtContent")) || properties.attributes.isNotEmpty() || !properties.text().isBlank() ||
            elements.map { it.name }.distinct().size != elements.size || elements.any { it !== appearance &&
                (it.name.namespaceURI != word || it.name.localPart !in setOf("rPr", "alias", "tag", "id", "dataBinding", "text", "placeholder", "showingPlcHdr")) } ||
            appearance?.let { !it.text().isBlank() || it.elements().isNotEmpty() ||
                it.attributes.keys != setOf(QName(word15, "val")) || it.attribute(word15, "val") !in setOf("boundingBox", "tags", "hidden") } == true ||
            properties.one(word, "text")?.let { leaf(it, emptySet()) } != true ||
            properties.one(word, "id")?.let { leaf(it, setOf("val")) && it.attribute(word, "val")?.toIntOrNull() != null } != true ||
            listOf("alias", "tag").any { name -> properties.one(word, name)?.let { !leaf(it, setOf("val")) } == true } ||
            properties.one(word, "showingPlcHdr")?.let { !leaf(it, setOf("val")) ||
                it.attribute(word, "val") !in setOf(null, "0", "1", "off", "on", "false", "true") } == true ||
            placeholder?.let { !container(it, setOf("docPart")) || it.one(word, "docPart")?.let { reference ->
                leaf(reference, setOf("val")) && reference.attribute(word, "val")?.let { v -> v.length in 1..128 && v.none(Char::isISOControl) } == true
            } != true } == true || !insertionOnly(properties.one(word, "rPr"))) return null
        val footer = control.one(word, "sdtEndPr")
        if (footer?.let { !container(it, setOf("rPr")) || !insertionOnly(it.one(word, "rPr")) } == true) return null
        val content = control.one(word, "sdtContent")?.takeIf { it.attributes.isEmpty() && it.text().isBlank() } ?: return null
        val saved = content.elements()
        if (inline) return saved.takeIf { it.size in 1..64 && it.all(::savedRun) }
        val paragraph = saved.singleOrNull()?.takeIf { it.name == QName(word, "p") && it.text().isBlank() } ?: return null
        val children = paragraph.elements()
        val runs = children.filter { it.name == QName(word, "r") }
        return saved.takeIf { children.count { it.name == QName(word, "pPr") } <= 1 &&
            children.all { it.name in setOf(QName(word, "pPr"), QName(word, "r")) } && runs.size in 1..64 && runs.all(::savedRun) }
    }

    private fun insertionOnly(properties: XmlElement?): Boolean = properties?.let { container(it, insertionFormatting) &&
        it.elements().all { child -> child.elements().isEmpty() && child.text().isBlank() && child.attributes.keys.all { key -> key.namespaceURI == word } }
    } ?: true

    private fun savedRun(run: XmlElement): Boolean = run.name == QName(word, "r") && run.attributes.all { (key, value) ->
        key.namespaceURI == word && key.localPart in setOf("rsidR", "rsidRPr") && revision.matches(value)
    } && children(run, setOf("rPr", "t")) && run.one(word, "t")?.let { text ->
        text.elements().isEmpty() && text.attributes.keys.all { it == QName("http://www.w3.org/XML/1998/namespace", "space") }
    } == true

    private fun binds(binding: XmlElement, property: Property): Boolean {
        if (binding.attribute(word, "storeItemID")?.equals(property.id, ignoreCase = true) != true ||
            !leaf(binding, setOf("storeItemID", "prefixMappings", "xpath"))) return false
        val namespaces = binding.attribute(word, "prefixMappings")?.takeIf { it.length <= 512 }
            ?.trim()?.split(Regex("\\s+"))?.map { mapping.matchEntire(it) ?: return false } ?: return false
        val expected = setOf(property.root.namespaceURI, property.value.namespaceURI)
        if (namespaces.size != expected.size || namespaces.map { it.groupValues[1] }.distinct().size != expected.size ||
            namespaces.map { it.groupValues[3] }.toSet() != expected) return false
        val prefixes = namespaces.associate { it.groupValues[3] to it.groupValues[1] }
        fun path(name: QName) = "${prefixes.getValue(name.namespaceURI)}:${name.localPart}[1]"
        return binding.attribute(word, "xpath") == "/${path(property.root)}/${path(property.value)}"
    }

    private fun propertyValue(property: Property, part: XmlElement?, packageRelations: XmlElement?): String? {
        if (part?.name != property.root || packageRelations?.name != QName(relations, "Relationships")) return null
        val relationship = packageRelations.elements().filter { it.attribute("", "Type") == property.relationship }.singleOrNull() ?: return null
        if (relationship.name != QName(relations, "Relationship") || relationship.attribute("", "Target") != property.part ||
            relationship.attribute("", "TargetMode") !in setOf(null, "Internal") || relationship.elements().isNotEmpty() ||
            !relationship.text().isBlank()) return null
        val matches = part.elements().filter { it.name == property.value }
        if (matches.size > 1) return null
        val value = matches.singleOrNull() ?: return ""
        return value.text().takeIf { value.attributes.isEmpty() && value.elements().isEmpty() && it.length <= 4096 && it.none(Char::isISOControl) }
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
