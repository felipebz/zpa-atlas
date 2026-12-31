// @vitest-environment happy-dom
import {describe, expect, it} from "vitest";
import html from "../../query.html?raw";
import {detail, entity, facets, hit, use, uses} from "./answers";
import type {Server} from "./page";
import {address, click, failed, find, goTo, later, open, press, result, server, texts, type, until} from "./page";

const openQuery = (address: string, from: Server) => open(html, address, from, () => import("../../src/query/query"));

const shown = () => texts("#rows .what .mono");
const noSummary = () => result({ total: 0, facets: facets() });
const withSummary = () => server().on("api/query/summary", noSummary).on("api/top-packages", () => result([])).on("api/query/groups", () => result({ dimensions: [], groups: [], totalGroups: 0, offset: 0, nextOffset: null }));

describe("the Uses page", () => {
  it("runs the query of its address, and asks for the next page after the last row", async () => {
    const from = withSummary().on("api/query", params => result(params.get("after") === "2" ? uses([use(3)]) : uses([use(1), use(2)], { nextAfter: 2 })));
    await openQuery("query?name=ORDERS&roles=READ", from);
    await until(() => expect(shown()).toEqual(["USE_1", "USE_2"]));

    click("#more-rows");
    await until(() => expect(shown()).toEqual(["USE_1", "USE_2", "USE_3"]));
    expect(find("#more-rows").hidden).toBe(true);
    expect(from.asked("api/query").map(p => [p.get("name"), p.get("roles"), p.get("after")])).toEqual([["ORDERS", "READ", null], ["ORDERS", "READ", "2"]]);
  });

  it("says why the next page did not come, once, and tries it again", async () => {
    let up = false;
    const from = withSummary().on("api/query", params => params.get("after") === null ? result(uses([use(1)], { nextAfter: 1 }))
      : up ? result(uses([use(2)])) : failed("index busy"));
    await openQuery("query?name=ORDERS", from);
    await until(() => expect(shown()).toEqual(["USE_1"]));
    click("#more-rows");
    await until(() => find("#answer button.retry"));
    click("#answer button.retry");
    await until(() => expect(from.asked("api/query")).toHaveLength(3));
    await until(() => expect(find("#answer").textContent!.match(/index busy/g)).toHaveLength(1));

    up = true;
    click("#answer button.retry");
    await until(() => expect(shown()).toEqual(["USE_1", "USE_2"]));
    expect(find("#answer").textContent).not.toContain("index busy");
    expect(from.asked("api/query").at(-1)!.get("after")).toBe("1");
  });

  it("keeps the answer of the last query when an earlier one comes after it", async () => {
    const slow = later();
    const from = withSummary().on("api/query", params => params.get("name") === "SLOW" ? slow.answer : result(uses([use(2)])));
    await openQuery("query?name=SLOW", from);
    type("#what", "FAST");
    find<HTMLFormElement>("#query").requestSubmit();
    await until(() => expect(shown()).toEqual(["USE_2"]));

    slow.give(result(uses([use(1)])));
    await new Promise(done => setTimeout(done, 20));
    expect(shown()).toEqual(["USE_2"]);
    expect(address()).toBe("query?name=FAST");
  });

  it("adds a facet's value to the filter and takes it out; without any filter left it does not run the whole index", async () => {
    const counts = { byRole: [{ value: "READ", count: 5 }, { value: "WRITE", count: 2 }] };
    const from = withSummary().on("api/query", () => result(uses([use(1)]))).on("api/query/summary", () => result({ total: 7, facets: facets(counts) }));
    await openQuery("query?roles=READ", from);
    await until(() => find("#facet-roles .chip[data-value=WRITE]"));
    click("#facet-roles .chip[data-value=WRITE]");
    await until(() => expect(address()).toBe("query?roles=READ%2CWRITE"));
    for (const role of ["READ", "WRITE"]) {
      await until(() => find(`#facet-roles .chip[data-value=${role}]`));
      click(`#facet-roles .chip[data-value=${role}]`);
    }
    expect(address()).toBe("query");
    await new Promise(done => setTimeout(done, 20));
    expect(from.asked("api/query").map(p => p.get("roles"))).toEqual(["READ", "READ,WRITE", "WRITE"]);
    expect(document.querySelector("#rows")).toBeNull();
  });

  it("going back shows the query of that address, the form too", async () => {
    const from = withSummary().on("api/query", params => result(uses([use(params.get("name") === "ORDERS" ? 1 : 2)])));
    await openQuery("query?name=ORDERS", from);
    type("#what", "STOCK");
    find<HTMLFormElement>("#query").requestSubmit();
    await until(() => expect(shown()).toEqual(["USE_2"]));

    goTo("query?name=ORDERS");
    await until(() => expect(shown()).toEqual(["USE_1"]));
    expect(find<HTMLInputElement>("#what").value).toBe("ORDERS");
  });

  it("without the code lists it says why and does not run the query of its address", async () => {
    const from = withSummary().on("api/codes", () => failed("index missing"));
    await openQuery("query?name=ORDERS", from);
    expect(find("#answer").textContent).toContain("index missing");
    expect(from.asked("api/query")).toEqual([]);
  });

  it("a suggestion chosen from the keyboard filters by that object, a name just typed by the name", async () => {
    const from = withSummary().on("api/query", () => result(uses([])))
      .on("api/entities", () => result({ total: 2, offset: 0, nextOffset: null, rows: [hit("db:SHOP.ORDERS", "TABLE"), hit("db:SHOP.ORDERS_API", "PACKAGE")] }));
    await openQuery("query", from);
    const what = find<HTMLInputElement>("#what");
    type("#what", "ord");
    await until(() => expect(texts("#what-suggestions .hit-name")).toHaveLength(2));
    press(what, "ArrowDown");
    press(what, "ArrowDown");
    press(what, "Enter");
    find<HTMLFormElement>("#query").requestSubmit();
    expect(address()).toBe("query?entity=db%3ASHOP.ORDERS_API");

    click(".suggest[data-param=entity] .picked button.x");
    expect(what.value).toBe("ord");
    find<HTMLFormElement>("#query").requestSubmit();
    expect(address()).toBe("query?name=ord");
  });

  it("a group's count leads to the list of its uses alone", async () => {
    const from = withSummary().on("api/entity", params => result(detail(params.get("key")!, "TABLE"))).on("api/query/groups", () => result({
      dimensions: ["CONTAINER", "ROLE"], totalGroups: 1, offset: 0, nextOffset: null, groups: [{ count: 4, values: [
        { text: null, entity: entity("db:SHOP.ORDERS_API.SAVE()", "PROCEDURE"), unit: null, path: null, valueKind: null },
        { text: "WRITE", entity: null, unit: null, path: null, valueKind: null }] }]
    }));
    await openQuery("query?entity=db%3ASHOP.ORDERS&mode=groups&groupBy=CONTAINER%2CROLE", from);
    await until(() => find("table.groups td.num a"));
    const list = new URL(find<HTMLAnchorElement>("table.groups td.num a").href).searchParams;
    expect(Object.fromEntries(list)).toEqual({ entity: "db:SHOP.ORDERS", container: "db:SHOP.ORDERS_API.SAVE()", containerInside: "false", roles: "WRITE" });
  });
});
