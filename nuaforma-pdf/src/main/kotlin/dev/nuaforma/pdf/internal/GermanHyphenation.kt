package dev.nuaforma.pdf.internal

import java.util.Locale

/** TeX German reformed-spelling patterns. The original source includes its MIT notice. */
internal object GermanHyphenation {
    private class Node {
        val children = mutableMapOf<Char, Node>()
        var weights = ByteArray(0)
    }

    private val alphabet = "abcdefghijklmnopqrstuvwxyzßàáâäçèéêëíïñóôöü"
    private val dictionary by lazy {
        val root = Node()
        checkNotNull(javaClass.getResourceAsStream("/hyphenation/hyph-de-1996.tex")).bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.map { it.substringBefore('%').trim() }
                .dropWhile { it != "\\patterns{" }.drop(1).takeWhile { it != "}" }
                .filter(String::isNotEmpty).forEach { line ->
                    for (pattern in line.split(' ').filter(String::isNotEmpty)) {
                        var node = root
                        val weights = ByteArray(pattern.length + 1)
                        var letter = 0
                        for (symbol in pattern) {
                            if (symbol in '0'..'9') weights[letter] = (symbol - '0').toByte()
                            else {
                                node = node.children.getOrPut(symbol) { Node() }
                                letter++
                            }
                        }
                        node.weights = weights.copyOf(letter + 1)
                    }
                }
        }
        check(root.children.isNotEmpty())
        root
    }

    fun breaks(word: String, allowCapitals: Boolean): List<Int> {
        if (word.length !in 5..120 || !allowCapitals && word.all { it.isUpperCase() }) return emptyList()
        val lower = word.lowercase(Locale.ROOT)
        if (lower.length != word.length || !lower.all { it in alphabet }) return emptyList()
        val padded = ".$lower."
        val values = ByteArray(padded.length + 1)
        for (start in padded.indices) {
            var current = dictionary
            for (end in start until padded.length) {
                current = current.children[padded[end]] ?: break
                for ((offset, weight) in current.weights.withIndex()) {
                    if (weight > values[start + offset]) values[start + offset] = weight
                }
            }
        }
        return (2..word.length - 2).filter { values[it + 1].toInt() and 1 == 1 }
    }
}
