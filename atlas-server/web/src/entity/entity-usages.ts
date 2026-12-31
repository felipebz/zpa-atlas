import type {Answer, EntityDetail, OccurrencePage} from "../shared/api";
import {api, errorMessage} from "../shared/api";
import {loadCodes, usageRoles} from "../shared/codes";
import {roleHint, roleLabel, statusHint, statusLabel} from "../shared/entity-html";
import {usageLineKey, usesGapKey} from "./entity-view";
import {esc, queryHref} from "../shared/html";
import {t} from "../shared/i18n";
import type {UsesBlock} from "../uses/uses";
import {usesBlock} from "../uses/uses";
import type {ScopeName, Side, UsesFilters} from "../uses/uses-state";
import {usesFiltersOf, usesSearch} from "../uses/uses-state";
import {focusedChip, refocus, renderChips} from "../shared/facets";
import {announce, markBusy, markDone, showFailure} from "../shared/region";
import {certaintyHtml, showReach} from "../shared/answer-head";
import {withParams, writeUrl} from "../shared/url-state";
import {showUsageGroups} from "../uses/uses-groups";
import type {UsesContext} from "../uses/uses-view";
import {key, SUBPROGRAM_KINDS, VIEWED_KINDS} from "./entity-shared";

// "Used by" on an entity's page: its filters, its scope, its pages of uses, by routine or as a list.

const state: {
  roles: Set<string>; statuses: Set<string>; implementations: boolean; children: boolean; views: boolean; after: number | null;
  scopes: ScopeName[]; direct: UsesBlock | null; ambiguous: UsesBlock | null; own: string;
  /** The side listed, for a package or a type (null for other entities, which have no switch). */
  side: Side | null; kind: string; display: string;
  /** How the reader asked to see the uses (null: by routine when they are more than a page), and how they are shown. */
  grouping: "routine" | "list" | null; grouped: boolean;
  /** Counts the loads from the start: an answer asked for before the last one is dropped. */
  asked: number;
} = {
  roles: new Set(), statuses: new Set(), implementations: false, children: false, views: false, after: null,
  scopes: [], direct: null, ambiguous: null, own: "", side: null, kind: "", display: "", grouping: null, grouped: false, asked: 0
};

/** Whether the header shows the first load's total of "Used by" yet; later loads, with filters, leave it. */
let headerCounted = false;

// ---- "who uses" filters and pages ---------------------------------------------------------------------------------

function renderScope() {
  const toggle = (name: ScopeName) =>
    `<button type="button" class="chip ${state[name] ? "on" : ""}" data-scope="${name}" aria-pressed="${state[name]}">${esc(t("usage.scope." + name))}</button>`;
  document.getElementById("scope")!.innerHTML = state.scopes.length === 0 ? ""
    : `<span role="group" aria-label="${esc(t("usage.scope"))}">${esc(t("usage.scope"))} ${state.scopes.map(toggle).join("")}</span>`;
}

/** The switch between the uses by routine and as one list, shown when there are more uses than a page. */
function renderGrouping(shown: boolean) {
  const button = (value: "routine" | "list", label: string) => {
    const pressed = (value === "routine") === state.grouped;
    return `<button type="button" data-grouping="${value}" aria-pressed="${pressed}">${esc(t(label))}</button>`;
  };
  document.getElementById("grouping")!.innerHTML = !shown ? ""
    : `<span class="seg" role="group" aria-label="${esc(t("usage.grouping"))}">${button("routine", "usage.grouping.routine")}${button("list", "usage.grouping.list")}</span>`;
}

/** The count of [side] in a page's `bySide` facet. */
const sideCount = (page: OccurrencePage, side: Side) => page.facets.bySide?.find(c => c.value === side)?.count ?? 0;

/**
 * The switch between the uses from outside and those inside the package or type, each with its count; none when
 * neither side has a use.
 */
function renderSide(page: OccurrencePage) {
  const target = document.getElementById("side")!;
  if (!state.side || sideCount(page, "OUTSIDE") + sideCount(page, "INSIDE") === 0) {
    target.innerHTML = "";
    return;
  }
  const inside = state.kind === "TYPE" ? "usage.side.insideType" : "usage.side.insidePackage";
  const button = (side: Side, label: string) =>
    `<button type="button" data-side="${side}" aria-pressed="${state.side === side}">${esc(t(label, { count: sideCount(page, side) }))}</button>`;
  target.innerHTML = `<span class="seg" role="group" aria-label="${esc(t("usage.side"))}">${button("OUTSIDE", "usage.side.outside")}${button("INSIDE", inside)}</span>`;
}

/**
 * How the rows read: a package or a type groups the uses from outside by calling program, each row naming the member
 * it hits and the routine it is in, and its own uses by calling routine; other entities group by calling routine.
 */
const usesContext = (): UsesContext => ({
  grouping: state.side === "OUTSIDE" ? "program" : "routine", page: { key, kind: state.kind, display: state.display }
});

/** The filters of the uses as chosen now. */
function currentFilters(): UsesFilters {
  return {
    roles: [...state.roles], statuses: [...state.statuses],
    scopes: state.scopes.filter(scope => state[scope]), side: state.side
  };
}

function applyFilters(filters: UsesFilters) {
  state.roles = new Set(filters.roles);
  state.statuses = new Set(filters.statuses);
  for (const scope of state.scopes) state[scope] = filters.scopes.includes(scope);
  state.side = filters.side;
}

/** What the uses show first, before the address or the reader filters them; null until the entity is shown. */
let firstFilters: UsesFilters | null = null;

/**
 * Loads the uses: from the start ([reset]) with the filters chosen, which the address then holds, or the next page.
 * A failure is said in the section with a way to try again; the total is said to assistive technology.
 */
export async function showUsages(reset: boolean) {
  const section = document.getElementById("usage")!;
  const error = document.getElementById("usesError")!;
  if (reset && firstFilters) {
    const search = withParams(usesSearch(location.search, currentFilters(), firstFilters), { group: state.grouping });
    writeUrl(location.pathname + search + location.hash, "replace");
  }
  const pressed = focusedChip("#usage");
  // The first load is part of the page; a later one is said when it comes.
  const later = headerCounted;
  const question = reset ? ++state.asked : state.asked;
  const more = document.getElementById("more") as HTMLButtonElement;
  more.disabled = true;
  markBusy(section);
  try {
    await loadUsages(reset, question);
    if (question !== state.asked) return;
    error.hidden = true;
    if (reset && later) announce(document.getElementById("total")!.textContent ?? "");
  } catch (e) {
    if (question !== state.asked) return;
    showFailure(error, e, () => { void showUsages(reset); });
  } finally {
    if (question === state.asked) {
      markDone(section);
      more.disabled = false;
    }
  }
  refocus(pressed);
}

async function loadUsages(reset: boolean, question: number) {
  const scope = ["SELF"];
  if (state.implementations) scope.push("IMPLEMENTATIONS");
  if (state.children) scope.push("CHILDREN");
  if (state.views) scope.push("VIEWS");
  const query = {
    key, scope: scope.join(","), roles: [...state.roles].join(","), status: [...state.statuses].join(","), candidates: true, side: state.side
  };
  // The rows on screen stay until the new ones come: a failed request leaves them as they were.
  const answer = await api<Answer<OccurrencePage>>("api/occurrences", { ...query, after: reset ? null : state.after, limit: 100 });
  if (question !== state.asked) return;
  if (reset) {
    state.direct = usesBlock(usesContext());
    state.ambiguous = usesBlock(usesContext());
    document.getElementById("direct")!.replaceChildren(state.direct.element);
    document.getElementById("ambiguousRows")!.replaceChildren(state.ambiguous.element);
    document.getElementById("ambiguous")!.hidden = true;
  }
  const page = answer.result;
  renderScope();
  renderSide(page);
  const filtered = state.roles.size > 0 || state.statuses.size > 0;
  renderChips("roleChips", page.facets.byRole, state.roles, { name: t("usage.roles"), attribute: "role", label: roleLabel, hint: roleHint });
  renderChips("statusChips", page.facets.byStatus, state.statuses, { name: t("usage.statuses"), attribute: "status", label: statusLabel, hint: statusHint });
  if (filtered) {
    document.getElementById("statusChips")!.insertAdjacentHTML("beforeend", ` <button type="button" class="link" id="clear">${esc(t("filters.clear"))}</button>`);
  }
  if (reset) {
    showTotals(page, scope.length > 1, filtered);
    document.getElementById("usesCertainty")!.innerHTML = certaintyHtml(page.facets.byStatus);
    // Many uses read by routine, the most first, each routine's uses loading when it opens; the reader may ask either way.
    state.grouped = state.grouping === "routine" || (state.grouping === null && page.nextAfter !== null);
    renderGrouping(page.nextAfter !== null || state.grouped);
    for (const id of ["direct", "ambiguous", "more"]) document.getElementById(id)!.classList.toggle("by-routine", state.grouped);
    const groups = document.getElementById("usesGroups")!;
    groups.hidden = !state.grouped;
    if (state.grouped) {
      await showUsageGroups(groups, query, usesContext());
      await linkQuery();
      return;
    }
  }
  const direct = page.rows.filter(r => !r.viaCandidate);
  const ambiguous = page.rows.filter(r => r.viaCandidate);
  if (direct.length) document.querySelector("#direct > p.muted")?.remove();
  state.direct!.append(direct);
  state.ambiguous!.append(ambiguous);
  if (ambiguous.length) document.getElementById("ambiguous")!.hidden = false;
  // Without filters the summary line already says there is no direct use; one side can still be empty while the other is not.
  const otherSide = state.side !== null && sideCount(page, "OUTSIDE") + sideCount(page, "INSIDE") > 0;
  if (reset && direct.length === 0 && (filtered || otherSide)) {
    document.getElementById("direct")!.insertAdjacentHTML("afterbegin", `<p class="muted">${esc(t("usage.noDirect"))}</p>`);
  }
  await linkQuery();
  state.after = page.nextAfter;
  document.getElementById("more")!.hidden = page.nextAfter === null;
}

/**
 * The summary line and the section count give the listed total; with members, implementations or views in scope
 * ([scoped]) it is more than the entity's own uses, which the line keeps beside it, and so it is with filters, which
 * list fewer. With the switch, the section counts both sides.
 */
function showTotals(page: OccurrencePage, scoped: boolean, filtered: boolean) {
  const bothSides = state.side ? sideCount(page, "OUTSIDE") + sideCount(page, "INSIDE") : page.total;
  const listed = t("usage.listed", { count: page.total });
  let line: string;
  if (filtered) line = t(scoped ? "usage.scopedFiltered" : "usage.filtered", { listed, own: state.own });
  else if (scoped) line = t("usage.scoped", { listed, own: state.own });
  else line = t("usage.own", { own: state.own });
  document.getElementById("total")!.textContent = line;
  totalShown(bothSides);
  // The header's count is a fact about the object: the total of the first, unfiltered load, kept while filters change;
  // a package or a type names both numbers.
  if (!headerCounted) {
    document.getElementById("ent-uses")!.textContent = state.side && bothSides > 0
      ? t("usage.sides", { count: bothSides, outside: sideCount(page, "OUTSIDE") })
      : t("search.usages", { count: bothSides });
    headerCounted = true;
  }
}

/**
 * "Open in Uses" with the filters chosen. The query has no filter for spec and body or for uses through views: it
 * covers the entity and, with members, its contents.
 */
async function linkQuery() {
  const open = document.getElementById("openQuery") as HTMLAnchorElement;
  try {
    const roles = state.roles.size ? [...state.roles] : usageRoles(await loadCodes());
    open.href = queryHref({
      entity: key, inside: state.children ? "true" : "", roles: roles.join(","), statuses: [...state.statuses].join(",")
    });
    open.title = t(state.children ? "query.open.withContents" : "query.open.entityOnly");
  } catch (e) {
    // Without the code lists the link cannot name the default roles: it shows why instead.
    open.removeAttribute("href");
    open.textContent = t("error.message", { error: errorMessage(e) });
  }
}

document.getElementById("usage")!.addEventListener("click", e => {
  if ((e.target as HTMLElement).id === "clear") {
    e.preventDefault();
    state.roles.clear();
    state.statuses.clear();
    void showUsages(true);
    return;
  }
  const grouping = (e.target as Element).closest<HTMLElement>("button[data-grouping]");
  if (grouping) {
    state.grouping = grouping.dataset.grouping as "routine" | "list";
    void showUsages(true);
    return;
  }
  const side = (e.target as Element).closest<HTMLElement>("button[data-side]");
  if (side) {
    if (side.dataset.side !== state.side) {
      state.side = side.dataset.side as Side;
      void showUsages(true);
    }
    return;
  }
  const chip = (e.target as Element).closest<HTMLElement>(".chip");
  if (!chip) return;
  if (chip.dataset.scope) state[chip.dataset.scope as ScopeName] = !state[chip.dataset.scope as ScopeName];
  for (const [attribute, set] of [["role", state.roles], ["status", state.statuses]] satisfies [string, Set<string>][]) {
    const value = chip.dataset[attribute];
    if (value) set.has(value) ? set.delete(value) : set.add(value);
  }
  void showUsages(true);
});
document.getElementById("more")!.addEventListener("click", () => showUsages(false));

/** Told the total of the uses each time the filters change it. */
let totalShown: (count: number) => void = () => {};

/** Prepares the section for [entity], [direct] uses of its own; [onTotal] is told each total listed. */
export function setupUsages(entity: EntityDetail, direct: number, onTotal: (count: number) => void) {
  totalShown = onTotal;
  const u = entity.usage;
  document.getElementById("usage")!.hidden = false;
  void showReach(document.getElementById("usesReach")!, entity.key);
  document.querySelector("#usage > .sec-line")!.textContent = t(usageLineKey(entity.kind));
  // Under the total too: the list below may not be every use.
  const usesGap = document.getElementById("usesGap")!;
  const gapKey = usesGapKey(entity.usesIncomplete);
  usesGap.hidden = gapKey === null;
  usesGap.textContent = gapKey === null ? "" : t(gapKey);

  state.own = u.asCandidate > 0
    ? t("usage.summary", { direct: t("usage.direct", { count: direct }), candidate: t("usage.candidate", { count: u.asCandidate }) })
    : t("usage.direct", { count: direct });

  // A parameter follows the same parameter of its routine's spec or body: its uses are on the body's side.
  state.implementations = [...SUBPROGRAM_KINDS, "PACKAGE", "PARAMETER"].includes(entity.kind);
  state.children = ["PACKAGE", "TYPE"].includes(entity.kind);
  // A package or a type lists the uses from other programs first; its own spec and body are the other side.
  state.kind = entity.kind;
  state.display = entity.display;
  state.side = ["PACKAGE", "TYPE"].includes(entity.kind) ? "OUTSIDE" : null;
  state.scopes = [
    [...SUBPROGRAM_KINDS, "PACKAGE", "PARAMETER"].includes(entity.kind) && "implementations",
    entity.children.length > 0 && "children",
    VIEWED_KINDS.includes(entity.kind) && "views"
  ].filter((scope): scope is ScopeName => Boolean(scope));
  // What the section shows first; the address may ask for other filters.
  firstFilters = currentFilters();
  applyFilters(usesFiltersOf(location.search, firstFilters, state.scopes));
  const grouping = new URLSearchParams(location.search).get("group");
  state.grouping = grouping === "routine" || grouping === "list" ? grouping : null;
}

/** The scopes the section shows first ("implementations", "children", "views"); none until the entity is shown. */
export function usesScopes() {
  return firstFilters?.scopes ?? [];
}

/** Back or forward to another address of the page: the uses follow its filters (a link to a section changes none). */
export function followUrlFilters() {
  if (!firstFilters) return;
  const wanted = usesFiltersOf(location.search, firstFilters, state.scopes);
  if (JSON.stringify(wanted) === JSON.stringify(currentFilters())) return;
  applyFilters(wanted);
  void showUsages(true);
}
