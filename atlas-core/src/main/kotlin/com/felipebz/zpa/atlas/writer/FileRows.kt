//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

import com.felipebz.zpa.atlas.extract.OracleBuiltins
import com.felipebz.zpa.atlas.model.*
import java.sql.Connection

/**
 * The rows of the files, in path order, each file's with the ids of its slot ([FileSlots]), and the coverage notes. A table
 * without an id has its `rowid` by the slot too: the rows an update adds then stand where a full run writes them.
 */
internal class FileRows(private val writer: RowSink, private val slots: FileSlots) {
    private var rows: Rows? = null

    /** Starts the inserts of a run whose entities have the ids [entityIds], with the notes of the whole run. */
    fun start(entityIds: EntityIds, globalCoverage: List<CoverageFact>) {
        rows = Rows(entityIds).apply { writeNotes(null, notes(globalCoverage)) }
    }

    /**
     * Writes the rows of the file [file] at [slot]: [places] are the places column values are read into and what is
     * counted instead, by file path, and the record fields values name, with the columns of row records' fields, by file
     * path and value ([ValueAt]).
     */
    fun writeFile(slot: Long, file: FileFacts, places: com.felipebz.zpa.atlas.index.ColumnPlaces.Result) {
        val leftOut = places.placesLeftOut[file.path].orEmpty().map { (shape, count) -> leftOutNote(shape, count) }
        rows!!.writeFile(slot, file, places.places[file.path].orEmpty(), places.valueFields[file.path].orEmpty(), notes(file.coverage) + leftOut)
    }

    /** Hands over what was written. */
    fun finish() = rows!!.finish()

    private fun notes(coverage: List<CoverageFact>) = coverage.distinct().sortedWith(compareBy({ it.kind }, { it.message }))

    /** The inserts of a run and the ids handed out so far in the file being written; [entityIds] are the ids of the entities by key. */
    private inner class Rows(private val entityIds: EntityIds) {
        private val fileInsert = prepare("INSERT INTO source_file(id, path, kind, sha256, size_bytes, compilation_schema, parse_status, recovered_regions, encoding) VALUES (?,?,?,?,?,?,?,?,?)")
        private val unitInsert = prepare("INSERT INTO unit(id, file_id, entity_id, kind, name, start_line, start_col, end_line, end_col, origin_path, origin_line_offset) VALUES (?,?,?,?,?,?,?,?,?,NULL,NULL)")
        private val statementInsert = prepare("INSERT INTO sql_statement(id, file_id, unit_id, container_entity_id, kind, start_line, start_col, end_line, end_col, normalized_hash) VALUES (?,?,?,?,?,?,?,?,?,?)")
        private val occurrenceInsert = prepare("INSERT INTO occurrence(id, file_id, unit_id, container_entity_id, statement_id, start_line, start_col, end_line, end_col, written, entity_id, roles, status, origin, reason, name_start_line, name_start_col, name_end_line, name_end_col) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")
        private val candidateInsert = prepare("INSERT INTO occurrence_candidate(rowid, occurrence_id, entity_id) VALUES (?,?,?)")
        private val unvaluedInsert = prepare("INSERT INTO unvalued_write(occurrence_id, reason) VALUES (?,?)")
        private val writtenValueInsert = prepare(
            "INSERT INTO written_value(rowid, occurrence_id, row_number, value_kind, value, start_line, start_col, end_line, end_col, entity_id, field, column_id, column_reason) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)"
        )
        private val writtenReadInsert = prepare("""INSERT INTO written_value_read(rowid, occurrence_id, row_number, start_line, start_col, end_line, end_col,
            functions, concatenated, trims, kept_length, kept_unit, skipped, skipped_unit, padded, trimmed_by, cut_chars, cut_bytes) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""")
        private val argumentInsert = prepare(
            "INSERT INTO call_argument(rowid, occurrence_id, ordinal, label, parameter_entity_id, start_line, start_col, end_line, end_col, value_kind, value, entity_id, field, column_id, column_reason) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"
        )
        private val coverageInsert = prepare("INSERT INTO coverage_note(id, file_id, kind, message) VALUES (?,?,?,?)")
        private val docInsert = prepare("INSERT INTO doc_comment(rowid, entity_id, file_id, in_body, shape, start_line, text, text_cut) VALUES (?,?,?,?,?,?,?,?)")
        private val placeInsert = prepare("""INSERT INTO column_place(id, file_id, unit_id, container_entity_id, statement_id, start_line, start_col, end_line,
            end_col, column_id, source, bulk, target_entity_id, target_written, field, class, declared_type, length, length_unit, type_source_id, reason,
            scale, parameter_mode, functions, argument_parameter_id, argument_routine_id, call_count, call_path, call_line, concatenated,
            unit_source, unit_compiled_owner, unit_compiled_name, unit_compiled_type, kept_length, kept_unit, skipped, skipped_unit, padded, trimmed_by, cut_chars, cut_bytes,
            number_shown, mask_digits) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""")
        private val formsInsert = prepare("INSERT INTO forms_object(rowid, file_id, position, entity_id, code_first_line, code_last_line, code_kind) VALUES (?,?,?,?,?,?,?)")
        private val blockInsert = prepare("""INSERT INTO forms_block(entity_id, database, source_type, source_name, source_entity_id, target_type, target_name,
            target_entity_id, query_allowed, insert_allowed, update_allowed, delete_allowed, where_clause, order_by_clause) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)""")
        private val itemInsert = prepare("""INSERT INTO forms_item(entity_id, database, column_name, kind, insert_allowed, update_allowed, column_id, target_column_id)
            VALUES (?,?,?,?,?,?,?,?)""")
        private val queryBlockInsert = prepare("INSERT INTO query_block(id, statement_id, parent_id, role, rows, start_line, start_col, end_line, end_col, caught_by) VALUES (?,?,?,?,?,?,?,?,?,?)")
        private val predicateInsert = prepare("""INSERT INTO sql_predicate(rowid, block_id, clause, column_occurrence_id, source_occurrence_id, operator, negated, compared_with,
            other_entity_id, under_or, column_functions, other_function, optional) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)""")
        private val inserts = listOf(fileInsert, unitInsert, statementInsert, occurrenceInsert, candidateInsert, unvaluedInsert, argumentInsert, writtenValueInsert, writtenReadInsert,
            coverageInsert, docInsert, placeInsert, formsInsert, blockInsert, itemInsert, queryBlockInsert, predicateInsert)
        private var queryBlockId = 0L
        private var placeId = 0L
        private var unitId = 0L
        private var statementId = 0L
        private var occurrenceId = 0L
        private var coverageId = 0L
        private var candidateId = 0L
        private var argumentId = 0L
        private var writtenValueId = 0L
        private var writtenReadId = 0L
        private var predicateId = 0L
        private var docId = 0L

        /**
         * Writes [file] as [fileId], then its units, statements, occurrences (the record fields their values name as
         * [valueFields] decides them), Forms rows, doc comments, [places] and [notes].
         */
        fun writeFile(fileId: Long, file: FileFacts, places: List<ColumnPlaceFact>, valueFields: Map<ValueAt, ValueField>, notes: List<CoverageFact>) {
            val before = slots.firstRow(fileId) - 1
            queryBlockId = before
            placeId = before
            unitId = before
            statementId = before
            occurrenceId = before
            coverageId = before
            candidateId = before
            argumentId = before
            writtenValueId = before
            writtenReadId = before
            predicateId = before
            docId = before
            fileInsert.setLong(1, fileId)
            fileInsert.setString(2, file.path)
            fileInsert.setString(3, file.kind.name)
            fileInsert.setString(4, file.sha256)
            fileInsert.setLong(5, file.sizeBytes)
            fileInsert.setNullableString(6, file.compilationSchema)
            fileInsert.setString(7, file.parseStatus.name)
            fileInsert.setInt(8, file.recoveredRegions)
            fileInsert.setString(9, file.encoding)
            fileInsert.add()

            val unitIds = writeUnits(fileId, file.units)
            val statementIds = writeStatements(fileId, file.statements, unitIds)
            val order = file.occurrences.indices.sortedWith { a, b -> OCCURRENCE_ORDER.compare(file.occurrences[a], file.occurrences[b]) }
            val occurrenceIds = LongArray(file.occurrences.size)
            for (index in order) {
                writeOccurrence(fileId, file.occurrences[index], unitIds, statementIds, valueFields)
                occurrenceIds[index] = occurrenceId
                writer.flushIfFull()
            }
            writeQueryBlocks(file, statementIds, occurrenceIds)
            for (use in file.formsUses) writeFormsUse(fileId, use)
            for ((position, formsObject) in file.formsObjects.withIndex()) writeFormsObject(fileId, position, formsObject)
            for (doc in file.docComments.sortedWith(compareBy({ it.line }, { it.entityKey }))) writeDoc(fileId, doc)
            // A key the run has no entity for (a column the index never mentioned) is left out of the place.
            for (place in places.sortedWith(PLACE_ORDER)) {
                val column = entityIds[place.columnKey] ?: continue
                writePlace(fileId, place, column, unitIds, statementIds)
            }
            writeNotes(fileId, notes)
            writer.flushIfFull()
        }

        /** Writes the coverage [notes] of the file [fileId], or of the whole run without one. */
        fun writeNotes(fileId: Long?, notes: List<CoverageFact>) {
            for (note in notes) {
                coverageInsert.setLong(1, ++coverageId)
                coverageInsert.setNullableLong(2, fileId)
                coverageInsert.setString(3, note.kind)
                coverageInsert.setString(4, note.message)
                coverageInsert.add()
            }
        }

        /** Hands over the pending rows and closes the inserts after them. */
        fun finish() {
            inserts.forEach { it.close() }
        }

        /**
         * Writes the query blocks of [file] in span order (an enclosing block first when two start together), then
         * their predicates, by block and column read.
         */
        private fun writeQueryBlocks(file: FileFacts, statementIds: Map<Int, Long>, occurrenceIds: LongArray) {
            if (file.queryBlocks.isEmpty()) return
            val blockIds = HashMap<Int, Long>()
            for (block in file.queryBlocks.sortedWith(compareBy<QueryBlockFact>({ it.span }, { -it.span.endLine }, { -it.span.endCol }, { it.localId }))) {
                blockIds[block.localId] = ++queryBlockId
            }
            for (block in file.queryBlocks.sortedBy { blockIds.getValue(it.localId) }) {
                queryBlockInsert.setLong(1, blockIds.getValue(block.localId))
                queryBlockInsert.setLong(2, statementIds.getValue(block.statementLocalId))
                queryBlockInsert.setNullableLong(3, block.parentLocalId?.let { blockIds.getValue(it) })
                queryBlockInsert.setString(4, block.role.name)
                queryBlockInsert.setNullableString(5, block.rows?.name)
                queryBlockInsert.setSpan(6, block.span)
                queryBlockInsert.setNullableString(10, block.caughtBy?.name)
                queryBlockInsert.add()
            }
            val predicates = file.predicates.sortedWith(compareBy({ blockIds.getValue(it.blockLocalId) }, { occurrenceIds[it.columnOccurrence] }))
            for (predicate in predicates) {
                predicateInsert.setLong(1, ++predicateId)
                predicateInsert.setLong(2, blockIds.getValue(predicate.blockLocalId))
                predicateInsert.setString(3, predicate.clause.name)
                predicateInsert.setLong(4, occurrenceIds[predicate.columnOccurrence])
                predicateInsert.setNullableLong(5, predicate.sourceOccurrence?.let { occurrenceIds[it] })
                predicateInsert.setString(6, predicate.operator.name)
                predicateInsert.setInt(7, if (predicate.negated) 1 else 0)
                predicateInsert.setString(8, predicate.comparedWith.name)
                predicateInsert.setNullableLong(9, predicate.otherKey?.let { entityIds[it] })
                predicateInsert.setInt(10, if (predicate.underOr) 1 else 0)
                predicateInsert.setNullableString(11, predicate.columnFunctions.takeIf { it.isNotEmpty() }?.joinToString(","))
                predicateInsert.setInt(12, if (predicate.otherFunction) 1 else 0)
                predicateInsert.setInt(13, if (predicate.optional) 1 else 0)
                predicateInsert.add()
            }
        }

        /** Writes the [units] of the file [fileId]; returns their ids, by index. */
        private fun writeUnits(fileId: Long, units: List<UnitFact>): LongArray {
            val unitIds = LongArray(units.size)
            for ((u, unit) in units.withIndex()) {
                unitIds[u] = ++unitId
                unitInsert.setLong(1, unitId)
                unitInsert.setLong(2, fileId)
                unitInsert.setNullableLong(3, unit.entityKey?.let { entityIds.getValue(it) })
                unitInsert.setString(4, unit.kind.name)
                unitInsert.setString(5, unit.name)
                unitInsert.setSpan(6, unit.span)
                unitInsert.add()
            }
            return unitIds
        }

        /** Writes the [statements] of the file [fileId] in span order; returns their ids, by local id. */
        private fun writeStatements(fileId: Long, statements: List<StatementFact>, unitIds: LongArray): Map<Int, Long> {
            val statementIds = HashMap<Int, Long>()
            for (statement in statements.sortedWith(compareBy({ it.span }, { it.kind }))) {
                statementIds[statement.localId] = ++statementId
                statementInsert.setLong(1, statementId)
                statementInsert.setLong(2, fileId)
                statementInsert.setLong(3, unitIds[statement.unitIndex])
                statementInsert.setNullableLong(4, statement.containerKey?.let { entityIds.getValue(it) })
                statementInsert.setString(5, statement.kind.name)
                statementInsert.setSpan(6, statement.span)
                statementInsert.setString(10, statement.normalizedHash)
                statementInsert.add()
            }
            return statementIds
        }

        /** Writes [occurrence] of the file [fileId], then its candidates, arguments and written values. */
        private fun writeOccurrence(
            fileId: Long, occurrence: OccurrenceFact, unitIds: LongArray, statementIds: Map<Int, Long>, valueFields: Map<ValueAt, ValueField>
        ) {
            occurrenceInsert.setLong(1, ++occurrenceId)
            occurrenceInsert.setLong(2, fileId)
            occurrenceInsert.setLong(3, unitIds[occurrence.unitIndex])
            occurrenceInsert.setNullableLong(4, occurrence.containerKey?.let { entityIds.getValue(it) })
            occurrenceInsert.setNullableLong(5, occurrence.statementLocalId?.let { statementIds.getValue(it) })
            occurrenceInsert.setSpan(6, occurrence.span)
            occurrenceInsert.setString(10, occurrence.written)
            occurrenceInsert.setNullableLong(11, occurrence.entityKey?.let { entityIds.getValue(it) })
            occurrenceInsert.setString(12, occurrence.roles.encode())
            occurrenceInsert.setString(13, occurrence.status.name)
            occurrenceInsert.setString(14, occurrence.origin.name)
            occurrenceInsert.setNullableString(15, OracleBuiltins.storedReason(occurrence))
            val nameSpan = occurrence.nameSpan?.takeIf { it != occurrence.span }
            occurrenceInsert.setNullableLong(16, nameSpan?.startLine?.toLong())
            occurrenceInsert.setNullableLong(17, nameSpan?.startCol?.toLong())
            occurrenceInsert.setNullableLong(18, nameSpan?.endLine?.toLong())
            occurrenceInsert.setNullableLong(19, nameSpan?.endCol?.toLong())
            occurrenceInsert.add()
            for (candidate in occurrence.candidateKeys.distinct().sortedBy(entityIds::place)) {
                candidateInsert.setLong(1, ++candidateId)
                candidateInsert.setLong(2, occurrenceId)
                candidateInsert.setLong(3, entityIds.getValue(candidate))
                candidateInsert.add()
            }
            for (argument in occurrence.arguments) writeArgument(argument, valueFields[ValueAt(argument.span)])
            for (written in occurrence.writtenValues) writeWrittenValue(written, valueFields[ValueAt(written.span, written.name?.position)])
            occurrence.unvaluedReason?.let {
                unvaluedInsert.setLong(1, occurrenceId)
                unvaluedInsert.setString(2, it)
                unvaluedInsert.add()
            }
        }

        /** Writes [argument] of the last occurrence written. */
        private fun writeArgument(argument: CallArgumentFact, field: ValueField?) {
            argumentInsert.setLong(1, ++argumentId)
            argumentInsert.setLong(2, occurrenceId)
            argumentInsert.setInt(3, argument.ordinal)
            argumentInsert.setNullableString(4, argument.label)
            argumentInsert.setNullableLong(5, argument.parameterKey?.let { entityIds.getValue(it) })
            argumentInsert.setSpan(6, argument.span)
            argumentInsert.setString(10, argument.valueKind.name)
            argumentInsert.setNullableString(11, argument.value)
            writeName(argumentInsert, 12, argument.name, field)
            argumentInsert.add()
        }

        /** Writes [written], a value the last occurrence written writes. */
        private fun writeWrittenValue(written: WrittenValueFact, field: ValueField?) {
            writtenValueInsert.setLong(1, ++writtenValueId)
            writtenValueInsert.setLong(2, occurrenceId)
            writtenValueInsert.setInt(3, written.row)
            writtenValueInsert.setString(4, written.valueKind.name)
            writtenValueInsert.setNullableString(5, written.value)
            writtenValueInsert.setSpan(6, written.span)
            writeName(writtenValueInsert, 10, written.name, field)
            writtenValueInsert.add()
            for (read in written.reads) {
                writtenReadInsert.setLong(1, ++writtenReadId)
                writtenReadInsert.setLong(2, occurrenceId)
                writtenReadInsert.setInt(3, written.row)
                writtenReadInsert.setSpan(4, read.span)
                writtenReadInsert.setNullableString(8, functionNames(read.functions))
                writtenReadInsert.setInt(9, if (CONCATENATED in read.functions) 1 else 0)
                writtenReadInsert.setNullableString(10, ValueLengths.trims(read.functions))
                writeLengths(writtenReadInsert, 11, read.functions)
                writtenReadInsert.add()
            }
        }

        /**
         * Sets, from [first] on, what the value names ([name]) and its record [field] as decided, with the column of a row
         * record's field. A column the run has no entity for is not known, and says so.
         */
        private fun writeName(insert: RowInsert, first: Int, name: ValueName?, field: ValueField?) {
            insert.setNullableLong(first, name?.entityKey?.let { entityIds[it] })
            insert.setNullableString(first + 1, field?.field)
            val columnId = field?.columnKey?.let { entityIds[it] }
            insert.setNullableLong(first + 2, columnId)
            insert.setNullableString(first + 3, field?.reason ?: COLUMN_NOT_INDEXED.takeIf { field?.columnKey != null && columnId == null })
        }

        /** Writes [use], a use Forms makes without code in the file [fileId]: no unit, no statement, no span. */
        private fun writeFormsUse(fileId: Long, use: FormsUseFact) {
            occurrenceInsert.setLong(1, ++occurrenceId)
            occurrenceInsert.setLong(2, fileId)
            for (parameter in listOf(3, 5, 6, 7, 8, 9, 16, 17, 18, 19)) occurrenceInsert.setNullableLong(parameter, null)
            occurrenceInsert.setLong(4, entityIds.getValue(use.containerKey))
            occurrenceInsert.setString(10, use.written)
            occurrenceInsert.setNullableLong(11, use.entityKey?.let { entityIds.getValue(it) })
            occurrenceInsert.setString(12, use.roles.encode())
            occurrenceInsert.setString(13, use.status.name)
            occurrenceInsert.setString(14, Origin.FORMS_IMPLICIT.name)
            occurrenceInsert.setNullableString(15, use.reason)
            occurrenceInsert.add()
        }

        /** Writes [formsObject] at [position] in the file [fileId], then its block or item. */
        private fun writeFormsObject(fileId: Long, position: Int, formsObject: FormsObjectFact) {
            val entityId = entityIds.getValue(formsObject.entityKey)
            formsInsert.setLong(1, slots.firstRow(fileId) + position)
            formsInsert.setLong(2, fileId)
            formsInsert.setInt(3, position)
            formsInsert.setLong(4, entityId)
            formsInsert.setNullableLong(5, formsObject.codeFirstLine?.toLong())
            formsInsert.setNullableLong(6, formsObject.codeLastLine?.toLong())
            formsInsert.setNullableString(7, formsObject.unitKind?.name)
            formsInsert.add()
            formsObject.block?.let { writeBlock(entityId, it) }
            formsObject.item?.let { writeItem(entityId, it) }
        }

        /** Writes [block], the data block of the Forms object [entityId]. */
        private fun writeBlock(entityId: Long, block: FormsBlockFact) {
            blockInsert.setLong(1, entityId)
            blockInsert.setInt(2, if (block.database) 1 else 0)
            blockInsert.setString(3, block.sourceType.name)
            blockInsert.setString(4, block.sourceName)
            blockInsert.setNullableLong(5, block.sourceKey?.let { entityIds.getValue(it) })
            blockInsert.setString(6, block.targetType.name)
            blockInsert.setString(7, block.targetName)
            blockInsert.setNullableLong(8, block.targetKey?.let { entityIds.getValue(it) })
            blockInsert.setInt(9, if (block.queryAllowed) 1 else 0)
            blockInsert.setInt(10, if (block.insertAllowed) 1 else 0)
            blockInsert.setInt(11, if (block.updateAllowed) 1 else 0)
            blockInsert.setInt(12, if (block.deleteAllowed) 1 else 0)
            blockInsert.setString(13, block.where)
            blockInsert.setString(14, block.orderBy)
            blockInsert.add()
        }

        /** Writes [item], the item of the Forms object [entityId]. */
        private fun writeItem(entityId: Long, item: FormsItemFact) {
            itemInsert.setLong(1, entityId)
            itemInsert.setInt(2, if (item.database) 1 else 0)
            itemInsert.setString(3, item.columnName)
            itemInsert.setString(4, item.kind.name)
            itemInsert.setInt(5, if (item.insertAllowed) 1 else 0)
            itemInsert.setInt(6, if (item.updateAllowed) 1 else 0)
            itemInsert.setNullableLong(7, item.columnKey?.let { entityIds.getValue(it) })
            itemInsert.setNullableLong(8, item.targetColumnKey?.let { entityIds.getValue(it) })
            itemInsert.add()
        }

        /** Writes [doc], a doc comment of the file [fileId]. */
        private fun writeDoc(fileId: Long, doc: DocCommentFact) {
            docInsert.setLong(1, ++docId)
            docInsert.setLong(2, entityIds.getValue(doc.entityKey))
            docInsert.setLong(3, fileId)
            docInsert.setInt(4, if (doc.inBody) 1 else 0)
            docInsert.setString(5, doc.shape.name)
            docInsert.setInt(6, doc.line)
            docInsert.setString(7, doc.text)
            docInsert.setInt(8, if (doc.textCut) 1 else 0)
            docInsert.add()
        }

        /** Writes [place] of the file [fileId], a place the value of the column [column] is read into. */
        private fun writePlace(fileId: Long, place: ColumnPlaceFact, column: Long, unitIds: LongArray, statementIds: Map<Int, Long>) {
            placeInsert.setLong(1, ++placeId)
            placeInsert.setLong(2, fileId)
            placeInsert.setNullableLong(3, place.unitIndex?.let { unitIds[it] })
            placeInsert.setNullableLong(4, place.containerKey?.let { entityIds[it] })
            placeInsert.setNullableLong(5, place.statementLocalId?.let { statementIds[it] })
            // A place in no code (a block's query): no lines.
            if (place.span != null) placeInsert.setSpan(6, place.span) else for (parameter in 6..9) placeInsert.setNullableLong(parameter, null)
            placeInsert.setLong(10, column)
            placeInsert.setString(11, place.source.name)
            placeInsert.setInt(12, if (place.bulk) 1 else 0)
            placeInsert.setNullableLong(13, place.targetKey?.let { entityIds[it] })
            placeInsert.setString(14, place.targetWritten)
            placeInsert.setNullableString(15, place.field)
            placeInsert.setString(16, place.placeClass.name)
            placeInsert.setNullableString(17, place.declaredType)
            placeInsert.setNullableLong(18, place.length?.toLong())
            placeInsert.setNullableString(19, place.unit)
            placeInsert.setNullableLong(20, place.typeSourceKey?.let { entityIds[it] })
            placeInsert.setNullableString(21, place.reason)
            placeInsert.setNullableLong(22, place.scale?.toLong())
            placeInsert.setNullableString(23, place.parameterMode)
            placeInsert.setNullableString(24, functionNames(place.functions))
            placeInsert.setNullableLong(25, place.argumentOf?.let { entityIds[it] })
            placeInsert.setNullableLong(26, place.argumentOf?.let { entityIds[it.substringBeforeLast('.')] })
            placeInsert.setNullableLong(27, place.callCount?.toLong())
            placeInsert.setNullableString(28, place.callPath)
            placeInsert.setNullableLong(29, place.callLine?.toLong())
            placeInsert.setInt(30, if (CONCATENATED in place.functions) 1 else 0)
            placeInsert.setNullableString(31, place.unitSource?.name)
            placeInsert.setNullableString(32, place.unitCompiledIn?.owner)
            placeInsert.setNullableString(33, place.unitCompiledIn?.name)
            placeInsert.setNullableString(34, place.unitCompiledIn?.type)
            writeLengths(placeInsert, 35, place.functions)
            placeInsert.setInt(43, if (place.number) 1 else 0)
            placeInsert.setNullableLong(44, place.maskDigits?.toLong())
            placeInsert.add()
        }

        /** The names of [functions], outer first, without their lengths; null when there is none. */
        private fun functionNames(functions: List<String>): String? =
            functions.filter { it != CONCATENATED }.takeIf { it.isNotEmpty() }?.joinToString(",") { ValueLengths.name(it) }

        /** Sets, from [first] on, what [functions] make of the value's length. */
        private fun writeLengths(insert: RowInsert, first: Int, functions: List<String>) {
            val lengths = ValueLengths.lengths(functions)
            insert.setNullableLong(first, lengths?.length?.toLong())
            insert.setNullableString(first + 1, lengths?.unit)
            insert.setNullableLong(first + 2, lengths?.skipped?.toLong())
            insert.setNullableString(first + 3, lengths?.skippedUnit)
            insert.setNullableString(first + 4, lengths?.padded?.name)
            insert.setNullableString(first + 5, lengths?.trimmedBy)
            insert.setNullableLong(first + 6, lengths?.cutChars?.toLong())
            insert.setNullableLong(first + 7, lengths?.cutBytes?.toLong())
        }
    }

    private fun prepare(sql: String): RowInsert = writer.insert(sql)

    /** A count of what reads a column's value into PL/SQL without being followed: `COLUMN_VALUE_NOT_FOLLOWED`, its shape first. */
    private fun leftOutNote(shape: String, count: Int): CoverageFact {
        val what = when {
            shape.startsWith("EXPRESSION_SEVERAL_COLUMNS_") -> LEFT_OUT.getValue("EXPRESSION_SEVERAL_COLUMNS")
            shape.startsWith("ARGUMENT_EXPRESSION_SEVERAL_COLUMNS_") -> LEFT_OUT.getValue("ARGUMENT_EXPRESSION_SEVERAL_COLUMNS")
            shape.startsWith("RECORD_ASSIGNMENT_EXPRESSION_SEVERAL_COLUMNS_") -> LEFT_OUT.getValue("RECORD_ASSIGNMENT_EXPRESSION_SEVERAL_COLUMNS")
            shape.startsWith("EXPRESSION_") -> LEFT_OUT.getValue("EXPRESSION")
            shape.startsWith("ARGUMENT_EXPRESSION_") -> LEFT_OUT.getValue("ARGUMENT_EXPRESSION")
            shape.startsWith("RETURNED_EXPRESSION_") -> LEFT_OUT.getValue("RETURNED_EXPRESSION")
            shape.startsWith("RECORD_ASSIGNMENT_EXPRESSION_") -> LEFT_OUT.getValue("RECORD_ASSIGNMENT_EXPRESSION")
            shape.startsWith(PlaceShapes.ARGUMENT_COLUMN_NOT_KNOWN) ->
                "field(s) of ${fieldOf(shape.removePrefix(PlaceShapes.ARGUMENT_COLUMN_NOT_KNOWN))}, passed to a routine: not followed"
            shape.startsWith(PlaceShapes.RECORD_ASSIGNMENT_COLUMN_NOT_KNOWN) ->
                "assignment(s) of a field of ${fieldOf(shape.removePrefix(PlaceShapes.RECORD_ASSIGNMENT_COLUMN_NOT_KNOWN))}: not followed"
            shape.startsWith(PlaceShapes.FETCH_CURSOR_NOT_KNOWN + OPENED_FOR_TEXT) ->
                "target(s) of a FETCH from a cursor variable the routine opens FOR a string whose text is not followed (${shape.removePrefix(PlaceShapes.FETCH_CURSOR_NOT_KNOWN + OPENED_FOR_TEXT)}): not followed"
            shape.startsWith(PlaceShapes.FETCH_CURSOR_NOT_KNOWN) ->
                "target(s) of a FETCH from ${FETCH_FROM[shape.removePrefix(PlaceShapes.FETCH_CURSOR_NOT_KNOWN)] ?: "a cursor"}, whose query is not known: not followed"
            else -> LEFT_OUT[shape]
        } ?: "read(s) of a column value into PL/SQL: not followed"
        return CoverageFact(COLUMN_VALUE_NOT_FOLLOWED, "$shape: $count $what")
    }

    /** The record whose field's column is not known, by why ([reason], the shape after its family's prefix). */
    private fun fieldOf(reason: String) =
        if (reason.startsWith("EXPRESSION_")) NOT_KNOWN.getValue("EXPRESSION") else NOT_KNOWN[reason] ?: NOT_KNOWN.getValue("OTHER")

    companion object {
        /** The most rows [file] has in one table that numbers them, with its [places] and what is counted instead of others. */
        fun most(file: FileFacts, places: com.felipebz.zpa.atlas.index.ColumnPlaces.Result): Int = maxOf(
            maxOf(file.units.size, file.statements.size, file.occurrences.size + file.formsUses.size),
            maxOf(file.queryBlocks.size, places.places[file.path].orEmpty().size, file.coverage.size + places.placesLeftOut[file.path].orEmpty().size),
            maxOf(file.predicates.size, file.docComments.size, file.formsObjects.size),
            maxOf(file.occurrences.sumOf { it.candidateKeys.size }, file.occurrences.sumOf { it.arguments.size }),
            maxOf(file.occurrences.sumOf { it.writtenValues.size }, file.occurrences.sumOf { occurrence -> occurrence.writtenValues.sumOf { it.reads.size } })
        )

        /** The tables of the files' rows, each with its column of the ids of a file's slot. */
        private val TABLES = listOf("unit", "sql_statement", "occurrence", "coverage_note", "column_place", "query_block").map { it to "id" } +
            listOf("occurrence_candidate", "call_argument", "written_value", "written_value_read", "sql_predicate", "doc_comment", "forms_object").map { it to "rowid" } +
            ("unvalued_write" to "occurrence_id")

        /** Deletes from the index of [connection] the rows of [files], but their lines. */
        fun delete(connection: Connection, files: List<ReplacedIndex.File>) {
            // The blocks and items are by their entity: they go before the objects that tell the file of each.
            val ranges = listOf("forms_block", "forms_item").map { "DELETE FROM $it WHERE entity_id IN (SELECT entity_id FROM forms_object WHERE rowid BETWEEN ? AND ?)" } +
                TABLES.map { (table, id) -> "DELETE FROM $table WHERE $id BETWEEN ? AND ?" }
            for (sql in ranges) connection.prepareStatement(sql).use { delete ->
                for (file in files) {
                    delete.setLong(1, file.firstRow)
                    delete.setLong(2, file.lastRow)
                    delete.executeUpdate()
                }
            }
            connection.prepareStatement("DELETE FROM source_file WHERE id = ?").use { delete ->
                for (file in files) {
                    delete.setLong(1, file.slot)
                    delete.executeUpdate()
                }
            }
        }

        const val COLUMN_VALUE_NOT_FOLLOWED = "COLUMN_VALUE_NOT_FOLLOWED"

        private const val COLUMN_NOT_INDEXED = "COLUMN_NOT_INDEXED"

        private val LEFT_OUT = mapOf(
            "EXPRESSION" to "select item(s) that are an expression of one column, read into a PL/SQL target: not followed",
            "DYNAMIC_INTO" to "target(s) of a dynamic INTO: not followed",
            "RECORD_ASSIGNMENT_EXPRESSION" to "assigned value(s) that are an expression of a field of a %ROWTYPE or cursor loop record: not followed",
            "EXPRESSION_SEVERAL_COLUMNS" to "select item(s) that are an expression of several columns giving no place, read into a PL/SQL target: not followed",
            "RECORD_ASSIGNMENT_EXPRESSION_SEVERAL_COLUMNS" to "assigned value(s) that are an expression of several fields of a %ROWTYPE or cursor loop record: not followed",
            "ARGUMENT_EXPRESSION_SEVERAL_COLUMNS" to "argument(s) that are an expression of several fields of a %ROWTYPE or cursor loop record, passed to a routine: not followed",
            "ARGUMENT_ROUTINE_UNDECIDED" to "column value(s) passed to a routine the index does not decide: not followed",
            PlaceShapes.ARGUMENT_ROUTINE_OUTSIDE to "column value(s) passed to a routine whose PL/SQL body is not in the index: not followed",
            "ARGUMENT_NOT_TIED" to "column value(s) passed to a routine, the argument not tied to a parameter: not followed",
            "ARGUMENT_CONSTRUCTOR" to "column value(s) passed to an object type's constructor: not followed",
            "ARGUMENT_LOCAL_SUBPROGRAM" to "column value(s) passed to an overloaded subprogram nested in a routine: not followed",
            "ARGUMENT_COLUMN_POSSIBLE" to "parameter(s) a column's value is passed to, named in SQL on a table whose columns are not known (a column may take the name): not followed",
            "ARGUMENT_FETCHED" to "parameter(s) a column's value is passed to, selected by a cursor: not followed",
            "ARGUMENT_INTO_NOT_FOLLOWED" to "parameter(s) a column's value is passed to, selected into targets that do not match the items: not followed",
            "RETURNED_EXPRESSION" to "results of a function that returns a column's value, written within an expression: not followed",
            PlaceShapes.RETURNED_NOT_SCALAR to "calls of a function that returns a column's value in a record, a collection or an object: not followed",
            "ARGUMENT_EXPRESSION" to "parameter(s) a column's value is passed to, written within an expression: not followed",
            PlaceShapes.OUT_ARGUMENT_NOT_FOLLOWED to "argument(s) for an OUT parameter a column's value is read into, not a name, field or element the index binds: not followed",
            PlaceShapes.OUT_PARAMETER_NOT_FOLLOWED to "OUT parameter(s) a column's value is read into whose callers the index cannot tell: not followed",
            PlaceShapes.OUT_CALL_NOT_DECIDED to "call(s) whose routine is not decided, among routines with an OUT parameter a column's value is read into: not followed",
            PlaceShapes.FETCH_CURSOR_ITEMS_NOT_MATCHED to "target(s) of a FETCH from a cursor variable that do not match the items of a query it reads: not followed",
            PlaceShapes.FETCH_CURSOR_STAR_NOT_KNOWN to "target(s) of a FETCH whose query's * is over a relation or collection whose columns are not known: not followed",
        )

        /** After [PlaceShapes.FETCH_CURSOR_NOT_KNOWN]: a string's text not followed, the reason of its `DYNAMIC` occurrence after it. */
        private const val OPENED_FOR_TEXT = "OPENED_DYNAMIC_"

        /** The record a field whose column is not known is of, by why. */
        private val NOT_KNOWN = mapOf(
            "EXPRESSION" to "a cursor record whose item is an expression",
            "ROWTYPE" to "a %ROWTYPE whose relation or cursor is not known",
            "CURSOR" to "a %ROWTYPE of a cursor whose query is not known",
            "REF_CURSOR" to "a %ROWTYPE of a cursor variable of a REF CURSOR type with RETURN",
            "STAR" to "a cursor record whose * is over a relation whose columns are not known",
            "NO_COLUMN" to "a cursor record whose item reads no column of a table or view",
            "COLUMN_UNRESOLVED" to "a cursor record whose item is a column the index cannot resolve",
            "INLINE_VIEW" to "a cursor record whose item is a column of an inline view",
            "OTHER" to "a %ROWTYPE or cursor loop record whose column is not known"
        )

        /** The cursor a FETCH whose query is not known reads from. */
        private val FETCH_FROM = mapOf(
            "STRONG" to "a cursor variable of a REF CURSOR type with RETURN",
            "OPENED_STATIC" to "a cursor variable the routine opens FOR a static query",
            "OPENED_DYNAMIC" to "a cursor variable the routine opens FOR a string",
            "PARAMETER" to "a cursor variable that comes in as a parameter",
            "TEXT_HOLE" to "a cursor variable the routine opens FOR a string whose hole in the FROM hides the column an item reads"
        )
    }
}

private val OCCURRENCE_ORDER = compareBy<OccurrenceFact>(
    { it.span }, { it.entityKey ?: "" }, { it.roles.encode() }, { it.status }, { it.reason ?: "" }, { it.written }
)

private val PLACE_ORDER = compareBy<ColumnPlaceFact>({ it.span }, { it.columnKey }, { it.field ?: "" }, { it.source }, { it.targetKey ?: "" })
