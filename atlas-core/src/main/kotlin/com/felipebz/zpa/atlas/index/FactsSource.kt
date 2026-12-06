//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.atlas.model.FileFacts

/**
 * The facts of the run's files, by path: what the phases after the walks read. A run may keep them in memory ([ListFacts])
 * or on disk, one file at a time; callers that read them more than once ask the source again instead of holding them.
 */
internal interface FactsSource {
    /** How many files the source holds. */
    val size: Int

    /** The path of every file it holds (in any order). */
    val paths: List<String>

    /** The facts of [path]. */
    fun get(path: String): FileFacts

    /** Every file's facts, one at a time, in the order the source keeps them. */
    fun forEach(action: (FileFacts) -> Unit)

    /** The dictionary relations the files resolved, once per file: the codec keeps them apart from the facts. */
    val dictionaryRelations: List<com.felipebz.zpa.api.project.ProjectExternalRelation>

    /** The synonyms the files followed. */
    val dictionarySynonyms: List<com.felipebz.zpa.atlas.dictionary.DictionarySynonym>

}

/** The facts of a run that keeps them all in memory. */
internal class ListFacts(files: List<FileFacts>) : FactsSource {
    private val files = files.toList()
    private val byPath = files.associateBy { it.path }

    override val size: Int get() = files.size
    override val paths: List<String> = files.map { it.path }

    override fun get(path: String): FileFacts = byPath[path] ?: throw IllegalStateException("No facts for $path")

    override fun forEach(action: (FileFacts) -> Unit) {
        files.forEach(action)
    }

    override val dictionaryRelations: List<com.felipebz.zpa.api.project.ProjectExternalRelation> =
        files.flatMap { it.dictionaryRelations }

    override val dictionarySynonyms: List<com.felipebz.zpa.atlas.dictionary.DictionarySynonym> =
        files.flatMap { it.dictionarySynonyms }

}
