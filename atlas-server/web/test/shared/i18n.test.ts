import {describe, expect, it} from "vitest";
import en from "../../src/i18n/en";
import pt from "../../src/i18n/pt";
import {elapsed, replaceInstants, sayIn} from "../../src/shared/i18n-format";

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

describe("elapsed", () => {
  const now = Date.UTC(2026, 10, 29, 12, 0);
  const minutes = (n: number) => now - n * 60_000;

  it("is the largest whole unit since then, negative as Intl.RelativeTimeFormat writes the past", () => {
    expect(elapsed(minutes(0.5), now)).toEqual({ value: -0, unit: "minute" });
    expect(elapsed(minutes(59), now)).toEqual({ value: -59, unit: "minute" });
    expect(elapsed(minutes(150), now)).toEqual({ value: -2, unit: "hour" });
    expect(elapsed(minutes(3 * 1440), now)).toEqual({ value: -3, unit: "day" });
    expect(elapsed(minutes(15 * 1440), now)).toEqual({ value: -2, unit: "week" });
    expect(elapsed(minutes(400 * 1440), now)).toEqual({ value: -1, unit: "year" });
  });

  it("takes an instant after now as now", () => {
    expect(elapsed(now + 60_000, now)).toEqual({ value: -0, unit: "minute" });
  });
});
