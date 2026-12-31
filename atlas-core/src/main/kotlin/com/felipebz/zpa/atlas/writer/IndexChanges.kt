//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

import com.felipebz.zpa.atlas.index.LongSet
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * What an index has of a file, for a later run to tell whether it would write the same: the checksums of its [rows], of
 * its [text] and of the [containers] of its lines, with how many rows and lines there are. The ids are in them, so a file
 * another one changes (the line of a call there, the kind of an entity, a column that is no longer one) differs too.
 *
 * [source] is the checksum of what those were made from ([RunRows.source]; empty when it cannot be told) and [keys] the
 * hashes of the entities whose ids they have, or would have if the run had them: while both say the same, a run does not
 * read the facts of the file to make them again.
 */
internal class FileChecksums(
    val rows: String, val text: String, val containers: String, val rowCount: Int, val lineCount: Int, val source: String, val keys: LongArray
) {
    companion object {
        /** The checksums of each file of [run] at [slots], [texts] telling its text: those of [before] where they would be the same. */
        fun of(
            run: RunRows, slots: LongArray, texts: List<TextFile>, layout: FileSlots, before: Map<String, ReplacedIndex.File>, fileDone: () -> Unit
        ): List<FileChecksums> {
            val checksums = arrayOfNulls<FileChecksums>(run.paths.size)
            val next = AtomicInteger()
            val workers = run.input.threads.coerceIn(1, maxOf(1, checksums.size))
            val executor = Executors.newFixedThreadPool(workers) { Thread(it, "atlas-index checksums").apply { isDaemon = true } }
            try {
                val work = Callable {
                    val files = Files(run, layout)
                    while (true) {
                        val index = next.getAndIncrement()
                        if (index >= checksums.size) break
                        val text = textOf(texts[index])
                        val source = run.source(index).orEmpty()
                        val known = before[run.paths[index]]?.takeIf { it.slot == slots[index] }?.checksums
                        checksums[index] =
                            if (known != null && known.stands(source, text, run.ids.changed)) known else files.of(index, slots[index], source, text, texts[index].lines)
                        fileDone()
                    }
                }
                executor.invokeAll(List(workers) { work }).forEach { it.get() }
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            } finally {
                executor.shutdownNow()
            }
            return checksums.map { it!! }
        }

        /** Builds the rows of the files of [run], one after another, for their checksums. */
        private class Files(private val run: RunRows, layout: FileSlots) {
            private val checksum = RowChecksum()
            private val asked = HashSet<String>()
            private val rows = FileRows(checksum, layout).apply { start(run.ids.telling(asked), emptyList()) }
            private val containers = run.containers.telling(asked)

            fun of(index: Int, slot: Long, source: String, text: String, lines: Int): FileChecksums {
                asked.clear()
                val facts = run.input.files.get(run.paths[index])
                rows.writeFile(slot, run.input.resolve(facts), run.input.places)
                val count = checksum.rows
                val ofRows = checksum.take()
                for (container in containers.of(facts, lines)) checksum.put(container)
                return FileChecksums(ofRows, text, checksum.take(), count, lines, source, LongSet.of(asked).hashes())
            }
        }

        private fun textOf(text: TextFile) = "${SourceTextIndex.LINES_FORMAT} ${text.sha256}"
    }

    /** Whether these are those of a file made from [source] with the text [text], where the entities [changed] came or went. */
    private fun stands(source: String, text: String, changed: LongSet?) =
        changed != null && source.isNotEmpty() && this.source == source && this.text == text && (changed.size == 0 || keys.none { it in changed })
}

/**
 * What an update changes in the files of an index: by place among the files of the run, those to write rows of ([rows]),
 * lines of ([lines]), or only the containers of the lines of ([containers]); and the files of the index whose rows
 * ([oldRows]) and lines ([oldLines]) go first, in the order of their slots.
 */
internal class IndexChanges private constructor(
    val rows: List<Int>, val lines: List<Int>, val containers: List<Int>, val oldRows: List<ReplacedIndex.File>, val oldLines: List<ReplacedIndex.File>,
    val removed: Int, private val compared: List<Int>, private val touched: Long, private val total: Long
) {
    /** Every file with something to write. */
    val files: List<Int> get() = (rows + lines + containers).distinct().sorted()

    /** Every file whose checksums are written: those of [files], and of the files whose rows came out the same from something else. */
    val checksums: List<Int> get() = (files + compared).distinct().sorted()

    /** Why the index is faster to write again than to update; null when it is not. */
    fun tooMany(): String? =
        if (touched <= FEW_ROWS || touched <= total / LARGEST_SHARE) null else "${100 * touched / total}% of the rows are other than before"

    companion object {
        /**
         * Replacing a row in place takes about as long as writing seven again: it is looked up in every index of its table,
         * twice, where a new index has them sorted once.
         */
        private const val LARGEST_SHARE = 7

        /** So few rows take a moment either way. */
        private const val FEW_ROWS = 100_000

        /** What changes from the files [before] to those of [run], at [slots] with [checksums]. */
        fun of(run: RunRows, slots: LongArray, checksums: List<FileChecksums>, before: Map<String, ReplacedIndex.File>): IndexChanges {
            val rows = ArrayList<Int>()
            val lines = ArrayList<Int>()
            val containers = ArrayList<Int>()
            for ((index, path) in run.paths.withIndex()) {
                val old = before[path]
                val now = checksums[index]
                if (old == null || old.checksums.rows != now.rows) rows += index
                if (old == null || old.slot != slots[index] || old.checksums.text != now.text) lines += index
                else if (old.checksums.containers != now.containers) containers += index
            }
            val present = run.paths.toHashSet()
            val removed = before.filterKeys { it !in present }.values
            val oldRows = (removed + rows.mapNotNull { before[run.paths[it]] }).sortedBy { it.slot }
            val oldLines = (removed + lines.mapNotNull { before[run.paths[it]] }).sortedBy { it.slot }
            val gone = oldRows.sumOf { it.checksums.rowCount.toLong() } + oldLines.sumOf { it.checksums.lineCount.toLong() }
            val written = rows.sumOf { checksums[it].rowCount.toLong() } + (lines + containers).sumOf { checksums[it].lineCount.toLong() }
            return IndexChanges(
                rows, lines, containers, oldRows, oldLines, removed.size, run.paths.indices.filter { before[run.paths[it]]?.checksums !== checksums[it] }, maxOf(gone, written) + run.ids.added + run.ids.dropped,
                checksums.sumOf { it.rowCount.toLong() + it.lineCount }
            )
        }
    }
}
