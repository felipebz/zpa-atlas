import {describe, expect, it} from "vitest";
import {chosenView, firstView, viewSearch} from "../../src/entity/entity-views";

describe("the view an entity's page shows", () => {
  it("opens a package on its contents and a routine on who uses it", () => {
    expect(firstView("PACKAGE", ["overview", "uses", "code", "impact"], 0)).toBe("overview");
    expect(firstView("PROCEDURE", ["overview", "uses", "code", "impact"], 3)).toBe("uses");
    expect(firstView("TABLE", ["uses", "impact"], 0)).toBe("uses");
  });

  it("opens on its code what nothing uses", () => {
    expect(firstView("PROCEDURE", ["uses", "code", "impact"], 0)).toBe("code");
  });

  it("follows the address, then a link to a section, and ignores a view the entity does not have", () => {
    const offered = ["overview" as const, "uses" as const, "flow" as const, "impact" as const];
    expect(chosenView("?key=k&view=impact", offered, "uses", "flow")).toBe("impact");
    expect(chosenView("?key=k&view=size", offered, "uses", "flow")).toBe("flow");
    expect(chosenView("?key=k&view=size", offered, "uses", null)).toBe("uses");
  });

  it("leaves the first view out of the address and keeps the other parameters", () => {
    expect(viewSearch("?key=k&roles=READ&view=impact", "uses", "uses")).toBe("?key=k&roles=READ");
    expect(viewSearch("?key=k", "reads", "uses")).toBe("?key=k&view=reads");
  });
});
