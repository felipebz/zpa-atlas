//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.atlas.query.PlaceReader.Companion.SCOPE
import java.sql.Connection
import java.sql.ResultSet
import java.util.*

/**
 * The places a column's value is read into in PL/SQL (`column_place`): those of the column itself and, marked, those of
 * the view columns computed from it, through every level of views, the way "who uses" follows views. Each place's
 * [Verdict] against the size asked for is decided here, as it is read ([PlaceVerdicts]).
 */
internal class PlaceReader(private val connection: Connection) {
    private val forms = FormsLines(connection)
    private val formsCallers = FormsCallers(connection)
    /**
     * The class of each place, in the order of [CLASS_ORDER]: with [concatenated], only the places where the value lands
     * alone (false) or as a part of a concatenation (true).
     */
    fun counts(columnId: Long, concatenated: Boolean? = null): List<Count> {
        val counts = connection.query(
            "$SCOPE SELECT p.class, count(*) FROM column_place p WHERE p.column_id IN (SELECT id FROM viewed)${which(concatenated)} GROUP BY p.class",
            listOf(columnId)) { it.getString(1) to it.getLong(2) }.toMap()
        return CLASS_ORDER.mapNotNull { name -> counts[name]?.let { Count(name, it) } }
    }

    /** How many places of the column [columnId] the value lands in alone (false) or as a part of a concatenation (true). */
    fun total(columnId: Long, concatenated: Boolean): Int = connection.query(
        "$SCOPE SELECT count(*) FROM column_place p WHERE p.column_id IN (SELECT id FROM viewed)${which(concatenated)}", listOf(columnId)
    ) { it.getInt(1) }.single()

    /** The places of the column [key] under [filter], by routine: [limit] groups from [offset]; null when there is no such entity. */
    fun groups(key: String, filter: PlaceFilter, offset: Int, limit: Int): PlaceGroupsPage? {
        val read = read(key, filter) ?: return null
        val groups = read.listed.groupBy { it.groupKey }.values.map { rows ->
            val first = rows.first()
            val sorted = rows.sortedWith(compareBy({ it.place.line }, { it.place.column }, { it.id }))
            PlaceGroup(first.place.container, first.routine, first.packageName, null, first.place.path,
                rows.count { it.place.verdict == Verdict.SMALLER.name }, rows.size, sorted.map { it.place }, rows.count { it.place.verdict == Verdict.MASKED.name })
        }
        // Overloads of one package with the same name: their parameters tell them apart.
        val overloaded = groups.filter { it.container != null }.groupBy { it.packageName to it.routine }
            .filterValues { same -> same.mapTo(HashSet()) { it.container!!.key.removeSuffix(BODY) }.size > 1 }.values.flatten().toSet()
        val ordered = groups.map { if (it in overloaded) it.copy(parameters = parameters(it.container!!.display, it.routine)) else it }
            .sortedWith(compareByDescending<PlaceGroup> { it.smaller }.thenByDescending { it.masked }.thenBy { it.routine }.thenBy { it.packageName.orEmpty() }
                .thenBy { it.path }.thenBy { it.container?.key.orEmpty() })
        val groupsShown = ordered.drop(offset).take(limit)
        val shown = shown(groupsShown.flatMap { it.rows })
        val page = groupsShown.map { group -> group.copy(rows = group.rows.map { located(it, shown[it]) }) }
        val next = (offset + page.size).takeIf { it < ordered.size }
        return PlaceGroupsPage(
            read.column, read.size, filter.size != null, read.counts, read.verdicts, read.listed.size, groups.size, read.filtered.size,
            read.filtered.mapTo(HashSet()) { it.groupKey }.size, read.concatenatedCount, read.optionUnit, read.optionSized, read.fitsUpTo, offset, page, next,
            (ordered.size - offset - page.size).coerceAtLeast(0), EntityReader(connection).parentColumns(key)
        )
    }

    /**
     * The places [rows] lists for [filter], counted by [dimensions]: the target (by its written name when it has no
     * entity), the file (a Forms module's), the verdict, the column read; null when there is no such entity.
     */
    fun grouped(key: String, filter: PlaceFilter, dimensions: List<PlaceDimension>, offset: Int, limit: Int): PlaceCountsPage? {
        val read = read(key, filter) ?: return null
        val groups = groupPage(dimensions.map { it.name }, read.listed.map { it.place }, offset, limit) { place ->
            dimensions.map { dimension ->
                when (dimension) {
                    PlaceDimension.TARGET -> if (place.target != null) GroupValue(entity = place.target) else GroupValue(text = place.targetWritten)
                    PlaceDimension.FILE -> GroupValue(path = place.path)
                    PlaceDimension.VERDICT -> GroupValue(text = place.verdict)
                    PlaceDimension.COLUMN -> GroupValue(entity = place.read)
                }
            }
        }
        return PlaceCountsPage(read.column, read.size, filter.size != null, read.verdicts, read.listed.size, read.concatenatedCount, groups.dimensions,
            groups.groups, groups.totalGroups, offset, groups.nextOffset, read.sharedPlaces)
    }

    /** The places of the column [key] under [filter] as rows, by verdict, file and line: [limit] from [offset]; null when there is no such entity. */
    fun rows(key: String, filter: PlaceFilter, offset: Int, limit: Int): ColumnPlacePage? {
        val read = read(key, filter) ?: return null
        val sorted = read.listed.sortedWith(compareBy({ Verdict.valueOf(it.place.verdict).ordinal }, { it.place.path }, { it.place.line }, { it.place.column }, { it.id }))
        val rows = sorted.drop(offset).take(limit).map { it.place }
        val shown = shown(rows)
        val page = rows.map { located(it, shown[it]) }
        return ColumnPlacePage(read.column, read.size, filter.size != null, read.counts, read.verdicts, sorted.size, read.concatenatedCount,
            read.optionUnit, read.optionSized, read.fitsUpTo, offset, page, (offset + page.size).takeIf { it < sorted.size }, EntityReader(connection).parentColumns(key),
            read.sharedPlaces)
    }

    /** [place] with the line it [shows], and in a Forms module the code its lines are in. */
    private fun located(place: ColumnPlace, shows: PlaceLine?) = place.copy(
        shown = shows, code = place.line?.let { forms.codeAt(place.path, it) },
        callCode = place.callPath?.let { path -> place.callLine?.let { forms.codeAt(path, it) } }
    )

    /**
     * The line each of [places] shows, read in one statement: for a value passed to a parameter, the argument of the
     * call that passes it; else the read of the column (the view column of a place read through a view) in the place's
     * own statement that gives this target its value ([itemRead]); else the target, marked as written. A place in no
     * code (a Forms block's query) shows none.
     */
    private fun shown(places: List<ColumnPlace>): Map<ColumnPlace, PlaceLine> {
        val ids = places.mapNotNull { placeIds[it] }
        if (ids.isEmpty()) return emptyMap()
        fun span(text: String?) = text?.split(',')?.map { it.toInt() }
        val lines = HashMap<Long, PlaceLine>()
        for (chunk in ids.chunked(500)) loadStatements(chunk)
        for (chunk in ids.chunked(500)) connection.query(
            """SELECT p.id, f.path, p.start_line, p.start_col, p.end_line, p.end_col, p.call_path, p.call_line,
                      (SELECT a.start_line || ',' || a.start_col || ',' || a.end_line || ',' || a.end_col FROM call_argument a
                       JOIN occurrence c ON c.id = a.occurrence_id JOIN source_file cf ON cf.id = c.file_id
                       WHERE p.source = 'IN_ARGUMENT' AND cf.path = p.call_path AND a.start_line = p.call_line AND a.parameter_entity_id = p.argument_parameter_id
                       ORDER BY a.start_col LIMIT 1),
                      p.statement_id, p.source, p.column_id, p.target_written
               FROM column_place p JOIN source_file f ON f.id = p.file_id WHERE p.start_line IS NOT NULL AND p.id IN (${chunk.joinToString(",") { "?" }})""",
            chunk
        ) { rs ->
            val argument = span(rs.getString(9))
            val statement = (rs.getObject(10) as Number?)?.toLong()
            val target = listOf(rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getInt(6))
            val read = statement?.let { itemRead(it, rs.getLong(12), target) }
            fun at(path: String, span: List<Int>) = PlaceLine(path, span[0], span[1], span[3].takeIf { span[2] == span[0] })
            val line = when {
                argument != null -> at(rs.getString(7), argument)
                // A call whose argument the index did not tie to the parameter: its line, nothing marked.
                rs.getString(11) == "IN_ARGUMENT" && rs.getString(7) != null && rs.getObject(8) != null -> PlaceLine(rs.getString(7), rs.getInt(8), 0, 0)
                read != null -> at(rs.getString(2), read)
                // The place's span is where the value lands (an assignment's `:=`): the target is found on its line as written.
                else -> at(rs.getString(2), target).copy(target = rs.getString(13))
            }
            lines[rs.getLong(1)] = line.copy(code = forms.codeAt(line.path, line.line))
        }
        return places.mapNotNull { place -> placeIds[place]?.let { id -> lines[id]?.let { place to it } } }.toMap()
    }

    /**
     * The read of the column [column] in the statement [statement] that gives the target at [target] its value: the
     * statement's targets of that column, in order, take the last as many reads of it before the first of them, in
     * order (the items of a `SELECT` list or a `RETURNING` clause, after a `SET` or a `WHERE` of an `UPDATE` or a
     * `DELETE`). With fewer reads than targets, the statement's first read; with none, null.
     */
    private fun itemRead(statement: Long, column: Long, target: List<Int>): List<Int>? {
        val reads = statementReads[statement to column].orEmpty().distinct().sortedWith(compareBy({ it[0] }, { it[1] }))
        if (reads.isEmpty()) return null
        val targets = statementTargets[statement to column].orEmpty().distinct().sortedWith(compareBy({ it.first }, { it.second }))
        val index = targets.indexOf(target[0] to target[1])
        val first = targets.firstOrNull() ?: return reads.first()
        val before = reads.filter { it[0] < first.first || it[0] == first.first && it[1] < first.second }
        return if (index >= 0 && before.size >= targets.size) before[before.size - targets.size + index] else reads.first()
    }

    private val statementReads = HashMap<Pair<Long, Long>, MutableList<List<Int>>>()
    private val statementTargets = HashMap<Pair<Long, Long>, MutableList<Pair<Int, Int>>>()

    /**
     * The column reads and the place targets of the statements of the places [ids]: the page's statements and columns
     * first, by the places' primary key, then the reads by `occurrence_entity_roles` and the targets by
     * `column_place_column`, each among the page's columns only (what [itemRead] looks up), not a scan of either table.
     */
    private fun loadStatements(ids: List<Long>) {
        val pairs = connection.query(
            "SELECT DISTINCT statement_id, column_id FROM column_place WHERE statement_id IS NOT NULL AND id IN (${ids.joinToString(",") { "?" }})", ids
        ) { it.getLong(1) to it.getLong(2) }
        if (pairs.isEmpty()) return
        val statements = pairs.map { it.first }.distinct()
        val columns = pairs.map { it.second }.distinct()
        val filter = "IN (${columns.joinToString(",") { "?" }}) AND statement_id IN (${statements.joinToString(",") { "?" }})"
        connection.query(
            """SELECT statement_id, entity_id, start_line, start_col, end_line, end_col FROM occurrence
               WHERE entity_id $filter AND (',' || roles || ',') NOT LIKE '%,WRITE,%'""", columns + statements
        ) { rs -> statementReads.getOrPut(rs.getLong(1) to rs.getLong(2)) { ArrayList() } += listOf(rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getInt(6)) }
        connection.query("SELECT statement_id, column_id, start_line, start_col FROM column_place WHERE column_id $filter", columns + statements) { rs ->
            statementTargets.getOrPut(rs.getLong(1) to rs.getLong(2)) { ArrayList() } += rs.getInt(3) to rs.getInt(4)
        }
    }

    /** The `column_place` id of each place read, by identity. */
    private val placeIds = java.util.IdentityHashMap<ColumnPlace, Long>()

    /** A place as read, with what its group and the text filter need. */
    private class Row(val id: Long, val place: ColumnPlace, val packageName: String?, val at: String = "", val asked: Long = 0) {
        val groupKey: String get() = place.container?.key ?: "file:${place.path}"
        val routine: String get() = place.container?.name ?: place.path.substringAfterLast('/')
    }

    /**
     * The places of [key] under [filter]: [filtered] under every filter but the verdict one, [listed] under every filter,
     * [counts] of [filtered] by verdict.
     */
    private class Read(
        val column: ColumnSize, val size: Int?, val counts: List<VerdictCount>, val verdicts: List<String>, val filtered: List<Row>,
        val listed: List<Row>, val concatenatedCount: Int, val optionUnit: String?, val optionSized: Int?, val fitsUpTo: List<SizeCount>
    ) {
        /** The places listed that take the value of several of the columns read; null when none does. */
        val sharedPlaces: Int? get() = listed.count { it.place.alsoReads != null }.takeIf { it > 0 }
    }

    private fun read(key: String, filter: PlaceFilter): Read? {
        val (id, datatype) = connection.query(
            "SELECT e.id, d.datatype FROM entity e LEFT JOIN declared_text d ON d.entity_id = e.id WHERE e.key = ?", listOf(key)
        ) { it.getLong(1) to it.getString(2) }.singleOrNull() ?: return null
        val optionUnit = connection.query("SELECT nls_length_semantics FROM run") { it.getString(1) }.single()
        val own = PlaceVerdicts.size(datatype, optionUnit)
        val column = ColumnSize(own?.datatype, own?.length, own?.unit, own?.scale)
        val size = filter.size ?: own?.length
        val others = growingColumns(connection, filter.alsoRead)
        // With other columns read, a place of one of them anchored to the column asked about follows it, as one anchored to a member does.
        val growing = growingColumns(connection, filter.growing) + (if (others.isEmpty()) emptySet() else setOf(id))
        val read = (listOf(id) + others).distinct().joinToString(",", "[", "]")
        val rows = connection.query(
            """$SCOPE_ALL SELECT r.key, r.kind, r.display, r.external, r.name, p.column_id NOT IN (SELECT value FROM json_each(?)), p.source, p.bulk, f.path, p.start_line, p.start_col,
                      c.key, c.kind, c.display, c.external, c.name, p.target_written,
                      t.key, t.kind, t.display, t.external, t.name, p.field, p.class, p.declared_type, p.length, p.length_unit,
                      s.key, s.kind, s.display, s.external, s.name, p.reason, p.scale, p.parameter_mode, p.functions,
                      a.key, a.kind, a.display, a.external, a.name, g.key, g.kind, g.display, g.external, g.name,
                      p.call_count, p.call_path, p.call_line, p.concatenated,
                      p.unit_source, p.unit_compiled_owner, p.unit_compiled_name, p.unit_compiled_type, sd.datatype, cp.name, p.id,
                      p.type_source_id, p.number_shown, p.mask_digits,
                      p.file_id || '|' || coalesce('s' || p.statement_id, 'a' || p.start_line || ':' || p.start_col, 'p' || p.id) || '|' ||
                      coalesce(p.target_entity_id, p.target_written) || '|' || coalesce(p.field, '') || '|' || p.source,
                      (SELECT v.asked FROM viewed v JOIN entity a ON a.id = v.asked WHERE v.id = p.column_id ORDER BY a.key LIMIT 1), ${Kept.columns("p")}
               FROM column_place p JOIN entity r ON r.id = p.column_id JOIN source_file f ON f.id = p.file_id
               LEFT JOIN entity c ON c.id = p.container_entity_id LEFT JOIN entity cp ON cp.id = c.parent_id
               LEFT JOIN entity t ON t.id = p.target_entity_id
               LEFT JOIN entity s ON s.id = p.type_source_id LEFT JOIN declared_text sd ON sd.entity_id = p.type_source_id
               LEFT JOIN entity a ON a.id = p.argument_parameter_id LEFT JOIN entity g ON g.id = p.argument_routine_id
               WHERE p.column_id IN (SELECT id FROM viewed) ORDER BY r.key, p.id""",
            listOf(read, read)
        ) { rs -> row(rs, optionUnit, size, column, growing) }.let(::shared)
        val words = filter.text?.lowercase(Locale.ROOT)?.split(WHITESPACE)?.filter { it.isNotEmpty() }.orEmpty()
        val files = filter.paths.paths(connection)
        val matching = rows.filter { (files == null || it.place.path in files) && matches(it, filter, words) }
        val filtered = if (filter.concatenated) matching else matching.filter { !it.place.concatenated }
        val byVerdict = filtered.groupingBy { it.place.verdict }.eachCount()
        // OWN_SIZE only without a size to compare with; CUT and MASKED, of few places, only when a place has it.
        val named = Verdict.entries.filter { (it != Verdict.OWN_SIZE || size == null) && ((it != Verdict.CUT && it != Verdict.MASKED) || byVerdict.containsKey(it.name)) }
        val listed = filter.listed
        return Read(
            column, size, named.map { VerdictCount(it.name, byVerdict[it.name] ?: 0) }, Verdict.entries.filter { it in listed }.map { it.name },
            filtered, filtered.filter { Verdict.valueOf(it.place.verdict) in listed }, matching.count { it.place.concatenated },
            // How a length without a unit counts tells nothing of the places of a number, a date or a raw.
            optionUnit.takeIf { PlaceVerdicts.holdsText(datatype) != false },
            filtered.count { it.place.unitSource == "OPTION" }.takeIf { PlaceVerdicts.holdsText(datatype) != false },
            filtered.mapNotNull { it.place.fitsUpTo }.groupingBy { it }.eachCount().toSortedMap().map { (s, n) -> SizeCount(s, n) }
        )
    }

    /**
     * The place on the current row of [rs], with its verdict against [size] and [column], recorded in [placeIds]; one
     * anchored to a column of [growing] follows the change, as one anchored to [column] does.
     */
    private fun row(rs: ResultSet, optionUnit: String, size: Int?, column: ColumnSize, growing: Set<Long>): Row {
        fun summary(first: Int) = rs.getString(first)?.let { EntitySummary(it, rs.getString(first + 1), rs.getString(first + 2), rs.getInt(first + 3) == 1, rs.getString(first + 4)) }
        fun int(index: Int) = (rs.getObject(index) as Number?)?.toInt()
        val placeClass = rs.getString(24)
        val decidedClass = if (placeClass == "ANCHORED_ELSEWHERE" && (rs.getObject(58) as Number?)?.toLong() in growing) "ANCHORED_TO_COLUMN" else placeClass
        val length = int(26)
        val unit = rs.getString(27)
        val concatenated = rs.getInt(50) == 1
        val other = if (placeClass == "ANCHORED_ELSEWHERE") PlaceVerdicts.size(rs.getString(55), optionUnit) else null
        val kept = Kept.read(rs, 63)
        // The most that lands is told where a size is compared with it; an exact length for any target.
        val limit = PlaceVerdicts.limit(kept, size, column.unit).takeIf { kept?.exact == null && (placeClass == "FIXED_SIZE" || placeClass == "ANCHORED_ELSEWHERE") }
        val maskDigits = int(60)
        val own = OwnSize(length, unit, rs.getInt(59) == 1, maskDigits)
        val against = Against(size, column.unit, kept, column.scale)
        val decided = PlaceVerdicts.decide(decidedClass, own, other, against, concatenated)
        val fitsUpTo = PlaceVerdicts.fitsUpTo(decidedClass, own, other, against, concatenated)
        val (shown, shownUnit, unitSource) = when {
            placeClass == "FIXED_SIZE" -> Triple(length, unit, rs.getString(51))
            other?.length != null -> Triple(other.length, other.unit,
                if (other.unit == "BYTE" || other.unit == "CHAR") if (other.unitWritten) "WRITTEN" else "OPTION" else null)
            else -> Triple(null, null, null)
        }
        val compiledIn = rs.getString(52)?.let { CompiledIn(it, rs.getString(53), rs.getString(54)) }
        val place = ColumnPlace(
            summary(1)!!, rs.getInt(6) == 1, rs.getString(7), rs.getInt(8) == 1, rs.getString(9), int(10), int(11),
            summary(12), rs.getString(17), summary(18), rs.getString(23), placeClass, rs.getString(25), length, unit, summary(28),
            rs.getString(33), int(34), rs.getString(35), rs.getString(36)?.split(',').orEmpty(), summary(37), summary(42),
            int(47), rs.getString(48), int(49), concatenated,
            decided.verdict.name, decided.reason?.name, shown, shownUnit, unitSource, compiledIn, decided.room, kept = limit?.length, keptUnit = limit?.unit,
            exactLength = kept?.exact,
            fitsUpTo = fitsUpTo,
            maskDigits = maskDigits,
            callersNotFollowed = FORMS_CODE.takeIf { rs.getString(35) != null && rs.getString(18)?.let { it.startsWith("forms:") && formsCallers.notFollowed(it) } == true }
        )
        return Row(rs.getLong(57), place, rs.getString(56), rs.getString(61), rs.getLong(62)).also { placeIds[place] = it.id }
    }

    /**
     * [rows] with, on each place where one target takes the value of several of the columns asked about (in one statement
     * or one assignment), the others it takes ([ColumnPlace.alsoReads]). A view column counts as the column asked about
     * it is computed from, so a place reading a column and a view over it is not shared.
     */
    private fun shared(rows: List<Row>): List<Row> {
        val byPlace = rows.groupBy { it.at }.filterValues { same -> same.mapTo(HashSet()) { it.asked }.size > 1 }
        if (byPlace.isEmpty()) return rows
        val asked = HashMap<Long, EntitySummary>()
        return rows.map { row ->
            val others = byPlace[row.at]?.map { it.asked }?.distinct()?.filter { it != row.asked } ?: return@map row
            val place = row.place.copy(alsoReads = others.map { id -> asked.getOrPut(id) { summary(connection, id) } })
            Row(row.id, place, row.packageName, row.at, row.asked).also { placeIds[it.place] = it.id }
        }
    }

    /** Whether [row] is of the source of [filter] and has every one of [words] in its target, field, routine, package or path. */
    private fun matches(row: Row, filter: PlaceFilter, words: List<String>): Boolean {
        if (filter.source != null && row.place.source != filter.source) return false
        if (words.isEmpty()) return true
        val place = row.place
        val text = listOfNotNull(place.targetWritten, place.field, place.container?.display, row.packageName, place.path)
            .joinToString("\u0000").lowercase(Locale.ROOT)
        return words.all { it in text }
    }

    /** The parameters of the routine [name] in [display] (`PK_LV.SHOW_LV(P_ID IN NUMBER,P_OUT OUT VARCHAR2)`): `(P_ID IN NUMBER, P_OUT OUT VARCHAR2)`. */
    private fun parameters(display: String, name: String): String? {
        val start = display.lastIndexOf("$name(").takeIf { it >= 0 }?.let { it + name.length } ?: return null
        var depth = 0
        val parts = ArrayList<String>()
        val part = StringBuilder()
        for (char in display.substring(start)) {
            when {
                char == '(' && depth++ == 0 -> continue
                char == ')' && --depth == 0 -> {
                    parts += part.toString().trim()
                    return "(" + parts.filter { it.isNotEmpty() }.joinToString(", ") + ")"
                }
                char == ',' && depth == 1 -> {
                    parts += part.toString().trim()
                    part.clear()
                    continue
                }
            }
            part.append(char)
        }
        return null
    }

    /** The columns whose value is read into the entity [targetId], or into one of its fields. */
    fun receives(targetId: Long): List<EntitySummary> = connection.query(
        """SELECT DISTINCT e.key, e.kind, e.display, e.external, e.name FROM column_place p JOIN entity e ON e.id = p.column_id
           WHERE p.target_entity_id = ? ORDER BY e.key""", listOf(targetId), ::entitySummary
    )

    /** The condition on `p.concatenated` that keeps the places [concatenated] says, none for all of them. */
    private fun which(concatenated: Boolean?) = when (concatenated) {
        null -> ""
        true -> " AND p.concatenated = 1"
        false -> " AND p.concatenated = 0"
    }

    companion object {
        /** The classes in the order the counts of a column's page list them. */
        val CLASS_ORDER = listOf("FIXED_SIZE", "UNKNOWN", "CALLER_DECIDES", "ANCHORED_ELSEWHERE", "NO_SIZE", "ANCHORED_TO_COLUMN")

        /** The end of the key of a routine's body, which its spec's key lacks. */
        private const val BODY = "@BODY"

        private val WHITESPACE = Regex("\\s+")

        /** The column `?` and the view columns computed from it, transitively (`VIEW_BASE` edges, one hop per view). */
        private const val SCOPE = """WITH RECURSIVE viewed(id) AS (
            SELECT ? UNION SELECT r.from_id FROM relation r JOIN viewed v ON r.to_id = v.id AND r.kind = 'VIEW_BASE')"""

        /** [SCOPE] from each of the columns of a JSON list, each view column with the column of the list it is computed from. */
        private const val SCOPE_ALL = """WITH RECURSIVE viewed(id, asked) AS (
            SELECT value, value FROM json_each(?)
            UNION SELECT r.from_id, v.asked FROM relation r JOIN viewed v ON r.to_id = v.id AND r.kind = 'VIEW_BASE')"""
    }
}

/**
 * The ids of the columns [keys] names, which grow with the column asked about; a key that is not a column of the index
 * is refused, by name.
 */
internal fun growingColumns(connection: Connection, keys: Set<String>): Set<Long> {
    if (keys.isEmpty()) return emptySet()
    val found = connection.query(
        "SELECT key, id FROM entity WHERE kind = 'COLUMN' AND key IN (${keys.joinToString(",") { "?" }})", keys.toList()
    ) { it.getString(1) to it.getLong(2) }.toMap()
    val unknown = keys.filter { it !in found }
    if (unknown.isNotEmpty()) throw InvalidQueryException("Not a column of the index, in growing: ${unknown.joinToString(", ")}")
    return found.values.toSet()
}

/**
 * [ColumnPlace.callersNotFollowed] of a parameter of Forms module code that a call of its routine reaches without
 * binding its arguments ([FormsCallers]): those callers' arguments are not places.
 */
const val FORMS_CODE = "FORMS_CODE"

/**
 * Whether a call of the routine of a Forms code parameter leaves its arguments bound to no parameter: an overload the
 * arguments do not decide, an argument list the routine does not take. A package's member has no entity of its own,
 * so its calls are the package's, told apart by the name written.
 */
internal class FormsCallers(private val connection: Connection) {
    private val known = HashMap<String, Boolean>()

    /** For each routine, the names its calls that leave an argument unbound write. */
    private val unbound = HashMap<Long, List<String>>()

    fun notFollowed(parameterKey: String): Boolean = known.getOrPut(parameterKey) {
        val (id, routine) = connection.query("SELECT r.id, r.key FROM entity p JOIN entity r ON r.id = p.parent_id WHERE p.key = ?", listOf(parameterKey)) {
            it.getLong(1) to it.getString(2)
        }.singleOrNull() ?: return@getOrPut false
        val calls = unbound.getOrPut(id) {
            connection.query(
                """SELECT DISTINCT o.written FROM occurrence o WHERE o.entity_id = ? AND instr(',' || o.roles || ',', ',CALL,') > 0
                   AND EXISTS (SELECT 1 FROM call_argument a WHERE a.occurrence_id = o.id AND a.parameter_entity_id IS NULL)""", listOf(id)
            ) { it.getString(1) }
        }
        calls.any { written ->
            val member = parameterKey.removePrefix("$routine.").substringBefore('(', "").ifEmpty { null } ?: return@any true
            written.substringAfterLast('.').trim().uppercase(Locale.ROOT) == member
        }
    }
}
