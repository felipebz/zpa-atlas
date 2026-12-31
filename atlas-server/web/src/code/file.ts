import type {Answer, FileView, FormsFile, FormsNode} from "../shared/api";
import {api, errorMessage} from "../shared/api";
import {showBanner} from "../shared/banner";
import {fillHtml, formsNameLink, kindBadgeNode, nameNodes, parseLabel} from "../shared/entity-html";
import type {OutlineEntry, Segment} from "./file-view";
import {currentEntry, outlineEntries, segmentClass, segmentsByLine} from "./file-view";
import type {FormsTreeView} from "../forms/forms";
import {renderFormsTree} from "../forms/forms";
import type {CodeUnit} from "../forms/forms-view";
import {
    codePageAsk,
    formsName,
    nodeId,
    sameUnit,
    settledCode,
    unitKindWord,
    unitNode,
    wantedCode
} from "../forms/forms-view";
import {codeHref, entityHref, getOrPut} from "../shared/html";
import {createInspector} from "./inspector";
import {setupNameFocus} from "./code-focus";
import {setPageCommands} from "../shared/goto";
import {formatNumber, initI18n, t} from "../shared/i18n";
import {fileTitleParts, setPageTitle} from "../shared/project";
import {widestLine} from "../shared/tab-width";
import {onTabWidth, tabWidth, tabWidthControl} from "../shared/tab-width-control";

// The whole of an indexed file, colored the way the analyzer reads it; every indexed name is reached by a click or
// from the keyboard and shown in the inspector beside the code: its entity, status, places and who uses it. The
// structure of the file opens from the bar above the code. A Forms module shows one piece of its code at a time (a
// trigger, a program unit's specification or body, a record group's query), numbered from 1, its objects as the
// structure, from which another opens in its place. File text only ever enters the DOM as text nodes.

const params = new URLSearchParams(location.search);
const path = params.get("path");
const wantedLine = Number(params.get("line")) || null;
/** The height of a line of code, in pixels; the stylesheet's `.file-src` line height. */
const LINE_HEIGHT = 18;

let view!: FileView;
let entries: OutlineEntry[] = [];
/** The pieces of code each occurrence covers (an occurrence over several lines has several), by occurrence index. */
const piecesOf = new Map<number, HTMLElement[]>();
const inspector = createInspector(document.getElementById("inspector")!);
const names = setupNameFocus(document.getElementById("file")!, piece => inspector.open(piece, { view, pieces: piecesOf }));

function el<K extends keyof HTMLElementTagNameMap>(tag: K, className?: string | null, text?: string | null) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined && text !== null) node.textContent = text;
  return node;
}

/** An element holding trusted HTML built by the page's own helpers (which escape every value). */
function html(markup: string, tag: "span" | "div" = "span") {
  const holder = el(tag);
  holder.innerHTML = markup;
  return holder;
}

function renderLine(number: number, text: string, segments: Segment[] | undefined) {
  const row = el("div", "ln");
  row.id = "L" + number;
  row.dataset.line = String(number);
  const anchor = el("a", "num", String(number));
  anchor.href = "#L" + number;
  // Clickable, but one per line: in the Tab order they would stand between the reader and everything after the code.
  anchor.tabIndex = -1;
  row.appendChild(anchor);
  const code = el("span", "code");
  let at = 0;
  for (const segment of segments ?? []) {
    if (segment.from > at) code.appendChild(document.createTextNode(text.slice(at, segment.from)));
    const piece = el("span", segmentClass(segment, view.occurrences), text.slice(segment.from, segment.to));
    if (segment.occurrences.length) {
      piece.dataset.o = segment.occurrences.join(",");
      piece.tabIndex = -1;
      piece.setAttribute("role", "button");
      for (const index of segment.occurrences) getOrPut(piecesOf, index, () => []).push(piece);
    }
    code.appendChild(piece);
    at = segment.to;
  }
  if (at < text.length) code.appendChild(document.createTextNode(text.slice(at)));
  row.appendChild(code);
  return row;
}

// Lines go in blocks the browser may skip laying out while they are off screen (content-visibility).
const BLOCK = 200;

/**
 * Every line box as wide as the widest line at the tab width shown, for the sticky numbers: the number column, its gap
 * and border, then the code.
 */
function fitWidth(inner: HTMLElement) {
  inner.style.minWidth = `max(100%, calc(${widestLine(view.lines, tabWidth()) + 8}ch + 24px))`;
}

/** The box of the lines shown, fitted again when the tab width changes. */
let shownLines: HTMLElement | null = null;
onTabWidth(() => { if (shownLines) fitWidth(shownLines); });

/** The lines of [view] into the page, in place of any shown before. */
function renderFile() {
  piecesOf.clear();
  const segments = segmentsByLine(view.lines, view.occurrences, view.colors);
  const source = el("div", "file-src mono");
  const inner = el("div", "file-lines");
  fitWidth(inner);
  shownLines = inner;
  for (let start = 0; start < view.lines.length; start += BLOCK) {
    const block = el("div", "block");
    block.style.containIntrinsicHeight = `auto ${Math.min(BLOCK, view.lines.length - start) * LINE_HEIGHT}px`;
    for (let i = start; i < Math.min(start + BLOCK, view.lines.length); i++) block.appendChild(renderLine(i + 1, view.lines[i], segments.get(i + 1)));
    inner.appendChild(block);
  }
  source.appendChild(inner);
  inspector.close();
  document.getElementById("file")!.replaceChildren(source);
  names.reset();
}

function highlight(line: number) {
  document.querySelectorAll(".ln.hl").forEach(n => n.classList.remove("hl"));
  const row = document.getElementById("L" + line);
  if (!row) return;
  row.classList.add("hl");
  row.scrollIntoView({ block: "center" });
}

// ---- the header ---------------------------------------------------------------------------------------------------

/** The file's path as the page's title: its folder muted, then its name. */
function fileTitle(filePath: string) {
  const { name, folder } = fileTitleParts(filePath);
  const title = el("h1", "file-title");
  if (folder) title.appendChild(el("span", "folder", folder + "/"));
  title.appendChild(el("span", "name", name));
  return title;
}

/** What the header says of the code shown, into [facts]: its lines, its parse status unless it parsed, and [tabs], the tab width. */
function codeFacts(facts: HTMLElement, code: FileView, tabs: HTMLElement) {
  facts.append(t("file.lines", { count: code.lines.length }));
  if (code.parseStatus !== "OK") {
    facts.append(" · ");
    const parse = el("span", "badge warn-badge", parseLabel(code.parseStatus));
    parse.title = code.parseStatus;
    facts.appendChild(parse);
  }
  facts.append(" · ", tabs);
}

function renderHeader() {
  const facts = el("p", "facts muted");
  codeFacts(facts, view, tabWidthControl());
  document.getElementById("header")!.replaceChildren(fileTitle(view.path), facts);
}

/** Says the code shown changed since it was indexed, or nothing when it did not. */
function showStale(stale: boolean) {
  const warning = document.getElementById("stale")!;
  warning.textContent = stale ? t("source.stale") : "";
  warning.hidden = !stale;
}

// ---- "In this file" -----------------------------------------------------------------------------------------------

/** The structure's button: what it lists, and on a file the object the reader is in. */
function labelOutline(outline: HTMLDetailsElement, label: string) {
  outline.querySelector(".outline-label")!.textContent = label;
}

// The structure closes on a click outside it and on Escape, the focus back on its button.
document.addEventListener("click", e => {
  const outline = document.getElementById("outline") as HTMLDetailsElement;
  if (outline.open && !outline.contains(e.target as Node)) outline.open = false;
});
document.addEventListener("keydown", e => {
  const outline = document.getElementById("outline") as HTMLDetailsElement;
  if (e.key !== "Escape" || !outline.open) return;
  outline.open = false;
  outline.querySelector("summary")!.focus();
});

function renderOutline() {
  const outline = document.getElementById("outline") as HTMLDetailsElement;
  entries = outlineEntries(view.objects);
  if (entries.length === 0) return;
  labelOutline(outline, t("file.structure", { count: entries.length }));
  const list = el("ol");
  entries.forEach((entry, index) => {
    const item = el("li", "d" + entry.depth);
    const go = el("a", "go");
    go.href = "#L" + entry.line;
    go.dataset.index = String(index);
    go.title = entry.entity.display;
    const name = nameNodes(entry.entity, { ...entry.shape, noBodyBadge: true });
    name.className = "name";
    go.append(kindBadgeNode(entry.entity.kind, true), name);
    if (entry.body) go.appendChild(el("span", "muted", t("entity.overload.body")));
    go.appendChild(el("span", "line muted", formatNumber(entry.line)));
    const open = el("a", "open", "↗");
    open.href = entityHref(entry.entity.key);
    open.title = t("file.openObject", { name: entry.entity.display });
    open.setAttribute("aria-label", open.title);
    item.append(go, open);
    list.appendChild(item);
  });
  outline.appendChild(list);
  outline.hidden = false;
  list.addEventListener("click", e => {
    const go = (e.target as Element).closest<HTMLAnchorElement>("a.go");
    if (!go) return;
    e.preventDefault();
    const line = entries[Number(go.dataset.index)].line;
    history.pushState(null, "", "#L" + line);
    outline.open = false;
    highlight(line);
    names.focusLine(line);
  });
  window.addEventListener("scroll", () => requestAnimationFrame(markCurrent), { passive: true });
  markCurrent();
}

/**
 * Marks the entry the reader is in: while the marked line is on screen, the entry it is in (a line link or an entry
 * moves the code there); else the entry of the line at the middle of the screen.
 */
function markCurrent() {
  const first = document.getElementById("L1");
  if (!first || entries.length === 0) return;
  const marked = document.querySelector(".ln.hl");
  const shown = marked?.getBoundingClientRect();
  const line = marked && shown && shown.bottom > 0 && shown.top < window.innerHeight
    ? Number(marked.id.slice(1))
    : Math.max(1, Math.floor((window.innerHeight / 2 - first.getBoundingClientRect().top) / LINE_HEIGHT) + 1);
  const index = currentEntry(entries, line);
  const outline = document.getElementById("outline")!;
  const previous = outline.querySelector("a.go[aria-current]");
  const next = index < 0 ? null : outline.querySelector<HTMLElement>(`a.go[data-index="${index}"]`);
  if (previous === next) return;
  previous?.removeAttribute("aria-current");
  outline.querySelector(".outline-current")!.textContent = index < 0 ? "" : entries[index].entity.name;
  if (!next) return;
  next.setAttribute("aria-current", "location");
  // The list scrolls itself to keep the mark in view; the page does not move.
  const list = outline.querySelector("ol")!;
  const box = next.getBoundingClientRect(), frame = list.getBoundingClientRect();
  if (box.top < frame.top || box.bottom > frame.bottom) list.scrollTop += box.top - frame.top - frame.height / 3;
}

// ---- a Forms module: one piece of its code beside its objects -------------------------------------------------------

/** A Forms module's page: its module file's path, its tree beside the code, and the piece of code shown (null: none yet, or the module has none). */
let forms: { path: string; tree: FormsTreeView; shown: CodeUnit | null } | null = null;
/** The tab width control of a Forms module's header, kept from one piece of code to the next. */
let formsTabs: HTMLElement | null = null;
/** How many pieces of code were asked for: only the last one asked shows. */
let asked = 0;

/** The code page of the Forms module file [filePath] showing [unit] (null: its first piece of code). */
async function formsFile(filePath: string, unit: CodeUnit | null) {
  const ask = codePageAsk(filePath, unit, "FORMS_MODULE");
  return (await api<Answer<FormsFile>>(ask.api, ask.params)).result;
}

/**
 * The header of a Forms module's page: the module file's path, the piece of code shown ([node], its kind, its own
 * name linking to its page, the half of a package), then the module, linking to its page, and what the code says of
 * its lines.
 */
function renderFormsHeader(file: FormsFile, node: FormsNode | null) {
  const parts: HTMLElement[] = [fileTitle(file.forms.path)];
  if (node !== null) {
    const unit = el("p", "file-unit");
    unit.append(kindBadgeNode(node.entity.kind), html(formsNameLink(formsName(node.entity, file.forms))));
    const word = unitKindWord(node.unitKind);
    if (word !== null) unit.appendChild(el("span", "muted", t(word)));
    parts.push(unit);
  }
  const facts = el("p", "facts muted");
  facts.appendChild(html(fillHtml("file.module", { module: formsNameLink(formsName(file.forms.module, file.forms)) })));
  if (file.code !== null) {
    facts.append(" · ");
    formsTabs ??= tabWidthControl();
    codeFacts(facts, file.code.view, formsTabs);
  }
  parts.push(facts);
  document.getElementById("header")!.replaceChildren(...parts);
}

/** The module's objects as the outline, a piece of code linking to its code page and opening in place when chosen. */
function renderFormsOutline(file: FormsFile): FormsTreeView {
  const outline = document.getElementById("outline") as HTMLDetailsElement;
  labelOutline(outline, t("forms.objects"));
  const pane = el("div", "fpane");
  outline.appendChild(pane);
  const filePath = file.forms.path;
  const tree = renderFormsTree(pane, file.tree, {
    href: unit => codeHref(filePath, unit, null),
    choose: unit => {
      history.pushState(null, "", codeHref(filePath, unit, null));
      outline.open = false;
      void openCode({ unit, line: null });
    }
  });
  outline.hidden = file.tree.groups.length === 0;
  return tree;
}

/**
 * Shows the piece of code [file] brings, asked for as [wanted]: the header, the code, its node marked and its branch
 * open, and the line asked for marked (else the top of the page); the address then names the piece shown.
 */
function showCode(file: FormsFile, wanted: { unit: CodeUnit | null; line: number | null }) {
  inspector.close();
  const code = file.code;
  const shown = code === null ? null : { key: code.key, unitKind: code.unitKind };
  forms!.shown = shown;
  const node = shown === null ? null : unitNode(file.tree, shown);
  const { name } = fileTitleParts(file.forms.path);
  setPageTitle(node !== null ? t("page.file.titleCode", { unit: node.entity.name, name }) : t("page.file.titleRoot", { name }));
  renderFormsHeader(file, node);
  showStale(code?.view.stale ?? false);
  forms!.tree.mark(shown === null ? null : nodeId(shown.key, shown.unitKind));
  if (code === null || shown === null) {
    shownLines = null;
    document.getElementById("file")!.replaceChildren(el("p", "muted", t("file.noCode")));
    return;
  }
  view = code.view;
  renderFile();
  const settled = settledCode(wanted, shown);
  if (settled !== null) history.replaceState(null, "", codeHref(file.forms.path, settled.unit, settled.line));
  const line = settled !== null ? settled.line : wanted.line;
  if (line) highlight(line);
  else window.scrollTo(0, 0);
}

/** Asks for the piece of code [wanted] names and shows it, unless another was asked for meanwhile. */
async function openCode(wanted: { unit: CodeUnit | null; line: number | null }) {
  const ask = ++asked;
  try {
    const file = await formsFile(forms!.path, wanted.unit);
    if (ask === asked) showCode(file, wanted);
  } catch (e) {
    if (ask === asked) document.getElementById("file")!.replaceChildren(el("p", "muted", t("source.unavailable", { error: errorMessage(e) })));
  }
}

// ---- the keyboard ------------------------------------------------------------------------------------------------

const gotoDialog = document.getElementById("gotoDialog") as HTMLDialogElement;

/** Asks for a line, then marks it and moves to its first name. */
function askLine() {
  const input = gotoDialog.querySelector<HTMLInputElement>("input")!;
  input.max = String(view?.lines.length ?? 1);
  input.value = "";
  gotoDialog.showModal();
}

gotoDialog.addEventListener("close", () => {
  const line = Number(gotoDialog.querySelector<HTMLInputElement>("input")!.value);
  if (gotoDialog.returnValue !== "go" || !line) return;
  history.pushState(null, "", "#L" + line);
  highlight(line);
  names.focusLine(line);
});
document.getElementById("gotoLine")!.addEventListener("click", askLine);

// "Go to…" with `>`: the line, the structure, the names.
setPageCommands(() => {
  const outline = document.getElementById("outline") as HTMLDetailsElement;
  return [
    { label: t("file.gotoLine"), keys: "g", run: askLine },
    ...(outline.hidden ? [] : [{ label: t("goto.cmd.structure"), run: () => {
      outline.open = true;
      outline.querySelector("summary")!.focus();
    } }]),
    { label: t("goto.cmd.nextName"), keys: "n", run: () => names.step(1) }
  ];
});

// `n` and `N` move to the next and previous name, `g` asks for a line; never while typing.
document.addEventListener("keydown", e => {
  if (e.ctrlKey || e.metaKey || e.altKey || gotoDialog.open || (e.target as Element).closest("input, textarea, select, [contenteditable]")) return;
  if (e.key === "n" || e.key === "N") {
    e.preventDefault();
    names.step(e.key === "n" ? 1 : -1);
  } else if (e.key === "g") {
    e.preventDefault();
    askLine();
  }
});

window.addEventListener("hashchange", () => {
  const match = /^#L(\d+)$/.exec(location.hash);
  if (match) highlight(Number(match[1]));
});
// Back and forward on a Forms module's page: the piece of code the address names, at its line; a line of the piece
// shown only marks the line.
window.addEventListener("popstate", () => {
  if (forms === null) return;
  const wanted = wantedCode(location.search, location.hash);
  if (wanted.unit !== null && forms.shown !== null && sameUnit(wanted.unit, forms.shown)) {
    if (wanted.line) highlight(wanted.line);
    return;
  }
  void openCode(wanted);
});

await (async () => {
  await initI18n();
  void showBanner();
  document.getElementById("fileKeys")!.innerHTML = t("file.keys");
  const header = document.getElementById("header")!;
  if (!path) { header.textContent = t("file.missingPath"); return; }
  const { name, folder } = fileTitleParts(path);
  setPageTitle(folder ? t("page.file.titleWith", { name, folder }) : t("page.file.titleRoot", { name }));
  // A Forms module shows one piece of its code, never its whole text: an address naming a unit asks for its module's
  // code page alone; any other asks for the file, which says when it is a module all the same (a bookmark, an old link).
  const wanted = wantedCode(location.search, location.hash);
  let file: FileView | null = null;
  let module: FormsFile | null = null;
  try {
    const ask = codePageAsk(path, wanted.unit);
    if (ask.api === "api/file") file = (await api<Answer<FileView>>(ask.api, ask.params)).result;
    if (file === null || file.kind === "FORMS_MODULE") module = await formsFile(path, wanted.unit);
  } catch (e) {
    header.textContent = t("source.unavailable", { error: errorMessage(e) });
    return;
  }
  if (module !== null) {
    forms = { path: module.forms.path, tree: renderFormsOutline(module), shown: null };
    showCode(module, wanted);
    return;
  }
  view = file!;
  renderHeader();
  showStale(view.stale);
  renderFile();
  renderOutline();
  const hash = /^#L(\d+)$/.exec(location.hash);
  const line = hash ? Number(hash[1]) : wantedLine;
  if (line) highlight(line);
})();
