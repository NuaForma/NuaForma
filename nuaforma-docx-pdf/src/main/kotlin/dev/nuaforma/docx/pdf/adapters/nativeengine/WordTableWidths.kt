package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfPreferredWidth
import java.math.BigDecimal
import javax.xml.namespace.QName

/** Validate original width preferences before a DOCX binding library can discard attributes. */
internal object WordTableWidths {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    private fun validateSource(root: XmlElement, reject: (XmlElement, String) -> Nothing): Boolean {
        var changed = false
        for (parent in root.descendants()) if (parent.name.namespaceURI == word && parent.name.localPart in setOf("tblPr", "tcPr")) {
            for (name in listOf("tblW", "tcW", "tblLayout", "noWrap", "hideMark")) {
                val matches = parent.elements().filter { it.name.namespaceURI == word && it.name.localPart == name }
                if (matches.size < 2) continue
                if (parent.name.localPart == "tblPr" && name == "tblLayout" && matches.size == 2 &&
                    layoutType(matches[0], reject) == layoutType(matches[1], reject)) {
                    parent.children.remove(matches[1])
                    changed = true
                } else reject(matches[1], "Duplicate table width property")
            }
        }
        for (exception in root.descendants().filter { it.name == QName(word, "tblPrEx") }) {
            val alignments = exception.elements().filter { it.name.localPart == "jc" }
            if (alignments.size > 1) reject(alignments[1], "Duplicate original row justification")
            for (alignment in alignments) {
                if (alignment.name.namespaceURI != word) reject(alignment, "Invalid row justification namespace")
                validate(alignment, setOf("val"), reject)
                if (alignment.attribute(word, "val") !in setOf("left", "center", "right")) {
                    reject(alignment, "Invalid original row justification")
                }
            }
        }
        for (node in root.descendants()) if (node.name.localPart in setOf("tblW", "tcW", "tblLayout", "noWrap", "hideMark")) {
            if (node.name.namespaceURI != word) reject(node, "Unsupported table width namespace")
            when (node.name.localPart) {
                "tblLayout" -> layoutType(node, reject)
                "noWrap", "hideMark" -> cellToggle(node, reject)
                else -> {
                    validate(node, setOf("w", "type"), reject)
                    measurement(node, reject)
                }
            }
        }
        return changed
    }

    /** Canonicalize validated numbers and cell toggles before DOCX binding. */
    fun normalizeSource(root: XmlElement, reject: (XmlElement, String) -> Nothing): Boolean {
        var changed = validateSource(root, reject)
        for (node in root.descendants()) {
            if (node.name.namespaceURI != word) continue
            val (attribute, canonical) = when (node.name.localPart) {
                "tblW", "tcW" -> "w" to measurement(node, reject).toString()
                "noWrap", "hideMark" -> "val" to cellToggle(node, reject).toString()
                else -> continue
            }
            val raw = node.attribute(word, attribute) ?: continue
            if (raw != canonical) {
                node.attributes[QName(word, attribute)] = canonical
                changed = true
            }
        }
        return changed
    }

    private fun layoutType(node: XmlElement, reject: (XmlElement, String) -> Nothing): String {
        validate(node, setOf("type"), reject)
        return when (val type = node.attribute(word, "type")) {
            "fixed", "autofit" -> type
            else -> reject(node, "Unsupported table layout")
        }
    }

    fun preferred(node: XmlElement, reject: (XmlElement, String) -> Nothing): PdfPreferredWidth? {
        validate(node, setOf("w", "type"), reject)
        val width = measurement(node, reject)
        return when (node.attribute(word, "type") ?: "dxa") {
            "auto", "nil" -> null
            "dxa" -> PdfPreferredWidth.points(width / 20f)
            "pct" -> if (width <= 5_000) PdfPreferredWidth.percent(width / 50f)
                else reject(node, "An overwide table percentage requires a qualified saved grid")
            else -> reject(node, "Unsupported preferred width unit")
        }
    }

    /** Percentages beyond the text area are resolved against a physical page by the adapter. */
    fun overwidePercentage(node: XmlElement?, reject: (XmlElement, String) -> Nothing): Float? =
        node?.takeIf { it.name == QName(word, "tblW") && it.attribute(word, "type") == "pct" }
            ?.let { measurement(it, reject) }?.takeIf { it > 5_000 }?.div(50f)

    /** Each saved cell or span must also agree with its percentage of the stored grid. */
    fun matchesSavedPercentageGrid(rows: List<XmlElement>, widths: List<Float>, allowTrailingGap: Boolean = false): Boolean {
        val tableWidth = widths.sum()
        return rows.isNotEmpty() && rows.all { row ->
            if (row.child("tblPrEx") != null) return@all false
            val trailing = WordTableOmittedGrid.savedPercentageTail(row.child("trPr"), widths, allowTrailingGap)
                ?: return@all false
            var column = 0
            for (cell in row.elements().filter { it.name == QName(word, "tc") }) {
                val properties = cell.child("tcPr") ?: return@all false
                val span = properties.child("gridSpan")?.let { it.attribute(word, "val")?.toIntOrNull() ?: return@all false } ?: 1
                if (span !in 1..(widths.size - column) || cell.elements().any { it.name != QName(word, "p") && it.name != QName(word, "tcPr") })
                    return@all false
                val preferred = properties.child("tcW") ?: return@all false
                if (preferred.attribute(word, "type") != "pct") return@all false
                val percent = preferred.attribute(word, "w")?.toIntOrNull()?.takeIf { it in 1..5_000 } ?: return@all false
                val expected = tableWidth * percent / 5_000f
                if (kotlin.math.abs(widths.subList(column, column + span).sum() - expected) > tableWidth / 5_000f + .05f)
                    return@all false
                column += span
            }
            column == widths.size - trailing
        }
    }

    data class FixedPercentageGrid(val widths: List<Float>, val leftInset: Float)

    /** Word fits a complete percentage grid between the centers of its exterior cell rules. */
    fun fixedPercentageGrid(rows: List<XmlElement>, widths: List<Float>, preferred: Float): FixedPercentageGrid? {
        if (!matchesSavedPercentageGrid(rows, widths)) return null

        val cells = rows.map { row -> row.elements().filter { it.name == QName(word, "tc") } }
        if (cells.any { line -> line.size != widths.size || line.any { cell ->
                cell.child("tcPr")?.let { it.child("gridSpan") != null || it.child("vMerge") != null } != false
            } }) return null
        val (left, right) = endRuleInsets(cells) ?: return null
        val available = preferred - left - right
        val saved = widths.sum()
        val tolerance = if (left == 0f && right == 0f) 1.051f else .051f
        if (available < widths.size || saved - available !in -tolerance.. .051f) return null
        return FixedPercentageGrid(widths.map { it * available / saved }, left)
    }

    data class AutomaticPercentageOutline(val width: Float, val leftInset: Float)

    /** Prefer content-based widths for complete outlined rows sharing the same percentage preferences. */
    fun automaticPercentageOutline(rows: List<XmlElement>, widths: List<Float>, preferred: Float): AutomaticPercentageOutline? {
        val cells = rows.map { row ->
            if (row.child("tblPrEx") != null ||
                row.child("trPr")?.let { it.child("gridBefore") != null || it.child("gridAfter") != null } == true) return null
            row.elements().filter { it.name == QName(word, "tc") }
        }
        if (cells.none { it.size == 1 }) return null
        val ordinary = mutableSetOf<List<Int>>()
        for (row in cells) {
            if (row.size != 1 && row.size != widths.size) return null
            val preferences = row.map { cell ->
                val properties = cell.child("tcPr") ?: return null
                val span = properties.child("gridSpan")?.attribute(word, "val")?.toIntOrNull() ?: 1
                val expectedSpan = if (row.size == 1) widths.size else 1
                if (properties.child("vMerge") != null || span != expectedSpan) return null
                if (cell.elements().any { it.name != QName(word, "p") && it.name != QName(word, "tcPr") }) return null
                val borders = properties.child("tcBorders") ?: return null
                if (listOf("top", "bottom", "left", "right").any { edge ->
                        borders.child(edge)?.attribute(word, "val") != "single"
                    }) return null
                val cellWidth = properties.child("tcW") ?: return null
                if (cellWidth.attribute(word, "type") != "pct") return null
                cellWidth.attribute(word, "w")?.toIntOrNull()?.takeIf { it in 1..5_000 } ?: return null
            }
            if (preferences.sum() != 5_000) return null
            if (row.size > 1) ordinary += preferences
        }
        if (ordinary.size != 1) return null
        val (left, right) = endRuleInsets(cells) ?: return null
        val available = preferred - left - right
        if (left <= 0f || right <= 0f || kotlin.math.abs(available - widths.sum()) > .051f) return null
        return AutomaticPercentageOutline(available, left)
    }

    private fun endRuleInsets(rows: List<List<XmlElement>>): Pair<Float, Float>? {
        fun inset(cell: XmlElement, side: String): Float? {
            val edge = cell.child("tcPr")?.child("tcBorders")?.child(side) ?: return 0f
            if (edge.attribute(word, "val") in setOf("nil", "none")) return 0f
            if (edge.attribute(word, "val") != "single") return null
            return edge.attribute(word, "sz")?.toIntOrNull()?.takeIf { it in 2..24 }?.div(16f)
        }
        val insets = rows.map { cells ->
            val left = inset(cells.first(), "left") ?: return null
            val right = inset(cells.last(), "right") ?: return null
            left to right
        }
        return insets.distinct().singleOrNull()
    }

    /** Check that complete fixed rows retain the same grid to within one rounded twip per cell. */
    fun matchesRoundedPhysicalGrid(rows: List<XmlElement>, widths: List<Float>): Boolean = rows.isNotEmpty() && rows.all { row ->
        val physical = physicalRowWidths(row, widths.size) ?: return@all false
        physical.withIndex().all { (index, width) -> width / 20f - widths[index] in -0.001f..0.051f }
    }

    fun matchesExactPhysicalGrid(rows: List<XmlElement>, widths: List<Float>, allowVerticalContinuations: Boolean = false): Boolean =
        rows.isNotEmpty() && rows.all { row ->
            val physical = physicalRowWidths(row, widths.size, allowVerticalContinuations) ?: return@all false
            physical.withIndex().all { (index, width) -> width / 20f == widths[index] }
        }

    /** A short horizontal Gothic label preserves the preferred physical width of its single cell. */
    fun normalizeSavedGothicLabelCell(rows: List<XmlElement>, widths: List<Float>): Boolean {
        if (widths.size != 1 || !matchesExactPhysicalGrid(rows, widths)) return false
        val row = rows.singleOrNull() ?: return false
        val cell = row.child("tc") ?: return false
        val properties = cell.child("tcPr") ?: return false
        if (properties.child("vAlign")?.attribute(word, "val") != "center" || properties.child("noWrap") != null ||
            properties.child("textDirection") != null || row.child("tblPrEx") != null) return false
        val paragraph = cell.elements().singleOrNull { it.name != QName(word, "tcPr") }
            ?.takeIf { it.name == QName(word, "p") } ?: return false
        val runs = paragraph.elements().filter { it.name != QName(word, "pPr") }
        val leadingBreaks = runs.takeWhile { run ->
            run.name == QName(word, "r") && run.attributes.keys.all { it == QName(word, "rsidRPr") } &&
                run.child("rPr")?.elements().orEmpty().all {
                    it.name.namespaceURI == word && it.name.localPart in setOf("rFonts", "b", "bCs", "sz", "szCs") &&
                        it.elements().isEmpty()
                } &&
                run.elements().singleOrNull { it.name != QName(word, "rPr") }?.let { marker ->
                    marker.name == QName(word, "br") && marker.attributes == mapOf(QName(word, "type") to "page") &&
                        marker.children.all { it is XmlText && it.text.isBlank() }
                } == true
        }
        if (leadingBreaks.size > 2) return false
        val labels = runs.drop(leadingBreaks.size)
        var characters = 0
        val plainLabel = labels.isNotEmpty() && labels.all { run ->
            val fonts = run.child("rPr")?.child("rFonts")
            val face = fonts?.attribute(word, "eastAsia")
            val text = run.elements().filter { it.name != QName(word, "rPr") }
            run.name == QName(word, "r") && WordEastAsianFontSelection.isGothic(face) &&
                fonts?.attribute(word, "ascii") == face && fonts?.attribute(word, "hAnsi") == face && text.isNotEmpty() &&
                text.all { node -> node.name == QName(word, "t") && node.children.all { child ->
                    child is XmlText && child.text.codePoints().allMatch { point ->
                        ++characters <= 24 && (point == 0x3000 || Character.UnicodeScript.of(point) in setOf(Character.UnicodeScript.HAN,
                            Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA))
                    }
                } }
        } && characters > 0
        if (!plainLabel) return false
        // Word ignores page breaks before the label inside this single-cell table.
        paragraph.children.removeAll(leadingBreaks.toSet())
        return true
    }

    fun fitsSavedGothicSpanningGrid(rows: List<XmlElement>, tracking: Float): Boolean = rows.all { row ->
        row.elements().filter { it.name == QName(word, "tc") }.all cellFits@{ cell ->
            val properties = cell.child("tcPr") ?: return@cellFits false
            val points = properties.child("tcW")?.attribute(word, "w")?.toIntOrNull()?.div(20f) ?: return@cellFits false
            properties.child("tcMar") == null && properties.child("textDirection") == null &&
                cell.elements().filter { it.name == QName(word, "p") }.all { paragraph ->
                    fitsGothicGridParagraph(paragraph, points, tracking)
                }
        }
    }

    private fun fitsGothicGridParagraph(paragraph: XmlElement, points: Float, tracking: Float): Boolean {
        var wordWidth = 0f
        for (run in paragraph.elements().filterNot { it.name == QName(word, "pPr") }) {
            if (run.name != QName(word, "r")) return false
            val properties = run.child("rPr") ?: return false
            val face = properties.child("rFonts") ?: return false
            val family = face.attribute(word, "eastAsia")
            val size = properties.child("sz")?.attribute(word, "val")?.toIntOrNull()?.div(2f) ?: return false
            if (!WordEastAsianFontSelection.isGothic(family) || face.attribute(word, "ascii") != family ||
                face.attribute(word, "hAnsi") != family || size !in 8f..20f ||
                properties.elements().any { it.name.localPart in setOf("w", "spacing", "fitText") }) return false
            val advance = size + tracking
            // Leave room for standard horizontal cell margins and an opening or closing glyph at a break.
            val maximumWord = points - 12f - advance
            if (maximumWord < 2 * advance) return false
            for (text in run.elements().filterNot { it === properties }) {
                if (text.name != QName(word, "t")) return false
                for (value in text.children.filterIsInstance<XmlText>()) {
                    for (character in value.text) {
                        wordWidth = when {
                            character in '!'..'~' -> wordWidth + advance
                            character == ' ' || WordEastAsianFontSelection.usesJapaneseFrameSlot(character.code) -> 0f
                            else -> return false
                        }
                        if (wordWidth > maximumWord) return false
                    }
                }
            }
        }
        return true
    }

    /** Equal explicit rows can replace a saved distribution if they match the expected table width. */
    fun commonPhysicalGrid(rows: List<XmlElement>, savedWidths: List<Float>, expectedWidth: Float = savedWidths.sum()): List<Float>? {
        val first = rows.firstOrNull()?.let { physicalRowWidths(it, savedWidths.size) } ?: return null
        if (kotlin.math.abs(first.sum() / 20f - expectedWidth) >= .01f ||
            rows.drop(1).any { physicalRowWidths(it, savedWidths.size) != first }) return null
        return first.map { it / 20f }
    }

    /** A simple table can reconstruct a missing grid when every row declares the same physical cell widths. */
    fun gridFromPhysicalRows(rows: List<XmlElement>): List<Float>? {
        val firstRow = rows.firstOrNull() ?: return null
        val columns = firstRow.elements().count { it.name == QName(word, "tc") }
        if (columns !in 1..16) return null
        val first = physicalRowWidths(firstRow, columns) ?: return null
        if (first.sumOf(Int::toLong) > 288_000L || rows.drop(1).any { physicalRowWidths(it, columns) != first }) return null
        return first.map { it / 20f }
    }

    /** The saved grid can corroborate Word's proportional scaling of complete column preferences. */
    fun matchesProportionalPhysicalGrid(rows: List<XmlElement>, widths: List<Float>, table: Float): Boolean {
        if (rows.size < 4 || kotlin.math.abs(widths.sum() - table) >= .01f ||
            !completeSpanningRow(rows.first(), widths.size, table) || !completeSpanningRow(rows.last(), widths.size, table))
            return false

        val maxima = IntArray(widths.size)
        for (row in rows.subList(1, rows.lastIndex)) {
            val preferences = physicalRowWidths(row, widths.size) ?: return false
            for ((index, width) in preferences.withIndex()) {
                maxima[index] = maxOf(maxima[index], width)
            }
        }
        val total = maxima.sum()
        if (total / 20f <= table) return false
        var savedEdge = 0f
        var preferenceEdge = 0
        for ((index, width) in widths.withIndex()) {
            savedEdge += width
            preferenceEdge += maxima[index]
            val scaledEdge = table * preferenceEdge / total
            // Up to three twips for rounding of individual columns and their shared boundaries.
            if (kotlin.math.abs(savedEdge - scaledEdge) > 3f / 20f + .001f) return false
        }
        return true
    }

    private fun completeSpanningRow(row: XmlElement, columns: Int, width: Float): Boolean {
        val properties = row.child("trPr")
        if (properties?.elements().orEmpty().any { it.name.localPart in setOf("gridBefore", "gridAfter", "wBefore", "wAfter") })
            return false
        val cell = row.elements().singleOrNull { it.name == QName(word, "tc") } ?: return false
        val format = cell.child("tcPr") ?: return false
        val preference = format.child("tcW") ?: return false
        if (format.child("gridSpan")?.attribute(word, "val")?.toIntOrNull() != columns || format.child("vMerge") != null ||
            cell.elements().any { it.name.namespaceURI != word || it.name.localPart !in setOf("tcPr", "p") } ||
            preference.attribute(word, "type") != "dxa") return false
        return preference.attribute(word, "w")?.toIntOrNull()?.div(20f) == width
    }

    fun matchesSavedAutomaticGrid(rows: List<XmlElement>, widths: List<Float>, withOmission: Boolean): Boolean {
        if (rows.size < 2 || widths.size < 2) return false
        return rows.withIndex().all { (index, row) ->
            val properties = row.child("trPr")
            if (properties?.child("gridBefore") != null || properties?.child("wBefore") != null) return@all false
            val omit = properties?.child("gridAfter")
            val omittedWidth = properties?.child("wAfter")
            val trailing = if (index != 0 || !withOmission) {
                if (omit != null || omittedWidth != null) return@all false
                0
            } else {
                val count = omit?.attribute(word, "val")?.toIntOrNull() ?: return@all false
                if (count != 1 || omittedWidth?.attribute(word, "type") != "dxa" ||
                    omittedWidth.attribute(word, "w")?.toIntOrNull()?.div(20f) != widths.last()) return@all false
                count
            }
            matchesSpanningRow(row, widths, trailing, shorterFullSpan = !withOmission && index == rows.lastIndex)
        }
    }

    fun matchesSavedTrailingOmissions(rows: List<XmlElement>, widths: List<Float>, allowCellBorders: Boolean = false,
                                      allowVerticalContinuations: Boolean = false): Boolean {
        if (rows.size < 2 || widths.size < 2 || widths.last() !in .05f..6f) return false
        var omitted = false
        for ((index, row) in rows.withIndex()) {
            val properties = row.child("trPr")
            if (properties?.child("gridBefore") != null || properties?.child("wBefore") != null) return false
            val count = properties?.child("gridAfter")
            val width = properties?.child("wAfter")
            val trailing = if (count == null && width == null) {
                if (omitted) return false
                0
            } else {
                if (index == 0 || count?.attribute(word, "val") != "1" || width?.attribute(word, "type") != "dxa" ||
                    width.attribute(word, "w")?.toIntOrNull()?.div(20f) != widths.last()) return false
                omitted = true
                1
            }
            if (!matchesSpanningRow(row, widths, trailing, shorterFullSpan = false, allowCellBorders = allowCellBorders,
                    allowVerticalContinuations = allowVerticalContinuations)) return false
        }
        return omitted
    }

    fun matchesBorderedInteriorOmission(rows: List<XmlElement>, widths: List<Float>): Boolean {
        if (rows.size < 3 || widths.size < 2) return false
        var omitted = false
        var hasCellBorders = false
        for ((index, row) in rows.withIndex()) {
            val properties = row.child("trPr")
            if (properties?.child("gridBefore") != null || properties?.child("wBefore") != null || row.child("tblPrEx") != null)
                return false
            val count = properties?.child("gridAfter")
            val width = properties?.child("wAfter")
            val trailing = if (count == null && width == null) 0 else {
                if (omitted || index == 0 || index == rows.lastIndex || count?.attribute(word, "val") != "1" ||
                    width?.attribute(word, "type") != "dxa" ||
                    width.attribute(word, "w")?.toIntOrNull()?.div(20f) != widths.last()) return false
                omitted = true
                1
            }
            if (!matchesSpanningRow(row, widths, trailing, shorterFullSpan = false)) return false
            hasCellBorders = hasCellBorders || row.elements().any { cell ->
                cell.child("tcPr")?.child("tcBorders")?.elements()?.any { edge ->
                    edge.attribute(word, "val") == "single"
                } == true
            }
        }
        return omitted && hasCellBorders
    }

    fun matchesLegacyBorderlessOmissions(rows: List<XmlElement>, widths: List<Float>): Boolean {
        if (widths.size != 3 || widths.last() !in .05f..6f) return false
        var fullRows = 0
        for (row in rows) {
            val properties = row.child("trPr")
            if (properties?.child("gridBefore") != null || properties?.child("wBefore") != null || row.child("tblPrEx") != null)
                return false
            val count = properties?.child("gridAfter")
            val width = properties?.child("wAfter")
            val trailing = if (count == null && width == null) {
                fullRows++
                0
            } else {
                if (count?.attribute(word, "val") != "1" || width?.attribute(word, "type") != "dxa" ||
                    width.attribute(word, "w")?.toIntOrNull()?.div(20f) != widths.last()) return false
                1
            }
            val cells = row.elements().filter { it.name == QName(word, "tc") }
            if (cells.size != 2 || cells.first().child("tcPr")?.child("gridSpan") != null ||
                !matchesSpanningRow(row, widths, trailing, shorterFullSpan = false, allowCellBorders = false)) return false
        }
        return fullRows in 1 until rows.size
    }

    fun matchesSavedLeadingOmission(rows: List<XmlElement>, widths: List<Float>): Boolean {
        if (rows.size < 2 || widths.size != 2 || widths.first() !in .05f..2f) return false
        return rows.withIndex().all { (index, row) ->
            if (row.elements().count { it.name == QName(word, "tc") } != 1) return@all false
            val properties = row.child("trPr")
            if (properties?.child("gridAfter") != null || properties?.child("wAfter") != null) return@all false
            val omission = properties?.child("gridBefore")
            val omittedWidth = properties?.child("wBefore")
            val leading = if (index == 0) {
                if (omission?.attribute(word, "val") != "1" || omittedWidth?.attribute(word, "type") != "dxa" ||
                    omittedWidth.attribute(word, "w")?.toIntOrNull()?.div(20f) != widths.first()) return@all false
                1
            } else {
                if (omission != null || omittedWidth != null) return@all false
                0
            }
            matchesSpanningRow(row, widths, 0, shorterFullSpan = false, leading = leading)
        }
    }

    fun matchesLegacyAnchorLeadingOmissions(rows: List<XmlElement>, widths: List<Float>): Boolean {
        if (rows.size < 2 || widths.size < 2) return false
        var omitted = false
        for ((index, row) in rows.withIndex()) {
            val properties = row.child("trPr")
            if (properties?.child("gridAfter") != null || properties?.child("wAfter") != null) return false
            val count = properties?.child("gridBefore")
            val width = properties?.child("wBefore")
            val leading = if (count == null && width == null) {
                if (omitted) return false
                0
            } else {
                if (index == 0 || count?.attribute(word, "val") != "1" || width?.attribute(word, "type") != "dxa" ||
                    width.attribute(word, "w")?.toIntOrNull()?.div(20f) != widths.first()) return false
                omitted = true
                1
            }
            if (!matchesSpanningRow(row, widths, trailing = 0, shorterFullSpan = false, leading = leading)) return false
        }
        return omitted
    }

    fun matchesExactSpanningGrid(rows: List<XmlElement>, widths: List<Float>, allowCellBorders: Boolean = false,
                                 allowVerticalContinuations: Boolean = false): Boolean =
        rows.isNotEmpty() && rows.all { row ->
            row.child("trPr")?.elements().orEmpty().none {
                it.name.localPart in setOf("gridBefore", "gridAfter", "wBefore", "wAfter")
            } && matchesSpanningRow(row, widths, 0, shorterFullSpan = false, allowCellBorders = allowCellBorders,
                allowVerticalContinuations = allowVerticalContinuations)
        }

    fun centeredHeadingPhysicalWidths(rows: List<XmlElement>): List<Float>? {
        val detail = rows.getOrNull(1) ?: return null
        val widths = physicalRowWidths(detail, 2)?.map { it / 20f } ?: return null
        return widths.takeIf { it.all { width -> width >= 1f } && matchesTwoColumnsWithFullHeading(rows, it) }
    }

    fun matchesTwoColumnsWithFullHeading(rows: List<XmlElement>, widths: List<Float>): Boolean {
        if (widths.size != 2 || rows.size < 2) return false
        val firstCells = rows.first().elements().filter { it.name == QName(word, "tc") }
        if (firstCells.singleOrNull()?.child("tcPr")?.child("gridSpan")?.attribute(word, "val") != "2") return false
        return rows.drop(1).all { row -> row.elements().count { it.name == QName(word, "tc") } == 2 } &&
            matchesExactSpanningGrid(rows, widths, allowCellBorders = true)
    }

    fun centeredSpanningPhysicalWidths(rows: List<XmlElement>, columns: Int): List<Float>? {
        val firstCells = rows.firstOrNull()?.elements().orEmpty().filter { it.name == QName(word, "tc") }
        val heading = firstCells.singleOrNull()?.child("tcPr")?.child("gridSpan")
        if (heading?.attribute(word, "val")?.toIntOrNull() != columns) return null
        // A complete physical row confirms each column independently of any merged or automatic cell.
        val widths = rows.firstNotNullOfOrNull { row -> physicalRowWidths(row, columns)?.map { it / 20f } } ?: return null
        return widths.takeIf { rows.all { row ->
            row.child("tblPrEx") == null && row.child("trPr")?.elements().orEmpty().none {
                it.name.localPart in setOf("gridBefore", "gridAfter", "wBefore", "wAfter")
            } && row.elements().filter { it.name == QName(word, "tc") }.none { cell ->
                val properties = cell.child("tcPr")
                properties?.child("vMerge") != null && properties.child("gridSpan") != null
            } && matchesSpanningRow(row, widths, 0, shorterFullSpan = false,
                allowVerticalContinuations = true, allowAutomaticCells = true)
        } }
    }

    private fun matchesSpanningRow(
        row: XmlElement,
        widths: List<Float>,
        trailing: Int,
        shorterFullSpan: Boolean,
        allowCellBorders: Boolean = true,
        leading: Int = 0,
        allowVerticalContinuations: Boolean = false,
        allowAutomaticCells: Boolean = false,
    ): Boolean {
        var start = leading
        for (cell in row.elements().filter { it.name == QName(word, "tc") }) {
            val properties = cell.child("tcPr") ?: return false
            if (!allowVerticalContinuations && properties.child("vMerge") != null || properties.child("noWrap") != null ||
                !allowCellBorders && properties.child("tcBorders") != null ||
                cell.elements().any { it.name.namespaceURI != word || it.name.localPart !in setOf("tcPr", "p") }) return false
            val span = properties.child("gridSpan")?.let {
                it.attribute(word, "val")?.toIntOrNull()?.takeIf { value -> value in 1..widths.size } ?: return false
            } ?: 1
            val end = start + span
            if (end > widths.size - trailing) return false
            val preference = properties.child("tcW") ?: return false
            val points = preference.attribute(word, "w")?.toIntOrNull()?.div(20f) ?: return false
            val gridWidth = widths.subList(start, end).sum()
            if (allowAutomaticCells && span == 1 && preference.attribute(word, "type") == "auto" && points == 0f) {
                start = end
                continue
            }
            if (preference.attribute(word, "type") != "dxa") return false
            if (shorterFullSpan) {
                if (span != widths.size || points >= gridWidth - .001f) return false
            } else if (kotlin.math.abs(points - gridWidth) >= .01f) return false
            start = end
        }
        return start == widths.size - trailing
    }

    private fun physicalRowWidths(row: XmlElement, columns: Int, allowVerticalContinuations: Boolean = false): List<Int>? {
        val rowProperties = row.child("trPr")
        if (rowProperties?.elements().orEmpty().any { it.name.localPart in setOf("gridBefore", "gridAfter", "wBefore", "wAfter") }) return null
        val cells = row.elements().filter { it.name == QName(word, "tc") }
        if (cells.size != columns) return null
        return cells.map { cell ->
            val properties = cell.child("tcPr") ?: return null
            val width = properties.child("tcW") ?: return null
            if (width.attribute(word, "type") != "dxa" || properties.child("gridSpan") != null ||
                !allowVerticalContinuations && properties.child("vMerge") != null ||
                cell.elements().any { it.name.namespaceURI != word || it.name.localPart !in setOf("tcPr", "p") }) return null
            width.attribute(word, "w")?.toIntOrNull()?.takeIf { it > 0 } ?: return null
        }
    }

    fun cellToggle(node: XmlElement, reject: (XmlElement, String) -> Nothing): Boolean {
        validate(node, setOf("val"), reject)
        return when (node.attribute(word, "val")) {
            null, "true", "1", "on" -> true
            "false", "0", "off" -> false
            else -> reject(node, "Invalid Word cell toggle")
        }
    }

    private fun measurement(node: XmlElement, reject: (XmlElement, String) -> Nothing): Int {
        val raw = node.attribute(word, "w") ?: reject(node, "Missing preferred width")
        if (!raw.matches(Regex("[0-9]{1,6}(?:\\.[0-9]{1,6})?%?"))) reject(node, "Invalid preferred width measurement")
        val percent = raw.endsWith('%')
        val value = raw.removeSuffix("%").toBigDecimal()
        val unit = node.attribute(word, "type") ?: "dxa"
        if (percent && unit != "pct") reject(node, "Percentage spelling requires percentage width units")
        return when (unit) {
            "auto", "nil" -> {
                if (value.signum() != 0) reject(node, "Automatic widths require zero measurement")
                0
            }
            "dxa" -> {
                if (value > BigDecimal(288_000)) reject(node, "Invalid preferred physical width")
                // Word truncates positive fractional twips; do not round them upwards.
                value.toInt()
            }
            "pct" -> {
                val fiftieths = if (percent) value * BigDecimal(50) else value
                val maximum = if (node.name == QName(word, "tblW")) 10_000 else 5_000
                if (fiftieths > BigDecimal(maximum)) reject(node, "Preferred percentage exceeds the qualified width")
                try { fiftieths.intValueExact() }
                catch (_: ArithmeticException) { reject(node, "Preferred percentage is not an exact fiftieth") }
            }
            else -> reject(node, "Unsupported preferred width unit")
        }
    }

    private fun validate(node: XmlElement, attributes: Set<String>, reject: (XmlElement, String) -> Nothing) {
        if (node.attributes.keys.any { it.namespaceURI != word || it.localPart !in attributes } || node.elements().isNotEmpty() ||
            node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) reject(node, "Unsupported table width structure")
    }

    private fun XmlElement.child(name: String): XmlElement? = elements().singleOrNull { it.name == QName(word, name) }

}
