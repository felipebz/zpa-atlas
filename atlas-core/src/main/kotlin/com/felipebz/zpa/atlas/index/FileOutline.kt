//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.api.project.ProjectExternalRelation
import com.felipebz.zpa.atlas.dictionary.DictionarySynonym
import com.felipebz.zpa.atlas.extract.FormsReferences
import com.felipebz.zpa.atlas.extract.sha256
import com.felipebz.zpa.atlas.model.*

/**
 * What the steps that join every file read of one: all but what only its own rows and places need, which stays in its
 * facts. [arguments] are the `INTO`s that pass values into routines and out of them ([RoutineFlow]).
 */
internal class FileOutline(
    val path: String,
    val units: List<UnitFact>,
    val entities: List<EntityFact>,
    val relations: List<RelationFact>,
    val triggerEvents: List<TriggerEventFact>,
    val declaredTexts: List<DeclaredTextFact>,
    val usesGaps: List<UsesGapFact>,
    val membersGaps: List<MembersGapFact>,
    val declaredShapes: List<DeclaredShapeFact>,
    val declared: List<Declared>,
    /** The candidates of each call the file's walk could not decide. */
    val undecidedCalls: List<List<String>>,
    val arguments: List<IntoFact>,
    /** The Forms modules the file calls, by key: the rows of a call depend on whether the run has its module. */
    val moduleCalls: List<String>,
    /** The most rows the file has in a table that numbers them, its places and its notes aside. */
    val mostRows: Int,
    /** How many coverage notes its walk made. */
    val notes: Int
) {
    /**
     * An entity the file declares: [unitIndex] is the unit of its first occurrence that does, -1 without one; [definition]
     * tells whether one of them is its `DEFINITION`.
     */
    class Declared(val key: String, val unitIndex: Int, val definition: Boolean)

    companion object {
        fun of(facts: FileFacts) = FileOutline(
            facts.path, facts.units, facts.entities, facts.relations, facts.triggerEvents, facts.declaredTexts, facts.usesGaps, facts.membersGaps,
            facts.declaredShapes, declared(facts),
            facts.occurrences.filter { it.entityKey == null && it.candidateKeys.isNotEmpty() && Role.CALL in it.roles }.map { it.candidateKeys },
            facts.intos.filter { it.source == PlaceSource.IN_ARGUMENT || it.source == PlaceSource.OUT_ARGUMENT || RoutineFlow.isBodyOutside(it) },
            FormsReferences.moduleCalls(facts), mostRows(facts), facts.coverage.size
        )

        private fun declared(facts: FileFacts): List<Declared> {
            val declared = LinkedHashMap<String, Declared>()
            for (occurrence in facts.occurrences) {
                val key = occurrence.entityKey ?: continue
                val definition = Role.DEFINITION in occurrence.roles
                if (!definition && Role.DECLARATION !in occurrence.roles) continue
                val now = Declared(key, occurrence.unitIndex.takeIf { it in facts.units.indices } ?: -1, definition)
                declared.merge(key, now) { before, _ -> Declared(key, if (before.unitIndex >= 0) before.unitIndex else now.unitIndex, before.definition || definition) }
            }
            return declared.values.toList()
        }

        private fun mostRows(facts: FileFacts): Int = maxOf(
            maxOf(facts.units.size, facts.statements.size, facts.occurrences.size + facts.formsUses.size),
            maxOf(facts.queryBlocks.size, facts.predicates.size),
            maxOf(facts.docComments.size, facts.formsObjects.size),
            maxOf(facts.occurrences.sumOf { it.candidateKeys.size }, facts.occurrences.sumOf { it.arguments.size }),
            maxOf(facts.occurrences.sumOf { it.writtenValues.size }, facts.occurrences.sumOf { occurrence -> occurrence.writtenValues.sumOf { it.reads.size } })
        )
    }
}

/** The facts of a file and what the run keeps of them, [encoded]: made on the thread of its walk, which then lets the facts go. */
internal class EncodedFacts private constructor(
    val path: String, val relations: List<ProjectExternalRelation>, val synonyms: List<DictionarySynonym>, val facts: ByteArray, val outline: ByteArray,
    /** Whether the walk failed. */
    val failed: Boolean
) {
    val checksum = sha256(facts)

    companion object {
        /** The coverage note of a file whose walk failed. */
        const val EXTRACTION_FAILED = "EXTRACTION_FAILED"

        fun of(facts: FileFacts) = EncodedFacts(
            facts.path, facts.dictionaryRelations, facts.dictionarySynonyms, encoded { facts(facts) }, encoded { outline(FileOutline.of(facts)) },
            facts.coverage.any { it.kind == EXTRACTION_FAILED }
        )
    }
}
