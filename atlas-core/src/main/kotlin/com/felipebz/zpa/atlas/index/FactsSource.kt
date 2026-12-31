//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.api.project.ProjectExternalRelation
import com.felipebz.zpa.atlas.dictionary.DictionarySynonym
import com.felipebz.zpa.atlas.model.FileFacts

/**
 * The facts of the run's files, by path: what the phases after the walks read. A run may keep them in memory ([ListFacts])
 * or on disk, one file at a time ([StoredFacts]); callers that read them more than once ask the source again instead of
 * holding them, and ask for the [outline]s when they need no more.
 */
internal interface FactsSource {
    /** How many files the source holds. */
    val size: Int

    /** The path of every file it holds, in order. */
    val paths: List<String>

    /** The facts of [path]. */
    fun get(path: String): FileFacts

    fun outline(path: String): FileOutline

    /** The checksum of the facts of [path]: the same facts have the same. */
    fun checksum(path: String): String

    /** Every file's outline, one at a time, in the order of [paths]. */
    fun forEachOutline(action: (FileOutline) -> Unit) {
        for (chunk in paths.chunked(READ_AHEAD)) chunk.parallelStream().map(::outline).toList().forEach(action)
    }

    /** The dictionary relations the files resolved, once per file: the codec keeps them apart from the facts. */
    val dictionaryRelations: List<ProjectExternalRelation>

    /** The synonyms the files followed. */
    val dictionarySynonyms: List<DictionarySynonym>

    private companion object {
        const val READ_AHEAD = 256
    }
}

/** The facts of a run that keeps them all in memory. */
internal class ListFacts(files: List<FileFacts>) : FactsSource {
    private val byPath = files.associateByTo(sortedMapOf()) { it.path }

    override val size: Int get() = byPath.size
    override val paths: List<String> = byPath.keys.toList()

    override fun get(path: String): FileFacts = byPath[path] ?: throw IllegalStateException("No facts for $path")

    override fun outline(path: String): FileOutline = FileOutline.of(get(path))

    override fun checksum(path: String): String = EncodedFacts.of(get(path)).checksum

    override val dictionaryRelations: List<ProjectExternalRelation> = byPath.values.flatMap { it.dictionaryRelations }

    override val dictionarySynonyms: List<DictionarySynonym> = byPath.values.flatMap { it.dictionarySynonyms }
}
