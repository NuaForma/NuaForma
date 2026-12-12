package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.*
import javax.xml.namespace.QName

/** Direct coordinates in one closed DrawingML path. Saved guides and connection sites are editing metadata here. */
internal object WordClosedFillPath {
    private const val drawing = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val wps = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
    private val savedGuide = Regex("\\*/ [0-9]{1,9} [wh] [1-9][0-9]{0,8}")
    private val connectionGuide = Regex("connsite[XY][0-9]{1,2}")

    fun isPageBandArtwork(shape: XmlElement): Boolean =
        shape.elements().none { it.name == QName(wps, "txbx") } &&
            shape.elements().singleOrNull { it.name == QName(wps, "spPr") }?.elements()
                ?.any { it.name == QName(drawing, "custGeom") } == true

    fun pageBandArtwork(shape: XmlElement, extent: XmlElement, left: Float, top: Float, page: PdfPage,
        order: PdfDrawingOrder, style: PdfTextStyle, colors: WordThemeColors,
        reject: (XmlElement, String) -> Nothing): PdfTextBox {
        fun valid(node: XmlElement, condition: Boolean) {
            if (!condition || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(node, "Unsupported filled page-band artwork: ${node.name.localPart}")
        }

        fun children(node: XmlElement, vararg names: QName, allowZeroRotation: Boolean = false): List<XmlElement> {
            val elements = node.elements()
            val attributes = node.attributes
            valid(node, (attributes.isEmpty() || allowZeroRotation && attributes == mapOf(QName("rot") to "0")) &&
                elements.size == names.size &&
                elements.map { it.name }.toSet() == names.toSet())
            return names.map { name -> elements.single { it.name == name } }
        }

        val (nonvisual, paint, body) = children(shape, QName(wps, "cNvSpPr"), QName(wps, "spPr"), QName(wps, "bodyPr"))
        valid(nonvisual, nonvisual.attributes.isEmpty() && nonvisual.elements().size <= 1)
        nonvisual.elements().singleOrNull()?.let { lock ->
            valid(lock, lock.name == QName(drawing, "spLocks") && lock.elements().isEmpty() &&
                lock.attributes.all { (key, value) ->
                    key.namespaceURI.isEmpty() && key.localPart in setOf("noChangeArrowheads", "noGrp") &&
                        value in setOf("0", "1", "false", "true")
                })
        }
        val (transform, geometry) = children(paint, QName(drawing, "xfrm"), QName(drawing, "custGeom"), QName(drawing, "solidFill"))
        val (origin, size) = children(transform, QName(drawing, "off"), QName(drawing, "ext"), allowZeroRotation = true)
        valid(origin, origin.attributes == mapOf(QName("x") to "0", QName("y") to "0") && origin.elements().isEmpty())
        valid(size, size.attributes == extent.attributes && size.attributes.keys == setOf(QName("cx"), QName("cy")) &&
            size.elements().isEmpty())
        fun dimension(axis: String): Float =
            size.attribute("", axis)?.toLongOrNull()?.takeIf { it in 38_100..182_880_000 }?.div(12_700f)
                ?: reject(size, "Invalid filled page-band artwork extent")

        val width = dimension("cx")
        val height = dimension("cy")
        valid(extent, left >= 0f && top >= 0f && left + width <= page.width + .001f && top + height <= page.height + .001f)
        val inertBody = mapOf("wrap" to "square", "lIns" to "0", "rIns" to "0", "tIns" to "0", "bIns" to "0")
        val columns = QName("rtlCol")
        valid(body, body.attributes - columns == inertBody.mapKeys { (key, _) -> QName(key) } &&
            body.attributes[columns] in setOf(null, "0", "false") &&
            body.elements().map { it.name } == listOf(QName(drawing, "prstTxWarp"), QName(drawing, "noAutofit")))
        val (warp, fit) = body.elements()
        valid(warp, warp.attributes == mapOf(QName("prst") to "textNoShape") && warp.elements().size == 1)
        val adjustment = warp.elements().single()
        valid(adjustment, adjustment.name == QName(drawing, "avLst") && adjustment.attributes.isEmpty() && adjustment.elements().isEmpty())
        valid(fit, fit.attributes.isEmpty() && fit.elements().isEmpty())

        val fill = WordFramePaint.fill(paint, colors, reject) ?: reject(paint, "Filled page-band artwork requires an opaque color")
        val path = read(geometry, width, height, false, reject)
        val blank = PdfParagraph(listOf(PdfTextRun(" ", style.copy(size = 1f))), borders = null,
            format = PdfParagraphFormat(exactLineHeight = 3f))
        return PdfTextBox(left, top, width, height, listOf(blank), PdfBoxAnchor.PAGE,
            padding = PdfMargins(0f, 0f, 0f, 0f), fill = fill).withDrawingOrder(order).withBackgroundPath(path)
    }

    fun read(geometry: XmlElement, width: Float, height: Float, halfTurn: Boolean,
        reject: (XmlElement, String) -> Nothing, allowRoundedExtent: Boolean = false): PdfFillPath {
        fun valid(node: XmlElement, condition: Boolean) {
            if (!condition || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(node, "Unsupported custom filled shape geometry: ${node.name.localPart}")
        }
        fun named(node: XmlElement, local: String) = node.name == QName(drawing, local)
        fun child(node: XmlElement, local: String) = node.elements().singleOrNull { named(it, local) }
            ?: reject(node, "Missing or duplicate custom shape $local")
        fun empty(node: XmlElement) = valid(node, node.attributes.isEmpty() && node.elements().isEmpty())
        val members = geometry.elements()
        valid(geometry, geometry.attributes.isEmpty() && members.map { it.name }.toSet().size == members.size &&
            members.all { it.name.namespaceURI == drawing && it.name.localPart in setOf("avLst", "gdLst", "ahLst", "cxnLst", "rect", "pathLst") })
        members.filter { named(it, "avLst") || named(it, "ahLst") }.forEach(::empty)
        members.singleOrNull { named(it, "gdLst") }?.let { guides ->
            val entries = guides.elements()
            // Some files retain several generations of the same inactive connection guides.
            valid(guides, guides.attributes.isEmpty() && entries.size <= 64)
            entries.forEach { guide ->
                valid(guide, named(guide, "gd") && guide.attributes.keys == setOf(QName("name"), QName("fmla")) &&
                    guide.attribute("", "name")?.matches(connectionGuide) == true &&
                    guide.attribute("", "fmla")?.matches(savedGuide) == true && guide.elements().isEmpty())
            }
        }
        members.singleOrNull { named(it, "cxnLst") }?.let { connections ->
            valid(connections, connections.attributes.isEmpty() && connections.elements().size <= 32)
            connections.elements().forEach { connection ->
                valid(connection, named(connection, "cxn") && connection.attributes == mapOf(QName("ang") to "0") && connection.elements().size == 1)
                val position = child(connection, "pos")
                valid(position, position.attributes.keys == setOf(QName("x"), QName("y")) &&
                    position.attributes.values.all { it.matches(connectionGuide) } && position.elements().isEmpty())
            }
        }
        members.singleOrNull { named(it, "rect") }?.let { rect ->
            valid(rect, rect.attributes == listOf("l", "t", "r", "b").associate { QName(it) to it } && rect.elements().isEmpty())
        }

        val paths = child(geometry, "pathLst")
        valid(paths, paths.attributes.isEmpty() && paths.elements().size == 1)
        val path = child(paths, "path")
        val viewWidth = path.attribute("", "w")?.toLongOrNull()?.takeIf { it in 1..100_000_000 }
            ?: reject(path, "Invalid custom shape path width")
        val viewHeight = path.attribute("", "h")?.toLongOrNull()?.takeIf { it in 1..100_000_000 }
            ?: reject(path, "Invalid custom shape path height")
        fun readPoint(node: XmlElement): PdfPathPoint {
            valid(node, named(node, "pt") && node.attributes.keys == setOf(QName("x"), QName("y")) && node.elements().isEmpty())
            fun coordinate(axis: String, extent: Long, scaled: Float): Long {
                val rounding = if (allowRoundedExtent && scaled / extent <= .001f) 1L else 0L
                return node.attribute("", axis)?.toLongOrNull()?.takeIf { it in 0..(extent + rounding) }
                    ?.coerceAtMost(extent) ?: reject(node, "Custom shape ${axis.uppercase()} coordinate leaves its view box")
            }
            val x = coordinate("x", viewWidth, width)
            val y = coordinate("y", viewHeight, height)
            val px = if (halfTurn) viewWidth - x else x
            val py = if (halfTurn) viewHeight - y else y
            return PdfPathPoint((px.toDouble() / viewWidth * width).toFloat(), (py.toDouble() / viewHeight * height).toFloat())
        }
        val commands = path.elements()
        valid(path, path.attributes.keys == setOf(QName("w"), QName("h")) && commands.size in 4..66 &&
            named(commands.first(), "moveTo") && named(commands.last(), "close"))
        val first = commands.first()
        valid(first, first.attributes.isEmpty() && first.elements().size == 1)
        empty(commands.last())
        val segments = commands.subList(1, commands.lastIndex).map { command ->
            val points = command.elements()
            when {
                named(command, "lnTo") && points.size == 1 && command.attributes.isEmpty() -> {
                    valid(command, true)
                    PdfFillPathSegment.LineTo(readPoint(points.single()))
                }
                named(command, "cubicBezTo") && points.size == 3 && command.attributes.isEmpty() -> {
                    valid(command, true)
                    PdfFillPathSegment.CubicTo(readPoint(points[0]), readPoint(points[1]), readPoint(points[2]))
                }
                else -> reject(command, "Unsupported custom shape path command")
            }
        }
        return PdfFillPath(readPoint(first.elements().single()), segments)
    }
}
