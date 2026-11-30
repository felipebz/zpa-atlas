import {certaintyParts} from "./answer-head-view";
import {esc} from "./html";
import type {ProjectInfo, ProjectTexts} from "./project";
import {langQuery, projectLabel, stateMark} from "./project";

// The list of the server's projects, without the page: a card for each, and the filter over them.

export interface ProjectsTexts extends ProjectTexts {
  /** How long ago [iso] was, in words: `2 days ago`. */
  formatAgo(iso: string): string;
  formatNumber(value: number): string;
}

/** How many projects there are, and how many of them are ready when not all are: `6 projects · 5 ready`. */
export function projectsSummary(projects: ProjectInfo[], texts: ProjectsTexts): string {
  const ready = projects.filter(p => p.state === "READY").length;
  const parts = [texts.t("projects.count", { count: projects.length })];
  if (ready < projects.length) parts.push(texts.t("projects.readyCount", { count: ready }));
  return parts.join(" · ");
}

/** Whether every word of [filter] is in [project]'s name, title or description, ignoring case. */
export function projectMatches(project: ProjectInfo, filter: string): boolean {
  const text = [project.name, project.title ?? "", project.description ?? ""].join(" ").toLocaleLowerCase();
  return filter.toLocaleLowerCase().split(/\s+/).every(word => text.includes(word));
}

/**
 * The projects as cards, in their order: each name links to the project's home page, and every link keeps the language
 * of [search]. A ready project shows what its index holds and how sure its uses are, what to doubt in it, when it was
 * written, and its pages; another shows its state beside its name, and why it is unavailable or what makes it ready.
 */
export function projectsHtml(projects: ProjectInfo[], texts: ProjectsTexts, search: string): string {
  if (!projects.length) return `<p class="muted">${esc(texts.t("projects.empty"))}</p>`;
  const lang = langQuery(search);
  return `<ul class="project-cards">${projects.map(p => cardHtml(p, texts, lang)).join("")}</ul>`;
}

function cardHtml(p: ProjectInfo, texts: ProjectsTexts, lang: string): string {
  const { t } = texts;
  const id = p.title ? `<span class="project-id">${esc(p.name)}</span>` : "";
  const mark = p.default ? `<span class="badge project-default" title="${esc(t("projects.defaultHint"))}">${esc(t("projects.default"))}</span>` : "";
  const state = stateMark(p, texts);
  const badge = state === null ? "" : `<span class="badge warn-badge project-state">${esc(state)}</span>`;
  const description = p.description ? `<p class="project-description">${esc(p.description)}</p>` : "";
  let body = "";
  if (p.state === "READY") body = readyHtml(p, texts, lang);
  else if (p.state === "UNAVAILABLE" && p.error) body = `<p class="project-error">${esc(p.error)}</p>`;
  else if (p.state === "NOT_INDEXED") body = `<p class="project-hint">${esc(t("projects.notIndexedHint"))}</p>`;
  return `<li class="project-card state-${esc(p.state)}"><div class="project-head">` +
    `<a class="project-name" href="${esc(p.path + lang)}">${esc(projectLabel(p))}</a>${id}${mark}${badge}</div>${description}${body}</li>`;
}

function readyHtml(p: ProjectInfo, texts: ProjectsTexts, lang: string): string {
  const { t } = texts;
  const parts = certaintyParts(p.occurrencesByStatus ?? []);
  const names = parts.reduce((sum, c) => sum + c.count, 0);
  const stats = [];
  if (p.files !== null) stats.push(stat(texts.formatNumber(p.files), t("projects.statFiles", { count: p.files })));
  stats.push(stat(texts.formatNumber(names), t("projects.statNames", { count: names })));
  let bar = "";
  if (names > 0) {
    const resolved = parts.find(c => c.value === "RESOLVED")?.count ?? 0;
    stats.push(stat(t("projects.share", { percent: Math.round(resolved * 100 / names) }), t("status.RESOLVED"), "st-text-RESOLVED"));
    const legend = parts.map(c => t("projects.statusCount", { count: c.count, status: t(`status.${c.value}`) })).join(" · ");
    bar = `<div class="certainty-bar project-bar" role="img" aria-label="${esc(legend)}" title="${esc(legend)}">` +
      parts.map(c => `<i class="st-${esc(c.value)}" style="flex-grow: ${c.count}"></i>`).join("") + `</div>`;
  }
  const notes = [];
  if (p.parseProblems) {
    notes.push(`<a class="project-note" href="${esc(`${p.path}coverage${lang}#parse`)}">⚠ ${esc(t("banner.parse", { count: p.parseProblems }))}</a>`);
  }
  if (p.dictionary === false) {
    notes.push(`<span class="project-note" title="${esc(t("banner.noDictionary"))}">⚠ ${esc(t("projects.noDictionary"))}</span>`);
  }
  const meta = [];
  if (p.finishedAt) {
    meta.push(`<span title="${esc(texts.formatDate(p.finishedAt))}">${esc(t("projects.indexedAgo", { ago: texts.formatAgo(p.finishedAt) }))}</span>`);
  }
  if (p.compilationSchema) meta.push(`<span>${esc(t("banner.schema", { schema: p.compilationSchema }))}</span>`);
  const pages: [string, string][] = [["", "header.objects"], ["query", "header.uses"], ["text", "header.code"], ["coverage", "projects.coverage"]];
  const links = pages.map(([page, key]) => `<a href="${esc(p.path + page + lang)}">${esc(t(key))}</a>`).join("");
  return `<dl class="project-stats">${stats.join("")}</dl>${bar}` +
    (notes.length ? `<p class="project-notes">${notes.join("")}</p>` : "") +
    (meta.length ? `<p class="project-meta">${meta.join("")}</p>` : "") +
    `<nav class="project-links" aria-label="${esc(t("header.pages"))}">${links}</nav>`;
}

function stat(value: string, label: string, className = ""): string {
  return `<div class="project-stat"><dt>${esc(label)}</dt><dd${className ? ` class="${className}"` : ""}>${esc(value)}</dd></div>`;
}
