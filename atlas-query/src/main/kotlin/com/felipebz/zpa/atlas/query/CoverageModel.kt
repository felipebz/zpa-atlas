//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import kotlinx.serialization.Serializable

/**
 * What the index does not cover, for the whole index: the files that did not parse cleanly, its coverage notes by
 * kind, and its occurrences by status, the unresolved ones by reason.
 */
@Serializable
data class IndexCoverage(
    /** The files whose parse failed or was recovered, by path: at most [PARSE_PROBLEMS_SHOWN] of [parseProblemTotal]. */
    val parseProblems: List<FileParse>,
    val parseProblemTotal: Long,
    /** By kind, those that may leave uses out first, then by kind. */
    val notes: List<CoverageKind>,
    val occurrencesByStatus: List<Count>,
    /** The unresolved occurrences by reason, the most first. */
    val unresolvedByReason: List<Count>
) {
    companion object {
        /** The most files [parseProblems] lists. */
        const val PARSE_PROBLEMS_SHOWN = 1000
    }
}

/**
 * The coverage notes of one [kind]: how many, in how many files ([files]; a note of the whole index is in none), and
 * how many things they count ([items]: the count a note's message starts with, else one per note). [hidesUses]: what
 * they leave out may be a use of an object, which "who uses" and the impact then miss.
 */
@Serializable
data class CoverageKind(val kind: String, val notes: Long, val files: Long, val items: Long, val hidesUses: Boolean)

/** A page of the coverage notes of one kind: each with its file (null for a note of the whole index), by file and id. */
@Serializable
data class CoverageNotePage(val kind: String, val total: Long, val rows: List<CoverageNote>)

@Serializable
data class CoverageNote(val path: String?, val message: String)

/**
 * What may be a use of an entity that the index did not tie to it: the occurrences it could not resolve whose written
 * name ends in the entity's [name] ([unresolved], the first of them in [unresolvedShown]), and the lines whose text
 * names it where no occurrence starting on that line names it, whole or as a part of a dotted name ([mentions]:
 * comments, strings, SQL built at run time, code not parsed). [mentionsRead] is how many lines holding the text were read for them: [mentionsComplete] false when
 * the text index had more.
 */
@Serializable
data class EntityCoverage(
    val name: String,
    val unresolved: Long,
    val unresolvedShown: List<UnresolvedMention>,
    val mentions: Long,
    val mentionsShown: List<TextMention>,
    val mentionsRead: Long,
    val mentionsComplete: Boolean
) {
    companion object {
        /** The most mentions of each kind an answer lists. */
        const val SHOWN = 20
        /** The most lines holding the name's text that are read for its mentions. */
        const val MENTION_LINES_READ = 5000
    }
}

/** An unresolved occurrence: where, the name as written, and why the index could not resolve it. */
@Serializable
data class UnresolvedMention(val path: String, val line: Int, val written: String, val reason: String?, val code: CodeAt? = null)

/** A line whose text names an entity where the index tied no name: where, and the line. */
@Serializable
data class TextMention(val path: String, val line: Int, val text: String, val code: CodeAt? = null)
