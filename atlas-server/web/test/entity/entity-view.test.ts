import {describe, expect, it, vi} from "vitest";
import type {EntityDetail, EntitySummary, Location, Partner} from "../../src/shared/api";
import {
    entityPath,
    entityTags,
    localOf,
    places,
    routineRows,
    usageLineKey,
    usesGapKey
} from "../../src/entity/entity-view";
import {lineHref} from "../../src/shared/html";

// Invented names: a package PACK_ORDERS with a routine SHIP_ORDER in its spec and body, and a private one.
const pack: EntitySummary = { key: "db:HR.PACK_ORDERS", kind: "PACKAGE", display: "HR.PACK_ORDERS", external: false, name: "PACK_ORDERS" };
const spec: EntitySummary = { key: "db:HR.PACK_ORDERS.SHIP_ORDER(P_ID IN NUMBER)", kind: "PROCEDURE", display: "HR.PACK_ORDERS.SHIP_ORDER(P_ID IN NUMBER)", external: false, name: "SHIP_ORDER" };
const body: EntitySummary = { ...spec, key: spec.key + "@BODY", display: spec.display + "@BODY" };

function at(path: string, line: number, unitKind: string | null, roles = ["DEFINITION"]): Location {
  return { path, span: { startLine: line, startCol: 2, endLine: line, endCol: 12 }, roles, status: "RESOLVED", written: "", unitKind, code: null };
}

function entity(over: Partial<EntityDetail> & Pick<EntityDetail, "key" | "kind">): EntityDetail {
  return {
    schema: "HR", name: "X", display: "HR.X", external: false, parent: null, ancestors: [], children: [], relations: [],
    definitions: [], overloads: [], partners: [], usage: { byRole: [], byStatus: [], asCandidate: 0 }, triggerEvents: [], reads: [],
    views: [], baseColumns: [], viewColumns: [], keys: [], referencedBy: [], referencedByIncomplete: null, declared: null, documentation: [], usesIncomplete: null, membersIncomplete: null,
    placesByClass: [], concatenatedPlaces: 0, receives: [], forms: null, ...over
  };
}

describe("entityPath", () => {
  it("reads the schema, the holders outermost first, and the name; an unknown or placeholder schema is null", () => {
    const parameter = entity({ key: spec.key + ".P_ID", kind: "PARAMETER", name: "P_ID", ancestors: [pack, spec] });
    expect(entityPath(parameter)).toEqual({ schema: "HR", ancestors: [pack, spec], name: "P_ID" });
    expect(entityPath(entity({ key: "db:~.EXT_PKG", kind: "PACKAGE", schema: "~", name: "EXT_PKG" })).schema).toBeNull();
    expect(entityPath(entity({ key: "db:HR.X", kind: "TABLE", schema: null })).schema).toBeNull();
  });
});

describe("places", () => {
  const toBody: Partner = { entity: body, direction: "IN", definitions: [at("pkg/pack_orders.pkb", 59, "PACKAGE_BODY")] };
  const toSpec: Partner = { entity: spec, direction: "OUT", definitions: [at("pkg/pack_orders.pks", 41, "PACKAGE", ["DECLARATION"])] };

  it("gives a routine's spec page its own spec line, then the body's line with the body as the partner", () => {
    const page = entity({ key: spec.key, kind: "PROCEDURE", definitions: [at("pkg/pack_orders.pks", 41, "PACKAGE", ["DECLARATION"])], partners: [toBody] });
    expect(places(page).map(p => [p.half, p.line, p.partner?.key ?? null])).toEqual([["spec", 41, null], ["body", 59, body.key]]);
  });

  it("gives a body's page the spec first, with the spec as the partner", () => {
    const page = entity({ key: body.key, kind: "PROCEDURE", definitions: [at("pkg/pack_orders.pkb", 59, "PACKAGE_BODY")], partners: [toSpec] });
    expect(places(page).map(p => [p.half, p.line, p.partner?.key ?? null])).toEqual([["spec", 41, spec.key], ["body", 59, null]]);
  });

  it("tells a package's and a type's halves by their unit, each naming its file, and leaves other places without a half", () => {
    const type = entity({ key: "db:HR.TY_BOX", kind: "TYPE", definitions: [at("ty/ty_box.tpb", 1, "TYPE_BODY"), at("ty/ty_box.typ", 1, "TYPE")] });
    expect(places(type).map(p => [p.half, p.path, p.file])).toEqual([["spec", "ty/ty_box.typ", true], ["body", "ty/ty_box.tpb", true]]);
    const pkg = entity({ key: pack.key, kind: "PACKAGE",
      definitions: [at("pkg/pack_orders.pks", 1, "PACKAGE", ["DECLARATION"]), at("pkg/pack_orders.pkb", 1, "PACKAGE_BODY")] });
    expect(places(pkg).map(p => [p.half, p.path, p.file])).toEqual([["spec", "pkg/pack_orders.pks", true], ["body", "pkg/pack_orders.pkb", true]]);
    const view = entity({ key: "db:HR.V_ORDERS", kind: "VIEW", definitions: [at("views/v_orders.sql", 3, "VIEW")] });
    expect(places(view).map(p => [p.half, p.line, p.file])).toEqual([[null, 3, true]]);
  });

  it("leaves the file out of a routine's places: it is its package's", () => {
    const page = entity({ key: spec.key, kind: "PROCEDURE", definitions: [at("pkg/pack_orders.pks", 41, "PACKAGE", ["DECLARATION"])], partners: [toBody] });
    expect(places(page).map(p => p.file)).toEqual([false, false]);
  });

  it("leaves the file out of a package body's own type: a member of the package, not a type with a body", () => {
    const page = entity({ key: "db:HR.PACK_ORDERS.T_LINE@BODY", kind: "TYPE", definitions: [at("pkg/pack_orders.pkb", 7, "PACKAGE_BODY")] });
    expect(places(page).map(p => [p.half, p.file])).toEqual([["body", false]]);
  });

  describe("in Forms code", () => {
    vi.stubGlobal("location", { search: "" });
    const pressed = "forms:DEMO0004/STEUERBLOCK/PB_EXIT/WHEN-BUTTON-PRESSED";
    const pk = "forms:DEMO0004/PK_ACCORDION";
    /** Each place's half, and where its line leads, as the header and the popover link it. */
    const shown = (page: EntityDetail) => places(page).map(p => [p.half, lineHref(p.path, p.line, p.code)]);

    it("leads a trigger's place to the code page at its line 1", () => {
      const code = { key: pressed, line: 1, unitKind: null };
      const page = entity({ key: pressed, kind: "FORMS_TRIGGER", definitions: [{ ...at("demo0004_fmb.xml", 412, null), code }] });
      expect(places(page).map(p => [p.line, p.code])).toEqual([[412, code]]);
      expect(shown(page)).toEqual([[null, "file.html?path=demo0004_fmb.xml&unit=forms%3ADEMO0004%2FSTEUERBLOCK%2FPB_EXIT%2FWHEN-BUTTON-PRESSED&line=1#L1"]]);
    });

    it("places a package's specification, then its body, each at its line 1 on the code page", () => {
      // The body comes first in the module file; the halves are the code's, whatever the location says.
      const page = entity({ key: pk, kind: "FORMS_PROGRAM_UNIT", definitions: [
        { ...at("demo0004_fmb.xml", 300, null), code: { key: pk, line: 1, unitKind: "PACKAGE_BODY" } },
        { ...at("demo0004_fmb.xml", 120, null), code: { key: pk, line: 1, unitKind: "PACKAGE" } }
      ] });
      expect(shown(page)).toEqual([
        ["spec", "file.html?path=demo0004_fmb.xml&unit=forms%3ADEMO0004%2FPK_ACCORDION&unitKind=PACKAGE&line=1#L1"],
        ["body", "file.html?path=demo0004_fmb.xml&unit=forms%3ADEMO0004%2FPK_ACCORDION&unitKind=PACKAGE_BODY&line=1#L1"]
      ]);
    });

    it("leaves a database object's places to its file", () => {
      const page = entity({ key: pack.key, kind: "PACKAGE", definitions: [at("pkg/pack_orders.pks", 1, "PACKAGE")] });
      expect(places(page)[0].code).toBeNull();
      expect(shown(page)).toEqual([["spec", "file.html?path=pkg%2Fpack_orders.pks&line=1#L1"]]);
    });
  });
});

describe("entityTags", () => {
  it("marks a package routine that exists only in the body as private, and a body with a spec as a body", () => {
    const privateOne = entity({ key: "db:HR.PACK_ORDERS.CHECK_STOCK()@BODY", kind: "FUNCTION", parent: pack });
    expect(entityTags(privateOne)).toEqual(["private"]);
    const withSpec = entity({ key: body.key, kind: "PROCEDURE", parent: pack, partners: [{ entity: spec, direction: "OUT", definitions: [] }] });
    expect(entityTags(withSpec)).toEqual(["body"]);
    expect(entityTags(entity({ key: spec.key, kind: "PROCEDURE", parent: pack }))).toEqual([]);
    expect(entityTags(entity({ key: "db:~.EXT_PKG", kind: "PACKAGE", external: true }))).toEqual(["external"]);
  });

  it("marks a package body's own variable, constant or type as private, a spec variable or type not at all", () => {
    expect(entityTags(entity({ key: "db:HR.PACK_ORDERS.G_OPEN_COUNT@BODY", kind: "PACKAGE_VARIABLE", parent: pack }))).toEqual(["private"]);
    expect(entityTags(entity({ key: "db:HR.PACK_ORDERS.C_MAX_LINES@BODY#2", kind: "PACKAGE_CONSTANT", parent: pack }))).toEqual(["private"]);
    expect(entityTags(entity({ key: "db:HR.PACK_ORDERS.T_LINE@BODY", kind: "TYPE", parent: pack }))).toEqual(["private"]);
    expect(entityTags(entity({ key: "db:HR.PACK_ORDERS.G_OPEN_COUNT", kind: "PACKAGE_VARIABLE", parent: pack }))).toEqual([]);
    expect(entityTags(entity({ key: "db:HR.PACK_ORDERS.T_LINE", kind: "TYPE", parent: pack }))).toEqual([]);
  });
});

describe("routineRows", () => {
  const rows = [
    { name: "SHIP_ORDER", key: "a", usages: 3 },
    { name: "SHIPMENT_COST", key: "b", usages: 9 },
    { name: "cancel_order", key: "c", usages: 3 },
    { name: "BILL", key: "d", usages: 0 }
  ];
  it("keeps the names that hold the text, ignoring case, by name with _ before the letters", () => {
    expect(routineRows(rows, "ORDER", "az").map(r => r.name)).toEqual(["cancel_order", "SHIP_ORDER"]);
    expect(routineRows(rows, "ship", "az").map(r => r.name)).toEqual(["SHIP_ORDER", "SHIPMENT_COST"]);
  });
  it("orders by uses, most first, then by name", () => {
    expect(routineRows(rows, "", "uses").map(r => r.name)).toEqual(["SHIPMENT_COST", "cancel_order", "SHIP_ORDER", "BILL"]);
  });
});

describe("usesGapKey", () => {
  it("says nothing for complete uses, names conditional compilation first, and falls back for a reason it does not name", () => {
    expect(usesGapKey(null)).toBeNull();
    expect(usesGapKey([])).toBeNull();
    expect(usesGapKey(["DECLARATION_OUTSIDE_FILE", "CONDITIONAL_COMPILATION"])).toBe("entity.usesIncomplete.CONDITIONAL_COMPILATION");
    expect(usesGapKey(["DECLARATION_OUTSIDE_FILE"])).toBe("entity.usesIncomplete.DECLARATION_OUTSIDE_FILE");
    expect(usesGapKey(["SOMETHING_NEW"])).toBe("entity.usesIncomplete");
  });
});

describe("usageLineKey", () => {
  it("says a Forms module is used by the forms and code that call it, any other entity by the code that uses it", () => {
    expect(usageLineKey("FORMS_MODULE")).toBe("usage.line.FORMS_MODULE");
    expect(usageLineKey("FORMS_GLOBAL")).toBe("usage.line");
    expect(usageLineKey("PACKAGE")).toBe("usage.line");
  });
});

describe("localOf", () => {
  const routine: EntitySummary = { key: body.key, kind: "PROCEDURE", display: body.display, external: false, name: "SHIP_ORDER" };
  it("names the routine of a local, and the nested subprogram or method its key holds", () => {
    expect(localOf(entity({ key: body.key + ".L_TOTAL", kind: "LOCAL_VARIABLE", parent: routine }))).toEqual({ name: "SHIP_ORDER", key: body.key });
    expect(localOf(entity({ key: body.key + ".HELPER.L_H#2", kind: "LOCAL_CONSTANT", parent: routine }))).toEqual({ name: "SHIP_ORDER.HELPER", key: body.key });
    const box: EntitySummary = { key: "db:HR.TY_BOX", kind: "TYPE", display: "HR.TY_BOX", external: false, name: "TY_BOX" };
    expect(localOf(entity({ key: "db:HR.TY_BOX.AREA.L_SIDE", kind: "LOCAL_VARIABLE", parent: box }))).toEqual({ name: "TY_BOX.AREA", key: box.key });
  });

  it("is null for anything but a local", () => {
    expect(localOf(entity({ key: body.key + ".P_ID", kind: "PARAMETER", parent: routine }))).toBeNull();
  });
});
