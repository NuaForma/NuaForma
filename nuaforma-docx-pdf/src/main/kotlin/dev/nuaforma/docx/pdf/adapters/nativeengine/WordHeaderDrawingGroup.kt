package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.*
import javax.xml.namespace.QName

/** Inline DrawingML header groups with one rectangular textbox and one horizontal rule. */
internal object WordHeaderDrawingGroup {
    const val namespace = "http://schemas.microsoft.com/office/word/2010/wordprocessingGroup"
    private const val w = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private const val a = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val wsp = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
    private const val wp14 = "http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing"
    private val knownBodyDefaults = mapOf("rot" to "0", "spcFirstLastPara" to "0", "vertOverflow" to "overflow",
        "horzOverflow" to "overflow", "vert" to "horz", "wrap" to "square", "numCol" to "1", "spcCol" to "0",
        "rtlCol" to "0", "fromWordArt" to "0", "anchor" to "t", "anchorCtr" to "0", "forceAA" to "0", "compatLnSpc" to "1")
    private val booleanBodyDefaults = setOf("spcFirstLastPara", "rtlCol", "fromWordArt", "anchorCtr", "forceAA", "compatLnSpc")

    data class Group(val width: Float, val height: Float, val effect: PdfMargins, val frame: Frame?, val rule: Rule?)
    data class Frame(val left: Float, val top: Float, val width: Float, val height: Float, val padding: PdfMargins,
                     val fill: PdfColor?, val content: XmlElement, val visibleTextOverflow: Boolean)
    data class Rule(val left: Float, val right: Float, val top: Float, val stroke: PdfLineStroke)
    private data class Point(val x: Double, val y: Double)

    fun matches(drawing: XmlElement): Boolean {
        val group = drawing.group() ?: return false
        val shapes = group.elements().filter { it.name == QName(wsp, "wsp") }
        val presets = shapes.map { it.child(wsp, "spPr")?.child(a, "prstGeom")?.attribute("", "prst") }
        return presets.isNotEmpty() && presets.distinct().size == presets.size && presets.all { it in setOf("rect", "line") }
    }

    fun read(drawing: XmlElement, theme: WordThemeColors, themeDefinition: XmlElement?,
             reject: (XmlElement, String) -> Nothing): Group {
        fun valid(node: XmlElement, condition: Boolean, message: String) {
            if (!condition || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) reject(node, message)
        }
        fun outline(node: XmlElement, ns: String, allowed: Set<String>) {
            val children = node.elements()
            valid(node, children.all { it.name.namespaceURI == ns && it.name.localPart in allowed } &&
                children.map { it.name }.distinct().size == children.size, "Unsupported inline header group child")
        }
        fun child(node: XmlElement, ns: String, name: String) = node.child(ns, name)
            ?: reject(node, "Missing or duplicate inline header group property: $name")
        fun number(node: XmlElement, name: String): Double = node.attribute("", name)?.toLongOrNull()?.toDouble()
            ?.takeIf { it in -182_880_000.0..182_880_000.0 } ?: reject(node, "Invalid inline header group coordinate")
        fun point(node: XmlElement, first: String, second: String): Point {
            valid(node, node.attributes.keys == setOf(QName(first), QName(second)) && node.elements().isEmpty(),
                "Unsupported inline header group coordinate")
            return Point(number(node, first), number(node, second))
        }
        fun plainPreset(geometry: XmlElement) {
            outline(geometry, a, setOf("avLst"))
            valid(geometry, geometry.attributes.keys == setOf(QName("prst")) &&
                geometry.elements().all { it.attributes.isEmpty() && it.children.isEmpty() }, "Unsupported inline header group shape preset")
        }
        val inline = child(drawing, wp, "inline")
        val group = drawing.group() ?: reject(drawing, "Invalid inline header drawing group")
        valid(drawing, drawing.attributes.isEmpty() && drawing.elements() == listOf(inline), "Invalid inline header group container")
        valid(inline, inline.attributes.all { (key, value) ->
            key.namespaceURI.isEmpty() && key.localPart in setOf("distT", "distR", "distB", "distL") && value == "0" ||
                key.namespaceURI == wp14 && key.localPart in setOf("anchorId", "editId") && value.matches(Regex("[0-9A-Fa-f]{8}"))
        } && inline.elements().all {
            it.name == QName(a, "graphic") || it.name.namespaceURI == wp && it.name.localPart in setOf("extent", "effectExtent", "docPr", "cNvGraphicFramePr")
        } && inline.elements().map { it.name }.distinct().size == inline.elements().size, "Unsupported inline header group properties")
        inline.child(wp, "docPr")?.let { properties ->
            valid(properties, properties.elements().isEmpty() && properties.attributes.all { (key, _) ->
                key.namespaceURI.isEmpty() && key.localPart in setOf("id", "name", "descr", "title")
            }, "Unsupported inline header group drawing metadata")
        }
        inline.child(wp, "cNvGraphicFramePr")?.let {
            valid(it, it.attributes.isEmpty() && it.elements().isEmpty(), "Unsupported inline header group frame properties")
        }
        val extent = point(child(inline, wp, "extent"), "cx", "cy")
        val zero = Point(0.0, 0.0)
        val effect = inline.child(wp, "effectExtent")?.let { WordInlineImagePadding.read(it, reject) } ?: PdfMargins(0f, 0f, 0f, 0f)
        valid(inline, effect.left == 0f && effect.top == 0f && effect.right <= 4f && effect.bottom <= 4f,
            "Inline header group effect extent exceeds its print allowance")
        val children = group.elements()
        val shapes = children.filter { it.name == QName(wsp, "wsp") }
        val groupProperties = child(group, namespace, "grpSpPr")
        val metadata = group.child(namespace, "cNvGrpSpPr")
        valid(group, group.attributes.isEmpty() && shapes.size in 1..2 && children.all { it === groupProperties || it === metadata || it in shapes } &&
            (metadata == null || metadata.attributes.isEmpty() && metadata.children.isEmpty()), "Unsupported grouped header objects")
        outline(groupProperties, a, setOf("xfrm"))
        val transform = child(groupProperties, a, "xfrm")
        outline(transform, a, setOf("off", "ext", "chOff", "chExt"))
        val childSize = point(child(transform, a, "chExt"), "cx", "cy")
        valid(transform, transform.attributes.isEmpty() && groupProperties.attributes.isEmpty() &&
            extent.x > 0 && extent.y > 0 && childSize.x > 0 && childSize.y > 0 &&
            point(child(transform, a, "off"), "x", "y") == zero && point(child(transform, a, "chOff"), "x", "y") == zero &&
            point(child(transform, a, "ext"), "cx", "cy") == extent, "Unsupported inline header group transform")
        fun x(value: Double) = (value * extent.x / childSize.x / 12700).toFloat()
        fun y(value: Double) = (value * extent.y / childSize.y / 12700).toFloat()
        var frame: Frame? = null
        var rule: Rule? = null
        for (shape in shapes) {
            val properties = child(shape, wsp, "spPr")
            val geometry = child(properties, a, "prstGeom")
            plainPreset(geometry)
            val local = child(properties, a, "xfrm")
            outline(local, a, setOf("off", "ext"))
            val position = point(child(local, a, "off"), "x", "y")
            val size = point(child(local, a, "ext"), "cx", "cy")
            valid(local, local.attributes.isEmpty() && properties.attributes.isEmpty() && shape.attributes.isEmpty() &&
                position.x >= 0 && position.y >= 0 && size.x > 0 && size.y >= 0 &&
                position.x + size.x <= childSize.x && position.y + size.y <= childSize.y, "Inline header group shape leaves the group bounds")
            when (geometry.attribute("", "prst")) {
                "rect" -> {
                    if (frame != null || size.y <= 0) reject(shape, "Invalid inline header group textbox")
                    outline(shape, wsp, setOf("cNvPr", "cNvSpPr", "spPr", "txbx", "bodyPr"))
                    outline(properties, a, setOf("xfrm", "prstGeom", "solidFill", "noFill", "ln"))
                    val flags = child(shape, wsp, "cNvSpPr")
                    valid(flags, flags.attributes.keys == setOf(QName("txBox")) && flags.attribute("", "txBox") in setOf("1", "true") &&
                        flags.elements().isEmpty(), "Invalid grouped textbox metadata")
                    val box = child(shape, wsp, "txbx")
                    val content = child(box, w, "txbxContent")
                    valid(box, box.attributes.isEmpty() && box.elements() == listOf(content) &&
                        content.attributes.isEmpty() && content.elements().isNotEmpty() &&
                        content.elements().all { it.name == QName(w, "p") }, "Unsupported grouped textbox content")
                    val layout = child(shape, wsp, "bodyPr")
                    val padding = setOf("lIns", "tIns", "rIns", "bIns")
                    outline(layout, a, setOf("prstTxWarp", "noAutofit"))
                    valid(layout, layout.attributes.all { (key, value) ->
                        val default = knownBodyDefaults[key.localPart]
                        key.namespaceURI.isEmpty() && (key.localPart in padding || default == value ||
                            key.localPart in booleanBodyDefaults && if (default == "1") value == "true" else value == "false")
                    } && layout.elements().all {
                        if (it.name.localPart == "noAutofit") it.children.isEmpty() && it.attributes.isEmpty()
                        else it.attributes == mapOf(QName("prst") to "textNoShape") && it.elements().all { list ->
                            list.name == QName(a, "avLst") && list.children.isEmpty() && list.attributes.isEmpty()
                        }
                    }, "Unsupported grouped textbox layout")
                    fun inset(name: String, fallback: Float) = if (layout.attribute("", name) == null) fallback else
                        (number(layout, name) / 12700).toFloat().takeIf { it in 0f..72f } ?: reject(layout, "Invalid grouped textbox padding")
                    val insets = PdfMargins(inset("tIns", 3.6f), inset("rIns", 7.2f), inset("bIns", 3.6f), inset("lIns", 7.2f))
                    val line = properties.child(a, "ln")
                    valid(properties, line == null || line.elements().singleOrNull()?.let { it.name == QName(a, "noFill") && it.children.isEmpty() &&
                        it.attributes.isEmpty() } == true && line.attributes.keys.all { it == QName("w") }, "Grouped textbox outlines are outside the profile")
                    frame = Frame(x(position.x), y(position.y), x(size.x), y(size.y), insets,
                        WordFramePaint.fill(properties, theme, reject), content, layout.attribute("", "vertOverflow") == "overflow")
                }
                "line" -> {
                    if (rule != null || size.y != 0.0) reject(shape, "Grouped header rules must be horizontal")
                    outline(shape, wsp, setOf("cNvPr", "cNvCnPr", "spPr", "style", "bodyPr"))
                    outline(properties, a, setOf("xfrm", "prstGeom", "ln"))
                    for (name in listOf("cNvCnPr", "bodyPr")) shape.child(wsp, name)?.let {
                        valid(it, it.attributes.isEmpty() && it.children.isEmpty(), "Unsupported grouped header line metadata")
                    }
                    shape.child(wsp, "style")?.let { style ->
                        outline(style, a, setOf("lnRef", "fillRef", "effectRef", "fontRef"))
                        valid(style, style.attributes.isEmpty() && style.elements().all { ref ->
                            val expected = when (ref.name.localPart) {
                                "lnRef" -> "1"; "fontRef" -> "minor"; else -> "0"
                            }
                            ref.attributes == mapOf(QName("idx") to expected) && ref.elements().singleOrNull()?.let { color ->
                                color.name == QName(a, "schemeClr") && color.attributes == mapOf(QName("val") to
                                    if (ref.name.localPart == "fontRef") "tx1" else "accent1") && color.children.isEmpty()
                            } == true
                        }, "Unsupported grouped header line style reference")
                        if (style.child(a, "lnRef") != null) {
                            val themeLine = themeDefinition?.child(a, "themeElements")?.child(a, "fmtScheme")
                                ?.child(a, "lnStyleLst")?.elements()?.firstOrNull()
                            valid(style, themeLine?.name == QName(a, "ln") &&
                                themeLine.attribute("", "cap") in setOf(null, "flat") &&
                                themeLine.attribute("", "cmpd") in setOf(null, "sng") &&
                                themeLine.attribute("", "algn") in setOf(null, "ctr") &&
                                themeLine.elements().all {
                                    it.name == QName(a, "solidFill") ||
                                        it.name == QName(a, "prstDash") && it.attributes == mapOf(QName("val") to "solid") &&
                                        it.elements().isEmpty()
                                }, "Unsupported inherited grouped header line stroke")
                        }
                    }
                    val line = child(properties, a, "ln")
                    valid(line, line.attributes.keys == setOf(QName("w")) && line.elements().singleOrNull()?.name == QName(a, "solidFill"),
                        "A grouped header line requires an explicit solid stroke")
                    val border = WordFramePaint.stroke(line, theme, reject) ?: reject(line, "Missing grouped header line stroke")
                    rule = Rule(x(position.x), x(position.x + size.x), y(position.y), PdfLineStroke(border.width, border.color))
                }
                else -> reject(geometry, "Unsupported inline header group geometry")
            }
            shape.child(wsp, "cNvPr")?.let {
                valid(it, it.attributes.keys.all { key -> key.namespaceURI.isEmpty() && key.localPart in setOf("id", "name", "descr", "title") } &&
                    it.elements().isEmpty(), "Unsupported grouped shape metadata")
            }
        }
        return Group((extent.x / 12700).toFloat(), (extent.y / 12700).toFloat(), effect, frame, rule)
    }

    private fun XmlElement.group(): XmlElement? {
        if (name != QName(w, "drawing")) return null
        val graphic = child(wp, "inline")?.child(a, "graphic") ?: return null
        val data = graphic.child(a, "graphicData") ?: return null
        if (graphic.attributes.isNotEmpty() || graphic.elements() != listOf(data) || data.elements().size != 1 ||
            data.attributes != mapOf(QName("uri") to namespace)) return null
        return data.child(namespace, "wgp")
    }

    private fun XmlElement.child(ns: String, name: String): XmlElement? = elements().singleOrNull { it.name == QName(ns, name) }
}
