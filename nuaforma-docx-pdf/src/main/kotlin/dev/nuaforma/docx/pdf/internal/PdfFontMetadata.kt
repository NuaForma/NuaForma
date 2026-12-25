package dev.nuaforma.docx.pdf.internal

import dev.nuaforma.docx.OpenTypeFontNames
import dev.nuaforma.contracts.RejectionReason
import dev.nuaforma.contracts.DiagnosticCodes
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/** Bounded SFNT metadata only; native outline parsing belongs to the shared PDF engine. */
internal class PdfFontMetadata(val families: Set<String>, val face: String, val permissions: Int, val version: Int,
    val postScriptNames: Set<String>, val fullNames: Set<String>, val hasLegacyKerning: Boolean,
    val hasOpenTypePositioningBeyondMarks: Boolean) {

    fun requirePrintEmbedding() {
        val usage = permissions and 15
        if (usage and 1 != 0 || version >= 3 && usage !in setOf(0, 2, 4, 8)) invalid(RejectionReason.INVALID_OPENTYPE_EMBEDDING_PERMISSIONS)
        if (!(usage == 0 || usage and 12 != 0) || version >= 2 && permissions and 512 != 0) invalid(RejectionReason.FONT_PERMISSIONS_DO_NOT_ALLOW_PDF_OUTLINE_EMBEDDING)
        if (version >= 2 && permissions and 256 != 0) {
            PdfFailure.fail(DiagnosticCodes.UNSUPPORTED_OPTION, RejectionReason.REQUIRED_FULL_FONT_PDF_EMBEDDING_IS_NOT_YET_VERIFIED)
        }
    }

    companion object {

        fun read(bytes: ByteArray): PdfFontMetadata {
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)

            fun range(start: Long, size: Long) { if (start < 0 || size < 0 || start > bytes.size.toLong() - size) invalid(RejectionReason.INVALID_OPENTYPE_TABLE_BOUNDS) }

            fun short(offset: Int): Int { range(offset.toLong(), 2); return buffer.getShort(offset).toInt() and 65535 }

            fun uint(offset: Int): Long { range(offset.toLong(), 4); return buffer.getInt(offset).toLong() and 0xFFFFFFFFL }

            range(0, 12)
            if (uint(0) !in setOf(0x00010000L, 0x4F54544FL)) invalid(RejectionReason.ONLY_STANDALONE_OPENTYPE_OR_TRUETYPE_FONTS_ARE_SUPPORTED)
            val count = short(4)
            if (count !in 1..256) invalid(RejectionReason.INVALID_OPENTYPE_TABLE_COUNT)
            range(12, count.toLong() * 16)
            val tables = mutableMapOf<String, Pair<Int, Int>>()
            val spans = mutableListOf<LongRange>()
            repeat(count) { index ->
                val position = 12 + index * 16
                val tag = String(bytes, position, 4, StandardCharsets.US_ASCII)
                val start = uint(position + 8); val size = uint(position + 12)
                range(start, size)
                if (start < 12 + count * 16 || start % 4 != 0L || size > 0 && spans.any { start <= it.last && start + size - 1 >= it.first }) invalid(RejectionReason.INVALID_OR_OVERLAPPING_OPENTYPE_TABLES)
                if (size > 0) spans.add(start..start + size - 1)
                if (tables.put(tag, start.toInt() to size.toInt()) != null) invalid(RejectionReason.DUPLICATE_OPENTYPE_TABLE)
            }
            val (os2, os2Size) = tables["OS/2"] ?: invalid(RejectionReason.FONT_NEEDS_AN_OS_2_PERMISSIONS_TABLE)
            val version = short(os2)
            val minimum = when (version) { 0 -> 68; 1 -> 86; 2, 3, 4 -> 96; 5 -> 100; else -> invalid(RejectionReason.UNSUPPORTED_OS_2_TABLE_VERSION) }
            if (os2Size < minimum) invalid(RejectionReason.INCOMPLETE_OS_2_TABLE)
            val permissions = short(os2 + 8)
            val selection = short(os2 + 62)
            val face = when { selection and 33 == 33 -> "boldItalic"; selection and 32 != 0 -> "bold"; selection and 1 != 0 -> "italic"; else -> "regular" }
            val (name, size) = tables["name"] ?: invalid(RejectionReason.FONT_NEEDS_A_NAME_TABLE)
            val names = bytes.copyOfRange(name, name + size)
            val hasLegacyKerning = "kern" in tables || "kerx" in tables
            val hasPositioning = tables["GPOS"]?.let { (start, length) ->
                // Only known mark-only positioning is safe to omit for text without combining marks.
                if (length < 10 || short(start) != 1 || short(start + 2) !in 0..1) true else {
                    val headerLength = if (short(start + 2) == 1) 14 else 10
                    val featureOffset = short(start + 6)
                    if (featureOffset !in headerLength..length - 2) true else {
                        val featureList = start + featureOffset
                        val featureCount = short(featureList)
                        featureCount > (length - featureOffset - 2) / 6 || (0 until featureCount).any { index ->
                            val tag = String(bytes, featureList + 2 + index * 6, 4, StandardCharsets.US_ASCII)
                            tag != "mark" && tag != "mkmk"
                        }
                    }
                }
            } ?: false
            return PdfFontMetadata(OpenTypeFontNames.families(names), face, permissions, version,
                if (face == "regular") OpenTypeFontNames.postScriptNames(names) else emptySet(),
                OpenTypeFontNames.fullNames(names), hasLegacyKerning, hasPositioning)
        }

        private fun invalid(reason: RejectionReason): Nothing = PdfFailure.fail(DiagnosticCodes.INVALID_REQUEST, reason)

    }
}
