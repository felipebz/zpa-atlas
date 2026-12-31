//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.atlas.extract.sha256
import com.felipebz.zpa.atlas.model.ColumnPlaceFact
import com.felipebz.zpa.atlas.model.EntityKind
import com.felipebz.zpa.atlas.model.TypeShape
import com.felipebz.zpa.atlas.model.UnitFact
import com.felipebz.zpa.atlas.model.ValueAt
import com.felipebz.zpa.atlas.model.ValueField
import java.nio.ByteBuffer

/**
 * What is decided of a file by its own facts and what the other files say of the keys it looks up: its direct [places],
 * what is counted instead ([leftOut]) and the record fields its values name. [lookups] are the hashes of those keys
 * ([hash64]), in order, and [answers] a hash of what was said of them ([KeyAnswers]): while it is the same, so is the rest.
 */
internal class FilePlaces private constructor(
    val places: List<ColumnPlaceFact>, val leftOut: Map<String, Int>, val lookups: LongArray, val answers: Long,
    /** The checksum of all but the lookups. */
    val checksum: String
) {
    companion object {
        fun encode(places: List<ColumnPlaceFact>, leftOut: Map<String, Int>, valueFields: Map<ValueAt, ValueField>, lookups: LongArray, answers: Long): ByteArray =
            encoded {
                longs(lookups)
                longs(longArrayOf(answers))
                bytes(encoded { places(places); counts(leftOut) })
                bytes(encoded { valueFields(valueFields) })
            }

        fun decode(bytes: ByteArray): FilePlaces = decoded(bytes) {
            val lookups = longs()
            val answers = longs().single()
            val found = bytes()
            val fields = bytes()
            decoded(found) { FilePlaces(places(), counts(), lookups, answers, sha256(found) + sha256(fields)) }
        }

        fun decodeValueFields(bytes: ByteArray): Map<ValueAt, ValueField> = decoded(bytes) {
            longs()
            longs()
            bytes()
            decoded(bytes()) { valueFields() }
        }
    }
}

/** The keys looked up while the places of a file are decided. */
internal class Lookups {
    val keys = HashSet<String>()

    fun add(key: String) {
        keys += key
    }
}

/**
 * What the files and the dictionary of a run say of each key the places are decided by: its kind, its type as declared
 * and as written, the unit that declares it, and the columns or the datatype the dictionary gives it.
 */
internal class KeyAnswers(
    private val kinds: Map<String, EntityKind>, private val shapes: Map<String, TypeShape>, private val texts: Map<String, String>,
    private val declaredIn: Map<String, UnitFact>, private val relationColumns: Map<String, List<String>>, private val dictionaryTexts: Map<String, String>
) {
    /** The hashes of [keys], in order, and the hash of what is said of them. */
    fun of(keys: Set<String>): Pair<LongArray, Long> {
        val answers = keys.map { hash64(it) to of(it) }.sortedBy { it.first }
        return LongArray(answers.size) { answers[it].first } to answers.fold(0L) { all, (_, answer) -> joined(all, answer) }
    }

    /** What [of] gives for the keys of each of [lookups], told by their hashes alone. */
    fun of(lookups: List<LongArray>): LongArray {
        val table = LongTable(lookups)
        parts { key, answer -> table.add(hash64(key), answer) }
        return LongArray(lookups.size) { index -> lookups[index].fold(0L) { all, key -> joined(all, table[key]) } }
    }

    /** The sum of what each map says, so that it does not depend on which one is asked first. */
    private fun of(key: String): Long =
        (kinds[key]?.let(::said) ?: 0) + (shapes[key]?.let(::said) ?: 0) + (texts[key]?.let(::said) ?: 0) + (declaredIn[key]?.let(::said) ?: 0) +
            (relationColumns[key]?.let(::said) ?: 0) + (dictionaryTexts[key]?.let(::saidByDictionary) ?: 0)

    private fun parts(part: (key: String, answer: () -> Long) -> Unit) {
        for ((key, kind) in kinds) part(key) { said(kind) }
        for ((key, shape) in shapes) part(key) { said(shape) }
        for ((key, text) in texts) part(key) { said(text) }
        for ((key, unit) in declaredIn) part(key) { said(unit) }
        for ((key, columns) in relationColumns) part(key) { said(columns) }
        for ((key, text) in dictionaryTexts) part(key) { saidByDictionary(text) }
    }

    private fun said(kind: EntityKind) = hash64("kind ${kind.name}")
    /** With its hash code: as text, a missing name and one written `null` are the same. */
    private fun said(shape: TypeShape) = hash64("shape ${shape.hashCode()} $shape")
    private fun said(text: String) = hash64("text $text")

    /** Where the unit is does not matter: only how it was compiled. */
    private fun said(unit: UnitFact) = hash64("unit ${unit.kind} ${unit.name} ${unit.compilationSchema}")
    private fun said(columns: List<String>) = hash64("columns ${columns.hashCode()} $columns")
    private fun saidByDictionary(text: String) = hash64("dictionary $text")

    private fun joined(all: Long, answer: Long) = mixed(all * 31 + answer)
}

/** A sum for each of the hashes in [lookups]. */
private class LongTable(lookups: List<LongArray>) {
    private val mask: Int
    private val keys: LongArray
    private val sums: LongArray

    init {
        val distinct = LongSet().apply { for (hashes in lookups) hashes.forEach(::add) }
        mask = distinct.capacity - 1
        keys = distinct.table
        sums = LongArray(keys.size)
    }

    /** Adds [answer] to the sum of [key], when it is one of the hashes. */
    fun add(key: Long, answer: () -> Long) {
        val at = LongSet.find(keys, mask, key)
        if (keys[at] == key) sums[at] += answer()
    }

    operator fun get(key: Long): Long = sums[LongSet.find(keys, mask, key)]
}

/** A set of hashes ([hash64], never 0). */
internal class LongSet {
    var table = LongArray(1 shl 10)
        private set
    val capacity get() = table.size
    var size = 0
        private set

    fun add(key: Long) {
        val at = find(table, capacity - 1, key)
        if (table[at] == key) return
        table[at] = key
        if (++size > capacity / 2) grow()
    }

    /** The hashes, in order. */
    fun hashes(): LongArray = table.filter { it != 0L }.toLongArray().apply { sort() }

    operator fun contains(key: Long) = table[find(table, capacity - 1, key)] == key

    private fun grow() {
        val old = table
        table = LongArray(old.size * 2)
        for (key in old) if (key != 0L) table[find(table, capacity - 1, key)] = key
    }

    companion object {
        /** [hashes] by their eight bytes each, and back. */
        fun bytes(hashes: LongArray): ByteArray = ByteBuffer.allocate(hashes.size * Long.SIZE_BYTES).also { it.asLongBuffer().put(hashes) }.array()
        fun hashes(bytes: ByteArray): LongArray = ByteBuffer.wrap(bytes).asLongBuffer().let { longs -> LongArray(longs.remaining()).also(longs::get) }

        /** The hashes of [keys]. */
        fun of(keys: Collection<String>) = LongSet().apply { for (key in keys) add(hash64(key)) }

        /** Where [key] is in [table], or the free place it would take. */
        fun find(table: LongArray, mask: Int, key: Long): Int {
            var at = key.toInt() and mask
            while (table[at] != 0L && table[at] != key) at = (at + 1) and mask
            return at
        }
    }
}

/** A hash of [text] of 64 bits, never 0, the same in every run. */
internal fun hash64(text: String): Long {
    var hash = -0x340d631b7bdddcdbL
    for (char in text) hash = (hash xor char.code.toLong()) * 0x100000001b3L
    return mixed(hash).let { if (it == 0L) 1 else it }
}

private fun mixed(hash: Long): Long {
    var mixed = hash
    mixed = (mixed xor (mixed ushr 33)) * -0xae502812aa7333L
    mixed = (mixed xor (mixed ushr 33)) * -0x3b314601e57a13adL
    return mixed xor (mixed ushr 33)
}
