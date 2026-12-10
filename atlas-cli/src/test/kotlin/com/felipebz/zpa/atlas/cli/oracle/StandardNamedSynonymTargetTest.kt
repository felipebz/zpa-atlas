//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.cli.oracle

import com.felipebz.zpa.atlas.dictionary.DictionarySynonym
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The relations requested as synonym targets, when the sources write a name that is both a routine of `STANDARD` and a
 * public synonym: the run never reads that synonym, but choosing what to request follows every synonym.
 */
class StandardNamedSynonymTargetTest {
    @Test
    fun `a public synonym named like a STANDARD routine is followed when choosing the targets to request`() {
        val synonyms = listOf(
            DictionarySynonym("PUBLIC", "EXP", "YARD", "ZZ_N", "FUNCTION"),
            DictionarySynonym("PUBLIC", "LENGTH", "DEPOT", "STOCK", "TABLE"),
            DictionarySynonym("PUBLIC", "ZZ_ROWS", "DEPOT", "ITEM", "TABLE")
        )
        val targets = OracleMetadataLoader.synonymTargets(synonyms, synonyms, setOf("YARD"))
        assertThat(targets).containsExactly("DEPOT" to "STOCK", "DEPOT" to "ITEM")
    }
}
