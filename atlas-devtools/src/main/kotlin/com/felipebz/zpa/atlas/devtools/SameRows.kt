//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.devtools

import org.sqlite.SQLiteConfig
import java.nio.file.Path
import java.sql.Connection
import java.sql.ResultSet
import java.util.*

/**
 * `same-rows`: whether two indexes have the same rows in every table (or every table but some, left out), every column
 * compared. The ids of an index depend on the runs before it, so an id is compared as what it stands for ([RowIds]): an
 * entity by its key, a file by its path, any other row by its file and its position there; the rows of a table go in the
 * order of what identifies them, so named. The run timestamps (`run.started_at`, `run.finished_at`) are skipped and the
 * acquisition time at the end of `run.metadata_origin` (`… at <instant>`) is ignored: they differ between any two runs.
 *
 * The tables the full-text index of the lines is kept in hold ids and are laid out by the runs before: the lines are
 * compared as `source_line`, and what the index finds by its terms, each with the lines that have it and how often. The
 * checksums incremental runs keep of the files (`file_checksum`) are of rows with ids: they are not compared.
 */
object SameRows {
    private val SKIPPED = mapOf("run" to setOf("started_at", "finished_at"), COVERAGE to setOf("id"))
    private val ACQUIRED_AT = Regex(" at \\d{4}-\\d{2}-\\d{2}T[^ ]*$")
    private const val COVERAGE = "coverage_note"
    private const val LINES = "source_line"

    /** What each table of the full-text index is compared by instead. */
    private val COMPARED_AS = mapOf("${LINES}_content" to "the lines of $LINES", "${LINES}_idx" to "the terms of ${LINES}_data")

    /** One line per table (`same` or the first difference); [identical] tells whether every table matched. */
    class Result(val lines: List<String>, val identical: Boolean)

    /** Compares every table of [first] and [second] but those of [except], which are listed as left out. */
    fun compare(first: Path, second: Path, except: Set<String> = emptySet()): Result = open(first).use { a ->
        open(second).use { b ->
            val tablesA = tables(a)
            val tablesB = tables(b)
            val lines = ArrayList<String>()
            var identical = tablesA == tablesB
            if (!identical) lines += "tables differ: $tablesA vs $tablesB"
            val (idsA, idsB) = RowIds.of(a, b)
            for (table in tablesA.intersect(tablesB.toSet())) {
                val apart = if (table in except) "left out" else COMPARED_AS[table]?.let { "compared as $it" }
                val line = apart ?: compareTable(Side(a, idsA), Side(b, idsB), table)
                identical = identical && (apart != null || line.startsWith("same"))
                lines += "$table: $line"
            }
            Result(lines, identical)
        }
    }

    private class Side(val connection: Connection, val ids: RowIds)

    /** A column of a table, with the table whose row it names, when it is an id. */
    private class Column(val name: String, val names: String?)

    private fun compareTable(a: Side, b: Side, table: String): String {
        if (table == "${LINES}_data") return compareTerms(a.connection, b.connection)
        val columnsA = columns(a.connection, table)
        val columnsB = columns(b.connection, table)
        if (columnsA != columnsB) return "columns differ: ${columnsA.map { it.first }} vs ${columnsB.map { it.first }}"
        val named = columnsA.map { (name, _) -> Column(name, rowNamed(a.connection, table, name)) }
        val selected = named.filter { it.name !in SKIPPED[table].orEmpty() }
        val sql = "SELECT ${selected.joinToString(", ") { "t.\"${it.name}\"" }} FROM \"$table\" t ORDER BY ${order(table, named, columnsA)}"
        return a.connection.createStatement().use { sa ->
            b.connection.createStatement().use { sb ->
                sa.executeQuery(sql).use { ra -> sb.executeQuery(sql).use { rb -> compareRows(a, b, ra, rb, selected, if (table == "run") "metadata_origin" else null) } }
            }
        }
    }

    /** What identifies the rows of [table]: its primary key, else all of a row; an entity by its key and a file by its path. */
    private fun order(table: String, columns: List<Column>, declared: List<Pair<String, Int>>): String {
        if (table == LINES) return "t.rowid"
        val key = declared.withIndex().filter { it.value.second > 0 }.sortedBy { it.value.second }.map { columns[it.index] }
        val identifying = if (table == COVERAGE) columns.filter { it.name == "file_id" } + key else key.ifEmpty { columns }
        return identifying.joinToString(", ") { column ->
            when (column.names) {
                "entity" -> if (table == "entity") "t.key" else "(SELECT key FROM entity WHERE id = t.\"${column.name}\")"
                "source_file" -> if (table == "source_file") "t.path" else "(SELECT path FROM source_file WHERE id = t.\"${column.name}\")"
                else -> "t.\"${column.name}\""
            }
        }
    }

    private fun compareRows(a: Side, b: Side, ra: ResultSet, rb: ResultSet, columns: List<Column>, normalized: String?): String {
        var rows = 0L
        while (true) {
            val hasA = ra.next()
            val hasB = rb.next()
            if (!hasA || !hasB) {
                return if (hasA == hasB) "same ($rows rows)" else "row count differs after $rows rows"
            }
            rows++
            for ((index, column) in columns.withIndex()) {
                val va = value(ra, index, column, normalized)
                val vb = value(rb, index, column, normalized)
                if (!same(a, b, column, va, vb)) return "row $rows differs in ${column.name}: ${a.shown(column, va)} vs ${b.shown(column, vb)}"
            }
        }
    }

    /** The value of [column], at [index] (from 0) of the current row, without its acquisition time when it is [normalized]. */
    private fun value(rs: ResultSet, index: Int, column: Column, normalized: String?): Any? =
        rs.getObject(index + 1).let { if (column.name == normalized && it is String) it.replace(ACQUIRED_AT, "") else it }

    /** Whether [va] and [vb] are equal: byte arrays (blobs) by content, ids by the rows they name. */
    private fun same(a: Side, b: Side, column: Column, va: Any?, vb: Any?): Boolean = when {
        column.names != null && va is Number && vb is Number -> a.ids.row(column.names, va.toLong()) == b.ids.row(column.names, vb.toLong())
        va is ByteArray && vb is ByteArray -> va.contentEquals(vb)
        else -> va == vb
    }

    private fun Side.shown(column: Column, value: Any?): Any? =
        if (column.names != null && value is Number) ids.shown(connection, column.names, value.toLong()) else value

    /** Compares the terms of the full-text index, each with how many lines have it and how many times. */
    private fun compareTerms(a: Connection, b: Connection): String {
        for (connection in listOf(a, b)) connection.createStatement().use { it.execute("CREATE VIRTUAL TABLE temp.line_term USING fts5vocab('main', '$LINES', 'row')") }
        return a.createStatement().use { sa ->
            b.createStatement().use { sb ->
                val sql = "SELECT term, doc, cnt FROM temp.line_term"
                sa.executeQuery(sql).use { ra -> sb.executeQuery(sql).use { rb -> compareTermRows(ra, rb) } }
            }
        }
    }

    private fun compareTermRows(a: ResultSet, b: ResultSet): String {
        fun term(rs: ResultSet) = (1..3).joinToString(" ") { rs.getString(it) }
        var terms = 0L
        while (true) {
            val hasA = a.next()
            val hasB = b.next()
            if (!hasA || !hasB) return if (hasA == hasB) "same ($terms terms)" else "term count differs after $terms terms"
            terms++
            if (term(a) != term(b)) return "term $terms differs: ${term(a)} vs ${term(b)}"
        }
    }

    private fun tables(connection: Connection): List<String> = connection.createStatement().use { statement ->
        statement.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name <> 'file_checksum' ORDER BY name").use { rs ->
            buildList { while (rs.next()) add(rs.getString(1)) }
        }
    }

    /** Column name and position in the primary key (0 when not part of it), in declaration order. */
    private fun columns(connection: Connection, table: String): List<Pair<String, Int>> = connection.createStatement().use { statement ->
        statement.executeQuery("PRAGMA table_info(\"$table\")").use { rs ->
            buildList { while (rs.next()) add(rs.getString("name") to rs.getInt("pk")) }
        }
    }

    /** The table whose row [column] of [table] names by its id: its own for the id of a row, else what its foreign key leads to. */
    private fun rowNamed(connection: Connection, table: String, column: String): String? {
        if (table == LINES) return mapOf("file_id" to "source_file", "entity_id" to "entity")[column]
        if (column == "id") return table.takeIf { it in RowIds.TABLES }
        val (referenced, to) = connection.createStatement().use { statement ->
            statement.executeQuery("PRAGMA foreign_key_list(\"$table\")").use { rs ->
                generateSequence { if (rs.next()) Triple(rs.getString("from"), rs.getString("table"), rs.getString("to")) else null }
                    .firstOrNull { it.first == column }?.let { it.second to it.third }
            }
        } ?: return null
        return rowNamed(connection, referenced, to)
    }

    private fun open(path: Path): Connection =
        SQLiteConfig().apply { setReadOnly(true) }.createConnection("jdbc:sqlite:${path.toAbsolutePath()}")
}

/**
 * What the ids of an index stand for, as numbers two indexes share: an entity's and a file's are the places of its key and
 * its path among those of both, and any other row's the place of its file and its position among the file's rows.
 */
private class RowIds(private val entities: IntArray, private val files: Map<Long, Int>, private val firsts: Map<String, TreeMap<Long, Int>>) {
    fun row(table: String, id: Long): Long = when (table) {
        "entity" -> entities[id.toInt()].toLong()
        "source_file" -> files.getValue(id).toLong()
        else -> firsts.getValue(table).floorEntry(id).let { (first, file) -> file * POSITIONS + (id - first) }
    }

    /** The row [id] of [table], for a difference. */
    fun shown(connection: Connection, table: String, id: Long): String = when (table) {
        "entity" -> text(connection, "SELECT key FROM entity WHERE id = $id")
        "source_file" -> text(connection, "SELECT path FROM source_file WHERE id = $id")
        else -> firsts.getValue(table).floorEntry(id).let { (first, place) ->
            "row ${id - first + 1} of ${text(connection, "SELECT path FROM source_file WHERE id = ${files.entries.first { it.value == place }.key}")}"
        }
    }

    private fun text(connection: Connection, sql: String) = connection.createStatement().use { statement ->
        statement.executeQuery(sql).use { rs -> rs.next(); rs.getString(1) }
    }

    companion object {
        /** The tables whose rows follow their file, each with the file of a row. */
        private val FILE_TABLES = listOf("unit", "sql_statement", "occurrence", "column_place").associateWith { "SELECT file_id, min(id) FROM $it GROUP BY file_id" } +
            ("query_block" to "SELECT s.file_id, min(b.id) FROM query_block b JOIN sql_statement s ON s.id = b.statement_id GROUP BY s.file_id")

        val TABLES = FILE_TABLES.keys + "entity" + "source_file"

        /** More rows than a file has in one table. */
        private const val POSITIONS = 1L shl 32

        /** The ids of the indexes [a] and [b]. */
        fun of(a: Connection, b: Connection): Pair<RowIds, RowIds> {
            val files = places(a, b, "SELECT path, id FROM source_file ORDER BY path")
            val entities = places(a, b, "SELECT key, id FROM entity ORDER BY key")
            fun ids(connection: Connection, entities: Map<Long, Int>, files: Map<Long, Int>) = RowIds(
                IntArray((entities.keys.maxOrNull() ?: 0).toInt() + 1).also { places -> entities.forEach { (id, place) -> places[id.toInt()] = place } }, files,
                FILE_TABLES.mapValues { (_, sql) ->
                    connection.createStatement().use { statement ->
                        statement.executeQuery(sql).use { rs -> TreeMap<Long, Int>().apply { while (rs.next()) put(rs.getLong(2), files.getValue(rs.getLong(1))) } }
                    }
                }
            )
            return ids(a, entities.first, files.first) to ids(b, entities.second, files.second)
        }

        /** By id, the place of the name of each row [sql] gives of [a], and of [b], among the names of both. */
        private fun places(a: Connection, b: Connection, sql: String): Pair<Map<Long, Int>, Map<Long, Int>> = a.createStatement().use { sa ->
            b.createStatement().use { sb ->
                sa.executeQuery(sql).use { ra -> sb.executeQuery(sql).use { rb -> places(Names(ra), Names(rb)) } }
            }
        }

        private fun places(a: Names, b: Names): Pair<Map<Long, Int>, Map<Long, Int>> {
            val names = nullsLast(BINARY)
            var place = 0
            while (a.name != null || b.name != null) {
                val order = names.compare(a.name, b.name)
                if (order <= 0) a.take(place)
                if (order >= 0) b.take(place)
                place++
            }
            return a.places to b.places
        }

        /** The names [rows] gives in order, each with the id of its row; [name] is the next one, null after the last. */
        private class Names(private val rows: ResultSet) {
            val places = HashMap<Long, Int>()
            var name: String? = read()
                private set

            fun take(place: Int) {
                places[rows.getLong(2)] = place
                name = read()
            }

            private fun read(): String? = if (rows.next()) rows.getString(1) else null
        }

        /** SQLite's order of texts: by their UTF-8 bytes. */
        private val BINARY = Comparator<String> { x, y -> Arrays.compareUnsigned(x.toByteArray(), y.toByteArray()) }
    }
}
