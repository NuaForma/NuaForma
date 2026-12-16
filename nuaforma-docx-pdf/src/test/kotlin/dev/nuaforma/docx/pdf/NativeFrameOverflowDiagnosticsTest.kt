package dev.nuaforma.docx.pdf

import dev.nuaforma.contracts.LoggingMode
import dev.nuaforma.contracts.RejectionReason
import dev.nuaforma.pdf.PdfFailureCode
import dev.nuaforma.pdf.PdfRenderException
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NativeFrameOverflowDiagnosticsTest {
    @Test
    fun frameOverflowMeasurementsAreVisibleOnlyInDevelopment() {
        for (label in listOf("Text exceeds frame content height", "Text frame crosses a physical page side",
            "Auto-fitted text frame exceeds page width", "Auto-fitted text frame exceeds page height",
            "Web address exceeds line width at a supported break",
            "Text frame crosses the physical page top or bottom",
            "Side-wrapped text frame exceeds a fresh body area",
            "Side-wrapped text frame exceeds the available body area",
            "Side-wrapped text frame extends above its anchor paragraph",
            "Side-wrapped text frame exceeds the bottom of the body area")) {
            val measured = "$label; required=134.546875 pt; available=121.6 pt"
            val exception = PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW, measured)
            val preview = NativePdfFailureDiagnostics.diagnostic(exception, LoggingMode.DEVELOPMENT)
            assertEquals(RejectionReason.NATIVE_PDF_RENDER_REJECTED, preview.rejectionReason)
            assertEquals("CONTENT_OVERFLOW: $measured", preview.sourceContext?.explanation)
            assertNull(NativePdfFailureDiagnostics.diagnostic(exception, LoggingMode.PRODUCTION).sourceContext)
        }
    }

    @Test
    fun unsupportedNoteTableExplanationsAreVisibleOnlyInDevelopment() {
        for (reason in listOf("Splittable table rows owning notes are not qualified",
            "Splitting a table row across pages with notes is not qualified", "Splitting complex table rows with notes is not qualified")) {
            val exception = PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, reason)
            assertEquals("UNSUPPORTED_TEXT: $reason",
                NativePdfFailureDiagnostics.diagnostic(exception, LoggingMode.DEVELOPMENT).sourceContext?.explanation)
            assertNull(NativePdfFailureDiagnostics.diagnostic(exception, LoggingMode.PRODUCTION).sourceContext)
        }
    }

    @Test
    fun unsupportedColumnExplanationsAreVisibleOnlyInDevelopment() {
        for (reason in listOf("A continuous column region that returns to full width must fit on one page",
            "Successive column regions require ordinary body text",
            "Unequal columns require whole paragraphs without chained keep or internal breaks",
            "A terminal column break requires one following paragraph mark",
            "A paragraph split across unequal columns is not qualified")) {
            val exception = PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, reason)
            assertEquals("UNSUPPORTED_TEXT: $reason",
                NativePdfFailureDiagnostics.diagnostic(exception, LoggingMode.DEVELOPMENT).sourceContext?.explanation)
            assertNull(NativePdfFailureDiagnostics.diagnostic(exception, LoggingMode.PRODUCTION).sourceContext)
        }
    }

    @Test
    fun unknownTextAfterKnownReasonIsWithheld() {
        val original = PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW,
            "Text exceeds frame content height; required=134.5 pt; available=121.6 pt; EXTRA")
        assertEquals("CONTENT_OVERFLOW: No recognized renderer explanation is available",
            NativePdfFailureDiagnostics.diagnostic(original, LoggingMode.DEVELOPMENT).sourceContext?.explanation)
    }
}
