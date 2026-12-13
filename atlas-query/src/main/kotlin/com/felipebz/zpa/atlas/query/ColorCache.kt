//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

/**
 * The colors of whole texts, by a key that names the text and how it was colored, kept as plain ints: at most
 * [maxInts] of them, the least recently used dropped first. A text whose colors would take more than half of that is
 * not kept.
 */
internal class ColorCache(private val maxInts: Int = DEFAULT_MAX_INTS) {
    private val entries = LinkedHashMap<String, IntArray>(16, 0.75f, true)
    private var weight = 0L

    operator fun get(key: String): List<List<Int>>? = synchronized(entries) { entries[key] }?.let(::spans)

    fun put(key: String, spans: List<List<Int>>) {
        if (spans.size.toLong() * SPAN > maxInts / 2 || spans.any { it.size != SPAN }) return
        val packed = IntArray(spans.size * SPAN)
        spans.forEachIndexed { i, span -> span.forEachIndexed { j, value -> packed[i * SPAN + j] = value } }
        synchronized(entries) {
            entries.put(key, packed)?.let { weight -= it.size }
            weight += packed.size
            val oldest = entries.values.iterator()
            while (weight > maxInts && oldest.hasNext()) {
                weight -= oldest.next().size
                oldest.remove()
            }
        }
    }

    private fun spans(packed: IntArray): List<List<Int>> {
        val values = packed.asList()
        return object : AbstractList<List<Int>>() {
            override val size = packed.size / SPAN
            override fun get(index: Int) = values.subList(index * SPAN, index * SPAN + SPAN)
        }
    }

    companion object {
        /** About 64 MB of colors. */
        const val DEFAULT_MAX_INTS = 16 * 1024 * 1024

        /** A color span: `[startLine, startCol, endLine, endCol, color]`. */
        private const val SPAN = 5
    }
}
