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
    private data class Segment(val start: Point, val width: Double, val stroke: PdfLineStroke)

    fun matches(drawing: XmlElement): Boolean {
        val group = drawing.group() ?: return false
        val shapes = group.elements().filter { it.name == QName(wsp, "wsp") }
        val presets = shapes.map { it.child(wsp, "spPr")?.child(a, "prstGeom")?.attribute("", "prst") }
        return presets.isNotEmpty() && presets.distinct().size == presets.size && presets.all { it in setOf("rect", "line") }
    }

    fun matchesBodyStroke(drawing: XmlElement): Boolean {
        val group = drawing.group() ?: return false
        if (hasJoinedHorizontalRules(group)) return true
        val shape = group.child(wsp, "wsp") ?: return false
        val properties = shape.child(wsp, "spPr") ?: return false
        return shape.child(wsp, "txbx") == null && properties.child(a, "custGeom") != null &&
            properties.child(a, "ln") != null
    }

    private fun hasJoinedHorizontalRules(group: XmlElement): Boolean {
        val members = group.elements().filter { it.name == QName(wsp, "wsp") }
        return members.size == 2 && members.all { shape ->
            shape.child(wsp, "spPr")?.child(a, "prstGeom")?.attribute("", "prst") == "line"
        }
    }

    fun bodyStroke(drawing: XmlElement, theme: WordThemeColors, reject: (XmlElement, String) -> Nothing): PdfHorizontalRuleRun {
        val group = read(drawing, theme, null, reject, bodyStroke = true)
        val rule = group.rule ?: reject(drawing, "Inline stroke group requires one horizontal stroke")
        val width = group.width + group.effect.left + group.effect.right
        // Word reserves the left effect in flow and includes it in the group's paint offset.
        val effectOffset = if (drawing.group()?.let(::hasJoinedHorizontalRules) == true) group.effect.left else 2f * group.effect.left
        val ink = PdfHorizontalRuleInk(effectOffset + rule.left, rule.right - rule.left,
            group.height + group.effect.bottom - rule.top)
        return PdfHorizontalRuleRun(width, rule.stroke, ink)
    }

    fun read(drawing: XmlElement, theme: WordThemeColors, themeDefinition: XmlElement?,
             reject: (XmlElement, String) -> Nothing): Group = read(drawing, theme, themeDefinition, reject, bodyStroke = false)

    private fun read(drawing: XmlElement, theme: WordThemeColors, themeDefinition: XmlElement?,
        reject: (XmlElement, String) -> Nothing, bodyStroke: Boolean): Group {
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
        fun blankLock(node: XmlElement, lock: String): Boolean =
            node.attributes.isEmpty() && node.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                (node.elements().isEmpty() || bodyStroke &&
                node.elements().singleOrNull()?.let { leaf ->
                    leaf.name == QName(a, lock) && leaf.attributes.isEmpty() && leaf.children.isEmpty()
                } == true)
        fun plainPreset(geometry: XmlElement) {
            outline(geometry, a, setOf("avLst"))
            valid(geometry, geometry.attributes.keys == setOf(QName("prst")) &&
                geometry.elements().all { it.attributes.isEmpty() && it.children.isEmpty() }, "Unsupported inline header group shape preset")
        }
        val inline = child(drawing, wp, "inline")
        val group = drawing.group() ?: reject(drawing, "Invalid inline header drawing group")
        val joined = bodyStroke && hasJoinedHorizontalRules(group)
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
            valid(it, blankLock(it, "graphicFrameLocks"), "Unsupported inline group frame properties")
        }
        val extent = point(child(inline, wp, "extent"), "cx", "cy")
        val zero = Point(0.0, 0.0)
        val effect = inline.child(wp, "effectExtent")?.let { WordInlineImagePadding.read(it, reject) } ?: PdfMargins(0f, 0f, 0f, 0f)
        valid(inline, (effect.top == 0f || joined && effect.top <= 1f) && effect.right <= 4f && effect.bottom <= 4f &&
            (if (bodyStroke) effect.left <= 4f else effect.left == 0f), "Inline group effect extent exceeds its print allowance")
        val children = group.elements()
        val shapes = children.filter { it.name == QName(wsp, "wsp") }
        val groupProperties = child(group, namespace, "grpSpPr")
        val metadata = group.child(namespace, "cNvGrpSpPr")
        valid(group, group.attributes.isEmpty() && shapes.size in 1..2 && children.all { it === groupProperties || it === metadata || it in shapes } &&
            (metadata == null || blankLock(metadata, "grpSpLocks")), "Unsupported grouped objects")
        outline(groupProperties, a, setOf("xfrm"))
        val transform = child(groupProperties, a, "xfrm")
        outline(transform, a, setOf("off", "ext", "chOff", "chExt"))
        val childSize = point(child(transform, a, "chExt"), "cx", "cy")
        valid(transform, transform.attributes.isEmpty() &&
            (groupProperties.attributes.isEmpty() || joined && groupProperties.attributes == mapOf(QName("bwMode") to "auto")) &&
            extent.x > 0 && extent.y > 0 && childSize.x > 0 && childSize.y > 0 &&
            point(child(transform, a, "off"), "x", "y") == zero && point(child(transform, a, "chOff"), "x", "y") == zero &&
            point(child(transform, a, "ext"), "cx", "cy") == extent, "Unsupported inline header group transform")
        fun x(value: Double) = (value * extent.x / childSize.x / 12700).toFloat()
        fun y(value: Double) = (value * extent.y / childSize.y / 12700).toFloat()
        if (joined) {
            valid(transform, x(childSize.x) in .1f..1000f && x(childSize.x) + effect.left + effect.right <= 1000f &&
                y(childSize.y) + effect.bottom <= 8f,
                "The joined inline rule must fit the line box")
            val segments = shapes.map { shape ->
                outline(shape, wsp, setOf("cNvPr", "cNvCnPr", "spPr", "bodyPr"))
                valid(shape, shape.attributes.isEmpty(), "Unsupported joined rule shape")
                shape.child(wsp, "cNvPr")?.let { properties ->
                    valid(properties, properties.elements().isEmpty() && properties.attributes.all { (key, _) ->
                        key.namespaceURI.isEmpty() && key.localPart in setOf("id", "name", "descr", "title")
                    }, "Unsupported joined rule identity")
                }
                val connection = child(shape, wsp, "cNvCnPr")
                valid(connection, connection.attributes.isEmpty() && connection.elements().singleOrNull()?.let { lock ->
                    lock.name == QName(a, "cxnSpLocks") &&
                        lock.attributes.keys == setOf(QName("noChangeShapeType")) &&
                        lock.attribute("", "noChangeShapeType") in setOf("1", "true") && lock.children.isEmpty()
                } == true, "Unsupported joined rule connector")
                val body = child(shape, wsp, "bodyPr")
                valid(body, body.attributes.isEmpty() && body.elements().isEmpty(), "Unsupported joined rule text")
                val paint = child(shape, wsp, "spPr")
                outline(paint, a, setOf("xfrm", "prstGeom", "noFill", "ln", "extLst"))
                valid(paint, paint.attributes in setOf(emptyMap(), mapOf(QName("bwMode") to "auto")), "Unsupported joined rule paint mode")
                val geometry = child(paint, a, "prstGeom")
                plainPreset(geometry)
                val noFill = child(paint, a, "noFill")
                valid(noFill, noFill.attributes.isEmpty() && noFill.elements().isEmpty(), "Unsupported joined rule fill")
                val saved = WordFramePaint.passivePaintMetadata(paint, allowSavedNoFill = true, reject)
                paint.child(a, "extLst")?.let { valid(it, it in saved, "Unsupported joined rule effects") }
                val local = child(paint, a, "xfrm")
                outline(local, a, setOf("off", "ext"))
                val position = point(child(local, a, "off"), "x", "y")
                val size = point(child(local, a, "ext"), "cx", "cy")
                valid(local, local.attributes.isEmpty() && position.x >= 0.0 && position.y in 0.0..childSize.y &&
                    size.x > 0.0 && position.x + size.x <= childSize.x && size.y == 0.0, "Invalid horizontal segment")
                val line = child(paint, a, "ln")
                outline(line, a, setOf("solidFill", "prstDash", "round", "headEnd", "tailEnd"))
                valid(line, line.attributes.keys == setOf(QName("w")) && line.elements().filter { it.name.localPart != "solidFill" }.all {
                    it.elements().isEmpty() && it.attributes == if (it.name.localPart == "prstDash") mapOf(QName("val") to "solid") else emptyMap()
                }, "Unsupported joined rule stroke")
                val solid = XmlElement(line.name, line.attributes, line.namespaces).also {
                    it.children.add(child(line, a, "solidFill"))
                }
                val stroke = WordFramePaint.stroke(solid, theme) { _, message -> reject(line, message) }
                    ?: reject(line, "Missing joined rule stroke")
                Segment(position, size.x, PdfLineStroke(stroke.width, stroke.color))
            }.sortedBy { it.start.x }
            val (first, second) = segments
            valid(group, first.start.x == 0.0 && first.start.x + first.width == second.start.x &&
                second.start.x + second.width == childSize.x && first.start.y == second.start.y &&
                first.stroke == second.stroke, "Inline rule segments must be contiguous and share one stroke")
            val width = x(childSize.x)
            val rule = Rule(0f, width, y(first.start.y), first.stroke)
            return Group(width, y(childSize.y), effect, null, rule)
        }
        if (bodyStroke) {
            val shape = shapes.singleOrNull() ?: reject(group, "An inline stroke group requires exactly one shape")
            if (childSize != extent || x(extent.x) + effect.left + effect.right > 1000f || y(extent.y) + effect.bottom > 8f)
                reject(transform, "An inline stroke group must retain its saved scale and fit the line box")
            val rule = bodyRule(shape, extent.x, extent.y, theme, reject)
            return Group(x(extent.x), y(extent.y), effect, null, rule)
        }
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
                    frame = readFrame(shape, properties, x(position.x), y(position.y), x(size.x), y(size.y), theme,
                        anchored = false, reject = reject)
                }
                "line" -> {
                    if (rule != null || size.y != 0.0) reject(shape, "Grouped header rules must be horizontal")
                    outline(shape, wsp, setOf("cNvPr", "cNvCnPr", "spPr", "style", "bodyPr"))
                    outline(properties, a, setOf("xfrm", "prstGeom", "ln"))
                    for (name in listOf("cNvCnPr", "bodyPr")) shape.child(wsp, name)?.let {
                        valid(it, it.attributes.isEmpty() && it.children.isEmpty(), "Unsupported grouped header line metadata")
                    }
                    shape.child(wsp, "style")?.let { style ->
                        requireNeutralWordLineStyle(style, themeDefinition, reject)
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

    fun readFrame(shape: XmlElement, properties: XmlElement, left: Float, top: Float, width: Float, height: Float,
                  theme: WordThemeColors, anchored: Boolean, reject: (XmlElement, String) -> Nothing,
                  allowShapeText: Boolean = false): Frame {
        fun valid(node: XmlElement, condition: Boolean, message: String) {
            if (!condition || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) reject(node, message)
        }

        fun outline(node: XmlElement, ns: String, allowed: Set<String>) {
            val children = node.elements()
            valid(node, children.all { it.name.namespaceURI == ns && it.name.localPart in allowed } &&
                children.map { it.name }.distinct().size == children.size, "Unsupported grouped textbox property")
        }

        fun child(node: XmlElement, ns: String, name: String) = node.child(ns, name)
            ?: reject(node, "Missing grouped textbox property: $name")

        fun blankLeaf(node: XmlElement): Boolean =
            node.attributes.isEmpty() && node.elements().isEmpty() && node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }

        outline(shape, wsp, setOf("cNvPr", "cNvSpPr", "spPr", "txbx", "bodyPr"))
        valid(shape, shape.attributes.isEmpty(), "Unsupported grouped textbox attributes")
        val paintNames = setOf("xfrm", "prstGeom", "solidFill", "noFill", "ln")
        outline(properties, a, if (anchored) paintNames + setOf("effectLst", "extLst") else paintNames)
        valid(properties, properties.attributes.isEmpty() || anchored && properties.attributes == mapOf(QName("bwMode") to "auto"),
            "Unsupported grouped textbox paint mode")
        if (anchored) {
            val preset = child(properties, a, "prstGeom")
            outline(preset, a, setOf("avLst"))
            valid(preset, preset.attributes == mapOf(QName("prst") to "rect") && preset.elements().all(::blankLeaf),
                "Unsupported grouped textbox preset")
            val savedPaint = WordFramePaint.passivePaintMetadata(properties, reject)
            for (name in listOf("effectLst", "extLst")) properties.child(a, name)?.let {
                valid(it, it in savedPaint || blankLeaf(it), "Unsupported grouped textbox effect")
            }
        }
        val flags = child(shape, wsp, "cNvSpPr")
        outline(flags, a, if (anchored) setOf("spLocks") else emptySet())
        valid(flags, allowShapeText && flags.attributes.isEmpty() ||
            flags.attributes.keys == setOf(QName("txBox")) && flags.attribute("", "txBox") in setOf("1", "true"),
            "Invalid grouped textbox metadata")
        flags.child(a, "spLocks")?.let { lock ->
            valid(lock, lock.elements().isEmpty() && lock.attributes.all { (key, value) ->
                key.namespaceURI.isEmpty() && key.localPart in setOf("noChangeArrowheads", "noChangeShapeType") &&
                    value in setOf("0", "1", "false", "true")
            }, "Unsupported grouped textbox editing lock")
        }
        shape.child(wsp, "cNvPr")?.let { identity ->
            valid(identity, identity.elements().isEmpty() && identity.attributes.keys.all {
                it.namespaceURI.isEmpty() && it.localPart in setOf("id", "name", "descr", "title")
            }, "Unsupported grouped textbox identity")
        }
        val box = child(shape, wsp, "txbx")
        val content = child(box, w, "txbxContent")
        valid(box, box.attributes.isEmpty() && box.elements() == listOf(content) &&
            content.attributes.isEmpty() && content.elements().isNotEmpty() &&
            (!anchored || content.elements().size <= 8) &&
            content.elements().all { it.name == QName(w, "p") }, "Unsupported grouped textbox content")
        val layout = child(shape, wsp, "bodyPr")
        val padding = setOf("lIns", "tIns", "rIns", "bIns")
        outline(layout, a, setOf("prstTxWarp", "noAutofit"))
        valid(layout, layout.attributes.all { (key, value) ->
            val default = knownBodyDefaults[key.localPart]
            key.namespaceURI.isEmpty() && (
                key.localPart in padding || default == value ||
                    key.localPart in booleanBodyDefaults && (if (default == "1") value == "true" else value == "false") ||
                    anchored && key.localPart == "upright" && value in setOf("1", "true")
            )
        } && layout.elements().all {
            if (it.name.localPart == "noAutofit") blankLeaf(it)
            else it.attributes == mapOf(QName("prst") to "textNoShape") && it.elements().all { list ->
                list.name == QName(a, "avLst") && blankLeaf(list)
            }
        }, "Unsupported grouped textbox layout")

        fun inset(name: String, fallback: Float): Float {
            val value = layout.attribute("", name) ?: return fallback
            return value.toLongOrNull()?.let { (it / 12700.0).toFloat() }?.takeIf { it in 0f..72f }
                ?: reject(layout, "Invalid grouped textbox padding")
        }

        val insets = PdfMargins(inset("tIns", 3.6f), inset("rIns", 7.2f), inset("bIns", 3.6f), inset("lIns", 7.2f))
        val line = properties.child(a, "ln")
        valid(properties, line == null || line.elements().singleOrNull()?.let {
            it.name == QName(a, "noFill") && blankLeaf(it)
        } == true && line.attributes.keys.all { it == QName("w") }, "Grouped textbox outlines are outside the profile")
        return Frame(left, top, width, height, insets, WordFramePaint.fill(properties, theme, reject), content,
            layout.attribute("", "vertOverflow") == "overflow")
    }

    private fun bodyRule(shape: XmlElement, width: Double, height: Double, theme: WordThemeColors,
        reject: (XmlElement, String) -> Nothing): Rule {
        fun check(node: XmlElement, valid: Boolean) {
            if (!valid || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(node, "Unsupported inline stroke property: ${node.name.localPart}")
        }

        fun one(node: XmlElement, ns: String, name: String) = node.child(ns, name)
            ?: reject(node, "Missing or duplicate inline stroke $name")
        fun only(node: XmlElement, ns: String, names: Set<String>) = check(node, node.attributes.isEmpty() &&
            node.elements().size == names.size && node.elements().map { it.name }.toSet() == names.map { QName(ns, it) }.toSet())
        val identity = shape.child(wsp, "cNvPr")
        only(shape, wsp, setOf("cNvSpPr", "spPr", "bodyPr") + if (identity == null) emptySet() else setOf("cNvPr"))
        identity?.let {
            check(it, it.elements().isEmpty() && it.attributes.keys.all { key ->
                key.namespaceURI.isEmpty() && key.localPart in setOf("id", "name", "descr", "title")
            })
        }
        only(one(shape, wsp, "cNvSpPr"), a, emptySet())
        val paint = one(shape, wsp, "spPr")
        only(paint, a, setOf("xfrm", "custGeom", "ln"))
        val local = one(paint, a, "xfrm")
        only(local, a, setOf("off", "ext"))
        val offset = one(local, a, "off")
        val size = one(local, a, "ext")
        val shapeY = offset.attribute("", "y")?.toLongOrNull()?.toDouble()?.takeIf { it in 0.0..height }
            ?: reject(offset, "Invalid inline stroke vertical offset")
        val savedHeight = size.attribute("", "cy")?.toLongOrNull()?.toDouble()
        check(offset, offset.attributes.keys == setOf(QName("x"), QName("y")) &&
            offset.attribute("", "x") == "0" && offset.elements().isEmpty())
        check(size, size.attributes.keys == setOf(QName("cx"), QName("cy")) &&
            size.attribute("", "cx")?.toLongOrNull()?.toDouble() == width &&
            savedHeight != null && savedHeight in 0.0..(height - shapeY) && size.elements().isEmpty())
        val geometry = one(paint, a, "custGeom")
        val paths = one(geometry, a, "pathLst")
        val path = one(paths, a, "path")
        val geometryNames = setOf("avLst", "gdLst", "ahLst", "cxnLst", "rect", "pathLst")
        check(geometry, geometry.attributes.isEmpty() && geometry.elements().map { it.name }.distinct().size == geometry.elements().size &&
            geometry.elements().all { it.name.namespaceURI == a && it.name.localPart in geometryNames })
        geometry.elements().filter { it !== paths }.forEach { leaf ->
            val expected = if (leaf.name.localPart == "rect") listOf("l", "t", "r", "b").associate { QName(it) to it } else emptyMap()
            check(leaf, leaf.attributes == expected && leaf.elements().isEmpty())
        }
        only(paths, a, setOf("path"))
        val pathWidth = path.attribute("", "w")?.toLongOrNull()?.takeIf { it > 0 && it.toDouble() == width }
            ?: reject(path, "Invalid inline stroke path width")
        check(path, path.attributes.keys == setOf(QName("w")) &&
            path.elements().map { it.name } == listOf(QName(a, "moveTo"), QName(a, "lnTo")))
        val (move, segment) = path.elements()
        for (command in listOf(move, segment)) only(command, a, setOf("pt"))
        val start = move.elements().single()
        val end = segment.elements().single()
        check(start, start.attributes == mapOf(QName("x") to "0", QName("y") to "0") && start.elements().isEmpty())
        val pathEnd = end.attribute("", "x")?.toLongOrNull()?.takeIf { it in 1270..pathWidth }
            ?: reject(end, "Invalid inline stroke endpoint")
        check(end, end.attributes.keys == setOf(QName("x"), QName("y")) &&
            end.attribute("", "y") == "0" && end.elements().isEmpty())

        val body = one(shape, wsp, "bodyPr")
        val defaults = knownBodyDefaults + listOf("lIns", "rIns", "tIns", "bIns").associateWith { "0" }
        check(body, body.attributes.all { (key, value) ->
            key.namespaceURI.isEmpty() && (defaults[key.localPart] == value || key.localPart == "rtlCol" && value == "false")
        } && body.elements().map { it.name } == listOf(QName(a, "prstTxWarp"), QName(a, "noAutofit")))
        val (warp, fit) = body.elements()
        check(warp, warp.attributes == mapOf(QName("prst") to "textNoShape") && warp.elements().singleOrNull()?.let {
            it.name == QName(a, "avLst") && it.attributes.isEmpty() && it.children.isEmpty()
        } == true)
        check(fit, fit.attributes.isEmpty() && fit.elements().isEmpty())
        val line = one(paint, a, "ln")
        val dash = one(line, a, "prstDash")
        val fill = one(line, a, "solidFill")
        check(line, line.attributes.keys == setOf(QName("w")) && line.elements().size == 2)
        check(dash, dash.attributes.keys == setOf(QName("val")) && dash.elements().isEmpty())
        val solid = XmlElement(line.name, line.attributes, line.namespaces).also { it.children += fill }
        val border = WordFramePaint.stroke(solid, theme, reject) ?: reject(line, "Missing inline group stroke")
        val stroke = when (dash.attribute("", "val")) {
            "solid" -> PdfLineStroke(border.width, border.color)
            "sysDash" -> PdfLineStroke(border.width, border.color, PdfLineStyle.DASHED, border.width * 3f, border.width)
            else -> reject(dash, "Unsupported inline group dash")
        }
        return Rule(0f, pathEnd / 12_700f, (shapeY / 12_700).toFloat(), stroke)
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
