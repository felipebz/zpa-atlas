//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.extract

import com.felipebz.flr.api.AstNode
import com.felipebz.zpa.api.PlSqlGrammar
import com.felipebz.zpa.api.project.ProjectSnapshot

/**
 * Which creations of a file zpa holds. When a file creates an object more than once, zpa keeps only the creation the
 * file leaves in the database and has no declaration for the others: such a creation is [dropped], and nothing is read
 * from it. A creation is dropped when the file creates an object of that name more than once, it is of a kind zpa gives
 * declarations for (a package, a package body, an object or collection type, a standalone procedure or function), and
 * none of the file's declarations starts inside it. A creation the file makes once is never dropped, whatever zpa
 * declares inside it (a package body with no subprogram has no declaration of its own). Creations of other kinds, a
 * heading zpa could not read, and a file zpa failed to prepare are never dropped.
 */
internal class HeldCreations private constructor(
    private val starts: LongArray,
    private val omitted: () -> Set<List<String>>,
    private val all: Boolean
) {
    private var repeated: Set<Pair<Boolean, String>>? = null

    /** Whether [unit], a compilation unit of the file, is a creation zpa does not hold. */
    fun dropped(unit: AstNode): Boolean {
        if (all || unit.type !in CREATIONS) return false
        val written = writtenName(unit) ?: return false
        if ((unit.type == PlSqlGrammar.CREATE_PACKAGE_BODY) to written.last() !in repeatedIn(unit)) return false
        val first = unit.token
        val last = unit.lastToken
        val from = position(first.line, first.column)
        val to = position(last.line, last.column)
        var low = 0
        var high = starts.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (starts[middle] < from) low = middle + 1 else high = middle
        }
        if (low < starts.size && starts[low] <= to) return false
        if (unit.type != PlSqlGrammar.CREATE_PROCEDURE && unit.type != PlSqlGrammar.CREATE_FUNCTION) return true
        return written !in omitted()
    }

    /**
     * The names the file creates more than once, read from the units of the file [unit] belongs to. A name is compared
     * without its owner: when two creations differ only by how the owner is written, zpa's declarations still decide.
     */
    private fun repeatedIn(unit: AstNode): Set<Pair<Boolean, String>> = repeated ?: run {
        var root = unit
        while (true) root = root.parentOrNull ?: break
        val counts = HashMap<Pair<Boolean, String>, Int>()
        for (creation in root.getChildren(PlSqlGrammar.COMPILATION_UNIT).mapNotNull { it.firstChild }) {
            if (creation.type !in CREATIONS) continue
            val name = writtenName(creation) ?: continue
            // A package body is an object of its own; the other kinds share one name.
            counts.merge((creation.type == PlSqlGrammar.CREATE_PACKAGE_BODY) to name.last(), 1, Int::plus)
        }
        counts.filterValues { it > 1 }.keys.also { repeated = it }
    }

    private fun writtenName(unit: AstNode): List<String>? =
        unit.getFirstChildOrNull(PlSqlGrammar.UNIT_NAME)?.getChildren(PlSqlGrammar.IDENTIFIER_NAME)
            ?.map { normalizeIdentifier(it.tokenOriginalValue) }?.takeIf { it.isNotEmpty() }

    companion object {
        private val CREATIONS = setOf(
            PlSqlGrammar.CREATE_PACKAGE, PlSqlGrammar.CREATE_PACKAGE_BODY, PlSqlGrammar.CREATE_TYPE,
            PlSqlGrammar.CREATE_PROCEDURE, PlSqlGrammar.CREATE_FUNCTION
        )

        private fun position(line: Int, column: Int) = (line.toLong() shl 32) or column.toLong()

        fun of(snapshot: ProjectSnapshot, fileId: String): HeldCreations {
            if (snapshot.failures.any { it.fileId == fileId }) return HeldCreations(LongArray(0), { emptySet() }, all = true)
            val starts = snapshot.declarationsFor(fileId).declarations
                .map { position(it.sourceRange.startLine, it.sourceRange.startColumn) }.toLongArray().also { it.sort() }
            val omitted = lazy {
                snapshot.omittedStandaloneCallables.mapTo(HashSet()) { name -> name.segments.map { normalizeIdentifier(it.originalSpelling) } }
            }
            return HeldCreations(starts, omitted::value, all = false)
        }
    }
}
