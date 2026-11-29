import {describe, expect, it} from "vitest";
import type {UsesFilters} from "../../src/uses/uses-state";
import {usesFiltersOf, usesSearch} from "../../src/uses/uses-state";

const pkg: UsesFilters = { roles: [], statuses: [], scopes: ["implementations", "children"], side: "OUTSIDE" };
const offered = ["implementations", "children"] as const;

describe("the uses' filters in the address", () => {
  it("leave out what the page shows first", () => {
    expect(usesSearch("?key=db%3AHR.PAY_PKG", pkg, pkg)).toBe("?key=db%3AHR.PAY_PKG");
  });

  it("read back what they wrote", () => {
    const chosen: UsesFilters = { roles: ["CALL"], statuses: ["AMBIGUOUS", "RESOLVED"], scopes: ["implementations"], side: "INSIDE" };
    const search = usesSearch("?key=db%3AHR.PAY_PKG", chosen, pkg);
    expect(search).toBe("?key=db%3AHR.PAY_PKG&roles=CALL&status=AMBIGUOUS%2CRESOLVED&scope=implementations&side=INSIDE");
    expect(usesFiltersOf(search, pkg, [...offered])).toEqual(chosen);
  });

  it("write the entity alone, every scope part off, as a value of its own", () => {
    const alone = { ...pkg, scopes: [] };
    const search = usesSearch("", alone, pkg);
    expect(search).toBe("?scope=self");
    expect(usesFiltersOf(search, pkg, [...offered]).scopes).toEqual([]);
  });

  it("ignore a scope part or a side the entity does not have", () => {
    const column: UsesFilters = { roles: [], statuses: [], scopes: [], side: null };
    expect(usesFiltersOf("?scope=views,children&side=INSIDE", column, ["views"])).toEqual({ ...column, scopes: ["views"] });
  });
});
