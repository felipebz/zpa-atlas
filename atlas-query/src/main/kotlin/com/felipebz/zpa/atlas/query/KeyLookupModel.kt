//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import kotlinx.serialization.Serializable

/**
 * How much of the set of columns `K` a table reference's comparisons cover by equality: [FULL] every column of `K`,
 * [PARTIAL] some of them.
 */
enum class LookupCoverage { FULL, PARTIAL }

/**
 * What a second row with the same values of `K` does to a statement that looks the table up by them, decided when the
 * index is read ([KeyLookupVerdicts]):
 *
 * - [RAISES]: a block that expects one row gets two: `TOO_MANY_ROWS`, or ORA-01427 for a scalar subquery;
 * - [AGGREGATE_CHANGES]: an aggregate without `GROUP BY` counts or sums the second row too;
 * - [DOUBLES_ROWS]: every row comes back twice, joined to another table by `K`;
 * - [MORE_ROWS]: one more row comes back (a loop, a view, an `INSERT … SELECT`);
 * - [CHANGES_ALL]: an `UPDATE`, `DELETE` or `MERGE` of the table changes every duplicate;
 * - [TAKES_ONE]: one of them is taken, silently (`ROWNUM = 1`, `FETCH FIRST 1`, a cursor fetched once);
 * - [PARTIAL_KEY]: the lookup covers only part of `K`: it already reads several rows by design;
 * - [UNKNOWN]: the rows come back through a cursor read elsewhere;
 * - [NO_EFFECT]: an `IN` or `EXISTS` subquery, which a second row does not change.
 */
enum class LookupVerdict { RAISES, AGGREGATE_CHANGES, DOUBLES_ROWS, MORE_ROWS, CHANGES_ALL, TAKES_ONE, PARTIAL_KEY, UNKNOWN, NO_EFFECT }

/**
 * The dimensions [AtlasIndex.keyLookupGroups] counts by: the verdict, the routine of the statement, its file, and the
 * handler that catches the error ([KeyLookupRow.caughtBy]; [NOT_CAUGHT] for none).
 */
enum class LookupDimension { VERDICT, ROUTINE, FILE, CAUGHT_BY }

/** The [LookupDimension.CAUGHT_BY] group of the lookups no handler catches, those that do not raise included. */
const val NOT_CAUGHT = "NONE"

/** The lookups to keep: of these [coverage]s, and of these [verdicts] (all when null). */
data class KeyLookupFilter(
    val coverage: Set<LookupCoverage> = setOf(LookupCoverage.FULL),
    val verdicts: Set<LookupVerdict>? = null,
    /** The files whose lookups are listed and counted ([PathFilter]). */
    val paths: PathFilter = PathFilter()
)

/**
 * How one column of `K` is compared by the lookup: [comparedWith] (`VARIABLE`, `CURSOR_PARAMETER`, `COLUMN`, `LITERAL`,
 * …) and its [entity] when one name decides it, by [operator] (`EQUAL`, `IN_LIST`); [underOr] when the comparison is
 * under an `OR`, [optional] when it holds for every row once a value is null (`col = NVL(:p, col)`), [functions] the
 * functions the column is read through, outer first. A column the lookup does not compare by equality has only its name.
 */
@Serializable
data class KeyComparison(
    val column: String,
    val comparedWith: String? = null,
    val operator: String? = null,
    val entity: EntitySummary? = null,
    val underOr: Boolean? = null,
    val optional: Boolean? = null,
    val functions: String? = null
)

/**
 * One table reference that looks the table up: the statement ([path], [line] to [endLine], [statementKind]) and its
 * [routine]; the [role] and [rows] of the reference's query block; the [coverage] of `K`, the [verdict] and, for a
 * verdict decided by another block above (an inline view's, a `WITH` query's), that block's role ([decidedBy]); for
 * [LookupVerdict.RAISES], the handler that catches the error ([caughtBy], `TOO_MANY_ROWS` or `OTHERS`), none when
 * nothing in the routine does; [columns], how each column of `K` is compared; [occurrence], the table reference's
 * occurrence, at [occurrenceLine], whose code line a page shows; [code], for a lookup in Forms code, its unit and
 * [line]'s line inside it, and [occurrenceCode] the same for [occurrenceLine].
 */
@Serializable
data class KeyLookupRow(
    val path: String,
    val line: Int,
    val endLine: Int,
    val statementKind: String,
    val routine: EntitySummary? = null,
    val role: String,
    val rows: String? = null,
    val coverage: String,
    val verdict: String,
    val decidedBy: String? = null,
    val caughtBy: String? = null,
    val columns: List<KeyComparison>,
    val occurrence: Long? = null,
    val occurrenceLine: Int? = null,
    val code: CodeAt? = null,
    val occurrenceCode: CodeAt? = null
)

/**
 * The lookups of [table] by [columns] (`K`: its primary key, or the columns asked for: [columnsFrom] `PRIMARY_KEY` or
 * `ASKED`): [byVerdict] counts those of the coverage asked for, [total] those the filter keeps, listed by verdict,
 * file and line, [rows] from [offset].
 */
@Serializable
data class KeyLookupPage(
    val table: EntitySummary,
    val columns: List<String>,
    val columnsFrom: String,
    val byVerdict: List<Count>,
    val total: Int,
    val offset: Int,
    val rows: List<KeyLookupRow>,
    val nextOffset: Int? = null
)
