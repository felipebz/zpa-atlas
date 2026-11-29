import {describe, expect, it} from "vitest";
import en from "../../src/i18n/en";
import pt from "../../src/i18n/pt";
import {replaceInstants, sayIn} from "../../src/shared/i18n-format";

describe("catalogs", () => {
  it("say the same keys in English and Portuguese", () => {
    expect(Object.keys(pt).sort()).toEqual(Object.keys(en).sort());
  });
});

describe("messages", () => {
  const say = sayIn({ at: "line {line} of {count} lines" }, "en");

  it("group a count's digits but not a line number's", () => {
    expect(say("at", { line: 5587, count: 12000 })).toBe("line 5587 of 12,000 lines");
  });

  it("write each instant of a text as a date", () => {
    expect(replaceInstants("oracle hr/ at 2026-11-29T00:27:22.536746949Z, again 2026-01-02T03:04Z", iso => `<${new Date(iso).toISOString()}>`))
      .toBe("oracle hr/ at <2026-11-29T00:27:22.536Z>, again <2026-01-02T03:04:00.000Z>");
  });
});
