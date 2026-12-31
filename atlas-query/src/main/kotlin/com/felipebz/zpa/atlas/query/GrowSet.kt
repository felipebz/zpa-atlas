//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import kotlinx.serialization.Serializable
import java.sql.Connection

/**
 * Why a column joins the set that grows with a column ([GrowSet]), from a column already in it: [PARENT] the column
 * its foreign key references, at the same position; [CHILD] a column whose foreign key references it, at the same
 * position; [WRITTEN] a column written with its value, surely, that a value of size `S` does not fit.
 */
enum class GrowReason { PARENT, CHILD, WRITTEN }

/**
 * Why a column linked to the set stays out of it: [FITS] it already holds a value of size `S`; [CUT] a value of size `S`
 * is cut before it is written there, without an error; [DOUBTS] it is written with the value only with doubts
 * ([WrittenColumn.doubts]) and does not fit; [UNKNOWN] whether it fits is not known.
 */
enum class GrowLeftOutWhy { FITS, CUT, DOUBTS, UNKNOWN }

/**
 * A column of the set: [column] with its [type] today (null when the index does not know it), the [round] it joined in (1 for those linked to the column
 * asked about), [reason] ([GrowReason]) and the column it joined [from]; [foreignKey] the key (`OWNER.NAME`) for
 * [GrowReason.PARENT] and [GrowReason.CHILD]; [path] and [line] the first write for [GrowReason.WRITTEN].
 */
@Serializable
data class GrowMember(
    val column: EntitySummary,
    val type: ColumnSize?,
    val round: Int,
    val reason: String,
    val from: EntitySummary,
    val foreignKey: String? = null,
    val path: String? = null,
    val line: Int? = null
)

/**
 * A column linked to a column of the set as a member would be, with its [type] (null when not known), left out [why] ([GrowLeftOutWhy]): the [verdict] of a
 * value of size `S` in it (with [verdictReason]), the [doubts] of a written one.
 */
@Serializable
data class GrowLeftOut(
    val column: EntitySummary,
    val type: ColumnSize?,
    val round: Int,
    val reason: String,
    val from: EntitySummary,
    val why: String,
    val verdict: String,
    val verdictReason: String? = null,
    val doubts: List<String>? = null,
    val foreignKey: String? = null,
    val path: String? = null,
    val line: Int? = null
)

/**
 * The columns that must grow with a column ([column] its type) to the size [size] ([sizeGiven] when asked; else the
 * column's): the [members] by round, then by key, [rounds] rounds of them, counted [byReason]; [leftOut] the columns
 * linked to them that stay out, counted [byWhy]; [notFollowed] the writes of the members' values not followed on.
 * [stopped] is set when the set stopped before no more columns joined: it passed the bound of members, or the time
 * for following written columns ran out; it says which, and what was not followed.
 */
@Serializable
data class GrowSet(
    val column: ColumnSize,
    val size: Int,
    val sizeGiven: Boolean,
    val rounds: Int,
    val members: List<GrowMember>,
    val byReason: List<Count>,
    val leftOut: List<GrowLeftOut>,
    val byWhy: List<Count>,
    val notFollowed: List<Count>,
    val stopped: String? = null
)

/**
 * Builds a [GrowSet]: from the column asked about, round after round, the columns linked to those that joined in the
 * last round ([GrowReason]) and that a value of size `S` does not fit join, until none does; a column of a view follows
 * its tables and never joins. Past [bound] members it stops after the round; once following the written columns has
 * taken [budgetMillis], it follows no more of them; either way it says so.
 */
internal class GrowSetReader(
    private val connection: Connection,
    private val written: WrittenColumnsReader,
    private val bound: Int = GROW_SET_BOUND,
    private val budgetMillis: Long = GROW_SET_BUDGET_MILLIS,
    private val clock: () -> Long = System::nanoTime,
    /** The columns written with the value of a column, one link away ([WrittenColumnsReader.linksFrom]). */
    private val follow: (Long, Against, MutableMap<String, Long>) -> List<Pair<Long, WrittenColumn>> = written::linksFrom
) {
    private class Link(val column: Long, val reason: GrowReason, val from: Long, val foreignKey: String? = null, val row: WrittenColumn? = null)

    fun read(key: String, size: Int?): GrowSet? {
        val (id, datatype) = connection.query(
            "SELECT e.id, d.datatype FROM entity e LEFT JOIN declared_text d ON d.entity_id = e.id WHERE e.key = ?", listOf(key)
        ) { it.getLong(1) to it.getString(2) }.singleOrNull() ?: return null
        val own = written.columnSize(datatype)
        val compared = size ?: own.length ?: throw InvalidQueryException("$key has no size in the index: pass size, the size it grows to.")
        val against = Against(compared, own.unit, scale = own.scale)
        val members = ArrayList<GrowMember>()
        val leftOut = LinkedHashMap<Long, GrowLeftOut>()
        val notFollowed = sortedMapOf<String, Long>()
        val inSet = hashSetOf(id)
        var frontier = listOf(id)
        var round = 0
        val deadline = clock() + budgetMillis * 1_000_000
        var unwalked = 0
        while (frontier.isNotEmpty() && members.size <= bound && unwalked == 0) {
            round++
            val links = ArrayList(keyLinks(frontier))
            unwalked = followWritten(frontier, against, notFollowed, deadline, links)
            val candidates = links.filter { it.column !in inSet }
            val types = types(candidates.map { it.column }.toSet())
            val views = viewColumns(candidates.map { it.column }.toSet())
            val next = ArrayList<Long>()
            for (link in candidates.sortedWith(compareBy({ written.entity(it.column).key }, { it.reason.ordinal }))) {
                if (link.column in inSet || link.column in views) continue
                val (member, out) = judge(link, round, types[link.column], against)
                if (member != null) {
                    inSet += link.column
                    next += link.column
                    leftOut.remove(link.column)
                    members += member
                } else if (link.column !in leftOut) {
                    leftOut[link.column] = out!!
                }
            }
            frontier = next
        }
        val stopped = stoppedText(unwalked, frontier.isNotEmpty(), round)
        val out = leftOut.values.sortedWith(compareBy({ GrowLeftOutWhy.valueOf(it.why).ordinal }, { it.round }, { it.column.key }))
        return GrowSet(
            own, compared, size != null, members.maxOfOrNull { it.round } ?: 0, members,
            GrowReason.entries.mapNotNull { r -> members.count { it.reason == r.name }.takeIf { it > 0 }?.let { Count(r.name, it.toLong()) } },
            out, GrowLeftOutWhy.entries.mapNotNull { w -> out.count { it.why == w.name }.takeIf { it > 0 }?.let { Count(w.name, it.toLong()) } },
            notFollowed.map { (reason, count) -> Count(reason, count) }, stopped
        )
    }

    /**
     * Adds to [links] the written columns of each column of [frontier], in order, until [deadline]; returns how many
     * columns were not followed in time.
     */
    private fun followWritten(frontier: List<Long>, against: Against, notFollowed: MutableMap<String, Long>, deadline: Long, links: MutableList<Link>): Int {
        for ((i, from) in frontier.withIndex()) {
            if (clock() >= deadline) return frontier.size - i
            follow(from, against, notFollowed).mapTo(links) { (column, row) -> Link(column, GrowReason.WRITTEN, from, row = row) }
        }
        return 0
    }

    /**
     * Why the set stopped before no more columns joined, if it did: [unwalked] columns of [round] not followed in time,
     * or the bound passed while [more] columns were to follow.
     */
    private fun stoppedText(unwalked: Int, more: Boolean, round: Int): String? = when {
        unwalked > 0 -> "Following the written columns took over ${budgetMillis / 1000} s: those of $unwalked column(s) of round " +
            "$round were not followed, nor anything past that round; ask again from one of the last columns."
        more -> "The set passed $bound columns at round $round and stopped there: the columns that joined " +
            "in that round were not followed on; ask again from one of them."
        else -> null
    }

    /** [link] at [round] as a member, when a value of size `S` ([against]) surely does not fit its column of [datatype]; else as left out. */
    private fun judge(link: Link, round: Int, datatype: String?, against: Against): Pair<GrowMember?, GrowLeftOut?> {
        val decided = written.verdict(datatype, against)
        val verdict = link.row?.verdict ?: decided.verdict.name
        val sure = link.row?.sure ?: true
        val column = written.entity(link.column)
        val type = datatype?.let(written::columnSize)
        val from = written.entity(link.from)
        if (verdict == Verdict.SMALLER.name && sure) {
            return GrowMember(column, type, round, link.reason.name, from, link.foreignKey, link.row?.path, link.row?.line) to null
        }
        val why = when {
            verdict == Verdict.FITS.name -> GrowLeftOutWhy.FITS
            verdict == Verdict.CUT.name -> GrowLeftOutWhy.CUT
            !sure -> GrowLeftOutWhy.DOUBTS
            else -> GrowLeftOutWhy.UNKNOWN
        }
        return null to GrowLeftOut(column, type, round, link.reason.name, from, why.name, verdict, link.row?.verdictReason ?: decided.reason?.name,
            link.row?.doubts?.ifEmpty { null }, link.foreignKey, link.row?.path, link.row?.line)
    }

    /** The columns the foreign keys of [columns] reference, and those of the foreign keys that reference them, at the same position. */
    private fun keyLinks(columns: List<Long>): List<Link> {
        val json = columns.joinToString(",", "[", "]")
        val parents = connection.query(
            """SELECT c.column_id, rc.column_id, k.owner || '.' || k.name
               FROM dictionary_key_column c JOIN dictionary_key k ON k.id = c.key_id AND k.kind = 'FOREIGN_KEY'
               JOIN dictionary_key_column rc ON rc.key_id = k.referenced_id AND rc.position = c.position JOIN entity f ON f.id = c.column_id
               WHERE c.column_id IN (SELECT value FROM json_each(?)) AND rc.column_id IS NOT NULL ORDER BY f.key, k.id""", listOf(json)
        ) { Link(it.getLong(2), GrowReason.PARENT, it.getLong(1), it.getString(3)) }
        val children = connection.query(
            """SELECT rc.column_id, c.column_id, k.owner || '.' || k.name
               FROM dictionary_key_column rc JOIN dictionary_key k ON k.referenced_id = rc.key_id AND k.kind = 'FOREIGN_KEY'
               JOIN dictionary_key_column c ON c.key_id = k.id AND c.position = rc.position JOIN entity f ON f.id = rc.column_id
               WHERE rc.column_id IN (SELECT value FROM json_each(?)) AND c.column_id IS NOT NULL ORDER BY f.key, rc.key_id, k.id""", listOf(json)
        ) { Link(it.getLong(2), GrowReason.CHILD, it.getLong(1), it.getString(3)) }
        return parents + children
    }

    private fun types(columns: Set<Long>): Map<Long, String?> = if (columns.isEmpty()) emptyMap() else connection.query(
        "SELECT e.id, d.datatype FROM entity e LEFT JOIN declared_text d ON d.entity_id = e.id WHERE e.id IN (SELECT value FROM json_each(?))",
        listOf(columns.joinToString(",", "[", "]"))
    ) { it.getLong(1) to it.getString(2) }.toMap()

    /** The columns of [columns] that belong to a view. */
    private fun viewColumns(columns: Set<Long>): Set<Long> = if (columns.isEmpty()) emptySet() else connection.query(
        "SELECT e.id FROM entity e JOIN entity p ON p.id = e.parent_id WHERE e.id IN (SELECT value FROM json_each(?)) AND p.kind IN ('VIEW', 'MATERIALIZED_VIEW')",
        listOf(columns.joinToString(",", "[", "]"))
    ) { it.getLong(1) }.toSet()
}

/** The members past which a [GrowSet] stops after the round. */
const val GROW_SET_BOUND = 300

/** How long a [GrowSet] follows the written columns of its members, at most. */
const val GROW_SET_BUDGET_MILLIS = 6000L
