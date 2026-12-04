import {describe, expect, it} from "vitest";
import {
    gapReasons,
    memberName,
    mostFirst,
    namesText,
    undecidedQuery,
    usedQuery
} from "../../src/entity/dependencies-view";

const entity = (key: string, name: string) => ({ key, kind: "COLUMN", display: key.replace(/^db:/, ""), external: false, name });

describe("what an entity uses", () => {
  it("opens a row's lines with what its entity contains, and a member's alone, both decided only", () => {
    expect(usedQuery("db:YARD.YARD_API", "db:YARD.BIN", true, "SQL_UPDATE")).toEqual({
      container: "db:YARD.YARD_API", entity: "db:YARD.BIN", inside: "true", statuses: "RESOLVED,UNVERIFIED,EXTERNAL,PARTIAL_SOURCE", roles: "SQL_UPDATE"
    });
    expect(usedQuery("db:YARD.YARD_API", "db:YARD.BIN.CODE", false)).toEqual({
      container: "db:YARD.YARD_API", entity: "db:YARD.BIN.CODE", statuses: "RESOLVED,UNVERIFIED,EXTERNAL,PARTIAL_SOURCE"
    });
    expect(undecidedQuery("forms:DESK", "UNRESOLVED", "NOT_IN_PROJECT")).toEqual({ container: "forms:DESK", statuses: "UNRESOLVED", reasons: "NOT_IN_PROJECT" });
  });

  it("names a member by its key under the row, without a routine's parameters", () => {
    const bin = entity("db:YARD.BIN", "BIN");
    expect(memberName(bin, entity("db:YARD.BIN.CODE", "CODE"))).toBe("CODE");
    expect(memberName(entity("db:YARD.STOCK_API", "STOCK_API"), entity("db:YARD.STOCK_API.ON_HAND(P_CODE IN VARCHAR2)", "ON_HAND"))).toBe("ON_HAND");
    expect(memberName(entity("forms:LIB", "LIB"), entity("forms:LIB/CHECK_CODE", "CHECK_CODE"))).toBe("CHECK_CODE");
    expect(memberName(bin, entity("db:YARD.DEPOT.CODE", "CODE"))).toBe("CODE");
  });

  it("orders counts the most first, and shortens a list of names", () => {
    expect(mostFirst([{ value: "READ", count: 1 }, { value: "CALL", count: 3 }, { value: "AUDIT", count: 1 }]).map(c => c.value)).toEqual(["CALL", "AUDIT", "READ"]);
    expect(namesText([{ written: "a" }, { written: "b" }], 9, 2)).toBe("a, b, …");
    expect(namesText([{ written: "a" }], 1)).toBe("a");
    expect(gapReasons([{ reasons: ["SUBSTITUTION"] }, { reasons: ["SUBSTITUTION", "PARSE_RECOVERY"] }])).toEqual(["SUBSTITUTION", "PARSE_RECOVERY"]);
    expect(gapReasons(null)).toEqual([]);
  });
});
