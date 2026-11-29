//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.forms

import java.util.*

/** The format mask of a numeric item, as far as how many digits it shows before the decimal separator. */
object FormatMasks {
    /**
     * The digits (`9` and `0`) [mask] shows before its decimal separator (`D` or `.`), or in all of it without one:
     * `9990` 4, `999G990D00` 6, `FM$9,999.99` 4. Null for a mask with anything but digits, a separator, group
     * separators (`G`, `,`), a currency (`$`, `L`, `C`, `U`), `B`, `S`, `MI`, `PR`, and `FM` at its start: a mask in
     * scientific notation, roman numerals, hexadecimal, with `V`, or text the index does not read.
     */
    fun digitsBeforeSeparator(mask: String): Int? {
        val text = mask.trim().uppercase(Locale.ROOT).removePrefix("FM")
        if (text.isEmpty()) return null
        var digits = 0
        var before = true
        var index = 0
        while (index < text.length) {
            val char = text[index]
            when {
                char == '9' || char == '0' -> if (before) digits++
                char == 'D' || char == '.' -> if (before) before = false else return null
                char in MARKS -> Unit
                text.startsWith("MI", index) || text.startsWith("PR", index) -> index++
                else -> return null
            }
            index++
        }
        return digits
    }

    private const val MARKS = "G,\$LCUBS"
}
