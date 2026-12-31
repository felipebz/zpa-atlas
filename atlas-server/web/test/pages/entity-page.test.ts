// @vitest-environment happy-dom
import {describe, expect, it} from "vitest";
import html from "../../entity.html?raw";
import type {DependencyPage, UsedEntity, ValueGroup} from "../../src/shared/api";
import {coverage, detail, entity, facets, use, uses} from "./answers";
import type {Server} from "./page";
import {address, click, failed, find, goTo, later, open, press, result, server, texts, until} from "./page";

const openEntity = (address: string, from: Server) => open(html, address, from, () => import("../../src/entity/entity"));

/** The lines of the uses listed. */
const listed = () => texts("#direct .use .at");
const at = (...lines: number[]) => lines.map(String);
const roles = facets({ byRole: [{ value: "READ", count: 1 }, { value: "WRITE", count: 1 }] });

const TABLE = "entity?key=db%3ASHOP.ORDERS";
const table = () => server()
  .on("api/entity", params => result(detail(params.get("key")!, "TABLE")))
  .on("api/coverage", () => result(coverage))
  .on("api/entity-coverage", () => result({ name: "ORDERS", unresolved: 0, unresolvedShown: [], mentions: 0, mentionsShown: [], mentionsRead: 0, mentionsComplete: true }))
  .on("api/occurrences", () => result(uses([use(1), use(2)], { facets: roles })));

const COLUMN = "entity?key=db%3ASHOP.ORDERS.STATE";
const value = (text: string): ValueGroup => ({ valueKind: "STRING", value: text, count: 2, entity: null, field: null, column: null, columnReason: null });
const column = () => table()
  .on("api/entity", params => result(detail(params.get("key")!, "COLUMN")))
  .on("api/values", () => result([value("OPEN")]))
  .on("api/written-columns", () => result({ rows: [], notFollowed: [], nextOffset: null }))
  .on("api/source-columns", () => result({ rows: [], total: 0, otherValues: [], notFollowed: [], nextOffset: null }));

const PROCEDURE = "entity?key=db%3ASHOP.CLOSE_DAY()";
const used = (key: string): UsedEntity => ({ entity: entity(key, "TABLE"), count: 1, roles: [], statuses: [], origins: [], members: [] });
const dependencies = (rows: UsedEntity[], nextOffset: number | null): DependencyPage => ({
  entity: entity("db:SHOP.CLOSE_DAY()", "PROCEDURE"), container: entity("db:SHOP.CLOSE_DAY()", "PROCEDURE"), rows, total: 2, uses: 2, byKind: [], byStatus: [],
  byOrigin: [], undecided: [], builtIns: null, offset: 0, nextOffset, usesIncomplete: null
});

describe("the page of an object", () => {
  it("says when the index has no such object, and asks for nothing else of it", async () => {
    const from = table().on("api/entity", () => failed("No entity db:SHOP.GONE", 404));
    await openEntity("entity?key=db%3ASHOP.GONE", from);
    expect(find("#header [role=alert]").textContent).toContain("No entity db:SHOP.GONE");
    expect(from.asked("api/occurrences")).toEqual([]);
  });

  it("lists the uses of the last filter chosen, whatever the order the answers come in", async () => {
    const slow = later();
    const from = table();
    await openEntity(TABLE, from);
    await until(() => expect(listed()).toEqual(at(1, 2)));
    from.on("api/occurrences", params => params.get("roles") === "READ" ? slow.answer : result(uses([use(2)], { facets: roles })));
    click("#roleChips .chip[data-role=READ]");
    click("#roleChips .chip[data-role=WRITE]");
    await until(() => expect(listed()).toEqual(at(2)));

    slow.give(result(uses([use(1)], { facets: roles })));
    await new Promise(done => setTimeout(done, 20));
    expect(listed()).toEqual(at(2));
    expect(address()).toContain("roles=READ%2CWRITE");
  });

  it("adds the next page of uses once, even when asked for twice", async () => {
    const next = later();
    const from = table().on("api/occurrences", params => params.get("after") === "1" ? next.answer : result(uses([use(1)], { nextAfter: 1, total: 2 })));
    await openEntity(TABLE + "&group=list", from);
    await until(() => expect(find("#more").hidden).toBe(false));
    click("#more");
    click("#more");
    next.give(result(uses([use(2)], { total: 2 })));
    await until(() => expect(find("#more").hidden).toBe(true));
    await new Promise(done => setTimeout(done, 20));
    expect(listed()).toEqual(at(1, 2));
  });

  it("keeps the uses listed when a filter fails, and tries it again", async () => {
    const from = table();
    await openEntity(TABLE, from);
    await until(() => expect(listed()).toEqual(at(1, 2)));
    from.on("api/occurrences", () => failed("index busy"));
    click("#roleChips .chip[data-role=READ]");
    await until(() => expect(find("#usesError").hidden).toBe(false));
    expect(listed()).toEqual(at(1, 2));

    from.on("api/occurrences", () => result(uses([use(1)], { facets: roles })));
    click("#usesError button.retry");
    await until(() => expect(listed()).toEqual(at(1)));
    expect(find("#usesError").hidden).toBe(true);
  });

  it("shows many uses by routine, each routine's own loading when it opens, with the filters chosen", async () => {
    const from = table()
      .on("api/occurrences", params => params.get("container") ? result(uses([use(7)])) : result(uses([use(1)], { nextAfter: 1, total: 300, facets: roles })))
      .on("api/occurrences/groups", () => result({ dimensions: ["CONTAINER"], totalGroups: 1, offset: 0, nextOffset: null, groups: [
        { count: 300, values: [{ text: null, entity: entity("db:SHOP.ORDERS_API.SAVE()", "PROCEDURE"), unit: null, path: null, valueKind: null }] }] }));
    await openEntity(TABLE + "&roles=READ", from);
    const group = await until(() => find<HTMLDetailsElement>("#usesGroups details.ugroup"));
    expect(document.querySelectorAll("#usesGroups .use")).toHaveLength(0);
    group.open = true;
    await until(() => expect(texts("#usesGroups .use .at")).toEqual(at(7)));
    const asked = from.asked("api/occurrences").at(-1)!;
    expect([asked.get("container"), asked.get("roles")]).toEqual(["db:SHOP.ORDERS_API.SAVE()", "READ"]);
  });

  it("goes to a view from its tab, the keyboard and the address", async () => {
    await openEntity(TABLE, table());
    const view = () => find(".ent-view:not([hidden])").dataset.view;
    click("#tab-lookups");
    expect([view(), address()]).toEqual(["lookups", TABLE + "&view=lookups"]);
    press(document.body, "g");
    press(document.body, "u");
    expect(view()).toBe("uses");
    goTo(TABLE + "&view=lookups");
    expect(view()).toBe("lookups");
  });
});

describe("the values written to a column", () => {
  it("says why they did not load, and shows them once they do", async () => {
    const from = column().on("api/values", () => failed("index busy"));
    await openEntity(COLUMN, from);
    await until(() => expect(find("#values .failure").textContent).toContain("index busy"));
    from.on("api/values", () => result([value("OPEN")]));
    click("#values button.retry");
    await until(() => expect(find("#values table").textContent).toContain("'OPEN'"));
    expect(document.querySelector("#values .failure")).toBeNull();
  });

  it("a value's uses that did not load are asked for again, and a next page is added once", async () => {
    const next = later();
    const from = column().on("api/value-sites", () => failed("index busy"));
    await openEntity(COLUMN, from);
    await until(() => find("#values a[data-group]"));
    click("#values a[data-group]");
    await until(() => expect(find("#values tr[data-calls] .failure").textContent).toContain("index busy"));

    from.on("api/value-sites", params => params.get("after") === "1" ? next.answer : result(uses([use(1)], { nextAfter: 1 })));
    click("#values tr[data-calls] button.retry");
    await until(() => expect(texts("#values .use .at")).toEqual(at(1)));
    click("#values button.more");
    click("#values button.more");
    next.give(result(uses([use(2)])));
    await until(() => expect(texts("#values .use .at")).toEqual(at(1, 2)));
    await new Promise(done => setTimeout(done, 20));
    expect(texts("#values .use .at")).toEqual(at(1, 2));
  });
});

describe("what a routine uses", () => {
  it("lists each object once after a failure, page after page", async () => {
    const from = table().on("api/entity", params => result(detail(params.get("key")!, "PROCEDURE"))).on("api/dependencies", () => failed("index busy"));
    await openEntity(PROCEDURE, from);
    await until(() => find("#dependencies button.retry"));
    from.on("api/dependencies", params => result(params.get("offset") === "1" ? dependencies([used("db:SHOP.STOCK")], null) : dependencies([used("db:SHOP.ORDERS")], 1)));
    click("#dependencies button.retry");
    await until(() => find("#dependencies button.dep-more"));
    click("#dependencies button.dep-more");
    await until(() => expect(document.querySelector("#dependencies button.dep-more")).toBeNull());
    await new Promise(done => setTimeout(done, 20));
    expect(texts("#dependencies .dep-row .dep-head > a:first-child")).toEqual(["SHOP.ORDERS", "SHOP.STOCK"]);
  });
});
