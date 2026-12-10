//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.cli.oracle

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class OracleSettingsPublicSynonymsTest {
    private val settings = OracleSettings("jdbc:oracle:thin:@//db.example.com:1521/shop", "reader", "", listOf("SHOP"), listOf("YARD" to "BOX_T"))

    @Test
    fun `the request asks for every public synonym, with or without synonym targets`() {
        val plain = settings.request()
        assertThat(plain.publicSynonyms).isTrue()
        assertThat(plain.publicSynonymTargets).isEmpty()

        val withTargets = settings.request(listOf("SYS" to "ALL_OBJECTS", "YARD" to "BOX_T"))
        assertThat(withTargets.publicSynonyms).isTrue()
        assertThat(withTargets.publicSynonymTargets).isEmpty()
        assertThat(withTargets.relations.map { it.schema to it.name }).containsExactly("YARD" to "BOX_T", "SYS" to "ALL_OBJECTS")
    }
}
