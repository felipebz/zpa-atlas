//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import kotlinx.serialization.json.*
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The smaller rows of the tool answers, and get_source by name. */
class McpCompactTest {
    private fun json(text: String) = Json.parseToJsonElement(text)

    @Test
    fun `a row leaves out what its container, its key and its datatype already say`() {
        val answer = json("""{"result": {"sizeGiven": false, "column": {"datatype": "NUMBER(6)", "length": 6, "unit": "DIGITS", "scale": 0},
            "rows": [{
              "container": {"key": "db:YARD.PK_BIN.MOVE(P_BIN IN NUMBER)", "kind": "PROCEDURE", "display": "YARD.PK_BIN.MOVE(P_BIN)", "external": false, "name": "MOVE"},
              "target": {"key": "db:YARD.PK_BIN.MOVE(P_BIN IN NUMBER).V_LOT", "kind": "LOCAL_VARIABLE", "display": "YARD.PK_BIN.MOVE(P_BIN).V_LOT", "external": false, "name": "V_LOT"},
              "read": {"key": "db:YARD.BIN.LOT_NO", "kind": "COLUMN", "display": "YARD.BIN.LOT_NO", "external": false, "name": "LOT_NO"},
              "code": {"key": "db:YARD.PK_BIN.MOVE(P_BIN IN NUMBER)", "line": 4},
              "viaView": false, "functions": [], "concatenated": true,
              "type": {"datatype": "VARCHAR2(10)", "length": 10, "unit": "BYTE"}
            }],
            "byRole": [{"value": "READ", "count": 3}, {"value": "SQL_UPDATE", "count": 1}]}}""")
        assertThat(McpAnswers.compact(answer)).isEqualTo(json("""{"result": {"sizeGiven": false, "column": "NUMBER(6)",
            "rows": [{
              "container": {"key": "db:YARD.PK_BIN.MOVE(P_BIN IN NUMBER)", "kind": "PROCEDURE", "display": "YARD.PK_BIN.MOVE(P_BIN)"},
              "target": {"kind": "LOCAL_VARIABLE", "name": "V_LOT"},
              "read": {"key": "db:YARD.BIN.LOT_NO", "kind": "COLUMN"},
              "code": {"line": 4},
              "concatenated": true,
              "type": {"datatype": "VARCHAR2(10)", "length": 10, "unit": "BYTE"}
            }],
            "byRole": {"READ": 3, "SQL_UPDATE": 1}}}"""))
    }

    @Test
    fun `a foreign key's row leaves out its table, its columns' entities and their names repeated, and gives its table's keys once`() = mcp { client ->
        val result = client.call("find_referencing_keys", args { put("key", "db:HR.KY_ORDERS") }).json().jsonObject.getValue("result").jsonObject
        val rows = result.getValue("rows").jsonArray.map { it.jsonObject }.associateBy { it.getValue("name").jsonPrimitive.content }
        // An indexed table: no table, no column entity, references only where the name differs; its keys in tables.
        val lines = rows.getValue("FK_KY_LINES_CODE")
        assertThat(lines).doesNotContainKey("table").containsKey("relation")
        assertThat(lines.getValue("columns")).isEqualTo(Json.parseToJsonElement("""[{"name": "ORDER_CODE", "references": "CODE", "type": "VARCHAR2(30 CHAR)"}]"""))
        assertThat(rows.getValue("FK_KY_LINES_ORDER").getValue("columns").jsonArray.map { it.jsonObject.keys }).allSatisfy { assertThat(it).containsExactly("name", "type") }
        // A table the index does not have: its table, and each column notIndexed.
        val payments = rows.getValue("FK_PAYMENTS_ORDER")
        assertThat(payments.getValue("table").jsonPrimitive.content).isEqualTo("FIN.PAYMENTS")
        assertThat(payments.getValue("columns").jsonArray).allSatisfy { assertThat(it.jsonObject.getValue("notIndexed").jsonPrimitive.content).isEqualTo("true") }
        rows.values.flatMap { it["childKeys"]?.jsonArray.orEmpty() }.forEach { assertThat(it.jsonObject).doesNotContainKeys("kind", "columns").containsKeys("name", "holds") }
        val keyed = result.getValue("tables").jsonArray.map { it.jsonObject }.filter { it.containsKey("keys") }
        assertThat(keyed).allSatisfy { table -> assertThat(table.getValue("keys").jsonArray).allSatisfy { assertThat(it.jsonObject).containsKeys("name", "kind", "columns") } }
    }

    @Test
    fun `get_source takes a name that gives one routine, and refuses one that gives several with their keys`() = mcp { client ->
        val byName = client.call("get_source", args { put("name", "pack_types.name_of") }).json()
        val byKey = client.call("get_source", args { put("key", "db:HR.PACK_TYPES.NAME_OF(P_ID IN COMPANY.ID%TYPE)") }).json()
        assertThat(byName).isEqualTo(byKey)
        assertThat(client.call("get_source", args { put("name", "imp_ovl.run") }).error()).isEqualTo(
            "imp_ovl.run names 2 routines; pass the key of one: db:HR.IMP_OVL.RUN(P IN NUMBER), db:HR.IMP_OVL.RUN(P IN VARCHAR2)"
        )
        assertThat(client.call("get_source", args { put("name", "no_such_routine") }).error())
            .isEqualTo("No routine, package, trigger or type is named no_such_routine; search_entities finds an entity by name.")
    }
}
