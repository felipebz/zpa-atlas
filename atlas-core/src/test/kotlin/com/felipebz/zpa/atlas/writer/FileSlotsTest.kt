//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class FileSlotsTest {
    private val slots = FileSlots(block = 10, gap = 4)

    private fun number(files: List<Triple<String, Int, Long?>>, runRows: Int = 0, cost: (Int) -> Long = { 1 }): List<Long> = slots.number(
        files.map { it.first }, IntArray(files.size) { files[it].second }, files.filter { it.third != null }.associate { it.first to it.third!! }, runRows, cost
    ).toList()

    @Test
    fun `without known files the gaps are even, and a file larger than a block takes the slots after its own`() {
        assertThat(number(listOf(Triple("a", 0, null), Triple("b", 25, null), Triple("c", 10, null), Triple("d", 11, null)))).containsExactly(4, 8, 14, 18)
        // The rows of no file take slot 0, and the ones after it when they are more than a block.
        assertThat(number(listOf(Triple("a", 1, null)), runRows = 31)).containsExactly(7)
        assertThat(number(emptyList())).isEmpty()
    }

    @Test
    fun `a file that grew over the next one finds room before it, and no other file moves`() {
        assertThat(number(listOf(Triple("a", 1, 4L), Triple("b", 41, 12L), Triple("c", 1, 16L), Triple("d", 1, 20L))) { if (it == 1) 0 else 5 })
            .containsExactly(4, 8, 16, 20)
        // The one that did not change keeps its slot, whichever comes first.
        assertThat(number(listOf(Triple("a", 1, 4L), Triple("b", 41, 12L), Triple("c", 1, 16L), Triple("d", 1, 20L))) { if (it == 2) 0 else 5 })
            .containsExactly(4, 12, 18, 20)
    }

    @Test
    fun `known slots out of the files' order are given again`() {
        assertThat(number(listOf(Triple("a", 1, 9L), Triple("b", 1, 3L), Triple("c", 1, 12L)))).isSorted().doesNotHaveDuplicates().endsWith(12L)
    }

    @Test
    fun `ids stay below what a page's script reads exactly`() {
        val last = (1L shl 53) / 10
        assertThat(number(listOf(Triple("a", 1, 4L), Triple("b", 1, last)))).containsExactly(4, 8)
    }
}
