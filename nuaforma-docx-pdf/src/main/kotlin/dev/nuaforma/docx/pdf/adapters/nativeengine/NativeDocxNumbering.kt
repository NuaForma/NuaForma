package dev.nuaforma.docx.pdf.adapters.nativeengine

import dev.nuaforma.docx.pdf.adapters.ooxml.XmlElement
import dev.nuaforma.docx.pdf.adapters.ooxml.XmlText
import dev.nuaforma.pdf.*
import java.util.Collections
import java.util.IdentityHashMap

/** Source order owns counters; unused validated definitions do not require render qualification. */
internal class NativeDocxNumbering(
    root: XmlElement?,
    body: XmlElement,
    private val focus: (XmlElement) -> Unit = {},
    private val isNumberingStyle: (String) -> Boolean = { false },
    private val styleNumberingInstance: (String) -> String? = { null },
    capturePositions: Boolean = false,
    unusedSectionMarks: Set<XmlElement> = emptySet(),
    private val pictureBullets: Set<Int> = emptySet(),
    styles: (XmlElement) -> List<XmlElement>,
) {
    data class Entry(val level: XmlElement, val value: PdfListValue, val alignment: PdfAlignment, val suffix: PdfListSuffix)
    private data class AbstractList(val levels: List<XmlElement>, val restartAfterSection: Boolean, val styleLink: XmlElement?)
    private data class Instance(
        val levels: List<XmlElement>, val abstractId: String, val starts: Map<Int, Int>,
        val restartAfterSection: Boolean, val styleLink: XmlElement?,
    )
    private data class Story(val frame: Boolean, val section: Int? = null)
    private data class NumberPosition(val story: Story, val list: PdfListPosition)
    private val entries = IdentityHashMap<XmlElement, Entry>()
    private val positions = IdentityHashMap<XmlElement, NumberPosition>()
    private val inheritedLevelHints = Collections.newSetFromMap(IdentityHashMap<XmlElement, Boolean>())
    private val placeholders = Regex("%([1-9])")

    fun entry(p: XmlElement) = entries[p]

    fun hasInheritedLevelHint(paragraph: XmlElement): Boolean = paragraph in inheritedLevelHints

    fun alias(source: XmlElement, copy: XmlElement) {
        entries[source]?.let { entries[copy] = it }
        positions[source]?.let { positions[copy] = it }
        if (source in inheritedLevelHints) inheritedLevelHints += copy
    }

    fun referenceNumber(source: XmlElement, target: XmlElement, policy: NativeDocxFields.ReferenceNumber): String {
        val targetPosition = positions[target] ?: return "0"
        val list = targetPosition.list
        require(list.definition.levels[list.value.level].format != PdfNumberFormat.NONE) {
            "Paragraph-number reference to an unnumbered list level is not qualified"
        }
        if (list.value.ordinal == null) return "0"
        if (policy == NativeDocxFields.ReferenceNumber.CURRENT_LEVEL) return list.value.text.trimEnd('.')
        val current = positions[source]
        val sameList = current != null && current.story == targetPosition.story && current.list.value.instanceId == list.value.instanceId
        val relativeStart = if (policy == NativeDocxFields.ReferenceNumber.RELATIVE && sameList) {
            requireNotNull(current).list.ordinals.zip(list.ordinals.dropLast(1)).takeWhile { (a, b) -> a == b }.size
        } else 0
        val fragments = mutableListOf<String>()
        var level = list.value.level
        while (level >= relativeStart) {
            val rule = list.definition.levels[level]
            require(rule.format != PdfNumberFormat.NONE || rule.pattern.isEmpty()) {
                "Paragraph-number reference with a literal unnumbered ancestor is not qualified"
            }
            val first = placeholders.findAll(rule.pattern).minOfOrNull { it.groupValues[1].toInt() - 1 }
                ?: level.takeIf { rule.format == PdfNumberFormat.NONE }
                ?: throw IllegalArgumentException("Paragraph-number references require numeric list placeholders")
            require(first in 0..level) { "Invalid paragraph-number reference level" }
            fragments += list.labelAt(level).let { if (level == list.value.level) it.trimEnd('.') else it }
            level = first - 1
        }
        return fragments.asReversed().joinToString("").also {
            require(it.length in 1..256) { "Paragraph-number reference label exceeds bounds" }
        }
    }

    init {
        val instances = if (root == null) emptyMap() else parse(root)
        val levelStyles = instances.values.flatMap { instance -> instance.levels.mapNotNull { it.one("pStyle")?.value("val") } }.toSet()
        val selected = linkedMapOf<Story, MutableList<Pair<XmlElement, PdfListStep>>>()
        val startedOverrides = mutableSetOf<Triple<Story, String, Int>>()
        var selectedCount = 0
        val frames = body.descendants().filter { it.name.namespaceURI == W && it.name.localPart == "txbxContent" }.flatMap { it.descendants() }.toSet()
        val drawingFrames = if (frames.isEmpty()) emptySet() else body.descendants()
            .filter { it.name.namespaceURI == WPS && it.name.localPart == "wsp" }
            .flatMap { it.descendants() }.filter { it in frames }.toSet()
        for ((p, section) in paragraphsInSections(body)) {
            focus(p)
            val chain = styles(p)
            var id: String? = null
            var inheritedLevel: Int? = null
            for (style in chain) style.one("pPr")?.one("numPr")?.let {
                val properties = numProperties(it)
                id = properties.first ?: id
                inheritedLevel = properties.second ?: inheritedLevel
            }
            val direct = p.one("pPr")?.one("numPr")?.let(::numProperties)
            // A blank continuous column boundary has no printed list item and cannot advance its counter.
            if (p in unusedSectionMarks) continue
            id = direct?.first ?: id
            focus(p)
            if (id == "0") continue
            if (id == null) {
                require(direct?.second == null) { "List level without an instance" }
                // A level saved on an otherwise unbound paragraph style does not start a list.
                if (inheritedLevel != null && p !in frames && chain.none { it.value("styleId") in levelStyles })
                    inheritedLevelHints += p
                continue
            }
            val inFrame = p in frames
            require(!inFrame || p in drawingFrames) { "Numbering in legacy text frames is outside the qualified source profile" }
            val instance = requireNotNull(instances[id]) { "Unknown numbering instance" }
            instance.styleLink?.let { link ->
                focus(link)
                throw IllegalArgumentException("Active numbering style links are outside the qualified profile")
            }
            val level = direct?.second ?: inheritedLevel ?: 0
            require(level in instance.levels.indices) { "Unknown numbering level" }
            require(selectedCount++ < 2_000) { "Source list step budget exceeded" }
            val storyKey = Story(inFrame, section.takeIf { !inFrame && instance.restartAfterSection })
            val restart = level in instance.starts && startedOverrides.add(Triple(storyKey, id, level))
            selected.getOrPut(storyKey) { mutableListOf() } += p to PdfListStep(id, level, restart)
        }
        // Drawing text boxes retain an independent numbering story. Only marked lists get a new counter per section.
        for ((key, story) in selected) {
            val definitions = story.groupBy { it.second.instanceId }.map { (id, items) ->
                val instance = instances.getValue(id)
                val deepestUsedLevel = items.maxOf { it.second.level }
                val levels = instance.levels.mapIndexed { index, level ->
                    rule(level, instance.starts[index], index > deepestUsedLevel)
                }
                PdfListDefinition(id, levels, "sequence_${instance.abstractId}")
            }
            val values = resolve(definitions, story, root ?: body, key.takeIf { capturePositions })
            story.zip(values).forEach { (pair, value) ->
                val level = instances.getValue(pair.second.instanceId).levels[pair.second.level]
                focus(level)
                val alignment = when (level.one("lvlJc")?.value("val") ?: "left") {
                    "left" -> PdfAlignment.LEFT; "center" -> PdfAlignment.CENTER; "right" -> PdfAlignment.RIGHT
                    else -> throw IllegalArgumentException("Unsupported numbering alignment")
                }
                val suffix = when (level.one("suff")?.value("val") ?: "tab") {
                    "tab" -> PdfListSuffix.TAB; "space" -> PdfListSuffix.SPACE; "nothing" -> PdfListSuffix.NOTHING
                    else -> throw IllegalArgumentException("Unsupported numbering suffix")
                }
                entries[pair.first] = Entry(level, value, alignment, suffix)
            }
        }
    }

    private fun endsSection(block: XmlElement): Boolean = block.name.namespaceURI == W && block.name.localPart == "p" &&
        block.one("pPr")?.one("sectPr") != null

    private fun paragraphsInSections(body: XmlElement): Sequence<Pair<XmlElement, Int>> = sequence {
        var section = 0
        for (block in body.elements()) {
            for (paragraph in block.descendants().filter { it.name.namespaceURI == W && it.name.localPart == "p" }) {
                yield(paragraph to section)
            }
            if (endsSection(block)) section++
        }
    }

    private fun resolve(definitions: List<PdfListDefinition>, selected: List<Pair<XmlElement, PdfListStep>>, root: XmlElement,
        story: Story?): List<PdfListValue> {
        val steps = selected.map { it.second }
        try {
            if (story == null) return PdfNumbering.resolve(definitions, steps)
            val resolved = PdfNumbering.resolvePositions(definitions, steps)
            for ((index, position) in resolved.withIndex()) positions[selected[index].first] = NumberPosition(story, position)
            return resolved.map { it.value }
        }
        catch (error: IllegalArgumentException) {
            focus(root)
            PdfNumbering.resolve(definitions, emptyList())
            if (steps.isEmpty()) throw error
            var low = 1
            var high = steps.size
            while (low < high) {
                val mid = (low + high) / 2
                focus(selected[mid - 1].first)
                try { PdfNumbering.resolve(definitions, steps.take(mid)); low = mid + 1 }
                catch (_: IllegalArgumentException) { high = mid }
            }
            focus(selected[low - 1].first)
            throw error
        }
    }

    private fun parse(root: XmlElement): Map<String, Instance> {
        focus(root)
        require(root.name.namespaceURI == W && root.name.localPart == "numbering") { "Invalid numbering root" }
        children(root, setOf("abstractNum", "num")); attrs(root, emptySet())
        val abstracts = linkedMapOf<String, AbstractList>()
        val nums = root.elements().filter { it.name.localPart == "num" }
        require(nums.size <= 128) { "Numbering instance budget exceeded" }
        for (abstract in root.elements().filter { it.name.localPart == "abstractNum" }) {
            attrs(abstract, setOf("abstractNumId"), allowSectionRestart = true)
            children(abstract, setOf("nsid", "tmpl", "multiLevelType", "lvl", "numStyleLink"))
            val restart = when (abstract.attribute(WORD_2012, "restartNumberingAfterBreak")) {
                null, "0", "false", "off" -> false
                "1", "true", "on" -> true
                else -> throw IllegalArgumentException("Invalid section numbering restart")
            }
            require(abstracts.size < 128) { "Abstract numbering budget exceeded" }
            for (meta in abstract.elements().filter { it.name.localPart != "lvl" }) { attrs(meta, setOf("val")); require(meta.elements().isEmpty()) }
            abstract.one("multiLevelType")?.let { require(it.value("val") in setOf("singleLevel", "multilevel", "hybridMultilevel")) }
            val levels = abstract.elements().filter { it.name.localPart == "lvl" }.sortedBy { integer(it.value("ilvl")) }
            val styleLink = abstract.one("numStyleLink")
            if (styleLink != null) {
                focus(styleLink)
                val name = styleLink.value("val")
                require(name != null && name.isNotBlank() && name.length <= 253 && isNumberingStyle(name)) { "Unknown numbering style link" }
                require(levels.isEmpty()) { "Numbering style links with explicit levels are outside the qualified profile" }
            } else {
                require(levels.size in 1..9 && levels.withIndex().all { (index, level) -> integer(level.value("ilvl")) == index }) {
                    "Noncontiguous numbering levels"
                }
            }
            levels.forEach(::validateLevel)
            focus(abstract)
            require(abstracts.put(id(abstract.value("abstractNumId")), AbstractList(levels, restart, styleLink)) == null) { "Duplicate abstract numbering" }
        }
        val result = linkedMapOf<String, Instance>()
        val sourceInstances = nums.groupBy { instance ->
            focus(instance)
            id(instance.value("numId"))
        }
        for (num in nums) {
            attrs(num, setOf("numId")); children(num, setOf("abstractNumId", "lvlOverride"))
            val identifier = id(num.value("numId")); require(identifier != "0") { "Reserved numbering instance" }
            val reference = requireNotNull(num.one("abstractNumId")); attrs(reference, setOf("val"))
            val abstractId = id(reference.value("val"))
            val definition = requireNotNull(abstracts[abstractId]) { "Unknown abstract numbering" }
            val linkedDefinition = definition.styleLink?.let { link ->
                focus(link)
                requireNotNull(link.value("val")).let(styleNumberingInstance)?.let { targetId ->
                    val target = sourceInstances[id(targetId)]?.singleOrNull()
                    require(target != null && target.elements().none { it.name.localPart == "lvlOverride" }) {
                        "Numbering style links require one unoverridden target instance"
                    }
                    val targetDefinition = target.one("abstractNumId")?.let { abstracts[id(it.value("val"))] }
                    require(targetDefinition != null && targetDefinition.styleLink == null) {
                        "Numbering style links require a direct list definition"
                    }
                    targetDefinition
                }
            }
            val levels = (linkedDefinition ?: definition).levels.toMutableList()
            val starts = mutableMapOf<Int, Int>()
            val seen = mutableSetOf<Int>()
            for (override in num.elements().filter { it.name.localPart == "lvlOverride" }) {
                attrs(override, setOf("ilvl")); children(override, setOf("startOverride", "lvl"))
                val index = integer(override.value("ilvl")); require(index in levels.indices && seen.add(index)) { "Invalid level override" }
                val replacement = override.one("lvl")
                replacement?.let { level ->
                    validateLevel(level)
                    require(integer(level.value("ilvl")) == index) { "Mismatched full level override" }
                    levels[index] = level
                }
                override.one("startOverride")?.let { start ->
                    attrs(start, setOf("val")); children(start, emptySet())
                    val explicitRestart = integer(start.value("val"))
                    // Word uses the start in a complete replacement level when the file stores both values.
                    starts[index] = replacement?.one("start")?.let { integer(it.value("val")) } ?: explicitRestart
                }
            }
            focus(num)
            val styleLink = definition.styleLink.takeIf { linkedDefinition == null }
            val restart = definition.restartAfterSection || linkedDefinition?.restartAfterSection == true
            require(result.put(identifier, Instance(levels.toList(), abstractId, starts.toMap(), restart, styleLink)) == null) { "Duplicate numbering instance" }
        }
        return result
    }

    private fun validateLevel(level: XmlElement) {
        attrs(level, setOf("ilvl")); children(level, setOf("start", "numFmt", "lvlText", "lvlRestart", "isLgl", "pStyle", "suff", "lvlJc", "pPr", "rPr", "legacy", "lvlPicBulletId"))
        for (leaf in level.elements().filter { it.name.localPart !in setOf("pPr", "rPr", "legacy") }) { attrs(leaf, setOf("val")); children(leaf, emptySet()) }
        focus(level)
        // Word can store gallery formats that are never used by a visible list. Active formats are checked by rule().
        require(level.one("numFmt")?.value("val") in setOf(null, "none", "decimal", "decimalZero", "lowerLetter",
                "upperLetter", "lowerRoman", "upperRoman", "bullet", "ideographDigital", "ordinal", "hebrew1", "hebrew2",
                "chosung", "aiueoFullWidth", "decimalEnclosedCircle", "decimalFullWidth", "ideographTraditional")) {
            "Unsupported numbering format"
        }
        level.one("lvlText")?.let { text ->
            require(requireNotNull(text.value("val")) { "Missing list pattern value" }.length <= 128) { "Invalid list pattern" }
        }
        level.one("start")?.let { integer(it.value("val")) }
        level.one("lvlRestart")?.let { require(integer(it.value("val")) <= integer(level.value("ilvl"))) { "Restart ancestor outside the qualified subset" } }
        level.one("isLgl")?.let { flag(it) }
        level.one("lvlJc")?.let { require(it.value("val") in setOf("left", "center", "right")) { "Unsupported numbering alignment" } }
        level.one("suff")?.let { require(it.value("val") in setOf("tab", "space", "nothing")) { "Unsupported numbering suffix" } }
        level.one("legacy")?.let { legacy ->
            attrs(legacy, setOf("legacy", "legacySpace", "legacyIndent")); children(legacy, emptySet())
            flag(legacy, "legacy")
            legacy.value("legacySpace")?.let(::integer)
            legacy.value("legacyIndent")?.let { require(it.toIntOrNull() in -1_000_000..1_000_000) { "Invalid legacy numbering indentation" } }
        }
    }

    private fun rule(level: XmlElement, start: Int?, unusedChildLevel: Boolean): PdfListLevel {
        focus(level)
        val sourceFormat = level.one("numFmt")?.value("val") ?: "decimal"
        val restart = level.one("lvlRestart")?.let { integer(it.value("val")) }?.minus(1)
        val firstCounter = start ?: level.one("start")?.let { integer(it.value("val")) } ?: 0
        // A deeper gallery format cannot appear in the visible label or a paragraph-number reference.
        if (unusedChildLevel && sourceFormat == "ideographTraditional")
            return PdfListLevel(PdfNumberFormat.NONE, "", firstCounter, restart)
        val picture = level.one("lvlPicBulletId")
        require(picture == null || picture.value("val")?.toIntOrNull() in pictureBullets &&
            level.one("numFmt")?.value("val") == "bullet") { "Visible picture bullets are outside the qualified profile" }
        require(level.one("legacy")?.let { flag(it, "legacy") } != true) { "Visible legacy list geometry is outside the qualified profile" }
        val format = when (sourceFormat) {
            "decimal" -> PdfNumberFormat.DECIMAL; "decimalZero" -> PdfNumberFormat.DECIMAL_ZERO
            "lowerLetter" -> PdfNumberFormat.LOWER_LETTER; "upperLetter" -> PdfNumberFormat.UPPER_LETTER
            "lowerRoman" -> PdfNumberFormat.LOWER_ROMAN; "upperRoman" -> PdfNumberFormat.UPPER_ROMAN; "bullet" -> PdfNumberFormat.BULLET
            "hebrew1" -> PdfNumberFormat.HEBREW_NUMERAL
            "none" -> PdfNumberFormat.NONE
            else -> throw IllegalArgumentException("Unsupported numbering format")
        }
        val legal = level.one("isLgl")?.let { flag(it) } ?: false
        val pattern = level.one("lvlText")?.value("val") ?: if (format == PdfNumberFormat.NONE) ""
            else throw IllegalArgumentException("Missing visible list pattern")
        val fonts = level.one("rPr")?.one("rFonts")
        // Word displays this legacy Times New Roman marker as a printable bullet.
        val visiblePattern = if (picture != null) "\u2022" else if (format == PdfNumberFormat.BULLET && pattern == "\u007f" &&
            fonts != null && fonts.value("ascii").equals("Times New Roman", ignoreCase = true) &&
            fonts.value("hAnsi").equals("Times New Roman", ignoreCase = true) &&
            fonts.value("asciiTheme") == null && fonts.value("hAnsiTheme") == null
        ) "\u2022" else pattern
        return PdfListLevel(format, visiblePattern, firstCounter, restart, legal)
    }

    private fun numProperties(node: XmlElement): Pair<String?, Int?> {
        attrs(node, emptySet()); children(node, setOf("numId", "ilvl")); require(node.elements().isNotEmpty()) { "Empty numbering reference" }
        node.elements().forEach { attrs(it, setOf("val")); require(it.elements().isEmpty()) }
        return node.one("numId")?.let { id(it.value("val")) } to node.one("ilvl")?.let { integer(it.value("val")) }
    }

    private fun flag(node: XmlElement, name: String = "val"): Boolean {
        focus(node)
        return when (node.value(name)) {
            null -> name == "val"
            "1", "true", "on" -> true; "0", "false", "off" -> false
            else -> throw IllegalArgumentException("Invalid numbering toggle")
        }
    }

    private fun integer(value: String?) = requireNotNull(value?.toIntOrNull()?.takeIf { it in 0..1_000_000 }) { "Invalid numbering integer" }

    private fun id(value: String?) = integer(value).toString()

    private fun attrs(node: XmlElement, allowed: Set<String>, allowSectionRestart: Boolean = false) {
        focus(node)
        require(node.attributes.keys.all {
            it.namespaceURI == W && it.localPart in allowed ||
                allowSectionRestart && it.namespaceURI == WORD_2012 && it.localPart == "restartNumberingAfterBreak"
        }) { "Unsupported numbering attribute" }
    }

    private fun children(node: XmlElement, allowed: Set<String>) {
        focus(node)
        val unsupported = node.elements().firstOrNull { it.name.namespaceURI != W || it.name.localPart !in allowed }
        if (unsupported != null) {
            focus(unsupported)
            throw IllegalArgumentException("Unsupported numbering feature")
        }
        require(node.children.filterIsInstance<XmlText>().all { it.text.isBlank() }) { "Unexpected numbering text" }
        val duplicate = node.elements().groupBy { it.name.localPart }.values.firstOrNull {
            it.first().name.localPart !in setOf("abstractNum", "num", "lvl", "lvlOverride") && it.size > 1
        }
        if (duplicate != null) {
            focus(duplicate[1])
            throw IllegalArgumentException("Duplicate numbering property")
        }
    }

    private fun XmlElement.one(name: String) = elements().singleOrNull { it.name.namespaceURI == W && it.name.localPart == name }

    private fun XmlElement.value(name: String) = attribute(W, name)

    private companion object {
        const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
        const val WORD_2012 = "http://schemas.microsoft.com/office/word/2012/wordml"
        const val WPS = "http://schemas.microsoft.com/office/word/2010/wordprocessingShape"
    }

}
