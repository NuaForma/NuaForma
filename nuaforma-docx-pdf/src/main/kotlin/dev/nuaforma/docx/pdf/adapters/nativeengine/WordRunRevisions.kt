package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.xml.XMLConstants
import javax.xml.namespace.QName

/** Use the saved final text of simple tracked edits in the request-local print view. */
internal object WordRunRevisions {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val utcDate = QName("http://schemas.microsoft.com/office/word/2023/wordml/word16du", "dateUtc")
    private val revisionAttributes = setOf("id", "author", "date").mapTo(hashSetOf()) { QName(word, it) } + utcDate
    private val revisionNames = setOf(QName(word, "ins"), QName(word, "del"))
    private val runIds = setOf("rsidR", "rsidRPr", "rsidDel").mapTo(hashSetOf()) { QName(word, it) }
    private val hexadecimalId = Regex("[0-9A-Fa-f]{8}")
    private val textSpace = QName(XMLConstants.XML_NS_URI, "space")
    private val deletedStyle = setOf("sz", "szCs").mapTo(hashSetOf()) { QName(word, it) }

    fun normalize(root: XmlElement, context: GenerationContext) {
        if (root.name.namespaceURI != word || root.name.localPart !in setOf("document", "hdr", "ftr")) return
        for (paragraph in root.descendants()) {
            context.checkActive()
            if (!paragraph.isWord("p")) continue
            val markerStyle = paragraph.elements().singleOrNull { it.isWord("pPr") }
                ?.elements()?.singleOrNull { it.isWord("rPr") }
            val revisions = paragraph.elements().filter { it.name in revisionNames }
            val insertedMark = markerStyle?.elements()?.singleOrNull { it.isWord("ins") }
            if (revisions.isEmpty() && insertedMark == null) continue
            // Until template spans track revisions, keep revision paragraphs with visible braces outside this profile.
            if (paragraph.descendants().any { node ->
                    context.checkActive()
                    node.isWord("t") && node.children.filterIsInstance<XmlText>().any { '{' in it.text || '}' in it.text }
                }) continue
            if (markerStyle != null && insertedMark != null && isRevision(insertedMark) && insertedMark.elements().isEmpty())
                markerStyle.children.remove(insertedMark)
            for (revision in revisions) {
                context.checkActive()
                if (!isRevision(revision)) continue
                val inserted = revision.isWord("ins")
                val runs = revision.elements()
                if (runs.isEmpty() || runs.any { !textRun(it, inserted) } && (!inserted || !completeLinkField(runs))) continue
                val index = paragraph.children.indexOf(revision)
                paragraph.children.removeAt(index)
                if (inserted) paragraph.children.addAll(index, runs)
            }
        }
    }

    private fun isRevision(node: XmlElement): Boolean {
        if (node.attributes.keys.any { it !in revisionAttributes } || !noDirectText(node) ||
            node.attribute(word, "id")?.toIntOrNull()?.let { it >= 0 } != true ||
            node.attribute(word, "author")?.length !in 1..255) return false
        val date = node.attribute(word, "date")
        val universal = node.attributes[utcDate]
        return (date == null || isDate(date)) && (universal == null || universal.endsWith('Z') && isDate(universal))
    }

    private fun isDate(date: String): Boolean {
        if (date.length > 40) return false
        return try {
            DateTimeFormatter.ISO_DATE_TIME.parse(date)
            true
        } catch (_: DateTimeParseException) {
            false
        }
    }

    private fun runContent(run: XmlElement): List<XmlElement>? {
        if (!run.isWord("r") || !noDirectText(run) || run.attributes.any { (key, value) ->
                key !in runIds || !hexadecimalId.matches(value)
            }) return null
        val children = run.elements()
        return if (children.firstOrNull()?.isWord("rPr") == true) children.drop(1) else children
    }

    private fun textRun(run: XmlElement, inserted: Boolean): Boolean {
        val text = runContent(run) ?: return false
        val children = run.elements()
        val style = children.firstOrNull()?.takeIf { it.isWord("rPr") }
        if (text.isEmpty() || text.any { !plainText(it, if (inserted) "t" else "delText") }) return false
        return inserted || style == null || simpleDeletedStyle(style)
    }

    private fun completeLinkField(runs: List<XmlElement>): Boolean {
        val content = runs.flatMap { runContent(it) ?: return false }
        val controls = content.withIndex().filter { it.value.isWord("fldChar") }
        if (controls.map { it.value.attribute(word, "fldCharType") } != listOf("begin", "separate", "end") ||
            controls.first().index != 0 || controls.last().index != content.lastIndex) return false
        val separator = controls[1].index
        val instruction = content.subList(1, separator)
        if (instruction.any { !plainText(it, "instrText") } ||
            content.subList(separator + 1, content.lastIndex).any { !plainText(it, "t") }) return false
        val code = instruction.flatMap { it.children.filterIsInstance<XmlText>() }.joinToString("") { it.text }
        // The normal field parser still validates every control, switch and cached run after unwrapping.
        return code.trimStart().takeWhile { !it.isWhitespace() }.uppercase(java.util.Locale.ROOT) in setOf("REF", "HYPERLINK")
    }

    private fun simpleDeletedStyle(style: XmlElement): Boolean = style.attributes.isEmpty() && noDirectText(style) &&
        style.elements().all { node -> node.name in deletedStyle && noDirectText(node) && node.elements().isEmpty() &&
            node.attributes.size == 1 && node.attribute(word, "val")?.toIntOrNull() in 1..32767 }

    private fun plainText(node: XmlElement, name: String): Boolean = node.isWord(name) && node.elements().isEmpty() &&
        node.attributes.all { (key, value) -> key == textSpace && value in setOf("default", "preserve") }

    private fun noDirectText(node: XmlElement): Boolean = node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }

    private fun XmlElement.isWord(name: String): Boolean = this.name == QName(word, name)
}
