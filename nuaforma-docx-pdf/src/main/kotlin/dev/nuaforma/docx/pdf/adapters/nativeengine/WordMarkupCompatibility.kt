package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.DiagnosticCodes
import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlNode
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import java.util.zip.ZipException
import javax.xml.namespace.QName

/** Select one representation for this bounded print consumer, before interpreting its text. */
internal class WordMarkupCompatibility(private val context: GenerationContext) {
    private val compatibility = "http://schemas.openxmlformats.org/markup-compatibility/2006"
    private val settings = QName("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "settings")
    private val document = QName(settings.namespaceURI, "document")
    private val header = QName(settings.namespaceURI, "hdr")
    private val footer = QName(settings.namespaceURI, "ftr")
    // The WPS namespace is matched as a literal QName. No connection is opened.
    @Suppress("kotlin:S5332")
    private val wpsLayoutVersion = QName("http://www.wps.cn/officeDocument/2013/wpsCustomData", "typoFeatureVersion")
    private val understood = setOf(
        "http://schemas.openxmlformats.org/wordprocessingml/2006/main",
        "http://schemas.openxmlformats.org/drawingml/2006/main",
        "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing",
        "http://schemas.openxmlformats.org/drawingml/2006/picture",
        "http://schemas.microsoft.com/office/word/2010/wordprocessingShape")

    fun normalize(root: XmlElement, failure: (XmlElement, String) -> NativeDocxReadException): Boolean {
        if (root.name.namespaceURI == compatibility) throw failure(root, "Invalid compatibility document root")
        var changed = false
        val word = document.namespaceURI
        val openingOfFinalSection = if (root.name == document) {
            val body = root.elements().singleOrNull { it.name == QName(word, "body") }?.elements().orEmpty()
            val previousSectionEnd = body.indexOfLast { paragraph ->
                paragraph.name == QName(word, "p") && paragraph.elements().any { properties ->
                    properties.name == QName(word, "pPr") && properties.elements().any { it.name == QName(word, "sectPr") }
                }
            }
            val section = body.drop(previousSectionEnd + 1).filterNot { it.name == QName(word, "sectPr") }
            section.firstOrNull()?.takeIf {
                previousSectionEnd >= 0 && section.size <= 3 && section.all { block -> block.name == QName(word, "p") } &&
                    section.drop(1).all { block -> block.elements().all { child -> child.name == QName(word, "pPr") } }
            }
        } else null
        val bodyCoverRuns = openingOfFinalSection?.elements()?.filter { it.name == QName(word, "r") }.orEmpty()

        fun visit(parent: XmlElement, inherited: Map<String, String>) {
            context.checkActive()
            val scope = inherited + parent.namespaces
            val content = mutableListOf<XmlNode>()
            for (child in parent.children) {
                context.checkActive()
                if (child !is XmlElement) { content += child; continue }
                if (child.name.namespaceURI == compatibility) {
                    if (child.name.localPart != "AlternateContent") throw failure(child, "Misplaced compatibility branch")
                    val wrapperScope = scope + child.namespaces
                    val selected = select(child, wrapperScope, parent === root && root.name == settings, root.name,
                        parent in bodyCoverRuns, failure)
                    changed = true
                    if (selected == null) continue
                    val selectedScope = wrapperScope + selected.namespaces
                    visit(selected, wrapperScope)
                    for (node in selected.children) {
                        if (node is XmlElement) for ((prefix, namespace) in selectedScope)
                            node.namespaces.putIfAbsent(prefix, namespace)
                        content += node
                    }
                } else {
                    visit(child, scope)
                    content += child
                }
            }
            parent.children.clear()
            parent.children += content
        }

        visit(root, emptyMap())
        return changed
    }

    private fun select(wrapper: XmlElement, scope: Map<String, String>, documentSettings: Boolean, story: QName, bodyCover: Boolean,
        failure: (XmlElement, String) -> NativeDocxReadException): XmlElement? {
        if (wrapper.attributes.isNotEmpty() || wrapper.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
            throw failure(wrapper, "Unsupported compatibility container policy")
        var chosen: XmlElement? = null
        var fallback: XmlElement? = null
        var choices = 0
        for (branch in wrapper.elements()) {
            context.checkActive()
            if (branch.name.namespaceURI != compatibility || branch.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                throw failure(branch, "Invalid compatibility branch")
            when (branch.name.localPart) {
                "Choice" -> {
                    choices++
                    if (fallback != null || branch.attributes.size != 1 || branch.attributes.keys.any { it.namespaceURI.isNotEmpty() || it.localPart != "Requires" })
                        throw failure(branch, "Invalid compatibility choice requirements")
                    val requires = branch.attribute("", "Requires")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: throw failure(branch, "Missing compatibility choice requirements")
                    val bindings = scope + branch.namespaces
                    val namespaces = requires.split(Regex("\\s+")).map { prefix ->
                        context.checkActive()
                        bindings[prefix]?.takeIf { it.isNotEmpty() } ?: throw failure(branch, "Unbound compatibility namespace prefix")
                    }
                    val group = branch.elements().singleOrNull()
                    val printGroup = when (story) {
                        document -> namespaces == listOf(WordBodyRectangleGroup.namespace) && group?.let {
                            WordBodyRectangleGroup.matches(it) || WordHeaderDrawingGroup.matchesBodyStroke(it) ||
                                WordFilledShapeGroup.matchesBody(it) || bodyCover && WordPageBandPictureGroup.matchesBodyCover(it)
                        } == true
                        header -> namespaces == listOf(WordHeaderDrawingGroup.namespace) && group?.let {
                            WordHeaderDrawingGroup.matches(it) || WordPageBandPictureGroup.matchesHeader(it)
                        } == true
                        footer -> group != null && when (namespaces.singleOrNull()) {
                            WordFilledShapeGroup.namespace -> WordFilledShapeGroup.matches(group) || WordPageBandPictureGroup.matches(group)
                            WordFooterCanvas.namespace -> WordFooterCanvas.matches(group)
                            else -> false
                        }
                        else -> false
                    }
                    if (chosen == null && (namespaces.all { it in understood } || printGroup)) chosen = branch
                }
                "Fallback" -> {
                    if (choices == 0 || fallback != null || branch.attributes.isNotEmpty())
                        throw failure(branch, "Invalid compatibility fallback")
                    fallback = branch
                }
                else -> throw failure(branch, "Unsupported compatibility branch")
            }
        }
        if (choices == 0) throw failure(wrapper, "Missing compatibility choice")
        (chosen ?: fallback)?.let { return it }
        if (documentSettings && passiveWpsLayoutVersion(wrapper, scope)) return null
        throw failure(wrapper, "No qualified compatibility representation")
    }

    private fun passiveWpsLayoutVersion(wrapper: XmlElement, scope: Map<String, String>): Boolean {
        val choice = wrapper.elements().singleOrNull() ?: return false
        val prefix = choice.attribute("", "Requires")?.trim() ?: return false
        if ((scope + choice.namespaces)[prefix] != wpsLayoutVersion.namespaceURI) return false
        val version = choice.elements().singleOrNull() ?: return false
        return version.name == wpsLayoutVersion && version.attributes.keys == setOf(QName("val")) &&
            version.attribute("", "val") in setOf("0", "1") && version.elements().isEmpty() &&
            version.children.filterIsInstance<XmlText>().all { it.text.isBlank() }
    }

    companion object {

        /** Retain the normal DOCX parser's diagnostics for malformed packages/XML. Never repair them here. */
        fun prepare(bytes: ByteArray, context: GenerationContext): ByteArray {
            val archive = try { CleanupPackage(bytes, context) }
            catch (_: ZipException) { return bytes }
            catch (_: IllegalArgumentException) { return bytes }
            val source = NativeDocxSource(context)
            val propertyControls = WordSavedPropertyBinding.normalizeDocument(archive, context) { node, message ->
                archive.root("word/document.xml")?.let { source.index(it, "word/document.xml") }
                source.current = node
                throw source.failure(message, "word/document.xml")
            }
            WordCustomXmlMetadata(context).validateSource(archive.currentParts())
            val selection = WordMarkupCompatibility(context)
            var changed = try { normalizeReviewAnnotations(archive, context, source, selection) || propertyControls }
            catch (error: GenerationException) {
                if (error.diagnostics.any { it.code == DiagnosticCodes.INVALID_TEMPLATE }) return bytes
                throw error
            }
            if (WordSensitivityMetadata(context).removeMissingPrintReference(archive)) changed = true
            if (WordGlossaryPlaceholders.normalize(archive, context)) changed = true
            if (WordInactiveTaskPane.normalize(archive, context)) changed = true
            if (WordCachedPictureLinks.normalize(archive.root(WordCachedPictureLinks.documentPart),
                    archive.root(WordCachedPictureLinks.relationshipsPart), archive.parts.keys, context)) {
                archive.touch(WordCachedPictureLinks.documentPart)
                archive.touch(WordCachedPictureLinks.relationshipsPart)
                changed = true
            }
            var scriptThemeRoles = false
            val wordParts = archive.parts.keys.filter { it.startsWith("word/") && it.endsWith(".xml") }
            val mayOmitGalleryBookmarks by lazy {
                WordPageNumberControls.noReferenceConsumers(wordParts.asSequence().mapNotNull(archive::root), context)
            }
            for (part in wordParts) {
                val root = try { archive.root(part) ?: continue }
                catch (error: GenerationException) {
                    if (error.diagnostics.any { it.code == DiagnosticCodes.INVALID_TEMPLATE }) return bytes
                    throw error
                }
                source.index(root, part)
                if (part == WordAuxiliaryParts.INTELLIGENCE_PART) WordEditorState.validate(root, context) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                if (selection.normalize(root) { node, message -> source.current = node; source.failure(message, part) }) {
                    archive.touch(part)
                    changed = true
                }
                if (!scriptThemeRoles) scriptThemeRoles = WordThemeScriptFonts.usesScriptRole(root, context)
                if (part == "word/webSettings.xml") WordWebSettings(context).validateSeparateFilesSource(root) { node ->
                    source.current = node
                    source.failure("Invalid original Word web export preference", part)
                }
                if (part == "word/settings.xml") WordAuthoringMetadata.validateCompatibilitySource(root) { node ->
                    source.current = node
                    source.failure("Unsupported original Word compatibility structure", part)
                }
                if (part == "word/settings.xml") WordSettingsMetadata(context).validateLineSpacingSource(root) { node ->
                    source.current = node
                    throw source.failure("Invalid page-edge line spacing compatibility setting", part)
                }
                if (part == "word/settings.xml") WordSettingsMetadata(context).validateEditingSource(root) { node ->
                    source.current = node
                    throw source.failure("Invalid original Word editing preference", part)
                }
                if (part == "word/settings.xml") WordSettingsMetadata(context).validateReadOnlySource(root) { node ->
                    source.current = node
                    throw source.failure("Invalid original read-only recommendation", part)
                }
                if (part == "word/settings.xml") WordSettingsMetadata(context).validateDocumentVariablesSource(root) { node ->
                    source.current = node
                    throw source.failure("Invalid original document-variable storage", part)
                }
                if (part == "word/numbering.xml") WordNumberingMetadata(context).validateDefinitionNamesSource(root) { node ->
                    source.current = node
                    source.failure("Unsupported original Word numbering-style definition", part)
                }
                if (part in setOf("word/styles.xml", "word/stylesWithEffects.xml")) WordParagraphStyleDefaults(context).validateSource(root) { node, message ->
                    source.current = node
                    source.failure(message, part)
                }
                NativeWordTextInput.validateSource(root, { source.current = it }) { message ->
                    throw source.failure(message, part)
                }
                WordTextOutline.validateSource(root) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                WordRunBackground.validateSource(root, context) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                WordTextWhitespace.validateSource(root, context) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                WordInlineImagePadding.validateSource(root, context) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                WordDrawingOrder.validateSource(root, context) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                WordFrameTextMetadata.validateSource(root, context) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                if (WordSavedPropertyBinding.normalize(root, { archive.root("docProps/core.xml") }, { archive.root("_rels/.rels") }, context) { node, message ->
                        source.current = node
                        throw source.failure(message, part)
                    }) {
                    archive.touch(part)
                    changed = true
                }
                WordFramePaint.validateSource(root, context) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                NativeCellPagination.validateSource(root) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                NativeLineBreaks.validateSource(root, context) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                NativeDocxFields.validateCodeSource(root) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                NativeDocxNotes.validateSeparatorSource(root, { source.current = it }) { message ->
                    throw source.failure(message, part)
                }
                WordThemeColors.validateSource(root) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                WordSettingsMetadata(context).validatePrintSwitchesSource(root) { flag ->
                    source.current = flag
                    throw source.failure("Invalid Word print-layout switch", part)
                }
                WordSectionMetadata.validateSource(root) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                NativeDocxBookmarks(context).validateSource(root, { source.current = it }) { message ->
                    throw source.failure(message, part)
                }
                WordPictureMetadata.validateSource(root) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                WordRowHeights.validateSource(root) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                WordTableAlignment.validateSource(root, context) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                WordAuthoringMetadata.validateTableAccessibilitySource(root) { node ->
                    source.current = node
                    throw source.failure("Invalid original table accessibility metadata", part)
                }
                WordTableConditionalMetadata(context).inspect(root, forPrint = false) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                WordTableBorders.validateSource(root) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                if (WordTableBorders.removeInactiveDiagonals(root)) {
                    archive.touch(part)
                    changed = true
                }
                if (WordGridHistoryMetadata.normalizeSource(root, context) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }) {
                    archive.touch(part)
                    changed = true
                }
                WordTableOmittedGrid.validateSource(root) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                WordRunSpacing.validateSource(root) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                WordNumberingMetadata(context).validateParagraphNumberingSource(root) { node ->
                    source.current = node
                    source.failure("Unsupported original Word paragraph numbering", part)
                }
                if (WordCellMargins.normalizeSource(root) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }) {
                    archive.touch(part)
                    changed = true
                }
                if (WordInactiveRunProperties.normalizeSource(root) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }) {
                    archive.touch(part)
                    changed = true
                }
                if (WordCapitalization.normalizeSource(root) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }) {
                    archive.touch(part)
                    changed = true
                }
                if (WordNumericSpellings.normalizeSource(root) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }) {
                    archive.touch(part)
                    changed = true
                }
                if (WordTableWidths.normalizeSource(root) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }) {
                    archive.touch(part)
                    changed = true
                }
                WordLatinFontSelection.validateSource(root) { node, message ->
                    source.current = node
                    throw source.failure(message, part)
                }
                val normalizedRichBlocks = WordSavedRichTextBlocks.normalizeSource(root, context)
                val normalizedInlineControls = WordInlineContentControls.normalizeSource(root, context)
                val normalizedGalleries = WordPageNumberControls.normalizeSource(root) { mayOmitGalleryBookmarks }
                if (normalizedGalleries || normalizedInlineControls || normalizedRichBlocks) {
                    archive.touch(part)
                    changed = true
                }
            }
            if (scriptThemeRoles) WordThemeScriptFonts.languages(archive.root("word/settings.xml")) { node, detail ->
                source.current = node
                throw source.failure(detail, "word/settings.xml")
            }
            return if (changed) archive.bytes() else bytes
        }

        private fun normalizeReviewAnnotations(archive: CleanupPackage, context: GenerationContext,
            source: NativeDocxSource, selection: WordMarkupCompatibility): Boolean {
            val definitions = WordReviewMetadata.definitions.filter { it.path in archive.parts }
            if (definitions.isEmpty()) return false
            val auxiliary = setOf("[Content_Types].xml", "word/_rels/document.xml.rels") +
                definitions.map { "word/_rels/${it.file}.xml.rels" }
            val roots = linkedMapOf<String, XmlElement>()
            var changed = false
            for (part in archive.parts.keys.filter { it in auxiliary || it.startsWith("word/") && it.endsWith(".xml") }) {
                val root = archive.root(part) ?: continue
                source.index(root, part)
                roots[part] = root
                if (selection.normalize(root) { node, detail -> source.current = node; source.failure(detail, part) }) {
                    archive.touch(part)
                    changed = true
                }
            }
            val review = WordReviewAnnotations(context) { part, node, detail ->
                source.current = node
                source.failure(detail, part)
            }.normalize(roots)
            review.removed.forEach { archive.remove(it, "Qualified review metadata is excluded from the clean PDF source") }
            review.edited.forEach(archive::touch)
            return changed || review.removed.isNotEmpty() || review.edited.isNotEmpty()
        }

    }

}
