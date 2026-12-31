//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

import com.felipebz.zpa.atlas.index.ColumnPlaces
import com.felipebz.zpa.atlas.index.FactsSource
import com.felipebz.zpa.atlas.index.RunProgress
import com.felipebz.zpa.atlas.model.*

/**
 * What an index is written from.
 *
 * @property texts the decoded text of each file, by path, for the `source_line` table
 * @property resolve the facts of a file as this run has them, from those its walk gave
 * @property declaredTexts the datatypes of the dictionary columns
 * @property keys the dictionary keys
 * @property places the places column values are read into, what is counted instead, and the record fields values name, with
 * the columns of row records' fields, by file path
 * @property threads how many threads build rows to compare them with those of the index replaced
 */
internal class IndexInput(
    val run: RunInfo,
    val files: FactsSource,
    val texts: (String) -> String?,
    val entities: List<EntityFact> = emptyList(),
    val relations: List<RelationFact> = emptyList(),
    val coverage: List<CoverageFact> = emptyList(),
    val declaredTexts: List<DeclaredTextFact> = emptyList(),
    val keys: List<KeyFact> = emptyList(),
    val places: ColumnPlaces.Result = ColumnPlaces.Result(emptyMap(), emptyMap(), emptyMap(), emptySet()),
    val resolve: (FileFacts) -> FileFacts = { it },
    val threads: Int = 1
)

/** Who follows the writing: [phase] is told each step as it starts, [progress] how far it got, and [note] what it did, at the end. */
internal class WritingSteps(val phase: (String) -> Unit = {}, val note: (String) -> Unit = {}, val progress: RunProgress? = null)

/** What the files of [input] say together: the entities, with their ids, and the rows that belong to the whole run. */
internal class RunRows(val input: IndexInput, replaced: ReplacedIndex?) {
    /** The paths of the files, in the order of their slots. */
    val paths: List<String> = input.files.paths.sorted()

    /** The most rows each of [paths] has in one table. */
    val most: IntArray
    val relations = ArrayList(input.relations)
    val triggerEvents = ArrayList<TriggerEventFact>()
    val declaredTexts = ArrayList(input.declaredTexts)
    val usesGaps = ArrayList<UsesGapFact>()
    val membersGaps = ArrayList<MembersGapFact>()

    /** One entity per key: of the facts of a key, the lowest precedence wins, then the smallest fact. */
    val entities: Map<String, EntityFact>
    val ids: EntityIds
    val containers: LineContainers

    init {
        val facts = ArrayList(input.entities)
        val mostRows = HashMap<String, Int>()
        input.files.forEach { file ->
            facts += file.entities
            relations += file.relations
            triggerEvents += file.triggerEvents
            declaredTexts += file.declaredTexts
            usesGaps += file.usesGaps
            membersGaps += file.membersGaps
            mostRows[file.path] = FileRows.most(file, input.places)
        }
        most = IntArray(paths.size) { mostRows.getValue(paths[it]) }
        entities = facts.groupBy { it.key }.mapValues { (_, same) ->
            same.minWith(compareBy<EntityFact>({ it.precedence }, { it.external }, { it.kind }, { it.display }, { it.parentKey ?: "" }))
        }
        ids = EntityIds.number(entities.keys.sorted(), replaced)
        containers = LineContainers(
            ids, facts.filter { it.kind in LineContainers.KINDS }.mapTo(HashSet()) { it.key },
            facts.filter { it.kind == EntityKind.PROCEDURE || it.kind == EntityKind.FUNCTION }.mapTo(HashSet()) { it.key }
        )
    }
}
