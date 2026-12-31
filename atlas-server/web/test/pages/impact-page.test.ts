// @vitest-environment happy-dom
import {describe, expect, it, vi} from "vitest";
import html from "../../entity.html?raw";
import type {ImpactAnswer, ImpactViewNode} from "../../src/impact/impact-model";
import {coverage, detail, entity, uses} from "./answers";
import type {Server} from "./page";
import {address, click, Failed, failed, find, goTo, open, press, result, server, texts, type, until} from "./page";

const PAGE = "entity?key=db%3ASHOP.ORDERS_API.SAVE()&view=impact";
const openImpact = (address: string, from: Server) => open(html, address, from, () => import("../../src/entity/entity"));

const node = (index: number, fields: Partial<ImpactViewNode>): ImpactViewNode => ({
  kind: "PROCEDURE", entity: index, path: null, uses: null, firstLine: null, depth: 1, certain: true, stop: "ENTRY_POINT", owner: null, schema: "SHOP", trigger: null,
  via: { node: null, uses: 3, path: 0, line: 3, status: "RESOLVED", fires: null }, ...fields
});
// CLOSE_DAY and SHIP call the routine; NIGHTLY calls CLOSE_DAY, through a step the index did not resolve.
const graph: ImpactAnswer = {
  entity: entity("db:SHOP.ORDERS_API.SAVE()", "PROCEDURE"), included: [], maxDepth: 10, followTriggers: true, levels: [2, 1],
  stops: [{ value: "ENTRY_POINT", count: 2 }, { value: "FOLLOWED", count: 1 }], certain: 2, paths: ["shop/calls.sql"],
  entities: ["CLOSE_DAY", "SHIP", "NIGHTLY", "ORDERS_API.SAVE"].map(name => entity(`db:SHOP.${name}()`, "PROCEDURE")),
  nodes: [node(0, { stop: "FOLLOWED" }), node(1, {}),
    node(2, { depth: 2, certain: false, via: { node: 0, uses: 0, path: 0, line: 8, status: "UNVERIFIED", fires: null } })]
};
const impact = () => server()
  .on("api/entity", params => result(detail(params.get("key")!, "PROCEDURE")))
  .on("api/coverage", () => result(coverage))
  .on("api/entity-coverage", () => result({ name: "SAVE", unresolved: 0, unresolvedShown: [], mentions: 0, mentionsShown: [], mentionsRead: 0, mentionsComplete: true }))
  .on("api/occurrences", () => result(uses([])))
  .on("api/dependencies", () => result(null))
  .on("api/impact/graph", () => result(graph));

const names = () => texts("#groups tr[data-node] td.grow > a").map(name => name.replace(/\(.*/, ""));

describe("the impact of an object", () => {
  it("each count of the summary lists what it counts, in the address too", async () => {
    await openImpact(PAGE, impact());
    await until(() => find("#summary a[data-certain]"));
    click("#summary a[data-certain]");
    expect(names().sort()).toEqual(["CLOSE_DAY", "SHIP"]);
    click("#summary a[data-depth='2']");
    expect(names()).toEqual(["NIGHTLY"]);
    const there = address();
    click("#toolbar [data-clear=depth]");
    expect(names()).toHaveLength(3);
    goTo(there);
    expect(names()).toEqual(["NIGHTLY"]);
  });

  it("the path of an object goes back step by step to the one asked about, and follows the arrows", async () => {
    await openImpact(PAGE + "&tab=all", impact());
    const why = (index: number) => find(`tr[data-node='${index}'] button.why`);
    await until(() => why(2));
    why(2).click();
    expect(texts("#impactPath .hop-name").map(name => name.replace(/\(.*/, ""))).toEqual(["NIGHTLY", "CLOSE_DAY", "ORDERS_API.SAVE"]);
    // Nothing is laid out here: every row counts as on screen.
    for (const button of document.querySelectorAll("button.why")) Object.defineProperty(button, "offsetParent", { value: document.body });
    why(2).focus();
    press(why(2), "ArrowUp");
    expect(texts("#impactPath .hop-name")[0]).toMatch(/^SHIP/);
    press(document.body, "Escape");
    expect(find("#impactPath").hidden).toBe(true);
    expect(document.activeElement).toBe(why(1));
  });

  it("asks for a smaller depth when there is too much, and keeps the graph shown when another fails", async () => {
    const from = impact().on("api/impact/graph", () => new Failed(422, { error: "too large", tooLarge: true, nodes: 9000, limit: 5000 }));
    await openImpact(PAGE, from);
    await until(() => expect(find("#title").textContent).toMatch(/At least 9,000 .* such as 5\./));

    const apply = (depth: string) => {
      find<HTMLInputElement>("#options input[name=maxDepth]").value = depth;
      find<HTMLFormElement>("#options").requestSubmit();
    };
    from.on("api/impact/graph", () => result(graph));
    apply("5");
    await until(() => find("#summary a[data-certain]"));
    expect(from.asked("api/impact/graph").at(-1)!.get("maxDepth")).toBe("5");
    from.on("api/impact/graph", () => failed("index busy"));
    apply("6");
    await until(() => expect(find("#summary").textContent).toContain("index busy"));
    from.on("api/impact/graph", () => result(graph));
    click("#summary button.retry");
    await until(() => find("#summary a[data-certain]"));
  });

  it("the file saved has the rows the filters leave, with the path of each", async () => {
    let saved: Blob | null = null;
    vi.spyOn(URL, "createObjectURL").mockImplementation(blob => { saved = blob as Blob; return "blob:saved"; });
    vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});
    await openImpact(PAGE + "&tab=all", impact());
    await until(() => find("#toolbar input[name=find]"));
    type("#toolbar input[name=find]", "nightly");
    expect(names()).toEqual(["NIGHTLY"]);
    click("#toolbar [data-csv]");
    vi.restoreAllMocks();
    const rows = (await saved!.text()).trim().split("\r\n");
    expect(rows).toHaveLength(2);
    expect(rows[1]).toContain("SHOP.NIGHTLY() (shop/calls.sql:8, UNVERIFIED) < SHOP.CLOSE_DAY() (shop/calls.sql:3) < SHOP.ORDERS_API.SAVE()");
  });

  it("the tree has each object under the one it was reached through", async () => {
    await openImpact(PAGE + "&tab=tree", impact());
    await until(() => find("#groups ul.tree"));
    click("#toolbar [data-tree=open]");
    const parent = [...document.querySelectorAll("#groups li")].filter(li => li.textContent!.includes("NIGHTLY")).at(-1)!.parentElement!.closest("li")!;
    expect(parent.querySelector("summary")!.textContent).toContain("CLOSE_DAY");
  });
});
