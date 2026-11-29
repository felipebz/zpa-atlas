import {describe, expect, it} from "vitest";
import type {Facet} from "../../src/shared/facets-view";
import {chipSelector, chipsHtml} from "../../src/shared/facets-view";

const roles: Facet = {
  name: "Role", attribute: "role", label: value => value.toLowerCase(),
  hint: value => value === "IMPLICIT" ? "Forms reads it with no code" : null
};
const format = (count: number) => String(count);

describe("facet chips", () => {
  it("are toggle buttons after the facet's name, the selected ones pressed, a hint only where there is one", () => {
    const html = chipsHtml([{ value: "READ", count: 3 }, { value: "IMPLICIT", count: 2 }], new Set(["READ"]), roles, format);
    expect(html).toContain('<span role="group" aria-label="Role">');
    expect(html).toContain('<button type="button" class="chip on" aria-pressed="true" data-role="READ">read (3)</button>');
    expect(html).toContain('aria-pressed="false" data-role="IMPLICIT" title="Forms reads it with no code">implicit (2)</button>');
  });

  it("keep a selected value another filter counts out, and show nothing for a single value not selected", () => {
    expect(chipsHtml([{ value: "READ", count: 3 }], new Set(["WRITE"]), roles, format)).toContain('data-role="WRITE">write (0)</button>');
    expect(chipsHtml([{ value: "READ", count: 3 }], new Set(), roles, format)).toBe("");
  });

  it("find a chip again by its value", () => {
    expect(chipSelector("#usage", { dataset: { role: 'A"B' } })).toBe('#usage button[data-role="A\\"B"]');
    expect(chipSelector("#answer", { dataset: {} })).toBeNull();
  });
});
