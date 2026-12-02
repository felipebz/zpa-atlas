//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

/**
 * [rows] counted by the [values] each gives for [dimensions] (one per dimension), as a [GroupPage]: by count,
 * descending, then by their values; [limit] groups from [offset].
 */
internal fun <R> groupPage(dimensions: List<String>, rows: List<R>, offset: Int, limit: Int, values: (R) -> List<GroupValue>): GroupPage {
    val groups = rows.groupingBy(values).eachCount().map { (shown, count) -> OccurrenceGroup(shown, count.toLong()) }
        .sortedWith(compareByDescending<OccurrenceGroup> { it.count }.thenBy { groupOrder(it.values) })
    val page = groups.drop(offset).take(limit)
    return GroupPage(dimensions, page, groups.size.toLong(), offset, (offset + page.size).takeIf { it < groups.size })
}

/** The text a group is ordered by among the groups of one count. */
internal fun groupOrder(values: List<GroupValue>) = values.joinToString("\u0000") { it.text ?: it.entity?.key ?: it.path ?: "" }

/** Refuses [dimensions] unless one to three and none repeated. */
internal fun checkDimensions(dimensions: List<*>) {
    if (dimensions.size !in 1..3) throw InvalidQueryException("groupBy takes one to three dimensions")
    if (dimensions.toSet().size != dimensions.size) throw InvalidQueryException("A groupBy dimension is repeated")
}
