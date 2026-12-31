//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

/**
 * The ids of the entities of a run, by key. An entity keeps the id the replaced index gave it, so ids do not follow the
 * keys: [place] tells the order, the entity's place among the run's in key order.
 */
internal class EntityIds private constructor(
    private val places: Map<String, Int>, private val ids: LongArray,
    /** How many entities the replaced index does not have, and how many of its own the run does not have. */
    val added: Int, val dropped: Int
) {
    operator fun get(key: String): Long? = places[key]?.let { ids[it] }
    fun getValue(key: String): Long = ids[place(key)]
    operator fun contains(key: String): Boolean = key in places

    fun place(key: String): Int = places.getValue(key)
    fun at(place: Int): Long = ids[place]

    companion object {
        /** Numbers [keys] (sorted): those of [replaced] keep their ids, and the others get the next free ones, in order. */
        fun number(keys: List<String>, replaced: ReplacedIndex?): EntityIds {
            val places = HashMap<String, Int>(keys.size * 2)
            keys.forEachIndexed { place, key -> places[key] = place }
            val ids = LongArray(keys.size)
            var last = 0L
            var dropped = 0
            val read = replaced?.entities { key, id ->
                last = maxOf(last, id)
                val place = places[key]
                if (place == null) dropped++ else ids[place] = id
            }
            if (read == false) {
                ids.fill(0)
                last = 0
                dropped = 0
            }
            val added = ids.count { it == 0L }
            for (place in ids.indices) if (ids[place] == 0L) ids[place] = ++last
            return EntityIds(places, ids, added, dropped)
        }
    }
}
