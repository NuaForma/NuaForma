package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfBorder
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfLineStroke
import dev.nuaforma.pdf.PdfLineStyle
import dev.nuaforma.pdf.PdfTableRow

/** Bounded ordinary table borders, with original-XML validation before DOCX binding. */
internal object WordTableBorders {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val edges = setOf("top", "left", "bottom", "right", "insideH", "insideV")
    private val originalEdges = edges + setOf("start", "end", "tl2br", "tr2bl")
    private val solid = setOf("single", "outset", "inset")
    private val originalAttributes = setOf("val", "sz", "color", "space", "themeColor", "themeTint", "themeShade", "shadow", "frame")

    /** Require all four explicit absent edges on each unmerged cell. */
    fun allCellsSuppressGrid(rows: List<XmlElement>, context: GenerationContext, onlyNil: Boolean = false): Boolean {
        val sides = setOf("top", "right", "bottom", "left")
        val absent = if (onlyNil) setOf("nil") else setOf("nil", "none")
        val mergeProperties = setOf("gridSpan", "vMerge")
        return rows.all { row ->
            context.checkActive()
            val cells = row.elements().filter { it.name.namespaceURI == word && it.name.localPart == "tc" }
            cells.isNotEmpty() && cells.all { cell ->
                val props = cell.elements().singleOrNull { it.name.namespaceURI == word && it.name.localPart == "tcPr" }
                val borders = props?.elements()?.singleOrNull { it.name.namespaceURI == word && it.name.localPart == "tcBorders" }
                val edges = borders?.elements().orEmpty()
                props != null && props.elements().none { it.name.namespaceURI == word && it.name.localPart in mergeProperties } &&
                    edges.size == sides.size && edges.map { it.name.localPart }.toSet() == sides &&
                    edges.all { it.name.namespaceURI == word && it.attribute(word, "val") in absent }
            }
        }
    }

    /** A complete row exception suppresses the table defaults when cells do not compete. */
    fun suppressesCompleteRow(row: XmlElement): Boolean {
        fun child(node: XmlElement, name: String) = node.elements().singleOrNull {
            it.name.namespaceURI == word && it.name.localPart == name
        }
        val properties = child(row, "tblPrEx") ?: return false
        val border = child(properties, "tblBorders") ?: return false
        if (properties.elements().size != 1 || border.elements().size != edges.size ||
            border.elements().map { it.name.localPart }.toSet() != edges || border.elements().any {
                it.name.namespaceURI != word || it.attribute(word, "val") != "none" || it.attribute(word, "sz") !in setOf(null, "0")
            }) return false
        val cells = row.elements().filter { it.name.namespaceURI == word && it.name.localPart == "tc" }
        return cells.isNotEmpty() && cells.all { cell ->
            val cellProperties = child(cell, "tcPr") ?: return@all false
            child(cellProperties, "tcBorders") == null && child(cellProperties, "vMerge") == null &&
                cell.elements().all { it.name.namespaceURI == word && it.name.localPart in setOf("tcPr", "p") }
        }
    }

    /** A legacy four-edge exception is inactive when existing horizontal and direct outer strokes cover it. */
    fun legacyRowExceptionIsRedundant(
        border: XmlElement, row: XmlElement, first: Boolean, last: Boolean,
        inner: PdfBorder, outer: PdfBorder, theme: WordThemeColors, reject: (XmlElement, String) -> Nothing,
    ): Boolean {
        val sides = setOf("top", "right", "bottom", "left")
        fun child(node: XmlElement, name: String) = node.elements().singleOrNull {
            it.name.namespaceURI == word && it.name.localPart == name
        }
        fun strokeMatches(node: XmlElement, value: PdfBorder) =
            node.attribute(word, "val") == "single" && read(node, theme, reject) == value

        val declarations = border.elements()
        if (declarations.size != sides.size || declarations.map { it.name.localPart }.toSet() != sides ||
            declarations.any { !strokeMatches(it, inner) }) return false

        val cells = row.elements().filter { it.name.namespaceURI == word && it.name.localPart == "tc" }
        if (cells.isEmpty()) return false
        fun covers(cell: XmlElement, side: String): Boolean = child(cell, "tcPr")?.let { child(it, "tcBorders") }
            ?.let { child(it, side) }?.let { strokeMatches(it, outer) } == true
        return covers(cells.first(), "left") && covers(cells.last(), "right") &&
            (!first || cells.all { covers(it, "top") }) && (!last || cells.all { covers(it, "bottom") })
    }

    fun allCellBordersVisible(row: PdfTableRow): Boolean = row.cells.all { cell ->
        cell.borders?.let { it.top != null && it.right != null && it.bottom != null && it.left != null } == true
    }

    /** Two aligned final rows can share one outline when both cells on each inner edge suppress its stroke. */
    fun hasSharedOutlineOnFinalRows(rows: List<PdfTableRow>): Boolean {
        if (rows.size < 3 || !rows.dropLast(2).all(::allCellBordersVisible)) return false
        val (above, below) = rows.takeLast(2)
        if (above.cells.size != 2 || below.cells.size != 2 ||
            above.cells.map { it.columnSpan } != below.cells.map { it.columnSpan }) return false

        val topLeft = above.cells[0].borders ?: return false
        val topRight = above.cells[1].borders ?: return false
        val bottomLeft = below.cells[0].borders ?: return false
        val bottomRight = below.cells[1].borders ?: return false
        val outside = listOf(topLeft.top, topLeft.left, topRight.top, topRight.right,
            bottomLeft.bottom, bottomLeft.left, bottomRight.bottom, bottomRight.right)
        val inside = listOf(topLeft.bottom, topLeft.right, topRight.bottom, topRight.left,
            bottomLeft.top, bottomLeft.right, bottomRight.top, bottomRight.left)
        return inside.all { it == null } && outside.all { it?.border?.width == 1.5f }
    }

    /** A complete explicit cell grid takes precedence over an otherwise uniform table outline. */
    fun allCellsOverrideOutline(
        rows: List<XmlElement>,
        grid: List<XmlElement>,
        context: GenerationContext,
        requireSavedCellWidths: Boolean = true,
        allowFullHeading: Boolean = false,
        verifiedSpanningGrid: Boolean = false,
        matchesStroke: (XmlElement) -> Boolean = { it.attribute(word, "val") in solid },
    ): Boolean {
        val sides = setOf("top", "right", "bottom", "left")
        return rows.isNotEmpty() && rows.withIndex().all { (index, row) ->
            context.checkActive()
            val rowProperties = row.elements().singleOrNull { it.name.namespaceURI == word && it.name.localPart == "trPr" }
            val cells = row.elements().filter { it.name.namespaceURI == word && it.name.localPart == "tc" }
            val omissions = rowProperties?.elements().orEmpty().any { it.name.localPart in setOf("gridBefore", "gridAfter") }
            val heading = allowFullHeading && index == 0 && cells.size == 1
            !omissions && (verifiedSpanningGrid || heading || cells.size == grid.size) && cells.withIndex().all { (column, cell) ->
                val properties = cell.elements().singleOrNull { it.name.namespaceURI == word && it.name.localPart == "tcPr" }
                val declarations = properties?.elements().orEmpty().filter { it.name.namespaceURI == word }
                val width = declarations.singleOrNull { it.name.localPart == "tcW" }
                val borders = declarations.singleOrNull { it.name.localPart == "tcBorders" }?.elements().orEmpty()
                val preferred = width?.attribute(word, "w")
                val matchesWidth = if (requireSavedCellWidths) preferred == grid.getOrNull(column)?.attribute(word, "w")
                    else preferred?.toIntOrNull() in 1..288_000
                val span = declarations.singleOrNull { it.name.localPart == "gridSpan" }
                val matchingSpan = if (heading) span?.attribute(word, "val")?.toIntOrNull() == grid.size else span == null
                (verifiedSpanningGrid || width?.attribute(word, "type") == "dxa" && matchesWidth && matchingSpan) &&
                    (verifiedSpanningGrid || declarations.none { it.name.localPart == "vMerge" }) &&
                    cell.elements().all { it.name.namespaceURI == word && it.name.localPart in setOf("tcPr", "p") } &&
                    borders.size == sides.size && borders.map { it.name.localPart }.toSet() == sides &&
                    borders.all { it.name.namespaceURI == word && matchesStroke(it) }
            }
        }
    }

    fun validateSource(root: XmlElement, reject: (XmlElement, String) -> Nothing) {
        for (parent in root.descendants()) if (parent.name.namespaceURI == word && parent.name.localPart in setOf("tblBorders", "tcBorders")) {
            if (parent.attributes.isNotEmpty() || parent.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(parent, "Unsupported table border container")
            val seen = mutableSetOf<String>()
            for (node in parent.elements()) {
                if (!seen.add(node.name.localPart)) reject(node, "Duplicate table border edge")
                validateOriginal(node, reject)
            }
        }
    }

    fun removeInactiveDiagonals(root: XmlElement): Boolean {
        var changed = false
        for (properties in root.descendants().filter { it.name.namespaceURI == word && it.name.localPart == "tcPr" }) {
            val borders = properties.elements().singleOrNull {
                it.name.namespaceURI == word && it.name.localPart == "tcBorders"
            } ?: continue
            val inactive = borders.elements().filter { edge ->
                edge.name.namespaceURI == word && edge.name.localPart in setOf("tl2br", "tr2bl") &&
                    edge.attribute(word, "val") in setOf("none", "nil") &&
                    edge.attribute(word, "sz") in setOf(null, "0") && edge.attribute(word, "space") in setOf(null, "0") &&
                    edge.attribute(word, "color") in setOf(null, "auto") &&
                    edge.attributes.keys.all { it.namespaceURI == word && it.localPart in setOf("val", "sz", "space", "color") } &&
                    edge.elements().isEmpty() && edge.children.filterIsInstance<XmlText>().none { it.text.isNotBlank() }
            }
            if (inactive.isEmpty()) continue
            borders.children.removeAll(inactive.toSet())
            if (borders.elements().isEmpty()) properties.children.remove(borders)
            changed = true
        }
        return changed
    }

    private fun validateOriginal(node: XmlElement, reject: (XmlElement, String) -> Nothing) {
        if (node.name.namespaceURI != word || node.name.localPart !in originalEdges || node.elements().isNotEmpty() ||
            node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
            node.attributes.keys.any { it.namespaceURI != word || it.localPart !in originalAttributes })
            reject(node, "Unsupported original table border structure")
        for (name in listOf("sz", "space")) node.attribute(word, name)?.let { raw ->
            if (!raw.matches(Regex("[0-9]{1,10}")) || raw.toLongOrNull()?.let { it <= Int.MAX_VALUE } != true)
                reject(node, "Invalid original table border measurement")
        }
        node.attribute(word, "color")?.let { if (it != "auto" && !it.matches(Regex("[0-9A-Fa-f]{6}"))) reject(node, "Invalid table border color") }
        if (node.attribute(word, "val") in solid) node.attribute(word, "themeColor")?.let {
            if (!WordThemeColors.supportsBorderRole(it)) reject(node, "Unsupported original table border theme color")
        }
        for (name in listOf("themeTint", "themeShade")) node.attribute(word, name)?.let {
            if (!it.matches(Regex("[0-9A-Fa-f]{2}"))) reject(node, "Invalid table border theme transform")
        }
        for (name in listOf("shadow", "frame")) node.attribute(word, name)?.let {
            if (it !in setOf("0", "1", "true", "false", "on", "off")) reject(node, "Invalid table border toggle")
        }
    }

    fun borderNumber(node: XmlElement?): Int = when (node?.attribute(word, "val")) {
        "dashed" -> 7
        "thinThickSmallGap" -> 11
        "thickThinSmallGap" -> 12
        "outset" -> 26
        "inset" -> 27
        else -> 1
    }

    fun dashedCell(node: XmlElement, reject: (XmlElement, String) -> Nothing): PdfBorder {
        if (node.name.namespaceURI != word || node.name.localPart !in setOf("top", "right", "bottom", "left") ||
            node.elements().isNotEmpty() || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
            node.attributes.keys.any { it.namespaceURI != word || it.localPart !in setOf("val", "sz", "color", "space") } ||
            node.attribute(word, "space") !in setOf(null, "0")) reject(node, "Unsupported dashed cell border structure")
        val width = when (node.attribute(word, "sz")) {
            "4" -> .48f
            "6" -> .72f
            else -> reject(node, "Dashed cell border requires a qualified half- or three-quarter-point width")
        }
        val rgb = when (val color = node.attribute(word, "color")) {
            "auto" -> 0
            else -> color?.takeIf { it.matches(Regex("[0-9A-Fa-f]{6}")) }?.toInt(16)
                ?: reject(node, "Invalid dashed cell border color")
        }
        return PdfBorder(width, PdfColor(rgb shr 16, rgb shr 8 and 255, rgb and 255))
    }

    fun uniformDoubleTable(container: XmlElement, reject: (XmlElement, String) -> Nothing): PdfBorder? {
        val declarations = container.elements()
        if (declarations.size != edges.size || declarations.map { it.name.localPart }.toSet() != edges ||
            declarations.any { it.attribute(word, "val") != "double" }) return null
        val colors = declarations.map { edge ->
            if (edge.name.namespaceURI != word || edge.attributes.keys.any {
                    it.namespaceURI != word || it.localPart !in setOf("val", "sz", "color", "space")
                } || edge.attribute(word, "sz") != "4" || edge.attribute(word, "space") !in setOf(null, "0"))
                reject(edge, "Double table borders require half-point bands and zero spacing")
            val rgb = when (val color = edge.attribute(word, "color")) {
                "auto" -> 0
                else -> color?.takeIf { it.matches(Regex("[0-9A-Fa-f]{6}")) }?.toInt(16)
                    ?: reject(edge, "Invalid double table border color")
            }
            PdfColor(rgb shr 16, rgb shr 8 and 255, rgb and 255)
        }
        val color = colors.distinct().singleOrNull() ?: reject(declarations.first(), "Double table borders require a uniform color")
        // Word's PDF export paints two .48-point bands with equal clearance.
        return PdfBorder(1.44f, color)
    }

    fun compoundStyle(node: XmlElement): PdfLineStyle? = when (node.attribute(word, "val")) {
        "thinThickSmallGap" -> PdfLineStyle.THIN_THICK_SMALL_GAP
        "thickThinSmallGap" -> PdfLineStyle.THICK_THIN_SMALL_GAP
        else -> null
    }

    fun compoundCell(node: XmlElement, style: PdfLineStyle, reject: (XmlElement, String) -> Nothing): PdfBorder {
        if (node.name.namespaceURI != word || node.name.localPart !in setOf("top", "right", "bottom", "left") ||
            node.elements().isNotEmpty() || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
            node.attributes.keys.any { it.namespaceURI != word || it.localPart !in setOf("val", "sz", "color", "space") } ||
            node.attribute(word, "space") !in setOf(null, "0")) reject(node, "Unsupported compound cell border structure")
        val raw = node.attribute(word, "sz")
        val size = raw?.toIntOrNull()?.takeIf { it in 6..32 && raw.matches(Regex("[0-9]{1,10}")) }
            ?: reject(node, "Invalid compound cell border width")
        val color = node.attribute(word, "color") ?: reject(node, "Missing compound cell border color")
        val rgb = if (color == "auto") 0 else color.takeIf { it.matches(Regex("[0-9A-Fa-f]{6}")) }?.toInt(16)
            ?: reject(node, "Invalid compound cell border color")
        val paint = PdfColor(rgb shr 16, rgb shr 8 and 255, rgb and 255)
        return PdfBorder(PdfLineStroke(size / 8f, paint, style).extent, paint)
    }

    fun read(node: XmlElement, theme: WordThemeColors, reject: (XmlElement, String) -> Nothing): PdfBorder? {
        if (node.name.namespaceURI != word || node.name.localPart !in edges || node.elements().isNotEmpty() ||
            node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
            node.attributes.keys.any { it.namespaceURI != word || it.localPart !in setOf("val", "sz", "color", "space", "themeColor", "themeTint", "themeShade") })
            reject(node, "Unsupported ordinary table border structure")
        if (node.attribute(word, "space") !in setOf(null, "0")) reject(node, "Only zero table border spacing is qualified")
        val kind = node.attribute(word, "val")
        if (kind !in solid + setOf("none", "nil")) reject(node, "Only ordinary solid or absent table borders are qualified")
        val raw = node.attribute(word, "sz")
        val size = raw?.toIntOrNull()
        if (raw != null && (size == null || size !in 0..48 || !raw.matches(Regex("[0-9]{1,10}")))) reject(node, "Invalid table border width")
        val color = node.attribute(word, "color")
        if (color != null && color != "auto" && !color.matches(Regex("[0-9A-Fa-f]{6}"))) reject(node, "Invalid table border color")
        val role = node.attribute(word, "themeColor")
        val tint = node.attribute(word, "themeTint")
        val shade = node.attribute(word, "themeShade")
        if (tint != null || shade != null) {
            if (kind !in solid || role == null || role == "none" || tint != null && shade != null ||
                (tint ?: shade)?.matches(Regex("[0-9A-Fa-f]{2}")) != true)
                reject(node, "A table border tint or shade requires one qualified theme transform")
        }
        if (kind !in solid) {
            if (role != null) reject(node, "A themed border requires a solid line")
            return null
        }
        val width = when {
            size != null && size > 0 -> size / 8f
            // Word exports both a missing single-rule size and a stored zero as its thinnest rule.
            kind == "single" -> 1f / 8f
            else -> reject(node, "Invalid solid table border width")
        }
        val themed = role?.let { theme.borderColor(node, it) }
        if (themed != null) return PdfBorder(width, themed)
        if (color == null) reject(node, "Missing solid table border color")
        val rgb = if (color == "auto") 0 else color.toInt(16)
        return PdfBorder(width, PdfColor(rgb shr 16, rgb shr 8 and 255, rgb and 255))
    }

}
