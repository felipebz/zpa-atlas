//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

/** A query block as the verdict reads it: its [role] and [rows] (`query_block`), and the handler that catches its error. */
data class LookupBlock(val role: String, val rows: String?, val caughtBy: String?)

/** A [verdict], the position in the chain of the block that decided it ([at], null when none did), and its [caughtBy]. */
data class LookupDecision(val verdict: LookupVerdict, val at: Int?, val caughtBy: String? = null)

/**
 * The [LookupVerdict] of a table reference that looks the table up by `K`, decided when the index is read, never stored:
 * the first block, from the reference's up, that says how its rows come back decides. An inline view, a `WITH` query or
 * the query of an `INSERT` says nothing of its own: the block above decides.
 */
object KeyLookupVerdicts {
    /**
     * The verdict of a reference whose block and the blocks above it are [chain] (the reference's first): [full] when
     * its comparisons cover all of `K`; [join] when a column of `K` is compared with another table's column; [target]
     * when the reference is the table an `UPDATE`, `DELETE` or `MERGE` changes.
     */
    fun decide(chain: List<LookupBlock>, full: Boolean, join: Boolean, target: Boolean): LookupDecision {
        if (!full) return LookupDecision(LookupVerdict.PARTIAL_KEY, null)
        val more = if (join) LookupVerdict.DOUBLES_ROWS else LookupVerdict.MORE_ROWS
        for ((at, block) in chain.withIndex()) {
            val verdict = when {
                block.role == "PREDICATE" -> LookupVerdict.NO_EFFECT
                block.rows == "ONE_ROW" -> LookupVerdict.AGGREGATE_CHANGES
                block.rows == "LIMITED" || block.rows == "CURSOR_ONCE" -> LookupVerdict.TAKES_ONE
                block.role == "SCALAR" || block.rows == "INTO" -> LookupVerdict.RAISES
                block.rows == "CURSOR_LOOP" || block.rows == "MANY" -> more
                block.rows == "CURSOR_ELSEWHERE" -> LookupVerdict.UNKNOWN
                block.rows == "DML" -> if (target && at == 0) LookupVerdict.CHANGES_ALL else more
                else -> null
            } ?: continue
            return LookupDecision(verdict, at, block.caughtBy.takeIf { verdict == LookupVerdict.RAISES })
        }
        return LookupDecision(LookupVerdict.UNKNOWN, null)
    }
}
