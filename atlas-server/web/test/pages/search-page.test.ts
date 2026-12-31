// @vitest-environment happy-dom
import {beforeEach, describe, expect, it, vi} from "vitest";
import html from "../../index.html?raw";
import type {SearchHit} from "../../src/shared/api";
import {coverage, hit, run} from "./answers";
import type {Server} from "./page";
import {address, click, failed, find, goTo, later, open, press, result, server, texts, type, until} from "./page";

const openHome = (address: string, from: Server) => open(html, address, from, () => import("../../src/pages/search"));
const found = (...rows: SearchHit[]) => result({ total: rows.length, offset: 0, nextOffset: null, rows });
const home = () => server().on("api/top-packages", () => result([])).on("api/coverage", () => result(coverage));
const names = () => texts("#results .hit-name");

describe("the Objects page", () => {
  it("keeps the last search when an earlier one is answered after it, and follows the address back", async () => {
    const slow = later();
    const from = home().on("api/entities", params => params.get("q") === "slow" ? slow.answer : found(hit(`db:SHOP.${params.get("q")!.toUpperCase()}`, "TABLE")));
    await openHome("", from);
    const search = (text: string) => {
      type("#q", text);
      find<HTMLFormElement>("#search").dispatchEvent(new Event("submit", { cancelable: true }));
    };
    search("slow");
    search("orders");
    await until(() => expect(names()).toEqual(["ORDERS"]));
    slow.give(found(hit("db:SHOP.SLOW", "TABLE")));
    await new Promise(done => setTimeout(done, 20));
    expect(names()).toEqual(["ORDERS"]);
    expect(find<HTMLButtonElement>("#search > button").disabled).toBe(false);

    goTo("?q=stock&kind=TABLE&external=false");
    await until(() => expect(names()).toEqual(["STOCK"]));
    expect(find<HTMLInputElement>("#external").checked).toBe(false);
    const asked = from.asked("api/entities").at(-1)!;
    expect([asked.get("kind"), asked.get("external")]).toEqual(["TABLE", "false"]);
  });

  it("leads to the search in the code when no name starts with the text", async () => {
    await openHome("?q=order%20day&lang=en", home().on("api/entities", () => found()));
    expect(find<HTMLAnchorElement>("#results a").getAttribute("href")).toBe("text?text=order%20day&lang=en");
  });

  it("shows the home panels that loaded beside the one that did not", async () => {
    await openHome("", home().on("api/top-packages", () => failed("index busy")));
    expect(texts(".home-panel")).toEqual([expect.stringContaining("✔"), expect.stringContaining("index busy")]);
  });

  it("says on every page that the index was made without the dictionary, and which files did not parse", async () => {
    await openHome("", home().on("api/run", () => ({ ...run, run: { ...run.run, metadataOrigin: null }, result: { ...run.result, parseProblemTotal: 3 } })));
    await until(() => find(".no-dictionary"));
    expect(find("header.top .parse-note").textContent).toContain("3");
  });
});

describe("Go to", () => {
  let opened: string[];
  const openPalette = async (from: Server) => {
    await openHome("", from);
    opened = [];
    vi.spyOn(location, "assign").mockImplementation(href => { opened.push(String(href)); });
    press(document.body, "k", { ctrlKey: true });
    return find<HTMLInputElement>(".goto-dialog input");
  };
  beforeEach(() => { vi.restoreAllMocks(); });

  it("Enter pressed before the suggestions come opens the first once they do", async () => {
    const slow = later();
    const input = await openPalette(home().on("api/entities", () => slow.answer));
    type(".goto-dialog input", "ord");
    press(input, "Enter");
    expect(opened).toEqual([]);
    slow.give(found(hit("db:SHOP.ORDERS", "TABLE"), hit("db:SHOP.ORDERS_API", "PACKAGE")));
    await until(() => expect(opened).toEqual(["entity?key=db%3ASHOP.ORDERS"]));
  });

  it("closed before the suggestions come, it goes nowhere", async () => {
    const slow = later();
    const input = await openPalette(home().on("api/entities", () => slow.answer));
    type(".goto-dialog input", "ord");
    press(input, "Enter");
    find<HTMLDialogElement>(".goto-dialog").close();
    slow.give(found(hit("db:SHOP.ORDERS", "TABLE")));
    await new Promise(done => setTimeout(done, 20));
    expect(opened).toEqual([]);
  });

  it("opens the suggestion the arrows reach, the files of a path and the text in the code", async () => {
    const from = home().on("api/entities", () => found(hit("db:SHOP.ORDERS", "TABLE"), hit("db:SHOP.ORDERS_API", "PACKAGE")))
      .on("api/files", () => result([{ path: "shop/orders.sql", parseStatus: "OK" }]));
    const input = await openPalette(from);
    type(".goto-dialog input", "ord");
    await until(() => expect(texts("#goto-list .goto-name")).toHaveLength(2));
    press(input, "ArrowDown");
    press(input, "Enter");
    expect(opened).toEqual(["entity?key=db%3ASHOP.ORDERS_API"]);

    press(document.body, "k", { ctrlKey: true });
    type(".goto-dialog input", "file:orders");
    await until(() => expect(texts("#goto-list .goto-name")).toEqual(["orders.sql"]));
    press(input, "Enter");
    press(document.body, "k", { ctrlKey: true });
    type(".goto-dialog input", "/close day");
    press(input, "Enter");
    expect(opened.slice(1)).toEqual(["file?path=shop%2Forders.sql", "text?text=close%20day"]);
  });

  it("a slash typed in a field is a character, elsewhere it opens the dialog", async () => {
    await openHome("", home());
    press(find("#q"), "/");
    expect(document.querySelector(".goto-dialog[open]")).toBeNull();
    press(document.body, "/");
    expect(document.querySelector(".goto-dialog[open]")).not.toBeNull();
  });

  it("a command that cannot be found by its words is not run by Enter", async () => {
    const input = await openPalette(home());
    type(".goto-dialog input", ">zzz");
    press(input, "Enter");
    expect(opened).toEqual([]);
    type(".goto-dialog input", ">");
    click("#goto-list li:last-child");
    expect(opened).toEqual(["coverage"]);
  });
});
