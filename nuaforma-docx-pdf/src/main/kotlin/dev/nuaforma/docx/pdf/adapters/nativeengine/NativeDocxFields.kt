package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import java.util.Locale
import javax.xml.namespace.QName

/** Parse a closed, inert field grammar. Cached results are formatting samples, never field values. */
internal object NativeDocxFields {
    private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    enum class ReferenceNumber { CURRENT_LEVEL, RELATIVE, FULL }

    data class Instruction(val kind: String, val argument: String? = null, val linked: Boolean = false,
        val restart: Int? = null, val repeat: Boolean = false, val headingReset: Int? = null,
        val firstLevel: Int = 0, val lastLevel: Int = 2, val directOutlineLevels: Boolean = false,
        val literal: String? = null, val mergeFormat: Boolean = false, val charFormat: Boolean = false,
        val contentsStyles: Map<String, Int> = emptyMap(), val contentsOutline: Boolean = false,
        val referenceNumber: ReferenceNumber? = null)

    data class Form(val data: XmlElement, val properties: XmlElement?)

    fun instruction(text: String, fail: (String) -> Nothing): Instruction {
        if (text.length !in 1..2_048 || text.any { it.isISOControl() && !it.isWhitespace() }) fail("Invalid field instruction")
        if (WordTableFormulas.isFormula(text)) return Instruction("TABLE_FORMULA")
        val tokens = mutableListOf<String>()
        val quotations = mutableListOf<Boolean>()
        var index = 0
        while (index < text.length) {
            if (text[index].isWhitespace()) { index++; continue }
            val quoted = text[index] == '"'
            if (quoted) index++
            val start = index
            while (index < text.length && if (quoted) text[index] != '"' else !text[index].isWhitespace()) index++
            if (quoted && index == text.length) fail("Unclosed field argument")
            tokens += text.substring(start, index)
            quotations += quoted
            if (quoted) { index++; if (index < text.length && !text[index].isWhitespace()) fail("Invalid field argument separator") }
            if (tokens.size > 32) fail("Excessive field arguments")
        }
        if (tokens.isEmpty()) fail("Empty field instruction")
        val kind = tokens.first().uppercase(Locale.ROOT)
        if (kind == "HYPERLINK") {
            val address = tokens.getOrNull(1)?.takeIf { it.isNotBlank() && !it.startsWith('\\') }
                ?: fail("A hyperlink field requires one external address")
            if (tokens.size != 2 && (tokens.size != 4 || tokens[2] != "\\*" || !tokens[3].equals("MERGEFORMAT", ignoreCase = true)))
                fail("Unsupported hyperlink field switch")
            return Instruction(kind, address, mergeFormat = tokens.size == 4)
        }
        if (kind !in setOf("SEQ", "REF", "PAGEREF", "PAGE", "NUMPAGES", "SECTIONPAGES", "TOC", "DOCPROPERTY", "SET",
                "FORMCHECKBOX", "FORMTEXT", "MERGEFIELD", "STYLEREF")) fail("Unsupported field instruction")
        var cursor = 1

        fun next() = tokens.getOrNull(cursor++) ?: fail("Missing field argument")

        val argument = if (kind in setOf("SEQ", "REF", "PAGEREF", "SET", "DOCPROPERTY", "MERGEFIELD", "STYLEREF")) next().also {
            if (kind in setOf("DOCPROPERTY", "STYLEREF")) {
                if (it.isBlank() || it.length > 128 || it.any { char -> char.isISOControl() || char == '\\' })
                    fail(if (kind == "STYLEREF") "Unsupported style reference name" else "Unsupported document property name")
            } else if (!it.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,127}"))) fail("Unsupported field identifier")
            if (kind == "SEQ" && !it.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,39}"))) fail("Unsupported sequence identifier")
        } else null
        val literal = if (kind == "SET") next().also {
            if (!quotations[cursor - 1] && !it.matches(Regex("[+-]?[0-9]{1,18}")) || it.any { char -> char.isISOControl() }) fail("SET requires a literal text or integer value")
        } else null
        var linked = false; var restart: Int? = null; var repeat = false; var reset: Int? = null
        var first = 0; var last = 2
        var mergeFormat = false; var charFormat = false
        var referenceNumber: ReferenceNumber? = null
        val seen = mutableSetOf<String>()
        var contentsStyles = emptyMap<String, Int>()
        while (cursor < tokens.size) {
            val switch = next().lowercase(Locale.ROOT)
            if (switch == "\\*") {
                val format = next().uppercase(Locale.ROOT)
                if (format !in setOf("ARABIC", "MERGEFORMAT", "CHARFORMAT") || !seen.add("$switch:$format")) fail("Unsupported or duplicate field formatting")
                if (format == "CHARFORMAT" && kind != "SEQ") fail("CHARFORMAT is qualified only for sequence fields")
                if (format == "MERGEFORMAT") mergeFormat = true
                if (format == "CHARFORMAT") charFormat = true
                if (kind in setOf("DOCPROPERTY", "SET", "FORMCHECKBOX", "FORMTEXT", "MERGEFIELD", "STYLEREF") && format != "MERGEFORMAT")
                    fail("Unsupported static field formatting")
                continue
            }
            if (!seen.add(switch)) fail("Duplicate field switch")
            when {
                kind == "SEQ" && switch == "\\r" -> restart = next().toIntOrNull()?.takeIf { it in 0..9_999 } ?: fail("Invalid sequence restart")
                kind == "SEQ" && switch == "\\s" -> reset = next().toIntOrNull()?.takeIf { it in 1..9 }?.minus(1) ?: fail("Invalid heading reset")
                kind == "SEQ" && switch == "\\c" -> repeat = true
                kind == "SEQ" && switch == "\\n" -> Unit
                isPageCount(kind) && switch == "\\#" ->
                    if (next() != "0") fail("Only the ordinary decimal picture is qualified for page fields")
                kind in setOf("REF", "PAGEREF", "TOC") && switch == "\\h" -> linked = true
                kind == "REF" && switch in setOf("\\n", "\\r", "\\w") -> {
                    if (referenceNumber != null) fail("Conflicting paragraph-number reference switches")
                    referenceNumber = when (switch) {
                        "\\n" -> ReferenceNumber.CURRENT_LEVEL
                        "\\r" -> ReferenceNumber.RELATIVE
                        else -> ReferenceNumber.FULL
                    }
                }
                kind == "TOC" && switch == "\\o" -> {
                    val range = next().split('-').map { it.toIntOrNull() ?: fail("Invalid contents levels") }
                    if (range.size != 2 || range[0] !in 1..9 || range[1] !in range[0]..9) fail("Invalid contents levels")
                    first = range[0] - 1; last = range[1] - 1
                }
                kind == "TOC" && switch == "\\t" -> {
                    val arguments = next()
                    if (!quotations[cursor - 1]) fail("Contents style selection must be quoted")
                    contentsStyles = contentsStyles(arguments, fail)
                }
                kind == "TOC" && switch in setOf("\\u", "\\z") -> Unit
                else -> fail("Unsupported field switch")
            }
        }
        if (kind == "TOC" && "\\o" !in seen && contentsStyles.isEmpty())
            fail("Contents require explicit outline levels or paragraph styles")
        if (contentsStyles.isNotEmpty() && "\\u" in seen)
            fail("Combining explicit contents styles with directly assigned outline levels is outside this profile")
        if (kind == "SEQ" && (repeat && (restart != null || reset != null || "\\n" in seen) || restart != null && reset != null)) fail("Conflicting sequence switches")
        if (mergeFormat && charFormat) fail("Conflicting sequence formatting switches")
        return Instruction(kind, argument, linked, restart, repeat, reset, first, last, "\\u" in seen, literal,
            mergeFormat, charFormat, contentsStyles, "\\o" in seen, referenceNumber)
    }

    private fun contentsStyles(value: String, fail: (String) -> Nothing): Map<String, Int> {
        val hasComma = ',' in value
        val hasSemicolon = ';' in value
        if (hasComma == hasSemicolon) fail("Contents styles require one unambiguous list separator")
        val parts = value.split(if (hasComma) ',' else ';').map(String::trim)
        if (parts.size !in 2..128 || parts.size % 2 != 0) fail("Invalid contents style and level pairs")
        val styles = linkedMapOf<String, Int>()
        for ((name, rank) in parts.chunked(2)) {
            if (name.isEmpty() || name.length > 253 || name.any(Char::isISOControl)) fail("Invalid contents style name")
            val level = rank.singleOrNull()?.takeIf { it in '1'..'9' }?.digitToInt()?.minus(1) ?: fail("Invalid contents style level")
            if (styles.putIfAbsent(name.lowercase(Locale.ROOT), level) != null) fail("Duplicate contents style")
        }
        return styles
    }

    /** The only occurrence of a referenced style can supply the same text on every page. */
    fun singleStyledParagraphText(body: XmlElement, styleId: String, context: GenerationContext,
                                  fail: (String) -> Nothing): String {
        fun child(node: XmlElement, name: String) = node.elements().singleOrNull { it.name == QName(W, name) }
        val candidates = body.descendants().filter { node ->
            context.checkActive()
            node.name == QName(W, "p") && child(node, "pPr")?.let { properties ->
                child(properties, "pStyle")?.attribute(W, "val") == styleId
            } == true
        }.take(2).toList()
        val paragraph = candidates.singleOrNull()?.takeIf { it in body.elements() }
            ?: fail("Style reference requires one directly styled body paragraph")
        val visible = StringBuilder()
        for (run in paragraph.elements()) {
            context.checkActive()
            if (run.name.namespaceURI == W && run.name.localPart in setOf("pPr", "bookmarkStart", "bookmarkEnd")) continue
            if (run.name != QName(W, "r")) fail("Style reference requires ordinary text runs")
            for (item in run.elements()) when (item.name) {
                QName(W, "rPr") -> if (item.elements().any { it.name.namespaceURI == W &&
                        it.name.localPart in setOf("rStyle", "caps", "smallCaps", "rtl", "vanish", "webHidden") })
                    fail("Style reference requires ordinary text formatting")
                QName(W, "t") -> {
                    if (item.elements().isNotEmpty()) fail("Invalid style reference text")
                    visible.append(WordTextWhitespace.visible(item, item.children.filterIsInstance<XmlText>().joinToString("") { it.text }))
                    if (visible.length > 512) fail("Style reference text exceeds its limit")
                }
                else -> fail("Style reference requires ordinary text runs")
            }
        }
        val text = visible.toString().trim()
        if (text.isEmpty() || text.any(Char::isISOControl)) fail("Style reference requires printable text")
        return text
    }

    fun isPageCount(kind: String): Boolean = kind in setOf("PAGE", "NUMPAGES", "SECTIONPAGES")

    /** Retain original code-format validation before typed binding can erase malformed properties. */
    fun validateCodeSource(root: XmlElement, fail: (XmlElement, String) -> Nothing) {
        val flags = setOf("b", "i", "bCs", "iCs", "caps", "smallCaps", "strike", "dstrike", "outline", "shadow",
            "emboss", "imprint", "noProof", "snapToGrid", "vanish", "webHidden", "rtl", "cs", "specVanish", "oMath")
        for (run in root.descendants().filter { it.name.namespaceURI == W && it.name.localPart == "r" &&
                it.elements().any { child -> child.name.namespaceURI == W && child.name.localPart == "instrText" } }) {
            val properties = run.elements().filter { it.name.localPart == "rPr" }
            if (properties.size > 1) fail(run, "Duplicate original field-code run properties")
            for (property in properties) {
                if (property.name.namespaceURI != W || property.attributes.isNotEmpty() ||
                    property.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) fail(property, "Invalid original field-code properties")
                val children = property.elements()
                if (children.map { it.name.localPart }.distinct().size != children.size) fail(property, "Duplicate original field-code property")
                for (child in children) {
                    if (child.name.namespaceURI != W) fail(child, "Unsupported original field-code property namespace")
                    if (child.name.localPart in flags && (child.attributes.keys.any { it.namespaceURI != W || it.localPart != "val" } ||
                        child.attribute(W, "val") !in setOf(null, "0", "1", "false", "true", "off", "on") ||
                        child.children.any { it !is XmlText || it.text.isNotBlank() })) fail(child, "Invalid original field-code flag")
                }
            }
        }
    }

    private fun ownedBookmarkMarkers(start: XmlElement, end: XmlElement): Boolean {
        val id = start.attribute(W, "id") ?: return false
        return id.toIntOrNull()?.let { it >= 0 } == true && end.attribute(W, "id") == id &&
            start.attributes.keys.all { it.namespaceURI == W && it.localPart in setOf("id", "name") } &&
            end.attributes.keys.all { it.namespaceURI == W && it.localPart == "id" } &&
            listOf(start, end).all { it.elements().isEmpty() && it.children.filterIsInstance<XmlText>().all { child -> child.text.isBlank() } }
    }

    /** Move a legacy form's saved bookmark outside its instruction before either field pass. */
    fun normalizeFormBookmarks(root: XmlElement, context: GenerationContext, omitCheckboxBookmark: (String) -> Unit,
        focus: (XmlElement) -> Unit, fail: (String) -> Nothing) {
        val startName = QName(W, "bookmarkStart")
        val endName = QName(W, "bookmarkEnd")
        val paragraphName = QName(W, "p")
        val runName = QName(W, "r")
        val flags = QName(W, "fldChar")
        val forms = mapOf(QName(W, "textInput") to "FORMTEXT", QName(W, "checkBox") to "FORMCHECKBOX")
        val allowedContainers = setOf("body", "tc", "hdr", "ftr", "txbxContent", "footnote", "endnote")
        val counts by lazy {
            root.descendants().filter { node ->
                context.checkActive()
                node.name == startName || node.name == endName
            }.groupingBy { it.name to it.attribute(W, "id") }.eachCount()
        }

        fun marker(run: XmlElement) = run.takeIf { it.name == runName }?.elements()?.singleOrNull { it.name == flags }
        fun phase(run: XmlElement) = marker(run)?.attribute(W, "fldCharType")
        for (container in root.descendants().filter { it.name.namespaceURI == W && it.name.localPart in allowedContainers }.toList()) {
            for (paragraph in container.elements().filter { it.name == paragraphName }) {
                context.checkActive()
                val children = paragraph.children.mapIndexedNotNull { index, child -> (child as? XmlElement)?.let { index to it } }
                val removals = mutableSetOf<XmlElement>()
                for (position in 0 until children.lastIndex) {
                    context.checkActive()
                    val (beginIndex, begin) = children[position]
                    val (startIndex, start) = children[position + 1]
                    if (start.name != startName) continue
                    val control = marker(begin)?.takeIf { it.attribute(W, "fldCharType") == "begin" } ?: continue
                    val data = control.elements().singleOrNull { it.name == QName(W, "ffData") } ?: continue
                    val command = data.elements().mapNotNull { forms[it.name] }.singleOrNull() ?: continue
                    val formName = data.elements().singleOrNull { it.name == QName(W, "name") }?.attribute(W, "val")
                    focus(start)
                    if (formName == null || formName != start.attribute(W, "name") || !formName.matches(formBookmarkName))
                        fail("Invalid bookmark name around a legacy form")
                    val finish = formBookmarkEnd(children, position + 2, command, context, ::phase, fail)
                    val end = children.getOrNull(finish + 1)?.second
                    val id = start.attribute(W, "id")
                    if (end == null || end.name != endName || !ownedBookmarkMarkers(start, end) ||
                        counts[startName to id] != 1 || counts[endName to id] != 1)
                        fail("Invalid bookmark range around a legacy form")
                    if (command == "FORMTEXT") {
                        paragraph.children[beginIndex] = start
                        paragraph.children[startIndex] = begin
                    } else {
                        removals += start
                        removals += end
                        omitCheckboxBookmark(formName)
                    }
                }
                if (removals.isNotEmpty()) paragraph.children.removeAll(removals)
            }
        }
    }

    private fun formBookmarkEnd(siblings: List<Pair<Int, XmlElement>>, begin: Int, command: String,
        context: GenerationContext, markerPhase: (XmlElement) -> String?, fail: (String) -> Nothing): Int {
        val instructionText = QName(W, "instrText")
        val format = QName(W, "rPr")
        val code = StringBuilder()
        var separated = false
        for (position in begin until minOf(siblings.size, begin + 256)) {
            context.checkActive()
            val node = siblings[position].second
            if (node.name != QName(W, "r")) fail("Unsupported content inside a legacy form bookmark")
            when (markerPhase(node)) {
                "separate" -> {
                    if (separated || instruction(code.toString(), fail).kind != command) fail("Invalid legacy form bookmark instruction")
                    separated = true
                }
                "end" -> return position.takeIf { separated } ?: fail("Missing legacy form bookmark separator")
                null -> if (!separated) {
                    for (item in node.elements()) {
                        if (item.name == format) continue
                        if (item.name != instructionText || item.elements().isNotEmpty()) fail("Invalid legacy form bookmark instruction")
                        val text = item.children.filterIsInstance<XmlText>().joinToString("") { it.text }
                        if (text.length > 2_048 - code.length) fail("Field instruction budget exceeded")
                        code.append(text)
                    }
                }
                else -> fail("Nested legacy form bookmarks are not qualified")
            }
        }
        fail("Missing legacy form bookmark end")
    }

    private val formBookmarkName = Regex("[A-Za-z_][A-Za-z0-9_]{0,127}")
    private val savedContentsLocale = Regex("[A-Za-z]{2,3}(?:[-_][A-Za-z0-9]{2,8}){0,3}")

    // The control stores formatting for newly inserted text and its delimiting mark.
    // The saved contents use the runs and styles already present in the body.
    private fun savedContentsControlFormatting(node: XmlElement): Boolean {
        if (node.name.namespaceURI != W || node.name.localPart != "rPr" || node.attributes.isNotEmpty() ||
            node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) return false
        val properties = node.elements()
        if (properties.map { it.name }.distinct().size != properties.size) return false
        return properties.all { property ->
            if (property.name.namespaceURI != W || property.elements().isNotEmpty() ||
                property.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
                property.attributes.keys.any { it.namespaceURI != W }) return@all false
            val names = property.attributes.keys.map { it.localPart }.toSet()
            val value = property.attribute(W, "val")
            when (property.name.localPart) {
                "rFonts" -> names.all { it in setOf("ascii", "hAnsi", "eastAsia", "cs", "asciiTheme", "hAnsiTheme", "eastAsiaTheme", "cstheme", "hint") } &&
                    property.attributes.values.all { it.isNotBlank() && it.length <= 253 && it.none(Char::isISOControl) }
                "b", "bCs", "noProof" -> names.all { it == "val" } && value in setOf(null, "0", "1", "false", "true", "off", "on")
                "lang" -> names.isNotEmpty() && names.all { it in setOf("val", "eastAsia", "bidi") } &&
                    property.attributes.values.all { it.equals("x-none", ignoreCase = true) || savedContentsLocale.matches(it) }
                "sz", "szCs" -> names == setOf("val") && value?.toIntOrNull()?.let { it in 2..32767 } == true
                "color" -> names.all { it in setOf("val", "themeColor", "themeTint", "themeShade") } &&
                    (value == "auto" || value?.matches(Regex("[0-9A-Fa-f]{6}")) == true) &&
                    listOf("themeTint", "themeShade").all { property.attribute(W, it)?.matches(Regex("[0-9A-Fa-f]{2}")) != false }
                else -> false
            }
        }
    }

    /** Collapse only complete complex fields; a multi-paragraph field must be a standalone TOC. */
    fun normalize(root: XmlElement, fail: (String) -> Nothing,
        forms: MutableMap<XmlElement, Form> = java.util.IdentityHashMap(),
        fieldOrigin: (XmlElement, XmlElement) -> Unit = { _, _ -> },
        formatting: (XmlElement, XmlElement?) -> Unit = { _, _ -> },
        conditionalPages: MutableMap<XmlElement, WordConditionalPageNumbers.Condition> = java.util.IdentityHashMap(),
        omitSetResultBookmark: (String) -> Unit = {}, useStoredContents: (XmlElement) -> Unit = {},
        focus: (XmlElement) -> Unit = {}) {

        val pageBand = root.name.namespaceURI == W && root.name.localPart in setOf("hdr", "ftr")

        fun value(node: XmlElement, name: String) = node.attribute(W, name)

        fun local(node: XmlElement, name: String) = node.name.namespaceURI == W && node.name.localPart == name

        fun control(node: XmlElement): XmlElement? = if (local(node, "r")) node.elements().singleOrNull { local(it, "fldChar") } else null

        fun validateControl(run: XmlElement, marker: XmlElement): String {
            focus(marker)
            if (run.elements().any { it !== marker && !local(it, "rPr") } || run.elements().count { local(it, "rPr") } > 1 ||
                marker.elements().any { !local(it, "ffData") } || marker.elements().size > 1 ||
                marker.elements().isNotEmpty() && value(marker, "fldCharType") != "begin" ||
                marker.attributes.keys.any { it.namespaceURI != W || it.localPart !in setOf("fldCharType", "dirty", "fldLock") } ||
                value(marker, "fldLock") !in setOf(null, "0", "false", "off")) fail("Unsupported field control")
            value(marker, "dirty")?.let { if (it !in setOf("0", "1", "false", "true", "on", "off")) fail("Invalid field state") }
            return value(marker, "fldCharType") ?: fail("Missing field control type")
        }
        // Word saves these built-in objects inside a control that does not supply new visible content.
        for (parent in root.descendants().toList()) for (node in parent.elements().toList()) if (local(node, "sdt")) {
            focus(node)
            val properties = node.elements().singleOrNull { local(it, "sdtPr") }
            val gallery = properties?.descendants()?.singleOrNull { local(it, "docPartGallery") }?.let { value(it, "val") }
            val watermark = gallery == "Watermarks" && parent === root && local(root, "hdr")
            if (gallery != "Table of Contents" && !watermark) continue
            val openingStyle = properties.elements().filter { local(it, "rPr") }
            val passiveOpening = if (!watermark) openingStyle.singleOrNull()?.takeIf(::savedContentsControlFormatting) else null
            val passiveEnd = node.elements().filter { local(it, "sdtEndPr") }.singleOrNull()?.takeIf { end ->
                end.attributes.isEmpty() && end.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                    (end.elements().isEmpty() || !watermark && end.elements().singleOrNull()?.let(::savedContentsControlFormatting) == true)
            }
            if (properties.elements().any { !local(it, "id") && !local(it, "docPartObj") && it !== passiveOpening } ||
                node.elements().any { !local(it, "sdtPr") && !local(it, "sdtContent") && it !== passiveEnd })
                fail(if (watermark) "Unsupported saved watermark control" else "Unsupported contents control")
            val ignoredStyle = passiveOpening?.descendants()?.toSet().orEmpty()
            if (properties.descendants().filterNot { it in ignoredStyle }.any { it.name.namespaceURI != W ||
                    it.name.localPart !in setOf("sdtPr", "id", "docPartObj", "docPartGallery", "docPartUnique") ||
                    it.attributes.keys.any { key -> key.namespaceURI != W || key.localPart != "val" } }) fail("Unsupported contents control property")
            val content = node.elements().singleOrNull { local(it, "sdtContent") } ?: fail("Missing contents control body")
            if (watermark) {
                val paragraph = content.elements().singleOrNull { local(it, "p") }
                    ?: fail("A saved watermark control requires one ordinary drawing paragraph")
                val run = paragraph.elements().singleOrNull { local(it, "r") }
                if (node.attributes.isNotEmpty() || content.attributes.isNotEmpty() ||
                    properties.elements().any { local(it, "id") && value(it, "val")?.toIntOrNull() == null } ||
                    properties.elements().count { local(it, "id") } > 1 ||
                    properties.elements().count { local(it, "docPartObj") } != 1 ||
                    paragraph.elements().any { !local(it, "pPr") && it !== run } || run == null ||
                    run.elements().count { local(it, "pict") || local(it, "drawing") } != 1 ||
                    run.elements().any { !local(it, "rPr") && !local(it, "pict") && !local(it, "drawing") })
                    fail("Unsupported saved watermark control")
            } else if (content.elements().none { p -> p.descendants().any { local(it, "instrText") &&
                    it.children.filterIsInstance<XmlText>().joinToString("") { t -> t.text }.trimStart().startsWith("TOC", true) } })
                fail("Contents control has no contents field")
            if (!watermark && local(parent, "body")) useStoredContents(content)
            val at = parent.children.indexOf(node)
            parent.children.removeAt(at); parent.children.addAll(at, content.children)
        }
        fun simple(code: String, cached: List<XmlElement>, form: Form?, origin: XmlElement, codeProperties: XmlElement?,
            conditional: WordConditionalPageNumbers.Condition? = null): List<XmlElement> {
            val parsed = instruction(code, fail)
            val kind = parsed.kind
            val contents = kind == "TOC"
            // Word prints nothing for a complete checkbox field with neither form data nor a cached result.
            if (kind == "FORMCHECKBOX" && form == null && cached.isEmpty()) return emptyList()
            if (kind == "FORMTEXT") {
                if (form == null) fail("Text input field requires its own form metadata")
            } else if ((kind == "FORMCHECKBOX") != (form != null)) fail("Checkbox field requires its own form metadata")
            val runs = cached.filter { local(it, "r") }
            val bookmarks = cached.filter { !local(it, "r") }
            if (!contents) for (marker in bookmarks) {
                val at = cached.indexOf(marker)
                if (local(marker, "bookmarkStart") && cached.take(at).any { local(it, "r") } ||
                    local(marker, "bookmarkEnd") && cached.drop(at + 1).any { local(it, "r") }) fail("Partial field-result bookmarks are not qualified")
            }
            val field = XmlElement(QName(W, "fldSimple", "w"), linkedMapOf(QName(W, "instr", "w") to code)).also { it.children.addAll(runs) }
            fieldOrigin(field, origin)
            if (kind == "SEQ" || pageBand && isPageCount(kind)) formatting(field, codeProperties)
            if (form != null) forms[field] = form
            if (conditional != null) conditionalPages[field] = conditional
            val start = cached.firstOrNull()
            val end = cached.lastOrNull()
            if (kind == "SET" && bookmarks.size == 2 && start != null && end != null && local(start, "bookmarkStart") &&
                local(end, "bookmarkEnd") && value(start, "name") == parsed.argument && ownedBookmarkMarkers(start, end)) {
                omitSetResultBookmark(requireNotNull(parsed.argument))
                return listOf(field)
            }
            return if (contents) listOf(field) else bookmarks.filter { local(it, "bookmarkStart") } + field + bookmarks.filter { local(it, "bookmarkEnd") }
        }
        for (container in root.descendants().filter { it.name.namespaceURI == W && it.name.localPart in setOf("body", "tc", "hdr", "ftr", "txbxContent", "footnote", "endnote") }.toList()) {
            var beginning: XmlElement? = null
            var depth = 0
            var separated = false
            val code = StringBuilder()
            val cached = mutableListOf<XmlElement>()
            var multi = false
            var form: Form? = null
            var fieldStart: XmlElement? = null
            var codeProperties: XmlElement? = null
            var codeStyleSelected = false
            var openingHasCachedContent = false
            var conditionalOperand: StringBuilder? = null
            var operandSeparated = false
            var conditionalOperands = 0
            for (paragraph in container.elements().toList()) {
                if (!local(paragraph, "p")) { if (depth != 0) fail("Field crosses a structural boundary"); continue }
                focus(paragraph)
                val output = mutableListOf<dev.nuaforma.docx.pdf.adapters.ooxml.XmlNode>()
                if (depth != 0) multi = true
                var cacheOnClosingLine = false
                for (node in paragraph.children) {
                    if (node is XmlElement) focus(node)
                    if (node !is XmlElement) { if (depth == 0) output += node; continue }
                    if (local(node, "pPr")) { output += node; continue }
                    val marker = control(node)
                    if (depth != 0 && separated && (depth != 1 || marker?.let { value(it, "fldCharType") } != "end")) {
                        cacheOnClosingLine = true
                        if (beginning === paragraph) openingHasCachedContent = true
                    }
                    val operandCode = conditionalOperand
                    if (operandCode != null) {
                        if (marker != null) {
                            when (validateControl(node, marker)) {
                                "separate" -> {
                                    if (operandSeparated) fail("Duplicate conditional page operand separator")
                                    operandSeparated = true
                                }
                                "end" -> {
                                    if (!operandCode.toString().trim().equals("PAGE", ignoreCase = true))
                                        fail("A conditional page number can reference only ordinary PAGE fields")
                                    code.append(WordConditionalPageNumbers.operand)
                                    conditionalOperand = null
                                    conditionalOperands++
                                }
                                else -> fail("Nested fields inside a conditional page operand are unsupported")
                            }
                        } else {
                            if (!local(node, "r") || node.elements().any {
                                    !local(it, "rPr") && if (operandSeparated) !local(it, "t") && !local(it, "instrText") else !local(it, "instrText")
                                }) fail("Unsupported conditional page operand content")
                            for (text in node.elements().filter { local(it, "instrText") || local(it, "t") }) {
                                if (text.elements().isNotEmpty()) fail("Invalid conditional page operand")
                                if (!operandSeparated) {
                                    operandCode.append(text.children.filterIsInstance<XmlText>().joinToString("") { it.text })
                                    if (operandCode.length > 32) fail("Conditional page operand exceeds its limit")
                                }
                            }
                        }
                        continue
                    }
                    if (marker != null) {
                        when (validateControl(node, marker)) {
                            "begin" -> {
                                if (depth == 0) {
                                    beginning = paragraph; code.setLength(0); cached.clear(); separated = false; multi = false
                                    fieldStart = marker
                                    codeProperties = null; codeStyleSelected = false; openingHasCachedContent = false
                                    conditionalOperands = 0
                                    form = marker.elements().singleOrNull()?.let { data -> Form(data, node.elements().singleOrNull { local(it, "rPr") }) }
                                }
                                else if (pageBand && depth == 1 && !multi && !separated && marker.elements().isEmpty() &&
                                    (WordConditionalPageNumbers.begins(code) || conditionalOperands == 1)) {
                                    conditionalOperand = StringBuilder()
                                    operandSeparated = false
                                    continue
                                } else if (!separated || instruction(code.toString(), fail).kind != "TOC") fail("Nested fields are outside this profile")
                                else if (marker.elements().isNotEmpty()) fail("Nested form metadata is outside this profile")
                                if (++depth > 16) fail("Excessively nested field cache")
                            }
                            "separate" -> { if (depth == 0 || depth == 1 && separated) fail("Unmatched field separator"); if (depth == 1) separated = true }
                            "end" -> {
                                if (depth == 0) fail("Unmatched or uncached field end")
                                val conditional = if (depth == 1 && conditionalOperands > 0)
                                    WordConditionalPageNumbers.parse(code.toString(), fail) else null
                                val fieldCode = if (conditional != null) "PAGE" else code.toString()
                                if (depth == 1) {
                                    val kind = instruction(fieldCode, fail).kind
                                    val pageCount = pageBand && !multi && isPageCount(kind)
                                    if (!separated && kind != "SET" && !pageCount || conditional != null && !pageCount)
                                        fail("Unmatched or uncached field end")
                                    if (separated && pageCount && conditional == null && cached.none { local(it, "r") })
                                        fail("Page-field separator requires a result sample")
                                }
                                depth--
                                if (depth == 0) {
                                    if (conditional != null && form != null) fail("Unexpected conditional page field form metadata")
                                    val field = simple(fieldCode, cached, form, requireNotNull(fieldStart), codeProperties, conditional)
                                    if (multi) {
                                        if (instruction(code.toString(), fail).kind != "TOC") fail("Only contents fields may span paragraphs")
                                        val start = requireNotNull(beginning)
                                        val opening = start.elements().filterNot { local(it, "pPr") }
                                        val target = if (opening.all { local(it, "fldSimple") }) start else {
                                            val plainPrefix = opening.all { run ->
                                                local(run, "r") && run.elements().all { local(it, "rPr") || local(it, "t") }
                                            } && opening.flatMap { it.elements() }.filter { local(it, "t") }.any { text ->
                                                text.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }
                                            }
                                            if (openingHasCachedContent || !plainPrefix || start.elements().any {
                                                    local(it, "pPr") && it.elements().any { property -> local(property, "sectPr") }
                                                }) fail("Contents must occupy standalone paragraphs")
                                            // Word keeps the preceding ordinary paragraph if the saved contents begin on the next one.
                                            XmlElement(QName(W, "p", "w")).also { contentsParagraph ->
                                                fieldOrigin(contentsParagraph, start)
                                                container.children.add(container.children.indexOf(start) + 1, contentsParagraph)
                                            }
                                        }
                                        target.children += field
                                    } else output.addAll(field)
                                }
                            }
                            else -> fail("Unknown field control")
                        }
                    } else if (depth != 0) {
                        if (depth == 1 && !separated) {
                            if (!local(node, "r") || node.elements().any { !local(it, "rPr") && !local(it, "instrText") }) fail("Invalid field instruction run")
                            for (text in node.elements().filter { local(it, "instrText") }) {
                                if (text.elements().isNotEmpty()) fail("Invalid field instruction text")
                                val fragment = text.children.filterIsInstance<XmlText>().joinToString("") { it.text }
                                if (conditionalOperands > 0 && WordConditionalPageNumbers.operand in fragment) fail("Invalid field instruction marker")
                                if (!codeStyleSelected && fragment.any { !it.isWhitespace() }) {
                                    val properties = node.elements().filter { local(it, "rPr") }
                                    if (properties.size > 1) fail("Duplicate field-code run properties")
                                    codeProperties = properties.singleOrNull(); codeStyleSelected = true
                                }
                                code.append(fragment)
                                if (code.length > 2_048) fail("Field instruction budget exceeded")
                            }
                        } else if (depth == 1) {
                            if (local(node, "r") || local(node, "bookmarkStart") || local(node, "bookmarkEnd")) cached += node
                            else if (instruction(code.toString(), fail).kind != "TOC") fail("Unsupported field-result structure")
                        }
                    } else output += node
                }
                paragraph.children.clear(); paragraph.children.addAll(output)
                if (multi && beginning !== paragraph) {
                    val tail = paragraph.elements().any { !local(it, "pPr") }
                    if (tail && (depth != 0 || cacheOnClosingLine))
                        fail("Text after multi-paragraph contents requires a separate paragraph")
                    val sectionEnd = paragraph.elements().any { local(it, "pPr") && it.elements().any { p -> local(p, "sectPr") } }
                    if (sectionEnd && (!local(container, "body") || depth != 0 || tail || cacheOnClosingLine))
                        fail("Contents crosses a section boundary")
                    // An otherwise empty closing paragraph can own a real section break.
                    if (!tail && !sectionEnd) container.children.remove(paragraph)
                }
                if (depth == 0) { multi = false; beginning = null }
            }
            if (depth != 0) fail("Unclosed complex field")
        }
        // Complex PAGEREF runs that survive TOC cache removal can belong to one owning hyperlink.
        for (link in root.descendants().filter { local(it, "hyperlink") }.toList()) {
            if (link.elements().none { control(it) != null }) continue
            focus(link)
            if (link.elements().any { !local(it, "r") } ||
                link.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                fail("Complex page references in hyperlinks require ordinary runs")
            val paragraph = XmlElement(QName(W, "p", "w")).also { it.children.addAll(link.children) }
            val body = XmlElement(QName(W, "body", "w")).also { it.children += paragraph }
            normalize(body, fail, forms, fieldOrigin, formatting, focus = focus)
            val fields = paragraph.elements().filter { local(it, "fldSimple") }
            if (fields.isEmpty() || fields.any { instruction(value(it, "instr") ?: fail("Missing hyperlink field instruction"), fail).kind != "PAGEREF" })
                fail("Only page-reference fields inside hyperlinks are qualified")
            link.children.clear()
            link.children.addAll(paragraph.children)
        }
    }
}
