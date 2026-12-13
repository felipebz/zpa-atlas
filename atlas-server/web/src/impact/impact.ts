import type {Answer, CodeAt, EntitySummary} from "../shared/api";
import {api, ApiFailure} from "../shared/api";
import type {NameOptions} from "../shared/entity-html";
import {
    entityLink,
    kindBadge,
    kindLabel,
    listNameOptions,
    nameHtml,
    originLabel,
    statusBadge
} from "../shared/entity-html";
import {entityHref, esc, lineHref, scrollTable, stackCell} from "../shared/html";
import {formatList, formatNumber, t} from "../shared/i18n";
import type {Phrase} from "./impact-words";
import {distanceText, nameShape, pathEnd, pathLine, reachPhrase, summaryPhrase, triggerNote} from "./impact-words";
import type {GroupOrder, ImpactAnswer, ImpactTab, ImpactTrigger, ImpactView, NodeGroup, TreeItem} from "./impact-model";
import {
    buildTree,
    csvText,
    groupByDepth,
    groupByOwner,
    hopOf,
    hopPlace,
    impactViewSearch,
    MAX_DEPTH,
    nodeText,
    pathCopyText,
    pathOf,
    pathSteps,
    pathText,
    readState,
    shownNodes,
    STOPS,
    viewOf
} from "./impact-model";
import {listParameterDetail, shownName, shownNameText} from "../shared/names";
import type {SignaturePart} from "../entity/signature-view";
import {overloadSignatures} from "../entity/signature-view";
import {announce, markBusy, markDone, showFailure} from "../shared/region";
import {selectTab, setupTabs} from "../shared/tabs";
import {showReach} from "../shared/answer-head";
import type {UrlChange} from "../shared/url-state";
import {onUrlChange, writeUrl} from "../shared/url-state";

// The impact of an entity, a view of its page: the whole graph, loaded once when the view first opens; its options,
// tab and filters live in the page's address beside the page's own.

const state = readState(location.search);
const options = document.getElementById("options") as HTMLFormElement;
const groupsElement = document.getElementById("groups")!;

/** Rows a group builds when it opens, and each "show more" adds. */
const ROWS_STEP = 100;
/** A tab with at most this many nodes opens every group; a larger one opens them one by one. */
const OPEN_ALL = 100;
/** Children a level of the tree shows when it opens, and each "show more" adds. */
const TREE_STEP = 50;
/** The levels of the tree open when it is drawn: the root and the first level. */
const TREE_OPEN_LEVELS = 1;
/** From this level on, a phone stops indenting and says how far the object is instead. */
const TREE_FLAT_LEVEL = 4;

interface PageState {
  view: ImpactView | null;
  /** Only the latest load fills the page. */
  generation: number;
  /** The groups of the tab shown, by their position in the page. */
  groups: number[][];
  /** For each group, how many rows it shows. */
  built: number[];
  /** The tree tab's lines by id, their level, and how many children each shows. */
  tree: { items: TreeItem[]; levels: number[]; built: number[] } | null;
}

const page: PageState = { view: null, generation: 0, groups: [], built: [], tree: null };

/** The graph loaded last: what to fetch again when the address asks for another. */
let loaded: { key: string | null; maxDepth: number; triggers: boolean } | null = null;

/** The page's address from its state: a step of its own for options applied, the current one for a tab or a filter. */
function writeState(change: UrlChange = "replace") {
  writeUrl("entity" + impactViewSearch(location.search, state), change);
}

// ---- loading ------------------------------------------------------------------------------------------------------

async function load(change: UrlChange) {
  const ran = ++page.generation;
  writeState(change);
  loaded = { key: state.key, maxDepth: state.maxDepth, triggers: state.triggers };
  const later = page.view !== null;
  (options.elements.namedItem("triggers") as HTMLInputElement).checked = state.triggers;
  (options.elements.namedItem("maxDepth") as HTMLInputElement).value = String(state.maxDepth);
  const title = document.getElementById("title")!;
  if (!page.view) title.innerHTML = `<p class="muted">${esc(t("banner.loading"))}</p>`;
  const summaryElement = document.getElementById("summary")!;
  summaryElement.innerHTML = `<p class="muted">${esc(t("banner.loading"))}</p>`;
  summaryElement.hidden = false;
  markBusy(summaryElement);
  document.getElementById("nodes")!.hidden = true;
  let answer: Answer<ImpactAnswer>;
  try {
    answer = await api<Answer<ImpactAnswer>>("api/impact/graph", { key: state.key, maxDepth: state.maxDepth, triggers: state.triggers });
  } catch (e) {
    if (ran !== page.generation) return;
    markDone(summaryElement);
    showLoadFailure(e, title, summaryElement);
    return;
  }
  if (ran !== page.generation) return;
  markDone(summaryElement);
  page.view = viewOf(answer.result);
  renderHead(page.view);
  renderSummary(page.view);
  renderNodes();
  if (later) announce(summaryElement.querySelector(".lead")?.textContent ?? summaryElement.textContent ?? "");
}

/**
 * Why the graph did not load: once, in the header before any graph is shown, in the summary over the graph shown last.
 * Too much code to walk asks for a smaller depth; any other failure can be tried again.
 */
function showLoadFailure(e: unknown, title: HTMLElement, summary: HTMLElement) {
  const smaller = Math.max(1, Math.floor(state.maxDepth / 2));
  const failure = e instanceof ApiFailure ? e.body : {};
  const target = document.createElement("p");
  if (failure.timeout) target.textContent = t("impact.timeout", { depth: smaller });
  else if (failure.tooLarge) target.textContent = t("impact.tooLarge", { count: failure.nodes ?? 0, limit: failure.limit ?? 0, depth: smaller });
  else showFailure(target, e, () => { void load("replace"); });
  if (page.view) summary.replaceChildren(target);
  else {
    title.replaceChildren(target);
    summary.hidden = true;
  }
}

/** The head of the view: what it lists, and where the walk starts from, in words (the entity's page names the entity). */
function renderHead(view: ImpactView) {
  const entity = view.entity;
  document.getElementById("title")!.innerHTML = `<p class="impact-what">${esc(t("impact.what"))}</p>`;
  // The spec and the body are two items of the list, so that it reads with one "and", before its last item.
  const parts = [kindLabel(entity.kind), ...view.included.flatMap(scope =>
    scope === "IMPLEMENTATIONS" ? [t("impact.from.SPEC"), t("impact.from.BODY")] : [t("impact.from." + scope)])];
  const included = document.getElementById("included")!;
  included.textContent = t("impact.startsFrom", { list: formatList(parts) });
  included.title = view.included.join(", ");
}

// ---- the summary --------------------------------------------------------------------------------------------------

function countLink(count: number, data: string, title?: string) {
  return `<a href="#" class="count" ${data}${title ? ` title="${esc(title)}"` : ""}>${esc(formatNumber(count))}</a>`;
}

/** [phrase] as HTML: its text escaped, the values named in [html] replaced by their HTML (links). */
function phraseHtml(phrase: Phrase, html: Record<string, string>) {
  const names = Object.keys(html);
  let text = esc(t(phrase.key, { ...phrase.params, ...Object.fromEntries(names.map((name, i) => [name, `\u0001${i}\u0001`])) }));
  names.forEach((name, i) => { text = text.replace(`\u0001${i}\u0001`, html[name]); });
  return text;
}

/**
 * The summary in words: how many objects may be affected and how many for certain, how far they are, the count at
 * each distance, and how many end in each way. Every count filters the list below; codes are in the tooltips.
 */
function renderSummary(view: ImpactView) {
  const summary = document.getElementById("summary")!;
  if (view.nodes.length === 0) {
    // "Nothing uses it" is where what the index may have missed matters most.
    summary.innerHTML = `<p>${esc(t("impact.empty"))}</p><div class="impact-reach"></div>`;
    void showReach(summary.querySelector<HTMLElement>(".impact-reach")!, state.key);
    return;
  }
  const total = summaryPhrase(view.nodes.length, view.certain);
  const reach = reachPhrase(view.levels);
  const stops = view.stops.map(stop =>
    `<li title="${esc(stop.value)}">${countLink(stop.count, `data-stop="${esc(stop.value)}"`)} ${esc(t("impact.stop." + stop.value, { count: stop.count }))}</li>`);
  summary.innerHTML =
    `<p class="lead">${phraseHtml(total, {
      total: countLink(view.nodes.length, 'data-show="all"'),
      certain: countLink(view.certain, "data-certain", t("impact.certainHint"))
    })}</p>` +
    `<p>${esc(t(reach.key, reach.params))}</p>` +
    `<p class="levels muted"><span>${esc(t("impact.levels"))}</span> ` +
    view.levels.map((count, i) => `<span class="level">${esc(distanceText(t, i + 1))}: ${countLink(count, `data-depth="${i + 1}"`)}</span>`).join(" ") +
    `</p><ul class="stops">${stops.join("")}</ul><div class="impact-reach"></div>`;
  void showReach(summary.querySelector<HTMLElement>(".impact-reach")!, state.key);
}

document.getElementById("summary")!.addEventListener("click", e => {
  const link = (e.target as Element).closest<HTMLElement>("a.count");
  if (!link) return;
  e.preventDefault();
  const { stop, depth } = link.dataset;
  state.tab = stop === "ENTRY_POINT" ? "entries" : "all";
  state.stop = stop && stop !== "ENTRY_POINT" ? stop : null;
  state.depth = depth ? Number(depth) : null;
  state.certain = link.dataset.certain !== undefined;
  writeState();
  renderNodes();
  document.getElementById("nodes")!.scrollIntoView({ block: "start" });
});

// ---- the tabs and their groups ------------------------------------------------------------------------------------

function renderNodes() {
  const view = page.view!;
  const nodes = document.getElementById("nodes")!;
  nodes.hidden = view.nodes.length === 0;
  if (nodes.hidden) return;
  const entries = view.stops.find(stop => stop.value === "ENTRY_POINT")?.count ?? 0;
  for (const tab of nodes.querySelectorAll<HTMLButtonElement>("[data-tab]")) {
    tab.textContent = tab.dataset.tab === "entries" ? t("impact.tab.entries", { count: entries })
      : t(tab.dataset.tab === "tree" ? "impact.tab.tree" : "impact.tab.all", { count: view.nodes.length });
  }
  selectTab(nodes.querySelector<HTMLElement>(".tabs")!, "tab", state.tab);
  renderToolbar(view);
  renderGroups(view);
}

/** The groups of the tab shown, as its filters leave them, and the count shown in the toolbar. */
function renderGroups(view: ImpactView) {
  const shown = shownNodes(view, state);
  document.querySelector("#toolbar .impact-shown")!.textContent = t("impact.shown", { count: shown.length });
  closePath(false);
  page.tree = null;
  if (state.tab === "tree") {
    renderTree(view);
    return;
  }
  const groups = state.tab === "entries" ? groupByOwner(view, shown, state.order) : groupByDepth(view, shown);
  page.groups = groups.map(group => group.nodes);
  page.built = groups.map(() => 0);
  if (shown.length === 0) {
    groupsElement.innerHTML = `<p class="muted">${esc(t(state.tab === "entries" ? "impact.noEntries" : "impact.noneShown"))}</p>`;
    return;
  }
  const open = shown.length <= OPEN_ALL;
  // A bar against the largest group, as the groups of "Used by" read.
  const largest = Math.max(...groups.map(group => group.nodes.length));
  groupsElement.innerHTML = groups.map((group, i) => {
    const label = "depth" in group ? esc(distanceText(t, group.depth)) : groupLabel(group);
    const width = Math.max(2, Math.round(100 * group.nodes.length / largest));
    return `<details class="ngroup" data-group="${i}"${open ? " open" : ""}><summary><span class="ngroup-name">${label}</span>` +
      `<span class="ugroup-bar" aria-hidden="true"><i data-bar-width="${width}"></i></span><span class="grp-n">${esc(formatNumber(group.nodes.length))}</span></summary>` +
      `<div class="rows"></div></details>`;
  }).join("");
  if (open) for (const details of groupsElement.querySelectorAll<HTMLDetailsElement>("details.ngroup")) buildRows(details);
}

function groupLabel(group: NodeGroup) {
  if (group.files) return esc(t("impact.group.files"));
  if (group.owner) return `${nameHtml(group.owner, { ...nameShape(group.owner), noBodyBadge: true })} <span class="muted ngroup-kind">${esc(kindLabel(group.owner.kind))}</span>`;
  return esc(t("impact.group.schema", { schema: group.schema ?? t("entity.schemaUnknown") }));
}

function renderToolbar(view: ImpactView) {
  const toolbar = document.getElementById("toolbar")!;
  // Typing in it redraws the groups alone: the field keeps the focus.
  const find = state.tab === "tree" ? "" : `<input type="search" class="filter impact-find" name="find" value="${esc(state.find)}" ` +
    `placeholder="${esc(t("impact.find"))}" aria-label="${esc(t("impact.find"))}">`;
  let filters = "";
  if (state.tab === "entries") {
    const order = (value: GroupOrder) => `<button type="button" data-order="${value}" aria-pressed="${state.order === value}">${esc(t("impact.order." + value))}</button>`;
    filters = `<span class="seg" role="group" aria-label="${esc(t("impact.order"))}">${order("count")}${order("name")}${order("depth")}</span>`;
  }
  if (state.tab === "all") {
    const present = new Set(view.nodes.map(node => node.stop));
    const stopOptions = STOPS.filter(stop => present.has(stop))
      .map(stop => `<option value="${stop}"${state.stop === stop ? " selected" : ""}>${esc(t("impact.stopWord." + stop))}</option>`).join("");
    filters = `<label class="field">${esc(t("impact.filter.stop"))} <select name="stop"><option value="">${esc(t("impact.filter.any"))}</option>${stopOptions}</select></label>` +
      `<label class="check"><input type="checkbox" name="certain"${state.certain ? " checked" : ""}> ${esc(t("impact.filter.certain"))}</label>` +
      (state.depth !== null
        ? `<button type="button" class="chip on" data-clear="depth" aria-label="${esc(t("filters.remove", { filter: distanceText(t, state.depth) }))}">` +
          `${esc(distanceText(t, state.depth))} ×</button>` : "");
  }
  if (state.tab === "tree") {
    filters = `<p class="tree-about muted">${esc(t("impact.tree.about"))}</p>` +
      `<button type="button" data-tree="open">${esc(t("impact.tree.openAll"))}</button> <button type="button" data-tree="close">${esc(t("impact.tree.closeAll"))}</button>`;
  }
  toolbar.innerHTML = `${find}${filters}<span class="muted impact-shown"></span> <button type="button" data-csv>${esc(t("impact.csv"))}</button>`;
}

document.getElementById("nodes")!.addEventListener("click", e => {
  const target = e.target as Element;
  if (target.closest("[data-clear=depth]")) {
    state.depth = null;
    writeState();
    renderNodes();
    return;
  }
  const order = target.closest<HTMLElement>("button[data-order]");
  if (order) {
    state.order = order.dataset.order as GroupOrder;
    for (const button of document.querySelectorAll("#toolbar button[data-order]")) button.setAttribute("aria-pressed", String(button === order));
    writeState();
    renderGroups(page.view!);
    return;
  }
  const all = target.closest<HTMLElement>("[data-tree]");
  if (all) {
    openTree(all.dataset.tree === "open");
    return;
  }
  const moreTree = target.closest<HTMLButtonElement>("button.more-tree");
  if (moreTree) {
    buildChildren(Number(moreTree.dataset.more));
    return;
  }
  if (target.closest("[data-csv]")) {
    downloadCsv();
    return;
  }
  const why = target.closest<HTMLButtonElement>("button.why");
  if (why) {
    const index = Number(why.closest("tr")!.dataset.node);
    if (pathShown === index) closePath(true);
    else showPath(index);
    return;
  }
  const more = target.closest<HTMLButtonElement>("button.more-rows");
  if (more) buildRows(more.closest<HTMLDetailsElement>("details.ngroup")!);
});

setupTabs(document.querySelector<HTMLElement>("#nodes .tabs")!, "tab", value => {
  state.tab = (["all", "tree"].includes(value) ? value : "entries") as ImpactTab;
  writeState();
  renderNodes();
});

document.getElementById("toolbar")!.addEventListener("input", e => {
  const input = e.target as HTMLInputElement;
  if (input.name !== "find") return;
  state.find = input.value.trim();
  writeState();
  renderGroups(page.view!);
});

document.getElementById("toolbar")!.addEventListener("change", e => {
  const input = e.target as HTMLInputElement;
  if (input.name === "find") return;
  if (input.name === "stop") state.stop = input.value || null;
  if (input.name === "certain") state.certain = input.checked;
  writeState();
  renderNodes();
});

// A folded group builds its rows the first time it opens, and so does a level of the tree.
groupsElement.addEventListener("toggle", e => {
  const details = e.target as HTMLDetailsElement;
  if (details.matches("details.tnode")) {
    const id = Number(details.dataset.item);
    if (details.open && page.tree && page.tree.built[id] === 0) buildChildren(id);
    return;
  }
  if (details.matches("details.ngroup") && details.open && page.built[Number(details.dataset.group)] === 0) buildRows(details);
}, true);

// ---- rows ---------------------------------------------------------------------------------------------------------

/** Adds the next rows of [details]'s group, with "show more" while some are left. */
function buildRows(details: HTMLDetailsElement) {
  const group = Number(details.dataset.group);
  const nodes = page.groups[group];
  const from = page.built[group];
  const to = Math.min(nodes.length, from + ROWS_STEP);
  page.built[group] = to;
  const holder = details.querySelector(".rows")!;
  holder.querySelector("button.more-rows")?.remove();
  // Names short: without the schema, or the package the entry points tab groups them under; overloads of the group
  // told apart.
  const graph = page.view!;
  const entities = nodes.map(index => graph.nodes[index].entity).filter((e): e is number => e !== null).map(e => graph.entities[e]);
  const detail = listNameOptions(entities);
  const naming = (entity: EntitySummary, owner: number | null): NameOptions =>
    ({ ...detail(entity), ...nameShape(entity, state.tab === "entries" && owner !== null ? graph.entities[owner] : null) });
  const rows = nodes.slice(from, to).map(index => rowHtml(index, naming)).join("");
  let body = holder.querySelector("tbody");
  if (!body) {
    const stop = state.tab === "all" ? `<th>${esc(t("impact.head.stop"))}</th>` : "";
    // Fixed column widths, so the tables of every group line up.
    // The kind's square and the notes go with the name: the list keeps its width for the names.
    const columns = `<colgroup><col class="c-name"><col class="c-depth">${state.tab === "all" ? '<col class="c-stop">' : ""}<col class="c-why"></colgroup>`;
    holder.innerHTML = scrollTable(`${columns}<thead><tr><th>${esc(t("impact.column.name"))}</th>` +
      `<th>${esc(t("impact.head.distance"))}</th>${stop}<th></th></tr></thead><tbody></tbody>`,
      state.tab === "all" ? "impact with-stop stack" : "impact stack");
    body = holder.querySelector("tbody")!;
  }
  body.insertAdjacentHTML("beforeend", rows);
  if (to < nodes.length) {
    holder.insertAdjacentHTML("beforeend", `<button type="button" class="more-rows">${esc(t("impact.more", { count: nodes.length - to }))}</button>`);
  }
}

function nodeNameHtml(view: ImpactView, index: number, options?: NameOptions) {
  const node = view.nodes[index];
  if (node.entity !== null) return entityLink(view.entities[node.entity], options);
  const path = view.paths[node.path!];
  return `<a class="mono" href="${lineHref(path, node.firstLine!)}">${esc(path)}</a>`;
}

/** Where a hop's use is ([pathLine]): its line, linked; a use Forms makes without code, on no line, marked as such. */
function hopAtHtml(words: { path: string; line: number | null; code: CodeAt | null; place: string }) {
  return words.line === null
    ? `<span class="badge implicit" title="${esc(words.path)}">${esc(words.place)}</span>`
    : `<a href="${lineHref(words.path, words.line, words.code)}" title="${esc(words.path)}">${esc(words.place)}</a>`;
}

/** A trigger's note as the CSV writes it: its codes and the table's full name, for tools. */
function triggerText(trigger: ImpactTrigger) {
  const events = trigger.events.map(event =>
    [event.timing.replace("_", " "), event.level, event.event + (event.column ? " OF " + event.column.name : "")].filter(Boolean).join(" "));
  return t("impact.trigger", { table: trigger.table?.display ?? "—", events: events.join(", ") || "—" });
}

function rowHtml(index: number, naming: (entity: EntitySummary, owner: number | null) => NameOptions) {
  const view = page.view!;
  const node = view.nodes[index];
  const entity = node.entity !== null ? view.entities[node.entity] : null;
  const notes: string[] = [];
  // How sure the path is, before the name: ✔ every step resolved, ◐ one is not.
  const sure = node.certain
    ? `<span class="sure" role="img" aria-label="${esc(t("impact.certainMark"))}" title="${esc(t("impact.certainMark"))}">✔</span>`
    : `<span class="unsure" role="img" aria-label="${esc(t("impact.notCertainHint"))}" title="${esc(t("impact.notCertainHint"))}">◐</span>`;
  if (node.trigger) notes.push(esc(triggerNote(t, node.trigger)));
  if (node.uses !== null) notes.push(esc(t("impact.fileUses", { count: node.uses })));
  const stop = state.tab === "all" ? `<td title="${esc(node.stop)}">${esc(t("impact.stopWord." + node.stop))}</td>` : "";
  const kind = node.kind === "FILE" ? `<span class="badge">${esc(t("impact.kind.FILE"))}</span>` : kindBadge(node.kind, true);
  return `<tr data-node="${index}"><td class="grow">${sure} ${kind} ${nodeNameHtml(view, index, entity ? naming(entity, node.owner) : undefined)}` +
    `${notes.length ? `<div class="node-notes muted">${notes.join(" · ")}</div>` : ""}</td>` +
    `${stackCell(esc(distanceText(t, node.depth)))}${stop}` +
    `<td><button type="button" class="why" aria-controls="impactPath" aria-expanded="false">${esc(t("impact.path.open"))}</button></td></tr>`;
}

// ---- the path of a node ------------------------------------------------------------------------------------------

/** The node whose path the panel shows; null while it is closed. */
let pathShown: number | null = null;
const pathPanel = document.getElementById("impactPath")!;

/**
 * Shows the path of node [index] in the panel beside the list (under it on a narrower screen): one line per step back
 * to the object the page starts from: the short name, then "line 7" linking the file (its path in the tooltip), the
 * status in words and what the step fires; and "Copy path", the steps as text for a
 * ticket. The panel stays open while the arrows move from row to row.
 */
function showPath(index: number) {
  const view = page.view!;
  const { hops, target } = pathOf(view, index);
  // Overloads of one name often follow each other on a path: each shows as much of its parameters as tells it apart,
  // and two overloads of one routine on the path show every parameter, those that tell them apart in bold.
  const named = [...hops.map(hop => pathLine(t, view, hop).entity).filter((e): e is EntitySummary => e !== null), target];
  const detail = listParameterDetail(named);
  const shape = (entity: EntitySummary) => ({ ...nameShape(entity), parameters: detail(entity) });
  const signatures = overloadsOnPath(named);
  const nameOf = (entity: EntitySummary) => {
    const parts = signatures.get(entity.key);
    if (!parts) return entityLink(entity, shape(entity));
    const name = shownName(entity.display, entity.name, nameShape(entity)).qualifier + entity.name;
    return `<a class="mono" href="${entityHref(entity.key)}" title="${esc(entity.display)}">${esc(name)}</a>` +
      `<span class="mono hop-sig">(${parts.map(p => p.differs ? `<b>${esc(p.text)}</b>` : esc(p.text)).join(", ")})</span>`;
  };
  const lines = hops.map((hop, i) => {
    const line = pathLine(t, view, hop);
    const name = line.entity ? nameOf(line.entity) : `<span class="mono">${esc(line.name)}</span>`;
    // The file is in the line's tooltip: the panel names the code, not where it is stored.
    const notes = [hopAtHtml(line)];
    if (line.fires) notes.push(esc(line.fires));
    if (line.status) notes.push(statusBadge(hop.status));
    return `<li${i === 0 ? ' class="entry"' : ""}><div class="hop-name">${name}</div><div class="hop-at">${notes.join(" · ")}</div></li>`;
  });
  lines.push(`<li class="target"><div class="hop-name">${nameOf(target)}</div><div class="hop-at muted">${esc(pathEnd(t, view, target))}</div></li>`);
  const first = hops.length > 0 ? pathLine(t, view, hops[0]) : null;
  const open = first && first.line !== null
    ? `<a class="button" href="${lineHref(first.path, first.line, first.code)}">${esc(t("impact.path.openFile"))}</a>` : "";
  pathPanel.className = "inspector impact-path";
  pathPanel.setAttribute("role", "complementary");
  pathPanel.setAttribute("aria-labelledby", "impactPath-title");
  pathPanel.innerHTML = `<div class="insp-head"><h2 class="insp-title" id="impactPath-title">${esc(t("impact.path.panel"))}</h2>` +
    `<button type="button" class="insp-close" aria-label="${esc(t("inspector.close"))}" title="${esc(t("inspector.close"))}">×</button></div>` +
    `<div class="insp-body" aria-live="polite"><p class="muted hop-about">${esc(t("impact.path.title"))}</p><ol class="hops">${lines.join("")}</ol>` +
    `<div class="actions"><button type="button" class="copy-path">${esc(t("impact.path.copy"))}</button>${open}</div>` +
    `<p class="muted insp-keys">${esc(t("impact.path.overloads"))}<br>${esc(t("impact.path.keys"))}</p></div>`;
  pathPanel.hidden = false;
  pathShown = index;
  for (const row of groupsElement.querySelectorAll<HTMLElement>("tr[data-node]")) {
    const on = Number(row.dataset.node) === index;
    row.classList.toggle("on", on);
    row.querySelector("button.why")?.setAttribute("aria-expanded", String(on));
  }
}

/**
 * The parameters of the routines that appear on a path with another overload of theirs ([named], the path's entities):
 * by key, each parameter with its type, those that tell it from the other overloads marked.
 */
function overloadsOnPath(named: EntitySummary[]) {
  const byRoutine = new Map<string, EntitySummary[]>();
  for (const entity of named) {
    const routine = entity.key.replace(/\(.*$/s, "");
    const list = byRoutine.get(routine) ?? [];
    if (!list.some(e => e.key === entity.key)) list.push(entity);
    byRoutine.set(routine, list);
  }
  const signatures = new Map<string, SignaturePart[]>();
  for (const list of byRoutine.values()) {
    if (list.length < 2) continue;
    overloadSignatures(list.map(e => e.display), list[0].name).forEach((parts, i) => signatures.set(list[i].key, parts));
  }
  return signatures;
}

/** Closes the panel; [refocus] gives the focus back to the button of the row it showed. */
function closePath(refocus: boolean) {
  if (pathShown === null) return;
  const row = groupsElement.querySelector<HTMLElement>(`tr[data-node="${pathShown}"]`);
  row?.classList.remove("on");
  row?.querySelector("button.why")?.setAttribute("aria-expanded", "false");
  pathShown = null;
  pathPanel.hidden = true;
  if (refocus) row?.querySelector<HTMLElement>("button.why")?.focus();
}

pathPanel.addEventListener("click", async e => {
  const target = e.target as Element;
  if (target.closest(".insp-close")) {
    closePath(true);
    return;
  }
  const copy = target.closest<HTMLButtonElement>("button.copy-path");
  if (!copy || pathShown === null) return;
  const view = page.view!;
  const steps = pathSteps(view, pathShown, events => t("impact.fires", { events }), originLabel("FORMS_IMPLICIT"));
  const text = pathCopyText(t("impact.path.copyTitle", { from: nodeText(view, pathShown), to: view.entity.display }), steps);
  try {
    await navigator.clipboard.writeText(text);
    copy.textContent = t("entity.copied");
    setTimeout(() => { copy.textContent = t("impact.path.copy"); }, 1500);
  } catch {
    prompt(t("impact.path.copy"), text);
  }
});

// The arrows move from row to row (the rows built so far, every group's), the panel following while it is open;
// Escape closes it.
groupsElement.addEventListener("keydown", e => {
  const why = (e.target as Element).closest<HTMLButtonElement>("button.why");
  if (!why || (e.key !== "ArrowDown" && e.key !== "ArrowUp")) return;
  const buttons = [...groupsElement.querySelectorAll<HTMLButtonElement>("button.why")].filter(b => b.offsetParent !== null);
  const next = buttons[buttons.indexOf(why) + (e.key === "ArrowDown" ? 1 : -1)];
  if (!next) return;
  e.preventDefault();
  next.focus();
  next.scrollIntoView({ block: "nearest" });
  if (pathShown !== null) showPath(Number(next.closest("tr")!.dataset.node));
});
document.addEventListener("keydown", e => {
  if (e.key === "Escape" && pathShown !== null && !document.querySelector("dialog[open]")) {
    e.preventDefault();
    closePath(true);
  }
});

// ---- the tree ----------------------------------------------------------------------------------------------------

/**
 * The tree tab: the object the page starts from, the parts of it the first steps use, and each object under the one it
 * was first reached through. Levels are built when they first open.
 */
function renderTree(view: ImpactView) {
  const named = view.nodes.map(node => node.entity !== null ? view.entities[node.entity] : null);
  const detail = listNameOptions(named.filter((e): e is EntitySummary => e !== null));
  treeNaming = (entity: EntitySummary) => ({ ...detail(entity), ...nameShape(entity) });
  const root = buildTree(view, index => named[index] ? shownNameText(named[index]!, nameShape(named[index]!)) : view.paths[view.nodes[index].path!]);
  page.tree = { items: [], levels: [], built: [] };
  groupsElement.innerHTML = `<ul class="tree">${treeItemHtml(root, 0)}</ul>`;
  buildChildren(0);
}

let treeNaming: (entity: EntitySummary) => NameOptions = entity => nameShape(entity);

/** One line of the tree, as a list item; a line with children is a `<details>` the whole line opens. */
function treeItemHtml(item: TreeItem, level: number) {
  const tree = page.tree!;
  const id = tree.items.length;
  tree.items.push(item);
  tree.levels.push(level);
  tree.built.push(0);
  const line = treeLineHtml(item, level);
  if (!item.children.length) return `<li data-level="${level}"><div class="tree-line">${line}</div></li>`;
  const open = level <= TREE_OPEN_LEVELS ? " open" : "";
  return `<li data-level="${level}"><details class="tnode" data-item="${id}"${open}><summary class="tree-line">${line}</summary>` +
    `<ul data-children="${id}"></ul></details></li>`;
}

/**
 * A line: the kind square and the short name; for an object, "line N" linking the file at the use, the status of an
 * unresolved step, "not certain" when an earlier step was not resolved, what a trigger step fires; how many objects
 * sit below. On a phone, a deep line says how far the object is, since it is no longer indented.
 */
function treeLineHtml(item: TreeItem, level: number) {
  const view = page.view!;
  const below = item.below ? ` <span class="muted">· ${esc(t("impact.tree.below", { count: item.below }))}</span>` : "";
  if (item.node === null) {
    const entity = item.part !== null ? view.entities[item.part] : view.entity;
    const within = item.part !== null && entity.display.startsWith(view.entity.display + ".") ? view.entity : null;
    return `${kindBadge(entity.kind, true)} ${entityLink(entity, nameShape(entity, within))}${below}`;
  }
  const node = view.nodes[item.node];
  const hop = hopOf(view, item.node);
  const words = pathLine(t, view, hop);
  const name = node.entity !== null
    ? `${kindBadge(node.kind, true)} ${entityLink(view.entities[node.entity], treeNaming(view.entities[node.entity]))}`
    : `<span class="badge">${esc(t("impact.kind.FILE"))}</span> ${nodeNameHtml(view, item.node)}`;
  const notes = [hopAtHtml(words)];
  if (words.status) notes.push(statusBadge(hop.status));
  else if (!node.certain) notes.push(`<span class="badge uncertain" title="${esc(t("impact.notCertainHint"))}">${esc(t("impact.notCertain"))}</span>`);
  if (words.fires) notes.push(esc(words.fires));
  if (item.loop) notes.push(`<span class="muted">${esc(t("impact.tree.loop"))}</span>`);
  const steps = level >= TREE_FLAT_LEVEL ? ` <span class="steps muted">· ${esc(distanceText(t, node.depth))}</span>` : "";
  return `${name} <span class="muted">·</span> ${notes.join(" ")}${below}${steps}`;
}

/** Adds the next children of line [id], with "show N more" while some are left. */
function buildChildren(id: number) {
  const tree = page.tree!;
  const item = tree.items[id];
  const list = groupsElement.querySelector<HTMLUListElement>(`ul[data-children="${id}"]`);
  if (!list) return;
  const from = tree.built[id];
  const to = Math.min(item.children.length, from + TREE_STEP);
  tree.built[id] = to;
  list.querySelector(":scope > li.more")?.remove();
  const html = item.children.slice(from, to).map(child => treeItemHtml(child, tree.levels[id] + 1)).join("");
  list.insertAdjacentHTML("beforeend", html);
  if (to < item.children.length) {
    list.insertAdjacentHTML("beforeend", `<li class="more"><button type="button" class="more-tree" data-more="${id}">` +
      `${esc(t("impact.more", { count: item.children.length - to }))}</button></li>`);
  }
  // A line drawn open (the first levels) builds its own children too.
  const end = tree.items.length;
  for (let next = end - (to - from); next < end; next++) {
    if (tree.levels[next] <= TREE_OPEN_LEVELS && tree.items[next].children.length && tree.built[next] === 0) buildChildren(next);
  }
}

/** "Open all" opens every level, building each once; "Close all" folds all but the root. */
function openTree(open: boolean) {
  if (!page.tree) return;
  for (;;) {
    const folded = [...groupsElement.querySelectorAll<HTMLDetailsElement>("details.tnode")].filter(d => d.open !== open && (open || d.dataset.item !== "0"));
    if (!folded.length) return;
    for (const details of folded) {
      const id = Number(details.dataset.item);
      if (open && page.tree.built[id] === 0) buildChildren(id);
      details.open = open;
    }
    if (!open) return;
  }
}

// ---- CSV ----------------------------------------------------------------------------------------------------------

/** The rows the tab shows, every group whole, as a CSV file the browser downloads. */
function downloadCsv() {
  const view = page.view!;
  const shown = shownNodes(view, state);
  const fires = (events: string) => t("impact.fires", { events });
  const header = [t("impact.column.name"), t("impact.column.key"), t("impact.column.kind"), t("impact.column.depth"), t("impact.column.stop"),
    t("impact.column.certain"), t("impact.column.trigger"), t("impact.column.file"), t("impact.column.line"), t("impact.column.unit"), t("impact.column.path")];
  const groupOf = new Map<number, string>();
  if (state.tab === "entries") {
    header.unshift(t("impact.column.group"));
    for (const group of groupByOwner(view, shown)) {
      const label = group.files ? t("impact.group.files") : group.owner?.display ?? t("impact.group.schema", { schema: group.schema ?? t("entity.schemaUnknown") });
      for (const index of group.nodes) groupOf.set(index, label);
    }
  }
  const order = state.tab === "entries" ? [...groupOf.keys()] : shown;
  const rows = order.map(index => {
    const node = view.nodes[index];
    // Where the node uses what reached it: inside Forms code, the unit and its own line.
    const place = hopPlace(hopOf(view, index));
    const row = [nodeText(view, index), node.entity !== null ? view.entities[node.entity].key : "",
      node.kind === "FILE" ? t("impact.kind.FILE") : kindLabel(node.kind), node.depth, t("impact.stopShort." + node.stop),
      t(node.certain ? "impact.yes" : "impact.no"), node.trigger ? triggerText(node.trigger) : "", place.file, place.line, place.unit,
      pathText(view, index, fires, originLabel("FORMS_IMPLICIT"))];
    if (state.tab === "entries") row.unshift(groupOf.get(index)!);
    return row;
  });
  const blob = new Blob(["\uFEFF" + csvText([header, ...rows])], { type: "text/csv;charset=utf-8" });
  const link = document.createElement("a");
  link.href = URL.createObjectURL(blob);
  link.download = `impact-${view.entity.name}-${state.tab === "entries" ? "entry-points" : "nodes"}.csv`;
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 0);
}

// ---- the options --------------------------------------------------------------------------------------------------

options.addEventListener("submit", e => {
  e.preventDefault();
  const depth = (options.elements.namedItem("maxDepth") as HTMLInputElement).valueAsNumber;
  state.maxDepth = Number.isInteger(depth) ? Math.min(MAX_DEPTH, Math.max(1, depth)) : state.maxDepth;
  state.triggers = (options.elements.namedItem("triggers") as HTMLInputElement).checked;
  void load("push");
});

// Back or forward to another address of the page: another graph is fetched, another tab or filter only drawn.
onUrlChange(() => {
  // Before the view first opens there is no graph to follow the address.
  if (!loaded) return;
  Object.assign(state, readState(location.search));
  if (!state.key) return;
  if (loaded?.key !== state.key || loaded.maxDepth !== state.maxDepth || loaded.triggers !== state.triggers) void load("replace");
  else if (page.view) renderNodes();
});
options.addEventListener("change", e => {
  if ((e.target as HTMLInputElement).name === "triggers") options.requestSubmit();
});

/** Opens the view: the graph loads the first time, as the address says; later it stays as the reader left it. */
export function openImpact() {
  if (loaded || !state.key) return;
  void load("replace");
}
