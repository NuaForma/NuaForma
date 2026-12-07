package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName
import kotlin.math.abs

/** Qualifies omitted edge slots whose specified widths agree with the original physical grid. */
internal object WordTableOmittedGrid {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private data class EdgeWidth(val amount: Int, val percentage: Boolean, val source: XmlElement)

    fun validateSource(root: XmlElement, reject: (XmlElement, String) -> Nothing) {
        for (node in root.descendants().filter { it.name.namespaceURI == word && it.name.localPart == "trPr" }) {
            side(node, "Before", reject)
            side(node, "After", reject)
        }
    }

    fun read(properties: XmlElement?, widths: List<Float>, allowTrailingPercentage: Boolean = false,
             reject: (XmlElement, String) -> Nothing): Pair<Int, Int> {
        if (properties == null) return 0 to 0
        val (leading, before) = side(properties, "Before", reject)
        val (trailing, after) = side(properties, "After", reject)
        if (leading + trailing >= widths.size) reject(properties, "Omitted columns leave no table cells")
        before?.let { if (abs(it.amount / 20f - widths.take(leading).sum()) > .001f)
            reject(it.source, "Leading omission width differs from the declared table grid") }
        after?.let { width ->
            val trailingWidth = widths.takeLast(trailing).sum()
            if (width.percentage) {
                if (!allowTrailingPercentage || !matchesPercentage(width.amount, trailingWidth, widths))
                    reject(width.source, "Trailing omission percentage differs from the qualified fixed table grid")
            } else if (abs(width.amount / 20f - trailingWidth) > .001f) {
                reject(width.source, "Trailing omission width differs from the declared table grid")
            }
        }
        return leading to trailing
    }

    /** Verify the small trailing slot of a fixed saved percentage grid without rescaling its other cells. */
    fun savedPercentageTail(properties: XmlElement?, widths: List<Float>, allowTail: Boolean): Int? {
        val omissions = properties?.elements()?.filter {
            it.name.localPart in setOf("gridAfter", "gridBefore", "wAfter", "wBefore")
        }.orEmpty()
        if (omissions.isEmpty()) return 0
        if (!allowTail || widths.size < 2 || widths.last() > 2f || omissions.size != 2) return null
        val count = omissions.singleOrNull { it.isLeaf("gridAfter", "val") } ?: return null
        val width = omissions.singleOrNull { it.isLeaf("wAfter", "type", "w") } ?: return null
        if (count.attribute(word, "val") != "1" || width.attribute(word, "type") != "pct") return null
        val amount = width.attribute(word, "w")?.toIntOrNull()?.takeIf { it > 0 } ?: return null
        return 1.takeIf { matchesPercentage(amount, widths.last(), widths) }
    }

    private fun matchesPercentage(amount: Int, edgeWidth: Float, widths: List<Float>): Boolean =
        abs(amount - 5_000.0 * edgeWidth / widths.sum()) <= .501

    /** Word leaves unused trailing grid slots outside the text column in some saved automatic tables. */
    fun trimUnpaintedOverwideTail(table: XmlElement, pageWidth: Float, textWidth: Float) {
        val properties = table.child("tblPr") ?: return
        if (properties.elements().any { it.name.namespaceURI != word ||
                it.name.localPart !in setOf("tblW", "tblBorders", "tblLook", "tblCellMar") }) return
        val declared = properties.child("tblW") ?: return
        val grid = table.child("tblGrid") ?: return
        val columns = grid.elements()
        if (columns.size !in 3..16 || columns.any { !it.isLeaf("gridCol", "w") }) return
        val widths = columns.map { it.attribute(word, "w")?.toIntOrNull()?.takeIf { w -> w in 1..288_000 } ?: return }
        if (declared.physicalWidth("tblW") != widths.sum() || widths.sum() / 20f <= pageWidth) return

        val borders = properties.child("tblBorders") ?: return
        val rules = borders.elements()
        if (rules.size != 6 || rules.any { it.name.namespaceURI != word || it.attribute(word, "val") != "single" } ||
            rules.map { it.name.localPart }.toSet() != setOf("top", "left", "bottom", "right", "insideH", "insideV") ||
            rules.map { it.attributes }.distinct().size != 1) return

        val rows = table.elements().filter { it.name == QName(word, "tr") }
        if (rows.size !in 2..500 || rows.any { row -> row.elements().any { it.name.namespaceURI != word ||
                it.name.localPart !in setOf("trPr", "tc") } }) return
        val cells = rows.map { row -> row.elements().filter { it.name == QName(word, "tc") } }
        val visible = cells.first().size
        if (visible !in 2 until columns.size || cells.last().size != columns.size) return
        val visibleWidth = widths.take(visible).sum()
        if (textWidth - visibleWidth / 20f !in 0f..0.5f) return

        for ((index, row) in rows.withIndex()) {
            val rowCells = cells[index]
            if (rowCells.size !in visible..columns.size || index > 0 && rowCells.size < cells[index - 1].size) return
            val trPr = row.child("trPr")
            val count = columns.size - rowCells.size
            if (trPr?.let { it.attributes.isNotEmpty() || it.hasText() || it.elements().any { child ->
                    child.name.namespaceURI != word || child.name.localPart !in setOf("gridAfter", "wAfter")
                } } == true ||
                (trPr?.child("gridAfter")?.takeIf { it.isLeaf("gridAfter", "val") }?.attribute(word, "val")?.toIntOrNull() ?: 0) != count ||
                (trPr?.child("wAfter")?.physicalWidth("wAfter") ?: 0) != widths.takeLast(count).sum()) return

            val mark = rowCells[visible - 1].blankMark()
            for ((column, cell) in rowCells.withIndex()) {
                val cellProperties = cell.child("tcPr") ?: return
                if (cellProperties.child("tcW")?.physicalWidth("tcW") != widths[column] || cellProperties.child("vMerge") != null ||
                    cellProperties.child("gridSpan") != null) return
                if (column < visible) continue
                if (cell.attributes.isNotEmpty() || cell.hasText() || cell.elements().size != 2 ||
                    !unpaintedTailCell(cellProperties, column == visible) ||
                    mark == null || cell.blankMark()?.let { sameElement(mark, it) } != true) return
            }
        }

        for ((index, row) in rows.withIndex()) {
            row.child("trPr")?.let(row.children::remove)
            row.children.removeAll(cells[index].drop(visible).toSet())
        }
        grid.children.removeAll(columns.drop(visible).toSet())
        declared.attributes[QName(word, "w")] = visibleWidth.toString()
    }

    private fun unpaintedTailCell(properties: XmlElement, first: Boolean): Boolean {
        if (properties.attributes.isNotEmpty() || properties.hasText() || properties.elements().size != 3 ||
            properties.elements().any { it.name.namespaceURI != word || it.name.localPart !in setOf("tcW", "tcBorders", "shd") }) return false
        val shade = properties.child("shd") ?: return false
        if (!shade.isLeaf("shd", "val", "color", "fill") || shade.attribute(word, "val") != "clear" ||
            shade.attribute(word, "color") != "auto" || shade.attribute(word, "fill") != "auto") return false
        val outline = properties.child("tcBorders") ?: return false
        if (outline.attributes.isNotEmpty() || outline.hasText()) return false
        val edges = outline.elements()
        val sides = if (first) setOf("top", "bottom", "right") else setOf("top", "left", "bottom", "right")
        return edges.size == sides.size && edges.map { it.name.localPart }.toSet() == sides &&
            edges.all { it.isLeaf(it.name.localPart, "val") && it.attribute(word, "val") == "nil" }
    }

    private fun XmlElement.blankMark(): XmlElement? {
        val paragraph = elements().filter { it.name == QName(word, "p") }.singleOrNull() ?: return null
        if (paragraph.attributes.isNotEmpty() || paragraph.hasText() || paragraph.elements().size != 1) return null
        val mark = paragraph.child("pPr") ?: return null
        if (mark.attributes.isNotEmpty() || mark.hasText() || mark.elements().size != 2 ||
            mark.child("spacing")?.isLeaf("spacing", "before", "after") != true) return null
        val style = mark.child("rPr") ?: return null
        if (style.attributes.isNotEmpty() || style.hasText() || style.elements().map { it.name }.toSet().size != style.elements().size ||
            style.elements().any {
                when (it.name.localPart) {
                    "rFonts" -> !it.isLeaf("rFonts") && !it.isLeaf("rFonts", "cs")
                    "sz", "szCs" -> !it.isLeaf(it.name.localPart, "val")
                    else -> true
                }
            }) return null
        return mark
    }

    private fun sameElement(a: XmlElement, b: XmlElement): Boolean = a.name == b.name && a.attributes == b.attributes &&
        a.elements().size == b.elements().size && a.elements().zip(b.elements()).all { (left, right) -> sameElement(left, right) }

    private fun XmlElement.child(name: String): XmlElement? = elements().singleOrNull { it.name == QName(word, name) }

    private fun XmlElement.hasText(): Boolean = children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }

    private fun XmlElement.isLeaf(name: String, vararg keys: String): Boolean = this.name == QName(word, name) &&
        attributes.size == keys.size && keys.all { attribute(word, it) != null } && elements().isEmpty() && !hasText()

    private fun XmlElement.physicalWidth(name: String): Int? = attribute(word, "w")?.toIntOrNull()?.takeIf {
        isLeaf(name, "type", "w") && attribute(word, "type") == "dxa" && it in 0..288_000
    }

    private fun side(properties: XmlElement, edge: String, reject: (XmlElement, String) -> Nothing): Pair<Int, EdgeWidth?> {
        fun node(name: String, allowed: Set<String>): XmlElement? {
            val entries = properties.elements().filter { it.name.localPart == name }
            if (entries.size > 1) reject(entries[1], "Duplicate table grid omission")
            val selected = entries.singleOrNull() ?: return null
            if (selected.name.namespaceURI != word || selected.elements().isNotEmpty() ||
                selected.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
                selected.attributes.keys.any { it.namespaceURI != word || it.localPart !in allowed })
                reject(selected, "Invalid table grid omission")
            return selected
        }

        val count = node("grid$edge", setOf("val"))?.let { value ->
            value.attribute(word, "val")?.toIntOrNull()?.takeIf { it in 0..15 }
                ?: reject(value, "Invalid omitted table-column count")
        } ?: 0
        val width = node("w$edge", setOf("type", "w"))?.let { value ->
            val type = value.attribute(word, "type")
            val percentage = edge == "After" && type == "pct"
            val maximum = if (percentage) 5_000 else 288_000
            val amount = value.attribute(word, "w")?.toIntOrNull()
            if ((!percentage && type != "dxa") || amount == null || amount !in 0..maximum || (count == 0) != (amount == 0))
                reject(value, "Omitted column width requires a matching physical grid edge")
            EdgeWidth(amount, percentage, value)
        }
        return count to width
    }
}
