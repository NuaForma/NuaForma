package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.*
import dev.nuaforma.pdf.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream

class NativeRenderFailureTest {

    private fun provider(validator: PdfConformanceValidator = PdfConformanceValidator { _, _ -> fail("Rendering must reject before validation") }): DocxPdfProvider {
        val font = requireNotNull(javaClass.getResourceAsStream("/own-engine-fonts/LiberationSans-Regular.ttf")).use { it.readBytes() }
        return DocxPdfProvider(NativePdfConfiguration(listOf(NativePdfFont("Liberation Sans", "regular", font)), validator))
    }

    private fun source(text: String, paragraphProperties: String = ""): ByteArray {
        val parts = PdfFixture.parts()
        parts["word/styles.xml"] = parts.getValue("word/styles.xml").decodeToString().replace("DejaVu Sans", "Liberation Sans").toByteArray()
        parts["word/document.xml"] = parts.getValue("word/document.xml").decodeToString()
            .replace("<w:p>", "<w:p>$paragraphProperties").replace("Hello {name}", text).toByteArray()
        return PdfFixture.zip(parts)
    }

    @Test
    fun `real PDF render failures expose the concrete cause only in development including PDF-A-3b`() {
        val cases = listOf(
            Triple(source("Visible text", "<w:pPr><w:ind w:left=\"12000\"/></w:pPr>"), PdfFailureCode.CONTENT_OVERFLOW,
                "Paragraph indentation exceeds the physical page"),
            Triple(source("Visible\u2003text"), PdfFailureCode.UNSUPPORTED_TEXT,
                "Unsupported Unicode space U+2003 (EM SPACE)"),
            Triple(source("Visible text \uE000"), PdfFailureCode.MISSING_GLYPH,
                "The supplied font cannot encode requested text U+E000; font family: Liberation Sans; variant: regular"))
        for ((bytes, failure, explanation) in cases) for (profile in listOf("standard", "pdfa-3b")) for (mode in LoggingMode.entries) {
            val output = ByteArrayOutputStream()
            val events = mutableListOf<GenerationLogEvent>()
            val error = assertThrows(GenerationException::class.java) {
                provider().generate(GenerationRequest(bytes.inputStream(), GenerationRequirements(FormatRequest(DocumentFormat.DOCX),
                    FormatRequest(DocumentFormat.PDF, mapOf("profile" to profile)))), output,
                    GenerationContext(GenerationLogging(mode, sink = events::add)))
            }
            assertTrue(events.any { it.code == "NATIVE_PDF_RENDER_STARTED" }, "$failure/$profile/$mode")
            assertEquals(0, output.size())
            val diagnostic = error.diagnostics.single()
            assertEquals(DiagnosticCodes.UNSUPPORTED_INPUT, diagnostic.code)
            assertEquals(RejectionReason.NATIVE_PDF_RENDER_REJECTED, diagnostic.rejectionReason)
            assertEquals(failure, (error.cause as PdfRenderException).code)
            assertNull(diagnostic.part)
            assertNull(diagnostic.documentLocation)
            if (mode == LoggingMode.DEVELOPMENT) {
                assertEquals("$failure: $explanation", diagnostic.sourceContext?.explanation)
                assertNull(diagnostic.sourceContext?.construct)
                assertNull(diagnostic.sourceContext?.path)
                assertEquals("", diagnostic.sourceContext?.excerpt)
            } else assertNull(diagnostic.sourceContext)
        }
    }

    @Test
    fun `side wrapping rejection explains the layout conflict only in development`() {
        val message = "Header artwork wraps beside printable body content"
        val error = PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, message)
        val development = NativePdfFailureDiagnostics.diagnostic(error, LoggingMode.DEVELOPMENT)
        assertEquals("UNSUPPORTED_TEXT: $message", development.sourceContext?.explanation)
        assertNull(NativePdfFailureDiagnostics.diagnostic(error, LoggingMode.PRODUCTION).sourceContext)
    }

    @Test
    fun `bidi justification explains the exact unsupported feature only in development`() {
        for (message in listOf("Left-to-right bidi justification is not qualified",
            "Bidi justification next to floating content is not qualified",
            "Bidi justification with inline objects or tabs is not qualified",
            "Bidi justification with this inline formatting is not qualified",
            "Bidi justification for this script is not qualified",
            "A Latin letter at a Hebrew line edge is not qualified")) {
            val error = PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, message)
            assertEquals("UNSUPPORTED_TEXT: $message",
                NativePdfFailureDiagnostics.diagnostic(error, LoggingMode.DEVELOPMENT).sourceContext?.explanation)
            assertNull(NativePdfFailureDiagnostics.diagnostic(error, LoggingMode.PRODUCTION).sourceContext)
        }
    }

    @Test
    fun `fragment diagnostics disclose only the table grid geometry in development`() {
        val message = "Conflicting borders in fragmented rows are not qualified; table row 3 of 6; grid columns=18"
        val error = PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, message)
        val development = NativePdfFailureDiagnostics.diagnostic(error, LoggingMode.DEVELOPMENT)
        assertEquals("UNSUPPORTED_TEXT: $message", development.sourceContext?.explanation)
        assertNull(NativePdfFailureDiagnostics.diagnostic(error, LoggingMode.PRODUCTION).sourceContext)
        val invalid = PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "$message private text")
        assertEquals("UNSUPPORTED_TEXT: No recognized renderer explanation is available",
            NativePdfFailureDiagnostics.diagnostic(invalid, LoggingMode.DEVELOPMENT).sourceContext?.explanation)
    }

    @Test
    fun `failure mapping preserves validation cancellation and limit semantics without exposing arbitrary messages`() {
        for (failure in PdfFailureCode.entries) for (mode in LoggingMode.entries) {
            val diagnostic = NativePdfFailureDiagnostics.diagnostic(PdfRenderException(failure, "password=private-value /private/file.docx"), mode)
            val expected = when (failure) {
                PdfFailureCode.CANCELLED -> DiagnosticCodes.CANCELLED
                PdfFailureCode.RESOURCE_LIMIT -> DiagnosticCodes.RESOURCE_LIMIT_EXCEEDED
                PdfFailureCode.VALIDATION_UNAVAILABLE -> DiagnosticCodes.PROVIDER_UNAVAILABLE
                PdfFailureCode.VALIDATION_FAILED -> DiagnosticCodes.GENERATION_FAILED
                else -> DiagnosticCodes.UNSUPPORTED_INPUT
            }
            assertEquals(expected, diagnostic.code)
            assertEquals(RejectionReason.NATIVE_PDF_RENDER_REJECTED, diagnostic.rejectionReason)
            if (mode == LoggingMode.DEVELOPMENT) {
                assertEquals("$failure: No recognized renderer explanation is available", diagnostic.sourceContext?.explanation)
            } else assertNull(diagnostic.sourceContext)
        }
        for (message in listOf("", "x".repeat(10_000), "The supplied font cannot encode requested text\nforged\u202Epassword")) {
            val diagnostic = NativePdfFailureDiagnostics.diagnostic(PdfRenderException(PdfFailureCode.INVALID_RESOURCE, message), LoggingMode.DEVELOPMENT)
            assertEquals("INVALID_RESOURCE: No recognized renderer explanation is available", diagnostic.sourceContext?.explanation)
        }
        val forgedSpace = PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Unsupported Unicode space U+2003 (PRIVATE TEXT)")
        assertEquals("UNSUPPORTED_TEXT: No recognized renderer explanation is available",
            NativePdfFailureDiagnostics.diagnostic(forgedSpace, LoggingMode.DEVELOPMENT).sourceContext?.explanation)
    }

    @Test
    fun `glyph detail is limited to a private use code point in development`() {
        fun detail(code: PdfFailureCode, reason: String, mode: LoggingMode) =
            NativePdfFailureDiagnostics.diagnostic(PdfRenderException(code, reason), mode).sourceContext?.explanation
        for (prefix in listOf("cannot encode list marker", "cannot encode requested text", "cannot shape requested text")) {
            val message = "The supplied font $prefix U+F0FF"
            assertEquals("MISSING_GLYPH: $message", detail(PdfFailureCode.MISSING_GLYPH, message, LoggingMode.DEVELOPMENT))
            assertNull(detail(PdfFailureCode.MISSING_GLYPH, message, LoggingMode.PRODUCTION))
            assertEquals("INVALID_RESOURCE: No recognized renderer explanation is available",
                detail(PdfFailureCode.INVALID_RESOURCE, message, LoggingMode.DEVELOPMENT))
            assertEquals("MISSING_GLYPH: No recognized renderer explanation is available",
                detail(PdfFailureCode.MISSING_GLYPH, "$message private text", LoggingMode.DEVELOPMENT))
            assertEquals("MISSING_GLYPH: No recognized renderer explanation is available",
                detail(PdfFailureCode.MISSING_GLYPH, message.replace("F0FF", "0041"), LoggingMode.DEVELOPMENT))
        }
    }

    @Test
    fun `qualified renderer explanations reach the development diagnostic`() {
        val reasons = listOf(
            PdfFailureCode.UNSUPPORTED_TEXT to "Contents entries require visible body paragraphs",
            PdfFailureCode.UNSUPPORTED_TEXT to "Centered tab fields require their explicit stops in order",
            PdfFailureCode.RESOURCE_LIMIT to "Roman page-number range exceeded",
            PdfFailureCode.RESOURCE_LIMIT to "Decoded image budget exceeded; required=16000000 bytes; available=12345 bytes",
            PdfFailureCode.RESOURCE_LIMIT to "Page budget exceeded; required at least 33 pages; available=32 pages",
            PdfFailureCode.UNSUPPORTED_TEXT to "Keep with next beside a floating image is not qualified",
            PdfFailureCode.UNSUPPORTED_TEXT to "Tabs beside a floating image are not qualified",
            PdfFailureCode.UNSUPPORTED_TEXT to "A wrapped line requires a separate body paragraph without other floating content",
            PdfFailureCode.UNSUPPORTED_TEXT to "A wrapped line must clear the text of its owning paragraph",
            PdfFailureCode.UNSUPPORTED_TEXT to "An upward floating table offset requires clear space in its blank anchor paragraph",
            PdfFailureCode.UNSUPPORTED_TEXT to "An upward wrapping table requires one exact blank anchor line on the same page",
            PdfFailureCode.UNSUPPORTED_TEXT to "A side-wrapped table must reach the right text margin",
            PdfFailureCode.UNSUPPORTED_TEXT to "A full-width wrapping table must cover the text column",
        )
        for ((code, reason) in reasons) {
            val failure = PdfRenderException(code, reason)
            val development = NativePdfFailureDiagnostics.diagnostic(failure, LoggingMode.DEVELOPMENT)
            assertEquals("$code: $reason", development.sourceContext?.explanation)
            assertEquals("", development.sourceContext?.excerpt)
            assertNull(NativePdfFailureDiagnostics.diagnostic(failure, LoggingMode.PRODUCTION).sourceContext)
        }
    }

    @Test
    fun `custom validator failure remains atomic and its private message is omitted in development`() {
        var validated = false
        val provider = provider(PdfConformanceValidator { bytes, _ ->
            assertTrue(bytes.copyOfRange(0, 5).decodeToString().startsWith("%PDF-"))
            validated = true
            throw PdfRenderException(PdfFailureCode.VALIDATION_FAILED, "Private validator path /private/font.ttf token=private-value")
        })
        val output = ByteArrayOutputStream()
        val error = assertThrows(GenerationException::class.java) {
            provider.generate(GenerationRequest(source("Ordinary control").inputStream(), GenerationRequirements(
                FormatRequest(DocumentFormat.DOCX), FormatRequest(DocumentFormat.PDF, mapOf("profile" to "pdfa-3b")))), output,
                GenerationContext(GenerationLogging(LoggingMode.DEVELOPMENT)))
        }
        assertTrue(validated)
        assertEquals(0, output.size())
        val diagnostic = error.diagnostics.single()
        assertEquals(DiagnosticCodes.GENERATION_FAILED, diagnostic.code)
        assertEquals("VALIDATION_FAILED: No recognized renderer explanation is available", diagnostic.sourceContext?.explanation)
    }
}
