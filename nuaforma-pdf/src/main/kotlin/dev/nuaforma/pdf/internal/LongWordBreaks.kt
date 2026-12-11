package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.PdfFailureCode
import dev.nuaforma.pdf.PdfKerning
import dev.nuaforma.pdf.PdfRenderException
import dev.nuaforma.pdf.PdfTextStyle
import java.util.regex.Pattern

internal data class TextRunSlice(val run: Int, val from: Int, val until: Int, val metrics: TextMetrics)

/** Splits an oversized word without changing its source runs or grapheme clusters. */
internal class LongWordBreaks(private val runs: List<Pair<String, PdfTextStyle>>, private val measurer: TextMeasurer, fillerRange: IntRange? = null) {
    private val clusters: List<List<TextRunSlice>>
    private val pairKerning = runs.any { it.second.fontFeatures.active }
    private var cursor = 0

    val maximumUnbreakableWidth: Float
        get() = clusters.maxOf { parts ->
            PageLayouter.checkCancellation()
            parts.sumOf { it.metrics.width.toDouble() }.toFloat()
        }

    val hasMore: Boolean get() = cursor < clusters.size

    init {
        require(runs.isNotEmpty() && runs.all { it.first.isNotEmpty() })
        if (pairKerning && (runs.size != 1 || fillerRange != null || !supportsKernedWord(runs.single())))
            throw PdfRenderException(PdfFailureCode.UNSUPPORTED_TEXT, "Long-word breaking with font shaping is not qualified")
        val text = runs.joinToString("") { it.first }
        val matcher = graphemes.matcher(text)
        val result = mutableListOf<List<TextRunSlice>>()
        var run = 0
        var runStart = 0
        var firstFiller = -1
        var finalFiller = -1
        while (matcher.find()) {
            if (fillerRange != null && matcher.start() in fillerRange) {
                if (firstFiller < 0) firstFiller = result.size
                finalFiller = result.size
            }
            PageLayouter.checkCancellation()
            var start = matcher.start()
            val parts = mutableListOf<TextRunSlice>()
            while (start < matcher.end()) {
                PageLayouter.checkCancellation()
                while (start >= runStart + runs[run].first.length) {
                    runStart += runs[run].first.length
                    run++
                }
                val end = minOf(matcher.end(), runStart + runs[run].first.length)
                parts += slice(run, start - runStart, end - runStart)
                start = end
            }
            result += parts
        }
        // Keep any text touching the filler with the first and last glyph of that sequence.
        if (firstFiller >= 0 && finalFiller < result.lastIndex) {
            result[finalFiller] = result.subList(finalFiller, result.size).flatten()
            result.subList(finalFiller + 1, result.size).clear()
        }
        if (firstFiller > 0) {
            result[0] = result.subList(0, firstFiller + 1).flatten()
            result.subList(1, firstFiller + 1).clear()
        }
        clusters = result
    }

    fun next(available: Float, atLeastOne: Boolean = false): List<TextRunSlice> {
        if (pairKerning) return nextKerned(available, atLeastOne)
        val start = cursor
        var width = 0.0
        while (cursor < clusters.size) {
            PageLayouter.checkCancellation()
            val next = clusters[cursor].sumOf { it.metrics.width.toDouble() }
            if (width + next > available + .001f && !(atLeastOne && cursor == start)) break
            width += next
            cursor++
        }
        if (cursor == start) {
            val required = clusters[cursor].sumOf { it.metrics.width.toDouble() }.toFloat()
            throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW,
                "Word cluster width exceeds line width; required=$required pt; available=$available pt")
        }
        val result = mutableListOf<TextRunSlice>()
        for (index in start until cursor) {
            PageLayouter.checkCancellation()
            for (part in clusters[index]) {
                val previous = result.lastOrNull()
                if (previous != null && previous.run == part.run && previous.until == part.from)
                    result[result.lastIndex] = previous.copy(until = part.until)
                else result += part
            }
        }
        return result.map { slice(it.run, it.from, it.until) }
    }

    private fun nextKerned(available: Float, atLeastOne: Boolean): List<TextRunSlice> {
        val first = clusters[cursor].single()
        if (!atLeastOne && first.metrics.width > available + .001f)
            throw PdfRenderException(PdfFailureCode.CONTENT_OVERFLOW,
                "Word cluster width exceeds line width; required=${first.metrics.width} pt; available=$available pt")
        var accepted = first
        cursor++
        while (cursor < clusters.size) {
            PageLayouter.checkCancellation()
            // Measure the actual substring so kerning at the line boundary disappears.
            val candidate = slice(0, first.from, clusters[cursor].single().until)
            if (candidate.metrics.width > available + .001f) break
            accepted = candidate
            cursor++
        }
        return listOf(accepted)
    }

    private fun supportsKernedWord(run: Pair<String, PdfTextStyle>): Boolean {
        val (text, style) = run
        val features = style.fontFeatures
        return features.kerning == PdfKerning.PAIRS && !features.standardLigatures && text.length <= 64 &&
            text.all { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN || it in '0'..'9' || it in "()-" }
    }

    private fun slice(run: Int, from: Int, until: Int): TextRunSlice =
        TextRunSlice(run, from, until, measurer.measure(runs[run].first.substring(from, until), runs[run].second))

    companion object {
        private val fillerPattern = Regex("[‘“]?_{2,}[’”]?[.,]?")

        private val dotRun = Regex("[.…]{3,}")
        private val adjacentText = Regex("""[\p{IsLatin}0-9(‘’“”):,.;!?]{0,24}""")

        fun underscoreFiller(text: String): IntRange? =
            if (fillerPattern.matches(text)) text.indexOf('_')..text.lastIndexOf('_') else null

        fun dottedFiller(text: String): IntRange? {
            val matches = dotRun.findAll(text).iterator()
            if (!matches.hasNext()) return null
            val run = matches.next().range
            if (matches.hasNext() || run.first > 24 || text.length - run.last - 1 > 24) return null
            return run.takeIf { adjacentText.matches(text.substring(0, run.first)) &&
                adjacentText.matches(text.substring(run.last + 1)) }
        }

        private val graphemes = Pattern.compile("\\X")
    }
}
