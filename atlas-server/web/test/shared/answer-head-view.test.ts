import {describe, expect, it} from "vitest";
import type {EntityCoverage, IndexCoverage} from "../../src/shared/api";
import en from "../../src/i18n/en";
import {sayIn} from "../../src/shared/i18n-format";
import {certaintyParts, reachLines} from "../../src/shared/answer-head-view";

const say = sayIn(en, "en");

const index: IndexCoverage = {
  parseProblems: [{ path: "hr/broken.sql", parseStatus: "RECOVERED" }], parseProblemTotal: 1,
  notes: [
    { kind: "FORMS_FILE_NOT_READ", notes: 1, files: 0, items: 3, hidesUses: true },
    { kind: "NEW_KIND", notes: 2, files: 2, items: 2, hidesUses: true },
    { kind: "LOCAL_ANCHOR", notes: 4, files: 4, items: 9, hidesUses: false }
  ],
  occurrencesByStatus: [], unresolvedByReason: []
};

const entity = (overrides: Partial<EntityCoverage>): EntityCoverage => ({
  name: "KEEP", unresolved: 0, unresolvedShown: [], mentions: 0, mentionsShown: [], mentionsRead: 40, mentionsComplete: true, ...overrides
});

describe("certaintyParts", () => {
  it("orders the statuses from proven to not found and leaves out those with no count", () => {
    const parts = certaintyParts([{ value: "UNRESOLVED", count: 2 }, { value: "RESOLVED", count: 9 }, { value: "DYNAMIC", count: 0 }, { value: "AMBIGUOUS", count: 1 }]);
    expect(parts.map(p => p.value)).toEqual(["RESOLVED", "AMBIGUOUS", "UNRESOLVED"]);
  });
});

describe("reachLines", () => {
  it("lists the files with parse errors and the kinds that may hide uses, a kind with no words by its code", () => {
    expect(reachLines(index, null, say).map(l => [l.text, l.href, l.gap])).toEqual([
      ["1 file with parse errors: what is in it may be missing", "#parse", true],
      ["Forms files no reader could read: 3", "#kind-FORMS_FILE_NOT_READ", true],
      ["NEW_KIND: 2", "#kind-NEW_KIND", true]
    ]);
  });

  it("says when the entity's own checks found nothing, which is worth knowing too", () => {
    const lines = reachLines(index, entity({}), say).slice(3);
    expect(lines.map(l => [l.text, l.gap])).toEqual([
      ["No name the index could not resolve ends in KEEP.", false],
      ["No other line names KEEP.", false]
    ]);
  });

  it("counts what may be uses of the entity, with the list to open, and says when only the first lines were read", () => {
    const lines = reachLines(index, entity({ unresolved: 2, mentions: 1, mentionsRead: 5000, mentionsComplete: false }), say).slice(3);
    expect(lines.map(l => [l.text, l.list])).toEqual([
      ["2 names the index could not resolve end in KEEP: they may be uses of it", "unresolved"],
      ["1 line names KEEP where the index tied no name: a comment, a string, SQL built at run time or code not parsed (in the first 5,000 lines that hold the text)", "mentions"]
    ]);
  });

  it("has no line of mentions for a name too short for the text index", () => {
    expect(reachLines(index, entity({ name: "ID", mentionsRead: 0 }), say)).toHaveLength(4);
  });
});
