package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.contracts.Diagnostic
import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.contracts.LoggingMode
import dev.nuaforma.contracts.RejectionReason
import dev.nuaforma.docx.pdf.NativeConversionBudget
import dev.nuaforma.docx.pdf.adapters.ooxml.ConversionXml
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipInputStream
import javax.xml.namespace.QName

/** Bounded Transitional OOXML profile. Unsupported visible constructs fail before rendering. */
internal class NativeDocxReader(
    private val context: GenerationContext,
    private val fontId: (String, Boolean, Boolean) -> String,
    private val syntheticBold: (String, Boolean, Boolean) -> Boolean,
    private val roundedSquareFallback: (String) -> String?,
    private val registerAlternates: ((Map<String, String>) -> Unit)?,
    private val verdanaMissingSymbol: () -> Boolean = { false },
    private val hasJapanesePairPositioning: (String, Boolean, Boolean, PdfKerning) -> Boolean = { _, _, _, _ -> true },
) {
    constructor(context: GenerationContext, fontId: (String, Boolean, Boolean) -> String,
                syntheticBold: (String, Boolean, Boolean) -> Boolean,
                roundedSquareFallback: (String) -> String?) : this(context, fontId, syntheticBold, roundedSquareFallback, null)

    constructor(context: GenerationContext, fontId: (String, Boolean, Boolean) -> String,
                syntheticBold: (String, Boolean, Boolean) -> Boolean) : this(context, fontId, syntheticBold, { null })

    constructor(context: GenerationContext, fontId: (String, Boolean, Boolean) -> String) : this(context, fontId, { _, _, _ -> false })

    private val xml = ConversionXml(context)
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private val relationships = "http://schemas.openxmlformats.org/package/2006/relationships"
    private val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private val wp14 = "http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing"
    private val picture = "http://schemas.openxmlformats.org/drawingml/2006/picture"
    private val horizontalEastAsianScripts = setOf(Character.UnicodeScript.HAN,
        Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA)
    private val dottedDate = Regex("[0-9]{1,2}\\.[0-9]{1,2}\\.[0-9]{4}")
    private val hebrewNumberSeparator = Regex("[0-9](?: +–)?")
    private val characterIndentAttributes = setOf("leftChars", "firstLineChars", "hangingChars")

    private val provenance = java.util.IdentityHashMap<XmlElement, String>()
    private var activePart = "package"
    private val source = NativeDocxSource(context)
    private val parsed = linkedMapOf<String, XmlElement>()
    private val jpegs = NativeJpegImages(context)
    private val pictureRasters = java.util.IdentityHashMap<ByteArray, PdfImage>()
    private val svgPictures = mutableMapOf<String, ByteArray>()
    private var svgPictureBytes = 0L
    private val duotonePictures = mutableMapOf<Pair<String, WordPictureDuotone>, ByteArray>()
    private var duotonePictureBytes = 0L
    private var metafiles = dev.nuaforma.docx.pdf.adapters.nativeengine.emf.NativeEmfImages(context, null, false)
    private val lineReader = NativeDocxLines({ node -> source.current = node; activePart = provenance[node] ?: activePart }, ::reject)
    private val vectorReader = NativeDocxVectors({ node -> source.current = node; activePart = provenance[node] ?: activePart }, ::reject)
    private val inlineVmlPolygons = WordInlineVmlPolygons(context)

    private fun normalizeReviewAnnotations() {
        if (WordReviewMetadata.definitions.none { it.path in parsed }) return
        for ((part, root) in parsed) WordMarkupCompatibility(context).normalize(root) { node, detail ->
            source.current = node
            source.failure(detail, part)
        }
        WordReviewAnnotations(context) { part, node, detail ->
            source.current = node
            source.failure(detail, part)
        }.normalize(parsed)
    }

    private fun parse(bytes: ByteArray, part: String): XmlElement {
        activePart = part
        return parsed.getOrPut(part) { xml.readPart(bytes, part).also { root ->
            source.index(root, part)
            source.current = root
            root.descendants().forEach { provenance[it] = part }
        } }.also { source.current = it }
    }

    fun read(bytes: ByteArray, imageFonts: ((String, Boolean, Boolean) -> java.awt.Font)? = null, inspectImages: Boolean = false,
        normalizations: MutableList<WordSourceNormalization>? = null): PdfDocument {
        metafiles = dev.nuaforma.docx.pdf.adapters.nativeengine.emf.NativeEmfImages(context, imageFonts, inspectImages)
        return try { readDocument(bytes, normalizations, inspectImages, WordVmlWatermarks(context, imageFonts, inspectImages)) }
        catch (error: GenerationException) { throw locatedFontFailure(error) }
        catch (error: NativeDocxReadException) { throw error }
        catch (_: IllegalArgumentException) { throw source.failure("Unsupported combination of native document formatting", activePart) }
    }

    private fun locatedFontFailure(error: GenerationException): GenerationException {
        if (context.logging.mode != LoggingMode.DEVELOPMENT || error.diagnostics.none {
                it.rejectionReason == RejectionReason.USED_FONT_FACE_UNAVAILABLE && it.sourceContext != null }) return error
        val diagnostics = error.diagnostics.map { diagnostic ->
            val detail = diagnostic.sourceContext
            if (diagnostic.rejectionReason != RejectionReason.USED_FONT_FACE_UNAVAILABLE || detail == null) diagnostic
            else {
                val location = source.failure(detail.explanation, activePart)
                Diagnostic(diagnostic.code, RejectionReason.USED_FONT_FACE_UNAVAILABLE, diagnostic.severity,
                    location.location, location.part.takeIf { it != "package" })
                    .withDocumentLocation(location.documentLocation).withSourceContext(location.sourceContext)
            }
        }
        return GenerationException(diagnostics, error)
    }

    private fun readDocument(bytes: ByteArray, normalizations: MutableList<WordSourceNormalization>?, sourceInspection: Boolean,
        watermarks: WordVmlWatermarks): PdfDocument {
        val parts = unpack(bytes)
        parts.filterKeys { it.endsWith(".xml") || it.endsWith(".rels") }.forEach { (name, content) -> parse(content, name) }
        normalizeReviewAnnotations()
        WordCachedPictureLinks.normalize(parsed[WordCachedPictureLinks.documentPart],
            parsed[WordCachedPictureLinks.relationshipsPart], parts.keys, context)
        val mayOmitGalleryBookmarks by lazy {
            WordPageNumberControls.noReferenceConsumers(parsed.values.asSequence(), context)
        }
        for ((part, root) in parsed) {
            WordMarkupCompatibility(context).normalize(root) { node, message ->
                source.current = node
                source.failure(message, part)
            }
            WordRunRevisions.normalize(root, context)
            val observe = normalizations?.let { WordSourceNormalization.observe(root, part, source) }
            NativeLineBreaks.validateSource(root, context) { node, message ->
                source.current = node
                throw source.failure(message, part)
            }
            WordGridHistoryMetadata.normalizeSource(root, context) { node, message ->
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
            WordTableBorders.validateSource(root) { node, message ->
                source.current = node
                throw source.failure(message, part)
            }
            WordTableBorders.removeInactiveDiagonals(root)
            WordCellMargins.normalizeSource(root) { node, message ->
                source.current = node
                throw source.failure(message, part)
            }
            WordInactiveRunProperties.normalizeSource(root) { node, message ->
                source.current = node
                throw source.failure(message, part)
            }
            WordCapitalization.normalizeSource(root) { node, message ->
                source.current = node
                throw source.failure(message, part)
            }
            WordNumericSpellings.normalizeSource(root) { node, message ->
                source.current = node
                throw source.failure(message, part)
            }
            WordTableWidths.normalizeSource(root) { node, message ->
                source.current = node
                throw source.failure(message, part)
            }
            if (observe != null) normalizations.addAll(observe())
            WordEditingPermissions.omitFromPrintModel(root, context) { node ->
                source.current = node
                throw source.failure("Unsupported Word editing permission range", part)
            }
            if (sourceInspection) WordPageNumberControls.normalizeSource(root) { mayOmitGalleryBookmarks }
        }
        val conditionalMetadata = WordTableConditionalMetadata(context)
        parsed.forEach { (part, root) ->
            conditionalMetadata.inspect(root, forPrint = true) { node, message ->
                source.current = node
                throw source.failure(message, part)
            }
        }
        WordAuxiliaryParts(context) { name, node, message -> source.current = node; source.failure(message, name) }.normalize(parsed, parts.keys)
        registerAlternates?.invoke(WordFontAlternates.read(parsed["word/fontTable.xml"], context) { node, message ->
            source.current = node
            throw source.failure(message, "word/fontTable.xml")
        })
        WordThumbnailMetadata(context).normalize(parsed, parts)
        WordSensitivityMetadata(context).removeFromPrintModel(parsed)
        val propertyValues = WordPackageMetadata(context).removeFromPrintModel(parsed)
        WordCustomXmlMetadata(context).removeFromPrintModel(parsed) { name, node, message ->
            source.current = node
            source.failure(message, name)
        }
        val bibliography = WordBibliographyMetadata(context).removeFromPrintModel(parsed)
        bibliography.forEach { parsed.remove(it) }
        val automaticHyphenationSource = parsed["word/settings.xml"]?.elements()?.firstOrNull {
            it.name.namespaceURI == word && it.name.localPart == "autoHyphenation"
        }
        val savedFooterFrames = WordSavedFooterFrames(context).normalize(parsed)
        val standardVmlHeaderImages by lazy {
            parsed.values.asSequence().onEach { context.checkActive() }.flatMap { it.descendants() }.none {
                it.name == QName("urn:schemas-microsoft-com:vml", "shapetype") && it.attribute("", "id") == "_x0000_t75"
            }
        }
        val standardVmlBodyPictureType by lazy {
            parsed.values.asSequence().onEach { context.checkActive() }.flatMap { it.descendants() }.filter {
                it.name == QName("urn:schemas-microsoft-com:vml", "shapetype") && it.attribute("", "id") == "_x0000_t75"
            }.all(inlineVmlPolygons::standardInlinePictureType)
        }
        val formatting = WordSettingsMetadata(context).normalize(parsed) { name, node ->
            source.current = node
            source.failure("Unsupported Word document settings", name)
        }
        val pictureBullets = WordPictureBulletMetadata(context).normalize(parsed, parts) { name, node, message ->
            source.current = node
            throw source.failure(message, name)
        }
        parsed["word/numbering.xml"]?.let { root -> WordNumberingMetadata(context).normalize(root) { node ->
            source.current = node
            source.failure("Unsupported Word numbering metadata", "word/numbering.xml")
        } }
        val compatibilityModes = parsed["word/settings.xml"]?.elements().orEmpty()
            .filter { it.name.namespaceURI == word && it.name.localPart == "compat" }
            .flatMap { it.elements() }.filter { it.name.namespaceURI == word && it.name.localPart == "compatSetting" &&
                it.value("name") == "compatibilityMode" && it.value("uri") == "http://schemas.microsoft.com/office/word" }
        if (compatibilityModes.size > 1) throw NativeDocxReadException("Ambiguous document compatibility mode", "word/settings.xml")
        val wordCompatibilityMode = compatibilityModes.singleOrNull()?.value("val")
        val modernTableAlignment = wordCompatibilityMode == "15"
        val forceLegacyTextBoxTop = formatting.ignoreTextBoxVerticalAlignment && wordCompatibilityMode != "15"
        val complexText = WordAuthoringMetadata.containsComplexText(parsed.values)
        val additionalEastAsianScripts = setOf(Character.UnicodeScript.HANGUL, Character.UnicodeScript.BOPOMOFO,
            Character.UnicodeScript.YI)
        val hasEastAsianScript = complexText && parsed.values.any { part ->
            part.descendants().any { node ->
                context.checkActive()
                node.name == QName(word, "t") && node.children.filterIsInstance<XmlText>().any { text ->
                    text.text.codePoints().anyMatch { point -> WordEastAsianFontSelection.usesEastAsianSlot(point) ||
                        Character.UnicodeScript.of(point) in additionalEastAsianScripts }
                }
            }
        }
        val hasHebrew = complexText && parsed.values.any { part ->
            part.descendants().any { node ->
                context.checkActive()
                node.name.namespaceURI == word && node.name.localPart == "t" && node.children.filterIsInstance<XmlText>().any {
                    it.text.codePoints().anyMatch { point -> Character.UnicodeScript.of(point) == Character.UnicodeScript.HEBREW }
                }
            }
        }
        val settings = parsed["word/settings.xml"]
        fun themeLanguages(validateBaseLocale: Boolean = false) = WordThemeScriptFonts.languages(settings, validateBaseLocale) { node, message ->
            source.current = node
            throw source.failure(message, provenance[node] ?: "word/settings.xml")
        }
        val languageSetting = settings?.one("themeFontLang")
        val japaneseThemeAliases = languageSetting?.value("eastAsia")?.equals("ja-JP", ignoreCase = true) == true &&
            languageSetting.value("bidi") == null
        val activeEastAsianTheme = hasEastAsianScript &&
            languageSetting?.value("val")?.lowercase() in setOf("en-us", "en-gb") &&
            languageSetting?.value("eastAsia")?.lowercase() in setOf("zh-cn", "zh-tw", "ja-jp") &&
            parsed.values.any { WordThemeScriptFonts.usesEastAsianRole(it, context) } &&
            parsed.values.none { WordThemeScriptFonts.usesScriptRole(it, context, includeEastAsian = !japaneseThemeAliases) }
        val activeHebrewTheme = hasHebrew && !hasEastAsianScript &&
            languageSetting?.value("bidi")?.equals("he-IL", ignoreCase = true) == true &&
            languageSetting.value("eastAsia") == null &&
            parsed.values.any { WordThemeScriptFonts.usesBidiRole(it, context) }
        val scriptThemeLanguage = when {
            activeEastAsianTheme -> themeLanguages(validateBaseLocale = true).filterKeys { it == "eastAsia" }
            activeHebrewTheme -> themeLanguages(validateBaseLocale = true).filterKeys { it == "bidi" }
            else -> emptyMap()
        }
        if (complexText && settings != null && settings.elements().any { it.name.namespaceURI == word && it.name.localPart == "themeFontLang" }) {
            val defaults = parsed["word/styles.xml"]?.one("docDefaults")?.one("rPrDefault")?.one("rPr")?.one("rFonts")
            val directDefaults = defaults != null && listOf("ascii", "hAnsi", "eastAsia", "cs").all { !defaults.value(it).isNullOrBlank() } &&
                parsed.values.none { WordThemeScriptFonts.usesThemeFonts(it, context) }
            val dormantDefaults = if (directDefaults) emptyList() else WordThemeScriptFonts.dormantComplexDefaults(parsed, context)
            if (directDefaults || dormantDefaults.isNotEmpty() || activeEastAsianTheme || activeHebrewTheme) {
                if (!activeEastAsianTheme && !activeHebrewTheme) themeLanguages(validateBaseLocale = true)
                WordThemeScriptFonts.removeDormantComplexSlots(dormantDefaults)
                settings.children.removeIf { it is XmlElement && it.name.namespaceURI == word && it.name.localPart == "themeFontLang" }
            }
        }
        val themeScriptLanguages = if (!complexText && parsed.values.any { WordThemeScriptFonts.usesScriptRole(it, context) })
            themeLanguages() else scriptThemeLanguage
        val eastAsianPunctuationLanguages = setOf("ja", "zh", "ko", "yue", "wuu", "nan", "hak", "cmn")
        fun usesEastAsianPunctuation(language: String?): Boolean =
            language?.substringBefore('-')?.lowercase() in eastAsianPunctuationLanguages

        val hasEastAsianPunctuationLanguage = parsed.values.any { root ->
            root.descendants().any { node ->
                context.checkActive()
                node.name.namespaceURI == word && node.name.localPart == "lang" &&
                    usesEastAsianPunctuation(node.attribute(word, "eastAsia"))
            }
        }
        val proofingOverrides = if (modernTableAlignment && formatting.automaticHyphenation)
            java.util.IdentityHashMap<XmlElement, Boolean>() else null
        val dormantComplexScript = complexText && WordAuthoringMetadata.dormantComplexScript(parsed.values, context)
        parsed.forEach { (name, root) -> WordAuthoringMetadata.normalize(root, name, complexText, proofingOverrides,
            dormantComplexScript) { node, message ->
            source.current = node
            source.failure(message, name)
        } }
        parsed["word/webSettings.xml"]?.let { root -> WordWebSettings(context).normalize(root) { node ->
            source.current = node
            source.failure("Unsupported Word web settings", "word/webSettings.xml")
        } }
        NativeDocxBookmarks(context).normalizeEditing(parsed.values, { node ->
            source.current = node; activePart = provenance[node] ?: activePart
        }, ::reject)
        val unlinkedCheckboxes = mutableSetOf<String>()
        parsed.forEach { (name, root) ->
            activePart = name
            NativeDocxFields.normalizeFormBookmarks(root, context, { unlinkedCheckboxes += it.lowercase(java.util.Locale.ROOT) },
                { source.current = it }, ::reject)
        }
        val staticFields = NativeWordValues(context, propertyValues, parsed["docProps/core.xml"], { node ->
            source.current = node; activePart = provenance[node] ?: activePart
        }, ::reject)
        val propertyParagraphs = NativePropertyParagraphs(context, staticFields, { source.current = it }, { copy, original ->
            provenance[copy] = provenance[original] ?: activePart; source.alias(copy, original)
        }, ::reject)
        parsed.forEach { (name, root) -> activePart = name; propertyParagraphs.normalize(root) }
        val originalBookmarks = parsed.values.asSequence().flatMap { it.descendants() }
            .filter { node ->
                context.checkActive()
                node.name.namespaceURI == word && node.name.localPart == "bookmarkStart"
            }.mapNotNull { it.value("name") }.toSet()
        val discardedSetBookmarks = mutableSetOf<String>()
        val fieldCodeStyles = java.util.IdentityHashMap<XmlElement, XmlElement?>()
        val formFields = java.util.IdentityHashMap<XmlElement, NativeDocxFields.Form>()
        val conditionalPages = java.util.IdentityHashMap<XmlElement, WordConditionalPageNumbers.Condition>()
        val savedContents = WordSavedContents(context)
        val hasVisibleOutline by lazy(LazyThreadSafetyMode.NONE) {
            savedContents.hasVisibleOutline(requireNotNull(parsed["word/document.xml"]), parsed["word/styles.xml"])
        }
        parsed.forEach { (name, root) ->
            activePart = name; source.current = root
            NativeDocxFields.normalize(root, ::reject, formFields, { field, original ->
                provenance[field] = name; source.alias(field, original)
            }, formatting = { field, properties -> fieldCodeStyles[field] = properties }, conditionalPages = conditionalPages,
                omitSetResultBookmark = { discardedSetBookmarks += it.lowercase(java.util.Locale.ROOT) },
                useStoredContents = { content ->
                    if (name == "word/document.xml") savedContents.useEntries(content, originalBookmarks,
                        useOrdinaryListing = !hasVisibleOutline)
                }) { source.current = it }
        }
        if (discardedSetBookmarks.isNotEmpty() || unlinkedCheckboxes.isNotEmpty()) for ((name, root) in parsed) {
            activePart = name
            for (node in root.descendants()) {
                context.checkActive()
                if (node.name.namespaceURI != word) continue
                source.current = node
                val instruction = node.value("instr").takeIf { node.name.localPart == "fldSimple" }
                val command = instruction?.trimStart()?.takeWhile { !it.isWhitespace() }?.uppercase(java.util.Locale.ROOT)
                val target = when {
                    node.name.localPart == "hyperlink" && node.attribute(rel, "id") == null -> node.value("anchor")
                    command == "PAGEREF" || command == "REF" && unlinkedCheckboxes.isNotEmpty() ->
                        NativeDocxFields.instruction(requireNotNull(instruction), ::reject).argument
                    else -> null
                }?.lowercase(java.util.Locale.ROOT)
                check(command == "REF" || target !in discardedSetBookmarks, "Navigation to a SET result bookmark is not qualified")
                check(target !in unlinkedCheckboxes, "Navigation to a legacy checkbox bookmark is not qualified")
            }
        }
        val visibleBookmarks = originalBookmarks.filterNot { it.lowercase(java.util.Locale.ROOT) in discardedSetBookmarks }.toSet()
        val bookmarksByCase = visibleBookmarks.groupBy { it.lowercase(java.util.Locale.ROOT) }

        fun bookmarkTarget(requested: String): String? {
            if (requested in visibleBookmarks) return requested
            val compatible = bookmarksByCase[requested.lowercase(java.util.Locale.ROOT)].orEmpty()
            check(compatible.size <= 1, "Ambiguous case-insensitive bookmark destination")
            return compatible.singleOrNull()
        }
        val blockBoundaryTextRanges = mutableSetOf<String>()
        parsed.forEach { (name, root) -> activePart = name; blockBoundaryTextRanges += NativeDocxBookmarks(context).normalize(root, { source.current = it }, ::reject) }
        staticFields.index(parsed.values)
        val automaticTextSpacing = WordAutomaticTextSpacing(context)
        automaticTextSpacing.normalize(parsed, { field ->
            source.current = field
            activePart = provenance[field] ?: activePart
            val instruction = NativeDocxFields.instruction(field.value("instr") ?: reject("Missing field instruction"), ::reject)
            when (instruction.kind) {
                "DOCPROPERTY" -> staticFields.propertyText(instruction)
                "SET" -> instruction.literal
                else -> null
            }
        }, hasEastAsianPunctuationLanguage,
            allowJapanesePunctuation = wordCompatibilityMode in setOf("14", "15") && japaneseThemeAliases && hasEastAsianScript,
            allowTraditionalChinesePunctuation = wordCompatibilityMode == "15" && hasEastAsianScript &&
                languageSetting?.value("eastAsia").equals("zh-TW", ignoreCase = true)) { part, node, message ->
            source.current = node
            source.failure(message, part)
        }
        for (name in listOf("word/fontTable.xml", "word/webSettings.xml")) parsed[name]?.let { root ->
            activePart = name
            source.current = root
            val expected = if (name.endsWith("fontTable.xml")) "fonts" else "webSettings"
            check(root.name.namespaceURI == word && root.name.localPart == expected, "Invalid font table or web settings")
            val allowed = if (expected == "fonts") setOf("fonts", "font", "panose1", "charset", "family", "pitch", "sig", "altName", "notTrueType") else setOf("webSettings")
            check(root.descendants().all { it.name.namespaceURI == word && it.name.localPart in allowed }, "Embedded font tables or web settings are outside this profile")
        }

        fun part(name: String) = parse(parts[name] ?: reject("Missing required package part"), name)

        val rootRelations = part("_rels/.rels")
        requireRelationships(rootRelations)
        val office = rootRelations.elements().filter { it.attribute("", "Type") == "$rel/officeDocument" }
        check(office.size == 1 && office.single().attribute("", "Target") == "word/document.xml", "Unsupported document relationship")
        check(rootRelations.elements().all { it === office.single() ||
            it.attribute("", "Type") == "$rel/extended-properties" && it.attribute("", "Target") == "docProps/app.xml" ||
            it.attribute("", "Type") == "http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" && it.attribute("", "Target") == "docProps/core.xml" }, "Unsupported package metadata relationship")
        val types = part("[Content_Types].xml")
        check(types.descendants().none { it.attributes.values.any { value -> value.contains("macroEnabled", true) } }, "Macros are unsupported")
        if (parts.keys.any { it.endsWith(".svg", true) }) {
            val declarations = types.elements().filter { it.attribute("", "Extension")?.equals("svg", true) == true }
            val type = declarations.singleOrNull()
            val namespace = "http://schemas.openxmlformats.org/package/2006/content-types"
            check(type?.name?.namespaceURI == namespace && type.name.localPart == "Default" &&
                type.attribute("", "ContentType") == "image/svg+xml" && type.attributes.size == 2 &&
                type.elements().isEmpty() && type.children.filterIsInstance<XmlText>().none { it.text.isNotBlank() },
                "An embedded SVG requires its standard content type")
            check(types.elements().none { it.attribute("", "PartName")?.endsWith(".svg", true) == true },
                "SVG picture content-type overrides are not qualified")
        }
        val document = part("word/document.xml")
        check(document.name.namespaceURI == word && document.name.localPart == "document", "Unsupported DOCX root")
        val minimalPackage = parts.keys == setOf("[Content_Types].xml", "_rels/.rels", "word/document.xml")
        children(document, setOf("body"))
        val body = document.one("body") ?: reject("Missing document body")
        val nonWrappingBodyTables = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<XmlElement, Boolean>())
        val bodyTableAnchors by lazy {
            body.descendants().filter { it.name.namespaceURI == word && it.name.localPart == "tblpPr" }.toList()
        }
        fun pageMarginTableAnchor(anchor: XmlElement, implicitMargin: Boolean = false): Boolean {
            val clearance = anchor.value("leftFromText")?.toIntOrNull()
            val horizontal = anchor.value("horzAnchor")
            return anchor.value("vertAnchor") == "page" && (horizontal == "margin" || implicitMargin && horizontal == null) &&
                anchor.value("tblpX") == null && anchor.value("tblpXSpec") in setOf(null, "left", "center") &&
                clearance in 20..180 && anchor.value("rightFromText")?.toIntOrNull() == clearance &&
                anchor.value("tblpY")?.toIntOrNull() in 0..32767
        }

        fun marginTableAnchor(anchor: XmlElement): Boolean {
            val vertical = anchor.value("vertAnchor")
            val horizontal = anchor.value("tblpXSpec")
            return anchor.value("horzAnchor") == "margin" && anchor.value("tblpX") == null &&
                (horizontal in setOf(null, "left") || horizontal == "center" && vertical == "text") &&
                vertical in setOf("text", "page") && anchor.value("leftFromText") == "180" &&
                anchor.value("rightFromText") == "180"
        }
        val sequentialMarginTables by lazy {
            (bodyTableAnchors.all(::marginTableAnchor) || bodyTableAnchors.all { pageMarginTableAnchor(it) }) &&
                bodyTableAnchors.size in 2..16 &&
                body.descendants().none {
                    it.name.namespaceURI == word && it.name.localPart in setOf("footnoteReference", "endnoteReference")
                }
        }
        children(body, setOf("p", "tbl", "sectPr"))
        val finalSection = body.one("sectPr") ?: reject("Explicit section geometry is required")
        check(body.elements().last() === finalSection, "Final section properties must end the body")
        val ranges = mutableListOf<Pair<XmlElement, List<XmlElement>>>()
        val sectionEnds = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<XmlElement, Boolean>())
        var pending = mutableListOf<XmlElement>()
        for (block in body.elements().dropLast(1)) {
            pending += block
            if (block.name.localPart == "p") block.one("pPr")?.one("sectPr")?.let { properties ->
                check(block.one("pPr")!!.elements().count { it.name.localPart == "sectPr" } == 1, "Duplicate section properties")
                sectionEnds += block
                ranges += properties to pending.toList()
                pending = mutableListOf()
            }
        }
        check(pending.isNotEmpty(), "Empty final sections are outside this profile")
        ranges += finalSection to pending.toList()
        check(ranges.size <= 32, "Section budget exceeded")
        fun savedPaper(section: XmlElement): Pair<Int, Int>? {
            val size = section.one("pgSz") ?: return null
            val width = size.value("w")?.toIntOrNull()?.takeIf { it > 0 } ?: return null
            val height = size.value("h")?.toIntOrNull()?.takeIf { it > 0 } ?: return null
            return width to height
        }

        // Word starts a new physical page when a continuous section rotates the same paper.
        val rotatedSections = ranges.zipWithNext().mapNotNull { (previous, next) ->
            val oldPaper = savedPaper(previous.first)
            val newPaper = savedPaper(next.first)
            next.first.takeIf { oldPaper != null && newPaper != null && oldPaper.first != oldPaper.second &&
                oldPaper.first == newPaper.second && oldPaper.second == newPaper.first }
        }.toSet()
        fun sectionStart(section: XmlElement?): String? {
            val saved = section?.one("type")?.value("val")
            return if (saved == "continuous" && section in rotatedSections) "nextPage" else saved
        }

        val continuousTail = ranges.size == 2 && sectionStart(finalSection) == "continuous"
        val finalColumnCount = finalSection.one("cols")?.value("num")?.toIntOrNull()
        val columnReturns = (0 until ranges.size - 2).filter { start ->
            val triplet = ranges.subList(start, start + 3).map { it.first }
            val (prefix, middle, suffix) = triplet
            (start == 0 || sectionStart(prefix) != "continuous") &&
                sectionStart(middle) == "continuous" && sectionStart(suffix) == "continuous" &&
                sectionStart(ranges.getOrNull(start + 3)?.first) != "continuous" &&
                middle.one("cols")?.value("num") == "2" &&
                prefix.one("cols")?.value("num")?.toIntOrNull() !in 2..3 && suffix.one("cols")?.value("num")?.toIntOrNull() !in 2..3
        }.toSet()
        val returnContinuationIndices = columnReturns.flatMap { listOf(it + 1, it + 2) }.toSet()
        val balancedColumnStarts = (0 until ranges.lastIndex).filter { start ->
            val opening = ranges[start].first
            val closing = ranges[start + 1].first
            val columns = opening.one("cols")
            sectionStart(opening) in setOf(null, "nextPage") &&
                columns?.value("num") == "2" && columns.value("equalWidth") in setOf(null, "1", "true", "on") &&
                sectionStart(closing) == "continuous" &&
                closing.one("cols")?.value("num")?.toIntOrNull() !in 2..3 &&
                sectionStart(ranges.getOrNull(start + 2)?.first) != "continuous"
        }.toSet()
        val balancedContinuations = balancedColumnStarts.map { it + 1 }.toSet()
        fun retainedMargins(section: XmlElement) = section.one("pgMar")?.attributes?.filterKeys {
            it !in setOf(QName(word, "top"), QName(word, "bottom"))
        }
        val fullWidthContinuousStarts = (1 until ranges.lastIndex).filter { start ->
            val opening = ranges[start].first
            val continuation = ranges[start + 1].first
            val layoutProperties = setOf("pgSz", "docGrid", "cols")
            sectionStart(opening) in setOf(null, "nextPage") &&
                sectionStart(continuation) == "continuous" &&
                continuation.elements().all { it.name.localPart in layoutProperties || it.name.localPart in setOf("type", "pgMar") } &&
                listOf(opening, continuation).all { it.one("cols")?.value("num")?.toIntOrNull() !in 2..3 } &&
                layoutProperties.all { opening.one(it)?.attributes == continuation.one(it)?.attributes } &&
                retainedMargins(opening) == retainedMargins(continuation) &&
                sectionStart(ranges.getOrNull(start + 2)?.first) != "continuous"
        }.toSet()
        val fullWidthContinuations = fullWidthContinuousStarts.map { it + 1 }.toSet()
        val columnTails = (0 until ranges.lastIndex).filter { start ->
            val first = ranges[start].first
            val tail = ranges[start + 1].first
            ranges.size > 2 && (start == 0 || sectionStart(first) != "continuous") &&
                first.one("cols")?.value("num")?.toIntOrNull() !in 2..3 &&
                sectionStart(tail) == "continuous" &&
                tail.one("cols")?.value("num")?.toIntOrNull() in 2..3 &&
                sectionStart(ranges.getOrNull(start + 2)?.first) != "continuous"
        }.toSet()
        val tailContinuationIndices = columnTails.map { it + 1 }.toSet()
        fun equalColumnCount(section: XmlElement): Int? =
            section.one("cols")?.takeIf { it.value("equalWidth") in setOf(null, "1", "true", "on") }
                ?.value("num")?.toIntOrNull()

        val balancedColumnTails = (0 until ranges.size - 2).filter { start ->
            val opening = ranges[start].first
            val middle = ranges[start + 1].first
            val tail = ranges[start + 2].first
            sectionStart(opening) in setOf(null, "nextPage") && equalColumnCount(opening) == 2 &&
                sectionStart(middle) == "continuous" && middle.one("cols")?.value("num")?.toIntOrNull() !in 2..3 &&
                sectionStart(tail) == "continuous" && equalColumnCount(tail) in 2..3 &&
                sectionStart(ranges.getOrNull(start + 3)?.first) != "continuous"
        }.toSet()
        val successiveColumns = ranges.indices.mapNotNull { start ->
            if (start in balancedColumnTails) return@mapNotNull start to (start..start + 2)
            val first = ranges[start].first
            if (sectionStart(first) == "continuous" || first.one("cols")?.value("num")?.toIntOrNull() in 2..3)
                return@mapNotNull null
            val end = (start + 1 until ranges.size).firstOrNull { sectionStart(ranges[it].first) != "continuous" }
                ?: ranges.size
            val sections = ranges.subList(start + 1, end).map { it.first.one("cols") }
            val explicitColumns = sections.count { it?.value("num") == "2" && it.value("equalWidth") in setOf("0", "false", "off") }
            if (explicitColumns < 2 || sections.lastOrNull()?.value("num")?.toIntOrNull() in 2..3 ||
                sections.count { it?.value("num")?.toIntOrNull() in 2..3 } != explicitColumns) null
            else start to (start until end)
        }.toMap()
        val successiveContinuations = successiveColumns.values.flatMap { it.drop(1) }.toSet()
        val chainedFullWidth = mutableMapOf<Int, IntRange>()
        val bandNames = setOf("headerReference", "footerReference")
        val matchingGeometry = setOf("pgSz", "pgMar", "docGrid", "cols")
        val hasBodyNotes by lazy {
            body.descendants().any { node ->
                context.checkActive()
                node.name.namespaceURI == word && node.name.localPart in setOf("footnoteReference", "endnoteReference")
            }
        }
        fun inactiveNoteRestart(section: XmlElement): Boolean {
            val policy = section.one("footnotePr") ?: return true
            val restart = policy.elements().singleOrNull() ?: return false
            return !hasBodyNotes && policy.attributes.isEmpty() && policy.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                restart.name == QName(word, "numRestart") && restart.attributes == mapOf(QName(word, "val") to "eachSect") &&
                restart.elements().isEmpty() && restart.children.filterIsInstance<XmlText>().all { it.text.isBlank() }
        }
        for (start in 0 until ranges.lastIndex - 1) {
            val opening = ranges[start].first
            if (sectionStart(opening) !in setOf(null, "nextPage") || opening.one("cols")?.value("num")?.toIntOrNull() in 2..3) continue
            val end = (start + 1 until ranges.size).firstOrNull { sectionStart(ranges[it].first) != "continuous" } ?: ranges.size
            if (end - start < 3) continue
            val continuations = ranges.subList(start + 1, end).map { it.first }
            val permitted = matchingGeometry + bandNames + setOf("type", "footnotePr")
            val sharedLayout = continuations.all { section ->
                section.elements().all { it.name.namespaceURI == word && it.name.localPart in permitted } &&
                    matchingGeometry.all { property ->
                        if (property == "pgMar") retainedMargins(opening) == retainedMargins(section)
                        else opening.one(property)?.attributes == section.one(property)?.attributes
                    } &&
                    inactiveNoteRestart(section)
            }
            if (sharedLayout && continuations.dropLast(1).none { section -> section.elements().any { it.name.localPart in bandNames } }) {
                chainedFullWidth[start] = start until end
            }
        }
        val chainedContinuations = chainedFullWidth.values.flatMap { it.drop(1) }.toSet()
        val continuousRegions = (returnContinuationIndices + tailContinuationIndices + successiveContinuations +
            balancedContinuations + fullWidthContinuations + chainedContinuations)
            .map { ranges[it].first }.toSet()
        val columnPrefixes = columnReturns.flatMap { ranges.subList(it, it + 2) } + columnTails.map(ranges::get) +
            successiveColumns.values.flatMap { region -> (region.first until region.last).map(ranges::get) } +
            if (continuousTail && finalColumnCount in 2..3) ranges.take(1) else emptyList()
        val blankColumnSectionMarks = columnPrefixes.mapNotNull { (_, blocks) ->
            blocks.last().takeIf { trailing ->
                trailing in sectionEnds && trailing.elements().singleOrNull()?.name?.localPart == "pPr"
            }
        }.toSet()

        val chapterStyles by lazy {
            WordChapterPageMetadata.possibleLevels(parsed.values, context)
        }
        fun readGeometry(section: XmlElement): Pair<PdfPage, XmlElement> {
            source.current = section
            attributes(section, emptySet())
            children(section, setOf("pgSz", "pgMar", "headerReference", "footerReference", "type", "titlePg", "pgNumType", "footnotePr", "endnotePr", "pgBorders", "docGrid", "rtlGutter", "bidi", "cols"))
            pageNumbering(section) { chapterStyles }
            section.one("titlePg")?.let(::pageToggle)
            for (kind in listOf("headerReference", "footerReference")) {
                val types = section.elements().filter { it.name.localPart == kind }.map { it.value("type") }
                check(types.all { it in setOf("default", "first", "even") } && types.toSet().size == types.size, "Invalid or duplicate page-band type")
            }
            section.one("type")?.let { type ->
                attributes(type, setOf("val")); children(type, emptySet())
                val start = sectionStart(section)
                val supportedContinuous = start == "continuous" &&
                    (section === ranges.first().first || continuousTail && section === finalSection || section in continuousRegions)
                val parityTransition = start in setOf("evenPage", "oddPage")
                check(start == "nextPage" || supportedContinuous || parityTransition,
                    "Only next-page, parity and qualified continuous section transitions are supported")
                if (parityTransition) check(section.one("pgNumType")?.value("start") == null,
                    "Odd and even section transitions require continued page numbering")
            }
            val size = section.one("pgSz") ?: reject("Missing page size")
            attributes(size, setOf("w", "h", "orient", "code"))
            size.value("code")?.let(::number)
            val pageWidth = twips(size.value("w"))
            val pageHeight = twips(size.value("h"))
            when (size.value("orient")) {
                null -> Unit
                "portrait" -> check(pageWidth <= pageHeight, "Page orientation conflicts with physical dimensions")
                "landscape" -> check(pageWidth >= pageHeight, "Page orientation conflicts with physical dimensions")
                else -> reject("Unsupported page orientation")
            }
            val gutterOnRight = section.one("rtlGutter")?.let(::pageToggle) ?: false
            val margins = section.one("pgMar") ?: reject("Missing page margins")
            attributes(margins, setOf("top", "right", "bottom", "left", "header", "footer", "gutter"))
            val gutter = twips(margins.value("gutter") ?: "0")
            section.one("bidi")?.let { direction ->
                // The qualified section is single-column; paragraph and run direction are interpreted independently.
                if (pageToggle(direction)) check(gutter == 0f &&
                    listOf("pgNumType", "pgBorders", "footnotePr", "endnotePr").none { section.one(it) != null },
                    "Right-to-left sections require ordinary single-column page geometry")
            }
            val top = verticalPageMargin(margins, "top")
            check(gutter == 0f || !formatting.gutterAtTop || !gutterOnRight && top >= 0f,
                "A top page gutter requires an ordinary top margin and no active right gutter")
            val leftMargin = twips(margins.value("left")) + if (!formatting.gutterAtTop && !gutterOnRight) gutter else 0f
            val rightMargin = twips(margins.value("right")) + if (gutterOnRight) gutter else 0f
            val topMargin = kotlin.math.abs(top) + if (formatting.gutterAtTop) gutter else 0f
            val bottomMargin = kotlin.math.abs(verticalPageMargin(margins, "bottom"))
            check(gutter == 0f || leftMargin + rightMargin < pageWidth && topMargin + bottomMargin < pageHeight,
                "Page gutter leaves no content area")
            val resolved = PdfPage(pageWidth, pageHeight, PdfMargins(topMargin, rightMargin, bottomMargin, leftMargin))
            return resolved to margins
        }

        var (page, margins) = readGeometry(ranges.first().first)
        var sectionGrid: XmlElement? = null
        var sectionHasBodyColumns = false
        fun readRelations(root: XmlElement): Map<String, String> {
            requireRelationships(root)
            val result = root.elements().associate { element ->
                source.current = element
                val id = element.attribute("", "Id") ?: reject("Missing relationship ID")
                val target = element.attribute("", "Target") ?: reject("Missing relationship target")
                if (element.attribute("", "Type") == "$rel/hyperlink") {
                    check(element.attribute("", "TargetMode") == "External", "Hyperlink relationships must be external")
                    validatedExternalLink(target)
                    return@associate id to target
                }
                check(target.matches(Regex("(?:media/[A-Za-z0-9_.-]+\\.(?i:png|emf|wmf|jpe?g|svg)|styles\\.xml|numbering\\.xml|settings\\.xml|footnotes\\.xml|endnotes\\.xml|fontTable\\.xml|webSettings\\.xml|theme/theme1\\.xml|(?:header|footer)[1-9][0-9]?\\.xml)")), "Unsupported relationship target")
                val type = element.attribute("", "Type")
                check(type == "$rel/image" && target.startsWith("media/") || type == "$rel/styles" && target == "styles.xml" || type == "$rel/numbering" && target == "numbering.xml" || type == "$rel/settings" && target == "settings.xml" ||
                    type == "$rel/footnotes" && target == "footnotes.xml" || type == "$rel/endnotes" && target == "endnotes.xml" ||
                    type == "$rel/theme" && target == "theme/theme1.xml" || type == "$rel/fontTable" && target == "fontTable.xml" || type == "$rel/webSettings" && target == "webSettings.xml" || type == "$rel/header" && target.matches(Regex("header[1-9][0-9]?\\.xml")) || type == "$rel/footer" && target.matches(Regex("footer[1-9][0-9]?\\.xml")), "Unsupported relationship type")
                id to target
            }
            source.current = root
            check(result.size == root.elements().size, "Duplicate relationship ID")
            return result
        }

        val relations = if (minimalPackage) emptyMap() else readRelations(part("word/_rels/document.xml.rels"))
        check(("word/settings.xml" in parts) == relations.values.contains("settings.xml"), "Settings relationship/part mismatch")
        check(("word/theme/theme1.xml" in parts) == relations.values.contains("theme/theme1.xml"), "Theme relationship/part mismatch")
        val theme = parts["word/theme/theme1.xml"]?.let { parse(it, "word/theme/theme1.xml") }
        val themeFonts = theme?.let { theme ->
            check(theme.name.namespaceURI == drawing && theme.name.localPart == "theme", "Invalid theme root")
            val scheme = theme.elements().singleOrNull { it.name.localPart == "themeElements" }?.elements()?.singleOrNull { it.name.localPart == "fontScheme" }
                ?: reject("Missing theme font scheme")
            buildMap {
                for (kind in listOf("major", "minor")) {
                    val group = scheme.elements().singleOrNull { it.name.namespaceURI == drawing && it.name.localPart == kind + "Font" }
                        ?: reject("Missing theme font family")
                    val family = group.elements().singleOrNull { it.name.namespaceURI == drawing && it.name.localPart == "latin" }
                        ?.attribute("", "typeface") ?: reject("Missing Latin theme font")
                    check(family.isNotBlank(), "Empty Latin theme font")
                    put(kind, family)
                    WordThemeScriptFonts.addRoles(group, kind, family, themeScriptLanguages, this) { node, message ->
                        source.current = node
                        throw source.failure(message, "word/theme/theme1.xml")
                    }
                }
            }
        } ?: if (complexText) emptyMap() else mapOf("major" to "Aptos Display", "minor" to "Aptos")

        val themeColors = WordThemeColors(theme) { node, message ->
            source.current = node
            throw source.failure(message, provenance[node] ?: activePart)
        }

        fun resolveRun(property: XmlElement?, initial: Face, characterBase: Face? = null,
            ordinaryLatinOnly: Boolean = false, allowVisibleBorder: Boolean = false, allowEastAsianHint: Boolean = false,
            dormantTableEastAsianAlias: Boolean = false, dormantTableEastAsianLanguage: Boolean = false): Face {
            val face = runProperties(property, initial, themeFonts, themeColors, characterBase, ordinaryLatinOnly, hasHebrew,
                allowVisibleBorder, formatting.eastAsianLineBreaks?.language, hasEastAsianScript, allowEastAsianHint,
                allowRedundantEastAsianLanguage = !hasEastAsianScript, dormantTableEastAsianAlias = dormantTableEastAsianAlias,
                dormantTableEastAsianLanguage = dormantTableEastAsianLanguage)
            val noProof = proofingOverrides?.get(property) ?: return face
            return face.copy(noProof = noProof)
        }

        val neighbors = java.util.IdentityHashMap<XmlElement, Pair<XmlElement?, XmlElement?>>()

        fun registerNeighbors(root: XmlElement) {
            for (parent in root.descendants()) {
                val nodes = parent.elements()
                nodes.forEachIndexed { i, node -> if (node.name.namespaceURI == word && node.name.localPart == "p")
                    neighbors[node] = nodes.getOrNull(i - 1)?.takeIf { it.name.localPart == "p" } to nodes.getOrNull(i + 1)?.takeIf { it.name.localPart == "p" }
                }
            }
        }

        registerNeighbors(document)
        for (i in 0 until ranges.lastIndex) {
            val last = ranges[i].second.last()
            val first = ranges[i + 1].second.first()
            neighbors[last]?.let { neighbors[last] = it.first to null }
            neighbors[first]?.let { neighbors[first] = null to it.second }
        }
        var noteNumbering = NativeDocxNotes.defaults()

        fun noteProperties(root: XmlElement) {
            noteNumbering = noteNumbering.mapValues { (kind, previous) ->
                NativeDocxNotes.properties(root.one(NativeDocxNotes.kindName(kind) + "Pr"), kind, previous, ::reject)
            }
        }

        var decimalSeparator = "."
        var evenAndOddHeaders = false
        val defaultTabInterval = parts["word/settings.xml"]?.let { bytes ->
            val settings = parse(bytes, "word/settings.xml")
            check(settings.name.namespaceURI == word && settings.name.localPart == "settings", "Invalid settings root")
            attributes(settings, emptySet()); children(settings, setOf("defaultTabStop", "decimalSymbol", "evenAndOddHeaders", "footnotePr", "endnotePr"))
            noteProperties(settings)
            evenAndOddHeaders = settings.one("evenAndOddHeaders")?.let(::pageToggle) ?: false
            settings.one("decimalSymbol")?.let { node -> attributes(node, setOf("val")); decimalSeparator = node.value("val") ?: reject("Missing decimal symbol"); check(decimalSeparator in setOf(".", ","), "Unsupported decimal symbol") }
            settings.one("defaultTabStop")?.let { node -> attributes(node, setOf("val")); twips(node.value("val")) }
        } ?: 36f
        check(defaultTabInterval in 1f..14_400f, "Invalid default tab interval")
        val tableFormulas by lazy {
            WordTableFormulas(body, decimalSeparator, context, { source.current = it }, ::reject)
        }
        val stylesRoot = if (minimalPackage) null else part("word/styles.xml")
        stylesRoot?.let {
            check(it.name.namespaceURI == word && it.name.localPart == "styles", "Unsupported styles root")
            children(it, setOf("docDefaults", "style"))
        }
        val defaults = stylesRoot?.one("docDefaults")
        defaults?.let { children(it, setOf("rPrDefault", "pPrDefault")) }
        defaults?.one("rPrDefault")?.let { children(it, setOf("rPr")) }
        defaults?.one("pPrDefault")?.let { children(it, setOf("pPr")) }
        val defaultRun = defaults?.one("rPrDefault")?.one("rPr")
        val defaultParagraph = defaults?.one("pPrDefault")?.one("pPr")
        val defaultEastAsianSpacing = defaultRun?.one("rFonts")?.takeIf { fonts ->
            val alternate = fonts.value("eastAsia")
            alternate != null && !alternate.equals(fonts.value("ascii"), ignoreCase = true) &&
                !alternate.equals("Candara", ignoreCase = true)
        }
        // A saved theme supplies colors and named fonts, but is not a default font declaration.
        val implicitFontFamily = when {
            minimalPackage -> "Aptos"
            theme == null || defaultParagraph != null && defaultRun != null && defaultRun.one("rFonts") == null -> "Times New Roman"
            else -> null
        }
        val styleElements = stylesRoot?.elements().orEmpty().filter { it.name.localPart == "style" }
        val styles = styleElements.associateBy { it.value("styleId") ?: reject("Style without ID") }
        check(styles.size == styleElements.size, "Duplicate style ID")
        val normalStyle = WordParagraphStyleDefaults(context).select(styles.values) { node, message ->
            source.current = node
            activePart = "word/styles.xml"
            reject(message)
        }
        val normal = normalStyle?.value("styleId")

        val definedTableStyles = styles.values.filter { it.value("type") == "table" }
        val defaultTables = definedTableStyles.filter { it.value("default") in setOf("1", "true", "on") }
        check(defaultTables.size <= 1, "Multiple default table styles are not qualified")
        val defaultTable = defaultTables.singleOrNull()?.value("styleId")
        val ordinaryDefaultTable by lazy {
            defaultTables.singleOrNull()?.elements()?.all { property ->
                property.name.namespaceURI == word && when (property.name.localPart) {
                    "name", "uiPriority", "semiHidden", "unhideWhenUsed" -> true
                    "tblPr" -> property.elements().all { it.name.namespaceURI == word &&
                        (it.name.localPart == "tblCellMar" || it.name.localPart == "tblInd" && it.value("w") == "0") }
                    else -> false
                }
            } != false
        }
        val hasDefaultCharacterStyle by lazy {
            styles.values.any { style -> style.value("type") == "character" &&
                (style.value("default") in setOf("1", "true", "on") ||
                    style.one("name")?.value("val")?.trim()?.equals("Default Paragraph Font", ignoreCase = true) == true)
            }
        }

        fun chain(id: String?, type: String, seen: Set<String> = emptySet()): List<XmlElement> {
            if (id == null) return emptyList()
            check(id !in seen && seen.size < 16, "Cyclic or excessive style inheritance")
            val style = styles[id] ?: reject("Unknown style")
            check(style.value("type") == type, "Wrong style type")
            children(style, setOf("name", "basedOn", "pPr", "rPr") +
                if (type == "table") setOf("tblPr", "tcPr", "tblStylePr") else emptySet())
            val basedOn = style.one("basedOn")
            val parent = basedOn?.value("val")
            // Word applies the document defaults when these built-in bases have no definition.
            val implicitParent = defaultRun?.one("rFonts") != null && parent !in styles && when (type) {
                "paragraph" -> parent == "Normal" && normalStyle == null
                "character" -> parent == "DefaultParagraphFont" && !hasDefaultCharacterStyle
                else -> false
            }
            if (implicitParent) {
                attributes(requireNotNull(basedOn), setOf("val"))
                children(basedOn, emptySet())
                return listOf(style)
            }
            return (parent?.let { chain(it, type, seen + id) } ?: emptyList()) + style
        }

        val styleReferences = mutableMapOf<String, String>()
        fun staticStyleReference(name: String, field: XmlElement): String = styleReferences.getOrPut(name.lowercase(java.util.Locale.ROOT)) {
            check(styleReferences.size < 32, "Too many style references")
            val candidates = styles.filterValues { it.value("type") == "paragraph" &&
                it.one("name")?.value("val")?.equals(name, ignoreCase = true) == true }
            val id = candidates.keys.singleOrNull()?.takeUnless { it == normal }
                ?: reject("Style reference does not identify one named paragraph style")
            check((listOfNotNull(defaultRun) + chain(id, "paragraph").mapNotNull { it.one("rPr") }).none { run ->
                run.one("caps") != null || run.one("smallCaps") != null || run.one("rtl") != null
            }, "Style reference requires ordinary paragraph style formatting")
            source.current = field
            activePart = provenance[field] ?: activePart
            NativeDocxFields.singleStyledParagraphText(body, id, context, ::reject)
        }

        check(defaultParagraph?.one("numPr") == null, "Numbering in document defaults is outside the proof")
        check(("word/numbering.xml" in parts) == relations.values.contains("numbering.xml"), "Numbering relationship/part mismatch")
        val hasNumberedReference = body.descendants().any { node ->
            context.checkActive()
            if (node.name.namespaceURI != word || node.name.localPart != "fldSimple") return@any false
            val instruction = node.value("instr") ?: return@any false
            instruction.trimStart().takeWhile { !it.isWhitespace() }.equals("REF", ignoreCase = true) &&
                NativeDocxFields.instruction(instruction) { message -> source.current = node; reject(message) }.referenceNumber != null
        }
        val numberedReferenceOwners = if (hasNumberedReference) {
            body.descendants().filter { it.name.namespaceURI == word && it.name.localPart == "p" }.flatMap { paragraph ->
                context.checkActive()
                paragraph.elements().asSequence().filter { it.name.namespaceURI == word && it.name.localPart == "bookmarkStart" }
                    .mapNotNull { it.value("name")?.let { name -> name to paragraph } }
            }.toMap()
        } else emptyMap()
        val numbering = try {
            NativeDocxNumbering(parts["word/numbering.xml"]?.let { parse(it, "word/numbering.xml") }, body, focus = { node ->
                context.checkActive(); source.current = node; activePart = provenance[node] ?: activePart
            }, isNumberingStyle = { id -> styles[id]?.value("type") == "numbering" }, styleNumberingInstance = { id ->
                styles[id]?.one("pPr")?.one("numPr")?.one("numId")?.value("val")
            }, capturePositions = hasNumberedReference, unusedSectionMarks = blankColumnSectionMarks,
                pictureBullets = pictureBullets.keys) { paragraph ->
                chain(paragraph.one("pPr")?.one("pStyle")?.value("val") ?: normal, "paragraph")
            }
        } catch (error: NativeDocxReadException) {
            throw error
        } catch (error: IllegalArgumentException) {
            reject("Unsupported Word numbering: ${error.message ?: "invalid numbering definition"}")
        }
        noteProperties(ranges.first().first)
        val noteRoots = PdfNoteKind.entries.mapNotNull { kind ->
            val target = NativeDocxNotes.kindName(kind) + "s.xml"
            check(("word/$target" in parts) == relations.values.contains(target), "Notes relationship/part mismatch")
            parts["word/$target"]?.let { kind to parse(it, "word/$target") }
        }.toMap()
        val sourceNotes = NativeDocxNotes(noteRoots, noteNumbering, ::reject, isParagraphStyle = { id ->
            styles[id]?.value("type") == "paragraph"
        }) { node ->
            source.current = node
            activePart = provenance[node] ?: activePart
        }
        var currentNoteKind: PdfNoteKind? = null
        var currentNoteLabel: String? = null
        val openBookmarks = mutableSetOf<Pair<String, String>>()
        val seenBookmarks = mutableSetOf<Pair<String, String>>()
        val bookmarkNames = mutableMapOf<Pair<String, String>, String>()
        val bookmarkRuns = mutableMapOf<String, MutableList<PdfInline>>()
        val crossParagraphBookmarks = mutableSetOf<String>()
        val textReferences = mutableSetOf<String>()
        val textReferenceSources = mutableMapOf<String, XmlElement>()
        val missingContentsStyles = mutableListOf<Pair<XmlElement, Set<Int>>>()
        data class ContentsSelection(val field: XmlElement, val styles: Map<String, Int>, val outline: IntRange?,
            val distinguishDirectOutlines: Boolean, val includeDirectOutlines: Boolean)
        val customContents = mutableMapOf<String, ContentsSelection>()
        val paragraphStyles = mutableMapOf<String, String>()
        val styleOutlines = mutableMapOf<String, Int>()
        val directOutlines = mutableMapOf<String, Int>()
        val hasDirectOutlines by lazy {
            body.descendants().any { node ->
                context.checkActive()
                node.name.namespaceURI == word && node.name.localPart == "p" && node.one("pPr")?.one("outlineLvl") != null
            }
        }
        var paragraphCounter = 0
        var fieldCounter = 0
        var linkCounter = 0
        var sequenceIndex = 0
        var coverForcesPageBoundary = false

        fun supportsOrdinaryPunctuation(text: String, language: String?): Boolean =
            !usesEastAsianPunctuation(language) && automaticTextSpacing.supportsUniformAlignment(text)

        fun finishBookmark(node: XmlElement, tableEnding: Boolean = false) {
            source.current = node
            attributes(node, setOf("id")); children(node, emptySet())
            val key = activePart to (node.value("id") ?: reject("Missing bookmark ID"))
            check(key in openBookmarks, "Unmatched bookmark end")
            if (tableEnding) blockBoundaryTextRanges += bookmarkNames.getValue(key)
            openBookmarks.remove(key)
        }

        fun readParagraph(paragraph: XmlElement, partRelations: Map<String, String>, fields: Boolean = false, tableStyles: List<XmlElement> = emptyList(), uniformFonts: Boolean = false, allowPageBreak: Boolean = true, measureMark: Boolean = true,
            tableCell: Boolean = false, mergedContinuation: Boolean = false, allowPictureWithTerminalBreak: Boolean = false,
            lineGrid: XmlElement? = null, characterGrid: XmlElement? = lineGrid,
            allowEastAsianText: Boolean = false, topLevelBody: Boolean = false,
            blankSectionMark: Boolean = false, followsNonWrappingTable: Boolean = false,
            inlineEastAsianFrame: Boolean = false, legacyEastAsianFullRow: Boolean = false,
            frameTableCell: Boolean = false, japaneseFixedFrame: Boolean = false, allowJapaneseHeaderText: Boolean = false,
            frameTextColor: () -> PdfColor? = { null }): PdfParagraph {
            val bodyCell = tableCell && !fields
            val ordinaryEastAsianCell = bodyCell && allowEastAsianText
            source.current = paragraph
            context.checkActive()
            crossParagraphBookmarks += openBookmarks.mapNotNull { bookmarkNames[it] }
            val logicalId = "source-p${paragraphCounter++}"
            val lineDrawings = mutableListOf<PdfLineDrawing>()
            var firstPageBreak: XmlElement? = null
            children(paragraph, setOf("pPr", "r", "fldSimple", "hyperlink", "bookmarkStart", "bookmarkEnd"))
            val direct = paragraph.one("pPr")
            val paragraphStyle = direct?.one("pStyle")?.value("val") ?: normal
            if (paragraphStyle != null && !uniformFonts) paragraphStyles[logicalId] = paragraphStyle
            val styleChain = chain(paragraphStyle, "paragraph")
            if (!uniformFonts && hasDirectOutlines) {
                styleChain.asReversed().firstNotNullOfOrNull { it.one("pPr")?.one("outlineLvl") }
                    ?.value("val")?.toIntOrNull()?.takeIf { it in 0..8 }?.let { styleOutlines[logicalId] = it }
                direct?.one("outlineLvl")?.value("val")?.toIntOrNull()?.takeIf { it in 0..8 }
                    ?.let { directOutlines[logicalId] = it }
            }
            val listEntry = numbering.entry(paragraph)
            val sourceProperties = styleChain.mapNotNull { it.one("pPr") } + listOfNotNull(direct)
            if (listEntry == null && !blankSectionMark && !numbering.hasInheritedLevelHint(paragraph) &&
                sourceProperties.any { it.one("numPr") != null }) {
                check(sourceProperties.mapNotNull { it.one("numPr")?.one("numId")?.value("val") }.lastOrNull() == "0", "Numbering outside body paragraphs is not qualified")
            }
            val levelProperties = listEntry?.level?.one("pPr")
            val explicitBodyList = topLevelBody && !bodyCell && !fields &&
                direct?.one("numPr")?.one("numId")?.value("val")?.toIntOrNull()?.let { it > 0 } == true
            val numberFormat = listEntry?.level?.one("numFmt")?.value("val")
            val levelIndent = levelProperties?.one("ind")
            val directIndent = direct?.one("ind")
            val characterIndent = directIndent?.takeIf { indent -> characterIndentAttributes.any { indent.value(it) != null } }
            val cellFirstLineCharacters = ordinaryEastAsianCell && characterIndent?.value("firstLineChars") != null &&
                characterIndent.value("leftChars") == null && characterIndent.value("hangingChars") == null
            val ordinaryCharacterIndent = topLevelBody && !bodyCell || cellFirstLineCharacters
            val directLeft = directIndent?.value("left")?.toIntOrNull()
            val levelLeft = levelIndent?.value("left")?.toIntOrNull()
            val savedLeft = directLeft ?: levelLeft
            val savedHanging = (directIndent?.value("hanging") ?: levelIndent?.value("hanging"))?.toIntOrNull()
            val savedTab = direct?.one("tabs")?.elements()?.singleOrNull()
            val savedTabPosition = savedTab?.takeIf {
                it.name == QName(word, "tab") && it.value("val") == "left" && it.value("leader") in setOf(null, "none")
            }?.value("pos")?.toIntOrNull()
            // A saved stop at the hanging indent distinguishes this override from ordinary list defaults.
            val savedTabDelta = if (savedLeft != null && savedLeft > 0 && savedHanging != null && savedHanging > 0 &&
                savedTabPosition != null) savedTabPosition.toLong() - savedLeft else null
            val explicitBodyBullet = explicitBodyList && numberFormat == "bullet" &&
                (directLeft == null || directLeft != levelLeft) && savedTabDelta in setOf(-1L, 0L, 1L)
            val levelFonts = listEntry?.level?.one("rPr")?.one("rFonts")
            val explicitWingdingsBodyBullet = explicitBodyList && modernTableAlignment && listEntry != null &&
                numberFormat == "bullet" && listEntry.value.level == 0 && listEntry.value.text == "\uF06C" &&
                listEntry.alignment == PdfAlignment.LEFT && listEntry.suffix == PdfListSuffix.TAB &&
                levelFonts?.value("ascii").equals("Wingdings", true) && levelFonts?.value("hAnsi").equals("Wingdings", true) &&
                levelLeft != null && levelLeft > 0 && (levelIndent?.value("hanging")?.toIntOrNull() ?: 0) > 0 &&
                levelProperties?.one("tabs") == null
            val explicitCellBullet = bodyCell && modernTableAlignment && listEntry != null && numberFormat == "bullet" &&
                direct?.one("numPr")?.one("numId")?.value("val")?.toIntOrNull()?.let { it > 0 } == true &&
                listEntry.value.level == 0 && listEntry.value.text == "\uF0B7" &&
                listEntry.alignment == PdfAlignment.LEFT && listEntry.suffix == PdfListSuffix.TAB &&
                levelFonts?.value("ascii").equals("Symbol", true) && levelFonts?.value("hAnsi").equals("Symbol", true) &&
                levelLeft != null && levelLeft > 0 && (levelIndent?.value("hanging")?.toIntOrNull() ?: 0) > 0 &&
                levelProperties?.one("tabs") == null
            val explicitBodyDecimal = explicitBodyList && numberFormat == "decimal" && savedTabDelta == 1L &&
                listEntry.alignment == PdfAlignment.LEFT && listEntry.suffix == PdfListSuffix.TAB &&
                levelProperties?.one("tabs") == null && direct.one("jc")?.value("val") == "left"
            val savedOrdinalFormat = numberFormat in setOf("lowerRoman", "upperRoman") ||
                numberFormat in setOf("decimal", "lowerLetter", "upperLetter") &&
                (direct?.one("tabs") == null || savedTabPosition != null)
            val savedBodyOrdinal = explicitBodyList && wordCompatibilityMode in setOf("14", "15") &&
                savedOrdinalFormat && listEntry?.alignment == PdfAlignment.LEFT &&
                listEntry.suffix == PdfListSuffix.TAB && levelLeft != null && levelLeft > 0 && levelProperties.one("tabs") == null &&
                (modernTableAlignment || !formatting.ignoreNumberingIndentTab)
            val explicitOrdinalAnchor = savedBodyOrdinal && directLeft == null && directIndent?.value("firstLine") == "0" &&
                savedTabPosition != null && savedTabPosition > levelLeft
            val explicitOrdinalHanging = savedBodyOrdinal && directLeft != null && directLeft > 0 &&
                (directIndent.value("hanging")?.toIntOrNull() ?: 0) > 0
            val paragraphChain = listOfNotNull(defaultParagraph) + tableStyles.mapNotNull { it.one("pPr") } +
                listOfNotNull(levelProperties) + styleChain.mapNotNull { it.one("pPr") } + listOfNotNull(direct)
            WordInlineCellFrame.validate(paragraphChain, direct, bodyCell) { origin, message ->
                source.current = origin
                activePart = provenance[origin] ?: activePart
                reject(message)
            }
            val legacyTableHierarchy = tableStyles.isNotEmpty() && !modernTableAlignment && !formatting.overrideNormalTableStyle
            val tableJustification = tableStyles.any { it.one("pPr")?.one("jc") != null }
            // Word supplies its continuation paragraph defaults only when there is no inherited spacing.
            val implicitContinuationSpacing = mergedContinuation && paragraphChain.none { it !== direct && it.one("spacing") != null }
            // Contemporary Word supplies Normal paragraph defaults even when the three-part package has no styles.
            val initialGeometry = if (minimalPackage || implicitContinuationSpacing || frameTableCell)
                Geometry(after = 8f, automatic = PdfAutomaticLineSpacing(278f / 240f)) else Geometry()
            var geometry = paragraphChain.fold(initialGeometry) { result, property ->
                val allowsBodyOutline = if (property === direct) bodyCell else property in sourceProperties
                // These explicit lists take their indent from the saved list level before direct paragraph overrides.
                val numbered = if (property === direct && (explicitBodyBullet || explicitWingdingsBodyBullet || explicitBodyDecimal ||
                    explicitOrdinalAnchor || explicitCellBullet))
                    levelIndent?.let { paragraphIndentation(it, result) } ?: result else result
                val resolved = paragraphProperties(property, numbered, themeColors, allowsBodyOutline,
                    allowCharacterIndent = property === direct && characterIndent != null && ordinaryCharacterIndent && !fields)
                if (legacyTableHierarchy && tableJustification && property === normalStyle?.one("pPr") &&
                    property.one("jc")?.value("val") == "left") resolved.copy(alignment = result.alignment) else resolved
            }
            val automaticBefore = geometry.autoBefore && !formatting.additiveParagraphSpacing
            val automaticAfter = geometry.autoAfter && !formatting.additiveParagraphSpacing
            geometry = geometry.copy(before = if (automaticBefore) 14f else geometry.beforeLines ?: geometry.before,
                after = if (automaticAfter) 14f else geometry.afterLines ?: geometry.after)
            val ordinaryChineseFootnote = currentNoteKind == PdfNoteKind.FOOTNOTE &&
                currentNoteLabel?.all { it in '0'..'9' } == true && geometry.alignment == PdfAlignment.LEFT &&
                geometry.direction == null && geometry.textAlignment == null && geometry.line == null &&
                geometry.automatic?.multiple == 1f && geometry.minimum == null
            // The legacy Word switch preserves cell spacing. Modern Word still applies the style's contextual policy.
            if (geometry.contextual && !(tableCell && !modernTableAlignment && formatting.preserveSameStyleSpacingInTables)) {

                fun same(node: XmlElement?) = node != null && (node.one("pPr")?.one("pStyle")?.value("val") ?: normal) == (direct?.one("pStyle")?.value("val") ?: normal)

                val (previous, next) = neighbors[paragraph] ?: (null to null)
                geometry = geometry.copy(before = if (same(previous)) 0f else geometry.before, after = if (same(next)) 0f else geometry.after)
            }
            val tableSize = tableStyles.any { it.one("rPr")?.one("sz") != null }
            val eastAsianTableAliasUnused by lazy { WordThemeScriptFonts.tableEastAsianAliasIsOverridden(paragraph, context) }
            val eastAsianTableLanguageUnused by lazy { WordThemeScriptFonts.tableEastAsianLanguageIsOverridden(paragraph, context) }
            val base = (tableStyles + styleChain).fold(resolveRun(defaultRun, Face(family = implicitFontFamily, size = if (minimalPackage) 12f else 10f,
                openType = modernTableAlignment || formatting.openTypeFeatures, paragraphBackground = geometry.background))) { result, style ->
                val properties = style.one("rPr")
                val alias = properties?.one("rFonts")?.value("eastAsiaTheme")
                val tableLayer = tableCell && style in tableStyles
                val dormantAlias = tableLayer && alias in WordThemeScriptFonts.latinAliases && eastAsianTableAliasUnused
                val language = properties?.one("lang")?.value("eastAsia")?.lowercase()
                val dormantLanguage = tableLayer && language in setOf("en-us", "en-gb") && eastAsianTableLanguageUnused
                val resolved = resolveRun(properties, result, dormantTableEastAsianAlias = dormantAlias,
                    dormantTableEastAsianLanguage = dormantLanguage)
                if (legacyTableHierarchy && tableSize && style === normalStyle && style.one("rPr")?.one("sz") != null &&
                    resolved.size in setOf(11f, 12f)) resolved.copy(size = result.size) else resolved
            }

            check(!uniformFonts || !mixedFonts(base), "Mixed font selection in generated contents styles is not qualified")

            fun faceFor(properties: XmlElement?, initial: Face = base, ordinaryLatinOnly: Boolean = false,
                allowVisibleBorder: Boolean = false, allowEastAsianHint: Boolean = false): Face {
                val characterStyle = properties?.one("rStyle")?.value("val")
                val inherited = characterStyle?.let { id ->
                    chain(id, "character").fold(initial) { acc, style ->
                        resolveRun(style.one("rPr"), acc, characterBase = initial)
                    }
                } ?: initial
                return resolveRun(properties, inherited, ordinaryLatinOnly = ordinaryLatinOnly,
                    allowVisibleBorder = allowVisibleBorder, allowEastAsianHint = allowEastAsianHint)
            }

            val directHebrewText by lazy {
                hasHebrew &&
                    geometry.direction == PdfTextDirection.RIGHT_TO_LEFT && paragraph.elements()
                        .filter { it.name.namespaceURI == word && it.name.localPart == "r" }
                        .any { run -> run.elements().any { item -> item.name.namespaceURI == word && item.name.localPart == "t" &&
                            item.children.filterIsInstance<XmlText>().any { text -> text.text.codePoints().anyMatch {
                                Character.UnicodeScript.of(it) == Character.UnicodeScript.HEBREW && Character.isLetter(it)
                            } }
                        } }
            }
            val directRtlDots by lazy {
                topLevelBody && hasHebrew && geometry.direction == PdfTextDirection.RIGHT_TO_LEFT &&
                    paragraph.elements().filter { it.name != QName(word, "pPr") }.let { runs ->
                        runs.isNotEmpty() && runs.all { run ->
                            run.name == QName(word, "r") && run.elements().all { it.name in setOf(QName(word, "t"), QName(word, "rPr")) } &&
                                run.one("t")?.children?.filterIsInstance<XmlText>()?.joinToString("") { it.text }?.let { text ->
                                    text.length in 1..512 && text.all { it == '.' }
                                } == true
                        }
                    }
            }
            val isolatedHebrewSignature by lazy {
                topLevelBody && hasHebrew && geometry.direction == PdfTextDirection.LEFT_TO_RIGHT &&
                    paragraph.elements().filter { it.name != QName(word, "pPr") }.let { runs ->
                        runs.any { run -> run.one("t")?.children?.filterIsInstance<XmlText>()?.any { '_' in it.text } == true } && runs.all { run ->
                            run.name == QName(word, "r") &&
                                run.one("rPr")?.one("rtl")?.value("val") in setOf(null, "1", "on", "true") &&
                                run.one("rPr")?.one("rtl") != null &&
                                run.elements().all { it.name in setOf(QName(word, "t"), QName(word, "rPr")) } &&
                                run.one("t")?.children?.filterIsInstance<XmlText>()?.joinToString("") { it.text }?.let { text ->
                                    text.length in 1..160 && text.all { character ->
                                        character in " _.,:" || character in 'א'..'ת'
                                    }
                                } == true
                        }
                    }
            }
            val directRtlBlank by lazy {
                topLevelBody && hasHebrew && geometry.tabStops.all { it.leader == PdfTabLeader.NONE } &&
                    paragraph.elements().filter { it.name != QName(word, "pPr") }.let { runs ->
                        runs.isNotEmpty() && runs.all { run ->
                            run.name == QName(word, "r") &&
                                run.elements().all { it.name in setOf(QName(word, "t"), QName(word, "rPr"), QName(word, "tab")) } &&
                                run.one("t")?.children?.filterIsInstance<XmlText>()?.joinToString("") { it.text }?.let { text ->
                                    text.length in 1..64 && text.all { it == ' ' }
                                } == true
                        }
                    }
            }
            val markProperties = paragraphChain.mapNotNull { it.one("rPr") }
            var markerBaseHighlight = base.highlight
            val markFace = markProperties.takeIf { it.isNotEmpty() }?.fold(base) { face, property ->
                val metrics = WordParagraphMark.metricProperties(property, property === direct?.one("rPr") && directHebrewText) { node, valid ->
                    source.current = node
                    check(valid, "Invalid paragraph-mark highlight")
                    markerBaseHighlight = WordRunBackground.highlight(node) { origin, message ->
                        source.current = origin
                        reject(message)
                    }
                }
                val japaneseFrameMark = japaneseFixedFrame && property === direct?.one("rPr") &&
                    geometry.direction == null && face.eastAsianLanguageTag == "ja-JP"
                faceFor(metrics, face, allowEastAsianHint = japaneseFrameMark)
            }

            val pendingDestinations = mutableListOf<PdfDestination>()
            val storedSpanEdges by lazy {
                if (!fields && geometry.direction == null) WordTextWhitespace.storedSpanEdges(paragraph) else emptyMap()
            }
            val inertLeftToRightMarks by lazy {
                geometry.direction != PdfTextDirection.RIGHT_TO_LEFT && WordAuthoringMetadata.supportsInertLeftToRightMarks(paragraph, context)
            }
            val hasUnstyledVisibleText by lazy {
                paragraph.elements().any { sibling ->
                    sibling.name.namespaceURI == word && sibling.name.localPart == "r" && sibling.one("rPr") == null &&
                        sibling.elements().any { text ->
                            text.name.namespaceURI == word && text.name.localPart == "t" && text.children.filterIsInstance<XmlText>()
                                .any { segment -> segment.text.any { it != '\u200E' && !it.isWhitespace() } }
                        }
                }
            }
            var contents: PdfContents? = null

            val japaneseHeaderText = allowJapaneseHeaderText && fields && geometry.direction == null &&
                geometry.alignment == PdfAlignment.CENTER && paragraph.elements().all { node ->
                    node.name == QName(word, "pPr") || node.name == QName(word, "r") &&
                        node.elements().all { child ->
                            child.name == QName(word, "rPr") || child.name == QName(word, "t") &&
                                child.children.all { text -> text is XmlText && text.text.codePoints()
                                    .allMatch(WordEastAsianFontSelection::usesJapaneseFrameSlot) }
                        }
                }
            var emittedTextRuns = 0
            var onlyRegularVerdana = true
            var onlyTwelvePointCalibri = true
            var onlyRegularTwelvePointTimes = true
            var onlyExpandedArial = true
            var qualifiedEastAsianFontSelection = false
            var qualifiedSimSunCell = false
            var qualifiedFrameQuotes = false
            var unqualifiedBodyQuotes = false
            var officeChineseFontSelection = false
            fun usesTraditionalMingPunctuation(latin: String?, eastAsian: String?, language: String?) =
                modernTableAlignment && topLevelBody && currentNoteKind == null && !fields && lineGrid?.value("type") == "lines" &&
                    geometry.snapToGrid && geometry.direction == null && geometry.line == null &&
                    (geometry.automatic?.multiple ?: 1f) == 1f && geometry.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) &&
                    latin == "Times New Roman" && WordEastAsianFontSelection.isTraditionalMing(eastAsian) &&
                    WordEastAsianFontSelection.isTraditionalChinese(language)

            var traditionalMingPunctuation = false
            var traditionalMingFontSelection = false
            var traditionalMingMinimumHeight = false
            var extendedSimSunLineSpacing = false
            var omittedJapaneseKerning = false
            val modernCharacterGrid = (topLevelBody || ordinaryEastAsianCell &&
                geometry.alignment in setOf(PdfAlignment.CENTER, PdfAlignment.JUSTIFY, PdfAlignment.RIGHT)) &&
                modernTableAlignment && characterGrid?.value("type") == "linesAndChars" &&
                (characterGrid.value("charSpace")?.toIntOrNull() ?: 0) > 0
            val gothicCellGridMultiple = ordinaryEastAsianCell && characterGrid?.value("type") == "linesAndChars" &&
                geometry.automatic?.multiple == 1.5f && geometry.alignment in
                    setOf(PdfAlignment.LEFT, PdfAlignment.CENTER, PdfAlignment.JUSTIFY)
            var gothicGridParagraph = false
            var justifiedMinchoGrid = false
            var leftMinchoGrid = false
            val hasJapaneseInheritedFace = base.eastAsianLanguageTag == "ja-JP" &&
                WordEastAsianFontSelection.isJapaneseFace(base.eastAsianFamily ?: base.family)

            fun preservesEastAsianDestinations(navigation: PdfTextNavigation?): Boolean =
                navigation == null || (topLevelBody || ordinaryEastAsianCell && hasJapaneseInheritedFace) &&
                    navigation.link == null && navigation.logicalId == null && navigation.destinations.isNotEmpty()

            fun simSunAutomaticLineStyle(style: PdfTextStyle): PdfTextStyle {
                // Word centers the automatic line box even though the font puts its line gap above the baseline.
                val metricScale = 184f / 220f
                val centeredLeading = 2f * (220f / 256f + .148f - metricScale)
                return style.withLineMetricSize(style.size * metricScale)
                    .withAdditionalLineLeading(style.size * centeredLeading)
            }

            fun isMinchoGridLocale(language: String?) = language in setOf("ja-JP", "zh-CN", "zh-TW")

            fun supportsMinchoGridHeading(text: String): Boolean = text.codePoints().allMatch { point ->
                point in setOf(0x25CB, 0x3000, 0xFF08, 0xFF09, 0xFF0E, 0xFF5E) || point in 0xFF10..0xFF19 ||
                    Character.UnicodeScript.of(point) in setOf(Character.UnicodeScript.HAN,
                        Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA)
            }

            fun supportsGothicReferenceText(text: String): Boolean = text.codePoints().allMatch {
                it == 0x203B || WordEastAsianFontSelection.usesEastAsianSlot(it)
            }

            fun textRuns(run: PdfTextRun, face: Face, scriptFaceResolved: Boolean = false,
                         eastAsianHint: Boolean = false): List<PdfTextRun> {
                val text = if (face.capitals) PdfCapitalization.display(run.text, face.languageTag, ::reject) else run.text
                val usesSmallCaps = face.smallCaps && !face.capitals
                val mixed = !scriptFaceResolved && mixedFonts(face)
                val alternateEastAsianLanguage = face.eastAsianLanguageTag != null && face.eastAsianLanguageTag != face.languageTag
                val simSunFrame = inlineEastAsianFrame && face.family == "SimSun" && face.eastAsianFamily in setOf(null, "SimSun")
                val timesFrame = inlineEastAsianFrame && face.family == "Times New Roman" && face.eastAsianFamily == "SimSun"
                val hasFrameQuotes = (simSunFrame || timesFrame) && text.codePoints().anyMatch(WordEastAsianFontSelection::isFrameQuote)
                val bodyQuotes = topLevelBody && text.codePoints().anyMatch(WordEastAsianFontSelection::isFrameQuote)
                val latinBodyQuotes = bodyQuotes && !eastAsianHint && face.family == "Times New Roman" &&
                    face.eastAsianFamily == "SimSun" && face.eastAsianLanguageTag == "zh-CN" &&
                    geometry.automatic?.multiple == 1f && !face.bold && !face.italic
                if (bodyQuotes && !latinBodyQuotes) unqualifiedBodyQuotes = true
                // The explicit East Asian hint selects SimSun for these ambiguous characters.
                val quotesUseSimSun = simSunFrame || timesFrame && eastAsianHint
                val minchoHorizontalBar = eastAsianHint && text == "\u2015" && face.eastAsianLanguageTag == "ja-JP"
                val leftMinchoGridText = modernCharacterGrid && topLevelBody && geometry.alignment == PdfAlignment.LEFT &&
                    isMinchoGridLocale(face.eastAsianLanguageTag) && automaticTextSpacing.explicitlyDisabled(paragraphChain) &&
                    (WordEastAsianFontSelection.supportsJapaneseFrameText(text) || minchoHorizontalBar)
                val hintedGridBar = minchoHorizontalBar && leftMinchoGridText
                val japaneseMincho = (japaneseFixedFrame || japaneseHeaderText || topLevelBody || ordinaryEastAsianCell) &&
                    WordEastAsianFontSelection.isMincho(face.eastAsianFamily ?: face.family) &&
                    (face.eastAsianLanguageTag == "ja-JP" || leftMinchoGridText || modernCharacterGrid && geometry.alignment == PdfAlignment.CENTER &&
                        face.eastAsianLanguageTag == "zh-TW" && text.codePoints().allMatch {
                            Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN || it == 0x3000
                        } || modernCharacterGrid && topLevelBody && geometry.alignment == PdfAlignment.JUSTIFY &&
                        isMinchoGridLocale(face.eastAsianLanguageTag) && supportsMinchoGridHeading(text)) &&
                    (WordEastAsianFontSelection.supportsJapaneseFrameText(text) || hintedGridBar)
                val gothicReferenceMark = topLevelBody && modernCharacterGrid && geometry.line != null &&
                    face.eastAsianLanguageTag in setOf("ja-JP", "zh-TW") && '\u203B' in text && supportsGothicReferenceText(text)
                val japaneseGothic = (topLevelBody || ordinaryEastAsianCell || japaneseFixedFrame || japaneseHeaderText) &&
                    (face.eastAsianLanguageTag == "ja-JP" || gothicReferenceMark) &&
                    WordEastAsianFontSelection.isGothic(face.eastAsianFamily ?: face.family) &&
                    WordEastAsianFontSelection.supportsJapaneseFrameText(text)
                val mingPunctuation = usesTraditionalMingPunctuation(face.family, face.eastAsianFamily, face.eastAsianLanguageTag) &&
                    text.codePoints().anyMatch(WordEastAsianFontSelection::isMingPunctuation)
                traditionalMingPunctuation = traditionalMingPunctuation || mingPunctuation
                val eastAsianFamily = (face.eastAsianFamily ?: face.family).takeIf {
                    !scriptFaceResolved && (face.eastAsianFamily != null || alternateEastAsianLanguage || it == "SimSun" ||
                        WordEastAsianFontSelection.isQualifiedOfficeChineseFace(it) || japaneseMincho || japaneseGothic) &&
                        (hasFrameQuotes || mingPunctuation && eastAsianHint || japaneseMincho && hintedGridBar ||
                            text.codePoints().anyMatch(WordEastAsianFontSelection::usesEastAsianSlot) ||
                            (japaneseMincho || japaneseGothic) && text.codePoints().anyMatch(WordEastAsianFontSelection::usesJapaneseFrameSlot))
                }
                val symbolFont = if (!usesSmallCaps && !mixed && !face.bold && !face.italic &&
                    face.rtl != true && geometry.direction == null && '\u25A2' in text) face.family?.let(roundedSquareFallback) else null
                onlyRegularVerdana = onlyRegularVerdana && face.family.equals("Verdana", true) &&
                    !face.bold && !face.italic && !face.smallCaps && !face.capitals && !mixed && eastAsianFamily == null && symbolFont == null
                onlyTwelvePointCalibri = onlyTwelvePointCalibri && face.family.equals("Calibri", true) && run.style.size == 12f &&
                    !face.smallCaps && !face.capitals && !mixed && eastAsianFamily == null && symbolFont == null
                onlyRegularTwelvePointTimes = onlyRegularTwelvePointTimes && face.family.equals("Times New Roman", true) &&
                    run.style.size == 12f && !face.bold && !face.italic && !face.smallCaps && !face.capitals &&
                    !mixed && eastAsianFamily == null && symbolFont == null
                onlyExpandedArial = onlyExpandedArial && face.family.equals("Arial", true) && run.style.size == 10f &&
                    !face.bold && !face.italic && !face.smallCaps && !face.capitals && !mixed && eastAsianFamily == null && symbolFont == null &&
                    run.style.horizontalScale in 1.05f..1.1f &&
                    run.style.characterSpacing in if (text.isNotEmpty() && text.all { it == ' ' }) -.8f..2f else -.1f..0f
                if (!usesSmallCaps && !mixed && eastAsianFamily == null && symbolFont == null) {
                    fontRunsBound(++emittedTextRuns <= 1_000)
                    return listOf(if (text == run.text) run else run.copy(text = text))
                }
                val segments = if (!mixed) listOf(WordLatinFontSelection.Segment(text, false)) else {
                    check(face.rtl != true, "Mixed complex-script font selection is not qualified")
                    WordLatinFontSelection.segments(text, context, ::reject, ::fontRunsBound)
                }
                fun selectedStyle(segment: WordLatinFontSelection.Segment) =
                    if (segment.highAnsi) textStyle(face.copy(family = face.highAnsiFamily)) else run.style

                val visible = if (eastAsianFamily != null) {
                    check(WordEastAsianFontSelection.isQualifiedFace(eastAsianFamily) || japaneseMincho,
                        "A separate East Asian face used by visible text is outside this profile")
                    val officeChineseFace = WordEastAsianFontSelection.isQualifiedOfficeChineseFace(eastAsianFamily)
                    val pureInheritedChinese = topLevelBody && eastAsianFamily == "STKaiti" &&
                        face.family == "Candara" && face.eastAsianLanguageTag == "zh-CN" && !face.bold &&
                        geometry.automatic?.multiple == 1f && automaticTextSpacing.supportsSimplifiedChineseText(text)
                    val traditionalMing = WordEastAsianFontSelection.isTraditionalMing(eastAsianFamily) &&
                        WordEastAsianFontSelection.isTraditionalChinese(face.eastAsianLanguageTag)
                    val qualifiedMingMinimum = traditionalMing && modernTableAlignment && topLevelBody &&
                        !fields && currentNoteKind == null && !face.bold && geometry.line == null &&
                        geometry.automatic == null && geometry.minimum?.let { it in 8f..36f } == true &&
                        geometry.textAlignment?.value("val") in setOf(null, "baseline") &&
                        geometry.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) &&
                        text.codePoints().allMatch(WordEastAsianFontSelection::usesEastAsianSlot)
                    val officeChineseSpacing = officeChineseFace &&
                        (qualifiedMingMinimum || geometry.automatic?.multiple in setOf(1f, 1.15f) &&
                            geometry.minimum == null && geometry.textAlignment == null) && !face.italic &&
                        (face.family == eastAsianFamily || face.family in setOf("Arial", "Times New Roman") || pureInheritedChinese) &&
                        run.style.size in 8f..16f
                    val simSunAndTimes = eastAsianFamily == "SimSun" && face.family == "Times New Roman"
                    val boldSimSunBody = topLevelBody && simSunAndTimes && geometry.automatic?.multiple == 1f &&
                        geometry.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) &&
                        face.eastAsianLanguageTag == "zh-CN" && automaticTextSpacing.supportsSimplifiedChineseText(text)
                    val pureSimSunBody = topLevelBody && eastAsianFamily == "SimSun" && face.family == eastAsianFamily &&
                        geometry.alignment == PdfAlignment.LEFT && text.codePoints().allMatch(WordEastAsianFontSelection::usesEastAsianSlot)
                    val frameFont = inlineEastAsianFrame && eastAsianFamily == "SimSun" &&
                        face.family in setOf("SimSun", "Times New Roman") && !face.bold && !face.italic &&
                        (geometry.alignment == PdfAlignment.LEFT || geometry.alignment == PdfAlignment.JUSTIFY &&
                            text.all { WordEastAsianFontSelection.usesEastAsianSlot(it.code) ||
                                hasFrameQuotes && WordEastAsianFontSelection.isFrameQuote(it.code) || it in '0'..'9' }) &&
                        run.style.size in 8f..14f &&
                        run.navigation == null && geometry.textAlignment == null
                    val singleLineSpacing = (geometry.automatic?.multiple == 1f ||
                        (simSunAndTimes || pureSimSunBody || frameFont) && geometry.automatic?.multiple == 1.15f) && geometry.minimum == null &&
                        geometry.textAlignment == null && (!face.bold || boldSimSunBody) && !face.italic &&
                        (face.family.equals("Arial", ignoreCase = true) || face.family in setOf("MS Gothic", "SimSun") || simSunAndTimes) &&
                        run.style.size in 8f..14f
                    val noteFace = ordinaryChineseFootnote && simSunAndTimes && run.style.size == 9f &&
                        face.eastAsianLanguageTag == "zh-CN" && !face.bold && !face.italic && !hasFrameQuotes
                    val minchoAlignment = geometry.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.CENTER, PdfAlignment.JUSTIFY) ||
                        modernCharacterGrid && geometry.alignment == PdfAlignment.RIGHT
                    val minchoBody = japaneseMincho && !face.bold && !face.italic && geometry.minimum == null &&
                        geometry.textAlignment == null && minchoAlignment &&
                        run.style.size in 8f..16f && (geometry.automatic?.multiple ?: 1f) in setOf(1f, 1.15f)
                    val gothicBody = japaneseGothic && !face.bold && !face.italic && geometry.minimum == null &&
                        geometry.textAlignment == null && geometry.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.CENTER, PdfAlignment.JUSTIFY) &&
                        run.style.size in 8f..20f && ((geometry.automatic?.multiple ?: 1f) in setOf(1f, 1.15f) ||
                            gothicCellGridMultiple)
                    val gothicGridText = modernCharacterGrid && !face.italic && geometry.minimum == null &&
                        geometry.textAlignment == null && (geometry.alignment == PdfAlignment.JUSTIFY ||
                            face.bold && geometry.alignment == PdfAlignment.CENTER ||
                            !face.bold && geometry.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.RIGHT)) &&
                        face.eastAsianLanguageTag in setOf("ja-JP", "zh-TW") && WordEastAsianFontSelection.isGothic(eastAsianFamily) &&
                        WordEastAsianFontSelection.isGothic(face.family) && run.style.size in 8f..20f &&
                        text.codePoints().allMatch { WordEastAsianFontSelection.usesEastAsianSlot(it) ||
                            gothicReferenceMark && it == 0x203B || ordinaryEastAsianCell && (it == 0x20 || it == 0x30FB && face.eastAsianLanguageTag == "ja-JP" ||
                                geometry.alignment == PdfAlignment.JUSTIFY && it in 0x30..0x39) } &&
                        ((geometry.automatic?.multiple ?: 1f) in setOf(1f, 1.15f) || gothicCellGridMultiple)
                    val minchoGridHeading = modernCharacterGrid && topLevelBody && minchoBody && geometry.alignment == PdfAlignment.JUSTIFY &&
                        (isMinchoGridLocale(face.eastAsianLanguageTag) && supportsMinchoGridHeading(text) ||
                            text.codePoints().allMatch { point -> point in setOf(0x3000, 0x30FC, 0xFF08, 0xFF09, 0xFF0C) ||
                                Character.UnicodeScript.of(point) in setOf(Character.UnicodeScript.HAN,
                                    Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA) })
                    val japaneseHeaderFace = japaneseHeaderText && (japaneseMincho || japaneseGothic) && !face.italic &&
                        geometry.minimum == null && geometry.textAlignment == null && run.style.size in 8f..18f &&
                        (geometry.automatic?.multiple ?: 1f) in setOf(1f, 1.15f)
                    val features = run.style.fontFeatures
                    val minchoGridWithLeftAlignment = leftMinchoGridText && minchoBody
                    val omitJapaneseKerning = (gothicGridText || minchoGridHeading || minchoGridWithLeftAlignment || modernCharacterGrid &&
                        geometry.alignment in setOf(PdfAlignment.CENTER, PdfAlignment.RIGHT) && minchoBody ||
                        wordCompatibilityMode == "14" && (minchoBody || gothicBody || japaneseHeaderFace)) &&
                        features.kerning != PdfKerning.NONE && !features.standardLigatures &&
                        (WordEastAsianFontSelection.supportsUnpositionedJapaneseText(text) || japaneseMincho && hintedGridBar ||
                            gothicGridText && ordinaryEastAsianCell && WordEastAsianFontSelection.supportsUnpositionedJapaneseText(
                                text.filterNot { it == ' ' || geometry.alignment == PdfAlignment.JUSTIFY && it in '0'..'9' })) &&
                        !hasJapanesePairPositioning(eastAsianFamily, face.bold, face.italic, features.kerning)
                    check(((topLevelBody || ordinaryEastAsianCell || frameFont || minchoBody ||
                        japaneseFixedFrame && gothicBody || japaneseHeaderFace) && currentNoteKind == null || noteFace) &&
                        (!fields || japaneseHeaderFace) &&
                        (geometry.line != null || singleLineSpacing || officeChineseSpacing || minchoBody ||
                            gothicBody || gothicGridText || japaneseHeaderFace) &&
                        geometry.direction == null && face.rtl != true && !face.capitals && !usesSmallCaps && !mixed &&
                        preservesEastAsianDestinations(run.navigation) && (features == PdfFontFeatures() || omitJapaneseKerning) &&
                        run.style.runBorder == null && run.style.baselineShift == 0f,
                        "A separate East Asian font requires qualified horizontal body text and line spacing")
                    qualifiedEastAsianFontSelection = true
                    gothicGridParagraph = gothicGridParagraph || gothicGridText
                    justifiedMinchoGrid = justifiedMinchoGrid || minchoGridHeading
                    leftMinchoGrid = leftMinchoGrid || minchoGridWithLeftAlignment
                    qualifiedSimSunCell = qualifiedSimSunCell || ordinaryEastAsianCell && eastAsianFamily == "SimSun"
                    qualifiedFrameQuotes = qualifiedFrameQuotes || hasFrameQuotes
                    officeChineseFontSelection = officeChineseFontSelection || officeChineseFace
                    traditionalMingFontSelection = traditionalMingFontSelection || officeChineseSpacing && traditionalMing
                    traditionalMingMinimumHeight = traditionalMingMinimumHeight || officeChineseSpacing && qualifiedMingMinimum
                    extendedSimSunLineSpacing = extendedSimSunLineSpacing || (simSunAndTimes || pureSimSunBody) && singleLineSpacing
                    val eastAsianStyle = textStyle(face.copy(family = eastAsianFamily, highAnsiFamily = eastAsianFamily,
                        languageTag = face.eastAsianLanguageTag ?: face.languageTag)).let { style ->
                        val printedStyle = if (omitJapaneseKerning) style.withFontFeatures(PdfFontFeatures())
                            .withEastAsianPunctuationKerning(features.kerning == PdfKerning.OPENTYPE && geometry.kinsoku != false) else style
                        if (officeChineseSpacing) {
                            printedStyle.withAdditionalLineLeading(WordEastAsianFontSelection.officeChineseLeading(eastAsianFamily, style.size))
                        } else if ((minchoBody || japaneseHeaderFace && japaneseMincho) && geometry.line == null) {
                            printedStyle.withAdditionalLineLeading(style.size * .3f)
                        } else if (geometry.line == null && eastAsianFamily == "SimSun") {
                            simSunAutomaticLineStyle(printedStyle)
                        } else printedStyle
                    }.let { style ->
                        if (mingPunctuation && eastAsianHint || japaneseMincho && hintedGridBar)
                            style.withEastAsianDashAndEllipsis(true) else style
                    }
                    omittedJapaneseKerning = omittedJapaneseKerning || omitJapaneseKerning
                    WordEastAsianFontSelection.segments(text, 1_000 - emittedTextRuns, context, ::reject,
                        simSunFrameQuotes = hasFrameQuotes && quotesUseSimSun, latinQuotes = latinBodyQuotes || hasFrameQuotes && !quotesUseSimSun,
                        latinCellEllipsis = ordinaryEastAsianCell && face.family == "Times New Roman", japaneseFrame = japaneseMincho || japaneseGothic,
                        traditionalMingPunctuation = mingPunctuation, hintedMingPunctuation = mingPunctuation && eastAsianHint,
                        hintedMinchoHorizontalBar = japaneseMincho && hintedGridBar)
                        .map { span ->
                            val style = when {
                                span.eastAsian -> eastAsianStyle
                                ordinaryEastAsianCell && gothicGridText && omitJapaneseKerning && span.text.all { it == ' ' } ->
                                    run.style.withFontFeatures(PdfFontFeatures())
                                else -> run.style
                            }
                            span.text to style
                        }
                } else if (symbolFont != null) {
                    roundedSquareRuns(text, run.style, symbolFont, 1_000 - emittedTextRuns)
                } else if (usesSmallCaps) buildList {
                    for (segment in segments) {
                        val style = selectedStyle(segment)
                        val spans = PdfCapitalization.smallCaps(segment.text, face.languageTag,
                            1_000 - emittedTextRuns - size, context::checkActive, ::reject)
                        for (span in spans) {
                            val qualified = if (span.reduced) {
                                check(style.baselineShift == 0f && !style.underline && !style.strikethrough &&
                                    style.fontFeatures == PdfFontFeatures() && geometry.direction == null,
                                    "Small caps with baseline shifts, line decorations, shaping or bidi are not qualified")
                                val glyphSize = kotlin.math.round(style.size * 1.6f) / 2f
                                check(glyphSize >= 1f, "Reduced small caps exceed the qualified font size range")
                                style.copy(size = glyphSize).withLineMetricSize(style.size)
                            } else style
                            add(span.text to qualified)
                        }
                    }
                } else segments.map { it.text to selectedStyle(it) }
                fontRunsBound(emittedTextRuns + visible.size <= 1_000)
                emittedTextRuns += visible.size
                check(visible.size <= 1 || run.semantics == null, "Native text spans cannot duplicate preassigned semantic identifiers")
                return visible.mapIndexed { index, segment ->
                    val navigation = if (index == 0) run.navigation else run.navigation?.takeIf { it.link != null }?.let {
                        PdfTextNavigation(it.link, emptyList(), it.logicalId)
                    }
                    run.copy(text = segment.first, style = segment.second, navigation = navigation)
                }
            }

            fun readRun(run: XmlElement, link: PdfLink? = null, logicalLink: String? = null,
                unresolvedBookmark: String? = null): List<PdfInline> {
                source.current = run
                if (run.name.localPart == "fldSimple") {
                    attributes(run, setOf("instr", "dirty", "fldLock"))
                    check(run.value("fldLock") in setOf(null, "0", "false", "off"), "Locked field results are not qualified")
                    run.value("dirty")?.let { check(it in setOf("0", "1", "true", "false", "on", "off"), "Invalid field state") }
                    val instruction = NativeDocxFields.instruction(run.value("instr") ?: reject("Missing field instruction"), ::reject)
                    if (unresolvedBookmark != null) {
                        check(!fields && instruction.kind == "PAGEREF" &&
                            unresolvedBookmark.equals(instruction.argument, ignoreCase = true),
                            "An unresolved hyperlink can only contain a page reference to the same bookmark")
                    }
                    children(run, setOf("r"))
                    if (instruction.kind == "HYPERLINK") {
                        check(!fields && currentNoteKind == null && (topLevelBody || bodyCell) && link == null,
                            "Hyperlink fields require ordinary body text")
                        val address = validatedExternalLink(requireNotNull(instruction.argument))
                        val linkIdentity = "source-link${linkCounter++}"
                        val contents = run.elements().flatMap {
                            children(it, setOf("rPr", "t"))
                            readRun(it, address, linkIdentity)
                        }
                        source.current = run
                        check(contents.any { it is PdfTextRun && it.text.isNotBlank() }, "A hyperlink field requires visible display text")
                        return contents
                    }
                    if (instruction.kind == "FORMCHECKBOX") {
                        val form = formFields[run] ?: reject("Checkbox field requires its own form metadata")
                        run.elements().forEach { children(it, setOf("rPr", "t", "sym")) }
                        check(link == null && pendingDestinations.isEmpty(), "Navigation on legacy checkboxes is outside this profile")
                        val face = faceFor(form.properties)
                        check(!face.underline && !face.strikethrough && face.script == null && face.rtl != true,
                            "Decorated or forced complex-script checkbox fields are outside this profile")
                        return listOf(NativeWordCheckbox.read(form, face.size ?: reject("Missing checkbox font size"), face.bold, face.color, { source.current = it }, ::reject))
                    }
                    if (instruction.kind == "FORMTEXT") {
                        val form = formFields[run] ?: reject("Text input field requires its own form metadata")
                        NativeWordTextInput.validate(form.data, { source.current = it }, ::reject)
                        run.elements().forEach { children(it, setOf("rPr", "t")) }
                        source.current = run
                        activePart = provenance[run] ?: activePart
                        val display = run.elements().flatMap { child -> child.elements().filter { it.name.localPart == "t" } }
                            .flatMap { text -> text.children.filterIsInstance<XmlText>() }.joinToString("") { it.text }
                        // A saved blank legacy field can occupy five en spaces in Word's printed layout.
                        check(display.isNotEmpty(), "Text input field requires a stored current display value")
                        return run.elements().flatMap { readRun(it, link, logicalLink) }
                    }
                    if (instruction.kind == "MERGEFIELD") {
                        check(link == null, "Word merge fields inside hyperlinks are outside this profile")
                        run.elements().forEach { children(it, setOf("rPr", "t")) }
                        check(run.elements().any { child -> child.elements().any { it.name.localPart == "t" &&
                            it.children.filterIsInstance<XmlText>().any { text -> text.text.isNotEmpty() } } },
                            "Word merge field requires a stored display value")
                        return run.elements().flatMap { readRun(it) }
                    }
                    if (instruction.kind == "SET") {
                        run.elements().forEach { children(it, setOf("rPr", "t")) }
                        check(link == null && pendingDestinations.isEmpty(), "Navigation on SET assignments is outside this profile")
                        return emptyList()
                    }
                    if (instruction.kind == "TOC") {
                        check(!fields && currentNoteKind == null && link == null && pendingDestinations.isEmpty() && contents == null, "Invalid contents location")
                        val outline = (instruction.firstLevel..instruction.lastLevel).takeIf { instruction.contentsOutline }
                        val distinguishDirectOutlines = outline != null && hasDirectOutlines
                        val explicit = instruction.contentsStyles.mapKeys { (name, _) ->
                            val candidates = styles.entries.filter { (_, style) ->
                                style.value("type") == "paragraph" && style.one("name")?.value("val")?.lowercase(java.util.Locale.ROOT) == name
                            }
                            check(candidates.size == 1, "Missing or ambiguous paragraph style in contents selection")
                            candidates.single().key
                        }
                        val requested = ((outline?.toList().orEmpty()) + explicit.values).distinct().sorted()
                        val capitalization = mutableMapOf<Int, PdfCapitalization>()
                        val levels = requested.mapNotNull { level ->
                            val candidates = styles.entries.filter { (_, style) -> style.value("type") == "paragraph" &&
                                (style.value("styleId").equals("TOC${level + 1}", true) || style.one("name")?.value("val").equals("toc ${level + 1}", true)) }
                            check(candidates.size <= 1, "Ambiguous contents paragraph style")
                            val style = candidates.singleOrNull() ?: return@mapNotNull null
                            val sample = XmlElement(paragraph.name)
                            val props = XmlElement(javax.xml.namespace.QName(word, "pPr", "w"))
                            props.children += XmlElement(javax.xml.namespace.QName(word, "pStyle", "w"), linkedMapOf(javax.xml.namespace.QName(word, "val", "w") to style.key))
                            sample.children += props
                            val textRun = XmlElement(javax.xml.namespace.QName(word, "r", "w"))
                            textRun.children += XmlElement(javax.xml.namespace.QName(word, "t", "w"), children = mutableListOf(XmlText("Aa")))
                            sample.children += textRun
                            val resolved = readParagraph(sample, partRelations, uniformFonts = true)
                            source.current = style.value
                            activePart = provenance[style.value] ?: activePart
                            val text = resolved.runs.filterIsInstance<PdfTextRun>()
                            check(text.size == resolved.runs.size, "Unsupported contents style sample")
                            when (text.map(PdfTextRun::text)) {
                                listOf("Aa") -> Unit
                                listOf("AA") -> capitalization[level] = PdfCapitalization.UPPERCASE
                                listOf("A", "A") -> capitalization[level] = PdfCapitalization.SMALL_CAPS
                                else -> reject("Unsupported capitalization in a contents style")
                            }
                            PdfContentsLevel(level, text.first().style, resolved.format, resolved.spaceBefore, resolved.spaceAfter)
                        }
                        check(levels.isNotEmpty(), "Explicit contents paragraph styles are required")
                        val missing = requested.toSet() - levels.map { it.level }.toSet()
                        if (explicit.isNotEmpty() || distinguishDirectOutlines) {
                            customContents[logicalId] = ContentsSelection(run, explicit, outline, distinguishDirectOutlines, instruction.directOutlineLevels)
                        } else if (missing.isNotEmpty()) missingContentsStyles += run to missing
                        contents = PdfContents(levels, instruction.linked).withEastAsianHeadingFaces(hasEastAsianScript)
                            .withCapitalization(capitalization)
                        return emptyList()
                    }
                    val cached = run.elements()
                    val repeatedCount = fields && NativeDocxFields.isPageCount(instruction.kind)
                    val complexCount = repeatedCount && fieldCodeStyles.containsKey(run)
                    val useCode = complexCount && (!instruction.mergeFormat || cached.isEmpty())
                    check(cached.isNotEmpty() || useCode, "A field needs an explicit formatting sample")
                    cached.forEach { children(it, setOf("rPr", "t")) }
                    fun cachedLatinFace(run: XmlElement) = faceFor(run.one("rPr")).copy(hebrewFace = HebrewFace())
                    val cachedFace = cached.firstOrNull()?.let(::cachedLatinFace)
                    check(useCode || cached.all { cachedLatinFace(it) == cachedFace }, "Mixed field-result formatting is not qualified")
                    source.current = run
                    activePart = provenance[run] ?: activePart
                    if (instruction.charFormat) check(fieldCodeStyles.containsKey(run), "CHARFORMAT requires a qualified complex sequence code")
                    val face = if (useCode || instruction.kind == "SEQ" && !instruction.mergeFormat) faceFor(fieldCodeStyles[run])
                        else requireNotNull(cachedFace)
                    check(face.rtl != true, "Forced complex-script page fields are not qualified")
                    check(link == null || !fields && instruction.kind == "PAGEREF" &&
                        link is PdfLink.Internal && link.destination == bookmarkTarget(requireNotNull(instruction.argument)),
                        "A page-reference field and its surrounding hyperlink must target the same bookmark")
                    source.current = run
                    activePart = provenance[run] ?: activePart
                    if (unresolvedBookmark != null) {
                        val navigation = pendingDestinations.takeIf { it.isNotEmpty() }?.let {
                            PdfTextNavigation(destinations = it.toList())
                        }
                        pendingDestinations.clear()
                        val errorFace = face.copy(bold = true)
                        return textRuns(PdfTextRun("Error! Bookmark not defined.", textStyle(errorFace), navigation), errorFace)
                    }
                    instruction.referenceNumber?.let { policy ->
                        check(!fields && currentNoteKind == null && (topLevelBody || bodyCell),
                            "Paragraph-number references require body text or a body table cell")
                        val name = bookmarkTarget(requireNotNull(instruction.argument))
                        val target = name?.let {
                            numberedReferenceOwners[it] ?: reject("Paragraph-number reference target must start inside a body paragraph")
                        }
                        val number = target?.let { owner ->
                            try { numbering.referenceNumber(paragraph, owner, policy) }
                            catch (error: IllegalArgumentException) { reject(error.message ?: "Unsupported paragraph number") }
                        } ?: "Error! Bookmark not defined."
                        val targetLink = name?.takeIf { instruction.linked }?.let { PdfLink.Internal(it) }
                        val navigation = if (targetLink != null || pendingDestinations.isNotEmpty())
                            PdfTextNavigation(targetLink, pendingDestinations.toList()) else null
                        pendingDestinations.clear()
                        val resultFace = if (target == null) face.copy(bold = true) else face
                        return textRuns(PdfTextRun(number, textStyle(resultFace), navigation), resultFace)
                    }
                    val staticValue = when (instruction.kind) {
                        "STYLEREF" -> {
                            check(fields && activePart.matches(Regex("word/(?:header|footer)[1-9][0-9]?\\.xml")),
                                "Style references require a page band")
                            staticStyleReference(requireNotNull(instruction.argument), run)
                        }
                        "TABLE_FORMULA" -> {
                            check(bodyCell && !fields && currentNoteKind == null, "Table formulas require an ordinary body table")
                            tableFormulas.render(run)
                        }
                        else -> staticFields.resolve(instruction)
                    }
                    if (staticValue == "") return emptyList()
                    val style = textStyle(face)
                    staticValue?.let { value ->
                        check(value.codePoints().noneMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HEBREW },
                            "Hebrew static fields are outside the qualified field direction profile")
                        val navigation = pendingDestinations.takeIf { it.isNotEmpty() }?.let { PdfTextNavigation(destinations = it.toList()) }.also { pendingDestinations.clear() }
                        return textRuns(PdfTextRun(value, style, navigation), face)
                    }
                    if (fields) {
                        check(repeatedCount, "Only page counts in page bands are qualified")
                        check(complexCount || face.copy(languageTag = base.languageTag, rtl = base.rtl, hebrewFace = base.hebrewFace) == base,
                            "Page-field cache formatting must match its paragraph style")
                        check(pendingDestinations.isEmpty(), "Navigation on repeated page fields is not qualified")
                        conditionalPages[run]?.let { condition ->
                            return listOf(PdfConditionalPageNumber(style, condition.page, condition.match, condition.before,
                                condition.after, condition.other))
                        }
                        return listOf(when (instruction.kind) { "PAGE" -> PdfPageNumber(style); "NUMPAGES" -> PdfPageCount(style); else -> PdfSequencePageCount(style) })
                    }
                    val navigation = if (link != null || pendingDestinations.isNotEmpty())
                        PdfTextNavigation(link, pendingDestinations.toList()) else null
                    pendingDestinations.clear()
                    val id = "source-field${fieldCounter++}"
                    if (instruction.kind == "SEQ") return listOf(PdfSequenceField(id, requireNotNull(instruction.argument).lowercase(java.util.Locale.ROOT), style,
                        instruction.restart, instruction.repeat, instruction.headingReset, navigation))
                    val kind = when (instruction.kind) {
                        "REF" -> PdfReferenceKind.TEXT; "PAGEREF" -> PdfReferenceKind.PAGE; "PAGE" -> PdfReferenceKind.CURRENT_PAGE
                        "NUMPAGES" -> PdfReferenceKind.TOTAL_PAGES; else -> PdfReferenceKind.SEQUENCE_PAGES
                    }
                    val target = when {
                        kind == PdfReferenceKind.SEQUENCE_PAGES -> "sequence$sequenceIndex"
                        kind == PdfReferenceKind.PAGE && link is PdfLink.Internal -> link.destination
                        else -> instruction.argument
                    }
                    if (kind == PdfReferenceKind.TEXT) {
                        check(!mixedFonts(face), "Mixed font selection in dynamic text references is not qualified")
                        check(!face.capitals && !face.smallCaps, "Capitalization in dynamic text references is not qualified")
                        textReferences += requireNotNull(target)
                        textReferenceSources.putIfAbsent(target, run)
                    }
                    return listOf(PdfReferenceField(id, kind, style, target, instruction.linked || link != null, navigation))
                }
                children(run, setOf("rPr", "t", "tab", "br", "cr", "noBreakHyphen", "softHyphen", "drawing", "pict", "footnoteReference", "endnoteReference", "footnoteRef", "endnoteRef", "sym"))
                val contents = run.elements().filter { it.name.localPart != "rPr" }
                if (contents.isEmpty()) return emptyList()
                val properties = run.one("rPr")
                val storedFormat = propertyParagraphs.formats[run]
                val runFonts = properties?.one("rFonts")
                val fontHint = runFonts?.value("hint")
                val ascii = runFonts?.value("ascii")
                val sameDirectLatinFace = runFonts != null && geometry.direction == null && !ascii.isNullOrBlank() &&
                    ascii == runFonts.value("hAnsi") && runFonts.value("asciiTheme") == null && runFonts.value("hAnsiTheme") == null
                val unshapedHorizontalRun = !fields && geometry.direction == null && link == null &&
                    storedFormat == null && properties?.one("rStyle") == null
                val plainHorizontalRun = unshapedHorizontalRun && pendingDestinations.isEmpty()
                val directHorizontalRun = currentNoteKind == null && plainHorizontalRun
                val directHorizontalText = directHorizontalRun && contents.all { it.name.localPart == "t" }
                // Word retains the Latin advance of standalone ASCII spaces in ordinary table text.
                val standaloneWesternSpaces = bodyCell && directHorizontalText && sameDirectLatinFace && fontHint == "eastAsia" &&
                    contents.all { node -> node.children.all { it is XmlText && it.text.all { char -> char == ' ' } } } &&
                    contents.any { node -> node.children.any { it is XmlText && it.text.isNotEmpty() } }
                // A saved font hint on a standalone wrapping marker does not change the line metrics.
                val standaloneWrappingBreak = ordinaryEastAsianCell && directHorizontalRun && sameDirectLatinFace &&
                    fontHint == "eastAsia" && contents.singleOrNull()?.let { marker ->
                        marker.name == QName(word, "br") && marker.value("type") in setOf(null, "textWrapping") &&
                            marker.value("clear") in setOf(null, "none")
                    } == true
                // Word keeps precomposed Latin-1 letters in the explicitly selected shared Latin face.
                val ordinaryLatinOnly = standaloneWesternSpaces || fontHint in setOf("cs", "eastAsia") && storedFormat == null &&
                    contents.all { node -> node.name.localPart == "t" &&
                        node.children.all { it is XmlText && it.text.all { char ->
                            char in ' '..'~' || sameDirectLatinFace && char in '\u00C0'..'\u00FF' && char.isLetter()
                        } } } &&
                    contents.any { node -> node.children.any { it is XmlText && it.text.isNotBlank() } }
                val directBodyText = topLevelBody && directHorizontalText
                val directFrameFont = inlineEastAsianFrame && directHorizontalText && runFonts?.value("eastAsia") == "SimSun" &&
                    ascii in setOf("SimSun", "Times New Roman")
                val directNoteFont = ordinaryChineseFootnote && plainHorizontalRun && ascii == "Times New Roman" &&
                    runFonts.value("eastAsia") == "SimSun" && properties.one("sz")?.value("val") == "18" &&
                    contents.all { it.name.localPart == "t" }
                val standaloneCellPunctuation = ordinaryEastAsianCell && directHorizontalText &&
                    contents.all { node -> node.children.all { it is XmlText && it.text.all { char -> char in "、。" } } }
                val inheritsChineseFont = directBodyText &&
                    (runFonts == null || fontHint == "eastAsia" && runFonts.attributes.size == 1) &&
                    base.family == "Candara" && base.eastAsianFamily == "STKaiti" && base.eastAsianLanguageTag == "zh-CN" &&
                    geometry.automatic?.multiple == 1f && contents.any { node -> node.children.isNotEmpty() } &&
                    contents.all { node -> node.children.all { it is XmlText && automaticTextSpacing.supportsSimplifiedChineseText(it.text) } }
                val gothicCellGridHint = ordinaryEastAsianCell && modernCharacterGrid && directHorizontalText &&
                    geometry.alignment in setOf(PdfAlignment.CENTER, PdfAlignment.JUSTIFY, PdfAlignment.RIGHT) &&
                    WordEastAsianFontSelection.isGothic(ascii) &&
                    WordEastAsianFontSelection.isGothic(runFonts?.value("eastAsia"))
                val gothicReferenceMarkHint = directBodyText && modernCharacterGrid && geometry.line != null &&
                    WordEastAsianFontSelection.isGothic(ascii) && WordEastAsianFontSelection.isGothic(runFonts?.value("eastAsia")) &&
                    (properties?.one("lang")?.value("eastAsia") ?: base.eastAsianLanguageTag) in setOf("ja-JP", "zh-TW")
                val minchoGridHint = topLevelBody && modernCharacterGrid && directHorizontalText &&
                    (geometry.alignment == PdfAlignment.JUSTIFY || geometry.alignment == PdfAlignment.LEFT &&
                        automaticTextSpacing.explicitlyDisabled(paragraphChain)) && WordEastAsianFontSelection.isMincho(ascii) &&
                    WordEastAsianFontSelection.isMincho(runFonts?.value("eastAsia") ?: base.eastAsianFamily)
                val traditionalMingHint = directBodyText && usesTraditionalMingPunctuation(ascii, runFonts?.value("eastAsia"),
                    properties?.one("lang")?.value("eastAsia") ?: base.eastAsianLanguageTag)
                fun matchesHintedEastAsianSlot(point: Int) = WordEastAsianFontSelection.usesEastAsianSlot(point) ||
                    directFrameFont && WordEastAsianFontSelection.isFrameQuote(point) ||
                    gothicCellGridHint && (point == 0x30FB || geometry.alignment == PdfAlignment.JUSTIFY && point in 0x30..0x39) ||
                    minchoGridHint && (point == 0x25CB || geometry.alignment == PdfAlignment.LEFT && point == 0x2015) ||
                    gothicReferenceMarkHint && point == 0x203B ||
                    traditionalMingHint && WordEastAsianFontSelection.isMingPunctuation(point)
                val directEastAsianHint =
                    (directBodyText || directFrameFont || directNoteFont || standaloneCellPunctuation || gothicCellGridHint) &&
                    fontHint == "eastAsia" && sameDirectLatinFace &&
                    (WordEastAsianFontSelection.isQualifiedFace(runFonts.value("eastAsia")) || minchoGridHint) &&
                    contents.all { node ->
                        node.children.all { it is XmlText && it.text.codePoints().allMatch { point ->
                            point in 0x20..0x7E || point <= 0xFFFF && matchesHintedEastAsianSlot(point)
                        } }
                    } && contents.any { node -> node.children.filterIsInstance<XmlText>().any { text ->
                        text.text.codePoints().anyMatch(::matchesHintedEastAsianSlot)
                    } }
                val japaneseFixedFrameHint = japaneseFixedFrame && directHorizontalText && fontHint == "eastAsia" &&
                    contents.all { node -> node.children.all { child ->
                        child is XmlText && WordEastAsianFontSelection.supportsJapaneseFrameText(child.text)
                    } }
                val leftMinchoGridBar = topLevelBody && modernCharacterGrid && geometry.alignment == PdfAlignment.LEFT &&
                    hasJapaneseInheritedFace && WordEastAsianFontSelection.isMincho(base.eastAsianFamily ?: base.family) &&
                    automaticTextSpacing.explicitlyDisabled(paragraphChain) &&
                    contents.singleOrNull()?.children?.singleOrNull().let { it is XmlText && it.text == "\u2015" }
                val inheritedJapaneseHint = (topLevelBody || ordinaryEastAsianCell) && unshapedHorizontalRun &&
                    currentNoteKind == null && fontHint == "eastAsia" && runFonts.attributes.size == 1 &&
                    hasJapaneseInheritedFace && contents.all { node -> node.name == QName(word, "t") && node.children.all { child ->
                        child is XmlText && (WordEastAsianFontSelection.supportsJapaneseFrameText(child.text) || leftMinchoGridBar)
                    } }
                val japaneseHeaderHint = japaneseHeaderText && fontHint == "eastAsia" && geometry.direction == null &&
                    link == null && storedFormat == null && properties.one("rStyle") == null &&
                    contents.all { it.name == QName(word, "t") }
                val ordinaryEastAsianHint = directEastAsianHint || fontHint == "eastAsia" && inheritsChineseFont ||
                    japaneseFixedFrameHint || inheritedJapaneseHint || japaneseHeaderHint
                val inheritedFace = faceFor(properties, ordinaryLatinOnly = ordinaryLatinOnly || standaloneWrappingBreak,
                    allowVisibleBorder = directBodyText, allowEastAsianHint = ordinaryEastAsianHint)
                properties?.one("bdr")?.takeIf { inheritedFace.runBorder != null }?.let { border ->
                    source.current = border
                    check(inheritedFace.script == null && inheritedFace.verticalPosition == 0f && inheritedFace.rtl != true &&
                        !inheritedFace.underline && !inheritedFace.strikethrough && !mixedFonts(inheritedFace),
                        "Run borders require ordinary text without mixed faces, baseline shifts or line decorations")
                }
                val runFace = if (inheritedFace.automaticColor) frameTextColor()?.let {
                    inheritedFace.copy(color = it, automaticColor = false)
                } ?: inheritedFace else inheritedFace
                val symbol = contents.singleOrNull()?.takeIf { it.name.localPart == "sym" }
                val face = if (symbol == null) runFace else {
                    source.current = symbol
                    attributes(symbol, setOf("font", "char"))
                    children(symbol, emptySet())
                    val ordinaryPageBand = fields && link == null && activePart.matches(Regex("word/(?:header|footer)[1-9][0-9]?\\.xml"))
                    check((!fields || ordinaryPageBand) && currentNoteKind == null && geometry.direction == null && runFace.rtl != true &&
                        storedFormat == null && symbol.children.all { it is XmlText && it.text.isBlank() },
                        "Symbols require qualified ordinary text")
                    val family = symbol.value("font")?.takeIf { it.isNotBlank() && it.length <= 128 && it.none(Char::isISOControl) }
                        ?: reject("Invalid Word symbol font")
                    runFace.copy(family = family, highAnsiFamily = null)
                }
                storedFormat?.let { format ->
                    check(face.rtl != true && format.samples.all { faceFor(it.run.one("rPr")).copy(languageTag = face.languageTag) == face },
                        "Mixed property-result formatting is not qualified")
                }
                source.current = run
                activePart = provenance[run] ?: activePart
                if (face.verticalPosition != 0f) {
                    val inlinePicture = contents.singleOrNull()?.takeIf { it.name == QName(word, "drawing") }
                        ?.elements()?.singleOrNull()?.takeIf { it.name == QName(wp, "inline") }
                        ?.elements()?.singleOrNull { it.name == QName(drawing, "graphic") }
                        ?.elements()?.singleOrNull { it.name == QName(drawing, "graphicData") }
                        ?.attribute("", "uri") == picture
                    val clippedPicture = inlinePicture && topLevelBody && !fields && !tableCell &&
                        (geometry.line != null || geometry.automatic != null && geometry.minimum == null) &&
                        geometry.direction == null && currentNoteKind == null && face.script == null
                    check(clippedPicture || contents.all {
                        it.name.localPart in setOf("t", "noBreakHyphen", "footnoteReference", "endnoteReference", "footnoteRef", "endnoteRef")
                    }, "Word baseline positioning requires text, an ordinary note marker or a clipped inline picture")
                }
                return contents.mapNotNull { item -> when (item.name.localPart) {
                    "footnoteReference", "endnoteReference", "footnoteRef", "endnoteRef" -> {
                        val kind = if (item.name.localPart.startsWith("foot")) PdfNoteKind.FOOTNOTE else PdfNoteKind.ENDNOTE
                        val owning = item.name.localPart.endsWith("Reference")
                        val unboundBandLabel = fields && !owning && currentNoteKind == null &&
                            (activePart.matches(Regex("word/(?:header|footer)[1-9][0-9]?\\.xml")))
                        check((!fields || unboundBandLabel) && link == null && face.rtl != true, "Invalid note reference location")
                        attributes(item, if (owning) setOf("id", "customMarkFollows") else emptySet())
                        children(item, emptySet())
                        val navigation = pendingDestinations.takeIf { it.isNotEmpty() }?.let { PdfTextNavigation(destinations = it.toList()) }.also { pendingDestinations.clear() }
                        if (unboundBandLabel) {
                            // Word displays the unbound label as a literal one in either page band.
                            PdfTextRun("1", textStyle(face), navigation)
                        } else if (owning) {
                            check(currentNoteKind == null && item.value("customMarkFollows") in setOf(null, "0", "false", "off"), "Custom or nested note references are not qualified")
                            sourceNotes.call(kind, item.value("id"), textStyle(face), navigation)
                        } else {
                            check(currentNoteKind == kind, "Note label outside its definition")
                            PdfNoteLabel(textStyle(face), navigation)
                        }
                    }
                    "softHyphen" -> {
                        source.current = item
                        val style = textStyle(face)
                        check(!fields && currentNoteKind == null && geometry.direction == null && face.rtl != true &&
                            style.fontFeatures == PdfFontFeatures(), "Soft hyphens require qualified ordinary unshaped text")
                        val navigation = link?.let { PdfTextNavigation(it, emptyList(), logicalLink) }
                        PdfTextRun("\u00AD", style, navigation)
                    }
                    "sym" -> {
                        source.current = item
                        check(item === symbol, "A qualified Word symbol must be the only content of its run")
                        val code = item.value("char")?.takeIf { value -> value.length == 4 &&
                            value.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' } }
                            ?.toIntOrNull(16)?.takeIf { it in 0xF020..0xF0FF }
                            ?: reject("Invalid or unsupported Word symbol code")
                        val style = textStyle(face)
                        check(style.fontFeatures == PdfFontFeatures() && !face.capitals && !face.smallCaps,
                            "Shaped Word symbols are not qualified")
                        val navigation = if (link != null || pendingDestinations.isNotEmpty())
                            PdfTextNavigation(link, pendingDestinations.toList(), logicalLink) else null
                        pendingDestinations.clear()
                        PdfTextRun(code.toChar().toString(), style, navigation)
                    }
                    "t", "noBreakHyphen" -> {
                        val text = if (item.name.localPart == "noBreakHyphen") {
                            // Word paints the ordinary hyphen within the nonbreaking word.
                            "-"
                        } else {
                            check(item.elements().isEmpty(), "Invalid text node")
                            val visible = storedSpanEdges[item] ?:
                                WordTextWhitespace.visible(item, item.children.filterIsInstance<XmlText>().joinToString("") { it.text })
                            if ('\u200E' !in visible || face.rtl == true || !inertLeftToRightMarks) visible else {
                                val stripped = visible.replace("\u200E", "")
                                // A differently styled mark-only run can change Word's automatic line height.
                                if (stripped.isNotEmpty() || properties == null && storedFormat == null && hasUnstyledVisibleText) stripped
                                else visible
                            }
                        }
                        if (text.isEmpty()) return@mapNotNull null
                        check('\u00AD' !in text, "Use a Word soft-hyphen control for discretionary hyphenation")
                        if (geometry.kinsoku != false) formatting.eastAsianLineBreaks?.let { settings ->
                            val wordEastAsianText = text.codePoints().anyMatch { point ->
                                val script = Character.UnicodeScript.of(point)
                                script in horizontalEastAsianScripts || script == Character.UnicodeScript.HANGUL
                            }
                            if (wordEastAsianText || face.languageTag.equals(settings.language, ignoreCase = true)) {
                                val directFonts = properties?.one("rFonts")
                                val directLanguage = properties?.one("lang")?.value("eastAsia")
                                val effectiveFont = face.eastAsianFamily ?: face.family
                                val markedFont = inheritsChineseFont && effectiveFont == "STKaiti" ||
                                    directFonts?.value("eastAsia") == effectiveFont &&
                                    (directLanguage != null && effectiveFont == face.family ||
                                        WordEastAsianFontSelection.isQualifiedFace(effectiveFont))
                                val matchingLanguage = (directLanguage ?: face.eastAsianLanguageTag).equals(settings.language, ignoreCase = true)
                                if (!markedFont || !matchingLanguage) {
                                    source.current = settings.source
                                    throw source.failure("Custom East Asian line breaks require a matching East Asian language and font",
                                        "word/settings.xml")
                                }
                            }
                        }
                        val hebrew = text.codePoints().anyMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HEBREW }
                        val bandCellBlank = fields && tableCell && face.rtl == true && text == "\u00A0"
                        val hebrewNeutral = bandCellBlank || face.rtl == true && !hebrew &&
                            (directRtlDots || directRtlBlank || isolatedHebrewSignature ||
                                directHebrewText && (text.all { it in " -–.," } ||
                                text.length <= 64 && text.all { it in " -–.,_:\"'()[]" } || text.trim(' ').let {
                                dottedDate.matches(it) || hebrewNumberSeparator.matches(it)
                            }))
                        check(face.rtl != true || hebrew || hebrewNeutral,
                            "Only Hebrew text, qualified punctuation and form fillers, dotted dates and single digits with an optional spaced en dash may force complex-script reading order")
                        if ((hebrew || face.rtl == true) && !bandCellBlank && !directRtlBlank) check(
                            (geometry.direction == PdfTextDirection.RIGHT_TO_LEFT || isolatedHebrewSignature) && face.rtl == true &&
                            text.codePoints().noneMatch { Character.getDirectionality(it) == Character.DIRECTIONALITY_LEFT_TO_RIGHT }, "Only explicitly marked Hebrew RTL runs are qualified")
                        val printableFace = if (hebrew || hebrewNeutral) {
                            val family = face.hebrewFace.family ?: reject("Hebrew text requires a resolved complex-script font family")
                            val scriptSize = face.hebrewFace.size ?: reject("Hebrew text requires a resolved complex-script size")
                            check(face.bold == face.hebrewFace.bold && face.italic == face.hebrewFace.italic,
                                "Hebrew and Latin font weight and slant must match in this profile")
                            face.copy(family = family, highAnsiFamily = family, size = scriptSize,
                                languageTag = face.hebrewLanguageTag ?: face.languageTag)
                        } else face
                        val destinations = if (text.isNotBlank()) pendingDestinations.toList().also { pendingDestinations.clear() } else emptyList()
                        val navigation = if (link != null || destinations.isNotEmpty()) PdfTextNavigation(link, destinations, logicalLink) else null
                        val style = textStyle(printableFace)
                        val hyphenation = if (proofingOverrides != null && !geometry.suppressAutoHyphens &&
                            !printableFace.noProof && style.languageTag.isModernGerman() && link == null)
                            PdfAutomaticHyphenation(PdfHyphenationLanguage.GERMAN_1996, !formatting.doNotHyphenateCapitals)
                        else null
                        PdfTextRun(text, style.withAutomaticHyphenation(hyphenation), navigation)
                    }
                    "tab" -> {
                        attributes(item, emptySet())
                        check(item.elements().isEmpty(), "Invalid tab control")
                        check(link == null || !fields && currentNoteKind == null && geometry.direction == null,
                            "Linked tabs require ordinary left-to-right body text")
                        if (directRtlBlank && link == null && !face.underline && !face.strikethrough &&
                            face.shading == null && face.highlight == null && face.runBorder == null) null
                        else PdfTab(textStyle(face)).withNavigation(link?.let { PdfTextNavigation(it, emptyList(), logicalLink) })
                    }
                    "br", "cr" -> {
                        attributes(item, if (item.name.localPart == "br") setOf("type", "clear") else emptySet())
                        check(item.elements().isEmpty() && item.children.filterIsInstance<XmlText>().all { it.text.isBlank() }, "Invalid line break control")
                        val type = item.value("type")
                        val clear = item.value("clear")
                        if (bodyCell && !fields && currentNoteKind == null && link == null &&
                            geometry.direction == null && type in setOf("page", "column") && clear in setOf(null, "none")) {
                            // Word lays out the cell as though its saved in-run pagination marker were absent.
                            return@mapNotNull null
                        }
                        val pageBreak = type == "page" || type == "column" && topLevelBody
                        val ordinaryWrap = type in setOf(null, "textWrapping")
                        val clearedInlineTable = ordinaryWrap && clear == "all" && followsNonWrappingTable &&
                            link == null && geometry.direction == null && contents.firstOrNull() === item &&
                            paragraph.elements().firstOrNull { it.name != QName(word, "pPr") } === run &&
                            run.elements().takeWhile { it !== item }.all { it.name == QName(word, "rPr") }
                        check((ordinaryWrap || pageBreak) && (clear in setOf(null, "none") || clearedInlineTable),
                            "Only ordinary text-wrapping and page breaks are qualified")
                        if (pageBreak) {
                            source.current = item
                            check(allowPageBreak && !fields && currentNoteKind == null && link == null && geometry.direction == null,
                                "Inline page breaks require ordinary body text")
                            if (firstPageBreak == null) firstPageBreak = item
                            val destinations = pendingDestinations.toList()
                            pendingDestinations.clear()
                            val pageBreak = PdfPageBreak(textStyle(face)).let {
                                if (type == "column" && sectionHasBodyColumns) it.withColumnAdvance() else it
                            }
                            if (destinations.isEmpty()) pageBreak else pageBreak.withDestinations(destinations)
                        } else PdfLineBreak(textStyle(face))
                    }
                    "pict", "drawing" -> {
                        check(face.highlight == null && face.shading == null, "Run backgrounds on drawing objects are not qualified")
                        if (WordInlineRectangle.matches(item)) {
                            check(!fields && currentNoteKind == null && geometry.direction == null && link == null &&
                                pendingDestinations.isEmpty() && !face.underline && !face.strikethrough && face.script == null,
                                "Inline rectangles require ordinary left-to-right text without navigation or text decorations")
                            WordInlineRectangle.read(item, theme, themeColors) { origin, message ->
                                source.current = origin
                                throw source.failure(message, provenance[origin] ?: activePart)
                            }
                        } else if (WordInlineVmlPolygons.matches(item) || WordInlineVmlPolygons.matchesMixedArtwork(item)) {
                            val inlineBodyGroup = topLevelBody && WordInlineVmlPolygons.matchesMixedArtwork(item)
                            check((tableCell || inlineBodyGroup) && !fields && currentNoteKind == null && geometry.direction == null && link == null &&
                                pendingDestinations.isEmpty() && !face.underline && !face.strikethrough && face.script == null,
                                "Inline VML artwork requires ordinary left-to-right text without navigation or text decorations")
                            PdfImageRun(inlineVmlPolygons.read(item, sourceInspection, { id ->
                                partRelations[id]?.takeIf { it.startsWith("media/") && it.endsWith(".png", ignoreCase = true) }
                                    ?.let { parts["word/$it"] }
                            }) { origin, message ->
                                source.current = origin
                                throw source.failure(message, provenance[origin] ?: activePart)
                            }).withLineClipping(tableCell)
                        } else if (WordHeaderDrawingGroup.matchesBodyStroke(item)) {
                            check(topLevelBody && currentNoteKind == null && geometry.direction == null && link == null &&
                                pendingDestinations.isEmpty() && !face.underline && !face.strikethrough && face.script == null,
                                "Inline stroke groups require ordinary left-to-right body text")
                            WordHeaderDrawingGroup.bodyStroke(item, themeColors) { origin, message ->
                                source.current = origin
                                throw source.failure(message, provenance[origin] ?: activePart)
                            }
                        } else if (vectorReader.isVector(item)) {
                        check(link == null && pendingDestinations.isEmpty() && !face.underline && !face.strikethrough && face.script == null,
                            "Navigation or text decorations on inline vectors are not qualified")
                        vectorReader.read(item)
                    } else if (fields && !tableCell && activePart.matches(Regex("word/footer[1-9][0-9]?\\.xml")) &&
                        WordInlineHorizontalRule.matches(item)) {
                        check(link == null && pendingDestinations.isEmpty() && !face.underline && !face.strikethrough && face.script == null,
                            "Navigation or text decorations on inline rules are not qualified")
                        WordInlineHorizontalRule.read(item, theme, themeColors) { origin, message ->
                            source.current = origin
                            throw source.failure(message, provenance[origin] ?: activePart)
                        }
                    } else if (lineReader.isLine(item)) {
                        check(link == null && pendingDestinations.isEmpty(), "Navigation on drawn lines is not qualified")
                        val header = fields && !tableCell && activePart.matches(Regex("word/header[1-9][0-9]?\\.xml"))
                        val drawings = lineReader.drawing(item, page, topLevelBody, header, theme, themeColors)
                        check(lineDrawings.size + drawings.size <= 32, "Paragraph line budget exceeded")
                        lineDrawings += drawings
                        null
                    } else {
                        check(link == null && pendingDestinations.isEmpty() && !face.underline && !face.strikethrough, "Navigation or text decorations on pictures are not qualified")
                        val picture = image(item, partRelations, parts, themeColors, containTransform = true)
                        val padding = WordInlineImagePadding.inline(item) { origin, message -> source.current = origin; reject(message) }
                        PdfImageRun(picture.image).withPadding(padding.copy(right = padding.right + picture.blankRight,
                            bottom = padding.bottom + picture.blankBottom))
                            .withLineClipping(true).withBaselineShift(face.verticalPosition)
                    } }
                    else -> reject("Unsupported run content")
                } }.flatMap { inline ->
                    // Plain RTL text has already selected the validated complex-script face.
                    if (inline !is PdfTextRun) return@flatMap listOf(inline)
                    val spans = textRuns(inline, face,
                        scriptFaceResolved = face.rtl == true && contents.all { it.name.localPart == "t" },
                        eastAsianHint = ordinaryEastAsianHint)
                    if (WordVerdanaMissingSymbol.character !in inline.text || !topLevelBody || bodyCell || fields ||
                        face.rtl == true || geometry.direction != null || !face.family.equals("Verdana", ignoreCase = true) ||
                        !face.highAnsiFamily.equals("Verdana", ignoreCase = true) || face.bold || face.italic ||
                        face.capitals || face.smallCaps || inline.navigation != null || inline.semantics != null ||
                        inline.style.runBorder != null || inline.style.baselineShift != 0f || inline.style.background != null ||
                        inline.style.underline || inline.style.strikethrough || inline.style.size !in 8f..16f ||
                        inline.style.characterSpacing != 0f || inline.style.horizontalScale != 1f || !verdanaMissingSymbol()) return@flatMap spans
                    val qualified = spans.flatMap { WordVerdanaMissingSymbol.inline(it) }
                    fontRunsBound(emittedTextRuns + qualified.size - spans.size <= 1_000)
                    emittedTextRuns += qualified.size - spans.size
                    qualified
                }
            }

            val parsedRuns = paragraph.elements().flatMap { node -> when (node.name.localPart) {
                "pPr" -> emptyList()
                "bookmarkStart" -> {
                    attributes(node, setOf("id", "name")); children(node, emptySet())
                    val id = node.value("id")?.takeIf { it.matches(Regex("[0-9]{1,9}")) } ?: reject("Invalid bookmark ID")
                    val key = activePart to id
                    check(seenBookmarks.add(key) && seenBookmarks.size <= 1_000, "Duplicate or excessive bookmarks")
                    openBookmarks += key
                    val name = node.value("name") ?: reject("Missing bookmark name")
                    check(name !in bookmarkRuns, "Duplicate bookmark name")
                    bookmarkNames[key] = name
                    bookmarkRuns[name] = mutableListOf()
                    val destination = try {
                        PdfDestination(name, name.takeUnless { it.startsWith("_") })
                    } catch (_: IllegalArgumentException) {
                        reject("Invalid bookmark destination name")
                    }
                    pendingDestinations += destination
                    check(pendingDestinations.size <= 32, "Excessive adjacent bookmarks")
                    emptyList()
                }
                "bookmarkEnd" -> {
                    finishBookmark(node)
                    emptyList()
                }
                "hyperlink" -> {
                    source.current = node
                    check(node.attributes.keys.all { it.namespaceURI == rel && it.localPart == "id" ||
                        it.namespaceURI == word && it.localPart in setOf("anchor", "history", "tgtFrame") }, "Unsupported hyperlink attribute")
                    val frame = node.value("tgtFrame")
                    node.value("history")?.let { check(it in setOf("0", "1", "true", "false", "on", "off"), "Invalid hyperlink history") }
                    children(node, setOf("r", "fldSimple"))
                    val id = node.attribute(rel, "id")
                    val anchor = node.value("anchor")
                    val linkRuns = node.elements()
                    val savedPlainRuns = id == null && anchor == null && topLevelBody && !fields &&
                        node.attributes.isEmpty() && linkRuns.isNotEmpty() && linkRuns.all { run ->
                            run.name == QName(word, "r") &&
                                run.elements().all { it.name == QName(word, "rPr") || it.name == QName(word, "t") } &&
                                run.elements().any { it.name == QName(word, "t") }
                        }
                    check(id != null || anchor != null || savedPlainRuns, "Hyperlinks require a target")
                    val internalTarget = if (id == null && anchor != null) {
                        val requested = PdfLink.Internal(anchor)
                        bookmarkTarget(requested.destination)?.let { PdfLink.Internal(it) }
                    } else null
                    val link = if (id == null) internalTarget else {
                        val address = partRelations[id] ?: reject("Missing hyperlink relationship")
                        externalHyperlink(address, anchor)
                    }
                    val unresolvedBookmark = anchor.takeIf { id == null && internalTarget == null }
                    if (frame != null) {
                        check(frame in setOf("_blank", "_self") && link is PdfLink.External &&
                            link.uri.substringBefore(':').lowercase(java.util.Locale.ROOT) in setOf("http", "https"),
                            "Unsupported hyperlink target frame")
                    }
                    if (savedPlainRuns) {
                        linkRuns.flatMap { readRun(it) }
                    } else if (linkRuns.isEmpty()) {
                        check(topLevelBody && !fields && link is PdfLink.External &&
                            node.attributes.keys.singleOrNull() == QName(rel, "id") &&
                            node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }, "Empty hyperlink")
                        emptyList()
                    } else {
                        val linkIdentity = "source-link${linkCounter++}"
                        linkRuns.flatMap { readRun(it, link, linkIdentity, unresolvedBookmark) }
                    }
                }
                else -> readRun(node)
            }.also { converted ->
                for (key in openBookmarks) bookmarkNames[key]?.let { bookmarkRuns.getValue(it).addAll(converted) }
            } }
            // Word assigns a target at the end of a break-only paragraph to the preceding page.
            val leadingBreak = parsedRuns.firstOrNull() as? PdfPageBreak
            val afterBreak = parsedRuns.drop(1)
            val runs = if (leadingBreak != null && pendingDestinations.isNotEmpty() && afterBreak.all { inline ->
                    inline is PdfTextRun && inline.text.all { it == ' ' } && inline.navigation == null &&
                        !inline.style.underline && !inline.style.strikethrough && inline.style.background == null
                }) {
                val destinations = leadingBreak.destinations + pendingDestinations
                check(destinations.size <= 32, "Excessive adjacent bookmarks")
                pendingDestinations.clear()
                listOf(leadingBreak.withDestinations(destinations)) + afterBreak
            } else parsedRuns
            val markedPageBreak = runs.filterIsInstance<PdfPageBreak>().firstOrNull { it.destinations.isNotEmpty() }
            val emptyPageBoundary = runs.singleOrNull() is PdfPageBreak && markedPageBreak == null && listEntry == null &&
                contents == null && !geometry.mirror && lineDrawings.isEmpty() &&
                geometry.background == null && geometry.borders == null
            val keepWithNext = geometry.keepWithNext && !emptyPageBoundary
            val keepLines = geometry.keepLines && !emptyPageBoundary
            if (firstPageBreak != null && (markedPageBreak != null || keepWithNext || keepLines)) {
                source.current = requireNotNull(firstPageBreak)
                val ordinaryNoteCall = topLevelBody && markedPageBreak == null && (keepWithNext || keepLines)
                check(runs.firstOrNull() is PdfPageBreak &&
                    (markedPageBreak == null || markedPageBreak === runs.first() &&
                        markedPageBreak.destinations.none { it.name == "_GoBack" }) &&
                    (runs.size > 1 || !keepWithNext && !keepLines) &&
                    runs.drop(1).all { it is PdfTextRun || it is PdfTab || it is PdfLineBreak || ordinaryNoteCall && it is PdfNoteCall } &&
                    (listEntry == null || markedPageBreak == null && (keepWithNext || keepLines)) &&
                    contents == null && !geometry.mirror && lineDrawings.isEmpty(),
                    if (markedPageBreak != null) "Bookmark destinations require an ordinary leading page break"
                    else "Inline page breaks with paragraph keep rules are not qualified")
            }
            if (pendingDestinations.isNotEmpty()) {
                check(pendingDestinations.none { it.name == "_GoBack" }, "Bookmark requires following visible paragraph text")
                check(!fields && currentNoteKind == null && geometry.direction == null &&
                    runs.all { it is PdfTextRun || it is PdfTab || it is PdfLineBreak },
                    "Paragraph-end bookmarks require ordinary body text")
            }
            // A plain tab-only spacer contributes the paragraph mark's height without advancing a visible line.
            val alignedTabSpacer = !fields && geometry.alignment in setOf(PdfAlignment.RIGHT, PdfAlignment.CENTER) &&
                geometry.direction == null && geometry.tabStops.none { it.leader != PdfTabLeader.NONE } && contents == null && listEntry == null &&
                lineDrawings.isEmpty() && runs.isNotEmpty() && runs.all { inline ->
                    inline is PdfTab && inline.navigation == null &&
                        !inline.style.underline && !inline.style.strikethrough && inline.style.background == null
                }
            val directBandMark = direct?.one("rPr")
            val bandMarkCharacterStyle = directBandMark?.one("rStyle")?.value("val")?.let(styles::get)
            val bandMarkScriptFont = directBandMark?.one("rFonts")?.value("cs")
                ?: bandMarkCharacterStyle?.one("rPr")?.one("rFonts")?.value("cs")
            val rtlBandMetrics = fields && !tableCell && hasHebrew && geometry.direction == PdfTextDirection.RIGHT_TO_LEFT &&
                currentNoteKind == null && listEntry == null && geometry.automatic?.multiple == 1f && geometry.minimum == null &&
                !bandMarkScriptFont.isNullOrBlank() && geometry.background == null && geometry.borders == null &&
                contents == null && lineDrawings.isEmpty() && geometry.tabStops.all { it.leader == PdfTabLeader.NONE }
            val emptyRtlBand = rtlBandMetrics && markFace?.rtl == true && runs.all { run ->
                    run is PdfTab && run.navigation == null && run.style.background == null && run.style.runBorder == null &&
                        !run.style.underline && !run.style.strikethrough
                }
            val emptyRtlMark = hasHebrew && currentNoteKind == null && listEntry == null &&
                geometry.direction == PdfTextDirection.RIGHT_TO_LEFT && geometry.automatic != null && geometry.minimum == null &&
                (topLevelBody && !fields && runs.isEmpty() || emptyRtlBand)
            val lineMarkFace = markFace ?: base.takeIf { emptyRtlMark && it.hebrewFace.size != null }
            val markStyle = lineMarkFace?.takeIf { measureMark && (geometry.automatic != null || geometry.minimum != null ||
                runs.isEmpty() || alignedTabSpacer) }?.let { face ->
                val script = face.hebrewFace
                // Word uses the complex-script size on empty RTL lines and selects the script face only for an RTL mark.
                val metricFace = when {
                    emptyRtlMark && script.size != null && face.rtl == true && script.family != null -> face.copy(family = script.family,
                        highAnsiFamily = script.family, size = script.size, bold = script.bold, italic = script.italic,
                        languageTag = face.hebrewLanguageTag ?: face.languageTag)
                    emptyRtlMark && script.size != null -> face.copy(size = script.size)
                    else -> face
                }
                val style = textStyle(metricFace)
                val family = metricFace.family
                val markFonts = direct?.one("rPr")?.one("rFonts")
                val emptyChineseMark = runs.isEmpty() && topLevelBody && !fields && currentNoteKind == null && listEntry == null &&
                    geometry.direction == null && geometry.textAlignment == null && geometry.line == null && geometry.minimum == null &&
                    geometry.automatic?.multiple == 1f && style.baselineShift == 0f && !face.italic && style.size in 8f..14f &&
                    family != null && (face.eastAsianFamily ?: family) == family && markFonts != null &&
                    markFonts.value("eastAsia") in setOf(null, family) &&
                    markFonts.value("ascii") == family && markFonts.value("hAnsi") == family
                when {
                    emptyChineseMark && family == "SimSun" -> simSunAutomaticLineStyle(style)
                    emptyChineseMark && WordEastAsianFontSelection.isQualifiedOfficeChineseFace(family) ->
                        style.withAdditionalLineLeading(WordEastAsianFontSelection.officeChineseLeading(family, style.size))
                    else -> style
                }
            }
            val firstText = runs.firstOrNull() as? PdfTextRun
            // Ordinary modern text measures the printed runs, including inside table cells.
            val usesModernPrintedMetrics = modernTableAlignment && !complexText && !fields && currentNoteKind == null &&
                geometry.direction == null && (geometry.automatic != null || geometry.minimum != null) && listEntry == null &&
                (topLevelBody || bodyCell) && markStyle?.additionalLineLeading == 0f && markStyle.baselineShift == 0f &&
                runs.all { it is PdfTextRun && it.navigation == null && it.style.baselineShift == 0f && it.style.runBorder == null } &&
                runs.any { it is PdfTextRun && it.text.isNotBlank() }
            // These Office Chinese fonts use the printed line even when Word saves a differently sized paragraph mark.
            val usesOfficeChinesePrintedMetrics = officeChineseFontSelection && topLevelBody && !fields &&
                currentNoteKind == null && listEntry == null && geometry.direction == null && geometry.minimum == null &&
                geometry.automatic?.multiple in setOf(1f, 1.15f) && markStyle?.baselineShift == 0f &&
                runs.all { it is PdfTextRun && preservesEastAsianDestinations(it.navigation) &&
                    it.style.baselineShift == 0f && it.style.runBorder == null &&
                    it.text.codePoints().allMatch { point -> point in 0x20..0x7e || WordEastAsianFontSelection.usesEastAsianSlot(point) } }
            // A same-size paragraph mark also leaves ordinary single-face legacy body text alone.
            val usesSameSizePrintedMetrics = topLevelBody && !complexText && !fields && !bodyCell && currentNoteKind == null &&
                geometry.direction == null && geometry.automatic != null && geometry.minimum == null && firstText != null &&
                markStyle?.size == firstText.style.size && markStyle.additionalLineLeading == 0f && markStyle.baselineShift == 0f &&
                runs.all { it is PdfTextRun && it.style.fontId == firstText.style.fontId && it.style.size == firstText.style.size &&
                    it.style.baselineShift == 0f && it.style.additionalLineLeading == 0f } && runs.any { it is PdfTextRun && it.text.isNotBlank() }
            val ordinaryHebrewMetrics = topLevelBody && !fields && currentNoteKind == null &&
                geometry.automatic != null && geometry.minimum == null && directHebrewText &&
                markStyle?.additionalLineLeading == 0f && markStyle.baselineShift == 0f &&
                runs.all { it is PdfTextRun && it.navigation == null && it.semantics == null &&
                    it.style.baselineShift == 0f && it.style.runBorder == null }
            val directMark = direct?.one("rPr")
            val markFonts = directMark?.one("rFonts")
            val hebrewListMark = markFace?.hebrewFace?.takeIf { face ->
                ordinaryHebrewMetrics && numberFormat in setOf("decimal", "hebrew1") &&
                    !markFonts?.value("cs").isNullOrBlank() && directMark.one("szCs") != null &&
                    face.family != null && face.size != null
            }
            // Ordinary Hebrew lists use the printed line and the marker, rather than a Latin paragraph mark on every line.
            val usesHebrewPrintedMetrics = ordinaryHebrewMetrics &&
                (listEntry == null && markFace?.rtl == true || hebrewListMark != null)
            val printedBandStyle = if (rtlBandMetrics && directHebrewText) {
                val bandText = runs.dropWhile { run ->
                    run is PdfTab && run.navigation == null && run.style.background == null && run.style.runBorder == null &&
                        !run.style.underline && !run.style.strikethrough
                }
                (bandText.firstOrNull() as? PdfTextRun)?.style?.takeIf { style ->
                    style.baselineShift == 0f && style.additionalLineLeading == 0f &&
                        bandText.all { run -> run is PdfTextRun && run.navigation == null && run.semantics == null &&
                            run.style.fontId == style.fontId && run.style.size == style.size && run.style.baselineShift == 0f &&
                            run.style.additionalLineLeading == 0f && run.style.runBorder == null }
                }
            } else null
            val minimumMarkStyle = printedBandStyle ?: markStyle.takeUnless {
                usesModernPrintedMetrics || usesOfficeChinesePrintedMetrics || usesSameSizePrintedMetrics || usesHebrewPrintedMetrics
            }
            val printedRuns = if (runs.isEmpty() || alignedTabSpacer) {
                val blankStyle = markStyle ?: textStyle(base)
                // A formatting mark on an empty centered RTL paragraph supplies line metrics without painting a space.
                val unprintedMark = runs.isEmpty() && geometry.direction == PdfTextDirection.RIGHT_TO_LEFT &&
                    geometry.alignment == PdfAlignment.CENTER && geometry.left == 0f && geometry.right == 0f && geometry.first == 0f
                val style = if (unprintedMark) blankStyle.copy(underline = false).withStrikethrough(false)
                    .withBackground(null).withRunBorder(null) else blankStyle
                listOf(PdfTextRun(" ", style))
            } else runs
            val footerPictureCell = fields && tableCell && activePart.matches(Regex("word/footer[1-9][0-9]?\\.xml")) &&
                geometry.direction == null && geometry.line == null && geometry.automatic?.multiple == 1f &&
                geometry.minimum == null && lineDrawings.isEmpty() && contents == null && listEntry == null
            val trailingFooterSpace = (printedRuns.lastOrNull() as? PdfTextRun)?.takeIf {
                it.text == " " && it.navigation == null && !it.style.underline && !it.style.strikethrough &&
                    it.style.background == null && it.style.baselineShift == 0f
            }
            val footerPictureCount = when {
                !footerPictureCell -> 0
                geometry.alignment == PdfAlignment.LEFT && printedRuns.size == 2 && printedRuns.first() is PdfImageRun &&
                    trailingFooterSpace?.let { it.semantics == null && it.style.runBorder == null } == true -> 1
                geometry.alignment == PdfAlignment.RIGHT && printedRuns.size in 2..3 &&
                    printedRuns.take(2).all { it is PdfImageRun } && (printedRuns.size == 2 ||
                        trailingFooterSpace != null && markStyle != null && markStyle.baselineShift == 0f &&
                        trailingFooterSpace.style.fontId == markStyle.fontId &&
                        trailingFooterSpace.style.additionalLineLeading == markStyle.additionalLineLeading) -> 2
                else -> 0
            }
            val afterLeadingSpace = if (fields && !tableCell && printedRuns.lastOrNull() is PdfImageRun) printedRuns.dropWhile { inline ->
                inline is PdfTextRun && inline.text.all { it == ' ' } && inline.navigation == null && inline.semantics == null &&
                    !inline.style.underline && !inline.style.strikethrough && inline.style.background == null &&
                    inline.style.runBorder == null && inline.style.baselineShift == 0f
            } else emptyList()
            val pageBandTabbedPicture = fields && !tableCell && geometry.alignment == PdfAlignment.LEFT &&
                geometry.direction == null && geometry.line == null && geometry.minimum == null &&
                geometry.automatic?.multiple in setOf(1f, 1.15f, 1.5f) && geometry.left == 0f && geometry.right == 0f && geometry.first == 0f &&
                lineDrawings.isEmpty() && contents == null && listEntry == null && afterLeadingSpace.size in 2..9 &&
                afterLeadingSpace.last() is PdfImageRun && afterLeadingSpace.dropLast(1).all {
                    it is PdfTab && it.navigation == null && !it.style.underline && !it.style.strikethrough && it.style.background == null &&
                        it.style.runBorder == null && it.style.baselineShift == 0f
                } && geometry.tabStops.all { it.alignment != PdfTabAlignment.DECIMAL && it.leader == PdfTabLeader.NONE }
            val content = if (footerPictureCount > 0) printedRuns.take(footerPictureCount) else printedRuns
            if (omittedJapaneseKerning) {
                source.current = paragraph
                val joined = content.joinToString("") { inline -> (inline as? PdfTextRun)?.text ?: "\n" }
                val punctuationRuns = content.filterIsInstance<PdfTextRun>().filter { WordEastAsianFontSelection.usesPairPunctuation(it.text) }
                val sameSideSupported = punctuationRuns.all { run ->
                    run.style.eastAsianPunctuationKerning && run.navigation == null && run.style.characterSpacing == 0f &&
                        run.style.runBorder == null && run.style.baselineShift == 0f && run.style.background == null &&
                        !run.style.underline && !run.style.strikethrough
                } && punctuationRuns.map { it.style.fontId to it.style.size }.distinct().size <= 1
                check(!WordEastAsianFontSelection.requiresContextualPunctuationKerning(joined, sameSideSupported),
                    "Kerning of adjacent Japanese punctuation requires a qualified layout")
            }
            check(!fields || content.none { it is PdfHorizontalRuleRun } ||
                content.size == 2 && content.first() is PdfHorizontalRuleRun && content.last() is PdfPageNumber &&
                geometry.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.RIGHT) && geometry.direction == null &&
                geometry.line == null && geometry.minimum == null && geometry.automatic?.multiple in setOf(1f, 1.15f, 1.5f) &&
                geometry.left == 0f && geometry.right == 0f && geometry.first == 0f &&
                geometry.borders == null && geometry.background == null && lineDrawings.isEmpty() && listEntry == null && contents == null,
                "An inline footer rule requires a plain paragraph with a page number")
            // A trailing unpainted space has no horizontal advance here, but its font can set a taller line.
            val pictureLineStyle = if (footerPictureCount > 0) listOfNotNull(markStyle, trailingFooterSpace?.style)
                .maxByOrNull { it.size } ?: textStyle(base) else null
            val pictureWithTerminalBreak = allowPictureWithTerminalBreak && content.size == 2 &&
                content.first() is PdfImageRun && content.last() is PdfLineBreak
            val plainBodyPicture = allowPageBreak && !fields && !bodyCell && currentNoteKind == null &&
                listEntry == null && contents == null && lineDrawings.isEmpty() &&
                geometry.direction == null && geometry.minimum == null &&
                content.size > 1 && content.count { it is PdfImageRun } == 1
            val leadingPicture = content.firstOrNull() as? PdfImageRun
            val ordinaryPictureSpacing = geometry.alignment == PdfAlignment.LEFT && geometry.automatic?.multiple == 1f
            val leadingPictureWithNaturalText = leadingPicture != null &&
                geometry.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY)
            val centeredTrailingPicture = content.lastOrNull() is PdfImageRun && geometry.alignment == PdfAlignment.CENTER
            val edgePictureWithNaturalText = (leadingPictureWithNaturalText || centeredTrailingPicture) &&
                geometry.automatic?.multiple in setOf(1f, 1.5f)
            val ordinaryInlinePictureWithText = plainBodyPicture && (ordinaryPictureSpacing || edgePictureWithNaturalText) &&
                content.all { it is PdfImageRun || it is PdfTextRun && it.navigation == null }
            val clippedBodyPictureWithText = topLevelBody && !fields && !bodyCell && currentNoteKind == null &&
                listEntry == null && contents == null && lineDrawings.isEmpty() && leadingPicture != null &&
                (geometry.line != null || geometry.automatic != null && geometry.minimum == null && leadingPicture.baselineShift != 0f) &&
                geometry.direction == null && geometry.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) &&
                content.drop(1).all { inline ->
                    inline is PdfTextRun && inline.navigation == null ||
                        inline is PdfTab && inline.navigation == null && !inline.style.underline &&
                        !inline.style.strikethrough && inline.style.background == null && inline.style.runBorder == null
                } && geometry.tabStops.all { it.alignment == PdfTabAlignment.LEFT && it.leader == PdfTabLeader.NONE }
            val tabbedPicture = content.lastOrNull() as? PdfImageRun
            val tabbedWidth = tabbedPicture?.let { it.image.width + it.padding.left + it.padding.right }
            val savedDefaultTabs = parsed["word/settings.xml"]?.one("defaultTabStop") != null
            val fitsTabbedPicture = plainBodyPicture && geometry.alignment == PdfAlignment.LEFT && savedDefaultTabs && tabbedWidth != null &&
                geometry.automatic?.multiple in setOf(1f, 1.15f) && geometry.tabStops.isEmpty() &&
                geometry.left == 0f && geometry.right == 0f && geometry.first == 0f &&
                tabbedPicture.image.height >= 24f && content.size <= 17 &&
                (content.size - 1) * defaultTabInterval + tabbedWidth <= page.width - page.margins.left - page.margins.right + .001f &&
                content.dropLast(1).all {
                    it is PdfTab && it.navigation == null && !it.style.underline && !it.style.strikethrough && it.style.background == null
                }
            check(content.none { it is PdfImageRun } || content.size == 1 || pictureWithTerminalBreak ||
                ordinaryInlinePictureWithText || clippedBodyPictureWithText || fitsTabbedPicture || footerPictureCount > 0 || pageBandTabbedPicture,
                "Mixed image/text paragraphs are outside the proof profile")
            val label = listEntry?.let { entry ->
                check(content.all { it is PdfTextRun || it is PdfReferenceField || it is PdfSequenceField || it is PdfLineBreak ||
                    it is PdfPageBreak || it is PdfTab || it is PdfNoteCall }, "This inline list content is outside the qualified profile")
                val markerProperties = entry.level.one("rPr")
                val markLatinFamily = markFonts?.value("ascii")
                val alphabeticOrDecimalMarker = numberFormat in setOf("decimal", "lowerRoman", "upperRoman", "lowerLetter", "upperLetter")
                val markerFonts = markerProperties?.one("rFonts")
                val markerFontIsImplicit = markerFonts?.attributes.orEmpty().keys.all { it.namespaceURI == word && it.localPart == "hint" }
                val markerUsesSymbol = markerFonts?.value("ascii").equals("Symbol", ignoreCase = true) &&
                    markerFonts?.value("hAnsi").equals("Symbol", ignoreCase = true) &&
                    markerFonts?.value("asciiTheme") == null && markerFonts?.value("hAnsiTheme") == null
                // Word uses the paragraph mark's Symbol face and size when the level leaves them implicit.
                val symbolFromParagraphMark = numberFormat == "bullet" && entry.value.text == "\uF0B7" &&
                    markLatinFamily.equals("Symbol", ignoreCase = true) && (markerFontIsImplicit || markerUsesSymbol)
                val markerUsesMarkFont = topLevelBody && geometry.direction == null &&
                    (alphabeticOrDecimalMarker || symbolFromParagraphMark) && directMark != null &&
                    directMark.one("sz") != null && markFonts != null && !markLatinFamily.isNullOrBlank() &&
                    markLatinFamily == markFonts.value("hAnsi") &&
                    markFonts.value("asciiTheme") == null && markFonts.value("hAnsiTheme") == null &&
                    directMark.elements().all { it.name.namespaceURI == word && it.name.localPart in
                        setOf("rFonts", "b", "bCs", "i", "iCs", "sz", "szCs", "lang", "noProof", "highlight") }
                // Word resolves marker typography from the paragraph mark, then applies explicit list-level formatting.
                val markerUsesHebrewMark = hebrewListMark != null && markerFontIsImplicit &&
                    markerProperties?.one("sz") == null && markerProperties?.one("szCs") == null
                val markerBase = if (markerUsesMarkFont || markerUsesHebrewMark) markFace ?: base else base
                val markerFace = resolveRun(markerProperties, markerBase.copy(highlight = markerBaseHighlight))
                val printableMarker = if (markerUsesHebrewMark) {
                    val script = markerFace.hebrewFace
                    markerFace.copy(family = script.family, highAnsiFamily = script.family, size = script.size,
                        bold = script.bold, italic = script.italic, languageTag = markerFace.hebrewLanguageTag ?: markerFace.languageTag)
                } else markerFace
                val markerSegments = if (mixedFonts(printableMarker)) WordLatinFontSelection.segments(entry.value.text, context, ::reject, ::fontRunsBound) else emptyList()
                check(markerSegments.size <= 1, "Mixed font selection within one list label is not qualified")
                val selected = if (markerSegments.singleOrNull()?.highAnsi == true) printableMarker.copy(family = printableMarker.highAnsiFamily) else printableMarker
                check(!(markerFace.capitals || markerFace.smallCaps) || entry.value.text.none(Char::isLowerCase), "Capitalized list markers are not qualified")
                check(markerFace.highlight == null || entry.suffix != PdfListSuffix.SPACE || entry.alignment == PdfAlignment.LEFT,
                    "A highlighted space suffix with centered or right-aligned numbering is not qualified")
                val stops = geometry.tabStops
                val roundedIndentStops = stops.size == 2 && stops.all {
                    it.alignment == PdfTabAlignment.LEFT && it.leader == PdfTabLeader.NONE
                } && kotlin.math.abs(stops.first().position - geometry.left + .05f) < .001f &&
                    kotlin.math.abs(stops.last().position - geometry.left - .05f) < .001f
                val modernCourierBullet = modernTableAlignment && entry.value.text == "o" &&
                    selected.family.equals("Courier New", true) && selected.highAnsiFamily.equals("Courier New", true) &&
                    !selected.bold && !selected.italic
                val modernMingBullet = modernTableAlignment && traditionalMingFontSelection && entry.value.text == "\uF06C" &&
                    selected.family.equals("Wingdings", true) && selected.highAnsiFamily.equals("Wingdings", true) &&
                    !selected.bold && !selected.italic
                val savedBodyBulletIndent = (wordCompatibilityMode == null || modernCourierBullet || modernMingBullet) && topLevelBody && !bodyCell && !fields &&
                    entry.suffix == PdfListSuffix.TAB && entry.alignment == PdfAlignment.LEFT &&
                    entry.level.one("numFmt")?.value("val") == "bullet" && geometry.direction == null &&
                    geometry.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) &&
                    geometry.left > 0f && geometry.first < 0f && geometry.listTab == null && levelIndent != null &&
                    (levelLeft?.div(20f) == geometry.left || modernMingBullet && explicitWingdingsBodyBullet &&
                        directLeft?.div(20f) == geometry.left) &&
                    levelIndent.value("hanging")?.toIntOrNull()?.div(20f) == -geometry.first &&
                    (stops.isEmpty() || roundedIndentStops) && content.all { it is PdfTextRun }
                // In compatibility mode 14, Word uses the paragraph's direct hanging indent
                // for this Symbol list when no numbering tab is defined.
                val directChineseBulletIndent = wordCompatibilityMode == "14" && topLevelBody && !fields &&
                    qualifiedEastAsianFontSelection && numberFormat == "bullet" && entry.value.text == "\uF0B7" &&
                    entry.value.level == 0 && selected.family.equals("Symbol", true) && geometry.direction == null &&
                    geometry.alignment == PdfAlignment.JUSTIFY && geometry.overflowPunctuation == false &&
                    entry.suffix == PdfListSuffix.TAB && entry.alignment == PdfAlignment.LEFT &&
                    geometry.left > 0f && geometry.first < 0f && geometry.listTab == null && stops.isEmpty() &&
                    directLeft?.div(20f) == geometry.left &&
                    directIndent.value("hanging")?.toIntOrNull()?.div(20f) == -geometry.first
                // In compatibility mode 15 Word ignores this legacy switch. In older modes it
                // uses the explicit numbering stop or the default grid when the switch is on.
                // Modern Word also uses the saved hanging indent for the default Courier o marker.
                val ignoreIndentTab = formatting.ignoreNumberingIndentTab && !modernTableAlignment &&
                    !savedBodyBulletIndent && !directChineseBulletIndent
                val rtlDirectHanging = modernTableAlignment && topLevelBody && !bodyCell && !fields &&
                    geometry.direction == PdfTextDirection.RIGHT_TO_LEFT && numberFormat == "decimal" &&
                    entry.suffix == PdfListSuffix.TAB && entry.alignment == PdfAlignment.LEFT &&
                    geometry.listTab == null && geometry.left > 0f && geometry.first < 0f &&
                    directLeft?.div(20f) == geometry.left &&
                    directIndent.value("hanging")?.toIntOrNull()?.div(20f) == -geometry.first &&
                    content.all { it is PdfTextRun && it.navigation == null }
                val rtlSavedTextIndent = rtlDirectHanging && stops.isEmpty()
                val implicitIndentTab = entry.value.text.isEmpty() || savedBodyBulletIndent || directChineseBulletIndent ||
                    rtlSavedTextIndent ||
                    explicitOrdinalHanging && geometry.direction == null && geometry.first < 0f ||
                    bodyCell && modernTableAlignment && defaultTabInterval == 36f &&
                    entry.suffix == PdfListSuffix.TAB &&
                    geometry.direction == null && geometry.left > 0f && geometry.first < 0f && geometry.tabStops.isEmpty()
                // Word uses reachable ruler stops in a hanging list whose text indent is an
                // explicit left stop before the recorded numbering tab.
                val matchingIndentTab = (explicitBodyBullet || explicitBodyDecimal) && geometry.listTab == null && stops.size == 1 &&
                    kotlin.math.abs(stops.single().position - geometry.left) <= .051f
                val qualifiedNumberedTab = geometry.listTab?.let { it > geometry.left } == true &&
                    stops.any { it.position == geometry.left }
                // Modern decimal lists use explicit ruler stops even when the first line has no hanging indent.
                val modernDecimalRuler = modernTableAlignment && explicitBodyList && numberFormat == "decimal" &&
                    geometry.listTab == null && direct.one("tabs")?.elements()?.any { it.value("val") == "left" } == true
                val hangingListRuler = geometry.left > 0f && geometry.first < 0f && (qualifiedNumberedTab || matchingIndentTab)
                val useParagraphTabStops = topLevelBody && !bodyCell && !ignoreIndentTab &&
                    entry.suffix == PdfListSuffix.TAB && entry.alignment == PdfAlignment.LEFT &&
                    (geometry.direction == null && (hangingListRuler || modernDecimalRuler || explicitOrdinalAnchor || explicitOrdinalHanging) ||
                        rtlDirectHanging && direct.one("tabs")?.elements()?.any { it.value("val") == "left" } == true) &&
                    stops.size <= PdfTabSettings.MAX_STOPS &&
                    stops.all { it.alignment == PdfTabAlignment.LEFT && it.leader == PdfTabLeader.NONE }
                val symbolBullet = entry.value.text in setOf("\uF0B7", "\uF0FF") &&
                    numberFormat == "bullet" &&
                    selected.family.equals("Symbol", ignoreCase = true) && selected.highAnsiFamily.equals("Symbol", ignoreCase = true) &&
                    geometry.direction == null && !selected.bold && !selected.italic
                val resolvedMarkerStyle = textStyle(selected)
                val markerStyle = if (symbolBullet && markerProperties?.one("sz") == null && markStyle != null)
                    resolvedMarkerStyle.copy(size = markStyle.size) else resolvedMarkerStyle
                // Word prints the Symbol .notdef outline for this saved list marker.
                val outline = if (symbolBullet && entry.value.text == "\uF0FF" && markerStyle.size >= 6.4f &&
                    markerStyle.background == null && !markerStyle.underline && !markerStyle.strikethrough &&
                    markerStyle.baselineShift == 0f && markerFace.highlight == null) {
                    val unit = markerStyle.size / 2048f
                    PdfRectangleRun(992 * unit, 1248 * unit, PdfBorder(32 * unit, markerStyle.color),
                        PdfMargins(0f, 118 * unit, 16 * unit, 119 * unit))
                } else null
                val markerPicture = entry.level.one("lvlPicBulletId")?.let { picture ->
                    source.current = picture
                    activePart = provenance[picture] ?: "word/numbering.xml"
                    val bitmap = requireNotNull(pictureBullets[picture.value("val")?.toIntOrNull()])
                    check(topLevelBody && !bodyCell && !fields && currentNoteKind == null && geometry.direction == null &&
                        geometry.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) &&
                        entry.alignment == PdfAlignment.LEFT && entry.suffix == PdfListSuffix.TAB &&
                        markerProperties?.one("sz") != null && markerStyle.size in 4.5f..18f &&
                        markerStyle.horizontalScale == 1f && markerStyle.background == null && !markerStyle.underline &&
                        !markerStyle.strikethrough && !selected.bold && !selected.italic && markerStyle.baselineShift in -2f..2f,
                        "Picture bullets require an unadorned left-to-right body list and an explicit marker size")
                    val image = wordBulletImage(bitmap, markerStyle.size) { message -> reject(message) }
                    val stop = geometry.listTab ?: geometry.left
                    check(!ignoreIndentTab && geometry.first < 0f && geometry.left + geometry.first + image.width < stop,
                        "The picture bullet must fit before its list tab")
                    image
                }
                PdfListLabel(entry.value, markerStyle, entry.alignment, entry.suffix, geometry.listTab, defaultTabInterval,
                    highlightSuffix = markerFace.highlight != null, useIndentAsImplicitTab = implicitIndentTab || markerPicture != null,
                    ignoreIndentTab = ignoreIndentTab, markerOutline = outline, useParagraphTabStops = useParagraphTabStops,
                    markerPicture = markerPicture)
            }
            val activeHyphenation = formatting.automaticHyphenation && !geometry.suppressAutoHyphens &&
                couldRequireAutomaticHyphenation(content, label, contents)
            val qualifiesGermanHyphenation = activeHyphenation && proofingOverrides != null && !fields &&
                currentNoteKind == null && (topLevelBody || bodyCell) && geometry.direction == null && label == null &&
                contents == null && lineDrawings.isEmpty() && content.all {
                    when (it) {
                        is PdfLineBreak -> true
                        is PdfTab -> geometry.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) && geometry.tabStops.isEmpty() &&
                            it.navigation == null && !it.style.underline && !it.style.strikethrough
                        is PdfTextRun -> it.navigation?.let { navigation ->
                            navigation.link == null || navigation.link is PdfLink.External &&
                                navigation.destinations.isEmpty() && it.text.none(Char::isWhitespace)
                        } != false &&
                            it.style.fontFeatures == PdfFontFeatures() &&
                            (it.style.languageTag.isModernGerman() || it.text.none(Char::isLetter))
                        else -> false
                    }
                }
            val useExplicitLineBreaksOnly = activeHyphenation && !qualifiesGermanHyphenation && geometry.direction == null && label == null &&
                contents == null && lineDrawings.isEmpty() && when {
                    currentNoteKind != null -> content.all {
                        it is PdfTextRun || it is PdfNoteLabel || it is PdfTab || it is PdfLineBreak
                    }
                    fields && activePart.matches(Regex("word/(?:header|footer)[1-9][0-9]?\\.xml")) ->
                        content.all { it is PdfTextRun || it is PdfPageField }
                    !fields && (topLevelBody || bodyCell) ->
                        content.all { it is PdfTextRun || it is PdfTab || it is PdfLineBreak }
                    else -> false
                }
            if (activeHyphenation && !useExplicitLineBreaksOnly && !qualifiesGermanHyphenation) {
                source.current = requireNotNull(automaticHyphenationSource)
                activePart = "word/settings.xml"
                reject("Active automatic hyphenation is not yet qualified")
            }
            val emptyBreakParagraph = label == null && contents == null &&
                content.all { it is PdfLineBreak || it is PdfPageBreak }
            val chineseFootnote = if (topLevelBody && geometry.alignment == PdfAlignment.JUSTIFY) {
                content.filterIsInstance<PdfNoteCall>().singleOrNull()?.takeIf { call ->
                    sourceNotes.isDecimalFootnote(call) && call.navigation == null && call.style.baselineShift > 0f
                }
            } else null
            val chineseBodyList = topLevelBody && geometry.alignment == PdfAlignment.JUSTIFY &&
                geometry.overflowPunctuation == false && geometry.left > 0f && geometry.first < 0f &&
                label != null && label.value.level == 0 && label.alignment == PdfAlignment.LEFT &&
                label.suffix == PdfListSuffix.TAB && label.markerPicture == null && label.markerOutline == null &&
                (numberFormat == "bullet" && label.value.text in setOf("\uF0B7", "•") ||
                    numberFormat == "decimal" && label.value.text.any { it in '0'..'9' } &&
                        label.value.text.removeSuffix(".").all { it in '0'..'9' })
            val ordinarySimplifiedChineseBody = defaultEastAsianSpacing?.value("eastAsia") == "STKaiti" &&
                topLevelBody && qualifiedEastAsianFontSelection && geometry.alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) &&
                geometry.direction == null && geometry.textAlignment == null && (label == null || chineseBodyList) && contents == null &&
                geometry.automatic?.multiple == 1f && content.all { run -> run is PdfTextRun &&
                    run.navigation == null && run.style.baselineShift == 0f && run.style.horizontalScale == 1f &&
                    run.style.characterSpacing == 0f && run.style.runBorder == null && run.style.fontFeatures == PdfFontFeatures() ||
                    run === chineseFootnote }
            val chineseBodyText = if (ordinarySimplifiedChineseBody) content.filterIsInstance<PdfTextRun>().joinToString("") { it.text } else ""
            val parenthesizedLatinBody = automaticTextSpacing.hasParenthesizedLatinWords(chineseBodyText)
            val chineseQuoteBody = !unqualifiedBodyQuotes && chineseBodyText.any { WordEastAsianFontSelection.isFrameQuote(it.code) } &&
                automaticTextSpacing.supportsSimplifiedChineseText(chineseBodyText, allowCurlyQuotes = true)
            val justifiedChineseBody = geometry.alignment == PdfAlignment.JUSTIFY && content.all { run ->
                run is PdfTextRun && (run.style.languageTag == "zh-CN" ||
                    chineseQuoteBody && run.text.all { WordEastAsianFontSelection.isFrameQuote(it.code) }) || run === chineseFootnote
            } && (chineseQuoteBody || automaticTextSpacing.supportsSimplifiedChineseText(chineseBodyText))
            val hangingChinesePunctuation = geometry.alignment == PdfAlignment.JUSTIFY && (parenthesizedLatinBody || justifiedChineseBody)
            if (geometry.overflowPunctuation == true && !emptyBreakParagraph && !hangingChinesePunctuation) {
                val normalText = content.all {
                    when (it) {
                        is PdfTextRun -> supportsOrdinaryPunctuation(it.text, it.style.languageTag)
                        is PdfNoteCall -> supportsOrdinaryPunctuation(sourceNotes.callLabel(it), it.style.languageTag)
                        is PdfNoteLabel -> currentNoteLabel?.let { noteLabel -> supportsOrdinaryPunctuation(noteLabel, it.style.languageTag) } == true
                        is PdfLineBreak, is PdfTab, is PdfPageBreak, is PdfImageRun, is PdfInlineVector -> true
                        else -> false
                    }
                }
                val normalLabel = label == null || supportsOrdinaryPunctuation(label.value.text, label.style.languageTag)
                if (hasEastAsianPunctuationLanguage || !normalText || contents != null ||
                    geometry.direction == PdfTextDirection.RIGHT_TO_LEFT || !normalLabel) {
                    val property = paragraphChain.mapNotNull { it.one("overflowPunct") }.last()
                    source.current = property
                    activePart = provenance[property] ?: activePart
                    reject("Active punctuation overflow is not yet qualified for this text")
                }
            }
            characterIndent?.let { indent ->
                source.current = indent
                val first = content.firstOrNull() as? PdfTextRun
                val blankGridIndent = topLevelBody && !fields && currentNoteKind == null && listEntry == null &&
                    !geometry.mirror && geometry.direction == null && geometry.background == null && geometry.borders == null &&
                    contents == null && runs.isEmpty() && lineDrawings.isEmpty() && pendingDestinations.isEmpty() &&
                    characterGrid?.value("type") == "lines" && indent.value("leftChars") == null &&
                    indent.value("hangingChars") == null && first != null && first.style.background == null &&
                    first.style.runBorder == null && !first.style.underline && !first.style.strikethrough
                if (blankGridIndent) {
                    check(indent.value("firstLineChars")?.toIntOrNull()?.let { it in 0..4_000 } == true,
                        "Character indentation is outside the qualified range")
                    return@let
                }
                val characterTracking = characterGrid?.takeIf { (justifiedMinchoGrid || leftMinchoGrid) && it.value("type") == "linesAndChars" }
                    ?.value("charSpace")?.toIntOrNull()?.div(4096f)
                check(ordinaryCharacterIndent && !fields && currentNoteKind == null && listEntry == null &&
                    !geometry.mirror && geometry.direction == null && contents == null && lineDrawings.isEmpty() &&
                    (!cellFirstLineCharacters || geometry.alignment == PdfAlignment.LEFT) &&
                    // A line-only grid supplies vertical pitch and does not change horizontal character units.
                    (characterGrid == null || characterGrid.value("type") == "lines" || characterTracking != null) &&
                    qualifiedEastAsianFontSelection && first != null &&
                    first.text.isNotEmpty() && WordEastAsianFontSelection.usesEastAsianSlot(first.text.codePointAt(0)) &&
                    first.style.horizontalScale == 1f && first.style.characterSpacing == 0f &&
                    content.all { it is PdfTextRun && it.navigation == null || justifiedChineseBody && it === chineseFootnote },
                    "Character indentation requires ordinary horizontal East Asian body text")
                val printedSize = requireNotNull(first).style.size
                fun characters(name: String, pointSize: Float): Float? {
                    val raw = indent.value(name) ?: return null
                    val count = raw.toIntOrNull()?.takeIf { it in 0..4_000 }
                        ?: reject("Character indentation is outside the qualified range")
                    return count * pointSize / 100f
                }

                // Word measures the paragraph edge with its inherited size and line offsets with the first printed size.
                val tracking = characterTracking ?: 0f
                val left = characters("leftChars", (base.size ?: 10f) + tracking)
                val firstLine = characters("firstLineChars", printedSize + tracking)
                val hanging = characters("hangingChars", printedSize + tracking)
                check(firstLine == null || hanging == null && indent.value("hanging") == null,
                    "Character first-line and hanging indentation conflict")
                geometry = if (hanging == null) geometry.copy(left = left ?: geometry.left, first = firstLine ?: geometry.first)
                    else geometry.copy(left = (left ?: 0f) + hanging, first = -hanging)
            }
            val alignment = if (geometry.direction == PdfTextDirection.RIGHT_TO_LEFT) when (geometry.alignment) {
                PdfAlignment.LEFT -> PdfAlignment.RIGHT; PdfAlignment.RIGHT -> PdfAlignment.LEFT; PdfAlignment.CENTER -> PdfAlignment.CENTER; PdfAlignment.JUSTIFY -> PdfAlignment.JUSTIFY
            } else geometry.alignment
            val rtlList = geometry.direction == PdfTextDirection.RIGHT_TO_LEFT && label != null &&
                !fields && !bodyCell && currentNoteKind == null && !geometry.mirror && contents == null
            val leadingRtlTabs = content.takeWhile { it is PdfTab }
            val rtlTabPrefix = leadingRtlTabs.isNotEmpty() &&
                leadingRtlTabs.all { it is PdfTab && it.navigation == null && !it.style.underline &&
                    !it.style.strikethrough && it.style.background == null && it.style.runBorder == null } &&
                content.drop(leadingRtlTabs.size).all { it is PdfTextRun && it.navigation == null }
            val rtlBodyIndent = geometry.direction == PdfTextDirection.RIGHT_TO_LEFT && topLevelBody && currentNoteKind == null &&
                label == null && !geometry.mirror && contents == null && geometry.background == null &&
                geometry.borders == null && lineDrawings.isEmpty() && content.all {
                    when (it) {
                        is PdfTextRun -> it.navigation?.link == null
                        is PdfLineBreak -> geometry.alignment == PdfAlignment.JUSTIFY
                        is PdfTab -> rtlTabPrefix
                        else -> false
                    }
                }
            val rtlBandIndent = geometry.direction == PdfTextDirection.RIGHT_TO_LEFT && fields && !bodyCell &&
                currentNoteKind == null && label == null && !geometry.mirror && contents == null &&
                geometry.background == null && geometry.borders == null && lineDrawings.isEmpty() && rtlTabPrefix
            check(geometry.direction != PdfTextDirection.RIGHT_TO_LEFT || rtlList || rtlBodyIndent || rtlBandIndent ||
                geometry.left == 0f && geometry.right == 0f,
                "RTL source indentation is not qualified")
            if (geometry.direction == PdfTextDirection.RIGHT_TO_LEFT && label != null)
                check(rtlList, "RTL lists require ordinary body text")
            val logicalRtlIndent = rtlList || rtlBodyIndent || rtlBandIndent
            val leftIndent = if (logicalRtlIndent) geometry.right else geometry.left
            val rightIndent = if (logicalRtlIndent) geometry.left else geometry.right
            val mirrorShift = geometry.right - geometry.left + maxOf(0f, -geometry.first)
            // Word leaves these numbered paragraphs unchanged when the hanging indent cancels the mirrored offset.
            val inertListMirror = label != null && geometry.direction == null && !fields && topLevelBody &&
                geometry.right == 0f && geometry.left >= 0f && geometry.first == -geometry.left && mirrorShift == 0f &&
                geometry.tabStops.all { it.position == label.tabStop && it.alignment == PdfTabAlignment.LEFT && it.leader == PdfTabLeader.NONE } &&
                contents == null && content.none { it is PdfTab }
            val pageOffset = if (geometry.mirror && !inertListMirror) {
                check(label == null && content.none { it is PdfTab } && contents == null && geometry.direction != PdfTextDirection.RIGHT_TO_LEFT,
                    "Mirrored lists, tab stops, contents and RTL indentation are not qualified")
                PdfParagraphPageOffset(mirrorShift,
                    if (!modernTableAlignment && formatting.flipLegacyMirrorIndents) PdfPageSide.ODD else PdfPageSide.EVEN)
            } else null
            if (geometry.direction == PdfTextDirection.RIGHT_TO_LEFT && (content.any { it is PdfTextRun && it.style.characterSpacing != 0f } ||
                    label?.style?.characterSpacing?.let { it != 0f } == true)) {
                source.current = paragraph
                reject("Character spacing in RTL paragraphs is not qualified")
            }
            if (contents != null && geometry.background != null) {
                source.current = direct?.one("shd") ?: paragraph
                reject("Paragraph backgrounds on generated contents are not qualified")
            }
            val centeredListMarker = geometry.textAlignment?.value("val") == "center" &&
                (topLevelBody || bodyCell && !mergedContinuation) && !fields && currentNoteKind == null && geometry.minimum != null &&
                geometry.line == null && geometry.direction == null && geometry.automatic == null &&
                label != null && label.value.ordinal == null && label.value.text in setOf("\uF0B7", "\u2022") &&
                label.markerOutline == null && label.markerPicture == null && label.style.baselineShift == 0f &&
                !label.style.underline && !label.style.strikethrough && label.style.background == null &&
                label.style.runBorder == null && !label.highlightSuffix
            val explicitMingBaseline = traditionalMingMinimumHeight && geometry.textAlignment?.value("val") == "baseline" &&
                label == null && content.all { it is PdfTextRun && WordEastAsianFontSelection.isTraditionalChinese(it.style.languageTag) }
            geometry.textAlignment?.takeUnless { explicitMingBaseline }?.let { node ->
                source.current = node
                activePart = provenance[node] ?: activePart
                val rendered = content.filterIsInstance<PdfTextRun>()
                val styles = rendered.map { it.style } + listOfNotNull(markStyle)
                check(geometry.line == null && geometry.direction == null && (label == null || centeredListMarker) &&
                    contents == null && lineDrawings.isEmpty() && (geometry.automatic?.multiple ?: 1f) in 1f..1.5f &&
                    rendered.size == content.size && rendered.all { automaticTextSpacing.supportsUniformAlignment(it.text) } &&
                    styles.all { it.baselineShift == 0f } && styles.map { it.fontId to it.size }.distinct().size <= 1,
                    "Explicit paragraph text alignment requires uniform unshifted text in natural-height lines")
            }
            val cellFace = markFace ?: base
            val gothicGridFace = WordEastAsianFontSelection.isGothic(cellFace.eastAsianFamily ?: cellFace.family)
            val shortGothicGridLabel = gothicCellGridMultiple && gothicGridFace && label == null && content.isNotEmpty() &&
                content.all { run -> run is PdfTextRun && run.navigation == null && run.style.runBorder == null &&
                    run.style.baselineShift == 0f && run.style.horizontalScale == 1f && run.style.background == null &&
                    run.text.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == ':' || it == ' ' }
                } && content.filterIsInstance<PdfTextRun>().sumOf { it.text.length } in 1..16 &&
                paragraph.elements().filter { it.name == QName(word, "r") }.all { run ->
                    val savedFonts = run.one("rPr")?.one("rFonts")
                    WordEastAsianFontSelection.isGothic(savedFonts?.value("ascii") ?: base.family) &&
                        WordEastAsianFontSelection.isGothic(savedFonts?.value("hAnsi") ?: base.highAnsiFamily ?: base.family)
                }
            val traditionalGothicGridLabel = gothicGridParagraph && gothicCellGridMultiple && gothicGridFace &&
                cellFace.eastAsianLanguageTag == "zh-TW" && content.filterIsInstance<PdfTextRun>().let { runs ->
                    runs.isNotEmpty() && runs.size == content.size && runs.all { run ->
                        run.style.languageTag == "zh-TW" && run.text.codePoints().allMatch {
                            it == 0x3000 || Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN
                        }
                    }
                }
            val gridPitch = lineGrid?.takeIf { geometry.line == null && geometry.snapToGrid }?.let { grid ->
                source.current = paragraph
                activePart = provenance[paragraph] ?: activePart
                val multiple = geometry.automatic?.multiple ?: 1f
                val ordinaryGothicCell = gothicCellGridMultiple && label == null &&
                    (content.isEmpty() || shortGothicGridLabel || gothicGridFace &&
                        (cellFace.eastAsianLanguageTag == "ja-JP" || traditionalGothicGridLabel) &&
                        content.all { run -> run is PdfTextRun && run.navigation == null &&
                            run.style.runBorder == null && run.style.baselineShift == 0f && run.style.horizontalScale == 1f &&
                            run.style.background == null && WordEastAsianFontSelection.supportsJapaneseFrameText(run.text)
                        })
                val standaloneGridPicture = topLevelBody && grid.value("type") == "lines" && label == null && multiple == 1f &&
                    (content.singleOrNull() as? PdfImageRun)?.let {
                        it.baselineShift == 0f && it.padding.top == 0f && it.padding.bottom == 0f
                    } == true
                check((multiple == 1f || multiple == 1.5f && ordinaryGothicCell) && geometry.direction == null && contents == null &&
                    lineDrawings.isEmpty() && (standaloneGridPicture || content.all {
                        it is PdfTextRun || it is PdfLineBreak || it is PdfTab ||
                            it is PdfPageBreak && topLevelBody && grid.value("type") == "lines" && !it.advancesColumn &&
                                (!formatting.splitPageBreakAndParagraphMark || wordCompatibilityMode == "15")
                    }), "Document line grid requires ordinary single-spaced body text")
                twips(grid.value("linePitch"))
            }
            val eastAsianNumericFrame = inlineEastAsianFrame && qualifiedEastAsianFontSelection &&
                alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) &&
                geometry.direction == null && geometry.textAlignment == null && geometry.minimum == null &&
                geometry.automatic?.multiple in setOf(1f, 1.15f) &&
                content.all { run -> run is PdfTextRun &&
                    run.text.all { it in '0'..'9' || WordEastAsianFontSelection.usesEastAsianSlot(it.code) ||
                        qualifiedFrameQuotes && WordEastAsianFontSelection.isFrameQuote(it.code) } &&
                    run.navigation == null && run.style.characterSpacing == 0f && run.style.runBorder == null &&
                    run.style.baselineShift == 0f && run.style.fontFeatures == PdfFontFeatures() } &&
                content.filterIsInstance<PdfTextRun>().any { run -> run.text.any { it in '0'..'9' } } &&
                content.filterIsInstance<PdfTextRun>().map { it.style.size }.distinct().size == 1
            val chineseNoteText = ordinaryChineseFootnote && qualifiedEastAsianFontSelection &&
                content.firstOrNull() is PdfNoteLabel && content.drop(1).withIndex().all { (index, run) ->
                    run is PdfTextRun && run.style.size == 9f || index == 0 && run is PdfTab && run.navigation == null
                }
            check(!ordinaryChineseFootnote || !qualifiedEastAsianFontSelection || chineseNoteText,
                "Chinese footnote text requires a decimal label followed by ordinary text or an initial tab")
            val chineseNoteCharacters = if (chineseNoteText)
                content.filterIsInstance<PdfTextRun>().joinToString("") { it.text }.trimStart(' ') else ""
            check(!chineseNoteText || automaticTextSpacing.supportsMixedChineseFootnote(chineseNoteCharacters),
                "Automatic spacing in a Chinese footnote requires ordinary Han or Latin text and numbers")
            val gothicGridDigits = ordinaryEastAsianCell && gothicGridParagraph && alignment == PdfAlignment.JUSTIFY &&
                content.all { run -> run is PdfTextRun && run.text.codePoints().allMatch {
                    it in 0x30..0x39 || WordEastAsianFontSelection.usesJapaneseFrameSlot(it)
                } } && content.filterIsInstance<PdfTextRun>().let { runs ->
                    runs.any { run -> run.text.any { it in '0'..'9' || it in '\uFF10'..'\uFF19' || it == '\uFF1A' } } &&
                        runs.map { it.style.fontId to it.style.size }.distinct().size == 1
                }
            fun matchesLeftMinchoGridBar(run: PdfTextRun): Boolean =
                leftMinchoGrid && run.style.languageTag == "ja-JP" && run.style.eastAsianDashAndEllipsis && run.text == "\u2015"

            fun matchesJapaneseGridLatin(run: PdfTextRun): Boolean = !run.style.fontFeatures.standardLigatures &&
                ((justifiedMinchoGrid || leftMinchoGrid) && run.text.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' } ||
                    gothicGridDigits && run.text.all { it in '0'..'9' } || shortGothicGridLabel)

            val disabledSpacingNeedsOneLine = if (defaultEastAsianSpacing != null && !eastAsianNumericFrame &&
                !parenthesizedLatinBody && !chineseNoteText) {
                val runs = content.filterIsInstance<PdfTextRun>()
                val hasEastAsianText = runs.any { it.text.codePoints().anyMatch(WordEastAsianFontSelection::usesEastAsianSlot) }
                val hasLatinText = runs.any { run -> run.text.codePoints().anyMatch { point ->
                    !WordEastAsianFontSelection.usesEastAsianSlot(point) &&
                        (Character.UnicodeScript.of(point) == Character.UnicodeScript.LATIN || point in 0x30..0x39)
                } }
                val defaultEastAsianFamily = defaultEastAsianSpacing.value("eastAsia")
                val traditionalChineseSlots = modernTableAlignment && defaultEastAsianFamily == "SimSun" &&
                    runs.any { it.style.languageTag == "zh-TW" }
                val ordinarySpacedFontSlots = (defaultEastAsianFamily == "STKaiti" || traditionalChineseSlots) &&
                    qualifiedEastAsianFontSelection && topLevelBody && alignment == PdfAlignment.LEFT && runs.size == content.size &&
                    (geometry.automatic?.multiple == 1f || extendedSimSunLineSpacing && geometry.automatic?.multiple == 1.15f)
                val spacedFontSlots = ordinarySpacedFontSlots && runs.filter { it.text.isNotEmpty() }.zipWithNext().all { (left, right) ->
                        val before = left.text.last()
                        val after = right.text.first()
                        before.isWhitespace() || after.isWhitespace() ||
                            WordEastAsianFontSelection.usesEastAsianSlot(before.code) == WordEastAsianFontSelection.usesEastAsianSlot(after.code)
                    }
                val needsSpacingDecision = hasEastAsianText && hasLatinText && !spacedFontSlots && !gothicGridDigits
                val japaneseMixedGrid = (justifiedMinchoGrid || leftMinchoGrid) && content.size == runs.size && runs.all { run ->
                    matchesJapaneseGridLatin(run) || matchesLeftMinchoGridBar(run) || (run.style.languageTag == "ja-JP" || leftMinchoGrid &&
                        isMinchoGridLocale(run.style.languageTag)) && WordEastAsianFontSelection.supportsJapaneseFrameText(run.text)
                }
                val disabled = (ordinarySpacedFontSlots || japaneseMixedGrid) && automaticTextSpacing.explicitlyDisabled(paragraphChain)
                if (needsSpacingDecision && !disabled) {
                    source.current = paragraph
                    activePart = provenance[paragraph] ?: activePart
                    reject("Automatic spacing between East Asian and Latin text is not qualified for this paragraph")
                }
                val wrapsJapaneseMinchoGrid = leftMinchoGrid && runs.all {
                    it.style.languageTag == "ja-JP" || matchesJapaneseGridLatin(it)
                }
                needsSpacingDecision && disabled && !wrapsJapaneseMinchoGrid
            } else false
            val wrappingOfficeChinese = officeChineseFontSelection && alignment in setOf(PdfAlignment.LEFT, PdfAlignment.CENTER) &&
                (geometry.automatic?.multiple ?: 1f) in setOf(1f, 1.15f)
            val justifiedEastAsianFrame = inlineEastAsianFrame && alignment == PdfAlignment.JUSTIFY &&
                qualifiedEastAsianFontSelection
            check(!justifiedEastAsianFrame || content.all { run -> run is PdfTextRun &&
                run.text.all { WordEastAsianFontSelection.usesEastAsianSlot(it.code) ||
                    qualifiedFrameQuotes && WordEastAsianFontSelection.isFrameQuote(it.code) ||
                    eastAsianNumericFrame && it in '0'..'9' } &&
                run.style.characterSpacing == 0f && run.style.runBorder == null },
                "Justified Chinese frame text requires unshaped text without Latin spacing")
            val chineseCellClosingPunctuation = "、。，：）…"
            val chineseCellOpeningPunctuation = "（"
            val centeredSimSunCell = alignment == PdfAlignment.CENTER && qualifiedSimSunCell && !officeChineseFontSelection &&
                (geometry.automatic?.multiple ?: 1f) == 1f
            val ordinaryChineseCell = ordinaryEastAsianCell &&
                (alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) || centeredSimSunCell) &&
                qualifiedEastAsianFontSelection && content.all { run ->
                    run is PdfTextRun && run.style.characterSpacing == 0f && run.style.runBorder == null &&
                        run.style.baselineShift == 0f && run.style.horizontalScale == 1f && run.navigation == null &&
                        (run.text.length in 1..2 && run.text.all { it == '…' } ||
                        run.text.all { point -> point in " ." || point in '0'..'9' ||
                            run.style.languageTag == "zh-CN" &&
                                (Character.UnicodeScript.of(point.code) == Character.UnicodeScript.HAN ||
                                    point in chineseCellClosingPunctuation || point in chineseCellOpeningPunctuation) })
                }
            val justifiedChineseCell = ordinaryChineseCell && alignment == PdfAlignment.JUSTIFY
            val centeredChineseCell = ordinaryChineseCell && centeredSimSunCell
            val chineseCellNumberSize = if (ordinaryChineseCell && (centeredChineseCell || content.any { run ->
                    run is PdfTextRun && run.text.any { it in "，：" }
                })) content.filterIsInstance<PdfTextRun>().map { it.style.size }.distinct().singleOrNull() else null
            val ordinaryJapaneseParagraph = ((topLevelBody || ordinaryEastAsianCell) && hasJapaneseInheritedFace ||
                (japaneseFixedFrame || japaneseHeaderText) && qualifiedEastAsianFontSelection) &&
                content.all { run -> run is PdfLineBreak || run is PdfTextRun &&
                    (run.text.all { it in ' '..'~' } || run.style.languageTag == "ja-JP" &&
                        WordEastAsianFontSelection.supportsJapaneseFrameText(run.text)) }
            val justifiedJapaneseGridHeading = (gothicGridParagraph || justifiedMinchoGrid) && alignment == PdfAlignment.JUSTIFY
            val gothicReferenceHeading = topLevelBody && geometry.line != null && gothicGridParagraph &&
                content.all { it is PdfTextRun && supportsGothicReferenceText(it.text) } &&
                content.any { it is PdfTextRun && '\u203B' in it.text } &&
                content.filterIsInstance<PdfTextRun>().map { it.style.fontId to it.style.size }.distinct().size == 1
            val alignedJapaneseGrid = modernCharacterGrid && qualifiedEastAsianFontSelection &&
                (alignment in setOf(PdfAlignment.CENTER, PdfAlignment.RIGHT) || gothicGridParagraph || justifiedMinchoGrid || leftMinchoGrid) &&
                content.all { run ->
                    run is PdfLineBreak || run is PdfTextRun && (run.text.all { it in ' '..'~' } ||
                        run.style.languageTag == "ja-JP" && WordEastAsianFontSelection.supportsJapaneseFrameText(run.text) ||
                        run.style.languageTag == "zh-TW" && run.text.codePoints().allMatch {
                            it == 0x3000 || Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN
                        } || justifiedMinchoGrid && isMinchoGridLocale(run.style.languageTag) && supportsMinchoGridHeading(run.text) ||
                        leftMinchoGrid && isMinchoGridLocale(run.style.languageTag) && WordEastAsianFontSelection.supportsJapaneseFrameText(run.text) ||
                        matchesLeftMinchoGridBar(run) || gothicGridDigits || gothicReferenceHeading)
                }
            geometry.wordWrap?.let { saved ->
                source.current = saved
                activePart = provenance[saved] ?: activePart
                // The character-level option has no effect on a Gothic cell containing Han and ideographic spaces.
                check(saved.value("val") in setOf("false", "0", "off") && ordinaryEastAsianCell && gothicGridParagraph &&
                    alignment == PdfAlignment.RIGHT &&
                    content.all { run -> run is PdfTextRun && run.text.codePoints().allMatch {
                        it == 0x3000 || Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN
                    } }, "Character-level Word wrapping requires qualified horizontal table text")
            }
            val traditionalMingBullet = label != null && numberFormat == "bullet" && label.value.level == 0 &&
                label.value.text == "\uF06C" && label.alignment == PdfAlignment.LEFT && label.suffix == PdfListSuffix.TAB &&
                label.markerOutline == null && label.markerPicture == null && !label.highlightSuffix &&
                label.style.baselineShift == 0f && label.style.background == null && !label.style.underline &&
                !label.style.strikethrough && label.style.runBorder == null && label.style.fontFeatures == PdfFontFeatures() &&
                listEntry?.level?.one("rPr")?.one("rFonts")?.value("ascii").equals("Wingdings", ignoreCase = true)
            val traditionalGridPageBreak = modernTableAlignment && topLevelBody && gridPitch != null &&
                geometry.direction == null && !fields && label == null && content.count { it is PdfPageBreak } == 1 &&
                content.all { run -> run is PdfPageBreak && !run.advancesColumn || run is PdfTextRun &&
                    WordEastAsianFontSelection.isTraditionalChinese(run.style.languageTag) && run.text.codePoints().allMatch {
                        Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN
                    }
                }
            val ordinaryTraditionalChineseText = modernTableAlignment && traditionalMingFontSelection &&
                (topLevelBody || ordinaryEastAsianCell) &&
                alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) && (label == null || traditionalMingBullet) && content.all { run ->
                    run is PdfLineBreak || traditionalGridPageBreak && run is PdfPageBreak || run is PdfTextRun &&
                        (WordEastAsianFontSelection.isTraditionalChinese(run.style.languageTag) ||
                            run.text.all { it in ' '..'~' || it == '\u00A0' ||
                                traditionalMingPunctuation && WordEastAsianFontSelection.isMingPunctuation(it.code) })
                }
            val ordinaryEastAsianWrapping = (alignment == PdfAlignment.LEFT || justifiedEastAsianFrame || justifiedChineseCell ||
                ordinaryTraditionalChineseText ||
                alignedJapaneseGrid ||
                centeredChineseCell || parenthesizedLatinBody || justifiedChineseBody ||
                ordinaryJapaneseParagraph && alignment in setOf(PdfAlignment.CENTER, PdfAlignment.JUSTIFY)) &&
                ((geometry.automatic?.multiple ?: 1f) == 1f ||
                    (extendedSimSunLineSpacing || inlineEastAsianFrame || japaneseFixedFrame || ordinaryJapaneseParagraph || alignedJapaneseGrid) &&
                        geometry.automatic?.multiple == 1.15f || gothicCellGridMultiple && (ordinaryJapaneseParagraph || traditionalGothicGridLabel))
            fun preservesChineseNoteLink(run: PdfTextRun): Boolean {
                val navigation = run.navigation ?: return false
                val link = navigation.link as? PdfLink.External ?: return false
                return chineseNoteText && navigation.destinations.isEmpty() && run.text == link.uri &&
                    automaticTextSpacing.isFootnoteWebAddress(run.text)
            }
            val eastAsian = (allowEastAsianText || inlineEastAsianFrame || japaneseFixedFrame || japaneseHeaderText || chineseNoteText) &&
                (ordinaryEastAsianWrapping || wrappingOfficeChinese) &&
                geometry.direction == null && (geometry.textAlignment == null || explicitMingBaseline) &&
                (label == null || traditionalMingBullet || chineseBodyList && (justifiedChineseBody || parenthesizedLatinBody)) &&
                contents == null && lineDrawings.isEmpty() && content.all { run ->
                    run is PdfLineBreak || traditionalGridPageBreak && run is PdfPageBreak ||
                        (justifiedChineseBody || parenthesizedLatinBody) && run === chineseFootnote ||
                        chineseNoteText && (run is PdfNoteLabel || run is PdfTab) ||
                        run is PdfTextRun && (qualifiedEastAsianFontSelection || run.style.additionalLineLeading > 0f) &&
                        (preservesEastAsianDestinations(run.navigation) || preservesChineseNoteLink(run)) &&
                        (run.style.fontFeatures.kerning == PdfKerning.NONE && !run.style.fontFeatures.standardLigatures ||
                            matchesJapaneseGridLatin(run))
                } && content.filterIsInstance<PdfTextRun>().any { run ->
                    run.text.codePoints().anyMatch { point ->
                        Character.UnicodeScript.of(point) in horizontalEastAsianScripts || alignedJapaneseGrid && point == 0x3000
                    }
                }
            val eastAsianLineBreaks = formatting.eastAsianLineBreaks?.takeIf { geometry.kinsoku != false }?.let { settings ->
                val runs = content.filterIsInstance<PdfTextRun>()
                val hasRelevantText = runs.any { run ->
                    run.style.languageTag.equals(settings.language, ignoreCase = true) ||
                        run.text.codePoints().anyMatch { point -> Character.UnicodeScript.of(point) in horizontalEastAsianScripts }
                }
                if (!hasRelevantText) null else {
                    if (!eastAsian || runs.any { run ->
                            val matching = run.style.languageTag.equals(settings.language, ignoreCase = true) &&
                                run.text.none(Char::isWhitespace)
                            val ordinaryLatin = qualifiedEastAsianFontSelection && settings.language.equals("zh-CN", ignoreCase = true) &&
                                run.text.all { it in ' '..'~' && (chineseNoteText ||
                                    it !in settings.rules.cannotStartLine && it !in settings.rules.cannotEndLine) }
                            val chineseQuote = chineseQuoteBody && run.text.all { WordEastAsianFontSelection.isFrameQuote(it.code) }
                            !matching && !ordinaryLatin && !chineseQuote
                        }) {
                        source.current = settings.source
                        throw source.failure("Custom East Asian line breaks require uniformly tagged horizontal text", "word/settings.xml")
                    }
                    settings.rules
                }
            }
            val legacyChineseFullRow = legacyEastAsianFullRow && eastAsian && alignment == PdfAlignment.LEFT &&
                content.all { run -> run is PdfTextRun && run.style.languageTag == "zh-CN" &&
                    run.text.all { point -> Character.UnicodeScript.of(point.code) == Character.UnicodeScript.HAN || point in "、。" } }
            val chineseCellSoftBreak = ordinaryEastAsianCell && eastAsian && content.any { it is PdfLineBreak } &&
                content.all { run -> run is PdfLineBreak || run is PdfTextRun && run.style.languageTag == "zh-CN" &&
                    run.text.all { point -> Character.UnicodeScript.of(point.code) == Character.UnicodeScript.HAN || point in "、。" } }
            val compressibleEastAsianPunctuation = "、。，．：；・（）［］｛｝〈〉《》「」『』【】〔〕〖〗〘〙〚〛"
            val compressJapanesePunctuation = automaticTextSpacing.japanesePunctuationCompression?.let {
                val runs = content.filterIsInstance<PdfTextRun>()
                val punctuation = runs.any { run -> run.text.any { character ->
                    character in compressibleEastAsianPunctuation || character in "？！"
                } }
                if (!punctuation) false else {
                    source.current = paragraph
                    val centeredGothicLabel = ordinaryEastAsianCell && gothicGridParagraph && alignment == PdfAlignment.CENTER &&
                        content.size == runs.size && runs.map { it.style.fontId to it.style.size }.distinct().size == 1 &&
                        runs.all { run -> run.style.languageTag == "ja-JP" && run.text.codePoints().allMatch {
                            it in setOf(0xFF08, 0xFF09, 0x3000) || Character.UnicodeScript.of(it) in
                                setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA)
                        } }
                    check(eastAsian && label == null &&
                        (alignment in setOf(PdfAlignment.LEFT, PdfAlignment.JUSTIFY) || japaneseHeaderText || centeredGothicLabel) &&
                        content.all { it is PdfTextRun || it is PdfLineBreak },
                        "Japanese punctuation compression requires an ordinary left-aligned or justified paragraph")
                    val unsupported = runs.firstNotNullOfOrNull { run -> run.text.firstOrNull { it in "？！" } }
                    check(unsupported == null, "Japanese punctuation compression is not qualified for U+${unsupported?.code?.toString(16)?.uppercase().orEmpty()}")
                    val oneLineMinchoHeading = justifiedMinchoGrid && content.size == runs.size &&
                        runs.all { isMinchoGridLocale(it.style.languageTag) && supportsMinchoGridHeading(it.text) }
                    // Word leaves these qualified single-line column labels uncompressed.
                    val oneLineGothicLabel = gothicGridDigits && runs.all { run ->
                        run.text.none { it in compressibleEastAsianPunctuation && it != '\uFF1A' }
                    }
                    val oneLineLeftMinchoGrid = leftMinchoGrid && content.size == runs.size && runs.all { run ->
                        matchesJapaneseGridLatin(run) || run.style.languageTag in setOf("zh-CN", "zh-TW") &&
                            WordEastAsianFontSelection.supportsJapaneseFrameText(run.text)
                    }
                    val uncompressedGridText = oneLineMinchoHeading || oneLineGothicLabel || gothicReferenceHeading ||
                        oneLineLeftMinchoGrid || centeredGothicLabel
                    check(runs.all { run ->
                        val printable = uncompressedGridText || matchesLeftMinchoGridBar(run) || run.text.all { it in ' '..'~' } ||
                            run.style.languageTag == "ja-JP" &&
                            WordEastAsianFontSelection.supportsJapaneseFrameText(run.text)
                        printable && run.navigation == null && run.style.characterSpacing == 0f && run.style.runBorder == null &&
                            run.style.baselineShift == 0f && run.style.background == null && !run.style.underline &&
                            !run.style.strikethrough && run.style.horizontalScale == 1f
                    }, "Japanese punctuation compression requires unadorned horizontal text")
                    !uncompressedGridText
                }
            } ?: false
            val traditionalChineseRuns = content.filterIsInstance<PdfTextRun>()
            val traditionalChinesePunctuation = automaticTextSpacing.traditionalChinesePunctuationCompression != null &&
                traditionalChineseRuns.any { run -> run.text.any { it in compressibleEastAsianPunctuation || it in "？！" } }
            val hasTraditionalTerminalMarks = traditionalChineseRuns.any { run -> run.text.any { it in "？！" } }
            val traditionalTerminalMarks = hasTraditionalTerminalMarks && eastAsian && ordinaryTraditionalChineseText &&
                label == null && traditionalChineseRuns.size == content.size && traditionalChineseRuns.all { run ->
                    run.navigation == null && run.style.runBorder == null && run.style.baselineShift == 0f &&
                        run.style.background == null && !run.style.underline && !run.style.strikethrough &&
                        run.style.characterSpacing == 0f && run.style.horizontalScale == 1f
                }
            // A uniform underlined heading that fits on one line needs no punctuation compression.
            val underlinedTraditionalHeading = traditionalChinesePunctuation && eastAsian && ordinaryTraditionalChineseText &&
                topLevelBody && alignment == PdfAlignment.JUSTIFY && label == null && traditionalChineseRuns.size == content.size &&
                traditionalChineseRuns.map { it.style }.distinct().singleOrNull()?.let { style ->
                    style.underline && !style.thickUnderline && style.underlinePattern == PdfUnderlinePattern.SOLID &&
                        style.underlineColor == null && style.size in 9f..16f &&
                        WordEastAsianFontSelection.isTraditionalChinese(style.languageTag)
                } == true && traditionalChineseRuns.all { run ->
                    run.text.codePoints().allMatch { point -> point == 0xFF1A ||
                        Character.UnicodeScript.of(point) == Character.UnicodeScript.HAN }
                }
            val shadedTraditionalLine = traditionalChinesePunctuation && eastAsian && ordinaryTraditionalChineseText &&
                topLevelBody && gridPitch != null && alignment == PdfAlignment.JUSTIFY && label == null &&
                traditionalChineseRuns.size == content.size && traditionalChineseRuns.any { it.style.background != null } &&
                traditionalChineseRuns.map { it.style.withBackground(null) }.distinct().singleOrNull()?.let { style ->
                    !style.underline && style.size in 9f..16f &&
                        WordEastAsianFontSelection.isTraditionalChinese(style.languageTag)
                } == true && traditionalChineseRuns.all { run ->
                    run.text.codePoints().allMatch { point -> point in setOf(0xFF08, 0xFF09, 0xFF0E, 0xFF1A) ||
                        Character.UnicodeScript.of(point) == Character.UnicodeScript.HAN }
                }
            val decoratedTraditionalLine = underlinedTraditionalHeading || shadedTraditionalLine
            if (traditionalChinesePunctuation) {
                source.current = paragraph
                check(eastAsian && ordinaryTraditionalChineseText && traditionalChineseRuns.all { run ->
                    (traditionalTerminalMarks || run.text.none { it in "？！" }) &&
                        (run.navigation == null || shadedTraditionalLine && preservesEastAsianDestinations(run.navigation)) &&
                        run.style.characterSpacing == 0f &&
                        run.style.runBorder == null && run.style.baselineShift == 0f &&
                        (run.style.background == null || shadedTraditionalLine) &&
                        (!run.style.underline || underlinedTraditionalHeading) && !run.style.strikethrough &&
                        run.style.horizontalScale == 1f
                }, "Traditional Chinese punctuation compression requires ordinary horizontal Ming text")
            }
            val compressTraditionalChinesePunctuation = traditionalChinesePunctuation && !decoratedTraditionalLine
            val defaultEastAsianLineBreaks = if (eastAsian && geometry.kinsoku != false && formatting.eastAsianLineBreaks == null) {
                val asianRuns = content.filterIsInstance<PdfTextRun>().filter { run ->
                    run.text.codePoints().anyMatch(WordEastAsianFontSelection::usesEastAsianSlot)
                }
                val wordLocales = setOf("ja-JP", "zh-TW")
                if (ordinaryTraditionalChineseText) {
                    val terminalMarks = if (traditionalTerminalMarks) "？！" else ""
                    PdfEastAsianLineBreakRules(cannotStartLine = "、。，．：；）］｝」』】" + terminalMarks, cannotEndLine = "（［｛「『【")
                } else if ((japaneseFixedFrame || compressJapanesePunctuation || ordinaryJapaneseParagraph || alignedJapaneseGrid) &&
                    asianRuns.isNotEmpty() && asianRuns.all {
                    it.style.languageTag == "ja-JP" && WordEastAsianFontSelection.supportsJapaneseFrameText(it.text)
                }) {
                    PdfEastAsianLineBreakRules(cannotStartLine = "、。，．：；・）］｝」』】", cannotEndLine = "（［｛「『【")
                } else if (asianRuns.any { it.style.languageTag in wordLocales }) {
                    source.current = paragraph
                    check(asianRuns.all { run -> justifiedMinchoGrid && isMinchoGridLocale(run.style.languageTag) &&
                        supportsMinchoGridHeading(run.text) || run.style.languageTag in wordLocales && run.text.codePoints().allMatch { point ->
                        !WordEastAsianFontSelection.usesEastAsianSlot(point) || point == 0xFF08 || point == 0xFF09 ||
                            alignedJapaneseGrid && point == 0x3000 ||
                            gothicReferenceHeading || gothicGridDigits && (point == 0xFF1A || point in 0xFF10..0xFF19 ||
                                Character.UnicodeScript.of(point) in setOf(Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA)) ||
                            Character.isLetter(point) && Character.UnicodeScript.of(point) == Character.UnicodeScript.HAN
                    } }, "Default Japanese and Traditional Chinese line breaks require qualified horizontal text and punctuation")
                    PdfEastAsianLineBreakRules(cannotStartLine = "）", cannotEndLine = "（")
                } else if (qualifiedFrameQuotes) PdfEastAsianLineBreakRules(cannotStartLine = "\u201D", cannotEndLine = "\u201C")
                else if (chineseQuoteBody)
                    PdfEastAsianLineBreakRules(cannotStartLine = "、。，：；）”", cannotEndLine = "（“")
                else if (parenthesizedLatinBody || justifiedChineseBody || chineseNoteText)
                    PdfEastAsianLineBreakRules(cannotStartLine = "、。，：；）", cannotEndLine = "（")
                else if (ordinaryChineseCell && content.filterIsInstance<PdfTextRun>().any { run ->
                        run.text.any { it in chineseCellClosingPunctuation || it in chineseCellOpeningPunctuation }
                    }) {
                    PdfEastAsianLineBreakRules(cannotStartLine = chineseCellClosingPunctuation, cannotEndLine = chineseCellOpeningPunctuation)
                } else if (legacyChineseFullRow || chineseCellSoftBreak || justifiedChineseCell) {
                    PdfEastAsianLineBreakRules(cannotStartLine = "、。")
                } else null
            } else null
            if (geometry.kinsoku == true && formatting.eastAsianLineBreaks == null && defaultEastAsianLineBreaks == null) {
                val preference = paragraphChain.asReversed().firstNotNullOfOrNull { it.one("kinsoku") } ?: paragraph
                source.current = preference
                activePart = provenance[preference] ?: activePart
                reject("Active East Asian prohibited line breaks are not qualified")
            }
            val usesTabs = content.any { it is PdfTab }
            // Word preserves the hanging indent as a reachable left stop after a leading inline picture.
            val hangingChineseNoteTab = chineseNoteText && content.getOrNull(1) is PdfTab && geometry.tabStops.isEmpty() &&
                geometry.left > 0f && geometry.first == -geometry.left
            val rawStops = if ((clippedBodyPictureWithText || hangingChineseNoteTab) && usesTabs && geometry.first < 0f && geometry.left > 0f &&
                geometry.tabStops.none { kotlin.math.abs(it.position - geometry.left) < .001f }) {
                (geometry.tabStops + PdfTabStop(geometry.left, PdfTabAlignment.LEFT)).sortedBy { it.position }
            } else geometry.tabStops
            val stops = if (rawStops.size > PdfTabSettings.MAX_STOPS && usesTabs && topLevelBody &&
                !uniformFonts && alignment == PdfAlignment.LEFT && geometry.direction == null && label == null) {
                val lastReachablePosition = page.width + maxOf(0f, -geometry.right)
                val firstOutside = rawStops.indexOfFirst { it.position > lastReachablePosition + .001f }
                // The first off-page stop can still be selected; the last participates in edge rounding.
                val intermediate = if (firstOutside in 0 until rawStops.lastIndex)
                    rawStops.subList(firstOutside + 1, rawStops.lastIndex) else emptyList()
                if (intermediate.isNotEmpty() && intermediate.all {
                        it.alignment == PdfTabAlignment.LEFT && it.leader == PdfTabLeader.NONE
                    }) rawStops.take(firstOutside + 1) + rawStops.last() else rawStops
            } else rawStops
            val tabs = when {
                stops.size > PdfTabSettings.MAX_STOPS -> {
                    // Tab-free text can carry unused ruler presets inherited from several styles.
                    // A generated contents level can add actual tabs later, so it still needs the stops.
                    if (usesTabs || uniformFonts) {
                        val tabSource = paragraph.one("pPr")?.one("tabs")
                            ?: styleChain.asReversed().firstNotNullOfOrNull { it.one("pPr")?.one("tabs") } ?: paragraph
                        source.current = tabSource
                        activePart = provenance[tabSource] ?: activePart
                        reject("Too many active tab stops. Found ${geometry.tabStops.size}; maximum ${PdfTabSettings.MAX_STOPS}")
                    }
                    null
                }
                usesTabs || stops.isNotEmpty() -> PdfTabSettings(stops, defaultTabInterval, decimalSeparator)
                    .withDecimalPolicy(PdfDecimalTabPolicy.FIRST_NUMBER, if (decimalSeparator == ",") "." else ",")
                else -> null
            }
            if (formatting.ansiKerningPairs && wordCompatibilityMode != "15" && !qualifiesAnsiKerning(content, label, contents)) {
                source.current = paragraph
                activePart = provenance[paragraph] ?: activePart
                reject("Legacy ANSI kerning requires Windows-1252 text in runs with active classic kerning")
            }
            val terminalPageBreak = content.lastOrNull() as? PdfPageBreak
            val splitLegacyPageMark = formatting.splitPageBreakAndParagraphMark && wordCompatibilityMode != "15" &&
                terminalPageBreak != null
            val splitTerminalMark = splitLegacyPageMark || terminalPageBreak?.advancesColumn == true
            val outputRuns = if (splitTerminalMark) {
                source.current = requireNotNull(firstPageBreak)
                val pageBreak = requireNotNull(terminalPageBreak)
                check(topLevelBody && currentNoteKind == null && !fields && !bodyCell && contents == null &&
                    listEntry == null && geometry.direction == null && !keepLines && !keepWithNext &&
                    geometry.background == null && geometry.borders == null && lineDrawings.isEmpty() &&
                    pageBreak.destinations.isEmpty(), "A page break with a following paragraph mark requires ordinary body text")
                content.dropLast(1) + pageBreak.withFollowingParagraphMark(textStyle(markFace ?: base))
            } else content
            // In legacy Word modes a split mark inherits the default single-and-a-bit spacing
            // when the document, styles and paragraph do not specify a line measurement.
            val automaticLineSpacing = if (splitLegacyPageMark && geometry.automatic != null &&
                paragraphChain.none { it.one("spacing")?.value("line") != null }) {
                PdfAutomaticLineSpacing(278f / 240f)
            } else geometry.automatic
            val legacyChineseAdvance = legacyChineseFullRow && characterGrid == null && outputRuns.all { run ->
                run is PdfTextRun && run.style.size == 11f && run.style.characterSpacing == 0f && run.style.horizontalScale == 1f
            }
            val printableRuns = when {
                legacyChineseAdvance -> outputRuns.map { run ->
                    // In legacy Word tables, 41 eleven-point glyphs take just over 451.3 points.
                    (run as PdfTextRun).copy(style = run.style.withCharacterSpacing(.01f))
                }
                underlinedTraditionalHeading -> traditionalChineseRuns.map { run ->
                    val size = run.style.size
                    // Word rounds the baseline offset and the stroke to multiples of 0.12 point.
                    val descent = kotlin.math.floor(size + 6.5f) * .12f
                    val thickness = kotlin.math.round(size * .052f / .12f) * .12f
                    run.copy(style = run.style.withUnderlineMetrics(PdfUnderlineMetrics(descent / size, thickness / size)))
                }
                shadedTraditionalLine -> traditionalChineseRuns.map { run ->
                    if (run.style.background == null) run else run.copy(style = run.style.withFontMetricBackground(true))
                }
                qualifiesGermanHyphenation || proofingOverrides == null -> outputRuns
                else -> outputRuns.map { run ->
                    if (run is PdfTextRun && run.style.automaticHyphenation != null)
                        run.copy(style = run.style.withAutomaticHyphenation(null)) else run
                }
            }
            val gridTracking = characterGrid?.takeIf { it.value("type") == "linesAndChars" }?.value("charSpace")?.toIntOrNull() ?: 0
            // A source paragraph mark becomes a synthetic space for line metrics, without a character advance to track.
            val emptyGridParagraph = runs.isEmpty() && label == null && contents == null && lineDrawings.isEmpty() &&
                printableRuns.all { run -> run is PdfTextRun && run.text.isBlank() && run.navigation == null &&
                    !run.style.underline && !run.style.strikethrough && run.style.background == null && run.style.runBorder == null }
            val finalRuns = if (gridTracking == 0 || emptyGridParagraph) printableRuns else {
                source.current = paragraph
                activePart = provenance[paragraph] ?: activePart
                check((topLevelBody || ordinaryEastAsianCell) && currentNoteKind == null && !fields && geometry.direction == null &&
                    (alignment == PdfAlignment.LEFT || modernTableAlignment && topLevelBody &&
                        (alignment in setOf(PdfAlignment.CENTER, PdfAlignment.RIGHT) || justifiedJapaneseGridHeading) ||
                        ordinaryEastAsianCell && (gothicGridParagraph || shortGothicGridLabel) &&
                            alignment in setOf(PdfAlignment.CENTER, PdfAlignment.JUSTIFY, PdfAlignment.RIGHT)) &&
                    label == null && contents == null && lineDrawings.isEmpty() &&
                    printableRuns.all { run -> run is PdfTextRun && run.navigation == null && run.style.runBorder == null &&
                        run.style.baselineShift == 0f && run.style.horizontalScale == 1f && run.style.characterSpacing == 0f &&
                        (run.style.fontFeatures == PdfFontFeatures() || matchesJapaneseGridLatin(run)) },
                    "Document character grid requires ordinary horizontal body text")
                val tracking = gridTracking / 4096f
                val textRuns = printableRuns.filterIsInstance<PdfTextRun>()
                if (!formatting.balanceCharacterGrid) textRuns.map { run ->
                    run.copy(style = run.style.withCharacterSpacing(tracking))
                } else {
                    check(textRuns.all { it.semantics == null && !it.style.underline && !it.style.strikethrough },
                        "Word character grid width balancing requires undecorated text without inline objects")
                    var remaining = 1000
                    textRuns.flatMap { run ->
                        val gridSymbols = gothicGridParagraph && run.style.languageTag == "ja-JP" && '\u30FB' in run.text ||
                            justifiedMinchoGrid && '\u25CB' in run.text || gothicReferenceHeading && '\u203B' in run.text ||
                            leftMinchoGrid && run.text.any { it in "\u25CB\u30FB" }
                        val spans = if (run.text.isEmpty()) emptyList() else
                            WordEastAsianFontSelection.segments(run.text, remaining, context, ::reject, japaneseFrame = gridSymbols,
                                hintedMinchoHorizontalBar = matchesLeftMinchoGridBar(run))
                        remaining -= maxOf(1, spans.size)
                        check(remaining >= 0, "Paragraph font-switch budget exceeded")
                        if (spans.isEmpty()) listOf(run) else spans.map { span ->
                            // Word keeps the full-width tracking and halves it for half-width glyphs.
                            run.copy(text = span.text, style = run.style.withCharacterSpacing(if (span.eastAsian) tracking else tracking / 2f))
                        }
                    }
                }
            }
            val justifiedDecimalRuler = label?.useParagraphTabStops == true && numberFormat == "decimal" &&
                onlyTwelvePointCalibri && geometry.automatic?.multiple?.let { it in .9f..1.1f } == true
            val eligibleForWordSpaceCompression = modernTableAlignment && alignment == PdfAlignment.JUSTIFY &&
                topLevelBody && !fields && currentNoteKind == null && !complexText && !activeHyphenation &&
                geometry.direction == null && gridPitch == null && (label == null || justifiedDecimalRuler) && contents == null &&
                printableRuns.all { run -> run is PdfTextRun && run.navigation == null && run.style.baselineShift == 0f &&
                    run.style.runBorder == null &&
                    !run.style.underline && !run.style.strikethrough && run.style.background == null && run.style.fontFeatures == PdfFontFeatures() }
            val expandedArialCompression = eligibleForWordSpaceCompression && onlyExpandedArial && label == null &&
                emittedTextRuns > 0 && geometry.automatic != null
            val unscaledCompression = eligibleForWordSpaceCompression && printableRuns.all { run ->
                run is PdfTextRun && run.style.horizontalScale == 1f &&
                    (run.style.characterSpacing == 0f || justifiedDecimalRuler && run.text.all { it == ' ' })
            }
            val rtlFormCompression = modernTableAlignment && rtlList && numberFormat == "decimal" &&
                alignment == PdfAlignment.JUSTIFY && gridPitch == null && !activeHyphenation &&
                printableRuns.any { it is PdfTextRun && '_' in it.text } &&
                printableRuns.all { run -> run is PdfTextRun && run.navigation == null && run.semantics == null &&
                    run.style.baselineShift == 0f && run.style.horizontalScale == 1f && run.style.characterSpacing == 0f &&
                    run.style.runBorder == null && !run.style.underline && !run.style.strikethrough && run.style.background == null &&
                    run.style.fontFeatures == PdfFontFeatures() }
            val wordSpaceCompression = when {
                rtlFormCompression -> .10f
                expandedArialCompression -> .235f
                !unscaledCompression -> 0f
                onlyRegularVerdana -> .245f
                onlyRegularTwelvePointTimes && leftIndent > 0f && geometry.first == 0f && label == null &&
                    geometry.automatic?.multiple?.let { it in 1f..1.15f } == true -> .245f
                justifiedDecimalRuler || onlyTwelvePointCalibri && geometry.automatic?.multiple == 1.5f -> .235f
                else -> 0f
            }
            val markerFonts = listEntry?.level?.one("rPr")?.one("rFonts")
            val markerUsesBodyHeight = modernTableAlignment && topLevelBody && !fields && geometry.automatic != null &&
                geometry.direction == null && base.family.equals("Arial", true) && numberFormat == "bullet" &&
                label?.value?.text == "o" && label.markerPicture == null && label.markerOutline == null &&
                markerFonts?.value("ascii").equals("Courier New", true) && markerFonts?.value("hAnsi") in setOf(null, "Courier New") &&
                label.style.baselineShift == 0f && emittedTextRuns > 0 && printableRuns.all { run ->
                    run is PdfTextRun && run.style.size == label.style.size && run.style.baselineShift == 0f && run.style.runBorder == null
                }
            val singlePicture = content.singleOrNull() as? PdfImageRun
            val automaticFactor = geometry.automatic?.multiple ?: 1f
            val nominalBodyHeight = page.height - page.margins.top - page.margins.bottom
            val inheritedFullHeightPicture = singlePicture?.let { picture ->
                val height = picture.image.height + picture.padding.top + picture.padding.bottom
                picture.clipToLine && height <= nominalBodyHeight + .001f && height * automaticFactor > nominalBodyHeight + .001f
            } == true
            val pictureSpacingUsesTextLeading = (direct?.one("spacing")?.value("line") != null &&
                (singlePicture != null || centeredTrailingPicture && ordinaryInlinePictureWithText)) || inheritedFullHeightPicture
            // The marked signature run is RTL; the paragraph still keeps its original physical alignment.
            val textDirection = if (isolatedHebrewSignature && geometry.alignment != PdfAlignment.JUSTIFY)
                PdfTextDirection.RIGHT_TO_LEFT else geometry.direction
            return PdfParagraph(finalRuns, geometry.before, geometry.after, PdfParagraphFormat(alignment, leftIndent, rightIndent,
                geometry.first, geometry.line, !formatting.additiveParagraphSpacing,
                keepWithNext, keepLines, geometry.widowControl, geometry.pageBreakBefore, geometry.outline,
                tabs, automaticLineSpacing, textDirection), label,
                semantics = PdfBlockSemantics(logicalId, when {
                    contents != null -> PdfSemanticRole.CONTENTS
                    geometry.outline != null -> PdfSemanticRole.HEADING
                    styleChain.any { it.value("styleId").equals("Caption", true) || it.one("name")?.value("val").equals("caption", true) } -> PdfSemanticRole.CAPTION
                    else -> PdfSemanticRole.PARAGRAPH
                }, geometry.outline), contents = contents, borders = geometry.borders, lines = lineDrawings)
                .withSpacing(PdfParagraphSpacing(automaticBefore, modernTableAlignment, automaticAfter))
                .withPageOffset(pageOffset)
                .withListMarkerAffectsLineHeight(!markerUsesBodyHeight)
                .withCenteredListMarker(centeredListMarker)
                .withMinimumLineHeight(geometry.minimum)
                .withUnderlineTrailingSpaces(formatting.underlineTrailingSpaces)
                .withMinimumLineStyle(if (splitTerminalMark || content.any { it is PdfLineBreak }) null else pictureLineStyle ?: minimumMarkStyle ?: if (geometry.automatic != null &&
                    (content.singleOrNull() is PdfImageRun || content.singleOrNull() is PdfInlineVector)) textStyle(base) else null)
                .withPictureSpacingStyle(base.takeIf { topLevelBody && !fields && lineGrid == null &&
                    automaticFactor > 1f && pictureSpacingUsesTextLeading }?.let(::textStyle))
                .withParagraphMarkStyle(if ((geometry.automatic != null || geometry.minimum != null) && content.any { it is PdfLineBreak })
                    markStyle ?: textStyle(base) else null)
                .withBackground(geometry.background)
                .withEndDestinations(pendingDestinations)
                .withLineGridPitch(gridPitch)
                .withSoftLineBreakJustification(alignment != PdfAlignment.JUSTIFY || formatting.justifySoftLineBreaks)
                .withJustifiedSpaceCompression(wordSpaceCompression)
                .withOverwideLeadingSpaceWrapping(modernTableAlignment && bodyCell && !fields && !complexText &&
                    (printableRuns.firstOrNull() as? PdfTextRun)?.text?.startsWith(' ') == true)
                .withEastAsianCharacterWrapping(eastAsian)
                .withEastAsianSpaceWidthBalancing(eastAsian && formatting.balanceEastAsianSpaceWidth && gridTracking == 0)
                .withEastAsianLineBreakRules(eastAsianLineBreaks ?: defaultEastAsianLineBreaks)
                .withEastAsianPunctuationCompression(compressJapanesePunctuation || compressTraditionalChinesePunctuation)
                .withCenteredEastAsianPunctuation(ordinaryTraditionalChineseText)
                .withEastAsianPunctuationCompressionFactor(if (compressJapanesePunctuation && modernTableAlignment) .5f else 1f)
                .withHangingEastAsianPunctuation(eastAsian && (hangingChinesePunctuation || chineseNoteText) &&
                    geometry.overflowPunctuation != false)
                .withHangingEastAsianTerminalMarks(traditionalTerminalMarks && geometry.overflowPunctuation != false)
                .withEastAsianNumberSpacing(if (eastAsian && gothicGridDigits) {
                    if (automaticTextSpacing.explicitlyDisabled(paragraphChain, "autoSpaceDN")) null else {
                        val gridAdvance = (content.first() as PdfTextRun).style.size + gridTracking / 4096f
                        val gap = gridAdvance / 4f
                        PdfEastAsianNumberSpacing(gap, gap)
                    }
                } else if (eastAsian && (justifiedChineseCell || eastAsianNumericFrame || chineseCellNumberSize != null)) {
                    val size = if (eastAsianNumericFrame) (content.first() as PdfTextRun).style.size else chineseCellNumberSize
                    if (size == null || automaticTextSpacing.explicitlyDisabled(paragraphChain, "autoSpaceDN")) {
                        PdfEastAsianNumberSpacing(0f, 0f)
                    } else PdfEastAsianNumberSpacing(size / 4f, size / 5f)
                } else if (chineseNoteText && !automaticTextSpacing.explicitlyDisabled(paragraphChain, "autoSpaceDN")) {
                    PdfEastAsianNumberSpacing(9f / 4f, 9f / 5f)
                } else null)
                .withEastAsianLatinSpacing(if (chineseNoteText && !automaticTextSpacing.explicitlyDisabled(paragraphChain, "autoSpaceDE")) {
                    PdfEastAsianLatinSpacing(9f / 4f, 9f / 5f)
                } else null)
                .withExplicitLineBreaksOnly(useExplicitLineBreaksOnly || disabledSpacingNeedsOneLine ||
                    justifiedJapaneseGridHeading && !gothicCellGridMultiple ||
                    traditionalMingBullet && topLevelBody || traditionalGridPageBreak || decoratedTraditionalLine)
        }

        fun readAnchoredImage(node: XmlElement, partRelations: Map<String, String>, pageBand: Boolean = false,
            isolatedHeaderPicture: Boolean = false, cellRelative: Boolean = false, singleBodyPicture: Boolean = false,
            footer: Boolean = false, trailingPicturePair: Boolean = false,
            paragraphRelativeBandCell: Boolean = false, isolatedCoverPicture: Boolean = false,
            backgroundCoverPicture: Boolean = false,
            isolatedFooterPicture: Boolean = false, firstMarginPicture: Boolean = false,
            headerPictureOrigin: Float? = null, marginPicturePair: Boolean = false, coverArtworkBackdrop: Boolean = false,
            coverTitleBackdrop: Boolean = false): PdfAnchoredImage? {
            source.current = node
            val anchor = node.elements().single()
            val bodyCell = cellRelative && !pageBand

            fun one(name: String) = anchor.elements().singleOrNull { it.name.namespaceURI == wp && it.name.localPart == name } ?: reject("Missing or duplicate image anchor property")

            val cellContentOrigin = bodyCell && one("positionV").attribute("", "relativeFrom") == "page" &&
                anchor.attribute("", "layoutInCell") in setOf("1", "true")
            val sourceOrder = WordDrawingOrder.read(anchor, allowRelocation = bodyCell) { origin, message ->
                source.current = origin
                reject(message)
            }
            val extent = one("extent")
            val declaredWidth = number(extent.attribute("", "cx")) / 12700
            val declaredHeight = number(extent.attribute("", "cy")) / 12700
            val relativeElements = anchor.elements().filter {
                it.name.namespaceURI == wp14 && it.name.localPart in setOf("sizeRelH", "sizeRelV")
            }
            check(relativeElements.map { it.name }.distinct().size == relativeElements.size, "Duplicate relative image size")
            val relativeSizes = relativeElements.mapNotNull {
                source.current = it
                WordAnchorMetadata.read(it, ::reject)
            }
            val renderedSize = if (relativeSizes.isEmpty()) null else {
                val vertical = one("positionV")
                source.current = relativeElements.first()
                check(!cellRelative && one("positionH").elements().singleOrNull()?.name?.localPart == "posOffset" &&
                    vertical.attribute("", "relativeFrom") == "page" &&
                    vertical.elements().singleOrNull()?.name?.localPart == "posOffset" &&
                    anchor.elements().count { it.name.namespaceURI == wp && it.name.localPart == "wrapNone" } == 1,
                    "Relative image sizing requires a page-fixed unwrapped picture with explicit offsets")
                check(declaredWidth > 0f && declaredHeight > 0f, "Invalid nominal relative picture extent")
                val horizontal = relativeSizes.singleOrNull { it.horizontal }
                val verticalSize = relativeSizes.singleOrNull { !it.horizontal }
                val widthLimit = horizontal?.limit(page) ?: declaredWidth.toDouble()
                val heightLimit = verticalSize?.limit(page) ?: declaredHeight.toDouble()
                // Word fits the picture in both available dimensions while keeping its stored aspect ratio.
                val scale = minOf(widthLimit / declaredWidth, heightLimit / declaredHeight)
                (declaredWidth * scale).toFloat() to (declaredHeight * scale).toFloat()
            }
            val imageWidth = renderedSize?.first ?: declaredWidth
            val footerSquare = footer && !cellRelative && renderedSize == null &&
                anchor.elements().any { it.name.namespaceURI == wp && it.name.localPart == "wrapSquare" &&
                    it.attribute("", "wrapText") == "bothSides" }
            val marginBodySquare = !pageBand && !cellRelative && (singleBodyPicture || marginPicturePair) && renderedSize == null &&
                sourceOrder.layer == PdfDrawingLayer.FOREGROUND && one("positionV").attribute("", "relativeFrom") == "margin" &&
                anchor.elements().any { it.name == QName(wp, "wrapSquare") && it.attribute("", "wrapText") == "bothSides" }
            val marginContour = firstMarginPicture && renderedSize == null &&
                sourceOrder.layer == PdfDrawingLayer.BACKGROUND && one("positionV").attribute("", "relativeFrom") == "margin" &&
                anchor.elements().any { it.name == QName(wp, "wrapTight") }
            fun pageAligned(name: String, edge: String): Boolean {
                val position = one(name)
                val alignment = position.elements().singleOrNull() ?: return false
                return position.attribute("", "relativeFrom") == "page" && alignment.name == QName(wp, "align") &&
                    alignment.children.filterIsInstance<XmlText>().joinToString("") { it.text } == edge
            }
            val bottomContour = !pageBand && !cellRelative && singleBodyPicture && renderedSize == null &&
                sourceOrder.layer == PdfDrawingLayer.BACKGROUND && anchor.elements().any { it.name == QName(wp, "wrapTight") } &&
                pageAligned("positionH", "right") && pageAligned("positionV", "bottom")

            fun offset(name: String, horizontal: Boolean): Pair<Float, PdfBoxAnchor> {
                val position = one(name)
                source.current = position
                check(position.attributes.size == 1 && position.elements().size == 1, "Unsupported anchor position")
                val relative = position.attribute("", "relativeFrom")
                val value = position.elements().single()
                check(value.name.namespaceURI == wp && value.attributes.isEmpty() && value.elements().isEmpty(), "Invalid anchor offset")
                val unwrapped = anchor.elements().any { it.name.namespaceURI == wp && it.name.localPart == "wrapNone" }
                val bandTopMargin = pageBand && !horizontal && !cellRelative && unwrapped && renderedSize == null &&
                    relative == "topMargin" && value.name.localPart == "posOffset"
                val bandPrintMargin = pageBand && !horizontal && !cellRelative && (unwrapped || footerSquare) && renderedSize == null &&
                    relative == "margin" && value.name.localPart == "posOffset"
                val bodyPrintMargin = (marginBodySquare || marginContour) && !horizontal && value.name.localPart == "posOffset"
                check(bandTopMargin || bandPrintMargin || bodyPrintMargin || relative in (if (horizontal) setOf("page", "margin", "column") else setOf("page", "paragraph")),
                    "Unsupported image reference area")
                val text = value.children.filterIsInstance<XmlText>().joinToString("") { it.text }
                if (cellRelative) {
                    val expected = when {
                        horizontal -> "column"
                        cellContentOrigin -> "page"
                        paragraphRelativeBandCell || bodyCell -> "paragraph"
                        else -> "page"
                    }
                    check(relative == expected && value.name.localPart == "posOffset",
                        "Unsupported positioning for a cell-relative picture")
                }
                val base = when {
                    bandPrintMargin || bodyPrintMargin -> page.margins.top
                    !cellRelative && horizontal && relative != "page" -> page.margins.left
                    else -> 0f
                }
                val available = if (relative == "page") page.width else page.width - page.margins.left - page.margins.right
                val amount = when (value.name.localPart) {
                    "posOffset" -> (text.toLongOrNull()?.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }
                        ?: reject("Invalid signed image offset")).toFloat() / 12700
                    "align" -> if (horizontal) {
                        when (text) { "left" -> 0f; "right" -> available - imageWidth; "center" -> (available - imageWidth) / 2; else -> reject("Unsupported image alignment") }
                    } else {
                        source.current = value
                        val bandBackdrop = text == "top" && sourceOrder.layer == PdfDrawingLayer.BACKGROUND
                        check(relative == "page" && (!pageBand || bandBackdrop) && renderedSize == null && (unwrapped || bottomContour),
                            "Vertical image alignment requires an unwrapped picture aligned to the physical page")
                        val effect = anchor.elements().singleOrNull { it.name.namespaceURI == wp && it.name.localPart == "effectExtent" }
                            ?.let { extent -> WordInlineImagePadding.read(extent) { origin, message -> source.current = origin; reject(message) } }
                        val before = effect?.top ?: 0f
                        val after = effect?.bottom ?: 0f
                        when (text) {
                            "top" -> before
                            "center" -> (page.height - declaredHeight + before - after) / 2f
                            "bottom" -> page.height - declaredHeight - after
                            else -> reject("Unsupported vertical image alignment")
                        }
                    }
                    else -> reject("Unsupported image offset")
                }
                if (bodyPrintMargin && !marginContour && amount < 0f) {
                    // A fixed picture may paint into the top margin while its square still wraps body text.
                    check(singleBodyPicture && one("positionH").attribute("", "relativeFrom") == "margin" &&
                        base + amount >= 0f && amount + declaredHeight > 0f,
                        "Margin-relative body picture requires a nonnegative offset")
                }
                return (base + amount) to if (relative == "paragraph") PdfBoxAnchor.PARAGRAPH else PdfBoxAnchor.PAGE
            }

            val savedLeft = offset("positionH", true).first
            val savedVertical = offset("positionV", false)
            val wraps = anchor.elements().filter { it.name.namespaceURI == wp && it.name.localPart.startsWith("wrap") }
            check(wraps.size == 1, "Unsupported image wrapping geometry")
            val wrap = wraps.single()
            source.current = wrap
            val tightHeaderPicture = headerPictureOrigin != null && pageBand && !cellRelative && renderedSize == null &&
                sourceOrder.layer == PdfDrawingLayer.BACKGROUND && wrap.name == QName(wp, "wrapTight") &&
                one("positionH").attribute("", "relativeFrom") == "column" &&
                listOf("positionH", "positionV").all { one(it).elements().single().name == QName(wp, "posOffset") }
            val vertical = if (tightHeaderPicture && savedVertical.second == PdfBoxAnchor.PARAGRAPH)
                (savedVertical.first + requireNotNull(headerPictureOrigin)) to PdfBoxAnchor.PAGE else savedVertical
            val topBottomHeader = isolatedHeaderPicture && wrap.name.localPart == "wrapTopAndBottom" &&
                renderedSize == null && vertical.second == PdfBoxAnchor.PARAGRAPH && sourceOrder.layer == PdfDrawingLayer.FOREGROUND
            val tightContour = wrap.name.localPart == "wrapTight"
            val throughContour = wrap.name.localPart == "wrapThrough"
            val unprintedTailContour = trailingPicturePair && tightContour && relativeSizes.isEmpty() &&
                sourceOrder.layer == PdfDrawingLayer.BACKGROUND && vertical.second == PdfBoxAnchor.PARAGRAPH &&
                vertical.first >= number(anchor.attribute("", "distT") ?: "0") / 12700 &&
                listOf("positionH", "positionV").all { one(it).elements().single().name.localPart == "posOffset" }
            val bodyContour = marginContour || bottomContour || (tightContour || throughContour) && !pageBand && singleBodyPicture &&
                vertical.second == PdfBoxAnchor.PARAGRAPH
            val marginEnvelope = if (marginContour) WordImageWrapContour.firstPictureEnvelope(wrap, declaredWidth, declaredHeight) {
                origin, message -> source.current = origin; reject(message)
            } else null
            val horizontalPosition = one("positionH")
            val leftMarginPicture = horizontalPosition.attribute("", "relativeFrom") == "margin" &&
                horizontalPosition.elements().singleOrNull()?.let { value ->
                    value.name == QName(wp, "align") && value.children.filterIsInstance<XmlText>().joinToString("") { it.text } == "left"
                } == true
            val curvedBodyContour = if (tightContour && bodyContour && !marginContour && !bottomContour &&
                leftMarginPicture && sourceOrder.layer == PdfDrawingLayer.FOREGROUND) {
                WordImageWrapContour.convexBodyPicture(wrap) { origin, message -> source.current = origin; reject(message) }
            } else null
            val savedThrough = if (throughContour && bodyContour && !marginContour && !bottomContour &&
                sourceOrder.layer == PdfDrawingLayer.FOREGROUND) {
                WordImageWrapContour.throughRectangle(wrap, declaredWidth, declaredHeight) { origin, message ->
                    source.current = origin
                    reject(message)
                }
            } else null
            val wrapInsets = marginEnvelope?.insets ?: savedThrough?.insets ?: if ((bodyContour || unprintedTailContour) && curvedBodyContour == null) WordImageWrapContour.rectangle(wrap, declaredWidth, declaredHeight) { origin, message ->
                source.current = origin; reject(message)
            } else null
            check(tightContour || throughContour || wrap.elements().isEmpty(), "Unsupported image wrapping geometry")
            val policy = when (wrap.name.localPart) {
                "wrapThrough" -> {
                    check(bodyContour, "Through wrapping requires one rectangular picture anchored to a body paragraph")
                    PdfImageWrap.BOTH
                }
                "wrapTight" -> when {
                    // Word leaves the tapered gap between a margin-aligned picture and the margin empty.
                    curvedBodyContour != null -> PdfImageWrap.RIGHT
                    bodyContour -> PdfImageWrap.BOTH
                    unprintedTailContour -> PdfImageWrap.NONE
                    else -> {
                        check((isolatedHeaderPicture || tightHeaderPicture) && vertical.second == PdfBoxAnchor.PAGE &&
                            sourceOrder.layer == PdfDrawingLayer.BACKGROUND,
                            "Tight image wrapping requires an isolated header picture or a qualified unprinted body tail")
                        val edge = WordImageWrapContour.bottom(wrap) { origin, message -> source.current = origin; reject(message) }
                        val height = number(extent.attribute("", "cy")) / 12700
                        val distance = number(anchor.attribute("", "distB") ?: "0") / 12700
                        check(vertical.first + height * edge + distance <= page.margins.top + .001f,
                            "Tight header image contour extends below the body margin")
                        if (tightHeaderPicture) check(vertical.first >= 0f && vertical.first + height <= page.margins.top + .001f,
                            "A tight picture in an empty header must remain above the body margin")
                        PdfImageWrap.NONE
                    }
                }
                "wrapNone" -> { check(wrap.attributes.isEmpty(), "Invalid image wrapping"); PdfImageWrap.NONE }
                "wrapTopAndBottom" -> { check(wrap.attributes.isEmpty(), "Invalid image wrapping"); PdfImageWrap.TOP_BOTTOM }
                "wrapSquare" -> {
                    check(hasMatchingSquareWrapDistances(wrap, anchor), "Unsupported square wrapping effect")
                    when (wrap.attribute("", "wrapText")) {
                        "left" -> PdfImageWrap.LEFT; "right" -> PdfImageWrap.RIGHT; "largest" -> PdfImageWrap.LARGEST
                        "bothSides" -> if (backgroundCoverPicture) PdfImageWrap.NONE else PdfImageWrap.BOTH
                        else -> reject("Unsupported square wrapping side")
                    }
                }
                else -> reject("Unsupported image wrapping")
            }
            val allowed = setOf("simplePos", "positionH", "positionV", "extent", "effectExtent", "docPr", "cNvGraphicFramePr", wrap.name.localPart)
            val extras = anchor.elements().filterNot { it.name.namespaceURI == wp && it.name.localPart in allowed || it.name.namespaceURI == drawing && it.name.localPart == "graphic" }
            extras.firstOrNull { it !in relativeElements }?.let {
                source.current = it
                reject("Unsupported anchored image child: ${it.name.localPart.take(64)}")
            }
            val outline = if (savedThrough != null) {
                val properties = anchor.descendants().singleOrNull { it.name == QName(picture, "spPr") }
                val strokes = properties?.elements()?.filter { it.name == QName(drawing, "ln") }.orEmpty()
                strokes.singleOrNull()?.let { line ->
                    val fill = line.elements().singleOrNull()
                    if (fill?.name != QName(drawing, "solidFill")) return@let null
                    source.current = line
                    check(line.attributes.keys.all { it == QName("w") } && line.elements().size == 1 &&
                        line.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                        fill.attributes.isEmpty() && fill.children.filterIsInstance<XmlText>().all { it.text.isBlank() },
                        "Unsupported floating picture outline")
                    val weight = line.attribute("", "w")?.let { number(it) / 12_700f } ?: .75f
                    check(weight in .1f..3f, "Unsupported floating picture outline width")
                    val ink = fill.elements().singleOrNull() ?: reject("Missing floating picture outline color")
                    source.current = ink
                    val value = ink.attribute("", "val")
                    check(ink.attributes.keys == setOf(QName("val")) && ink.elements().isEmpty() &&
                        ink.children.filterIsInstance<XmlText>().all { it.text.isBlank() }, "Unsupported floating picture outline color")
                    val color = when (ink.name) {
                        QName(drawing, "schemeClr") -> {
                            check(value == "tx1" || value == "dk1", "Unsupported floating picture outline color role")
                            themeColors.drawingColor(ink, "dk1", 100_000, 0)
                        }
                        QName(drawing, "srgbClr") -> {
                            val rgb = value?.takeIf { it.matches(Regex("[A-Fa-f0-9]{6}")) }?.toInt(16)
                                ?: reject("Invalid floating picture outline color")
                            PdfColor(rgb shr 16, rgb shr 8 and 255, rgb and 255)
                        }
                        else -> reject("Unsupported floating picture outline color")
                    }
                    requireNotNull(properties).children.remove(line)
                    PdfBorder(weight, color)
                }
            } else null
            source.current = node
            val effects = anchor.elements().filter { it.name.namespaceURI == wp && it.name.localPart == "effectExtent" }
            effects.getOrNull(1)?.let { duplicate ->
                source.current = duplicate
                reject("Duplicate anchored image effect extent")
            }
            val centeredTopBottomBody = !pageBand && !cellRelative && policy == PdfImageWrap.TOP_BOTTOM &&
                vertical.second == PdfBoxAnchor.PARAGRAPH && one("positionH").let { position ->
                    position.attribute("", "relativeFrom") == "margin" && position.elements().single().let { alignment ->
                        alignment.name == QName(wp, "align") && alignment.children.filterIsInstance<XmlText>()
                            .joinToString("") { it.text } == "center"
                    }
                }
            val (savedRight, savedBottom, alignmentShift) = effects.singleOrNull()?.let { effect ->
                val padding = WordInlineImagePadding.read(effect) { origin, message -> source.current = origin; reject(message) }
                source.current = effect
                val tinyBottom = policy == PdfImageWrap.BOTH && !pageBand &&
                    padding.left == 0f && padding.top == 0f && padding.right == 0f && padding.bottom in 0f..0.05f
                val footerBottom = footerSquare &&
                    padding.left == 0f && padding.top == 0f && padding.right == 0f && padding.bottom in 0f..0.5f
                // Word can save a sub-point bottom extent for a cell picture without changing its local wrapping.
                val cellSquareBottom = cellRelative && bodyCell && wrap.name.localPart == "wrapSquare" &&
                    policy == PdfImageWrap.BOTH && padding.left == 0f && padding.top == 0f &&
                    padding.right == 0f && padding.bottom in 0f..0.5f
                val contourRounding = (bodyContour || bodyCell) && padding.left == 0f && padding.top == 0f &&
                    padding.right in 0f..0.25f && padding.bottom in 0f..(if (bodyCell) 0.05f else 0f)
                // A plain picture can save its right/bottom contour inset a second time as an effect extent.
                val repeatedContourInset = tightContour && wrapInsets != null && padding.left == 0f && padding.top == 0f &&
                    wrapInsets.left == 0f && wrapInsets.top == 0f && padding.right in .05f..1f && padding.bottom in .05f..1f &&
                    kotlin.math.abs(padding.right - wrapInsets.right) <= .01f && kotlin.math.abs(padding.bottom - wrapInsets.bottom) <= .01f
                // Top-and-bottom wrapping ignores horizontal clearance, but Word centers the picture with its right effect.
                val passiveTopBottomRight = (topBottomHeader || centeredTopBottomBody) && padding.left == 0f && padding.top == 0f &&
                    padding.bottom == 0f && padding.right in 0f..0.5f
                val squarePictureRight = singleBodyPicture && !cellRelative && wrap.name.localPart == "wrapSquare" &&
                    policy == PdfImageWrap.BOTH && padding.left == 0f && padding.top == 0f &&
                    padding.right in 0f..1f
                val paragraphPictureBottom = squarePictureRight && vertical.second == PdfBoxAnchor.PARAGRAPH &&
                    one("positionH").attribute("", "relativeFrom") == "margin" && padding.bottom in 0f..1f
                val squarePictureEffects = squarePictureRight && (padding.bottom == 0f || paragraphPictureBottom)
                val marginPictureEffects = marginBodySquare && padding.left == 0f && padding.top == 0f &&
                    padding.right in 0f..0.5f && padding.bottom in 0f..0.5f
                val marginContourEffect = marginContour && padding.left == 0f && padding.top == 0f &&
                    padding.right == 0f && padding.bottom in 0f..1f
                val bottomContourEffect = bottomContour && padding.left == 0f && padding.top == 0f &&
                    padding.bottom == 0f && padding.right in 0f..0.5f
                if (unprintedTailContour) check(padding.left == 0f && padding.top == 0f &&
                    padding.right in 0f..0.5f && padding.bottom in 0f..0.05f,
                    "Unsupported trailing tight image effect extent")
                // Word saves the rounded right and bottom contour excess again in the outline padding.
                val outlinePadding = outline?.let { stroke ->
                    val nominal = stroke.width * 2f
                    fun isSaved(value: Float, excess: Float = 0f): Boolean = value <= nominal + .05f ||
                        excess > 0f && kotlin.math.abs(value - nominal - excess) <= .05f
                    isSaved(padding.left) && isSaved(padding.top) &&
                        isSaved(padding.right, savedThrough?.savedExtraRight ?: 0f) &&
                        isSaved(padding.bottom, savedThrough?.savedExtraBottom ?: 0f)
                } == true
                if (policy != PdfImageWrap.NONE && !outlinePadding && !tinyBottom && !footerBottom && !cellSquareBottom && !contourRounding &&
                    !repeatedContourInset &&
                    !passiveTopBottomRight && !squarePictureEffects && !marginPictureEffects && !marginContourEffect && !bottomContourEffect &&
                    padding != PdfMargins(0f, 0f, 0f, 0f)) {
                    val side = listOf("l", "t", "r", "b").first { effect.attribute("", it)?.toLongOrNull() != 0L }
                    reject("Unsupported anchored image effectExtent/@$side")
                }
                Triple(if (squarePictureEffects || marginPictureEffects) padding.right else 0f,
                    if (tinyBottom || footerBottom || marginPictureEffects || paragraphPictureBottom) padding.bottom else 0f,
                    if (bottomContourEffect) padding.right else if (centeredTopBottomBody && passiveTopBottomRight) padding.right / 2f else 0f)
            } ?: Triple(0f, 0f, 0f)
            val horizontal = savedLeft - alignmentShift
            check(!pageBand || policy == PdfImageWrap.NONE || topBottomHeader || footerSquare &&
                (vertical.second == PdfBoxAnchor.PAGE || isolatedFooterPicture && vertical.first >= 0f),
                "Page-band floating image wrapping is outside the qualified profile")
            // Square wrapping is drawn in front of the text layer even if Word saved a behind-text editing flag.
            val order = if (wrap.name.localPart == "wrapSquare" && !backgroundCoverPicture || bodyContour)
                sourceOrder.copy(layer = PdfDrawingLayer.FOREGROUND) else sourceOrder
            check(order.layer != PdfDrawingLayer.BACKGROUND || policy == PdfImageWrap.NONE, "Wrapped background pictures are not qualified")
            val properties = anchor.elements().filter { it.name.namespaceURI == wp && it.name.localPart == "docPr" }
            val docPr = properties.singleOrNull()
            val clicks = properties.flatMap { it.elements() }.filter { it.name.namespaceURI == drawing && it.name.localPart == "hlinkClick" }
            source.current = clicks.getOrNull(1) ?: clicks.firstOrNull() ?: docPr ?: anchor
            check(clicks.isEmpty() || clicks.size == 1 && docPr != null, "Duplicate picture or hyperlink properties")
            val click = clicks.singleOrNull()
            val link = click?.let {
                val id = it.attribute(rel, "id")
                check(policy == PdfImageWrap.NONE && vertical.second == PdfBoxAnchor.PAGE && it.attributes.size == 1 &&
                    it.elements().isEmpty() && it.children.filterIsInstance<XmlText>().all { text -> text.text.isBlank() } && id != null,
                    "A picture hyperlink requires a fixed unwrapped picture and one external relationship")
                PdfLink.External(partRelations[id] ?: reject("Missing picture hyperlink relationship"))
            }
            val inline = XmlElement(javax.xml.namespace.QName(wp, "inline"))
            for (item in anchor.elements().filter { it.name.namespaceURI == drawing ||
                it.name.localPart in setOf("extent", "effectExtent", "docPr", "cNvGraphicFramePr") }) {
                val visible = if (click != null && item === docPr) XmlElement(item.name, item.attributes, item.namespaces).also {
                    it.children.addAll(item.children.filterNot { child -> child === click })
                } else item
                inline.children += visible
            }
            val container = XmlElement(node.name).also { it.children += inline }
            val fitStoredPicture = !pageBand && policy == PdfImageWrap.NONE && relativeSizes.isEmpty() && link == null &&
                one("positionH").elements().singleOrNull()?.name?.localPart == "posOffset"
            val centeredBackdrop = !pageBand && !cellRelative && policy == PdfImageWrap.NONE &&
                sourceOrder.layer == PdfDrawingLayer.BACKGROUND && relativeSizes.isEmpty() && link == null &&
                vertical.second == PdfBoxAnchor.PARAGRAPH && one("positionH").attribute("", "relativeFrom") == "margin" &&
                one("positionH").elements().singleOrNull()?.let { alignment ->
                    alignment.name == QName(wp, "align") &&
                        alignment.children.filterIsInstance<XmlText>().joinToString("") { it.text } == "center"
                } == true
            val converted = image(container, partRelations, parts, themeColors, useUniformOuterExtent = cellRelative || centeredBackdrop,
                renderedSize = renderedSize, containTransform = fitStoredPicture).image
            if (cellRelative) {
                source.current = anchor
                if (bodyCell) {
                    check(policy in setOf(PdfImageWrap.NONE, PdfImageWrap.BOTH) && link == null &&
                        relativeSizes.isEmpty() && sourceOrder.layer == PdfDrawingLayer.FOREGROUND &&
                        anchor.attribute("", "layoutInCell") in setOf("1", "true") &&
                        (policy == PdfImageWrap.NONE && !cellContentOrigin || vertical.first >= 0f) &&
                        (!cellContentOrigin || wrap.name.localPart == "wrapSquare" && policy == PdfImageWrap.BOTH),
                        "Body cell pictures require fixed foreground offsets and rectangular or no wrapping")
                    val distance = PdfMargins(number(anchor.attribute("", "distT") ?: "0") / 12700,
                        number(anchor.attribute("", "distR") ?: "0") / 12700,
                        number(anchor.attribute("", "distB") ?: "0") / 12700,
                        number(anchor.attribute("", "distL") ?: "0") / 12700)
                    // Inside the cell Word measures this saved page offset from the aligned cell content.
                    return PdfAnchoredImage.inTableCell(converted, horizontal, vertical.first, order)
                        .copy(wrap = policy, distances = distance).withAnchorAtCellContentTop(cellContentOrigin)
                }
                check(pageBand && policy == PdfImageWrap.NONE && link == null && !tightContour,
                    "Only unwrapped inert cell-relative pictures are qualified in page bands")
                if (paragraphRelativeBandCell) check(horizontal == 0f && vertical.first >= 0f &&
                    sourceOrder.layer == PdfDrawingLayer.BACKGROUND && relativeSizes.isEmpty(),
                    "A paragraph-relative band cell picture requires fixed behind-text geometry")
                return PdfAnchoredImage.inTableCell(converted, horizontal, vertical.first, order)
            }
            val pageFixed = vertical.second == PdfBoxAnchor.PAGE
            val coverTop = if (pageFixed) vertical.first else page.margins.top + vertical.first
            val coverBottom = coverTop + converted.height
            val spansBodyWidth = horizontal <= page.margins.left &&
                horizontal + converted.width >= page.width - page.margins.right
            val startsAboveBody = coverTop <= page.margins.top + .05f
            val coversBody = spansBodyWidth && startsAboveBody && coverBottom >= page.height
            if (continuousTail && backgroundCoverPicture && link == null &&
                spansBodyWidth && startsAboveBody && coverBottom >= page.height - page.margins.bottom) {
                // Preserve Word's page transition even though the stacked cover paints without a flow exclusion.
                coverForcesPageBoundary = true
            }
            if (coverTitleBackdrop) {
                source.current = anchor
                check(policy == PdfImageWrap.NONE && link == null && relativeSizes.isEmpty() &&
                    horizontal in -4f..0f && coverTop in -4f..0f &&
                    horizontal + converted.width in page.width..(page.width + 4f) &&
                    coverBottom in page.height..(page.height + 4f),
                    "A cover title backdrop must completely cover the physical page")
                val visible = WordPageBandPictureClip.clip(converted, horizontal, coverTop, page)
                    ?: reject("Cover picture has no usable area inside the page")
                return PdfAnchoredImage(visible.image, visible.left, visible.top, PdfBoxAnchor.PAGE, PdfImageWrap.NONE)
                    .withDrawingOrder(order)
            }
            val clipCover = isolatedCoverPicture && policy == PdfImageWrap.BOTH && link == null &&
                one("positionH").attribute("", "relativeFrom") == "page" && horizontal >= 0f && coverTop >= 0f &&
                (horizontal + converted.width > page.width + .001f || coverBottom > page.height + .001f) &&
                (coversBody || pageFixed && !continuousTail)
            val clipCoverArtwork = coverArtworkBackdrop && policy == PdfImageWrap.NONE && link == null &&
                relativeSizes.isEmpty() && spansBodyWidth && startsAboveBody &&
                minOf(horizontal, coverTop) >= -4f && horizontal + converted.width <= page.width + 4f && coverBottom <= page.height + 4f &&
                coverBottom >= page.height - page.margins.bottom && (horizontal < 0f || coverTop < 0f ||
                    horizontal + converted.width > page.width + .001f || coverBottom > page.height + .001f)
            if (clipCover || clipCoverArtwork) {
                source.current = anchor
                val visible = WordPageBandPictureClip.clip(converted, horizontal, coverTop, page)
                    ?: reject("Cover picture has no usable area inside the page")
                // A wrap spanning the whole body cannot leave room for a following continuous section.
                if (clipCover) coverForcesPageBoundary = coversBody
                return PdfAnchoredImage(visible.image, visible.left, visible.top, PdfBoxAnchor.PAGE, PdfImageWrap.NONE)
                    .withDrawingOrder(order)
            }
            val fitsWidth = horizontal >= 0f && horizontal + converted.width <= page.width + .001f
            val fitsHeight = !pageFixed || vertical.first >= 0f && vertical.first + converted.height <= page.height + .001f
            // A shared footer can place its picture within a portrait page and below a shorter landscape page.
            val footerClearanceTop = if (footerSquare && pageFixed && fitsWidth && link == null &&
                one("positionV").attribute("", "relativeFrom") == "margin") {
                vertical.first - number(anchor.attribute("", "distT") ?: "0") / 12_700f
            } else null
            if (footerClearanceTop != null && footerClearanceTop >= page.height) return null
            val clipsAtFooterEdge = footerClearanceTop != null && footerClearanceTop >= page.height - page.margins.bottom
            val hiddenHeaderPicture = tightHeaderPicture && link == null && horizontal >= page.width && fitsHeight
            val bounds = if (fitsWidth && fitsHeight || hiddenHeaderPicture) {
                Triple(converted, horizontal, vertical.first)
            } else {
                source.current = anchor
                val bodyBackdrop = order.layer == PdfDrawingLayer.BACKGROUND && link == null &&
                    listOf("positionH", "positionV").all { axis ->
                        val position = one(axis)
                        position.attribute("", "relativeFrom") == "page" &&
                            position.elements().singleOrNull()?.name?.localPart == "posOffset"
                    }
                val canClip = backgroundCoverPicture || bottomContour || clipsAtFooterEdge ||
                    policy == PdfImageWrap.NONE && (pageBand || pageFixed && bodyBackdrop)
                if (bottomContour) check(pageFixed && fitsHeight && horizontal in -.5f..0f,
                    "A bottom picture may only clip a small saved right-alignment effect")
                check(canClip || fitsWidth, "Anchored image exceeds the physical page width")
                check(canClip || fitsHeight, "Anchored image exceeds the physical page height")
                val visible = WordPageBandPictureClip.clip(converted, horizontal, vertical.first, page, clipHeight = pageFixed)
                    ?: reject("Anchored picture has no usable area inside the page")
                Triple(visible.image, visible.left, visible.top)
            }
            val bodyInsets = if (marginContour) {
                source.current = wrap
                val insets = requireNotNull(wrapInsets)
                val topClearance = number(anchor.attribute("", "distT") ?: "0") / 12_700f
                val clippedTop = maxOf(insets.top, page.margins.top - vertical.first + topClearance)
                val rightEdge = horizontal + converted.width - insets.right + number(anchor.attribute("", "distR") ?: "0") / 12_700f
                check(vertical.first in 0f..<page.margins.top && clippedTop + insets.bottom < converted.height &&
                    horizontal + insets.left <= page.margins.left && rightEdge > page.margins.left &&
                    rightEdge < page.width - page.margins.right,
                    "A first-page margin picture requires a contour crossing into the left side of the body")
                insets.copy(top = clippedTop)
            } else if (marginBodySquare && vertical.first < page.margins.top) {
                val distance = number(anchor.attribute("", "distT") ?: "0") / 12_700f
                val bodyTop = page.margins.top - vertical.first + distance
                source.current = wrap
                check(bodyTop < converted.height, "The margin picture must extend into the body flow area")
                PdfMargins(bodyTop, 0f, 0f, 0f)
            } else if (bottomContour) {
                source.current = wrap
                val insets = requireNotNull(wrapInsets)
                val bottomMarginStart = page.height - page.margins.bottom
                val bottomClearance = number(anchor.attribute("", "distB") ?: "0") / 12_700f
                val clippedBottom = maxOf(insets.bottom, bounds.third + bounds.first.height - bottomMarginStart + bottomClearance)
                val left = (insets.left - (bounds.second - horizontal)).coerceAtLeast(0f)
                val leftClearance = number(anchor.attribute("", "distL") ?: "0") / 12_700f
                val rightClearance = number(anchor.attribute("", "distR") ?: "0") / 12_700f
                check(bounds.third + insets.top >= page.margins.top && clippedBottom + insets.top < bounds.first.height &&
                    bounds.second + left - leftClearance <= page.margins.left &&
                    bounds.second + bounds.first.width - insets.right + rightClearance >= page.width - page.margins.right,
                    "A bottom-aligned picture requires a rectangular wrap across the text width")
                insets.copy(left = left, bottom = clippedBottom)
            } else wrapInsets.takeUnless { unprintedTailContour }
            val topDistance = number(anchor.attribute("", "distT") ?: "0") / 12700
            // A saved through outline can extend past its image, up to the paragraph that owns it.
            val extraTop = savedThrough?.extraTop?.coerceAtMost((vertical.first - topDistance).coerceAtLeast(0f)) ?: 0f
            return PdfAnchoredImage(bounds.first, bounds.second, bounds.third, vertical.second, policy,
                PdfMargins(topDistance + extraTop,
                    number(anchor.attribute("", "distR") ?: "0") / 12700 + savedRight,
                    number(anchor.attribute("", "distB") ?: "0") / 12700 + savedBottom,
                    number(anchor.attribute("", "distL") ?: "0") / 12700 + (savedThrough?.extraLeft ?: 0f))).withDrawingOrder(order).withLink(link)
                .withWrapInsets(bodyInsets).withWrapContour(curvedBodyContour)
                .withWrapLimitedToEmptyHost(marginEnvelope?.rectangular == false)
                .withAnchorBeforeParagraphSpacing(centeredTopBottomBody).withOutline(outline)
        }

        fun readBandCellParagraph(paragraph: XmlElement, partRelations: Map<String, String>, cellStyles: List<XmlElement>,
                                  allowCellPictures: Boolean, paragraphRelativePicture: Boolean = false): PdfParagraph {
            val runs = if (!allowCellPictures) emptyList() else paragraph.elements().filter { run ->
                run.name.namespaceURI == word && run.name.localPart == "r" && run.elements().any { element ->
                    element.name.namespaceURI == word && element.name.localPart == "drawing" &&
                        element.elements().singleOrNull()?.let { it.name.namespaceURI == wp && it.name.localPart == "anchor" } == true
                }
            }
            if (runs.isEmpty()) return readParagraph(paragraph, partRelations, true, cellStyles, allowPageBreak = false,
                tableCell = true, allowPictureWithTerminalBreak = true)
            val drawings = runs.map { run ->
                source.current = run
                check(run.elements().size in 1..2 && run.elements().all {
                    it.name.namespaceURI == word && it.name.localPart in setOf("rPr", "drawing")
                }, "Mixed picture and text runs in page-band cells are not qualified")
                run.one("drawing") ?: reject("Missing cell picture")
            }
            val plain = XmlElement(paragraph.name, paragraph.attributes, paragraph.namespaces).also {
                it.children.addAll(paragraph.children.filterNot { child -> child in runs })
            }
            numbering.alias(paragraph, plain)
            neighbors[plain] = neighbors[paragraph] ?: (null to null)
            val text = readParagraph(plain, partRelations, true, cellStyles, allowPageBreak = false, tableCell = true)
            val blank = if (paragraphRelativePicture) text.copy(runs = text.runs.map {
                if (it is PdfTextRun && it.text == "\u00A0") it.copy(text = " ") else it
            }) else text
            check(!paragraphRelativePicture || drawings.size == 1 && unprintedBand(listOf(blank)) && text.background == null,
                "A paragraph-relative cell picture requires a single unprinted anchor")
            return text.copy(anchoredImages = drawings.map {
                requireNotNull(readAnchoredImage(it, partRelations, pageBand = true, cellRelative = true,
                    paragraphRelativeBandCell = paragraphRelativePicture))
            })
        }

        fun readBodyCellParagraph(paragraph: XmlElement, partRelations: Map<String, String>, cellStyles: List<XmlElement>,
                                  allowRectangle: Boolean, mergedContinuation: Boolean, lineGrid: XmlElement?,
                                  allowPicture: Boolean, cellContentPictureAnchors: MutableSet<XmlElement>?,
                                  allowWrappedPicture: Boolean, characterGrid: XmlElement?,
                                  allowEastAsianText: Boolean, legacyEastAsianFullRow: Boolean, frameTableCell: Boolean = false): PdfParagraph {
            val plainText = allowEastAsianText && paragraph.elements().all { node ->
                node.name == QName(word, "pPr") || characterGrid == null && node.name.namespaceURI == word &&
                    node.name.localPart in setOf("bookmarkStart", "bookmarkEnd") || node.name == QName(word, "r") && node.elements().all { child ->
                    child.name.namespaceURI == word && (child.name.localPart in setOf("rPr", "t") ||
                        characterGrid == null && (child.name.localPart == "cr" || child.name.localPart == "br" &&
                            child.value("type") in setOf(null, "textWrapping") && child.value("clear") in setOf(null, "none")))
                }
            }
            if (characterGrid != null && !plainText) {
                source.current = paragraph
                reject("Document character grid requires ordinary horizontal table cell text")
            }
            if (plainText) return readParagraph(paragraph, partRelations, false, cellStyles, allowPageBreak = false,
                tableCell = true, lineGrid = lineGrid, characterGrid = characterGrid, allowEastAsianText = true,
                legacyEastAsianFullRow = legacyEastAsianFullRow)
            if (allowPicture || cellContentPictureAnchors != null) {
                val drawings = paragraph.elements().mapNotNull { candidate ->
                    if (candidate.name != QName(word, "r")) return@mapNotNull null
                    val drawing = candidate.elements().filterNot { it.name == QName(word, "rPr") }.singleOrNull() ?: return@mapNotNull null
                    val anchor = drawing.elements().singleOrNull()
                    if (drawing.name != QName(word, "drawing") || anchor?.name != QName(wp, "anchor")) return@mapNotNull null
                    if (!allowPicture && (anchor.attribute("", "layoutInCell") !in setOf("1", "true") ||
                        anchor.elements().singleOrNull { it.name == QName(wp, "positionV") }?.attribute("", "relativeFrom") != "page" ||
                        anchor.elements().none { it.name == QName(wp, "wrapSquare") && it.attribute("", "wrapText") == "bothSides" }))
                        return@mapNotNull null
                    val arrow = WordCellArrow.matches(drawing)
                    val inactiveStyles = setOf("rFonts", "noProof", "sz", "szCs") + if (arrow) setOf("i", "lang") else emptySet()
                    if (candidate.one("rPr")?.elements()?.all { it.name.namespaceURI == word && it.name.localPart in inactiveStyles } == false)
                        return@mapNotNull null
                    if (arrow || drawing.descendants().any { it.name == QName(picture, "pic") }) candidate to drawing else null
                }
                if (drawings.isNotEmpty()) {
                    source.current = paragraph
                    check(drawings.size <= 8, "Too many floating drawings in a table paragraph")
                    val plain = XmlElement(paragraph.name, paragraph.attributes, paragraph.namespaces).also {
                        it.children.addAll(paragraph.children.filterNot { child -> drawings.any { it.first === child } })
                    }
                    numbering.alias(paragraph, plain)
                    neighbors[plain] = neighbors[paragraph] ?: (null to null)
                    val text = readParagraph(plain, partRelations, false, cellStyles, allowPageBreak = false,
                        tableCell = true, lineGrid = lineGrid)
                    val images = mutableListOf<PdfAnchoredImage>()
                    val paths = mutableListOf<PdfCellPath>()
                    for ((_, drawing) in drawings) {
                        if (WordCellArrow.matches(drawing)) {
                            paths += WordCellArrow.read(drawing, theme, themeColors) { origin, message -> source.current = origin; reject(message) }
                        } else {
                            val image = requireNotNull(readAnchoredImage(drawing, partRelations, cellRelative = true))
                            source.current = drawing
                            check(image.wrap == PdfImageWrap.NONE || (allowWrappedPicture || image.anchorAtCellContentTop) && drawings.size == 1,
                                "Wrapped cell pictures require a single anchor in the first paragraph of the leading cell")
                            if (cellContentPictureAnchors != null) {
                                check(image.anchorAtCellContentTop, "Only content-top cell pictures are qualified in a floating table")
                                cellContentPictureAnchors.add(drawing.elements().single())
                            }
                            // A square-wrapped picture in an empty leading cell paragraph uses the origin before its spacing.
                            val beforeSpacing = allowWrappedPicture && !image.anchorAtCellContentTop &&
                                image.wrap == PdfImageWrap.BOTH && unprintedBand(listOf(text))
                            images += image.withAnchorBeforeParagraphSpacing(beforeSpacing)
                        }
                    }
                    return text.copy(anchoredImages = images).withCellPaths(paths)
                }
            }
            val run = if (!allowRectangle) null else paragraph.elements().firstOrNull { it.name != javax.xml.namespace.QName(word, "pPr") }
            val drawing = run?.let(WordCellRectangle::drawingFrom)
            if (drawing == null) return readParagraph(paragraph, partRelations, false, cellStyles, allowPageBreak = false,
                tableCell = true, mergedContinuation = mergedContinuation, lineGrid = lineGrid, frameTableCell = frameTableCell)
            val shape = WordCellRectangle.read(drawing, theme, themeColors) { origin, message -> source.current = origin; reject(message) }
            val plain = XmlElement(paragraph.name, paragraph.attributes, paragraph.namespaces).also {
                it.children.addAll(paragraph.children.filterNot { child -> child === run })
            }
            numbering.alias(paragraph, plain)
            neighbors[plain] = neighbors[paragraph] ?: (null to null)
            return readParagraph(plain, partRelations, false, cellStyles, allowPageBreak = false, tableCell = true,
                lineGrid = lineGrid).withCellRectangle(shape)
        }

        fun blankFlowToPageBreak(table: XmlElement): Boolean {
            val following = body.elements().dropWhile { it !== table }.drop(1)
            for (paragraph in following) {
                context.checkActive()
                if (paragraph.name.namespaceURI != word || paragraph.name.localPart != "p") return false
                val content = paragraph.elements().filterNot { it.name.namespaceURI == word && it.name.localPart == "pPr" }
                if (content.any { it.name.namespaceURI != word || it.name.localPart != "r" }) return false
                val visible = content.flatMap { run ->
                    run.elements().filterNot { it.name.namespaceURI == word && it.name.localPart == "rPr" }
                }.toList()
                if (visible.isNotEmpty()) return visible.singleOrNull()?.let { it.name.namespaceURI == word &&
                    it.name.localPart == "br" && it.value("type") in setOf("page", "column") } == true
            }
            return false
        }

        fun cellFrameRun(paragraph: XmlElement): Pair<XmlElement, XmlElement>? =
            paragraph.elements().mapNotNull { run ->
                if (run.name != QName(word, "r")) return@mapNotNull null
                val frame = run.elements().filterNot { it.name == QName(word, "rPr") }.singleOrNull()
                    ?.takeIf { it.name == QName(word, "drawing") } ?: return@mapNotNull null
                val anchor = frame.elements().singleOrNull()?.takeIf { it.name == QName(wp, "anchor") }
                    ?: return@mapNotNull null
                val graphics = anchor.elements().singleOrNull { it.name == QName(drawing, "graphic") }
                val data = graphics?.elements()?.singleOrNull { it.name == QName(drawing, "graphicData") }
                val wps = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
                if (data?.attribute("", "uri") != wps) return@mapNotNull null
                val shape = data.elements().singleOrNull { it.name == QName(wps, "wsp") } ?: return@mapNotNull null
                if (shape.elements().none { it.name == QName(wps, "txbx") }) return@mapNotNull null
                val properties = run.elements().filter { it.name == QName(word, "rPr") }
                if (properties.size > 1 || properties.singleOrNull()?.elements()?.all {
                    it.name.namespaceURI == word && it.name.localPart in setOf("rFonts", "noProof", "sz", "szCs", "lang")
                } == false || run.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) return@mapNotNull null
                run to frame
            }.singleOrNull()

        lateinit var readCellTextFrame: (XmlElement, Map<String, String>, Boolean) -> PdfTextBox

        fun readTable(table: XmlElement, partRelations: Map<String, String>, fields: Boolean, depth: Int = 0,
            nestedCellAvailable: Float? = null, frameTable: Boolean = false): PdfTable {
            source.current = table
            check(depth <= 1, "Only one nested table level is supported")
            children(table, setOf("tblPr", "tblGrid", "tr", "bookmarkEnd"))
            if (modernTableAlignment && !fields && depth == 0 && ordinaryDefaultTable) {
                WordTableOmittedGrid.trimUnpaintedOverwideTail(table, page.width, page.width - page.margins.left - page.margins.right)
            }
            val properties = table.one("tblPr") ?: reject("Explicit table properties required")
            children(properties, setOf("tblStyle", "tblW", "tblInd", "jc", "tblLayout", "tblBorders", "tblCellMar", "tblLook",
                "tblStyleRowBandSize", "tblStyleColBandSize", "shd", "tblpPr", "tblOverlap", "bidiVisual"))
            val visualDirection = properties.one("bidiVisual")
            val reverseBandGrid = visualDirection?.let(::pageToggle) == true
            val savedPosition = properties.one("tblpPr")
            val savedOverlap = properties.one("tblOverlap")
            val nestedOffset = nestedCellAvailable?.let { available ->
                val anchor = requireNotNull(savedPosition)
                source.current = anchor
                attributes(anchor, setOf("leftFromText", "rightFromText", "vertAnchor", "horzAnchor", "tblpY"))
                children(anchor, emptySet())
                check(anchor.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                    anchor.value("leftFromText") == "180" && anchor.value("rightFromText") == "180" &&
                    anchor.value("vertAnchor") == "text" && anchor.value("horzAnchor") == "margin",
                    "A positioned nested table requires a left cell-relative anchor")
                val offset = anchor.value("tblpY")?.toIntOrNull()?.takeIf { it in 0..960 }
                    ?: reject("Unsupported positioned nested table offset")
                savedOverlap?.let { rule ->
                    source.current = rule
                    attributes(rule, setOf("val")); children(rule, emptySet())
                    check(rule.value("val") == "never" && rule.children.filterIsInstance<XmlText>().all { it.text.isBlank() },
                        "Positioned nested tables require nonoverlap")
                }
                val points = table.one("tblGrid")?.elements()?.singleOrNull()?.value("w")?.toIntOrNull()?.div(20f)
                check(points != null && available - points in -.01f..9f, "A positioned nested table must fill its cell")
                offset / 20f
            }
            val position = savedPosition.takeUnless { nestedOffset != null }
            val characterGrid = sectionGrid?.takeIf { !fields && it.value("type") == "linesAndChars" &&
                it.value("charSpace")?.toIntOrNull() != 0 }
            val overlap = savedOverlap.takeUnless { nestedOffset != null }
            if (position == null && overlap != null) {
                source.current = overlap
                reject("A table overlap rule requires a qualified position")
            }
            val centeredFloating = position?.value("tblpXSpec") == "center"
            val horizontalAnchor = position?.value("horzAnchor") ?: "text".takeIf { position?.value("tblpX") != null }
            val fixedBlankMarginTable = position != null && !fields && depth == 0 && modernTableAlignment && ranges.size == 1 &&
                bodyTableAnchors.size == 1 && horizontalAnchor == "margin" && position.value("vertAnchor") == "text" &&
                position.value("tblpX") == null && position.value("tblpXSpec") in setOf(null, "left") &&
                position.value("leftFromText") == position.value("rightFromText") &&
                position.value("leftFromText")?.toIntOrNull() in 0..180 &&
                position.value("tblpY")?.toIntOrNull() in -79..241 && overlap == null &&
                table.one("tblGrid")?.elements()?.map { it.value("w")?.toIntOrNull() ?: 0 }?.let { points ->
                    points.all { it in 1..288_000 } && points.sumOf(Int::toLong) / 20f <= page.width - page.margins.left - page.margins.right - 24f
                } == true &&
                body.elements().takeWhile { it !== table }.lastOrNull()?.let { previous ->
                    previous.name == javax.xml.namespace.QName(word, "p") && previous.elements().all { it.name == javax.xml.namespace.QName(word, "pPr") }
                } == true && blankFlowToPageBreak(table)
            val cellContentAnchors = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<XmlElement, Boolean>())
            val blankPageTable = position != null && !fields && depth == 0 && modernTableAlignment &&
                pageMarginTableAnchor(position, implicitMargin = true) && position.value("tblpXSpec") in setOf(null, "left") &&
                overlap == null && properties.one("shd") == null && properties.one("tblBorders")?.let { borders ->
                    borders.elements().map { it.name }.toSet() ==
                        setOf("top", "left", "bottom", "right", "insideH", "insideV").map { QName(word, it) }.toSet() &&
                        borders.elements().size == 6 && borders.elements().all { it.value("val") in setOf("none", "nil") }
                } == true && table.elements().filter { it.name == QName(word, "tr") }.singleOrNull()?.let { row ->
                    row.elements().filter { it.name == QName(word, "tc") }.singleOrNull()?.let { cell ->
                        val paragraph = cell.elements().filter { it.name != QName(word, "tcPr") }.singleOrNull()
                        paragraph?.name == QName(word, "p") && paragraph.elements().all { it.name == QName(word, "pPr") } &&
                            row.one("tblPrEx") == null
                    } == true
                } == true && ranges.singleOrNull { (_, blocks) -> table in blocks }?.second?.none { block ->
                    block !== table && block.descendants().any {
                        it.name.namespaceURI == word && it.name.localPart in setOf("tblpPr", "footnoteReference", "endnoteReference")
                    }
                } == true
            val pageAnchored = position?.let { pageMarginTableAnchor(it, implicitMargin = blankPageTable) } == true
            val upwardWrappingTable = position != null && !fields && depth == 0 && modernTableAlignment && ranges.size == 1 &&
                position.value("tblpY")?.toIntOrNull() in -1439..-1 &&
                position.value("vertAnchor") == "text" && horizontalAnchor == "margin" &&
                position.value("tblpX") == null && position.value("tblpXSpec") in setOf(null, "left") &&
                position.value("leftFromText") == "180" && position.value("rightFromText") == "180" &&
                (overlap == null || overlap.value("val") == "never") &&
                body.elements().takeWhile { it !== table }.lastOrNull()?.name.let { previous ->
                    previous == null || previous == javax.xml.namespace.QName(word, "p")
                }
            val edgeAlignment = position?.takeIf { !fixedBlankMarginTable && horizontalAnchor in setOf(null, "margin") && it.value("tblpX") == null }
                ?.let { anchor ->
                    when (anchor.value("tblpXSpec")) {
                        "left" -> PdfTableAlignment.LEFT
                        "right" -> PdfTableAlignment.RIGHT
                        null -> PdfTableAlignment.LEFT.takeIf {
                                pageAnchored || sequentialMarginTables || upwardWrappingTable ||
                                horizontalAnchor == null && (anchor.value("tblpY")?.toIntOrNull() ?: 0) > 1
                        }
                        else -> null
                    }
                }
            val legacyRightAnchor = edgeAlignment == PdfTableAlignment.RIGHT &&
                compatibilityModes.singleOrNull()?.value("val") == "14"
            val floatingMarginOffset = position?.let { anchor ->
                anchor.value("tblpX")?.let { saved ->
                    source.current = anchor
                    check(horizontalAnchor in setOf("margin", "text") && anchor.value("tblpXSpec") == null,
                        "A physical horizontal table offset requires a margin or single-column text anchor")
                    val offset = saved.toIntOrNull()?.takeIf { it in 0..32767 }
                        ?: reject("Invalid floating table left offset")
                    offset / 20f
                }
            }
            val floatingOffset = position?.let { anchor ->
                source.current = anchor
                attributes(anchor, setOf("leftFromText", "rightFromText", "vertAnchor", "horzAnchor", "tblpY", "tblpX", "tblpXSpec"))
                check(anchor.value("tblpXSpec") == null || edgeAlignment != null || fixedBlankMarginTable || centeredFloating && anchor.value("horzAnchor") == "margin",
                    "Unsupported horizontal floating table alignment")
                children(anchor, emptySet())
                overlap?.let { rule ->
                    attributes(rule, setOf("val"))
                    children(rule, emptySet())
                }
                source.current = anchor
                val leftClearance = anchor.value("leftFromText")?.toIntOrNull()
                val rightClearance = anchor.value("rightFromText")?.toIntOrNull()
                val symmetric = leftClearance == rightClearance && leftClearance in 0..1440
                check(symmetric && (anchor.value("vertAnchor") == "text" || pageAnchored),
                    "Only a qualified text-relative table position is supported")
                when (if (edgeAlignment != null) "margin" else horizontalAnchor) {
                    "margin", "text" -> {
                        check(pageAnchored || fixedBlankMarginTable || leftClearance == 180 && (edgeAlignment != null || horizontalAnchor == "margin" || floatingMarginOffset != null),
                            "The text-relative horizontal anchor has unsupported positioning or side clearance")
                        check(overlap == null || overlap.value("val") == "never", "Overlapping floating tables are not qualified")
                        val saved = anchor.value("tblpY")?.toIntOrNull()?.takeIf {
                            it in 0..32767 || fixedBlankMarginTable || upwardWrappingTable
                        }
                            ?: reject("Invalid text-relative table top offset")
                        // Word stores the compatibility distance one twentieth of a point above the displayed offset.
                        if (pageAnchored) saved / 20f else if (fixedBlankMarginTable || upwardWrappingTable) (saved - 1) / 20f
                        else (saved - 1).coerceAtLeast(0) / 20f
                    }
                    null -> {
                        val rule = overlap ?: reject("A full-width text-relative table needs a nonoverlap rule")
                        check(anchor.value("tblpY") == "1" && rule.value("val") == "never",
                            "Only the qualified nonoverlapping text-relative table position is supported")
                        null
                    }
                    else -> reject("Unsupported horizontal floating table reference")
                }
            }
            // Word paints table shading in inter-cell spacing; this profile admits only contiguous cells.
            properties.one("shd")?.let {
                WordThemeColors.validateTableShading(it) { origin, message -> source.current = origin; reject(message) }
            }
            val styleReference = properties.one("tblStyle")
            val tableStyleId = styleReference?.let { it.value("val") ?: reject("Missing table style") } ?: defaultTable
            val tableStyles = if (styleReference != null && tableStyleId == "TableGrid" &&
                tableStyleId !in styles && definedTableStyles.isEmpty()) {
                attributes(styleReference, setOf("val"))
                children(styleReference, emptySet())
                check(styleReference.children.filterIsInstance<XmlText>().all { it.text.isBlank() }, "Invalid table style reference")
                emptyList()
            } else tableStyleId?.let { chain(it, "table") }.orEmpty()
            val sourceRows = table.elements().filter { it.name.localPart == "tr" }
            val rowNodes = if (reverseBandGrid) {
                source.current = requireNotNull(visualDirection)
                val row = sourceRows.singleOrNull()
                val cells = row?.elements().orEmpty().filter { it.name == javax.xml.namespace.QName(word, "tc") }
                val rowProperties = row?.one("trPr")
                fun symmetricEdges(edges: XmlElement?): Boolean =
                    edges?.one("left")?.attributes == edges?.one("right")?.attributes &&
                        edges?.elements().orEmpty().none { it.name.localPart in setOf("start", "end") }
                check(fields && depth == 0 && position == null && styleReference == null && ordinaryDefaultTable &&
                    tableStyles.all { symmetricEdges(it.one("tblPr")?.one("tblCellMar")) } &&
                    properties.one("tblW")?.value("type") == "dxa" && properties.one("jc")?.value("val") == "center" &&
                    properties.one("tblBorders") == null && symmetricEdges(properties.one("tblCellMar")) &&
                    row != null && row.elements().size == cells.size + (if (rowProperties == null) 0 else 1) &&
                    rowProperties?.elements().orEmpty().all { it.name == javax.xml.namespace.QName(word, "jc") } &&
                    cells.size in 2..4 && cells.all { cell ->
                        val cellProperties = cell.one("tcPr")
                        cell.name == javax.xml.namespace.QName(word, "tc") && cellProperties?.one("tcW")?.value("type") == "dxa" &&
                            cellProperties.one("gridSpan") == null && cellProperties.one("vMerge") == null &&
                            symmetricEdges(cellProperties.one("tcMar")) && symmetricEdges(cellProperties.one("tcBorders")) &&
                            cell.elements().all { it.name.namespaceURI == word && it.name.localPart in setOf("p", "tcPr") }
                    }, "Right-to-left table order requires a centered, single-row page-band grid with symmetric cell edges")
                listOf(XmlElement(requireNotNull(row).name, row.attributes, row.namespaces).also { physical ->
                    rowProperties?.let { physical.children += it }
                    physical.children.addAll(cells.asReversed())
                })
            } else sourceRows
            val headerCount = rowNodes.takeWhile { row -> row.one("trPr")?.one("tblHeader")?.let { it.value("val") in setOf(null, "1", "true", "on") } == true }.size
            val grid = table.one("tblGrid")
            val savedWidths = if (grid != null) {
                check(grid.elements().all { it.name.namespaceURI == word && it.name.localPart == "gridCol" }, "Unsupported table grid")
                grid.elements().let { if (reverseBandGrid) it.asReversed() else it }.map { twips(it.value("w")) }
            } else {
                if (!minimalPackage || depth != 0 || fields || position != null) reject("Missing table grid")
                WordTableWidths.gridFromPhysicalRows(rowNodes) ?: reject("A missing table grid requires consistent physical cell widths")
            }
            source.current = grid ?: table
            val maximumColumns = if (depth == 0 && !fields && properties.one("tblLayout")?.value("type") == "fixed")
                PdfTable.MAX_FIXED_COLUMNS else 16
            check(savedWidths.size in 1..maximumColumns,
                "Unsupported table grid column count: ${savedWidths.size}; maximum: $maximumColumns")
            check(rowNodes.size <= PdfTable.MAX_GRID_SLOTS / savedWidths.size, "Table grid budget exceeded")
            val regions = NativeDocxTableStyles(tableStyles, properties, rowNodes.size,
                savedWidths.size, headerCount, context) { node, message -> source.current = node; reject(message) }
            val alignment = regions.property("jc")?.let { property ->
                WordTableAlignment.read(property) { origin, message -> source.current = origin; reject(message) }
            } ?: PdfTableAlignment.LEFT
            val layout = regions.property("tblLayout")?.value("type")
            check(layout in setOf(null, "fixed", "autofit"), "Unsupported table layout")
            val naturalWidths = layout == "autofit" && regions.property("tblW")?.let {
                it.value("type") == "auto" && it.value("w") == "0"
            } == true && rowNodes.flatMap { it.elements().filter { cell -> cell.name.localPart == "tc" } }.all { cell ->
                cell.one("tcPr")?.one("tcW")?.let { it.value("type") == "auto" && it.value("w") == "0" } == true
            }
            check(!naturalWidths || depth == 0, "Natural widths in nested tables are not qualified")
            val tableWidth = regions.property("tblW")
            if (reverseBandGrid) {
                source.current = requireNotNull(visualDirection)
                val declaredWidth = tableWidth?.value("w")?.toIntOrNull()?.div(20f)
                check(declaredWidth != null && kotlin.math.abs(declaredWidth - savedWidths.sum()) < .01f &&
                    WordTableWidths.matchesExactPhysicalGrid(rowNodes, savedWidths),
                    "Right-to-left page-band tables require the exact saved physical grid")
            }
            val legacyOmittedAnchorGrid = legacyRightAnchor && !fields && depth == 0 && !regions.active && headerCount == 0 &&
                alignment == PdfTableAlignment.LEFT && tableWidth?.value("type") == "dxa" &&
                tableWidth.value("w")?.toIntOrNull()?.let { kotlin.math.abs(it / 20f - savedWidths.sum()) < .01f } == true &&
                WordTableWidths.matchesLegacyAnchorLeadingOmissions(rowNodes, savedWidths)
            val savedOmissionGrid = layout != "fixed" && depth == 0 && !fields && position == null && modernTableAlignment &&
                alignment == PdfTableAlignment.LEFT && tableWidth?.value("type") == "dxa" &&
                tableWidth.value("w")?.toIntOrNull()?.let { kotlin.math.abs(it / 20f - savedWidths.sum()) < .01f } == true &&
                (regions.supportsOmittedColumns(0, 1) && (WordTableWidths.matchesSavedTrailingOmissions(rowNodes, savedWidths) ||
                    headerCount == 0 && !regions.active && WordTableWidths.matchesBorderedInteriorOmission(rowNodes, savedWidths)) ||
                    headerCount == 0 && regions.supportsOmittedColumns(1, 0) &&
                        WordTableWidths.matchesSavedLeadingOmission(rowNodes, savedWidths))
            val doubleTableBorder = properties.one("tblBorders")?.takeIf { borders ->
                borders.elements().any { it.value("val") == "double" } && depth == 0 && !fields && position == null &&
                    modernTableAlignment && !regions.active && alignment == PdfTableAlignment.LEFT && headerCount == 0 &&
                    tableWidth?.value("type") == "dxa" &&
                    tableWidth.value("w")?.toIntOrNull()?.let { kotlin.math.abs(it / 20f - savedWidths.sum()) < .01f } == true &&
                    rowNodes.none { it.one("tblPrEx") != null } && WordTableWidths.matchesExactSpanningGrid(rowNodes, savedWidths)
            }?.let { borders -> WordTableBorders.uniformDoubleTable(borders) { origin, message -> source.current = origin; reject(message) } }
            val savedGothicLabelGrid = layout == null && characterGrid != null && !fields && depth == 0 &&
                position == null && !regions.active && headerCount == 0 && modernTableAlignment &&
                alignment == PdfTableAlignment.LEFT && tableWidth?.value("type") == "auto" &&
                tableWidth.value("w") == "0" && WordTableWidths.normalizeSavedGothicLabelCell(rowNodes, savedWidths)
            val tableCharacterTracking = characterGrid?.takeIf { it.value("type") == "linesAndChars" }
                ?.value("charSpace")?.toIntOrNull()?.takeIf { it > 0 }?.div(4096f)
            val savedCharacterTableGrid = layout in setOf(null, "fixed") && tableCharacterTracking != null &&
                !fields && depth == 0 && position == null && !regions.active && headerCount == 0 &&
                modernTableAlignment && alignment == PdfTableAlignment.LEFT && tableWidth?.value("type") == "auto" &&
                tableWidth.value("w") == "0" && savedWidths.size > 1 &&
                rowNodes.none { it.one("tblPrEx") != null } &&
                regions.property("tblCellMar")?.elements().orEmpty().filter { it.name.localPart in setOf("left", "right", "start", "end") }
                    .all { it.value("type") == "dxa" && it.value("w")?.toIntOrNull() in 0..120 } &&
                rowNodes.any { row -> row.elements().any { cell -> cell.one("tcPr")?.one("gridSpan") != null } } &&
                WordTableWidths.matchesExactSpanningGrid(rowNodes, savedWidths, allowCellBorders = true, allowVerticalContinuations = true) &&
                WordTableWidths.fitsSavedGothicSpanningGrid(rowNodes, tableCharacterTracking)
            val joinedCompoundEdges = mutableSetOf<XmlElement>()
            if (savedGothicLabelGrid) {
                val cell = rowNodes.single().one("tc")?.one("tcPr")
                val corner = properties.one("tblBorders")?.takeIf { borders ->
                    borders.attributes.isEmpty() && borders.elements().size == 2 &&
                        borders.elements().map { it.name }.toSet() == setOf(QName(word, "top"), QName(word, "left")) &&
                        borders.elements().all { it.value("val") == "thinThickSmallGap" } &&
                        borders.children.filterIsInstance<XmlText>().all { it.text.isBlank() }
                }
                if (cell != null && corner != null && cell.one("tcBorders") == null) {
                    // Word paints these two table edges exactly as the only cell's edges.
                    val edges = XmlElement(QName(word, "tcBorders"), linkedMapOf(), corner.namespaces)
                    edges.children.addAll(corner.elements())
                    joinedCompoundEdges.addAll(corner.elements())
                    provenance[edges] = provenance[corner] ?: activePart
                    source.alias(edges, corner)
                    cell.children.add(edges)
                    properties.children.remove(corner)
                }
            }
            val automaticLayout = layout != "fixed" && !reverseBandGrid && !savedOmissionGrid &&
                !legacyOmittedAnchorGrid && doubleTableBorder == null && !savedGothicLabelGrid && !savedCharacterTableGrid
            val fixedTextRelativeTable = position?.value("vertAnchor") == "text" && horizontalAnchor == null &&
                floatingOffset == null && !automaticLayout && position.value("leftFromText") == "180" &&
                position.value("rightFromText") == "180"
            val explicitRows = if (!automaticLayout && !fields && depth == 0 && !regions.active && position == null &&
                tableWidth?.value("type") == "auto" && tableWidth.value("w") == "0") {
                WordTableWidths.commonPhysicalGrid(rowNodes, savedWidths)
            } else null
            val directHorizontalRule = properties.one("tblBorders")?.elements()?.singleOrNull()
            val centeredPhysicalWidths = if (savedWidths.size == 2 && automaticLayout && !naturalWidths &&
                modernTableAlignment && depth == 0 && !fields && position == null && headerCount == 0 &&
                alignment == PdfTableAlignment.CENTER && tableWidth?.value("type") == "auto" && tableWidth.value("w") == "0" &&
                directHorizontalRule?.name == javax.xml.namespace.QName(word, "insideH") &&
                directHorizontalRule.value("val") in setOf("none", "nil") && regions.supportsHorizontalSpans() &&
                !WordTableWidths.matchesTwoColumnsWithFullHeading(rowNodes, savedWidths))
                WordTableWidths.centeredHeadingPhysicalWidths(rowNodes)
            else null
            val sectionWidth = page.width - page.margins.left - page.margins.right
            // Word can save the already fitted grid of a centered table whose point preferences exceed the section.
            val centeredSavedFit = centeredPhysicalWidths?.let { it.sum() > sectionWidth } == true &&
                sectionWidth - savedWidths.sum() in 0f..1f
            val savedGridWidth = savedWidths.sum()
            val legacyFixedPercentage = tableWidth?.takeIf { it.value("type") == "pct" }?.value("w")?.toIntOrNull()
                ?.takeIf { it in 5000..5050 }
            val legacyFixedPercentageGrid = layout == "fixed" && compatibilityModes.singleOrNull()?.value("val") == "14" &&
                !fields && depth == 0 && position == null && !regions.active && alignment == PdfTableAlignment.LEFT &&
                legacyFixedPercentage != null &&
                regions.indentation()?.let { it.value("type") == "dxa" && it.value("w") == "0" } != false &&
                savedGridWidth - sectionWidth in -.051f..(page.margins.right - 1.5f) &&
                WordTableWidths.matchesSavedPercentageGrid(rowNodes, savedWidths, allowTrailingGap = true)
            val legacyFixedEdgePadding = if (legacyFixedPercentageGrid && regions.indentation() != null) {
                val firstRowCells = rowNodes.first().elements().filter { it.name == javax.xml.namespace.QName(word, "tc") }
                fun inset(cell: XmlElement, side: String): Float? {
                    val margin = cell.one("tcPr")?.one("tcMar")?.one(side) ?: return null
                    return margin.value("w")?.toIntOrNull()?.takeIf { margin.value("type") == "dxa" && it >= 0 }?.div(20f)
                }
                val left = inset(firstRowCells.first(), "left")
                val right = inset(firstRowCells.last(), "right")
                if (left != null && right != null) {
                    source.current = grid
                    check(left <= page.margins.left - 1.5f && right <= page.margins.right - 1.5f,
                        "A fixed percentage table's outer cell padding crosses the physical page")
                    left to right
                } else null
            } else null
            val legacyGridWidth = if (compatibilityModes.singleOrNull()?.value("val") == "14" &&
                automaticLayout && !fields && depth == 0 && position == null && !naturalWidths &&
                alignment == PdfTableAlignment.LEFT && regions.active && regions.supportsHorizontalSpans() &&
                tableWidth?.value("type") == "pct" && tableWidth.value("w") == "5000") {
                val indent = regions.indentation()
                when {
                    indent == null -> sectionWidth
                    indent.value("type") == "dxa" && indent.value("w") == "0" &&
                        minOf(page.margins.left, page.margins.right) >= 5.4f &&
                        listOf("left", "right").all { side -> regions.margin(side)?.let {
                            it.value("type") == "dxa" && it.value("w") == "108"
                        } == true } -> sectionWidth + 10.8f
                    else -> null
                }
            } else null
            // Legacy Word can keep percentage-based column proportions from a wider original page.
            val legacyStyledPercentageGrid = legacyGridWidth != null && savedGridWidth >= legacyGridWidth - .051f &&
                WordTableWidths.matchesSavedPercentageGrid(rowNodes, savedWidths)
            val modernStyledPercentageGrid = modernTableAlignment && automaticLayout && !fields && depth == 0 &&
                position == null && !naturalWidths && alignment == PdfTableAlignment.LEFT &&
                regions.borderLayers().isNotEmpty() && properties.one("tblBorders") == null &&
                regions.supportsHorizontalSpans() && headerCount == 0 &&
                tableWidth?.value("type") == "pct" && tableWidth.value("w") == "5000" &&
                kotlin.math.abs(savedGridWidth - sectionWidth) <= .051f &&
                WordTableWidths.matchesSavedPercentageGrid(rowNodes, savedWidths)
            val fittedLegacyWidths = legacyGridWidth?.takeIf { legacyStyledPercentageGrid }?.let { target ->
                savedWidths.map { it * target / savedGridWidth }
            }
            // Legacy Word anchors its first cell's text at the margin and includes both outer paddings in the grid.
            val fixedPercentageWidth = legacyFixedEdgePadding?.let { (left, right) ->
                sectionWidth * requireNotNull(legacyFixedPercentage) / 5000f + left + right
            }
            val fixedPercentageWidths = fixedPercentageWidth?.let { target ->
                savedWidths.map { it * target / savedGridWidth }
            }
            // A centered floating table can use matching physical cell widths instead of the saved column distribution.
            val centeredFloatingGrid = if (centeredFloating && horizontalAnchor == "margin" && floatingOffset != null &&
                modernTableAlignment && !fields && depth == 0 && !naturalWidths &&
                tableWidth?.value("type") == "dxa" && headerCount == 0) tableWidth.value("w")?.toIntOrNull()?.takeIf {
                    it in 1..288_000
                }?.let { WordTableWidths.commonPhysicalGrid(rowNodes, savedWidths, it / 20f) }
            else null
            val modernFixedPercentageGrid = if (modernTableAlignment && !automaticLayout && depth == 0 && !fields &&
                position == null && alignment == PdfTableAlignment.LEFT && tableWidth?.value("type") == "pct" &&
                regions.borderLayers().isEmpty() && regions.indentation()?.let { it.value("type") != "dxa" || it.value("w") != "0" } != true) {
                tableWidth.value("w")?.toIntOrNull()?.takeIf { it in 1..5_000 }?.let { width ->
                    WordTableWidths.fixedPercentageGrid(rowNodes, savedWidths, sectionWidth * width / 5_000f)
                }
            } else null
            val widths = fittedLegacyWidths ?: fixedPercentageWidths ?: modernFixedPercentageGrid?.widths ?: explicitRows ?:
                centeredFloatingGrid ?: centeredPhysicalWidths?.takeUnless { centeredSavedFit } ?: savedWidths

            fun dimension(node: XmlElement): Float {
                attributes(node, setOf("w", "type"))
                check(node.value("type") == "dxa", "Only physical table dimensions are supported")
                return twips(node.value("w"))
            }

            fun automaticDimension(node: XmlElement) {
                attributes(node, setOf("w", "type")); children(node, emptySet())
                check(node.value("type") == "auto" && node.value("w") == "0", "Natural widths require automatic table and cell dimensions")
            }

            fun preferredWidth(node: XmlElement?): PdfPreferredWidth? = node?.let {
                WordTableWidths.preferred(it) { origin, message -> source.current = origin; reject(message) }
            }

            val savedFixedWidths = !automaticLayout && !fields && modernTableAlignment && depth == 0 && position == null &&
                !regions.active && tableWidth?.value("type") == "dxa"
            val roundedStoredGrid = !automaticLayout && !fields && depth == 0 && position == null && !regions.active &&
                tableWidth?.value("type") == "dxa" && WordTableWidths.matchesRoundedPhysicalGrid(rowNodes, widths)
            val proportionalFixedGrid by lazy {
                !automaticLayout && !fields && depth == 0 && position == null && !regions.active &&
                    tableWidth?.value("type") == "dxa" && widths.size > 1 &&
                    WordTableWidths.matchesProportionalPhysicalGrid(rowNodes, widths, twips(tableWidth.value("w")))
            }
            val establishedFixedGrid by lazy {
                !automaticLayout && !fields && depth == 0 && position == null && !regions.active &&
                    tableWidth?.value("type") == "auto" && widths.size > 1 &&
                    WordTableWidths.matchesExactPhysicalGrid(rowNodes.dropLast(1), widths)
            }
            val fixedBandGridConfirmedBySpanningRow by lazy {
                fields && layout == "fixed" && grid != null && depth == 0 && position == null && !regions.active &&
                    modernTableAlignment && tableWidth?.value("type") == "auto" && tableWidth.value("w") == "0" &&
                    widths.size > 1 && rowNodes.size == 2 &&
                    rowNodes.last().elements().count { it.name.localPart == "tc" } == 1 &&
                    WordTableWidths.matchesExactSpanningGrid(rowNodes.takeLast(1), widths)
            }
            val overwidePercent = WordTableWidths.overwidePercentage(tableWidth) { origin, message ->
                source.current = origin; reject(message)
            }
            if (overwidePercent != null) {
                source.current = tableWidth
                val textWidth = page.width - page.margins.left - page.margins.right
                // Word retains the saved grid when the cell proportions agree with it. Rounding
                // before saving can shift the preferred overall size by a little over a point.
                val fixedPercentageMatches = legacyFixedPercentageGrid && fixedPercentageWidth?.let {
                    kotlin.math.abs(it - savedGridWidth) <= .11f
                } == true
                check(fixedPercentageMatches || automaticLayout && depth == 0 && !fields && modernTableAlignment && position == null &&
                    alignment == PdfTableAlignment.LEFT && tableWidth === properties.one("tblW") &&
                    kotlin.math.abs(textWidth * overwidePercent / 100f - widths.sum()) <= 1.5f &&
                    WordTableWidths.matchesSavedPercentageGrid(rowNodes, widths),
                    "An overwide table percentage requires a qualified saved grid")
            }
            val preferredTableWidth = if (automaticLayout && overwidePercent == null) preferredWidth(tableWidth) else null
            if (naturalWidths) automaticDimension(requireNotNull(tableWidth))
            else if (!automaticLayout && !legacyFixedPercentageGrid) {
                val fixedWidth = tableWidth ?: reject("Missing table width")
                if (fixedWidth.value("type") == "auto") automaticDimension(fixedWidth)
                else if (fixedWidth.value("type") == "pct") {
                    source.current = fixedWidth
                    val percent = requireNotNull(preferredWidth(fixedWidth)?.percent)
                    val textWidth = page.width - page.margins.left - page.margins.right
                    val indentation = regions.indentation()
                    check(modernTableAlignment && depth == 0 && !fields && position == null &&
                        alignment == PdfTableAlignment.LEFT &&
                        (indentation == null || indentation.value("type") == "dxa" && indentation.value("w") == "0") &&
                        rowNodes.none { it.one("tblPrEx") != null } &&
                        (modernFixedPercentageGrid != null || kotlin.math.abs(textWidth * percent / 100f - widths.sum()) < .01f &&
                            WordTableWidths.matchesExactPhysicalGrid(rowNodes, widths)),
                        "A fixed percentage table requires a complete grid matching its physical text width")
                } else {
                    val preferred = dimension(fixedWidth)
                    val deficit = preferred - widths.sum()
                    // Word truncates individual fractional columns. The summed grid can lose one twip per boundary.
                    val roundedGrid = savedFixedWidths && deficit in 0f..((widths.size - 1) / 20f + .001f) &&
                        rowNodes.all { row -> row.elements().filter { it.name.localPart == "tc" }.all { cell ->
                            val formatting = cell.one("tcPr")
                            formatting?.one("tcW") == null && formatting?.one("gridSpan") == null && formatting?.one("vMerge") == null
                        } }
                    val agreesWithinRounding = deficit in 0f..((widths.size - 1) / 20f + .001f)
                    check(kotlin.math.abs(deficit) < .01f || roundedGrid || roundedStoredGrid && agreesWithinRounding,
                        "Table width differs from grid")
                }
            }
            val cellMargins = regions.property("tblCellMar")
            val marginSides = setOf("top", "right", "bottom", "left")
            cellMargins?.let { children(it, marginSides) }
            val completeDirectMargins by lazy {
                rowNodes.all { row -> row.elements().filter { it.name.localPart == "tc" }.all { cell ->
                    cell.one("tcPr")?.one("tcMar")?.elements()?.map { it.name.localPart }?.toSet() == marginSides
                } }
            }
            val fixedNestedMargins = depth == 1 && modernTableAlignment && !fields && !automaticLayout && position == null &&
                tableWidth?.value("type") == "dxa" && properties.one("tblInd") == null && completeDirectMargins &&
                rowNodes.all { row -> row.elements().filter { it.name.localPart == "tc" }.all { cell ->
                    val formatting = cell.one("tcPr")
                    formatting?.one("gridSpan") == null && formatting?.one("vMerge") == null
                } }

            fun edge(name: String): Float = dimension(regions.margin(name) ?: reject("Missing cell margin"))
            val borderNames = listOf("top", "left", "bottom", "right", "insideH", "insideV")
            val savedBorderLayers = regions.borderLayers()
            val outer = savedBorderLayers.singleOrNull()?.takeIf { it === properties.one("tblBorders") }
            val coveredOutset = outer != null && modernTableAlignment && depth == 0 && !fields && !regions.active &&
                position == null && alignment == PdfTableAlignment.LEFT && tableWidth?.value("type") == "dxa" &&
                kotlin.math.abs(twips(tableWidth.value("w")) - widths.sum()) < .01f && cellMargins != null && grid != null &&
                rowNodes.none { it.one("tblPrEx") != null } && outer.elements().map { it.name.localPart }.toSet() == marginSides &&
                outer.elements().all { it.value("val") == "outset" && it.value("color") == "auto" &&
                    it.value("sz") == "6" && it.value("space") in setOf(null, "0") } &&
                WordTableBorders.allCellsOverrideOutline(rowNodes, grid.elements(), context) {
                    it.value("val") == "single" && it.value("sz") == "6" && it.value("space") in setOf(null, "0")
                }
            val borderLayers = if (coveredOutset) emptyList() else savedBorderLayers
            val declarations = linkedMapOf<String, XmlElement>()
            for (layer in borderLayers) {
                children(layer, borderNames.toSet())
                layer.elements().forEach { declarations[it.name.localPart] = it }
            }
            if (doubleTableBorder != null) {
                source.current = properties
                check(declarations.values.toSet() == properties.one("tblBorders")?.elements()?.toSet(),
                    "Double table borders require one effective direct grid")
            }
            val declaredBorders = declarations.mapValues { (_, node) ->
                doubleTableBorder ?: WordTableBorders.read(node, themeColors) { origin, message -> source.current = origin; reject(message) }
            }
            // Every shared horizontal edge already has a visible explicit stroke on both adjacent cells.
            val coveredInnerRule = declaredBorders.keys == setOf("insideH") && declaredBorders["insideH"] != null &&
                modernTableAlignment && depth == 0 && !fields && position == null && alignment == PdfTableAlignment.LEFT &&
                headerCount == 0 && tableStyles.none { layer ->
                    layer.descendants().any { it.name == QName(word, "tcBorders") }
                } && rowNodes.size > 1 && rowNodes.all { row ->
                    context.checkActive()
                    val cells = row.elements().filter { it.name == QName(word, "tc") }
                    val rowProperties = row.one("trPr")
                    if (cells.size != widths.size || row.one("tblPrEx") != null ||
                        rowProperties?.one("gridBefore") != null || rowProperties?.one("gridAfter") != null) false
                    else {
                        val rowBorders = cells.map { cell ->
                            val cellProperties = cell.one("tcPr")
                            if (cellProperties?.one("gridSpan") != null || cellProperties?.one("vMerge") != null ||
                                cell.elements().any { it.name == QName(word, "tbl") }) null
                            else cellProperties?.one("tcBorders")
                        }
                        val first = rowBorders.firstOrNull()?.elements().orEmpty()
                        first.map { it.name }.toSet() == setOf(QName(word, "top"), QName(word, "bottom")) &&
                            first.size == 2 && first.all { it.value("val") == "single" } &&
                            rowBorders.all { border ->
                                border?.elements()?.map { it.name to it.attributes } == first.map { it.name to it.attributes }
                            }
                    }
                }
            val tableBorders = if (coveredInnerRule) emptyMap() else declaredBorders
            val borderValues = borderNames.map(tableBorders::get).distinct()
            val completeBodyCellOutlines = modernTableAlignment && depth == 0 && !fields && !regions.active &&
                position == null && alignment == PdfTableAlignment.LEFT && tableWidth?.value("type") == "dxa" &&
                kotlin.math.abs(twips(tableWidth.value("w")) - widths.sum()) < .01f && completeDirectMargins &&
                grid != null && WordTableBorders.allCellsOverrideOutline(rowNodes, grid.elements(), context)
            val directOverriddenOutline = completeBodyCellOutlines && borderLayers.size == 1 &&
                borderLayers.single() === properties.one("tblBorders") &&
                (tableBorders.keys == marginSides || tableBorders.keys == setOf("bottom")) &&
                tableBorders.values.distinct().singleOrNull() != null
            val inheritedTop = declarations["top"]
            val centeredAutomaticBody = modernTableAlignment && depth == 0 && !fields && position == null &&
                alignment == PdfTableAlignment.CENTER && automaticLayout && !naturalWidths
            val noTableWidthPreference = tableWidth?.value("type") == "auto" && tableWidth.value("w") == "0"
            val centeredSpanPreferences = if (centeredAutomaticBody && noTableWidthPreference && widths.size > 2 &&
                headerCount == 0 && regions.supportsHorizontalSpans()) WordTableWidths.centeredSpanningPhysicalWidths(rowNodes, widths.size)
            else null
            val fittedCenteredSpan = centeredSpanPreferences?.let { preferences ->
                val preferred = preferences.sum()
                val stored = widths.sum()
                preferred > sectionWidth && sectionWidth - stored in 0f..1f &&
                    widths.zip(preferences).all { (saved, wanted) -> kotlin.math.abs(saved - wanted * stored / preferred) <= 1f }
            } == true
            val centeredSavedSpanningGrid = centeredSpanPreferences == widths || fittedCenteredSpan
            val centeredOverriddenOutline = centeredAutomaticBody && noTableWidthPreference &&
                borderLayers.size == 1 && properties.one("tblBorders") == null &&
                declarations.keys - "insideV" == marginSides + "insideH" && tableBorders["insideV"] == null &&
                inheritedTop?.value("val") == "single" && declarations.all { (side, edge) ->
                    side == "insideV" || edge.attributes == inheritedTop.attributes
                } &&
                grid != null && WordTableBorders.allCellsOverrideOutline(rowNodes, grid.elements(), context,
                    requireSavedCellWidths = false, allowFullHeading = widths.size == 2 && regions.supportsHorizontalSpans(),
                    verifiedSpanningGrid = centeredSavedSpanningGrid) { edge ->
                        edge.value("val") == "single" && WordTableBorders.read(edge, themeColors) { origin, message ->
                            source.current = origin
                            reject(message)
                        } == tableBorders["top"]
                    }
            val centeredCompleteHeading = centeredAutomaticBody && headerCount == 0 && regions.supportsHorizontalSpans() &&
                (centeredSavedSpanningGrid || widths.size == 2 && WordTableWidths.centeredHeadingPhysicalWidths(rowNodes) != null) &&
                (centeredOverriddenOutline || borderLayers.isEmpty() && grid != null &&
                    WordTableBorders.allCellsOverrideOutline(rowNodes, grid.elements(), context,
                        requireSavedCellWidths = false, allowFullHeading = true,
                        verifiedSpanningGrid = centeredSavedSpanningGrid) { it.value("val") == "single" })
            val percentageOutline = tableBorders.values.distinct().singleOrNull()
            val savedPercentageCellGrid = modernTableAlignment && depth == 0 && !fields && !regions.active &&
                position == null && alignment == PdfTableAlignment.LEFT && automaticLayout && headerCount == 0 &&
                preferredTableWidth?.percent == 100f && sectionWidth - widths.sum() in 0f..1f &&
                (borderLayers.isEmpty() || borderLayers.singleOrNull() === properties.one("tblBorders") &&
                    declarations.keys == marginSides && percentageOutline?.width == .75f &&
                    declarations.values.all { it.value("val") in setOf("single", "outset") }) &&
                grid != null && WordTableWidths.matchesSavedPercentageGrid(rowNodes, widths) &&
                WordTableBorders.allCellsOverrideOutline(rowNodes, grid.elements(), context, verifiedSpanningGrid = true) { edge ->
                    edge.value("val") == "single" && WordTableBorders.read(edge, themeColors) { origin, message ->
                        source.current = origin
                        reject(message)
                    }?.let { it.color == (percentageOutline?.color ?: PdfColor(0, 0, 0)) && it.width in .5f..0.75f } == true
                }
            val overriddenOutline = directOverriddenOutline || centeredOverriddenOutline || savedPercentageCellGrid
            val directEdges = rowNodes.flatMap { row ->
                row.elements().filter { it.name.namespaceURI == word && it.name.localPart == "tc" }
                    .flatMap { it.one("tcPr")?.one("tcBorders")?.elements().orEmpty() }
            }
            val compoundEdges = directEdges.filter { WordTableBorders.compoundStyle(it) != null }
            val dashedEdges = directEdges.filter { it.value("val") == "dashed" }.toSet()
            val compoundTable = compoundEdges.isNotEmpty()
            if (compoundTable) {
                source.current = compoundEdges.first()
                check(depth == 0 && !fields && position == null && alignment == PdfTableAlignment.LEFT && !naturalWidths &&
                    borderValues.size == 1, "Compound cell borders require an ordinary uniform body grid")
            }
            val nestedOutline = if (nestedOffset != null) {
                val outside = tableBorders["top"]
                check(!regions.active && alignment == PdfTableAlignment.LEFT && headerCount == 0 &&
                    rowNodes.size == 1 && widths.size == 1 && tableWidth?.value("type") == "auto" && tableWidth.value("w") == "0" &&
                    outside != null && marginSides.all { side -> tableBorders[side] == outside } &&
                    tableBorders["insideH"] == null && tableBorders["insideV"] == null &&
                    WordTableWidths.matchesExactPhysicalGrid(rowNodes, widths),
                    "A positioned nested table requires one cell with an even outline")
                outside
            } else null
            val sparseBorders = nestedOutline == null && borderValues.size > 1 && !overriddenOutline
            val centeredDirectSpans = sparseBorders && centeredAutomaticBody && !regions.active && headerCount == 0 &&
                cellMargins?.elements()?.map { it.name.localPart }?.toSet() == marginSides &&
                properties.one("tblBorders")?.let { it === borderLayers.singleOrNull() } == true &&
                tableWidth?.value("type") == "dxa" && preferredTableWidth?.points?.let { requested ->
                    kotlin.math.abs(requested - widths.sum()) <= .01f
                } == true && tableBorders["top"]?.let { stroke ->
                    stroke.width == .5f && tableBorders.values.all { it == stroke } &&
                        declarations.values.all { it.value("val") == "single" }
                } == true && grid != null && rowNodes.none { it.one("tblPrEx") != null } &&
                WordTableWidths.matchesExactSpanningGrid(rowNodes, widths, allowCellBorders = true) &&
                WordTableBorders.allCellsOverrideOutline(rowNodes, grid.elements(), context, verifiedSpanningGrid = true) { edge ->
                    edge.value("val") == "single" && WordTableBorders.read(edge, themeColors) { origin, message ->
                        source.current = origin
                        reject(message)
                    } == tableBorders["top"]
                }
            val centeredMergedEdges = centeredDirectSpans || sparseBorders && modernTableAlignment && depth == 0 && !fields && !naturalWidths &&
                position == null && alignment == PdfTableAlignment.CENTER && headerCount == 0 &&
                tableWidth?.value("type") == "auto" && tableWidth.value("w") == "0" &&
                tableBorders["insideH"] == null && tableBorders["top"]?.let { outline ->
                    outline.width == .5f && marginSides.all { tableBorders[it] == outline } &&
                        tableBorders["insideV"] in setOf(null, outline)
                } == true && regions.supportsHorizontalSpans() && rowNodes.none { it.one("tblPrEx") != null } &&
                (centeredSavedFit || WordTableWidths.matchesTwoColumnsWithFullHeading(rowNodes, widths))
            check(centeredPhysicalWidths == null || centeredMergedEdges,
                "Centered table column preferences require a qualified merged outline")
            val bottomOnly = sparseBorders && tableBorders["bottom"] != null &&
                tableBorders.entries.none { (side, stroke) -> side != "bottom" && stroke != null }
            val bandCells = rowNodes.singleOrNull()?.elements()?.filter { it.name.localPart == "tc" }.orEmpty()
            val bandCellWidth = bandCells.singleOrNull()?.one("tcPr")?.one("tcW")
            val savedSingleBandWidth = fields && widths.size == 1 && automaticLayout && tableWidth?.value("type") == "dxa" &&
                preferredTableWidth?.points?.let { kotlin.math.abs(it - widths.sum()) <= .01f } == true &&
                WordTableWidths.matchesExactPhysicalGrid(rowNodes, widths)
            val singleBandRule = fields && modernTableAlignment && depth == 0 && widths.size == 1 &&
                !regions.active && position == null && alignment == PdfTableAlignment.LEFT &&
                tableBorders["top"] != null && tableBorders.none { (side, stroke) -> side != "top" && stroke != null } &&
                bandCellWidth?.value("type") == "dxa" && bandCellWidth.value("w") == grid?.elements()?.single()?.value("w") &&
                (savedSingleBandWidth || tableWidth?.value("type") == "dxa" && !automaticLayout ||
                    tableWidth?.value("type") == "auto" && tableWidth.value("w") == "0")
            val multiBandRule = fields && modernTableAlignment && depth == 0 && widths.size in 2..8 &&
                bandCells.size == widths.size && position == null && alignment == PdfTableAlignment.LEFT &&
                tableBorders["top"] != null && tableBorders.none { (side, stroke) -> side != "top" && stroke != null } &&
                bandCells.all { cell ->
                    val property = cell.one("tcPr")
                    property?.one("tcW")?.value("type") == "dxa" && property.one("gridSpan") == null &&
                        property.one("vMerge") == null && cell.elements().all { it.name.localPart in setOf("tcPr", "p") }
                } && (tableWidth?.value("type") == "dxa" && !automaticLayout ||
                    tableWidth?.value("type") == "auto" && tableWidth.value("w") == "0")
            val savedAutoEdgeGrid = automaticLayout && !naturalWidths && preferredTableWidth?.points?.let { preferred ->
                kotlin.math.abs(preferred - widths.sum()) <= .01f
            } == true && rowNodes.all { row ->
                val cells = row.elements().filter { it.name.namespaceURI == word && it.name.localPart == "tc" }
                cells.size == widths.size && cells.withIndex().all { (column, cell) ->
                    val direct = cell.one("tcPr")
                    val cellWidth = direct?.one("tcW")
                    cellWidth?.value("type") == "dxa" &&
                        cellWidth.value("w")?.toIntOrNull()?.let { value -> kotlin.math.abs(value / 20f - widths[column]) <= .01f } == true &&
                        direct.one("gridSpan") == null && direct.one("vMerge") == null &&
                        cell.elements().all { it.name.namespaceURI == word && it.name.localPart in setOf("tcPr", "p") }
                }
            }
            val independentPhysicalEdges = borderValues.filterNotNull().size > 1 && modernTableAlignment && depth == 0 &&
                !fields && (!automaticLayout || savedAutoEdgeGrid) && position == null && !regions.active && alignment == PdfTableAlignment.LEFT
            val bodyCellEdgeGrid = modernTableAlignment && depth == 0 && !fields &&
                position == null && !regions.active && alignment == PdfTableAlignment.LEFT &&
                tableWidth?.value("type") == "dxa" &&
                declarations.values.all { it.value("val") in setOf("single", "nil", "none") }
            val exactPhysicalGrid by lazy { WordTableWidths.matchesExactPhysicalGrid(rowNodes, widths) }
            val exactSpanningMergeGrid by lazy {
                WordTableWidths.matchesExactSpanningGrid(rowNodes, widths, allowCellBorders = true, allowVerticalContinuations = true)
            }
            val independentGridHeader = headerCount == 0 || headerCount == 1 &&
                rowNodes.first().elements().filter { it.name == QName(word, "tc") }.none { it.one("tcPr")?.one("vMerge") != null }
            val savedSpanningOutline = sparseBorders && modernTableAlignment && depth == 0 && !fields &&
                !naturalWidths && position == null && !regions.active && alignment == PdfTableAlignment.LEFT &&
                independentGridHeader && borderLayers.singleOrNull() === properties.one("tblBorders") &&
                tableStyles.none { layer ->
                    layer.descendants().any { it.name == QName(word, "tcBorders") }
                } && tableWidth?.value("type") == "dxa" &&
                kotlin.math.abs(dimension(tableWidth) - widths.sum()) < .01f &&
                declarations.keys == borderNames.toSet() && declarations.values.all { it.value("val") == "single" } &&
                tableBorders["top"]?.let { outer ->
                    val inner = tableBorders["insideH"]
                    outer.width == 1f && inner?.width == .5f && inner.color == outer.color &&
                        marginSides.all { tableBorders[it] == outer } && tableBorders["insideV"] == inner
                } == true && exactSpanningMergeGrid &&
                rowNodes.any { row -> row.elements().any { cell -> cell.one("tcPr")?.one("gridSpan") != null } } &&
                rowNodes.none { it.one("tblPrEx") != null } && directEdges.all { edge ->
                    edge.name.namespaceURI == word && edge.name.localPart in setOf("top", "bottom") &&
                        edge.value("val") == "single" && WordTableBorders.read(edge, themeColors) { origin, message ->
                            source.current = origin
                            reject(message)
                        } == tableBorders["insideH"]
                }
            val fixedBandBorderGrid = fields && modernTableAlignment && depth == 0 && !automaticLayout &&
                position == null && alignment == PdfTableAlignment.LEFT && widths.size in 2..8 && bandCells.size == widths.size &&
                tableWidth?.value("type") == "dxa" && cellMargins != null && exactPhysicalGrid &&
                rowNodes.single().one("tblPrEx") == null && tableBorders["left"] == null && tableBorders["right"] == null &&
                listOf("top", "bottom", "insideV").all { tableBorders[it] != null } &&
                tableBorders.values.filterNotNull().distinct().size == 1 &&
                declarations.values.all { it.value("val") in setOf("single", "nil", "none") }
            val directCellEdgeGrid = sparseBorders && bodyCellEdgeGrid && (!automaticLayout || savedAutoEdgeGrid) && exactPhysicalGrid
            val floatingHorizontalRules = sparseBorders && modernTableAlignment && depth == 0 && !fields && !automaticLayout &&
                floatingMarginOffset != null && floatingOffset != null && !regions.active && alignment == PdfTableAlignment.LEFT &&
                headerCount == 0 && rowNodes.size in 2..8 && widths.size in 2..8 &&
                tableBorders["left"] == null && tableBorders["right"] == null && tableBorders["insideV"] == null &&
                tableBorders.values.filterNotNull().distinct().singleOrNull()?.width == .5f &&
                directEdges.isNotEmpty() && directEdges.all { edge ->
                    edge.name.namespaceURI == word && when (edge.value("val")) {
                        "single" -> edge.name.localPart in setOf("top", "bottom") && edge.value("sz") == "4"
                        "nil", "none" -> edge.name.localPart in marginSides
                        else -> false
                    }
                } && rowNodes.none { it.one("tblPrEx") != null } &&
                WordTableWidths.matchesExactSpanningGrid(rowNodes, widths, allowCellBorders = true)
            val savedLeadingDashGrid = dashedEdges.isNotEmpty() && bodyCellEdgeGrid && !naturalWidths &&
                tableWidth.value("w")?.toIntOrNull()?.let { kotlin.math.abs(it / 20f - widths.sum()) <= .01f } == true &&
                WordTableWidths.matchesSavedLeadingOmission(rowNodes, widths)
            val dashedTable = dashedEdges.isNotEmpty() && !compoundTable && bodyCellEdgeGrid &&
                (savedLeadingDashGrid || (!automaticLayout || savedAutoEdgeGrid) && exactPhysicalGrid)

            val uniformSparseGrid = sparseBorders && modernTableAlignment && depth == 0 && !fields &&
                position == null && !regions.active && alignment == PdfTableAlignment.LEFT &&
                tableWidth?.value("type") == "auto" && tableWidth.value("w") == "0" &&
                tableBorders.keys == setOf("top", "left", "bottom", "right", "insideV") &&
                tableBorders.values.distinct().singleOrNull() != null &&
                declarations.values.all { it.value("val") == "single" } &&
                rowNodes.none { it.one("trPr")?.one("tblHeader") != null } &&
                WordTableWidths.matchesExactPhysicalGrid(rowNodes, widths, allowVerticalContinuations = true)

            val legacyFixedOutline = compatibilityModes.singleOrNull()?.value("val") == "14" &&
                !automaticLayout && !fields && depth == 0 &&
                position == null && !regions.active && alignment == PdfTableAlignment.LEFT &&
                tableWidth?.value("type") == "auto" && tableBorders.keys == borderNames.toSet() &&
                tableBorders.values.all { it != null } && tableBorders.values.filterNotNull().map { it.width }.distinct().size == 1 &&
                marginSides.map(tableBorders::get).distinct().size == 1 && tableBorders["insideH"] == tableBorders["insideV"] &&
                properties.one("tblInd")?.value("w") == "108" && WordTableWidths.matchesExactSpanningGrid(rowNodes, widths)
            val legacyAutomaticOutline = compatibilityModes.singleOrNull()?.value("val") == "14" && automaticLayout && tableBorders["top"]?.let { outer ->
                val inner = tableBorders["insideH"]
                val indent = regions.indentation()
                // Word 2010 includes the two physical cell paddings in this saved full-width grid.
                val legacyWidth = page.width - page.margins.left - page.margins.right + 10.8f
                !naturalWidths && !fields && depth == 0 && position == null && !regions.active && alignment == PdfTableAlignment.LEFT &&
                    tableWidth?.value("type") == "auto" && tableWidth.value("w") == "0" &&
                    indent?.value("type") == "dxa" && indent.value("w") == "0" &&
                    listOf("left", "right").all { side -> regions.margin(side)?.let {
                        it.value("type") == "dxa" && it.value("w") == "108"
                    } == true } && kotlin.math.abs(widths.sum() - legacyWidth) <= .051f &&
                    minOf(page.margins.left, page.margins.right) >= 5.4f + outer.width / 2 &&
                    outer.width == 1.5f && inner?.width == .5f && inner.color == outer.color &&
                    marginSides.all { tableBorders[it] == outer } && tableBorders["insideV"] == inner &&
                    declarations.values.all { it.value("val") == "single" } &&
                    rowNodes.none { it.one("tblPrEx") != null || it.one("trPr")?.one("tblHeader") != null } &&
                    WordTableWidths.matchesExactSpanningGrid(rowNodes, widths)
            } == true
            val legacyOutlineGrid = legacyFixedOutline || legacyAutomaticOutline
            val legacyStoredLeftGrid = compatibilityModes.singleOrNull()?.value("val") == "14" &&
                !fields && depth == 0 && position == null && !regions.active && alignment == PdfTableAlignment.LEFT &&
                regions.indentation()?.let { it.value("type") == "dxa" && it.value("w") == "0" } == true &&
                listOf("left", "right").all { side -> regions.margin(side)?.let {
                    it.value("type") == "dxa" && it.value("w") == "108"
                } == true } && minOf(page.margins.left, page.margins.right) >= 6.15f &&
                widths.sum() - 5.4f + .75f <= page.width - page.margins.left + .001f
            val legacyMixedFixedGrid = legacyStoredLeftGrid &&
                !automaticLayout && tableWidth?.value("type") == "auto" && tableWidth.value("w") == "0" &&
                tableBorders["top"]?.let { outer ->
                    val inner = tableBorders["insideH"]
                    outer.width == 1.5f && inner?.width == .5f && inner.color == outer.color &&
                        marginSides.all { side -> tableBorders[side] == outer } && tableBorders["insideV"] == inner
                } == true && declarations.values.all { it.value("val") == "single" } &&
                rowNodes.none { it.one("trPr")?.one("tblHeader") != null } &&
                WordTableWidths.matchesExactSpanningGrid(rowNodes, widths, allowCellBorders = true, allowVerticalContinuations = true)
            val styledHorizontalRules = (legacyStyledPercentageGrid || modernStyledPercentageGrid) && tableBorders["top"]?.let { top ->
                tableBorders["bottom"] == top && tableBorders.all { (edge, stroke) -> edge in setOf("top", "bottom") || stroke == null }
            } == true
            if (sparseBorders) {
                source.current = borderLayers.last()
                val ordinaryBodyEdges = borderValues.filterNotNull().size == 1 && modernTableAlignment && depth == 0 &&
                    !fields && cellMargins != null && !naturalWidths && preferredTableWidth?.percent == null &&
                    alignment == PdfTableAlignment.LEFT
                val legacyHorizontalRules = !modernTableAlignment && roundedStoredGrid && alignment == PdfTableAlignment.CENTER &&
                    borderValues.filterNotNull().size == 1 && tableBorders.keys == borderNames.toSet() &&
                    tableBorders.all { (side, stroke) -> (side in setOf("top", "bottom", "insideH")) == (stroke != null) }
                check(ordinaryBodyEdges || centeredMergedEdges || singleBandRule || multiBandRule || fixedBandBorderGrid || independentPhysicalEdges ||
                    legacyHorizontalRules || legacyOutlineGrid || legacyMixedFixedGrid || directCellEdgeGrid || dashedTable || uniformSparseGrid ||
                    floatingHorizontalRules || styledHorizontalRules || savedSpanningOutline,
                    "Table edges with independent visibility require a flat modern body table or a single qualified page-band rule")
            }
            // Direct absent edges on every ordinary cell suppress the entire inherited grid.
            val suppressGrid = borderValues.singleOrNull() != null && cellMargins == null && modernTableAlignment &&
                depth == 0 && !fields && !regions.active && properties.one("tblpPr") == null &&
                regions.property("jc")?.value("val") in setOf(null, "left") &&
                WordTableBorders.allCellsSuppressGrid(rowNodes, context)
            val suppressedBandRows = if (fields && depth == 0 && modernTableAlignment && position == null && !regions.active &&
                alignment == PdfTableAlignment.LEFT && borderValues.singleOrNull() != null && tableStyles.none { layer ->
                    layer.descendants().any { it.name.namespaceURI == word && it.name.localPart == "tcBorders" }
                }) rowNodes.filter(WordTableBorders::suppressesCompleteRow).toSet() else emptySet()
            val suppressBandGrid = suppressedBandRows.isNotEmpty() && rowNodes.all { row ->
                row in suppressedBandRows || WordTableBorders.allCellsSuppressGrid(listOf(row), context, onlyNil = true)
            }
            val border = nestedOutline ?: if (sparseBorders || suppressGrid || suppressBandGrid || overriddenOutline) null else borderValues.single()
            val padding = if (cellMargins == null) {
                source.current = properties
                check(modernTableAlignment && depth == 0 && !fields || singleBandRule || multiBandRule ||
                    fixedNestedMargins || legacyFixedOutline || legacyMixedFixedGrid || grid == null, "Explicit cell margins required for this table")
                val clearance = when {
                    multiBandRule -> 0f
                    singleBandRule || legacyFixedOutline || legacyMixedFixedGrid -> 5.4f
                    else -> maxOf(.5f, (border?.width ?: 0f) / 2f)
                }
                PdfMargins(0f, clearance, 0f, clearance)
            } else PdfMargins(edge("top"), edge("right"), edge("bottom"), edge("left"))
            val automaticPercentageOutline = if (modernTableAlignment && automaticLayout && !fields && depth == 0 &&
                position == null && !regions.active && alignment == PdfTableAlignment.LEFT &&
                preferredTableWidth?.percent == 100f && tableBorders.isEmpty() && regions.indentation() == null) {
                WordTableWidths.automaticPercentageOutline(rowNodes, widths, sectionWidth)
            } else null
            val resolvedTableWidth = preferredTableWidth?.let { preference ->
                val percent = preference.percent
                if (percent != null && depth == 0) {
                    val textWidth = page.width - page.margins.left - page.margins.right
                    val reference = if (modernTableAlignment) textWidth - (border?.width ?: 0f)
                        else textWidth + padding.left + padding.right
                    val preferred = reference * percent / 100f
                    check(preferred in 0f..14_400f, "Preferred table width exceeds the physical layout limit")
                    PdfPreferredWidth.points(preferred)
                } else preference
            }

            var hasRaisedCellBorders = false
            fun ranked(value: PdfBorder, declaration: XmlElement?, declaredWidth: Float = value.width): PdfEdgeStroke {
                val units = declaredWidth * 8
                check(units == units.toInt().toFloat(), "Cell-border fallback must use integral eighth points")
                val c = value.color
                val borderNumber = WordTableBorders.borderNumber(declaration)
                val weight = if (declaration?.value("val") == "dashed") 1L else units.toLong() * borderNumber
                val priority = ((weight * 32 + borderNumber) shl 32) or ((1020 - c.red - c.blue - 2 * c.green).toLong() shl 22) or
                    ((765 - c.blue - 2 * c.green).toLong() shl 12) or (255 - c.green).toLong()
                return PdfEdgeStroke(value, priority)
            }

            val sharedCenteredRowGrid by lazy {
                depth == 0 && !fields && position == null && modernTableAlignment && automaticLayout && !naturalWidths &&
                    alignment == PdfTableAlignment.CENTER && tableWidth?.value("type") == "auto" && tableWidth.value("w") == "0" &&
                    WordTableWidths.matchesExactPhysicalGrid(rowNodes, widths)
            }
            val rowBorderOverrides = rowNodes.map { row ->
                val exceptions = row.elements().filter { it.name == javax.xml.namespace.QName(word, "tblPrEx") }
                source.current = exceptions.getOrNull(1) ?: row
                check(exceptions.size <= 1, "Duplicate table row border exception")
                val options = exceptions.singleOrNull() ?: return@map null
                source.current = options
                attributes(options, emptySet())
                options.one("shd")?.let { shading ->
                    children(options, setOf("shd"))
                    source.current = shading
                    attributes(shading, setOf("val", "color", "fill"))
                    children(shading, emptySet())
                    check(modernTableAlignment && depth == 0 && !fields && !regions.active &&
                        shading.value("val") == "clear" && shading.value("color") == "auto" && shading.value("fill") == "auto" &&
                        shading.children.filterIsInstance<XmlText>().all { it.text.isBlank() },
                        "Only neutral automatic row shading is qualified")
                    return@map null
                }
                options.one("tblLook")?.let { look ->
                    children(options, setOf("tblLook"))
                    source.current = look
                    val flags = setOf("firstRow", "lastRow", "firstColumn", "lastColumn", "noHBand", "noVBand")
                    attributes(look, flags + "val")
                    children(look, emptySet())
                    check(!regions.active && look.value("val") in setOf(null, "0000") &&
                        flags.all { look.value(it) in setOf(null, "0", "false", "off") } &&
                        look.children.filterIsInstance<XmlText>().all { it.text.isBlank() },
                        "A row table-look exception requires an inactive mask and no conditional table styles")
                    return@map null
                }
                if (options.one("jc") != null) {
                    children(options, setOf("jc"))
                    val justification = requireNotNull(options.one("jc"))
                    source.current = justification
                    attributes(justification, setOf("val"))
                    children(justification, emptySet())
                    check(justification.value("val") == "left" && sharedCenteredRowGrid,
                        "Row justification requires one complete centered automatic grid")
                    return@map null
                }
                children(options, setOf("tblBorders"))
                val edges = options.one("tblBorders") ?: reject("A table row exception needs a border declaration")
                attributes(edges, emptySet())
                children(edges, borderNames.toSet())
                source.current = edges
                if (suppressBandGrid && row in suppressedBandRows) {
                    edges.elements().forEach { edge ->
                        WordTableBorders.read(edge, themeColors) { origin, message -> source.current = origin; reject(message) }
                    }
                    return@map null
                }
                if (legacyMixedFixedGrid && WordTableBorders.legacyRowExceptionIsRedundant(edges, row,
                        row === rowNodes.first(), row === rowNodes.last(), requireNotNull(tableBorders["insideH"]),
                        requireNotNull(tableBorders["top"]), themeColors) { origin, message -> source.current = origin; reject(message) })
                    return@map null
                check(depth == 0 && !fields && position == null && !naturalWidths && border != null &&
                    edges.elements().map { it.name.localPart }.toSet() == borderNames.toSet() &&
                    edges.elements().size == borderNames.size && edges.elements().all { it.value("val") == "single" },
                    "Row border exceptions need one complete stroke on a flat body table")
                val strokes = edges.elements().map { edge ->
                    val paint = WordTableBorders.read(edge, themeColors) { origin, message -> source.current = origin; reject(message) }
                    ranked(requireNotNull(paint), edge)
                }.distinct()
                check(strokes.size == 1, "Row border exceptions require one uniform stroke")
                strokes.single()
            }
            val rowExceptionBorders = rowBorderOverrides.any { it != null }
            val savedAutomaticGridEligible = automaticLayout && !naturalWidths && !fields && depth == 0 &&
                position == null && !regions.active && alignment == PdfTableAlignment.LEFT &&
                tableWidth?.value("type") == "auto" && border != null
            val automaticOmissionGrid = savedAutomaticGridEligible &&
                WordTableWidths.matchesSavedAutomaticGrid(rowNodes, widths, withOmission = true)
            val legacyBorderlessOmissionGrid = compatibilityModes.singleOrNull()?.value("val") in setOf("11", "12") &&
                automaticLayout && !fields && depth == 0 && position == null && !regions.active && headerCount == 0 &&
                alignment == PdfTableAlignment.LEFT && tableWidth?.value("type") == "auto" && tableWidth.value("w") == "0" &&
                tableBorders.values.all { it == null } && WordTableWidths.matchesLegacyBorderlessOmissions(rowNodes, widths)
            val automaticShortSpanGrid = savedAutomaticGridEligible &&
                WordTableWidths.matchesSavedAutomaticGrid(rowNodes, widths, withOmission = false)


            val sparseStrokes by lazy { tableBorders.mapValues { (side, value) -> value?.let { ranked(it, declarations[side]) } } }

            val outlineSides = setOf("top", "left", "bottom", "right")
            val uniformTableOutline = tableBorders["top"]?.takeIf { stroke ->
                sparseBorders && outlineSides.all { tableBorders[it] == stroke } &&
                    tableBorders["insideH"] == null && tableBorders["insideV"] == null
            }

            val repeatedSingleColumnOutline = uniformTableOutline != null && depth == 0 && !fields &&
                !automaticLayout && modernTableAlignment && position == null && !regions.active &&
                alignment == PdfTableAlignment.LEFT && widths.size == 1 && savedFixedWidths

            fun tableCellEdges(rowIndex: Int, column: Int, span: Int): PdfCellBorders = PdfCellBorders(
                sparseStrokes[if (rowIndex == 0) "top" else "insideH"],
                sparseStrokes[if (column + span == widths.size) "right" else "insideV"],
                sparseStrokes[if (rowIndex == rowNodes.lastIndex) "bottom" else "insideH"],
                sparseStrokes[if (column == 0) "left" else "insideV"],
            )

            val fallbackStroke by lazy { border?.let { value ->
                if (doubleTableBorder != null) return@let PdfEdgeStroke(value).withLineStyle(PdfLineStyle.DOUBLE)
                val declarationsInUse = declarations.values.filter { it.value("val") in setOf("single", "outset", "inset") }
                check(declarationsInUse.map(WordTableBorders::borderNumber).distinct().size <= 1,
                    "Mixed border rankings on a uniform table cannot be inferred")
                ranked(value, declarationsInUse.firstOrNull())
            } }
            val fallbackBorders by lazy { PdfCellBorders(fallbackStroke, fallbackStroke, fallbackStroke, fallbackStroke) }

            val unmergedBandRows by lazy {
                rowNodes.none { row -> row.elements().filter { it.name == javax.xml.namespace.QName(word, "tc") }
                    .any { cell -> cell.one("tcPr")?.one("vMerge") != null } }
            }
            val passiveStyledInnerRules by lazy {
                styledHorizontalRules && unmergedBandRows &&
                    (directEdges + tableStyles.flatMap { style ->
                        style.descendants().filter { it.name.namespaceURI == word && it.name.localPart == "tcBorders" }
                            .flatMap { it.elements().asSequence() }.toList()
                    }).none { edge ->
                        edge.name.localPart in setOf("left", "right", "insideH", "insideV") && edge.value("val") != "nil"
                    }
            }

            fun readCellBorders(node: XmlElement, inherited: PdfCellBorders = fallbackBorders): PdfCellBorders {
                val perimeter = setOf("top", "right", "bottom", "left")
                val inactiveInside = depth == 0 && regions.hasInactiveInsideHorizontalBorder(node) && unmergedBandRows
                val passiveInnerEdges = if (passiveStyledInnerRules) regions.passiveSingleRowInnerEdges(node) else emptySet()
                val bandEdges = if (inactiveInside && !fields && position == null) regions.redundantHorizontalBandEdges(node) else emptySet()
                attributes(node, emptySet())
                children(node, perimeter + passiveInnerEdges + bandEdges + if (inactiveInside) setOf("insideH") else emptySet())

                fun stroke(name: String): PdfEdgeStroke? {
                    val edge = node.one(name) ?: return when (name) { "top" -> inherited.top; "right" -> inherited.right; "bottom" -> inherited.bottom; else -> inherited.left }
                    if (edge.value("val") == "dashed") {
                        source.current = edge
                        check(dashedTable && edge in dashedEdges, "Dashed borders require direct cells whose widths match the saved table grid")
                        val fitted = WordTableBorders.dashedCell(edge) { origin, message -> source.current = origin; reject(message) }
                        return ranked(fitted, edge, requireNotNull(edge.value("sz")).toInt() / 8f).withLineStyle(PdfLineStyle.DASHED)
                    }
                    WordTableBorders.compoundStyle(edge)?.let { style ->
                        source.current = edge
                        check(compoundTable, "Compound named borders are supported only on direct body cells")
                        val fitted = WordTableBorders.compoundCell(edge, style) { origin, message -> source.current = origin; reject(message) }
                        val originalWidth = requireNotNull(edge.value("sz")).toInt() / 8f
                        return ranked(fitted, edge, originalWidth).withLineStyle(style)
                            .withJoinedCompoundCorner(edge in joinedCompoundEdges)
                    }
                    val stroke = WordTableBorders.read(edge, themeColors) { origin, message -> source.current = origin; reject(message) }
                    if (WordTableBorders.borderNumber(edge) > 1) hasRaisedCellBorders = true
                    return if (edge.value("val") == "none") fallbackStroke else stroke?.let { ranked(it, edge) }
                }

                return PdfCellBorders(stroke("top"), stroke("right"), stroke("bottom"), stroke("left"))
            }

            val headerFlags = mutableListOf<Boolean>()
            val rowHeights = mutableListOf<WordRowHeights.Height?>()
            val continuations = mutableMapOf<Int, Pair<PdfParagraph, Float>>()
            val rowPaddings = mutableListOf<Pair<Float, Float>>()
            val omissions = mutableListOf<Pair<Int, Int>>()
            var tableWidthFloor: Float? = null
            data class CellSpec(
                val blocks: List<PdfBlock>, val background: PdfColor?, val span: Int, val alignment: PdfVerticalAlignment,
                var borders: PdfCellBorders?, val preferredWidth: PdfPreferredWidth?, val protectPreferredWidth: Boolean,
                val keepContentUnbroken: Boolean,
                val sourceMargins: PdfMargins, val declaredMargins: PdfMargins?, val omittedEndMark: XmlElement?,
                val hiddenEmptyOrigin: Boolean,
                val direction: PdfCellTextDirection,
                var margins: PdfMargins? = declaredMargins, var rows: Int = 1,
                val continuationSideBorders: MutableList<PdfCellBorders> = mutableListOf(),
            )
            val specs = mutableListOf<Pair<List<CellSpec>, Boolean>>()

            fun readSourceRows() {
                var previous = mapOf<Int, CellSpec>()
                val events = table.elements().iterator()

                fun bookmarksBefore(row: XmlElement? = null) {
                    for (event in events) {
                        if (event === row) return
                        if (event.name.localPart == "bookmarkEnd") finishBookmark(event, tableEnding = true)
                    }
                }

                for ((rowIndex, row) in rowNodes.withIndex()) {
                    bookmarksBefore(sourceRows[rowIndex])
                    source.current = row
                    children(row, setOf("trPr", "tc", "tblPrEx"))
                    val rowProperties = row.one("trPr")
                    rowProperties?.let { children(it, setOf("cantSplit", "tblHeader", "trHeight", "jc",
                        "gridBefore", "gridAfter", "wBefore", "wAfter")) }
                    val (leading, trailing) = WordTableOmittedGrid.read(rowProperties, widths,
                        allowTrailingPercentage = !automaticLayout && depth == 0 && !fields && tableWidth?.value("type") == "pct") { origin, message ->
                        source.current = origin
                        reject(message)
                    }
                    if (leading + trailing > 0) {
                        source.current = rowProperties ?: row
                        val bottomRule = bottomOnly && !fields && position == null && regions.supportsOmittedColumns(leading, trailing)
                        check(automaticOmissionGrid || legacyBorderlessOmissionGrid ||
                            !automaticLayout && depth == 0 && (!sparseBorders || bottomRule),
                            "Omitted Word columns require a qualified top-level table grid")
                    }
                    omissions += leading to trailing
                    val lastColumn = widths.size - trailing
                    rowProperties?.one("jc")?.let { property ->
                        val rowAlignment = WordTableAlignment.read(property) { origin, message -> source.current = origin; reject(message) }
                        source.current = property
                        check(rowAlignment == alignment, "Table row alignment differs from the effective table alignment")
                    }
                    rowHeights += rowProperties?.one("trHeight")?.let { node ->
                        WordRowHeights.read(node) { origin, message -> source.current = origin; reject(message) }
                    }

                    fun enabled(node: XmlElement): Boolean = when (node.value("val")) { null, "1", "true" -> true; "0", "false" -> false; else -> reject("Invalid row toggle") }

                    val allowSplit = rowProperties?.one("cantSplit")?.let { !enabled(it) } ?: true
                    headerFlags += rowProperties?.one("tblHeader")?.let(::enabled) == true
                    val cells = mutableListOf<CellSpec>()
                    val marginInputs = mutableListOf<PdfMargins>()
                    val active = mutableMapOf<Int, CellSpec>()
                    var column = leading
                    for (cell in row.elements().filter { it.name.localPart == "tc" }) {
                        children(cell, setOf("tcPr", "p", "tbl"))
                        val cp = cell.one("tcPr") ?: reject("Explicit cell properties required")
                        children(cp, setOf("tcW", "shd", "gridSpan", "vMerge", "vAlign", "tcBorders", "tcMar", "noWrap", "hideMark", "textDirection"))
                        val direction = cp.one("textDirection")?.let { control ->
                            attributes(control, setOf("val")); children(control, emptySet())
                            check(control.children.filterIsInstance<XmlText>().all { it.text.isBlank() }, "Invalid table cell text direction")
                            when (control.value("val")) {
                                "lrTb", "tb" -> PdfCellTextDirection.HORIZONTAL
                                "btLr", "lr" -> {
                                    check(!fields && depth == 0 && !automaticLayout && position == null,
                                        "Rotated table cells require a fixed ordinary body table")
                                    PdfCellTextDirection.BOTTOM_TO_TOP
                                }
                                else -> reject("Unsupported table cell text direction")
                            }
                        } ?: PdfCellTextDirection.HORIZONTAL
                        val span = cp.one("gridSpan")?.let { attributes(it, setOf("val")); number(it.value("val")).toInt() } ?: 1
                        check(span in 1..(lastColumn - column), "Invalid grid span")
                        val cellStyles = regions.layers(rowIndex, column, span)
                        val uniformHorizontalRegion = regions.active && span > 1 && depth == 0 && !fields &&
                            position == null && (modernTableAlignment || legacyStyledPercentageGrid) && (column until column + span).all { slot ->
                                regions.layers(rowIndex, slot) == cellStyles
                            }
                        val centeredVerticalCell = centeredCompleteHeading && centeredSavedSpanningGrid && span == 1
                        check(!regions.active || (cp.one("vMerge") == null || centeredVerticalCell) &&
                            (span == 1 || centeredMergedEdges || centeredCompleteHeading && rowIndex == 0 && span == widths.size ||
                                bottomOnly && regions.supportsHorizontalSpans() || uniformHorizontalRegion),
                            "Merged conditional table regions are not qualified")
                        val cellProperties = cellStyles.mapNotNull { it.one("tcPr") } + cp
                        val marginDeclarations = cellProperties.mapNotNull { it.one("tcMar") }
                        val effectiveMargins = WordCellMargins.resolve(marginDeclarations, padding) { origin, message ->
                            source.current = origin
                            reject(message)
                        }
                        marginInputs += effectiveMargins
                        val edgePolicies = cellProperties.mapNotNull { it.one("tcBorders") }
                        if (rowExceptionBorders) {
                            source.current = cell
                            val competingBorders = rowBorderOverrides[rowIndex] != null && edgePolicies.isNotEmpty()
                            check(!competingBorders && cp.one("vMerge") == null && leading == 0 && (trailing == 0 || automaticOmissionGrid) &&
                                cell.elements().none { it.name.localPart == "tbl" },
                                "Row border exceptions require complete non-nested rows without competing cell borders")
                        }
                        if (compoundTable) {
                            source.current = cell
                            val direct = cp.one("tcBorders")
                            for (edge in direct?.elements().orEmpty().filter { WordTableBorders.compoundStyle(it) != null }) {
                                source.current = edge
                                check((edge.name.localPart != "top" || rowIndex == 0) &&
                                    (edge.name.localPart != "bottom" || rowIndex == rowNodes.lastIndex),
                                    "Horizontal compound cell borders are qualified at the table outline")
                            }
                            check(cp.one("vMerge") == null && cell.elements().none { it.name.localPart == "tbl" } &&
                                leading == 0 && trailing == 0 &&
                                edgePolicies.filter { it !== direct }.none { policy ->
                                    policy.elements().any { WordTableBorders.compoundStyle(it) != null }
                                }, "Compound cell borders require horizontal spans, complete rows and direct edges")
                        }
                        fun resolveCellBorders(): PdfCellBorders? {
                            val declaredCellBorders = if (edgePolicies.isEmpty() && !compoundTable) null else
                                edgePolicies.fold(fallbackBorders) { inherited, node -> readCellBorders(node, inherited) }
                            val rowStroke = rowBorderOverrides[rowIndex]
                            return if (suppressBandGrid) null else if (doubleTableBorder != null) {
                                source.current = cell
                                check(edgePolicies.isEmpty(), "Double table borders require no competing cell borders")
                                fallbackBorders
                            } else if (rowStroke != null) PdfCellBorders(rowStroke, rowStroke, rowStroke, rowStroke)
                                else if (compoundTable) declaredCellBorders else if (sparseBorders) {
                                source.current = cell
                                val horizontalEdges = bottomOnly && edgePolicies.all { policy ->
                                    policy.elements().all { edge -> edge.name.namespaceURI == word &&
                                        edge.name.localPart in setOf("top", "bottom") && edge.value("val") == "single" }
                                } && listOfNotNull(declaredCellBorders?.top, declaredCellBorders?.bottom).all {
                                    it.border.width == tableBorders["bottom"]?.width
                                }
                                val styleBorders = cellStyles.mapNotNull { layer -> layer.one("tcPr")?.one("tcBorders")?.let { layer to it } }
                                val matchingStyleOutline = uniformTableOutline != null && cp.one("gridSpan") == null &&
                                    cp.one("tcBorders") == null && styleBorders.all { (layer, _) ->
                                        layer.name.localPart == "style" || layer.value("type") in setOf("wholeTable", "band1Horz", "band2Horz")
                                    } && edgePolicies.all { policy ->
                                        policy.elements().all { edge ->
                                            edge.name.namespaceURI == word && edge.name.localPart in outlineSides && edge.value("val") == "single"
                                        }
                                    } && declaredCellBorders?.let { edges ->
                                        listOfNotNull(edges.top, edges.left, edges.bottom, edges.right).all { it.border == uniformTableOutline }
                                    } == true
                                val bandBottom = multiBandRule && edgePolicies.all { policy -> policy.elements().all { edge ->
                                    edge.name.namespaceURI == word && edge.name.localPart == "bottom"
                                } }
                                val direct = cp.one("tcBorders")
                                val bandRepeatedTop = multiBandRule && direct != null &&
                                    edgePolicies.filter { it !== direct }.all { policy -> policy.elements().all { edge ->
                                        edge.name == javax.xml.namespace.QName(word, "bottom")
                                    } } &&
                                    declaredCellBorders?.top?.border == tableBorders["top"] &&
                                    direct.elements().all { edge -> edge.name.namespaceURI == word &&
                                        (edge.name.localPart == "top" && edge.value("val") == "single" ||
                                            edge.name.localPart == "bottom" && edge.value("val") == "nil")
                                    }
                                val redundantOutline = repeatedSingleColumnOutline && direct != null &&
                                    edgePolicies.size == 1 && declaredCellBorders?.let { edges ->
                                        direct.elements().all { edge ->
                                            edge.value("val") == "single" && when (edge.name.localPart) {
                                                "top" -> rowIndex == 0 && edges.top?.border == uniformTableOutline
                                                "bottom" -> rowIndex == rowNodes.lastIndex && edges.bottom?.border == uniformTableOutline
                                                "left" -> edges.left?.border == uniformTableOutline
                                                "right" -> edges.right?.border == uniformTableOutline
                                                else -> false
                                            }
                                        }
                                    } == true
                                val independentStroke = (directCellEdgeGrid || dashedTable) && direct != null &&
                                    edgePolicies.size == 1 && edgePolicies.single() === direct &&
                                    direct.elements().all { edge ->
                                        edge.value("val") in setOf("single", "dashed", "nil") ||
                                            edge.value("val") == "none" && edge.value("sz") in setOf(null, "0")
                                    }

                                val uniformDirectHorizontal = uniformSparseGrid && direct != null &&
                                    edgePolicies.size == 1 && edgePolicies.single() === direct && direct.elements().all { edge ->
                                        edge.name.localPart in setOf("top", "bottom") && edge.value("val") == "single"
                                    } && listOfNotNull(declaredCellBorders?.top, declaredCellBorders?.bottom).all {
                                        it.border == tableBorders["top"]
                                    }
                                val uniformMergedCell = uniformSparseGrid && (edgePolicies.isEmpty() ||
                                    cp.one("vMerge") == null && uniformDirectHorizontal)
                                val floatingCellEdges = floatingHorizontalRules && direct != null &&
                                    edgePolicies.singleOrNull() === direct && declaredCellBorders?.let { edges ->
                                        edges.left == null && edges.right == null && listOfNotNull(edges.top, edges.bottom).all {
                                            it.lineStyle == PdfLineStyle.SOLID && it.border in tableBorders.values
                                        }
                                    } == true
                                val centeredCellEdges = centeredMergedEdges && edgePolicies.all { policy ->
                                    policy.elements().all { edge -> edge.name.namespaceURI == word &&
                                        edge.name.localPart in outlineSides && edge.value("val") in setOf("single", "nil", "none") }
                                } && declaredCellBorders?.let { edges ->
                                    listOfNotNull(edges.top, edges.left, edges.bottom, edges.right).all { stroke ->
                                        stroke.lineStyle == PdfLineStyle.SOLID && stroke.border.color == tableBorders["top"]?.color &&
                                            stroke.border.width in .5f.. .75f
                                    }
                                } != false
                                val legacyDirectEdges = legacyMixedFixedGrid && direct != null && edgePolicies.size == 1 &&
                                    edgePolicies.single() === direct && direct.elements().all {
                                        it.name.namespaceURI == word && it.name.localPart in outlineSides && it.value("val") == "single"
                                    } && declaredCellBorders?.let { edges ->
                                        listOfNotNull(edges.top, edges.left, edges.bottom, edges.right).all {
                                            it.border.color == tableBorders["top"]?.color && it.border.width in .5f..1.5f
                                        }
                                    } == true
                                val styledHorizontalCell = passiveStyledInnerRules && declaredCellBorders?.let { edges ->
                                    edges.left == null && edges.right == null &&
                                        listOfNotNull(edges.top, edges.bottom).all { it.lineStyle == PdfLineStyle.SOLID }
                                } != false
                                check(savedSpanningOutline || uniformMergedCell || centeredCellEdges || styledHorizontalCell ||
                                    legacyMixedFixedGrid && (edgePolicies.isEmpty() || legacyDirectEdges) ||
                                    cp.one("vMerge") == null && cell.elements().none { it.name.localPart == "tbl" } &&
                                    (horizontalEdges || matchingStyleOutline || bandBottom || bandRepeatedTop || independentStroke || floatingCellEdges || redundantOutline ||
                                        (legacyOutlineGrid || cp.one("gridSpan") == null) && declaredCellBorders == null),
                                    "Independent table edges with merged, nested or custom-bordered cells are not qualified")
                                val inherited = tableCellEdges(rowIndex, column, span)
                                val overridingEdges = when {
                                    horizontalEdges || bandBottom || bandRepeatedTop -> declaredCellBorders
                                    matchingStyleOutline -> {
                                        // Under a uniform table outline, Word applies horizontal band lines across the row.
                                        // Cell-side styles do not introduce an interior vertical edge without an insideV line.
                                        val bands = styleBorders.filter { (layer, _) -> layer.value("type") in setOf("band1Horz", "band2Horz") }
                                        bands.fold(PdfCellBorders()) { chosen, (_, declaration) -> readCellBorders(declaration, chosen) }
                                    }
                                    else -> null
                                }
                                when {
                                    centeredCellEdges || styledHorizontalCell ->
                                        edgePolicies.fold(inherited) { edges, policy -> readCellBorders(policy, edges) }
                                    independentStroke || uniformDirectHorizontal || legacyDirectEdges || floatingCellEdges ||
                                        savedSpanningOutline && direct != null ->
                                        readCellBorders(requireNotNull(direct), inherited)
                                    overridingEdges != null -> inherited.copy(
                                        top = overridingEdges.top ?: inherited.top, bottom = overridingEdges.bottom ?: inherited.bottom)
                                    else -> inherited
                                }
                            } else declaredCellBorders?.takeUnless {
                                cellMargins == null && it == fallbackBorders && (suppressGrid || border == null ||
                                    edgePolicies.none { policy -> policy.elements().any { it.value("val") == "none" } })
                            }
                        }

                        val cellBorders = resolveCellBorders()
                        // Explicit horizontal padding cannot place text inside a visible border's inner half.
                        val leftInset = (cellBorders?.left?.border?.width ?: if (cellBorders == null) border?.width ?: 0f else 0f) / 2
                        val rightInset = (cellBorders?.right?.border?.width ?: if (cellBorders == null) border?.width ?: 0f else 0f) / 2
                        val physicalMargins = effectiveMargins.copy(
                            left = if (independentPhysicalEdges || marginDeclarations.any { it.one("left") != null })
                                maxOf(effectiveMargins.left, leftInset) else effectiveMargins.left,
                            right = if (independentPhysicalEdges || marginDeclarations.any { it.one("right") != null })
                                maxOf(effectiveMargins.right, rightInset) else effectiveMargins.right)
                        val ownMargins = physicalMargins.takeUnless { it == padding }
                        val alignment = cellProperties.mapNotNull { it.one("vAlign") }.lastOrNull()?.let { node ->
                            attributes(node, setOf("val")); children(node, emptySet())
                            when (node.value("val")) { "top" -> PdfVerticalAlignment.TOP; "center" -> PdfVerticalAlignment.CENTER; "bottom" -> PdfVerticalAlignment.BOTTOM; else -> reject("Unsupported cell vertical alignment") }
                        } ?: PdfVerticalAlignment.TOP
                        val cellWidth = cp.one("tcW")
                        var preferredCellWidth = if (automaticLayout || legacyFixedPercentageGrid) preferredWidth(cellWidth) else null
                        if (centeredSavedFit || savedPercentageCellGrid || centeredCompleteHeading &&
                            (fittedCenteredSpan || centeredSavedSpanningGrid && cellWidth?.value("type") == "auto")) {
                            preferredCellWidth = PdfPreferredWidth.points(widths.subList(column, column + span).sum())
                        }
                        var keepContentUnbroken = false
                        val protectPreferredWidth = cp.one("noWrap")?.let { node ->
                            val enabled = WordTableWidths.cellToggle(node) { origin, message -> source.current = origin; reject(message) }
                            if (!enabled || !automaticLayout) return@let false
                            source.current = node
                            if (cellWidth?.value("type") in setOf(null, "pct", "auto")) {
                                check(depth == 0 && !fields && !naturalWidths && span == 1 && cp.one("vMerge") == null &&
                                    position == null && modernTableAlignment && cell.elements().all { it.name.localPart in setOf("tcPr", "p") },
                                    "Unbroken percentage and automatic cell content requires a top-level unmerged body cell")
                                keepContentUnbroken = true
                                return@let false
                            }
                            val physical = preferredCellWidth?.points
                            check(depth == 0 && cp.one("vMerge") == null && physical != null && physical > 0f,
                                "Cell no-wrap in automatic tables requires a positive physical width and a top-level unmerged row")
                            if (span == 1) true else {
                                check((preferredTableWidth?.points ?: 0f) > 0f,
                                    "Spanning cell no-wrap requires a physically preferred table")
                                if (span < widths.size) {
                                    check(!fields && modernTableAlignment && position == null,
                                        "Partially spanning no-wrap requires an ordinary modern body table")
                                    return@let true
                                }
                                tableWidthFloor = maxOf(tableWidthFloor ?: 0f, requireNotNull(physical))
                                // The span protects the table as a whole; do not distribute its preference again.
                                preferredCellWidth = null
                                false
                            }
                        } ?: false
                        if (naturalWidths) automaticDimension(cellWidth ?: reject("Missing cell width"))
                        else if (!automaticLayout && cellWidth == null) {
                            val savedWidth = savedFixedWidths && span == 1 && cp.one("vMerge") == null
                            check(independentPhysicalEdges || fixedNestedMargins || savedWidth, "Missing cell width")
                        } else if (!automaticLayout && !legacyFixedPercentageGrid && modernFixedPercentageGrid == null) {
                            val preferred = dimension(requireNotNull(cellWidth))
                            val declared = widths.subList(column, column + span).sum()
                            val difference = declared - preferred
                            // Word retains the fixed outer edge when the last cell's preferred width is slightly smaller.
                            val roundedFinalCell = depth == 0 && !fields && trailing == 0 &&
                                tableWidth?.value("type") == "dxa" && column + span == widths.size &&
                                difference > 0f && difference <= 3f / 20f + .001f
                            // An exact full-width row also establishes the outer edge of a fixed page-band grid.
                            val roundedBandEnd = rowIndex == 0 && leading == 0 && trailing == 0 && span == 1 &&
                                cp.one("vMerge") == null && column == widths.lastIndex &&
                                difference > 0f && difference <= 3f / 20f + .001f && fixedBandGridConfirmedBySpanningRow
                            // A last row spanning the complete established fixed grid cannot shrink that grid.
                            val narrowerFullSpan = difference > 0f && rowIndex == rowNodes.lastIndex &&
                                span == widths.size && cp.one("vMerge") == null && establishedFixedGrid
                            check(kotlin.math.abs(difference) < .01f || roundedFinalCell || roundedBandEnd || roundedStoredGrid ||
                                narrowerFullSpan || proportionalFixedGrid,
                                "Inconsistent cell width")
                        }
                        val background = cellProperties.mapNotNull { it.one("shd") }.lastOrNull()?.let(themeColors::cellFill)
                        val hideMark = cp.one("hideMark")?.takeIf { node ->
                            WordTableWidths.cellToggle(node) { origin, message -> source.current = origin; reject(message) }
                        }
                        val allowCellPictures = fields && depth == 0 && rowNodes.size == 1 &&
                            (column == 0 || reverseBandGrid && column == widths.lastIndex) &&
                            span == 1 && cp.one("vMerge") == null && alignment == PdfVerticalAlignment.TOP
                        val allowCellRectangle = !fields && depth == 0 && position == null && span == 1 && cp.one("vMerge") == null &&
                            alignment == PdfVerticalAlignment.TOP && hideMark == null && cp.one("textDirection") == null
                        val sourceBlocks = cell.elements().filter { it.name.localPart != "tcPr" }
                        val plainEastAsianCell = !fields && depth == 0 && wordCompatibilityMode in setOf("14", "15") &&
                            position == null && cp.one("vMerge") == null &&
                            (alignment == PdfVerticalAlignment.TOP ||
                                alignment == PdfVerticalAlignment.CENTER && span == 1 && hideMark != null) &&
                            (hideMark != null || span > 1) && cp.one("textDirection") == null &&
                            sourceBlocks.all { it.name == QName(word, "p") && it.descendants().none { descendant ->
                                descendant.name.localPart in setOf("drawing", "pict", "object")
                            } }
                        val horizontalJapaneseGridCell = characterGrid != null && !automaticLayout && depth == 0 && position == null &&
                            alignment == PdfVerticalAlignment.CENTER && (span == 1 || savedCharacterTableGrid) &&
                            (cp.one("vMerge") == null || span == 1 && savedCharacterTableGrid && cp.one("vMerge")?.value("val") == "restart") &&
                            cp.one("textDirection") == null && sourceBlocks.isNotEmpty() && sourceBlocks.all { paragraph ->
                                val justification = paragraph.one("pPr")?.one("jc")?.value("val")
                                paragraph.name == QName(word, "p") &&
                                    (justification in setOf(null, "both", "right") || sourceBlocks.size == 1 && justification == "center")
                            }
                        val centeredNaturalGridLabel = savedCharacterTableGrid && sourceBlocks.singleOrNull()?.one("pPr")?.let {
                            it.one("jc")?.value("val") == "center" && it.one("spacing")?.let { spacing ->
                                spacing.value("lineRule") == "atLeast" && spacing.value("line") == "0"
                            } == true
                        } == true
                        // Word retains the horizontal character grid in these naturally spaced cells.
                        val cellLineGrid = sectionGrid.takeIf {
                            formatting.lineGridInTables &&
                                !(horizontalJapaneseGridCell && (sourceBlocks.size > 1 || centeredNaturalGridLabel))
                        }
                        val spanningEastAsianText = !fields && depth == 0 && wordCompatibilityMode in setOf("14", "15") && position == null &&
                            span > 1 && span == widths.size && cp.one("vMerge") == null && alignment == PdfVerticalAlignment.TOP &&
                            cp.one("textDirection") == null && sourceBlocks.all { it.name == QName(word, "p") }
                        val blocks = sourceBlocks.flatMapIndexed { blockIndex, child ->
                            when (child.name.localPart) {
                                "p" -> {
                                    val floatingFrameHost = position?.value("vertAnchor") == "text" && horizontalAnchor == null &&
                                        floatingOffset == null && !automaticLayout && column == 0 && rowHeights.last()?.exact == true &&
                                        sourceBlocks.size == 1
                                    val frame = if (!fields && !frameTable && depth == 0 && (position == null || floatingFrameHost) &&
                                        headerCount == 0 && span == 1 && cp.one("vMerge") == null &&
                                        cp.one("textDirection") == null && hideMark == null && alignment == PdfVerticalAlignment.TOP &&
                                        characterGrid == null) cellFrameRun(child) else null
                                    val host = frame?.let { (run, _) ->
                                        XmlElement(child.name, child.attributes, child.namespaces).also { plain ->
                                            plain.children.addAll(child.children.filterNot { it === run })
                                            provenance[plain] = provenance[child] ?: activePart
                                            source.alias(plain, child)
                                            numbering.alias(child, plain)
                                            neighbors[plain] = neighbors[child] ?: (null to null)
                                        }
                                    } ?: child
                                    val emptyCharacterGridCell = characterGrid != null && !automaticLayout && !fields &&
                                        depth == 0 && position == null && cp.one("textDirection") == null &&
                                        host.elements().all { it.name == QName(word, "pPr") }
                                    val resolvedHost = (if (fields) readBandCellParagraph(host, partRelations, cellStyles,
                                        allowCellPictures && (!reverseBandGrid || blockIndex == 0), paragraphRelativePicture = reverseBandGrid)
                                        else readBodyCellParagraph(host, partRelations, cellStyles,
                                            allowRectangle = allowCellRectangle,
                                            mergedContinuation = depth == 0 && modernTableAlignment && cp.one("vMerge")?.let {
                                                it.value("val") in setOf(null, "continue")
                                            } == true, lineGrid = cellLineGrid,
                                            allowPicture = depth == 0 && position == null && cp.one("vMerge") == null &&
                                                cp.one("textDirection") == null,
                                            cellContentPictureAnchors = cellContentAnchors.takeIf { depth == 0 && position != null &&
                                                horizontalAnchor == null && floatingOffset == null && cp.one("vMerge") == null &&
                                                cp.one("textDirection") == null },
                                            allowWrappedPicture = column == 0 && blockIndex == 0 && hideMark == null,
                                            characterGrid = characterGrid,
                                            allowEastAsianText = (allowCellRectangle || spanningEastAsianText || plainEastAsianCell ||
                                                horizontalJapaneseGridCell || emptyCharacterGridCell) && cp.one("noWrap") == null,
                                            legacyEastAsianFullRow = spanningEastAsianText && wordCompatibilityMode == "14", frameTableCell = frameTable)).let { paragraph ->
                                        val ordinaryText = cp.one("noWrap") == null && paragraph.format.textDirection == null
                                        val savedGridWrapping = automaticLayout && !fields && modernTableAlignment && rowNodes.size == 1 &&
                                            properties.one("tblInd") != null && preferredTableWidth?.points?.let {
                                                kotlin.math.abs(it - widths.sum()) <= 2f
                                            } == true && span == 1 && cp.one("vMerge") == null && ordinaryText
                                        val fixedWrapping = !automaticLayout && (!fields || ordinaryText)
                                        val fixedFrameWrapping = frameTable && fixedWrapping && ordinaryText
                                        val wrapped = paragraph.withLongWordBreaking(fixedFrameWrapping || depth == 0 && (fixedWrapping || savedGridWrapping))
                                        val resolved = if (savedGothicLabelGrid) wrapped.withExplicitLineBreaksOnly(true) else wrapped
                                        if (depth == 0 && !fields && span == 1 && cp.one("vMerge") == null) {
                                            // The first cell controls row keep-with-next. A single empty paragraph in a
                                            // later cell of an indivisible row has no successor within its own cell.
                                            val neutralKeep = !allowSplit && column > leading &&
                                                cell.elements().count { it.name.localPart != "tcPr" } == 1 &&
                                                resolved.anchoredImages.isEmpty() && resolved.lines.isEmpty() &&
                                                resolved.runs.all { it is PdfTextRun && it.text.isBlank() && it.navigation == null } &&
                                                resolved.endDestinations.isEmpty() && resolved.contents == null && resolved.listLabel == null
                                            resolved.copy(format = resolved.format.copy(keepLines = false, widowControl = false,
                                                keepWithNext = resolved.format.keepWithNext && !neutralKeep))
                                        } else resolved
                                    }
                                    val box = frame?.let { (_, node) ->
                                        if (floatingFrameHost) {
                                            source.current = child
                                            check(unprintedBand(listOf(resolvedHost)) && resolvedHost.background == null &&
                                                resolvedHost.borders == null && resolvedHost.lines.isEmpty() && resolvedHost.listLabel == null &&
                                                resolvedHost.endDestinations.isEmpty() && resolvedHost.anchoredImages.isEmpty(),
                                                "A floating table cell frame requires an unprinted owning paragraph")
                                        }
                                        readCellTextFrame(node, partRelations, floatingFrameHost).also {
                                            if (floatingFrameHost) cellContentAnchors.add(node.elements().single())
                                        }
                                    }
                                    listOfNotNull(resolvedHost, box)
                                }
                                "tbl" -> {
                                    val nestedPosition = child.one("tblPr")?.one("tblpPr")
                                    val blankHost = nestedPosition != null && !fields && depth == 0 && modernTableAlignment &&
                                        position == null && cp.one("vMerge") == null && cp.one("textDirection") == null &&
                                        hideMark == null && alignment == PdfVerticalAlignment.TOP &&
                                        sourceBlocks.count { it.name == QName(word, "tbl") } == 1 &&
                                        sourceBlocks.filterNot { it === child }.all { paragraph ->
                                            paragraph.name == QName(word, "p") &&
                                                paragraph.elements().all { it.name == QName(word, "pPr") }
                                        }
                                    val available = (widths.subList(column, column + span).sum() -
                                        effectiveMargins.left - effectiveMargins.right).takeIf { blankHost }
                                    listOf(readTable(child, partRelations, fields, depth + 1, available))
                                }
                                else -> reject("Unsupported cell block")
                            }
                        }.let { content ->
                            // Word's required empty cell-end paragraph after a nested table is a terminator,
                            // rather than another visible exact-height text line in this trial profile.
                            val last = content.lastOrNull()
                            if (content.size >= 2 && content[content.lastIndex - 1] is PdfTable && last is PdfParagraph &&
                                last.cellRectangle == null && last.runs.all { it is PdfTextRun && it.text.isBlank() }) content.dropLast(1) else content
                        }
                        val merge = cp.one("vMerge")?.let { attributes(it, setOf("val")); it.value("val") ?: "continue" }
                        var omittedEndMark: XmlElement? = null
                        var hiddenEmptyOrigin = false
                        val printable = if (hideMark != null) {
                            source.current = hideMark
                            val end = blocks.lastOrNull() as? PdfParagraph ?: reject("Cell end marks require a final paragraph")
                            val visible = end.runs.any { it is PdfTextRun && it.text.isNotBlank() }
                            val terminalBreak = end.runs.last() is PdfLineBreak
                            val ordinaryPrintedText = visible && !terminalBreak && end.format.textDirection == null
                            val printedMergeOrigin = merge == "restart" && ordinaryPrintedText &&
                                end.listLabel == null && end.runs.all { it is PdfTextRun } && blocks.dropLast(1).all { block ->
                                    block is PdfParagraph && block.format.textDirection == null && block.listLabel == null &&
                                        block.contents == null && block.anchoredImages.isEmpty() && block.lines.isEmpty() &&
                                        block.runs.all { it is PdfTextRun } && block.runs.any { it is PdfTextRun && it.text.isNotBlank() }
                                }
                            val plainEmptyMergeMarker = blocks.size == 1 && !visible &&
                                end.runs.all { it is PdfTextRun && it.text.isBlank() } && end.endDestinations.isEmpty() &&
                                end.listLabel == null && end.contents == null && end.background == null &&
                                end.borders == null && end.anchoredImages.isEmpty() && end.lines.isEmpty()
                            val emptyMergeOrigin = merge == "restart" && plainEmptyMergeMarker && !fields && end.format.textDirection == null
                            hiddenEmptyOrigin = emptyMergeOrigin
                            val emptyMergeContinuation = merge == "continue" && plainEmptyMergeMarker
                            check(depth == 0 && (merge == null || printedMergeOrigin || emptyMergeOrigin || emptyMergeContinuation),
                                "Omitting cell end marks in nested or unqualified vertically merged cells is unsupported")
                            val simpleLabel = end.listLabel == null || ordinaryPrintedText && end.runs.all { it is PdfTextRun }
                            check(simpleLabel && end.contents == null && end.runs.all {
                                it is PdfTextRun || it is PdfLineBreak || it is PdfTab && visible && it.navigation == null ||
                                    it is PdfNoteCall && ordinaryPrintedText && end.listLabel == null && it.navigation == null
                            } && (!terminalBreak || visible && end.endDestinations.isEmpty()),
                                "Omitting the end mark of this cell paragraph is not qualified")
                            if ((merge == null || emptyMergeOrigin) && end.runs.all { it is PdfTextRun && it.text.all { c -> c == ' ' } })
                                omittedEndMark = hideMark
                            // An explicit final soft break creates an empty line for the paragraph mark.
                            // An omitted mark removes that last line while earlier explicit breaks remain.
                            val content = if (terminalBreak) end.copy(runs = end.runs.dropLast(1)) else end
                            blocks.dropLast(1) + content.withMinimumLineStyle(null).withParagraphMarkStyle(null)
                        } else blocks
                        when (merge) {
                            "continue" -> {
                                source.current = cp.one("vMerge") ?: cp
                                val origin = previous[column] ?: reject("Vertical continuation has no origin")
                                check(origin.span == span, "Inconsistent vertical continuation span")
                                check(cp.one("textDirection") == null || origin.direction == direction,
                                    "Inconsistent text direction across vertically merged cells")
                                // Word paints the originating cell's fill over the merged rectangle.
                                val originSuppliesFill = depth == 0 && !fields && modernTableAlignment && position == null && !regions.active
                                if (!originSuppliesFill) {
                                    source.current = cp.one("shd") ?: cp
                                    check(origin.background == background, "Inconsistent vertical continuation shading")
                                }
                                source.current = cp.one("vMerge") ?: cp
                                val marker = blocks.singleOrNull() as? PdfParagraph
                                val passiveContinuationAlignment = (uniformSparseGrid || savedPercentageCellGrid) && marker != null &&
                                    marker.runs.all { it is PdfTextRun && it.text.isBlank() } && marker.background == null &&
                                    marker.borders == null && marker.lines.isEmpty() && marker.anchoredImages.isEmpty()
                                check(cp.one("vAlign") == null || origin.alignment == alignment || passiveContinuationAlignment,
                                    "Inconsistent vertical continuation alignment")
                                val initialBorders = origin.borders
                                val inheritedTop = initialBorders?.top?.border
                                val continuationTop = cellBorders?.top?.border
                                val boundedContinuation = depth == 0 && !fields && modernTableAlignment && automaticLayout &&
                                    preferredTableWidth?.percent == 100f && widths.size == 1 && rowNodes.size == 2 && rowIndex == 1 &&
                                    marker != null && hideMark == null && origin.alignment == PdfVerticalAlignment.TOP &&
                                    origin.blocks.all { it is PdfParagraph } && headerFlags.none { it } &&
                                    marker.endDestinations.isEmpty() && marker.listLabel == null && marker.contents == null &&
                                    marker.background == null && marker.borders == null && marker.lines.isEmpty() && marker.anchoredImages.isEmpty() &&
                                    inheritedTop != null && continuationTop != null && inheritedTop.color == continuationTop.color &&
                                    continuationTop.width >= inheritedTop.width && (continuationTop.width > inheritedTop.width || position != null) &&
                                    cellBorders.copy(top = initialBorders.top) == initialBorders
                                val printedEdges = listOfNotNull(initialBorders?.top, initialBorders?.left, initialBorders?.right,
                                    cellBorders?.bottom, cellBorders?.left, cellBorders?.right)
                                val compatibleSavedWidths = !automaticLayout || printedEdges.map { it.border }.distinct().size <= 1 ||
                                    (preferredTableWidth?.points != null || savedPercentageCellGrid) &&
                                    origin.preferredWidth?.points != null && preferredCellWidth?.points != null
                                val directExterior = originSuppliesFill && (border == null || compoundTable) && !sparseBorders && compatibleSavedWidths &&
                                    initialBorders != null && cellBorders != null && origin.sourceMargins == effectiveMargins
                                // Interior edges cannot interrupt a merged cell. The final bottom edge still prints.
                                val continuationEdges = cp.one("tcBorders")?.elements().orEmpty()
                                val hiddenInteriorTop = continuationEdges.singleOrNull()?.let { edge ->
                                    edge.name == QName(word, "top") && edge.attributes == mapOf(QName(word, "val") to "nil") &&
                                        edge.elements().isEmpty()
                                } == true && depth == 0 && !fields && !modernTableAlignment && layout == "fixed" &&
                                    position == null && !regions.active && !sparseBorders && !compoundTable &&
                                    edgePolicies.size == 1 && origin.declaredMargins == ownMargins &&
                                    origin.sourceMargins == effectiveMargins && initialBorders == null &&
                                    cellBorders == fallbackBorders.copy(top = null) && exactSpanningMergeGrid
                                val uniformContinuationEdges = originSuppliesFill && !sparseBorders && !compoundTable &&
                                    border != null && origin.sourceMargins == effectiveMargins &&
                                    continuationEdges.isNotEmpty() && continuationEdges.all { edge ->
                                        edge.name.localPart in setOf("top", "bottom") &&
                                            (edge.value("val") == "nil" || edge.name.localPart == "bottom" &&
                                                cellBorders?.bottom?.border == border)
                                    } && cellBorders?.left?.border == border && cellBorders.right?.border == border &&
                                    (initialBorders == null || initialBorders.copy(bottom = fallbackStroke) == fallbackBorders)
                                // An empty continuation with no margin declaration retains the merged origin's text inset.
                                val inheritsOriginMargins = savedSpanningOutline && ownMargins == null && origin.declaredMargins != null &&
                                    origin.sourceMargins.top == effectiveMargins.top && origin.sourceMargins.bottom == effectiveMargins.bottom &&
                                    marker != null && marker.runs.all { it is PdfTextRun && it.text.isBlank() } &&
                                    marker.endDestinations.isEmpty() && marker.listLabel == null && marker.contents == null &&
                                    marker.background == null && marker.borders == null && marker.lines.isEmpty() && marker.anchoredImages.isEmpty()
                                val sparseExterior = (uniformSparseGrid || legacyMixedFixedGrid || savedSpanningOutline) &&
                                    initialBorders != null && cellBorders != null &&
                                    (origin.sourceMargins == effectiveMargins || inheritsOriginMargins) && (legacyMixedFixedGrid ||
                                        initialBorders.left == cellBorders.left && initialBorders.right == cellBorders.right)
                                val emptyMergeExterior = depth == 0 && !fields && modernTableAlignment && position == null &&
                                    origin.hiddenEmptyOrigin && hideMark != null &&
                                    origin.sourceMargins == effectiveMargins && origin.declaredMargins == ownMargins &&
                                    initialBorders?.left != null && initialBorders.right != null && cellBorders?.bottom != null &&
                                    initialBorders.left == cellBorders.left && initialBorders.right == cellBorders.right &&
                                    continuationEdges.size == 4 && continuationEdges.any { it.name.localPart == "top" && it.value("val") == "nil" }
                                check(cellBorders == null || initialBorders == cellBorders || boundedContinuation ||
                                    directExterior || uniformContinuationEdges || sparseExterior || emptyMergeExterior || hiddenInteriorTop,
                                    "Inconsistent vertical continuation borders")
                                val exterior = if (!boundedContinuation && (directExterior || uniformContinuationEdges || sparseExterior || emptyMergeExterior)) {
                                    val last = requireNotNull(cellBorders)
                                    // Only the first top edge and last bottom edge bound the merged cell.
                                    origin.borders = (initialBorders ?: fallbackBorders).copy(bottom = last.bottom)
                                    last
                                } else initialBorders
                                check(origin.declaredMargins == ownMargins || directExterior || uniformContinuationEdges ||
                                    sparseExterior || inheritsOriginMargins,
                                    "Inconsistent vertical continuation margins")
                                origin.continuationSideBorders += PdfCellBorders(left = exterior?.left, right = exterior?.right)
                                check(blocks.all { it is PdfParagraph && it.runs.all { run -> run is PdfTextRun && run.text.isBlank() } }, "Continuation cells must not contain additional content")
                                if (boundedContinuation) continuations[rowIndex] = requireNotNull(marker) to requireNotNull(continuationTop).width
                                origin.rows++
                                active[column] = origin
                            }
                            null, "restart" -> {
                                val spec = CellSpec(printable, background, span, alignment, cellBorders, preferredCellWidth, protectPreferredWidth,
                                    keepContentUnbroken, effectiveMargins, ownMargins, omittedEndMark, hiddenEmptyOrigin, direction)
                                cells += spec
                                if (merge == "restart") active[column] = spec
                            }
                            else -> reject("Invalid vertical merge")
                        }
                        column += span
                    }
                    check(column == lastColumn, "Incomplete table row")
                    // Word shares the greatest vertical padding across the row; the neutral model stays physical.
                    val topPadding = marginInputs.maxOf { it.top }
                    val bottomPadding = marginInputs.maxOf { it.bottom }
                    rowPaddings += topPadding to bottomPadding
                    for (cell in cells) {
                        cell.margins = (cell.declaredMargins ?: padding).copy(top = topPadding, bottom = bottomPadding).takeUnless { it == padding }
                    }
                    for (cell in active.values.distinct().filter { it !in cells }) {
                        cell.margins = (cell.margins ?: padding).copy(bottom = bottomPadding).takeUnless { it == padding }
                    }
                    specs += cells to allowSplit
                    previous = active
                }
                bookmarksBefore()
            }

            readSourceRows()
            val customBorders = specs.any { (cells, _) -> cells.any { it.borders != null } }
            val legacyOmittedAnchorBorders = legacyOmittedAnchorGrid && border != null && !sparseBorders &&
                tableStyles.none { layer -> layer.descendants().any { it.name.namespaceURI == word && it.name.localPart == "tcBorders" } } &&
                rowNodes.zip(omissions).all { (row, omission) ->
                    row.elements().filter { it.name.namespaceURI == word && it.name.localPart == "tc" }.withIndex().all { (index, cell) ->
                        val edges = cell.one("tcPr")?.one("tcBorders")?.elements().orEmpty()
                        edges.isEmpty() || omission.first == 1 && index == 0 && edges.all { edge ->
                            when (edge.name.localPart) {
                                "left" -> edge.value("val") == "nil"
                                "top", "bottom" -> edge.value("val") == "nil" || edge.value("val") == "single" &&
                                    WordTableBorders.read(edge, themeColors) { origin, message -> source.current = origin; reject(message) }
                                        ?.width == border.width
                                else -> false
                            }
                        }
                    }
                }
            if (cellMargins == null && customBorders && !independentPhysicalEdges && !multiBandRule &&
                !compoundTable && doubleTableBorder == null && !rowExceptionBorders && !legacyFixedOutline && !legacyMixedFixedGrid &&
                !directCellEdgeGrid && !uniformSparseGrid && !legacyOmittedAnchorBorders && !savedSpanningOutline &&
                !(modernStyledPercentageGrid && passiveStyledInnerRules)) {
                source.current = properties
                val bodyMargins = modernTableAlignment && !fields && depth == 0 && position == null
                val completeBodyMargins = bodyMargins && completeDirectMargins
                val emptyCellsUseDefaultMargins = !completeBodyMargins && bodyMargins && !regions.active && alignment == PdfTableAlignment.LEFT &&
                    border != null && tableWidth?.value("type") == "dxa" &&
                    kotlin.math.abs(twips(tableWidth.value("w")) - widths.sum()) < .01f &&
                    WordTableWidths.matchesExactPhysicalGrid(rowNodes, widths) &&
                    rowNodes.zip(specs).all { (row, resolved) ->
                        row.elements().filter { it.name.localPart == "tc" }.zip(resolved.first).all { (raw, cell) ->
                            val margins = raw.one("tcPr")?.one("tcMar")
                            val explicit = margins?.elements()?.let { edges ->
                                edges.map { it.name.localPart }.toSet() == marginSides && edges.all { it.value("type") == "dxa" }
                            } == true
                            val paragraph = cell.blocks.singleOrNull() as? PdfParagraph
                            explicit || margins == null && raw.one("p")?.elements()?.isEmpty() == true &&
                                cell.background == null && cell.borders == fallbackBorders && paragraph?.background == null &&
                                paragraph?.runs?.all { it is PdfTextRun && it.text.isBlank() && it.navigation == null &&
                                    it.style.background == null && !it.style.underline && !it.style.strikethrough } == true
                        }
                    }
                check(completeBodyMargins || fixedNestedMargins || emptyCellsUseDefaultMargins,
                    "Explicit cell margins required for tables with cell borders")
            }
            // Word moves these rows as units. The PDF engine does not fragment vertical merges.
            val hasVerticalMerges = specs.any { (cells, _) -> cells.any { it.rows > 1 } }
            val fixedMergedFrame = frameTable && rowHeights.all { it?.exact == true } &&
                specs.all { (cells, _) -> cells.all { it.rows <= 4 && it.span == 1 } }
            val savedExactBodyGrid = hasVerticalMerges && !customBorders && border != null && bodyCellEdgeGrid &&
                exactSpanningMergeGrid && headerCount == 0 && rowHeights.all { it != null } && rowHeights.any { it?.exact == true } &&
                preferredTableWidth?.points?.let { kotlin.math.abs(it - widths.sum()) <= .01f } == true &&
                specs.all { (cells, _) -> cells.all { it.rows <= 8 && it.alignment == PdfVerticalAlignment.TOP } }
            val flexibleExactCells = frameTable || savedExactBodyGrid
            val rows = specs.mapIndexed { rowIndex, (cells, allow) ->
                val resolved = cells.map { cell ->
                    val resolvedCell = PdfTableCell(cell.blocks, cell.background, cell.span, cell.rows, cell.alignment,
                        if (customBorders) cell.borders ?: fallbackBorders else null, cell.preferredWidth, cell.margins)
                        .withProtectedPreferredWidth(cell.protectPreferredWidth)
                        .withUnbrokenContent(cell.keepContentUnbroken)
                        .withTextDirection(cell.direction)
                    val sides = cell.continuationSideBorders.takeIf { continuations ->
                        continuations.any { it.left != cell.borders?.left || it.right != cell.borders?.right }
                    }.orEmpty()
                    val edgedCell = resolvedCell.withContinuationSideBorders(sides)
                    val endMark = cell.omittedEndMark ?: return@map edgedCell
                    try {
                        edgedCell.withOmittedTrailingEmptyParagraph(true)
                    } catch (invalid: IllegalArgumentException) {
                        source.current = endMark
                        reject("Omitting a decorated cell end mark is not qualified")
                    }
                }
                val height = rowHeights[rowIndex]
                val exact = height?.exact == true
                val (leading, trailing) = omissions[rowIndex]
                val minimum = height?.let {
                    val topBorder = continuations[rowIndex]?.second ?: maxOf(border?.width ?: 0f, resolved.maxOfOrNull { it.borders?.top?.border?.width ?: 0f } ?: 0f)
                    val (topPadding, bottomPadding) = rowPaddings[rowIndex]
                    source.current = rowNodes[rowIndex].one("trPr")?.one("trHeight") ?: rowNodes[rowIndex]
                    // Word adds the largest bottom padding to an exact row measurement.
                    val physical = if (exact) {
                        check(it.points >= topPadding + topBorder, "Exact row height cannot contain its padding and border")
                        it.points + bottomPadding
                    } else it.points + (topPadding + bottomPadding) + topBorder
                    check(physical <= 14_400f, if (exact) "Exact row height exceeds the physical layout limit" else "Minimum row height exceeds the physical layout limit")
                    physical
                }
                val printable = if (exact) {
                    val exactFloatingArtworkGrid = position?.value("vertAnchor") == "text" && horizontalAnchor == null &&
                        floatingOffset == null && !automaticLayout && depth == 0 && headerCount == 0 && cellContentAnchors.isNotEmpty()
                    val fixedBodyRows = depth == 0 && headerCount == 0 && fixedTextRelativeTable
                    check(!fields && (depth == 0 || frameTable && !automaticLayout) &&
                        (position == null || exactFloatingArtworkGrid || fixedBodyRows) &&
                        (!hasVerticalMerges || fixedMergedFrame || savedExactBodyGrid) && leading == 0 && trailing == 0,
                        "Exact row heights require a flat body table")
                    resolved.map { cell ->
                        val paragraphs = cell.blocks.filterIsInstance<PdfParagraph>()
                        val floatedFrame = exactFloatingArtworkGrid && paragraphs.size == 1 && cell.blocks.size == 2 &&
                            cell.blocks.last() is PdfTextBox
                        val floatedPicture = exactFloatingArtworkGrid && paragraphs.singleOrNull()
                            ?.anchoredImages?.singleOrNull()?.anchorAtCellContentTop == true
                        val singleInlinePicture = depth == 0 && !frameTable && !automaticLayout && !hasVerticalMerges &&
                            cell.columnSpan == 1 && cell.verticalAlignment == PdfVerticalAlignment.TOP &&
                            paragraphs.singleOrNull()?.runs?.singleOrNull() is PdfImageRun
                        val ordinary = paragraphs.isNotEmpty() && (paragraphs.size == cell.blocks.size || floatedFrame) &&
                            paragraphs.all { paragraph ->
                            paragraph.runs.all { run ->
                                when (run) {
                                    is PdfTextRun -> run.navigation?.let { navigation ->
                                        flexibleExactCells && navigation.link is PdfLink.External && navigation.destinations.isEmpty()
                                    } ?: true
                                    is PdfTab -> flexibleExactCells && run.navigation == null
                                    is PdfLineBreak -> flexibleExactCells
                                    is PdfImageRun -> singleInlinePicture
                                    else -> false
                                }
                            } && paragraph.endDestinations.isEmpty() && !paragraph.format.keepWithNext && paragraph.listLabel == null &&
                                paragraph.lines.isEmpty() && (paragraph.anchoredImages.isEmpty() || floatedPicture) && paragraph.contents == null
                        }
                        val plainTail = depth == 0 && cell.verticalAlignment == PdfVerticalAlignment.TOP &&
                            paragraphs.size == 2 && paragraphs.last().let { mark ->
                                mark.borders == null && mark.background == null && mark.cellRectangle == null &&
                                    mark.cellPaths.isEmpty() && !mark.format.keepLines && mark.format.textDirection == null &&
                                    mark.runs.all { run -> run is PdfTextRun && run.text.all { it == ' ' } &&
                                        run.navigation == null && run.semantics == null && !run.style.underline &&
                                        !run.style.strikethrough && run.style.background == null && run.style.runBorder == null }
                            }
                        check((cell.columnSpan == 1 || savedExactBodyGrid) && ordinary &&
                            (flexibleExactCells || paragraphs.size == 1 || plainTail),
                            when {
                                frameTable -> "Exact row heights require ordinary text in frame cells"
                                savedExactBodyGrid -> "Exact merged body rows require ordinary text"
                                else -> "Exact row heights require one ordinary text paragraph per cell"
                            })
                        val ink = paragraphs.any { paragraph ->
                            paragraph.runs.any { run -> run !is PdfTextRun || run.text.any { character -> character != ' ' } }
                        }
                        if (ink || paragraphs.size > 1 || floatedFrame || floatedPicture) cell
                        else try {
                            cell.withOmittedTrailingEmptyParagraph(true)
                        } catch (_: IllegalArgumentException) {
                            reject("Exact row heights require plain empty cells")
                        }
                    }
                } else resolved
                val rotatedCells = printable.any { it.textDirection == PdfCellTextDirection.BOTTOM_TO_TOP }
                val floatingRectangles = printable.any { cell -> cell.blocks.any { it is PdfParagraph && it.cellRectangle != null } }
                val positionedNested = printable.any { cell -> cell.blocks.any {
                    it is PdfTable && it.fullWidthAnchorWrap && it.textRelativeTopOffset != null
                } }
                val row = PdfTableRow(printable, allow && !exact && !hasVerticalMerges && !rotatedCells && !floatingRectangles && !positionedNested,
                    splitOversized = !exact && !rotatedCells && !floatingRectangles && !positionedNested, minimumHeight = minimum)
                    .withOmittedColumns(leading, trailing)
                    .withExactHeight(minimum.takeIf { exact })
                continuations[rowIndex]?.let { (line, clearance) -> row.withMergedCellContinuation(line, clearance) } ?: row
            }
            val firstSplittableRow = rows.indexOfFirst { it.allowSplit }
            if (firstSplittableRow >= 0) {
                val nested = rows.asSequence().flatMap { it.cells.asSequence() }.flatMap { it.blocks.asSequence() }
                    .filterIsInstance<PdfTable>().filterNot { it.fullWidthAnchorWrap && it.textRelativeTopOffset != null }.take(2).toList()
                if (nested.isNotEmpty()) {
                    source.current = rowNodes[firstSplittableRow]
                    check(!fields && depth == 0 && position == null && !automaticLayout && rows.size == 1 &&
                        headerFlags.none { it } && nested.singleOrNull()?.widthPolicy == PdfTableWidthPolicy.FIXED,
                        "Nested tables require every row of the parent table to stay together")
                }
            }
            fun finishTable(): PdfTable {
                var mergedMonoEdges = false
                var savedFullWidthBorderGrid = false
                var legacySavedMergedBorderGrid = false
                var floatingCompleteColorGrid = false
                var legacyPercentageOverhang: Pair<Float, Float>? = null
                if (customBorders) {
                    val cellEdges = rows.flatMap { it.cells }.flatMap { cell ->
                        val edges = cell.borders!!
                        listOfNotNull(edges.top, edges.right, edges.bottom, edges.left) +
                            cell.continuationSideBorders.flatMap { listOfNotNull(it.left, it.right) }
                    }
                    val styles = cellEdges.map { it.border }.distinct()
                    val uniformEdgeWidth = styles.map { it.width }.distinct().size == 1
                    // The shared border resolver can choose a winner for competing collinear strokes.
                    val flatBodyEdges = depth == 0 && !fields && !naturalWidths &&
                        rows.all { row -> row.cells.all { cell ->
                            cell.columnSpan == 1 && cell.rowSpan == 1 && cell.blocks.none { it is PdfTable }
                        } }
                    val uniformWidths = bottomOnly && styles.all { it.width == tableBorders["bottom"]?.width }
                    val flatUniformWidth = flatBodyEdges && position == null && modernTableAlignment && uniformEdgeWidth
                    val flatUniformColor = flatBodyEdges && (!automaticLayout || modernTableAlignment) && styles.map { it.color }.distinct().size == 1
                    val floatingColorEdges = legacyOmittedAnchorBorders && uniformEdgeWidth &&
                        cellEdges.all { it.lineStyle == PdfLineStyle.SOLID }
                    val savedMarginGrid = edgeAlignment == null || edgeAlignment == PdfTableAlignment.LEFT && sequentialMarginTables
                    floatingCompleteColorGrid = uniformEdgeWidth && flatBodyEdges && modernTableAlignment &&
                        floatingOffset != null && horizontalAnchor == "margin" && alignment == PdfTableAlignment.LEFT &&
                        (!regions.active || centeredFloatingGrid != null || exactPhysicalGrid) && headerCount == 0 && cellMargins != null &&
                        tableWidth?.value("type") == "dxa" && kotlin.math.abs(twips(tableWidth.value("w")) - widths.sum()) <= .01f &&
                        position.value("tblpX") == null && savedMarginGrid &&
                        regions.indentation()?.value("w") in setOf(null, "0") &&
                        rowNodes.none { it.one("tblPrEx") != null } && cellEdges.all { it.lineStyle == PdfLineStyle.SOLID } &&
                        rows.all { it.exactHeight == null } && (exactPhysicalGrid || automaticLayout &&
                        WordTableWidths.commonPhysicalGrid(rowNodes, widths)?.zip(widths)?.all { (preferred, saved) ->
                            kotlin.math.abs(preferred - saved) <= 3f
                        } == true)
                    val fixedMixedSpanningEdges = bodyCellEdgeGrid && !automaticLayout && !naturalWidths && !hasRaisedCellBorders &&
                        hasVerticalMerges && headerFlags.none { it } && continuations.isEmpty() && rowNodes.none { it.one("tblPrEx") != null } &&
                        kotlin.math.abs(dimension(tableWidth) - widths.sum()) <= .01f &&
                        cellEdges.all { it.lineStyle == PdfLineStyle.SOLID && it.border.width in .5f..1f } &&
                        styles.map { it.color }.distinct().size <= 2 &&
                        rows.all { row -> row.exactHeight == null && row.cells.all { cell ->
                            cell.rowSpan <= 4 && cell.blocks.all { it is PdfParagraph }
                        } } && WordTableWidths.matchesSavedTrailingOmissions(rowNodes, widths,
                            allowCellBorders = true, allowVerticalContinuations = true)
                    // Equal-width single rules use the same color precedence on each overlapping grid segment.
                    val horizontalMergedColorEdges = uniformEdgeWidth && depth == 0 && !fields && !naturalWidths &&
                        !automaticLayout && position == null && alignment == PdfTableAlignment.LEFT && !regions.active &&
                        (modernTableAlignment || compatibilityModes.singleOrNull()?.value("val") == "14") &&
                        !hasRaisedCellBorders && declarations.values.none { WordTableBorders.borderNumber(it) > 1 } &&
                        cellEdges.all { it.lineStyle == PdfLineStyle.SOLID } && !hasVerticalMerges && headerFlags.none { it } &&
                        rows.size > 1 && rows.any { row -> row.cells.any { it.columnSpan > 1 } } &&
                        rows.all { row -> row.omittedLeadingColumns == 0 && row.omittedTrailingColumns == 0 &&
                            row.cells.all { cell -> cell.blocks.all { it is PdfParagraph } } }
                    // A full-width saved grid can keep its column boundaries when only horizontal rule widths differ.
                    savedFullWidthBorderGrid = border != null && !uniformEdgeWidth && automaticLayout && !naturalWidths &&
                        modernTableAlignment && depth == 0 && !fields && position == null && !regions.active &&
                        alignment == PdfTableAlignment.LEFT && preferredTableWidth?.percent == 100f &&
                        resolvedTableWidth?.points?.let { kotlin.math.abs(it - widths.sum()) <= .051f } == true &&
                        !hasRaisedCellBorders && declarations.values.all { it.value("val") == "single" } &&
                        cellEdges.all { it.lineStyle == PdfLineStyle.SOLID } &&
                        styles.all { it.color == border.color && it.width in border.width..(2 * border.width) } &&
                        headerFlags.none { it } && rows.size > 1 &&
                        rows.any { row -> row.cells.any { it.columnSpan > 1 } } &&
                        rows.all { row ->
                            row.exactHeight == null && row.continuationParagraph == null && row.cells.isNotEmpty() && row.cells.all { cell ->
                                cell.rowSpan <= 8 && cell.continuationSideBorders.isEmpty() && cell.blocks.all { it is PdfParagraph } &&
                                    cell.borders?.let { edges -> edges.left?.border == border && edges.right?.border == border &&
                                        edges.top != null && edges.bottom != null } == true
                            }
                        } && WordTableWidths.matchesSavedPercentageGrid(rowNodes, widths)
                    // Legacy Word retains the physical column widths when the table and every complete
                    // cell span have matching point preferences, even with automatic layout selected.
                    legacySavedMergedBorderGrid = legacyStoredLeftGrid && !naturalWidths && border?.width == .5f &&
                        styles.size > 1 && !hasRaisedCellBorders && !rowExceptionBorders && !hasVerticalMerges && headerFlags.none { it } &&
                        declarations.keys == borderNames.toSet() && declarations.values.all { it.value("val") == "single" } &&
                        cellEdges.all { it.lineStyle == PdfLineStyle.SOLID } && styles.all { it.color == border.color && it.width in .5f..1.5f } &&
                        rows.size > 1 && rows.any { row -> row.cells.any { it.columnSpan > 1 } } &&
                        rows.all { it.exactHeight == null } && WordTableWidths.matchesExactSpanningGrid(rowNodes, widths, allowCellBorders = true) &&
                        tableWidth?.let { requested ->
                            when (requested.value("type")) {
                                "dxa" -> kotlin.math.abs(dimension(requested) - widths.sum()) < .01f && rows.all(WordTableBorders::allCellBordersVisible)
                                "auto" -> !automaticLayout && requested.value("w") == "0" &&
                                    (rows.all(WordTableBorders::allCellBordersVisible) || WordTableBorders.hasSharedOutlineOnFinalRows(rows))
                                else -> false
                            }
                        } == true
                    mergedMonoEdges = styles.size > 1 && styles.map { it.color }.distinct().size == 1 &&
                        depth == 0 && !fields && !naturalWidths && border == null && (!sparseBorders || centeredMergedEdges) &&
                        position == null && modernTableAlignment && alignment != PdfTableAlignment.RIGHT && continuations.isEmpty() &&
                        (!hasVerticalMerges || headerFlags.none { it }) &&
                        rows.any { row -> row.cells.any { it.columnSpan > 1 || it.rowSpan > 1 } } &&
                        rows.all { row -> row.omittedLeadingColumns == 0 && row.omittedTrailingColumns == 0 &&
                            row.cells.all { cell -> cell.rowSpan <= 4 && cell.blocks.all { it is PdfParagraph } } }
                    val rankedCellBorders = hasRaisedCellBorders && flatBodyEdges && (!automaticLayout || overriddenOutline) &&
                        modernTableAlignment && position == null && !regions.active && alignment == PdfTableAlignment.LEFT
                    val mixedStyledHorizontalRules = passiveStyledInnerRules &&
                        cellEdges.all { it.lineStyle == PdfLineStyle.SOLID && it.border.width in .5f..1.5f }
                    val legacyAutomaticPercentageGrid = automaticLayout && !naturalWidths && wordCompatibilityMode == "14" &&
                        depth == 0 && !fields && position == null && !regions.active && alignment == PdfTableAlignment.LEFT &&
                        preferredTableWidth?.percent == 100f && !hasRaisedCellBorders &&
                        regions.indentation()?.let { it.value("type") == "dxa" && it.value("w") == "0" } != false &&
                        rows.any { row -> row.cells.any { it.columnSpan == widths.size } } &&
                        rows.all { row -> row.exactHeight == null && row.cells.all { cell ->
                            (cell.columnSpan == 1 || cell.columnSpan == widths.size) && cell.blocks.all { it is PdfParagraph }
                        } } && WordTableWidths.matchesSavedPercentageGrid(rowNodes, savedWidths)
                    val percentageCellRules = (legacyFixedPercentageGrid || legacyAutomaticPercentageGrid) &&
                        border == null && !hasVerticalMerges && headerCount <= 1 &&
                        styles.map { it.color }.distinct().size == 1 &&
                        rows.all { row -> row.cells.all { cell ->
                            cell.borders?.let { edges ->
                                edges.left == edges.right &&
                                    listOf(edges.left, edges.right, edges.top, edges.bottom).all {
                                        it != null && it.lineStyle == PdfLineStyle.SOLID && it.border.width in 1f..3f
                                    }
                            } == true
                        } }
                    if (percentageCellRules && legacyAutomaticPercentageGrid) {
                        val first = rows.first()
                        val left = (first.cells.first().margins ?: padding).left
                        val right = (first.cells.last().margins ?: padding).right
                        check(left <= page.margins.left && right <= page.margins.right &&
                            rows.all { row -> (row.cells.first().margins ?: padding).left == left &&
                                (row.cells.last().margins ?: padding).right == right },
                            "Legacy automatic percentage outlines require consistent outer cell margins")
                        legacyPercentageOverhang = left to right
                    }
                    val legacyFineCellGrid = depth == 0 && !fields && !modernTableAlignment && layout == "fixed" &&
                        position == null && !regions.active && !rowExceptionBorders && headerFlags.none { it } &&
                        alignment == PdfTableAlignment.LEFT && border?.width == .5f && tableBorders.keys == borderNames.toSet() &&
                        tableBorders.values.all { it == border } && declarations.values.all { it.value("val") == "single" } &&
                        styles.size == 2 && border in styles && styles.single { it != border }.width == .25f &&
                        cellEdges.all { it.lineStyle == PdfLineStyle.SOLID } && exactPhysicalGrid &&
                        rows.all { row -> row.exactHeight == null && row.cells.all { cell ->
                            cell.rowSpan == 1 && cell.columnSpan == 1 && cell.blocks.all { it is PdfParagraph }
                        } }
                    check(independentPhysicalEdges || styles.size <= 1 || uniformWidths || flatUniformWidth || flatUniformColor ||
                        floatingColorEdges || floatingCompleteColorGrid ||
                        mergedMonoEdges || horizontalMergedColorEdges || savedFullWidthBorderGrid || rankedCellBorders || compoundTable || rowExceptionBorders ||
                        legacyOutlineGrid || legacyMixedFixedGrid || legacySavedMergedBorderGrid || mixedStyledHorizontalRules ||
                        percentageCellRules || legacyFineCellGrid ||
                        fixedMixedSpanningEdges || directCellEdgeGrid || dashedTable || savedSpanningOutline ||
                        completeBodyCellOutlines && !sparseBorders && border == null ||
                        automaticShortSpanGrid && styles.map { it.color }.distinct().singleOrNull() == border.color,
                        if (uniformEdgeWidth) "Independent cell-border colors require a qualified table grid"
                        else "Mixed cell-border widths require a fixed flat body table with one solid color")
                }
                val count = headerFlags.takeWhile { it }.size
                check(headerFlags.drop(count).none { it }, "Table headers must be leading rows")
                source.current = regions.property("jc") ?: table
                check(depth == 0 || alignment == PdfTableAlignment.LEFT || fixedNestedMargins, "Aligned nested Word tables are not yet qualified")
                check(modernTableAlignment || alignment == PdfTableAlignment.LEFT || preferredTableWidth?.percent == null,
                    "Legacy aligned percentage tables are not yet qualified")
                val legacyRightCellStroke = if (!modernTableAlignment && alignment == PdfTableAlignment.RIGHT && customBorders &&
                    depth == 0 && !fields && position == null && !automaticLayout && !regions.active && cellMargins != null &&
                    borderLayers.isEmpty() && tableWidth?.value("type") == "dxa" && WordTableWidths.matchesExactPhysicalGrid(rowNodes, widths)) {
                    rows.first().cells.first().borders?.right?.border?.takeIf { candidate ->
                        rows.all { row -> row.cells.all { cell ->
                            val edges = cell.borders
                            edges != null && listOf(edges.top, edges.right, edges.bottom, edges.left).all { stroke ->
                                stroke != null && stroke.border == candidate && stroke.lineStyle == PdfLineStyle.SOLID
                            }
                        } }
                    }
                } else null
                check(modernTableAlignment || alignment != PdfTableAlignment.RIGHT || !customBorders || legacyRightCellStroke != null,
                    "Legacy right-aligned tables with custom cell borders are not yet qualified")
                val declaredIndent = regions.indentation()
                val indent = declaredIndent?.let { node ->
                    WordNumericSpellings.tableIndentPoints(node) { origin, message -> source.current = origin; reject(message) }
                } ?: 0f
                // Word clamps negative indentation in nested tables without changing the source property.
                val effectiveIndent = if (depth > 0) indent.coerceAtLeast(0f) else indent
                val outerLeftBorder = if (mergedMonoEdges || compoundTable) rows.first().cells.first().borders?.left?.border?.width ?: 0f
                    else (if (sparseBorders) tableBorders["left"] else border)?.width ?: 0f
                val halfBorder = modernFixedPercentageGrid?.leftInset ?: automaticPercentageOutline?.leftInset
                    ?: (legacyRightCellStroke?.width ?: outerLeftBorder) / 2
                val physicalIndent = when (alignment) {
                    PdfTableAlignment.CENTER -> 0f
                    PdfTableAlignment.RIGHT -> if (depth == 0 && !modernTableAlignment) padding.right + halfBorder else 0f
                    PdfTableAlignment.LEFT -> if (depth == 0 && !modernTableAlignment) {
                        // Legacy Word distinguishes an omitted indent from an explicitly declared zero.
                        if (declaredIndent == null) 0f else indent - (legacyFixedEdgePadding?.first ?: padding.left)
                    } else effectiveIndent + halfBorder
                }
                val legacyOverflow = if (depth == 0 && !modernTableAlignment) when {
                    alignment == PdfTableAlignment.RIGHT -> padding.right + halfBorder
                    alignment == PdfTableAlignment.LEFT && declaredIndent != null && preferredTableWidth?.percent != null -> padding.right
                    else -> 0f
                } else 0f
                val contentWidth = page.width - page.margins.left - page.margins.right
                val savedWidth = widths.sum()
                val savedGridOverhang = physicalIndent + savedWidth - contentWidth
                val savedOverhangingGrid = automaticLayout && !naturalWidths && depth == 0 && !fields &&
                    position == null && alignment == PdfTableAlignment.LEFT && modernTableAlignment &&
                    physicalIndent < 0f && page.margins.left + physicalIndent >= 0f &&
                    savedGridOverhang in .001f..page.margins.right &&
                    preferredTableWidth?.points?.let { kotlin.math.abs(it - savedWidth) <= .05f } == true &&
                    rows.all { row -> row.omittedLeadingColumns == 0 && row.omittedTrailingColumns == 0 &&
                        row.cells.all { it.rowSpan == 1 && it.blocks.all { block -> block is PdfParagraph } } &&
                        row.cells.runningFold(0) { column, cell -> column + cell.columnSpan }.let { bounds ->
                            bounds.last() == widths.size && row.cells.withIndex().all { (index, cell) ->
                                val saved = widths.subList(bounds[index], bounds[index + 1]).sum()
                                cell.preferredWidth?.points?.let { kotlin.math.abs(it - saved) <= .05f }
                                    ?: (cell.columnSpan == widths.size && cell.preferredWidth == null)
                            }
                        }
                    }
                val fixedIndentedGrid = automaticLayout && !naturalWidths && depth == 0 && !fields && modernTableAlignment &&
                    position == null && !regions.active && alignment == PdfTableAlignment.LEFT && physicalIndent > 0f &&
                    borderLayers.isEmpty() && !customBorders && widths.size in 2..8 &&
                    savedGridOverhang in .001f..page.margins.right && preferredTableWidth?.points?.let {
                        kotlin.math.abs(it - savedWidth) <= .01f
                    } == true && exactPhysicalGrid
                val hasProtectedSpan = rows.any { row -> row.cells.any { it.protectPreferredWidth && it.columnSpan > 1 } }
                // For ordinary tabbed cells, the explicit point widths and matching grid give us a resolved
                // width without estimating the intrinsic widths of the tab fields.
                val fixedOverhangingGrid = savedOverhangingGrid && !hasProtectedSpan &&
                    rows.any { row -> row.cells.any { cell ->
                        cell.blocks.filterIsInstance<PdfParagraph>().any { paragraph ->
                            val tabs = paragraph.runs.count { it is PdfTab }
                            tabs > 1 || tabs == 1 && !paragraph.format.tabs?.stops.isNullOrEmpty()
                        }
                    } }
                val savedHeadingAnchor = automaticLayout && !naturalWidths && depth == 0 && !fields && modernTableAlignment &&
                    position?.let(::marginTableAnchor) == true && headerCount == 0 && !regions.active &&
                    alignment == PdfTableAlignment.LEFT && contentWidth - savedWidth in 0f..1f &&
                    preferredTableWidth?.points?.let { kotlin.math.abs(it - savedWidth) <= .01f } == true &&
                    WordTableWidths.matchesTwoColumnsWithFullHeading(rowNodes, widths)
                val savedAnchoredWidth = savedHeadingAnchor || floatingCompleteColorGrid ||
                    (centeredFloating || edgeAlignment != null || fixedBlankMarginTable) && automaticLayout && !naturalWidths &&
                    (preferredTableWidth?.points?.let { kotlin.math.abs(it - savedWidth) <= .05f } == true ||
                        (edgeAlignment == PdfTableAlignment.LEFT || fixedBlankMarginTable) && tableWidth?.value("type") == "auto" && tableWidth.value("w") == "0") &&
                    rows.all { row -> row.omittedLeadingColumns == 0 && row.omittedTrailingColumns == 0 &&
                        row.cells.size == widths.size && row.cells.withIndex().all { (col, cell) ->
                            cell.columnSpan == 1 && cell.rowSpan == 1 &&
                                cell.preferredWidth?.points?.let { kotlin.math.abs(it - widths[col]) <= .05f } == true &&
                                cell.blocks.all { it is PdfParagraph }
                        }
                    }
                val spareWidth = contentWidth - savedWidth
                val wideCenteredAnchor = centeredFloating && spareWidth > 24f && spareWidth <= 72f
                val centeredBeforeBreak = wideCenteredAnchor && blankFlowToPageBreak(table)
                val centeredBesideBlankFlow = wideCenteredAnchor && !centeredBeforeBreak && !automaticLayout &&
                    position.value("vertAnchor") == "text" && body.elements().dropWhile { it !== table }.drop(1).firstOrNull()?.let { next ->
                        next.name == javax.xml.namespace.QName(word, "p") &&
                            next.elements().all { it.name == javax.xml.namespace.QName(word, "pPr") }
                    } == true
                val centeredHalfOverhang = -spareWidth / 2f
                val centeredCellEdge = if (centeredFloating && floatingCompleteColorGrid) rows.maxOf { row ->
                    maxOf(row.cells.first().borders?.left?.border?.width ?: 0f,
                        row.cells.last().borders?.right?.border?.width ?: 0f) / 2f
                } else 0f
                val centeredEdge = maxOf(halfBorder, centeredCellEdge)
                val centeredOverhang = if (centeredFloating && centeredHalfOverhang > 0f && floatingOffset != null &&
                    centeredHalfOverhang <= minOf(page.margins.left + physicalIndent - centeredEdge,
                        page.margins.right - physicalIndent - centeredEdge) && (!automaticLayout || savedAnchoredWidth))
                    centeredHalfOverhang + physicalIndent else 0f
                val legacyAnchorOverflow = if (legacyRightAnchor) padding.right else 0f
                val edgeOffset = when (edgeAlignment) {
                    PdfTableAlignment.LEFT -> 0f
                    PdfTableAlignment.RIGHT -> spareWidth + legacyAnchorOverflow
                    else -> null
                }
                val fixedLeftTextAnchor = position?.let(::marginTableAnchor) == true &&
                    position.value("vertAnchor") == "text" && !centeredFloating
                val leftAnchorOverhang = (pageAnchored && !centeredFloating || fixedLeftTextAnchor) && !automaticLayout && spareWidth < 0f
                if (position != null) {
                    source.current = position
                    val floating = bodyTableAnchors
                    val ownsPageSequence = ranges.size == 1 || blankPageTable || centeredFloating && floatingOffset != null && floating.size == 1 &&
                        ranges.any { (_, blocks) -> table in blocks }
                    val ordinaryBody = depth == 0 && !fields && ownsPageSequence && table in body.elements() &&
                        (modernTableAlignment || legacyRightAnchor) && alignment == PdfTableAlignment.LEFT && indent == 0f
                    if (edgeAlignment != null) {
                        check(ordinaryBody, "A margin-aligned floating table requires ordinary body flow and a qualified compatibility mode")
                        check(!legacyRightAnchor || !regions.active && (!customBorders || legacyOmittedAnchorBorders) && !sparseBorders &&
                            position.value("tblpY") == "1" && overlap?.value("val") == "never",
                            "A legacy right-aligned table requires an ordinary grid, zero vertical offset and nonoverlap")
                        check(!automaticLayout || savedAnchoredWidth, "A margin-aligned floating table requires a fixed or resolved physical grid")
                        val leftStroke = rows.maxOf { it.cells.firstOrNull()?.borders?.left?.border?.width ?: 0f }
                        val rightStroke = rows.maxOf { it.cells.lastOrNull()?.borders?.right?.border?.width ?: 0f }
                        check(page.margins.left + requireNotNull(edgeOffset) >= maxOf(halfBorder, leftStroke / 2f) &&
                            page.margins.right >= legacyAnchorOverflow + maxOf((border?.width ?: 0f) / 2f, rightStroke / 2f),
                            "A margin-aligned floating table cannot extend beyond the physical page")
                    }
                    if (leftAnchorOverhang) {
                        val largestRightEdge = rows.maxOf { row -> row.cells.lastOrNull()?.borders?.right?.border?.width ?: 0f } / 2f
                        val availablePageWidth = contentWidth + page.margins.right - (edgeOffset ?: 0f) - maxOf(halfBorder, largestRightEdge)
                        val coordinate = if (pageAnchored) "Page" else "Text"
                        check(savedWidth <= availablePageWidth + .001f,
                            "$coordinate-relative table exceeds the right page edge; required=$savedWidth pt; available=$availablePageWidth pt")
                    }
                    val closesNarrowSide = fixedTextRelativeTable && spareWidth in 0f..24f
                    val widthFits = when {
                        closesNarrowSide || leftAnchorOverhang -> true
                        fixedBlankMarginTable -> spareWidth >= 24f
                        floatingCompleteColorGrid && !centeredFloating -> spareWidth + page.margins.right >= halfBorder - .001f
                        edgeAlignment == PdfTableAlignment.LEFT -> spareWidth in -.001f..1f
                        edgeAlignment == PdfTableAlignment.RIGHT -> spareWidth + legacyAnchorOverflow <= 0f
                        centeredFloating && pageAnchored -> centeredOverhang > 0f || spareWidth in 0f..1f
                        centeredFloating -> centeredOverhang > 0f || spareWidth in 0f..24f || centeredBeforeBreak || centeredBesideBlankFlow
                        floatingMarginOffset != null -> floatingMarginOffset + halfBorder <= spareWidth + page.margins.right + .001f
                        cellContentAnchors.isNotEmpty() -> spareWidth in -.001f..0.25f
                        floatingOffset == null -> spareWidth in 0f..0.25f
                        else -> spareWidth >= 0f
                    }
                    val fixedWidth = (!automaticLayout || savedAnchoredWidth) &&
                        (pageAnchored || fixedBlankMarginTable || position.value("leftFromText") == "180") && widthFits
                    // No text can flow beside a nonoverlapping table that fills the column.
                    val flatRows = rows.all { row -> row.cells.all { cell ->
                        cell.columnSpan == 1 && cell.rowSpan == 1 && cell.blocks.none { it is PdfTable }
                    } }
                    val singleMerge = widths.size == 1 && rows.size == 2 && rows.first().cells.singleOrNull()?.let { cell ->
                        cell.rowSpan == 2 && cell.blocks.none { it is PdfTable } && rows.last().continuationParagraph != null
                    } == true
                    val exactPercentage = automaticLayout && floatingOffset == null && preferredTableWidth?.percent == 100f &&
                        spareWidth in 0f..1.001f && (flatRows || singleMerge)
                    val anchorFailure = when {
                        pageAnchored -> "Page-relative tables require a resolved grid in ordinary body flow"
                        floatingOffset == null -> "Only a full-width table in ordinary body flow can use the qualified text-relative anchor"
                        else -> "Text-relative tables require a fixed left-aligned table inside ordinary body flow"
                    }
                    check(ordinaryBody && (fixedWidth || exactPercentage), anchorFailure)
                    if (blankPageTable) {
                        val cell = rows.singleOrNull()?.cells?.singleOrNull()
                        check(spareWidth in -.001f..1f && !regions.active && headerCount == 0 && border == null &&
                            cell != null && cell.borders == null && cell.background == null && cell.rowSpan == 1 &&
                            cell.blocks.all { it is PdfParagraph && it.background == null && unprintedBand(listOf(it)) },
                            "A page-relative blank table requires one unpainted cell across its body column")
                    }
                    // The flow renderer checks the painted bounds of text-relative tables and drawings
                    // on their actual page. Preserve the source restriction for the other anchor profiles.
                    val followingParagraphPictures = if (closesNarrowSide) {
                        body.elements().dropWhile { it !== table }.drop(1).filter { it.name == QName(word, "p") }.flatMap { later ->
                            later.elements().filter { it.name == QName(word, "r") }.flatMap { run ->
                                run.elements().filter { it.name == QName(word, "drawing") }.mapNotNull { it.elements().singleOrNull() }
                            }
                        }.filter { anchor ->
                            val vertical = anchor.elements().singleOrNull { it.name == QName(wp, "positionV") }
                            val offset = vertical?.elements()?.singleOrNull()?.takeIf { it.name == QName(wp, "posOffset") }
                                ?.children?.filterIsInstance<XmlText>()?.singleOrNull()?.text?.trim()?.toLongOrNull()
                            val wrap = anchor.elements().singleOrNull { it.name == QName(wp, "wrapSquare") }
                            val effect = anchor.elements().singleOrNull { it.name == QName(wp, "effectExtent") }
                            anchor.name == QName(wp, "anchor") && anchor.attribute("", "simplePos") in setOf(null, "0", "false") &&
                                vertical?.attribute("", "relativeFrom") == "paragraph" && offset != null && offset >= 0L &&
                                wrap?.attribute("", "wrapText") == "bothSides" &&
                                anchor.attribute("", "distT") in setOf(null, "0") &&
                                wrap.attribute("", "distT") in setOf(null, "0") && effect?.attribute("", "t") in setOf(null, "0")
                        }.toSet()
                    } else emptySet()
                    val otherObjects = !fixedBlankMarginTable && floatingOffset == null && body.descendants().any {
                        it.name == QName(wp, "anchor") && it !in cellContentAnchors && it !in followingParagraphPictures ||
                            it.name == QName(word, "pict")
                    }
                    val separateOffsets = floating.size > 1 && body.descendants().none {
                        it.name.namespaceURI == word && it.name.localPart in setOf("footnoteReference", "endnoteReference")
                    } && floating.all { anchor -> anchor.value("tblpX") != null || anchor.value("tblpXSpec") == "center" }
                    check((floating.size == 1 || separateOffsets || sequentialMarginTables || blankPageTable) && !otherObjects,
                        "Overlapping body objects with text-relative tables are not qualified")
                    if (closesNarrowSide) nonWrappingBodyTables += table
                }
                val fixedOffset = when (alignment) {
                    PdfTableAlignment.LEFT -> physicalIndent
                    PdfTableAlignment.CENTER -> (contentWidth - widths.sum()) / 2 + physicalIndent
                    PdfTableAlignment.RIGHT -> contentWidth - widths.sum() - halfBorder + physicalIndent
                }
                val fixedPageBandWidth = fields && modernTableAlignment && alignment == PdfTableAlignment.LEFT
                // A fixed page-band table may enter the right margin. Physical page bounds still apply.
                val fixedWidthGeometry = !automaticLayout || automaticOmissionGrid || legacyBorderlessOmissionGrid || automaticShortSpanGrid || centeredMergedEdges ||
                    savedFullWidthBorderGrid || legacyAutomaticOutline || legacySavedMergedBorderGrid || overwidePercent != null || floatingCompleteColorGrid
                if (overwidePercent != null) {
                    source.current = tableWidth
                    check(page.margins.left + fixedOffset >= -.001f && savedGridOverhang <= page.margins.right + .001f,
                        "An overwide table cannot extend beyond the physical page")
                }
                val fixedOverflow = when {
                    centeredOverhang > 0f -> centeredOverhang
                    leftAnchorOverhang -> -spareWidth + if (floatingCompleteColorGrid) halfBorder else 0f
                    edgeOffset != null && floatingCompleteColorGrid ->
                        maxOf(legacyAnchorOverflow, edgeOffset + widths.sum() + halfBorder - contentWidth)
                    edgeOffset != null -> legacyAnchorOverflow
                    depth == 0 && fixedWidthGeometry && (!fields || fixedPageBandWidth) ->
                        (fixedOffset + (floatingMarginOffset ?: 0f) + widths.sum() - contentWidth).coerceAtLeast(0f)
                    else -> 0f
                }
                val savedCompoundTableWidth = savedWidth.takeIf {
                    compoundTable && automaticLayout && !naturalWidths && tableWidth?.value("type") == "auto" &&
                        tableWidth.value("w") == "0" && rows.all { row ->
                            var column = 0
                            row.cells.all { cell ->
                                val end = column + cell.columnSpan
                                val width = widths.subList(column, end).sum()
                                column = end
                                cell.preferredWidth?.points?.let { preferred -> kotlin.math.abs(preferred - width) <= .01f } == true
                            }
                        }
                }
                val finalTableWidth = if (automaticPercentageOutline != null) PdfPreferredWidth.points(automaticPercentageOutline.width)
                // A repeating table reuses the fitted physical grid for the outlines on each fragment.
                else if (modernFixedPercentageGrid != null && headerCount == 1) PdfPreferredWidth.points(savedWidth)
                else if (legacyFixedPercentageGrid || legacyStyledPercentageGrid || savedPercentageCellGrid ||
                    modernStyledPercentageGrid && passiveStyledInnerRules || centeredMergedEdges && automaticLayout && mergedMonoEdges ||
                    centeredCompleteHeading && centeredSavedSpanningGrid) PdfPreferredWidth.points(savedWidth)
                else tableWidthFloor?.let { minimum ->
                    PdfPreferredWidth.points(maxOf(minimum, requireNotNull(resolvedTableWidth?.points)))
                } ?: resolvedTableWidth ?: savedCompoundTableWidth?.let(PdfPreferredWidth::points)
                val positionedIndent = edgeOffset ?: (physicalIndent + (floatingMarginOffset
                    ?: if (centeredFloating) (contentWidth - savedWidth) / 2f else 0f))
                // An explicitly bordered complete column retains its saved width when Word places it
                // inside the physical page but beyond the text margin.
                val savedOverhangingOutline = completeBodyCellOutlines && widths.size == 1
                val savedOutlineOverhang = savedSpanningOutline && savedGridOverhang > .001f &&
                    savedGridOverhang + (tableBorders["right"]?.width ?: 0f) / 2f <= page.margins.right + .001f
                val savedGridOverflow = if (savedOutlineOverhang || fixedIndentedGrid || savedOverhangingGrid &&
                    (hasProtectedSpan || fixedOverhangingGrid || savedOverhangingOutline)) savedGridOverhang else 0f
                val pageBandOverflow = if ((fixedBandBorderGrid || singleBandRule && savedSingleBandWidth) &&
                    savedGridOverhang in 0f..padding.right) savedGridOverhang else 0f
                val centeredBandOverflow = if (reverseBandGrid) maxOf(0f, (savedWidth - contentWidth) / 2f) else 0f
                if (centeredBandOverflow > 0f) {
                    source.current = requireNotNull(visualDirection)
                    val leftStroke = rows.single().cells.first().borders?.left?.border?.width ?: border?.width ?: 0f
                    val rightStroke = rows.single().cells.last().borders?.right?.border?.width ?: border?.width ?: 0f
                    check(centeredBandOverflow + leftStroke / 2f <= page.margins.left + .001f &&
                        centeredBandOverflow + rightStroke / 2f <= page.margins.right + .001f,
                        "The centered right-to-left page-band table exceeds the physical page")
                }
                val layoutRows = if (savedFullWidthBorderGrid) {
                    val defaultWidth = requireNotNull(border).width
                    val bottomWidths = FloatArray(rows.size) { defaultWidth }
                    rows.forEachIndexed { index, row ->
                        for (cell in row.cells) {
                            val lastRow = index + cell.rowSpan - 1
                            bottomWidths[lastRow] = maxOf(bottomWidths[lastRow], cell.borders?.bottom?.border?.width ?: defaultWidth)
                        }
                    }
                    rows.mapIndexed { index, row ->
                        val floor = row.minimumHeight
                        val topWidth = row.cells.maxOf { it.borders?.top?.border?.width ?: defaultWidth }
                        val previousBottom = bottomWidths.getOrNull(index - 1)
                        // The Word row minimum includes the winning stroke shared with the previous row.
                        if (floor != null && previousBottom != null && previousBottom > topWidth) {
                            source.current = rowNodes[index].one("trPr")?.one("trHeight") ?: rowNodes[index]
                            val height = floor + (previousBottom - topWidth)
                            check(height <= 14_400f, "Minimum row height exceeds the physical layout limit")
                            PdfTableRow(row.cells, row.allowSplit, row.splitOversized, height)
                        } else row
                    }
                } else rows
                // These cells already carry their effective strokes, including explicitly absent shared edges.
                val defaultBorder = border.takeUnless { compoundTable || doubleTableBorder != null || legacySavedMergedBorderGrid }
                val sideClearance = position?.value("leftFromText")?.toIntOrNull()?.div(20f)?.takeIf { clearance ->
                    floatingMarginOffset != null && positionedIndent > clearance && positionedIndent + savedWidth + clearance >= contentWidth
                }
                val savedCenterExpansion = (savedWidths.sum() - savedWidth) / 2f
                val savedCenteredGrid = automaticLayout && centeredFloatingGrid != null && floatingCompleteColorGrid &&
                    centeredOverhang > 0f && !pageAnchored && savedCenterExpansion > 0f &&
                    centeredHalfOverhang + savedCenterExpansion <= minOf(page.margins.left + physicalIndent - centeredEdge,
                        page.margins.right - physicalIndent - centeredEdge)
                // Word counts the outer cell padding outside the text-area percentage.
                val renderedWidths = legacyPercentageOverhang?.let { (left, right) ->
                    val target = contentWidth + left + right
                    val scale = target / widths.sum()
                    widths.map { it * scale }
                } ?: widths
                val renderedIndent = legacyPercentageOverhang?.let { -it.first } ?: positionedIndent
                val renderedWidth = if (legacyPercentageOverhang == null) finalTableWidth else PdfPreferredWidth.points(renderedWidths.sum())
                return PdfTable(renderedWidths, layoutRows, padding, defaultBorder, count, renderedIndent,
                    when {
                        nestedOffset != null || savedExactBodyGrid -> PdfTableWidthPolicy.FIXED
                        naturalWidths -> PdfTableWidthPolicy.FIT_CONTENTS
                        automaticLayout && overwidePercent == null && !singleBandRule && !savedAnchoredWidth &&
                            !fixedOverhangingGrid && !fixedIndentedGrid && !savedFullWidthBorderGrid && !legacyAutomaticOutline &&
                            !legacySavedMergedBorderGrid && !legacyStyledPercentageGrid && legacyPercentageOverhang == null ->
                            PdfTableWidthPolicy.AUTO_FIT
                        else -> PdfTableWidthPolicy.FIXED
                    },
                    preferredWidth = renderedWidth)
                        .withRightOverflow(maxOf(legacyOverflow, fixedOverflow, savedGridOverflow, pageBandOverflow, centeredBandOverflow,
                            legacyPercentageOverhang?.second ?: 0f))
                        .withAlignment(alignment)
                        // Until the anchor starts, Word can retain body content above the wide centered table.
                        .let { result ->
                            if (nestedOffset != null) result.withFullWidthAnchorWrap(nestedOffset)
                            else if (pageAnchored) result.withPageRelativeTopOffset(floatingOffset)
                            else if (upwardWrappingTable) result.withFullWidthAnchorWrap(requireNotNull(floatingOffset), reflowEarlierText = true)
                            else result.withTextRelativeTopOffset(floatingOffset,
                                centeredFloating && centeredOverhang == 0f && !centeredBesideBlankFlow)
                                .withFullWidthAnchorWrap(centeredOverhang > 0f || edgeOffset != null || leftAnchorOverhang ||
                                    floatingCompleteColorGrid && !centeredFloating && positionedIndent <= halfBorder + .001f &&
                                    savedWidth >= contentWidth - 1f)
                                .withSideAnchorClearance(sideClearance)
                        }
                        .let { result -> if (savedCenteredGrid) result.withSavedCenteredGrid(savedWidths) else result }
            }

            return finishTable()
        }

        fun readBox(pict: XmlElement, partRelations: Map<String, String>, fields: Boolean = false): PdfTextBox {
            source.current = pict
            val vml = "urn:schemas-microsoft-com:vml"
            val word10 = "urn:schemas-microsoft-com:office:word"
            val shape = pict.elements().singleOrNull() ?: reject("Only one shape per drawing is supported")
            source.current = shape
            check(shape.name.namespaceURI == vml && shape.name.localPart == "rect", "Only rectangular VML text frames are supported")
            check(shape.attributes.keys.all { it.namespaceURI.isEmpty() && it.localPart in setOf("id", "style", "filled", "fillcolor", "stroked", "strokecolor", "strokeweight") }, "Unsupported frame attribute")
            val declarations = (shape.attribute("", "style") ?: reject("Frame style required")).split(';').filter { it.isNotBlank() }.map {
                val pair = it.split(':', limit = 2); check(pair.size == 2, "Invalid frame style"); pair[0].trim() to pair[1].trim()
            }
            val css = declarations.toMap()
            check(css.size == declarations.size && css.keys.all { it in setOf("position", "margin-left", "margin-top", "width", "height", "rotation", "mso-position-horizontal-relative", "mso-position-vertical-relative", "v-text-anchor") }, "Unsupported or duplicate frame style")
            check(css["position"] == "absolute", "Only positioned frames are supported")

            fun points(value: String?): Float = value?.takeIf { it.endsWith("pt") }?.dropLast(2)?.toFloatOrNull()?.takeIf { it.isFinite() } ?: reject("Physical frame dimensions required")

            val horizontal = css["mso-position-horizontal-relative"]
            check(horizontal in setOf("page", "margin", "text"), "Unsupported horizontal anchor")
            val vertical = css["mso-position-vertical-relative"]
            check(vertical in setOf("page", "margin", "text"), "Unsupported vertical anchor")
            val box = shape.elements().singleOrNull { it.name.namespaceURI == vml && it.name.localPart == "textbox" } ?: reject("Missing textbox")
            check(box.attributes.keys.all { it.namespaceURI.isEmpty() && it.localPart == "inset" }, "Unsupported textbox fitting")
            val inset = (box.attribute("", "inset") ?: reject("Explicit frame padding required")).split(',').map(::points)
            check(inset.size == 4, "Invalid frame padding")
            val content = box.elements().singleOrNull() ?: reject("Missing text frame content")
            check(content.name.namespaceURI == word && content.name.localPart == "txbxContent", "Invalid text frame content")
            children(content, setOf("p"))
            val wrapNode = shape.elements().singleOrNull { it.name.namespaceURI == word10 && it.name.localPart == "wrap" }
            check(shape.elements().all { it === box || it === wrapNode }, "Unsupported shape effect")
            check(wrapNode == null || wrapNode.attribute("", "type") == "topAndBottom" && wrapNode.attributes.size == 1, "Unsupported frame wrapping")
            val angle = css["rotation"]?.toFloatOrNull() ?: if ("rotation" in css) reject("Invalid rotation") else 0f
            check(angle == 0f, "VML rotation/text-flow combinations are not qualified; use a DrawingML frame")
            val paragraphs = content.elements().map { readParagraph(it, partRelations, fields, allowPageBreak = false) }
            source.current = shape
            val storedAlignment = when (css["v-text-anchor"]) {
                "top" -> PdfVerticalAlignment.TOP
                "middle" -> PdfVerticalAlignment.CENTER
                "bottom" -> PdfVerticalAlignment.BOTTOM
                else -> reject("Unsupported frame vertical alignment")
            }
            return PdfTextBox(points(css["margin-left"]) + if (horizontal == "page") 0f else page.margins.left,
                points(css["margin-top"]) + if (vertical == "margin") page.margins.top else 0f,
                points(css["width"]), points(css["height"]), paragraphs,
                if (vertical == "text") PdfBoxAnchor.PARAGRAPH else PdfBoxAnchor.PAGE, angle,
                PdfMargins(inset[1], inset[2], inset[3], inset[0]),
                if (shape.attribute("", "filled") == "f") null else color(shape.attribute("", "fillcolor")?.removePrefix("#") ?: reject("Explicit frame fill required")),
                if (shape.attribute("", "stroked") == "f") null else PdfBorder(points(shape.attribute("", "strokeweight")), color(shape.attribute("", "strokecolor")?.removePrefix("#") ?: reject("Explicit frame border required"))),
                if (forceLegacyTextBoxTop) PdfVerticalAlignment.TOP else storedAlignment,
                if (wrapNode == null) PdfBoxWrap.NONE else PdfBoxWrap.TOP_BOTTOM)
                .let { frame -> savedFooterFrames[pict]?.let(frame::withDrawingOrder) ?: frame }
        }

        fun readDrawingBox(node: XmlElement, partRelations: Map<String, String>, fields: Boolean = false,
            firstBodyParagraph: Boolean = false, isolatedFooterFrames: Boolean = false,
            inlineHost: PdfParagraph? = null, isolatedBodyFrame: Boolean = false, bodySpaceBefore: Float = 0f, firstHeaderFrame: Boolean = false,
            laterHeaderFrame: Boolean = false, isolatedHeaderFrame: Boolean = false,
            bodyOwner: String? = null, maySkipEmptyMarginFrame: Boolean = false,
            leadingMarginFrames: MutableList<Pair<PdfTextBox, Boolean>>? = null,
            isolatedCoverFrame: Boolean = false, backgroundCoverFrame: Boolean = false, emptyHeaderHost: Boolean = false,
            blankHeaderBackdropHost: Boolean = false, trailingBodyFrame: Boolean = false, coverArtworkOnly: Boolean = false,
            cellRelativeFrame: Boolean = false, floatingCellFrame: Boolean = false): PdfTextBox? {
            source.current = node
            val wps = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
            val anchor = node.elements().singleOrNull() ?: reject("Invalid floating drawing")
            val inline = inlineHost != null
            check(anchor.name.namespaceURI == wp && anchor.name.localPart == (if (inline) "inline" else "anchor"),
                "Invalid frame placement")
            if (inline) check(anchor.attributes.keys.all { it.namespaceURI.isEmpty() && it.localPart in setOf("distT", "distR", "distB", "distL") } &&
                anchor.attributes.values.all { it == "0" }, "Unsupported inline frame distances")
            val footer = fields && provenance[node]?.matches(Regex("word/footer[0-9]+[.]xml")) == true
            val leavesOtherObjects = anchor.attribute("", "allowOverlap") in setOf("0", "false")
            fun hasMarginAlignment(axis: String, alignment: String): Boolean {
                val position = anchor.elements().singleOrNull { it.name == javax.xml.namespace.QName(wp, "position$axis") }
                    ?: return false
                val coordinate = position.elements().singleOrNull() ?: return false
                return position.attributes.size == 1 && position.attribute("", "relativeFrom") == "margin" &&
                    coordinate.name == javax.xml.namespace.QName(wp, "align") && coordinate.attributes.isEmpty() &&
                    coordinate.elements().isEmpty() && coordinate.children.filterIsInstance<XmlText>().joinToString("") { it.text } == alignment
            }
            val marginAligned = leadingMarginFrames != null && !inline && !fields &&
                hasMarginAlignment("H", "center") && hasMarginAlignment("V", "top")
            val order = if (inline) null else WordDrawingOrder.read(anchor,
                allowRelocation = footer || marginAligned || isolatedHeaderFrame) { origin, message ->
                source.current = origin
                reject(message)
            }

            fun one(parent: XmlElement, ns: String, name: String) = parent.elements().singleOrNull { it.name.namespaceURI == ns && it.name.localPart == name } ?: reject("Missing or duplicate drawing property")

            fun numeric(value: String?) = value?.toFloatOrNull()?.takeIf { it.isFinite() } ?: reject("Invalid drawing coordinate")

            fun offset(position: XmlElement): Float {
                val coordinate = one(position, wp, "posOffset")
                check(coordinate.attributes.isEmpty() && coordinate.elements().isEmpty(), "Invalid frame offset structure")
                val raw = coordinate.children.filterIsInstance<XmlText>().joinToString("") { it.text }
                return numeric(raw) / 12700
            }

            fun horizontal(width: Float): Pair<Float, PdfAlignment?> {
                val position = one(anchor, wp, "positionH")
                source.current = position
                val reference = position.attribute("", "relativeFrom")
                check(position.attributes.size == 1 && position.elements().size == 1 &&
                    (reference in setOf("page", "margin", "column") || footer && reference == "rightMargin"),
                    "Unsupported horizontal frame reference")
                if (cellRelativeFrame) {
                    check(reference == "column" && position.elements().single().name == QName(wp, "posOffset"),
                        "Cell text frames require an explicit column offset")
                    return offset(position) to null
                }
                val origin = when (reference) {
                    "page" -> 0f
                    "rightMargin" -> page.width - page.margins.right
                    else -> page.margins.left
                }
                val coordinate = position.elements().single()
                if (coordinate.name.namespaceURI == wp && coordinate.name.localPart == "posOffset")
                    return (origin + offset(position)) to null
                check(reference != "rightMargin", "Right margin frame placement requires an explicit offset")
                check(coordinate.name.namespaceURI == wp && coordinate.name.localPart == "align" &&
                    coordinate.attributes.isEmpty() && coordinate.elements().isEmpty(), "Unsupported horizontal frame alignment")
                val alignment = when (coordinate.children.filterIsInstance<XmlText>().joinToString("") { it.text }) {
                    "left" -> PdfAlignment.LEFT
                    "center" -> PdfAlignment.CENTER
                    "right" -> PdfAlignment.RIGHT
                    else -> reject("Unsupported horizontal frame alignment")
                }
                if (reference == "page") return 0f to alignment
                val remaining = page.width - page.margins.left - page.margins.right - width
                val shift = when (alignment) {
                    PdfAlignment.CENTER -> remaining / 2f
                    PdfAlignment.RIGHT -> remaining
                    else -> 0f
                }
                return (origin + shift) to null
            }

            val extent = one(anchor, wp, "extent")
            val paintProperties = setOf("extent", "effectExtent", "docPr", "cNvGraphicFramePr")
            val wrapKinds = setOf("wrapNone", "wrapSquare", "wrapTight", "wrapThrough", "wrapTopAndBottom")
            val allowed = if (inline) paintProperties else paintProperties + setOf("simplePos", "positionH", "positionV") + wrapKinds
            check(anchor.elements().all { it.name.namespaceURI == wp && it.name.localPart in allowed ||
                it.name.namespaceURI == drawing && it.name.localPart == "graphic" ||
                !inline && it.name.namespaceURI == wp14 && it.name.localPart in setOf("sizeRelH", "sizeRelV") }, "Unsupported frame shape")
            val wrapping = anchor.elements().filter { it.name.namespaceURI == wp && it.name.localPart in wrapKinds }
            check(inline || wrapping.size == 1, "A floating text frame requires one wrap policy")
            val wrapPolicy = wrapping.singleOrNull()
            val fixedSquare = wrapPolicy?.name == QName(wp, "wrapSquare") &&
                wrapPolicy.attribute("", "wrapText") == "bothSides" && wrapPolicy.elements().isEmpty() &&
                wrapPolicy.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                hasMatchingSquareWrapDistances(wrapPolicy, anchor)
            if (cellRelativeFrame) {
                source.current = anchor
                val unwrapped = wrapPolicy?.name == QName(wp, "wrapNone") &&
                    wrapPolicy.attributes.isEmpty() && wrapPolicy.elements().isEmpty() &&
                    wrapPolicy.children.filterIsInstance<XmlText>().all { it.text.isBlank() }
                check(anchor.attribute("", "layoutInCell") in setOf("1", "true") &&
                    anchor.attribute("", "allowOverlap") in setOf("1", "true") && order?.layer == PdfDrawingLayer.FOREGROUND &&
                    (unwrapped || floatingCellFrame && fixedSquare),
                    "Cell text frames require a foreground in-cell anchor without wrapping")
            }
            val savedVertical = anchor.elements().singleOrNull { it.name == QName(wp, "positionV") }
            val headerContour = wrapPolicy?.takeIf { it.name == QName(wp, "wrapTight") &&
                blankHeaderBackdropHost && order?.layer == PdfDrawingLayer.BACKGROUND }
            val coverFrame = isolatedCoverFrame && (order?.layer == PdfDrawingLayer.FOREGROUND || backgroundCoverFrame)
            val coverSquare = coverFrame && fixedSquare
            val artworkOnlySquare = coverArtworkOnly && fixedSquare
            val trailingSquare = trailingBodyFrame && fixedSquare && order?.layer == PdfDrawingLayer.BACKGROUND &&
                savedVertical?.attribute("", "relativeFrom") == "paragraph" &&
                savedVertical.elements().singleOrNull()?.name == QName(wp, "posOffset")
            val coverOverlay = coverSquare || coverFrame && wrapPolicy?.name?.localPart == "wrapNone"
            // Dedicated artwork anchors have no text to wrap around their frames.
            val wrapped = wrapPolicy?.takeUnless { it.name.localPart == "wrapNone" || floatingCellFrame ||
                coverSquare || artworkOnlySquare || trailingSquare || it === headerContour }
            val square = wrapped?.takeIf { it.name.localPart == "wrapSquare" }
            val topAndBottom = wrapped?.takeIf { it.name.localPart == "wrapTopAndBottom" }
            val contour = wrapped?.takeUnless { it === square || it === topAndBottom }
            val marginContour = savedVertical?.attribute("", "relativeFrom") == "margin" &&
                savedVertical.elements().singleOrNull()?.name == QName(wp, "posOffset")
            val fixedBodyContour = contour?.name == QName(wp, "wrapTight") && isolatedBodyFrame &&
                bodyOwner != null && !fields && !leavesOtherObjects &&
                (marginContour || firstBodyParagraph && savedVertical?.attribute("", "relativeFrom") == "page")
            val squareHeaderFrame = square != null && isolatedHeaderFrame && order?.layer == PdfDrawingLayer.BACKGROUND
            val savedEmptyMarker = square != null && order?.layer == PdfDrawingLayer.BACKGROUND &&
                hasMatchingSquareWrapDistances(square, anchor) && anchor.descendants().any { node ->
                    node.name == QName(word, "textDirection") && node.value("val") == "btLr"
                }
            val emptyHeaderSquare = savedEmptyMarker && emptyHeaderHost
            val emptyBodyMarginSquare = savedEmptyMarker && !fields && bodyOwner != null &&
                savedVertical?.attribute("", "relativeFrom") == "paragraph" &&
                anchor.elements().singleOrNull { it.name == QName(wp, "positionH") }?.let { position ->
                    position.attribute("", "relativeFrom") == "margin" &&
                        position.elements().singleOrNull()?.takeIf { it.name == QName(wp, "posOffset") }?.children
                            ?.filterIsInstance<XmlText>()?.joinToString("") { it.text }?.toLongOrNull()?.let { it < 0 } == true
                } == true
            val marginFrame = square != null && footer && maySkipEmptyMarginFrame &&
                one(anchor, wp, "positionH").attribute("", "relativeFrom") == "leftMargin"
            if (square != null) {
                source.current = square
                check((emptyHeaderSquare || emptyBodyMarginSquare ||
                    ((isolatedBodyFrame || bodyOwner != null) && !fields || marginFrame || marginAligned || squareHeaderFrame) &&
                    square.attributes.size == 1) &&
                    square.attribute("", "wrapText") == "bothSides" && square.elements().isEmpty() &&
                    square.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                    (marginAligned || squareHeaderFrame || emptyHeaderSquare || emptyBodyMarginSquare || order?.layer == PdfDrawingLayer.FOREGROUND),
                    "Square-wrapped frames require a qualified body or header anchor")
            }
            topAndBottom?.let {
                source.current = it
                check(isolatedBodyFrame && !fields && it.attributes.isEmpty() && it.elements().isEmpty() &&
                    it.children.filterIsInstance<XmlText>().all { text -> text.text.isBlank() } && order != null,
                    "Top-and-bottom frames require one ordinary body anchor")
            }
            val shapedWrap = contour?.let {
                source.current = it
                check(!fields && bodyOwner != null, "A shaped wrap contour requires one ordinary body frame")
                WordImageWrapContour.frameRectangle(it) { origin, message -> source.current = origin; reject(message) }
            }
            val wrapInsets = shapedWrap?.insets
            val exterior = WordInlineImagePadding.read(one(anchor, wp, "effectExtent")) { origin, message -> source.current = origin; reject(message) }
            val graphic = one(one(anchor, drawing, "graphic"), drawing, "graphicData")
            source.current = graphic
            check(graphic.attribute("", "uri") != "http://schemas.microsoft.com/office/word/2010/wordprocessingGroup",
                "Grouped DrawingML shapes in a text frame are not supported")
            check(graphic.attribute("", "uri") == wps && graphic.elements().size == 1, "Unsupported floating graphic")
            val shape = one(graphic, wps, "wsp")
            if (!fields && bodyOwner != null && WordBodyEllipse.matches(shape)) {
                val vertical = one(anchor, wp, "positionV")
                val sizes = anchor.elements().filter { it.name.namespaceURI == wp14 }
                source.current = anchor
                check(wrapPolicy?.name == QName(wp, "wrapNone") &&
                    wrapPolicy.attributes.isEmpty() && wrapPolicy.elements().isEmpty() &&
                    wrapPolicy.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                    order?.layer == PdfDrawingLayer.FOREGROUND && !leavesOtherObjects &&
                    maxOf(exterior.top, exterior.right, exterior.bottom, exterior.left) <= 4f &&
                    vertical.attributes == mapOf(QName("relativeFrom") to "paragraph") && vertical.elements().size == 1 &&
                    sizes.map { it.name }.toSet().size == sizes.size &&
                    sizes.all { size -> WordAnchorMetadata.read(size) { message -> source.current = size; reject(message) } == null },
                    "Body ellipses require fixed foreground coordinates without text wrapping")
                val width = numeric(extent.attribute("", "cx")) / 12_700f
                val (left, alignment) = horizontal(width)
                check(alignment == null, "Body ellipses require a physical horizontal offset")
                val blank = readParagraph(XmlElement(QName(word, "p")), partRelations, allowPageBreak = false)
                val style = blank.runs.filterIsInstance<PdfTextRun>().single().style
                return WordBodyEllipse.read(shape, extent, left, offset(vertical), page, requireNotNull(order),
                    bodyOwner, style, theme, themeColors) { origin, message -> source.current = origin; reject(message) }
            }
            val pageHeader = fields && (provenance[node] ?: activePart).matches(Regex("word/header[0-9]+[.]xml"))
            if ((pageHeader || footer) && order?.layer == PdfDrawingLayer.BACKGROUND &&
                WordClosedFillPath.isPageBandArtwork(shape)) {
                val horizontal = one(anchor, wp, "positionH")
                val vertical = one(anchor, wp, "positionV")
                source.current = anchor
                check(wrapPolicy?.name == QName(wp, "wrapNone") &&
                    wrapPolicy.attributes.isEmpty() && wrapPolicy.elements().isEmpty() &&
                    wrapPolicy.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                    exterior == PdfMargins(0f, 0f, 0f, 0f) &&
                    anchor.elements().none { it.name.namespaceURI == wp14 } &&
                    listOf(horizontal, vertical).all { it.attributes == mapOf(QName("relativeFrom") to "page") &&
                        it.elements().singleOrNull()?.name == QName(wp, "posOffset") },
                    "Filled page-band artwork requires fixed unwrapped page offsets without effects")
                val blank = readParagraph(XmlElement(QName(word, "p")), partRelations, fields, allowPageBreak = false)
                val style = blank.runs.filterIsInstance<PdfTextRun>().single().style
                return WordClosedFillPath.pageBandArtwork(shape, extent, offset(horizontal), offset(vertical), page, order,
                    style, themeColors) { origin, message -> source.current = origin; reject(message) }
            }
            val unlabelled = WordUnlabelledShape.isUnlabelledShape(shape)
            if (firstBodyParagraph && !fields && wrapPolicy?.name == QName(wp, "wrapNone") &&
                order?.layer == PdfDrawingLayer.BACKGROUND && WordUnlabelledShape.isUnlabelledShape(shape, requireStyle = false)) {
                val vertical = one(anchor, wp, "positionV")
                val height = numeric(extent.attribute("", "cy")) / 12_700f
                val top = vertical.elements().singleOrNull()
                val savedSizes = anchor.elements().filter { it.name.namespaceURI == wp14 }
                if (height >= page.height && vertical.attributes == mapOf(QName("relativeFrom") to "page") &&
                    top?.name == QName(wp, "align") && top.attributes.isEmpty() && top.elements().isEmpty() &&
                    top.children.filterIsInstance<XmlText>().joinToString("") { it.text } == "top" &&
                    savedSizes.map { it.name }.toSet().size == savedSizes.size && savedSizes.all { size ->
                        source.current = size
                        WordAnchorMetadata.read(size, ::reject) == null
                    }) {
                    val width = numeric(extent.attribute("", "cx")) / 12_700f
                    val (left, alignment) = horizontal(width)
                    check(alignment == null || alignment == PdfAlignment.LEFT, "A page backdrop requires a left offset")
                    val blank = readParagraph(XmlElement(QName(word, "p")), partRelations, allowPageBreak = false)
                    val style = blank.runs.filterIsInstance<PdfTextRun>().single().style
                    return WordPageBackdrop.read(shape, extent, left, width, height, page, order, style, theme, themeColors) {
                            origin, message -> source.current = origin; reject(message)
                    }
                }
            }
            if (bodyOwner != null && !fields && isolatedBodyFrame && unlabelled &&
                order?.layer == PdfDrawingLayer.BACKGROUND && !leavesOtherObjects &&
                wrapPolicy?.name == QName(wp, "wrapNone") && wrapPolicy.attributes.isEmpty() &&
                wrapPolicy.elements().isEmpty() && wrapPolicy.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                savedVertical?.attributes == mapOf(QName("relativeFrom") to "paragraph")) {
                source.current = anchor
                val position = one(anchor, wp, "positionH")
                val sizes = anchor.elements().filter { it.name.namespaceURI == wp14 }
                check(position.attribute("", "relativeFrom") in setOf("column", "margin") &&
                    exterior.left == 0f && exterior.right == 0f && exterior.top == 0f && exterior.bottom <= .1f &&
                    sizes.map { it.name }.toSet().size == sizes.size &&
                    sizes.all { size -> WordAnchorMetadata.read(size) { message -> source.current = size; reject(message) } == null },
                    "Body backdrop requires fixed paragraph and column offsets without effects")
                val width = numeric(extent.attribute("", "cx")) / 12_700f
                val height = numeric(extent.attribute("", "cy")) / 12_700f
                val (left, alignment) = horizontal(width)
                check(alignment == null, "Body backdrop requires a horizontal offset")
                val blank = readParagraph(XmlElement(QName(word, "p")), partRelations, allowPageBreak = false)
                val style = blank.runs.filterIsInstance<PdfTextRun>().single().style
                return WordPageBackdrop.readBodyRectangle(shape, extent, left, offset(requireNotNull(savedVertical)),
                    width, height, page, order, bodyOwner, style, themeColors) { origin, message ->
                        source.current = origin
                        reject(message)
                    }
            }
            val plainBackdrop = firstHeaderFrame && order?.layer == PdfDrawingLayer.BACKGROUND && unlabelled
            val outlinedRectangle = square != null && bodyOwner != null && unlabelled
            val shapeChildren = if (plainBackdrop || outlinedRectangle) setOf("cNvSpPr", "spPr", "style", "bodyPr")
                else setOf("cNvSpPr", "spPr", "txbx", "bodyPr")
            val qualifiedStyle = if (plainBackdrop || outlinedRectangle || inline) null else shape.elements()
                .singleOrNull { it.name.namespaceURI == wps && it.name.localPart == "style" }
                ?.takeIf { WordFramePaint.hasQualifiedShapeStyle(it, shape) }
            val contentChildren = shape.elements().filterNot { it === qualifiedStyle }
            val identity = contentChildren.singleOrNull { it.name == javax.xml.namespace.QName(wps, "cNvPr") }
            identity?.let {
                source.current = it
                check(it.attributes.keys.all { name -> name.namespaceURI.isEmpty() && name.localPart in setOf("id", "name", "descr", "title", "hidden") } &&
                    it.attribute("", "id")?.toLongOrNull() in 0L..4_294_967_295L && it.attribute("", "name") != null &&
                    it.attribute("", "hidden") in setOf(null, "0", "false") && it.elements().isEmpty() &&
                    it.children.filterIsInstance<XmlText>().all { text -> text.text.isBlank() }, "Unsupported nonvisual frame properties")
            }
            val visibleChildren = contentChildren.filterNot { it === identity }
            check(visibleChildren.size == shapeChildren.size &&
                visibleChildren.all { it.name.namespaceURI == wps && it.name.localPart in shapeChildren }, "Unsupported shape content")
            val nonvisual = one(shape, wps, "cNvSpPr")
            val passiveLocks = nonvisual.elements()
            val implicitInlineTextRole = inline && nonvisual.attributes.isEmpty() && passiveLocks.isEmpty() &&
                nonvisual.children.filterIsInstance<XmlText>().all { it.text.isBlank() }
            val implicitTextRole = !inline && nonvisual.attributes.isEmpty() && passiveLocks.size <= 1 &&
                nonvisual.children.filterIsInstance<XmlText>().all { it.text.isBlank() } && passiveLocks.all { lock ->
                    lock.name == javax.xml.namespace.QName(drawing, "spLocks") && lock.elements().isEmpty() &&
                        lock.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                        lock.attributes.isNotEmpty() && lock.attributes.all { (key, value) ->
                            key.namespaceURI.isEmpty() && key.localPart in setOf("noChangeArrowheads", "noGrp") &&
                                value in setOf("0", "1", "false", "true")
                        }
                }
            check(plainBackdrop || implicitTextRole || implicitInlineTextRole || nonvisual.attribute("", "txBox") in setOf("1", "true"),
                "Text frame required")
            if (inline && !implicitInlineTextRole) check(nonvisual.attributes.size == 1 && nonvisual.elements().size <= 1 &&
                nonvisual.elements().all { lock -> lock.name.namespaceURI == drawing && lock.name.localPart == "spLocks" &&
                    lock.elements().isEmpty() && lock.attributes.size == 1 &&
                    lock.attribute("", "noChangeArrowheads") in setOf("1", "true") }, "Unsupported nonvisual inline frame properties")
            val props = one(shape, wps, "spPr")
            val passivePaint = WordFramePaint.passivePaintMetadata(props) { origin, message -> source.current = origin; reject(message) }
            props.elements().firstOrNull { it !in passivePaint &&
                (it.name.namespaceURI != drawing || it.name.localPart !in setOf("xfrm", "prstGeom", "solidFill", "noFill", "ln")) }?.let { unsupported ->
                source.current = unsupported
                reject("Unsupported shape effect or geometry: ${unsupported.name.localPart.take(64)}")
            }
            val transform = one(props, drawing, "xfrm")
            if (emptyHeaderSquare || emptyBodyMarginSquare) {
                fun empty(element: XmlElement) = element.attributes.isEmpty() && element.elements().isEmpty() &&
                    element.children.filterIsInstance<XmlText>().all { it.text.isBlank() }
                fun values(element: XmlElement, names: Set<String>) = element.attributes.keys == names.map { QName(it) }.toSet() &&
                    element.elements().isEmpty() && element.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                    element.attributes.values.all { value -> value.toLongOrNull()?.let { it in -182_880_000L..182_880_000L } == true }
                fun transparent(element: XmlElement) = element.name == QName(drawing, "noFill") && empty(element)
                fun storedOffset(axis: String, reference: String): Float? {
                    val element = one(anchor, wp, axis)
                    val coordinate = element.elements().singleOrNull() ?: return null
                    if (element.attributes != mapOf(QName("relativeFrom") to reference) ||
                        coordinate.name != QName(wp, "posOffset") || coordinate.attributes.isNotEmpty() || coordinate.elements().isNotEmpty())
                        return null
                    return coordinate.children.filterIsInstance<XmlText>().joinToString("") { it.text }
                        .toLongOrNull()?.takeIf { it in -182_880_000L..182_880_000L }?.div(12_700f)
                }
                val textbox = one(shape, wps, "txbx")
                val content = one(textbox, word, "txbxContent")
                val paragraph = one(content, word, "p")
                val properties = one(paragraph, word, "pPr")
                val direction = one(properties, word, "textDirection")
                val geometry = one(props, drawing, "prstGeom")
                val stroke = one(props, drawing, "ln")
                val height = numeric(extent.attribute("", "cy")) / 12_700f
                val width = numeric(extent.attribute("", "cx")) / 12_700f
                val noEffects = exterior == PdfMargins(0f, 0f, 0f, 0f) &&
                    listOf("distT", "distB").all { anchor.attribute("", it) in setOf(null, "0") }
                val x = storedOffset("positionH", "margin")
                val y = storedOffset("positionV", "paragraph")
                val withinMargin = if (emptyHeaderSquare) {
                    x == 0f && y == 0f && twips(margins.value("header")) + bodySpaceBefore + height <= page.margins.top
                } else {
                    val clearance = (anchor.attribute("", "distR")?.let(::numeric) ?: 0f) / 12_700f
                    val body = one(shape, wps, "bodyPr")
                    WordFrameTextMetadata.validateFixed(body, true, { invalid, message ->
                        source.current = invalid
                        reject(message)
                    }, allowImplicitFixed = true)
                    x != null && y != null && y in 0f..page.height && x >= -page.margins.left && x + width + clearance <= .001f &&
                        anchor.elements().none { it.name.namespaceURI == wp14 }
                }
                source.current = shape
                // There is no paint or wrap exclusion in the body rectangle.
                check(noEffects && withinMargin &&
                    width in 1f..72f && height in 1f..72f && values(extent, setOf("cx", "cy")) &&
                    transform.attributes.isEmpty() && transform.elements().size == 2 &&
                    values(one(transform, drawing, "off"), setOf("x", "y")) && values(one(transform, drawing, "ext"), setOf("cx", "cy")) &&
                    geometry.attributes == mapOf(QName("prst") to "rect") && empty(one(geometry, drawing, "avLst")) && geometry.elements().size == 1 &&
                    props.elements().size == 4 && transparent(one(props, drawing, "noFill")) && stroke.attributes.isEmpty() &&
                    stroke.elements().singleOrNull()?.let(::transparent) == true &&
                    listOf(textbox, content, paragraph, properties).all { container -> container.elements().size == 1 &&
                        container.children.filterIsInstance<XmlText>().all { it.text.isBlank() } } &&
                    direction.attributes == mapOf(QName(word, "val") to "btLr") && direction.children.isEmpty(),
                    if (emptyHeaderSquare) "Wrapped header marker must be an unpainted empty rectangle inside the top margin"
                    else "Wrapped body marker must be an unpainted empty rectangle outside the text column")
                return null
            }
            check(transform.attributes.keys.all { it.namespaceURI.isEmpty() && it.localPart == "rot" }, "Flipped frames are unsupported")
            val origin = one(transform, drawing, "off")
            // These fixed shapes use the explicit anchor independently of the saved local origin.
            val savedFixedOrigin = (backgroundCoverFrame || trailingSquare || coverArtworkOnly) && origin.attributes.size == 2 && origin.elements().isEmpty() &&
                origin.children.filterIsInstance<XmlText>().all { it.text.isBlank() } && listOf("x", "y").all { name ->
                    origin.attribute("", name)?.toLongOrNull() in -182_880_000L..182_880_000L
                }
            check(savedFixedOrigin || origin.attribute("", "x") == "0" && origin.attribute("", "y") == "0",
                "Unsupported local transform")
            val size = one(transform, drawing, "ext")
            val geometry = one(props, drawing, "prstGeom")
            val wedgeCallout = geometry.attribute("", "prst") == "wedgeRectCallout"
            val rounding = if (geometry.attribute("", "prst") == "roundRect") {
                WordFramePaint.roundedCornerScale(geometry) { origin, message -> source.current = origin; reject(message) }
            } else null
            val firstSquareFrame = firstBodyParagraph && square != null && bodyOwner != null
            val roundedExtent = firstSquareFrame && size.attributes.size == 2 && extent.attributes.size == 2 &&
                listOf("cx", "cy").all { name ->
                    val internal = size.attribute("", name)?.toDoubleOrNull()
                    val external = extent.attribute("", name)?.toDoubleOrNull()
                    internal != null && external != null && kotlin.math.abs(internal - external) <= 127.0
                }
            val bodyProps = one(shape, wps, "bodyPr")
            val cachedInlineAutofitHeight = inline && transform.attribute("", "rot") in setOf(null, "0") &&
                bodyProps.elements().any { it.name == QName(drawing, "spAutoFit") } && bodyProps.attribute("", "wrap") == "square" &&
                size.attributes.size == 2 && extent.attributes.size == 2 && size.elements().isEmpty() && extent.elements().isEmpty() &&
                size.attribute("", "cx") == extent.attribute("", "cx") &&
                listOf(size, extent).all { it.attribute("", "cy")?.toLongOrNull()?.let { height -> height in 1L..182_880_000L } == true }
            val cachedCoverExtent = coverArtworkOnly && wrapped == null && transform.attribute("", "rot") in setOf(null, "0") &&
                size.attributes.size == 2 && extent.attributes.size == 2 && size.elements().isEmpty() && extent.elements().isEmpty() &&
                listOf("cx", "cy").all { name ->
                    val internal = size.attribute("", name)?.toLongOrNull()
                    val external = extent.attribute("", name)?.toLongOrNull()
                    internal != null && external != null && internal in 1L..182_880_000L && external in 1L..182_880_000L &&
                        kotlin.math.abs(internal - external) <= 12_700L
                }
            check((size.attributes == extent.attributes || roundedExtent || cachedInlineAutofitHeight || cachedCoverExtent) &&
                (geometry.attribute("", "prst") == "rect" || rounding != null || wedgeCallout),
                "Inconsistent frame geometry")
            if (outlinedRectangle) {
                source.current = geometry
                val adjustments = one(geometry, drawing, "avLst")
                check(geometry.attributes.size == 1 && geometry.elements().size == 1 && adjustments.attributes.isEmpty() &&
                    adjustments.elements().isEmpty() && adjustments.children.filterIsInstance<XmlText>().none { it.text.isNotBlank() },
                    "A themed outline requires an unadjusted rectangle")
            }
            val rotation = (transform.attribute("", "rot")?.let(::numeric) ?: 0f) / 60000
            fun textInset(name: String, unrotatedDefault: Float): Float {
                val value = bodyProps.attribute("", name)
                return if (value == null && rotation == 0f) unrotatedDefault else numeric(value) / 12_700f
            }

            val autoFit = if (plainBackdrop) null else WordFrameTextMetadata.validate(bodyProps, rotation == 0f) { origin, message ->
                source.current = origin
                reject(message)
            }
            if (rounding != null) {
                source.current = geometry
                check(!inline && !plainBackdrop && !outlinedRectangle && wrapped == null && autoFit == null && rotation == 0f,
                    "Rounded rectangles require a fixed anchored frame without wrap")
            }
            if (wedgeCallout) {
                source.current = geometry
                check(!inline && !fields && !plainBackdrop && !outlinedRectangle && wrapped == null && autoFit == null &&
                    rotation == 0f && (cellRelativeFrame || anchor.elements().none { it.name.namespaceURI == wp14 }) &&
                    listOf("positionH", "positionV").all { name ->
                        one(anchor, wp, name).elements().singleOrNull()?.name == QName(wp, "posOffset")
                    }, "Rectangular callouts require a fixed unrotated body frame with explicit offsets")
            }
            val textAxisRotation = when (bodyProps.attribute("", "vert")) {
                "vert270" -> -90f
                "vert" -> 90f
                else -> 0f
            }
            if (autoFit == null && !plainBackdrop) {
                source.current = bodyProps
                val textRotation = bodyProps.attribute("", "rot") ?: "0".takeIf { rotation == 0f }
                val textDirection = bodyProps.attribute("", "vert") ?: "horz".takeIf { rotation == 0f }
                val textWrapping = bodyProps.attribute("", "wrap") ?: "square".takeIf { rotation == 0f }
                check(textRotation == "0" && (textDirection == "horz" || textAxisRotation != 0f) &&
                    textWrapping == "square", "Unsupported text direction")
                check(bodyProps.attribute("", "vertOverflow") in setOf(null, "overflow"), "Unsupported fixed frame overflow policy")
                WordFrameTextMetadata.validateFixed(bodyProps, rotation == 0f, reject = { origin, message ->
                    source.current = origin
                    reject(message)
                }, allowImplicitFixed = backgroundCoverFrame || trailingSquare || coverArtworkOnly)
            }
            val content = if (plainBackdrop || outlinedRectangle) null else one(one(shape, wps, "txbx"), word, "txbxContent")
            val leadingTableSource = content?.elements()?.firstOrNull()?.takeIf { it.name == QName(word, "tbl") }
            content?.let {
                children(it, if (leadingTableSource == null) setOf("p") else setOf("tbl", "p"))
                if (leadingTableSource != null) {
                    source.current = leadingTableSource
                    check(!inline && !fields && rotation == 0f && textAxisRotation == 0f && autoFit == null && wrapped == null &&
                        it.elements().drop(1).isNotEmpty() && it.elements().drop(1).all { child -> child.name == QName(word, "p") },
                        "A table must precede the text in a fixed unwrapped body frame")
                }
                if (coverOverlay) NativeDocxBookmarks(context).omitTerminalFrameSelection(it, parsed.values)
                if ((inline || (backgroundCoverFrame || trailingSquare || coverArtworkOnly) && textAxisRotation == 0f) && rotation == 0f && autoFit == null) {
                    // The drawing's horizontal body mode controls layout for these fixed frames.
                    for (paragraph in it.elements()) {
                        val properties = paragraph.one("pPr") ?: continue
                        val directions = properties.elements().filter { child -> child.name == QName(word, "textDirection") }
                        if (directions.isEmpty()) continue
                        source.current = directions.getOrNull(1) ?: directions.first()
                        check(directions.size == 1, "Duplicate frame paragraph direction")
                        val direction = directions.single()
                        attributes(direction, setOf("val")); children(direction, emptySet())
                        check(direction.value("val") == "btLr" && direction.children.filterIsInstance<XmlText>().all { text -> text.text.isBlank() },
                            "Unsupported frame paragraph direction")
                        properties.children.remove(direction)
                    }
                }
            }
            val strokes = props.elements().filter { it.name.namespaceURI == drawing && it.name.localPart == "ln" }
            check(strokes.size <= 1, "Duplicate shape border")
            val explicitStroke = strokes.singleOrNull()
            val hiddenCompoundInset = explicitStroke?.takeIf { !inline && !plainBackdrop && !outlinedRectangle && autoFit == null }
                ?.let(WordFramePaint::hiddenCompoundInset)
            val textOutline = WordFramePaint.textOutline(qualifiedStyle, explicitStroke, theme, themeColors) { origin, message ->
                source.current = origin
                throw source.failure(message, provenance[origin] ?: activePart)
            }
            val border = if (outlinedRectangle) {
                source.current = props
                check(shape.attributes.isEmpty() && props.attributes.isEmpty() && props.elements().any {
                    it.name.namespaceURI == drawing && it.name.localPart == "noFill"
                }, "A themed outline requires an explicit transparent rectangle")
                val reference = one(one(shape, wps, "style"), drawing, "lnRef")
                WordFramePaint.outline(reference, explicitStroke, theme, themeColors) { origin, message ->
                    source.current = origin
                    throw source.failure(message, provenance[origin] ?: activePart)
                }
            } else if (textOutline != null) textOutline.border else if (hiddenCompoundInset == null) explicitStroke?.let { line ->
                WordFramePaint.stroke(line, themeColors) { origin, message -> source.current = origin; reject(message) }
            } else null
            val frameTextColor by lazy { WordFramePaint.textThemeColor(qualifiedStyle, themeColors) }
            val eastAsianInline = inline && autoFit == PdfTextBoxAutoFit.HEIGHT && border == null &&
                rotation == 0f && textAxisRotation == 0f && bodyProps.attribute("", "anchor") in setOf(null, "t")
            val leadingTable = leadingTableSource?.let { readTable(it, partRelations, fields, depth = 1, frameTable = true) }
            val japaneseFixedFrame = wedgeCallout || !inline && !fields && geometry.attribute("", "prst") == "rect" &&
                wrapPolicy?.name == QName(wp, "wrapNone") && order?.layer == PdfDrawingLayer.FOREGROUND &&
                autoFit == null && rotation == 0f && textAxisRotation == 0f && leadingTable == null
            val frameLineGrid = sectionGrid?.takeIf { japaneseFixedFrame && it.value("type") == "lines" }
            val paragraphs = content?.elements()?.filterNot { it === leadingTableSource }?.map {
                readParagraph(it, partRelations, fields, allowPageBreak = false, lineGrid = frameLineGrid,
                    inlineEastAsianFrame = eastAsianInline, japaneseFixedFrame = japaneseFixedFrame,
                    frameTextColor = { frameTextColor })
            }
                ?: run {
                    val blank = readParagraph(XmlElement(javax.xml.namespace.QName(word, "p")), partRelations, fields, allowPageBreak = false)
                    val placeholder = if (outlinedRectangle) {
                        val font = blank.runs.filterIsInstance<PdfTextRun>().single().style.fontId
                        PdfParagraph(listOf(PdfTextRun(" ", PdfTextStyle(font, 1f))), 0f, 0f, PdfParagraphFormat(exactLineHeight = 3f))
                    } else blank
                    listOf(placeholder)
                }
            val relativeElements = anchor.elements().filter { it.name.namespaceURI == wp14 }
            if (cellRelativeFrame) {
                source.current = anchor
                check(relativeElements.distinctBy { it.name }.size == relativeElements.size,
                    "Duplicate cell frame sizing controls")
            }
            val relativeSizes = relativeElements.mapNotNull { element ->
                source.current = element
                WordAnchorMetadata.read(element, ::reject)
            }
            check(!cellRelativeFrame || relativeSizes.isEmpty(), "Cell text frames require fixed dimensions")
            val relativeSideWidth = firstSquareFrame && relativeSizes.singleOrNull()?.let { it.horizontal && it.reference == "margin" } == true &&
                autoFit == null && rotation == 0f && one(anchor, wp, "positionH").attribute("", "relativeFrom") == "margin"
            val relativeUnwrappedAutofit = wrapPolicy?.name?.localPart == "wrapNone" && relativeSizes.isNotEmpty() &&
                relativeSizes.distinctBy { it.horizontal }.size == relativeSizes.size && relativeSizes.all { it.reference == "margin" } &&
                one(anchor, wp, "positionH").let { position ->
                    position.attribute("", "relativeFrom") == "page" && position.elements().singleOrNull()?.name == QName(wp, "posOffset")
                } && one(anchor, wp, "positionV").elements().singleOrNull()?.name == QName(wp, "posOffset")
            // Height-only autofit uses the resulting text height even when the frame has a relative width or a saved height.
            val knownAutofitAnchor = bodyOwner != null ||
                (firstBodyParagraph || coverArtworkOnly) && !fields && relativeUnwrappedAutofit
            val savedAutofitHeight = knownAutofitAnchor && autoFit == PdfTextBoxAutoFit.HEIGHT && rotation == 0f &&
                one(anchor, wp, "positionV").attribute("", "relativeFrom") == "paragraph" &&
                (relativeUnwrappedAutofit || square != null &&
                    relativeSizes.singleOrNull()?.let { !it.horizontal && it.reference == "margin" } == true)
            val relativeHeaderFrame = isolatedHeaderFrame && (wrapped == null || squareHeaderFrame) &&
                autoFit != PdfTextBoxAutoFit.WIDTH_AND_HEIGHT && rotation == 0f && hasMarginAlignment("H", "center") &&
                relativeSizes.singleOrNull { it.horizontal }?.let { it.reference == "margin" && it.fraction == 1.0 } == true &&
                relativeSizes.singleOrNull { !it.horizontal }?.reference == "page" &&
                one(anchor, wp, "positionV").attribute("", "relativeFrom") == "page" &&
                one(anchor, wp, "positionV").elements().singleOrNull()?.name == javax.xml.namespace.QName(wp, "posOffset")
            if (relativeSizes.isNotEmpty() && !relativeSideWidth && !savedAutofitHeight && !relativeHeaderFrame) {
                source.current = anchor
                val positionH = one(anchor, wp, "positionH")
                val positionV = one(anchor, wp, "positionV")
                check(!inline && autoFit == null && rotation == 0f &&
                    positionH.elements().singleOrNull()?.name?.localPart == "posOffset" &&
                    positionV.attribute("", "relativeFrom") == "page" &&
                    positionV.elements().singleOrNull()?.name?.localPart == "posOffset",
                    "Relative frame sizing requires an unrotated fixed page frame with explicit offsets")
            }
            val storedWidth = numeric(extent.attribute("", "cx")) / 12700
            val storedHeight = numeric(extent.attribute("", "cy")) / 12700
            val width = relativeSizes.singleOrNull { it.horizontal }?.limit(page)?.toFloat() ?: storedWidth
            val height = relativeSizes.singleOrNull { !it.horizontal && !savedAutofitHeight }?.limit(page)?.toFloat() ?: storedHeight

            if (headerContour != null) {
                val positions = listOf(one(anchor, wp, "positionH"), one(anchor, wp, "positionV"))
                source.current = headerContour
                val contour = WordImageWrapContour.frameRectangle(headerContour) { origin, message -> source.current = origin; reject(message) }
                val below = (anchor.attribute("", "distB")?.let(::numeric) ?: 0f) / 12_700f
                val fill = WordFramePaint.fill(props, themeColors) { origin, message -> source.current = origin; reject(message) }
                val pictures = paragraphs.flatMap { it.runs.filterIsInstance<PdfImageRun>() }
                check(positions.all { it.attributes == mapOf(QName("relativeFrom") to "page") &&
                    it.elements().singleOrNull()?.name == QName(wp, "posOffset") } &&
                    offset(positions[0]) in -72f..0f && offset(positions[1]) == 0f &&
                    offset(positions[0]) + width >= page.width && width <= page.width * 1.5f &&
                    height >= 3f && height + exterior.bottom + below <= page.margins.top &&
                    !contour.extendsBeyondFrame && rotation == 0f && textAxisRotation == 0f && rounding == null &&
                    relativeSizes.isEmpty() && autoFit == null && border == null && fill != null &&
                    bodyProps.attribute("", "anchor") in setOf(null, "t") && pictures.size <= 1 &&
                    unprintedBand(paragraphs, allowInlinePicture = true) &&
                    paragraphs.all { paragraph -> paragraph.background == null && paragraph.endDestinations.isEmpty() &&
                        paragraph.runs.filterIsInstance<PdfTextRun>().all { it.style.background == null } },
                    "A tight-wrapped header backdrop must contain only blank paragraphs and stay above body text")
                val picture = pictures.singleOrNull()
                if (picture == null) {
                    val font = paragraphs.firstNotNullOfOrNull { it.runs.filterIsInstance<PdfTextRun>().firstOrNull() }
                        ?.style?.fontId ?: reject("Missing header backdrop paragraph style")
                    val blank = PdfParagraph(listOf(PdfTextRun(" ", PdfTextStyle(font, 1f))), 0f, 0f, PdfParagraphFormat(exactLineHeight = 3f))
                    return PdfTextBox(0f, 0f, page.width, height, listOf(blank), PdfBoxAnchor.PAGE,
                        padding = PdfMargins(0f, 0f, 0f, 0f), fill = fill).withDrawingOrder(order)
                }
                val imageIndex = paragraphs.indexOfFirst { picture in it.runs }
                val imageParagraph = paragraphs[imageIndex]
                val format = imageParagraph.format
                val originalInset = numeric(bodyProps.attribute("", "lIns")) / 12_700f
                val imageIndent = offset(positions[0]) + originalInset + format.leftIndent
                check(imageParagraph.runs.singleOrNull() === picture && format.alignment == PdfAlignment.LEFT &&
                    format.firstLineIndent == 0f && format.rightIndent == 0f && format.textDirection == null &&
                    imageIndent >= 0f && imageIndent + picture.image.width + picture.padding.left + picture.padding.right <= page.width,
                    "A header backdrop logo must fit entirely inside the printed page")
                val clipped = paragraphs.take(imageIndex).map { it.copy(format = it.format.copy(leftIndent = 0f, rightIndent = 0f, firstLineIndent = 0f)) } +
                    imageParagraph.copy(format = format.copy(leftIndent = imageIndent))
                val padding = PdfMargins(numeric(bodyProps.attribute("", "tIns")) / 12_700f, 0f,
                    numeric(bodyProps.attribute("", "bIns")) / 12_700f, 0f)
                return PdfTextBox(0f, 0f, page.width, height, clipped, PdfBoxAnchor.PAGE,
                    padding = padding, fill = fill).withDrawingOrder(order)
            }

            if (marginFrame) {
                val positionH = one(anchor, wp, "positionH")
                val positionV = one(anchor, wp, "positionV")
                val alignment = positionH.elements().singleOrNull()
                val clearance = (anchor.attribute("", "distR")?.let(::numeric) ?: 0f) / 12_700f
                val fill = WordFramePaint.fill(props, themeColors) { origin, message -> source.current = origin; reject(message) }
                source.current = square
                // Nothing is painted and the exclusion cannot reach the footer text column.
                check(rotation == 0f && relativeSizes.isEmpty() && border == null && fill == null &&
                    props.elements().any { it.name.namespaceURI == drawing && it.name.localPart == "noFill" } &&
                    positionH.attributes.size == 1 && alignment?.name == javax.xml.namespace.QName(wp, "align") &&
                    alignment.attributes.isEmpty() && alignment.elements().isEmpty() &&
                    alignment.children.filterIsInstance<XmlText>().joinToString("") { it.text } == "left" &&
                    positionV.attributes.size == 1 && positionV.attribute("", "relativeFrom") == "paragraph" &&
                    positionV.elements().size == 1 && offset(positionV) in 0f..72f && width > 0f && height > 0f &&
                    width + exterior.right + clearance <= page.margins.left + .001f && unprintedBand(paragraphs) &&
                    paragraphs.all { it.background == null && it.endDestinations.isEmpty() &&
                        it.runs.filterIsInstance<PdfTextRun>().all { run -> run.style.background == null } },
                    "A wrapped footer margin frame must be empty and outside the text column")
                return null
            }

            if (textAxisRotation != 0f) {
                source.current = bodyProps
                val ordinaryLabel = paragraphs.singleOrNull()?.let { label ->
                    label.borders == null && label.background == null && label.anchoredImages.isEmpty() &&
                        label.lines.isEmpty() && label.listLabel == null && label.endDestinations.isEmpty() &&
                        label.format.textDirection == null && label.runs.all { run -> run is PdfTextRun && run.navigation == null }
                } == true
                check(!inline && !fields && !plainBackdrop && !outlinedRectangle && rotation == 0f && rounding == null &&
                    autoFit == null && wrapped == null && relativeSizes.isEmpty() && border == null && ordinaryLabel &&
                    listOf("lIns", "rIns", "tIns", "bIns").all { bodyProps.attribute("", it) == "0" } &&
                    bodyProps.attribute("", "anchor") in setOf(null, "t") &&
                    one(anchor, wp, "positionH").attribute("", "relativeFrom") == "page" &&
                    one(anchor, wp, "positionV").attribute("", "relativeFrom") == "paragraph",
                    "Vertical text requires a transparent fixed body frame with ordinary text and zero insets")
            }

            val cornerRadius = (rounding ?: 0f) * minOf(width, height)
            // The preset text rectangle follows the diagonal tangent inside each corner.
            val cornerInset = cornerRadius * 0.29289f
            val outlineInset = textOutline?.inset ?: hiddenCompoundInset ?: if (rounding != null) (border?.width ?: 0f) / 2f else 0f

            fun frame(left: Float, top: Float, placement: PdfBoxAnchor,
                wrap: PdfBoxWrap = PdfBoxWrap.NONE): PdfTextBox {
                source.current = node
                val padding = if (outlinedRectangle) PdfMargins(0f, 0f, 0f, 0f)
                    else PdfMargins(textInset("tIns", 3.6f) + outlineInset + cornerInset,
                        textInset("rIns", 7.2f) + outlineInset + cornerInset,
                        textInset("bIns", 3.6f) + outlineInset + cornerInset,
                        textInset("lIns", 7.2f) + outlineInset + cornerInset)
                val vertical = when (bodyProps.attribute("", "anchor")) {
                    null, "t" -> PdfVerticalAlignment.TOP
                    "ctr" -> PdfVerticalAlignment.CENTER
                    "b" -> PdfVerticalAlignment.BOTTOM
                    else -> reject("Unsupported vertical alignment")
                }
                check(!forceLegacyTextBoxTop || vertical == PdfVerticalAlignment.TOP,
                    "Ignoring vertical alignment is qualified only for ordinary VML text frames")
                val fill = WordFramePaint.fill(props, themeColors) { origin, message -> source.current = origin; reject(message) }
                if (textAxisRotation != 0f) {
                    source.current = bodyProps
                    check(fill == null, "Vertical text requires a transparent frame")
                    // Keep the frame's physical center while measuring along its rotated text axis.
                    return PdfTextBox(left + (width - height) / 2, top + (height - width) / 2,
                        height, width, paragraphs, placement, textAxisRotation, padding)
                }
                if (wedgeCallout) {
                    source.current = geometry
                    check(fill != null && leadingTable == null && wrap == PdfBoxWrap.NONE,
                        "Rectangular callouts need a solid fill, without body wrapping or an embedded table")
                    val outline = WordWedgeCallout.read(geometry, width, height, border?.width ?: 0f) { origin, message ->
                        source.current = origin
                        reject(message)
                    }
                    val outside = outline.extensions
                    val textPadding = PdfMargins(padding.top + outside.top, padding.right + outside.right,
                        padding.bottom + outside.bottom, padding.left + outside.left)
                    return PdfTextBox(left - outside.left, top - outside.top, outline.width, outline.height,
                        paragraphs, placement, padding = textPadding, fill = fill, border = border, verticalAlignment = vertical)
                        .withBackgroundPath(outline.path)
                }
                // Word may save an undersized editing rectangle. Height-only autofit measures the printed frame.
                val boxHeight = if (autoFit == PdfTextBoxAutoFit.HEIGHT) maxOf(height, padding.top + padding.bottom + 1f) else height
                return PdfTextBox(left, top, width, boxHeight, paragraphs, placement, rotation, padding, fill, border, vertical, wrap)
                    .withCornerRadius(cornerRadius).withLeadingTable(leadingTable)
            }

            if (inlineHost != null) {
                source.current = anchor
                check(!fields && rotation == 0f && autoFit in setOf(null, PdfTextBoxAutoFit.HEIGHT) &&
                    bodyProps.attribute("", "vertOverflow") == null,
                    "Inline text frames require fixed unrotated body geometry")
                val inlineFrame = frame(0f, 0f, PdfBoxAnchor.PARAGRAPH)
                val host = if (inlineHost.borders == PdfParagraphBorders()) inlineHost.copy(borders = null) else inlineHost
                val frameHost = host.withInlineFrameMarginOverflow(true)
                if (autoFit == PdfTextBoxAutoFit.HEIGHT) {
                    check(inlineFrame.border == null && inlineFrame.verticalAlignment == PdfVerticalAlignment.TOP,
                        "Inline autofit requires a borderless top-aligned frame")
                    return inlineFrame.withAutoFit(autoFit).withInlineParagraph(frameHost, exterior)
                }
                return inlineFrame.withVisibleTextOverflow(inlineFrame.verticalAlignment == PdfVerticalAlignment.TOP &&
                    bodyProps.attribute("", "anchorCtr") in setOf(null, "0", "false")).withInlineParagraph(frameHost, exterior)
            }

            val (savedLeft, horizontalPageAlignment) = horizontal(width)
            fun clearance(name: String): Float = (anchor.attribute("", name)?.let(::numeric) ?: 0f) / 12_700f
            val rightAlignedFullWidth = square != null && autoFit == PdfTextBoxAutoFit.HEIGHT &&
                isolatedBodyFrame && hasMarginAlignment("H", "right") &&
                savedLeft - clearance("distL") <= page.margins.left + .01f
            val left = savedLeft - if (rightAlignedFullWidth) exterior.right else 0f
            if (shapedWrap?.extendsBeyondFrame == true) {
                source.current = contour
                check(autoFit == null, "A saved contour extending beyond its frame requires fixed dimensions")
            }
            val wrapPadding = wrapped?.let {
                val rightExtension = width * (shapedWrap?.extraRight ?: 0f)
                val bottomExtension = height * (shapedWrap?.extraBottom ?: 0f)
                PdfMargins(clearance("distT"), clearance("distR") + exterior.right + rightExtension,
                    clearance("distB") + exterior.bottom + bottomExtension, clearance("distL") + exterior.left)
            }
            val wrapLeft = left + width * (wrapInsets?.left ?: 0f) - (wrapPadding?.left ?: 0f)
            val wrapRight = left + width * (1f - (wrapInsets?.right ?: 0f)) + (wrapPadding?.right ?: 0f)
            val remainingRight = page.width - page.margins.right - wrapRight
            val rightWrap = wrapped != null && topAndBottom == null && bodyOwner != null && wrapLeft > page.margins.left + .01f &&
                remainingRight <= 18.001f
            val leftWrap = (square != null || shapedWrap != null && (order?.layer == PdfDrawingLayer.FOREGROUND || fixedBodyContour)) &&
                bodyOwner != null && wrapLeft <= page.margins.left + .01f &&
                wrapRight > page.margins.left + .01f && remainingRight > .01f
            val sideWrap = leftWrap || rightWrap
            if (relativeSideWidth) {
                source.current = anchor
                check(sideWrap, "A relative-width side frame must reach a text-area margin")
            }
            if (autoFit == PdfTextBoxAutoFit.WIDTH_AND_HEIGHT && horizontalPageAlignment == null) {
                val coordinate = one(anchor, wp, "positionH").elements().single()
                source.current = coordinate
                check(coordinate.name.localPart == "posOffset" ||
                    coordinate.children.filterIsInstance<XmlText>().joinToString("") { it.text } == "left",
                    "Unwrapped autofit requires a fixed horizontal position")
            }
            val vertical = one(anchor, wp, "positionV")
            source.current = vertical
            val reference = vertical.attribute("", "relativeFrom")
            if (cellRelativeFrame) {
                val cellReference = if (floatingCellFrame) "page" else "paragraph"
                check(reference == cellReference && vertical.attributes.size == 1 && vertical.elements().size == 1 &&
                    rotation == 0f && textAxisRotation == 0f && autoFit == null && leadingTable == null,
                    "Cell text frames require fixed horizontal text and an explicit paragraph offset")
                return frame(left, offset(vertical), PdfBoxAnchor.PARAGRAPH).withDrawingOrder(order)
                    .withVisibleTextOverflow(bodyProps.attribute("", "anchorCtr") in setOf(null, "0", "false"))
            }
            val fixedPageSideWrap = sideWrap && autoFit == null &&
                (reference == "page" && firstBodyParagraph && (square != null || fixedBodyContour) ||
                    reference == "margin" && fixedBodyContour)
            if (marginAligned) {
                val earlier = requireNotNull(leadingMarginFrames)
                val padding = wrapPadding ?: reject("Margin-aligned frame requires square wrapping")
                check(square != null && rotation == 0f && autoFit == null && relativeSizes.isEmpty() &&
                    wrapLeft <= page.margins.left + .01f && wrapRight >= page.width - page.margins.right - .01f &&
                    exterior.top == 0f && maxOf(exterior.left, exterior.right, exterior.bottom) <= 3f,
                    "Margin-aligned frames require a leading fixed full-width square-wrap group")
                val marginTop = page.margins.top
                val priorBottom = earlier.filter { (_, exclusive) -> leavesOtherObjects || exclusive }
                    .maxOfOrNull { (box, _) -> box.top + box.height }
                val top = maxOf(marginTop, priorBottom ?: marginTop)
                val placed = frame(left, top, PdfBoxAnchor.PAGE, PdfBoxWrap.TOP_BOTTOM).withDrawingOrder(order)
                    .withWrapPadding(padding.copy(left = 0f, right = 0f, top = minOf(padding.top, top - marginTop)))
                earlier += placed to leavesOtherObjects
                return null
            }
            val owner = bodyOwner?.takeIf { !trailingSquare && (reference == "paragraph" || fixedPageSideWrap) && !fields &&
                (wrapped == null || sideWrap) && rotation == 0f &&
                autoFit != PdfTextBoxAutoFit.WIDTH_AND_HEIGHT && (relativeSizes.isEmpty() || relativeSideWidth || savedAutofitHeight) }
            val fixedLaterHeader = laterHeaderFrame && wrapped == null && rotation == 0f &&
                autoFit == null && relativeSizes.isEmpty()
            check(vertical.attributes.size == 1 && vertical.elements().size == 1 &&
                (reference == "page" || fixedPageSideWrap || reference == "paragraph" && (firstBodyParagraph || coverOverlay || coverArtworkOnly || trailingSquare || wrapped != null || owner != null ||
                    fixedLaterHeader || firstHeaderFrame && rotation == 0f && autoFit == null && relativeSizes.isEmpty())),
                "Paragraph-relative frames require an ordinary body paragraph or a qualified fixed header frame")
            val verticalCoordinate = vertical.elements().single()
            val verticalPageAlignment = if (reference == "page" && verticalCoordinate.name.namespaceURI == wp &&
                verticalCoordinate.name.localPart == "align" && verticalCoordinate.attributes.isEmpty() && verticalCoordinate.elements().isEmpty()) {
                when (verticalCoordinate.children.filterIsInstance<XmlText>().joinToString("") { it.text }) {
                    "top" -> PdfVerticalAlignment.TOP
                    "center" -> PdfVerticalAlignment.CENTER
                    "bottom" -> PdfVerticalAlignment.BOTTOM
                    else -> reject("Unsupported vertical frame alignment")
                }
            } else null
            if (leavesOtherObjects) {
                // A fixed isolated header has no other floating object that could relocate its frame.
                check((footer || isolatedHeaderFrame && wrapped == null && relativeSizes.isEmpty() || relativeHeaderFrame) &&
                    (autoFit == null || relativeHeaderFrame && autoFit == PdfTextBoxAutoFit.HEIGHT) &&
                    rotation == 0f && reference == "page" &&
                    verticalCoordinate.name.localPart == "posOffset" &&
                    (relativeHeaderFrame || one(anchor, wp, "positionH").elements().single().name.localPart == "posOffset"),
                    "A no-overlap page-band frame requires qualified fixed physical coordinates")
            }
            val savedTop = if (verticalPageAlignment == null) offset(vertical) else 0f
            if (trailingSquare) {
                val distance = clearance("distT")
                check(savedTop >= distance && rotation == 0f && textAxisRotation == 0f && autoFit == null &&
                    relativeSizes.isEmpty() && exterior == PdfMargins(0f, 0f, 0f, 0f),
                    "A trailing frame must be fixed below its empty anchor")
            }
            val top = if (marginContour) {
                check(savedTop >= 0f, "Margin-relative text frames require a nonnegative offset")
                page.margins.top + savedTop
            } else savedTop
            val placement = if (reference == "paragraph") PdfBoxAnchor.PARAGRAPH else PdfBoxAnchor.PAGE
            val pageAlignment = if (horizontalPageAlignment != null || verticalPageAlignment != null) {
                check(reference == "page" && rotation == 0f, "Physical page alignment requires an unrotated page frame")
                PdfTextBoxPageAlignment(horizontalPageAlignment, verticalPageAlignment)
            } else null
            fun positioned(wrap: PdfBoxWrap = PdfBoxWrap.NONE): PdfTextBox =
                frame(left, top, placement, wrap).withDrawingOrder(
                    if (fixedBodyContour && leftWrap) order?.copy(layer = PdfDrawingLayer.FOREGROUND) else order,
                ).withAutoFit(autoFit).withPageAlignment(pageAlignment)
            if (squareHeaderFrame) {
                source.current = requireNotNull(square)
                val padding = requireNotNull(wrapPadding)
                check(relativeHeaderFrame && horizontalPageAlignment == null && placement == PdfBoxAnchor.PAGE &&
                    top >= padding.top && top + height + padding.bottom <= page.margins.top + .001f &&
                    exterior.top == 0f && maxOf(exterior.left, exterior.right, exterior.bottom) <= 1f,
                    "A full-width square-wrapped header frame must remain within the top margin")
                return positioned(PdfBoxWrap.BOTH).withWrapPadding(padding)
            }
            if (wrapped != null) {
                source.current = wrapped
                val padding = requireNotNull(wrapPadding)
                // This exclusion starts after the host's anchor, before its paragraph spacing is applied.
                val forwardOwnerWrap = bodySpaceBefore == 0f || bodyOwner != null && top >= padding.top
                val fullWidth = isolatedBodyFrame && forwardOwnerWrap && (topAndBottom != null ||
                    square != null && wrapLeft <= page.margins.left + .01f && wrapRight >= page.width - page.margins.right - .01f)
                val fitsHeight = autoFit == null || autoFit == PdfTextBoxAutoFit.HEIGHT &&
                    (sideWrap || fullWidth && square != null && reference == "paragraph")
                check(rotation == 0f && fitsHeight && (reference == "paragraph" || fixedPageSideWrap) &&
                    (relativeSizes.isEmpty() || relativeSideWidth || savedAutofitHeight) &&
                    pageAlignment == null && exterior.top == 0f &&
                    maxOf(exterior.left, exterior.right, exterior.bottom) <= 3f && (fullWidth || sideWrap),
                    if (square != null) "Square-wrapped text frames must reach a text-area margin"
                        else "Wrapped text frame contour must reach a text-area margin")
                if (sideWrap) {
                    val flowPadding = if (rightWrap && square != null && remainingRight > 0f) padding.copy(right = padding.right + remainingRight)
                        else padding
                    return positioned(PdfBoxWrap.BOTH).withWrapPadding(flowPadding)
                        .withWrapInsets(wrapInsets).withAnchorParagraph(requireNotNull(owner))
                }
                val frame = positioned(PdfBoxWrap.TOP_BOTTOM)
                return frame.withWrapPadding(padding.copy(left = 0f, right = 0f))
                    .withVisibleTextOverflow(autoFit == null && frame.verticalAlignment == PdfVerticalAlignment.TOP)
                    .withAnchorParagraph(bodyOwner.takeIf { bodySpaceBefore > 0f })
            }
            val frame = positioned()
            if (plainBackdrop) {
                source.current = node
                check(frame.fill != null && border == null && relativeSizes.isEmpty() &&
                    rotation == 0f && placement == PdfBoxAnchor.PARAGRAPH && horizontalPageAlignment == null &&
                    left in -72f..0f && left + width in (page.width - .001f)..(page.width + 72f) && top < 0f,
                    "Header backdrop requires a fixed solid rectangle spanning the page")
            }
            val pictureClearance = if (!fields && reference == "page" && autoFit == null && frame.rotation == 0f &&
                pageAlignment == null && exterior.left == 0f && exterior.top == 0f && exterior.right in .001f..1f &&
                frame.paragraphs.first().runs.singleOrNull() is PdfImageRun) exterior.right else 0f
            return frame.withPictureRightOverflow(pictureClearance)
                .withVisibleTextOverflow((!fields || isolatedFooterFrames && placement == PdfBoxAnchor.PAGE) &&
                    autoFit == null && frame.rotation == 0f && bodyProps.attribute("", "anchorCtr") in setOf(null, "0", "false"))
                .withAnchorParagraph(owner)
        }

        readCellTextFrame = { frame, relations, floating ->
            requireNotNull(readDrawingBox(frame, relations, cellRelativeFrame = true, floatingCellFrame = floating))
        }

        fun withoutLegacyFrame(paragraph: XmlElement, properties: XmlElement, frame: XmlElement): XmlElement {
            val projected = XmlElement(paragraph.name, paragraph.attributes, paragraph.namespaces)
            val projectedProperties = XmlElement(properties.name, properties.attributes, properties.namespaces)
            projectedProperties.children += properties.children.filterNot { it === frame }
            projected.children += paragraph.children.map { if (it === properties) projectedProperties else it }
            return projected
        }

        fun footerPageFrameAlignment(frame: XmlElement): PdfTabAlignment? {
            val placement = mapOf("wrap" to "around", "vAnchor" to "text", "hAnchor" to "margin", "y" to "1")
            if (frame.attributes.size != placement.size + 1 || frame.attributes.keys.any { it.namespaceURI != word } ||
                placement.any { (key, value) -> frame.value(key) != value } ||
                frame.children.any { it !is XmlText || it.text.isNotBlank() }) return null
            return when (frame.value("xAlign")) {
                "center" -> PdfTabAlignment.CENTER
                "right" -> PdfTabAlignment.RIGHT
                else -> null
            }
        }

        fun footerPageNumberFrames(root: XmlElement, partRelations: Map<String, String>, page: PdfPage): PdfParagraph? {
            val paragraphs = root.elements()
            if (paragraphs.size !in 2..3 || paragraphs.any { it.name.namespaceURI != word || it.name.localPart != "p" }) return null
            val tail = paragraphs.last()
            if (tail.one("pPr")?.one("framePr") != null || tail.elements().any { it.name.namespaceURI != word || it.name.localPart != "pPr" }) return null
            val projected = linkedMapOf<PdfTabAlignment, XmlElement>()
            for (paragraph in paragraphs.dropLast(1)) {
                val properties = paragraph.one("pPr") ?: return null
                val frame = properties.one("framePr") ?: return null
                val alignment = footerPageFrameAlignment(frame) ?: return null
                val field = paragraph.elements().filterNot { it === properties }.singleOrNull() ?: return null
                if (field.name.namespaceURI != word || field.name.localPart != "fldSimple" || alignment in projected) return null
                val marker = withoutLegacyFrame(paragraph, properties, frame)
                provenance[marker] = provenance[paragraph] ?: activePart
                source.alias(marker, paragraph)
                neighbors[marker] = neighbors[paragraph] ?: (null to null)
                projected[alignment] = marker
            }
            val anchor = readParagraph(tail, partRelations, fields = true)
            val format = anchor.format
            val width = page.width - page.margins.left - page.margins.right
            source.current = tail
            check(unprintedBand(listOf(anchor)) && anchor.background == null && anchor.endDestinations.isEmpty() &&
                anchor.runs.none { (it as? PdfTextRun)?.style?.background != null } &&
                anchor.pageOffset == null && format.textDirection == null && !format.pageBreakBefore &&
                format.leftIndent == 0f && format.firstLineIndent == 0f && width > 1f && format.rightIndent in 0f..<width,
                "Legacy footer page frames require an ordinary empty anchor and usable page margins")

            // The empty paragraph supplies the baseline. The frames use the page margins, independent of its right indent.
            // Word places a right-aligned frame one eighth point inside the right margin.
            val stops = mutableListOf<PdfTabStop>()
            val content = mutableListOf<PdfInline>()
            for (alignment in listOf(PdfTabAlignment.CENTER, PdfTabAlignment.RIGHT)) {
                val marker = projected[alignment] ?: continue
                val paragraph = readParagraph(marker, partRelations, fields = true)
                val number = paragraph.runs.singleOrNull() as? PdfPageNumber
                source.current = marker
                check(number != null && paragraph.background == null && paragraph.borders == null && paragraph.lines.isEmpty() &&
                    paragraph.anchoredImages.isEmpty() && paragraph.endDestinations.isEmpty() && paragraph.listLabel == null &&
                    paragraph.format.textDirection == null && !paragraph.format.pageBreakBefore &&
                    !number.style.underline && !number.style.strikethrough && number.style.background == null,
                    "Legacy footer frames only support an undecorated PAGE field")
                val pageNumber = requireNotNull(number)
                val position = if (alignment == PdfTabAlignment.CENTER) width / 2f else width - .125f
                stops += PdfTabStop(position, alignment)
                content += PdfTab(pageNumber.style)
                content += pageNumber
            }
            val tabs = PdfTabSettings(stops, format.tabs?.defaultInterval ?: 36f)
            return anchor.copy(runs = content, format = format.copy(alignment = PdfAlignment.LEFT, rightIndent = 0f, tabs = tabs))
        }

        fun omitEmptyLegacyBandFrame(paragraph: XmlElement, partRelations: Map<String, String>): Boolean {
            val properties = paragraph.one("pPr") ?: return false
            val frame = properties.one("framePr") ?: return false
            val geometry = mapOf("wrap" to "around", "vAnchor" to "text", "hAnchor" to "margin", "xAlign" to "center", "y" to "1")
            if (paragraph.elements() != listOf(properties) || frame.attributes.size != geometry.size ||
                geometry.any { (name, value) -> frame.value(name) != value } ||
                frame.elements().isNotEmpty() || frame.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
                paragraph.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) return false

            val marker = readParagraph(withoutLegacyFrame(paragraph, properties, frame), partRelations, fields = true)
            source.current = frame
            check(unprintedBand(listOf(marker)) && !marker.format.pageBreakBefore && marker.background == null &&
                marker.runs.all { (it as? PdfTextRun)?.style?.background == null },
                "Visible or paginating legacy frames are not qualified in page bands")
            return true
        }

        fun verifyEmptyTableFollower(paragraph: XmlElement, spacing: XmlElement, partRelations: Map<String, String>) {
            val properties = requireNotNull(paragraph.one("pPr"))
            val variant = XmlElement(paragraph.name, paragraph.attributes, paragraph.namespaces)
            val copiedProperties = XmlElement(properties.name, properties.attributes, properties.namespaces)
            val copiedSpacing = XmlElement(spacing.name, LinkedHashMap(spacing.attributes), spacing.namespaces)
            copiedSpacing.attributes.keys.removeAll { it.namespaceURI == word && it.localPart in setOf("line", "lineRule") }
            copiedSpacing.children += spacing.children
            copiedProperties.children += properties.children.map { if (it === spacing) copiedSpacing else it }
            variant.children += copiedProperties
            neighbors[variant] = neighbors[paragraph] ?: (null to null)
            val marker = readParagraph(variant, partRelations, measureMark = false)
            source.current = spacing
            check(unprintedBand(listOf(marker)) && marker.background == null && !marker.format.pageBreakBefore &&
                !marker.format.keepWithNext && marker.spaceBefore == 0f && marker.spaceAfter == 0f,
                "An empty zero-height paragraph must have no paint, leading space or pagination effect")
        }

        fun inlineBodyFrame(block: XmlElement, partRelations: Map<String, String>): List<PdfBlock>? {
            val frameNamespace = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
            val paragraphRuns = block.elements().filter { it.name == QName(word, "r") }
            val inlineDrawing = paragraphRuns.flatMap { run ->
                run.elements().filter { drawing -> drawing.name == QName(word, "drawing") &&
                    drawing.elements().singleOrNull { it.name == QName(wp, "inline") }?.descendants()
                        ?.any { it.name == QName(frameNamespace, "wsp") } == true &&
                    !vectorReader.isVector(drawing) && !WordInlineRectangle.matches(drawing) &&
                    !WordHeaderDrawingGroup.matchesBodyStroke(drawing)
                }.map { run to it }
            }.singleOrNull() ?: return null
            val (ownerRun, drawingNode) = inlineDrawing
            source.current = drawingNode
            val elements = block.elements().filter { it.name != QName(word, "pPr") }
            val ownerIndex = elements.indexOf(ownerRun)
            val leading = elements.take(ownerIndex)
            val trailing = elements.drop(ownerIndex + 1)
            fun runContent(run: XmlElement): List<XmlElement> =
                run.elements().filter { it.name != QName(word, "rPr") }

            val terminalPageBreak = trailing.singleOrNull()?.let { runContent(it).singleOrNull() }?.takeIf {
                leading.isEmpty() && block !in sectionEnds && it.name == QName(word, "br") && it.value("type") == "page"
            }
            check(elements.all { it.name == QName(word, "r") } &&
                runContent(ownerRun).singleOrNull() === drawingNode &&
                (leading.isEmpty() || leading.singleOrNull()?.let { runContent(it).singleOrNull()?.name } == QName(word, "br")) &&
                (terminalPageBreak != null || trailing.all { run -> runContent(run).all { it.name == QName(word, "t") } }),
                "Inline text frames require a dedicated body paragraph")
            val placeholder = XmlElement(block.name, block.attributes, block.namespaces)
            placeholder.children.addAll(block.children.filter { it !is XmlElement || it.name == QName(word, "pPr") })
            numbering.alias(block, placeholder)
            neighbors[placeholder] = neighbors[block] ?: (null to null)
            val host = readParagraph(placeholder, partRelations)
            if (leading.isEmpty() && trailing.isEmpty()) {
                return listOfNotNull(readDrawingBox(drawingNode, partRelations, inlineHost = host))
            }
            val controls = XmlElement(block.name, block.attributes, block.namespaces)
            controls.children.addAll(block.children.filterNot { it === ownerRun })
            neighbors[controls] = neighbors[block] ?: (null to null)
            val control = readParagraph(controls, partRelations)
            if (terminalPageBreak != null) {
                val marker = control.runs.singleOrNull() as? PdfPageBreak
                    ?: reject("An inline frame requires one terminal physical page break")
                val boundary = if (marker.followingParagraphMark == null) {
                    PdfParagraph(listOf(marker), spaceAfter = 0f,
                        format = PdfParagraphFormat(automaticLineSpacing = PdfAutomaticLineSpacing(1f / 240f)))
                } else control
                return listOfNotNull(readDrawingBox(drawingNode, partRelations, inlineHost = host), boundary)
            }
            val runs = control.runs
            source.current = drawingNode
            val start = runs.firstOrNull() as? PdfLineBreak
            val mark = (host.runs.singleOrNull() as? PdfTextRun)?.style
            check(mark != null && (leading.isEmpty() || start != null) && host.format.alignment == PdfAlignment.LEFT &&
                host.format.outlineLevel == null && host.format.textDirection == null && host.format.exactLineHeight == null &&
                !host.format.keepWithNext && host.background == null && host.borders == null &&
                host.listLabel == null && host.endDestinations.isEmpty() &&
                runs.drop(if (start == null) 0 else 1).all { run ->
                    run is PdfTextRun && run.text.all { it == ' ' } && run.navigation == null &&
                        !run.style.underline && !run.style.strikethrough && run.style.background == null &&
                        run.style.fontId == mark.fontId && run.style.size == mark.size &&
                        run.style.baselineShift == 0f && run.style.additionalLineLeading == mark.additionalLineLeading
                }, "Inline text frames require a dedicated body paragraph")
            val frameHost = if (start == null) host else host.copy(
                spaceBefore = 0f,
                format = host.format.copy(firstLineIndent = 0f, pageBreakBefore = false),
            )
            val frame = readDrawingBox(drawingNode, partRelations, inlineHost = frameHost)
            val blankLine = start?.let {
                host.copy(runs = listOf(PdfTextRun(" ", it.style)), spaceAfter = 0f,
                    format = host.format.copy(keepWithNext = true), semantics = null)
                    .withMinimumLineStyle(it.style).withParagraphMarkStyle(null)
            }
            return listOfNotNull(blankLine, frame)
        }

        fun hasHiddenEmptyMark(block: XmlElement, paragraph: PdfParagraph): Boolean {
            if (block in sectionEnds || paragraph.format.pageBreakBefore || paragraph.format.keepWithNext ||
                paragraph.format.textDirection != null || paragraph.background != null || paragraph.borders != null ||
                paragraph.lines.isNotEmpty() || paragraph.pageOffset != null) return false
            val properties = block.elements().singleOrNull()?.takeIf {
                it.name.namespaceURI == word && it.name.localPart == "pPr"
            } ?: return false
            return properties.one("rPr")?.one("vanish")?.let { it.value("val") in setOf(null, "1", "on", "true") } == true
        }

        fun omitHiddenEmptyMarks(blocks: List<PdfBlock>, hidden: Set<PdfParagraph>): List<PdfBlock> {
            if (hidden.isEmpty()) return blocks
            val pending = mutableListOf<PdfParagraph>()
            return buildList {
                for (block in blocks) {
                    if (block is PdfParagraph && block in hidden) {
                        pending += block
                        continue
                    }
                    if (pending.isEmpty()) {
                        add(block)
                        continue
                    }
                    val destinations = pending.mapNotNull { paragraph ->
                        val title = paragraph.listLabel?.value?.text?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        val level = paragraph.format.outlineLevel ?: return@mapNotNull null
                        val id = paragraph.semantics?.id ?: return@mapNotNull null
                        PdfDestination(id, title.take(256), level)
                    }
                    val host = block as? PdfParagraph
                    val first = host?.runs?.firstOrNull() as? PdfTextRun
                    val navigation = first?.navigation
                    if (destinations.isEmpty()) {
                        add(block)
                    } else if (host != null && host.format.textDirection == null && first != null && first.text.isNotBlank() &&
                        destinations.size + navigation?.destinations.orEmpty().size < 32) {
                        // Word omits these headings from print and contents but keeps their outline titles.
                        // The next layout line is a stable destination without a synthetic blank line.
                        val landing = PdfTextNavigation(navigation?.link, destinations + navigation?.destinations.orEmpty(), navigation?.logicalId)
                        add(host.copy(runs = listOf(first.copy(navigation = landing)) + host.runs.drop(1)))
                    } else if (host != null && host.format.textDirection == null && host.listLabel == null &&
                        host.contents == null && host.runs.all { it is PdfTextRun && it.text.isBlank() } &&
                        destinations.size + host.endDestinations.size <= 32) {
                        add(host.withEndDestinations(destinations + host.endDestinations))
                    } else {
                        addAll(pending)
                        add(block)
                    }
                    pending.clear()
                }
                addAll(pending.filter { it.format.outlineLevel != null && !it.listLabel?.value?.text.isNullOrBlank() })
            }
        }

        fun readFilledShapeGroup(drawing: XmlElement, partRelations: Map<String, String>, pageRelative: Boolean,
                                 paragraphWrap: String? = null): PdfTextBox {
            val group = WordFilledShapeGroup.read(drawing, themeColors, pageRelative, paragraphWrap) { origin, message ->
                source.current = origin
                throw source.failure(message, provenance[origin] ?: activePart)
            }
            val frame = group.text
            val left = group.left + if (pageRelative) 0f else page.margins.left
            val width = minOf(group.width, page.width - left)
            val leftPadding = frame.left + frame.padding.left
            val topPadding = frame.top + frame.padding.top
            val rightPadding = maxOf(0f, width - (frame.left + frame.width - frame.padding.right))
            val bottomPadding = maxOf(0f, group.height - (frame.top + frame.height - frame.padding.bottom))
            val rightTolerance = if (pageRelative) .001f else 24f
            check(left >= 0f && group.top >= 0f && width >= 1f && group.width - width <= rightTolerance,
                "Grouped artwork exceeds the horizontal physical page")
            check((!pageRelative || group.top + group.height <= page.height + .001f) &&
                leftPadding + rightPadding < width && topPadding + bottomPadding < group.height,
                "Grouped artwork exceeds the qualified page and text frame bounds")
            val paragraphs = frame.content.elements().dropLastWhile { it.elements().isEmpty() }
            check(paragraphs.isNotEmpty(), "Grouped artwork requires printed text")
            val text = paragraphs.map { textParagraph ->
                val line = readParagraph(textParagraph, partRelations, fields = !pageRelative, allowPageBreak = false)
                val ordinaryAlignment = line.format.alignment == PdfAlignment.LEFT ||
                    group.frameOutline != null && line.format.alignment == PdfAlignment.JUSTIFY
                check(ordinaryAlignment && line.format.textDirection == null &&
                    line.runs.all { run -> run is PdfTextRun && run.navigation == null } &&
                    line.background == null && line.borders == null && line.lines.isEmpty() &&
                    line.listLabel == null && line.endDestinations.isEmpty(),
                    "Grouped artwork requires ordinary left-aligned text")
                line.withExplicitLineBreaksOnly(!pageRelative && width < group.width)
            }
            val anchor = if (pageRelative && paragraphWrap == null) PdfBoxAnchor.PAGE else PdfBoxAnchor.PARAGRAPH
            val wrap = if (paragraphWrap == "wrapTopAndBottom") PdfBoxWrap.TOP_BOTTOM else PdfBoxWrap.NONE
            return PdfTextBox(left, group.top, width, group.height, text, anchor,
                padding = PdfMargins(topPadding, rightPadding, bottomPadding, leftPadding), fill = group.fill, wrap = wrap)
                .withBackgroundPath(group.path).withFrameOutline(group.frameOutline)
                .withDrawingOrder(group.order).withVisibleTextOverflow(true)
        }

        fun readBlocks(root: XmlElement, partRelations: Map<String, String>, fields: Boolean, headerOffset: Float? = null,
                       reserveHeaderBody: (WordPageBandPictureGroup.Group) -> Unit = {}): List<PdfBlock> {
            val headerTail = headerOffset?.let {
                root.elements().drop(1).takeIf { tail ->
                    tail.size <= 3 && tail.all { paragraph ->
                        paragraph.name == QName(word, "p") && paragraph.elements().all { it.name == QName(word, "pPr") } &&
                            paragraph.children.filterIsInstance<XmlText>().all { it.text.isBlank() }
                    }
                }
            }

            // Only explicit exact empty-line heights are known independently of the resolved fonts and page fields.
            val occupiedHeaderFloor = if (headerTail != null && verticalPageMargin(margins, "top") >= 0f) {
                headerOffset + headerTail.sumOf { trailing ->
                    val properties = trailing.one("pPr")
                    val spacing = properties?.one("spacing")
                    if (properties?.elements() == listOf(spacing) && spacing?.value("lineRule") == "exact")
                        spacing.value("line")?.toIntOrNull()?.takeIf { it in 1..2400 }?.div(20.0) ?: 0.0
                    else 0.0
                }.toFloat()
            } else 0f
            fun unprintedTail(block: PdfBlock, syntheticMark: Boolean = false): Boolean = block is PdfParagraph && block.background == null &&
                block.endDestinations.isEmpty() && block.borders == null && block.lines.isEmpty() &&
                block.anchoredImages.isEmpty() && block.contents == null && block.listLabel == null &&
                block.format.outlineLevel == null && block.runs.all { run ->
                    run is PdfTextRun && run.text == " " && run.navigation == null && run.semantics == null &&
                        run.style.background == null && run.style.runBorder == null &&
                        (syntheticMark || block.underlineTrailingSpaces != null || !run.style.underline && !run.style.strikethrough)
                }

            val emptyFollowers = if (fields) emptyMap() else WordZeroHeightParagraphs.tableFollowers(root)
            val hiddenMarks = mutableSetOf<PdfParagraph>()
            val leadingMarginFrames = mutableListOf<Pair<PdfTextBox, Boolean>>()
            var marginGroupOpen = !fields
            var trailingPictureHost: Pair<XmlElement, PdfParagraph>? = null
            var previousFlowBlock: XmlElement? = null
            val ordinary = root.elements().filter { it.name.localPart != "sectPr" }.flatMapIndexed { index, block ->
                val followsNonWrappingTable = !fields && previousFlowBlock in nonWrappingBodyTables
                val blankFollower = block.name == QName(word, "p") && block.elements().all { child ->
                    child.name == QName(word, "pPr") && child.one("sectPr") == null && child.one("framePr") == null
                }
                if (!fields && !blankFollower) previousFlowBlock = block
                when (block.name.localPart) {
                    "p" -> {
                        if (fields && omitEmptyLegacyBandFrame(block, partRelations)) return@flatMapIndexed emptyList()
                        emptyFollowers[block]?.let { spacing ->
                            verifyEmptyTableFollower(block, spacing, partRelations)
                            return@flatMapIndexed emptyList()
                        }
                        if (!fields) inlineBodyFrame(block, partRelations)?.let { frame ->
                            marginGroupOpen = false
                            return@flatMapIndexed frame
                        }
                        val frames = block.elements().filter { it.name.localPart == "r" }.flatMap { run ->
                            run.elements().filter { node ->
                                val headerArtwork = fields && root.name == QName(word, "hdr") &&
                                    (WordInlineVmlPolygons.matchesHeader(node) || WordPageBandPictureGroup.matchesHeader(node))
                                val inlineBodyGroup = !fields && WordInlineVmlPolygons.matchesMixedArtwork(node)
                                node.name.namespaceURI == word && (headerArtwork || !inlineBodyGroup && !lineReader.isLine(node) &&
                                    (node.name.localPart == "pict" || node.name.localPart == "drawing" && node.elements().any {
                                        it.name.namespaceURI == wp && it.name.localPart == "anchor"
                                    }))
                            }
                        }
                        source.current = block
                        val plain = XmlElement(block.name, block.attributes, block.namespaces)
                        plain.children += block.children.mapNotNull { child ->
                            if (child is XmlElement && child.name.localPart == "pPr" && block in sectionEnds) {
                                XmlElement(child.name, child.attributes, child.namespaces).also { copy -> copy.children += child.children.filterNot { it is XmlElement && it.name.namespaceURI == word && it.name.localPart == "sectPr" } }
                            } else if (child is XmlElement && child.name.localPart == "r" && child.elements().any { it in frames }) {
                                check(child.elements().all { it in frames || it.name.localPart == "rPr" }, "Mixed frame/text runs are unsupported"); null
                            } else child
                        }
                        provenance[plain] = provenance[block] ?: activePart
                        source.alias(plain, block)
                        numbering.alias(block, plain)
                        neighbors[plain] = neighbors[block] ?: (null to null)
                        val (marks, drawings) = frames.partition { node ->
                            fields && root.name.localPart == "hdr" && node.name.namespaceURI == word && node.name.localPart == "pict" &&
                                watermarks.matches(node)
                        }
                        if (marks.size > 1 || marks.isNotEmpty() && drawings.isNotEmpty()) {
                            source.current = marks.last()
                            reject("A WordArt watermark requires a separate header anchor")
                        }
                        val vmlHeaderGroup = drawings.firstOrNull()?.takeIf {
                            fields && root.name == QName(word, "hdr") && root.elements().size == 1 &&
                                WordInlineVmlPolygons.matchesHeader(it)
                        }
                        val headerPictureGroup = drawings.singleOrNull()?.takeIf {
                            fields && index == 0 && headerTail != null && WordPageBandPictureGroup.matchesHeader(it)
                        }
                        val bandPictureGroup = headerPictureGroup ?: drawings.singleOrNull()?.takeIf {
                            fields && root.name == QName(word, "ftr") && WordPageBandPictureGroup.matches(it)
                        }
                        val vmlBodyArtwork = drawings.singleOrNull()?.takeIf { !fields && WordInlineVmlPolygons.matchesBodyArtwork(it) }
                        val (images, boxes) = drawings.filterNot {
                            it === vmlHeaderGroup || it === bandPictureGroup || it === vmlBodyArtwork
                        }.partition { node ->
                            node.elements().singleOrNull()?.elements()?.singleOrNull { it.name.namespaceURI == drawing && it.name.localPart == "graphic" }
                                ?.elements()?.singleOrNull { it.name.namespaceURI == drawing && it.name.localPart == "graphicData" }?.attribute("", "uri") == picture
                        }
                        val isolatedUnwrappedFrame = frames.size == 1 && boxes.singleOrNull()?.let { frame ->
                            val anchor = frame.elements().singleOrNull()?.takeIf { it.name == QName(wp, "anchor") }
                                ?: return@let false
                            val graphic = anchor.elements().singleOrNull { it.name == QName(drawing, "graphic") }
                            val data = graphic?.elements()?.singleOrNull { it.name == QName(drawing, "graphicData") }
                            anchor.attribute("", "behindDoc") in setOf("0", "false") &&
                                anchor.elements().count { it.name.namespaceURI == wp && it.name.localPart.startsWith("wrap") } == 1 &&
                                anchor.elements().any { it.name == QName(wp, "wrapNone") } &&
                                data?.attribute("", "uri") == "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
                        } == true
                        val paragraph = readParagraph(plain, partRelations, fields, allowPictureWithTerminalBreak = fields && frames.isEmpty(),
                            lineGrid = sectionGrid.takeUnless { fields },
                            allowEastAsianText = !fields && (frames.isEmpty() || isolatedUnwrappedFrame),
                            allowJapaneseHeaderText = fields && root.name == QName(word, "hdr") && frames.isEmpty(),
                            topLevelBody = !fields, blankSectionMark = block in blankColumnSectionMarks,
                            followsNonWrappingTable = followsNonWrappingTable && frames.isEmpty())
                        val bodyCover = drawings.singleOrNull()?.takeIf {
                            !fields && index == 0 && sequenceIndex > 0 && !sectionHasBodyColumns && WordPageBandPictureGroup.matchesBodyCover(it)
                        }
                        if (bodyCover != null) {
                            source.current = bodyCover
                            check(plain.elements().all { it.name == QName(word, "pPr") } && paragraph.lines.isEmpty() &&
                                paragraph.endDestinations.isEmpty() && root.elements().drop(1).all { remaining ->
                                    remaining.name == QName(word, "sectPr") || remaining.name == QName(word, "p") &&
                                        remaining.elements().all { it.name == QName(word, "pPr") }
                                }, "A page cover requires a separate section with no following body text")
                            val group = WordPageBandPictureGroup.read(bodyCover, source::alias, theme = themeColors, coverPage = page) { node, message ->
                                source.current = node
                                reject(message)
                            }
                            val cover = requireNotNull(group.cover)
                            val mark = paragraph.runs.filterIsInstance<PdfTextRun>().firstOrNull()?.style ?: paragraph.paragraphMarkStyle
                                ?: reject("Missing cover paragraph font")
                            val drawingParagraph = PdfParagraph(listOf(PdfTextRun(" ", PdfTextStyle(mark.fontId, 1f))),
                                format = PdfParagraphFormat(exactLineHeight = 1.5f))
                            val panel = PdfTextBox(group.left, group.top, cover.width, cover.height, listOf(drawingParagraph), PdfBoxAnchor.PAGE,
                                padding = PdfMargins(0f, 0f, 0f, 0f), fill = cover.fill)
                                .withDrawingOrder(group.order.copy(groupMemberOrder = 0))
                            val captions = group.frames.map { (frame, memberIndex) ->
                                val contents = frame.content.elements().map { child ->
                                    readParagraph(child, partRelations, allowPageBreak = false)
                                }
                                PdfTextBox(frame.left, frame.top, frame.width, frame.height, contents, PdfBoxAnchor.PAGE,
                                    padding = frame.padding, fill = frame.fill).withVisibleTextOverflow(frame.visibleTextOverflow)
                                    .withDrawingOrder(group.order.copy(groupMemberOrder = memberIndex))
                            }
                            val logos = group.pictures.map { logo ->
                                val resolved = image(logo.inline, partRelations, parts, themeColors,
                                    renderedSize = logo.width to logo.height)
                                PdfAnchoredImage(resolved.image, group.left + logo.left, group.top + logo.top,
                                    PdfBoxAnchor.PAGE, PdfImageWrap.NONE)
                                    .withDrawingOrder(group.order.copy(groupMemberOrder = logo.memberIndex))
                            }
                            return@flatMapIndexed listOf(panel) + captions + paragraph.copy(anchoredImages = logos)
                        }
                        if (bandPictureGroup != null) {
                            source.current = bandPictureGroup
                            check(index == 0 && plain.elements().all { it.name == QName(word, "pPr") } &&
                                paragraph.lines.isEmpty() && paragraph.endDestinations.isEmpty(),
                                "Grouped page-band pictures require an empty leading anchor paragraph")
                            val headerPage = page.takeIf { headerPictureGroup != null }
                            val group = WordPageBandPictureGroup.read(bandPictureGroup, source::alias, headerPage, themeColors,
                                occupiedHeaderFloor) { node, message ->
                                source.current = node
                                reject(message)
                            }
                            reserveHeaderBody(group)
                            val anchored = group.pictures.map { picture ->
                                context.checkActive()
                                val left = (if (headerPage == null) page.margins.left else 0f) + group.left + picture.left
                                source.current = bandPictureGroup
                                check(left >= 0f && left + picture.width <= page.width,
                                    "Grouped page-band picture exceeds the page width")
                                val resolved = image(picture.inline, partRelations, parts, themeColors,
                                    renderedSize = picture.width to picture.height)
                                val anchor = if (headerPage == null) PdfBoxAnchor.PARAGRAPH else PdfBoxAnchor.PAGE
                                val paintOrder = if (headerPage == null) group.order.copy(tieBreak = picture.memberIndex.toLong())
                                    else group.order.copy(groupMemberOrder = picture.memberIndex)
                                PdfAnchoredImage(resolved.image, left, group.top + picture.top, anchor, PdfImageWrap.NONE)
                                    .withDrawingOrder(paintOrder)
                            }
                            val textFrames = group.frames.map { (frame, memberIndex) ->
                                val contents = frame.content.elements().map { child ->
                                    readParagraph(child, partRelations, fields = true, allowPageBreak = false)
                                }
                                PdfTextBox(frame.left, frame.top, frame.width, frame.height, contents, PdfBoxAnchor.PAGE,
                                    padding = frame.padding, fill = frame.fill).withVisibleTextOverflow(frame.visibleTextOverflow)
                                    .withDrawingOrder(group.order.copy(groupMemberOrder = memberIndex))
                            }
                            return@flatMapIndexed textFrames + paragraph.copy(anchoredImages = anchored, lines = group.rules)
                        }
                        val initialBody = index == 0 && !fields && paragraph.runs.none { it is PdfPageBreak }
                        val unpaintedTab = (paragraph.runs.singleOrNull() as? PdfTab)?.takeIf {
                            it.navigation == null && !it.style.underline && !it.style.strikethrough &&
                                it.style.background == null && paragraph.listLabel == null && paragraph.contents == null &&
                                paragraph.format.outlineLevel == null &&
                                paragraph.format.tabs?.stops?.all { stop -> stop.leader == PdfTabLeader.NONE } != false
                        }
                        val cleanArtworkHost = paragraph.background == null && paragraph.endDestinations.isEmpty() &&
                            paragraph.lines.isEmpty() && !paragraph.format.pageBreakBefore &&
                            (paragraph.borders == null || paragraph.borders == PdfParagraphBorders())
                        val emptyArtHost = initialBody && cleanArtworkHost && unprintedBand(listOf(paragraph))
                        val tabCoverHost = initialBody && cleanArtworkHost && unpaintedTab != null && unpaintedTab.style.runBorder == null
                        fun anchorWithWrap(node: XmlElement, wrap: String): XmlElement? =
                            node.elements().singleOrNull()?.takeIf { anchor ->
                                anchor.name == QName(wp, "anchor") && anchor.elements().any { it.name == QName(wp, wrap) }
                            }
                        fun verticalReference(anchor: XmlElement): String? =
                            anchor.elements().singleOrNull { it.name == QName(wp, "positionV") }?.attribute("", "relativeFrom")
                        val firstMarginPicture = emptyArtHost && images.singleOrNull()?.let { image ->
                            anchorWithWrap(image, "wrapTight")?.let(::verticalReference) == "margin"
                        } == true
                        val firstBodyParagraph = initialBody && (images.isEmpty() || firstMarginPicture)
                        val squareBodyFrames = boxes.size in 1..2 && boxes.all { box ->
                            box.name.localPart == "drawing" && box.elements().singleOrNull()?.elements()?.any {
                                it.name == javax.xml.namespace.QName(wp, "wrapSquare")
                            } == true
                        }
                        val contourFrame = if (firstBodyParagraph && emptyArtHost && boxes.size in 1..3) {
                            val candidate = boxes.singleOrNull { node -> anchorWithWrap(node, "wrapTight")
                                ?.let(::verticalReference) in setOf("page", "margin") }
                            candidate?.takeIf { boxes.all { node -> node === candidate ||
                                anchorWithWrap(node, "wrapNone")?.let { anchor ->
                                    verticalReference(anchor) == "page" && anchor.attribute("", "behindDoc") in setOf("1", "true")
                                } == true } }
                        } else null
                        val pictureWithLabel = !fields && (index > 0 || sequenceIndex > 0) && images.size == 1 && boxes.size == 1 &&
                            boxes.none(WordBodyEllipse::matchesDrawing) && paragraph.lines.isEmpty() && paragraph.background == null && !paragraph.format.pageBreakBefore &&
                            drawings.all { node ->
                                anchorWithWrap(node, "wrapNone")?.let { anchor ->
                                    verticalReference(anchor) == "paragraph" &&
                                        anchor.attribute("", "behindDoc") in setOf("0", "false") &&
                                        anchor.attribute("", "allowOverlap") in setOf("1", "true")
                                } == true
                            }
                        val bodyArrows = if (!fields && !sectionHasBodyColumns && images.isEmpty() && boxes.size in 1..3)
                            boxes.filter(WordCellArrow::matchesBody) else emptyList()
                        val savedSideContour = boxes.filterNot { it in bodyArrows }.singleOrNull()?.let { box ->
                            listOf("wrapTight", "wrapThrough").any { kind ->
                                val anchor = anchorWithWrap(box, kind)
                                val wrap = anchor?.elements()?.singleOrNull { it.name == QName(wp, kind) }
                                val polygon = wrap?.elements()?.singleOrNull { it.name == QName(wp, "wrapPolygon") }
                                anchor != null && verticalReference(anchor) == "paragraph" &&
                                    anchor.attribute("", "behindDoc") in setOf("0", "false") &&
                                    polygon?.attribute("", "edited") in setOf("0", "false")
                            }
                        } == true
                        val coverTitleBackdrop = (emptyArtHost || tabCoverHost) && sequenceIndex == 0 && !sectionHasBodyColumns &&
                            savedSideContour && boxes.size == 1 && images.singleOrNull()?.let { image ->
                                val pictureAnchor = anchorWithWrap(image, "wrapNone")
                                val titleAnchor = anchorWithWrap(boxes.single(), "wrapTight")
                                val pictureOrder = pictureAnchor?.attribute("", "relativeHeight")?.toLongOrNull()
                                val titleOrder = titleAnchor?.attribute("", "relativeHeight")?.toLongOrNull()
                                pictureAnchor != null && verticalReference(pictureAnchor) in setOf("page", "paragraph") &&
                                    pictureAnchor.elements().singleOrNull { it.name == QName(wp, "extent") }?.let { size ->
                                        val width = (size.attribute("", "cx")?.toLongOrNull() ?: 0) / 12_700f
                                        val height = (size.attribute("", "cy")?.toLongOrNull() ?: 0) / 12_700f
                                        width in page.width..(page.width + 8f) && height in page.height..(page.height + 8f)
                                    } == true && pictureOrder != null && titleOrder != null && pictureOrder < titleOrder
                            } == true
                        val bodyOwner = paragraph.semantics?.id?.takeIf {
                            !fields && (index > 0 && frames.size == 1 || squareBodyFrames ||
                                contourFrame != null || savedSideContour || pictureWithLabel) &&
                                (images.isEmpty() || firstMarginPicture && contourFrame != null ||
                                    pictureWithLabel || coverTitleBackdrop) && paragraph.contents == null &&
                                paragraph.runs.none { it is PdfPageBreak }
                        }
                        val ellipseOwner = paragraph.semantics?.id?.takeIf {
                            !fields && paragraph.lines.isEmpty() && paragraph.format.textDirection == null &&
                                !paragraph.format.pageBreakBefore && paragraph.contents == null &&
                                paragraph.runs.none { it is PdfPageBreak }
                        }
                        val isolatedCoverFrame = !fields && sequenceIndex == 0 && index == 0 && root.elements().singleOrNull() === block &&
                            block in sectionEnds && boxes.size == 1 && images.size == 1 &&
                            plain.elements().all { it.name == QName(word, "pPr") } && paragraph.background == null &&
                            (paragraph.borders == null || paragraph.borders == PdfParagraphBorders()) &&
                            paragraph.lines.isEmpty() && paragraph.listLabel == null &&
                            !paragraph.format.pageBreakBefore && images.single().elements().singleOrNull()?.let { owner ->
                                val geometry = owner.elements().singleOrNull { it.name == QName(wp, "extent") }
                                owner.name == QName(wp, "anchor") && owner.elements().any {
                                    it.name == QName(wp, "wrapSquare") && it.attribute("", "wrapText") == "bothSides"
                                } && (geometry?.attribute("", "cx")?.toLongOrNull() ?: 0) / 12_700f >= page.width * .95f &&
                                    (geometry?.attribute("", "cy")?.toLongOrNull() ?: 0) / 12_700f >= page.height * .95f
                            } == true
                        val backgroundCoverFrame = isolatedCoverFrame && run {
                            val picture = images.single().elements().single()
                            val overlay = boxes.single().elements().singleOrNull()
                            val pictureOrder = picture.attribute("", "relativeHeight")?.toLongOrNull()
                            val frameOrder = overlay?.attribute("", "relativeHeight")?.toLongOrNull()
                            picture.attribute("", "behindDoc") in setOf("1", "true") &&
                                overlay?.attribute("", "behindDoc") in setOf("1", "true") &&
                                pictureOrder != null && frameOrder != null && frameOrder > pictureOrder
                        }
                        val terminalCoverBreak = (paragraph.runs.lastOrNull() as? PdfPageBreak)?.takeIf {
                            !it.advancesColumn
                        }
                        val emptyCoverBorders = paragraph.borders == PdfParagraphBorders()
                        val coverArtworkOnly = !fields && sequenceIndex == 0 && index == 0 && boxes.size in 1..4 && marks.isEmpty() &&
                            !paragraph.format.pageBreakBefore && paragraph.background == null &&
                            terminalCoverBreak != null && paragraph.format.textDirection == null &&
                            unprintedBand(listOf(if (emptyCoverBorders) paragraph.copy(borders = null) else paragraph),
                                allowTerminalPageBreak = true) &&
                            images.singleOrNull()?.let { image ->
                                anchorWithWrap(image, "wrapNone")?.elements()?.singleOrNull { it.name == QName(wp, "extent") }?.let { extent ->
                                    (extent.attribute("", "cx")?.toLongOrNull() ?: 0) / 12_700f >= page.width * .95f &&
                                        (extent.attribute("", "cy")?.toLongOrNull() ?: 0) / 12_700f >= page.height * .95f
                                }
                            } == true
                        val firstHeaderParagraph = fields && root.name.localPart == "hdr" && index == 0 &&
                            paragraph.background == null && paragraph.borders == null && paragraph.lines.isEmpty()
                        val firstHeaderFrame = firstHeaderParagraph && frames.size == 1 && boxes.singleOrNull()?.name?.localPart == "drawing"
                        val firstHeaderBackdrop = firstHeaderParagraph && boxes.size == 2 && images.size <= 1 &&
                            boxes.all { it.name.localPart == "drawing" } && boxes.count { box ->
                                box.elements().singleOrNull()?.attribute("", "behindDoc") in setOf("1", "true")
                            } == 1
                        val blankAnchorHost = unprintedBand(listOf(paragraph)) || unpaintedTab != null
                        val isolatedHeaderPicture = fields && root.name.localPart == "hdr" && root.elements().size == 1 &&
                            frames.size == 1 && images.size == 1 && blankAnchorHost &&
                            paragraph.background == null && paragraph.lines.isEmpty() && paragraph.borders == null
                        val isolatedHeaderFrame = firstHeaderFrame && root.elements().size == 1 &&
                            unprintedBand(listOf(paragraph))
                        val emptyHeaderHost = fields && root.name.localPart == "hdr" && index == 0 && root.elements().size == 1 &&
                            frames.size == 1 && boxes.size == 1 && plain.elements().all { it.name == QName(word, "pPr") } &&
                            paragraph.background == null && (paragraph.borders == null || paragraph.borders == PdfParagraphBorders()) &&
                            paragraph.lines.isEmpty() && paragraph.endDestinations.isEmpty()
                        val laterHeaderFrame = fields && root.name.localPart == "hdr" && index > 0 &&
                            frames.size == 1 && boxes.singleOrNull()?.name?.localPart == "drawing" &&
                            paragraph.background == null && unprintedBand(listOf(paragraph))
                        val isolatedFooterFrames = fields && root.name.localPart == "ftr" && root.elements().size == 1 &&
                            boxes.isNotEmpty() && images.isEmpty() && boxes.all { it.name.localPart == "drawing" } &&
                            unprintedBand(listOf(paragraph)) && paragraph.background == null &&
                            paragraph.lines.isEmpty() && paragraph.borders == null
                        val isolatedFooterPicture = fields && root.name.localPart == "ftr" && index == 0 &&
                            images.size == 1 && frames.size == 1 && root.elements().size == 2 &&
                            plain.elements().all { it.name == QName(word, "pPr") } && root.elements().last().let { following ->
                                following.name == QName(word, "p") && following.elements().all { it.name == QName(word, "pPr") }
                            }
                        val maySkipEmptyMarginFrame = fields && root.name.localPart == "ftr" && index == 0 && frames.size == 1 &&
                            paragraph.format.leftIndent >= 0f && paragraph.format.leftIndent + paragraph.format.firstLineIndent >= 0f &&
                            paragraph.pageOffset == null && paragraph.background == null && paragraph.borders == null &&
                            paragraph.lines.isEmpty() && root.elements().drop(1).all { remaining ->
                                remaining.name == javax.xml.namespace.QName(word, "p") && remaining.elements().all {
                                    it.name == javax.xml.namespace.QName(word, "pPr")
                                }
                            }
                        val earlierMarginFrameCount = leadingMarginFrames.size
                        val eligibleMarginGroup = leadingMarginFrames.takeIf { marginGroupOpen && frames.size == 1 &&
                            images.isEmpty() && paragraph.runs.all { run -> run is PdfTextRun } && paragraph.contents == null &&
                            paragraph.lines.isEmpty() && !paragraph.format.pageBreakBefore }
                        val vmlBodyGroup = boxes.singleOrNull()?.takeIf { !fields && WordInlineVmlPolygons.matchesBodyRectangles(it) }
                        val pairedBodyArtwork = vmlBodyGroup != null && frames.size == 2 && !sectionHasBodyColumns &&
                            paragraph.contents == null && paragraph.listLabel == null && paragraph.background == null &&
                            paragraph.format.textDirection == null && images.singleOrNull()?.let { image ->
                                anchorWithWrap(image, "wrapThrough")?.let { anchor ->
                                    verticalReference(anchor) == "paragraph" && anchor.attribute("", "behindDoc") in setOf("0", "false")
                                }
                            } == true
                        val placedBoxes = boxes.filterNot { it === vmlBodyGroup }.mapNotNull { drawing ->
                            val groupedParagraphWrap = if (fields) null else WordFilledShapeGroup.paragraphWrap(drawing)
                            if (drawing in bodyArrows) {
                                source.current = drawing
                                val owner = bodyOwner ?: ellipseOwner
                                check(owner != null && paragraph.background == null && paragraph.lines.isEmpty() &&
                                    paragraph.format.textDirection == null && paragraph.listLabel == null &&
                                    paragraph.runs.none { it is PdfPageBreak },
                                    "A body arrow requires an ordinary paragraph anchor")
                                val blank = readParagraph(XmlElement(QName(word, "p")), partRelations, allowPageBreak = false)
                                val style = blank.runs.filterIsInstance<PdfTextRun>().single().style
                                WordCellArrow.readBody(drawing, page, requireNotNull(owner), style, theme, themeColors) { node, message ->
                                    source.current = node
                                    reject(message)
                                }
                            } else if (!fields && WordBodyRectangleGroup.matches(drawing)) {
                                source.current = drawing
                                check(bodyOwner != null && frames.size == 1 && paragraph.format.textDirection == null &&
                                    paragraph.background == null && paragraph.borders == null && paragraph.lines.isEmpty(),
                                    "A rectangular drawing group requires one ordinary body paragraph")
                                WordBodyRectangleGroup.read(drawing, page, themeColors, requireNotNull(bodyOwner)) { node, message ->
                                    source.current = node; reject(message)
                                }
                            } else if (groupedParagraphWrap != null) {
                                source.current = drawing
                                check(bodyOwner != null && !sectionHasBodyColumns && frames.size == 1 && images.isEmpty() &&
                                    paragraph.background == null && paragraph.borders == null && paragraph.lines.isEmpty() &&
                                    paragraph.listLabel == null && paragraph.format.textDirection == null &&
                                    !paragraph.format.pageBreakBefore,
                                    "Paragraph-relative grouped artwork requires one ordinary body anchor")
                                readFilledShapeGroup(drawing, partRelations, pageRelative = true, paragraphWrap = groupedParagraphWrap)
                                    .withAnchorParagraph(bodyOwner)
                            } else if (!fields && WordFilledShapeGroup.matchesBody(drawing)) {
                                val canPlaceBeforeHost = !sectionHasBodyColumns &&
                                    (initialBody || unprintedBand(listOf(paragraph)) &&
                                        !paragraph.format.pageBreakBefore && drawings.all { node ->
                                            anchorWithWrap(node, "wrapNone")?.let(::verticalReference) == "page"
                                        })
                                val fixedColumnPictures = sectionHasBodyColumns && boxes.size == 1 && images.size in 1..5 && images.all { image ->
                                    anchorWithWrap(image, "wrapNone")?.let(::verticalReference) in setOf("page", "paragraph")
                                }
                                val owner = paragraph.semantics?.id?.takeIf {
                                    (frames.size == 1 && images.isEmpty() || fixedColumnPictures) &&
                                        paragraph.runs.none { it is PdfPageBreak }
                                }
                                check(canPlaceBeforeHost || owner != null, "Fixed grouped artwork requires a qualified body anchor")
                                val box = readFilledShapeGroup(drawing, partRelations, pageRelative = true)
                                if (canPlaceBeforeHost) box else box.withAnchorParagraph(owner)
                            } else if (fields && root.name.localPart == "ftr" && WordFilledShapeGroup.matches(drawing)) {
                                source.current = drawing
                                check(index == 0 && frames.size == 1 && images.isEmpty() && paragraph.format.textDirection == null &&
                                    paragraph.format.leftIndent == 0f && paragraph.format.firstLineIndent == 0f &&
                                    paragraph.background == null && paragraph.borders == null && paragraph.lines.isEmpty() &&
                                    (unprintedBand(listOf(paragraph)) || paragraph.runs.singleOrNull() is PdfPageNumber) &&
                                    root.elements().drop(1).all { remaining -> remaining.name == QName(word, "p") &&
                                        remaining.elements().all { it.name == QName(word, "pPr") } },
                                    "Grouped footer artwork requires an isolated anchor paragraph")
                                readFilledShapeGroup(drawing, partRelations, pageRelative = false)
                            } else if (drawing.name.localPart == "pict") readBox(drawing, partRelations, fields)
                            else readDrawingBox(drawing, partRelations, fields, firstBodyParagraph, isolatedFooterFrames,
                                isolatedBodyFrame = drawing === contourFrame || !fields && frames.size == 1 && images.isEmpty() &&
                                    paragraph.runs.none { it is PdfPageBreak } && !paragraph.format.pageBreakBefore,
                                bodySpaceBefore = paragraph.spaceBefore,
                                firstHeaderFrame = firstHeaderFrame || firstHeaderBackdrop,
                                laterHeaderFrame = laterHeaderFrame, isolatedHeaderFrame = isolatedHeaderFrame,
                                bodyOwner = bodyOwner ?: ellipseOwner?.takeIf {
                                    WordBodyEllipse.matchesDrawing(drawing) || frames.size == 1 && images.isEmpty() &&
                                        !sectionHasBodyColumns && WordPageBackdrop.matchesBodyRectangle(drawing)
                                },
                                maySkipEmptyMarginFrame = maySkipEmptyMarginFrame, leadingMarginFrames = eligibleMarginGroup,
                                isolatedCoverFrame = isolatedCoverFrame, backgroundCoverFrame = backgroundCoverFrame,
                                emptyHeaderHost = emptyHeaderHost, coverArtworkOnly = coverArtworkOnly,
                                blankHeaderBackdropHost = firstHeaderParagraph && blankAnchorHost && root.elements().size == 1 &&
                                    boxes.size in 1..2 && images.isEmpty(),
                                trailingBodyFrame = !fields && !sectionHasBodyColumns && frames.size == 1 && images.isEmpty() &&
                                    plain.elements().all { it.name == QName(word, "pPr") } && paragraph.background == null &&
                                    (paragraph.borders == null || paragraph.borders == PdfParagraphBorders()) &&
                                    paragraph.lines.isEmpty() && paragraph.endDestinations.isEmpty() && paragraph.listLabel == null &&
                                    !paragraph.format.pageBreakBefore &&
                                    body.elements().lastOrNull { it.name != QName(word, "sectPr") } === block)
                        } + vmlBodyGroup?.let { drawing ->
                            source.current = drawing
                            val owner = paragraph.semantics?.id
                            val font = paragraph.runs.filterIsInstance<PdfTextRun>().firstOrNull()?.style?.fontId
                            val bodyText = paragraph.runs.all { it is PdfTextRun }
                            val terminalNote = (paragraph.runs.lastOrNull() as? PdfNoteCall)?.takeIf {
                                sourceNotes.isDecimalFootnote(it) && paragraph.runs.dropLast(1).all { run -> run is PdfTextRun }
                            }
                            check(owner != null && font != null && (frames.size == 1 || pairedBodyArtwork) && paragraph.spaceBefore == 0f &&
                                paragraph.lines.isEmpty() && (bodyText || terminalNote != null) && !paragraph.format.pageBreakBefore,
                                "A VML background group requires one ordinary body anchor")
                            inlineVmlPolygons.readBodyRectangles(drawing, page, requireNotNull(owner), requireNotNull(font)) { node, message ->
                                source.current = node
                                reject(message)
                            }
                        }.orEmpty()
                        marginGroupOpen = marginGroupOpen && leadingMarginFrames.size > earlierMarginFrameCount &&
                            unprintedBand(listOf(paragraph), allowOutlineMetadata = true)
                        val savedBandHost = fields && root.name.localPart in setOf("ftr", "hdr") && root.elements().size == 1 &&
                            boxes.isNotEmpty() && boxes.all {
                                savedFooterFrames[it]?.layer == PdfDrawingLayer.BACKGROUND
                            } && unprintedBand(listOf(paragraph)) && paragraph.background == null && images.isEmpty() && marks.isEmpty() &&
                            paragraph.endDestinations.isEmpty()
                        if (vmlHeaderGroup != null) {
                            source.current = vmlHeaderGroup
                            check(standardVmlHeaderImages, "Customized VML header image shapes are not qualified")
                            check(boxes.isEmpty() || savedBandHost, "VML header artwork requires an isolated header host")
                            check(images.isEmpty() && marks.isEmpty() && paragraph.background == null &&
                                paragraph.endDestinations.isEmpty() && unprintedBand(listOf(paragraph)),
                                "VML header artwork requires an empty host paragraph")
                            val art = inlineVmlPolygons.readHeader(vmlHeaderGroup, page, sourceInspection, { id ->
                                partRelations[id]?.takeIf { it.startsWith("media/") && it.endsWith(".png", ignoreCase = true) }
                                    ?.let { parts["word/$it"] }
                            }) { node, message -> source.current = node; reject(message) }
                            val host = PdfParagraph(paragraph.runs, format = PdfParagraphFormat(exactLineHeight = 1f),
                                anchoredImages = art.images, borders = null, lines = listOfNotNull(art.edge))
                            return@flatMapIndexed placedBoxes + host
                        }
                        if (savedBandHost) return@flatMapIndexed placedBoxes
                        if (isolatedFooterFrames && placedBoxes.singleOrNull()?.anchor == PdfBoxAnchor.PAGE &&
                            isShortAbsoluteFooterHost(paragraph, boxes.single())) return@flatMapIndexed placedBoxes
                        // The stored contours can only affect the host or later body text.
                        val trailingPicturePair = !fields && frames.size == 2 && images.size == 2 &&
                            plain.elements().all { it.name == javax.xml.namespace.QName(word, "pPr") } &&
                            unprintedTail(paragraph, syntheticMark = true) &&
                            block !in sectionEnds && images.all { image ->
                                image.elements().single().elements().any { it.name == javax.xml.namespace.QName(wp, "wrapTight") }
                            } && body.elements().dropWhile { it !== block }.drop(1).all { next ->
                                next.name.namespaceURI == word && (next.name.localPart == "sectPr" ||
                                    next.name.localPart == "p" && next !in sectionEnds &&
                                        next.elements().all { it.name == javax.xml.namespace.QName(word, "pPr") })
                            }
                        val borders = paragraph.borders.takeUnless { (isolatedCoverFrame || coverArtworkOnly) && emptyCoverBorders }
                        val localHeaderOrigin = headerOffset?.takeIf {
                            firstHeaderParagraph && root.elements().size == 1 && images.size in 1..2 &&
                                boxes.isEmpty() && marks.isEmpty() &&
                                unprintedBand(listOf(paragraph)) && paragraph.spaceBefore == 0f &&
                                images.all { image -> anchorWithWrap(image, "wrapTight") != null }
                        }
                        val marginPicturePair = !fields && frames.size == 2 && images.size == 2 &&
                            plain.elements().all { it.name == QName(word, "pPr") } && paragraph.background == null &&
                            paragraph.lines.isEmpty() && (borders == null || borders == PdfParagraphBorders()) &&
                            images.all { drawing ->
                                val anchor = anchorWithWrap(drawing, "wrapSquare")
                                anchor != null && verticalReference(anchor) == "margin" &&
                                    anchor.elements().singleOrNull { it.name == QName(wp, "positionH") }?.let { position ->
                                        position.attribute("", "relativeFrom") == "margin" &&
                                            position.elements().singleOrNull()?.name == QName(wp, "posOffset")
                                    } == true && anchor.elements().singleOrNull { it.name == QName(wp, "positionV") }
                                        ?.elements()?.singleOrNull()?.name == QName(wp, "posOffset")
                            }
                        val anchoredImages = images.mapNotNull {
                            val singleBodyPicture = !fields && (frames.size == 1 || isolatedCoverFrame || pairedBodyArtwork) && images.size == 1 &&
                                paragraph.background == null && paragraph.lines.isEmpty() && (borders == null || borders == PdfParagraphBorders())
                            readAnchoredImage(it, partRelations, fields, isolatedHeaderPicture, singleBodyPicture = singleBodyPicture,
                                footer = fields && root.name.localPart == "ftr", trailingPicturePair = trailingPicturePair,
                                isolatedFooterPicture = isolatedFooterPicture, headerPictureOrigin = localHeaderOrigin,
                                marginPicturePair = marginPicturePair, coverArtworkBackdrop = coverArtworkOnly,
                                coverTitleBackdrop = coverTitleBackdrop,
                                firstMarginPicture = firstMarginPicture &&
                                    (boxes.isEmpty() || boxes.size <= 3 && placedBoxes.all { frame ->
                                        frame.anchor == PdfBoxAnchor.PAGE && (frame.wrap == PdfBoxWrap.BOTH ||
                                            frame.wrap == PdfBoxWrap.NONE && frame.drawingOrder?.layer == PdfDrawingLayer.BACKGROUND)
                                    }),
                                backgroundCoverPicture = backgroundCoverFrame,
                                isolatedCoverPicture = isolatedCoverFrame && placedBoxes.singleOrNull()?.let { frame ->
                                    frame.wrap == PdfBoxWrap.NONE && frame.drawingOrder?.layer == PdfDrawingLayer.FOREGROUND
                                } == true && paragraph.endDestinations.isEmpty() &&
                                    (paragraph.spaceBefore == 0f || paragraph.spaceBefore <= 24f && block.one("pPr")?.one("spacing") == null))
                                ?.takeUnless { image -> localHeaderOrigin != null && image.left >= page.width && image.link == null }
                        } + listOfNotNull(vmlBodyArtwork?.let { artwork ->
                            source.current = artwork
                            inlineVmlPolygons.readBodyArtwork(artwork, page, sourceInspection, standardVmlBodyPictureType, { id ->
                                partRelations[id]?.takeIf { it.startsWith("media/") && it.endsWith(".png", ignoreCase = true) }
                                    ?.let { parts["word/$it"] }
                            }) { node, message -> source.current = node; reject(message) }
                        })
                        if (pictureWithLabel) {
                            source.current = boxes.single()
                            val label = placedBoxes.singleOrNull()
                            val image = anchoredImages.singleOrNull()
                            val order = label?.drawingOrder
                            val imageOrder = image?.drawingOrder
                            check(label != null && image != null && label.anchorParagraphId == bodyOwner && bodyOwner != null &&
                                label.wrap == PdfBoxWrap.NONE && kotlin.math.abs(label.rotation) == 90f &&
                                order?.layer == PdfDrawingLayer.FOREGROUND &&
                                imageOrder?.layer == PdfDrawingLayer.FOREGROUND &&
                                order.stackingOrder != imageOrder.stackingOrder && image.link == null &&
                                image.distances == PdfMargins(0f, 0f, 0f, 0f),
                                "A picture sharing a paragraph with a vertical label requires fixed foreground stacking")
                        }
                        val headerMarks = marks.mapNotNull {
                            source.current = it
                            watermarks.read(it, page) { node, message -> source.current = node; reject(message) }
                        }
                        val clippedCover = isolatedCoverFrame && anchoredImages.singleOrNull()?.wrap == PdfImageWrap.NONE
                        val format = if (clippedCover) paragraph.format.copy(keepWithNext = false, keepLines = false) else paragraph.format
                        val coverMark = unpaintedTab?.takeIf { coverTitleBackdrop && tabCoverHost }?.let {
                            PdfTextRun(" ", paragraph.paragraphMarkStyle ?: it.style)
                        }
                        val placedParagraph = paragraph.copy(runs = coverMark?.let(::listOf) ?: paragraph.runs,
                            anchoredImages = anchoredImages + headerMarks, borders = borders, format = format)
                        val output = when {
                            trailingPicturePair -> placedParagraph.withUnderlineTrailingSpaces(false)
                            pictureWithLabel && initialBody && sequenceIndex > 0 && unprintedBand(listOf(paragraph)) ->
                                placedParagraph.withSpacing(placedParagraph.spacing.copy(suppressBeforeAtAreaStart = true))
                            else -> placedParagraph
                        }
                        if (trailingPicturePair) {
                            val (left, right) = anchoredImages.sortedBy { it.left }
                            source.current = images.first()
                            check(left.left + left.image.width <= right.left + .001f,
                                "Trailing tight-wrapped pictures overlap")
                            val freeLeft = left.left - left.distances.left - page.margins.left
                            val freeRight = page.width - page.margins.right - right.left - right.image.width - right.distances.right
                            val markSize = paragraph.minimumLineStyle?.size ?: 1f
                            check(freeLeft >= markSize || freeRight >= markSize,
                                "Trailing tight-wrapped pictures leave no clear space for the paragraph mark")
                            trailingPictureHost = images.first() to output
                        }
                        if (!fields && hasHiddenEmptyMark(block, output)) hiddenMarks += output
                        if (coverArtworkOnly) {
                            // The floating artwork belongs to the cover; the break advances text flow after its host.
                            val pageBreak = requireNotNull(terminalCoverBreak)
                            val coverRuns = output.runs.dropLast(1).ifEmpty {
                                listOf(PdfTextRun(" ", PdfTextStyle(pageBreak.style.fontId, pageBreak.style.size)))
                            }
                            val host = output.copy(runs = coverRuns, spaceAfter = 0f,
                                format = output.format.copy(keepWithNext = false, keepLines = false))
                                .withEndDestinations(pageBreak.destinations)
                            val boundary = output.copy(runs = listOf(pageBreak.withDestinations(emptyList())), spaceBefore = 0f,
                                anchoredImages = emptyList(), semantics = null, format = host.format)
                            placedBoxes + listOf(host, boundary)
                        } else placedBoxes + output
                    }
                    "tbl" -> {
                        marginGroupOpen = false
                        listOf(readTable(block, partRelations, fields))
                    }
                    else -> reject("Unsupported block")
                }
            }
            trailingPictureHost?.let { (origin, host) ->
                source.current = origin
                check(ordinary.dropWhile { it !== host }.drop(1).all { unprintedTail(it) },
                    "Trailing tight-wrapped pictures require an unprinted document tail")
            }
            return leadingMarginFrames.map { (frame, _) -> frame } + omitHiddenEmptyMarks(ordinary, hiddenMarks)
        }

        fun inlineHeaderGroup(root: XmlElement, ownRelations: Map<String, String>, offset: Float): List<PdfBlock>? {
            if (root.name != QName(word, "hdr")) return null
            val host = root.elements().singleOrNull()?.takeIf { it.name == QName(word, "p") } ?: return null
            val run = host.elements().filterNot { it.name == QName(word, "pPr") }.singleOrNull()?.takeIf {
                it.name == QName(word, "r")
            } ?: return null
            val group = run.elements().filterNot { it.name == QName(word, "rPr") }.singleOrNull()
                ?.takeIf(WordHeaderDrawingGroup::matches) ?: return null
            source.current = run
            check(run.one("rPr")?.elements()?.all { it.name.namespaceURI == word && it.name.localPart in setOf("noProof", "lang") } != false,
                "Unsupported inline header group run properties")
            val anchor = XmlElement(host.name, host.attributes, host.namespaces).also {
                it.children.addAll(host.children.filterNot { child -> child === run })
            }
            val paragraph = readParagraph(anchor, ownRelations, fields = true, allowPageBreak = false)
            source.current = host
            check(paragraph.format.alignment == PdfAlignment.LEFT && paragraph.format.textDirection == null &&
                unprintedBand(listOf(paragraph)) && paragraph.endDestinations.isEmpty() && !paragraph.format.pageBreakBefore &&
                paragraph.pageOffset == null &&
                paragraph.format.exactLineHeight == null && paragraph.minimumLineHeight == null,
                "An inline header group requires an ordinary empty left-aligned host paragraph")
            val drawing = WordHeaderDrawingGroup.read(group, themeColors, theme) { node, message -> source.current = node; reject(message) }
            val left = page.margins.left + paragraph.format.leftIndent + paragraph.format.firstLineIndent
            val top = offset + paragraph.spaceBefore
            val advance = drawing.height + drawing.effect.bottom
            // Word leaves six points after the occupied inline header before applying the body margin.
            val clearance = paragraph.spaceAfter + 6f
            source.current = group
            check(left >= 0f && left + drawing.width + drawing.effect.right <= page.width + .001f &&
                top >= 0f && top + advance + clearance < page.height - page.margins.bottom && advance >= 1f,
                "Inline header group exceeds its physical page bounds")
            val frame = drawing.frame?.let {
                val paragraphs = it.content.elements().map { child -> readParagraph(child, ownRelations, fields = true, allowPageBreak = false) }
                PdfTextBox(left + it.left, top + it.top, it.width, it.height, paragraphs, PdfBoxAnchor.PAGE,
                    padding = it.padding, fill = it.fill).withVisibleTextOverflow(it.visibleTextOverflow)
            }
            val rules = listOfNotNull(drawing.rule?.let {
                PdfLineDrawing(left + it.left, top + it.top, left + it.right, top + it.top,
                    it.stroke, pageX = true, pageY = true, behindText = false)
            })
            val format = paragraph.format.copy(leftIndent = 0f, rightIndent = 0f, firstLineIndent = 0f, tabs = null,
                exactLineHeight = advance, automaticLineSpacing = null)
            return listOfNotNull(frame, paragraph.copy(spaceAfter = clearance, format = format, lines = rules))
        }

        fun inlineFooterCanvas(root: XmlElement, ownRelations: Map<String, String>, offset: Float): List<PdfBlock>? {
            if (root.name != QName(word, "ftr")) return null
            val host = root.elements().singleOrNull()?.takeIf { it.name == QName(word, "p") } ?: return null
            val run = host.elements().filterNot { it.name == QName(word, "pPr") }.singleOrNull()
                ?.takeIf { it.name == QName(word, "r") } ?: return null
            val drawing = run.elements().filterNot { it.name == QName(word, "rPr") }.singleOrNull()
                ?.takeIf(WordFooterCanvas::matches) ?: return null
            source.current = run
            check(run.one("rPr")?.elements()?.all { it.name.namespaceURI == word && it.name.localPart in setOf("noProof", "lang") } != false,
                "Unsupported inline footer canvas run properties")
            val empty = XmlElement(host.name, host.attributes, host.namespaces).also {
                it.children.addAll(host.children.filterNot { child -> child === run })
            }
            val paragraph = readParagraph(empty, ownRelations, fields = true, allowPageBreak = false)
            source.current = host
            check(unprintedBand(listOf(paragraph)) && paragraph.endDestinations.isEmpty() && !paragraph.format.pageBreakBefore &&
                paragraph.pageOffset == null && paragraph.background == null && paragraph.spaceBefore == 0f && paragraph.spaceAfter == 0f,
                "An inline footer canvas requires an ordinary empty left-aligned host paragraph")
            val canvas = WordFooterCanvas.read(drawing, themeColors) { node, message -> source.current = node; reject(message) }
            val left = page.margins.left + paragraph.format.leftIndent + paragraph.format.firstLineIndent
            val width = page.width - left - page.margins.right - paragraph.format.rightIndent
            val fullWidth = kotlin.math.abs(canvas.width - width) <= .05f
            val ordinaryLeft = paragraph.format.alignment == PdfAlignment.LEFT && paragraph.format.textDirection == null
            check(ordinaryLeft || fullWidth, "A right-to-left inline footer canvas must fit its saved line width")
            val top = page.height - offset - canvas.height
            source.current = drawing
            check(left >= 0f && left + canvas.width <= page.width + .001f && offset >= 0f &&
                top >= page.height - page.margins.bottom - .001f, "Inline footer canvas exceeds the reserved physical footer")
            val saved = canvas.frame
            val paragraphs = saved.content.elements().map { child ->
                readParagraph(child, ownRelations, fields = true, allowPageBreak = false)
            }
            val frame = PdfTextBox(left + saved.left, top + saved.top, saved.width, saved.height, paragraphs,
                PdfBoxAnchor.PAGE, padding = saved.padding, fill = saved.fill).withVisibleTextOverflow(true)
            val format = paragraph.format.copy(leftIndent = 0f, rightIndent = 0f, firstLineIndent = 0f, tabs = null,
                exactLineHeight = canvas.height, automaticLineSpacing = null, textDirection = null)
            return listOf(frame, paragraph.copy(format = format))
        }


        fun pageBandTarget(name: String, reference: XmlElement): String {
            check(reference.attributes.keys.all { it.namespaceURI == word && it.localPart == "type" || it.namespaceURI == rel && it.localPart == "id" }, "Unsupported page-band reference attribute")
            children(reference, emptySet())
            check(reference.value("type") in setOf("default", "first", "even"), "Unsupported page-band type")
            val target = relations[reference.attribute(rel, "id")] ?: reject("Missing page-band relationship")
            check(target.matches(Regex("${name}[1-9][0-9]?\\.xml")), "Wrong page-band relationship")
            check("word/$target" in parts, "Missing page-band part")
            return target
        }

        fun band(name: String, reference: XmlElement?): PdfPageBand? {
            if (reference == null) return null
            val target = pageBandTarget(name, reference)
            val bandRoot = part("word/$target")
            registerNeighbors(bandRoot)
            check(bandRoot.name.namespaceURI == word && bandRoot.name.localPart == if (name == "header") "hdr" else "ftr", "Invalid page band")
            children(bandRoot, setOf("p", "tbl"))
            val relationshipsPart = "word/_rels/$target.rels"
            val ownRelations = if (relationshipsPart in parts) readRelations(part(relationshipsPart)) else emptyMap()
            val offset = twips(margins.value(name))
            val legacyFooter = if (name == "footer") footerPageNumberFrames(bandRoot, ownRelations, page) else null
            var minimumBodyOffset = 0f
            var sideWrapBottom = 0f
            var leadingWrapTop: Float? = null
            val blocks = legacyFooter?.let { listOf(it) } ?: inlineHeaderGroup(bandRoot, ownRelations, offset)
                ?: inlineFooterCanvas(bandRoot, ownRelations, offset) ?: readBlocks(bandRoot, ownRelations, true, headerOffset = offset.takeIf { name == "header" }) { group ->
                    minimumBodyOffset = maxOf(minimumBodyOffset, group.minimumBodyOffset)
                    sideWrapBottom = maxOf(sideWrapBottom, group.sideWrapBottom)
                    if (group.minimumBodyOffset > 0f) leadingWrapTop = group.top
                }
            source.current = margins
            activePart = provenance[margins] ?: "word/document.xml"
            val side = if (name == "header") "top" else "bottom"
            val extent = (if (name == "header") page.margins.top else page.margins.bottom) - offset
            if (extent <= 0 && unprintedBand(blocks)) {
                val paragraph = blocks.singleOrNull() as? PdfParagraph
                // Word reserves the line box of a saved blank band that starts beyond the body margin.
                val reservesBlankLine = paragraph != null && offset > 0f && verticalPageMargin(margins, side) >= 0f &&
                    paragraph.background == null && paragraph.endDestinations.isEmpty() &&
                    (paragraph.format.exactLineHeight != null || paragraph.format.automaticLineSpacing != null) &&
                    paragraph.runs.filterIsInstance<PdfTextRun>().all { it.style.background == null && it.style.runBorder == null }
                if (!reservesBlankLine) return null
            }
            val blankFooter = (blocks.singleOrNull() as? PdfParagraph)?.takeIf {
                name == "footer" && offset >= 0f && extent >= 1f && isShortFooterParagraph(it)
            }
            // A one-point unprinted footer mark stays inside an already reserved bottom margin.
            if (blankFooter != null && blankFooter.minimumLineStyle?.size == 1f && blankFooter.background == null &&
                unprintedBand(blocks) && blankFooter.runs.all { it is PdfTextRun && it.style.size == 1f }) return null
            val available = page.height - offset - (if (name == "header") page.margins.bottom else page.margins.top) - 1f
            check(offset >= 0 && available > 0, "Page-band offset exceeds physical page geometry")
            if (blocks.isEmpty()) return null
            val band = PdfPageBand(offset, available, blocks)
            return if (verticalPageMargin(margins, side) < 0f) {
                check(minimumBodyOffset == 0f && sideWrapBottom == 0f, "Wrapped header drawings require a reservable body margin")
                band.withFixedBodyMargin()
            } else band.withContentReservation(minimumBodyOffset).withSideWrapBottom(sideWrapBottom).withLeadingWrapTop(leadingWrapTop)
        }

        val continuousBandNames = setOf("headerReference", "footerReference")
        val continuousGeometry = setOf("pgSz", "pgMar", "docGrid", "cols")
        val changedContinuousBands = continuousTail && !coverForcesPageBoundary && 0 !in balancedColumnStarts &&
            !evenAndOddHeaders && ranges[1].first.elements().any { it.name.localPart in continuousBandNames } &&
            ranges.all { it.first.one("titlePg") == null } &&
            ranges[0].first.one("cols")?.value("num")?.toIntOrNull() !in 2..3 &&
            continuousGeometry.all { ranges[0].first.one(it)?.attributes == ranges[1].first.one(it)?.attributes } &&
            ranges[1].first.elements().all { it.name.localPart in continuousGeometry + continuousBandNames + "type" }
        val headerReferences = mutableMapOf<String, XmlElement>()
        val footerReferences = mutableMapOf<String, XmlElement>()
        var precedingSectionMarkAfter = 0f
        val parsedSequences = ranges.mapIndexed { index, (section, content) ->
            sequenceIndex = index
            // Word uses the saved section restart for numbering existing calls. A document-level
            // eachSect preference alone leaves an existing section's sequence continuous.
            val footnoteRestart = section.one("footnotePr")?.one("numRestart")?.value("val")
            if (footnoteRestart == "eachSect") sourceNotes.restartFootnoteNumbering()
            val geometry = readGeometry(section); page = geometry.first; margins = geometry.second
            sectionGrid = section.one("docGrid")
            val characterGrid = sectionGrid?.takeIf {
                it.value("type") == "linesAndChars" && it.value("charSpace")?.toIntOrNull() != 0
            }
            if (characterGrid != null) {
                source.current = characterGrid
                check(content.all { block -> block.name.namespaceURI == word && block.name.localPart in setOf("p", "tbl", "bookmarkEnd") &&
                    block.descendants().none { node ->
                        context.checkActive()
                        node.name.namespaceURI == word && node.name.localPart in setOf("pict", "drawing", "framePr", "fldChar", "fldSimple")
                    }
                }, "Document character grid requires ordinary body paragraphs or tables")
            }
            val columns = section.one("cols")?.let { definition ->
                source.current = definition
                val saved = definition.elements()
                val bodyWidth = page.width - page.margins.left - page.margins.right
                when (saved.size) {
                    0 -> {
                        val count = number(definition.value("num")).toInt()
                        val gap = twips(definition.value("space"))
                        check(bodyWidth - (count - 1) * gap >= count, "Column gaps leave no body width")
                        PdfBodyColumns(count, gap)
                    }
                    1 -> {
                        val width = twips(saved.single().value("w"))
                        check(kotlin.math.abs(width - bodyWidth) <= .051f,
                            "One saved column must match the page body width")
                        null
                    }
                    else -> {
                        val left = twips(saved.first().value("w"))
                        val right = twips(saved.last().value("w"))
                        val gap = twips(saved.first().value("space"))
                        check(kotlin.math.abs(left + gap + right - bodyWidth) <= .051f && bodyWidth - left - gap >= 1f,
                            "Saved column widths and gap do not match the page body")
                        PdfBodyColumns(2, gap, firstWidth = left)
                    }
                }
            }
            sectionHasBodyColumns = columns != null
            fun readSectionBody(range: XmlElement): List<PdfBlock> {
                val blocks = readBlocks(range, relations, false)
                val mark = blocks.lastOrNull() as? PdfParagraph
                if (columns == null || section !== finalSection || mark == null || mark.format.rightIndent >= 0f ||
                    !unprintedBand(listOf(mark)) || mark.background != null || mark.endDestinations.isNotEmpty() ||
                    mark.runs.any { it is PdfTextRun && (it.style.background != null || it.style.runBorder != null) }) return blocks
                // The saved overhang of an unpainted final paragraph cannot affect its occupied line height.
                return blocks.dropLast(1) + mark.copy(format = mark.format.copy(rightIndent = 0f))
            }
            if (continuousTail && !coverForcesPageBoundary && index == 1 && !changedContinuousBands) {
                for (reference in section.elements().filter { it.name.localPart in setOf("headerReference", "footerReference") }) {
                    source.current = reference
                    pageBandTarget(reference.name.localPart.removeSuffix("Reference"), reference)
                }
                val range = XmlElement(body.name, body.attributes, body.namespaces).also { it.children += content }
                return@mapIndexed PdfPageSequence(page, readSectionBody(range), PdfFlow()).withBodyColumns(columns)
            }
            for ((name, references) in listOf("header" to headerReferences, "footer" to footerReferences)) {
                for (reference in section.elements().filter { it.name.localPart == name + "Reference" }) {
                    references[reference.value("type")!!] = reference
                }
            }
            val range = XmlElement(body.name, body.attributes, body.namespaces).also { it.children += content }
            val parsedBlocks = readSectionBody(range)
            val firstParagraph = (parsedBlocks.firstOrNull() as? PdfParagraph)?.takeIf { paragraph ->
                precedingSectionMarkAfter > 0f && paragraph.format.collapseSpacing && paragraph.spaceBefore > 0f &&
                    !paragraph.format.pageBreakBefore && paragraph.runs.firstOrNull() !is PdfPageBreak
            }
            val bodyBlocks = if (firstParagraph == null) parsedBlocks else
                listOf(firstParagraph.copy(spaceBefore = maxOf(0f, firstParagraph.spaceBefore - precedingSectionMarkAfter))) + parsedBlocks.drop(1)
            val header = band("header", headerReferences["default"])
            val footer = band("footer", footerReferences["default"])
            val lastSource = content.lastOrNull()
            val lastAfterTable = lastSource?.name?.localPart == "p" &&
                content.getOrNull(content.lastIndex - 1)?.name?.localPart == "tbl" &&
                lastSource.elements().singleOrNull()?.name?.localPart == "pPr"
            val sectionMarkAfterTable = !continuousTail && index !in columnTails && index < ranges.lastIndex &&
                lastSource != null && lastSource in sectionEnds &&
                section.one("pgNumType") == null && lastAfterTable
            val nextSize = ranges.getOrNull(index + 1)?.first?.one("pgSz")
            val nextWidth = nextSize?.value("w")?.toIntOrNull()
            val nextHeight = nextSize?.value("h")?.toIntOrNull()
            val portraitToLandscape = sectionMarkAfterTable && page.width < page.height &&
                nextWidth != null && nextHeight != null && nextWidth > nextHeight &&
                (index == 0 || sectionStart(section) in setOf(null, "nextPage")) &&
                sectionStart(ranges[index + 1].first) in setOf(null, "nextPage")
            val previousSize = ranges.getOrNull(index - 1)?.first?.one("pgSz")
            val previousWidth = previousSize?.value("w")?.toIntOrNull()
            val previousHeight = previousSize?.value("h")?.toIntOrNull()
            val finalLandscapeTableMark = lastAfterTable && !continuousTail && index == ranges.lastIndex &&
                page.width > page.height && previousWidth != null && previousHeight != null && previousWidth < previousHeight &&
                sectionStart(section) in setOf(null, "nextPage")
            val inheritedPageNumber = sectionMarkAfterTable && page.width > page.height &&
                nextWidth != null && nextHeight != null && nextWidth < nextHeight &&
                headerReferences.isEmpty() && footerReferences.keys == setOf("default") &&
                section.one("footerReference") == null && section.one("titlePg") == null && isPageNumberOnlyFooter(footer)
            val terminal = bodyBlocks.lastOrNull() as? PdfParagraph
            // Word suppresses the unprinted mark at a qualified next-page boundary or landscape document end.
            val suppressFinalMark = finalLandscapeTableMark || sectionMarkAfterTable &&
                (headerReferences.isEmpty() && footerReferences.isEmpty() || inheritedPageNumber || portraitToLandscape)
            val unpaintedMark = terminal?.takeIf { suppressFinalMark &&
                isUnpaintedTableTerminator(it, allowAutomaticSpacing = inheritedPageNumber,
                    ignoreSpacing = portraitToLandscape || finalLandscapeTableMark) }
            val prior = bodyBlocks.getOrNull(bodyBlocks.lastIndex - 1) as? PdfParagraph
            val priorBreak = prior?.runs?.singleOrNull() as? PdfPageBreak
            val nextPageTransition = nextWidth != null && nextHeight != null &&
                (page.width < page.height && nextWidth > nextHeight || page.width > page.height && nextWidth < nextHeight) &&
                sectionStart(ranges[index + 1].first) in setOf(null, "nextPage")
            // A standalone page break immediately before an invisible orientation-changing section mark is one boundary in Word.
            val duplicateBoundary = nextPageTransition && columns == null && bodyBlocks.size > 2 &&
                lastSource in sectionEnds && lastSource?.elements()?.singleOrNull()?.name == QName(word, "pPr") &&
                terminal != null && unprintedBand(listOf(terminal), allowOutlineMetadata = true) &&
                terminal.background == null && terminal.endDestinations.isEmpty() && !terminal.format.pageBreakBefore &&
                prior != null && priorBreak != null && !priorBreak.advancesColumn && priorBreak.followingParagraphMark == null &&
                priorBreak.destinations.isEmpty() && prior.endDestinations.isEmpty() && prior.background == null &&
                prior.borders == null && prior.lines.isEmpty() && prior.anchoredImages.isEmpty() && prior.pageOffset == null &&
                prior.listLabel == null && prior.contents == null && !prior.format.pageBreakBefore
            val blocks = when {
                duplicateBoundary -> bodyBlocks.dropLast(2)
                unpaintedMark != null -> bodyBlocks.dropLast(1)
                else -> bodyBlocks
            }
            // Word collapses the incoming paragraph's spacing against the discarded section mark's after-space.
            precedingSectionMarkAfter = if (portraitToLandscape) unpaintedMark?.spaceAfter ?: 0f else 0f
            val first = if (section.one("titlePg")?.let(::pageToggle) == true)
                PdfPageBands(band("header", headerReferences["first"]), band("footer", footerReferences["first"])) else null
            val even = if (evenAndOddHeaders)
                PdfPageBands(band("header", headerReferences["even"]), band("footer", footerReferences["even"])) else null
            val flow = PdfFlow(header, footer, firstPageBands = first, evenPageBands = even)
            val numbering = pageNumbering(section) { chapterStyles }
            val parity = when (sectionStart(section)) {
                "oddPage" -> PdfPageParity.ODD
                "evenPage" -> PdfPageParity.EVEN
                else -> null
            }
            val frame = section.one("pgBorders")?.let {
                WordPageBorders.read(it, page) { origin, message -> source.current = origin; reject(message) }
            }
            PdfPageSequence(page, blocks, flow, numbering.copy(alignParity = evenAndOddHeaders && numbering.start != null))
                .withPageFrame(frame).withExactBottomLeadingSuppression(formatting.suppressBottomSpacing)
                .withStartingPageParity(parity).withBodyColumns(columns)
        }
        val samePageTail = continuousTail && !coverForcesPageBoundary && 0 !in balancedColumnStarts
        val equivalentContinuousTail = samePageTail && run {
            val opening = ranges[0].first
            val continuation = ranges[1].first
            val first = parsedSequences[0]
            val tail = parsedSequences[1]
            continuation.elements().all {
                it.name.localPart in continuousGeometry || it.name == QName(word, "type") ||
                    changedContinuousBands && it.name.localPart in continuousBandNames
            } && continuousGeometry.all { opening.one(it)?.attributes == continuation.one(it)?.attributes } &&
                first.page == tail.page && first.pageFrame == null && tail.pageFrame == null &&
                first.bodyColumns == null && tail.bodyColumns == null && tail.numbering == first.numbering &&
                first.flow?.firstPageBands == null && tail.flow?.firstPageBands == null
        }
        if (changedContinuousBands && !equivalentContinuousTail) {
            activePart = "word/document.xml"
            source.current = ranges[1].first
            reject("A continuous section with new page bands requires identical page geometry")
        }

        fun withoutInvisibleSectionMark(blocks: List<PdfBlock>, saved: XmlElement): List<PdfBlock> {
            val mark = blocks.lastOrNull() as? PdfParagraph ?: return blocks
            if (saved !in sectionEnds || saved.elements().singleOrNull()?.name != QName(word, "pPr") ||
                !unprintedBand(listOf(mark), allowOutlineMetadata = true) || mark.endDestinations.isNotEmpty() ||
                mark.background != null || mark.pageOffset != null || mark.format.pageBreakBefore ||
                mark.runs.any { it is PdfTextRun && (it.style.background != null || it.style.runBorder != null) }) return blocks
            return blocks.dropLast(1)
        }

        fun withoutClosingMarkBeforeNextPage(blocks: List<PdfBlock>, sectionIndex: Int): List<PdfBlock> {
            val next = ranges.getOrNull(sectionIndex + 1)?.first ?: return blocks
            if (sectionStart(next) !in setOf(null, "nextPage")) return blocks
            return withoutInvisibleSectionMark(blocks, ranges[sectionIndex].second.last())
        }

        fun fullWidthContinuousSequence(start: Int): PdfPageSequence {
            val first = parsedSequences[start]
            val tail = parsedSequences[start + 1]
            source.current = ranges[start + 1].first
            activePart = "word/document.xml"
            check(first.page.width == tail.page.width && first.page.height == tail.page.height &&
                first.page.margins.left == tail.page.margins.left && first.page.margins.right == tail.page.margins.right &&
                first.pageFrame == tail.pageFrame && tail.numbering == PdfPageNumbering() &&
                first.bodyColumns == null && tail.bodyColumns == null && tail.startingPageParity == null,
                "A full-width continuous section requires unchanged page geometry and numbering")
            val prefix = withoutInvisibleSectionMark(first.blocks, ranges[start].second.last())
            val following = withoutClosingMarkBeforeNextPage(tail.blocks, start + 1)
            val margins = tail.page.margins.takeIf { it != first.page.margins }
            val bands = tail.flow?.let { PdfPageBands(it.header, it.footer) }.takeIf { start == 0 && changedContinuousBands }
            if (margins != null || bands != null) check(prefix.isNotEmpty() && following.isNotEmpty(),
                if (bands == null) "A vertical margin change requires body content on both sides of the continuous section"
                else "A page-band change requires body content on both sides of the continuous section")
            return PdfPageSequence(first.page, prefix + following, first.flow, first.numbering)
                .withPageFrame(first.pageFrame).withExactBottomLeadingSuppression(first.suppressExactBottomLeading)
                .withStartingPageParity(first.startingPageParity)
                .withContinuationLayout(margins, bands, prefix.size.takeIf { margins != null || bands != null })
        }

        fun chainedFullWidthSequence(indices: IntRange): PdfPageSequence {
            val first = parsedSequences[indices.first]
            val last = parsedSequences[indices.last]
            activePart = "word/document.xml"
            source.current = ranges[indices.last].first
            check(indices.drop(1).map(parsedSequences::get).all { segment ->
                segment.page.width == first.page.width && segment.page.height == first.page.height &&
                    segment.page.margins.left == first.page.margins.left && segment.page.margins.right == first.page.margins.right &&
                    segment.pageFrame == first.pageFrame &&
                    segment.numbering == PdfPageNumbering() && segment.bodyColumns == null &&
                    segment.startingPageParity == null && segment.flow?.firstPageBands == null && segment.flow?.evenPageBands == null
            } && first.flow?.firstPageBands == null && first.flow?.evenPageBands == null && first.bodyColumns == null,
                "Consecutive continuous sections require unchanged page geometry and numbering")
            val marginChanges = mutableListOf<PdfPageMarginChange>()
            val opening = mutableListOf<PdfBlock>()
            var currentMargins = first.page.margins
            for (index in indices.first until indices.last) {
                val segment = parsedSequences[index]
                val blocks = withoutInvisibleSectionMark(segment.blocks, ranges[index].second.last())
                if (segment.page.margins != currentMargins) {
                    check(opening.isNotEmpty() && blocks.isNotEmpty(), "A vertical margin change requires body content on both sides")
                    marginChanges += PdfPageMarginChange(opening.size, segment.page.margins)
                    currentMargins = segment.page.margins
                }
                opening += blocks
            }
            val following = withoutClosingMarkBeforeNextPage(last.blocks, indices.last)
            check(opening.isNotEmpty() && following.isNotEmpty(), "Consecutive continuous sections require body content")
            val bandChange = ranges[indices.last].first.elements().any { it.name.localPart in bandNames }
            val bands = last.flow?.let { PdfPageBands(it.header, it.footer) }.takeIf { bandChange }
            val margins = last.page.margins.takeIf { it != currentMargins || bands != null && it != first.page.margins }
            return PdfPageSequence(first.page, opening + following, first.flow, first.numbering)
                .withPageFrame(first.pageFrame).withExactBottomLeadingSuppression(first.suppressExactBottomLeading)
                .withStartingPageParity(first.startingPageParity)
                .withContinuationLayout(margins, bands, opening.size.takeIf { margins != null || bands != null })
                .withPageMarginChanges(marginChanges)
        }

        fun balancedColumnSequence(start: Int): PdfPageSequence {
            val initial = ranges[start].first
            val closing = ranges[start + 1].first
            val first = parsedSequences[start]
            val last = parsedSequences[start + 1]
            source.current = closing
            activePart = "word/document.xml"
            val flow = requireNotNull(first.flow)
            val allowed = setOf("type", "pgSz", "pgMar", "cols", "docGrid")
            check(closing.elements().all { it.name.localPart in allowed } &&
                closing.one("pgMar")?.attributes == initial.one("pgMar")?.attributes &&
                closing.one("docGrid")?.attributes == initial.one("docGrid")?.attributes &&
                last.page == first.page && last.pageFrame == first.pageFrame &&
                last.numbering == PdfPageNumbering() && last.startingPageParity == null &&
                flow.firstPageBands == null && flow.evenPageBands == null,
                "Balanced columns require matching page geometry and inherited page bands")
            val mark = first.blocks.lastOrNull() as? PdfParagraph
            val saved = ranges[start].second.last()
            check(mark != null && saved in sectionEnds && saved.elements().singleOrNull()?.name == QName(word, "pPr") &&
                unprintedBand(listOf(mark), allowOutlineMetadata = true) && mark.endDestinations.isEmpty() &&
                mark.background == null && (mark.borders == null || mark.borders == PdfParagraphBorders()) &&
                mark.pageOffset == null && !mark.format.pageBreakBefore,
                "Balanced columns require an unprinted closing section mark")
            val body = first.blocks.dropLast(1)
            val tail = withoutClosingMarkBeforeNextPage(last.blocks, start + 1)
            check(body.isNotEmpty() && tail.isNotEmpty(), "Balanced columns require body paragraphs before and after the return")
            val layout = requireNotNull(first.bodyColumns).copy(endBlockIndex = body.size, balance = true)
            return PdfPageSequence(first.page, body + tail, flow, first.numbering)
                .withPageFrame(first.pageFrame).withExactBottomLeadingSuppression(first.suppressExactBottomLeading)
                .withStartingPageParity(first.startingPageParity).withBodyColumns(layout)
        }

        fun returningColumnSequence(start: Int): PdfPageSequence {
            val sources = ranges.subList(start, start + 3)
            val group = parsedSequences.subList(start, start + 3)
            val middleSource = sources[1].first
            source.current = middleSource.one("cols") ?: middleSource
            activePart = "word/document.xml"
            val (first, middle, last) = group
            val allowed = setOf("type", "pgSz", "pgMar", "docGrid", "cols", "pgBorders", "pgNumType",
                "headerReference", "footerReference")
            val initial = sources.first().first
            val grid = initial.one("docGrid")?.attributes
            val references = setOf("headerReference", "footerReference")
            check(sources.all { (section, _) ->
                section.elements().all { it.name.localPart in allowed } && section.one("docGrid")?.attributes == grid &&
                    section.elements().filter { it.name.localPart in references }.all { ref ->
                        initial.elements().any { it.name == ref.name && it.attributes == ref.attributes }
                    }
            } && group.all { it.page.width == first.page.width && it.page.height == first.page.height &&
                it.page.margins.left == first.page.margins.left && it.page.margins.right == first.page.margins.right &&
                it.pageFrame == first.pageFrame &&
                it.flow?.let { flow -> flow.firstPageBands == null && flow.evenPageBands == null } == true } &&
                first.pageFrame?.display in setOf(null, PdfPageFrameDisplay.ALL) &&
                group.drop(1).all { it.numbering == PdfPageNumbering() && it.startingPageParity == null },
                "Returning from continuous columns requires matching page geometry, borders, and inherited page bands")
            fun ordinaryBandParagraph(paragraph: PdfParagraph): Boolean = paragraph.runs.all { run ->
                run is PdfTextRun || run is PdfTab || run is PdfLineBreak || run is PdfPageNumber || run is PdfPageCount
            }
            val bands = listOfNotNull(first.flow?.header, first.flow?.footer)
            check(bands.all { band -> band.blocks.all { block ->
                when (block) {
                    is PdfParagraph -> ordinaryBandParagraph(block)
                    is PdfTextBox -> block.anchor == PdfBoxAnchor.PAGE && block.wrap == PdfBoxWrap.NONE &&
                        block.autoFit == null && block.rotation == 0f && block.anchorParagraphId == null &&
                        block.paragraphs.all(::ordinaryBandParagraph)
                    else -> false
                }
            } }, "Continuous columns require ordinary text or fixed page-relative text frames in page bands")
            val columns = middle.bodyColumns?.takeIf { it.firstWidth != null }
                ?: reject("Returning to full width is qualified for explicitly sized columns with one manual break")
            check(first.bodyColumns == null && last.bodyColumns == null &&
                sources.take(2).all { it.second.last() in blankColumnSectionMarks },
                "A continuous column region requires unprinted section marks at both boundaries")
            val prefix = first.blocks.dropLast(1)
            val body = middle.blocks.dropLast(1)
            val tail = withoutClosingMarkBeforeNextPage(last.blocks, start + 2)
            val leadingArtwork = tail.takeWhile { block ->
                block is PdfTextBox && block.anchorParagraphId == null && block.anchor == PdfBoxAnchor.PAGE &&
                    block.wrap == PdfBoxWrap.NONE && block.autoFit == null && block.backgroundPath != null &&
                    block.drawingOrder != null
            }.filterIsInstance<PdfTextBox>()
            val tailOwner = tail.getOrNull(leadingArtwork.size) as? PdfParagraph
            val tailOwnerId = tailOwner?.semantics?.id
            val ownedTail = if (leadingArtwork.isNotEmpty() && tailOwner != null && tailOwnerId != null &&
                tailOwner.runs.none { it is PdfPageBreak }) {
                leadingArtwork.map { it.withAnchorParagraph(tailOwnerId) } + tail.drop(leadingArtwork.size)
            } else tail
            val columnOwners = body.filterIsInstance<PdfParagraph>().mapNotNull { it.semantics?.id }.toSet()
            val tailOwners = ownedTail.filterIsInstance<PdfParagraph>().mapNotNull { it.semantics?.id }.toSet()
            val fixedColumnFrame: (PdfTextBox) -> Boolean = { frame ->
                frame.anchorParagraphId in columnOwners &&
                    (frame.anchor == PdfBoxAnchor.PARAGRAPH || frame.anchor == PdfBoxAnchor.PAGE && frame.backgroundPath != null) &&
                    frame.wrap == PdfBoxWrap.NONE && frame.autoFit == null && frame.drawingOrder != null
            }
            check(unprintedBand(listOf(first.blocks.last(), middle.blocks.last()), allowOutlineMetadata = true) &&
                prefix.isNotEmpty() && body.isNotEmpty() && last.blocks.isNotEmpty() &&
                (prefix + body).all { block ->
                    when (block) {
                        is PdfParagraph -> !block.format.keepWithNext && block.background == null && block.borders == null &&
                            block.lines.isEmpty() && block.pageOffset == null && block.contents == null
                        is PdfTextBox -> fixedColumnFrame(block)
                        else -> false
                    }
                } && prefix.filterIsInstance<PdfParagraph>().all { it.anchoredImages.isEmpty() } &&
                prefix.none { it is PdfTextBox } &&
                ownedTail.all { block ->
                    when (block) {
                        is PdfParagraph -> block.pageOffset == null && block.contents == null
                        is PdfTextBox -> block.anchorParagraphId in tailOwners && block.wrap == PdfBoxWrap.NONE &&
                            block.autoFit == null && block.drawingOrder != null
                        else -> false
                    }
                } &&
                body.filterIsInstance<PdfParagraph>().flatMap { it.runs }.filterIsInstance<PdfPageBreak>()
                    .singleOrNull()?.advancesColumn == true,
                "A continuous column region requires ordinary paragraphs and one manual column break")
            // The first section supplies the bands on the physical page shared by the column region.
            val closing = sources.last().first.one("pgMar")
            val opening = initial.one("pgMar")
            val changesFollowingBands = (first.flow?.header != null && opening?.value("header") != closing?.value("header")) ||
                (first.flow?.footer != null && opening?.value("footer") != closing?.value("footer"))
            return PdfPageSequence(first.page, prefix + body + ownedTail, first.flow, first.numbering)
                .withPageFrame(first.pageFrame).withExactBottomLeadingSuppression(first.suppressExactBottomLeading)
                .withStartingPageParity(first.startingPageParity)
                .withBodyColumns(columns.copy(firstBlockIndex = prefix.size,
                    endBlockIndex = (prefix.size + body.size).takeIf { ownedTail.isNotEmpty() },
                    keepFollowingBlocksOnSamePage = ownedTail.isNotEmpty() && changesFollowingBands))
                .withContinuationMargins(last.page.margins.takeIf { it != first.page.margins })
        }

        fun continuousTailSequence(start: Int): PdfPageSequence {
            val initialSection = ranges[start].first
            val tailSection = ranges[start + 1].first
            source.current = tailSection.one("cols") ?: initialSection.one("cols") ?: tailSection
            activePart = "word/document.xml"
            val first = parsedSequences[start]
            val tail = parsedSequences[start + 1]
            if (start == 0 && equivalentContinuousTail) return fullWidthContinuousSequence(start)
            check(first.bodyColumns == null, "A continuous section after existing columns is not qualified")
            val allowed = setOf("type", "pgSz", "pgMar", "docGrid", "headerReference", "footerReference")
            val firstGrid = initialSection.one("docGrid")
            val lastGrid = tailSection.one("docGrid")
            val left = tail.page.margins.left - first.page.margins.left
            val right = tail.page.margins.right - first.page.margins.right
            val columnPolicy = tail.bodyColumns
            val acceptedProperties = if (columnPolicy == null) allowed else allowed + setOf("cols", "titlePg")
            check(tailSection.elements().all { it.name.localPart in acceptedProperties } &&
                first.page.width == tail.page.width && first.page.height == tail.page.height &&
                (columnPolicy != null || first.page.margins.top == tail.page.margins.top &&
                    tail.page.margins.bottom >= first.page.margins.bottom) &&
                firstGrid?.attributes == lastGrid?.attributes && left >= 0f && right >= 0f,
                "A terminal continuous section requires matching paper, top margin and line grid with a contained text area")
            val following = if (columnPolicy != null) {
                val finalTitlePage = tailSection.one("titlePg")?.let(::pageToggle) == true
                val initialTitlePage = initialSection.one("titlePg")?.let(::pageToggle) == true
                val sameBandMargins = listOf("header", "footer").all { name ->
                    initialSection.one("pgMar")?.value(name) == tailSection.one("pgMar")?.value(name)
                }
                check(left == 0f && right == 0f && finalTitlePage == initialTitlePage && sameBandMargins,
                    "Continuous columns require unchanged horizontal margins and page-band variants")
                for (reference in tailSection.elements().filter { it.name.localPart in setOf("headerReference", "footerReference") }) {
                    source.current = reference
                    check(initialSection.elements().any { it.name == reference.name && it.attributes == reference.attributes },
                        "Continuous columns cannot change a page-band reference")
                }
                withoutClosingMarkBeforeNextPage(tail.blocks, start + 1).ifEmpty { tail.blocks }
            } else tail.blocks.map { block ->
                val paragraph = block as? PdfParagraph ?: reject("A terminal continuous section supports ordinary paragraphs only")
                val ordinary = paragraph.runs.all { it is PdfTextRun || it is PdfLineBreak }
                val clearTabs = !ordinary && paragraph.format.tabs?.stops.orEmpty().all { it.leader == PdfTabLeader.NONE } &&
                    paragraph.runs.all { run ->
                        val style = when (run) {
                            is PdfTab -> run.style.takeIf { run.navigation == null }
                            is PdfTextRun -> run.style.takeIf { run.text.isBlank() && run.navigation == null }
                            else -> null
                        }
                        style != null && !style.underline && !style.strikethrough && style.background == null && style.runBorder == null
                    }
                check((ordinary || clearTabs) &&
                    !paragraph.format.pageBreakBefore &&
                    paragraph.listLabel == null && paragraph.contents == null && paragraph.pageOffset == null &&
                    paragraph.lines.isEmpty() && paragraph.anchoredImages.isEmpty() && paragraph.borders == null,
                    "A terminal continuous section supports ordinary paragraphs only")
                paragraph.copy(format = paragraph.format.copy(leftIndent = paragraph.format.leftIndent + left,
                    rightIndent = paragraph.format.rightIndent + right))
            }
            val trailingBlock = first.blocks.lastOrNull() as? PdfParagraph
            val blankSectionMark = columnPolicy != null && ranges[start].second.last() in blankColumnSectionMarks &&
                trailingBlock?.let { mark ->
                    unprintedBand(listOf(mark), allowOutlineMetadata = true) && !mark.format.pageBreakBefore &&
                        mark.background == null && mark.endDestinations.isEmpty() && mark.runs.none { run ->
                            run is PdfTextRun && (run.style.background != null || run.style.runBorder != null)
                        }
                } == true
            val prefix = if (blankSectionMark) first.blocks.dropLast(1) else first.blocks
            // Until the continuation crosses a page boundary, Word keeps the preceding section's page bands.
            return PdfPageSequence(first.page, prefix + following, first.flow, first.numbering)
                .withPageFrame(first.pageFrame).withExactBottomLeadingSuppression(first.suppressExactBottomLeading)
                .withStartingPageParity(first.startingPageParity).withBodyColumns(columnPolicy?.copy(firstBlockIndex = prefix.size))
                .withContinuationMargins(tail.page.margins.takeIf { columnPolicy != null && it != first.page.margins })
        }

        fun successiveColumnSequence(indices: IntRange): PdfPageSequence {
            val first = parsedSequences[indices.first]
            val opening = ranges[indices.first].first
            val tail = parsedSequences[indices.last]
            val balancedTail = indices.first in balancedColumnTails
            val tailSection = ranges[indices.last].first
            val deferredFullWidthMargins = !balancedTail && tail.bodyColumns == null &&
                parsedSequences[indices.last - 1].bodyColumns != null && tail.page.margins != first.page.margins &&
                kotlin.math.abs(tail.page.margins.left - first.page.margins.left) <= .051f &&
                kotlin.math.abs(tail.page.margins.right - first.page.margins.right) <= .051f &&
                (indices.first until indices.last).all { parsedSequences[it].page.margins == first.page.margins } &&
                listOf("header", "footer").all { name -> opening.one("pgMar")?.value(name) == tailSection.one("pgMar")?.value(name) }
            val references = setOf("headerReference", "footerReference")
            val settings = setOf("type", "pgSz", "pgMar", "docGrid", "cols", "pgBorders", "pgNumType") + references
            val blocks = mutableListOf<PdfBlock>()
            val columns = mutableListOf<PdfBodyColumns>()
            for (index in indices) {
                val (section, saved) = ranges[index]
                val sequence = parsedSequences[index]
                source.current = section.one("cols") ?: section
                activePart = "word/document.xml"
                val paper = sequence.page
                val flow = requireNotNull(sequence.flow)
                val (left, right) = first.page.margins.let { it.left to it.right }
                val finalBalancedRegion = balancedTail && index == indices.last
                val changesHorizontalMargins = paper.margins.left != left || paper.margins.right != right
                val terminalMargins = finalBalancedRegion && first.pageFrame == null &&
                    first.flow?.header == null && first.flow?.footer == null && flow.header == null && flow.footer == null
                check(section.elements().all { it.name.localPart in settings } &&
                    section.one("docGrid")?.attributes == opening.one("docGrid")?.attributes &&
                    section.elements().filter { it.name.localPart in references }.all { ref ->
                        opening.elements().any { it.name == ref.name && it.attributes == ref.attributes }
                    } && paper.width == first.page.width && paper.height == first.page.height &&
                    (!changesHorizontalMargins || terminalMargins || deferredFullWidthMargins && index == indices.last) &&
                    sequence.pageFrame == first.pageFrame &&
                    (!balancedTail || paper.margins == first.page.margins || terminalMargins) &&
                    flow.firstPageBands == null && flow.evenPageBands == null &&
                    (index == indices.first || (balancedTail || deferredFullWidthMargins || paper.margins == tail.page.margins) &&
                        sequence.numbering == PdfPageNumbering() &&
                        sequence.startingPageParity == null),
                    "Successive continuous columns require compatible page geometry and inherited page bands")
                val content = if (index == indices.last) withoutClosingMarkBeforeNextPage(sequence.blocks, index) else {
                    val mark = sequence.blocks.lastOrNull() as? PdfParagraph
                    check(saved.last() in blankColumnSectionMarks && mark != null &&
                        unprintedBand(listOf(mark), allowOutlineMetadata = true) && mark.background == null &&
                        mark.endDestinations.isEmpty() && !mark.format.pageBreakBefore,
                        "Successive continuous columns require unprinted section marks")
                    sequence.blocks.dropLast(1)
                }
                check(content.isNotEmpty(), "Successive continuous column sections require printable body blocks")
                sequence.bodyColumns?.let { layout ->
                    val storedBreaks = content.filterIsInstance<PdfParagraph>().sumOf { paragraph ->
                        paragraph.runs.count { it is PdfPageBreak && it.advancesColumn }
                    }
                    columns += if (balancedTail && index == indices.first) {
                        check(layout.firstWidth == null && storedBreaks == 0,
                            "A balanced opening column region requires equal widths without manual column breaks")
                        layout.copy(firstBlockIndex = blocks.size, endBlockIndex = blocks.size + content.size, balance = true)
                    } else if (finalBalancedRegion) {
                        layout.copy(firstBlockIndex = blocks.size,
                            leftMargin = paper.margins.left.takeIf { changesHorizontalMargins },
                            rightMargin = paper.margins.right.takeIf { changesHorizontalMargins })
                    } else {
                        check(layout.firstWidth != null && storedBreaks == 1,
                            "A bounded unequal column region requires one stored column break")
                        layout.copy(firstBlockIndex = blocks.size, endBlockIndex = blocks.size + content.size)
                    }
                }
                blocks += content
            }
            // Horizontal margins follow the column region on the shared page. Vertical margins
            // follow that section only once a new physical page begins.
            val continuationMargins = tail.page.margins.copy(left = first.page.margins.left, right = first.page.margins.right)
                .takeIf { it != first.page.margins }
            val continuationStart = if (continuationMargins == null) null else when {
                deferredFullWidthMargins -> columns.lastOrNull()?.endBlockIndex
                balancedTail -> columns.lastOrNull()?.firstBlockIndex
                else -> null
            }
            return PdfPageSequence(first.page, blocks, first.flow, first.numbering)
                .withPageFrame(first.pageFrame).withExactBottomLeadingSuppression(first.suppressExactBottomLeading)
                .withStartingPageParity(first.startingPageParity).withBodyColumnRegions(columns)
                .withContinuationMargins(continuationMargins, continuationStart)
        }

        val sequences = if (samePageTail) listOf(continuousTailSequence(0))
        else parsedSequences.mapIndexedNotNull { index, sequence ->
            when (index) {
                in chainedFullWidth -> chainedFullWidthSequence(chainedFullWidth.getValue(index))
                in fullWidthContinuousStarts -> fullWidthContinuousSequence(index)
                in balancedColumnStarts -> balancedColumnSequence(index)
                in successiveColumns -> successiveColumnSequence(successiveColumns.getValue(index))
                in columnReturns -> returningColumnSequence(index)
                in columnTails -> continuousTailSequence(index)
                in returnContinuationIndices, in tailContinuationIndices, in successiveContinuations,
                in balancedContinuations, in fullWidthContinuations, in chainedContinuations -> null
                else -> sequence
            }
        }
        val notes = sourceNotes.readDefinitions { node, kind, label ->
            val name = NativeDocxNotes.kindName(kind) + "s.xml"
            activePart = "word/$name"
            children(node, setOf("p"))
            registerNeighbors(node)
            val ownRelations = parts["word/_rels/$name.rels"]?.let { readRelations(xml.read(it)) } ?: emptyMap()
            currentNoteKind = kind
            currentNoteLabel = label
            try { node.elements().map { readParagraph(it, ownRelations) } }
            finally {
                currentNoteKind = null
                currentNoteLabel = null
            }
        }
        if ((samePageTail || columnReturns.isNotEmpty() || columnTails.isNotEmpty() || successiveColumns.isNotEmpty() ||
                balancedColumnStarts.isNotEmpty() || fullWidthContinuousStarts.isNotEmpty()) && notes.isNotEmpty()) {
            source.current = finalSection
            activePart = "word/document.xml"
            reject("Notes in a terminal continuous section document are not qualified")
        }
        formatting.suppressTopSpacing?.let { option ->
            fun hasConstrainedLineHeight(block: PdfBlock): Boolean {
                context.checkActive()
                return when (block) {
                    is PdfParagraph -> block.format.exactLineHeight != null || block.minimumLineHeight != null
                    is PdfTable -> block.rows.any { row -> row.cells.any { cell -> cell.blocks.any(::hasConstrainedLineHeight) } }
                    is PdfTextBox -> block.inlineParagraph?.let(::hasConstrainedLineHeight) == true ||
                        block.paragraphs.any(::hasConstrainedLineHeight)
                    is PdfImage -> false
                }
            }

            if (notes.isNotEmpty() || sequences.any { sequence -> sequence.blocks.any(::hasConstrainedLineHeight) }) {
                activePart = "word/settings.xml"
                source.current = option
                reject("First-line spacing suppression with exact or minimum line heights or notes is not qualified")
            }
        }
        if (notes.isNotEmpty() && formatting.suppressBottomSpacing) {
            source.current = body
            activePart = "word/document.xml"
            reject("Exact bottom line spacing with notes is not qualified")
        }
        if (notes.isNotEmpty() && ranges.any { (section, _) ->
                section.one("pgMar")?.let { verticalPageMargin(it, "bottom") < 0f } == true
            }) reject("A fixed bottom page margin with notes is not qualified")
        if (notes.isNotEmpty() && sequences.size > 1) {
            source.current = body
            activePart = "word/document.xml"
            check(notes.all { it.kind == PdfNoteKind.FOOTNOTE }, "Endnotes require one paginated section")
            for ((section, _) in ranges) {
                val policy = section.one("footnotePr") ?: continue
                source.current = policy
                val restart = policy.one("numRestart")
                check(restart != null && policy.elements().singleOrNull() === restart,
                    "Multiple sections require the same document-wide footnote policy")
                NativeDocxNotes.properties(policy, PdfNoteKind.FOOTNOTE, noteNumbering.getValue(PdfNoteKind.FOOTNOTE), ::reject)
            }
        }
        if (missingContentsStyles.isNotEmpty()) {
            val used = mutableSetOf<Int>()
            fun collect(block: PdfBlock) {
                context.checkActive()
                when (block) {
                    is PdfParagraph -> block.semantics?.level?.let { used += it }
                    is PdfTextBox -> {
                        block.leadingTable?.let(::collect)
                        block.paragraphs.forEach(::collect)
                    }
                    is PdfTable -> block.rows.forEach { row -> row.cells.forEach { cell -> cell.blocks.forEach(::collect) } }
                    is PdfImage -> Unit
                }
            }
            for (sequence in sequences) {
                sequence.blocks.forEach(::collect)
                val flowed = sequence.flow
                val pageBands = listOfNotNull(flowed?.header, flowed?.footer, flowed?.firstPageBands?.header,
                    flowed?.firstPageBands?.footer, flowed?.evenPageBands?.header, flowed?.evenPageBands?.footer)
                pageBands.forEach { it.blocks.forEach(::collect) }
            }
            notes.forEach { it.paragraphs.forEach(::collect) }
            for ((node, missing) in missingContentsStyles) {
                source.current = node
                activePart = provenance[node] ?: "word/document.xml"
                check(missing.none { it in used }, "Explicit contents paragraph styles are required for used outline levels")
            }
        }
        check(openBookmarks.isEmpty(), "Unclosed bookmarks")
        val targets = textReferences.map { name ->
            source.current = textReferenceSources.getValue(name)
            activePart = provenance[source.current] ?: activePart
            check(name !in blockBoundaryTextRanges, "Text references to block-level bookmark ends are not qualified")
            check(name !in crossParagraphBookmarks, "Text references across paragraphs are not qualified")
            PdfReferenceTarget(name, bookmarkRuns[name] ?: reject("Unknown text reference range"))
        }
        val printableSequences = if (customContents.isEmpty()) sequences else {
            fun paragraphs(block: PdfBlock): Sequence<PdfParagraph> = when (block) {
                is PdfParagraph -> sequenceOf(block)
                is PdfImage -> emptySequence()
                is PdfTextBox -> block.paragraphs.asSequence() + (block.leadingTable?.let(::paragraphs) ?: emptySequence())
                is PdfTable -> block.rows.asSequence().flatMap { row -> row.cells.asSequence() }
                    .flatMap { cell -> cell.blocks.asSequence().flatMap(::paragraphs) }
            }

            val bodyParagraphs = sequences.flatMap { it.blocks.filterIsInstance<PdfParagraph>() }
            val nested = sequences.asSequence().flatMap { it.blocks.asSequence() }
                .filterNot { it is PdfParagraph }.flatMap(::paragraphs).toList()
            val markers = bodyParagraphs.mapNotNull { it.semantics?.id }.toSet()

            for ((id, selection) in customContents) {
                source.current = selection.field
                activePart = provenance[selection.field] ?: "word/document.xml"
                check(id in markers, "Explicit contents fields require an ordinary body paragraph")
            }

            sequences.map { sequence ->
                val blocks = sequence.blocks.map blockMap@{ block ->
                    val contentsParagraph = block as? PdfParagraph ?: return@blockMap block
                    val selection = customContents[contentsParagraph.semantics?.id] ?: return@blockMap block
                    source.current = selection.field
                    activePart = provenance[selection.field] ?: "word/document.xml"
                    fun level(paragraph: PdfParagraph): Int? {
                        // Word omits empty headings from the contents, including headings that only carry a break.
                        if (paragraph.listLabel?.value?.text.isNullOrBlank() && paragraph.anchoredImages.isEmpty() && paragraph.runs.all { run ->
                                run is PdfLineBreak || run is PdfPageBreak || run is PdfTextRun && run.text.isBlank()
                            }) return null
                        val paragraphId = paragraph.semantics?.id
                        // Word uses the style's outline level in the TOC even when the paragraph overrides it.
                        val outlineLevel = if (selection.distinguishDirectOutlines) {
                            styleOutlines[paragraphId] ?: directOutlines[paragraphId].takeIf { selection.includeDirectOutlines }
                        } else paragraph.semantics?.level
                        if (outlineLevel != null && selection.outline?.contains(outlineLevel) == true) return outlineLevel
                        return selection.styles[paragraphStyles[paragraphId]]
                    }
                    check(nested.none { level(it) != null }, "Explicit contents entries in tables or frames are not qualified")
                    val entries = bodyParagraphs.mapNotNull { paragraph ->
                        context.checkActive()
                        val id = requireNotNull(paragraph.semantics).id
                        if (paragraph.contents != null) return@mapNotNull null
                        level(paragraph)?.let { id to it }
                    }.toMap()
                    val contents = requireNotNull(contentsParagraph.contents)
                    check(entries.values.all { level -> contents.levels.any { it.level == level } },
                        "Explicit contents paragraph styles are required for selected entries")
                    check(entries.isNotEmpty(), "No body paragraphs match the contents style selection")
                    contentsParagraph.copy(contents = contents.withEntryLevels(entries))
                }
                PdfPageSequence(sequence.page, blocks, sequence.flow, sequence.numbering).withPageFrame(sequence.pageFrame)
                    .withExactBottomLeadingSuppression(sequence.suppressExactBottomLeading).withStartingPageParity(sequence.startingPageParity)
                    .withBodyColumnRegions(sequence.bodyColumnRegions)
                    .withContinuationLayout(sequence.continuationMargins, sequence.continuationBands, sequence.continuationStartBlock)
                    .withPageMarginChanges(sequence.pageMarginChanges)
            }
        }
        val pageBudget = when {
            samePageTail && !equivalentContinuousTail && sequences.single().bodyColumns == null -> 1
            sequences.size == 1 -> sequences.single().flow?.maxPages ?: 1
            else -> 32
        }
        return PdfDocument(printableSequences, pageBudget, targets, notes)
    }

    private data class HebrewFace(val family: String? = null, val size: Float? = null,
                                  val bold: Boolean = false, val italic: Boolean = false)

    private enum class ScriptAlignment { SUPERSCRIPT, SUBSCRIPT }

    private data class Face(val family: String? = null, val size: Float? = null, val bold: Boolean = false,
        val italic: Boolean = false, val color: PdfColor = PdfColor(0, 0, 0), val languageTag: String? = null, val rtl: Boolean? = null,
        val underline: Boolean = false, val script: ScriptAlignment? = null, val strikethrough: Boolean = false,
        val kerningThreshold: Float = 0f, val standardLigatures: Boolean = false, val openType: Boolean = false, val highAnsiFamily: String? = null, val characterSpacing: Float = 0f,
        val highlight: PdfColor? = null, val shading: PdfColor? = null, val automaticColor: Boolean = true,
        val paragraphBackground: PdfColor? = null, val horizontalScale: Float = 1f, val capitals: Boolean = false, val smallCaps: Boolean = false,
        val underlineColor: PdfColor? = null, val thickUnderline: Boolean = false,
        val underlinePattern: PdfUnderlinePattern = PdfUnderlinePattern.SOLID, val verticalPosition: Float = 0f,
        val hebrewLanguageTag: String? = null, val hebrewFace: HebrewFace = HebrewFace(),
        val runBorder: PdfRunBorder? = null, val noProof: Boolean = false, val eastAsianFamily: String? = null,
        val eastAsianLanguageTag: String? = null)

    private fun externalHyperlink(address: String, anchor: String?): PdfLink.External {
        if (anchor.isNullOrEmpty() || '#' in address) return PdfLink.External(address)
        check(anchor.length <= 2_048 && anchor.none { it.isISOControl() }, "Invalid hyperlink fragment")
        // Word combines the relationship address with a separately stored fragment. Keep escapes already present in Word.
        val encoded = java.net.URI(null, null, anchor).toASCIIString().drop(1)
            .replace(Regex("%25(?=[0-9A-Fa-f]{2})"), "%")
        return PdfLink.External("$address#$encoded")
    }

    private fun validatedExternalLink(address: String): PdfLink.External = try {
        PdfLink.External(address)
    } catch (invalid: IllegalArgumentException) {
        reject(when (invalid.message) {
            "Unsupported link scheme" -> "Unsupported hyperlink scheme; use HTTP, HTTPS, mailto or tel"
            "Invalid telephone link" -> "Invalid telephone hyperlink"
            "Invalid link authority" -> "Invalid hyperlink authority"
            "Encoded link URI exceeds the limit" -> "Encoded hyperlink exceeds the length limit"
            else -> "Invalid hyperlink URI"
        })
    }

    private fun fontRunsBound(condition: Boolean) {
        check(condition, "Mixed font selection exceeds the paragraph run limit")
    }

    private fun qualifiesAnsiKerning(runs: List<PdfInline>, label: PdfListLabel?, contents: PdfContents?): Boolean {
        val windowsAnsi = java.nio.charset.Charset.forName("windows-1252").newEncoder()
        fun supported(style: PdfTextStyle, text: String? = null): Boolean = when (style.fontFeatures.kerning) {
            PdfKerning.NONE -> true
            PdfKerning.PAIRS -> text != null && windowsAnsi.canEncode(text)
            PdfKerning.OPENTYPE -> false
        }

        return (label == null || supported(label.style, label.value.text)) &&
            contents?.levels.orEmpty().all { supported(it.style) } && runs.all { run ->
                when (run) {
                    is PdfTextRun -> supported(run.style, run.text)
                    is PdfReferenceField -> supported(run.style, "0".takeIf { run.kind != PdfReferenceKind.TEXT })
                    is PdfPageField -> supported(run.style, "0")
                    is PdfSequenceField -> supported(run.style, "0")
                    is PdfNoteCall -> supported(run.style)
                    is PdfNoteLabel -> supported(run.style)
                    else -> true
                }
            }
    }

    private fun String?.isModernGerman(): Boolean = equals("de-DE", ignoreCase = true) || equals("de", ignoreCase = true)

    private fun couldRequireAutomaticHyphenation(content: List<PdfInline>, label: PdfListLabel?, contents: PdfContents?): Boolean {
        fun hasLetters(text: String) = text.codePoints().anyMatch(Character::isLetter)
        return contents != null || label?.value?.text?.let(::hasLetters) == true || content.any { element ->
            when (element) {
                is PdfTextRun -> hasLetters(element.text)
                is PdfTab, is PdfLineBreak, is PdfPageBreak, is PdfImageRun, is PdfInlineVector,
                is PdfPageField, is PdfNoteCall, is PdfNoteLabel -> false
                else -> true
            }
        }
    }

    private fun mixedFonts(face: Face) = face.highAnsiFamily != null && !face.family.equals(face.highAnsiFamily, true)

    private fun roundedSquareRuns(text: String, body: PdfTextStyle, fallback: String, remaining: Int): List<Pair<String, PdfTextStyle>> = buildList {
        val symbol = body.copy(fontId = fallback)

        fun span(from: Int, until: Int, style: PdfTextStyle) {
            if (from == until) return
            fontRunsBound(size < remaining)
            add(text.substring(from, until) to style)
        }

        var start = 0
        for (index in text.indices) if (text[index] == '\u25A2') {
            context.checkActive()
            span(start, index, body)
            span(index, index + 1, symbol)
            start = index + 1
        }
        span(start, text.length, body)
    }

    private fun textStyle(face: Face): PdfTextStyle {
        val nominal = face.size ?: reject("Missing font size")
        val family = face.family ?: reject("Text requires a font family from its run, style or document defaults")
        val script = face.script
        if (script != null) check(face.verticalPosition == 0f,
            "Cannot combine Word baseline positioning with ${script.name.lowercase(java.util.Locale.ROOT)}")
        val size = if (script != null) kotlin.math.round(nominal * 1.3f) / 2 else nominal
        val baseline = when (script) {
            ScriptAlignment.SUPERSCRIPT -> nominal - size
            // Word scales both forms alike and lowers subscripts by a smaller, font-dependent amount.
            ScriptAlignment.SUBSCRIPT -> -nominal * .075f
            null -> face.verticalPosition
        }
        check(!face.thickUnderline || size in 8f..20f, "Thick underlines require text from 8 to 20 points")
        val kern = if (face.kerningThreshold > 0 && size >= face.kerningThreshold)
            if (face.openType) PdfKerning.OPENTYPE else PdfKerning.PAIRS else PdfKerning.NONE
        val background = face.highlight ?: face.shading
        // Word's automatic ink follows shading, even when a highlight visually overrides that shading.
        val color = if (face.automaticColor) WordRunBackground.automaticForeground(face.shading ?: face.paragraphBackground) else face.color
        // Word adds balanced line leading to MS Gothic even for text in the Latin font slot.
        val extraLeading = if (WordEastAsianFontSelection.isGothic(family) && script == null && size in 8f..20f)
            size * .296f else 0f
        return PdfTextStyle(fontId(family, face.bold, face.italic), size, color, face.languageTag, face.underline, baseline, face.strikethrough)
            .withFontFeatures(PdfFontFeatures(kern, face.standardLigatures && face.openType))
            .withSyntheticBold(syntheticBold(family, face.bold, face.italic))
            .withCharacterSpacing(face.characterSpacing)
            .withBackground(background)
            .withHorizontalScale(face.horizontalScale)
            .withAdditionalLineLeading(extraLeading)
            .withUnderlineColor(face.underlineColor)
            .withThickUnderline(face.thickUnderline)
            .withUnderlinePattern(face.underlinePattern)
            .withRunBorder(face.runBorder)
    }

    private val underscoredLocale = Regex("[A-Za-z]{2,3}_[A-Za-z]{2}")

    private fun isValidScriptFont(value: String): Boolean = value.isNotBlank() && value.length <= 128 && value.none(Char::isISOControl)

    private fun runProperties(property: XmlElement?, initial: Face, themeFonts: Map<String, String>,
        themeColors: WordThemeColors, characterBase: Face?, ordinaryLatinOnly: Boolean, hasHebrew: Boolean,
        allowVisibleBorder: Boolean, customEastAsianLanguage: String?, hasEastAsianScript: Boolean,
        allowEastAsianHint: Boolean, allowRedundantEastAsianLanguage: Boolean, dormantTableEastAsianAlias: Boolean,
        dormantTableEastAsianLanguage: Boolean): Face {
        if (property == null) return initial
        val word14 = "http://schemas.microsoft.com/office/word/2010/wordml"
        children(property, setOf("rStyle", "rFonts", "sz", "b", "i", "color", "lang", "szCs", "bCs", "iCs", "rtl", "u", "vertAlign", "position", "vanish", "webHidden", "strike", "kern", "spacing", "dstrike", "w", "highlight", "shd", "caps", "smallCaps", "bdr"), setOf(word14 to "ligatures", WordTextOutline.NS to "textOutline"))
        property.elements().singleOrNull { it.name.namespaceURI == WordTextOutline.NS && it.name.localPart == "textOutline" }?.let {
            WordTextOutline.requireInactive(it) { origin, message -> source.current = origin; reject(message) }
        }
        var result = initial
        property.one("bdr")?.let { node ->
            result = result.copy(runBorder = WordInactiveRunProperties.runBorder(node, allowVisibleBorder) { origin, message ->
                source.current = origin
                reject(message)
            })
        }
        property.one("highlight")?.let { node ->
            result = result.copy(highlight = WordRunBackground.highlight(node) { origin, message -> source.current = origin; reject(message) })
        }
        property.one("shd")?.let { node ->
            val fill = themeColors.runFill(node)
            if (node.value("val") != "nil") result = result.copy(shading = fill)
        }
        for (node in listOf("dstrike").mapNotNull { property.one(it) }) {
            WordInactiveRunProperties.requireInactive(node) { origin, message -> source.current = origin; reject(message) }
        }
        property.one("w")?.let { node ->
            result = result.copy(horizontalScale = WordInactiveRunProperties.horizontalScale(node) { origin, message -> source.current = origin; reject(message) })
        }
        property.one("spacing")?.let { node ->
            result = result.copy(characterSpacing = WordRunSpacing.read(node) { origin, message -> source.current = origin; reject(message) })
        }
        property.one("kern")?.let {
            attributes(it, setOf("val")); children(it, emptySet())
            check(it.children.filterIsInstance<XmlText>().all { text -> text.text.isBlank() }, "Invalid kerning setting")
            val threshold = number(it.value("val")) / 2
            check(threshold <= 1638f, "Invalid kerning threshold")
            result = result.copy(kerningThreshold = threshold)
        }
        property.elements().singleOrNull { it.name.namespaceURI == word14 && it.name.localPart == "ligatures" }?.let { feature ->
            source.current = feature
            check(feature.elements().isEmpty() && feature.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                feature.attributes.keys.all { it.namespaceURI == word14 && it.localPart == "val" }, "Invalid OpenType ligature setting")
            val value = feature.attribute(word14, "val")
            check(value in setOf("none", "standard", "standardContextual"), "Only standard and standard-contextual OpenType ligatures are qualified")
            result = result.copy(standardLigatures = value != "none")
        }
        property.one("position")?.let { node ->
            result = result.copy(verticalPosition = WordInactiveRunProperties.baselinePosition(node) { origin, message ->
                source.current = origin
                reject(message)
            })
        }
        property.one("vertAlign")?.let {
            attributes(it, setOf("val")); children(it, emptySet())
            val alignment = when (it.value("val")) {
                "baseline" -> null
                "superscript" -> ScriptAlignment.SUPERSCRIPT
                "subscript" -> ScriptAlignment.SUBSCRIPT
                else -> reject("Unsupported Word run vertical alignment")
            }
            result = result.copy(script = alignment)
        }
        property.one("numPr")?.let { node ->
            attributes(node, emptySet()); children(node, setOf("numId", "ilvl")); check(node.elements().isNotEmpty(), "Empty numbering reference")
            node.elements().forEach { leaf -> attributes(leaf, setOf("val")); check(leaf.elements().isEmpty(), "Invalid numbering reference"); check(number(leaf.value("val")) <= if (leaf.name.localPart == "ilvl") 8 else 1_000_000, "Numbering reference exceeds bounds") }
        }
        property.one("rFonts")?.let {
            val fontAttributes = setOf("ascii", "hAnsi", "asciiTheme", "hAnsiTheme", "cs", "eastAsia", "eastAsiaTheme", "hint")
            attributes(it, if (hasHebrew) fontAttributes + "cstheme" else fontAttributes)
            val hint = it.value("hint")
            val ordinaryLatinHint = ordinaryLatinOnly && hint in setOf("cs", "eastAsia") &&
                initial.rtl != true && property.one("rtl") == null && !initial.capitals && !initial.smallCaps &&
                property.one("caps") == null && property.one("smallCaps") == null
            val explicitComplexHint = hasHebrew && hint == "cs" && property.one("rtl")?.let { direction ->
                direction.value("val") in setOf(null, "true", "1", "on")
            } == true
            val ordinaryEastAsianHint = allowEastAsianHint && hint == "eastAsia" && initial.rtl != true &&
                property.one("rtl") == null && !initial.capitals && !initial.smallCaps &&
                property.one("caps") == null && property.one("smallCaps") == null
            check(hint in setOf(null, "default") || ordinaryLatinHint || explicitComplexHint || ordinaryEastAsianHint,
                "Non-default font hints require qualified horizontal text or an explicit Hebrew direction")

            fun family(name: String): String? = it.value(name + "Theme")?.let { key ->
                val kind = when (key) {
                    "majorAscii", "majorHAnsi" -> "major"
                    "minorAscii", "minorHAnsi" -> "minor"
                    "majorBidi", "minorBidi", "majorEastAsia", "minorEastAsia" -> key
                    else -> reject("Unsupported theme font role")
                }
                themeFonts[kind] ?: reject("Unresolved theme font")
            } ?: it.value(name) ?: if (name == "hAnsi") initial.highAnsiFamily ?: initial.family else initial.family

            val family = family("ascii") ?: reject("Explicit Latin font required")
            val highAnsi = family("hAnsi") ?: reject("Explicit high-ANSI font required")
            check(family.isNotBlank() && highAnsi.isNotBlank(), "Empty Latin font family")
            val complexFamily = it.value("cstheme")?.let { role ->
                check(role in setOf("majorBidi", "minorBidi"), "Unsupported complex-script theme font role")
                themeFonts[role] ?: reject("Unresolved complex-script theme font")
            } ?: it.value("cs")
            if (!ordinaryLatinHint) {
                check(complexFamily == null || complexFamily == family || hasHebrew && isValidScriptFont(complexFamily),
                    "Separate complex-script font faces are outside this proof")
                val eastAsian = it.value("eastAsiaTheme")?.takeUnless { dormantTableEastAsianAlias }?.let { role ->
                    val themeRole = when {
                        role in setOf("majorEastAsia", "minorEastAsia") -> role
                        hasHebrew && role in setOf("majorHAnsi", "minorHAnsi") -> role.removeSuffix("HAnsi")
                        else -> reject("Unsupported East Asian theme font role")
                    }
                    themeFonts[themeRole] ?: reject("Unresolved East Asian theme font")
                } ?: it.value("eastAsia")
                check(eastAsian == null || isValidScriptFont(eastAsian), "Invalid East Asian font family")
                if (eastAsian != null) result = result.copy(eastAsianFamily = eastAsian.takeUnless { name -> name == family })
            }
            result = result.copy(family = family, highAnsiFamily = highAnsi)
            complexFamily?.takeIf { hasHebrew && isValidScriptFont(it) }?.let { scriptFamily ->
                result = result.copy(hebrewFace = result.hebrewFace.copy(family = scriptFamily))
            }
        }
        property.one("lang")?.let {
            val eastAsianLanguage = it.value("eastAsia")
            val redundantEastAsianLanguage = allowRedundantEastAsianLanguage &&
                eastAsianLanguage?.lowercase() in setOf("en-us", "en-gb") && eastAsianLanguage.equals(it.value("val"), ignoreCase = true)
            attributes(it, when {
                hasHebrew -> setOf("val", "bidi", "eastAsia")
                customEastAsianLanguage != null || hasEastAsianScript || redundantEastAsianLanguage ||
                    dormantTableEastAsianLanguage -> setOf("val", "eastAsia")
                else -> setOf("val")
            })
            check(it.elements().isEmpty() && it.children.filterIsInstance<XmlText>().all { text -> text.text.isBlank() }, "Invalid run language")
            it.value("bidi")?.let { language ->
                check(language.equals("he", ignoreCase = true) || language.equals("he-IL", ignoreCase = true),
                    "Only Hebrew complex-script language metadata is qualified")
                result = result.copy(hebrewLanguageTag = if (language.length == 2) "he" else "he-IL")
            }
            // Some Hebrew Word documents save the inherited bidi locale in the unused East Asian slot.
            val dormantHebrewAlias = hasHebrew && !hasEastAsianScript && result.hebrewLanguageTag != null &&
                eastAsianLanguage.equals(result.hebrewLanguageTag, ignoreCase = true)
            eastAsianLanguage?.takeUnless { dormantTableEastAsianLanguage || dormantHebrewAlias }?.let { language ->
                val locale = when (language.lowercase()) {
                    "zh-cn" -> "zh-CN"
                    "zh-tw" -> "zh-TW"
                    "zh-hk" -> "zh-HK"
                    "ja-jp" -> "ja-JP"
                    else -> null
                }
                if (hasEastAsianScript && locale != null) result = result.copy(eastAsianLanguageTag = locale)
                else check(language.isNotBlank() && language.equals(it.value("val"), ignoreCase = true) &&
                    (hasHebrew || redundantEastAsianLanguage || language.equals(customEastAsianLanguage, ignoreCase = true)),
                    "Separate East Asian run language metadata is outside this proof")
            }
            it.value("val")?.let { language ->
                // Word's no-proofing marker clears the inherited language and its casing rules.
                val resolved = when {
                    language.equals("x-none", ignoreCase = true) -> null
                    language.equals("es-ES_tradnl", ignoreCase = true) -> "es-ES-u-co-trad"
                    underscoredLocale.matches(language) -> language.replace('_', '-')
                    else -> language
                }
                PdfTextStyle("regular", 11f, languageTag = resolved)
                result = result.copy(languageTag = resolved)
            }
        }
        property.one("sz")?.let { result = result.copy(size = number(it.value("val")) / 2) }

        fun enabled(node: XmlElement): Boolean = when (node.value("val")) { null, "true", "1", "on" -> true; "false", "0", "off" -> false; else -> reject("Invalid toggle") }

        // Hidden runs were removed from the private DOCX intermediary using resolved Word hidden-text formatting.
        for (name in listOf("vanish", "webHidden")) property.one(name)?.let {
            attributes(it, setOf("val")); children(it, emptySet()); enabled(it)
        }
        property.one("rtl")?.let { attributes(it, setOf("val")); check(it.elements().isEmpty(), "Invalid run direction"); result = result.copy(rtl = enabled(it)) }
        property.one("smallCaps")?.let { node ->
            val small = WordCapitalization.enabled(node) { origin, message -> source.current = origin; reject(message) }
            result = result.copy(smallCaps = characterBase?.smallCaps?.xor(small) ?: small)
        }
        property.one("caps")?.let {
            val caps = WordCapitalization.enabled(it) { origin, message -> source.current = origin; reject(message) }
            result = result.copy(capitals = characterBase?.capitals?.xor(caps) ?: caps)
        }
        property.one("b")?.let { result = result.copy(bold = enabled(it)) }
        property.one("i")?.let { result = result.copy(italic = enabled(it)) }
        property.one("strike")?.let {
            attributes(it, setOf("val")); children(it, emptySet()); result = result.copy(strikethrough = enabled(it))
        }
        property.one("u")?.let {
            attributes(it, setOf("val", "color")); children(it, emptySet())
            val kind = it.value("val")
            check(kind in setOf(null, "single", "thick", "dotted", "none"), "Unsupported run underline pattern")
            val color = themeColors.explicitUnderlineColor(it)
            result = result.copy(underline = kind != "none", underlineColor = color.takeUnless { kind == "none" },
                thickUnderline = kind == "thick",
                underlinePattern = if (kind == "dotted") PdfUnderlinePattern.DOTTED else PdfUnderlinePattern.SOLID)
        }
        property.one("szCs")?.let {
            attributes(it, setOf("val")); children(it, emptySet())
            check(it.children.filterIsInstance<XmlText>().all { text -> text.text.isBlank() }, "Invalid complex-script font size")
            val points = number(it.value("val")) / 2
            check(points in 1f..200f, "Invalid complex-script font size")
            check(hasHebrew || points == result.size, "Separate complex-script sizes are not qualified")
            if (hasHebrew) result = result.copy(hebrewFace = result.hebrewFace.copy(size = points))
        }
        property.one("bCs")?.let {
            attributes(it, setOf("val"))
            val bold = enabled(it)
            check(it.elements().isEmpty() && bold == result.bold, "Separate complex-script weight is not qualified")
            if (hasHebrew) result = result.copy(hebrewFace = result.hebrewFace.copy(bold = bold))
        }
        property.one("iCs")?.let {
            attributes(it, setOf("val"))
            val italic = enabled(it)
            check(it.elements().isEmpty() && italic == result.italic, "Separate complex-script slant is not qualified")
            if (hasHebrew) result = result.copy(hebrewFace = result.hebrewFace.copy(italic = italic))
        }
        property.one("color")?.let {
            result = result.copy(color = themeColors.resolve(it), automaticColor = it.value("val") == "auto" && it.value("themeColor") in setOf(null, "none"))
        }
        return result
    }

    private data class Geometry(val before: Float = 0f, val after: Float = 0f, val line: Float? = null,
        val minimum: Float? = null,
        val overflowPunctuation: Boolean? = null, val suppressAutoHyphens: Boolean = false,
        val autoBefore: Boolean = false, val autoAfter: Boolean = false,
        val mirror: Boolean = false,
        val background: PdfColor? = null,
        val alignment: PdfAlignment = PdfAlignment.LEFT, val left: Float = 0f, val right: Float = 0f, val first: Float = 0f,
        val keepWithNext: Boolean = false, val keepLines: Boolean = false, val widowControl: Boolean = true, val pageBreakBefore: Boolean = false, val outline: Int? = null, val listTab: Float? = null, val tabStops: List<PdfTabStop> = emptyList(), val automatic: PdfAutomaticLineSpacing? = PdfAutomaticLineSpacing(), val contextual: Boolean = false, val direction: PdfTextDirection? = null, val borders: PdfParagraphBorders? = null,
        val beforeLines: Float? = null, val afterLines: Float? = null, val textAlignment: XmlElement? = null,
        val snapToGrid: Boolean = true, val kinsoku: Boolean? = null, val wordWrap: XmlElement? = null)

    private fun paragraphProperties(property: XmlElement, initial: Geometry, themeColors: WordThemeColors,
        allowsBodyOutline: Boolean, allowCharacterIndent: Boolean = false): Geometry {
        NativeCellPagination.validateProperties(property) { node, message ->
            source.current = node
            activePart = provenance[node] ?: activePart
            reject(message)
        }
        children(property, setOf("pStyle", "bidi", "contextualSpacing", "spacing", "jc", "ind", "rPr", "mirrorIndents", "widowControl", "keepNext", "keepLines", "pageBreakBefore", "numPr", "outlineLvl", "tabs", "pBdr", "overflowPunct", "suppressAutoHyphens", "shd", "textAlignment", "framePr", "suppressOverlap", "snapToGrid", "kinsoku", "wordWrap"))
        var result = initial
        property.one("shd")?.let { node ->
            val fill = themeColors.runFill(node)
            if (node.value("val") != "nil") result = result.copy(background = fill)
        }
        property.one("pBdr")?.let { result = result.copy(borders = lineReader.borders(it, result.borders, themeColors)) }

        fun flag(node: XmlElement): Boolean {
            attributes(node, setOf("val"))
            return when (node.value("val")) { null, "true", "1", "on" -> true; "false", "0", "off" -> false; else -> reject("Invalid paragraph toggle") }
        }

        property.one("kinsoku")?.let { node ->
            children(node, emptySet())
            check(node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }, "Invalid paragraph line-breaking preference")
            result = result.copy(kinsoku = flag(node))
        }
        property.one("snapToGrid")?.let { result = result.copy(snapToGrid = flag(it)) }
        property.one("bidi")?.let { check(it.elements().isEmpty(), "Invalid paragraph direction"); result = result.copy(direction = if (flag(it)) PdfTextDirection.RIGHT_TO_LEFT else PdfTextDirection.LEFT_TO_RIGHT) }
        for (name in listOf("overflowPunct", "suppressAutoHyphens")) property.one(name)?.let {
            children(it, emptySet())
            check(it.children.filterIsInstance<XmlText>().all { text -> text.text.isBlank() }, "Invalid paragraph line-breaking preference")
            val enabled = flag(it)
            result = if (name == "overflowPunct") result.copy(overflowPunctuation = enabled) else result.copy(suppressAutoHyphens = enabled)
        }
        property.one("wordWrap")?.let { node ->
            source.current = node
            activePart = provenance[node] ?: activePart
            children(node, emptySet())
            check(node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }, "Invalid word wrapping preference")
            flag(node)
            result = result.copy(wordWrap = node)
        }
        property.one("outlineLvl")?.let {
            attributes(it, setOf("val"))
            children(it, emptySet())
            check(it.children.filterIsInstance<XmlText>().all { text -> text.text.isBlank() }, "Invalid outline level")
            val level = it.value("val")?.toIntOrNull()?.takeIf { raw -> raw in 0..9 } ?: reject("Unsupported outline level")
            if (level == 9 && !allowsBodyOutline) reject("Direct body outline overrides are not qualified")
            result = result.copy(outline = level.takeUnless { raw -> raw == 9 })
        }
        property.one("tabs")?.let { tabs ->
            children(tabs, setOf("tab"))
            val merged = result.tabStops.associateBy { it.position }.toMutableMap()
            val positions = mutableSetOf<Float>()
            var numTab = result.listTab
            for (tab in tabs.elements()) {
                attributes(tab, setOf("val", "pos", "leader"))
                check(tab.elements().isEmpty() && tab.children.filterIsInstance<XmlText>().all { it.text.isBlank() }, "Invalid tab stop")
                val position = tab.value("pos")?.toIntOrNull()?.takeIf { it in -288_000..288_000 } ?: reject("Invalid tab position")
                val pos = position / 20f
                check(positions.add(pos), "Duplicate source tab position")
                if (pos < 0f) {
                    check(tab.value("val") in setOf("left", "clear") && tab.value("leader") in setOf(null, "none"),
                        "Only negative left tab stops without leaders and negative clear stops are qualified")
                    continue
                }
                if (tab.value("val") == "clear") { merged.remove(pos); if (numTab == pos) numTab = null; continue }
                val kind = when (tab.value("val")) {
                    "left", "num" -> PdfTabAlignment.LEFT; "right" -> PdfTabAlignment.RIGHT
                    "center" -> PdfTabAlignment.CENTER; "decimal" -> PdfTabAlignment.DECIMAL
                    else -> reject("Unsupported tab alignment")
                }
                val leader = when (tab.value("leader") ?: "none") {
                    "none" -> PdfTabLeader.NONE; "dot" -> PdfTabLeader.DOT; "hyphen" -> PdfTabLeader.HYPHEN; "underscore" -> PdfTabLeader.UNDERSCORE
                    else -> reject("Unsupported tab leader")
                }
                merged[pos] = PdfTabStop(pos, kind, leader)
                // An ordinary paragraph can still use this stop as a left tab; only lists use it for their label.
                if (tab.value("val") == "num") numTab = pos
            }
            result = result.copy(listTab = numTab, tabStops = merged.values.sortedBy { it.position })
        }
        property.one("keepNext")?.let { result = result.copy(keepWithNext = flag(it)) }
        property.one("keepLines")?.let { result = result.copy(keepLines = flag(it)) }
        property.one("widowControl")?.let { result = result.copy(widowControl = flag(it)) }
        property.one("pageBreakBefore")?.let { result = result.copy(pageBreakBefore = flag(it)) }
        property.one("contextualSpacing")?.let { result = result.copy(contextual = flag(it)) }
        property.one("textAlignment")?.let { node ->
            attributes(node, setOf("val"))
            children(node, emptySet())
            val value = node.value("val")
            check(value in setOf("auto", "baseline", "top", "center", "bottom"), "Unsupported effective paragraph text alignment")
            result = result.copy(textAlignment = node.takeUnless { value == "auto" || value == "baseline" })
        }
        property.one("mirrorIndents")?.let { check(it.elements().isEmpty(), "Invalid mirrored indentation"); result = result.copy(mirror = flag(it)) }
        property.one("spacing")?.let {
            attributes(it, setOf("before", "after", "line", "lineRule", "beforeAutospacing", "afterAutospacing", "beforeLines", "afterLines"))
            check(it.elements().isEmpty() && it.children.filterIsInstance<XmlText>().all { text -> text.text.isBlank() }, "Invalid paragraph spacing")

            fun auto(name: String, inherited: Boolean): Boolean = when (it.value(name)) {
                null -> inherited; "true", "1", "on" -> true; "false", "0", "off" -> false
                else -> reject("Invalid automatic paragraph spacing")
            }

            result = result.copy(autoBefore = auto("beforeAutospacing", result.autoBefore), autoAfter = auto("afterAutospacing", result.autoAfter))
            val line = it.value("line")
            // A rule without a measurement does not replace the inherited physical line box.
            when (it.value("lineRule") ?: "auto") {
                "exact" -> if (line != null) result = result.copy(line = twips(line), automatic = null, minimum = null)
                "auto" -> if (line != null) result = result.copy(line = null, automatic = PdfAutomaticLineSpacing(number(line) / 240f), minimum = null)
                "atLeast" -> if (line != null) {
                    val floor = twips(line)
                    result = if (floor == 0f)
                        result.copy(line = null, automatic = PdfAutomaticLineSpacing(1f), minimum = null)
                    else result.copy(line = null, automatic = null, minimum = floor)
                }
                else -> reject("Unsupported line spacing policy")
            }
            fun inLines(name: String, inherited: Float?): Float? {
                val value = it.value(name) ?: return inherited
                return WordNumericSpellings.spacingInLineUnits(it, value) { node, message ->
                    source.current = node
                    reject(message)
                }.takeIf { points -> points > 0f }
            }

            result = result.copy(before = it.value("before")?.let(::twips) ?: result.before,
                after = it.value("after")?.let(::twips) ?: result.after,
                beforeLines = inLines("beforeLines", result.beforeLines), afterLines = inLines("afterLines", result.afterLines))
        }
        property.one("jc")?.let { result = result.copy(alignment = when (it.value("val")) {
            "left" -> PdfAlignment.LEFT; "center" -> PdfAlignment.CENTER; "right" -> PdfAlignment.RIGHT; "both" -> PdfAlignment.JUSTIFY; else -> reject("Unsupported alignment")
        }) }
        return property.one("ind")?.let { paragraphIndentation(it, result, allowCharacterIndent) } ?: result
    }

    private fun paragraphIndentation(node: XmlElement, initial: Geometry, allowCharacterIndent: Boolean = false): Geometry {
        val physical = setOf("left", "right", "firstLine", "hanging")
        attributes(node, if (allowCharacterIndent) physical + characterIndentAttributes else physical)
        return initial.copy(left = node.value("left")?.let { indentation(node, "left", true) } ?: initial.left,
            right = node.value("right")?.let { indentation(node, "right", true) } ?: initial.right,
            first = node.value("hanging")?.let { -indentation(node, "hanging", false) }
                ?: node.value("firstLine")?.let { indentation(node, "firstLine", false) } ?: initial.first)
    }

    private data class ResolvedPicture(val image: PdfImage, val blankRight: Float, val blankBottom: Float)

    private fun image(node: XmlElement, relations: Map<String, String>, parts: Map<String, ByteArray>, theme: WordThemeColors,
                      useUniformOuterExtent: Boolean = false, renderedSize: Pair<Float, Float>? = null,
                      containTransform: Boolean = false): ResolvedPicture {
        source.current = node

        fun at(element: XmlElement, condition: Boolean, message: String) {
            source.current = element
            check(condition, message)
            source.current = node
        }

        fun imageAttributes(element: XmlElement, accepted: (javax.xml.namespace.QName, String) -> Boolean) {
            val unsupported = element.attributes.filterNot { (name, value) -> accepted(name, value) }.keys
            if (unsupported.isNotEmpty()) {
                source.current = element
                val name = unsupported.first().localPart.take(64)
                throw source.failure("Unsupported drawing attribute: ${element.name.localPart.take(64)}/@$name", activePart)
                    .also { it.unsupportedAttributes = unsupported }
            }
        }

        check(node.elements().size == 1, "Unsupported drawing")
        val inline = node.elements().single()
        check(inline.name.namespaceURI == wp && inline.name.localPart == "inline", "Only inline images are supported")
        if (inline.descendants().any { it.name.namespaceURI == "http://schemas.microsoft.com/office/word/2010/wordprocessingShape" &&
                it.name.localPart == "txbx" }) {
            source.current = node
            reject("Inline text frames require a dedicated body paragraph")
        }
        // Saved text-wrap distances are inactive for an inline picture. Effect extents still reserve space.
        imageAttributes(inline, WordInlineImagePadding::validInlineWrapDistance)
        val preferredSvg = inline.descendants().singleOrNull { it.name.namespaceURI == drawing && it.name.localPart == "blip" }?.let { element ->
            val reference = WordPictureMetadata.svgReference(element) { invalid, message -> source.current = invalid; reject(message) }
                ?: return@let null
            source.current = element
            val fallback = relations[element.attribute(rel, "embed")]
            check(fallback != null && fallback.startsWith("media/") && !fallback.endsWith(".svg", true) &&
                "word/$fallback" in parts, "Missing raster fallback for embedded SVG")
            val target = relations[reference.relationship]
            check(target != null && target.startsWith("media/") && target.endsWith(".svg", true) &&
                "word/$target" in parts, "Missing embedded SVG picture")
            reference.consume(element)
            requireNotNull(target)
        }
        WordPictureMetadata.normalize(inline) { invalid, message -> source.current = invalid; reject(message) }
        val blip = inline.descendants().singleOrNull { it.name.namespaceURI == drawing && it.name.localPart == "blip" }
            ?: reject("Missing image relationship")
        val duotone = WordPictureDuotone.read(blip, theme) { invalid, message ->
            source.current = invalid
            reject(message)
        }
        val qualifiedEffectElements = if (duotone == null) emptySet() else blip.elements().single().descendants().toSet()
        val allowed = mapOf(wp to setOf("inline", "extent", "effectExtent", "docPr", "cNvGraphicFramePr"), drawing to setOf("graphic", "graphicData", "graphicFrameLocks", "blip", "srcRect", "stretch", "fillRect", "xfrm", "off", "ext", "prstGeom", "avLst"),
            picture to setOf("pic", "nvPicPr", "cNvPr", "cNvPicPr", "blipFill", "spPr"))
        inline.descendants().firstOrNull { it !in qualifiedEffectElements && it.name.localPart !in (allowed[it.name.namespaceURI] ?: emptySet()) }?.let { unsupported ->
            source.current = unsupported
            val child = unsupported.elements().firstOrNull()?.name?.localPart?.take(64)
            val construct = unsupported.name.localPart.take(64) + (child?.let { "/$it" } ?: "")
            reject("Unsupported drawing element: $construct")
        }
        inline.descendants().filter { it.name.namespaceURI == drawing && it.name.localPart == "graphicFrameLocks" }.forEach { locks ->
            imageAttributes(locks) { name, value -> name.namespaceURI.isEmpty() && name.localPart == "noChangeAspect" && value in setOf("1", "true") }
            at(locks, locks.elements().isEmpty(), "Unsupported image editing lock content")
        }
        inline.elements().filter { it.name.namespaceURI == wp && it.name.localPart == "effectExtent" }.forEach { effect ->
            WordInlineImagePadding.read(effect) { origin, message -> source.current = origin; reject(message) }
        }
        val extent = inline.elements().singleOrNull { it.name.namespaceURI == wp && it.name.localPart == "extent" } ?: reject("Missing image extent")
        imageAttributes(blip) { name, value ->
            name.namespaceURI == rel && name.localPart == "embed" || WordPictureMetadata.compressionState(name, value)
        }
        source.current = blip
        val target = preferredSvg ?: relations[blip.attribute(rel, "embed")] ?: reject("Missing embedded image")
        at(blip, target.startsWith("media/"), "Invalid image relationship")
        if (duotone != null) at(blip, target.substringAfterLast('.').lowercase(java.util.Locale.ROOT) in setOf("png", "jpg", "jpeg"),
            "Picture color effects require an embedded PNG or JPEG")
        val transform = inline.descendants().singleOrNull { it.name.namespaceURI == drawing && it.name.localPart == "xfrm" } ?: reject("Missing image transform")
        imageAttributes(transform) { _, _ -> false }
        val offset = transform.elements().singleOrNull { it.name.localPart == "off" } ?: reject("Missing image offset")
        at(offset, offset.attribute("", "x") == "0" && offset.attribute("", "y") == "0", "Unsupported image offset")
        val transformedExtent = transform.elements().singleOrNull { it.name.localPart == "ext" } ?: reject("Missing picture extent")
        val expectedWidth = extent.attribute("", "cx")
        val expectedHeight = extent.attribute("", "cy")
        val innerWidth = transformedExtent.attribute("", "cx")
        val innerHeight = transformedExtent.attribute("", "cy")
        val sameExtent = innerWidth == expectedWidth && innerHeight == expectedHeight
        val fit = if (!sameExtent && containTransform && target.substringAfterLast('.').lowercase(java.util.Locale.ROOT) in setOf("png", "jpg", "jpeg", "emf", "wmf"))
            WordPictureTransform.fit(expectedWidth, expectedHeight, innerWidth, innerHeight) else null
        at(transformedExtent, sameExtent || fit != null ||
            useUniformOuterExtent && WordOuterPictureExtent.isUniform(expectedWidth, expectedHeight, innerWidth, innerHeight),
            "Nonmatching picture transforms are unsupported")
        val shape = inline.descendants().singleOrNull { it.name.localPart == "prstGeom" } ?: reject("Missing image geometry")
        at(shape, shape.attribute("", "prst") == "rect", "Unsupported image geometry: prstGeom/@prst")
        val blipFill = inline.descendants().singleOrNull { it.name.namespaceURI == picture && it.name.localPart == "blipFill" }
            ?: reject("Missing picture fill")
        WordPictureMetadata.requireFullStretch(blipFill) { invalid, message -> source.current = invalid; reject(message) }
        val crops = inline.descendants().filter { it.name.namespaceURI == drawing && it.name.localPart == "srcRect" }.toList()
        check(crops.size <= 1, "Duplicate image crop")
        val crop = crops.singleOrNull()
        if (crop != null) {
            imageAttributes(crop) { name, _ -> name.namespaceURI.isEmpty() && name.localPart in setOf("t", "r", "b", "l") }
            at(crop, crop.elements().isEmpty(), "Unsupported srcRect content")
        }

        fun fraction(side: String): Float {
            source.current = crop ?: node
            val value = crop?.attribute("", side) ?: return 0f
            val percentage = value.toIntOrNull()?.takeIf { it in -25_000..99_999 } ?: reject("Invalid image crop percentage")
            return percentage / 100_000f
        }

        source.current = extent
        val width = renderedSize?.first ?: fit?.width ?: number(extent.attribute("", "cx")) / 12700
        val height = renderedSize?.second ?: fit?.height ?: number(extent.attribute("", "cy")) / 12700
        source.current = blip
        val original = parts["word/$target"] ?: reject("Missing image bytes")
        val jpeg = if (target.endsWith(".jpg", true) || target.endsWith(".jpeg", true))
            jpegs.decode(original, "word/$target", allowPreservation = duotone == null) else null
        val pixels = if (target.endsWith(".emf", true)) try { metafiles.decode(original, width, height) }
        catch (error: dev.nuaforma.docx.pdf.adapters.nativeengine.emf.EmfFailure) {
            throw NativeDocxReadException(error.message ?: "Unsupported EMF image", "word/$target",
                dev.nuaforma.contracts.DocumentSourceContext((error.message ?: "Unsupported EMF image").take(256), null, "emf", ""))
        } else if (target.endsWith(".wmf", true)) try { metafiles.decodeWmf(original, width, height) }
        catch (error: dev.nuaforma.docx.pdf.adapters.nativeengine.emf.WmfFailure) {
            val message = error.message ?: "Unsupported WMF image"
            throw NativeDocxReadException(message, "word/$target",
                dev.nuaforma.contracts.DocumentSourceContext(message.take(256), null, "wmf", ""))
        } else if (target.endsWith(".svg", true)) svgPictures.getOrPut(target) {
            val image = WordSvgPicture.rasterize(original, context) { message ->
                throw NativeDocxReadException(message, "word/$target",
                    dev.nuaforma.contracts.DocumentSourceContext(message.take(256), null, "svg", ""))
            }
            svgPictureBytes += image.size
            NativeConversionBudget.SVG_IMAGES.check(context, svgPictureBytes, minOf(8_388_608L, context.limits.maxExpandedBytes))
            image
        } else jpeg?.bytes ?: original
        val sourceCrop = try {
            PdfImageCrop(fraction("t"), fraction("r"), fraction("b"), fraction("l"))
        } catch (_: IllegalArgumentException) {
            reject("Combined image crops remove the entire visible source")
        }
        jpeg?.normalizationFailure?.let { failure ->
            val image = try {
                pictureRasters.getOrPut(jpeg.bytes) { PdfImage.fromBaselineJfif(jpeg.bytes, width, height, sourceCrop) }
                    .withPlacement(width, height, sourceCrop)
            }
            catch (_: IllegalArgumentException) { throw failure }
            return ResolvedPicture(image, fit?.blankRight ?: 0f, fit?.blankBottom ?: 0f)
        }
        val colored = duotone?.let { effect ->
            duotonePictures.getOrPut(target to effect) {
                val mapped = effect.apply(pixels, context)
                duotonePictureBytes += mapped.size
                NativeConversionBudget.PICTURE_EFFECT_IMAGES.check(context, duotonePictureBytes, minOf(8_388_608L, context.limits.maxExpandedBytes))
                mapped
            }
        } ?: pixels
        val image = pictureRasters.getOrPut(colored) { PdfImage(colored, width, height, sourceCrop) }
            .withPlacement(width, height, sourceCrop)
        return ResolvedPicture(image, fit?.blankRight ?: 0f, fit?.blankBottom ?: 0f)
    }

    private fun unprintedBand(
        blocks: List<PdfBlock>,
        allowOutlineMetadata: Boolean = false,
        allowInlinePicture: Boolean = false,
        allowTerminalPageBreak: Boolean = false,
    ): Boolean = blocks.all { block ->
        block is PdfParagraph && block.borders == null && block.lines.isEmpty() && block.anchoredImages.isEmpty() &&
            block.contents == null && block.listLabel == null && (allowOutlineMetadata || block.format.outlineLevel == null) &&
            block.runs.withIndex().all { (index, inline) ->
                allowTerminalPageBreak && index == block.runs.lastIndex && inline is PdfPageBreak && !inline.advancesColumn ||
                    allowInlinePicture && inline is PdfImageRun ||
                    inline is PdfTextRun && inline.text.all { it == ' ' } && inline.navigation == null && inline.semantics == null &&
                    !inline.style.underline && !inline.style.strikethrough
            }
    }

    private fun hasMatchingSquareWrapDistances(wrap: XmlElement, anchor: XmlElement): Boolean =
        wrap.attributes.all { (key, value) -> key.namespaceURI.isEmpty() && (key.localPart == "wrapText" ||
            key.localPart in setOf("distT", "distB", "distL", "distR") && value == anchor.attribute("", key.localPart)) }

    private fun isPageNumberOnlyFooter(footer: PdfPageBand?): Boolean {
        val paragraphs = footer?.blocks?.filterIsInstance<PdfParagraph>() ?: return false
        return paragraphs.size in 1..2 && paragraphs.size == footer.blocks.size &&
            paragraphs.sumOf { it.runs.count { run -> run is PdfPageNumber } } == 1 &&
            paragraphs.all { paragraph ->
                paragraph.borders == null && paragraph.background == null && paragraph.lines.isEmpty() &&
                    paragraph.anchoredImages.isEmpty() && paragraph.endDestinations.isEmpty() &&
                    paragraph.runs.all { run -> run is PdfPageNumber ||
                        run is PdfTextRun && run.text.isBlank() && run.navigation == null &&
                        run.style.background == null && !run.style.underline && !run.style.strikethrough
                    }
            }
    }

    private fun isUnpaintedTableTerminator(paragraph: PdfParagraph, allowAutomaticSpacing: Boolean, ignoreSpacing: Boolean): Boolean {
        val format = paragraph.format
        val ordinarySpacing = format.exactLineHeight != null && paragraph.spaceAfter == 0f ||
            allowAutomaticSpacing && paragraph.minimumLineHeight == null && when (format.automaticLineSpacing?.multiple) {
                1f -> paragraph.spaceAfter == 0f
                1.15f -> paragraph.spaceAfter == 10f
                else -> false
            }
        return (ignoreSpacing || ordinarySpacing && paragraph.spaceBefore == 0f) &&
            !format.pageBreakBefore && !format.keepWithNext && !format.keepLines &&
            paragraph.format.leftIndent == 0f && paragraph.format.rightIndent == 0f && paragraph.format.firstLineIndent == 0f &&
            paragraph.pageOffset == null && paragraph.background == null && paragraph.endDestinations.isEmpty() && unprintedBand(listOf(paragraph)) &&
            paragraph.runs.none { (it as? PdfTextRun)?.style?.background != null }
    }

    private fun isShortFooterParagraph(paragraph: PdfParagraph): Boolean {
        val format = paragraph.format
        val multiplier = format.automaticLineSpacing?.multiple ?: return false
        return multiplier in 1f / 240f..14f / 240f && paragraph.minimumLineHeight == null &&
            paragraph.spaceBefore == 0f && paragraph.spaceAfter == 0f && paragraph.endDestinations.isEmpty() &&
            paragraph.pageOffset == null && !format.pageBreakBefore && !format.keepWithNext && !format.keepLines &&
            paragraph.runs.none { (it as? PdfTextRun)?.style?.background != null }
    }

    private fun isShortAbsoluteFooterHost(paragraph: PdfParagraph, frame: XmlElement): Boolean {
        if (!isShortFooterParagraph(paragraph)) return false
        val anchor = frame.elements().singleOrNull()?.takeIf { it.name.namespaceURI == wp && it.name.localPart == "anchor" } ?: return false
        return listOf("positionH", "positionV").all { axis ->
            anchor.elements().singleOrNull { it.name.namespaceURI == wp && it.name.localPart == axis }
                ?.attribute("", "relativeFrom") == "page"
        }
    }

    private val trashItem = Regex("\\[trash]/[0-9A-Fa-f]{4}\\.dat")

    private fun unpack(bytes: ByteArray): Map<String, ByteArray> {
        NativeConversionBudget.PREPARED_PACKAGE.check(context, bytes.size.toLong(), minOf(8_388_608L, context.limits.maxTemplateBytes))
        val parts = linkedMapOf<String, ByteArray>()
        var total = 0
        val totalLimit = minOf(8_388_608L, context.limits.maxExpandedBytes)
        val countLimit = minOf(256, context.limits.maxArchiveEntries).toLong()
        try {
            ZipInputStream(bytes.inputStream()).use { zip ->
                while (true) {
                    context.checkActive()
                    val entry = zip.nextEntry ?: break
                    NativeConversionBudget.PACKAGE_PART_COUNT.check(context, parts.size.toLong() + 1, countLimit)
                    check(entry.name !in parts && !entry.isDirectory, "Invalid or duplicate ZIP entries")
                    activePart = entry.name.take(256)
                    check(trashItem.matches(entry.name) || entry.name.matches(Regex("(?:\\[Content_Types]\\.xml|_rels/\\.rels|docMetadata/LabelInfo\\.xml|docProps/thumbnail\\.(?:jpeg|jpg|png|emf)|docProps/(?:app|core|custom)\\.xml|word/(?:(?:document|styles|stylesWithEffects|intelligence2|numbering|settings|footnotes|endnotes|fontTable|webSettings|comments(?:Extended|Ids|Extensible)?|people|(?:header|footer)[1-9][0-9]?)\\.xml|theme/theme1\\.xml|theme/_rels/theme1\\.xml\\.rels|_rels/(?:document|numbering|settings|footnotes|endnotes|fontTable|comments(?:Extended|Ids|Extensible)?|people|(?:header|footer)[1-9][0-9]?)\\.xml\\.rels|fonts/[A-Za-z0-9_.-]+\\.(?i:odttf|ttf)|media/[A-Za-z0-9_.-]+\\.(?i:png|emf|wmf|jpe?g|svg))|(?i:customXml)/(?:item(?:Props)?[1-9][0-9]?\\.xml|_rels/item[1-9][0-9]?\\.xml\\.rels))")), "Unsupported package part")
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        context.checkActive()
                        val read = zip.read(buffer)
                        if (read < 0) break
                        total += read
                        NativeConversionBudget.EXPANDED_PACKAGE.check(context, total.toLong(), totalLimit)
                        NativeConversionBudget.PACKAGE_PART_SIZE.check(context, output.size().toLong() + read, 4_194_304L)
                        output.write(buffer, 0, read)
                    }
                    parts[entry.name] = output.toByteArray()
                    zip.closeEntry()
                }
            }
        } catch (_: IOException) { reject("Malformed DOCX ZIP") }
        val trashNames = parts.keys.filter { trashItem.matches(it) }
        if (trashNames.isNotEmpty()) {
            val types = parse(parts["[Content_Types].xml"] ?: reject("Missing content types"), "[Content_Types].xml")
            for (node in types.elements()) {
                source.current = node
                val associated = node.name.namespaceURI == "http://schemas.openxmlformats.org/package/2006/content-types" &&
                    (node.name.localPart == "Default" && node.attribute("", "Extension")?.equals("dat", true) == true ||
                        node.name.localPart == "Override" && node.attribute("", "PartName")?.removePrefix("/") in trashNames)
                check(!associated, "Physical OOXML trash items must not have a content type")
            }
            trashNames.forEach(parts::remove)
        }
        return parts
    }

    private fun requireRelationships(root: XmlElement) {
        check(root.name.namespaceURI == relationships && root.name.localPart == "Relationships", "Invalid relationships")
        for (node in root.elements()) {
            source.current = node
            val mode = node.attribute("", "TargetMode")
            val relationship = node.name.namespaceURI == relationships && node.name.localPart == "Relationship"
            if (!relationship || mode != null && !(mode == "External" && node.attribute("", "Type") == "$rel/hyperlink")) {
                throw source.failure("External or invalid relationships are unsupported", activePart).also {
                    if (relationship && mode == "Internal") it.unsupportedAttributes = setOf(javax.xml.namespace.QName("TargetMode"))
                }
            }
        }
        source.current = root
    }

    private fun pageNumbering(section: XmlElement, possibleChapterLevels: () -> Set<Int>): PdfPageNumbering {
        val node = section.one("pgNumType") ?: return PdfPageNumbering()
        attributes(node, setOf("start", "fmt", "chapStyle", "chapSep")); children(node, emptySet())
        val format = when (node.value("fmt")) {
            null, "decimal" -> PdfNumberFormat.DECIMAL
            "lowerRoman" -> PdfNumberFormat.LOWER_ROMAN
            "upperRoman" -> PdfNumberFormat.UPPER_ROMAN
            else -> reject("Unsupported page-number format")
        }
        check(WordChapterPageMetadata.supportsSeparator(node.value("chapSep")), "Invalid page-number chapter separator")
        node.value("chapStyle")?.let { value ->
            val level = value.toIntOrNull()?.takeIf { it in 1..9 } ?: reject("Invalid page-number chapter heading level")
            check(level !in possibleChapterLevels(), "Active chapter prefixes in page numbers are unsupported")
        }
        val start = node.value("start")?.let { value -> value.toIntOrNull()?.takeIf { it in 0..9_999 } ?: reject("Invalid page-number start") }
        check(format == PdfNumberFormat.DECIMAL || start == null || start in 1..3999, "Invalid Roman page-number start")
        return PdfPageNumbering(start, format = format)
    }

    private fun pageToggle(node: XmlElement): Boolean {
        attributes(node, setOf("val")); children(node, emptySet())
        return when (node.value("val")) { null, "1", "true", "on" -> true; "0", "false", "off" -> false; else -> reject("Invalid page-policy toggle") }
    }

    private fun children(node: XmlElement, allowed: Set<String>, extensions: Set<Pair<String, String>> = emptySet()) {
        source.current = node
        activePart = provenance[node] ?: activePart
        node.elements().firstOrNull { (it.name.namespaceURI != word || it.name.localPart !in allowed) && (it.name.namespaceURI to it.name.localPart) !in extensions }?.let {
            source.current = it
            reject("Unsupported document feature")
        }
        check(node.elements().groupBy { it.name.localPart }.all { (name, values) -> name in setOf("r", "p", "style", "tbl", "tr", "tc", "tblStylePr", "fldSimple", "t", "tab", "br", "cr", "noBreakHyphen", "softHyphen", "headerReference", "footerReference", "hyperlink", "bookmarkStart", "bookmarkEnd") || values.size == 1 }, "Duplicate property")
    }

    private fun attributes(node: XmlElement, allowed: Set<String>) {
        source.current = node
        activePart = provenance[node] ?: activePart
        val unsupported = node.attributes.keys.filter { it.namespaceURI != word || it.localPart !in allowed }.toSet()
        if (unsupported.isNotEmpty()) throw source.failure("Unsupported formatting attribute", activePart).also { it.unsupportedAttributes = unsupported }
    }

    private fun XmlElement.one(name: String): XmlElement? = elements().singleOrNull { it.name.namespaceURI == word && it.name.localPart == name }

    private fun XmlElement.value(name: String) = attribute(word, name)

    private fun number(value: String?): Float = value?.toLongOrNull()?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toFloat() ?: reject("Invalid numeric property")

    private fun twips(value: String?): Float = number(value) / 20

    private fun verticalPageMargin(node: XmlElement, side: String): Float {
        source.current = node
        val signed = node.value(side)?.toLongOrNull()?.takeIf { it in -288_000L..Int.MAX_VALUE.toLong() }
            ?: reject("Invalid $side page margin")
        return signed.toFloat() / 20
    }

    private fun indentation(node: XmlElement, name: String, signed: Boolean): Float {
        source.current = node
        val value = node.value(name)?.toLongOrNull()?.takeIf { it in (if (signed) -288_000L else 0L)..288_000L }
        if (value == null) throw source.failure("Invalid indentation attribute $name", activePart).also {
            it.unsupportedAttributes = setOf(javax.xml.namespace.QName(word, name))
        }
        return value.toFloat() / 20
    }

    private fun color(value: String?): PdfColor {
        check(value != null && value.matches(Regex("[0-9A-Fa-f]{6}")), "Explicit RGB color required")
        return PdfColor(value!!.substring(0, 2).toInt(16), value.substring(2, 4).toInt(16), value.substring(4, 6).toInt(16))
    }

    private fun check(condition: Boolean, message: String) { if (!condition) reject(message) }

    private fun reject(message: String): Nothing = throw source.failure(message, activePart)

}

internal class NativeDocxReadException(message: String, val part: String,
    sourceContext: dev.nuaforma.contracts.DocumentSourceContext? = null,
    val documentLocation: String? = null, val location: String? = null) : IllegalArgumentException(message) {
    val sourceContext: dev.nuaforma.contracts.DocumentSourceContext = sourceContext
        ?: dev.nuaforma.contracts.DocumentSourceContext(message, null, null, "")
    var sourceRoute: List<Pair<javax.xml.namespace.QName, Int>> = emptyList()
    var unsupportedAttributes: Set<javax.xml.namespace.QName> = emptySet()
}
