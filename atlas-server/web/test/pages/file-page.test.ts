// @vitest-environment happy-dom
import {describe, expect, it} from "vitest";
import html from "../../file.html?raw";
import type {FileView, FormsFile, FormsNode} from "../../src/shared/api";
import {detail, entity} from "./answers";
import type {Server} from "./page";
import {address, click, failed, find, goTo, later, open, press, result, server, texts, until} from "./page";

const openFile = (address: string, from: Server) => open(html, address, from, () => import("../../src/code/file"));

const file = (fields: Partial<FileView> = {}): FileView => ({
  path: "shop/close_day.prc", stale: false, parseStatus: "OK", kind: "DB_SOURCE", colors: null,
  lines: ["create or replace procedure close_day is", "begin", "  orders_api.save;", "  stock_api.count;", "end;"],
  entities: [entity("db:SHOP.CLOSE_DAY()", "PROCEDURE"), entity("db:SHOP.ORDERS_API.SAVE()", "PROCEDURE"), entity("db:SHOP.STOCK_API.COUNT()", "PROCEDURE")],
  occurrences: [
    { at: [1, 28, 1, 37], roles: ["DEFINITION"], status: "RESOLVED", reason: null, entity: 0, candidates: [] },
    { at: [3, 2, 3, 17], roles: ["CALL"], status: "RESOLVED", reason: null, entity: 1, candidates: [] },
    { at: [4, 2, 4, 17], roles: ["CALL"], status: "RESOLVED", reason: null, entity: 2, candidates: [] }
  ],
  objects: [{ unitKind: "PROCEDURE", entity: entity("db:SHOP.CLOSE_DAY()", "PROCEDURE"), line: 1, members: [] }], ...fields
});
const FILE = "file?path=shop%2Fclose_day.prc";
const code = () => server().on("api/file", () => result(file())).on("api/entity", params => result(detail(params.get("key")!, "PROCEDURE")));

describe("the code of a file", () => {
  it("marks the line of its address, and says when the file changed since it was indexed", async () => {
    await openFile(FILE + "#L4", code().on("api/file", () => result(file({ stale: true }))));
    expect(texts(".ln.hl")).toEqual(["4 stock_api.count;"]);
    expect(find("#stale").hidden).toBe(false);
  });

  it("shows markup in the code as text", async () => {
    await openFile(FILE, code().on("api/file", () => result(file({ lines: ["-- <img src=x onerror=alert(1)>"], occurrences: [], objects: [] }))));
    expect(texts("#file .code")).toEqual(["-- <img src=x onerror=alert(1)>"]);
    expect(document.querySelector("#file img")).toBeNull();
  });

  it("goes from name to name with the keyboard, shows the one chosen and gives it the focus back", async () => {
    await openFile(FILE, code());
    const names = [...document.querySelectorAll<HTMLElement>("#file .occ")];
    names[0].focus();
    press(names[0], "ArrowDown");
    expect(document.activeElement).toBe(names[1]);
    press(names[1], "Enter");
    expect(find("#inspector").hidden).toBe(false);
    expect(find<HTMLAnchorElement>("#inspector a.insp-name").href).toContain(encodeURIComponent("db:SHOP.ORDERS_API.SAVE()"));
    expect(find("#inspector .insp-close").getAttribute("aria-label")).toBe("Close the inspector");
    press(document.body, "Escape");
    expect(find("#inspector").hidden).toBe(true);
    expect(document.activeElement).toBe(names[1]);
  });

  it("asks again for an object that did not load, when its name is opened again", async () => {
    const from = code().on("api/entity", () => failed("index busy"));
    await openFile(FILE, from);
    click("#file .ln[data-line='3'] .occ");
    await until(() => expect(find("#inspector .definitions").textContent).toContain("index busy"));
    from.on("api/entity", params => result(detail(params.get("key")!, "PROCEDURE")));
    click("#file .ln[data-line='3'] .occ");
    await until(() => expect(texts("#inspector .actions a")[0]).toContain("2"));
    expect(find("#inspector").textContent).not.toContain("index busy");
  });
});

describe("the code of a Forms module", () => {
  const forms = { module: entity("forms:ORDER_DESK", "FORMS_MODULE"), title: "Order desk", path: "order_desk_fmb.xml" };
  const unit = (name: string): FormsNode => ({ entity: { ...entity("forms:ORDER_DESK/" + name, "FORMS_PROGRAM_UNIT"), name }, groups: [], unitKind: "PROCEDURE" });
  const piece = (name: string): FormsFile => ({
    forms, tree: { root: forms.module, groups: [{ kind: "PROGRAM_UNITS", nodes: ["OPEN_ORDER", "CLOSE_ORDER", "PRINT_ORDER"].map(unit) }] },
    code: { key: "forms:ORDER_DESK/" + name, unitKind: "PROCEDURE", view: file({ path: forms.path, kind: "FORMS_MODULE", lines: ["-- " + name], occurrences: [], objects: [] }) }
  });
  const shown = () => texts("#file .code");
  const asked = (params: URLSearchParams) => params.get("key")?.split("/")[1] ?? "OPEN_ORDER";
  const choose = (name: string) => [...document.querySelectorAll<HTMLElement>("#outline .fline > a")].find(a => a.textContent === name)!.click();

  it("shows the last unit chosen, whatever the order the answers come in, and goes back to the one before", async () => {
    const slow = later();
    let held = true;
    const from = server().on("api/file", () => result(file({ kind: "FORMS_MODULE" })))
      .on("api/forms-file", params => held && asked(params) === "CLOSE_ORDER" ? slow.answer : result(piece(asked(params))));
    await openFile("file?path=order_desk_fmb.xml", from);
    expect(shown()).toEqual(["-- OPEN_ORDER"]);
    const first = address();
    choose("CLOSE_ORDER");
    choose("PRINT_ORDER");
    await until(() => expect(shown()).toEqual(["-- PRINT_ORDER"]));
    held = false;
    slow.give(result(piece("CLOSE_ORDER")));
    await new Promise(done => setTimeout(done, 20));
    expect(shown()).toEqual(["-- PRINT_ORDER"]);
    expect(address()).toContain("PRINT_ORDER");

    goTo(first);
    await until(() => expect(shown()).toEqual(["-- OPEN_ORDER"]));
  });
});
