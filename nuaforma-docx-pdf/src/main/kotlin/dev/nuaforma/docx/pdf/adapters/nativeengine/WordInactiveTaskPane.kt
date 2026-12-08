package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName

/** A hidden Office Store pane with no document bindings is editor metadata. */
internal object WordInactiveTaskPane {
    private const val folder = "word/webextensions/"
    private const val taskPane = "${folder}taskpanes.xml"
    private const val taskPaneLinks = "${folder}_rels/taskpanes.xml.rels"
    private const val addIn = "${folder}webextension1.xml"
    private const val packageLinks = "_rels/.rels"
    private const val typesPart = "[Content_Types].xml"
    private const val types = "http://schemas.openxmlformats.org/package/2006/content-types"
    private const val relationships = "http://schemas.openxmlformats.org/package/2006/relationships"
    private const val officeId = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val extensionRelationships = "http://schemas.microsoft.com/office/2011/relationships"
    private const val paneNamespace = "http://schemas.microsoft.com/office/webextensions/taskpanes/2010/11"
    private const val addInNamespace = "http://schemas.microsoft.com/office/webextensions/webextension/2010/11"
    private val referenceId = Regex("[A-Za-z_][A-Za-z0-9_.-]{0,63}")
    private val catalogId = Regex("[A-Za-z0-9]{1,64}")
    private val version = Regex("[0-9]{1,6}(\\.[0-9]{1,6}){0,3}")
    private val instanceId = Regex("\\{[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}\\}")

    fun normalize(archive: CleanupPackage, context: GenerationContext): Boolean {
        val members = archive.parts.keys.filter { it.startsWith(folder, ignoreCase = true) }.toSet()
        if (members != setOf(taskPane, taskPaneLinks, addIn)) return false
        val directory = archive.root(typesPart) ?: return false
        if (!directory.named(types, "Types")) return false
        val declared = mapOf(
            "/$taskPane" to "application/vnd.ms-office.webextensiontaskpanes+xml",
            "/$addIn" to "application/vnd.ms-office.webextension+xml",
        )
        val descriptors = directory.elements().filter { it.attribute("", "PartName")?.startsWith("/$folder", ignoreCase = true) == true }
        if (descriptors.size != declared.size || descriptors.map { it.attribute("", "PartName") }.toSet() != declared.keys ||
            descriptors.any { !it.named(types, "Override") || !it.leaf("PartName", "ContentType") ||
                it.attribute("", "ContentType") != declared[it.attribute("", "PartName")] }) return false

        val packageGraph = archive.root(packageLinks) ?: return false
        if (!packageGraph.named(relationships, "Relationships")) return false
        val paneOwners = packageGraph.elements().filter { it.attribute("", "Type") == "$extensionRelationships/webextensiontaskpanes" }
        val link = paneOwners.singleOrNull()?.takeIf { it.relationship("webextensiontaskpanes", taskPane) } ?: return false
        val ownerId = link.attribute("", "Id")
        if (packageGraph.elements().count { it.attribute("", "Id") == ownerId } != 1) return false
        val graph = archive.root(taskPaneLinks) ?: return false
        if (!graph.named(relationships, "Relationships") || graph.attributes.isNotEmpty() || !graph.noText()) return false
        val addInLink = graph.elements().singleOrNull()?.takeIf { it.relationship("webextension", "webextension1.xml") } ?: return false
        val paneRoot = archive.root(taskPane) ?: return false
        if (!paneRoot.named(paneNamespace, "taskpanes") || paneRoot.attributes.isNotEmpty() || !paneRoot.noText()) return false
        val pane = paneRoot.elements().singleOrNull() ?: return false
        if (!pane.named(paneNamespace, "taskpane") || !pane.attrs("dockstate", "visibility", "width", "row") ||
            !pane.noText() || pane.attribute("", "dockstate") !in setOf("left", "right") ||
            pane.attribute("", "visibility") !in setOf("0", "false") || pane.attribute("", "row") != "0" ||
            pane.attribute("", "width")?.toDoubleOrNull()?.let { it in 0.0..2048.0 } != true) return false
        val target = pane.elements().singleOrNull() ?: return false
        if (!target.named(paneNamespace, "webextensionref") || target.attributes.keys != setOf(QName(officeId, "id")) ||
            target.elements().isNotEmpty() || !target.noText() || target.attribute(officeId, "id") != addInLink.attribute("", "Id")) return false
        if (!isBoundlessStoreEntry(archive.root(addIn) ?: return false)) return false
        for (part in archive.parts.keys.filter { it.endsWith(".rels", ignoreCase = true) && it != taskPaneLinks }) {
            context.checkActive()
            val rels = archive.root(part) ?: return false
            if (rels.elements().any { other ->
                    other !== link && (other.attribute("", "Target")?.contains("webextensions", ignoreCase = true) == true ||
                        other.attribute("", "Type") in setOf("$extensionRelationships/webextension", "$extensionRelationships/webextensiontaskpanes"))
                }) return false
        }
        directory.children.removeAll(descriptors.toSet())
        archive.touch(typesPart)
        archive.unlink(packageLinks, packageGraph, link, null, "Removed the internal relationship to a hidden Office task pane")
        archive.remove(taskPane, "Excluded a hidden Office task pane with no document bindings from PDF conversion")
        archive.remove(addIn, "Excluded the hidden pane's Office Store metadata without loading it")
        return true
    }

    private fun isBoundlessStoreEntry(node: XmlElement): Boolean {
        if (!node.named(addInNamespace, "webextension") || !node.attrs("id") || !node.noText() ||
            node.attribute("", "id")?.matches(instanceId) != true) return false
        val items = node.elements()
        val expected = setOf("reference", "alternateReferences", "properties", "bindings", "snapshot")
        if (items.map { it.name.localPart }.toSet() != expected || items.size != expected.size ||
            items.any { it.name.namespaceURI != addInNamespace }) return false
        val main = items.single { it.name.localPart == "reference" }
        val alternates = items.single { it.name.localPart == "alternateReferences" }
        if (!isCatalogReference(main) || alternates.attributes.isNotEmpty() || !alternates.noText() ||
            alternates.elements().size > 4 || alternates.elements().any { !isCatalogReference(it) }) return false
        return items.filter { it.name.localPart in setOf("properties", "bindings", "snapshot") }.all { it.leaf() }
    }

    private fun isCatalogReference(node: XmlElement): Boolean =
        node.named(addInNamespace, "reference") && node.leaf("id", "version", "store", "storeType") &&
            node.attribute("", "storeType") == "OMEX" && node.attribute("", "id")?.matches(catalogId) == true &&
            node.attribute("", "version")?.matches(version) == true &&
            node.attribute("", "store")?.matches(Regex("[A-Za-z0-9_-]{0,32}")) == true

    private fun XmlElement.relationship(type: String, target: String): Boolean =
        named(relationships, "Relationship") && elements().isEmpty() && noText() &&
            attributes.keys.all { it.namespaceURI.isEmpty() && it.localPart in setOf("Id", "Type", "Target", "TargetMode") } &&
            attribute("", "Id")?.matches(referenceId) == true && attribute("", "Type") == "$extensionRelationships/$type" &&
            attribute("", "Target") == target && attribute("", "TargetMode") in setOf(null, "Internal")

    private fun XmlElement.named(namespace: String, local: String) = name == QName(namespace, local)

    private fun XmlElement.attrs(vararg names: String) = attributes.keys == names.mapTo(mutableSetOf()) { QName(it) }

    private fun XmlElement.noText() = children.filterIsInstance<XmlText>().all { it.text.isBlank() }

    private fun XmlElement.leaf(vararg names: String) = attrs(*names) && elements().isEmpty() && noText()
}
