//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import java.sql.Connection

/** What the index does not cover: for the whole index ([index]), a kind of its notes ([notes]), or one entity ([entity]). */
internal class CoverageReader(private val connection: Connection) {

    fun index(occurrencesByStatus: List<Count>, parseProblemTotal: Long): IndexCoverage {
        val parseProblems = connection.query(
            "SELECT path, parse_status FROM source_file WHERE parse_status <> 'OK' ORDER BY path LIMIT ?", listOf(IndexCoverage.PARSE_PROBLEMS_SHOWN)
        ) { FileParse(it.getString(1), it.getString(2)) }
        val notes = connection.query(
            """SELECT kind, count(*), count(DISTINCT file_id),
                      sum(CASE WHEN message GLOB '[0-9]*' THEN CAST(message AS INTEGER) ELSE 1 END)
               FROM coverage_note GROUP BY kind"""
        ) { CoverageKind(it.getString(1), it.getLong(2), it.getLong(3), it.getLong(4), it.getString(1) in HIDES_USES) }
            .sortedWith(compareBy({ !it.hidesUses }, { it.kind }))
        val unresolved = connection.query(
            "SELECT coalesce(reason, ''), count(*) FROM occurrence WHERE status = 'UNRESOLVED' GROUP BY reason ORDER BY 2 DESC, 1"
        ) { Count(it.getString(1), it.getLong(2)) }
        return IndexCoverage(parseProblems, parseProblemTotal, notes, occurrencesByStatus, unresolved)
    }

    fun notes(kind: String, offset: Int, limit: Int): CoverageNotePage {
        val total = connection.query("SELECT count(*) FROM coverage_note WHERE kind = ?", listOf(kind)) { it.getLong(1) }.single()
        val rows = connection.query(
            """SELECT f.path, c.message FROM coverage_note c LEFT JOIN source_file f ON f.id = c.file_id
               WHERE c.kind = ? ORDER BY f.path IS NOT NULL, f.path, c.id LIMIT ? OFFSET ?""", listOf(kind, limit, offset)
        ) { CoverageNote(it.getString(1), it.getString(2)) }
        return CoverageNotePage(kind, total, rows)
    }

    /** Null when no entity has [key]. */
    fun entity(key: String): EntityCoverage? {
        val name = connection.query("SELECT name FROM entity WHERE key = ?", listOf(key)) { it.getString(1) }.singleOrNull() ?: return null
        val upper = name.uppercase()
        val lines = FormsLines(connection)
        val unresolved = connection.query("SELECT count(*) FROM occurrence WHERE $UNRESOLVED AND ${writtenName("written")} = ?", listOf(upper)) {
            it.getLong(1)
        }.single()
        val unresolvedShown = connection.query(
            """SELECT f.path, start_line, written, reason FROM occurrence JOIN source_file f ON f.id = occurrence.file_id
               WHERE $UNRESOLVED AND ${writtenName("written")} = ? ORDER BY f.path, start_line LIMIT ?""", listOf(upper, EntityCoverage.SHOWN)
        ) { UnresolvedMention(it.getString(1), it.getInt(2), it.getString(3), it.getString(4)) }
            .map { it.copy(code = lines.codeAt(it.path, it.line)) }
        // The text index finds a text of three characters or more.
        if (name.codePointCount(0, name.length) < AtlasIndex.MIN_TEXT) {
            return EntityCoverage(name, unresolved, unresolvedShown, 0, emptyList(), 0, true)
        }
        // The lines holding the text, each with whether an occurrence starting on it names it, as itself or as a part of a
        // dotted name (`PKG` of `PKG.RUN`): the first ones only.
        val read = connection.query(
            """SELECT f.path, l.line, l.text,
                      EXISTS (SELECT 1 FROM occurrence o WHERE o.file_id = l.file_id AND o.start_line = l.line
                                AND instr('.' || upper(o.written) || '.', '.' || ? || '.') > 0)
               FROM (SELECT file_id, line, text FROM source_line WHERE source_line MATCH ? ORDER BY rowid LIMIT ?) l
               JOIN source_file f ON f.id = l.file_id""",
            listOf(upper, "\"" + name.replace("\"", "\"\"") + "\"", EntityCoverage.MENTION_LINES_READ + 1)
        ) { TextMention(it.getString(1), it.getInt(2), it.getString(3)) to (it.getInt(4) == 1) }
        val complete = read.size <= EntityCoverage.MENTION_LINES_READ
        // The text index matches inside longer words too: a mention names the whole word.
        val word = Regex("(?<![A-Za-z0-9_$#])" + Regex.escape(name) + "(?![A-Za-z0-9_$#])", RegexOption.IGNORE_CASE)
        val mentions = read.take(EntityCoverage.MENTION_LINES_READ).filter { (line, named) -> !named && word.containsMatchIn(line.text) }.map { it.first }
        return EntityCoverage(
            name, unresolved, unresolvedShown, mentions.size.toLong(),
            mentions.take(EntityCoverage.SHOWN).map { it.copy(text = it.text.trim(), code = lines.codeAt(it.path, it.line)) },
            minOf(read.size, EntityCoverage.MENTION_LINES_READ).toLong(), complete
        )
    }

    companion object {
        /**
         * The kinds of coverage notes whose subject may be a use of an object that the index does not record: a file
         * not read or not parsed, a call or a name it did not follow, a name in dynamic SQL it could not decide.
         */
        val HIDES_USES = setOf(
            "FORMS_FILE_SKIPPED", "FORMS_FILE_NOT_READ", "PARSE_FAILED", "PREPARATION_FAILED", "CALL_NOT_A_NAME", "TYPE_NOT_A_NAME",
            "DYNAMIC_NAME_UNDECIDED", "SQL_NAME_UNDECIDED", "FORMS_NAME_NOT_LITERAL", "CONDITION_UNREADABLE", "DECLARATION_OUTSIDE_UNIT"
        )

        /**
         * The occurrences that may name an object of the project the index could not find: unresolved, and not a
         * name of Oracle's own. The index `occurrence_unresolved_name` covers them, with [writtenName].
         */
        const val UNRESOLVED = "status = 'UNRESOLVED' AND coalesce(reason, '') <> 'ORACLE_BUILT_IN'"

        /**
         * The last segment of the written name in [column], upper case (`pkg.Run` gives `RUN`): what is after its last
         * dot. The expression of the index `occurrence_unresolved_name`, so that SQLite uses it.
         */
        fun writtenName(column: String) = "upper(substr($column, length(rtrim($column, replace($column, '.', ''))) + 1))"
    }
}
