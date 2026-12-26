package dev.nuaforma.pdf.internal

import dev.nuaforma.pdf.PdfEastAsianLineBreakRules
import dev.nuaforma.pdf.PdfInline
import dev.nuaforma.pdf.PdfSemanticRole
import dev.nuaforma.pdf.PdfTextRun
import java.util.BitSet

/** Character-oriented East Asian line breaks across adjacent runs without crossing layout controls. */
internal object EastAsianLineBreaks {
    private val unshapedScripts = setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA)

    fun isUnshapedScript(script: Character.UnicodeScript): Boolean = script in unshapedScripts

    fun offsets(runs: List<PdfInline>, rules: PdfEastAsianLineBreakRules?, keepNoteWithPrevious: Boolean): BitSet {
        val breaks = BitSet()
        val noteStarts = BitSet()
        val horizontalBarEnds = BitSet()
        var sourceOffset = 0
        val sequence = StringBuilder()
        for (run in runs) {
            PageLayouter.checkCancellation()
            if (run is PdfTextRun) {
                if (keepNoteWithPrevious && run.semantics?.role == PdfSemanticRole.NOTE_REFERENCE)
                    noteStarts.set(sourceOffset + sequence.length)
                if (run.style.eastAsianDashAndEllipsis) {
                    for ((index, character) in run.text.withIndex()) {
                        if (character == '\u2015') horizontalBarEnds.set(sourceOffset + sequence.length + index + 1)
                    }
                }
                sequence.append(run.text)
            } else {
                add(sequence, sourceOffset, breaks, horizontalBarEnds, rules)
                sourceOffset += sequence.length + 1
                sequence.setLength(0)
            }
        }
        add(sequence, sourceOffset, breaks, horizontalBarEnds, rules)
        // A superscript note marker in ordinary body text follows the preceding character.
        breaks.andNot(noteStarts)
        return breaks
    }

    private fun add(sequence: CharSequence, offset: Int, result: BitSet, horizontalBarEnds: BitSet,
                    rules: PdfEastAsianLineBreakRules?) {
        if (sequence.isEmpty() || sequence.codePoints().noneMatch { isUnshapedScript(Character.UnicodeScript.of(it)) }) return
        var left = Character.codePointAt(sequence, 0)
        var boundary = Character.charCount(left)
        while (boundary < sequence.length) {
            if (boundary % 1024 < 2) PageLayouter.checkCancellation()
            val right = Character.codePointAt(sequence, boundary)
            if (left != 0x00A0 && right != 0x00A0 && (eastAsian(left) || eastAsian(right) || horizontalBarEnds[offset + boundary]) &&
                rules?.permitsBoundary(left, right) != false)
                result.set(offset + boundary)
            left = right
            boundary += Character.charCount(right)
        }
    }

    fun canJustifyCharacter(point: Int): Boolean = eastAsian(point) || point in 0x201C..0x201D || point == 0x30FB

    fun isDashOrEllipsis(point: Int): Boolean = point == 0x2014 || point == 0x2026

    fun isAsciiLetter(char: Char): Boolean = char in 'A'..'Z' || char in 'a'..'z'

    fun hasWideAdvance(point: Int): Boolean =
        isUnshapedScript(Character.UnicodeScript.of(point)) ||
            point in 0x3001..0x303F || point in 0xFF01..0xFF60 || point in 0xFFE0..0xFFE6

    private fun eastAsian(point: Int): Boolean = isUnshapedScript(Character.UnicodeScript.of(point)) ||
        point in 0x3000..0x303F || point in 0xFF00..0xFFEF || point == 0x30FC
}
