//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import com.felipebz.zpa.atlas.query.WrittenColumnsReader.Companion.CHUNK
import com.felipebz.zpa.atlas.query.WrittenColumnsReader.Companion.ORACLE_BUILT_IN
import com.felipebz.zpa.atlas.query.WrittenColumnsReader.Companion.fieldRead
import java.sql.Connection
import java.sql.ResultSet

/** A place of a column: its target and field, as [written] at [file] and [line], and what the value goes through on the way. */
internal class LinkPlace(
    val id: Long, val column: Long, val target: Long?, val targetKey: String?, val targetKind: String?, val written: String, val field: String?,
    val functions: List<String>, val concatenated: Boolean, val kept: Kept?, val parameter: Boolean, val file: Long, val line: Int?
) {
    val changed: Boolean get() = functions.isNotEmpty() || concatenated

    companion object {
        val ORDER: Comparator<LinkPlace> = compareBy { it.id }
    }
}

/**
 * A row of `written_value`: the write it is a value of ([occurrence], [row]) in [container], the column written, what
 * the value names, and the line the value is on.
 */
internal class LinkValue(
    val occurrence: Long, val row: Int, val kind: String, val value: String?, val entity: Long?, val field: String?, val columnId: Long?,
    val column: Long, val file: Long, val line: Int?, val container: Long? = null
) {
    val write: Pair<Long, Int> get() = occurrence to row

    companion object {
        val ORDER: Comparator<LinkValue> = compareBy({ it.occurrence }, { it.row })
    }
}

/** A row of `call_argument` of a call of the code, [called] when the index knows the routine: the [parameter] it is bound to and what it names. */
internal class LinkArgument(
    val call: Long, val ordinal: Int, val parameter: Long?, val called: Boolean, val kind: String, val value: String?, val entity: Long?, val field: String?,
    val columnId: Long?, val file: Long, val start: Long, val end: Long
) {
    val id: Pair<Long, Int> get() = call to ordinal
    val line: Int get() = (start / WrittenColumnsReader.LINE_WIDTH).toInt()

    companion object {
        val ORDER: Comparator<LinkArgument> = compareBy({ it.call }, { it.ordinal })
    }
}

/** The read [id] of [LinkValue.entity] inside the expression [value], and what it goes through there. */
internal class LinkRead(val id: Long, val value: LinkValue, val around: LinkAround?) {
    companion object {
        val ORDER: Comparator<LinkRead> = compareBy({ it.id }, { it.value.occurrence }, { it.value.row })
    }
}

/** The column [column] a Forms block writes from its [item], without code. */
internal class LinkBlockWrite(val occurrence: Long, val item: Long, val column: Long, val file: Long) {
    companion object {
        val ORDER: Comparator<LinkBlockWrite> = compareBy { it.occurrence }
    }
}

/** Where [column], any column, is read into the field [field] of [target]. */
internal class LinkLanding(val target: Long, val field: String?, val column: Long, val file: Long, val line: Int?)

/**
 * What a read inside a written expression goes through, [trims] the trim of blanks among it. Told only of a value that
 * some function gives another length, in the expression or on the way to the target read.
 */
internal class LinkAround(val functions: List<String>, val concatenated: Boolean, val trims: String?, val kept: Kept?) {
    /** What the value goes through to land in the column: [place]'s functions, then these. */
    fun over(place: LinkPlace): Triple<List<String>, Boolean, Kept?> =
        if (kept == null && place.kept == null) Triple(place.functions, place.concatenated, null)
        else Triple(functions + place.functions, concatenated || place.concatenated,
            (kept ?: Kept.NOTHING).after(place.kept, functions.any { it == "REPLACE" || it == "REGEXP_REPLACE" }, trims))
}

/**
 * The rows the links from a column are read from ([LinkReading]), each asked for by what it starts at. Every list is by
 * the key of what its rows start at ([KeyOrder]), then in the order of the index: of several ways a value gets to one write, the
 * first stands for the link, and a reading of fewer rows must find the same first one as a reading of all of them.
 */
internal interface LinkEvidence {
    fun placesOf(columns: Collection<Long>): List<LinkPlace>
    fun valuesNaming(entities: Collection<Long>): List<LinkValue>
    fun valuesTyped(columns: Collection<Long>): List<LinkValue>
    fun argumentsNaming(entities: Collection<Long>): List<LinkArgument>
    fun argumentsTyped(columns: Collection<Long>): List<LinkArgument>
    fun readsOf(entities: Collection<Long>): List<LinkRead>
    fun blockWritesFrom(items: Collection<Long>): List<LinkBlockWrite>
    /** The columns read into each of [targets] and its fields, each at one line at least. */
    fun landings(targets: Collection<Long>): List<LinkLanding>

    /** The [targets] written at a line where none of their [landings] is. */
    fun writtenElsewhere(targets: Collection<Long>, landings: List<LinkLanding>): Set<Long>

    /**
     * The targets and fields of [records] that some place reads a column into: a field so filled holds what those
     * columns give, and its type says nothing more.
     */
    fun filledFields(records: Collection<Long>): Set<Pair<Long, String?>>

    /** Each of [parameters] with the ids that stand for it: itself, and the parameter of the same name of its routine's spec or body. */
    fun partners(parameters: Collection<Long>): Map<Long, List<Long>>

    /**
     * The [parameters] whose routine has no body in the index: a routine outside the sources, or a member of a package
     * or type specification whose body is not there.
     */
    fun withoutBody(parameters: Collection<Long>): Set<Long>
}

/** [LinkEvidence] straight from the index, and the same rows by what they lead to: a target, a parameter, a written column. */
internal class LinkRows(private val connection: Connection) : LinkEvidence {
    val order = KeyOrder(connection)

    override fun placesOf(columns: Collection<Long>) = order.sorted(places("p.column_id", columns), LinkPlace.ORDER) { it.column }

    fun placesInto(targets: Collection<Long>) = places("p.target_entity_id", targets).sortedWith(LinkPlace.ORDER)

    private fun places(end: String, ids: Collection<Long>): List<LinkPlace> = chunked(ids) { marks, chunk ->
        connection.query(
            """SELECT p.id, p.column_id, p.target_entity_id, t.key, t.kind, p.target_written, p.field, p.functions, p.concatenated, p.parameter_mode,
                      p.file_id, p.start_line, ${Kept.columns("p")}
               FROM column_place p LEFT JOIN entity t ON t.id = p.target_entity_id WHERE $end IN ($marks)""", chunk
        ) { rs ->
            LinkPlace(rs.getLong(1), rs.getLong(2), longOrNull(rs, 3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7),
                rs.getString(8)?.split(',').orEmpty(), rs.getInt(9) == 1, Kept.read(rs, 13), rs.getString(10) != null, rs.getLong(11), longOrNull(rs, 12)?.toInt())
        }
    }

    override fun valuesNaming(entities: Collection<Long>) = order.sorted(values("w.entity_id", entities), LinkValue.ORDER) { it.entity!! }

    override fun valuesTyped(columns: Collection<Long>) = order.sorted(values("w.column_id", columns), LinkValue.ORDER) { it.columnId!! }

    fun valuesWrittenTo(columns: Collection<Long>) = values(WRITTEN_COLUMN, columns)

    private fun values(end: String, ids: Collection<Long>): List<LinkValue> = chunked(ids) { marks, chunk ->
        connection.query(
            """SELECT w.occurrence_id, w.row_number, w.value_kind, w.value, w.entity_id, w.field, w.column_id, o.entity_id, o.file_id, w.start_line,
                      o.container_entity_id
               FROM written_value w JOIN occurrence o ON o.id = w.occurrence_id
               WHERE $end IN ($marks) AND o.entity_id IS NOT NULL""", chunk
        ) { rs ->
            LinkValue(rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getString(4), longOrNull(rs, 5), rs.getString(6), longOrNull(rs, 7), rs.getLong(8),
                rs.getLong(9), longOrNull(rs, 10)?.toInt(), longOrNull(rs, 11))
        }
    }

    override fun argumentsNaming(entities: Collection<Long>) = order.sorted(arguments("a.entity_id", entities), LinkArgument.ORDER) { it.entity!! }

    override fun argumentsTyped(columns: Collection<Long>) = order.sorted(arguments("a.column_id", columns), LinkArgument.ORDER) { it.columnId!! }

    fun argumentsTo(parameters: Collection<Long>) = arguments("a.parameter_entity_id", parameters)

    // A call the index did not resolve may still name a placeholder entity (`db:~.PKG.RUN`): not a routine it knows.
    private fun arguments(end: String, ids: Collection<Long>): List<LinkArgument> = chunked(ids) { marks, chunk ->
        connection.query(
            """SELECT a.occurrence_id, a.ordinal, a.parameter_entity_id, o.entity_id IS NOT NULL AND o.status <> 'UNRESOLVED', a.value_kind, a.value,
                      a.entity_id, a.field, a.column_id, o.file_id, a.start_line, a.start_col, a.end_line, a.end_col
               FROM call_argument a JOIN occurrence o ON o.id = a.occurrence_id AND coalesce(o.reason, '') <> '$ORACLE_BUILT_IN'
               WHERE $end IN ($marks)""", chunk
        ) { rs ->
            LinkArgument(rs.getLong(1), rs.getInt(2), longOrNull(rs, 3), rs.getInt(4) == 1, rs.getString(5), rs.getString(6), longOrNull(rs, 7), rs.getString(8),
                longOrNull(rs, 9), rs.getLong(10), at(rs.getInt(11), rs.getInt(12)), at(rs.getInt(13), rs.getInt(14)))
        }
    }

    override fun readsOf(entities: Collection<Long>) = order.sorted(reads("r.entity_id", entities), LinkRead.ORDER) { it.value.entity!! }

    fun readsWrittenTo(columns: Collection<Long>) = reads(WRITTEN_COLUMN, columns)

    /** The reads inside the expressions written to a column in the statement that reads. */
    private fun reads(end: String, ids: Collection<Long>): List<LinkRead> = chunked(ids) { marks, chunk ->
        connection.query(
            """SELECT r.id, r.entity_id, w.occurrence_id, w.row_number, o.entity_id, o.file_id, w.start_line, e.key, r.written, v.functions, v.concatenated, v.trims,
                      ${Kept.columns("v")}
               FROM occurrence r JOIN entity e ON e.id = r.entity_id JOIN sql_statement s ON s.id = r.statement_id
               JOIN occurrence o ON o.file_id = r.file_id AND o.start_line BETWEEN s.start_line AND s.end_line AND o.statement_id = r.statement_id AND o.id <> r.id
               JOIN written_value w ON w.occurrence_id = o.id AND w.value_kind = 'EXPRESSION'
               LEFT JOIN written_value_read v ON v.occurrence_id = w.occurrence_id AND v.row_number = w.row_number
                 AND (v.start_line < r.start_line OR v.start_line = r.start_line AND v.start_col <= r.start_col)
                 AND (v.end_line > r.end_line OR v.end_line = r.end_line AND v.end_col >= r.end_col)
               WHERE $end IN ($marks) AND instr(',' || r.roles || ',', ',READ,') > 0 AND r.start_line BETWEEN w.start_line AND w.end_line
                 AND (w.start_line < r.start_line OR w.start_line = r.start_line AND w.start_col <= r.start_col)
                 AND (w.end_line > r.end_line OR w.end_line = r.end_line AND w.end_col >= r.end_col)""", chunk
        ) { rs ->
            LinkRead(
                rs.getLong(1), LinkValue(rs.getLong(3), rs.getInt(4), "EXPRESSION", null, rs.getLong(2), fieldRead(rs.getString(8), rs.getString(9)), null, rs.getLong(5), rs.getLong(6), rs.getInt(7)),
                rs.getObject(11)?.let { LinkAround(rs.getString(10)?.split(',').orEmpty(), rs.getInt(11) == 1, rs.getString(12), Kept.read(rs, 13)) }
            )
        }
    }

    override fun blockWritesFrom(items: Collection<Long>) = order.sorted(blockWrites("o.container_entity_id", items), LinkBlockWrite.ORDER) { it.item }

    fun blockWritesTo(columns: Collection<Long>) = blockWrites(WRITTEN_COLUMN, columns)

    private fun blockWrites(end: String, ids: Collection<Long>): List<LinkBlockWrite> = chunked(ids) { marks, chunk ->
        connection.query(
            """SELECT o.id, o.container_entity_id, o.entity_id, o.file_id FROM occurrence o JOIN entity b ON b.id = o.entity_id AND b.kind = 'COLUMN'
               WHERE $end IN ($marks) AND o.container_entity_id IS NOT NULL AND o.origin = 'FORMS_IMPLICIT' AND instr(',' || o.roles || ',', ',WRITE,') > 0""", chunk
        ) { rs -> LinkBlockWrite(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4)) }
    }

    override fun landings(targets: Collection<Long>): List<LinkLanding> = chunked(targets) { marks, chunk ->
        connection.query("SELECT target_entity_id, field, column_id, file_id, start_line FROM column_place WHERE target_entity_id IN ($marks)", chunk) { rs ->
            LinkLanding(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4), longOrNull(rs, 5)?.toInt())
        }
    }

    override fun writtenElsewhere(targets: Collection<Long>, landings: List<LinkLanding>): Set<Long> = writesElsewhere(targets, landings).mapTo(HashSet()) { it.first }

    /** The writes of [targets] at a line where none of their [landings] is, each with the target's name as written there. */
    fun writesElsewhere(targets: Collection<Long>, landings: List<LinkLanding>): List<Pair<Long, String>> {
        val lines = HashMap<Long, MutableSet<Pair<Long, Int>>>()
        landings.forEach { landing -> landing.line?.let { lines.getOrPut(landing.target) { HashSet() } += landing.file to it } }
        return chunked(targets) { marks, chunk ->
            connection.query(
                "SELECT entity_id, file_id, start_line, written FROM occurrence WHERE entity_id IN ($marks) AND instr(',' || roles || ',', ',WRITE,') > 0", chunk
            ) { rs ->
                val (target, line) = rs.getLong(1) to longOrNull(rs, 3)?.toInt()
                (target to rs.getString(4)).takeIf { line == null || (rs.getLong(2) to line) !in lines[target].orEmpty() }
            }.filterNotNull()
        }
    }

    override fun filledFields(records: Collection<Long>): Set<Pair<Long, String?>> = chunked(records.distinct()) { marks, chunk ->
        connection.query("SELECT DISTINCT target_entity_id, field FROM column_place WHERE target_entity_id IN ($marks)", chunk) { it.getLong(1) to it.getString(2) }
    }.toSet()

    override fun partners(parameters: Collection<Long>): Map<Long, List<Long>> {
        val result = parameters.associateWithTo(LinkedHashMap()) { mutableListOf(it) }
        chunked(parameters) { marks, chunk ->
            connection.query("SELECT e.id, p.id FROM entity e $PARAMETER_PARTNERS WHERE e.id IN ($marks) ORDER BY p.key", chunk) { it.getLong(1) to it.getLong(2) }
        }.forEach { (parameter, twin) -> result.getValue(parameter) += twin }
        return result
    }

    override fun withoutBody(parameters: Collection<Long>): Set<Long> = chunked(parameters) { marks, chunk ->
        connection.query(
            """SELECT p.id FROM entity p JOIN entity r ON r.id = p.parent_id LEFT JOIN entity o ON o.id = r.parent_id
               WHERE p.id IN ($marks) AND (r.external = 1 OR o.kind IN ('PACKAGE', 'TYPE') AND r.key NOT LIKE '%@BODY%'
                 AND NOT EXISTS (SELECT 1 FROM relation i WHERE i.kind = 'IMPLEMENTS' AND (i.from_id = r.id OR i.to_id = r.id)))""", chunk
        ) { it.getLong(1) }
    }.toSet()

    /** The column [id] and the view columns computed from it, through every level of views. */
    fun viewed(id: Long): Set<Long> = connection.query(
        """WITH RECURSIVE viewed(id) AS (SELECT ? UNION SELECT r.from_id FROM relation r JOIN viewed v ON r.to_id = v.id AND r.kind = 'VIEW_BASE')
           SELECT id FROM viewed""", listOf(id)
    ) { it.getLong(1) }.toSet()

    /** For each of [columns], the view columns computed from it ([toViews]), or the columns a view column is computed from, one level away. */
    fun viewEdges(columns: Collection<Long>, toViews: Boolean): Map<Long, List<Long>> {
        val (from, to) = if (toViews) "to_id" to "from_id" else "from_id" to "to_id"
        return chunked(columns) { marks, chunk ->
            connection.query("SELECT $from, $to FROM relation WHERE kind = 'VIEW_BASE' AND $from IN ($marks)", chunk) { it.getLong(1) to it.getLong(2) }
        }.groupBy({ it.first }, { it.second })
    }

    /** Those of [columns] that something writes. */
    fun written(columns: Collection<Long>): Set<Long> = chunked(columns) { marks, chunk ->
        connection.query("SELECT DISTINCT o.entity_id FROM occurrence o WHERE $WRITTEN_COLUMN IN ($marks)", chunk) { it.getLong(1) }
    }.toSet()

    /** For each of [columns] with some, how many writes of it in the code have a statement that gives them no value. */
    fun unvaluedWrites(columns: Collection<Long>): Map<Long, Long> = chunked(columns) { marks, chunk ->
        connection.query(
            """SELECT o.entity_id, count(*) FROM occurrence o WHERE $WRITTEN_COLUMN IN ($marks) AND o.origin <> 'FORMS_IMPLICIT'
               AND NOT EXISTS (SELECT 1 FROM written_value w WHERE w.occurrence_id = o.id) GROUP BY o.entity_id""", chunk
        ) { it.getLong(1) to it.getLong(2) }
    }.toMap()

    /** The kind of each of [entities]. */
    fun kinds(entities: Collection<Long>): Map<Long, String> = chunked(entities.distinct()) { marks, chunk ->
        connection.query("SELECT id, kind FROM entity WHERE id IN ($marks)", chunk) { it.getLong(1) to it.getString(2) }
    }.toMap()

    private fun <T> chunked(ids: Collection<Long>, read: (String, List<Long>) -> List<T>): List<T> =
        ids.chunked(CHUNK).flatMap { chunk -> read(chunk.joinToString(",") { "?" }, chunk) }

    companion object {
        private const val WRITES = "instr(',' || o.roles || ',', ',WRITE,') > 0"

        /** The column an occurrence `o` writes: its other uses, most of a column's, are left out by the index alone. */
        private const val WRITTEN_COLUMN = "$WRITES AND o.entity_id"

        /** A [line] and [column] as one number, in order. */
        fun at(line: Int, column: Int): Long = line.toLong() * WrittenColumnsReader.LINE_WIDTH + column
    }
}
