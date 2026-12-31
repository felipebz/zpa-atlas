import {afterEach, vi} from "vitest";
import type {Answer} from "../../src/shared/api";
import {codes, run} from "./answers";

// Opens a page as the browser does: its own HTML, its address, its script, and a server whose answers the test gives.

type Reply = unknown | Promise<unknown>;
type Handler = (params: URLSearchParams) => Reply;

/** An answer of the server that is an error. */
export class Failed {
  constructor(readonly status: number, readonly body: object) {}
}

export const failed = (error: string, status = 500) => new Failed(status, { error });

/** An answer the test gives when it wants, to put the answers of several requests in an order of its own. */
export function later<T>() {
  let give!: (value: T) => void;
  const answer = new Promise<T>(resolve => { give = resolve; });
  return { answer, give };
}

export const result = <T>(value: T): Answer<T> => ({ run: run.run, result: value });

export class Server {
  /** Every request, as `path?query`, in order. */
  readonly requests: string[] = [];
  private readonly handlers = new Map<string, Handler>();

  on(path: string, handler: Handler) {
    this.handlers.set(path, handler);
    return this;
  }

  /** The parameters of each request of [path]. */
  asked(path: string) {
    return this.requests.filter(r => r.split("?")[0] === path).map(r => new URLSearchParams(r.split("?")[1]));
  }

  async fetch(input: URL | string): Promise<Response> {
    const url = new URL(input, location.href);
    const path = url.pathname.slice(1);
    this.requests.push(path + url.search);
    const handler = this.handlers.get(path);
    if (!handler) throw new Error(`The test gives no answer to ${path}${url.search}`);
    const reply = await handler(url.searchParams);
    if (reply instanceof Error) throw reply;
    if (reply instanceof Failed) return Response.json(reply.body, { status: reply.status });
    return Response.json(reply);
  }
}

/** A server that answers what every page asks for: the index's stamp, the codes and that there is no sign-in. */
export function server() {
  return new Server()
    .on("api/run", () => run)
    .on("api/codes", () => codes)
    .on("auth/me", () => new Failed(404, {}))
    .on("api/occurrence-lines", () => result([]));
}

// happy-dom reads the rows inserted into a table's body as outside any table, and drops them.
HTMLTableSectionElement.prototype.insertAdjacentHTML = function (position: InsertPosition, html: string) {
  if (position !== "beforeend") throw new Error("Only rows after the others are read here");
  const table = document.createElement("table");
  table.innerHTML = `<tbody>${html}</tbody>`;
  this.append(...table.querySelectorAll("tr"));
};

const listeners: (() => void)[] = [];

/** Keeps the listeners a page puts on the document and the window, to take them away when the next test opens another. */
function keepListeners(target: Document | Window) {
  const add = target.addEventListener;
  target.addEventListener = (type: string, listener: EventListenerOrEventListenerObject, options?: boolean | AddEventListenerOptions) => {
    listeners.push(() => target.removeEventListener(type, listener, options));
    add.call(target, type, listener, options);
  };
  listeners.push(() => { target.addEventListener = add; });
}

afterEach(() => {
  while (listeners.length) listeners.pop()!();
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

/** Opens [html] at [address] (`query?entity=…`), running [script]; resolves once the page has loaded. */
export async function open(html: string, address: string, server: Server, script: () => Promise<unknown>) {
  vi.resetModules();
  (window as unknown as { happyDOM: { setURL(url: string): void } }).happyDOM.setURL("http://atlas.test/" + address);
  document.documentElement.innerHTML = html.replace(/<script[\s\S]*?<\/script>|<link [^>]*>/g, "");
  localStorage.clear();
  sessionStorage.clear();
  vi.stubGlobal("fetch", (input: URL | string) => server.fetch(input));
  keepListeners(document);
  keepListeners(window);
  await script();
}

/** Waits for [check] to pass. */
export const until = <T>(check: () => T) => vi.waitFor(check, { interval: 2 });

/** What the reader goes back or forward to. */
export function goTo(address: string) {
  history.replaceState(null, "", "/" + address);
  window.dispatchEvent(new PopStateEvent("popstate"));
}

export function find<E extends HTMLElement = HTMLElement>(selector: string) {
  const element = document.querySelector<E>(selector);
  if (!element) throw new Error(`Nothing on the page is ${selector}`);
  return element;
}

export const click = (selector: string) => find(selector).click();
/** The text of every [selector], its spaces as one. */
export const texts = (selector: string) => [...document.querySelectorAll(selector)].map(e => e.textContent!.replace(/\s+/g, " ").trim());
export const address = () => location.pathname.slice(1) + location.search + location.hash;

export function type(selector: string, text: string) {
  const input = find<HTMLInputElement>(selector);
  input.value = text;
  input.dispatchEvent(new Event("input", { bubbles: true }));
}

export const press = (target: EventTarget, key: string, init: KeyboardEventInit = {}) =>
  target.dispatchEvent(new KeyboardEvent("keydown", { key, bubbles: true, cancelable: true, ...init }));
