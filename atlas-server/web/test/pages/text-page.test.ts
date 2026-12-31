// @vitest-environment happy-dom
import {describe, expect, it} from "vitest";
import html from "../../text.html?raw";
import {textHit, textPage} from "./answers";
import type {Server} from "./page";
import {address, click, failed, find, goTo, later, open, result, server, texts, type, until} from "./page";

const openText = (address: string, from: Server) => open(html, address, from, () => import("../../src/text/text"));
const search = (text: string) => {
  type("#text", text);
  find<HTMLFormElement>("#query").requestSubmit();
};

describe("the Code page", () => {
  it("refuses a text too short for the index without asking the server", async () => {
    const from = server().on("api/top-packages", () => result([])).on("api/query/groups", () => result({ dimensions: [], groups: [], totalGroups: 0, offset: 0, nextOffset: null }));
    await openText("text?text=ab", from);
    expect(find("#answer").textContent).toContain("at least 3 characters");
    expect(from.asked("api/text")).toEqual([]);
  });

  it("marks what was looked for, and the next page goes on in the file the last one ended in", async () => {
    const from = server().on("api/text", params => result(params.get("after") === "2"
      ? textPage([textHit(3, "shop/orders.sql", "delete orders;"), textHit(4, "shop/stock.sql", "-- orders")], { total: 4 })
      : textPage([textHit(1, "shop/orders.sql", "select * from orders;"), textHit(2, "shop/orders.sql", "update orders")], { total: 4, nextAfter: 2 })));
    await openText("text?text=orders", from);
    await until(() => find("#answer button.more-rows"));
    expect(texts("#answer mark")).toEqual(["orders", "orders"]);

    click("#answer button.more-rows");
    await until(() => expect(document.querySelectorAll("#answer .tline")).toHaveLength(4));
    expect([...document.querySelectorAll(".tgrp")].map(g => [g.querySelector(".name")!.textContent, g.querySelectorAll(".tline").length]))
      .toEqual([["orders.sql", 3], ["stock.sql", 1]]);
    expect(document.querySelector("#answer button.more-rows")).toBeNull();
  });

  it("keeps the lines found when the next page fails, and tries that page again", async () => {
    let up = false;
    const from = server().on("api/text", params => params.get("after") === null ? result(textPage([textHit(1, "a.sql", "orders")], { total: 2, nextAfter: 1 }))
      : up ? result(textPage([textHit(2, "a.sql", "orders")], { total: 2 })) : failed("index busy"));
    await openText("text?text=orders", from);
    await until(() => find("#answer button.more-rows"));
    click("#answer button.more-rows");
    await until(() => expect(find("#answer .failure").textContent).toContain("index busy"));
    expect(document.querySelectorAll("#answer .tline")).toHaveLength(1);

    up = true;
    click("#answer .failure button.retry");
    await until(() => expect(document.querySelectorAll("#answer .tline")).toHaveLength(2));
    expect(document.querySelector("#answer .failure")).toBeNull();
    expect(from.asked("api/text").map(p => p.get("after"))).toEqual([null, "1", "1"]);
  });

  it("tells a server that is down from one that refused the search", async () => {
    await openText("text?text=orders", server().on("api/text", () => new TypeError("fetch failed")));
    await until(() => expect(find("#answer .failure").textContent).toContain("The server did not answer"));
  });

  it("keeps the answer of the last search when an earlier one comes after it, and follows the address back", async () => {
    const slow = later();
    const from = server().on("api/text", params => params.get("text") === "slow text" ? slow.answer : result(textPage([textHit(1, "a.sql", params.get("text")!)])));
    await openText("text?text=slow+text", from);
    search("orders");
    await until(() => expect(texts("#answer mark")).toEqual(["orders"]));
    slow.give(result(textPage([textHit(9, "b.sql", "slow text")])));
    await new Promise(done => setTimeout(done, 20));
    expect(texts("#answer mark")).toEqual(["orders"]);
    expect(address()).toBe("text?text=orders");

    goTo("text?text=stock&path=shop%2F*");
    await until(() => expect(texts("#answer mark")).toEqual(["stock"]));
    expect([find<HTMLInputElement>("#text").value, find<HTMLInputElement>("#path").value]).toEqual(["stock", "shop/*"]);
  });
});
