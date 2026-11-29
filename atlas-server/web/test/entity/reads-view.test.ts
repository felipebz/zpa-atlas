import {describe, expect, it} from "vitest";
import type {OccurrenceGroup} from "../../src/shared/api";
import {readsMatrix} from "../../src/entity/reads-view";

const group = (statement: string | null, role: string, count: number): OccurrenceGroup => ({
  values: [statement, role].map(text => ({ text, entity: null, unit: null, path: null, valueKind: null })),
  count
});

describe("readsMatrix", () => {
  it("counts the uses by statement and role, reads and writes first, SQL roles left to the statement", () => {
    const matrix = readsMatrix([
      group(null, "READ", 40), group("UPDATE", "WRITE", 7), group("UPDATE", "SQL_UPDATE", 7), group("SELECT", "READ", 30),
      group("SELECT", "IMPLICIT", 2), group("UPDATE", "READ", 1)
    ]);
    expect(matrix.roles).toEqual(["READ", "WRITE", "IMPLICIT"]);
    expect(matrix.rows.map(r => r.statement)).toEqual(["SELECT", "UPDATE", null]);
    expect(matrix.rows[1].counts).toEqual({ WRITE: 7, READ: 1 });
  });
});
