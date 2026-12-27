//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import kotlinx.serialization.Serializable

/**
 * What lands in a column or a target that no [SourceColumn] tells, though a column may be behind it
 * ([SourceColumnsPage.notFollowed]). As [NotFollowed] gives them: [TARGET_NOT_KNOWN] a name written that a column is
 * read into, of a declaration the index does not key; [ARGUMENT_NOT_BOUND] and [CALL_NOT_RESOLVED] a call of the
 * routine whose arguments the index ties to none of its parameters; [CALLERS_NOT_FOLLOWED] such calls of Forms code;
 * [FIELD_NOT_KNOWN] an element's field read inside an expression, whose field the index cannot tell;
 * [READ_IN_EXPRESSION] an expression, passed to the parameter or written from one, that reads a column, a target or a
 * parameter a column's value reaches: not followed; [COLUMN_ARGUMENT] a call that passes a column itself, in SQL or as a
 * row trigger's `:new.a`, to a parameter on the way.
 *
 * Seen only from here: [ASSIGNED] a target the code writes where it reads no column into it (`v := f(x)`), whose value
 * the index does not hold: each such write of the target asked about, or each time one that no column is read into is
 * written to the column or passed to a parameter on the way, by itself or inside an expression (once for each);
 * [NO_VALUE] a write of the column whose statement gives it no value the index reads; [THROUGH_VIEW] a write of a view
 * column that reaches the column, whose sources are the view column's.
 */
enum class SourceNotFollowed {
    TARGET_NOT_KNOWN, ARGUMENT_NOT_BOUND, CALL_NOT_RESOLVED, CALLERS_NOT_FOLLOWED, FIELD_NOT_KNOWN, READ_IN_EXPRESSION, COLUMN_ARGUMENT, ASSIGNED, NO_VALUE, THROUGH_VIEW
}

/**
 * A column [column] whose value is written to [to] (what was asked about at [hop] 1, a source column found at the hop
 * before at the next), [type] its size: the link [WrittenColumn] gives from [column] to [to], read backward, with the
 * same [via], [through], [written], [parameter], [passedThrough], [writes], [path], [line], [viaView], [sure], [doubts],
 * [functions] and [concatenated]. Into a target, [via] is [WrittenVia.TARGET] with no [through] where the column is read
 * into it (into its [field], for a record; [written] is the target as written there), or [WrittenVia.PARAMETER] where it
 * is passed to it, [path] and [line] the argument's. [again] for a column reached at an earlier hop (or the one asked
 * about), not followed on from there.
 */
@Serializable
data class SourceColumn(
    val column: EntitySummary,
    val type: ColumnSize,
    val to: EntitySummary,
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
    val again: Boolean = false,
    val passedThrough: List<EntitySummary>? = null,
    val field: String? = null
)

/**
 * The columns whose value lands in a column or a PL/SQL target, up to [hops] links away: the [rows] from [offset], of
 * [total], by hop, then by what they are written to, the sure ones first. [otherValues] counts, by the value kind
 * [AtlasIndex.values] gives, what else is written to it or passed to the parameters written to it: literals, binds,
 * defaults, a name or an expression no column leads to; `FORMS_ITEM`, a Forms item saved to it that no column is read
 * into and no code sets; and `SELF`, a write that gives the column its own value back (or a view column its base's), which is no row, as
 * [WrittenColumn] leaves it out. [notFollowed] counts what may hold a column's value and is not followed ([SourceNotFollowed]). Both cover
 * what was asked about and, with more hops, every column followed on.
 */
@Serializable
data class SourceColumnsPage(
    val hops: Int,
    val rows: List<SourceColumn>,
    val total: Int,
    val offset: Int,
    val nextOffset: Int?,
    val otherValues: List<Count>,
    val notFollowed: List<Count>
)

/** A group of source columns, as [WrittenColumnGroup] groups the written ones. */
@Serializable
data class SourceColumnGroup(val values: List<GroupValue>, val count: Int, val writes: Int, val sure: Boolean)

/** Every row [SourceColumnsPage] would list, [total] of them, counted by [dimensions], as [WrittenColumnGroupsPage] counts the written ones. */
@Serializable
data class SourceColumnGroupsPage(
    val hops: Int,
    val total: Int,
    val dimensions: List<String>,
    val groups: List<SourceColumnGroup>,
    val totalGroups: Int,
    val offset: Int,
    val nextOffset: Int?,
    val otherValues: List<Count>,
    val notFollowed: List<Count>
)
