package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfColor
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Resolve qualified Word and DrawingML colors; palette state belongs to one source read. */
internal class WordThemeColors(
    private val theme: XmlElement?,
    private val reject: (XmlElement, String) -> Nothing,
) {
    private val resolved = mutableMapOf<String, PdfColor>()

    fun resolve(node: XmlElement): PdfColor {
        validateShape(node, reject)
        val role = node.attribute(W, "themeColor")
        if (role == null || role == "none") return if (node.attribute(W, "val") == "auto") PdfColor(0, 0, 0) else rgb(node, node.attribute(W, "val"))
        return themed(node, role, node.attribute(W, "themeTint"), node.attribute(W, "themeShade"), allowBuiltInPalette = true)
    }

    fun explicitUnderlineColor(node: XmlElement): PdfColor? =
        node.attribute(W, "color")?.takeUnless { it == "auto" }?.let { rgb(node, it) }

    fun borderColor(node: XmlElement, role: String): PdfColor? {
        if (role == "none") return null
        if (!supportsBorderRole(role)) reject(node, "Unsupported table border theme color")
        return themed(node, role, node.attribute(W, "themeTint"), node.attribute(W, "themeShade"))
    }

    fun cellFill(node: XmlElement): PdfColor? = fill(node, allowBuiltInPalette = true)

    private fun fill(node: XmlElement, allowBuiltInPalette: Boolean): PdfColor? {
        validateCellFill(node, reject)
        val fillKind = node.attribute(W, "val")
        if (fillKind == "solid") return rgb(node, node.attribute(W, "color"))
        cellPercentages[fillKind]?.let { percent ->
            val pattern = node.attribute(W, "color")?.takeUnless { it == "auto" }?.let { rgb(node, it) } ?: PdfColor(0, 0, 0)
            val base = node.attribute(W, "fill")?.takeUnless { it == "auto" }?.let { rgb(node, it) } ?: PdfColor(255, 255, 255)
            fun channel(background: Int, foreground: Int) = (background * (100 - percent) + foreground * percent + 49) / 100
            return PdfColor(channel(base.red, pattern.red), channel(base.green, pattern.green), channel(base.blue, pattern.blue))
        }
        val role = node.attribute(W, "themeFill")
        if (role == "none") return null
        if (role == null) return node.attribute(W, "fill")?.takeUnless { it == "auto" }?.let { rgb(node, it) }
        return themed(node, role, node.attribute(W, "themeFillTint"), node.attribute(W, "themeFillShade"), allowBuiltInPalette)
    }

    fun runFill(node: XmlElement): PdfColor? {
        validateRunFill(node, reject)
        if (node.attribute(W, "val") == "nil") return null
        return fill(if (isPaintedPattern(node)) node else normalizedRunFill(node), allowBuiltInPalette = false)
    }

    fun drawingColor(node: XmlElement, slot: String, modulation: Int, offset: Int): PdfColor =
        drawingLuminance(resolved.getOrPut(slot) { palette(node, slot) }, modulation, offset)

    fun drawingLuminance(color: PdfColor, modulation: Int, offset: Int): PdfColor {
        if (modulation == 100_000 && offset == 0) return color
        return adjustLuminance(color, { ((it * modulation + offset) / 100_000).coerceAtMost(1.0) }, Double::roundToInt)
    }

    fun pictureEffectColor(color: PdfColor, tint: Int, saturationModulation: Int): PdfColor {
        fun tintChannel(channel: Int): Double {
            val srgb = channel / 255.0
            if (tint == 100_000) return srgb
            val linear = if (srgb <= .04045) srgb / 12.92 else ((srgb + .055) / 1.055).pow(2.4)
            val lightened = 1 - (1 - linear) * tint / 100_000
            return if (lightened <= .0031308) 12.92 * lightened else 1.055 * lightened.pow(1.0 / 2.4) - .055
        }
        val channels = listOf(color.red, color.green, color.blue).map(::tintChannel)
        if (saturationModulation == 100_000)
            return PdfColor((255 * channels[0]).roundToInt(), (255 * channels[1]).roundToInt(), (255 * channels[2]).roundToInt())
        return adjustHsl(channels[0], channels[1], channels[2], { it }, saturationModulation / 100_000.0, Double::roundToInt)
    }

    private fun themed(node: XmlElement, role: String, tintValue: String?, shadeValue: String?,
        allowBuiltInPalette: Boolean = false): PdfColor {
        val slot = roles.getValue(role)
        val original = if (theme == null && allowBuiltInPalette) rgb(node, builtInPalette.getValue(slot))
            else resolved.getOrPut(slot) { palette(node, slot) }
        val tint = tintValue?.toInt(16)
        val shade = shadeValue?.toInt(16)
        return if (tint != null) transform(original, tint, true)
            else if (shade != null) transform(original, shade, false) else original
    }

    private fun palette(source: XmlElement, name: String): PdfColor {
        val root = theme ?: reject(source, "Theme color requires an embedded document theme")
        val elements = child(root, "themeElements")
        val scheme = child(elements, "clrScheme")
        val slot = child(scheme, name)
        val values = slot.elements()
        if (slot.attributes.isNotEmpty() || values.size != 1 || slot.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
            reject(slot, "Invalid theme color slot")
        val value = values.single()
        if (value.name.namespaceURI != A || value.elements().isNotEmpty() || value.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
            reject(value, "Unsupported theme color transform")
        return when (value.name.localPart) {
            "srgbClr" -> {
                if (value.attributes.keys.any { it.namespaceURI.isNotEmpty() || it.localPart != "val" }) reject(value, "Invalid RGB theme color")
                rgb(value, value.attribute("", "val"))
            }
            "sysClr" -> {
                val expected = standardSystemRgb(value) ?: reject(value, "Only standard black and white system theme colors are qualified")
                rgb(value, expected)
            }
            else -> reject(value, "Unsupported theme palette color")
        }
    }

    private fun child(parent: XmlElement, name: String): XmlElement =
        parent.elements().singleOrNull { it.name.namespaceURI == A && it.name.localPart == name }
            ?: reject(parent, "Missing or duplicate theme color property: $name")

    private fun rgb(node: XmlElement, value: String?): PdfColor {
        if (value?.matches(Regex("[0-9A-Fa-f]{6}")) != true) reject(node, "Explicit RGB color required")
        return PdfColor(value.substring(0, 2).toInt(16), value.substring(2, 4).toInt(16), value.substring(4, 6).toInt(16))
    }

    private fun transform(color: PdfColor, amount: Int, tint: Boolean): PdfColor {
        if (amount == 255) return color
        if (amount == 0) return if (tint) PdfColor(255, 255, 255) else PdfColor(0, 0, 0)
        return adjustLuminance(color, { luminance ->
            if (tint) 1 - (1 - luminance) * amount / 255 else luminance * amount / 255
        }, { floor(it + 1e-9).toInt() })
    }

    private fun adjustLuminance(color: PdfColor, adjust: (Double) -> Double, quantize: (Double) -> Int): PdfColor =
        adjustHsl(color.red / 255.0, color.green / 255.0, color.blue / 255.0, adjust, 1.0, quantize)

    private fun adjustHsl(red: Double, green: Double, blue: Double, adjust: (Double) -> Double,
                          saturationFactor: Double, quantize: (Double) -> Int): PdfColor {
        val high = max(red, max(green, blue))
        val low = min(red, min(green, blue))
        val luminance = (high + low) / 2
        val adjusted = adjust(luminance)
        val difference = high - low
        val sourceSaturation = if (difference == 0.0) 0.0 else difference / (1 - abs(2 * luminance - 1))
        val saturation = if (saturationFactor == 1.0) sourceSaturation else (sourceSaturation * saturationFactor).coerceAtMost(1.0)
        val hue = if (difference == 0.0) 0.0 else when (high) {
            red -> ((green - blue) / difference + if (green < blue) 6 else 0) / 6
            green -> ((blue - red) / difference + 2) / 6
            else -> ((red - green) / difference + 4) / 6
        }
        val chroma = (1 - abs(2 * adjusted - 1)) * saturation
        val intermediate = chroma * (1 - abs((hue * 6) % 2 - 1))
        val channels = when (floor(hue * 6).toInt()) {
            0 -> doubleArrayOf(chroma, intermediate, 0.0)
            1 -> doubleArrayOf(intermediate, chroma, 0.0)
            2 -> doubleArrayOf(0.0, chroma, intermediate)
            3 -> doubleArrayOf(0.0, intermediate, chroma)
            4 -> doubleArrayOf(intermediate, 0.0, chroma)
            else -> doubleArrayOf(chroma, 0.0, intermediate)
        }
        val offset = adjusted - chroma / 2
        val rgb = channels.map { quantize((it + offset) * 255).coerceIn(0, 255) }
        return PdfColor(rgb[0], rgb[1], rgb[2])
    }

    companion object {
        private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        private const val A = "http://schemas.openxmlformats.org/drawingml/2006/main"
        private val roles = mapOf("dark1" to "dk1", "light1" to "lt1", "dark2" to "dk2", "light2" to "lt2",
            "text1" to "dk1", "background1" to "lt1", "text2" to "dk2", "background2" to "lt2",
            "hyperlink" to "hlink", "followedHyperlink" to "folHlink") + (1..6).associate { "accent$it" to "accent$it" }
        private val builtInPalette = mapOf(
            "dk1" to "000000", "lt1" to "FFFFFF", "dk2" to "0E2841", "lt2" to "E8E8E8",
            "accent1" to "156082", "accent2" to "E97132", "accent3" to "196B24", "accent4" to "0F9ED5",
            "accent5" to "A02B93", "accent6" to "4EA72E", "hlink" to "467886", "folHlink" to "96607D",
        )
        private val drawingAliases = mapOf("bg1" to "lt1", "bg2" to "lt2", "tx1" to "dk1", "tx2" to "dk2")
        private val cellPercentages = listOf(5, 10, 15, 20, 25, 50, 75).associateBy { "pct$it" }

        fun drawingSlot(value: String): String? = drawingAliases[value] ?: value.takeIf { it in roles.values }

        fun standardSystemRgb(node: XmlElement): String? {
            if (node.name.namespaceURI != A || node.name.localPart != "sysClr" || node.attributes.size != 2 ||
                node.elements().isNotEmpty() || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) return null
            val expected = when (node.attribute("", "val")) {
                "windowText" -> "000000"
                "window" -> "FFFFFF"
                else -> return null
            }
            return expected.takeIf { node.attribute("", "lastClr")?.equals(it, ignoreCase = true) == true }
        }

        fun supportsBorderRole(value: String): Boolean = value == "none" || value in roles

        fun validateSource(root: XmlElement, reject: (XmlElement, String) -> Nothing) {
            if (root.name.namespaceURI == A && root.name.localPart == "theme") validateThemeSource(root, reject)
            for (table in root.descendants().filter { it.name.namespaceURI == W && it.name.localPart == "tbl" }) {
                val properties = table.elements().firstOrNull { it.name.namespaceURI == W && it.name.localPart == "tblPr" } ?: continue
                val fills = properties.elements().filter { it.name.localPart == "shd" }
                if (fills.size > 1) reject(fills[1], "Duplicate original table shading")
                fills.singleOrNull()?.takeIf { it.attribute(W, "val") == "clear" }?.let { validateTableShading(it, reject) }
            }
            for (properties in root.descendants().filter { it.name.namespaceURI == W && it.name.localPart == "tcPr" }) {
                val fills = properties.elements().filter { it.name.localPart == "shd" }
                val qualified = fills.any { node ->
                    node.attribute(W, "val") == "solid" || node.attribute(W, "val") in cellPercentages ||
                        node.attributes.keys.any { it.localPart in setOf("themeFill", "themeFillTint", "themeFillShade") } ||
                        node.attribute(W, "val") == "clear" && node.attribute(W, "color") != "auto" && hasExplicitCellFill(node)
                }
                if (!qualified) continue
                if (fills.size > 1) reject(fills[1], "Duplicate cell theme fill")
                validateCellFill(fills.single(), reject)
            }
            for (properties in root.descendants().filter { it.name.namespaceURI == W && it.name.localPart == "rPr" }) {
                val colors = properties.elements().filter { it.name.namespaceURI == W && it.name.localPart == "color" }
                if (colors.isEmpty()) continue
                if (colors.size != 1) reject(colors[1], "Duplicate run theme color")
                validateShape(colors.single(), reject)
            }
        }

        private fun validateThemeSource(root: XmlElement, reject: (XmlElement, String) -> Nothing) {
            val elements = root.elements().filter { it.name.namespaceURI == A && it.name.localPart == "themeElements" }
            if (elements.size > 1) reject(elements[1], "Duplicate original theme elements")
            val schemes = elements.singleOrNull()?.elements()?.filter { it.name.namespaceURI == A && it.name.localPart == "clrScheme" }.orEmpty()
            if (schemes.size > 1) reject(schemes[1], "Duplicate original theme color scheme")
            val scheme = schemes.singleOrNull() ?: return
            if (scheme.attributes.keys.any { it.namespaceURI.isNotEmpty() || it.localPart != "name" } ||
                scheme.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() }) reject(scheme, "Invalid original theme color scheme")
            val slots = scheme.elements()
            if (slots.size != 12 || slots.any { it.name.namespaceURI != A || it.name.localPart !in roles.values })
                reject(scheme, "Original theme color scheme requires twelve qualified slots")
            for (name in roles.values.toSet()) {
                val slot = slots.singleOrNull { it.name.localPart == name } ?: reject(scheme, "Missing or duplicate original theme color slot")
                if (slot.attributes.isNotEmpty() || slot.elements().size != 1 || slot.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                    reject(slot, "Invalid original theme color slot")
                validatePaletteSource(slot.elements().single(), reject)
            }
        }

        private fun validatePaletteSource(node: XmlElement, reject: (XmlElement, String) -> Nothing) {
            val rgb = node.name.namespaceURI == A && node.name.localPart == "srgbClr"
            val system = node.name.namespaceURI == A && node.name.localPart == "sysClr"
            val attributes = if (rgb) setOf("val") else setOf("val", "lastClr")
            if ((!rgb && !system) || node.elements().isNotEmpty() || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() } ||
                node.attributes.keys.any { it.namespaceURI.isNotEmpty() || it.localPart !in attributes })
                reject(node, "Unsupported original theme palette color")
            if (rgb && node.attribute("", "val")?.matches(Regex("[0-9A-Fa-f]{6}")) != true)
                reject(node, "Invalid original RGB theme color")
            if (system) {
                val expected = when (node.attribute("", "val")) { "windowText" -> "000000"; "window" -> "FFFFFF"; else -> null }
                if (expected == null || node.attribute("", "lastClr")?.uppercase() != expected)
                    reject(node, "Only standard black and white system theme colors are qualified")
            }
        }

        private fun isPaintedPattern(node: XmlElement): Boolean =
            node.attribute(W, "val").let { it == "solid" || it in cellPercentages }

        fun validateParagraphFill(node: XmlElement, reject: (XmlElement, String) -> Nothing) {
            validateRunFill(node) { origin, message -> reject(origin, message.replace("run shading", "paragraph shading")) }
        }

        fun validateRunFill(node: XmlElement, reject: (XmlElement, String) -> Nothing) {
            if (isPaintedPattern(node)) {
                validateCellFill(node, { origin, message -> reject(origin, message.replace("cell", "run")) })
                return
            }
            val color = node.attribute(W, "color")
            if (node.attribute(W, "val") !in setOf("clear", "nil") ||
                color != null && color != "auto" && !color.matches(Regex("[0-9A-Fa-f]{6}")))
                reject(node, "Unsupported run shading pattern or foreground color")
            validateCellFill(normalizedRunFill(node), { _, message -> reject(node, message.replace("cell", "run")) })
        }

        private fun normalizedRunFill(node: XmlElement): XmlElement = XmlElement(node.name, node.attributes.toMutableMap(),
            node.namespaces.toMutableMap(), node.children.toMutableList()).also {
            it.attributes[javax.xml.namespace.QName(W, "val")] = "clear"
            it.attributes[javax.xml.namespace.QName(W, "color")] = "auto"
        }

        fun validateTableShading(node: XmlElement, reject: (XmlElement, String) -> Nothing) =
            validateCellFill(node, reject, table = true)

        private fun hasExplicitCellFill(node: XmlElement): Boolean =
            node.attribute(W, "themeFill") == null && node.attribute(W, "fill")?.matches(Regex("[0-9A-Fa-f]{6}")) == true

        private fun validateCellFill(node: XmlElement, reject: (XmlElement, String) -> Nothing, table: Boolean = false) {
            val foreground = node.attribute(W, "color")
            val role = node.attribute(W, "themeFill")
            val foregroundTransforms = listOf("themeTint", "themeShade")
            // A clear cell pattern paints no foreground. Word can still save its cached theme color.
            val savedForeground = !table && node.attribute(W, "val") == "clear" && role in roles &&
                node.attribute(W, "themeColor") in roles && foreground?.matches(Regex("[0-9A-Fa-f]{6}")) == true &&
                foregroundTransforms.all { node.attribute(W, it)?.matches(Regex("[0-9A-Fa-f]{2}")) != false }
            val allowed = setOf("val", "color", "fill", "themeFill", "themeFillTint", "themeFillShade")
            if (node.name.namespaceURI != W || node.attributes.keys.any { it.namespaceURI != W ||
                    it.localPart !in allowed && !(savedForeground && it.localPart in foregroundTransforms + "themeColor") } ||
                node.elements().isNotEmpty() || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(node, "Invalid cell theme fill structure")
            // Word paints a plain explicit cell fill even when the clear pattern is omitted.
            if (!table && node.attributes.size == 1 && node.attribute(W, "fill")?.matches(Regex("[0-9A-Fa-f]{6}")) == true) return
            if (!table && node.attribute(W, "val") == "solid") {
                val cache = node.attribute(W, "fill")
                if (foreground?.matches(Regex("[0-9A-Fa-f]{6}")) != true ||
                    cache != null && cache != "auto" && !cache.matches(Regex("[0-9A-Fa-f]{6}")) ||
                    node.attributes.keys.any { it.localPart.startsWith("theme") })
                    reject(node, "Solid cell shading requires an explicit RGB foreground")
                return
            }
            if (!table && node.attribute(W, "val") in cellPercentages) {
                val background = node.attribute(W, "fill")
                val rgb = Regex("[0-9A-Fa-f]{6}")
                if (node.attributes.keys.any { it.localPart.startsWith("theme") } ||
                    listOf(foreground, background).any { it != null && it != "auto" && !rgb.matches(it) })
                    reject(node, "Percentage cell shading requires automatic or explicit RGB colors")
                return
            }
            // A clear pattern paints only the background. Keep explicit fill separate from
            // unqualified foreground combinations without a real color behind the cell.
            val qualifiedForeground = savedForeground || foreground == "auto" || (table || hasExplicitCellFill(node)) &&
                (foreground == null || foreground.matches(Regex("[0-9A-Fa-f]{6}")))
            if (node.attribute(W, "val") != "clear" || !qualifiedForeground)
                reject(node, if (table) "Unsupported table shading" else "Unsupported cell shading")
            if (role != null && role != "none" && role !in roles) reject(node, "Unsupported cell theme fill role")
            val cached = node.attribute(W, "fill")
            if (cached != null && cached != "auto" && !cached.matches(Regex("[0-9A-Fa-f]{6}"))) reject(node, "Invalid cached cell fill")
            for (name in listOf("themeFillTint", "themeFillShade")) node.attribute(W, name)?.let { value ->
                if (role == null || role == "none" || !value.matches(Regex("[0-9A-Fa-f]{2}"))) reject(node, "Invalid cell theme fill transform")
            }
        }

        private fun validateShape(node: XmlElement, reject: (XmlElement, String) -> Nothing) {
            if (node.attributes.keys.any { it.namespaceURI != W || it.localPart !in setOf("val", "themeColor", "themeTint", "themeShade") } ||
                node.elements().isNotEmpty() || node.children.filterIsInstance<XmlText>().any { it.text.isNotBlank() })
                reject(node, "Invalid run theme color structure")
            val role = node.attribute(W, "themeColor")
            if (role != null && role != "none" && role !in roles) reject(node, "Unsupported run theme color role")
            val cached = node.attribute(W, "val")
            if (cached != null && cached != "auto" && !cached.matches(Regex("[0-9A-Fa-f]{6}"))) reject(node, "Invalid cached run color")
            for (name in listOf("themeTint", "themeShade")) node.attribute(W, name)?.let { value ->
                if (role == null || role == "none" || !value.matches(Regex("[0-9A-Fa-f]{2}"))) reject(node, "Invalid run theme color transform")
            }
        }
    }
}
