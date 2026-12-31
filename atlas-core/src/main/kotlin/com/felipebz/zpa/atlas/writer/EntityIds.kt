//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

import com.felipebz.zpa.atlas.index.LongSet
import com.felipebz.zpa.atlas.index.hash64

/**
 * The ids of the entities of a run, by key. An entity keeps the id the replaced index gave it, so ids do not follow the
 * keys: [place] tells the order, the entity's place among the run's in key order.
 */
internal class EntityIds private constructor(
    private val places: Map<String, Int>, private val ids: LongArray,
    /** How many entities the replaced index does not have, and how many of its own the run does not have. */
    val added: Int, val dropped: Int,
    /** The hashes ([hash64]) of the keys added or dropped; null when the ids of the others are not those of the replaced index either. */
    val changed: LongSet?,
    private val asked: MutableSet<String>?
) {
    operator fun get(key: String): Long? = placeOf(key)?.let { ids[it] }
    fun getValue(key: String): Long = ids[place(key)]
    operator fun contains(key: String): Boolean = placeOf(key) != null

    fun place(key: String): Int = placeOf(key) ?: throw NoSuchElementException("The run has no entity $key")
    fun at(place: Int): Long = ids[place]

    private fun placeOf(key: String): Int? {
        asked?.add(key)
        return places[key]
    }

    /** These ids, each key they are asked for added to [asked]. */
    fun telling(asked: MutableSet<String>) = EntityIds(places, ids, added, dropped, changed, asked)

    companion object {
        /** Numbers [keys] (sorted): those of [replaced] keep their ids, and the others get the next free ones, in order. */
        fun number(keys: List<String>, replaced: ReplacedIndex?): EntityIds {
            val places = HashMap<String, Int>(keys.size * 2)
            keys.forEachIndexed { place, key -> places[key] = place }
            val ids = LongArray(keys.size)
            val changed = LongSet()
            var last = 0L
            var dropped = 0
            val read = replaced?.entities { key, id ->
                last = maxOf(last, id)
                val place = places[key]
                if (place == null) {
                    dropped++
                    changed.add(hash64(key))
                } else ids[place] = id
            }
            if (read == false) {
                ids.fill(0)
                last = 0
                dropped = 0
            }
            var added = 0
            for (place in ids.indices) if (ids[place] == 0L) {
                ids[place] = ++last
                added++
                if (read == true) changed.add(hash64(keys[place]))
            }
            return EntityIds(places, ids, added, dropped, changed.takeIf { read == true }, null)
        }
    }
}
