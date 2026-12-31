//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant

/** A run removes only the temporary files an old run of the same index left behind. */
class TempFilesTest {
    @TempDir
    lateinit var temp: Path

    private val now = Instant.parse("2026-01-01T12:00:00Z")
    private val old = FileTime.from(now.minusSeconds(2 * 60 * 60))

    private fun file(name: String, at: FileTime): Path = temp.resolve(name).also { Files.writeString(it, "x"); Files.setLastModifiedTime(it, at) }

    @Test
    fun `the old temporary files of this index go, the others stay`() {
        val oldFacts = file("shop.db123.facts.tmp", old)
        val oldTexts = file("shop.db456.texts.tmp", old)
        val oldTextIndex = file("shop.db789.text.tmp", old)
        val oldCopy = file("shop.db246.index.tmp", old)
        val freshFacts = file("shop.db789.facts.tmp", FileTime.from(now))
        val otherIndex = file("other.db123.facts.tmp", old)
        val kept = file("shop.db", old)

        assertThat(TempFiles.removeStale(temp.resolve("shop.db"), now)).isEqualTo(4)

        assertThat(oldFacts).doesNotExist()
        assertThat(oldTexts).doesNotExist()
        assertThat(oldTextIndex).doesNotExist()
        assertThat(oldCopy).doesNotExist()
        assertThat(freshFacts).exists()
        assertThat(otherIndex).exists()
        assertThat(kept).exists()
    }
}
