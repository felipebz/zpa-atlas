//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.cli.oracle

import com.felipebz.zpa.atlas.cli.CliExecutionException
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** Loading the kept dictionary without the database: the runs it refuses, and why. */
class KeptDictionaryTest {
    @TempDir
    lateinit var temp: Path

    private val settings = OracleSettings("jdbc:oracle:thin:@//db.example.com:1521/shop", "reader", "", listOf("SHOP"), emptyList())

    @Test
    fun `without a kept dictionary, or with one that is not whole, the offline run fails and says how to keep one`() {
        val index = temp.resolve("shop.db")
        assertThatThrownBy { KeptDictionary.offline(settings, "SHOP", index) }
            .isInstanceOf(CliExecutionException::class.java)
            .hasMessageContaining("there is no kept dictionary ${KeptDictionary.pathFor(index)}")
            .hasMessageContaining("--incremental")
        Files.writeString(KeptDictionary.pathFor(index), "zpa-atlas dictionary, cut short")
        assertThatThrownBy { KeptDictionary.offline(settings, "SHOP", index) }
            .isInstanceOf(CliExecutionException::class.java)
            .hasMessageContaining("cannot be used (it ends early)")
    }
}
