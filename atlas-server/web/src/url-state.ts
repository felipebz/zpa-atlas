// A page's state in its address: what the reader chose, written to the URL so that reloading the page, going back and
// forward, and sharing the link give the same page.

/**
 * How a change reaches the address: `push`, a step of its own in the history, for an action the reader takes (a run,
 * Apply, a mode); `replace`, the current step rewritten, for a choice that refines what is shown (a filter, a tab).
 */
export type UrlChange = "push" | "replace";

/** Makes [href] (relative to the page) its address; nothing when it already is. */
export function writeUrl(href: string, change: UrlChange) {
  const target = new URL(href, location.href).href;
  if (target === location.href) return;
  if (change === "push") history.pushState(null, "", target);
  else history.replaceState(null, "", target);
}

/** Calls [listener] when the reader goes back or forward to another address of the page. */
export function onUrlChange(listener: () => void) {
  addEventListener("popstate", listener);
}

/**
 * [search] (`?a=1&b=2`, or empty) with [values] set: a parameter set to null or "" goes away, the others keep their
 * place; empty when no parameter is left.
 */
export function withParams(search: string, values: Record<string, string | null>) {
  const params = new URLSearchParams(search);
  for (const [name, value] of Object.entries(values)) {
    if (value) params.set(name, value);
    else params.delete(name);
  }
  const text = params.toString();
  return text ? "?" + text : "";
}

/** The values of the list parameter [name] of [search] (`roles=READ,WRITE`): none when it is absent or empty. */
export function listParam(search: string, name: string) {
  return (new URLSearchParams(search).get(name) ?? "").split(",").filter(Boolean);
}
