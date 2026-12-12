package dev.nuaforma.pdf.adapters.pdfbox

import dev.nuaforma.pdf.*
import dev.nuaforma.pdf.internal.PageLayouter
import dev.nuaforma.pdf.internal.enSpace
import org.apache.fontbox.ttf.CmapTable
import org.apache.pdfbox.pdmodel.font.PDCIDFontType2
import org.apache.pdfbox.pdmodel.font.PDType0Font
import java.awt.Font
import java.awt.FontFormatException
import java.awt.font.FontRenderContext
import java.awt.font.TextAttribute
import java.awt.geom.AffineTransform
import java.io.IOException

/** Caller-font-only shaping. Faces, bounded caches, subset glyphs and Unicode maps belong to one render. */
internal class FontShaper(resources: List<PdfFont>, private val fonts: Map<String, PDType0Font>, private val control: PdfRenderControl) {
    data class Glyph(val id: Int, val x: Float, val y: Float, val logical: String)
    data class Shape(val glyphs: List<Glyph>, val advance: Float)
    private data class Key(val text: String, val font: String, val size: Float, val features: PdfFontFeatures, val characterSpacing: Float, val horizontalScale: Float)
    private val supplied = resources.associateBy { it.id }
    private val faces = mutableMapOf<String, Font>()
    private val cache = linkedMapOf<Key, Shape>()
    private var cachedCharacters = 0
    private val enabledFonts = mutableSetOf<String>()
    private val symbolAliases = mutableMapOf<String, Map<Char, Char>>()
    private val enSpaceFallbacks = mutableMapOf<String, Boolean>()
    private val renderContext = FontRenderContext(AffineTransform(), true, true)

    fun enabled(fontId: String): Boolean = fontId in enabledFonts

    fun fontInput(text: String, fontId: String): String {
        val input = if (enSpace in text && needsEnSpaceFallback(fontId)) text.replace(enSpace, ' ') else text
        if (input.none { it in ' '..'~' }) return input
        val aliases = symbolAliases.getOrPut(fontId) { loadSymbolAliases(fontId) }
        if (aliases.isEmpty() || input.none(aliases::containsKey)) return input
        return buildString(input.length) { input.forEach { append(aliases[it] ?: it) } }
    }

    fun needsEnSpaceFallback(fontId: String): Boolean = enSpaceFallbacks.getOrPut(fontId) {
        trueType(fontId).unicodeCmapLookup.getGlyphId(enSpace.code) == 0
    }

    fun missingEncoding(text: String, fontId: String): PdfRenderException {
        val face = font(fontId)
        val points = fontInput(text, fontId).codePoints().iterator()
        while (points.hasNext()) {
            control.checkActive()
            val point = points.nextInt()
            try {
                face.encode(Character.toString(point))
            } catch (_: IllegalArgumentException) {
                return missingGlyph(fontId, "encode", point)
            }
        }
        return missingGlyph(fontId, "encode")
    }

    private fun missingGlyph(fontId: String, operation: String, point: Int? = null): PdfRenderException {
        val detail = point?.takeIf { Character.getType(it) == Character.PRIVATE_USE.toInt() }
            ?.let { " U+" + it.toString(16).uppercase(java.util.Locale.ROOT) }.orEmpty()
        return PdfRenderException(PdfFailureCode.MISSING_GLYPH, "The supplied font cannot $operation requested text$detail", fontId)
    }

    private fun loadSymbolAliases(fontId: String): Map<Char, Char> {
        val font = font(fontId)
        val ttf = trueType(fontId)
        val symbol = ttf.cmap?.getSubtable(CmapTable.PLATFORM_WINDOWS, CmapTable.ENCODING_WIN_SYMBOL) ?: return emptyMap()
        val outlines = ttf.glyph ?: return emptyMap()
        val aliases = mutableMapOf<Char, Char>()
        for (value in ' '..'~') {
            control.checkActive()
            val alias = (value.code + 0xF000).toChar()
            val glyph = symbol.getGlyphId(alias.code)
            if (glyph !in 1 until ttf.numberOfGlyphs || ttf.unicodeCmapLookup.getGlyphId(alias.code) != glyph ||
                ttf.getAdvanceWidth(glyph) <= 0) continue
            val emptyGlyph = outlines.getGlyph(glyph)?.path?.bounds2D?.isEmpty ?: continue
            if (emptyGlyph != (value == ' ')) continue
            val ordinary = try { font.encode(value.toString()); true } catch (_: IllegalArgumentException) { false }
            if (!ordinary) aliases[value] = alias
        }
        return aliases
    }

    /** Already-qualified bidi text follows the writer's direct encoding without optional shaping. */
    fun inkShape(text: String, style: PdfTextStyle): Shape {
        control.checkActive()
        return if (style.fontFeatures.active) shape(text, style) else pairs(text, style)
    }

    fun shape(text: String, style: PdfTextStyle): Shape {
        control.checkActive()
        PageLayouter.requireSupportedText(text)
        if (text.isEmpty()) {
            font(style.fontId)
            return Shape(emptyList(), 0f)
        }
        val key = Key(text, style.fontId, style.size, style.fontFeatures, style.characterSpacing, style.horizontalScale)
        return cache[key] ?: try {
            val natural = if (style.fontFeatures.kerning == PdfKerning.OPENTYPE || style.fontFeatures.standardLigatures)
                openType(text, style) else pairs(text, style)
            val scaled = if (style.horizontalScale == 1f) natural else horizontallyScaled(natural, style)
            val result = if (style.characterSpacing == 0f) scaled else tracked(scaled, style.characterSpacing)
            val glyphCount = trueType(style.fontId).numberOfGlyphs
            if (!result.advance.isFinite() || result.advance < 0 || glyphCount !in 1..65535 ||
                result.glyphs.any { !it.x.isFinite() || !it.y.isFinite() || it.id !in 1 until glyphCount })
                fail(PdfFailureCode.INVALID_RESOURCE, "Invalid shaped font metrics or missing glyph")
            if (style.fontFeatures.active) enabledFonts += style.fontId
            remember(key, result)
            result
        } catch (_: IOException) { fail(PdfFailureCode.INVALID_RESOURCE, "Cannot read supplied font layout data") }
        catch (_: FontFormatException) { fail(PdfFailureCode.INVALID_RESOURCE, "Cannot shape the supplied TrueType font") }
    }

    private fun tracked(shape: Shape, spacing: Float): Shape {
        if (shape.glyphs.any { it.logical.codePointCount(0, it.logical.length) != 1 })
            fail(PdfFailureCode.UNSUPPORTED_TEXT, "Character spacing with complex or ligature clusters is not qualified")
        val glyphs = shape.glyphs.mapIndexed { index, glyph -> glyph.copy(x = glyph.x + index * spacing) }
        val advance = shape.advance + glyphs.size * spacing
        if (glyphs.zipWithNext().any { (before, after) -> after.x < before.x } || (glyphs.lastOrNull()?.x ?: 0f) > advance)
            fail(PdfFailureCode.UNSUPPORTED_TEXT, "Character spacing reverses glyph advances")
        return Shape(glyphs, advance)
    }

    private fun horizontallyScaled(shape: Shape, style: PdfTextStyle): Shape {
        val face = trueType(style.fontId)
        var naturalAdvance = 0f
        val glyphs = shape.glyphs.map { glyph ->
            val x = glyph.x + naturalAdvance * (style.horizontalScale - 1f)
            naturalAdvance += face.getAdvanceWidth(glyph.id) * style.size / face.unitsPerEm
            glyph.copy(x = x)
        }
        return Shape(glyphs, shape.advance + naturalAdvance * (style.horizontalScale - 1f))
    }

    private fun remember(key: Key, shape: Shape) {
        while (cache.isNotEmpty() && (cache.size >= 2048 || cachedCharacters + key.text.length > 100_000)) {
            val first = cache.keys.first()
            cachedCharacters -= first.text.length
            cache.remove(first)
        }
        if (key.text.length <= 100_000) {
            cache[key] = shape
            cachedCharacters += key.text.length
        }
    }

    private fun font(id: String) = fonts[id] ?: fail(PdfFailureCode.FONT_UNAVAILABLE, "Referenced font is not supplied")

    private fun trueType(id: String) = (font(id).descendantFont as PDCIDFontType2).trueTypeFont

    private fun glyphId(font: PDType0Font, fontId: String, text: String): Int {
        val code = try { font.encode(text) } catch (_: IllegalArgumentException) {
            throw missingGlyph(fontId, "encode", text.codePointAt(0))
        }
        if (code.size != 2) fail(PdfFailureCode.INVALID_RESOURCE, "Unsupported shaped font encoding")
        return ((code[0].toInt() and 255) shl 8) or (code[1].toInt() and 255)
    }

    private fun pairs(text: String, style: PdfTextStyle): Shape {
        val font = font(style.fontId)
        val ttf = trueType(style.fontId)
        val scale = style.size / ttf.unitsPerEm
        val kern = if (style.fontFeatures.kerning == PdfKerning.PAIRS) ttf.kerning?.horizontalKerningSubtable else null
        var x = 0f
        var previous: Int? = null
        val input = fontInput(text, style.fontId)
        val printed = input.codePoints().iterator()
        val glyphs = text.codePoints().toArray().map { point ->
            control.checkActive()
            val logical = Character.toString(point)
            val actual = printed.nextInt()
            val gid = glyphId(font, style.fontId, Character.toString(actual))
            previous?.let { x += (kern?.getKerning(it, gid) ?: 0) * scale }
            val advance = if (point == enSpace.code && actual != point) style.size / 2f else ttf.getAdvanceWidth(gid) * scale
            Glyph(gid, x, 0f, logical).also { x += advance; previous = gid }
        }
        return Shape(glyphs, x)
    }

    private fun openType(text: String, style: PdfTextStyle): Shape {
        val base = faces.getOrPut(style.fontId) {
            val resource = supplied[style.fontId] ?: fail(PdfFailureCode.FONT_UNAVAILABLE, "Referenced font is not supplied")
            resource.bytes().inputStream().use { Font.createFont(Font.TRUETYPE_FONT, it) }
        }
        val face = base.deriveFont(mapOf(TextAttribute.SIZE to style.size,
            TextAttribute.KERNING to if (style.fontFeatures.kerning == PdfKerning.OPENTYPE) TextAttribute.KERNING_ON else 0,
            TextAttribute.LIGATURES to if (style.fontFeatures.standardLigatures) TextAttribute.LIGATURES_ON else 0))
        val chars = fontInput(text, style.fontId).toCharArray()
        val vector = face.layoutGlyphVector(renderContext, chars, 0, chars.size, Font.LAYOUT_LEFT_TO_RIGHT)
        val indices = vector.getGlyphCharIndices(0, vector.numGlyphs, null)
        if (indices.distinct().size != indices.size || indices.firstOrNull() != 0 || indices.any { it !in chars.indices } ||
            !indices.toList().zipWithNext().all { (a, b) -> a < b })
            fail(PdfFailureCode.UNSUPPORTED_TEXT, "Font features require unsupported glyph reordering or complex clusters")
        val ttf = trueType(style.fontId)
        val kern = if (style.fontFeatures.kerning == PdfKerning.PAIRS) ttf.kerning?.horizontalKerningSubtable else null
        var adjustment = 0f
        var previous: Int? = null
        val glyphs = indices.mapIndexed { index, start ->
            control.checkActive()
            val gid = vector.getGlyphCode(index)
            if (gid == face.missingGlyphCode)
                throw missingGlyph(style.fontId, "shape", text.codePointAt(start))
            previous?.let { adjustment += (kern?.getKerning(it, gid) ?: 0) * style.size / ttf.unitsPerEm }
            previous = gid
            val position = vector.getGlyphPosition(index)
            Glyph(gid, position.x.toFloat() + adjustment, position.y.toFloat(), text.substring(start, indices.getOrNull(index + 1) ?: text.length))
        }
        return Shape(glyphs, vector.getGlyphPosition(vector.numGlyphs).x.toFloat() + adjustment)
    }

    private fun fail(code: PdfFailureCode, message: String): Nothing = throw PdfRenderException(code, message)

}
