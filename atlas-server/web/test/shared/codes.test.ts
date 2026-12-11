import {describe, expect, it} from "vitest";
import type {Codes} from "../../src/shared/api";
import {codesOf, offeredCodes, pickerCodes, searchKinds, usageRoles} from "../../src/shared/codes";

const code = (name: string, reserved = false) => ({ code: name, reserved });

/** A small answer of `/api/codes`, in the shape and order the server gives. */
const CODES: Codes = {
  roles: ["DEFINITION", "DECLARATION", "READ", "WRITE", "CALL"].map(c => code(c)),
  statuses: [code("RESOLVED"), code("AMBIGUOUS")],
  entityKinds: [code("SCHEMA", true), code("TABLE"), code("COLUMN"), code("SYNONYM"), code("SEQUENCE"), code("LABEL", true), code("UNKNOWN_RELATION")],
  unitKinds: [code("PACKAGE"), code("FORMS_TRIGGER", true)],
  origins: [code("STATIC"), code("HEURISTIC", true)],
  statementKinds: [code("SELECT")],
  valueKinds: [code("STRING"), code("NULL")],
  groupDimensions: [code("ENTITY"), code("ROLE")],
  reasons: [code("NOT_IN_PROJECT")],
  parseStatuses: [code("OK"), code("RECOVERED")],
  lookupVerdicts: [code("RAISES")],
  relationKinds: [], formsDataTypes: [], formsItemKinds: [], formsOperations: [], formsOperationStates: []
};

describe("codesOf", () => {
  it("keeps every code in its order, reserved ones included", () => {
    expect(codesOf(CODES.entityKinds)).toEqual(["SCHEMA", "TABLE", "COLUMN", "SYNONYM", "SEQUENCE", "LABEL", "UNKNOWN_RELATION"]);
    expect(codesOf(CODES.origins)).toEqual(["STATIC", "HEURISTIC"]);
    expect(codesOf([])).toEqual([]);
  });
});

describe("searchKinds", () => {
  it("offers the entity kinds the index produces, synonyms included, in their order", () => {
    expect(searchKinds(CODES)).toEqual(["TABLE", "COLUMN", "SYNONYM", "SEQUENCE", "UNKNOWN_RELATION"]);
  });
});

describe("offeredCodes", () => {
  it("leaves out the reserved codes and keeps the order", () => {
    expect(offeredCodes(CODES.entityKinds)).toEqual(["TABLE", "COLUMN", "SYNONYM", "SEQUENCE", "UNKNOWN_RELATION"]);
    expect(offeredCodes(CODES.unitKinds)).toEqual(["PACKAGE"]);
    expect(offeredCodes(CODES.origins)).toEqual(["STATIC"]);
    expect(offeredCodes(CODES.roles)).toEqual(codesOf(CODES.roles));
  });
});

describe("pickerCodes", () => {
  it("adds every chosen code the picker does not offer after the offered ones, once", () => {
    expect(pickerCodes(["TABLE", "COLUMN"], [])).toEqual(["TABLE", "COLUMN"]);
    expect(pickerCodes(["TABLE", "COLUMN"], ["COLUMN"])).toEqual(["TABLE", "COLUMN"]);
    expect(pickerCodes(["TABLE", "COLUMN"], ["FORMS_TRIGGER", "COLUMN", "FOO"])).toEqual(["TABLE", "COLUMN", "FORMS_TRIGGER", "FOO"]);
    expect(pickerCodes([], ["FOO"])).toEqual(["FOO"]);
  });
});

describe("usageRoles", () => {
  it("is every role but the definition and the declaration", () => {
    expect(usageRoles(CODES)).toEqual(["READ", "WRITE", "CALL"]);
  });
});
