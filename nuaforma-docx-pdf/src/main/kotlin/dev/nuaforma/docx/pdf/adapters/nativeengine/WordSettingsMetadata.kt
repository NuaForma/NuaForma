package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfEastAsianLineBreakRules

/** Editing metadata and compatibility switches whose dependent constructs remain separately qualified. */
internal class WordSettingsMetadata(private val context: GenerationContext) {
    data class Formatting(val additiveParagraphSpacing: Boolean = false, val flipLegacyMirrorIndents: Boolean = false,
        val overrideNormalTableStyle: Boolean = false, val openTypeFeatures: Boolean = false,
        val automaticHyphenation: Boolean = false, val underlineTrailingSpaces: Boolean? = null, val suppressBottomSpacing: Boolean = false,
        val suppressTopSpacing: XmlElement? = null, val lineGridInTables: Boolean = false,
        val justifySoftLineBreaks: Boolean = true, val gutterAtTop: Boolean = false,
        val ignoreNumberingIndentTab: Boolean = false, val preserveSameStyleSpacingInTables: Boolean = false,
        val splitPageBreakAndParagraphMark: Boolean = false, val ignoreTextBoxVerticalAlignment: Boolean = false,
        val ansiKerningPairs: Boolean = false, val doNotHyphenateCapitals: Boolean = false,
        val eastAsianLineBreaks: EastAsianLineBreaks? = null, val balanceCharacterGrid: Boolean = false,
        val balanceEastAsianSpaceWidth: Boolean = false)

    data class EastAsianLineBreaks(val language: String, val rules: PdfEastAsianLineBreakRules, val source: XmlElement)
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val word14 = "http://schemas.microsoft.com/office/word/2010/wordml"
    private val word15 = "http://schemas.microsoft.com/office/word/2012/wordml"
    private val wordDrawing = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private val vmlWord = "urn:schemas-microsoft-com:office:word"
    private val part = "word/settings.xml"
    private val compatibilityNames = setOf("overrideTableStyleFontSizeAndJustification", "enableOpenTypeFeatures",
        "doNotFlipMirrorIndents", "differentiateMultirowTableHeaders")
    private val editorToggles = setOf("removePersonalInformation", "removeDateAndTime", "doNotUseMarginsForDrawingGridOrigin",
        "doNotAutoCompressPictures", "trackRevisions", "doNotTrackMoves", "doNotTrackFormatting", "hideSpellingErrors", "hideGrammaticalErrors",
        "displayBackgroundShape", "doNotShadeFormData", "styleLockTheme", "styleLockQFSet", "gutterAtTop", "savePreviewPicture", "formsDesign",
        "doNotEmbedSmartTags",
        "printPostScriptOverText")
    private val drawingMeasures = setOf("drawingGridHorizontalSpacing", "drawingGridVerticalSpacing",
        "drawingGridHorizontalOrigin", "drawingGridVerticalOrigin", "displayHorizontalDrawingGridEvery", "displayVerticalDrawingGridEvery")
    private val scriptsWithoutFarEastLayout = setOf(Character.UnicodeScript.LATIN, Character.UnicodeScript.GREEK,
        Character.UnicodeScript.CYRILLIC, Character.UnicodeScript.ARABIC)
    private val fieldsWithQualifiedFarEastInputs = Regex("(?i)^(PAGE|PAGEREF|TOC)(?:\\s|$)")

    fun normalizeGrid(node: XmlElement, reject: () -> Nothing): Boolean {
        leaf(node, setOf("type", "linePitch", "charSpace"), reject)
        val type = node.attribute(word, "type")
        if (type !in setOf(null, "default", "lines", "linesAndChars")) reject()
        val pitch = node.attribute(word, "linePitch")?.let { it.toIntOrNull() ?: reject() }
        val characterSpace = node.attribute(word, "charSpace")?.let { it.toIntOrNull() ?: reject() }
        if (type == "lines" && (pitch == null || pitch !in 20..288_000 || characterSpace !in setOf(null, 0))) reject()
        if (type == "linesAndChars" && (pitch == null || pitch !in 20..288_000 ||
                characterSpace == null || characterSpace !in -8192..8192)) reject()
        return type in setOf("lines", "linesAndChars")
    }

    fun validatePrintSwitchesSource(root: XmlElement, reject: (XmlElement) -> Nothing) =
        processPrintSwitches(root, omit = false, inactiveLineNumbers = true, reject = reject)

    private fun processPrintSwitches(root: XmlElement, omit: Boolean, inactiveLineNumbers: Boolean,
        keepParagraphGrid: Boolean = false, reject: (XmlElement) -> Nothing) {
        for (parent in root.descendants()) {
            context.checkActive()
            val name = parent.name.localPart
            if (parent.name.namespaceURI != word || name != "pPr" && name != "rPr") continue
            val switches = parent.elements().filter { it.name.localPart == "snapToGrid" ||
                name == "pPr" && inactiveLineNumbers && it.name.localPart == "suppressLineNumbers" }
            val seen = mutableSetOf<String>()
            for (flag in switches) {
                if (!seen.add(flag.name.localPart) || flag.name.namespaceURI != word) reject(flag)
                toggle(flag, word) { reject(flag) }
                if (omit && !(keepParagraphGrid && name == "pPr" && flag.name.localPart == "snapToGrid")) parent.children.remove(flag)
            }
        }
    }

    fun validateLineSpacingSource(root: XmlElement, reject: (XmlElement) -> Nothing) {
        val compatibility = root.elements().filter { it.name.namespaceURI == word && it.name.localPart == "compat" }
            .flatMap { it.elements() }
        for (name in listOf("suppressTopSpacing", "suppressBottomSpacing")) {
            val flags = compatibility.filter { it.name.localPart == name }
            if (flags.size > 1) reject(flags[1])
            val flag = flags.singleOrNull() ?: continue
            if (flag.name.namespaceURI != word) reject(flag)
            toggle(flag, word) { reject(flag) }
        }
    }

    fun validateEditingSource(root: XmlElement, reject: (XmlElement) -> Nothing) {
        if (root.name.namespaceURI != word || root.name.localPart != "settings") return
        val dpi = root.elements().filter { it.name.localPart == "defaultImageDpi" }
        if (dpi.size > 1) reject(dpi[1])
        for (node in dpi) {
            context.checkActive()
            imageSaveDpi(node) { reject(node) }
        }
        for (name in editorToggles) {
            context.checkActive()
            val matches = root.elements().filter { it.name.localPart == name }
            if (matches.size > 1) reject(matches[1])
            for (node in matches) {
                if (node.name.namespaceURI != word) reject(node)
                toggle(node, word) { reject(node) }
            }
        }
    }

    private fun imageSaveDpi(node: XmlElement, reject: () -> Nothing) {
        if (node.name.namespaceURI != word14 || node.name.localPart != "defaultImageDpi" ||
            node.elements().isNotEmpty() || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
            node.attributes.keys.any { it.namespaceURI != word14 || it.localPart != "val" }) reject()
        val value = node.attribute(word14, "val") ?: reject()
        if (!value.matches(Regex("[+]?[0-9]{1,10}")) || value.toLongOrNull() !in 0L..2_147_483_647L) reject()
    }

    fun validateReadOnlySource(root: XmlElement, reject: (XmlElement) -> Nothing) {
        if (root.name.namespaceURI != word || root.name.localPart != "settings") return
        val nodes = root.elements().filter { it.name.localPart == "writeProtection" }
        if (nodes.size > 1) reject(nodes[1])
        for (node in nodes) {
            context.checkActive()
            if (node.name.namespaceURI != word) reject(node)
            recommendation(node) { reject(node) }
        }
    }

    private fun recommendation(node: XmlElement, reject: () -> Nothing) {
        leaf(node, setOf("recommended"), reject)
        boolean(node.attribute(word, "recommended"), reject)
    }

    fun validateDocumentVariablesSource(root: XmlElement, reject: (XmlElement) -> Nothing) {
        if (root.name.namespaceURI != word || root.name.localPart != "settings") return
        val matches = root.elements().filter { it.name.localPart == "docVars" }
        if (matches.size > 1) reject(matches[1])
        val names = mutableSetOf<String>()
        var total = 0
        for (container in matches) {
            context.checkActive()
            if (container.name.namespaceURI != word || container.attributes.isNotEmpty() ||
                container.children.filterIsInstance<XmlText>().any { !it.text.isBlank() } || container.elements().size > 1_000) reject(container)
            for (node in container.elements()) {
                total += documentVariableSize(node, names, reject)
                if (total > 65_536) reject(node)
            }
        }
    }

    private fun documentVariableSize(node: XmlElement, names: MutableSet<String>, reject: (XmlElement) -> Nothing): Int {
        context.checkActive()
        if (node.name.namespaceURI != word || node.name.localPart != "docVar") reject(node)
        leaf(node, setOf("name", "val")) { reject(node) }
        val name = node.attribute(word, "name") ?: reject(node)
        val value = node.attribute(word, "val") ?: reject(node)
        if (name.isBlank() || name.length > 255 || name.any(Char::isISOControl) ||
            !names.add(name.lowercase(java.util.Locale.ROOT)) || value.length > 16_384) reject(node)
        return name.length + value.length
    }

    fun normalize(parts: Map<String, XmlElement>, failure: (String, XmlElement) -> NativeDocxReadException): Formatting {
        val hasEndnotes = parts["word/endnotes.xml"]?.elements()?.any {
            it.name.namespaceURI == word && it.name.localPart == "endnote" && it.attribute(word, "type") in setOf(null, "normal")
        } == true || parts.values.any { root ->
            root.descendants().any { it.name.namespaceURI == word && it.name.localPart == "endnoteReference" }
        }
        for ((name, root) in parts) WordSectionMetadata.normalizeForms(root, hasEndnotes) { node, _ -> throw failure(name, node) }
        val lineGrids = normalizeGrids(parts, failure)
        val inactiveLineNumbers = parts.values.none { root -> root.descendants().any { node ->
            context.checkActive()
            node.name.namespaceURI == word && node.name.localPart == "lnNumType"
        } }
        for ((name, root) in parts) processPrintSwitches(root, omit = true, inactiveLineNumbers, keepParagraphGrid = lineGrids) { flag ->
            throw failure(name, flag)
        }
        normalizeRightIndents(parts, failure)
        val settings = parts[part] ?: return Formatting()
        validateEditingSource(settings) { throw failure(part, it) }
        validateReadOnlySource(settings) { throw failure(part, it) }
        validateDocumentVariablesSource(settings) { throw failure(part, it) }
        settings.children.removeAll(settings.elements().filter { it.name.namespaceURI == word && it.name.localPart == "docVars" }.toSet())
        val compatibility = settings.elements().filter { it.name.namespaceURI == word && it.name.localPart == "compat" }
        if (compatibility.size > 1) throw failure(part, compatibility[1])
        val compatibilityMode = compatibility.singleOrNull()?.elements()?.singleOrNull {
            it.name.namespaceURI == word && it.name.localPart == "compatSetting" &&
                it.attribute(word, "name") == "compatibilityMode" && it.attribute(word, "uri") == "http://schemas.microsoft.com/office/word"
        }?.attribute(word, "val")
        val characterGridSpacings by lazy {
            parts["word/document.xml"]?.descendants()?.filter { section ->
                context.checkActive()
                section.name.namespaceURI == word && section.name.localPart == "sectPr"
            }?.map { section ->
                wordChild(section, "docGrid")?.takeIf { it.attribute(word, "type") == "linesAndChars" }
                    ?.attribute(word, "charSpace")?.toIntOrNull()
            }?.toList().orEmpty()
        }
        val modernEastAsianCompatibility = compatibilityMode in setOf("14", "15")
        val automaticHyphenation = settings.elements().any {
            it.name.namespaceURI == word && it.name.localPart == "autoHyphenation" &&
                it.attribute(word, "val") !in setOf("0", "false", "off")
        }
        var formatting = Formatting()
        var gutterAtTop = false
        val headerDefaults = settings.elements().filter { it.name.namespaceURI == word && it.name.localPart == "hdrShapeDefaults" }
        if (headerDefaults.size > 1) throw failure(part, headerDefaults[1])
        val editorNames = mutableSetOf<String>()
        val writingStyles = mutableSetOf<Pair<String, String>>()
        WordHeaderControlDirection.normalize(parts, context)
        val complexText = WordAuthoringMetadata.containsComplexText(parts.values)
        fun containsWordNode(predicate: (XmlElement) -> Boolean): Boolean = parts.values.any { root ->
            root.descendants().any { node ->
                context.checkActive()
                node.name.namespaceURI == word && predicate(node)
            }
        }

        fun containsText(node: XmlElement, predicate: (Char) -> Boolean): Boolean =
            node.children.filterIsInstance<XmlText>().any { text -> text.text.any(predicate) }

        fun eastAsianPunctuation(point: Int) = point in 0x3000..0x303F || point in 0xFE10..0xFE6F || point in 0xFF00..0xFFEF

        fun hasEastAsianPunctuation(node: XmlElement) = containsText(node) { eastAsianPunctuation(it.code) }

        fun hasFarEastLayoutRisk(text: String): Boolean = text.codePoints().anyMatch { point ->
            eastAsianPunctuation(point) || Character.isLetter(point) && Character.UnicodeScript.of(point) !in scriptsWithoutFarEastLayout
        }

        fun hasUnqualifiedFarEastField(instruction: String): Boolean =
            !fieldsWithQualifiedFarEastInputs.containsMatchIn(instruction.trim()) || hasFarEastLayoutRisk(instruction)

        fun hasArabicText(node: XmlElement): Boolean = node.name.localPart == "t" &&
            node.children.filterIsInstance<XmlText>().any { text ->
                text.text.codePoints().anyMatch { point -> Character.isLetter(point) &&
                    Character.UnicodeScript.of(point) == Character.UnicodeScript.ARABIC }
            }

        fun eastAsianLanguage(tag: String?): Boolean {
            val subtags = tag.orEmpty().lowercase().split('-', '_')
            return subtags.first() in setOf("ja", "zh", "ko", "yue", "wuu", "nan", "hak", "cmn") ||
                subtags.drop(1).any { it in setOf("hans", "hant", "jpan", "kore", "hang", "hani") }
        }

        fun hasWrappingFloats(): Boolean = parts.values.any { root ->
            root.descendants().any { node ->
                context.checkActive()
                canWrapFloatingObject(node)
            }
        }

        fun inactiveLegacyProperty(name: String): Boolean = when (name) {
            // Modern Word derives the layout engine from the actual script ranges.
            "useFELayout" -> modernEastAsianCompatibility || !complexText || containsWordNode(::hasArabicText) && !containsWordNode { node ->
                when (node.name.localPart) {
                    "sym", "noLineBreaksAfter", "noLineBreaksBefore" -> true
                    "t" -> node.children.filterIsInstance<XmlText>().any { hasFarEastLayoutRisk(it.text) }
                    "instrText" -> hasUnqualifiedFarEastField(node.children.filterIsInstance<XmlText>().joinToString("") { it.text })
                    "lvlText" -> node.attribute(word, "val")?.let(::hasFarEastLayoutRisk) == true
                    "fldSimple" -> hasUnqualifiedFarEastField(node.attribute(word, "instr").orEmpty())
                    else -> false
                }
            }
            "balanceSingleByteDoubleByteWidth" -> {
                val previousLatinProfile = !complexText && !containsWordNode { node ->
                    node.name.localPart == "t" && hasEastAsianPunctuation(node)
                }
                previousLatinProfile || parts.values.none { root ->
                    root.descendants().any { node ->
                        context.checkActive()
                        val name = node.name.localPart
                        name == "t" && containsText(node) { it.isWhitespace() || it in setOf('\u00A0', '\u2007', '\u202F') } ||
                            node.name.namespaceURI == word && name in setOf("fldSimple", "fldChar", "instrText", "sym")
                    }
                }
            }
            "spaceForUL" -> modernEastAsianCompatibility || !containsWordNode { node ->
                node.name.localPart in setOf("fldSimple", "fldChar", "instrText", "hyperlink") ||
                    node.name.localPart == "u" && node.attribute(word, "val") != "none"
            } || !containsWordNode { node ->
                when (node.name.localPart) {
                    "t" -> node.children.filterIsInstance<XmlText>().any { hasFarEastLayoutRisk(it.text) }
                    "lvlText" -> node.attribute(word, "val")?.let(::hasFarEastLayoutRisk) == true
                    "rFonts" -> node.attribute(word, "hint") == "eastAsia"
                    "fldSimple", "instrText", "sym" -> true
                    else -> false
                }
            }
            "doNotLeaveBackslashAlone" -> !containsWordNode { node ->
                when (node.name.localPart) {
                    "t" -> containsText(node) { it == '\\' }
                    "lvlText" -> node.attribute(word, "val")?.contains('\\') == true
                    "fldSimple" -> !numericPageField(node.attribute(word, "instr").orEmpty())
                    "instrText" -> !numericPageField(node.children.filterIsInstance<XmlText>().joinToString("") { it.text })
                    "sym" -> true
                    else -> false
                }
            }
            "useAltKinsokuLineBreakRules" -> !complexText && !containsWordNode { node ->
                when (node.name.localPart) {
                    "lang", "themeFontLang" -> eastAsianLanguage(node.attribute(word, "val")) ||
                        eastAsianLanguage(node.attribute(word, "eastAsia"))
                    "t" -> hasEastAsianPunctuation(node)
                    "kinsoku" -> node.attribute(word, "val") !in setOf("0", "false", "off")
                    "noLineBreaksAfter", "noLineBreaksBefore", "sym" -> true
                    else -> false
                }
            }
            "doNotSuppressIndentation" -> !hasWrappingFloats()
            "doNotAutofitConstrainedTables" -> !containsWordNode { node ->
                node.name.localPart == "tbl" && !hasFixedTableLayout(node)
            } || !hasWrappingFloats()
            "autofitToFirstFixedWidthCell" -> !containsWordNode { node ->
                node.name.localPart == "tbl" && !hasFixedTableLayout(node) && canAutoFitUnspecifiedCells(node)
            }
            "doNotVertAlignCellWithSp" -> !containsWordNode { node ->
                node.name.localPart == "tc" && hasPotentialFloatingCellContent(node)
            }
            "doNotBreakConstrainedForcedTable" -> !containsWordNode { it.name.localPart == "tblpPr" }
            "cachedColBalance" -> !containsWordNode { node ->
                node.name.localPart == "cols" &&
                    (node.attribute(word, "num") !in setOf(null, "1") || node.elements().isNotEmpty())
            }
            "displayHangulFixedWidth" -> !containsWordNode { node ->
                when (node.name.localPart) {
                    "sym" -> true
                    "t", "instrText" -> node.children.filterIsInstance<XmlText>().any { containsHangul(it.text) }
                    "fldSimple" -> node.attribute(word, "instr")?.let(::containsHangul) == true
                    else -> false
                }
            }
            "allowHyphenationAtTrackBottom" -> !automaticHyphenation && !containsWordNode { node ->
                node.name.localPart in setOf("softHyphen", "sym", "fldSimple", "instrText") ||
                    node.name.localPart == "t" && containsText(node) { it == '-' || it == '\u00AD' || it == '\u2010' }
            }
            "shapeLayoutLikeWW8" -> parts.values.none { root ->
                root.descendants().any { node ->
                    context.checkActive()
                    canUseWord97Wrapping(node)
                }
            }
            else -> error("Unknown legacy compatibility property")
        }

        val smartTagTypes = mutableSetOf<Pair<String, String>>()
        for (child in settings.elements()) {
            context.checkActive()

            fun valid(condition: Boolean) { if (!condition) throw failure(part, child) }

            if (child.name.namespaceURI == word14 && child.name.localPart == "defaultImageDpi") {
                imageSaveDpi(child) { throw failure(part, child) }
                settings.children.remove(child)
            } else if (child.name.namespaceURI == word && child.name.localPart == "smartTagType") {
                leaf(child, setOf("namespaceuri", "name")) { throw failure(part, child) }
                val identity = WordAuthoringMetadata.smartTagIdentity(child, "namespaceuri", "name")
                valid(identity != null && smartTagTypes.add(identity))
                settings.children.remove(child)
            } else if (child.name.namespaceURI == word && child.name.localPart == "stylePaneSortMethod") {
                valid(editorNames.add(child.name.localPart))
                leaf(child, setOf("val")) { throw failure(part, child) }
                valid(child.attribute(word, "val") in setOf("name", "priority", "font", "basedOn", "type", "default", "0000", "0001", "0002", "0003", "0004", "0005"))
                settings.children.remove(child)
            } else if (child.name.namespaceURI == word && child.name.localPart in editorToggles + drawingMeasures) {
                valid(editorNames.add(child.name.localPart))
                if (child.name.localPart in editorToggles) {
                    val enabled = toggle(child, word) { throw failure(part, child) }
                    if (child.name.localPart == "gutterAtTop") gutterAtTop = enabled
                    if (child.name.localPart == "formsDesign" && enabled)
                        valid(!containsWordNode { it.name.localPart == "showingPlcHdr" })
                    if (child.name.localPart == "printPostScriptOverText" && enabled)
                        valid(!containsWordNode { it.name.localPart in setOf("fldSimple", "fldChar", "instrText", "delInstrText") })
                } else {
                    leaf(child, setOf("val")) { throw failure(part, child) }
                    val value = child.attribute(word, "val")
                    valid(value != null && value.matches(Regex("[0-9]{1,10}")) && value.toLongOrNull() in 0L..2_147_483_647L)
                    if (child.name.localPart.endsWith("Spacing")) valid(value != "0" && value?.toLongOrNull() != 0L)
                }
                settings.children.remove(child)
            } else if (child.name.namespaceURI == word15 && child.name.localPart == "chartTrackingRefBased") {
                toggle(child, word15) { throw failure(part, child) }
                settings.children.remove(child)
            } else if (child.name.namespaceURI == word) when (child.name.localPart) {
                "activeWritingStyle" -> {
                    leaf(child, setOf("lang", "vendorID", "dllVersion", "nlCheck", "checkStyle", "appName")) { throw failure(part, child) }
                    valid(child.attributes.values.all { it.isNotBlank() && it.length <= 255 && it.none(Char::isISOControl) })
                    val language = child.attribute(word, "lang")
                    valid(language != null && language.matches(Regex("[A-Za-z0-9_-]{1,85}")))
                    val application = child.attribute(word, "appName") ?: ""
                    valid(writingStyles.size < 64 && writingStyles.add(language!! to application))
                    for (name in listOf("nlCheck", "checkStyle")) child.attribute(word, name)?.let { boolean(it) { throw failure(part, child) } }
                    settings.children.remove(child)
                }
                "autoHyphenation" -> {
                    valid(editorNames.add(child.name.localPart))
                    toggle(child, word) { throw failure(part, child) }
                    formatting = formatting.copy(automaticHyphenation = boolean(child.attribute(word, "val")) { throw failure(part, child) })
                    settings.children.remove(child)
                }
                "bordersDoNotSurroundHeader", "bordersDoNotSurroundFooter" -> {
                    valid(editorNames.add(child.name.localPart))
                    val enabled = toggle(child, word) { throw failure(part, child) }
                    if (enabled) valid(!containsWordNode { it.name.localPart == "pgBorders" })
                    settings.children.remove(child)
                }
                "doNotValidateAgainstSchema", "doNotDemarcateInvalidXml" -> {
                    valid(editorNames.add(child.name.localPart))
                    toggle(child, word) { throw failure(part, child) }
                    // Editor schema checks do not change printed content or our package validation.
                    valid(!containsWordNode { it.name.localPart in setOf("customXml", "customXmlPr", "dataBinding", "attachedSchema") })
                    settings.children.remove(child)
                }
                "doNotHyphenateCaps" -> {
                    valid(editorNames.add(child.name.localPart))
                    val enabled = toggle(child, word) { throw failure(part, child) }
                    formatting = formatting.copy(doNotHyphenateCapitals = enabled)
                    settings.children.remove(child)
                }
                "embedTrueTypeFonts", "saveSubsetFonts" -> {
                    valid(editorNames.add(child.name.localPart))
                    toggle(child, word) { throw failure(part, child) }
                    settings.children.remove(child)
                }
                "embedSystemFonts", "doNotIncludeSubdocsInStats", "noPunctuationKerning" -> {
                    toggle(child, word) { throw failure(part, child) }
                    settings.children.remove(child)
                }
                "stylePaneFormatFilter" -> {
                    val filters = setOf("allStyles", "alternateStyleNames", "clearFormatting", "customStyles",
                        "directFormattingOnNumbering", "directFormattingOnParagraphs", "directFormattingOnRuns",
                        "directFormattingOnTables", "headingStyles", "latentStyles", "numberingStyles", "stylesInUse",
                        "tableStyles", "top3HeadingStyles", "visibleStyles")
                    leaf(child, filters + "val") { throw failure(part, child) }
                    valid(child.attribute(word, "val")?.matches(Regex("[A-Fa-f0-9]{4}")) != false)
                    valid(child.attributes.filterKeys { it.localPart in filters }.values.all { it in setOf("1", "0", "true", "false", "on", "off") })
                    settings.children.remove(child)
                }
                "writeProtection" -> {
                    recommendation(child) { throw failure(part, child) }
                    settings.children.remove(child)
                }
                "documentProtection" -> {
                    protection(child) { throw failure(part, child) }
                    settings.children.remove(child)
                }
                "hdrShapeDefaults" -> {
                    WordShapeIdentifiers(context).validate(child, noLegacyBandShapes = {
                        parts.values.filter { root ->
                            root.name.namespaceURI == word && root.name.localPart in setOf("hdr", "ftr")
                        }.none { root ->
                            root.descendants().any { node ->
                                context.checkActive()
                                node.name.namespaceURI == "urn:schemas-microsoft-com:vml"
                            }
                        }
                    }) { throw failure(part, child) }
                    settings.children.remove(child)
                }
                "compat" -> {
                    val traditionalChinese = wordChild(settings, "themeFontLang")?.attribute(word, "eastAsia")
                        .equals("zh-TW", ignoreCase = true)
                    val resolved = compatibility(child, ::inactiveLegacyProperty, { characterGridSpacings }, compatibilityMode == "15",
                        traditionalSpaceBalancing = { traditionalChinese && widthBalancingFieldsArePassive(parts) }) { failure(part, it) }
                    formatting = resolved.copy(automaticHyphenation = formatting.automaticHyphenation,
                        doNotHyphenateCapitals = formatting.doNotHyphenateCapitals)
                }
            }
        }
        val eastAsianLineBreaks = normalizeEastAsianLineBreaks(settings) { failure(part, it) }
        return formatting.copy(gutterAtTop = gutterAtTop, eastAsianLineBreaks = eastAsianLineBreaks)
    }

    private fun normalizeEastAsianLineBreaks(settings: XmlElement,
        failure: (XmlElement) -> NativeDocxReadException): EastAsianLineBreaks? {
        val nodes = settings.elements().filter { it.name.localPart in setOf("noLineBreaksBefore", "noLineBreaksAfter") }
        val first = nodes.firstOrNull() ?: return null
        val language = "zh-CN"
        val values = mutableMapOf<String, String>()
        for (node in nodes) {
            context.checkActive()
            val name = node.name.localPart
            if (node.name.namespaceURI != word || name in values ||
                !node.attribute(word, "lang").equals(language, ignoreCase = true)) throw failure(node)
            leaf(node, setOf("lang", "val")) { throw failure(node) }
            values[name] = node.attribute(word, "val") ?: throw failure(node)
        }
        val rules = try {
            PdfEastAsianLineBreakRules(values["noLineBreaksBefore"].orEmpty(), values["noLineBreaksAfter"].orEmpty())
        } catch (_: IllegalArgumentException) {
            throw failure(first)
        }
        settings.children.removeAll(nodes.toSet())
        return EastAsianLineBreaks(language, rules, first)
    }

    /** A line-only grid never adjusts horizontal paragraph indents. */
    private fun normalizeRightIndents(parts: Map<String, XmlElement>, failure: (String, XmlElement) -> NativeDocxReadException) {
        for ((part, root) in parts) for (parent in root.descendants().filter { it.name.namespaceURI == word && it.name.localPart == "pPr" }) {
            val switches = parent.elements().filter { it.name.namespaceURI == word && it.name.localPart == "adjustRightInd" }
            if (switches.size > 1) throw failure(part, switches[1])
            for (node in switches) {
                context.checkActive()
                toggle(node, word) { throw failure(part, node) }
                parent.children.remove(node)
            }
        }
    }

    private fun normalizeGrids(parts: Map<String, XmlElement>, failure: (String, XmlElement) -> NativeDocxReadException): Boolean {
        val hasRunGridSwitches by lazy {
            parts.values.any { part -> part.descendants().any { node ->
                context.checkActive()
                node.name.namespaceURI == word && node.name.localPart == "rPr" && wordChild(node, "snapToGrid") != null
            } }
        }
        var active = false
        for ((name, root) in parts) for (section in root.descendants().filter { it.name.namespaceURI == word && it.name.localPart == "sectPr" }) {
            val grids = section.elements().filter { it.name.namespaceURI == word && it.name.localPart == "docGrid" }
            if (grids.size > 1) throw failure(name, grids[1])
            for (grid in grids) {
                context.checkActive()
                if (normalizeGrid(grid) { throw failure(name, grid) }) {
                    if (grid.attribute(word, "type") == "linesAndChars" &&
                        grid.attribute(word, "charSpace")?.toIntOrNull() != 0 && hasRunGridSwitches) throw failure(name, grid)
                    active = true
                } else section.children.remove(grid)
            }
        }
        return active
    }

    private fun canWrapFloatingObject(node: XmlElement): Boolean = when (node.name.namespaceURI) {
        word -> node.name.localPart in setOf("framePr", "tblpPr")
        vmlWord -> node.name.localPart == "wrap" && node.attribute("", "type") !in setOf("none", "topAndBottom")
        wordDrawing -> node.name.localPart == "anchor" && node.elements().filter {
            it.name.namespaceURI == wordDrawing && it.name.localPart.startsWith("wrap")
        }.singleOrNull()?.name?.localPart !in setOf("wrapNone", "wrapTopAndBottom")
        else -> false
    }

    private fun widthBalancingFieldsArePassive(parts: Map<String, XmlElement>): Boolean = parts.all { (part, root) ->
        val textSlots = root.descendants().filter { node ->
            context.checkActive()
            node.name.namespaceURI == word
        }
        val fields = textSlots.filter { it.name.localPart in setOf("fldSimple", "fldChar", "instrText", "sym") }.toList()
        fields.isEmpty() || part.matches(Regex("word/(?:header|footer)[1-9][0-9]?\\.xml")) &&
            textSlots.none { node ->
                node.name.localPart == "t" && node.children.filterIsInstance<XmlText>().any { text ->
                    text.text.codePoints().anyMatch(WordEastAsianFontSelection::usesEastAsianSlot)
                }
            } && fields.all { node ->
                when (node.name.localPart) {
                    "fldSimple" -> numericPageField(node.attribute(word, "instr").orEmpty())
                    "instrText" -> numericPageField(node.children.filterIsInstance<XmlText>().joinToString("") { it.text })
                    "fldChar" -> true
                    else -> false
                }
            }
    }

    private fun numericPageField(code: String): Boolean = try {
        val instruction = NativeDocxFields.instruction(code) { message -> throw IllegalArgumentException(message) }
        NativeDocxFields.isPageCount(instruction.kind)
    } catch (_: IllegalArgumentException) {
        false
    }

    private fun hasFixedTableLayout(table: XmlElement): Boolean =
        wordChild(table, "tblPr")?.let { wordChild(it, "tblLayout") }?.attribute(word, "type") == "fixed"

    private fun hasPotentialFloatingCellContent(cell: XmlElement): Boolean = cell.descendants().any { node ->
        context.checkActive()
        when (node.name.namespaceURI) {
            wordDrawing -> node.name.localPart == "anchor"
            word -> node.name.localPart in setOf("pict", "framePr")
            else -> false
        }
    }

    private fun canAutoFitUnspecifiedCells(table: XmlElement): Boolean {
        val entries = table.elements()
        if (entries.any { it.name.namespaceURI != word || it.name.localPart !in setOf("tblPr", "tblGrid", "tr") }) return true
        return entries.filter { it.name.localPart == "tr" }.any { row ->
            row.elements().any cellEntry@{ cell ->
                context.checkActive()
                if (cell.name.namespaceURI != word) return@cellEntry true
                if (cell.name.localPart in setOf("trPr", "tblPrEx")) return@cellEntry false
                if (cell.name.localPart != "tc") return@cellEntry true
                val width = wordChild(cell, "tcPr")?.let { wordChild(it, "tcW") }
                width?.attribute(word, "type") !in setOf("dxa", "pct") ||
                    (width?.attribute(word, "w")?.toIntOrNull() ?: 0) <= 0
            }
        }
    }

    private fun wordChild(parent: XmlElement, local: String): XmlElement? =
        parent.elements().singleOrNull { it.name.namespaceURI == word && it.name.localPart == local }

    private fun containsHangul(text: String): Boolean =
        text.codePoints().anyMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HANGUL }

    private fun canUseWord97Wrapping(node: XmlElement): Boolean {
        val name = node.name.localPart
        if (node.name.namespaceURI == word && name in setOf("framePr", "tblpPr")) return true
        if (node.name.namespaceURI == vmlWord && name == "wrap") return node.attribute("", "type") != "none"
        if (node.name.namespaceURI != wordDrawing || name != "anchor") return false
        val properties = node.elements().filter { it.name.namespaceURI == wordDrawing }
        if (properties.none { it.name.localPart in setOf("wrapSquare", "wrapTight", "wrapTopAndBottom") }) return false
        // The Word 97 exception requires a negative vertical offset relative to the owning line.
        val vertical = properties.singleOrNull { it.name.localPart == "positionV" } ?: return true
        if (vertical.attribute("", "relativeFrom") in setOf("page", "margin", "paragraph", "topMargin", "bottomMargin", "insideMargin", "outsideMargin")) return false
        if (vertical.attribute("", "relativeFrom") != "line") return true
        val offset = vertical.elements().singleOrNull { it.name.namespaceURI == wordDrawing && it.name.localPart == "posOffset" }
            ?.children?.filterIsInstance<XmlText>()?.joinToString("") { it.text }?.trim()?.toLongOrNull() ?: return true
        return offset < 0
    }

    private fun compatibility(root: XmlElement, inactiveLegacyProperty: (String) -> Boolean,
        characterGridSpacings: () -> List<Int?>, modernWidthBalance: Boolean,
        traditionalSpaceBalancing: () -> Boolean,
        failure: (XmlElement) -> NativeDocxReadException): Formatting {
        val names = mutableSetOf<String>()
        val allowTrackBottomHyphenation = "allowHyphenationAtTrackBottom"
        val word2013TrackBottomHyphenation = "useWord2013TrackBottomHyphenation"
        val allowTrackBottom = root.elements().singleOrNull {
            it.name.namespaceURI == word && it.name.localPart == "compatSetting" &&
                it.attribute(word, "name") == allowTrackBottomHyphenation
        }?.attribute(word, "val")
        var additive = false
        var flipMirror = false
        var overrideNormal = false
        var openType = false
        var trailingSpaces: Boolean? = null
        var suppressBottomSpacing = false
        var suppressTopSpacing: XmlElement? = null
        var lineGridInTables = false
        var justifySoftLineBreaks = true
        var ignoreNumberingIndentTab = false
        var preserveSameStyleSpacingInTables = false
        var splitPageBreakAndParagraphMark = false
        var ignoreTextBoxVerticalAlignment = false
        var ansiKerningPairs = false
        var balanceCharacterGrid = false
        var balanceEastAsianSpaceWidth = false
        for (setting in root.elements()) {
            context.checkActive()

            fun reject(): Nothing = throw failure(setting)

            if (setting.name.namespaceURI != word) continue
            if (setting.name.localPart in setOf("ulTrailSpace", "useFELayout", "suppressBottomSpacing", "suppressTopSpacing",
                    "adjustLineHeightInTable", "doNotExpandShiftReturn", "doNotUseIndentAsNumberingTabStop", "allowSpaceOfSameStyleInTable",
                    "splitPgBreakAndParaMark", "doNotVertAlignInTxbx", "useAnsiKerningPairs")) {
                if (!names.add(setting.name.localPart)) reject()
                toggle(setting, word, ::reject)
                val enabled = boolean(setting.attribute(word, "val"), ::reject)
                if (setting.name.localPart == "useFELayout" && enabled && !inactiveLegacyProperty(setting.name.localPart)) reject()
                if (setting.name.localPart == "ulTrailSpace") trailingSpaces = enabled
                if (setting.name.localPart == "suppressBottomSpacing") suppressBottomSpacing = enabled
                if (setting.name.localPart == "adjustLineHeightInTable") lineGridInTables = enabled
                if (setting.name.localPart == "doNotExpandShiftReturn") justifySoftLineBreaks = !enabled
                if (setting.name.localPart == "doNotUseIndentAsNumberingTabStop") ignoreNumberingIndentTab = enabled
                if (setting.name.localPart == "allowSpaceOfSameStyleInTable") preserveSameStyleSpacingInTables = enabled
                if (setting.name.localPart == "splitPgBreakAndParaMark") splitPageBreakAndParagraphMark = enabled
                if (setting.name.localPart == "doNotVertAlignInTxbx") ignoreTextBoxVerticalAlignment = enabled
                if (setting.name.localPart == "useAnsiKerningPairs") ansiKerningPairs = enabled
                if (setting.name.localPart == "suppressTopSpacing" && enabled) suppressTopSpacing = setting
                root.children.remove(setting)
            } else if (setting.name.localPart == "useNormalStyleForList") {
                if (!names.add(setting.name.localPart)) reject()
                toggle(setting, word, ::reject)
                // Applying numbering in the editor can select a different style. Rendering reads the saved style.
                root.children.remove(setting)
            } else if (setting.name.localPart == "balanceSingleByteDoubleByteWidth") {
                val name = setting.name.localPart
                if (!names.add(name)) reject()
                toggle(setting, word, ::reject)
                if (boolean(setting.attribute(word, "val"), ::reject)) {
                    val spacings = characterGridSpacings()
                    if (spacings.any { it != null && it != 0 }) {
                        if (!modernWidthBalance || spacings.any { it == null || it !in 1..8192 }) reject()
                        balanceCharacterGrid = true
                    } else if (modernWidthBalance && traditionalSpaceBalancing()) {
                        balanceEastAsianSpaceWidth = true
                    } else if (!inactiveLegacyProperty(name)) reject()
                }
                root.children.remove(setting)
            } else if (setting.name.localPart in setOf("spaceForUL", "doNotLeaveBackslashAlone",
                    "useAltKinsokuLineBreakRules", "shapeLayoutLikeWW8", "doNotSuppressIndentation",
                    "doNotAutofitConstrainedTables", "autofitToFirstFixedWidthCell", "displayHangulFixedWidth",
                    "doNotVertAlignCellWithSp", "doNotBreakConstrainedForcedTable", "cachedColBalance")) {
                val name = setting.name.localPart
                if (!names.add(name)) reject()
                toggle(setting, word, ::reject)
                if (boolean(setting.attribute(word, "val"), ::reject) && !inactiveLegacyProperty(name)) reject()
                root.children.remove(setting)
            } else if (setting.name.localPart == "doNotUseHTMLParagraphAutoSpacing") {
                if (!names.add(setting.name.localPart)) reject()
                toggle(setting, word, ::reject)
                additive = boolean(setting.attribute(word, "val"), ::reject)
                root.children.remove(setting)
            } else if (setting.name.localPart == "compatSetting" && setting.attribute(word, "name") == allowTrackBottomHyphenation) {
                namedCompatibility(setting, names, ::reject)
                root.children.remove(setting)
            } else if (setting.name.localPart == "compatSetting" && setting.attribute(word, "name") == word2013TrackBottomHyphenation &&
                allowTrackBottom != null) {
                namedCompatibility(setting, names, ::reject)
                // The renderer permits supported discretionary breaks at the bottom of a track.
                // Word ignores its secondary setting when explicitly allowed to break there.
                if (!boolean(allowTrackBottom, ::reject) && !inactiveLegacyProperty(allowTrackBottomHyphenation)) reject()
                root.children.remove(setting)
            } else if (setting.name.localPart == "compatSetting" && setting.attribute(word, "name") in compatibilityNames) {
                namedCompatibility(setting, names, ::reject)
                if (setting.attribute(word, "name") == "doNotFlipMirrorIndents") flipMirror = !boolean(setting.attribute(word, "val"), ::reject)
                if (setting.attribute(word, "name") == "overrideTableStyleFontSizeAndJustification") overrideNormal = boolean(setting.attribute(word, "val"), ::reject)
                if (setting.attribute(word, "name") == "enableOpenTypeFeatures") openType = boolean(setting.attribute(word, "val"), ::reject)
                root.children.remove(setting)
            }
        }
        return Formatting(additive, flipMirror, overrideNormal, openType, underlineTrailingSpaces = trailingSpaces,
            suppressBottomSpacing = suppressBottomSpacing, suppressTopSpacing = suppressTopSpacing,
            lineGridInTables = lineGridInTables, justifySoftLineBreaks = justifySoftLineBreaks,
            ignoreNumberingIndentTab = ignoreNumberingIndentTab, preserveSameStyleSpacingInTables = preserveSameStyleSpacingInTables,
            splitPageBreakAndParagraphMark = splitPageBreakAndParagraphMark, ignoreTextBoxVerticalAlignment = ignoreTextBoxVerticalAlignment,
            ansiKerningPairs = ansiKerningPairs, balanceCharacterGrid = balanceCharacterGrid,
            balanceEastAsianSpaceWidth = balanceEastAsianSpaceWidth)
    }

    private fun namedCompatibility(setting: XmlElement, names: MutableSet<String>, reject: () -> Nothing) {
        leaf(setting, setOf("name", "uri", "val"), reject)
        val name = setting.attribute(word, "name")!!
        if (!names.add(name) || setting.attribute(word, "uri") != "http://schemas.microsoft.com/office/word") reject()
        boolean(setting.attribute(word, "val") ?: reject(), reject)
    }

    private fun protection(node: XmlElement, reject: () -> Nothing) {
        leaf(node, setOf("edit", "formatting", "enforcement", "cryptProviderType", "cryptAlgorithmClass", "cryptAlgorithmType",
            "cryptAlgorithmSid", "cryptSpinCount", "cryptProvider", "algIdExt", "algIdExtSource", "cryptProviderTypeExt",
            "cryptProviderTypeExtSource", "hash", "salt", "algorithmName", "hashValue", "saltValue", "spinCount"), reject)
        if (node.attribute(word, "edit") !in setOf(null, "none", "readOnly", "comments", "trackedChanges", "forms")) reject()
        for (name in listOf("formatting", "enforcement")) node.attribute(word, name)?.let { boolean(it, reject) }
    }

    private fun leaf(node: XmlElement, attributes: Set<String>, reject: () -> Nothing) {
        if (node.elements().isNotEmpty() || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
            node.attributes.keys.any { it.namespaceURI != word || it.localPart !in attributes }) reject()
    }

    private fun toggle(node: XmlElement, namespace: String, reject: () -> Nothing): Boolean {
        if (node.elements().isNotEmpty() || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
            node.attributes.keys.any { it.namespaceURI !in setOf(word, namespace) || it.localPart != "val" }) reject()
        return boolean(node.attribute(namespace, "val") ?: node.attribute(word, "val"), reject)
    }

    private fun boolean(value: String?, reject: () -> Nothing): Boolean = when (value) {
        null, "true", "1", "on" -> true
        "false", "0", "off" -> false
        else -> reject()
    }

}
