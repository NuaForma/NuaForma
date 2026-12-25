package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.*
import dev.nuaforma.docx.DocxProvider
import dev.nuaforma.docx.DeploymentFonts
import dev.nuaforma.template.TemplatePipes
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReader
import dev.nuaforma.docx.pdf.adapters.nativeengine.NativeDocxReadException
import dev.nuaforma.docx.pdf.adapters.nativeengine.WordMarkupCompatibility
import dev.nuaforma.docx.pdf.adapters.nativeengine.WordVerdanaMissingSymbol
import dev.nuaforma.docx.pdf.internal.PdfOptions
import dev.nuaforma.docx.pdf.internal.PdfFontMetadata
import dev.nuaforma.pdf.*
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Locale

/** Native implementation shared by direct callers and the registered DOCX/PDF facade. */
class NativeDocxPdfProvider @JvmOverloads constructor(
    private val configuration: NativePdfConfiguration,
    pipes: List<ContentPipe> = emptyList(),
    private val valuePipes: TemplatePipes = TemplatePipes.discover(),
) :
    DocumentProvider, ProviderReadiness, FontCatalogProvider, ConformancePolicyProvider, TemplatePipeProvider, ContentPipeProvider, TemplateDiagnosticProvider, DocumentDiagnosticProvider, TemplateCleanupProvider {
    private val deploymentFonts = DeploymentFonts.configured()
    private val pipes = pipes.map { implementation ->
        val definition = implementation.definition
        object : ContentPipe {
            override val definition = definition
            override fun apply(value: Any?, arguments: List<Any?>, context: ContentPipeContext) = implementation.apply(value, arguments, context)
        }
    }
    private val docx = DocxProvider(deploymentFonts, this.pipes, valuePipes)

    override fun templatePipes(): List<TemplatePipeDefinition> = docx.templatePipes()
    override fun contentPipes(): List<ContentPipeDefinition> = docx.contentPipes().filter { it.name in setOf("image", "richText", "checkbox") }.map { definition ->
        ContentPipeDefinition(definition.name, definition.description, definition.arguments,
            definition.support + ContentPipeSupport(DocumentFormat.DOCX, DocumentFormat.PDF, PdfOutputProfile.entries.map { it.id }.toSet()),
            definition.nullBehavior, definition.contentTypes, definition.missingAsNull)
    } + pipes.map { it.definition }

    override fun fontCatalog(context: GenerationContext): FontCatalog {
        context.checkActive()
        return FontCatalog(configuration.fonts.map { AvailableFont(it.family, it.face, it.origin, it.resourceId) })
    }

    override fun conformancePolicies(): List<ConformancePolicy> = listOf(
        ConformancePolicy(DocumentFormat.PDF, setOf("pdfa-1b", "pdfa-2b", "pdfa-3b"), configuration.pdfaValidation))

    override fun capabilities(): ProviderCapabilities {
        val original = docx.capabilities()
        return ProviderCapabilities(setOf(DocumentFormat.DOCX), setOf(DocumentFormat.DOCX, DocumentFormat.PDF),
            outputOptions = original.outputOptions + (DocumentFormat.PDF to listOf(
                OptionDefinition("profile", OptionType.STRING, "Bounded native DOCX profile; archival output requires independent validation",
                    defaultValue = "pdfa-3b", allowedValues = PdfOutputProfile.entries.map { it.id }),
                OptionDefinition("version", OptionType.STRING, "1.4 for PDF/A-1b, otherwise 1.7; must match profile", allowedValues = listOf("1.4", "1.7")),
                OptionDefinition("fontMode", OptionType.STRING, "Fonts are always embedded for native PDF; supplied faces are checked", defaultValue = "preserve", allowedValues = listOf("preserve", "validate", "embed")),
                OptionDefinition("fonts", OptionType.ARRAY, "Private family/face/resource declarations"),
                OptionDefinition("wordFontAlternates", OptionType.BOOLEAN, "Allow a DOCX-saved alternate family when its primary family is unavailable", defaultValue = false))),
            generalOptions = original.generalOptions)
    }

    override fun availability(): ProviderAvailability = availability(GenerationContext())
    override fun availability(context: GenerationContext): ProviderAvailability {
        context.checkActive()
        try {
            val validator = configuration.validator ?: run {
                context.logging.operation("NATIVE_PDF_VALIDATOR_UNAVAILABLE", mapOf("reason" to "Configure the independent validator runtime"))
                return unavailable()
            }
            if (validator is PdfProcessValidator) {
                validator.verify(PdfRenderControl(checkpoint = Runnable { context.checkActive() }))
                context.logging.operation("NATIVE_PDF_VALIDATOR_READY", mapOf("runtime" to "java17"))
            }
            return ProviderAvailability(setOf(DocumentFormat.DOCX), setOf(DocumentFormat.DOCX, DocumentFormat.PDF))
        } catch (_: PdfRenderException) { context.checkActive(); return unavailable() }
    }
    private fun unavailable() = ProviderAvailability(setOf(DocumentFormat.DOCX), setOf(DocumentFormat.DOCX),
        listOf(Diagnostic(DiagnosticCodes.PROVIDER_UNAVAILABLE, RejectionReason.NATIVE_PDF_VALIDATOR_REQUIRED)))

    override fun assess(requirements: GenerationRequirements, context: GenerationContext): CapabilityAssessment {
        context.checkActive()
        val assessment = assess(requirements)
        if (assessment.status != AssessmentStatus.SUPPORTED || requirements.output.format == DocumentFormat.DOCX) return assessment
        val available = availability(context)
        return if (DocumentFormat.PDF in available.writeFormats) assessment else CapabilityAssessment(AssessmentStatus.UNAVAILABLE, available.diagnostics)
    }

    override fun assess(requirements: GenerationRequirements): CapabilityAssessment {
        if (requirements.output.format == DocumentFormat.DOCX) return docx.assess(requirements)
        if (requirements.output.format != DocumentFormat.PDF) return unsupported(DiagnosticCodes.UNSUPPORTED_OUTPUT, RejectionReason.THIS_PROVIDER_WRITES_DOCX_AND_PDF_ONLY)
        return try {
            val options = PdfOptions.read(requirements.output.options)
            if (options.paragraphDefaults != null || options.profile.id == "pdfa-1b" && requirements.options.watermark != null) {
                return unsupported(DiagnosticCodes.UNSUPPORTED_OPTION, RejectionReason.NATIVE_PDF_UNQUALIFIED_OPTION)
            }
            val delegate = docx.assess(GenerationRequirements(requirements.input, FormatRequest(DocumentFormat.DOCX, options.docxOptions), requirements.options))
            if (delegate.status != AssessmentStatus.SUPPORTED) return delegate
            if (configuration.validator == null) {
                CapabilityAssessment(AssessmentStatus.UNAVAILABLE, listOf(Diagnostic(DiagnosticCodes.PROVIDER_UNAVAILABLE, RejectionReason.NATIVE_PDF_VALIDATOR_REQUIRED)))
            } else CapabilityAssessment(AssessmentStatus.SUPPORTED)
        } catch (error: GenerationException) { CapabilityAssessment(AssessmentStatus.UNSUPPORTED, error.diagnostics) }
    }

    override fun diagnoseTemplate(request: GenerationRequest, output: OutputStream, context: GenerationContext): GenerationResult {
        if (context.logging.mode != LoggingMode.DEVELOPMENT) fail(DiagnosticCodes.UNSUPPORTED_OPTION, RejectionReason.TEMPLATE_DIAGNOSTICS_REQUIRE_DEVELOPMENT)
        val declared = capabilities().outputOptions[request.requirements.output.format].orEmpty().map { it.name }.toSet()
        if (request.requirements.output.options.keys.any { it !in declared } || request.requirements.options.extensions.isNotEmpty())
            fail(DiagnosticCodes.UNSUPPORTED_OPTION, RejectionReason.UNRECOGNIZED_PDF_OPTIONS)
        val options = request.requirements.output.options.filterKeys { it in setOf("fonts", "fontMode", "wordFontAlternates") } + ("profile" to "standard")
        val requirements = GenerationRequirements(request.requirements.input, FormatRequest(DocumentFormat.PDF, options),
            GenerationOptions(locale = request.requirements.options.locale, timeZone = request.requirements.options.timeZone))
        return render(GenerationRequest(request.template, requirements, request.data, request.resources), output, context, true)
    }

    override fun cleanTemplate(template: java.io.InputStream, output: OutputStream, context: GenerationContext): TemplateCleanupReport {
        if (context.logging.mode != LoggingMode.DEVELOPMENT) fail(DiagnosticCodes.UNSUPPORTED_OPTION, RejectionReason.TEMPLATE_DIAGNOSTICS_REQUIRE_DEVELOPMENT)
        if (!configuration.admission.tryAcquire()) fail(DiagnosticCodes.RESOURCE_LIMIT_EXCEEDED, RejectionReason.NATIVE_PDF_CAPACITY_EXHAUSTED)
        try {
            val source = BoundedBuffer(minOf(8_388_608L, context.limits.maxTemplateBytes), context, NativeConversionBudget.SOURCE_PACKAGE)
            val buffer = ByteArray(8192)
            while (true) {
                context.checkActive()
                val count = template.read(buffer)
                if (count < 0) break
                source.write(buffer, 0, count)
            }
            val result = dev.nuaforma.docx.pdf.adapters.nativeengine.NativeTemplateCleanup(context).clean(source.toByteArray())
            context.checkActive()
            NativeConversionBudget.OUTPUT_PACKAGE.check(context, result.first.size.toLong(), context.limits.maxOutputBytes)
            dev.nuaforma.docx.DocxDocuments.open(result.first.inputStream(), context).use { context.checkActive() }
            for (change in result.second.changes) {
                context.checkActive()
                context.logging.trace("TEMPLATE_CLEANUP_CHANGE", mapOf("part" to change.part, "action" to change.action.name,
                    "reason" to change.reason, "location" to change.location.orEmpty()))
            }
            output.write(result.first)
            return result.second
        } catch (error: NativeDocxReadException) {
            throw GenerationException(listOf(Diagnostic(DiagnosticCodes.UNSUPPORTED_INPUT, RejectionReason.NATIVE_DOCX_PROFILE_UNSUPPORTED,
                part = error.part, location = error.location).withSourceContext(error.sourceContext).withDocumentLocation(error.documentLocation)), error)
        } catch (_: IllegalArgumentException) {
            fail(DiagnosticCodes.UNSUPPORTED_INPUT, RejectionReason.NATIVE_DOCX_PROFILE_UNSUPPORTED)
        } finally { configuration.admission.release() }
    }

    override fun generate(request: GenerationRequest, output: OutputStream, context: GenerationContext): GenerationResult = render(request, output, context, false)

    override fun diagnoseDocument(request: GenerationRequest, output: OutputStream, context: GenerationContext, preview: Boolean): GenerationResult {
        if (context.logging.mode != LoggingMode.DEVELOPMENT) fail(DiagnosticCodes.UNSUPPORTED_OPTION, RejectionReason.TEMPLATE_DIAGNOSTICS_REQUIRE_DEVELOPMENT)
        val source = BoundedBuffer(context.limits.maxTemplateBytes, context, NativeConversionBudget.SOURCE_PACKAGE)
        val buffer = ByteArray(8192)
        while (true) {
            context.checkActive()
            val count = request.template.read(buffer)
            if (count < 0) break
            source.write(buffer, 0, count)
        }
        val original = source.toByteArray()
        var prepared: ByteArray? = null
        var printSource: ByteArray? = null
        var problem: Diagnostic? = null
        if (!preview) {
            try {
                render(GenerationRequest(original.inputStream(), request.requirements, request.data, request.resources),
                    BoundedBuffer(context.limits.maxOutputBytes, context, NativeConversionBudget.OUTPUT_PACKAGE), context, false, { prepared = it }, { printSource = it })
            } catch (error: GenerationException) {
                if (error.diagnostics.any { it.code in setOf(DiagnosticCodes.CANCELLED, DiagnosticCodes.RESOURCE_LIMIT_EXCEEDED) }) throw error
                problem = error.diagnostics.first()
            }
            if (problem == null) fail(DiagnosticCodes.INVALID_REQUEST, RejectionReason.DOCUMENT_DIAGNOSTIC_REQUIRES_FAILURE)
        }
        val input = prepared ?: printSource ?: try { WordMarkupCompatibility.prepare(original, context) }
            catch (_: NativeDocxReadException) { original }
        val requirements = GenerationRequirements(request.requirements.input, FormatRequest(DocumentFormat.DOCX),
            GenerationOptions(locale = request.requirements.options.locale, timeZone = request.requirements.options.timeZone))
        val inspection = GenerationRequest(input.inputStream(), requirements, request.data, request.resources)
        if (problem?.code == DiagnosticCodes.INVALID_TEMPLATE && problem.location?.startsWith("template:") == true && prepared == null) {
            docx.diagnosticCopy(inspection, output, context, "Arial")
        } else docx.inspectionCopy(inspection, output, context, problem, preview)
        return GenerationResult(FormatRequest(DocumentFormat.DOCX))
    }

    private fun render(request: GenerationRequest, output: OutputStream, context: GenerationContext, diagnostic: Boolean,
        onPrepared: ((ByteArray) -> Unit)? = null, onSourcePrepared: ((ByteArray) -> Unit)? = null): GenerationResult {
        context.checkActive()
        val assessment = assess(request.requirements, context)
        if (assessment.status != AssessmentStatus.SUPPORTED) throw GenerationException(assessment.diagnostics)
        if (request.requirements.output.format == DocumentFormat.DOCX) return docx.generate(request, output, context)
        if (!configuration.admission.tryAcquire()) fail(DiagnosticCodes.RESOURCE_LIMIT_EXCEEDED, RejectionReason.NATIVE_PDF_CAPACITY_EXHAUSTED)
        val usedFonts = linkedMapOf<Pair<String, String>, NativePdfFont>()
        try {
            val options = PdfOptions.read(request.requirements.output.options)
            val fonts = suppliedFonts(request, context)
            val availableFonts = fonts.associateBy { it.family.lowercase(Locale.ROOT) to it.face }
            val registeredFamilies = availableFonts.keys.map { it.first }.toSet()
            val familyAliases by lazy {
                availableFonts.asSequence().flatMap { (key, font) ->
                    font.familyNames.asSequence().map { name -> name.lowercase(Locale.ROOT) to key.first }
                }.groupBy({ it.first }, { it.second }).mapValues { (_, matches) -> matches.distinct().singleOrNull() }
            }
            val postScriptFamilies by lazy {
                availableFonts.asSequence().filter { it.key.second == "regular" }.flatMap { (key, font) ->
                    font.postScriptNames.asSequence().map { name -> name.lowercase(Locale.ROOT) to key.first }
                }.groupBy({ it.first }, { it.second }).mapValues { (_, matches) -> matches.distinct().singleOrNull() }
            }
            val exactFaceNames by lazy {
                availableFonts.values.flatMap { font ->
                    font.fullNames.map { name -> (name.lowercase(Locale.ROOT) to font.face) to font }
                }.groupBy({ it.first }, { it.second }).mapValues { (_, matches) -> matches.distinct().singleOrNull() }
            }

            var fontAlternates = emptyMap<String, String>()
            val reportedAlternates = mutableSetOf<Pair<String, String>>()

            fun resolvedFont(family: String, bold: Boolean, italic: Boolean): NativePdfFont {
                val requestedName = family.lowercase(Locale.ROOT)
                // Word may save the same typeface under its PostScript name, with word separators.
                val name = if (requestedName in registeredFamilies) requestedName
                    else familyAliases[requestedName] ?: postScriptFamilies[requestedName.replace(" ", "")] ?: requestedName
                val face = when { bold && italic -> "boldItalic"; bold -> "bold"; italic -> "italic"; else -> "regular" }
                fun localFace(key: String) = availableFonts[key to face]
                    ?: if (bold) availableFonts[key to if (italic) "italic" else "regular"] else null
                localFace(name)?.let { return it }
                if (name !in registeredFamilies) {
                    // A stored face name must identify a real font of the requested weight and slope.
                    exactFaceNames[requestedName to face]?.let { return it }
                    val alternate = fontAlternates[requestedName]?.lowercase(Locale.ROOT)?.let(::localFace)
                    if (alternate != null) {
                        if (reportedAlternates.add(requestedName to face)) {
                            context.logging.operation("NATIVE_PDF_DECLARED_FONT_ALTERNATE_USED")
                            context.logging.trace("NATIVE_PDF_DECLARED_FONT_ALTERNATE", mapOf("primary" to family,
                                "alternate" to alternate.family, "requestedFace" to face, "selectedFace" to alternate.face))
                        }
                        return alternate
                    }
                }
                missingFont(context, family, face)
            }

            val filled = BoundedBuffer(minOf(8_388_608L, context.limits.maxExpandedBytes), context, NativeConversionBudget.PREPARED_PACKAGE)
            val source = printSource(request, context)
            onSourcePrepared?.invoke(source)
            val intermediate = GenerationRequest(source.inputStream(), GenerationRequirements(request.requirements.input,
                FormatRequest(DocumentFormat.DOCX), request.requirements.options), request.data)
            val applicable = pipes.filter { pipe -> pipe.definition.support.any { support -> support.input == DocumentFormat.DOCX && support.output == DocumentFormat.PDF &&
                (support.profiles.isEmpty() || options.profile.id in support.profiles) } }
            val processor = DocxProvider(deploymentFonts, applicable, valuePipes)
            val prepared = if (diagnostic) {
                val family = fonts.firstOrNull { it.face == "regular" }?.family ?: fail(DiagnosticCodes.INVALID_REQUEST, RejectionReason.USED_FONT_FACE_UNAVAILABLE)
                processor.diagnosticCopy(intermediate, filled, context, family)
                null
            } else processor.generateForConversion(intermediate, filled, context)
            onPrepared?.invoke(filled.toByteArray())
            val intermediateSize = filled.size()

            fun fontReference(family: String, bold: Boolean, italic: Boolean): String {
                val font = resolvedFont(family, bold, italic)
                val identity = font.family.lowercase(Locale.ROOT) to font.face
                usedFonts.putIfAbsent(identity, font)
                NativeConversionBudget.NEEDED_FONT_COUNT.check(context, usedFonts.size.toLong(), 16)
                NativeConversionBudget.NEEDED_FONT_SIZE.check(context, usedFonts.values.sumOf { it.byteSize.toLong() },
                    minOf(33_554_432L, context.limits.maxExpandedBytes - intermediateSize))
                return "font${usedFonts.keys.indexOf(identity)}"
            }

            val symbolCoverage = mutableMapOf<NativePdfFont, Boolean?>()
            fun coversRoundedSquare(font: NativePdfFont): Boolean? {
                if (font in symbolCoverage) return symbolCoverage[font]
                val covers = try {
                    font.source().openStream().use { java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, it).canDisplay(0x25A2) }
                } catch (_: java.awt.FontFormatException) { null }
                symbolCoverage[font] = covers
                return covers
            }

            val verdanaMissingSymbol by lazy {
                try {
                    resolvedFont("Verdana", false, false).source().openStream().use {
                        WordVerdanaMissingSymbol.matches(java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, it))
                    }
                } catch (_: java.awt.FontFormatException) { false }
            }
            val reader = NativeDocxReader(context, ::fontReference,
                syntheticBold = { family, bold, italic ->
                    bold && resolvedFont(family, bold, italic).face == if (italic) "italic" else "regular"
                }, roundedSquareFallback = { family ->
                    val alternate = availableFonts["cambria math" to "regular"]
                    if (alternate != null && coversRoundedSquare(resolvedFont(family, false, false)) == false &&
                        coversRoundedSquare(alternate) == true) fontReference(alternate.family, false, false) else null
                }, registerAlternates = if (options.wordFontAlternates) { alternates -> fontAlternates = alternates } else null,
                verdanaMissingSymbol = { verdanaMissingSymbol },
                hasJapanesePairPositioning = { family, bold, italic, kerning ->
                    resolvedFont(family, bold, italic).hasJapanesePairPositioning(kerning)
                })
            val imageFonts = mutableMapOf<Triple<String, Boolean, Boolean>, java.awt.Font>()
            val document = reader.read(filled.toByteArray(), { family, bold, italic ->
                imageFonts.getOrPut(Triple(family.lowercase(Locale.ROOT), bold, italic)) {
                    val face = when { bold && italic -> "boldItalic"; bold -> "bold"; italic -> "italic"; else -> "regular" }
                    // EMF has its own raster text qualification; do not silently synthesize image fonts.
                    val font = availableFonts[family.lowercase(Locale.ROOT) to face]
                        ?: missingFont(context, family, face)
                    fontReference(family, bold, italic)
                    try { font.source().openStream().use { java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, it) } }
                    catch (_: java.awt.FontFormatException) { missingFont(context, family, face) }
                }
            })
            val watermark = prepared?.watermark?.let { resolved ->
                val text = resolved.text.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ').replace('\t', ' ')
                val rgb = resolved.color.removePrefix("#").toInt(16)
                PdfWatermark(text, fontReference(requireNotNull(prepared.watermarkFontFamily), false, false),
                    PdfColor(rgb shr 16, rgb shr 8 and 255, rgb and 255), resolved.opacity.toFloat(), resolved.rotation.toFloat())
            }
            val profile = PdfOutputProfile.entries.single { it.id == options.profile.id }
            val control = PdfRenderControl(minOf(16_777_216L, context.limits.maxOutputBytes), Runnable { context.checkActive() },
                minOf(67_108_864L, context.limits.maxExpandedBytes - filled.size() - usedFonts.values.sumOf { it.byteSize.toLong() }))
            context.logging.operation("NATIVE_PDF_RENDER_STARTED", mapOf("profile" to profile.id))
            val bytes = PdfEngine(configuration.validator).render(document,
                usedFonts.values.mapIndexed { index, font -> font.resource("font$index") }, PdfOutputOptions(profile, validationEnabled = configuration.pdfaValidation), control, watermark)
            if (profile == PdfOutputProfile.STANDARD || !configuration.pdfaValidation) {
                val copy = bytes.copyOf()
                if (profile == PdfOutputProfile.STANDARD) requireNotNull(configuration.validator).validate(copy, profile, control)
                else requireNotNull(configuration.validator).validateStructure(copy, profile, control)
                if (!copy.contentEquals(bytes)) fail(DiagnosticCodes.GENERATION_FAILED, RejectionReason.GENERATED_PDF_FAILED_STATIC_OUTPUT_VALIDATION)
            }
            context.checkActive()
            context.logging.operation("NATIVE_PDF_STRUCTURE_VALIDATED", mapOf("profile" to profile.id))
            if (configuration.pdfaValidation && profile != PdfOutputProfile.STANDARD) {
                context.logging.operation("NATIVE_PDF_CONFORMANCE_VALIDATED", mapOf("profile" to profile.id))
            }
            output.write(bytes)
            return GenerationResult(FormatRequest(DocumentFormat.PDF, request.requirements.output.options + mapOf("version" to options.profile.version, "profile" to profile.id)))
        } catch (error: GenerationException) { throw error }
        catch (error: PdfRenderException) {
            context.checkActive()
            val font = error.fontId?.let { fontId ->
                usedFonts.values.withIndex().firstOrNull { (index, _) -> "font$index" == fontId }?.value
            }
            throw GenerationException(listOf(NativePdfFailureDiagnostics.diagnostic(error, context.logging.mode, font)), error)
        } catch (error: NativeDocxReadException) {
            throw GenerationException(listOf(Diagnostic(DiagnosticCodes.UNSUPPORTED_INPUT,
                RejectionReason.NATIVE_DOCX_PROFILE_UNSUPPORTED, location = error.location, part = error.part.takeIf { it != "package" })
                .withDocumentLocation(error.documentLocation).withSourceContext(error.sourceContext)), error)
        } catch (_: IllegalArgumentException) {
            fail(DiagnosticCodes.UNSUPPORTED_INPUT, RejectionReason.NATIVE_DOCX_PROFILE_UNSUPPORTED)
        } finally { configuration.admission.release() }
    }

    private fun printSource(request: GenerationRequest, context: GenerationContext): ByteArray {
        val source = BoundedBuffer(minOf(8_388_608L, context.limits.maxTemplateBytes), context, NativeConversionBudget.SOURCE_PACKAGE)
        val buffer = ByteArray(8192)
        while (true) {
            context.checkActive()
            val length = request.template.read(buffer)
            if (length < 0) break
            source.write(buffer, 0, length)
        }
        return WordMarkupCompatibility.prepare(source.toByteArray(), context)
    }

    private fun suppliedFonts(request: GenerationRequest, context: GenerationContext): List<NativePdfFont> {
        val declarations = request.requirements.output.options["fonts"] as? List<*> ?: emptyList<Any?>()
        val resources = request.resources.toMutableMap()
        for (raw in declarations) {
            val id = (raw as Map<*, *>)["resource"] as String
            if (id !in resources) configuration.fonts.firstOrNull { it.resourceId == id }?.let { resources[id] = it.source() }
        }
        if (resources.keys != declarations.map { (it as Map<*, *>)["resource"] as String }.toSet()) {
            fail(DiagnosticCodes.INVALID_REQUEST, RejectionReason.SUPPLY_EXACTLY_THE_DECLARED_PDF_FONT_RESOURCES)
        }
        NativeConversionBudget.SUPPLIED_FONT_COUNT.check(context, declarations.size.toLong(), 16)
        var suppliedBytes = 0L
        val supplied = declarations.map { raw ->
            val declaration = raw as Map<*, *>
            val bytes = BoundedBuffer(minOf(8_388_608L, context.limits.maxExpandedBytes - suppliedBytes, 33_554_432L - suppliedBytes),
                context, NativeConversionBudget.SUPPLIED_FONT_SIZE)
            resources.getValue(declaration["resource"] as String).openStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    context.checkActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    bytes.write(buffer, 0, count)
                }
            }
            suppliedBytes += bytes.size()
            val content = bytes.toByteArray()
            val embedding = if (PdfFontMetadata.read(content).permissions and 256 != 0) PdfFontEmbedding.FULL else PdfFontEmbedding.SUBSET
            try { NativePdfFont(declaration["family"] as String, declaration["face"] as? String ?: "regular", content, embedding) }
            catch (_: IllegalArgumentException) { fail(DiagnosticCodes.INVALID_REQUEST, RejectionReason.PDF_FONT_FAMILY_OR_FACE_DOES_NOT_MATCH_ITS) }
        }
        val replaced = supplied.map { it.family.lowercase(Locale.ROOT) to it.face }.toSet()
        val result = configuration.fonts.filter { (it.family.lowercase(Locale.ROOT) to it.face) !in replaced } + supplied
        return result
    }

    private class BoundedBuffer(private val maximum: Long, private val context: GenerationContext,
        private val budget: NativeConversionBudget) : ByteArrayOutputStream() {
        private fun checkWrite(length: Int) {
            context.checkActive()
            budget.check(context, size().toLong() + length, maximum)
        }
        override fun write(value: Int) { checkWrite(1); super.write(value) }
        override fun write(bytes: ByteArray, offset: Int, length: Int) { checkWrite(length); super.write(bytes, offset, length) }
    }

    private fun unsupported(code: DiagnosticCode, reason: RejectionReason) = CapabilityAssessment(AssessmentStatus.UNSUPPORTED, listOf(Diagnostic(code, reason)))
}

private fun missingFont(context: GenerationContext, family: String, face: String): Nothing {
    val diagnostic = Diagnostic(DiagnosticCodes.INVALID_REQUEST, RejectionReason.USED_FONT_FACE_UNAVAILABLE)
    val detailed = if (context.logging.mode == LoggingMode.DEVELOPMENT) {
        val name = NativePdfFailureDiagnostics.safeFontName(family)
        diagnostic.withSourceContext(DocumentSourceContext("Missing font family: $name; variant: $face", null, null, ""))
    } else diagnostic
    throw GenerationException(listOf(detailed))
}

private fun fail(code: DiagnosticCode, reason: RejectionReason): Nothing = throw GenerationException(listOf(Diagnostic(code, reason)))
