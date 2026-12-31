import type {Answer, FileParse, SearchHit, SearchPage} from "./api";
import {api, errorMessage} from "./api";
import type {NameOptions} from "./entity-html";
import {kindBadge, listNameOptions, nameHtml} from "./entity-html";
import type {PaletteMode} from "./goto-choice";
import {commandMatches, enterAction, firstOrObjects, paletteMode} from "./goto-choice";
import {entityHref, esc, fileHref, langSuffix, qualifierHtml} from "./html";
import {density, setDensity, setTheme, theme} from "./prefs";
import {t} from "./i18n";
import {groupHits, shownName} from "./names";
import {currentProject} from "./project";
import {browserStorage, openedLast} from "./recent";

// "Go to…": a dialog with one field, opened from the top bar's button, Ctrl+K (⌘K on a Mac) or `/` outside a text
// field. A name lists the objects it starts, as the search results read them; with an empty field, the objects opened
// last. `/text` looks for a text in the code, `file:` (or `arquivo:`) lists the files whose path holds it, `>` the
// commands of the page and of every page. Enter does the chosen one, Shift+Enter opens the Objects page with the text,
// Esc closes and gives the focus back.

/** The most hits the dialog asks for: a spec and its body count twice, so fewer rows show. */
const SUGGESTIONS = 20;

interface Item {
  href: string;
  html: string;
  /** The "see all results" line: no entity of its own. */
  all?: boolean;
  /** A command: what it does, in place of opening [href]. */
  run?: () => void;
}

/** A command of the dialog: its words, the keys that do the same on the page when there are some, and what it does. */
export interface Command {
  label: string;
  keys?: string;
  run: () => void;
}

/** The commands the page shows, asked again each time the list opens (a page's commands change with what it shows). */
let pageCommands: () => Command[] = () => [];

/** Gives the dialog the commands of the page shown. */
export function setPageCommands(commands: () => Command[]) {
  pageCommands = commands;
}

/** The commands of every page: where to go, and how the pages look. */
function globalCommands(): Command[] {
  const go = (href: string) => () => location.assign(href);
  const lang = langSuffix().replace(/^&/, "?");
  const shown = theme();
  return [
    ...(["system", "light", "dark"] as const).filter(choice => choice !== shown)
      .map(choice => ({ label: t("goto.cmd.theme", { theme: t("prefs.theme." + choice) }), run: () => setTheme(choice) })),
    { label: t(density() === "compact" ? "goto.cmd.comfortable" : "goto.cmd.compact"), run: () => setDensity(density() === "compact" ? "comfortable" : "compact") },
    { label: t("goto.cmd.uses"), run: go("query" + lang) },
    { label: t("goto.cmd.code"), run: go("text" + lang) },
    { label: t("goto.cmd.coverage"), run: go("coverage" + lang) }
  ];
}

let dialog: HTMLDialogElement | null = null;
let input: HTMLInputElement;
let list: HTMLUListElement;
let items: Item[] = [];
let active = 0;
let asked = 0;
let timer: number | undefined;
/** The text the list on screen was made for: "" for the objects opened last, null before any list. */
let listedFor: string | null = null;
/** The suggestions asked for the last text, shared by the list and by an Enter pressed before they came in. */
let fetched: { q: string; hits: Promise<SearchHit[]> } | null = null;
/** Counts the Enters that wait for suggestions: a later one, or closing the dialog, drops an earlier one. */
let entering = 0;
let opener: HTMLElement | null = null;

/** Wires the top bar's button and the keys that open the dialog. */
export function setupGoto() {
  const button = document.querySelector<HTMLButtonElement>("header.top .goto");
  if (!button) return;
  const mac = /Mac|iPhone|iPad/.test(navigator.platform || navigator.userAgent);
  button.querySelector("kbd")!.textContent = mac ? "⌘K" : "Ctrl K";
  button.setAttribute("aria-keyshortcuts", mac ? "Meta+K" : "Control+K");
  button.addEventListener("click", () => openGoto());
  document.addEventListener("keydown", e => {
    if ((e.ctrlKey || e.metaKey) && !e.altKey && !e.shiftKey && e.key.toLowerCase() === "k") {
      e.preventDefault();
      if (dialog?.open) dialog.close();
      else openGoto();
    } else if (e.key === "/" && !e.ctrlKey && !e.metaKey && !e.altKey && !typing(e.target) && !dialog?.open) {
      e.preventDefault();
      openGoto();
    }
  });
}

/** Whether [target] takes typed text, where `/` is a character and not a shortcut. */
function typing(target: EventTarget | null) {
  return target instanceof HTMLElement && (target.isContentEditable || target.closest("input, textarea, select") !== null);
}

function build() {
  const d = document.createElement("dialog");
  d.className = "goto-dialog";
  d.setAttribute("aria-label", t("goto.label"));
  d.innerHTML = `<input type="text" role="combobox" aria-autocomplete="list" aria-expanded="true" aria-controls="goto-list"
      autocomplete="off" spellcheck="false" placeholder="${esc(t("goto.placeholder"))}" aria-label="${esc(t("goto.label"))}">
    <ul id="goto-list" role="listbox" aria-label="${esc(t("goto.label"))}"></ul>
    <div class="foot"><span>${esc(t("goto.keys"))}</span><span>${esc(t("goto.close"))}</span></div>`;
  document.body.append(d);
  input = d.querySelector("input")!;
  list = d.querySelector("ul")!;
  input.addEventListener("input", () => fill());
  input.addEventListener("keydown", key);
  list.addEventListener("click", e => {
    const li = (e.target as Element).closest<HTMLElement>("li[data-index]");
    if (li) choose(items[Number(li.dataset.index)]);
  });
  // A click on the backdrop lands on the dialog itself.
  d.addEventListener("click", e => { if (e.target === d) d.close(); });
  d.addEventListener("close", () => { clearTimeout(timer); asked++; entering++; opener?.focus(); });
  return d;
}

/** Opens the dialog with an empty field, remembering where the focus was. */
export function openGoto() {
  dialog ??= build();
  opener = document.activeElement instanceof HTMLElement && document.activeElement !== document.body ? document.activeElement : null;
  input.value = "";
  fill();
  dialog.showModal();
  input.focus();
}

function key(e: KeyboardEvent) {
  if (e.key === "ArrowDown" || e.key === "ArrowUp") {
    e.preventDefault();
    if (items.length) mark(Math.min(Math.max(active + (e.key === "ArrowDown" ? 1 : -1), 0), items.length - 1));
  } else if (e.key === "Enter") {
    e.preventDefault();
    const q = input.value.trim();
    const { mode, rest } = paletteMode(q);
    if (e.shiftKey) {
      if (mode === "objects" && rest) go(objectsHref(rest));
      return;
    }
    if (mode !== "objects") {
      // The other lists are made for the text in the field, or are coming: Enter does the chosen entry once it is there.
      if (listedFor === q && items[active]) choose(items[active]);
      return;
    }
    const action = enterAction(rest, { text: listedFor === q ? rest : null, hrefs: items.map(item => item.href), active });
    if (action && "open" in action) go(action.open);
    else if (action) void enterWhenListed(action.wait);
  }
}

/** Opens the first suggestion of [q], or the Objects page with it, once its suggestions are in. */
async function enterWhenListed(q: string) {
  const enter = ++entering;
  // Without suggestions the Objects page asks again, and says why when it fails too.
  const groups = groupHits(await hitsFor(q).catch(() => []));
  if (enter !== entering || !dialog?.open) return;
  go(firstOrObjects(groups.map(g => entityHref((g.spec ?? g.body)!.key)), objectsHref(q)));
}

/** The suggestions of [q]: the ones already asked for, or a new request; a failed request is asked again next time. */
function hitsFor(q: string) {
  if (fetched?.q !== q) {
    const hits = api<Answer<SearchPage>>("api/entities", { q, limit: SUGGESTIONS }).then(answer => answer.result.rows);
    hits.catch(() => { if (fetched?.hits === hits) fetched = null; });
    fetched = { q, hits };
  }
  return fetched.hits;
}

/** The Objects page searching [q], keeping the language. */
function objectsHref(q: string) {
  const params = new URLSearchParams({ q });
  const lang = new URLSearchParams(location.search).get("lang");
  if (lang) params.set("lang", lang);
  return "./?" + params;
}

function go(href: string) {
  opener = null;
  dialog?.close();
  location.assign(href);
}

/** Does [item]: runs a command (the focus back where it was), or opens its place. */
function choose(item: Item) {
  if (!item.run) {
    go(item.href);
    return;
  }
  dialog?.close();
  item.run();
}

/** The line that looks for [text] in the code. */
function codeItem(text: string): Item {
  return { href: textHref(text), html: `<span class="goto-all">${esc(t("goto.inCode", { q: text }))}</span>`, all: true };
}

function textHref(text: string) {
  return `text?text=${encodeURIComponent(text)}${langSuffix()}`;
}

/** An entry of the list: its kind as a square, its short name, and the program it sits in. */
function rowHtml(entity: { key: string; kind: string; display: string; name: string; external: boolean }, options: NameOptions | undefined, bodyOnly: boolean) {
  const container = shownName(entity.display, entity.name, options).qualifier.replace(/\.$/, "");
  return `${kindBadge(entity.kind, true)}<span class="goto-text"><span class="goto-name">${nameHtml(entity, { ...options, relative: true, noBadge: !bodyOnly })}</span>` +
    ` <span class="goto-in">${qualifierHtml(container)}</span></span>`;
}

function fill() {
  clearTimeout(timer);
  const typed = input.value.trim();
  const { mode, rest: q } = paletteMode(typed);
  const ask = ++asked;
  if (mode !== "objects") {
    fillMode(mode, q, typed, ask);
    return;
  }
  if (!q) {
    const recent = openedLast(browserStorage(), currentProject());
    const options = listNameOptions(recent.map(o => ({ ...o, external: false })));
    items = recent.map(o => ({ href: entityHref(o.key), html: rowHtml({ ...o, external: false }, options({ ...o, external: false }), /@BODY(#\d+)?$/.test(o.key)) }));
    render("", recent.length ? `<li class="goto-head" role="presentation">${esc(t("home.recent"))}</li>` : "");
    return;
  }
  timer = window.setTimeout(async () => {
    let hits: SearchHit[];
    try {
      hits = await hitsFor(q);
    } catch (e) {
      if (ask !== asked) return;
      items = [{ href: objectsHref(q), html: `<span class="goto-all">${esc(t("goto.all", { q }))}</span>`, all: true }];
      render(q, `<li class="goto-none goto-error" role="alert">${esc(t("error.message", { error: errorMessage(e) }))}</li>`);
      return;
    }
    if (ask !== asked) return;
    const groups = groupHits(hits);
    const options = listNameOptions(groups.map(g => (g.spec ?? g.body)!));
    items = groups.map(g => {
      const h = (g.spec ?? g.body)!;
      return { href: entityHref(h.key), html: rowHtml(h, options(h), g.spec === null) };
    });
    items.push(
      { href: objectsHref(q), html: `<span class="goto-all">${esc(t("goto.all", { q }))}</span>`, all: true },
      // The search is by the start of a name: a name inside another one, or a text, is in the code.
      codeItem(q)
    );
    render(typed, groups.length ? "" : `<li class="goto-none" role="presentation">${esc(t("goto.none", { q }))}</li>`);
  }, 150);
}

/** The list of the other modes: the line that looks in the code, the files of a path, or the commands. */
function fillMode(mode: Exclude<PaletteMode, "objects">, q: string, typed: string, ask: number) {
  if (mode === "code") {
    items = q ? [codeItem(q)] : [];
    render(typed, q ? "" : `<li class="goto-none" role="presentation">${esc(t("goto.codeHint"))}</li>`);
    return;
  }
  if (mode === "commands") {
    items = [...pageCommands(), ...globalCommands()].filter(c => commandMatches(c.label, q)).map(c => ({
      href: "", run: c.run,
      html: `<span class="goto-text"><span class="goto-name">${esc(c.label)}</span></span>${c.keys ? `<kbd>${esc(c.keys)}</kbd>` : ""}`
    }));
    render(typed, items.length ? "" : `<li class="goto-none" role="presentation">${esc(t("goto.noCommand"))}</li>`);
    return;
  }
  if (!q) {
    items = [];
    render(typed, `<li class="goto-none" role="presentation">${esc(t("goto.fileHint"))}</li>`);
    return;
  }
  timer = window.setTimeout(async () => {
    let files: FileParse[];
    try {
      files = (await api<Answer<FileParse[]>>("api/files", { text: q, limit: SUGGESTIONS })).result;
    } catch (e) {
      if (ask !== asked) return;
      items = [];
      render(typed, `<li class="goto-none goto-error" role="alert">${esc(t("error.message", { error: errorMessage(e) }))}</li>`);
      return;
    }
    if (ask !== asked) return;
    items = files.map(f => {
      const slash = f.path.lastIndexOf("/");
      return {
        href: fileHref(f.path),
        html: `<span class="goto-text"><span class="goto-name mono">${esc(f.path.slice(slash + 1))}</span> <span class="goto-in mono">${esc(f.path.slice(0, slash + 1))}</span></span>`
      };
    });
    render(typed, files.length ? "" : `<li class="goto-none" role="presentation">${esc(t("goto.noFile", { q }))}</li>`);
  }, 150);
}

/** Shows [items], listed for the text [text], after [head]. */
function render(text: string, head: string) {
  listedFor = text;
  list.innerHTML = head + items.map((item, i) =>
    `<li role="option" id="goto-${i}" data-index="${i}"${item.all ? ' class="all"' : ""}>${item.html}</li>`).join("");
  mark(0);
}

function mark(index: number) {
  active = index;
  list.querySelectorAll<HTMLElement>("li[data-index]").forEach(li => li.setAttribute("aria-selected", String(Number(li.dataset.index) === index)));
  if (items.length) {
    input.setAttribute("aria-activedescendant", "goto-" + index);
    document.getElementById("goto-" + index)?.scrollIntoView({ block: "nearest" });
  } else {
    input.removeAttribute("aria-activedescendant");
  }
}
