package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName

/** Discard only identified authoring/view metadata; effective print properties stay in the reader. */
internal object WordAuthoringMetadata {
    private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val MC = "http://schemas.openxmlformats.org/markup-compatibility/2006"
    private const val WP14 = "http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing"
    private const val W14 = "http://schemas.microsoft.com/office/word/2010/wordml"
    private val proofingLanguage = Regex("[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8})*")

    private fun explicitColumnWidths(columns: XmlElement): Boolean {
        val widths = columns.elements()
        val count = columns.attribute(W, "num")
        if (columns.attribute(W, "equalWidth") !in setOf("0", "false", "off") ||
            columns.attribute(W, "sep") !in setOf(null, "0", "false", "off") ||
            columns.attribute(W, "space")?.let { it.toIntOrNull() !in 0..28_800 } == true ||
            !(widths.size == 1 && count in setOf(null, "1") || widths.size == 2 && count == "2")) return false
        return widths.withIndex().all { (index, column) ->
            column.name == QName(W, "col") &&
                column.attributes.keys.all { it.namespaceURI == W && it.localPart in setOf("w", "space") } &&
                column.elements().isEmpty() && column.children.filterIsInstance<XmlText>().none { it.text.isNotBlank() } &&
                column.attribute(W, "w")?.toIntOrNull() in 20..288_000 &&
                if (index < widths.lastIndex) column.attribute(W, "space")?.toIntOrNull() in 0..28_800
                else column.attribute(W, "space") in setOf(null, "0")
        }
    }

    fun normalize(root: XmlElement, part: String, complexText: Boolean, proofing: MutableMap<XmlElement, Boolean>? = null,
        dormantComplexScript: Boolean = false,
        failure: ((XmlElement, String) -> NativeDocxReadException)? = null) {
        var current = root

        fun reject(message: String = "Unsupported Word authoring or compatibility settings"): Nothing =
            throw (failure?.invoke(current, message) ?: NativeDocxReadException(message, part))

        fun XmlElement.value(name: String) = attribute(W, name)

        val styleRunProperties = if (!complexText && part == "word/styles.xml" && root.name.namespaceURI == W &&
            root.name.localPart == "styles") {
            root.elements().filter { it.name.namespaceURI == W && it.name.localPart == "style" }
                .flatMap { style -> style.elements().filter { it.name.namespaceURI == W && it.name.localPart == "rPr" } }
                .toSet()
        } else emptySet()
        val nodes = root.descendants().toList()
        for (paragraph in nodes.filter { it.name.namespaceURI == W && it.name.localPart == "p" }) {
            for (tag in paragraph.elements().filter { it.name.namespaceURI == W && it.name.localPart == "smartTag" }) {
                val runs = smartTagRuns(tag) { invalid -> current = invalid; reject() }
                val index = paragraph.children.indexOf(tag)
                paragraph.children.removeAt(index)
                paragraph.children.addAll(index, runs)
            }
        }
        for (node in nodes) {
            current = node
            node.attributes.keys.removeIf { name ->
                name.namespaceURI == MC && name.localPart == "Ignorable" ||
                    name.namespaceURI == W && name.localPart in setOf("rsidR", "rsidRPr", "rsidRDefault", "rsidDel", "rsidP", "rsidSect") ||
                    node.name.namespaceURI == W && node.name.localPart == "p" && name.namespaceURI == W14 && name.localPart in setOf("paraId", "textId") ||
                    name.namespaceURI == WP14 && name.localPart in setOf("anchorId", "editId")
            }
            if (node.name.namespaceURI != W) continue
            when (node.name.localPart) {
                "document" -> clearWhitePageBackground(node)
                "settings" -> {
                    compatibilityContainers(node) { entry -> current = entry; reject() }
                    val ignored = setOf("zoom", "rsids", "proofState", "listSeparator", "mathPr", "themeFontLang", "shapeDefaults", "hyphenationZone")
                    for (child in node.elements()) {
                        current = child
                        val name = child.name.localPart
                        if (child.name.namespaceURI != W) {
                            val docId = child.name.namespaceURI in setOf("http://schemas.microsoft.com/office/word/2010/wordml", "http://schemas.microsoft.com/office/word/2012/wordml") && name == "docId"
                            val inactiveMathDefaults = child.name.namespaceURI == "http://schemas.openxmlformats.org/officeDocument/2006/math" && name == "mathPr"
                            if (!docId && !inactiveMathDefaults) reject()
                            node.children.remove(child)
                        } else if (name in ignored) {
                            if (complexText && name == "themeFontLang") reject()
                            node.children.remove(child)
                        } else if (name == "compat") {
                            compatibility(child) { entry -> current = entry; reject() }
                            node.children.remove(child)
                        } else if (name == "clrSchemeMapping") {
                            val expected = mapOf("bg1" to "light1", "t1" to "dark1", "bg2" to "light2", "t2" to "dark2") +
                                (1..6).associate { "accent$it" to "accent$it" } + mapOf("hyperlink" to "hyperlink", "followedHyperlink" to "followedHyperlink")
                            if (child.attributes.any { (key, value) -> key.namespaceURI != W || expected[key.localPart] != value }) reject()
                            node.children.remove(child)
                        }
                    }
                }
                "styles" -> node.children.removeIf { it is XmlElement && it.name.namespaceURI == W && it.name.localPart == "latentStyles" }
                "style" -> {
                    styleAliases(node) { child -> current = child; reject() }
                    val updates = node.elements().filter { it.name.namespaceURI == W && it.name.localPart == "autoRedefine" }
                    for (update in updates) {
                        current = update
                        if (updates.size != 1 || update.attributes.keys.any { it.namespaceURI != W || it.localPart != "val" } ||
                            update.value("val") !in setOf(null, "0", "1", "true", "false", "on", "off") ||
                            update.elements().isNotEmpty() || update.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) reject()
                        node.children.remove(update)
                    }
                    styleRevision(node) { child -> current = child; reject() }
                    for (name in listOf("link", "next")) {
                        val metadata = node.elements().filter { it.name.namespaceURI == W && it.name.localPart == name }
                        if (metadata.size > 1) { current = metadata[1]; reject() }
                        for (entry in metadata) {
                            current = entry
                            if (entry.attributes.keys.any { it.namespaceURI != W || it.localPart != "val" } ||
                                entry.value("val")?.let { it.isNotBlank() && it.length <= 253 && it.none(Char::isISOControl) } != true ||
                                entry.elements().isNotEmpty() || entry.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) reject()
                            // Editor pairing and ENTER behavior do not select styles for existing paragraphs.
                            node.children.remove(entry)
                        }
                    }
                    node.children.removeIf { it is XmlElement && it.name.namespaceURI == W && it.name.localPart in setOf("uiPriority", "qFormat", "semiHidden", "unhideWhenUsed", "locked") }
                }
                "sectPr" -> {
                    val definitions = node.elements().filter { it.name.localPart == "cols" }
                    for (columns in definitions) {
                        current = columns
                        if (definitions.size != 1 || columns.name.namespaceURI != W ||
                            columns.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
                            columns.attributes.keys.any { it.namespaceURI != W || it.localPart !in setOf("num", "space", "equalWidth", "sep") })
                            reject("Invalid Word section column settings")
                        if (columns.value("num") in setOf("2", "3") && columns.elements().isEmpty() &&
                            columns.value("equalWidth") in setOf(null, "1", "true", "on") &&
                            columns.value("sep") in setOf(null, "0", "false", "off") &&
                            columns.value("space")?.toIntOrNull() in 0..28_800) continue
                        if (explicitColumnWidths(columns)) continue
                        if (columns.value("num")?.toIntOrNull()?.let { it > 1 } == true || columns.elements().size > 1)
                            reject("Multiple text columns in a Word section are not supported")
                        if (columns.elements().isNotEmpty() || columns.value("num") !in setOf(null, "1") ||
                            columns.value("equalWidth") !in setOf(null, "1", "true") ||
                            columns.value("sep") !in setOf(null, "0", "false", "off"))
                            reject("Custom Word section column settings are not supported")
                        node.children.remove(columns)
                    }
                }
                "tblPr" -> node.children.removeAll(tableAccessibility(node) { entry -> current = entry; reject() }.toSet())
                "p", "hyperlink" -> for (child in node.elements().filter { it.name.namespaceURI == W && it.name.localPart == "proofErr" }) {
                    current = child
                    if (child.value("type") !in setOf("spellStart", "spellEnd", "gramStart", "gramEnd") ||
                        child.attributes.keys.any { it.namespaceURI != W || it.localPart != "type" } || child.children.isNotEmpty()) reject()
                    node.children.remove(child)
                }
                "rPr" -> {
                    val ordinaryStyle = node in styleRunProperties
                    if (ordinaryStyle) removeRedundantEastAsianHint(node)
                    runMetadata(node, complexText && !dormantComplexScript, ordinaryStyle, proofing) { child -> current = child; reject() }
                }
                "rFonts" -> {
                    if (!complexText) node.attributes.keys.removeIf { it.namespaceURI == W && it.localPart in setOf("cs", "eastAsia", "cstheme", "eastAsiaTheme") }
                    else if (dormantComplexScript) {
                        if (node.value("cs")?.let { it.isBlank() || it.length > 128 || it.any(Char::isISOControl) } == true)
                            reject("Invalid dormant complex-script font name")
                        node.attributes.remove(QName(W, "cs"))
                        if (node.value("cstheme") !in setOf(null, "majorBidi", "minorBidi", "majorHAnsi", "minorHAnsi"))
                            reject("Invalid dormant complex-script theme role")
                        node.attributes.remove(QName(W, "cstheme"))
                    }
                }
                "lang" -> {
                    if (!complexText) node.attributes.keys.removeIf { it.namespaceURI == W && it.localPart in setOf("bidi", "eastAsia") }
                    else if (dormantComplexScript) node.value("bidi")?.let { tag ->
                        if (tag.length > 64 || !proofingLanguage.matches(tag))
                            reject("Invalid dormant complex-script proofing language")
                        node.attributes.remove(QName(W, "bidi"))
                    }
                }
                "r" -> node.children.removeIf { it is XmlElement && it.name.namespaceURI == W && it.name.localPart == "lastRenderedPageBreak" }
            }
        }
    }

    private fun removeRedundantEastAsianHint(properties: XmlElement) {
        val fonts = properties.elements().singleOrNull { it.name.namespaceURI == W && it.name.localPart == "rFonts" } ?: return
        if (fonts.attribute(W, "hint") != "eastAsia" || fonts.attributes.size != 5 || fonts.elements().isNotEmpty() ||
            fonts.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) return
        val family = fonts.attribute(W, "ascii")?.takeIf { it.isNotBlank() } ?: return
        if (listOf("hAnsi", "eastAsia", "cs").all { fonts.attribute(W, it) == family }) {
            fonts.attributes.keys.removeIf { it.namespaceURI == W && it.localPart == "hint" }
        }
    }

    fun smartTagIdentity(node: XmlElement, namespaceAttribute: String, nameAttribute: String): Pair<String, String>? {
        val namespace = node.attribute(W, namespaceAttribute) ?: return null
        val name = node.attribute(W, nameAttribute) ?: return null
        if (namespace.length !in 1..2_048 || name.length !in 1..253 || name.any { it.isISOControl() || it.isWhitespace() }) return null
        val absolute = try { java.net.URI(namespace).isAbsolute } catch (_: java.net.URISyntaxException) { false }
        if (!absolute) return null
        return namespace to name
    }

    private fun smartTagRuns(node: XmlElement, reject: (XmlElement) -> Nothing): List<XmlElement> {
        if (node.attributes.size != 2 || smartTagIdentity(node, "uri", "element") == null ||
            node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) reject(node)
        return node.elements().flatMap { child ->
            if (child.name.namespaceURI != W) reject(child)
            when (child.name.localPart) {
                "smartTag" -> smartTagRuns(child, reject)
                "r" -> {
                    if (child.elements().any { it.name.namespaceURI != W || it.name.localPart !in setOf("rPr", "t") }) reject(child)
                    listOf(child)
                }
                else -> reject(child)
            }
        }
    }

    private fun clearWhitePageBackground(document: XmlElement) {
        val background = document.elements().filter { it.name.namespaceURI == W && it.name.localPart == "background" }
            .singleOrNull() ?: return
        if (background.attributes.size == 1 && background.attribute(W, "color")?.equals("FFFFFF", ignoreCase = true) == true &&
            background.elements().isEmpty() && background.children.filterIsInstance<XmlText>().all { it.text.isBlank() }) {
            document.children.remove(background)
        }
    }

    fun validateTableAccessibilitySource(root: XmlElement, reject: (XmlElement) -> Nothing) {
        for (node in root.descendants().filter { it.name.namespaceURI == W && it.name.localPart == "tblPr" }) {
            tableAccessibility(node, reject)
        }
    }

    private fun tableAccessibility(properties: XmlElement, reject: (XmlElement) -> Nothing): List<XmlElement> {
        val metadata = properties.elements().filter { it.name.localPart in setOf("tblCaption", "tblDescription") }
        val seen = mutableSetOf<String>()
        for (node in metadata) {
            if (node.name.namespaceURI != W || !seen.add(node.name.localPart) || node.attributes.size != 1 ||
                node.attribute(W, "val") == null || node.elements().isNotEmpty() ||
                node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(node)
        }
        return metadata
    }

    private fun styleAliases(style: XmlElement, reject: (XmlElement) -> Nothing) {
        val aliases = style.elements().filter { it.name.namespaceURI == W && it.name.localPart == "aliases" }
        for (alias in aliases) {
            val value = alias.attribute(W, "val") ?: reject(alias)
            if (aliases.size != 1 || alias.attributes.keys.any { it.namespaceURI != W || it.localPart != "val" } ||
                value.codePointCount(0, value.length) > 253 || alias.elements().isNotEmpty() ||
                alias.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) reject(alias)
            style.children.remove(alias)
        }
    }

    private fun styleRevision(style: XmlElement, reject: (XmlElement) -> Nothing) {
        val revisions = style.elements().filter { it.name.namespaceURI == W && it.name.localPart == "rsid" }
        for (revision in revisions) {
            if (revisions.size != 1 || revision.attributes.size != 1 ||
                revision.attribute(W, "val")?.matches(Regex("[0-9A-Fa-f]{8}")) != true ||
                revision.elements().isNotEmpty() || revision.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) reject(revision)
            // Editing-session identity has no print behavior; retain the original package bytes.
            style.children.remove(revision)
        }
    }

    /** Check original named metadata before the DOCX serializer can discard invalid structure. */
    fun validateCompatibilitySource(root: XmlElement, failure: (XmlElement) -> NativeDocxReadException) {
        if (root.name.namespaceURI != W || root.name.localPart != "settings") return
        for (container in compatibilityContainers(root) { throw failure(it) }) {
            val names = mutableSetOf<String>()
            for (setting in container.elements().filter { it.name.localPart == "compatSetting" }) {
                namedCompatibilityShape(setting) { throw failure(it) }
                if (!names.add(requireNotNull(setting.attribute(W, "name")))) throw failure(setting)
            }
        }
    }

    private fun compatibilityContainers(settings: XmlElement, reject: (XmlElement) -> Nothing): List<XmlElement> {
        val containers = settings.elements().filter { it.name.namespaceURI == W && it.name.localPart == "compat" }
        if (containers.size > 1) reject(containers[1])
        for (container in containers)
            if (container.attributes.isNotEmpty() || container.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) reject(container)
        return containers
    }

    private fun namedCompatibilityShape(setting: XmlElement, reject: (XmlElement) -> Nothing) {
        if (setting.name.namespaceURI != W || setting.name.localPart != "compatSetting" || setting.attributes.size != 3 ||
            setting.attributes.keys.any { it.namespaceURI != W || it.localPart !in setOf("name", "uri", "val") } ||
            setting.elements().isNotEmpty() || setting.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) reject(setting)
    }

    private fun compatibility(root: XmlElement, reject: (XmlElement) -> Nothing) {
        val names = mutableSetOf<String>()
        for (setting in root.elements()) {
            namedCompatibilityShape(setting, reject)
            if (setting.attribute(W, "uri") != "http://schemas.microsoft.com/office/word") reject(setting)
            val name = setting.attribute(W, "name") ?: reject(setting)
            if (!names.add(name)) reject(setting)
            val accepted = when (name) {
                "compatibilityMode" -> setting.attribute(W, "val") in setOf("11", "12", "14", "15")
                "useWord2013TrackBottomHyphenation" -> setting.attribute(W, "val") in setOf("0", "1")
                else -> false
            }
            if (!accepted) reject(setting)
        }
    }

    private fun runMetadata(node: XmlElement, complexText: Boolean, styleRunProperties: Boolean,
        proofing: MutableMap<XmlElement, Boolean>?, reject: (XmlElement) -> Nothing) {
        val noProof = node.elements().filter { it.name.namespaceURI == W && it.name.localPart == "noProof" }
        if (proofing != null && noProof.isNotEmpty()) {
            if (noProof.size != 1) reject(noProof[1])
            val setting = noProof.single()
            val value = setting.attribute(W, "val")
            if (setting.attributes.keys.any { it.namespaceURI != W || it.localPart != "val" } ||
                setting.children.any { it !is XmlText || it.text.isNotBlank() } ||
                value !in setOf(null, "0", "1", "false", "true", "off", "on")) reject(setting)
            proofing[node] = value !in setOf("0", "false", "off")
        }
        node.children.removeAll(noProof.toSet())
        if (complexText) return
        for (child in node.elements().filter { it.name.namespaceURI == W && it.name.localPart in setOf("szCs", "bCs", "iCs") }) {
            if (child.elements().isNotEmpty() || child.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
                child.attributes.keys.any { it.namespaceURI != W || it.localPart != "val" }) reject(child)
            val value = child.attribute(W, "val")
            val valid = if (child.name.localPart == "szCs") {
                // Legacy styles can carry an unset zero size for the unused complex-script face.
                styleRunProperties && value == "0" || value?.toIntOrNull()?.let { it in 1..1_638 } == true
            } else value in setOf(null, "true", "false", "1", "0", "on", "off")
            if (!valid) reject(child)
            node.children.remove(child)
        }
    }

    fun containsComplexText(roots: Collection<XmlElement>): Boolean = containsComplexText(roots, emptySet())

    fun containsComplexText(roots: Collection<XmlElement>, inactiveDirections: Set<XmlElement>): Boolean = roots.any { root -> root.descendants().any { node ->
        val forced = node !in inactiveDirections && node.name.namespaceURI == W && node.name.localPart in setOf("rtl", "bidi", "cs") &&
            node.attribute(W, "val") !in setOf("0", "false", "off")
        forced || node.name.namespaceURI == W && node.name.localPart == "t" && node.children.filterIsInstance<XmlText>().any { text ->
            text.text.codePoints().anyMatch { code -> Character.isLetter(code) && Character.UnicodeScript.of(code) !in
                setOf(Character.UnicodeScript.LATIN, Character.UnicodeScript.GREEK, Character.UnicodeScript.CYRILLIC) }
        }
    } }

    fun dormantComplexScript(roots: Collection<XmlElement>, context: GenerationContext): Boolean {
        val ordinaryScripts = setOf(Character.UnicodeScript.LATIN, Character.UnicodeScript.GREEK,
            Character.UnicodeScript.CYRILLIC, Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL, Character.UnicodeScript.COMMON)
        val complexDirections = setOf(Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC, Character.DIRECTIONALITY_ARABIC_NUMBER)

        fun usesComplexScript(text: String): Boolean = text.codePoints().anyMatch { point ->
            Character.UnicodeScript.of(point) !in ordinaryScripts || Character.getType(point) == Character.FORMAT.toInt() ||
                Character.getDirectionality(point) in complexDirections
        }

        fun usesComplexScriptMarker(level: XmlElement): Boolean {
            fun XmlElement.wordChild(name: String) = elements().singleOrNull { it.name == QName(W, name) }
            val marker = level.wordChild("lvlText")?.attribute(W, "val") ?: return false
            if (!usesComplexScript(marker)) return false
            val fonts = level.wordChild("rPr")?.wordChild("rFonts") ?: return true
            val family = fonts.attribute(W, "ascii")
            return !(level.wordChild("numFmt")?.attribute(W, "val") == "bullet" &&
                marker.length == 1 && marker[0] in '\uF020'..'\uF0FF' &&
                family in setOf("Symbol", "Wingdings") && fonts.attribute(W, "hAnsi") == family &&
                fonts.attribute(W, "asciiTheme") == null && fonts.attribute(W, "hAnsiTheme") == null)
        }

        val unqualifiedFields by lazy {
            val instructions = roots.asSequence().flatMap { it.descendants().asSequence() }.filter { node ->
                context.checkActive()
                node.name == QName(W, "fldSimple") || node.name == QName(W, "instrText")
            }.iterator()
            !instructions.hasNext() || instructions.asSequence().any { field ->
                val code = if (field.name.localPart == "fldSimple") field.attribute(W, "instr").orEmpty()
                    else field.children.filterIsInstance<XmlText>().joinToString("") { it.text }
                val instruction = try {
                    NativeDocxFields.instruction(code) { message -> throw IllegalArgumentException(message) }
                } catch (_: IllegalArgumentException) {
                    null
                }
                instruction?.kind !in setOf("PAGE", "NUMPAGES", "SECTIONPAGES", "PAGEREF", "TOC")
            }
        }

        return roots.none { root -> root.descendants().any { node ->
            context.checkActive()
            node.name.namespaceURI == W && when (node.name.localPart) {
                "rtl", "bidi", "cs" -> node.attribute(W, "val") !in setOf("0", "false", "off")
                "rFonts" -> node.attribute(W, "hint") == "cs"
                "fldSimple", "fldChar", "instrText" -> unqualifiedFields
                "sym" -> true
                "t" -> node.children.filterIsInstance<XmlText>().any { usesComplexScript(it.text) }
                "lvl" -> usesComplexScriptMarker(node)
                else -> false
            }
        } }
    }

    fun supportsInertLeftToRightMarks(paragraph: XmlElement, context: GenerationContext): Boolean =
        paragraph.descendants().none { node ->
            context.checkActive()
            node.name.namespaceURI == W && node.name.localPart == "t" && node.children.filterIsInstance<XmlText>().any { text ->
                text.text.codePoints().anyMatch { point ->
                    point != 0x200E && (Character.getType(point) == Character.FORMAT.toInt() || when (Character.getDirectionality(point)) {
                        Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC,
                        Character.DIRECTIONALITY_ARABIC_NUMBER -> true
                        else -> false
                    })
                }
            }
        }
}
