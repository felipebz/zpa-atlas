import type {Answer, RunAnswer, RunStamp, RunSummary, SourceSnippet} from "./api";
import {api, errorMessage} from "./api";
import {appendPieces} from "../code/code-line";
import {shownLine} from "../code/text-search";
import type {UseMark} from "../uses/uses-view";
import {setupGoto} from "./goto";
import {nextTheme, setTheme, theme} from "./prefs";
import {unitLines} from "../forms/forms-view";
import {coverageHref, esc} from "./html";
import "./bar-sizes";
import {formatDate, formatShortDate, t, withDates} from "./i18n";
import type {ProjectList} from "./project";
import {
    baseUrl,
    currentProject,
    currentProjectTitle,
    langQuery,
    otherProjectHref,
    projectLabel,
    projectTitle,
    stateMark,
    toBase
} from "./project";
import {signInState} from "./session";
import {setProjectTabWidth} from "./tab-width-control";

/**
 * Fills the top bar: the current page, "Go to…", the theme switch, the index date with its panel, the parse note with its panel
 * when files failed or were recovered, and on a project's page its picker and tab title (call it after `initI18n` filled
 * the title); returns the run summary, or null when the index is unavailable.
 */
export async function showBanner() {
  const date = document.querySelector<HTMLButtonElement>("header.top .run")!;
  markCurrentPage();
  trackBarHeight();
  setupGoto();
  setupThemeSwitch(date);
  const project = currentProject();
  if (project) {
    document.title = projectTitle(currentProjectTitle(), document.title);
    void showProject(project);
  }
  void showUser(date);
  try {
    const answer = await api<RunAnswer>("api/run");
    setProjectTabWidth(answer.tabWidth);
    date.textContent = formatShortDate(answer.run.finishedAt);
    date.title = t("banner.date", { date: formatDate(answer.run.finishedAt) });
    date.setAttribute("aria-label", date.title);
    panel(date, indexPanelHtml(answer.run, answer.result));
    if (answer.result.parseProblemTotal > 0) showParseNote(date, answer.result);
    if (answer.run.metadataOrigin === null) showNoDictionary();
    return answer.result;
  } catch (e) {
    date.textContent = t("banner.unavailable", { error: errorMessage(e) });
    date.disabled = true;
    return null;
  }
}

/** What the index holds and where its names were checked: for whoever wants to know, off the pages people use. */
function indexPanelHtml(run: RunStamp, summary: RunSummary) {
  const sum = (counts: { count: number }[]) => counts.reduce((n, c) => n + c.count, 0);
  return `<b>${esc(t("banner.index"))}</b>
    <div>${esc(t("banner.date", { date: formatDate(run.finishedAt) }))}</div>
    <div>${esc(t("home.files", { count: sum(summary.filesByParseStatus) }))} · ${esc(t("home.occurrences", { count: sum(summary.occurrencesByStatus) }))}</div>
    <div>${esc(t("banner.schema", { schema: run.compilationSchema ?? t("banner.none") }))}</div>
    <div>${esc(t("banner.metadata", { metadata: run.metadataOrigin === null ? t("banner.none") : withDates(run.metadataOrigin) }))}</div>
    <div><a href="${coverageHref()}">${esc(t("coverage.title"))}</a></div>`;
}

/** After the date: one short item for the files whose parse failed or was recovered, leading to their list. */
function showParseNote(date: HTMLElement, summary: RunSummary) {
  const total = summary.parseProblemTotal;
  const note = document.createElement("a");
  note.className = "parse-note";
  note.href = coverageHref("#parse");
  note.title = t("banner.parse", { count: total }) + ". " + t("banner.parseHint");
  note.setAttribute("aria-label", note.title);
  note.innerHTML = `<span class="long">${esc(t("banner.parse", { count: total }))}</span><span class="short" aria-hidden="true">${esc(t("banner.parseShort", { count: total }))}</span>`;
  date.after(note);
}

/** Under the bar, on every page of an index without the Oracle dictionary: what its answers are made of. */
function showNoDictionary() {
  const band = document.createElement("p");
  band.className = "warn no-dictionary";
  band.innerHTML = `${esc(t("banner.noDictionary"))} <a href="${coverageHref()}">${esc(t("coverage.title"))}</a>`;
  document.querySelector("header.top")!.after(band);
}

/** Fills the top bar of a page at the base path, which belongs to no project: the theme switch and who is signed in. */
export function showBaseBar() {
  const push = document.querySelector<HTMLElement>("header.top .push")!;
  setupThemeSwitch(push);
  const theme = push.previousElementSibling as HTMLElement;
  push.remove();
  void showUser(theme);
}

/** A panel under the top bar that [button] opens and closes; one panel is open at a time, and Esc or a click elsewhere closes it. */
function panel(button: HTMLElement, html: string) {
  const pop = document.createElement("div");
  pop.className = "bar-pop";
  pop.hidden = true;
  pop.id = "bar-pop-" + document.querySelectorAll(".bar-pop").length;
  pop.innerHTML = html;
  document.querySelector("header.top")!.append(pop);
  button.setAttribute("aria-controls", pop.id);
  button.setAttribute("aria-expanded", "false");
  const show = (open: boolean) => {
    if (open) for (const other of document.querySelectorAll<HTMLElement>(".bar-pop:not([hidden])")) other.hidden = true;
    for (const b of document.querySelectorAll<HTMLElement>("header.top [aria-controls^=bar-pop]")) b.setAttribute("aria-expanded", String(open && b === button));
    pop.hidden = !open;
  };
  button.addEventListener("click", () => show(pop.hidden !== false));
  document.addEventListener("click", e => { if (!pop.hidden && !pop.contains(e.target as Node) && !button.contains(e.target as Node)) show(false); });
  document.addEventListener("keydown", e => { if (e.key === "Escape" && !pop.hidden) { show(false); button.focus(); } });
}

/** The top bar's theme switch, before the index date: the system's theme, then light, then dark. */
function setupThemeSwitch(before: HTMLElement) {
  const button = document.createElement("button");
  button.type = "button";
  button.className = "theme-switch";
  const label = () => {
    const shown = theme();
    // A circle: empty for light, full for dark, half for the system's; drawn, since not every font has the signs.
    const fill = shown === "dark" ? `<circle cx="8" cy="8" r="6" fill="currentColor"/>`
      : shown === "light" ? "" : `<path d="M8 2a6 6 0 0 0 0 12z" fill="currentColor"/>`;
    button.innerHTML = `<svg width="16" height="16" viewBox="0 0 16 16" aria-hidden="true"><circle cx="8" cy="8" r="6" fill="none" stroke="currentColor" stroke-width="1.5"/>${fill}</svg>`;
    button.title = t("theme.button", { theme: t("prefs.theme." + shown) });
    button.setAttribute("aria-label", button.title);
  };
  button.addEventListener("click", () => {
    setTheme(nextTheme(theme()));
    label();
  });
  label();
  before.before(button);
}

/** Marks the top bar's link to the page shown, by its name (`entity` or `entity.html`; the home page is `index`). */
function markCurrentPage() {
  const file = (path: string) => (path.split("/").pop() ?? "").replace(/\.html$/, "") || "index";
  const page = file(location.pathname);
  for (const link of document.querySelectorAll<HTMLAnchorElement>("header.top a.nav")) {
    if (file(new URL(link.href).pathname) === page) link.setAttribute("aria-current", "page");
  }
}

/** Keeps `--bar-h` at the top bar's height as it wraps, for the headers that stick under it. */
function trackBarHeight() {
  const bar = document.querySelector<HTMLElement>("header.top");
  if (!bar) return;
  new ResizeObserver(() => document.documentElement.style.setProperty("--bar-h", bar.offsetHeight + "px")).observe(bar);
}

/**
 * After the home link: [project]'s name, which becomes a picker of the server's projects (with the list of projects as
 * the last choice) once they load. Choosing one opens its home page, keeping the language.
 */
async function showProject(project: string) {
  const name = document.createElement("span");
  name.className = "project";
  name.textContent = currentProjectTitle() ?? project;
  document.querySelector("header.top > a")!.after(name);
  let projects;
  try {
    projects = (await api<ProjectList>(toBase(project) + "api/projects")).projects;
  } catch {
    return;
  }
  const choices = projects.some(p => p.name === project) ? projects : [{ name: project, state: "READY" }, ...projects];
  const options = choices.map(p => {
    const mark = stateMark(p, { t, formatDate });
    return `<option value="${esc(otherProjectHref(p.name, location.search))}"${p.name === project ? " selected" : ""}>${esc(projectLabel(p))}${mark ? esc(" (" + mark + ")") : ""}</option>`;
  });
  options.push(`<option value="${esc(toBase(project) + langQuery(location.search))}">${esc(t("project.all"))}</option>`);
  const select = document.createElement("select");
  select.className = "project";
  select.setAttribute("aria-label", t("project.label"));
  select.title = t("project.label");
  select.innerHTML = options.join("");
  select.autocomplete = "off";
  select.addEventListener("change", () => location.assign(select.value));
  // Back to this page from the history, the browser shows the choice that left it: show this project again.
  const current = select.selectedIndex;
  window.addEventListener("pageshow", () => { select.selectedIndex = current; });
  name.replaceWith(select);
}

/** After [after]: the signed-in user and the sign-out, when the server signs in. */
export async function showUser(after: HTMLElement) {
  const state = await signInState();
  if (state.state !== "in") return;
  const user = document.createElement("span");
  user.className = "user";
  user.innerHTML = `<span class="user-name" title="${esc(t("header.signedIn", { name: state.name }))}">${esc(state.name)}</span>` +
    `<form method="post" action="${esc(baseUrl("auth/logout"))}"><button type="submit">${esc(t("header.signOut"))}</button></form>`;
  after.after(user);
}

/**
 * The lines around [line] of [path] into [target], read from the file, colored as the file page colors them, [line]
 * highlighted and, when given, [mark] marked on it. Laid out as the file page lays out a file: the numbers in a column
 * of their own that stays while the code scrolls inside the box. A file changed since indexing shows no mark (the
 * text read now may not be the indexed one) and says it changed.
 */
export async function sourceLine(path: string, line: number, target: HTMLElement, context?: number, mark?: (text: string) => UseMark,
  range?: { from: number; to: number }) {
  try {
    const answer = await api<Answer<SourceSnippet>>("api/source", { path, line, context: context ?? 0, colors: true });
    const s = answer.result;
    const pre = document.createElement("pre");
    pre.className = "src";
    const lines = pre.appendChild(Object.assign(document.createElement("span"), { className: "src-lines" }));
    // Inside Forms code, only the lines of the use's unit, each by its number there, as the code page numbers it.
    const kept = new Set(unitLines(s.lines, line));
    s.lines.forEach((l, i) => {
      if (!kept.has(l) || (range && (l.line < range.from || l.line > range.to))) return;
      const row = lines.appendChild(Object.assign(document.createElement("span"), { className: l.line === line ? "sl hl" : "sl" }));
      row.appendChild(Object.assign(document.createElement("span"), { className: "n", textContent: String(l.code?.line ?? l.line) }));
      const code = row.appendChild(Object.assign(document.createElement("span"), { className: "c" }));
      const marks = l.line === line && mark && !s.stale ? mark(l.text) : null;
      appendPieces(code, shownLine(l.text, marks, s.colors?.[i], true));
    });
    target.replaceChildren(pre);
    if (s.stale) target.insertAdjacentHTML("beforeend", `<div class="muted">${esc(t("source.stale"))}</div>`);
  } catch (e) {
    target.innerHTML = `<span class="muted">${esc(t("source.unavailable", { error: errorMessage(e) }))}</span>`;
  }
}
