//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * How a column's value gets to a column written with it ([WrittenColumn.via]): [SAME_STATEMENT] the value of one
 * statement (`insert … select`, `update … set b = a`, `merge`), [TRIGGER_ROW] a row trigger's `:new.a` or `:old.a`,
 * [TARGET] through a target the column is read into (a variable, a record's field, a Forms item or global, a cursor
 * loop's record), [PARAMETER] through a parameter of a routine it is passed to, [RECORD] through a record written whole
 * (`insert … values r`, `update … set row = r`), its field at the column's position.
 */
enum class WrittenVia { SAME_STATEMENT, TRIGGER_ROW, TARGET, PARAMETER, RECORD }

/**
 * Why a link is not sure: [TARGET_WRITTEN_ELSEWHERE] the target in between is written at other places too, so what it
 * holds when it is written to the column may be something else; [TARGET_HOLDS_OTHER_COLUMNS] other columns are read
 * into it too; [FORMS_GLOBAL] it is a Forms global, which any module may set; [VALUE_CHANGED] the value goes through
 * functions or a concatenation on the way ([WrittenColumn.functions], [WrittenColumn.concatenated]);
 * [EXPRESSION] it is one part of an expression written to the column; [TYPE_ONLY] a named record's field, written or
 * passed, stands for the column by its type, and the index sees no read of any column into that field.
 */
enum class LinkDoubt { TARGET_WRITTEN_ELSEWHERE, TARGET_HOLDS_OTHER_COLUMNS, FORMS_GLOBAL, VALUE_CHANGED, EXPRESSION, TYPE_ONLY }

/**
 * Why a write of a column's value is not followed to the columns it may reach ([WrittenColumnsPage.notFollowed]):
 * [TARGET_NOT_KNOWN] a place whose target has no entity (a declaration the index does not key); [ARGUMENT_NOT_BOUND]
 * the value passed to a routine the index resolves without tying the argument to one of its parameters (an overload the
 * arguments do not decide, an argument list the routine does not take, a member with no routine in the body);
 * [CALL_NOT_RESOLVED] passed to a call the index does not resolve, with a placeholder entity or none (a routine in no
 * source, a Forms built-in); [CALLERS_NOT_FOLLOWED] read into an `OUT` or `IN OUT` parameter of
 * Forms code that a call reaches without binding its arguments ([FormsCallers]); [ROUTINE_NOT_INDEXED] passed to a parameter of a routine whose body is not in the index (outside the
 * sources, or a specification without its body); [FIELD_NOT_KNOWN] an element's field read inside an expression
 * (`nvl(l(i).f, 0)`) of a collection the column is read into field by field, whose field the index cannot tell;
 * [READ_IN_EXPRESSION] an argument that reads a target the column is read into, or a parameter reached, inside an
 * expression or a function (`keep(upper(w))`, `keep(n + 1)`), not passed as is, or an expression written to a column that
 * reads a parameter reached (`values (upper(p))`), or an argument that reads the column itself inside an expression
 * (`select fmt(upper(a)) into v`), under the condition of [COLUMN_ARGUMENT]: not followed; [COLUMN_ARGUMENT] the column itself passed to a
 * parameter whose value is written to a column, by a call in SQL (`select fmt(a) into v`) or as a row trigger's `:new.a`:
 * not followed. Each argument, and each expression written, counts once; a call of Oracle's own (a built-in function, a routine of `STANDARD`, `DBMS_STANDARD` or
 * another Oracle-supplied package, a supplied type's constructor) is not counted.
 */
enum class NotFollowed { TARGET_NOT_KNOWN, ARGUMENT_NOT_BOUND, CALL_NOT_RESOLVED, CALLERS_NOT_FOLLOWED, ROUTINE_NOT_INDEXED, FIELD_NOT_KNOWN, READ_IN_EXPRESSION, COLUMN_ARGUMENT }

/**
 * A column [column] written with the value of [from] (the column asked about at [hop] 1, a column written from it at
 * the next): [type] its size, [via] how the value gets there ([WrittenVia]), through the entity in between ([through],
 * as written in [written]; the [parameter] written to it for [WrittenVia.PARAMETER]), and the value of the first of
 * its [writes] at [path] and [line] (the line of the value, which an `insert … select` may have lines away from the
 * column it writes). [viaView] when the value is read through a view column computed from [from].
 *
 * [sure] when at least one of those writes is; else [doubts] ([LinkDoubt]), with the [functions] the value goes
 * through, outer first, and whether it is [concatenated]. Against a size `S` of [from]'s value: [verdict] (`FITS`,
 * `SMALLER`, `CUT`, `UNKNOWN` with [verdictReason]; `FOLLOWS` for a column of the set that grows with [from]), and [room]
 * for a concatenated value that fits; the worst verdict, and what the value goes through there, when what lands differs
 * among the writes. [again] for a column a link
 * reached at an earlier hop (or the column asked about), not followed on from there.
 */
@Serializable
data class WrittenColumn(
    val column: EntitySummary,
    val type: ColumnSize,
    val from: EntitySummary,
    val hop: Int,
    val via: String,
    val through: EntitySummary?,
    val written: String?,
    val parameter: EntitySummary?,
    val path: String,
    val line: Int?,
    val writes: Int,
    val viaView: Boolean,
    val sure: Boolean,
    val doubts: List<String>,
    val functions: List<String>,
    val concatenated: Boolean,
    val verdict: String?,
    val verdictReason: String? = null,
    val room: Int? = null,
    val again: Boolean = false,
    /**
     * For [WrittenVia.PARAMETER], the parameters the value is passed through before [parameter], in order: the one the
     * column (or its target) is passed to first, then each one it is passed on to. Null when it is passed to [parameter]
     * itself.
     */
    val passedThrough: List<EntitySummary>? = null
)

/**
 * The columns written with the value of a column ([column] its size), up to [hops] links away: [size] the `S` compared
 * ([sizeGiven] when the reader gave it; null when the column's is not known and none was given), the [rows] from
 * [offset] by hop, then by the column followed on, the sure ones first; [nextOffset] where the next page starts, null on
 * the last. [notFollowed] counts the writes of the values followed up to the end of the page that the index cannot
 * follow further ([NotFollowed]).
 */
@Serializable
data class WrittenColumnsPage(
    val column: ColumnSize,
    val size: Int?,
    val sizeGiven: Boolean,
    val hops: Int,
    val rows: List<WrittenColumn>,
    val offset: Int,
    val nextOffset: Int?,
    val notFollowed: List<Count>,
    /** The columns the column's foreign keys reference ([ParentColumn]); null when it is in none. */
    val parents: List<ParentColumn>? = null,
    /** Every row there is, when asked for ([AtlasIndex.writtenColumns]'s countAll); not part of the page's answer. */
    @Transient val total: Int? = null
)

/** The dimensions [AtlasIndex.writtenColumnGroups] counts by: the written column, the file of a write. */
enum class WrittenDimension { COLUMN, FILE }

/** The writes of a row in one file, and how many of them are sure. */
data class WriteCount(val writes: Int, val sure: Int)

/**
 * A group of written columns: its [values], one per dimension; [count] its rows; [writes] the writes they gather;
 * [sure] when at least one of those writes is, as a row is; [verdict] the worst of its rows' (`SMALLER`, then `UNKNOWN`, `CUT`, `FITS`,
 * `FOLLOWS`).
 */
@Serializable
data class WrittenColumnGroup(val values: List<GroupValue>, val count: Int, val writes: Int, val sure: Boolean, val verdict: String?)

/**
 * Every row [WrittenColumnsPage] would list, [total] of them, counted by [dimensions]: the [groups] by count,
 * descending, then by their values, from [offset], of [totalGroups] in all; [notFollowed] covers every row.
 */
@Serializable
data class WrittenColumnGroupsPage(
    val column: ColumnSize,
    val size: Int?,
    val sizeGiven: Boolean,
    val hops: Int,
    val total: Int,
    val dimensions: List<String>,
    val groups: List<WrittenColumnGroup>,
    val totalGroups: Int,
    val offset: Int,
    val nextOffset: Int?,
    val notFollowed: List<Count>
)

private val VERDICT_ORDER = listOf("SMALLER", "UNKNOWN", "CUT", "FITS", "FOLLOWS")

/** The worst of [verdicts], in [VERDICT_ORDER]; null when there is none. */
internal fun worstVerdict(verdicts: List<String?>): String? =
    verdicts.filterNotNull().minByOrNull(::verdictRank)

/** Where [verdict] stands in [VERDICT_ORDER], the worst first; last when it is not there. */
internal fun verdictRank(verdict: String): Int = VERDICT_ORDER.indexOf(verdict).let { if (it < 0) VERDICT_ORDER.size else it }
