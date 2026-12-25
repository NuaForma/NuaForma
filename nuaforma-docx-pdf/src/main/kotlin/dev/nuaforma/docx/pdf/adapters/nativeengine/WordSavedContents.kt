package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import javax.xml.namespace.QName

/** Keep a saved built-in contents listing when there is no outline or the listing has its own sections. */
internal class WordSavedContents(private val context: GenerationContext) {
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val contentsInstruction = Regex("""\s*TOC\s+\\o\s+"([1-9])-([1-9])"\s+\\h\s+\\z\s+\\u\s*""", RegexOption.IGNORE_CASE)
    private val bookmarkName = Regex("_Toc[0-9]+", RegexOption.IGNORE_CASE)

    fun hasVisibleOutline(document: XmlElement, styles: XmlElement?): Boolean {
        val paragraphs = styles?.elements().orEmpty().filter { it.isWord("style") && it.value("type") == "paragraph" }
        val byId = paragraphs.associateBy { it.value("styleId") }
        val defaults = styles?.child("docDefaults")?.child("pPrDefault")?.child("pPr")
        if (defaults.hasOutline()) return true

        val styleOutlines = mutableMapOf<String, Boolean>()
        fun hasStyleOutline(id: String): Boolean = styleOutlines.getOrPut(id) {
            var current = byId[id]
            val visited = mutableSetOf<XmlElement>()
            while (current != null) {
                context.checkActive()
                if (!visited.add(current) || current.child("pPr").hasOutline()) return@getOrPut true
                current = current.child("basedOn")?.value("val")?.let { byId[it] }
            }
            false
        }

        if (paragraphs.any { style ->
                (style.value("default") in setOf("1", "true", "on") ||
                    style.child("name")?.value("val")?.trim().equals("Normal", true)) &&
                    style.value("styleId")?.let(::hasStyleOutline) == true
            }) return true

        return document.descendants().any { paragraph ->
            context.checkActive()
            if (!paragraph.isWord("p")) return@any false
            val properties = paragraph.child("pPr")
            val possibleHeading = properties.hasOutline() ||
                properties?.child("pStyle")?.value("val")?.let(::hasStyleOutline) == true
            possibleHeading && (properties?.child("numPr") != null || paragraph.descendants().any {
                it.isWord("fldSimple") || it.isWord("fldChar") || it.isWord("sym") ||
                    it.isWord("t") && it.text().isNotBlank()
            })
        }
    }

    /** Strip only the outer control. Inner page references still run through the regular field normalizer. */
    fun useEntries(content: XmlElement, bookmarks: Set<String>, useOrdinaryListing: Boolean = true) {
        val paragraphs = content.elements()
        if (content.text().isNotBlank() || paragraphs.size !in 3..128 || paragraphs.any { !it.isWord("p") }) return
        val sectionMarks = paragraphs.filter { it.child("pPr")?.child("sectPr") != null }
        if (!useOrdinaryListing && sectionMarks.isEmpty()) return
        // Word keeps blank section marks among the saved entries, for example when part of the list uses columns.
        if (!useOrdinaryListing && sectionMarks.any { mark ->
                mark.text().isNotBlank() || mark.elements().any { !it.isWord("pPr") }
            }) return
        val inlines = paragraphs.flatMap { paragraph -> paragraph.elements().filterNot { it.isWord("pPr") } }
        val boundaries = inlines.filter { it.isWord("r") && it.child("fldChar") != null }
        if (boundaries.map { it.child("fldChar")?.value("fldCharType") } != listOf("begin", "separate", "end")) return
        if (boundaries.any { run ->
                run.attributes.isNotEmpty() || run.text().isNotBlank() ||
                    run.elements().any { !it.isWord("rPr") && !it.isWord("fldChar") } ||
                    run.child("fldChar")?.let { marker ->
                        marker.attributes.size != 1 || marker.elements().isNotEmpty() || marker.text().isNotBlank()
                    } != false
            }) return

        val begin = inlines.indexOf(boundaries[0])
        val separator = inlines.indexOf(boundaries[1])
        val end = inlines.indexOf(boundaries[2])
        val code = inlines.subList(begin + 1, separator)
        if (code.size !in 1..6 || code.any { run ->
                !run.isWord("r") || run.attributes.isNotEmpty() || run.text().isNotBlank() ||
                    run.elements().any { !it.isWord("rPr") && !it.isWord("instrText") } ||
                    run.child("instrText")?.let { it.elements().isEmpty() && it.text().length <= 128 } != true
            }) return
        val levels = contentsInstruction.matchEntire(code.joinToString("") { it.child("instrText")!!.text() }) ?: return
        if (levels.groupValues[1] > levels.groupValues[2]) return

        val entries = inlines.subList(separator + 1, end)
        if (end != inlines.lastIndex || entries.isEmpty() || entries.any { link ->
                context.checkActive()
                val anchor = link.value("anchor")
                !link.isWord("hyperlink") || anchor == null || !bookmarkName.matches(anchor) || anchor !in bookmarks ||
                    link.attributes.keys.any { it.namespaceURI != word || it.localPart !in setOf("anchor", "history") }
            }) return
        val closing = paragraphs.last()
        if (closing.elements().filterNot { it.isWord("pPr") }.singleOrNull() !== boundaries.last() ||
            closing.text().isNotBlank() || closing.elements().any { it.isWord("pPr") && it.elements().any { p -> p.isWord("sectPr") } }) return

        val controls = (boundaries + code).toSet()
        for (paragraph in paragraphs) paragraph.children.removeAll(controls)
        // In a sectioned listing the closing mark contributes its ordinary paragraph spacing.
        if (sectionMarks.isEmpty()) content.children.remove(closing)
    }

    private fun XmlElement?.hasOutline(): Boolean = this?.child("outlineLvl")?.let { it.value("val") != "9" } == true
    private fun XmlElement.child(name: String): XmlElement? = elements().singleOrNull { it.isWord(name) }
    private fun XmlElement.isWord(name: String): Boolean = this.name == QName(word, name)
    private fun XmlElement.value(name: String): String? = attribute(word, name)
    private fun XmlElement.text(): String = children.filterIsInstance<XmlText>().joinToString("") { it.text }
}
