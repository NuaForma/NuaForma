package dev.nuaforma.pdf

import java.util.Collections
import java.util.Locale

enum class PdfNumberFormat { DECIMAL, DECIMAL_ZERO, LOWER_LETTER, UPPER_LETTER, LOWER_ROMAN, UPPER_ROMAN, BULLET, HEBREW_NUMERAL, NONE }
enum class PdfListSuffix { TAB, SPACE, NOTHING }

/** Neutral sequence rules. Null restart means the previous level; -1 means never restart. */
data class PdfListLevel @JvmOverloads constructor(
    val format: PdfNumberFormat, val pattern: String, val start: Int = 1,
    val restartAfter: Int? = null, val legal: Boolean = false,
) {
    init {
        require((pattern.isNotEmpty() || format == PdfNumberFormat.NONE) && pattern.length <= 128) { "Invalid list pattern" }
        require(start in 0..1_000_000 && (restartAfter == null || restartAfter in -1..7)) { "Invalid list counter policy" }
    }
}

class PdfListDefinition @JvmOverloads constructor(val id: String, levels: List<PdfListLevel>, val sequenceId: String = id) {
    val levels: List<PdfListLevel> = Collections.unmodifiableList(ArrayList(levels))
    init {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,64}")) && this.levels.size in 1..9) { "Invalid list definition" }
        require(sequenceId.matches(Regex("[A-Za-z0-9_-]{1,64}"))) { "Invalid numbering sequence" }
        require(this.levels.withIndex().all { (index, level) -> level.restartAfter == null || level.restartAfter < index }) { "Invalid restart ancestor" }
    }
}
data class PdfListStep @JvmOverloads constructor(val instanceId: String, val level: Int, val restart: Boolean = false)
data class PdfListValue(val instanceId: String, val level: Int, val ordinal: Int?, val text: String) {
    init {
        require(instanceId.matches(Regex("[A-Za-z0-9_-]{1,64}")) && level in 0..8 && (ordinal == null || ordinal in 0..1_000_000)) { "Invalid list value" }
        require((text.isNotEmpty() || ordinal == null) && text.length <= 256) { "Invalid list label" }
    }
}

/** A numbering result and the counter values in scope at that source position. */
class PdfListPosition internal constructor(val value: PdfListValue, val definition: PdfListDefinition, counters: IntArray) {
    val ordinals: List<Int> = Collections.unmodifiableList(counters.take(value.level + 1))

    fun labelAt(level: Int): String {
        require(level in ordinals.indices) { "List label level is outside its source position" }
        return PdfNumbering.label(definition, level, ordinals::get)
    }
}

/**
 * Resolved label with semantic identity, separate from body text and its continuation indent.
 * A highlight can extend across the suffix up to the start of the body text.
 * With [useIndentAsImplicitTab], a tab suffix without an explicit stop can use the paragraph
 * continuation indent when that position is beyond the marker; otherwise it uses the default grid.
 * [ignoreIndentTab] also bypasses the implicit indent for labels in a cell margin.
 */
data class PdfListLabel @JvmOverloads constructor(
    val value: PdfListValue, val style: PdfTextStyle,
    val alignment: PdfAlignment = PdfAlignment.LEFT, val suffix: PdfListSuffix = PdfListSuffix.TAB,
    val tabStop: Float? = null,
    val defaultTabInterval: Float = 36f,
    val highlightSuffix: Boolean = false,
    val useIndentAsImplicitTab: Boolean = false,
    val ignoreIndentTab: Boolean = false,
    /** Optional painted outline with its own advance, instead of a text glyph. */
    val markerOutline: PdfRectangleRun? = null,
    /** Use the paragraph's left tab stops to position a tab suffix after measuring its marker. */
    val useParagraphTabStops: Boolean = false,
    /** Optional bitmap in place of a glyph, with dimensions in points. */
    val markerPicture: PdfImage? = null,
) {
    init {
        require(tabStop == null || tabStop.isFinite() && tabStop in 0f..14_400f) { "Invalid list tab stop" }
        require(defaultTabInterval.isFinite() && defaultTabInterval in 1f..14_400f) { "Invalid default list tab interval" }
        require(markerOutline == null || markerOutline.border != null && value.text.isNotEmpty() &&
            style.background == null && !highlightSuffix) { "An outline marker requires an unhighlighted list label" }
        require(markerPicture == null || markerOutline == null && value.text.isNotEmpty() &&
            alignment == PdfAlignment.LEFT && suffix == PdfListSuffix.TAB &&
            style.background == null && !style.underline && !style.strikethrough && !highlightSuffix) {
            "A picture marker requires an unhighlighted left-aligned list label with a tab suffix"
        }
    }

    @Deprecated("Retained for previously compiled callers", level = DeprecationLevel.HIDDEN)
    fun copy(value: PdfListValue = this.value, style: PdfTextStyle = this.style, alignment: PdfAlignment = this.alignment,
        suffix: PdfListSuffix = this.suffix, tabStop: Float? = this.tabStop, defaultTabInterval: Float = this.defaultTabInterval,
        highlightSuffix: Boolean = this.highlightSuffix, useIndentAsImplicitTab: Boolean = this.useIndentAsImplicitTab,
        ignoreIndentTab: Boolean = this.ignoreIndentTab, markerOutline: PdfRectangleRun? = this.markerOutline,
        useParagraphTabStops: Boolean = this.useParagraphTabStops): PdfListLabel =
        PdfListLabel(value, style, alignment, suffix, tabStop, defaultTabInterval, highlightSuffix, useIndentAsImplicitTab,
            ignoreIndentTab, markerOutline, useParagraphTabStops, markerPicture)
}

/** Pure, bounded batch resolution; every call owns its counters. Readers supply source order. */
object PdfNumbering {
    @JvmStatic fun resolve(definitions: List<PdfListDefinition>, steps: List<PdfListStep>): List<PdfListValue> =
        resolve(definitions, steps) { value, _, _ -> value }

    @JvmStatic fun resolvePositions(definitions: List<PdfListDefinition>, steps: List<PdfListStep>): List<PdfListPosition> =
        resolve(definitions, steps, ::PdfListPosition)

    private fun <T> resolve(definitions: List<PdfListDefinition>, steps: List<PdfListStep>,
        result: (PdfListValue, PdfListDefinition, IntArray) -> T): List<T> {
        require(definitions.size <= 128 && steps.size <= 2_000) { "Numbering budget exceeded" }
        val byId = definitions.associateBy { it.id }
        require(byId.size == definitions.size) { "Duplicate list instance" }
        require(definitions.groupBy { it.sequenceId }.values.all { group -> group.map { it.levels.size }.distinct().size == 1 }) { "Incompatible shared sequence levels" }
        val counters = mutableMapOf<String, IntArray>()
        var characters = 0
        return Collections.unmodifiableList(steps.map { step ->
            if (Thread.currentThread().isInterrupted) throw PdfRenderException(PdfFailureCode.CANCELLED, "Numbering cancelled")
            val definition = requireNotNull(byId[step.instanceId]) { "Unknown list instance" }
            require(step.level in definition.levels.indices) { "Unknown list level" }
            val rule = definition.levels[step.level]
            val state = counters.getOrPut(definition.sequenceId) { IntArray(definition.levels.size) { -1 } }
            // Word initializes implied ancestors even when the first visible child is a bullet.
            for (ancestor in 0 until step.level) {
                if (state[ancestor] < 0) state[ancestor] = definition.levels[ancestor].start
            }
            state[step.level] = if (step.restart || state[step.level] < 0) rule.start else state[step.level] + 1
            require(state[step.level] <= 1_000_000) { "List counter exceeded" }
            for (index in step.level + 1 until state.size) {
                val ancestor = definition.levels[index].restartAfter ?: (index - 1)
                if (ancestor >= step.level) state[index] = -1
            }
            val text = label(definition, step.level, state::get)
            characters += text.length
            require(characters <= 100_000) { "List label budget exceeded" }
            val printedOrdinal = state[step.level].takeUnless { rule.format in setOf(PdfNumberFormat.BULLET, PdfNumberFormat.NONE) }
            val value = PdfListValue(step.instanceId, step.level, printedOrdinal, text)
            result(value, definition, state)
        })
    }

    internal fun label(definition: PdfListDefinition, level: Int, counter: (Int) -> Int): String {
        val rule = definition.levels[level]
        if (rule.format == PdfNumberFormat.BULLET) {
            require('%' !in rule.pattern) { "Bullet placeholders are unsupported" }
            return rule.pattern
        }
        return placeholders.replace(rule.pattern) { match ->
            val index = match.groupValues[1].toInt() - 1
            require(index <= level && counter(index) >= 0) { "Unresolved list placeholder" }
            val format = definition.levels[index].format
            format(counter(index), if (rule.legal && format != PdfNumberFormat.NONE) PdfNumberFormat.DECIMAL else format)
        }.also { require('%' !in it) { "Invalid list placeholder" } }
    }

    private val placeholders = Regex("%([1-9])")

    internal fun format(value: Int, format: PdfNumberFormat): String = when (format) {
        PdfNumberFormat.NONE -> ""
        PdfNumberFormat.DECIMAL -> value.toString()
        PdfNumberFormat.DECIMAL_ZERO -> value.toString().padStart(2, '0')
        PdfNumberFormat.LOWER_LETTER, PdfNumberFormat.UPPER_LETTER -> {
            require(value > 0) { "Alphabetic numbering requires a positive value" }
            val repetitions = (value - 1) / 26 + 1
            require(repetitions <= 256) { "Alphabetic list label budget exceeded" }
            ('a'.code + (value - 1) % 26).toChar().toString().repeat(repetitions)
                .let { if (format == PdfNumberFormat.UPPER_LETTER) it.uppercase(Locale.ROOT) else it }
        }
        PdfNumberFormat.LOWER_ROMAN, PdfNumberFormat.UPPER_ROMAN -> {
            require(value in 1..3999) { "Roman numbering is outside the qualified range" }
            var n = value; val result = StringBuilder()
            for ((amount, symbol) in listOf(1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC", 50 to "L", 40 to "XL", 10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I")) {
                while (n >= amount) { result.append(symbol); n -= amount }
            }
            result.toString().let { if (format == PdfNumberFormat.LOWER_ROMAN) it.lowercase(Locale.ROOT) else it }
        }
        PdfNumberFormat.HEBREW_NUMERAL -> hebrewNumeral(value)
        PdfNumberFormat.BULLET -> throw IllegalArgumentException("Bullet ancestors cannot form numeric labels")
    }

    private fun hebrewNumeral(value: Int): String {
        require(value in 1..299) { "Hebrew numbering is outside the qualified range" }
        val hundreds = listOf("", "ק", "ר")[value / 100]
        val remainder = value % 100
        val lower = when (remainder) {
            15 -> "טו"
            16 -> "טז"
            else -> listOf("", "י", "כ", "ל", "מ", "נ", "ס", "ע", "פ", "צ")[remainder / 10] +
                listOf("", "א", "ב", "ג", "ד", "ה", "ו", "ז", "ח", "ט")[remainder % 10]
        }
        return hundreds + lower
    }

}
