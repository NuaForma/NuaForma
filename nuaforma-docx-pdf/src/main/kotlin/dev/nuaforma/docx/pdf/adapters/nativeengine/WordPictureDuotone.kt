package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.contracts.GenerationContext
import dev.nuaforma.docx.DocxImages
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.PdfColor

internal data class WordPictureDuotone(val shadow: PdfColor, val highlight: PdfColor) {

    fun apply(source: ByteArray, context: GenerationContext): ByteArray {
        fun mix(dark: Int, light: Int, weight: Int) = (dark * (255 - weight) + light * weight + 127) / 255
        val ramp = IntArray(256) { gray ->
            (mix(shadow.red, highlight.red, gray) shl 16) or
                (mix(shadow.green, highlight.green, gray) shl 8) or mix(shadow.blue, highlight.blue, gray)
        }
        return DocxImages.recolor(source, context) { rgb ->
            // Office interpolates using the source pixel's luminance, with the original alpha unchanged.
            val red = rgb ushr 16
            val green = rgb ushr 8 and 255
            val blue = rgb and 255
            ramp[(2126 * red + 7152 * green + 722 * blue) / 10_000]
        }
    }

    companion object {
        private const val A = "http://schemas.openxmlformats.org/drawingml/2006/main"
        private val rgbHex = Regex("[0-9A-Fa-f]{6}")

        fun read(blip: XmlElement, theme: WordThemeColors, reject: (XmlElement, String) -> Nothing): WordPictureDuotone? {
            val effects = blip.elements().filter { it.name.namespaceURI == A && it.name.localPart in setOf("duotone", "grayscl") }
            if (effects.isEmpty()) return null
            if (effects.size != 1 || blip.elements().size != 1)
                reject(effects.getOrElse(1) { effects.first() }, "Picture color effects cannot be combined with other image effects")
            val effect = effects.single()
            val colors = effect.elements()
            if (effect.name.localPart == "grayscl") {
                if (colors.isNotEmpty() || effect.attributes.isNotEmpty() || !plain(effect))
                    reject(effect, "Picture grayscale requires an empty effect")
                return WordPictureDuotone(PdfColor(0, 0, 0), PdfColor(255, 255, 255))
            }
            if (colors.size != 2 || effect.attributes.isNotEmpty() || !plain(effect))
                reject(effect, "Picture duotone requires two color endpoints")
            return WordPictureDuotone(color(colors[0], theme, reject), color(colors[1], theme, reject))
        }

        private fun color(node: XmlElement, theme: WordThemeColors, reject: (XmlElement, String) -> Nothing): PdfColor {
            val value = node.attribute("", "val")
            if (node.name.namespaceURI != A || value == null || node.attributes.size != 1 || !plain(node))
                reject(node, "Invalid picture duotone color endpoint")
            val base = when (node.name.localPart) {
                "srgbClr" -> {
                    if (!value.matches(rgbHex)) reject(node, "Invalid picture duotone sRGB color")
                    val rgb = value.toInt(16)
                    PdfColor(rgb ushr 16, rgb ushr 8 and 255, rgb and 255)
                }
                "prstClr" -> when (value) {
                    "black" -> PdfColor(0, 0, 0)
                    "white" -> PdfColor(255, 255, 255)
                    else -> reject(node, "Unsupported picture duotone preset color")
                }
                "schemeClr" -> {
                    val slot = WordThemeColors.drawingSlot(value) ?: reject(node, "Unsupported picture duotone theme color")
                    theme.drawingColor(node, slot, 100_000, 0)
                }
                else -> reject(node, "Unsupported picture duotone color model")
            }
            val transforms = node.elements()
            val order = transforms.map { it.name.localPart }
            if (order !in listOf(emptyList(), listOf("tint"), listOf("satMod"), listOf("tint", "satMod")))
                reject(node, "Unsupported picture duotone color transform sequence")
            fun percentage(name: String, bound: Int): Int {
                val part = transforms.singleOrNull { it.name.localPart == name } ?: return 100_000
                val amount = part.attribute("", "val")?.toIntOrNull()
                if (part.name.namespaceURI != A || part.attributes.size != 1 || part.elements().isNotEmpty() ||
                    !plain(part) || amount == null || amount !in 0..bound)
                    reject(part, "Invalid picture duotone color transform percentage")
                return amount
            }
            return theme.pictureEffectColor(base, percentage("tint", 100_000), percentage("satMod", 400_000))
        }

        private fun plain(node: XmlElement) = node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }
    }
}
