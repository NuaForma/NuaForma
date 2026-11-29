package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfBorder
import dev.nuaforma.pdf.PdfColor
import dev.nuaforma.pdf.PdfMargins
import dev.nuaforma.pdf.PdfPage
import dev.nuaforma.pdf.PdfPageFrame
import dev.nuaforma.pdf.PdfPageFrameDisplay
import dev.nuaforma.pdf.PdfPageEdge

/** Bounded physical page frames. A uniform stroke preserves the four mitered corners. */
internal object WordPageBorders {
    private val styles = setOf("single", "thinThickMediumGap", "thickThinMediumGap")
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    fun validateSectionSource(section: XmlElement, reject: (XmlElement, String) -> Nothing) {
        val frames = section.elements().filter { it.name.localPart == "pgBorders" }
        if (frames.size > 1) reject(frames[1], "Duplicate original page frame")
        frames.singleOrNull()?.let { parse(it, reject) }
    }

    fun read(root: XmlElement, page: PdfPage, reject: (XmlElement, String) -> Nothing): PdfPageFrame {
        val frame = parse(root, reject)
        val (top, right, bottom, left) = frame.offsets
        val extent = if (frame.wideOuterEdges == null) frame.border.width else 2 * frame.border.width
        if (top + bottom + 2 * extent >= page.height ||
            left + right + 2 * extent >= page.width)
            reject(root, "Page frame leaves no interior")
        return frame
    }

    private fun parse(root: XmlElement, reject: (XmlElement, String) -> Nothing): PdfPageFrame {
        if (!shape(root, setOf("offsetFrom", "display", "zOrder")) ||
            root.attribute(word, "offsetFrom") != "page" || root.attribute(word, "zOrder") !in setOf(null, "front"))
            reject(root, "Only a foreground frame measured from physical page edges is qualified")
        val display = when (root.attribute(word, "display")) {
            null, "allPages" -> PdfPageFrameDisplay.ALL
            "firstPage" -> PdfPageFrameDisplay.FIRST
            "notFirstPage" -> PdfPageFrameDisplay.EXCEPT_FIRST
            else -> reject(root, "Unsupported page frame display")
        }
        val sides = listOf("top", "right", "bottom", "left")
        val elements = root.elements()
        if (elements.size != sides.size || elements.any { it.name.namespaceURI != word } ||
            elements.map { it.name.localPart }.toSet() != sides.toSet())
            reject(root, "Page frame requires four distinct sides")
        val edges = sides.map { side ->
            val target = elements.single { it.name.localPart == side }
            val style = target.attribute(word, "val")
            if (!shape(target, setOf("val", "sz", "space", "color")) || target.elements().isNotEmpty() ||
                style !in styles)
                reject(target, "Only solid and qualified medium-gap page-frame sides are supported")
            val size = target.attribute(word, "sz")?.toIntOrNull()?.takeIf { it in 2..32 }
                ?: reject(target, "Invalid page-frame width")
            val offset = target.attribute(word, "space")?.toIntOrNull()?.takeIf { it in 0..31 }
                ?: reject(target, "Invalid page-frame offset")
            val setting = target.attribute(word, "color") ?: "auto"
            val rgb = if (setting == "auto") 0 else setting.takeIf { it.matches(Regex("[0-9A-Fa-f]{6}")) }?.toInt(16)
                ?: reject(target, "Invalid page-frame color")
            Triple(offset.toFloat(), PdfBorder(size / 8f, PdfColor(rgb shr 16, (rgb shr 8) and 255, rgb and 255)), style)
        }
        val border = edges.first().second
        if (edges.any { it.second != border }) reject(root, "Page-frame stroke must be uniform at the corners")
        val offsets = edges.map { it.first }
        val frame = PdfPageFrame(PdfMargins(offsets[0], offsets[1], offsets[2], offsets[3]), border, display)
        if (edges.all { it.third == "single" }) return frame
        if (edges.any { it.third == "single" }) reject(root, "Solid and compound sides cannot share a page frame")
        val wideOuterEdges = PdfPageEdge.entries.filterIndexed { index, _ ->
            val wideOutsideWhenLeading = edges[index].third == "thinThickMediumGap"
            val leading = index == 0 || index == 3
            wideOutsideWhenLeading == leading
        }.toSet()
        return frame.withCompoundStroke(wideOuterEdges)
    }

    private fun shape(node: XmlElement, attributes: Set<String>): Boolean =
        node.name.namespaceURI == word && node.children.filterIsInstance<XmlText>().none { it.text.isNotBlank() } &&
            node.attributes.keys.all { it.namespaceURI == word && it.localPart in attributes }

}
