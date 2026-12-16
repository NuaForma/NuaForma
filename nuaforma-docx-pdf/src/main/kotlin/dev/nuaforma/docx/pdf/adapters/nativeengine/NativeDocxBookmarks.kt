package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText

/** Canonicalize nonprinting block boundaries without introducing layout paragraphs. */
internal class NativeDocxBookmarks(private val context: GenerationContext) {
    private val columnFields = setOf("colFirst", "colLast")
    private val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    /** Check original table-ending and editing ranges before the DOCX binder can discard malformed marker properties. */
    fun validateSource(root: XmlElement, focus: (XmlElement) -> Unit, reject: (String) -> Nothing) {
        val editing = root.descendants().filter { it.name.localPart == "bookmarkStart" && it.attribute(word, "name") == "_GoBack" }.toList()
        for (node in editing) {
            focus(node)
            if (!isWord(node, "bookmarkStart")) reject("Invalid editing bookmark namespace")
        }
        val rowMarkers = rowsWithBookmarks(root)
        for (row in rowMarkers) for (marker in row.elements().filter(::hasBookmarkName)) {
            focus(marker)
            if (!bookmark(marker)) reject("Invalid row bookmark namespace")
        }
        val cellEnds = cellsWithBookmarkEnds(root)
        for (cell in cellEnds) for (marker in cell.elements().filter { it.name.localPart == "bookmarkEnd" }) {
            focus(marker)
            if (!isWord(marker, "bookmarkEnd")) reject("Invalid cell bookmark namespace")
        }
        if (editing.isNotEmpty() || cellEnds.isNotEmpty() || rowMarkers.isNotEmpty() ||
            root.descendants().any { isWord(it, "tbl") && it.elements().any { child -> isWord(child, "bookmarkEnd") } }) {
            validate(root, focus, reject)
        }
    }

    /** Omit only unused Word editing selections; keep every visible node and referenced bookmark. */
    fun normalizeEditing(roots: Collection<XmlElement>, focus: (XmlElement) -> Unit, reject: (String) -> Nothing) {
        for (root in roots) {
            for (node in bodyColumnMarkers(root)) {
                node.attributes.keys.removeIf { it.namespaceURI == word && it.localPart in columnFields }
            }
        }
        val starts = roots.flatMap { root -> root.descendants().filter { isWord(it, "bookmarkStart") && it.attribute(word, "name") == "_GoBack" }.toList() }
        if (starts.isEmpty()) return
        if (starts.size > 1) { focus(starts[1]); reject("Duplicate editing bookmark name") }
        for (root in roots) {
            context.checkActive()
            validateSource(root, focus, reject)
        }
        if (roots.any { referencesBookmark(it, "_GoBack") }) return
        val start = starts.single()
        val owner = roots.single { root -> root.descendants().any { it === start } }
        val end = owner.descendants().single { isWord(it, "bookmarkEnd") && it.attribute(word, "id") == start.attribute(word, "id") }
        var startParent: XmlElement? = null
        var endParent: XmlElement? = null
        for (parent in owner.descendants()) {
            context.checkActive()
            if (parent.children.any { it === start }) startParent = parent
            if (parent.children.any { it === end }) endParent = parent
        }
        val parents = listOfNotNull(startParent, endParent)
        if (parents.size != 2) return
        val ordinarySelection = parents.all { isWord(it, "p") || isWord(it, "body") }
        val contentsSelection = startParent === endParent &&
            isContentsCursor(owner, requireNotNull(startParent), start, end)
        if (!ordinarySelection && !contentsSelection) return
        requireNotNull(startParent).children.remove(start)
        requireNotNull(endParent).children.remove(end)
    }

    private fun isContentsCursor(root: XmlElement, content: XmlElement, start: XmlElement, end: XmlElement): Boolean {
        if (!isWord(content, "sdtContent")) return false
        val blocks = content.elements()
        val at = blocks.indexOf(start)
        if (at < 0 || blocks.getOrNull(at + 1) !== end) return false
        val body = root.elements().singleOrNull { isWord(it, "body") } ?: return false
        val control = body.elements().singleOrNull { isWord(it, "sdt") && it.elements().any { child -> child === content } }
            ?: return false
        val properties = control.elements().singleOrNull { isWord(it, "sdtPr") } ?: return false
        val builtIn = properties.elements().singleOrNull { isWord(it, "docPartObj") } ?: return false
        val gallery = builtIn.elements().singleOrNull { isWord(it, "docPartGallery") }
        return gallery?.attribute(word, "val") == "Table of Contents"
    }

    /** A zero-length hidden selection at the end of one frame paragraph does not affect its printed text. */
    fun omitTerminalFrameSelection(content: XmlElement, roots: Collection<XmlElement>) {
        val candidates = content.elements().mapNotNull { paragraph ->
            val nodes = paragraph.elements()
            val start = nodes.getOrNull(nodes.lastIndex - 1) ?: return@mapNotNull null
            val end = nodes.last()
            val id = start.attribute(word, "id")
            val name = start.attribute(word, "name")
            if (!isWord(paragraph, "p") || !isWord(start, "bookmarkStart") || !isWord(end, "bookmarkEnd") ||
                id?.matches(Regex("[0-9]{1,9}")) != true || id != end.attribute(word, "id") ||
                name?.matches(Regex("_[A-Za-z0-9_]{1,39}")) != true ||
                !columnFields.all { start.attribute(word, it) == "0" } ||
                start.attributes.size != 4 || end.attributes.size != 1 ||
                listOf(start, end).any { it.elements().isNotEmpty() || it.children.filterIsInstance<XmlText>().any { text -> text.text.isNotBlank() } })
                return@mapNotNull null
            Triple(paragraph, start, end)
        }
        val (paragraph, start, end) = candidates.singleOrNull() ?: return
        val name = requireNotNull(start.attribute(word, "name"))
        val id = requireNotNull(start.attribute(word, "id"))
        val owner = roots.singleOrNull { root -> root.descendants().any { it === start } } ?: return
        if (owner.descendants().count { bookmark(it) && it.attribute(word, "id") == id } != 2 ||
            roots.asSequence().flatMap { it.descendants() }.count {
                isWord(it, "bookmarkStart") && it.attribute(word, "name")?.equals(name, ignoreCase = true) == true
            } != 1 || roots.any { referencesBookmark(it, name) }) return
        paragraph.children.remove(start)
        paragraph.children.remove(end)
    }

    private fun referencesBookmark(root: XmlElement, name: String): Boolean {
        val nodes = root.descendants().toList()
        if (nodes.any { isWord(it, "fldSimple") && it.attribute(word, "instr")?.contains(name, ignoreCase = true) == true ||
                isWord(it, "hyperlink") && it.attribute(word, "anchor")?.equals(name, ignoreCase = true) == true }) return true
        return nodes.filter { isWord(it, "instrText") }.joinToString("") { node ->
            node.children.filterIsInstance<XmlText>().joinToString("") { it.text }
        }.contains(name, ignoreCase = true)
    }

    /** Return block-ended ranges that require paragraph-aware text-reference resolution. */
    fun normalize(root: XmlElement, focus: (XmlElement) -> Unit, reject: (String) -> Nothing): Set<String> {
        val bodies = root.descendants().filter { isWord(it, "body") && it.elements().any(::bookmark) }.toList()
        val cells = cellsWithBookmarkEnds(root)
        val rows = rowsWithBookmarks(root)
        if (bodies.isEmpty() && cells.isEmpty() && rows.isEmpty()) return emptySet()
        validate(root, focus, reject)
        val names = root.descendants().filter { isWord(it, "bookmarkStart") }
            .associate { it.attribute(word, "id") to it.attribute(word, "name") }
        val blockEndedRanges = (bodies + cells).flatMap { parent -> parent.elements().filter { isWord(it, "bookmarkEnd") } }
            .mapNotNull { names[it.attribute(word, "id")] }.toSet()
        for (cell in cells) {
            context.checkActive()
            val content = cell.elements().dropWhile { isWord(it, "tcPr") }
            val moved = mutableSetOf<XmlElement>()
            var cursor = 0
            while (cursor < content.size) {
                context.checkActive()
                if (!isWord(content[cursor], "bookmarkEnd")) {
                    cursor++
                    continue
                }
                val previous = content.getOrNull(cursor - 1)
                val start = cursor
                while (cursor < content.size && isWord(content[cursor], "bookmarkEnd")) cursor++
                val ends = content.subList(start, cursor)
                focus(ends.first())
                val next = content.getOrNull(cursor)?.takeIf { isWord(it, "p") }
                    ?: reject("Cell bookmark ends require an adjacent following paragraph")
                if (previous == null) {
                    val properties = next.elements().firstOrNull()?.takeIf { isWord(it, "pPr") }
                    val index = properties?.let { next.children.indexOf(it) + 1 } ?: 0
                    next.children.addAll(index, ends)
                } else {
                    if (!isWord(previous, "p")) reject("Interior cell bookmark ends must follow a paragraph")
                    previous.children.addAll(ends)
                }
                moved.addAll(ends)
            }
            cell.children.removeAll(moved)
        }
        for (row in rows) normalizeCollapsedRowBookmarks(row, focus, reject)
        for (body in bodies) normalizeBody(body, focus, reject)
        return blockEndedRanges
    }

    private fun validate(root: XmlElement, focus: (XmlElement) -> Unit, reject: (String) -> Nothing) {
        val starts = mutableMapOf<String, XmlElement>()
        val open = mutableSetOf<String>()
        val passiveColumns = bodyColumnMarkers(root)
        for (node in root.descendants().filter(::bookmark)) {
            context.checkActive()
            focus(node)
            val start = isWord(node, "bookmarkStart")
            val allowed = when {
                node in passiveColumns -> setOf("id", "name") + columnFields
                start -> setOf("id", "name")
                else -> setOf("id")
            }
            if (node.attributes.keys.any { it.namespaceURI != word || it.localPart !in allowed } ||
                node.elements().isNotEmpty() || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) reject("Invalid bookmark boundary")
            val id = node.attribute(word, "id")?.takeIf { it.matches(Regex("[0-9]{1,9}")) } ?: reject("Invalid bookmark ID")
            if (start) {
                if (starts.putIfAbsent(id, node) != null || starts.size > 1_000) reject("Duplicate or excessive bookmarks")
                open += id
            } else if (!open.remove(id)) reject("Unmatched bookmark end")
        }
        if (open.isNotEmpty()) { focus(starts.getValue(open.first())); reject("Unclosed bookmarks") }
    }

    // Outside a table, these two zero indexes cannot select any table columns.
    private fun bodyColumnMarkers(root: XmlElement): Set<XmlElement> {
        if (!isWord(root, "document")) return emptySet()
        val body = root.elements().singleOrNull { isWord(it, "body") } ?: return emptySet()
        val result = mutableSetOf<XmlElement>()
        for (paragraph in body.elements().filter { isWord(it, "p") }) {
            context.checkActive()
            val ends = mutableMapOf<String, Int>()
            for (node in paragraph.elements().asReversed()) {
                if (!bookmark(node)) continue
                val id = node.attribute(word, "id") ?: continue
                if (isWord(node, "bookmarkEnd")) {
                    ends[id] = (ends[id] ?: 0) + 1
                } else if (ends[id] == 1 && columnFields.all { node.attribute(word, it) == "0" }) {
                    result += node
                }
            }
        }
        return result
    }

    private fun normalizeBody(body: XmlElement, focus: (XmlElement) -> Unit, reject: (String) -> Nothing) {
        val elements = body.elements()
        val section = elements.indexOfFirst { isWord(it, "sectPr") }
        if (section >= 0 && section != elements.lastIndex) { focus(elements[section + 1]); reject("Final section properties must end the body") }
        val prepend = java.util.IdentityHashMap<XmlElement, MutableList<XmlElement>>()
        val append = java.util.IdentityHashMap<XmlElement, MutableList<XmlElement>>()
        val anchors = java.util.IdentityHashMap<XmlElement, Pair<XmlElement?, XmlElement?>>()
        var previous: XmlElement? = null
        var cursor = 0
        while (cursor < elements.size) {
            context.checkActive()
            if (!bookmark(elements[cursor])) { previous = elements[cursor++]; continue }
            val group = mutableListOf<XmlElement>()
            while (cursor < elements.size && bookmark(elements[cursor])) group += elements[cursor++]
            val starts = group.filter { isWord(it, "bookmarkStart") }.map { it.attribute(word, "id") }.toSet()
            for (node in group) {
                focus(node)
                val forward = isWord(node, "bookmarkStart") || node.attribute(word, "id") in starts
                val block = (if (forward) elements.getOrNull(cursor) else previous)
                    ?: reject("Bookmark boundary requires an adjacent content block")
                if (!isWord(block, "p") && !isWord(block, "tbl")) reject("Bookmark boundary requires an adjacent content block")
                val pair = anchors.getOrPut(block) {
                    val paragraphs = block.descendants().filter { isWord(it, "p") }.toList()
                    paragraphs.firstOrNull() to paragraphs.lastOrNull()
                }
                val paragraph = (if (forward) pair.first else pair.second)
                    ?: reject("Bookmark boundary has no supported paragraph anchor")
                (if (forward) prepend else append).getOrPut(paragraph) { mutableListOf() }.add(node)
            }
        }
        body.children.removeAll { it is XmlElement && bookmark(it) }
        for ((paragraph, nodes) in prepend) {
            val properties = paragraph.elements().firstOrNull()?.takeIf { isWord(it, "pPr") }
            val at = properties?.let { paragraph.children.indexOf(it) + 1 } ?: 0
            paragraph.children.addAll(at, nodes)
        }
        for ((paragraph, nodes) in append) paragraph.children.addAll(nodes)
    }

    private fun normalizeCollapsedRowBookmarks(row: XmlElement, focus: (XmlElement) -> Unit, reject: (String) -> Nothing) {
        val children = row.elements()
        val moved = mutableSetOf<XmlElement>()
        for ((index, start) in children.withIndex()) {
            context.checkActive()
            if (!hasBookmarkName(start) || start in moved) continue
            focus(start)
            val end = children.getOrNull(index + 1)
            val before = children.getOrNull(index - 1)
            val after = children.getOrNull(index + 2)
            if (!isWord(start, "bookmarkStart") || end == null || !isWord(end, "bookmarkEnd") ||
                start.attribute(word, "id") != end.attribute(word, "id") || before == null || !isWord(before, "tc") ||
                after == null || !isWord(after, "tc")) {
                reject("Row bookmarks require a collapsed pair between table cells")
            }
            val paragraph = after.elements().firstOrNull { !isWord(it, "tcPr") }?.takeIf { isWord(it, "p") }
                ?: reject("Row bookmarks require an adjacent cell paragraph")
            val properties = paragraph.elements().firstOrNull()?.takeIf { isWord(it, "pPr") }
            val at = properties?.let { paragraph.children.indexOf(it) + 1 } ?: 0
            paragraph.children.addAll(at, listOf(start, end))
            moved.add(start)
            moved.add(end)
        }
        row.children.removeAll(moved)
    }

    private fun rowsWithBookmarks(root: XmlElement): List<XmlElement> = root.descendants()
        .filter { isWord(it, "tr") && it.elements().any(::hasBookmarkName) }.toList()

    private fun hasBookmarkName(node: XmlElement) = node.name.localPart in setOf("bookmarkStart", "bookmarkEnd")

    private fun cellsWithBookmarkEnds(root: XmlElement): List<XmlElement> = root.descendants()
        .filter { isWord(it, "tc") && it.elements().any { child -> child.name.localPart == "bookmarkEnd" } }.toList()

    private fun bookmark(node: XmlElement) = isWord(node, "bookmarkStart") || isWord(node, "bookmarkEnd")

    private fun isWord(node: XmlElement, name: String) = node.name.namespaceURI == word && node.name.localPart == name

}
