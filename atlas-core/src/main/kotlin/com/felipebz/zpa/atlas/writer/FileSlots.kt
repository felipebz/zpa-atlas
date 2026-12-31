//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

/**
 * The ids of a file's rows: each file has a slot, its id in `source_file`, and its row `n` of a table (from 1; for
 * `source_line`, its line `n`) the id `slot * block + n`. Slots rise with the files' paths, so ids follow the files in
 * path order and their rows in order. They leave gaps, where a later file finds a slot between its neighbours. Where a
 * gap is full, a few files around it get new slots. The rows of no file have the ids of slot 0.
 *
 * @property block the ids of a slot: a file with more rows goes on into the free slots after its own
 * @property gap the distance between the slots of two files numbered together
 */
class FileSlots internal constructor(internal val block: Long, internal val gap: Long) {
    /** The least distance between files that get new slots to make room: the next few new files there then move none. */
    private val room = minOf(8L, gap)

    /** The id of the first row of the file at [slot]. */
    internal fun firstRow(slot: Long): Long = slot * block + 1

    /** The last slot the [rows] of the file at [slot] take. */
    private fun last(slot: Long, rows: Int): Long = slot + maxOf(0, rows - 1) / block

    /**
     * The slot of each of [paths] (sorted). Each of [rows] is the most rows the file has in a table, and [runRows] the
     * most the run has outside any file. A file of [known] keeps its slot, and the new ones between two others share the
     * gap evenly; where they do not fit, or a file grew over the next one, a few files around that place move, those of
     * the least [cost] together. Without known files, all get even gaps.
     */
    internal fun number(paths: List<String>, rows: IntArray, known: Map<String, Long>, runRows: Int = 0, cost: (Int) -> Long = { 0 }): LongArray {
        val slots = Numbering(LongArray(paths.size) { known[paths[it]] ?: 0 }, rows, last(0, runRows), cost).fill()
        if (fits(slots, rows)) return slots
        // Only slots that did not come from this numbering, or millions of files, get here.
        return Numbering(LongArray(paths.size), rows, last(0, runRows), cost).fill().also { check(fits(it, rows)) { "Too many files for the ids of an index" } }
    }

    private fun fits(slots: LongArray, rows: IntArray) = slots.isEmpty() || last(slots.last(), rows.last()) < MAX_ID / block

    /** The numbering of the files whose slots are [slots], 0 for a file to give one; [before] is the last slot taken before the first file. */
    private inner class Numbering(private val slots: LongArray, private val rows: IntArray, private val before: Long, private val cost: (Int) -> Long) {
        fun fill(): LongArray {
            dropOverlapped()
            var index = 0
            while (index < slots.size) {
                if (slots[index] != 0L) {
                    index++
                    continue
                }
                val files = spaced(index until afterNew(index + 1))
                val step = step(files)
                var low = lastBefore(files.first)
                for (i in files) {
                    slots[i] = low + step
                    low = last(slots[i], rows[i])
                }
                index = files.last + 1
            }
            return slots
        }

        /** Takes the slot of a file that does not come after the rows of the one before it, or of that one when moving it costs less. */
        private fun dropOverlapped() {
            var previous = -1
            for (index in slots.indices) {
                if (slots[index] == 0L) continue
                val taken = if (previous < 0) before else last(slots[previous], rows[previous])
                if (slots[index] > taken) {
                    previous = index
                } else if (previous >= 0 && cost(previous) < cost(index) && slots[index] > slots[previous]) {
                    slots[previous] = 0
                    previous = index
                } else {
                    slots[index] = 0
                }
            }
        }

        /** The files to space evenly for the new files [added] to fit: those alone, or with the files around them that cost the least to move. */
        private fun spaced(added: IntRange): IntRange {
            if (step(added) > 0) return added
            var files = added
            var costBefore = 0L
            var costAfter = 0L
            // Past the last file there is always room, so a file is left on one side at least.
            while (step(files) < room) {
                val next = files.last + 1
                val withBefore = if (files.first > 0) costBefore + cost(files.first - 1) else Long.MAX_VALUE
                val withAfter = if (next < slots.size) costAfter + cost(next) else Long.MAX_VALUE
                if (withBefore <= withAfter) {
                    costBefore = withBefore
                    files = files.first - 1..files.last
                } else {
                    costAfter = withAfter
                    files = files.first until afterNew(next + 1)
                }
            }
            return files
        }

        /** The first file from [index] on that has a slot. */
        private fun afterNew(index: Int): Int {
            var next = index
            while (next < slots.size && slots[next] == 0L) next++
            return next
        }

        /** The last slot taken before the file at [index]. */
        private fun lastBefore(index: Int): Long = if (index == 0) before else last(slots[index - 1], rows[index - 1])

        /** The distance [files] would have, evenly spaced between their neighbours; 0 when they do not fit. */
        private fun step(files: IntRange): Long {
            val next = files.last + 1
            if (next == slots.size) return gap
            // A file larger than a block takes more slots than its own.
            val more = files.sumOf { last(0, rows[it]) }
            return maxOf(0, (slots[next] - lastBefore(files.first) - more) / (next - files.first + 1))
        }
    }

    internal companion object {
        /** The ids of millions of files stay below [MAX_ID]. */
        val DEFAULT = FileSlots(1L shl 20, 1024)

        /** The integers a page's script reads exactly are below it. */
        private const val MAX_ID = 1L shl 53
    }
}

/** A file of a text index: its [slot], how many [lines] it has, and the checksum of its text (empty when the index is not kept). */
internal class TextFile(val path: String, val slot: Long, val lines: Int, val sha256: String) {
    fun at(slot: Long) = TextFile(path, slot, lines, sha256)
}

/** What to do with a kept text index, sound otherwise, for the files of a run. */
internal sealed interface TextPlan {
    /** Every text is the same, at the same place: it is used as it is. */
    data object Same : TextPlan

    /** The lines of [deleted] go, then those of the files at [written] come: both in rowid order. */
    class Update(
        val deleted: List<TextFile>, val written: List<Int>, val changed: Int, val added: Int, val removed: Int, val moved: Int
    ) : TextPlan

    class Rebuild(val reason: String) : TextPlan

    companion object {
        /** How the text index of the files [before] becomes that of [files], both in path order. */
        fun of(before: List<TextFile>, files: List<TextFile>): TextPlan {
            val known = before.associateBy { it.path }
            val written = files.indices.filter { known[files[it].path]?.sha256 != files[it].sha256 }
            val moved = files.indices.filter { index -> known[files[index].path]?.let { it.sha256 == files[index].sha256 && it.slot != files[index].slot } == true }
            val current = files.mapTo(HashSet()) { it.path }
            val removed = before.filter { it.path !in current }
            if (written.isEmpty() && moved.isEmpty() && removed.isEmpty()) return Same
            val replaced = written.mapNotNull { known[files[it].path] }
            val touched = (removed + replaced).sumOf { it.lines.toLong() } + written.sumOf { files[it].lines.toLong() }
            val total = files.sumOf { it.lines.toLong() }
            if (touched >= total) return Rebuild("most of the text changed")
            // The lines of a file that moves are removed and added again.
            if (touched + 2 * moved.sumOf { files[it].lines.toLong() } >= total) return Rebuild("most of the text moves to other ids")
            return Update(
                (removed + replaced + moved.map { known.getValue(files[it].path) }).sortedBy { it.slot }, (written + moved).sorted(),
                changed = replaced.size, added = written.size - replaced.size, removed = removed.size, moved = moved.size
            )
        }
    }
}
