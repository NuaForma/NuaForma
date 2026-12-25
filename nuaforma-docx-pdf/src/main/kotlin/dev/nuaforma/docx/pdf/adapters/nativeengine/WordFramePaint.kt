package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfBorder
import dev.nuaforma.pdf.PdfColor
import javax.xml.namespace.QName
import kotlin.math.pow
import kotlin.math.roundToInt

/** The frame model represents opaque RGB fills and centered solid rectangular borders. */
internal object WordFramePaint {
    private const val word = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private const val wps = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
    private const val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val drawing2010 = "http://schemas.microsoft.com/office/drawing/2010/main"
    private val hiddenProperties = mapOf(
        "hiddenFill" to "{909E8E84-426E-40DD-AFC4-6F175D3DCCD1}",
        "hiddenLine" to "{91240B29-F687-4F45-9708-019B960494DF}",
        "hiddenEffects" to "{AF507438-7753-43E0-B8FC-AC1667EBCBE1}",
    )

    fun validateSource(root: XmlElement, context: GenerationContext, reject: (XmlElement, String) -> Nothing) {
        for (anchor in root.descendants()) {
            context.checkActive()
            if (anchor.name.namespaceURI != wp || anchor.name.localPart != "anchor") continue
            for (shape in anchor.descendants().filter { it.name.namespaceURI == wps && it.name.localPart == "wsp" }) {
                if (shape.elements().none { it.name.namespaceURI == wps && it.name.localPart == "txbx" }) continue
                val styles = shape.elements().filter { it.name.namespaceURI == wps && it.name.localPart == "style" }
                if (styles.isNotEmpty() && (styles.size != 1 || !hasQualifiedShapeStyle(styles.single(), shape)))
                    reject(styles.getOrNull(1) ?: styles.first(), "Unsupported text frame style references")
                val properties = shape.elements().singleOrNull { it.name.namespaceURI == wps && it.name.localPart == "spPr" } ?: continue
                fillColor(properties, reject, allowAbsent = true)
                passivePaintMetadata(properties, reject)
                properties.childrenNamed("ln").forEach { line ->
                    if (!hasFrameHeightPolicy(shape, allowAutoFit = false) || hiddenCompoundInset(line) == null)
                        strokePaint(line, reject)
                }
            }
        }
    }

    fun hasQualifiedShapeStyle(style: XmlElement, shape: XmlElement? = null): Boolean {
        val references = style.elements()
        if (style.name.namespaceURI != wps || style.name.localPart != "style" || style.attributes.isNotEmpty() ||
            hasText(style) || references.size != 4 || references.map { it.name.localPart }.toSet() !=
                setOf("lnRef", "fillRef", "effectRef", "fontRef")) return false
        return references.all { reference ->
            if (reference.name.namespaceURI != drawing || reference.attributes.size != 1 || hasText(reference)) return@all false
            if (reference.name.localPart == "fontRef") {
                reference.attribute("", "idx") == "minor" && (reference.elements().isEmpty() ||
                    reference.elements().singleOrNull()?.let { color ->
                        color.name.namespaceURI == drawing && color.name.localPart == "schemeClr" &&
                            color.attributes.size == 1 && color.attribute("", "val") in setOf("dk1", "lt1") &&
                            color.elements().isEmpty() && !hasText(color)
                    } == true && shape != null && hasQualifiedFrameText(shape, style.child(drawing, "lnRef")?.attribute("", "idx") in setOf("1", "2", "3")))
            } else {
                val color = reference.elements().singleOrNull()
                val index = reference.attribute("", "idx")
                if (reference.name.localPart == "lnRef" && index in setOf("1", "2", "3")) {
                    return@all shape != null && (hasHiddenTextOutline(shape, allowAutoFit = true) || hasInheritedTextOutline(shape)) &&
                        color?.let(::qualifiedOutlineReference) == true
                }
                val inactive = index == "0" || reference.name.localPart == "fillRef" &&
                    index in setOf("1", "2", "3") && shape?.child(wps, "spPr")?.let(::hasDirectSolidFill) == true
                inactive && color?.name?.namespaceURI == drawing &&
                    color.elements().isEmpty() && !hasText(color) && when (color.name.localPart) {
                        "scrgbClr" -> color.attributes.size == 3 && setOf("r", "g", "b").all { color.attribute("", it) == "0" }
                        "schemeClr" -> color.attributes.size == 1 && color.attribute("", "val")?.let(WordThemeColors::drawingSlot) != null
                        else -> false
                    }
            }
        }
    }

    private fun XmlElement.child(namespace: String, local: String) =
        elements().singleOrNull { it.name.namespaceURI == namespace && it.name.localPart == local }

    private fun hasDirectSolidFill(properties: XmlElement): Boolean {
        val fill = properties.child(drawing, "solidFill") ?: return false
        val color = fill.elements().singleOrNull() ?: return false
        return fill.attributes.isEmpty() && !hasText(fill) && color.name.namespaceURI == drawing &&
            color.name.localPart in setOf("srgbClr", "schemeClr") && properties.child(drawing, "noFill") == null
    }

    fun qualifiedOutlineReference(color: XmlElement): Boolean {
        if (color.name.namespaceURI != drawing || color.name.localPart != "schemeClr" || color.attributes.size != 1 ||
            hasText(color) || color.attribute("", "val")?.let(WordThemeColors::drawingSlot) == null) return false
        if (color.elements().isEmpty()) return true
        val shade = color.child(drawing, "shade") ?: return false
        return color.elements().size == 1 && shade.attributes.size == 1 && shade.elements().isEmpty() && !hasText(shade) &&
            shade.attribute("", "val")?.takeIf { it.matches(Regex("[0-9]{1,6}")) }?.toIntOrNull() in 0..100_000
    }

    private fun hasHiddenTextOutline(shape: XmlElement, allowAutoFit: Boolean): Boolean {
        val outline = shape.child(wps, "spPr")?.child(drawing, "ln") ?: return false
        if (hiddenCompoundInset(outline) != null) return hasFrameHeightPolicy(shape, allowAutoFit = false)
        val width = outline.attribute("", "w")
        return outline.attributes.size == (if (width == null) 0 else 1) &&
            (width == null || width.toIntOrNull() in 0..50_800) && outline.elements().size == 1 && !hasText(outline) &&
            outline.child(drawing, "noFill")?.let(::empty) == true &&
            hasFrameHeightPolicy(shape, allowAutoFit)
    }

    private fun hasInheritedTextOutline(shape: XmlElement): Boolean =
        shape.child(wps, "spPr")?.elements()?.none { it.name == QName(drawing, "ln") } == true &&
            hasFrameHeightPolicy(shape, allowAutoFit = false)

    private fun hasFrameHeightPolicy(shape: XmlElement, allowAutoFit: Boolean): Boolean {
        val body = shape.child(wps, "bodyPr") ?: return false
        return body.child(drawing, "noAutofit")?.let(::empty) == true ||
            allowAutoFit && body.attribute("", "wrap") in setOf(null, "square") &&
            body.child(drawing, "spAutoFit")?.let(::empty) == true
    }

    fun roundedCornerScale(geometry: XmlElement, reject: (XmlElement, String) -> Nothing): Float {
        if (geometry.attributes.size != 1 || geometry.attribute("", "prst") != "roundRect" || hasText(geometry))
            reject(geometry, "Invalid preset rounded rectangle")
        val adjustments = geometry.child(drawing, "avLst")
        if (geometry.elements().isEmpty()) return 0.16667f
        if (adjustments == null || geometry.elements().size != 1 || adjustments.attributes.isNotEmpty() || hasText(adjustments))
            reject(geometry, "Invalid rounded rectangle adjustment list")
        if (adjustments.elements().isEmpty()) return 0.16667f
        val guide = adjustments.child(drawing, "gd")
        if (guide == null || adjustments.elements().size != 1 || guide.elements().isNotEmpty() || hasText(guide) ||
            guide.attributes.size != 2 || guide.attribute("", "name") != "adj")
            reject(adjustments, "Rounded rectangles support one corner adjustment")
        val value = guide.attribute("", "fmla")?.let { Regex("val ([0-9]{1,5})").matchEntire(it) }
        val raw = value?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..50_000 }
            ?: reject(guide, "Invalid rounded rectangle corner value")
        return raw / 100_000f
    }

    fun hiddenCompoundInset(line: XmlElement): Float? {
        val width = line.attribute("", "w")?.takeIf { it.matches(Regex("[0-9]{1,5}")) }?.toIntOrNull() ?: return null
        if (width !in 0..76_200 || line.attributes.size != 2 || line.attribute("", "cmpd") != "dbl" || hasText(line)) return null
        val children = line.elements()
        if (children.size != 4 || line.child(drawing, "noFill")?.let(::empty) != true ||
            line.child(drawing, "headEnd")?.let(::empty) != true ||
            line.child(drawing, "tailEnd")?.let(::empty) != true) return null
        val miter = line.child(drawing, "miter") ?: return null
        if (miter.attributes.size != 1 || miter.attribute("", "lim") != "800000" ||
            miter.elements().isNotEmpty() || hasText(miter)) return null
        return width / 25_400f
    }

    data class TextOutline(val border: PdfBorder?, val inset: Float = 0f)

    /** Word reserves half the inherited stroke width on each side of the text area. */
    fun textOutline(style: XmlElement?, line: XmlElement?, theme: XmlElement?, colors: WordThemeColors,
        reject: (XmlElement, String) -> Nothing): TextOutline? {
        val reference = style?.child(drawing, "lnRef") ?: return null
        if (reference.attribute("", "idx") == "0") return null
        val directWidth = line?.attribute("", "w")?.toIntOrNull()
        if (directWidth != null) return TextOutline(null, directWidth / 25_400f)
        val inherited = outline(reference, null, theme, colors, reject)
            ?: reject(reference, "Missing inherited text-frame outline width")
        return TextOutline(inherited.takeIf { line == null }, inherited.width / 2f)
    }

    /** Word uses the shape palette when WordprocessingML has no explicit foreground. */
    fun textThemeColor(style: XmlElement?, colors: WordThemeColors): PdfColor? {
        val color = style?.child(drawing, "fontRef")?.child(drawing, "schemeClr") ?: return null
        val slot = WordThemeColors.drawingSlot(color.attribute("", "val").orEmpty()) ?: return null
        return colors.drawingColor(color, slot, 100_000, 0)
    }

    private fun hasQualifiedFrameText(shape: XmlElement, allowOutlineWidth: Boolean): Boolean {
        val paint = shape.child(wps, "spPr") ?: return false
        val directFill = paint.child(drawing, "noFill")?.let(::empty) == true || hasDirectSolidFill(paint)
        if (!directFill || !(hasHiddenTextOutline(shape, allowAutoFit = allowOutlineWidth) || allowOutlineWidth && hasInheritedTextOutline(shape))) return false
        val japaneseCallout = paint.child(drawing, "prstGeom")?.attribute("", "prst") == "wedgeRectCallout"
        val line = paint.child(drawing, "ln")
        if (!allowOutlineWidth && line?.attributes?.isNotEmpty() == true && hiddenCompoundInset(line) == null) return false
        val content = shape.child(wps, "txbx")?.child(word, "txbxContent") ?: return false
        val paragraphs = content.elements()
        if (paragraphs.isEmpty() || paragraphs.any { it.name.namespaceURI != word || it.name.localPart != "p" }) return false
        return paragraphs.all { paragraph ->
            val nodes = paragraph.elements()
            val runs = nodes.filter { it.name.localPart == "r" }
            nodes.all {
                it.name.namespaceURI == word && it.name.localPart in setOf("pPr", "r", "bookmarkStart", "bookmarkEnd", "proofErr")
            } && runs.all runCheck@{ run ->
                val properties = run.child(word, "rPr")
                val fonts = properties?.child(word, "rFonts")
                val text = run.child(word, "t") ?: return@runCheck false
                val value = text.children.filterIsInstance<XmlText>().joinToString("") { it.text }
                run.elements().size == (if (properties == null) 1 else 2) &&
                    text.elements().isEmpty() && value.isNotEmpty() &&
                    (value.all { it in ' '..'~' || it in '\u00A0'..'\u00FF' || it in '\u2018'..'\u201D' } ||
                        japaneseCallout && WordEastAsianFontSelection.supportsJapaneseFrameText(value)) &&
                    properties?.child(word, "rtl") == null && properties?.child(word, "cs") == null &&
                    listOf("ascii", "hAnsi").none { fonts?.attribute(word, it)?.isBlank() == true }
            }
        }
    }

    fun passivePaintMetadata(parent: XmlElement, reject: (XmlElement, String) -> Nothing): Set<XmlElement> =
        passivePaintMetadata(parent, allowSavedNoFill = false, reject)

    fun passivePaintMetadata(parent: XmlElement, allowSavedNoFill: Boolean, reject: (XmlElement, String) -> Nothing): Set<XmlElement> =
        passivePaintMetadata(parent, allowSavedNoFill, allowStoredOuterShadow = false, reject = reject)

    fun passivePaintMetadata(parent: XmlElement, allowSavedNoFill: Boolean, allowStoredOuterShadow: Boolean,
                             reject: (XmlElement, String) -> Nothing): Set<XmlElement> {
        val effects = parent.childrenNamed("effectLst")
        val emptyEffects = effects.singleOrNull()?.takeIf(::emptyEffectList)
        val lists = parent.childrenNamed("extLst")
        val entries = lists.flatMap { it.elements() }
        val found = entries.any { entry ->
            hiddenProperties.values.any { it.equals(entry.attribute("", "uri"), ignoreCase = true) } ||
                entry.elements().any { it.name.namespaceURI == drawing2010 && it.name.localPart in hiddenProperties }
        }
        if (!found) return setOfNotNull(emptyEffects)
        val list = lists.singleOrNull() ?: reject(parent, "Duplicate saved frame paint lists")
        if (list.attributes.isNotEmpty() || hasText(list))
            reject(list, "Invalid saved frame paint list")
        val seen = mutableSetOf<String>()
        for (entry in entries) {
            val saved = entry.elements().singleOrNull()
            if (saved == null) {
                val emptySavedOutline = entry.name.namespaceURI == drawing && entry.name.localPart == "ext" &&
                    entry.attributes.size == 1 && hiddenProperties.getValue("hiddenLine").equals(entry.attribute("", "uri"), ignoreCase = true) &&
                    entry.elements().isEmpty() && !hasText(entry)
                val visible = parent.childrenNamed("ln").singleOrNull()
                if (emptySavedOutline && visible != null && strokePaint(visible, reject) == null && seen.add("hiddenLine")) continue
                reject(entry, "A saved frame paint extension requires one property")
            }
            val name = saved.name.localPart
            val uri = hiddenProperties[name]
            if (entry.name.namespaceURI != drawing || entry.name.localPart != "ext" || entry.attributes.size != 1 ||
                uri == null || !uri.equals(entry.attribute("", "uri"), ignoreCase = true) ||
                saved.name.namespaceURI != drawing2010 || !seen.add(name) || hasText(entry) || hasText(saved))
                reject(entry, "Invalid or duplicate saved frame paint extension")
            when (name) {
                "hiddenFill" -> {
                    val fill = parent.childrenNamed("noFill").singleOrNull()
                    val savedPaint = saved.elements().singleOrNull()
                    val savedSolid = savedPaint?.name?.namespaceURI == drawing && savedPaint.name.localPart == "solidFill"
                    val savedEmpty = allowSavedNoFill && savedPaint?.name?.namespaceURI == drawing && savedPaint.name.localPart == "noFill"
                    if (fill == null || !empty(fill) || saved.attributes.isNotEmpty() || !(savedSolid || savedEmpty))
                        reject(saved, "Saved frame fill requires an explicit invisible fill and stored solid color")
                    fillColor(saved, reject)
                }
                "hiddenLine" -> {
                    val visible = parent.childrenNamed("ln").singleOrNull()
                    if (visible == null || strokePaint(visible, reject) != null || strokePaint(saved, reject, stored = true) == null)
                        reject(saved, "Saved frame outline requires an explicit invisible outline and stored solid color")
                }
                "hiddenEffects" -> {
                    val storedEffects = saved.elements().singleOrNull()
                    val qualified = storedEffects != null && (emptyEffectList(storedEffects) ||
                        allowStoredOuterShadow && inactiveOuterShadow(storedEffects))
                    if (emptyEffects == null || saved.attributes.isNotEmpty() || !qualified)
                        reject(saved, "Saved effects require an empty visible effect list and a qualified stored effect")
                }
            }
        }
        return setOfNotNull(list, emptyEffects)
    }

    private fun inactiveOuterShadow(effects: XmlElement): Boolean {
        if (effects.name != QName(drawing, "effectLst") || effects.attributes.isNotEmpty() || hasText(effects)) return false
        val shadow = effects.elements().singleOrNull()?.takeIf { it.name == QName(drawing, "outerShdw") } ?: return false
        val attributes = setOf("dist", "dir", "algn", "rotWithShape")
        if (shadow.attributes.keys.any { it.namespaceURI.isNotEmpty() || it.localPart !in attributes } || hasText(shadow))
            return false
        fun integer(name: String, allowed: LongRange): Boolean =
            shadow.attribute("", name)?.let { value -> value.toLongOrNull()?.let { it in allowed } == true } ?: true
        if (!integer("dist", 0..914_400L) || !integer("dir", 0L until 21_600_000L) ||
            shadow.attribute("", "algn") !in setOf(null, "ctr") || shadow.attribute("", "rotWithShape") !in
            setOf(null, "0", "1", "false", "true")) return false
        val color = shadow.elements().singleOrNull()?.takeIf { it.name == QName(drawing, "srgbClr") } ?: return false
        return color.attributes.keys == setOf(QName("val")) && color.attribute("", "val")?.matches(Regex("[0-9A-Fa-f]{6}")) == true &&
            color.elements().isEmpty() && !hasText(color)
    }

    private fun XmlElement.childrenNamed(local: String) =
        elements().filter { it.name.namespaceURI == drawing && it.name.localPart == local }

    private fun emptyEffectList(node: XmlElement): Boolean =
        node.name.namespaceURI == drawing && node.name.localPart == "effectLst" && empty(node)

    private fun empty(node: XmlElement): Boolean = node.attributes.isEmpty() && node.elements().isEmpty() && !hasText(node)

    private fun hasText(node: XmlElement): Boolean = node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }

    fun fill(parent: XmlElement, theme: WordThemeColors, reject: (XmlElement, String) -> Nothing): PdfColor? =
        fillColor(parent, reject, allowAbsent = true)?.let { resolve(it, theme) }

    fun stroke(node: XmlElement, theme: WordThemeColors, reject: (XmlElement, String) -> Nothing): PdfBorder? =
        strokePaint(node, reject)?.let { (width, color) -> PdfBorder(width, resolve(color, theme)) }

    fun cellFill(parent: XmlElement, theme: WordThemeColors, reject: (XmlElement, String) -> Nothing): PdfColor? =
        fillColor(parent, reject, allowSystemColors = true)?.let { resolve(it, theme) }

    /** A solid direct line can override the theme color while keeping its saved width. */
    fun cellOutline(line: XmlElement, reference: XmlElement?, theme: XmlElement?, colors: WordThemeColors,
        reject: (XmlElement, String) -> Nothing): PdfBorder? = cellOutline(line, reference, theme, colors, false, reject)

    fun cellArrowOutline(line: XmlElement, reference: XmlElement?, theme: XmlElement?, colors: WordThemeColors,
        reject: (XmlElement, String) -> Nothing): PdfBorder? = cellOutline(line, reference, theme, colors, true, reject)

    private fun cellOutline(line: XmlElement, reference: XmlElement?, theme: XmlElement?, colors: WordThemeColors,
        allowRgbShade: Boolean, reject: (XmlElement, String) -> Nothing): PdfBorder? {
        fun qualifiedStroke(node: XmlElement, fail: (XmlElement, String) -> Nothing) =
            strokePaint(node, fail, allowSystemColors = true, allowRgbShade = allowRgbShade)
                ?.let { (width, color) -> PdfBorder(width, resolve(color, colors)) }
        if (line.attribute("", "w") != null || reference == null || reference.attribute("", "idx") == "0")
            return qualifiedStroke(line, reject)
        val inherited = outline(reference, null, theme, colors, reject) ?: reject(line, "Missing inherited rectangle outline width")
        val width = (inherited.width * 12_700f).roundToInt().toString()
        val attributes = line.attributes.toMutableMap().apply { put(QName("w"), width) }
        val explicit = XmlElement(line.name, attributes, line.namespaces).also {
            it.children.addAll(line.children)
        }
        return qualifiedStroke(explicit) { origin, message -> reject(if (origin === explicit) line else origin, message) }
    }

    /** The caller has validated the shape style and guaranteed a direct noFill. */
    fun outline(reference: XmlElement, explicit: XmlElement?, theme: XmlElement?, colors: WordThemeColors,
        reject: (XmlElement, String) -> Nothing): PdfBorder? {
        if (reference.attribute("", "idx") == "0") return explicit?.let { stroke(it, colors, reject) }
        if (explicit != null) reject(explicit, "Only an explicit border without a theme outline is qualified")
        val index = reference.attribute("", "idx")?.toIntOrNull()?.takeIf { it in 1..3 }
            ?: reject(reference, "Invalid frame theme outline index")
        fun child(parent: XmlElement, name: String): XmlElement = parent.childrenNamed(name).singleOrNull()
            ?: reject(parent, "Missing or duplicate frame theme $name")
        val root = theme ?: reject(reference, "Theme outline requires an embedded document theme")
        val matrix = child(child(root, "themeElements"), "fmtScheme")
        val styles = child(matrix, "lnStyleLst")
        if (styles.attributes.isNotEmpty() || hasText(styles) || styles.elements().size != 3 ||
            styles.childrenNamed("ln").size != 3) reject(styles, "Invalid frame theme outline list")
        val paint = strokePaint(styles.elements()[index - 1], reject, allowPlaceholder = true) ?: return null
        val (width, color) = paint
        if (color.name.localPart != "schemeClr" || color.attribute("", "val") != "phClr")
            return PdfBorder(width, resolve(color, colors))
        val source = reference.elements().single()
        val slot = WordThemeColors.drawingSlot(source.attribute("", "val").orEmpty())
            ?: reject(source, "Unsupported frame outline theme color")
        val original = colors.drawingColor(source, slot, 100_000, 0)
        val ratio = (source.elements().singleOrNull()?.attribute("", "val")?.toInt() ?: 100_000) / 100_000.0
        return PdfBorder(width, shade(original, ratio))
    }

    private fun shade(color: PdfColor, ratio: Double): PdfColor {
        // DrawingML shading scales the linear sRGB components.
        fun channel(value: Int): Int {
            val srgb = value / 255.0
            val linear = (if (srgb <= .04045) srgb / 12.92 else ((srgb + .055) / 1.055).pow(2.4)) * ratio
            val encoded = if (linear <= .0031308) linear * 12.92 else 1.055 * linear.pow(1.0 / 2.4) - .055
            return (encoded * 255).roundToInt()
        }
        return PdfColor(channel(color.red), channel(color.green), channel(color.blue))
    }

    private fun fillColor(parent: XmlElement, reject: (XmlElement, String) -> Nothing, allowAbsent: Boolean = false,
        allowPlaceholder: Boolean = false, allowSystemColors: Boolean = false, allowRgbShade: Boolean = false): XmlElement? {
        val fills = parent.elements().filter { it.name.namespaceURI == drawing && it.name.localPart in setOf("solidFill", "noFill") }
        if (fills.isEmpty() && allowAbsent) return null
        if (fills.size != 1) reject(fills.getOrNull(1) ?: parent, "Explicit single frame fill required")
        val node = fills.single()
        if (node.attributes.isNotEmpty() || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
            reject(node, "Unsupported frame fill attribute or text")
        if (node.name.localPart == "noFill") {
            if (node.elements().isNotEmpty()) reject(node, "Invalid frame noFill content")
            return null
        }
        val color = node.elements().singleOrNull() ?: reject(node, "Explicit single frame color required")
        if (allowSystemColors && color.name.namespaceURI == drawing && color.name.localPart == "sysClr") {
            if (WordThemeColors.standardSystemRgb(color) == null) reject(color, "Unsupported table-cell rectangle system color")
            return color
        }
        val value = color.attribute("", "val").orEmpty()
        if (color.name.namespaceURI != drawing || color.attributes.size != 1 ||
            color.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
            reject(color, "Unsupported original frame RGB color")
        when (color.name.localPart) {
            "prstClr" -> {
                if (color.elements().isNotEmpty()) reject(color, "Frame preset color transformations are not qualified")
                if (value !in setOf("black", "white")) reject(color, "Unsupported original frame preset color")
            }
            "schemeClr" -> if (!allowPlaceholder || value != "phClr" || color.elements().isNotEmpty()) validateScheme(color, value, reject)
            "srgbClr" -> {
                if (!value.matches(Regex("[0-9A-Fa-f]{6}"))) reject(color, "Unsupported original frame RGB color")
                val transforms = color.elements()
                if (transforms.firstOrNull()?.name == QName(drawing, "lumMod")) {
                    if (transforms.size > 2) reject(transforms[2], "Extra RGB frame luminance transform is not qualified")
                    validateLuminance(transforms.first(), "lumMod", reject)
                    transforms.getOrNull(1)?.let { validateLuminance(it, "lumOff", reject) }
                    return color
                }
                for (transform in transforms) {
                    val opaque = transform.name == QName(drawing, "alpha") && transform.attributes.size == 1 &&
                        transform.attribute("", "val") == "100000" && transform.elements().isEmpty()
                    val shade = allowRgbShade && transforms.size == 1 && shadeAmount(transform) != null
                    if (!opaque && !shade)
                        reject(transform, "Frame color transformations or transparency are not qualified")
                }
            }
            else -> reject(color, "Unsupported original frame RGB color")
        }
        return color
    }

    private fun validateScheme(color: XmlElement, value: String, reject: (XmlElement, String) -> Nothing) {
        if (WordThemeColors.drawingSlot(value) == null) reject(color, "Unsupported original frame theme color")
        val transforms = color.elements()
        if (transforms.size > 2) reject(transforms[2], "Extra frame theme color transform is not qualified")
        transforms.getOrNull(0)?.let { validateLuminance(it, "lumMod", reject) }
        transforms.getOrNull(1)?.let { validateLuminance(it, "lumOff", reject) }
    }

    private fun validateLuminance(node: XmlElement, name: String, reject: (XmlElement, String) -> Nothing) {
        val raw = node.attribute("", "val").orEmpty()
        if (node.name.namespaceURI != drawing || node.name.localPart != name ||
            node.attributes.size != 1 || !raw.matches(Regex("[0-9]{1,6}")) || raw.toInt() !in 0..100_000 ||
            node.elements().isNotEmpty() || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
            reject(node, "Unsupported frame luminance adjustment")
    }

    private fun resolve(color: XmlElement, theme: WordThemeColors): PdfColor {
        val value = requireNotNull(if (color.name.localPart == "sysClr") WordThemeColors.standardSystemRgb(color) else color.attribute("", "val"))
        return when (color.name.localPart) {
            "prstClr" -> if (value == "black") PdfColor(0, 0, 0) else PdfColor(255, 255, 255)
            "schemeClr" -> {
                val transforms = color.elements()
                val modulation = transforms.getOrNull(0)?.attribute("", "val")?.toInt() ?: 100_000
                val offset = transforms.getOrNull(1)?.attribute("", "val")?.toInt() ?: 0
                theme.drawingColor(color, requireNotNull(WordThemeColors.drawingSlot(value)), modulation, offset)
            }
            else -> {
                val rgb = PdfColor(value.take(2).toInt(16), value.substring(2, 4).toInt(16), value.takeLast(2).toInt(16))
                val transforms = color.elements()
                if (transforms.firstOrNull()?.name == QName(drawing, "lumMod")) {
                    val modulation = requireNotNull(transforms.first().attribute("", "val")).toInt()
                    val offset = transforms.getOrNull(1)?.attribute("", "val")?.toInt() ?: 0
                    theme.drawingLuminance(rgb, modulation, offset)
                } else transforms.singleOrNull()?.let(::shadeAmount)?.let { shade(rgb, it) } ?: rgb
            }
        }
    }

    private fun shadeAmount(node: XmlElement): Double? = node.attribute("", "val")?.takeIf {
        node.name == QName(drawing, "shade") && node.attributes.size == 1 && node.children.isEmpty() && it.matches(Regex("[0-9]{1,6}"))
    }?.toIntOrNull()?.takeIf { it in 0..100_000 }?.div(100_000.0)

    private fun strokePaint(
        node: XmlElement, reject: (XmlElement, String) -> Nothing, stored: Boolean = false, allowPlaceholder: Boolean = false,
        allowSystemColors: Boolean = false, allowRgbShade: Boolean = false,
    ): Pair<Float, XmlElement>? {
        if (node.attributes.keys.any { it.namespaceURI.isNotEmpty() || it.localPart !in setOf("w", "cap", "cmpd", "algn") } ||
            node.attribute("", "cap") !in setOf(null, "flat", "rnd", "sq") || node.attribute("", "cmpd") !in setOf(null, "sng") ||
            node.attribute("", "algn") !in setOf(null, "ctr")) reject(node, "Only centered solid frame strokes are qualified")
        validateStrokeChildren(node, reject)
        val raw = node.attribute("", "w")
        val width = raw?.toLongOrNull()
        if (raw != null && (!raw.matches(Regex("[0-9]{1,10}")) || width == null || width !in 0L..182_880_000L))
            reject(node, "Invalid original frame ln/@w")
        val color = fillColor(node, reject, allowPlaceholder = allowPlaceholder, allowSystemColors = allowSystemColors, allowRgbShade = allowRgbShade) ?: return null
        if (width == null || width !in 1270L..50_800L && !(stored && width == 0L))
            reject(node, "Frame ln/@w exceeds the qualified border bounds")
        return width / 12700f to color
    }

    private fun validateStrokeChildren(line: XmlElement, reject: (XmlElement, String) -> Nothing) {
        val seen = mutableSetOf<String>()
        for (node in line.elements()) {
            val name = node.name.localPart
            if (node.name.namespaceURI != drawing || name !in setOf("solidFill", "noFill", "miter", "headEnd", "tailEnd", "prstDash") || !seen.add(name))
                reject(node, "Unsupported or duplicate frame stroke feature")
            when (name) {
                "miter" -> validateMiter(node, reject)
                "prstDash" -> if (node.attributes.size != 1 || node.attribute("", "val") != "solid" || node.elements().isNotEmpty())
                    reject(node, "Dashed frame strokes are not qualified")
                "headEnd", "tailEnd" -> validateEnd(node, reject)
            }
        }
    }

    private fun validateMiter(node: XmlElement, reject: (XmlElement, String) -> Nothing) {
        val raw = node.attribute("", "lim")
        val value = raw?.toLongOrNull() ?: if (raw == null) 800_000L else -1L
        if (node.attributes.keys.any { it.namespaceURI.isNotEmpty() || it.localPart != "lim" } || node.elements().isNotEmpty() ||
            value !in 141_422L..2_147_483_647L) reject(node, "Frame miter changes the rectangular border corners")
    }

    private fun validateEnd(node: XmlElement, reject: (XmlElement, String) -> Nothing) {
        if (node.attributes.keys.any { it.namespaceURI.isNotEmpty() || it.localPart !in setOf("type", "w", "len") } ||
            node.attribute("", "type") !in setOf(null, "none") || node.attribute("", "w") !in setOf(null, "sm", "med", "lg") ||
            node.attribute("", "len") !in setOf(null, "sm", "med", "lg") || node.elements().isNotEmpty())
            reject(node, "Frame stroke arrows are not qualified")
    }

}
