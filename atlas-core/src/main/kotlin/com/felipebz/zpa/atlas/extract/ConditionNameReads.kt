//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.extract

import com.felipebz.flr.api.Token
import com.felipebz.zpa.api.PlSqlTokenType
import com.felipebz.zpa.atlas.model.CoverageFact
import com.felipebz.zpa.atlas.model.Role
import com.felipebz.zpa.atlas.model.SourceSpan
import com.felipebz.zpa.atlas.model.Status

/** The `READ`s of the names written in conditional compilation conditions; [ConditionNames] parses their texts. */
internal class ConditionNameReads(private val state: FileState, private val segmentValues: SegmentValues) {
    /**
     * The names written in the conditional compilation conditions Oracle evaluated, from the skipped-text trivia of
     * [token] ([ConditionNames]): one `READ` per name, resolved by [SegmentValues.segmentValue], at the name's own position, without
     * statement. A condition name is always a package constant, never a local value: one the project and the
     * synonyms do not know is a read of its external package ([SegmentValues.externalOwner]). Closing texts and `$ERROR` give
     * nothing; a text that cannot be read gives a `CONDITION_UNREADABLE` note.
     */
    fun conditionNames(token: Token, context: Context) {
        for (trivia in token.trivia) {
            if (!trivia.isSkippedText) continue
            val skipped = trivia.token
            val whole = when (skipped.type) {
                PlSqlTokenType.CONDITIONAL_BRANCH_BOUNDARY, PlSqlTokenType.CONDITIONAL_DECIDED_BOUNDARY -> false
                PlSqlTokenType.CONDITIONAL_DIRECTIVE, PlSqlTokenType.CONDITIONAL_DECIDED_DIRECTIVE -> true
                else -> continue
            }
            val text = skipped.originalValue
            val names = ConditionNames.read(text, whole) ?: run {
                state.coverage += CoverageFact("CONDITION_UNREADABLE", "Conditional compilation text at line ${skipped.line} could not be read: its condition names are not indexed")
                continue
            }
            val packageName = context.enclosingPackage?.let { qualifiedName(it) }
            for (name in names) {
                val (startLine, startColumn) = lineAt(skipped, text, name.start)
                val (endLine, endColumn) = lineAt(skipped, text, name.end)
                val span = SourceSpan(startLine, startColumn, endLine, endColumn)
                val written = text.substring(name.start, name.end)
                when (val value = segmentValues.segmentValue(name.segments, context, packageName, valueReadable = true, callable = true, callAllowed = true)) {
                    is SegmentValue.Member -> state.valueOccurrence(span, written, context, null, value.status, value.entityKey, value.reason, value.candidates, setOf(Role.READ))
                    is SegmentValue.Call -> state.valueOccurrence(span, written, context, null, value.outcome.status, value.outcome.entityKey, value.outcome.reason,
                        value.outcome.candidateKeys, setOf(Role.READ))
                    SegmentValue.NotInProject, null -> segmentValues.externalOwner(name.segments, context)?.let {
                        state.valueOccurrence(span, written, context, null, Status.UNRESOLVED, it, "NOT_IN_PROJECT", emptyList(), setOf(Role.READ))
                    }
                }
            }
        }
    }
}

/** The line and column of [offset] inside the text of [token], with the lexer's line breaks (LF, or CR not followed by LF). */
private fun lineAt(token: Token, text: String, offset: Int): Pair<Int, Int> {
    var line = token.line
    var column = token.column
    for (i in 0 until offset) {
        val c = text[i]
        if (c == '\n' || c == '\r' && text.getOrNull(i + 1) != '\n') {
            line++
            column = 0
        } else {
            column++
        }
    }
    return line to column
}
