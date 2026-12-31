//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import java.sql.Connection

/** Orders entities by key: an entity keeps its id from run to run, so the ids do not tell an order. */
internal class KeyOrder(private val connection: Connection) {
    private val keys = HashMap<Long, String>()

    /** Each of [ids] once, by key. */
    fun sorted(ids: Collection<Long>): List<Long> {
        val distinct = ids.distinct()
        if (distinct.size < 2) return distinct
        val unknown = distinct.filter { it !in keys }
        if (unknown.isNotEmpty()) keys += byIds(connection, unknown, "SELECT id, key FROM entity") { it.getString(2) }
        return distinct.sortedBy(keys::getValue)
    }

    /** [rows] by the key of the entity each is [of], those of one entity in the order of [then]. */
    fun <T> sorted(rows: List<T>, then: Comparator<T>, of: (T) -> Long): List<T> {
        val byEntity = rows.groupBy(of)
        return sorted(byEntity.keys).flatMap { byEntity.getValue(it).sortedWith(then) }
    }
}
