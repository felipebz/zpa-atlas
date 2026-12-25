//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query


import kotlinx.serialization.Serializable

/**
 * A place a column's value is read into in PL/SQL: the column read ([read], the page's column or a view column computed
 * from it, then [viaView]), by [source] (`SELECT_INTO`, `FETCH`, `RETURNING`, `ASSIGNMENT` of a row record's field, or of a
 * function's `RETURN`, its target the function and [targetWritten] `RETURN`; [bulk] for `BULK COLLECT`), at [path]
 * and [line], [column] in [container]; the target as written ([targetWritten]), its entity ([target], absent for a
 * declaration without one) and the [field] of a record target. A Forms item a data block's query reads the column into
 * (`BLOCK_QUERY`) is in no code: no [line] or [column], the item its [container] and [target], its path [targetWritten].
 * How the target is declared: [placeClass], [declaredType]
 * as written, [length] and [unit] (`CHAR`, `BYTE` or `DIGITS`; for a number, [length] is the digits it holds before the
 * point and [scale] its scale; a Forms numeric item's is its maximum length in `CHAR`, and [maskDigits] the digits its
 * format mask shows before the decimal separator), [typeSource] the entity whose declaration decides it (the column an anchor ends at, the
 * variable, field or type that writes the size), [parameterMode] (`OUT`, `IN OUT`) for a parameter target, whose
 * callers' arguments hold the value (and decide its size unless the parameter's type keeps a numeric precision), and [reason] for `UNKNOWN`.
 *
 * Against the size `S` of the page ([PlaceGroupsPage.size]): its [verdict] ([Verdict]), [verdictReason] ([VerdictReason])
 * for an `UNKNOWN` one whose declaration is known, the [comparedSize] in [comparedUnit] (the target's own, or the other
 * column's for `ANCHORED_ELSEWHERE`), where a character unit comes from ([unitSource]: `WRITTEN`, `COMPILED` with
 * [unitCompiledIn], `OPTION`), and for a concatenated place that fits, the [room] its size leaves for the other text.
 * Through `SUBSTR` or `SUBSTRB`, or a function that takes a part of what `LPAD` or `RPAD` gives, the most of the value
 * that lands, [kept] in [keptUnit] (`CHAR`, `BYTE`), which the size is compared with too: it fits when either comparison
 * fits. Through `LPAD` or `RPAD` with no such function outside, the [exactLength] in characters every value has, which
 * the size is compared with alone.
 */
@Serializable
data class ColumnPlace(
    val read: EntitySummary,
    val viaView: Boolean,
    val source: String,
    val bulk: Boolean,
    val path: String,
    val line: Int?,
    val column: Int?,
    val container: EntitySummary?,
    val targetWritten: String,
    val target: EntitySummary?,
    val field: String?,
    val placeClass: String,
    val declaredType: String?,
    val length: Int?,
    val unit: String?,
    val typeSource: EntitySummary?,
    val reason: String?,
    val scale: Int?,
    val parameterMode: String?,
    /**
     * The value functions the column is read through, outer first (`NVL`; `UPPER`, `TRIM`); empty when read directly.
     * Through them the value that lands may be other than the column's (the other argument of `NVL`).
     */
    val functions: List<String>,
    /**
     * For source `OUT_ARGUMENT`: the `OUT` or `IN OUT` parameter the argument is passed for, and the routine called. For
     * source `IN_ARGUMENT`: the `IN` parameter the column is passed to, and its routine.
     */
    val argumentOf: EntitySummary?,
    val routine: EntitySummary?,
    /** For source `IN_ARGUMENT`: how many calls pass the column to [argumentOf], and one of them ([callPath], [callLine]). */
    val callCount: Int?,
    val callPath: String?,
    val callLine: Int?,
    /** The column's value is a part of a concatenation written into the target (`'C:' || code`): other text lands with it. */
    val concatenated: Boolean,
    val verdict: String = Verdict.UNKNOWN.name,
    val verdictReason: String? = null,
    val comparedSize: Int? = null,
    val comparedUnit: String? = null,
    val unitSource: String? = null,
    val unitCompiledIn: CompiledIn? = null,
    val room: Int? = null,
    val kept: Int? = null,
    val keptUnit: String? = null,
    val exactLength: Int? = null,
    /** The line of code the row shows, with the piece it marks ([PlaceLine]). */
    val shown: PlaceLine? = null,
    /** In a Forms module, the code [line] is in and its line there ([CodeAt]); null elsewhere. */
    val code: CodeAt? = null,
    /** Likewise for [callLine]. */
    val callCode: CodeAt? = null,
    /**
     * The largest size `S`, in the column's unit, at which the place takes the whole value ([PlaceVerdicts.fitsUpTo]):
     * `FITS` up to it (or `FOLLOWS`), and above it `SMALLER`, `CUT` or `MASKED` (or `UNKNOWN`, `UNIT_MISMATCH`, for a target counting bytes against a column
     * counting characters, below its own length). Null when the verdict does not depend on `S`.
     */
    val fitsUpTo: Int? = null,
    /**
     * For a place of an `OUT` or `IN OUT` parameter ([parameterMode]) whose callers' arguments are not all listed as places of their own, why
     * ([FORMS_CODE]: a call of its Forms routine binds no argument to it); null where the callers are followed.
     */
    val callersNotFollowed: String? = null,
    val maskDigits: Int? = null,
    /**
     * The other columns asked about whose value the same target takes at the same place (one statement or assignment
     * reading several of them); null when it takes only [read]'s. Such a place is a row for each column it reads.
     */
    val alsoReads: List<EntitySummary>? = null
)

/**
 * The line of code a place's row shows, at [path] and [line], marking [from] to [to] on it: for a value passed to a
 * parameter, the call's argument; else the column where the place's own statement reads it; else the target ([to]
 * null: to the end of the line). With
 * the page's answer, its indexed [text], whether the file changed since ([stale]) and its [colors].
 */
@Serializable
data class PlaceLine(
    val path: String,
    val line: Int,
    val from: Int,
    val to: Int?,
    val text: String? = null,
    val stale: Boolean? = null,
    val colors: List<List<Int>>? = null,
    /** In a Forms module, the code [line] is in and its line there ([CodeAt]); null elsewhere. */
    val code: CodeAt? = null,
    /** The target as written, to find on the line in place of [from] and [to] (an assignment's span is its `:=`). */
    @kotlinx.serialization.Transient val target: String? = null
)

/**
 * The column a column's foreign key [foreignKey] (`OWNER.NAME`) references, at the same position of the referenced key
 * [references] (`OWNER.NAME`): the [column] and its [type] when the index has the referenced key, else only the key's
 * name. The referenced column must take a value the column takes: a longer value cannot be inserted while it keeps
 * its size.
 */
@Serializable
data class ParentColumn(val foreignKey: String, val references: String?, val column: EntitySummary? = null, val type: ColumnSize? = null)

/** The PL/SQL unit whose `NLS_LENGTH_SEMANTICS` gave a length its unit: `ALL_PLSQL_OBJECT_SETTINGS`'s [owner], [name] and [type]. */
@Serializable
data class CompiledIn(val owner: String, val name: String, val type: String)

/** A column's declared type ([datatype], null when not known) and its size: [length] in [unit], [scale] for a number. */
@Serializable
data class ColumnSize(val datatype: String?, val length: Int?, val unit: String?, val scale: Int?)

@Serializable
data class VerdictCount(val name: String, val count: Int)

/** How many places fit up to [size] and no further ([ColumnPlace.fitsUpTo]). */
@Serializable
data class SizeCount(val size: Int, val count: Int)

/**
 * Which places of a column to list: compared with [size] (the column's when null), those of [verdicts] (all but
 * [Verdict.FOLLOWS] when null), whose target, routine, package or file has every word of [text], read by [source], and
 * with [concatenated] those where the value is one part of a concatenation too. The [growing] columns (keys) grow to
 * hold `S` in the same change: a place anchored to one of them follows it.
 */
data class PlaceFilter(
    val size: Int? = null,
    val verdicts: Set<Verdict>? = null,
    val text: String? = null,
    val source: String? = null,
    val concatenated: Boolean = false,
    val growing: Set<String> = emptySet(),
    /** Keys of other columns whose places are listed with the column's, each compared with the same size. */
    val alsoRead: Set<String> = emptySet(),
    /** The files whose places are listed and counted ([PathFilter]). */
    val paths: PathFilter = PathFilter()
) {
    val listed: Set<Verdict> get() = verdicts ?: (Verdict.entries.toSet() - Verdict.FOLLOWS)

    companion object {
        /** The verdicts [names] names, in any case. */
        fun verdicts(names: Collection<String>): Set<Verdict> = names.mapTo(LinkedHashSet()) { name ->
            Verdict.entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
                ?: throw InvalidQueryException(
                    "Unknown verdict: $name; the verdicts are ${
                        Verdict.entries.joinToString(
                            ", "
                        )
                    }"
                )
        }
    }
}

/**
 * The places of one routine ([container]; null for an anonymous block or a script, grouped by file): its short name
 * [routine] (the file name without a container), [packageName] the package or routine it is in, [parameters] only for
 * overloads of one package with the same name, [path] its file, [smaller], [masked] and [places] counted under the filter, and
 * its [rows] in line order.
 */
@Serializable
data class PlaceGroup(
    val container: EntitySummary?,
    val routine: String,
    val packageName: String?,
    val parameters: String?,
    val path: String,
    val smaller: Int,
    val places: Int,
    val rows: List<ColumnPlace>,
    val masked: Int = 0
)

/**
 * The places of a column ([PlaceFilter]) by routine, a page of [groups] at a time from [offset] ([nextOffset] null on the
 * last, [groupsLeft] after this page): the [column]'s size, the [size] `S` compared with ([sizeGiven] when the reader gave
 * it; null when the column's is not known and none was given), the [counts] by verdict under every filter but the verdict
 * one, the [verdicts] listed, [places] and [routines] listed, [totalPlaces] and [totalRoutines] under every filter but the
 * verdict one, [concatenatedCount] the places where the value is one part of a concatenation under the text and source
 * filters, [optionUnit] the unit a length written without one counts in when the dictionary does not tell it, and
 * [optionSized] how many of the places under every filter but the verdict one count so: both null for a column whose
 * type does not hold text ([PlaceVerdicts.holdsText]).
 */
@Serializable
data class PlaceGroupsPage(
    val column: ColumnSize,
    val size: Int?,
    val sizeGiven: Boolean,
    val counts: List<VerdictCount>,
    val verdicts: List<String>,
    val places: Int,
    val routines: Int,
    val totalPlaces: Int,
    val totalRoutines: Int,
    val concatenatedCount: Int,
    val optionUnit: String?,
    val optionSized: Int?,
    /** The places by the size they fit up to ([ColumnPlace.fitsUpTo]), smallest first, under every filter but the verdict one. */
    val fitsUpTo: List<SizeCount>,
    val offset: Int,
    val groups: List<PlaceGroup>,
    val nextOffset: Int?,
    val groupsLeft: Int,
    /** The columns the column's foreign keys reference ([ParentColumn]); null when it is in none. */
    val parents: List<ParentColumn>? = null
)

/** The dimensions [AtlasIndex.columnPlaceCounts] counts by: the target, the file, the verdict, the column read. */
enum class PlaceDimension { TARGET, FILE, VERDICT, COLUMN }

/**
 * The places of a column under a filter, counted: [column] its size, [size] the `S` compared ([sizeGiven] when the
 * reader gave it), [verdicts] the verdicts counted, [total] the places counted, [concatenatedCount] those left out as one
 * part of a concatenation; the [groups] by count, descending, from [offset], of [totalGroups] in all.
 */
@Serializable
data class PlaceCountsPage(
    val column: ColumnSize,
    val size: Int?,
    val sizeGiven: Boolean,
    val verdicts: List<String>,
    val total: Int,
    val concatenatedCount: Int,
    val dimensions: List<String>,
    val groups: List<OccurrenceGroup>,
    val totalGroups: Long,
    val offset: Int,
    val nextOffset: Int?,
    /** The places counted that take the value of several of the columns read, once for each; null when none. */
    val sharedPlaces: Int? = null
)

/**
 * A page of the places of a column ([PlaceFilter]) as rows, by verdict, then by file and line: as [PlaceGroupsPage]
 * says of the same fields, [total] the places listed, [rows] from [offset], [nextOffset] the offset of the next page
 * (null on the last).
 */
@Serializable
data class ColumnPlacePage(
    val column: ColumnSize,
    val size: Int?,
    val sizeGiven: Boolean,
    val counts: List<VerdictCount>,
    val verdicts: List<String>,
    val total: Int,
    val concatenatedCount: Int,
    val optionUnit: String?,
    val optionSized: Int?,
    /** The places by the size they fit up to ([ColumnPlace.fitsUpTo]), smallest first, under every filter but the verdict one. */
    val fitsUpTo: List<SizeCount>,
    val offset: Int,
    val rows: List<ColumnPlace>,
    val nextOffset: Int?,
    /** The columns the column's foreign keys reference ([ParentColumn]); null when it is in none. */
    val parents: List<ParentColumn>? = null,
    /** The rows whose place takes the value of several of the columns read ([ColumnPlace.alsoReads]); null when none. */
    val sharedPlaces: Int? = null
)
