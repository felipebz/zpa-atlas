import type {Answer, EntityDetail, EntitySummary} from "../shared/api";
import {api, ApiFailure, errorMessage} from "../shared/api";
import {showBanner} from "../shared/banner";
import {loadCodes} from "../shared/codes";
import {entityLink, formsNameLink, relationLabel} from "../shared/entity-html";
import {showFormsTree} from "../forms/forms";
import {firstUnit, FORMS_TREE_KINDS, formsName} from "../forms/forms-view";
import {entityHref, esc, fileHref} from "../shared/html";
import {formatNumber, initI18n, t} from "../shared/i18n";
import {placesTotal} from "./places-view";
import {displayParts} from "../shared/names";
import {currentProject, setPageTitle} from "../shared/project";
import {browserStorage, recordOpened} from "../shared/recent";
import {setupUseRows} from "../uses/uses";
import type {UrlChange} from "../shared/url-state";
import {onUrlChange, withParams, writeUrl} from "../shared/url-state";
import type {EntityView} from "./entity-views";
import {chosenView, firstView, LOOKED_UP_KINDS, READ_WRITTEN_KINDS, SOURCE_KINDS, VIEWS, viewSearch} from "./entity-views";
import {selectTab, setupTabs} from "../shared/tabs";
import {openImpact} from "../impact/impact";
import {codeHalves} from "./code-view";
import {showEntityCode, stepCodeName} from "./entity-code";
import type {Command} from "../shared/goto";
import {setPageCommands} from "../shared/goto";
import {key, linkList, SUBPROGRAM_KINDS} from "./entity-shared";
import {documentationHtml, headerHtml, setupDocFolds} from "./entity-header";
import {
    contentsSections,
    formsDataHtml,
    formsGlobalHtml,
    keysHtml,
    parametersHtml,
    referencedByHtml,
    triggersHtml
} from "./entity-overview";
import {followUrlFilters, setupUsages, showUsages, usesScopes} from "./entity-usages";
import {showReadsWrites} from "./entity-reads";
import {loadValues} from "./entity-values";
import {loadSources, loadWritten} from "./entity-written";
import {setupPlaces} from "./entity-places";
import {openLookups, setupLookups} from "./entity-lookups";
import {setupDependencies} from "./entity-dependencies";
import {DEPENDENCY_KINDS} from "./dependencies-view";

setupUseRows();

function renderEntity(entity: EntityDetail) {
  setPageTitle(t("page.entity.titleWith", { name: formsName(entity, entity.forms).label }));
  recordOpened(browserStorage(), currentProject(), entity);
  const set = (id: string, html: string) => { document.getElementById(id)!.innerHTML = html; };
  const direct = entity.usage.byStatus.reduce((n, c) => n + c.count, 0);
  set("header", headerHtml(entity, direct));
  const documentation = document.getElementById("documentation")!;
  documentation.innerHTML = documentationHtml(entity.documentation);
  setupDocFolds(documentation);
  const params = SUBPROGRAM_KINDS.includes(entity.kind) ? displayParts(entity.display, entity.name).params ?? [] : null;
  set("parameters", params === null ? "" : parametersHtml(entity, params));
  // A subprogram's parameters are in its parameter table, not repeated under its contents; a Forms module's, block's
  // or item's objects are in its tree.
  const tree = FORMS_TREE_KINDS.includes(entity.kind);
  const members = params !== null ? entity.children.filter(m => m.entity.kind !== "PARAMETER")
    : tree ? entity.children.filter(m => !m.entity.kind.startsWith("FORMS_")) : entity.children;
  const contents = contentsSections(members, entity.forms);
  set("contents", contents);
  // The objects of a Forms module, block or item; a module's file then leads to its first piece of code.
  if (tree) {
    void showFormsTree(document.getElementById("forms")!, entity.key).then(shown => {
      const file = document.getElementById("formsFile") as HTMLAnchorElement | null;
      const unit = shown && firstUnit(shown);
      if (file && unit && entity.forms) file.href = fileHref(entity.forms.path, unit);
    });
  }
  // What a Forms data block or item makes Forms query and write with no code.
  set("formsData", formsDataHtml(entity));
  // A Forms global, used in many modules: each one, its file, how often it sets and reads the global.
  set("formsGlobal", entity.formsGlobal?.length ? formsGlobalHtml(entity.key, entity.formsGlobal) : "");
  // Inside its module a Forms object is named by its own name, the full path as the tooltip.
  const inModule = (e: EntitySummary) => entity.forms !== null && e.key.startsWith(entity.forms.module.key + "/");
  set("relations", linkList(t("entity.relations"), t("entity.relations.line"), entity.relations.map(r =>
    `<span title="${esc(r.kind)}">${esc(relationLabel(r.kind))}</span> ${r.direction === "OUT" ? "→" : "←"} ` +
    (inModule(r.entity) ? formsNameLink(formsName(r.entity, entity.forms)) : entityLink(r.entity)))));
  // A trigger lists its events; a relation or a column, the triggers that fire on it.
  const own = entity.kind === "TRIGGER";
  set("triggers", triggersHtml(entity, own));
  // A view's base relations, and the views over a relation: both from the SQL reads of the view queries.
  set("viewReads", linkList(t("entity.reads"), t("entity.reads.line"), entity.reads.map(e => entityLink(e))));
  set("views", linkList(t("entity.views"), t("entity.views.line"), entity.views.map(e => entityLink(e))));
  // A view column's sources, and the view columns computed from a column: one hop of the stored lineage.
  set("baseColumns", linkList(t("entity.baseColumns"), t("entity.baseColumns.line"), entity.baseColumns.map(e => entityLink(e))));
  set("viewColumns", linkList(t("entity.viewColumns"), t("entity.viewColumns.line"), entity.viewColumns.map(e => entityLink(e))));
  // A function: the columns whose value it returns. What a value is written to lists its source columns on a view of its own.
  const written = SOURCE_KINDS.has(entity.kind);
  if (!written) set("receives", linkList(t("receives.title"), t("receives.line"), entity.receives.map(e => entityLink(e))));
  // The dictionary's keys: a relation's own and those referencing it; a column's, those it is in and those referencing it.
  const column = entity.kind === "COLUMN" ? entity.key : null;
  set("keys", keysHtml(entity, column));
  set("referencedBy", referencedByHtml(entity, column));
  // What a duplicate key breaks: the lookups by the primary key, counted; their view lists them, on any columns.
  const lookedUp = LOOKED_UP_KINDS.has(entity.kind);
  if (lookedUp) {
    setupLookups(entity, count => {
      counts.lookups = count;
      renderTabs();
    });
  }
  setupUsages(entity, direct, count => {
    counts.uses = count;
    renderTabs();
  });
  // What its code uses outside it, for an entity that holds code: counted on its tab by the entities listed.
  const depends = DEPENDENCY_KINDS.has(entity.kind);
  if (depends) {
    setupDependencies(count => {
      counts.depends = count;
      renderTabs();
    });
  }

  // What a parameter is passed and what a column is written: the same groups, from different rows.
  const valuesTitle = entity.kind === "PARAMETER" ? "values.title.passed" : entity.kind === "COLUMN" ? "values.title.written" : null;
  if (valuesTitle) void loadValues(valuesTitle);
  // Where a column's value is read into in PL/SQL, compared with the column's size: the places where it lands alone
  // count for the section, those where it is one part of a concatenation join the list when the reader asks.
  const placeCount = entity.kind === "COLUMN" ? placesTotal(entity.placesByClass) : 0;
  const joinedCount = entity.kind === "COLUMN" ? entity.concatenatedPlaces : 0;
  if (placeCount + joinedCount > 0) {
    setupPlaces(placeCount === 0, () => {
      offerView("size");
      // A link to the places followed them into the view where they now are.
      if (currentView === "flow" && location.hash === "#places") showView("size", "replace");
    });
  }
  if (written) void loadSources();
  if (entity.kind === "COLUMN") void loadWritten();

  // A column's places sit with where its value goes until their first page says the column has a size to compare.
  if (placeCount + joinedCount > 0) document.getElementById("view-flow")!.append(document.getElementById("places")!);
  const overview = [...document.getElementById("view-overview")!.children].some(section => section.innerHTML.trim() !== "");
  offered = [
    ...(overview || tree ? ["overview" as const] : []),
    "uses",
    ...(depends ? ["depends" as const] : []),
    ...(codeHalves(entity).length > 0 ? ["code" as const] : []),
    ...(READ_WRITTEN_KINDS.has(entity.kind) || valuesTitle ? ["reads" as const] : []),
    ...(written ? ["flow" as const] : []),
    ...(lookedUp ? ["lookups" as const] : []),
    "impact"
  ];
  counts.uses = direct;
  counts.size = placeCount;
  firstOffered = firstView(entity.kind, offered, direct);
  shownEntity = entity;
  showView(chosenView(location.search, offered, firstOffered, sectionView(location.hash)), "replace");
  followSection();
}

/** The views the entity has, the one it opens on, the one shown, and the counts their tabs show. */
let offered: EntityView[] = [];
let firstOffered: EntityView = "uses";
let currentView: EntityView = "uses";
const counts: Partial<Record<EntityView, number>> = {};

/** The view a section is in (`#places`), for a link to it; null for none. */
function sectionView(hash: string): EntityView | null {
  const section = hash.length > 1 ? document.getElementById(decodeURIComponent(hash.slice(1))) : null;
  return (section?.closest<HTMLElement>(".ent-view")?.dataset.view as EntityView | undefined) ?? null;
}

/** The tabs of the views offered, the one shown selected; none when there is one view only. */
function renderTabs() {
  const tabs = document.getElementById("tabs")!;
  const focused = tabs.contains(document.activeElement);
  tabs.hidden = offered.length < 2;
  tabs.innerHTML = offered.map(view => {
    const count = counts[view] === undefined ? "" : ` <span class="count">${esc(formatNumber(counts[view]))}</span>`;
    return `<button type="button" role="tab" data-view="${view}" id="tab-${view}" aria-controls="view-${view}">${esc(t("view." + view))}${count}</button>`;
  }).join("");
  selectTab(tabs, "view", currentView);
  if (focused) document.getElementById("tab-" + currentView)!.focus();
}

/**
 * Shows [view], the others hidden, its tab selected and the address naming it ([change]); the impact loads the first
 * time it is shown, and so do the reads and writes.
 */
function showView(view: EntityView, change: UrlChange) {
  currentView = view;
  for (const panel of document.querySelectorAll<HTMLElement>(".ent-view")) {
    panel.hidden = panel.dataset.view !== view;
    panel.setAttribute("aria-labelledby", "tab-" + panel.dataset.view);
  }
  renderTabs();
  writeUrl(location.pathname + viewSearch(location.search, view, firstOffered) + location.hash, change);
  if (view === "impact") openImpact();
  if (view === "lookups") openLookups();
  if (view === "reads") void showReadsWrites(usesScopes());
  keepView(view);
  if (view === "code" && !codeOpened && shownEntity) {
    codeOpened = true;
    void showEntityCode(document.getElementById("code")!, shownEntity, new URLSearchParams(location.search).get("half"),
      half => writeUrl(location.pathname + withParams(location.search, { half }) + location.hash, "replace"));
  }
}

/** The entity shown, for its code, and whether its code has been read. */
let shownEntity: EntityDetail | null = null;
let codeOpened = false;
let pressedG = 0;

/**
 * The page's keys: `g` then `c`, `u` or `i` opens the code, the uses or the impact; in the code, `n` and `N` move to
 * the next and previous name, `s` and `b` show the spec and the body, `o` the whole of the object the code is in.
 */
document.addEventListener("keydown", e => {
  if (e.ctrlKey || e.metaKey || e.altKey || (e.target as Element).closest("input, textarea, select, [contenteditable]")) return;
  if (e.key === "g") { pressedG = Date.now(); return; }
  const jump: Record<string, EntityView> = { c: "code", u: "uses", i: "impact" };
  if (jump[e.key] && Date.now() - pressedG < 1000 && offered.includes(jump[e.key])) {
    pressedG = 0;
    showView(jump[e.key], "push");
    document.getElementById("tab-" + jump[e.key])?.focus();
    return;
  }
  if (currentView !== "code") return;
  if (e.key === "n" || e.key === "N") {
    e.preventDefault();
    stepCodeName(e.key === "n" ? 1 : -1);
    return;
  }
  const keyed: Record<string, string> = { s: '#code button[data-half="spec"]', b: '#code button[data-half="body"]', o: "#code a.code-whole" };
  if (keyed[e.key]) document.querySelector<HTMLElement>(keyed[e.key])?.click();
});

/** Offers [view] once what it holds is known (the size, from the first page of the places). */
function offerView(view: EntityView) {
  if (!offered.includes(view)) offered.splice(VIEWS.filter(v => offered.includes(v) || v === view).indexOf(view), 0, view);
  renderTabs();
}

setupTabs(document.getElementById("tabs")!, "view", value => showView(value as EntityView, "replace"));

/** The keys that show a view from anywhere on the page. */
const VIEW_KEYS: Partial<Record<EntityView, string>> = { code: "g c", uses: "g u", impact: "g i" };

// "Go to…" with `>`: the views of the page, the code's own keys while it shows, and the header's actions.
setPageCommands(() => {
  const click = (selector: string) => () => document.querySelector<HTMLElement>(selector)?.click();
  const code: Command[] = currentView !== "code" ? [] : [
    { label: t("goto.cmd.nextName"), keys: "n", run: () => stepCodeName(1) },
    ...(document.querySelector('#code button[data-half="spec"]') ? [{ label: t("goto.cmd.spec"), keys: "s", run: click('#code button[data-half="spec"]') },
      { label: t("goto.cmd.body"), keys: "b", run: click('#code button[data-half="body"]') }] : []),
    ...(document.querySelector("#code a.code-whole") ? [{ label: t("goto.cmd.whole"), keys: "o", run: click("#code a.code-whole") }] : [])
  ];
  return [
    ...offered.map(view => ({ label: t("goto.cmd.view", { view: t("view." + view) }), keys: VIEW_KEYS[view], run: () => {
      showView(view, "push");
      document.getElementById("tab-" + view)?.focus();
    } })),
    ...code,
    { label: t("entity.copyKey"), run: click("#header button.copy") },
    { label: t("entity.openUses"), run: click("#openQuery") }
  ];
});

/**
 * A link to a section (`#places`) is followed once that section has loaded, and kept in view while what is above it
 * loads, until the reader scrolls or presses a key.
 */
function followSection() {
  let wanted = location.hash.length > 1 ? document.getElementById(decodeURIComponent(location.hash.slice(1))) : null;
  if (!wanted?.closest(".ent-view")) return;
  const stop = () => { wanted = null; };
  for (const type of ["wheel", "touchstart", "keydown", "mousedown"]) addEventListener(type, stop, { once: true, passive: true });
  new ResizeObserver(() => {
    if (wanted && wanted.offsetHeight > 0) wanted.scrollIntoView();
  }).observe(document.getElementById("content")!);
}

document.getElementById("header")!.addEventListener("click", async e => {
  const button = (e.target as Element).closest<HTMLButtonElement>("button.copy");
  if (!button) return;
  if (!navigator.clipboard) {
    prompt(t("entity.copyKey"), key);
    return;
  }
  try {
    await navigator.clipboard.writeText(key);
  } catch {
    prompt(t("entity.copyKey"), key);
    return;
  }
  button.textContent = t("entity.copied");
  setTimeout(() => { button.textContent = t("entity.copyKey"); }, 1500);
});

/** The overload switcher's links open the other overload on the view shown. */
function keepView(view: EntityView) {
  for (const link of document.querySelectorAll<HTMLAnchorElement>("details.overloads a[data-key]")) {
    link.href = entityHref(link.dataset.key!) + (view === firstOffered ? "" : "&view=" + view);
  }
}

// Back or forward to another address of the page: the view and the uses follow it.
onUrlChange(() => {
  if (offered.length === 0) return;
  const view = chosenView(location.search, offered, firstOffered, null);
  if (view !== currentView) showView(view, "replace");
  followUrlFilters();
});

await (async () => {
  await initI18n();
  void showBanner();
  if (!key) {
    setPageTitle(t("page.entity.titleMissing"));
    document.getElementById("header")!.textContent = t("entity.missingKey");
    return;
  }
  // The roles "open in query" names by default come from the code lists, read beside the entity.
  loadCodes().catch(() => {});
  const header = document.getElementById("header")!;
  header.setAttribute("aria-busy", "true");
  header.textContent = t("banner.loading");
  try {
    const answer = await api<Answer<EntityDetail>>("api/entity", { key });
    renderEntity(answer.result);
  } catch (e) {
    setPageTitle(t(e instanceof ApiFailure && e.status === 404 ? "page.entity.titleFailed" : "page.entity.titleError"));
    header.innerHTML = `<p role="alert">${esc(t("error.message", { error: errorMessage(e) }))}</p>`;
    return;
  } finally {
    header.removeAttribute("aria-busy");
  }
  await showUsages(true);
})();
