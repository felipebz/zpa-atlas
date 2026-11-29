import {describe, expect, it} from "vitest";
import {listParam, withParams} from "../../src/shared/url-state";

describe("withParams", () => {
  it("sets, replaces and removes parameters, keeping the others in place", () => {
    expect(withParams("?key=db%3AHR.JOB&roles=READ&lang=pt", { roles: "WRITE", status: "AMBIGUOUS" }))
      .toBe("?key=db%3AHR.JOB&roles=WRITE&lang=pt&status=AMBIGUOUS");
    expect(withParams("?key=k&roles=READ", { roles: "" })).toBe("?key=k");
  });

  it("gives an empty search when no parameter is left", () => {
    expect(withParams("?roles=READ", { roles: null })).toBe("");
  });
});

describe("listParam", () => {
  it("splits a list parameter, nothing for an absent or empty one", () => {
    expect(listParam("?roles=READ,WRITE", "roles")).toEqual(["READ", "WRITE"]);
    expect(listParam("?roles=", "roles")).toEqual([]);
    expect(listParam("?key=k", "roles")).toEqual([]);
  });
});
