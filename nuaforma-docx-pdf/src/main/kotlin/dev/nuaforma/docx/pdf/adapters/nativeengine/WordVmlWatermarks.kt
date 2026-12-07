package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.Diagnostic
import dev.nuaforma.contracts.DiagnosticCodes
import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.contracts.GenerationException
import dev.nuaforma.contracts.RejectionReason
import dev.nuaforma.docx.pdf.adapters.nativeengine.emf.EmfPng
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfAnchoredImage
import dev.nuaforma.pdf.PdfBoxAnchor
import dev.nuaforma.pdf.PdfDrawingLayer
import dev.nuaforma.pdf.PdfDrawingOrder
import dev.nuaforma.pdf.PdfImage
import dev.nuaforma.pdf.PdfImageWrap
import dev.nuaforma.pdf.PdfPage
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.font.TextLayout
import java.awt.image.BufferedImage
import javax.xml.namespace.QName
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Straight, centered WordArt from Word's built-in text watermark gallery. */
internal class WordVmlWatermarks(
    private val context: GenerationContext,
    private val fonts: ((String, Boolean, Boolean) -> Font)?,
    private val inspect: Boolean,
) {
    private val vml = "urn:schemas-microsoft-com:vml"
    private val office = "urn:schemas-microsoft-com:office:office"
    private val word10 = "urn:schemas-microsoft-com:office:word"
    private val anchorIdentity = QName("http://schemas.microsoft.com/office/word/2010/wordml", "anchorId")
    private val typeId = "_x0000_t136"
    private val standardStyle = mapOf(
        "position" to "absolute", "margin-left" to "0", "margin-top" to "0",
        "mso-position-horizontal" to "center", "mso-position-horizontal-relative" to "margin",
        "mso-position-vertical" to "center", "mso-position-vertical-relative" to "margin",
    )
    private val glyphStyle = Regex("""font-family:"([A-Za-z0-9][A-Za-z0-9 ._-]{0,80})";font-size:1pt""")
    private val physicalSize = Regex("""[0-9]{1,4}(?:\.[0-9]{1,3})?pt""")
    private val cached = mutableMapOf<RasterKey, PdfImage>()
    private var totalPixels = 0L
    private var totalBytes = 0L

    private data class Mark(val text: String, val family: String, val width: Float, val height: Float, val angle: Int, val opacity: Float)
    private data class RasterKey(val mark: Mark, val width: Float, val height: Float)

    fun matches(picture: XmlElement): Boolean = picture.elements().any {
        it.name == QName(vml, "shape") && it.attribute("", "type") == "#$typeId"
    }

    fun read(picture: XmlElement, page: PdfPage, reject: (XmlElement, String) -> Nothing): PdfAnchoredImage {
        context.checkActive()
        val nodes = picture.elements()
        if (picture.attributes.any { (name, value) -> name != anchorIdentity || !value.matches(Regex("[0-9A-Fa-f]{8}")) } ||
            !blank(picture) || nodes.size != 2)
            reject(picture, "Unsupported WordArt watermark picture container")
        if (!validType(nodes[0]))
            reject(picture, "Unsupported WordArt watermark shape definition")
        val shape = nodes[1]
        val id = shape.attribute("", "id")
        if (shape.name != QName(vml, "shape") || !blank(shape) || id.isNullOrBlank() || id.length > 128 ||
            shape.attributes.keys.any { it !in setOf(QName("id"), QName("type"), QName("style"), QName("fillcolor"),
                QName("stroked"), QName(office, "spid"), QName(office, "allowincell")) } ||
            shape.attribute("", "type") != "#$typeId" || shape.attribute("", "fillcolor") != "silver" ||
            shape.attribute("", "stroked") != "f" || shape.attribute(office, "allowincell") != "f")
            reject(shape, "Unsupported WordArt watermark shape properties")

        val declarations = shape.attribute("", "style")?.split(';')?.filter { it.isNotBlank() }.orEmpty()
        val style = declarations.associate { it.substringBefore(':').trim() to it.substringAfter(':', "").trim() }
        if (declarations.size != style.size || style.keys != standardStyle.keys + setOf("width", "height", "rotation", "z-index") ||
            standardStyle.any { (property, value) -> style[property] != value })
            reject(shape, "A WordArt watermark requires a fixed size and centered page placement")
        val width = dimension(style["width"], page.width * 1.5f) ?: reject(shape, "Invalid WordArt watermark width")
        val height = dimension(style["height"], page.height * .5f) ?: reject(shape, "Invalid WordArt watermark height")
        val angle = when (style["rotation"]) {
            "0" -> 0
            "315" -> -45
            "45" -> 45
            else -> reject(shape, "Unsupported WordArt watermark rotation")
        }
        val stacking = style["z-index"]?.toIntOrNull()?.takeIf { it < 0 } ?: reject(shape, "A WordArt watermark must be behind text")
        val content = shape.elements()
        if (content.size != 3 || !node(content[0], vml, "fill", setOf(QName("opacity"))) ||
            !node(content[1], vml, "textpath", setOf(QName("string"), QName("style"))) ||
            !node(content[2], word10, "wrap", setOf(QName("anchorx"), QName("anchory"))) ||
            content[2].attribute("", "anchorx") != "margin" || content[2].attribute("", "anchory") != "margin")
            reject(shape, "Unsupported WordArt watermark paint or wrapping")
        val opacity = content[0].attribute("", "opacity")?.toFloatOrNull()?.takeIf { it.isFinite() && it in .01f..1f }
            ?: reject(content[0], "Invalid WordArt watermark opacity")
        val text = content[1].attribute("", "string")?.takeIf { it.isNotBlank() && it.length <= 128 && it.all { c ->
            c.code in 32..126
        } } ?: reject(content[1], "A WordArt watermark requires one printable Latin text line")
        val family = content[1].attribute("", "style")?.let(glyphStyle::matchEntire)?.groupValues?.get(1)
            ?: reject(content[1], "Unsupported WordArt watermark font style")
        val mark = Mark(text, family, width, height, angle, opacity)
        val key = RasterKey(mark, page.width, page.height)
        val image = cached.getOrPut(key) { picture(key) { reject(content[1], it) } }
        return PdfAnchoredImage(image, 0f, 0f, PdfBoxAnchor.PAGE, PdfImageWrap.NONE).withDrawingOrder(
            PdfDrawingOrder(PdfDrawingLayer.BACKGROUND, stacking.toLong() - Int.MIN_VALUE))
    }

    private fun picture(key: RasterKey, reject: (String) -> Nothing): PdfImage {
        val (mark, width, height) = key
        val scale = minOf(3.0, sqrt(2_048_000.0 / (width * height)))
        val columns = if (inspect) 1 else floor(width * scale).toInt()
        val rows = if (inspect) 1 else floor(height * scale).toInt()
        totalPixels += columns.toLong() * rows
        resource(columns in 1..4096 && rows in 1..4096 && totalPixels <= minOf(4_194_304L, context.limits.maxExpandedBytes / 4))
        val bitmap = BufferedImage(columns, rows, BufferedImage.TYPE_INT_ARGB)
        try {
            if (!inspect) {
                val font = fonts?.invoke(mark.family, false, false)?.deriveFont(mark.height)
                    ?: reject("The WordArt watermark requires its declared font")
                if (font.canDisplayUpTo(mark.text) >= 0) reject("The WordArt watermark font cannot encode its text")
                val graphics = bitmap.createGraphics()
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
                    val layout = TextLayout(mark.text, font, graphics.fontRenderContext)
                    if (layout.advance <= 0f) reject("The WordArt watermark has no visible text width")
                    graphics.scale(columns.toDouble() / width, rows.toDouble() / height)
                    graphics.translate(width / 2.0, height / 2.0)
                    graphics.rotate(Math.toRadians(mark.angle.toDouble()))
                    graphics.scale((mark.width / layout.advance).toDouble(), 1.0)
                    graphics.color = Color(192, 192, 192, (mark.opacity * 255).roundToInt())
                    layout.draw(graphics, -layout.bounds.centerX.toFloat(), (layout.ascent - layout.descent - layout.leading) / 2)
                } finally {
                    graphics.dispose()
                }
            }
            val bytes = EmfPng.encode(bitmap, context)
            totalBytes += bytes.size
            resource(totalBytes <= minOf(16_777_216L, context.limits.maxExpandedBytes))
            return PdfImage(bytes, width, height)
        } finally {
            bitmap.flush()
        }
    }

    private fun validType(type: XmlElement): Boolean {
        val shapeCode = QName(office, "spt")
        val expected = mapOf(QName("id") to typeId, QName("coordsize") to "21600,21600",
            QName("adj") to "10800", QName("path") to "m@7,l@8,m@5,21600l@6,21600e")
        val children = type.elements()
        if (type.name != QName(vml, "shapetype") || type.attributes - shapeCode != expected ||
            type.attributes[shapeCode] !in setOf("136", "136.0") || !blank(type) || children.size != 5) return false
        val (formulas, path, text, handles, lock) = children
        val rules = listOf("sum #0 0 10800", "prod #0 2 1", "sum 21600 0 @1", "sum 0 0 @2", "sum 21600 0 @3", "if @0 @3 0",
            "if @0 21600 @1", "if @0 0 @2", "if @0 @4 21600", "mid @5 @6", "mid @8 @5", "mid @7 @8", "mid @6 @7", "sum @6 0 @5")
        return formulas.name == QName(vml, "formulas") && formulas.attributes.isEmpty() && blank(formulas) &&
            formulas.elements().size == rules.size && formulas.elements().zip(rules).all { (rule, expectedRule) ->
                leaf(rule, vml, "f", mapOf(QName("eqn") to expectedRule))
            } && leaf(path, vml, "path", mapOf(QName("textpathok") to "t", QName(office, "connecttype") to "custom",
                QName(office, "connectlocs") to "@9,0;@10,10800;@11,21600;@12,10800", QName(office, "connectangles") to "270,180,90,0")) &&
            leaf(text, vml, "textpath", mapOf(QName("on") to "t", QName("fitshape") to "t")) &&
            handles.name == QName(vml, "handles") && handles.attributes.isEmpty() && blank(handles) &&
            handles.elements().singleOrNull()?.let { leaf(it, vml, "h", mapOf(QName("position") to "#0,bottomRight", QName("xrange") to "6629,14971")) } == true &&
            leaf(lock, office, "lock", mapOf(QName(vml, "ext") to "edit", QName("text") to "t", QName("shapetype") to "t"))
    }

    private fun node(node: XmlElement, namespace: String, name: String, attributes: Set<QName>): Boolean =
        node.name == QName(namespace, name) && node.attributes.keys == attributes && node.elements().isEmpty() && blank(node)

    private fun leaf(node: XmlElement, namespace: String, name: String, attributes: Map<QName, String>): Boolean =
        node.name == QName(namespace, name) && node.attributes == attributes && node.elements().isEmpty() && blank(node)

    private fun blank(node: XmlElement): Boolean = node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }

    private fun dimension(value: String?, limit: Float): Float? = value?.takeIf(physicalSize::matches)?.removeSuffix("pt")
        ?.toFloatOrNull()?.takeIf { it in 1f..limit }

    private fun resource(valid: Boolean) {
        if (!valid) throw GenerationException(listOf(Diagnostic(DiagnosticCodes.RESOURCE_LIMIT_EXCEEDED,
            RejectionReason.PDF_CONVERSION_BYTE_BUDGET_WAS_EXCEEDED)))
    }
}
