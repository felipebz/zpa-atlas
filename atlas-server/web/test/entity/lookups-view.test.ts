import {describe, expect, it} from "vitest";
import en from "../../src/i18n/en";
import {sayIn} from "../../src/shared/i18n-format";
import {
    comparisonText,
    formsRoutineParts,
    lookupAt,
    lookupSearch,
    lookupState,
    orderedCounts,
    pickerColumns,
    tableNameAt,
    verdictHref
} from "../../src/entity/lookups-view";

const say = sayIn(en, "en");

describe("lookupState and lookupSearch", () => {
  it("read and write the columns, the coverage and the verdicts, leaving the defaults out", () => {
    expect(lookupState("?key=k")).toEqual({ columns: [], coverage: ["FULL"], verdicts: [] });
    const state = { columns: ["YARD_ID"], coverage: ["FULL", "PARTIAL"], verdicts: ["RAISES", "TAKES_ONE"] };
    const search = lookupSearch("?key=k&view=lookups", state);
    expect(search).toBe("?key=k&view=lookups&lcols=YARD_ID&lcov=FULL%2CPARTIAL&lv=RAISES%2CTAKES_ONE");
    expect(lookupState(search)).toEqual(state);
    expect(lookupSearch(search, { columns: [], coverage: ["FULL"], verdicts: [] })).toBe("?key=k&view=lookups");
  });

  it("ignores a coverage it does not know", () => {
    expect(lookupState("?lcov=SOME").coverage).toEqual(["FULL"]);
  });
});

describe("verdictHref and orderedCounts", () => {
  it("leads to the view listing the verdict, and orders the counts as the answer lists verdicts", () => {
    expect(verdictHref("entity?key=db%3AYARD.DEPOT", "RAISES")).toBe("entity?key=db%3AYARD.DEPOT&view=lookups&lv=RAISES");
    expect(orderedCounts([{ value: "NO_EFFECT", count: 1 }, { value: "TAKES_ONE", count: 0 }, { value: "RAISES", count: 3 }], ["RAISES", "TAKES_ONE", "NO_EFFECT"]))
      .toEqual([{ value: "RAISES", count: 3 }, { value: "NO_EFFECT", count: 1 }]);
    // A verdict the list is filtered to stays, with its count, so that the filter can be undone.
    expect(orderedCounts([{ value: "RAISES", count: 3 }], ["RAISES", "TAKES_ONE"], ["TAKES_ONE"])).toEqual([{ value: "RAISES", count: 3 }, { value: "TAKES_ONE", count: 0 }]);
  });
});

describe("pickerColumns", () => {
  it("lists the key's columns in key order, then the checked others; folds the rest by name", () => {
    const columns = ["NAME", "DEPOT_NO", "AREA", "YARD_ID", "CODE"];
    expect(pickerColumns(columns, ["YARD_ID", "DEPOT_NO"], ["YARD_ID", "DEPOT_NO"]))
      .toEqual({ shown: ["YARD_ID", "DEPOT_NO"], folded: ["AREA", "CODE", "NAME"] });
    expect(pickerColumns(columns, ["YARD_ID", "DEPOT_NO"], ["name", "AREA"]))
      .toEqual({ shown: ["YARD_ID", "DEPOT_NO", "AREA", "NAME"], folded: ["CODE"] });
    expect(pickerColumns(columns, [], ["CODE"])).toEqual({ shown: ["CODE"], folded: ["AREA", "DEPOT_NO", "NAME", "YARD_ID"] });
  });
});

describe("formsRoutineParts", () => {
  it("puts a Forms routine's module, block and item before its name, and leaves a database routine alone", () => {
    expect(formsRoutineParts({ key: "forms:DEPOT_DESK/DEPOT/YARD_ID/WHEN-VALIDATE-ITEM", display: "DEPOT_DESK/DEPOT/YARD_ID/WHEN-VALIDATE-ITEM" }))
      .toEqual({ context: "DEPOT_DESK/DEPOT/YARD_ID/", name: "WHEN-VALIDATE-ITEM" });
    expect(formsRoutineParts({ key: "forms:DEPOT_DESK/CHECK_BIN#2", display: "DEPOT_DESK/CHECK_BIN#2" })).toEqual({ context: "DEPOT_DESK/", name: "CHECK_BIN" });
    expect(formsRoutineParts({ key: "db:YARD.PK_DEPOT.RUN@BODY", display: "YARD.PK_DEPOT.RUN@BODY" })).toBeNull();
  });
});

describe("lookupAt", () => {
  it("leads to the table reference's line, inside Forms code to its unit, named only when it is not the routine", () => {
    const routine = (key: string) => ({ key, kind: "FORMS_TRIGGER", display: key, external: false, name: key.slice(key.lastIndexOf("/") + 1) });
    const file = { path: "src/pk_depot.pkb", line: 4, occurrenceLine: 6, code: null, occurrenceCode: null, routine: routine("db:YARD.PK_DEPOT.RUN@BODY") };
    expect(lookupAt(say, file)).toEqual({ line: 6, code: null, text: "pk_depot.pkb, l. 6" });
    const trigger = "forms:DEPOT_DESK/DEPOT/YARD_ID/WHEN-VALIDATE-ITEM";
    const inForms = { path: "forms/depot_desk_fmb.xml", line: 40, occurrenceLine: 42, code: { key: trigger, line: 4 }, occurrenceCode: { key: trigger, line: 6 } };
    expect(lookupAt(say, { ...inForms, routine: routine(trigger) })).toEqual({ line: 42, code: { key: trigger, line: 6 }, text: "l. 6" });
    const unit = "forms:DEPOT_DESK/CHECK_BIN#2";
    expect(lookupAt(say, { ...inForms, code: { key: unit, line: 4 }, occurrenceCode: { key: unit, line: 6 }, routine: null }).text).toBe("CHECK_BIN, l. 6");
  });
});

describe("comparisonText", () => {
  it("names the other side and its marks, and a column not compared by equality", () => {
    const base = { column: "YARD_ID", comparedWith: null, operator: null, entity: null, underOr: null, optional: null, functions: null };
    expect(comparisonText(say, base)).toEqual({ what: "not compared", marks: [] });
    const entity = { key: "db:YARD.PK.RUN.P_YARD", kind: "PARAMETER", display: "YARD.PK.RUN.P_YARD", external: false, name: "P_YARD" };
    expect(comparisonText(say, { ...base, comparedWith: "VARIABLE", operator: "EQUAL", entity, underOr: true, functions: "TRUNC" }))
      .toEqual({ what: "= P_YARD (variable)", marks: ["under OR", "on TRUNC"] });
    expect(comparisonText(say, { ...base, comparedWith: "LITERAL", operator: "IN_LIST", optional: true }))
      .toEqual({ what: "IN literal", marks: ["NVL: optional"] });
  });
});

describe("tableNameAt", () => {
  it("finds the table as a whole name, without case, a name with $ or # included", () => {
    expect(tableNameAt("  from yard y, yards s, xyard x", "YARD")).toEqual([7, 11]);
    expect(tableNameAt("  from yards s, yard_t t", "YARD")).toBeNull();
    expect(tableNameAt("  select 1 from yard$log l", "YARD$LOG")).toEqual([16, 24]);
    expect(tableNameAt("  select 1 from yard#, yard", "YARD")).toEqual([23, 27]);
  });

  it("matches a quoted name's characters literally", () => {
    const line = `  select id into v_id from "T(A+)+B" t where t.note = 'T${"A".repeat(40)}';`;
    expect(tableNameAt(line, "T(A+)+B")).toEqual([28, 35]);
    expect(tableNameAt(`  from "A(B" a`, "A(B")).toEqual([8, 11]);
    expect(tableNameAt(`  from "D\\E" d, "DE" e`, "D\\E")).toEqual([8, 11]);
    expect(tableNameAt("  from depot d", "DEP.T")).toBeNull();
  });
});
