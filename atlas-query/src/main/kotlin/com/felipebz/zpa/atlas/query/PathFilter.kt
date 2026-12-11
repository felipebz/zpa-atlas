//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import java.sql.Connection

/**
 * The files an answer keeps, by path: those one pattern of [keep] matches (every file when it is empty) and [path]
 * matches too, less those one pattern of [leaveOut] matches. A pattern is a prefix of the path, or with `*` a pattern
 * of the whole path, compared as `LIKE` compares (an ASCII letter in either case).
 */
data class PathFilter(val keep: List<String> = emptyList(), val leaveOut: List<String> = emptyList(), val path: String? = null) {
    val isEmpty: Boolean get() = keep.isEmpty() && leaveOut.isEmpty() && path == null

    /**
     * The condition that a file id [fileId] is of a file kept, with its parameters; null when the filter is empty.
     * With [onlyFilter] the condition cannot be what a statement starts from (an index on the file id): it drops rows of
     * what the statement reads by its other conditions, where the kept files alone would send it through every
     * occurrence of every file kept.
     */
    fun fileCondition(fileId: String, onlyFilter: Boolean = false): Pair<String, List<String>>? {
        if (isEmpty) return null
        val (condition, parameters) = pathCondition("path")
        return "${if (onlyFilter) "+" else ""}$fileId IN (SELECT id FROM source_file WHERE $condition)" to parameters
    }

    /** The paths of the indexed files kept; null when the filter is empty (every file). */
    fun paths(connection: Connection): Set<String>? {
        if (isEmpty) return null
        val (condition, parameters) = pathCondition("path")
        return connection.query("SELECT path FROM source_file WHERE $condition", parameters) { it.getString(1) }.toSet()
    }

    private fun pathCondition(column: String): Pair<String, List<String>> {
        val parts = ArrayList<String>()
        if (path != null) parts += "$column LIKE ? ESCAPE '\\'"
        if (keep.isNotEmpty()) parts += keep.joinToString(" OR ", "(", ")") { "$column LIKE ? ESCAPE '\\'" }
        parts += leaveOut.map { "$column NOT LIKE ? ESCAPE '\\'" }
        return parts.joinToString(" AND ") to (listOfNotNull(path) + keep + leaveOut).map(::like)
    }

    companion object {
        /** The `LIKE` pattern of a path pattern: a prefix, or with `*` the whole path. */
        fun like(pattern: String) = if ('*' in pattern) OccurrenceQuerySql.pattern(pattern) else OccurrenceQuerySql.escapeLike(pattern) + "%"
    }
}
