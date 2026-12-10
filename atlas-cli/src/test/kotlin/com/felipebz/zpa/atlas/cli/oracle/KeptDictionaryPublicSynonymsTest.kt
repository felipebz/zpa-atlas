//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.cli.oracle

import com.felipebz.zpa.atlas.cli.CliExecutionException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** A dictionary kept by a run that did not ask for the public synonyms lacks what zpa reads through them: it is loaded again, never replayed. */
class KeptDictionaryPublicSynonymsTest {
    @TempDir
    lateinit var temp: Path

    private val settings = OracleSettings("jdbc:oracle:thin:@//db.example.com:1521/shop", "reader", "", listOf("SHOP"), emptyList())
    private val index get() = temp.resolve("shop.db")
    private val inputs get() = KeptDictionary.inputs(settings, "SHOP", null)

    private fun kept(values: Map<String, String>) = KeptDictionary.Kept(values, "state", sortedSetOf("SHOP"), 0L, ByteArray(0))

    @Test
    fun `a dictionary kept with the public synonyms is accepted without the database`() {
        KeptDictionary.write(KeptDictionary.pathFor(index), kept(inputs))
        assertThatCode { KeptDictionary.offline(settings, "SHOP", index) }.doesNotThrowAnyException()
    }

    @Test
    fun `a dictionary kept without the public synonyms is refused without the database`() {
        KeptDictionary.write(KeptDictionary.pathFor(index), kept(inputs - "public synonyms"))
        assertThatThrownBy { KeptDictionary.offline(settings, "SHOP", index) }
            .isInstanceOf(CliExecutionException::class.java)
            .hasMessageContaining("was loaded with another public synonyms")
            .hasMessageContaining("--incremental")
    }

    @Test
    fun `an incremental run does not replay a dictionary kept without the public synonyms`() {
        assertThat(KeptDictionary.differingInput(kept(inputs), inputs)).isNull()
        assertThat(KeptDictionary.differingInput(kept(inputs - "public synonyms"), inputs)).isEqualTo("public synonyms")
        assertThat(KeptDictionary.differingInput(kept(inputs + ("public synonyms" to "false")), inputs)).isEqualTo("public synonyms")
    }
}
