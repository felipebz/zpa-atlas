//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

import com.felipebz.zpa.atlas.index.ColumnPlaces
import com.felipebz.zpa.atlas.extract.sha256
import com.felipebz.zpa.atlas.index.FactsSource
import com.felipebz.zpa.atlas.index.KeptIndex
import com.felipebz.zpa.atlas.index.RunProgress
import com.felipebz.zpa.atlas.index.hash64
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
    val places: ColumnPlaces.Result = ColumnPlaces.Result(emptyMap(), emptyMap(), { emptyMap() }, emptySet()) { "" },
    val resolve: (FileFacts) -> FileFacts = { it },
    val threads: Int = 1
)

/** Who follows the writing: [phase] is told each step as it starts, [progress] how far it got, and [note] what it did, at the end. */
internal class WritingSteps(val phase: (String) -> Unit = {}, val note: (String) -> Unit = {}, val progress: RunProgress? = null)

/**
 * What the files of [input] say together: the entities, with their ids, and the rows that belong to the whole run. With
 * [compared], also what tells whether a file has the rows it had ([source]).
 */
internal class RunRows(val input: IndexInput, replaced: ReplacedIndex?, compared: Boolean = false) {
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

    /** The hashes of the entities each of [paths] declares; empty when not compared. */
    private val declared = ArrayList<LongArray>()
    private val moduleCalls = HashMap<String, List<String>>()

    init {
        val containerKeys = HashSet<String>()
        val subprograms = HashSet<String>()
        val best = HashMap<String, EntityFact>()
        fun take(fact: EntityFact) {
            if (fact.kind in LineContainers.KINDS) containerKeys += fact.key
            if (fact.kind == EntityKind.PROCEDURE || fact.kind == EntityKind.FUNCTION) subprograms += fact.key
            best.merge(fact.key, fact) { known, other -> if (BEST.compare(other, known) < 0) other else known }
        }
        input.entities.forEach(::take)
        val mostRows = ArrayList<Int>()
        input.files.forEachOutline { file ->
            file.entities.forEach(::take)
            relations += file.relations
            triggerEvents += file.triggerEvents
            declaredTexts += file.declaredTexts
            usesGaps += file.usesGaps
            membersGaps += file.membersGaps
            mostRows += FileRows.most(file, input.places)
            if (compared) {
                declared += LongArray(file.declared.size) { hash64(file.declared[it].key) }
                if (file.moduleCalls.isNotEmpty()) moduleCalls[file.path] = file.moduleCalls
            }
        }
        most = mostRows.toIntArray()
        entities = best
        ids = EntityIds.number(entities.keys.sorted(), replaced)
        containers = LineContainers(ids, containerKeys, subprograms)
    }

    /**
     * A checksum of all the rows of the file at [index] and the containers of its lines are made from, its text and the
     * ids aside: its facts, its places, what the run makes of the entities it declares and of its calls, and the build
     * that makes them. Null when the build cannot be told.
     */
    fun source(index: Int): String? {
        val build = KeptIndex.BUILD ?: return null
        val path = paths[index]
        val roles = StringBuilder()
        for (key in declared[index]) roles.append(containers.roleOf(key))
        val missing = moduleCalls[path].orEmpty() - input.places.modules
        return sha256("$build ${input.files.checksum(path)} ${input.places.checksum(path)} $roles $missing")
    }

    private companion object {
        val BEST = compareBy<EntityFact>({ it.precedence }, { it.external }, { it.kind }, { it.display }, { it.parentKey ?: "" })
    }
}
