package dev.nuaforma.pdf.internal

import java.io.ByteArrayOutputStream

/** Bounded baseline JFIF whose three components use the standard YCbCr interpretation. */
internal class OpaqueJfif private constructor(val bytes: ByteArray, val dimensions: Dimensions) {
    data class Dimensions(val width: Int, val height: Int)
    companion object {
        fun read(source: ByteArray): OpaqueJfif {
            fun unsigned(at: Int): Int = source[at].toInt() and 255
            fun word(at: Int): Int = unsigned(at) * 256 + unsigned(at + 1)
            fun check(valid: Boolean) = require(valid) { "Unsupported baseline RGB JPEG" }

            check(source.size in 24..4_194_304 && word(0) == 0xFFD8)
            val stored = ByteArrayOutputStream(source.size)
            stored.write(source, 0, 2)
            var offset = 2
            var jfif = false
            var width = 0
            var height = 0
            while (offset < source.size) {
                val start = offset
                check(unsigned(offset++) == 255)
                while (offset < source.size && unsigned(offset) == 255) offset++
                check(offset + 2 < source.size)
                val marker = unsigned(offset++)
                val length = word(offset)
                check(length >= 2 && length <= source.size - offset)
                val payload = offset + 2
                val end = offset + length
                val keep = when (marker) {
                    0xE0 -> {
                        check(!jfif && start == 2 && length == 16 &&
                            String(source, payload, 5, Charsets.US_ASCII) == "JFIF\u0000" &&
                            unsigned(payload + 5) == 1 && unsigned(payload + 7) in 0..2 &&
                            unsigned(payload + 12) == 0 && unsigned(payload + 13) == 0)
                        jfif = true
                        true
                    }
                    0xE1, 0xED, 0xFE -> false
                    0xDB, 0xC4, 0xDD -> true
                    0xC0 -> {
                        check(width == 0 && length == 17 && unsigned(payload) == 8 && unsigned(payload + 5) == 3 &&
                            (0..2).all { unsigned(payload + 6 + 3 * it) == it + 1 })
                        height = word(payload + 1)
                        width = word(payload + 3)
                        check(width in 1..8192 && height in 1..8192 && width.toLong() * height <= 16_000_000L)
                        true
                    }
                    0xDA -> {
                        check(jfif && width > 0 && length == 12 && unsigned(payload) == 3 &&
                            (0..2).all { unsigned(payload + 1 + 2 * it) == it + 1 } &&
                            unsigned(payload + 7) == 0 && unsigned(payload + 8) == 63 && unsigned(payload + 9) == 0)
                        var scan = end
                        while (scan < source.size - 1) {
                            if (unsigned(scan++) != 255) continue
                            when (unsigned(scan++)) {
                                0, in 208..215 -> Unit
                                217 -> {
                                    check(scan == source.size)
                                    stored.write(source, start, scan - start)
                                    return OpaqueJfif(stored.toByteArray(), Dimensions(width, height))
                                }
                                else -> check(false)
                            }
                        }
                        check(false)
                        false
                    }
                    else -> { check(false); false }
                }
                if (keep) stored.write(source, start, end - start)
                offset = end
            }
            throw IllegalArgumentException("Incomplete baseline RGB JPEG")
        }
    }
}
