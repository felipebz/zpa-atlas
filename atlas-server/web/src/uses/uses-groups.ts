import type {Answer, GroupPage, OccurrencePage} from "../shared/api";
import {api} from "../shared/api";
import {kindBadge} from "../shared/entity-html";
import {esc} from "../shared/html";
import {formatNumber, t} from "../shared/i18n";
import {markBusy, markDone, showFailure} from "../shared/region";
import {programHtml, usesBlock} from "./uses";
import type {UsesContext} from "./uses-view";

// "Who uses" grouped by the routine each use is in, the most uses first: a line per routine with its count, whose
// uses load the first time it opens. For an object with too many uses to read as one list.

const GROUPS_PAGE = 100;
const ROWS_PAGE = 100;
/** The value of `container` for the uses in no routine. */
const NO_CONTAINER = "none";

/** The parameters of "who uses" ([key], scope, filters, side) that the groups and their rows are read with. */
export type UsesQuery = Record<string, string | number | boolean | null>;

/**
 * Fills [target] with the routines of the uses [query] asks for, by count: a filter over their names, a line per
 * routine that opens on its uses, and "more" while routines are left.
 */
export async function showUsageGroups(target: HTMLElement, query: UsesQuery, context: UsesContext) {
  target.innerHTML = `<div class="tools"><input type="text" class="filter ugroup-filter" aria-label="${esc(t("usage.groups.filter"))}" ` +
    `placeholder="${esc(t("usage.groups.filter"))}"><span class="muted ugroup-shown"></span></div><div class="ugroups"></div>`;
  target.hidden = false;
  target.querySelector<HTMLInputElement>(".ugroup-filter")!.addEventListener("input", e => {
    const words = (e.target as HTMLInputElement).value.trim().toLowerCase();
    for (const group of target.querySelectorAll<HTMLElement>("details.ugroup")) group.hidden = words !== "" && !group.dataset.name!.includes(words);
  });
  // A routine's uses load the first time it opens, with the query the groups were read with.
  if (!asked.has(target)) {
    target.addEventListener("toggle", e => {
      const details = e.target as HTMLElement;
      const now = asked.get(target)!;
      if (details instanceof HTMLDetailsElement && details.matches("details.ugroup") && details.open && !details.dataset.loaded) {
        details.dataset.loaded = "true";
        void loadRows(details, now.query, now.context, null);
      }
    }, true);
  }
  asked.set(target, { query, context });
  await loadGroups(target, query, context, 0);
}

/** The query each list of groups was last read with. */
const asked = new WeakMap<HTMLElement, { query: UsesQuery; context: UsesContext }>();

async function loadGroups(target: HTMLElement, query: UsesQuery, context: UsesContext, offset: number) {
  const list = target.querySelector<HTMLElement>(".ugroups")!;
  list.querySelector(".ugroups-more")?.remove();
  markBusy(list);
  try {
    const page = (await api<Answer<GroupPage>>("api/occurrences/groups", { ...query, groupBy: "CONTAINER", limit: GROUPS_PAGE, offset })).result;
    const largest = Number(list.dataset.largest ?? page.groups[0]?.count ?? 1);
    list.dataset.largest = String(largest);
    list.insertAdjacentHTML("beforeend", page.groups.map(group => {
      const entity = group.values[0]?.entity ?? null;
      const name = entity ? `${kindBadge(entity.kind, true)} ${programHtml(entity, context)}` : `<span>${esc(t("usage.groups.none"))}</span>`;
      const width = Math.max(2, Math.round(100 * group.count / largest));
      return `<details class="ugroup" data-container="${esc(entity?.key ?? NO_CONTAINER)}" data-name="${esc((entity?.display ?? "").toLowerCase())}">` +
        `<summary><span class="ugroup-name">${name}</span><span class="ugroup-bar" aria-hidden="true"><i data-bar-width="${width}"></i></span>` +
        `<span class="grp-n">${esc(formatNumber(group.count))}</span></summary><div class="ugroup-rows"></div></details>`;
    }).join(""));
    const shown = list.querySelectorAll("details.ugroup").length;
    target.querySelector(".ugroup-shown")!.textContent = t("usage.groups.shown", { shown, count: page.totalGroups });
    if (shown < page.totalGroups) {
      list.insertAdjacentHTML("beforeend", `<button type="button" class="more-rows ugroups-more">${esc(t("usage.groups.more", { count: Math.min(GROUPS_PAGE, page.totalGroups - shown) }))}</button>`);
      list.querySelector<HTMLButtonElement>(".ugroups-more")!.addEventListener("click", () => { void loadGroups(target, query, context, shown); });
    }
  } catch (e) {
    const failure = document.createElement("p");
    failure.className = "failure";
    list.append(failure);
    showFailure(failure, e, () => { failure.remove(); void loadGroups(target, query, context, offset); });
  } finally {
    markDone(list);
  }
}

/** The next uses of [details]'s routine, below those shown, with "more" while some are left. */
async function loadRows(details: HTMLDetailsElement, query: UsesQuery, context: UsesContext, after: number | null) {
  const holder = details.querySelector<HTMLElement>(".ugroup-rows")!;
  holder.querySelector(".ugroup-more")?.remove();
  markBusy(holder);
  try {
    const page = (await api<Answer<OccurrencePage>>("api/occurrences", { ...query, container: details.dataset.container!, after, limit: ROWS_PAGE })).result;
    const block = usesBlock({ ...context, headless: true });
    holder.append(block.element);
    block.append(page.rows);
    if (page.nextAfter !== null) {
      const more = document.createElement("button");
      more.type = "button";
      more.className = "more-rows ugroup-more";
      more.textContent = t("usage.more");
      more.addEventListener("click", () => { void loadRows(details, query, context, page.nextAfter); });
      holder.append(more);
    }
  } catch (e) {
    const failure = document.createElement("p");
    failure.className = "failure";
    holder.append(failure);
    showFailure(failure, e, () => { failure.remove(); void loadRows(details, query, context, after); });
  } finally {
    markDone(holder);
  }
}
