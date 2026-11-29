import {describe, expect, it} from "vitest";
import {commandMatches, enterAction, firstOrObjects, paletteMode} from "../../src/shared/goto-choice";

const recent = { text: "", hrefs: ["entity?key=db%3AHR.PACK_ORDERS.SHIP", "entity?key=db%3AHR.PACK_ORDERS.BILL"], active: 0 };

describe("enterAction", () => {
  it("never opens an entry listed for another text: a paste or a key typed before the list came in waits for its own", () => {
    expect(enterAction("pack_bills.tot", recent)).toEqual({ wait: "pack_bills.tot" });
    const earlier = { text: "pack_orders", hrefs: ["entity?key=db%3AHR.PACK_ORDERS", "./?q=pack_orders"], active: 0 };
    expect(enterAction("pack_orders.sh", earlier)).toEqual({ wait: "pack_orders.sh" });
  });

  it("opens the chosen entry of the list made for the field's text, the objects opened last for an empty field", () => {
    expect(enterAction("", { ...recent, active: 1 })).toEqual({ open: recent.hrefs[1] });
    const listed = { text: "pack_orders.sh", hrefs: ["entity?key=db%3AHR.PACK_ORDERS.SHIP", "./?q=pack_orders.sh"], active: 1 };
    expect(enterAction("pack_orders.sh", listed)).toEqual({ open: "./?q=pack_orders.sh" });
  });

  it("does nothing with an empty field and no list, and waits when no list was shown yet", () => {
    expect(enterAction("", { text: "", hrefs: [], active: 0 })).toBeNull();
    expect(enterAction("pack", { text: null, hrefs: [], active: 0 })).toEqual({ wait: "pack" });
  });
});

describe("firstOrObjects", () => {
  it("opens the first suggestion, or the Objects page when there is none", () => {
    expect(firstOrObjects(["entity?key=a", "entity?key=b"], "./?q=x")).toBe("entity?key=a");
    expect(firstOrObjects([], "./?q=x")).toBe("./?q=x");
  });
});

describe("paletteMode", () => {
  it("reads the prefix of each mode and the text after it", () => {
    expect(paletteMode("pack_orders.ship")).toEqual({ mode: "objects", rest: "pack_orders.ship" });
    expect(paletteMode("/ raise_application_error")).toEqual({ mode: "code", rest: "raise_application_error" });
    expect(paletteMode("File: hr/pack")).toEqual({ mode: "files", rest: "hr/pack" });
    expect(paletteMode("arquivo:pack_orders")).toEqual({ mode: "files", rest: "pack_orders" });
    expect(paletteMode(">copy key")).toEqual({ mode: "commands", rest: "copy key" });
  });

  it("matches a command by every word typed, in any order", () => {
    expect(commandMatches("Copy key", "key cop")).toBe(true);
    expect(commandMatches("Copy key", "impact")).toBe(false);
    expect(commandMatches("Copy key", "")).toBe(true);
  });
});
