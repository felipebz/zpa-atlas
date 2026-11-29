import {describe, expect, it} from "vitest";
import type {EntitySummary, FileObject, Location} from "../../src/shared/api";
import {chosenHalf, codeContext, codeHalves, markedLines} from "../../src/entity/code-view";

const at = (path: string, from: number, to: number, unitKind: string | null, code: Location["code"] = null): Location =>
  ({ path, span: { startLine: from, startCol: 1, endLine: to, endCol: 1 }, roles: [], status: "RESOLVED", written: "", unitKind, code });
const summary = (key: string): EntitySummary => ({ key, kind: "PROCEDURE", schema: "SHOP", name: key, display: key, external: false } as EntitySummary);

describe("codeHalves", () => {
  it("gives a routine's spec and body, its partner's included, spec first", () => {
    const halves = codeHalves({
      definitions: [at("pkg.pkb", 388, 452, "PACKAGE_BODY")],
      partners: [{ entity: summary("spec"), direction: "OUT", definitions: [at("pkg.pks", 41, 43, "PACKAGE")] }]
    });
    expect(halves).toEqual([
      { half: "spec", path: "pkg.pks", from: 41, to: 43, unit: null },
      { half: "body", path: "pkg.pkb", from: 388, to: 452, unit: null }
    ]);
  });

  it("numbers Forms code as its code page does, a Forms package's halves by their piece of code", () => {
    const body = { key: "forms:M/PKG", line: 13, unitKind: "PACKAGE_BODY" };
    const spec = { key: "forms:M/PKG", line: 1, unitKind: "PACKAGE" };
    const halves = codeHalves({
      definitions: [at("m.fmb", 1059, 1070, "FORMS_PROGRAM_UNIT", body), at("m.fmb", 1437, 1452, "FORMS_PROGRAM_UNIT", spec)],
      partners: []
    });
    expect(halves).toEqual([
      { half: "spec", path: "m.fmb", from: 1, to: 16, unit: spec },
      { half: "body", path: "m.fmb", from: 13, to: 24, unit: body }
    ]);
  });
});

describe("chosenHalf", () => {
  const halves = [{ half: "spec" as const, path: "a", from: 1, to: 2, unit: null }, { half: "body" as const, path: "b", from: 1, to: 9, unit: null }];
  it("opens a routine on its body and a package on its spec, unless the address asks", () => {
    expect(chosenHalf(halves, "PROCEDURE", null)?.half).toBe("body");
    expect(chosenHalf(halves, "PACKAGE", null)?.half).toBe("spec");
    expect(chosenHalf(halves, "PACKAGE", "body")?.half).toBe("body");
    expect(chosenHalf(halves, "PROCEDURE", "nonsense")?.half).toBe("body");
  });
});

describe("codeContext", () => {
  const object: FileObject = {
    unitKind: "PACKAGE_BODY", entity: summary("PKG"), line: 1,
    members: [{ entity: summary("A"), line: 10 }, { entity: summary("B"), line: 388 }, { entity: summary("C"), line: 500 }]
  };
  const other: FileObject = { unitKind: "PROCEDURE", entity: summary("P"), line: 900, members: [] };

  it("finds the object around a routine, where it ends and its members on either side", () => {
    expect(codeContext([object, other], 950, { from: 388, to: 452 }))
      .toEqual({ object, self: false, end: 899, start: 2, above: 1, below: 1 });
  });

  it("knows an object's own lines", () => {
    expect(codeContext([object, other], 950, { from: 900, to: 950 })).toMatchObject({ object: other, self: true, end: 950 });
  });
});

describe("markedLines", () => {
  it("reads a range of lines and nothing else", () => {
    expect(markedLines("#L388-L452")).toEqual({ from: 388, to: 452 });
    expect(markedLines("#L388")).toBeNull();
    expect(markedLines("#places")).toBeNull();
  });
});
