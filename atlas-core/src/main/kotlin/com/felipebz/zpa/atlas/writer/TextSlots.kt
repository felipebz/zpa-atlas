//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

/** A file of a text index: its [slot], how many [lines] it has, and the checksum of its text. */
internal class TextFile(val path: String, val slot: Long, val lines: Int, val sha256: String)

/**
 * The rowids of `source_line`: each file has a slot, and its line `n` the rowid `slot * BLOCK + n`. Slots rise with the
 * files' paths, so rowids follow the files in path order and their lines in order. They leave gaps, where a later file
 * finds a slot between its neighbours. Where a gap is full, a few files around it get new slots.
 */
internal object TextSlots {
    /** The rowids of a slot: a file with more lines goes on into the free slots after its own. */
    const val BLOCK = 1L shl 20

    /**
     * The distance between the slots of two files numbered together. The rowids of millions of files stay below 2^53,
     * the integers a page's script reads exactly.
     */
    const val GAP = 1024L

    /** The least distance between files that get new slots to make room: the next few new files there then move none. */
    private const val ROOM = 8L

    /** The rowid of the first line of the file at [slot]. */
    fun firstRow(slot: Long): Long = slot * BLOCK + 1

    /** The slot of the file at [index] when all are numbered at once, with even gaps. */
    fun even(index: Int): Long = (index + 1) * GAP

    /** The last slot the [lines] of the file at [slot] take. */
    private fun last(slot: Long, lines: Int): Long = slot + (lines - 1) / BLOCK

    /**
     * How the kept text index [before] becomes that of [paths] (sorted), whose texts have the checksums [hashes] and
     * the line counts [lines] gives. A file keeps its slot, and the new ones between two others share the gap evenly;
     * where they do not fit, a few files around them move.
     */
    fun plan(before: List<TextFile>, paths: List<String>, hashes: List<String>, lines: (String) -> Int): TextPlan {
        val known = before.associateBy { it.path }
        val counts = IntArray(paths.size)
        val written = ArrayList<Int>()
        for ((index, path) in paths.withIndex()) {
            val old = known[path]
            if (old != null && old.sha256 == hashes[index]) {
                counts[index] = old.lines
                continue
            }
            counts[index] = lines(path)
            if (counts[index] > BLOCK) return TextPlan.Rebuild("a changed file has more than $BLOCK lines")
            written += index
        }
        val current = paths.toHashSet()
        val removed = before.filter { it.path !in current }
        val replaced = written.mapNotNull { known[paths[it]] }
        val touched = (removed + replaced).sumOf { it.lines.toLong() } + written.sumOf { counts[it].toLong() }
        if (written.isEmpty() && removed.isEmpty()) return TextPlan.Same(before)
        val total = counts.sumOf { it.toLong() }
        if (touched >= total) return TextPlan.Rebuild("most of the text changed")

        // The lines of a changed file are written again wherever it goes.
        val rewritten = written.toHashSet()
        val slots = slots(paths, counts, known) { if (it in rewritten) 0 else counts[it].toLong() }
        val moved = paths.indices.filter { it !in rewritten && known.getValue(paths[it]).slot != slots[it] }
        // The lines of a file that moves are removed and added again.
        if (touched + 2 * moved.sumOf { counts[it].toLong() } >= total) return TextPlan.Rebuild("making room for the new files moves most of the text")
        return TextPlan.Update(
            paths.indices.map { TextFile(paths[it], slots[it], counts[it], hashes[it]) },
            deleted = (removed + replaced + moved.map { known.getValue(paths[it]) }).sortedBy { it.slot }, written = (written + moved).sorted(),
            changed = replaced.size, added = written.size - replaced.size, removed = removed.size, moved = moved.size
        )
    }

    /**
     * The slots of [paths], those of [known] as they are but around a place where the new files between two others do
     * not fit: there, a few files get new slots, evenly spaced, the new files among them. [cost] is how many lines move
     * with a file.
     */
    private fun slots(paths: List<String>, lines: IntArray, known: Map<String, TextFile>, cost: (Int) -> Long): LongArray {
        // A new file has slot 0 until it is given one.
        val slots = LongArray(paths.size) { known[paths[it]]?.slot ?: 0 }
        var index = 0
        while (index < paths.size) {
            if (slots[index] != 0L) {
                index++
                continue
            }
            val files = room(slots, lines, cost, index until afterNew(slots, index + 1))
            val step = step(slots, lines, files)
            var low = lastBefore(slots, lines, files.first)
            for (i in files) {
                slots[i] = low + step
                low = last(slots[i], lines[i])
            }
            index = files.last + 1
        }
        return slots
    }

    /** The files to space evenly for the new files [added] to fit: those alone, or with the files around them that move the fewest lines. */
    private fun room(slots: LongArray, lines: IntArray, cost: (Int) -> Long, added: IntRange): IntRange {
        if (step(slots, lines, added) > 0) return added
        var files = added
        var before = 0L
        var after = 0L
        // Past the last file there is always room, so a file is left on one side at least.
        while (step(slots, lines, files) < ROOM) {
            val next = files.last + 1
            val withBefore = if (files.first > 0) before + cost(files.first - 1) else Long.MAX_VALUE
            val withAfter = if (next < slots.size) after + cost(next) else Long.MAX_VALUE
            if (withBefore <= withAfter) {
                before = withBefore
                files = files.first - 1..files.last
            } else {
                after = withAfter
                files = files.first until afterNew(slots, next + 1)
            }
        }
        return files
    }

    /** The first file from [index] on that has a slot. */
    private fun afterNew(slots: LongArray, index: Int): Int {
        var next = index
        while (next < slots.size && slots[next] == 0L) next++
        return next
    }

    /** The last slot taken before the file at [index]. */
    private fun lastBefore(slots: LongArray, lines: IntArray, index: Int): Long = if (index == 0) 0 else last(slots[index - 1], lines[index - 1])

    /** The distance [files] would have, evenly spaced between their neighbours; 0 when they do not fit. */
    private fun step(slots: LongArray, lines: IntArray, files: IntRange): Long {
        val next = files.last + 1
        if (next == slots.size) return GAP
        // A file larger than a block takes more slots than its own.
        val more = files.sumOf { last(0, lines[it]) }
        return maxOf(0, (slots[next] - lastBefore(slots, lines, files.first) - more) / (next - files.first + 1))
    }
}

/** What to do with a kept text index, sound otherwise, for the texts of a run. */
internal sealed interface TextPlan {
    /** Every text is the same: it is used as it is. */
    class Same(val files: List<TextFile>) : TextPlan

    /** The lines of [deleted] go, then those of the files of [files] at [written] come: both in rowid order. */
    class Update(
        val files: List<TextFile>, val deleted: List<TextFile>, val written: List<Int>,
        val changed: Int, val added: Int, val removed: Int, val moved: Int
    ) : TextPlan

    class Rebuild(val reason: String) : TextPlan
}
