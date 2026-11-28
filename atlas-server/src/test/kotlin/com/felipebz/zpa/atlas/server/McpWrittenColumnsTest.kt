//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.query.AtlasIndex
import com.felipebz.zpa.atlas.server.McpAnswers.toolAnswer
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** `find_written_columns` on the fixture index. */
class McpWrittenColumnsTest {
    private val index: AtlasIndex get() = ServerFixture.index
    private val key = "db:HR.COMPANY.COMPANY_NAME"

    @Test
    fun `find_written_columns answers what AtlasIndex writtenColumns answers, with a size and hops`() = mcp { client ->
        assertThat(client.call("find_written_columns", args { put("key", key) }).json()).isEqualTo(toolAnswer(index.writtenColumns(key)))
        assertThat(client.call("find_written_columns", args { put("key", key); put("size", 300); put("hops", 3) }).json())
            .isEqualTo(toolAnswer(index.writtenColumns(key, 300, 3)))
    }

    @Test
    fun `find_written_columns refuses an unknown entity and more than three hops`() = mcp { client ->
        assertThat(client.call("find_written_columns", args { put("key", "db:NO.SUCH") }).error())
            .isEqualTo("Unknown entity: db:NO.SUCH. Entity keys come from search_entities or from earlier answers.")
        assertThat(client.call("find_written_columns", args { put("key", key); put("hops", 4) }).error()).isEqualTo("hops must be between 1 and 3")
    }
}
