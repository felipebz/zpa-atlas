import {esc, getOrPut} from "../shared/html";
import {parentKeyOf} from "../shared/names";
import {showFailure} from "../shared/region";

// What every part of an entity's page shares: the entity's key, the kinds it tells apart, the heading of a section.

/** A spec and its body, either of which may be missing. */
export interface SpecBody<T> {
  spec: T | null;
  body: T | null;
}

export const key = new URLSearchParams(location.search).get("key") ?? "";
export const SUBPROGRAM_KINDS = ["PROCEDURE", "FUNCTION"];
export const VIEWED_KINDS = ["TABLE", "VIEW", "MATERIALIZED_VIEW", "OBJECT_TABLE", "UNKNOWN_RELATION", "COLUMN"];

/** A section's heading and the line saying what it holds. */
export function sectionHead(title: string, line: string) {
  return `<h2>${esc(title)}</h2><p class="sec-line">${esc(line)}</p>`;
}

/** Shows in [target], under [head], that its section could not be read ([e]), with a button that calls [retry]. */
export function sectionFailure(target: HTMLElement, head: string, e: unknown, retry: () => void) {
  target.innerHTML = head + `<p class="failure"></p>`;
  showFailure(target.querySelector<HTMLElement>(".failure")!, e, retry);
}

/** A list of entity links in columns under its heading. */
export function linkList(title: string, line: string, items: string[]) {
  if (items.length === 0) return "";
  return sectionHead(title, line) + `<ul class="cols">${items.map(item => `<li>${item}</li>`).join("")}</ul>`;
}

/** A spec and its body (either may be missing) in their order, grouped by [keyOf]. */
export function specBodyGroups<T>(list: T[], keyOf: (item: T) => string) {
  const groups = new Map<string, SpecBody<T>>();
  for (const item of list) {
    const k = keyOf(item);
    const parent = parentKeyOf(k);
    const group = getOrPut(groups, parent, () => ({ spec: null, body: null }));
    if (k === parent) group.spec = item;
    else group.body = item;
  }
  return [...groups.values()];
}
