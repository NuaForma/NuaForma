package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.*
import dev.nuaforma.pdf.*
import javax.xml.namespace.QName

/** Strict, passive line geometry. It never follows a drawing relationship. */
internal class NativeDocxLines(private val focus: (XmlElement) -> Unit, private val reject: (String) -> Nothing) {
    private val w = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private val a = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private val wp = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
    private val v = "urn:schemas-microsoft-com:vml"
    private val wps = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
    private val wp14 = "http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing"
    private val office = "urn:schemas-microsoft-com:office:office"
    private val vmlWord = "urn:schemas-microsoft-com:office:word"
    private val word14 = "http://schemas.microsoft.com/office/word/2010/wordml"

    fun isLine(node: XmlElement): Boolean = customLineGeometry(node) != null || node.descendants().any {
        it.name.namespaceURI == v && it.name.localPart == "line" ||
            it.name.namespaceURI == a && it.name.localPart == "prstGeom" && it.attribute("", "prst") == "line"
    }

    private fun XmlElement.onlyChild(namespace: String, local: String): XmlElement? =
        elements().singleOrNull { it.name.namespaceURI == namespace && it.name.localPart == local }

    private data class CustomLine(val geometry: XmlElement, val endFraction: Float)

    private fun customLineGeometry(drawing: XmlElement): CustomLine? {
        val anchor = drawing.onlyChild(wp, "anchor") ?: return null
        val shape = anchor.onlyChild(a, "graphic")?.onlyChild(a, "graphicData")
            ?.onlyChild(wps, "wsp") ?: return null
        val properties = shape.onlyChild(wps, "spPr") ?: return null
        val geometry = properties.onlyChild(a, "custGeom") ?: return null
        val path = geometry.onlyChild(a, "pathLst")?.onlyChild(a, "path") ?: return null
        val commands = path.elements()
        val openStroke = properties.onlyChild(a, "ln") != null && shape.onlyChild(wps, "txbx") == null &&
            shape.onlyChild(wps, "style") == null &&
            properties.elements().all { it.name.namespaceURI == a && it.name.localPart in setOf("xfrm", "custGeom", "ln") } &&
            (anchor.onlyChild(wp, "wrapTopAndBottom") != null ||
                anchor.onlyChild(wp, "positionV")?.attribute("", "relativeFrom") == "page")
        if ((properties.onlyChild(a, "noFill") == null && !openStroke) || commands.size != 2 ||
            commands[0].name.namespaceURI != a || commands[0].name.localPart != "moveTo" ||
            commands[1].name.namespaceURI != a || commands[1].name.localPart != "lnTo") return null
        val from = commands[0].onlyChild(a, "pt") ?: return null
        val to = commands[1].onlyChild(a, "pt") ?: return null
        val width = path.attribute("", "w")?.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val end = to.attribute("", "x")?.toIntOrNull()?.takeIf { it in 1..width } ?: return null
        if (from.attribute("", "x") != "0" || from.attribute("", "y") != "0" || to.attribute("", "y") != "0") return null
        return CustomLine(geometry, (end.toDouble() / width).toFloat())
    }

    private fun validateCustomLine(geometry: XmlElement) {
        attrs(geometry, emptySet())
        val allowed = setOf("avLst", "gdLst", "ahLst", "cxnLst", "rect", "pathLst")
        val children = geometry.elements()
        requireThat(children.map { it.name.localPart }.distinct().size == children.size &&
            children.all { it.name.namespaceURI == a && it.name.localPart in allowed }, "Unsupported custom line geometry")
        for (child in children) {
            when (child.name.localPart) {
                "avLst", "ahLst" -> {
                    attrs(child, emptySet())
                    requireThat(child.elements().isEmpty(), "Custom line adjustments are not qualified")
                }
                "gdLst" -> validateLineConnectionGuides(child)
                "cxnLst" -> validateLineConnections(child)
                "rect" -> {
                    attrs(child, setOf("l", "t", "r", "b"))
                    requireThat(child.elements().isEmpty(), "Unsupported custom line text bounds")
                }
                "pathLst" -> {
                    attrs(child, emptySet())
                    val path = child.elements().single()
                    attrs(path, setOf("w"))
                    for (command in path.elements()) {
                        attrs(command, emptySet())
                        val point = command.onlyChild(a, "pt") ?: reject("Missing custom line point")
                        attrs(point, setOf("x", "y"))
                        requireThat(command.elements().size == 1 && point.elements().isEmpty(), "Unsupported custom line point")
                    }
                }
            }
        }
    }

    // Saved connector sites do not supply coordinates to the path.
    private fun validateLineConnectionGuides(list: XmlElement) {
        attrs(list, emptySet())
        val guides = list.elements()
        requireThat(guides.size <= 16, "Custom line connection guide budget exceeded")
        for (guide in guides) {
            attrs(guide, setOf("name", "fmla"))
            requireThat(guide.name.namespaceURI == a && guide.name.localPart == "gd" && guide.elements().isEmpty(),
                "Unsupported custom line connection guide")
        }
    }

    private fun validateLineConnections(list: XmlElement) {
        attrs(list, emptySet())
        val connections = list.elements()
        requireThat(connections.size <= 8, "Custom line connection budget exceeded")
        for (site in connections) {
            val position = site.onlyChild(a, "pos")
            attrs(site, setOf("ang"))
            requireThat(site.name.namespaceURI == a && site.name.localPart == "cxn" &&
                site.elements().size == 1 && position != null, "Unsupported custom line connection site")
            attrs(requireNotNull(position), setOf("x", "y"))
            requireThat(position.elements().isEmpty(), "Unsupported custom line connection position")
        }
    }

    fun borders(node: XmlElement, initial: PdfParagraphBorders?, theme: WordThemeColors): PdfParagraphBorders {
        focus(node); attrs(node, emptySet(), w)
        requireThat(node.elements().all { it.name.namespaceURI == w && it.name.localPart in setOf("top", "right", "bottom", "left", "between") }, "Unsupported paragraph border edge")
        requireThat(node.elements().map { it.name.localPart }.distinct().size == node.elements().size, "Duplicate paragraph border edge")
        fun edge(name: String, inherited: PdfParagraphEdge?): PdfParagraphEdge? {
            val e = node.elements().singleOrNull { it.name.localPart == name } ?: return inherited
            focus(e); attrs(e, setOf("val", "sz", "space", "color", "themeColor", "themeTint", "themeShade"), w)
            requireThat(e.elements().isEmpty(), "Unsupported paragraph border content")
            val role = e.attribute(w, "themeColor")
            val tint = e.attribute(w, "themeTint")
            val shade = e.attribute(w, "themeShade")
            requireThat(role == null || WordThemeColors.supportsBorderRole(role), "Unsupported paragraph border theme color")
            requireThat(tint == null && shade == null ||
                role != null && role != "none" && (tint == null || shade == null) &&
                requireNotNull(tint ?: shade).matches(Regex("[0-9A-Fa-f]{2}")), "Invalid paragraph border theme transform")
            if (e.attribute(w, "val") in setOf("nil", "none")) return null
            val style = style(e.attribute(w, "val"))
            requireThat(name != "between" || style !in setOf(PdfLineStyle.THIN_THICK_SMALL_GAP, PdfLineStyle.THICK_THIN_SMALL_GAP),
                "Compound borders between paragraphs are not qualified")
            val width = numeric(e.attribute(w, "sz"), 8f) / 8
            val explicit = color(e.attribute(w, "color") ?: "auto")
            val ink = role?.let { theme.borderColor(e, it) } ?: explicit
            return PdfParagraphEdge(PdfLineStroke(width, ink, style), numeric(e.attribute(w, "space"), 0f))
        }
        return PdfParagraphBorders(edge("top", initial?.top), edge("right", initial?.right), edge("bottom", initial?.bottom), edge("left", initial?.left), edge("between", initial?.between))
    }

    fun drawing(node: XmlElement, page: PdfPage, topLevelBody: Boolean = false, header: Boolean = false,
        theme: XmlElement? = null, colors: WordThemeColors? = null): List<PdfLineDrawing> {
        focus(node)
        return if (node.name.localPart == "pict") vml(node, page, topLevelBody)
            else listOf(drawingMl(node, page, topLevelBody, header, theme, colors))
    }

    private fun vml(node: XmlElement, page: PdfPage, topLevelBody: Boolean): List<PdfLineDrawing> {
        requireThat(node.elements().size == 1, "A line container requires one line")
        val line = node.elements().single(); focus(line)
        if (line.name.namespaceURI == v && line.name.localPart == "group") {
            if (topLevelBody && line.onlyChild(vmlWord, "wrap")?.attribute("", "type") == "topAndBottom")
                return listOf(vmlWrappedRule(line, page))
            return vmlGroup(line, page)
        }
        requireThat(line.name.namespaceURI == v && line.name.localPart == "line", "Unsupported VML line geometry")
        attrs(line, setOf("id", "style", "from", "to", "strokecolor", "strokeweight"))
        val css = vmlStyle(line)
        requireThat(css.keys.all { it in vmlPlacement }, "Unsupported line positioning or wrapping")
        requireThat(css["position"] == "absolute", "Only anchored lines are qualified")
        val horizontal = css["mso-position-horizontal-relative"] ?: "margin"
        val vertical = css["mso-position-vertical-relative"] ?: "text"
        requireThat(horizontal in setOf("page", "margin", "text") && vertical in setOf("page", "margin", "text"), "Unsupported line anchor")
        val fixedX = horizontal != "text"
        val fixedY = vertical != "text"
        val x = (if (horizontal == "margin") page.margins.left else 0f) + length(css["margin-left"] ?: "0pt")
        val y = (if (vertical == "margin") page.margins.top else 0f) + length(css["margin-top"] ?: "0pt")
        fun point(name: String): Pair<Float, Float> {
            val parts = (line.attribute("", name) ?: reject("Missing line endpoint")).split(',')
            requireThat(parts.size == 2, "Invalid line endpoint")
            return length(parts[0]) + x to length(parts[1]) + y
        }
        val from = point("from"); val to = point("to")
        val z = css["z-index"]?.toLongOrNull() ?: 0L
        return listOf(PdfLineDrawing(from.first, from.second, to.first, to.second, vmlStroke(line), fixedX, fixedY, z < 0))
    }

    private fun vmlWrappedRule(group: XmlElement, page: PdfPage): PdfLineDrawing {
        groupedLineAttributes(group, setOf("id", "style", "coordsize", "coordorigin"), groupRoot = true)
        val css = vmlStyle(group)
        val vertical = css["mso-position-vertical-relative"]
        requireThat(css.keys.all { it in vmlPlacement || it in setOf("width", "height", "mso-wrap-distance-left", "mso-wrap-distance-right") } &&
            css["position"] == "absolute" && css["mso-position-horizontal-relative"] == "page" &&
            vertical in setOf(null, "text", "page") && listOf("mso-wrap-distance-left", "mso-wrap-distance-right").all {
                css[it] in setOf(null, "0", "0pt")
            } && (css["z-index"] == null || css["z-index"]?.toIntOrNull()?.let { it > 0 } == true),
            "Unsupported wrapped VML rule placement")
        val left = length(css["margin-left"] ?: "0pt")
        val top = length(css["margin-top"] ?: "0pt")
        val width = length(css["width"] ?: reject("Missing wrapped VML rule width"))
        val height = length(css["height"] ?: reject("Missing wrapped VML rule height"))
        val fixed = vertical == "page"
        requireThat(width > 0 && height > 0 && left >= 0 && top >= 0 && left + width <= page.width &&
            top + height <= if (fixed) page.margins.top else page.height, "Wrapped VML rule exceeds its qualified region")
        val geometry = lineGroupGeometry(group, left, top, width, height)
        val members = group.elements()
        requireThat(members.size == 3 && members.take(2).all { it.name.namespaceURI == v && it.name.localPart == "line" } &&
            group.children.filterIsInstance<XmlText>().none { it.text.isNotBlank() }, "A wrapped VML rule requires two line segments")
        val wrap = members.last()
        requireThat(wrap === group.onlyChild(vmlWord, "wrap"), "Unsupported wrapped VML rule metadata")
        attrs(wrap, setOf("type", "anchorx"))
        requireThat(wrap.attribute("", "anchorx") == "page" && wrap.children.all { it is XmlText && it.text.isBlank() },
            "Unsupported wrapped VML rule anchor")
        val segments = members.take(2).map { line ->
            groupedLineAttributes(line, setOf("id", "style", "from", "to", "strokecolor", "strokeweight"), connector = true)
            val segmentStyle = vmlStyle(line)
            requireThat(segmentStyle.keys.all { it in setOf("position", "visibility", "mso-wrap-style") } &&
                segmentStyle["position"] == "absolute" && segmentStyle["visibility"] in setOf(null, "visible") &&
                segmentStyle["mso-wrap-style"] in setOf(null, "square") &&
                line.children.all { it is XmlText && it.text.isBlank() }, "Unsupported wrapped VML segment properties")
            val (x0, y0) = groupPoint(line.attribute("", "from"))
            val (x1, y1) = groupPoint(line.attribute("", "to"))
            val stroke = vmlStroke(line)
            requireThat(x0 < x1 && y0 == y1 && geometry.contains(x0, y0) && geometry.contains(x1, y1) &&
                geometry.y(y0) - stroke.width / 2 >= top - .001f && geometry.y(y0) + stroke.width / 2 <= top + height + .001f,
                "Wrapped VML segments must be horizontal and fit their group")
            PdfLineDrawing(geometry.x(x0), geometry.y(y0), geometry.x(x1), geometry.y(y1), stroke, pageX = true,
                pageY = fixed, behindText = false)
        }
        val (first, last) = segments
        focus(group)
        requireThat(first.toX == last.fromX && first.toY == last.fromY && first.stroke == last.stroke,
            "Wrapped VML segments must join with matching strokes")
        return first.copy(toX = last.toX, paragraphWrap = if (fixed) null else PdfLineWrap(top, top + height))
    }

    private fun groupedLineAttributes(node: XmlElement, allowed: Set<String>, groupRoot: Boolean = false, connector: Boolean = false) {
        focus(node)
        requireThat(node.attributes.all { (key, value) -> when {
            key.namespaceURI.isEmpty() -> key.localPart in allowed
            key.namespaceURI == word14 && key.localPart == "anchorId" -> groupRoot && value.matches(Regex("[0-9A-Fa-f]{8}"))
            key.namespaceURI == office && key.localPart == "spid" -> value.matches(Regex("_x0000_s[0-9]{1,9}"))
            key.namespaceURI == office && key.localPart == "connectortype" -> connector && value == "straight"
            key.namespaceURI == office && key.localPart == "gfxdata" -> value.length in 24..262_144 &&
                value.startsWith("UEsDB") && value.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "+/=" || it.isWhitespace() }
            else -> false
        } }, "Unsupported VML line group attributes")
    }

    private fun vmlGroup(group: XmlElement, page: PdfPage): List<PdfLineDrawing> {
        val members = requireLineMembers(group)
        groupedLineAttributes(group, setOf("id", "style", "coordsize", "coordorigin"), groupRoot = true)
        val css = vmlStyle(group)
        val horizontal = css["mso-position-horizontal-relative"]
        val vertical = css["mso-position-vertical-relative"]
        requireThat(css.keys.all { it in vmlPlacement || it in setOf("width", "height") } && css["position"] == "absolute" &&
            horizontal in setOf("page", "margin") && vertical in setOf("page", "margin"),
            "Grouped VML drawing with lines requires group geometry")
        val left = length(css["margin-left"] ?: "0pt") + if (horizontal == "margin") page.margins.left else 0f
        val top = length(css["margin-top"] ?: "0pt") + if (vertical == "margin") page.margins.top else 0f
        val width = length(css["width"] ?: reject("Missing VML group width"))
        val height = length(css["height"] ?: reject("Missing VML group height"))
        requireThat(width > 0 && height > 0 && left >= 0 && top >= 0 && left + width <= page.width && top + height <= page.height,
            "VML line group exceeds the physical page")
        val z = css["z-index"]?.let { it.toLongOrNull() ?: reject("Invalid VML line group stacking order") } ?: 0
        val result = mutableListOf<PdfLineDrawing>()
        appendGroupLines(members, lineGroupGeometry(group, left, top, width, height), z < 0, 1, result)
        return result
    }

    private data class LineGroupGeometry(val left: Float, val top: Float, val width: Float, val height: Float,
                                         val originX: Int, val originY: Int, val unitsWide: Int, val unitsHigh: Int) {
        fun contains(x: Int, y: Int): Boolean = x in originX..originX + unitsWide && y in originY..originY + unitsHigh
        fun x(point: Int): Float = left + (point - originX) * width / unitsWide
        fun y(point: Int): Float = top + (point - originY) * height / unitsHigh
    }

    private fun lineGroupGeometry(group: XmlElement, left: Float, top: Float, width: Float, height: Float): LineGroupGeometry {
        val (unitsWide, unitsHigh) = groupPoint(group.attribute("", "coordsize"))
        requireThat(unitsWide > 0 && unitsHigh > 0, "Invalid VML line group coordinate size")
        val (originX, originY) = groupPoint(group.attribute("", "coordorigin") ?: "0,0")
        return LineGroupGeometry(left, top, width, height, originX, originY, unitsWide, unitsHigh)
    }

    private fun appendGroupLines(members: List<XmlElement>, geometry: LineGroupGeometry, behindText: Boolean, depth: Int,
                                 output: MutableList<PdfLineDrawing>) {
        for (child in members) {
            focus(child)
            if (child.name.localPart == "group") {
                requireThat(depth < 4, "VML line group nesting exceeds its limit")
                val nestedMembers = requireLineMembers(child)
                groupedLineAttributes(child, setOf("id", "style", "coordsize", "coordorigin"))
                val css = vmlStyle(child)
                requireThat(css.keys == setOf("position", "left", "top", "width", "height") && css["position"] == "absolute",
                    "Unsupported nested VML line group transform")
                val (left, top) = groupPoint("${css["left"]},${css["top"]}")
                val (width, height) = groupPoint("${css["width"]},${css["height"]}")
                requireThat(width > 0 && height > 0 && geometry.contains(left, top) &&
                    geometry.contains(left + width, top + height), "Nested VML line group leaves its parent coordinates")
                val nested = lineGroupGeometry(child, geometry.x(left), geometry.y(top),
                    width * geometry.width / geometry.unitsWide, height * geometry.height / geometry.unitsHigh)
                appendGroupLines(nestedMembers, nested, behindText, depth + 1, output)
            } else {
                requireThat(output.size < 32, "Paragraph line budget exceeded")
                groupedLineAttributes(child, setOf("id", "style", "from", "to", "strokecolor", "strokeweight"), connector = true)
                requireThat(vmlStyle(child) == mapOf("position" to "absolute"), "Unsupported grouped VML line transform")
                val (x0, y0) = groupPoint(child.attribute("", "from"))
                val (x1, y1) = groupPoint(child.attribute("", "to"))
                requireThat(geometry.contains(x0, y0) && geometry.contains(x1, y1), "VML line leaves its coordinate group")
                output += PdfLineDrawing(geometry.x(x0), geometry.y(y0), geometry.x(x1), geometry.y(y1), vmlStroke(child),
                    pageX = true, pageY = true, behindText = behindText)
            }
        }
    }

    private fun requireLineMembers(group: XmlElement): List<XmlElement> {
        val members = group.elements()
        requireThat(members.isNotEmpty() && group.children.filterIsInstance<XmlText>().none { it.text.isNotBlank() },
            "Empty or invalid VML line group")
        requireThat(members.size <= 32, "Paragraph line budget exceeded")
        for (child in members) {
            focus(child)
            requireThat(child.name.namespaceURI == v && child.name.localPart in setOf("line", "group"),
                "Mixed VML drawing groups with line and non-line objects are not qualified")
        }
        focus(group)
        return members
    }

    private fun groupPoint(value: String?): Pair<Int, Int> {
        val coordinates = value?.split(',')?.map { it.trim().toIntOrNull()?.takeIf { n -> n in -1_000_000..1_000_000 } }
        if (coordinates?.size != 2 || coordinates.any { it == null }) reject("Invalid VML line group coordinate")
        return requireNotNull(coordinates[0]) to requireNotNull(coordinates[1])
    }

    private val vmlPlacement = setOf("position", "z-index", "margin-left", "margin-top", "mso-position-horizontal-relative", "mso-position-vertical-relative")

    private fun vmlStyle(node: XmlElement): Map<String, String> {
        val entries = (node.attribute("", "style") ?: "").split(';').filter { it.isNotBlank() }.map {
            val pair = it.split(':', limit = 2); requireThat(pair.size == 2, "Invalid line style"); pair[0].trim() to pair[1].trim()
        }
        val css = entries.toMap()
        requireThat(css.size == entries.size, "Duplicate line style")
        return css
    }

    private fun vmlStroke(line: XmlElement): PdfLineStroke {
        val effects = line.elements()
        requireThat(effects.all { it.name.namespaceURI == v && it.name.localPart in setOf("stroke", "shadow") } &&
            effects.map { it.name }.distinct().size == effects.size, "Unsupported line effect")
        effects.singleOrNull { it.name.localPart == "shadow" }?.let { shadow ->
            focus(shadow)
            attrs(shadow, setOf("on", "color"))
            requireThat(shadow.elements().isEmpty() && shadow.children.filterIsInstance<XmlText>().all { it.text.isBlank() } &&
                shadow.attribute("", "on") in setOf(null, "f", "false", "0"), "Unsupported active VML line shadow")
            shadow.attribute("", "color")?.let(::color)
        }
        val stroke = effects.singleOrNull { it.name.localPart == "stroke" }
        stroke?.let { focus(it); attrs(it, setOf("dashstyle")); requireThat(it.elements().isEmpty(), "Unsupported line stroke") }
        val dash = when (stroke?.attribute("", "dashstyle")) {
            null, "solid" -> PdfLineStyle.SOLID; "dash", "shortDash" -> PdfLineStyle.DASHED; "shortDot" -> PdfLineStyle.DOTTED
            else -> reject("Unsupported VML line dash")
        }
        val weight = length(line.attribute("", "strokeweight") ?: ".75pt")
        val pattern = stroke?.attribute("", "dashstyle")
        val on = when (pattern) { "dash" -> 4 * weight; "shortDash" -> 3 * weight; "shortDot" -> weight; else -> null }
        val off = when (pattern) { "dash" -> 3 * weight; "shortDash", "shortDot" -> weight; else -> null }
        return PdfLineStroke(weight, color(line.attribute("", "strokecolor") ?: "black"), dash, on, off)
    }

    private fun drawingMl(node: XmlElement, page: PdfPage, topLevelBody: Boolean, header: Boolean,
        theme: XmlElement?, colors: WordThemeColors?): PdfLineDrawing {
        requireThat(node.elements().size == 1, "Invalid line drawing container")
        val anchor = node.elements().single(); focus(anchor)
        requireThat(anchor.name.namespaceURI == wp && anchor.name.localPart == "anchor", "Only anchored drawing lines are qualified")
        WordDrawingOrder.validate(anchor) { origin, message -> focus(origin); reject(message) }
        requireThat(anchor.attribute("", "simplePos") in setOf(null, "0", "false"), "Simple-position lines are not qualified")
        requireThat(anchor.attribute("", "behindDoc") in setOf(null, "0", "1", "false", "true"), "Invalid line layer")
        requireThat(topLevelBody || anchor.attribute("", "layoutInCell") in setOf(null, "1", "true"),
            "Lines escaping their owning cell are not qualified")
        val properties = anchor.descendants().singleOrNull { it.name.namespaceURI == wps && it.name.localPart == "spPr" }
        // A line with explicit noFill can carry a second, inactive copy of noFill in saved paint metadata.
        val savedPaint = properties?.let { props ->
            WordFramePaint.passivePaintMetadata(props, allowSavedNoFill = true) { origin, message ->
                focus(origin)
                reject(message)
            }
        }.orEmpty()
        val custom = customLineGeometry(node)
        custom?.geometry?.let(::validateCustomLine)
        val passiveWarp = custom?.let {
            val body = anchor.onlyChild(a, "graphic")?.onlyChild(a, "graphicData")?.onlyChild(wps, "wsp")?.onlyChild(wps, "bodyPr")
            body?.onlyChild(a, "prstTxWarp")?.also { warp ->
                attrs(warp, setOf("prst"))
                val adjustment = warp.onlyChild(a, "avLst")
                requireThat(warp.attribute("", "prst") == "textNoShape" && warp.elements().size == 1 && adjustment != null,
                    "Custom lines cannot apply a text warp")
                attrs(requireNotNull(adjustment), emptySet())
                requireThat(adjustment.elements().isEmpty(), "Custom lines cannot apply text-warp adjustments")
            }
        }
        val shape = anchor.onlyChild(a, "graphic")?.onlyChild(a, "graphicData")?.onlyChild(wps, "wsp")
        val connector = shape?.onlyChild(wps, "cNvCnPr")
        val connectorStyle = shape?.onlyChild(wps, "style").takeIf { connector != null }
        val connectorStroke = if (header && connector != null) {
            requireNotNull(shape)
            focus(connector)
            requireThat(blankLeaf(connector) && custom == null && savedPaint.isEmpty() &&
                shape.attributes.isEmpty() && shape.elements().all {
                    it === connector || it.name == QName(wps, "spPr") || it.name == QName(wps, "style") || it.name == QName(wps, "bodyPr")
                } && shape.elements().map { it.name }.toSet().size == shape.elements().size &&
                shape.onlyChild(wps, "bodyPr")?.let(::blankLeaf) != false, "Unsupported unconnected header line metadata")
            val localStroke = properties?.onlyChild(a, "ln") ?: reject("Missing unconnected header line stroke")
            readConnectorStroke(localStroke, connectorStyle, theme, requireNotNull(colors))
        } else null
        val bodyConnectorMetadata = if (topLevelBody && !header && connector != null && connectorStyle == null && custom == null) {
            val owner = requireNotNull(shape)
            val lock = connector.onlyChild(a, "cxnSpLocks")
            focus(connector)
            requireThat((blankLeaf(connector) || lock != null && connector.attributes.isEmpty() &&
                connector.elements() == listOf(lock) &&
                connector.children.filterIsInstance<XmlText>().none { it.text.isNotBlank() } &&
                lock.attributes.keys == setOf(QName("noChangeShapeType")) &&
                lock.attribute("", "noChangeShapeType") in setOf("0", "1", "false", "true") &&
                lock.elements().isEmpty() && lock.children.filterIsInstance<XmlText>().none { it.text.isNotBlank() }) &&
                owner.attributes.isEmpty() && owner.elements().all {
                    it === connector || it.name == QName(wps, "spPr") || it.name == QName(wps, "bodyPr")
                } && owner.elements().map { it.name }.toSet().size == owner.elements().size &&
                owner.onlyChild(wps, "bodyPr")?.let(::blankLeaf) != false, "Unsupported unconnected body line metadata")
            val join = properties?.onlyChild(a, "ln")?.onlyChild(a, "round")
            join?.let { focus(it); requireThat(blankLeaf(it), "Unsupported round join on a body connector") }
            listOfNotNull(connector, join)
        } else emptyList()
        val ignoredConnectorMetadata = if (connectorStroke == null) bodyConnectorMetadata else
            listOfNotNull(connector, connectorStyle, properties?.onlyChild(a, "ln"))
        val passive = (savedPaint + listOfNotNull(custom?.geometry, passiveWarp) + ignoredConnectorMetadata)
            .flatMap { it.descendants().toList() }.toSet()
        val allowed = mapOf(wp to setOf("anchor", "simplePos", "positionH", "positionV", "posOffset", "extent", "effectExtent", "wrapNone", "wrapTopAndBottom", "docPr", "cNvGraphicFramePr"),
            a to setOf("graphic", "graphicData", "graphicFrameLocks", "xfrm", "off", "ext", "prstGeom", "avLst", "ln", "solidFill", "srgbClr", "prstDash", "headEnd", "tailEnd", "noFill"),
            wps to setOf("wsp", "cNvSpPr", "cNvPr", "spPr", "bodyPr"),
            wp14 to setOf("sizeRelH", "sizeRelV", "pctWidth", "pctHeight"))
        val customMetadata = setOf("spLocks", "round", "noAutofit")
        anchor.descendants().firstOrNull {
            it !in passive && it.name.localPart !in allowed[it.name.namespaceURI].orEmpty() &&
                !(custom != null && it.name.namespaceURI == a && it.name.localPart in customMetadata)
        }?.let { unsupported ->
            focus(unsupported)
            reject("Unsupported line effect, theme or geometry: ${unsupported.name.localPart.take(64)}")
        }
        val all = anchor.descendants().filter { it !in passive }.toList()
        fun one(ns: String, name: String): XmlElement = all.singleOrNull { it.name.namespaceURI == ns && it.name.localPart == name } ?: reject("Missing or duplicate line $name")
        val wrapping = anchor.elements().filter { it.name.namespaceURI == wp && it.name.localPart in setOf("wrapNone", "wrapTopAndBottom") }
        requireThat(wrapping.size == 1, "Unsupported wrapping for a drawn line")
        val wrap = wrapping.single()
        attrs(wrap, emptySet())
        requireThat(wrap.elements().isEmpty(), "Unsupported line wrap geometry")
        val wrapsBody = wrap.name.localPart == "wrapTopAndBottom"
        requireThat(!wrapsBody || topLevelBody && custom != null, "Top and bottom line wrapping requires a horizontal custom body line")
        one(a, "graphicData").let { requireThat(it.attribute("", "uri") == wps, "Unsupported line graphic payload") }
        if (custom == null) {
            one(a, "prstGeom").let { requireThat(it.attribute("", "prst") == "line" && it.elements().all { child -> child.name.localPart == "avLst" && child.elements().isEmpty() }, "Unsupported line preset") }
        } else {
            requireThat(all.none { it.name.namespaceURI == a && it.name.localPart == "prstGeom" }, "Conflicting line geometry")
            val customShape = one(wps, "wsp")
            val metadataParents = mapOf("spLocks" to customShape.onlyChild(wps, "cNvSpPr"),
                "round" to one(a, "ln"), "noAutofit" to customShape.onlyChild(wps, "bodyPr"))
            all.filter { it.name.localPart in customMetadata }.forEach {
                attrs(it, emptySet())
                requireThat(it.elements().isEmpty() && metadataParents[it.name.localPart]?.elements()?.contains(it) == true,
                    "Unsupported custom line metadata")
            }
        }
        all.filter { it.name.localPart in setOf("headEnd", "tailEnd") }.forEach { end ->
            focus(end); attrs(end, setOf("type", "w", "len")); requireThat(end.attribute("", "type") in setOf(null, "none"), "Line arrows are not qualified")
        }
        val effects = all.filter { it.name.localPart == "effectExtent" }
        requireThat(effects.size <= 1, "Duplicate line effect extent")
        val effectPadding = effects.singleOrNull()?.let { extent ->
            WordInlineImagePadding.read(extent) { origin, message -> focus(origin); reject(message) }
        }
        val transform = one(a, "xfrm"); focus(transform); attrs(transform, setOf("rot", "flipH", "flipV"))
        for (flip in listOf("flipH", "flipV")) requireThat(transform.attribute("", flip) in setOf(null, "0", "1", "false", "true"), "Invalid line reflection")
        requireThat(transform.elements().all { it.name.localPart in setOf("off", "ext") }, "Unsupported line transform")
        val origin = one(a, "off")
        requireThat(origin.attribute("", "x") == "0" && origin.attribute("", "y") == "0", "Shifted local line transforms are not qualified")
        val extent = one(wp, "extent")
        val width = numeric(extent.attribute("", "cx")) / 12700; val height = numeric(extent.attribute("", "cy")) / 12700
        val localExtent = one(a, "ext")
        val localWidth = numeric(localExtent.attribute("", "cx")) / 12700
        val localHeight = numeric(localExtent.attribute("", "cy")) / 12700
        // Word uses the outer saved extent for the endpoints of an unconnected header rule.
        val nearSavedExtent = connectorStroke != null && kotlin.math.abs(localWidth - width) <= .5f &&
            kotlin.math.abs(localHeight - height) <= .5f && maxOf(localHeight, height) <= 1f
        requireThat(nearSavedExtent || (localWidth == width && localHeight == height), "Scaled line geometry is not qualified")
        fun position(name: String, horizontal: Boolean): Pair<Float, Boolean> {
            val pos = one(wp, name); focus(pos); attrs(pos, setOf("relativeFrom"))
            val relative = pos.attribute("", "relativeFrom")
            requireThat(relative in if (horizontal) setOf("page", "margin", "column") else setOf("page", "margin", "paragraph"), "Unsupported line anchor")
            requireThat(pos.elements().size == 1 && pos.elements().single().name.localPart == "posOffset", "Aligned lines are not qualified")
            val value = pos.elements().single().children.filterIsInstance<XmlText>().joinToString("") { it.text }.toLongOrNull() ?: reject("Invalid line offset")
            val margin = if (relative == "margin") if (horizontal) page.margins.left else page.margins.top else 0f
            return value / 12700f + margin to (relative in setOf("page", "margin"))
        }
        val x = position("positionH", true); val y = position("positionV", false)
        val stroke = connectorStroke ?: lineStroke(one(a, "ln"), one(a, "srgbClr"),
            all.singleOrNull { it.name.localPart == "prstDash" }?.attribute("", "val") ?: "solid")
        val rotation = transform.attribute("", "rot")?.let { it.toIntOrNull() ?: reject("Invalid line rotation") } ?: 0
        if (bodyConnectorMetadata.isNotEmpty()) {
            focus(requireNotNull(connector))
            requireThat(!wrapsBody && !x.second && !y.second && rotation == 0 && height == 0f && localHeight == 0f && width > 0f,
                "Unconnected body rules require horizontal paragraph-relative geometry")
        }
        if (connectorStroke != null) {
            focus(requireNotNull(connector))
            requireThat(!wrapsBody && y.second && rotation == 0 && height <= 1f && width > 0f,
                "Unconnected header rules require a nearly horizontal, page-relative position")
        }
        val angle = Math.toRadians(rotation / 60000.0)
        val dx = width / 2 * if (transform.attribute("", "flipH") in setOf("1", "true")) -1 else 1
        val dy = if (custom != null) 0f else height / 2 * if (transform.attribute("", "flipV") in setOf("1", "true")) -1 else 1
        val rx = (dx * kotlin.math.cos(angle) - dy * kotlin.math.sin(angle)).toFloat()
        val ry = (dx * kotlin.math.sin(angle) + dy * kotlin.math.cos(angle)).toFloat()
        val customY = if (custom != null) -height / 2 else 0f
        val localY = customY * if (transform.attribute("", "flipV") in setOf("1", "true")) -1 else 1
        val centerX = x.first + width / 2 - (localY * kotlin.math.sin(angle)).toFloat()
        // Keep a wrapped horizontal path on its exact saved coordinate, including a zero-clearance edge.
        val centerY = if (wrapsBody) y.first else y.first + height / 2 + (localY * kotlin.math.cos(angle)).toFloat()
        val end = custom?.let { 2 * it.endFraction - 1 } ?: 1f
        val wrappingInterval = if (!wrapsBody) null else {
            focus(wrap)
            requireThat(rotation == 0 && transform.attribute("", "flipV") !in setOf("1", "true") && !y.second,
                "Wrapped lines require a horizontal paragraph-relative drawing")
            fun distance(name: String): Float = numeric(anchor.attribute("", name), 0f) / 12700
            val start = y.first - (effectPadding?.top ?: 0f) - distance("distT")
            val bottom = y.first + height + (effectPadding?.bottom ?: 0f) + distance("distB")
            requireThat(start in 0f..14_400f && bottom in 0f..14_400f && bottom > start,
                "Wrapped line must have a bounded interval below its paragraph origin")
            PdfLineWrap(start, bottom)
        }
        return PdfLineDrawing(centerX - rx, centerY - ry, centerX + end * rx, centerY + end * ry,
            stroke, x.second, y.second, anchor.attribute("", "behindDoc") in setOf("1", "true"), wrappingInterval,
            drawingOrder = null, clipAtPageEdge = connectorStroke != null)
    }

    private fun blankLeaf(node: XmlElement): Boolean =
        node.attributes.isEmpty() && node.elements().isEmpty() && node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }

    private fun readConnectorStroke(local: XmlElement, style: XmlElement?, theme: XmlElement?, colors: WordThemeColors): PdfLineStroke {
        fun onlyAttributes(node: XmlElement, names: Set<String>) = node.attributes.keys.all {
            it.namespaceURI.isEmpty() && it.localPart in names
        }
        fun noText(node: XmlElement) = node.children.filterIsInstance<XmlText>().none { it.text.isNotBlank() }
        fun leafValue(node: XmlElement, property: String): String? =
            node.attribute("", property).takeIf { node.elements().isEmpty() && noText(node) && onlyAttributes(node, setOf(property)) }
        val paint = if (style == null) local else {
            focus(style)
            val refs = style.elements()
            val supported = setOf("lnRef", "fillRef", "effectRef", "fontRef")
            requireThat(blankLeaf(local) && style.attributes.isEmpty() && noText(style) &&
                refs.all { it.name.namespaceURI == a && it.name.localPart in supported } &&
                refs.map { it.name }.toSet().size == refs.size, "Unsupported inherited header line formatting")
            fun reference(name: String, allowed: Set<String>): XmlElement {
                val reference = style.onlyChild(a, name) ?: reject("Missing header line style reference")
                focus(reference)
                requireThat(onlyAttributes(reference, setOf("idx")) && noText(reference) &&
                    reference.attribute("", "idx") in allowed && reference.elements().size <= 1 &&
                    reference.elements().all { it.name == QName(a, "schemeClr") &&
                        leafValue(it, "val")?.let(WordThemeColors::drawingSlot) != null }, "Unsupported header line style reference")
                return reference
            }
            val line = reference("lnRef", setOf("1", "2", "3"))
            reference("fillRef", setOf("0"))
            val effect = reference("effectRef", setOf("0", "1"))
            reference("fontRef", setOf("minor"))
            val format = theme?.onlyChild(a, "themeElements")?.onlyChild(a, "fmtScheme")
            if (effect.attribute("", "idx") == "1") {
                val savedEffect = format?.onlyChild(a, "effectStyleLst")?.elements()?.firstOrNull()
                requireThat(savedEffect != null && savedEffect.name == QName(a, "effectStyle") && savedEffect.attributes.isEmpty() &&
                    noText(savedEffect) && savedEffect.elements().singleOrNull()?.let { it.name == QName(a, "effectLst") &&
                        blankLeaf(it) } == true, "Unsupported themed effects on a header line")
            }
            val index = requireNotNull(line.attribute("", "idx")).toInt() - 1
            format?.onlyChild(a, "lnStyleLst")?.elements()?.getOrNull(index)?.takeIf { it.name == QName(a, "ln") }
                ?: reject("Missing inherited header line stroke")
        }
        focus(paint)
        val properties = paint.elements()
        requireThat(onlyAttributes(paint, setOf("w", "cap", "cmpd", "algn")) && noText(paint) &&
            paint.attribute("", "cap") in setOf(null, "flat") && paint.attribute("", "cmpd") in setOf(null, "sng") &&
            paint.attribute("", "algn") in setOf(null, "ctr") &&
            properties.map { it.name }.toSet().size == properties.size && properties.all {
                it.name.namespaceURI == a && when (it.name.localPart) {
                    "solidFill" -> it.attributes.isEmpty() && noText(it) && it.elements().size == 1
                    "prstDash" -> leafValue(it, "val") == "solid"
                    "miter" -> leafValue(it, "lim")?.toIntOrNull()?.let { limit -> limit in 0..800_000 } == true
                    else -> false
                }
            }, "Unsupported inherited stroke geometry on a header line")
        val fill = paint.onlyChild(a, "solidFill")?.elements()?.singleOrNull()
            ?: reject("Missing solid header line color")
        focus(fill)
        val value = leafValue(fill, "val") ?: reject("Unsupported header line color")
        val ink = when (fill.name) {
            QName(a, "srgbClr") -> color(value)
            QName(a, "schemeClr") -> {
                val slotName = if (value == "phClr") style?.onlyChild(a, "lnRef")?.onlyChild(a, "schemeClr")?.let {
                    leafValue(it, "val")
                } else value
                val slot = slotName?.let(WordThemeColors::drawingSlot) ?: reject("Unsupported header line theme color")
                colors.drawingColor(fill, slot, 100_000, 0)
            }
            else -> reject("Unsupported header line color")
        }
        val width = numeric(paint.attribute("", "w"), 9525f) / 12700
        return PdfLineStroke(width, ink)
    }

    private fun lineStroke(ln: XmlElement, rgb: XmlElement, dash: String): PdfLineStroke {
        focus(ln); attrs(ln, setOf("w", "cap", "cmpd", "algn"))
        requireThat(ln.attribute("", "cap") in setOf(null, "flat") && ln.attribute("", "algn") in setOf(null, "ctr"), "Unsupported line cap or alignment")
        focus(rgb); attrs(rgb, setOf("val")); requireThat(rgb.elements().isEmpty(), "Transparent or transformed line colors are not qualified")
        val compound = ln.attribute("", "cmpd") ?: "sng"
        requireThat(compound in setOf("sng", "dbl") && (compound == "sng" || dash == "solid"), "Unsupported compound line")
        val style = when {
            compound == "dbl" -> PdfLineStyle.DOUBLE
            dash == "solid" -> PdfLineStyle.SOLID
            dash in setOf("dash", "sysDash") -> PdfLineStyle.DASHED
            dash == "dot" -> PdfLineStyle.DOTTED
            else -> reject("Unsupported line dash")
        }
        val weight = numeric(ln.attribute("", "w"), 9525f) / 12700
        val dashLength = when (dash) {
            "dash" -> 4 * weight
            "sysDash" -> 3 * weight
            "dot" -> weight
            else -> null
        }
        val dashGap = dashLength?.let { if (dash == "sysDash") weight else 3 * weight }
        return PdfLineStroke(if (compound == "dbl") weight / 3 else weight,
            color(rgb.attribute("", "val") ?: reject("Missing line color")), style, dashLength, dashGap)
    }

    private fun style(value: String?): PdfLineStyle = when (value) {
        "single" -> PdfLineStyle.SOLID; "double" -> PdfLineStyle.DOUBLE; "dashed" -> PdfLineStyle.DASHED; "dotted" -> PdfLineStyle.DOTTED
        "thinThickSmallGap" -> PdfLineStyle.THIN_THICK_SMALL_GAP
        "thickThinSmallGap" -> PdfLineStyle.THICK_THIN_SMALL_GAP
        else -> reject("Unsupported paragraph border style")
    }
    private fun color(value: String): PdfColor {
        val rgb = when (value) { "auto", "black" -> "000000"; "white" -> "FFFFFF"; else -> value.removePrefix("#") }
        requireThat(rgb.matches(Regex("[0-9A-Fa-f]{6}")), "Unsupported line color")
        return PdfColor(rgb.substring(0, 2).toInt(16), rgb.substring(2, 4).toInt(16), rgb.substring(4, 6).toInt(16))
    }
    private fun numeric(value: String?, default: Float? = null): Float = value?.toLongOrNull()?.takeIf { it >= 0 && it <= Int.MAX_VALUE }?.toFloat()
        ?: if (value == null && default != null) default else reject("Invalid line dimension")
    private fun length(value: String): Float {
        val match = Regex("(-?(?:[0-9]+(?:\\.[0-9]+)?|\\.[0-9]+))(pt|in|cm|mm)").matchEntire(value.trim()) ?: reject("Unsupported line dimension unit")
        val factor = when (match.groupValues[2]) { "pt" -> 1f; "in" -> 72f; "cm" -> 72 / 2.54f; else -> 72 / 25.4f }
        return match.groupValues[1].toFloat() * factor
    }
    private fun attrs(node: XmlElement, names: Set<String>, ns: String = "") {
        focus(node); requireThat(node.attributes.keys.all { it.namespaceURI == ns && it.localPart in names }, "Unsupported line formatting attribute")
    }
    private fun requireThat(condition: Boolean, message: String) { if (!condition) reject(message) }
}
