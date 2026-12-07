package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import javax.xml.namespace.QName

/** Recalculates a bounded subset of Word formulas from the bound cells in the same table. */
internal class WordTableFormulas(
    private val body: XmlElement,
    private val decimalSeparator: String,
    private val context: GenerationContext,
    private val focus: (XmlElement) -> Unit,
    private val reject: (String) -> Nothing,
) {
    private data class Address(val row: Int, val column: Int)
    private data class Table(val rows: List<List<XmlElement>>, val qualified: Boolean)
    private data class Owner(val table: Table, val address: Address)
    private data class Formula(val operation: String, val direction: String?, val references: List<Address>, val picture: String?)

    private val fieldOwners by lazy {
        buildMap {
            for (table in body.elements().filter { it.isWord("tbl") }) {
                context.checkActive()
                val rows = table.elements().filter { it.isWord("tr") }
                val cells = rows.map { row -> row.elements().filter { it.isWord("tc") } }
                val grid = table.one("tblGrid")?.elements()?.size
                val qualified = grid != null && grid in 1..64 && rows.size in 1..256 &&
                    cells.all { it.size == grid } && rows.none { row ->
                        row.one("trPr")?.elements()?.any { it.isWord("gridBefore") || it.isWord("gridAfter") } == true
                    } && cells.flatten().none { cell ->
                        cell.one("tcPr")?.elements()?.any { it.isWord("gridSpan") || it.isWord("vMerge") || it.isWord("hMerge") } == true
                    }
                val structure = Table(cells, qualified)
                for ((row, columns) in cells.withIndex()) for ((column, cell) in columns.withIndex()) {
                    context.checkActive()
                    for (field in cell.elements().filter { it.isWord("p") }.flatMap { it.elements() }.filter { it.isWord("fldSimple") }) {
                        if (isFormula(field.code())) put(field, Owner(structure, Address(row, column)))
                    }
                }
            }
        }
    }

    private val results = mutableMapOf<XmlElement, BigDecimal>()
    private val operands = mutableMapOf<XmlElement, BigDecimal?>()
    private val active = mutableSetOf<XmlElement>()
    private var operations = 0
    private val groupingSeparator = if (decimalSeparator == ".") "," else "."
    private val numberPattern = Regex(
        "[+-]?(?:[0-9]{1,15}|[0-9]{1,3}(?:${Regex.escape(groupingSeparator)}[0-9]{3}){1,4})" +
            "(?:${Regex.escape(decimalSeparator)}[0-9]{1,8})?",
    )

    fun render(field: XmlElement): String {
        val formula = parse(field.code())
        val value = evaluate(field, formula)
        focus(field)
        val picture = formula.picture ?: return value.stripTrailingZeros().toPlainString().replace(".", decimalSeparator)
        val group = groupingSeparator.single()
        val decimal = decimalSeparator.single()
        val fixed = Regex("([$€£]?)(0|#${Regex.escape(group.toString())}##0)(?:${Regex.escape(decimalSeparator)}(0{1,4}))?")
            .matchEntire(picture) ?: reject("Unsupported table formula number format")
        val (currency, integer, fraction) = fixed.destructured
        val pattern = (if (integer == "0") "0" else "#,##0") + if (fraction.isEmpty()) "" else ".$fraction"
        val symbols = DecimalFormatSymbols(Locale.ROOT).apply { decimalSeparator = decimal; groupingSeparator = group }
        return currency + DecimalFormat(pattern, symbols).apply { roundingMode = RoundingMode.HALF_UP }.format(value)
    }

    private fun evaluate(field: XmlElement, formula: Formula): BigDecimal {
        results[field]?.let { return it }
        focus(field)
        val owner = fieldOwners[field]?.takeIf { it.table.qualified }
            ?: reject("Table formulas require an ordinary rectangular body table")
        if (active.size >= 32 || !active.add(field)) reject("Circular or excessively nested table formulas")
        try {
            val (table, address) = owner
            val value = if (formula.direction == null) {
                formula.references.map { reference ->
                    val cell = table.rows.getOrNull(reference.row)?.getOrNull(reference.column)
                        ?: reject("Table formula cell reference is outside this table")
                    operand(cell, field) ?: BigDecimal.ZERO
                }.reduce(BigDecimal::add)
            } else {
                val nearest = if (formula.direction == "LEFT") {
                    (address.column - 1 downTo 0).asSequence().map { table.rows[address.row][it] }
                } else {
                    (address.row - 1 downTo 0).asSequence().map { table.rows[it][address.column] }
                }
                // Word skips nearby non-numeric cells, then reads the nearest uninterrupted numeric run.
                val values = nearest.map { operand(it, field) }.dropWhile { it == null }
                    .takeWhile { it != null }.filterNotNull()
                values.reduceOrNull { sum, next ->
                    val combined = if (formula.operation == "PRODUCT") sum.multiply(next) else sum.add(next)
                    bounded(combined, field)
                } ?: BigDecimal.ZERO
            }
            return bounded(value, field).also { results[field] = it }
        } finally {
            active.remove(field)
        }
    }

    private fun operand(cell: XmlElement, origin: XmlElement): BigDecimal? {
        context.checkActive()
        focus(origin)
        if (++operations > 32_000) reject("Table formula calculation exceeds its limit")
        if (cell in operands) return operands[cell]
        val paragraph = cell.elements().filterNot { it.isWord("tcPr") }.singleOrNull()?.takeIf { it.isWord("p") }
            ?: reject("Table formula input requires one ordinary paragraph")
        val content = paragraph.elements().filterNot { it.isWord("pPr") }
        val field = content.singleOrNull()?.takeIf { it.isWord("fldSimple") && isFormula(it.code()) }
        val value = if (field != null) {
            focus(field)
            evaluate(field, parse(field.code()))
        } else {
            if (content.any { !it.isWord("r") || it.elements().any { child -> !child.isWord("rPr") && !child.isWord("t") } }) {
                reject("Table formula input requires plain text or one table formula")
            }
            val text = content.flatMap { it.elements().filter { child -> child.isWord("t") } }.joinToString("") { node ->
                WordTextWhitespace.visible(node, node.children.filterIsInstance<XmlText>().joinToString("") { it.text })
            }.trim()
            if (numberPattern.matches(text)) text.replace(groupingSeparator, "").replace(decimalSeparator, ".").toBigDecimal()
            else {
                if (ambiguousNumber.matches(text)) reject("Table formula input uses an unsupported number format")
                null
            }
        }
        focus(origin)
        operands[cell] = value
        return value
    }

    private fun bounded(value: BigDecimal, origin: XmlElement): BigDecimal {
        focus(origin)
        if (value.precision() > 40 || value.scale() > 24) reject("Table formula result exceeds its numeric limit")
        return value
    }

    private fun parse(code: String): Formula {
        val matched = grammar.matchEntire(code.trim()) ?: reject("Unsupported table formula instruction")
        val (operation, direction, left, right, picture) = matched.destructured
        fun address(value: String): Address {
            val column = value.takeWhile(Char::isLetter).uppercase(Locale.ROOT).fold(0) { result, letter -> result * 26 + (letter - 'A') + 1 }
            val row = value.dropWhile(Char::isLetter).toInt()
            return Address(row - 1, column - 1)
        }
        return Formula(operation.uppercase(Locale.ROOT), direction.uppercase(Locale.ROOT).ifEmpty { null },
            if (left.isEmpty()) emptyList() else listOf(address(left), address(right)), picture.ifEmpty { null })
    }

    private fun XmlElement.code(): String = attribute(word, "instr").orEmpty()
    private fun XmlElement.isWord(name: String): Boolean = this.name == QName(word, name)
    private fun XmlElement.one(name: String): XmlElement? = elements().singleOrNull { it.isWord(name) }

    companion object {
        private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        private val grammar = Regex(
            """=\s*(?:(SUM|PRODUCT)\s*\(\s*(LEFT|ABOVE)\s*\)|([A-Z]{1,2}[1-9][0-9]{0,2})\s*\+\s*([A-Z]{1,2}[1-9][0-9]{0,2}))(?:\s+\\#\s+"([^"]{1,24})")?""",
            RegexOption.IGNORE_CASE,
        )
        private val ambiguousNumber = Regex("[\\p{Sc}+()\\-\\s]*[0-9][0-9.,/%\\p{Sc}()\\-\\s]*")

        fun isFormula(code: String): Boolean = code.trimStart().startsWith('=')
    }
}
