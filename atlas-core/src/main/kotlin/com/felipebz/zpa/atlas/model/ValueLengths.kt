//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.model

/**
 * What the length of a padded value is ([ValueLengths.lengths]): [EXACT] the length `LPAD` or `RPAD` gives it, [AT_MOST]
 * that length or less, a function outside the pad taking a part of it.
 */
enum class Padded : StoredEnum { EXACT, AT_MOST }

/**
 * What the functions a column's value is read through make of its length ([ValueLengths.lengths]).
 *
 * What lands: at most [length] in [unit] (a literal length, or a start of `SUBSTR` counted from the end), and [skipped] in
 * [skippedUnit] taken off the front by a start past the first, which leaves at most the size compared less [skipped].
 * With [padded], the length is the pad's, whatever the column's size, and a null [length] is one the code does not write
 * as a literal.
 *
 * What is lost: a value longer than [cutChars] characters or [cutBytes] bytes is cut on the way, without an error.
 * `CHAR` for `SUBSTR`, `LPAD` and `RPAD`, `BYTE` for `SUBSTRB`.
 *
 * [trimmedBy] is the function (`LTRIM`, `RTRIM`, `TRIM`) that, trimming blanks outside, takes the padding of a [padded]
 * value off; null when none does.
 */
data class LengthLimits(
    val length: Int?, val unit: String?, val skipped: Int?, val skippedUnit: String?,
    val padded: Padded? = null, val cutChars: Int? = null, val cutBytes: Int? = null, val trimmedBy: String? = null
)

/**
 * The functions that give their first argument another length, in a list of value functions: the function's name, then
 * its lengths in parentheses, each a whole-number literal or `?`: the start and length of `SUBSTR` and `SUBSTRB`
 * (`SUBSTR(1,5)`, `SUBSTRB(16)`, `SUBSTR(1,?)`), the length of `LPAD` and `RPAD` (`RPAD(10)`, `LPAD(?)`), then `?` when
 * they pad with anything but blanks (`RPAD(10,?)`). A trim of blanks is its name alone, or `TRIM(LEADING)` and
 * `TRIM(TRAILING)` for one end; one of anything else has a `?` (`TRIM(?)`).
 */
object ValueLengths {
    /** The functions that give back a part of their first argument. */
    val SUBSTRINGS = setOf("SUBSTR", "SUBSTRB")

    /** The functions that give back their first argument padded or cut to a length, in characters at most. */
    val PADS = setOf("LPAD", "RPAD")

    /** The functions that may make the value longer or put other text before it, beside a concatenation. */
    private val LENGTHENING = setOf("REPLACE", "REGEXP_REPLACE")

    /** The functions that take characters off the ends of their first argument, blanks unless told otherwise. */
    val TRIMS = listOf("LTRIM", "RTRIM", "TRIM")

    /** The entries of the trims that take off the blanks each pad puts in. */
    private val TAKEN_OFF_BY = mapOf("LPAD" to setOf("TRIM", "LTRIM", "TRIM(LEADING)"), "RPAD" to setOf("TRIM", "RTRIM", "TRIM(TRAILING)"))

    /** The functions that give back a part of a padded value. */
    private val SHORTENING = SUBSTRINGS + TRIMS

    /** The entry of [function] with its lengths ([arguments]; null for one not a whole-number literal). */
    fun entry(function: String, arguments: List<Int?>): String = arguments.joinToString(",", "$function(", ")") { it?.toString() ?: "?" }

    /** The name of the function of an entry of a list of value functions, without its lengths. */
    fun name(entry: String): String = entry.substringBefore('(')

    /** What [functions] (outer first, [CONCATENATED] where a concatenation is) make of the value's length; null when nothing. */
    fun lengths(functions: List<String>): LengthLimits? {
        val cuts = functions.mapNotNull(::cut)
        val cutChars = cuts.filter { it.second == "CHAR" }.minOfOrNull { it.first }
        val cutBytes = cuts.filter { it.second == "BYTE" }.minOfOrNull { it.first }
        val landing = landing(functions)
        val trimmedBy = if (landing.padded == null) null else TRIMS.firstOrNull { landing(listOf(it) + functions).padded == null }
        return landing.copy(cutChars = cutChars, cutBytes = cutBytes, trimmedBy = trimmedBy).takeIf { it != NOTHING }
    }

    /** The trim that takes off the same blanks as [functions] do of a value padded before it goes through them; null when they take none. */
    fun trims(functions: List<String>): String? {
        val (left, right) = listOf("LPAD(1)", "RPAD(1)").map { isTrimmed(functions + it, functions.size) }
        return when {
            left && right -> "TRIM"
            left -> "LTRIM"
            right -> "RTRIM"
            else -> null
        }
    }

    /** [functions] with the trims told by their names alone where there is no padding they may take off. */
    fun withoutIdleTrims(functions: List<String>): List<String> =
        if (functions.any { name(it) in PADS }) functions else functions.map { if (name(it) in TRIMS) name(it) else it }

    /**
     * What lands, from the outside in: the smallest literal length or start counted from the end, and the largest start
     * past the first. A `REPLACE` or `REGEXP_REPLACE` drops what is inside it. A pad gives its length whatever is inside
     * it, unless a trim outside takes the padding off: then what is inside limits the value too.
     */
    private fun landing(functions: List<String>): LengthLimits {
        val kept = functions.takeWhile { name(it) !in LENGTHENING }
        val pad = kept.indices.firstOrNull { name(kept[it]) in PADS && !isTrimmed(kept, it) }
        val reached = if (pad == null) kept else kept.take(pad + 1)
        val length = reached.mapNotNull(::cut).reduceOrNull(::smaller)
        val skipped = reached.indices.mapNotNull { skipped(functions, it) }.reduceOrNull(::larger)
        // Its length decides, whatever the column's size: the pad nothing takes the padding off, or one whose length is not known.
        val deciding = reached.indices.firstOrNull { it == pad || name(reached[it]) in PADS && cut(reached[it]) == null }
        val padded = deciding?.let { at -> if (reached.take(at).any { name(it) in SHORTENING }) Padded.AT_MOST else Padded.EXACT }
        return LengthLimits(length?.first, length?.second, skipped?.first, skipped?.second, padded)
    }

    /** Whether a trim outside the pad at [index] of [functions] takes its padding off: blanks, with no other text put after them. */
    private fun isTrimmed(functions: List<String>, index: Int): Boolean =
        arguments(functions[index]).size == 1 &&
            functions.take(index).takeLastWhile { it != CONCATENATED }.any { it in TAKEN_OFF_BY.getValue(name(functions[index])) }

    /**
     * What the start of the `SUBSTR` at [index] of [functions] takes off the column's own front: null without a start past
     * the first, or when a function inside puts other text there.
     */
    private fun skipped(functions: List<String>, index: Int): Pair<Int, String>? {
        val name = name(functions[index])
        if (name !in SUBSTRINGS) return null
        val start = arguments(functions[index]).first()?.takeIf { it > 1 } ?: return null
        val inner = functions.drop(index + 1)
        return if (inner.any { it == CONCATENATED || name(it) in LENGTHENING || name(it) in PADS }) null else start - 1 to unit(name)
    }

    /** The most of its argument the function of [entry] keeps, in its unit: its literal length, or a start counted from the end; null when none. */
    private fun cut(entry: String): Pair<Int, String>? {
        val name = name(entry)
        val most = when (name) {
            in SUBSTRINGS -> {
                val arguments = arguments(entry)
                listOfNotNull(arguments.getOrNull(1)?.coerceAtLeast(0), arguments.getOrNull(0)?.takeIf { it < 0 }?.let { -it }).minOrNull()
            }
            in PADS -> arguments(entry).first()?.coerceAtLeast(0)
            else -> null
        }
        return most?.let { it to unit(name) }
    }

    private fun arguments(entry: String): List<Int?> = entry.substringAfter('(').dropLast(1).split(',').map { it.toIntOrNull() }

    private fun unit(name: String) = if (name == "SUBSTRB") "BYTE" else "CHAR"

    /** The smaller of two lengths: as many bytes as characters are fewer, so bytes win a tie. */
    private fun smaller(known: Pair<Int, String>, next: Pair<Int, String>): Pair<Int, String> = when {
        next.first < known.first -> next
        next.first == known.first && next.second == "BYTE" -> next
        else -> known
    }

    /** The larger of two starts taken off: characters win a tie, since they take off at least as many bytes. */
    private fun larger(known: Pair<Int, String>, next: Pair<Int, String>): Pair<Int, String> = when {
        next.first > known.first -> next
        next.first == known.first && next.second == "CHAR" -> next
        else -> known
    }

    private val NOTHING = LengthLimits(null, null, null, null)
}
