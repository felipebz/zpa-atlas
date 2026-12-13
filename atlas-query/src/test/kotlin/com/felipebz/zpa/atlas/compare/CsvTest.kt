//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.compare

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CsvTest {
    @Test
    fun `a report line makes a field a spreadsheet would read as a formula start with a quote`() {
        assertThat(Csv.reportLine(listOf("=cmd|'x'!A0", "+1", "-1", "@SUM(A1)", "YARD", "")))
            .isEqualTo("'=cmd|'x'!A0,'+1,'-1,'@SUM(A1),YARD,\n")
        assertThat(Csv.reportLine(listOf("=HYPERLINK(\"x\",1)"))).isEqualTo("\"'=HYPERLINK(\"\"x\"\",1)\"\n")
    }

    @Test
    fun `a data line keeps every field as it is, so that it reads back the same`() {
        val fields = listOf("SRC", "DEPOT", "-- a comment", "=x")
        assertThat(Csv.parse(Csv.line(fields))).containsExactly(fields)
    }
}
