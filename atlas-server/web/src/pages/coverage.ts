import type {Answer, CoverageKind, CoverageNotePage, IndexCoverage, RunStamp, RunSummary} from "../shared/api";
import {api} from "../shared/api";
import {loadIndexCoverage} from "../shared/answer-head";
import {kindLabel} from "../shared/answer-head-view";
import {showBanner} from "../shared/banner";
import {parseLabel, reasonLabel, statusHint, statusLabel} from "../shared/entity-html";
import {esc, fileHref, queryHref} from "../shared/html";
import {formatDate, formatNumber, initI18n, t, withDates} from "../shared/i18n";
import {markBusy, markDone, showFailure} from "../shared/region";

// The coverage page: what the index could not read or follow, for whoever wants to know why an answer may miss
// something. Each kind of note opens on its notes, read a page at a time.

const NOTES_PAGE = 50;

const section = (id: string) => document.getElementById(id)!;

function show(id: string, html: string) {
  const element = section(id);
  element.innerHTML = html;
  element.hidden = false;
}

function indexHtml(run: RunStamp, summary: RunSummary | null) {
  const files = summary ? summary.filesByParseStatus.reduce((sum, c) => sum + c.count, 0) : null;
  const dictionary = run.metadataOrigin === null
    ? `<p class="warn inline">${esc(t("banner.noDictionary"))}</p>`
    : `<p>${esc(t("banner.metadata", { metadata: withDates(run.metadataOrigin) }))}</p>`;
  return `<h2>${esc(t("banner.index"))}</h2>` +
    `<p>${esc(t("banner.date", { date: formatDate(run.finishedAt) }))}${files === null ? "" : " · " + esc(t("home.files", { count: files }))}</p>` +
    `<p>${esc(t("banner.schema", { schema: run.compilationSchema ?? t("banner.none") }))}</p>` + dictionary;
}

/** A kind of notes: a line that opens on its notes, which load the first time it opens. */
function kindHtml(kind: CoverageKind) {
  const where = kind.files > 0 ? " " + t("coverage.inFiles", { count: kind.files }) : "";
  return `<details class="kind" id="kind-${esc(kind.kind)}" data-kind="${esc(kind.kind)}"><summary>` +
    `<span class="kind-label" title="${esc(kind.kind)}">${esc(kindLabel(kind.kind, t))}</span> ` +
    `<span class="muted">${esc(formatNumber(kind.items))}${esc(where)}</span></summary><ul class="notes"></ul></details>`;
}

function kindsHtml(title: string, line: string, kinds: CoverageKind[]) {
  return `<h2>${esc(title)}</h2><p class="sec-line">${esc(line)}</p>${kinds.map(kindHtml).join("")}`;
}

function parseHtml(coverage: IndexCoverage) {
  const rows = coverage.parseProblems.map(f =>
    `<li><a class="mono" href="${fileHref(f.path)}">${esc(f.path)}</a> <span class="badge parse-${esc(f.parseStatus)}">${esc(parseLabel(f.parseStatus))}</span></li>`);
  const rest = coverage.parseProblemTotal - coverage.parseProblems.length;
  return `<h2>${esc(t("banner.parse", { count: coverage.parseProblemTotal }))}</h2><p class="sec-line">${esc(t("banner.parseHint"))}</p>` +
    `<ul class="files">${rows.join("")}</ul>` + (rest > 0 ? `<p class="muted">${esc(t("banner.parseMore", { count: rest }))}</p>` : "");
}

function statusesHtml(coverage: IndexCoverage) {
  const statuses = coverage.occurrencesByStatus.map(c =>
    `<tr><td><span class="badge st-${esc(c.value)}" title="${esc(c.value)}">${esc(statusLabel(c.value))}</span> <span class="muted">${esc(statusHint(c.value) ?? "")}</span></td>` +
    `<td class="num">${esc(formatNumber(c.count))}</td></tr>`).join("");
  const reasons = coverage.unresolvedByReason.map(c => {
    const label = c.value ? esc(reasonLabel(c.value)) : `<span class="muted">${esc(t("coverage.noReason"))}</span>`;
    const count = esc(formatNumber(c.count));
    const link = c.value ? `<a href="${queryHref({ statuses: "UNRESOLVED", reasons: c.value })}">${count}</a>` : count;
    return `<tr><td title="${esc(c.value)}">${label}</td><td class="num">${link}</td></tr>`;
  }).join("");
  return `<h2>${esc(t("coverage.statuses"))}</h2><p class="sec-line">${esc(t("coverage.statuses.line"))}</p>` +
    `<table class="compact"><tbody>${statuses}</tbody></table>` +
    `<h3>${esc(t("coverage.unresolved"))}</h3><p class="sec-line">${esc(t("coverage.unresolved.line"))}</p>` +
    `<table class="compact"><tbody>${reasons}</tbody></table>`;
}

/** A note: its file, when it is a file's, and its message. */
function noteHtml(note: CoverageNotePage["rows"][number]) {
  const file = note.path ? '<a class="mono" href="' + fileHref(note.path) + '">' + esc(note.path) + "</a> " : "";
  return `<li class="note">${file}${esc(note.message)}</li>`;
}

/** The next page of the notes of [details]'s kind, below those shown, with "more" while some are left. */
async function loadNotes(details: HTMLDetailsElement) {
  const list = details.querySelector<HTMLElement>("ul.notes")!;
  const shown = list.querySelectorAll("li.note").length;
  list.querySelector("li.more")?.remove();
  markBusy(list);
  try {
    const page = (await api<Answer<CoverageNotePage>>("api/coverage/notes", { kind: details.dataset.kind, offset: shown, limit: NOTES_PAGE })).result;
    list.insertAdjacentHTML("beforeend", page.rows.map(noteHtml).join(""));
    const left = page.total - shown - page.rows.length;
    if (left > 0) list.insertAdjacentHTML("beforeend", `<li class="more"><button type="button" class="more-rows">${esc(t("impact.more", { count: Math.min(left, NOTES_PAGE) }))}</button></li>`);
  } catch (e) {
    const failure = document.createElement("li");
    failure.className = "failure more";
    list.append(failure);
    showFailure(failure, e, () => { void loadNotes(details); });
  } finally {
    markDone(list);
  }
}

document.addEventListener("toggle", e => {
  const details = e.target as HTMLElement;
  if (details instanceof HTMLDetailsElement && details.matches("details.kind") && details.open && !details.querySelector("li.note")) void loadNotes(details);
}, true);
document.addEventListener("click", e => {
  const more = (e.target as Element).closest<HTMLButtonElement>("details.kind button.more-rows");
  if (more) void loadNotes(more.closest<HTMLDetailsElement>("details.kind")!);
});

async function render(summary: RunSummary | null) {
  const target = section("index");
  markBusy(target);
  target.textContent = t("banner.loading");
  try {
    const answer = await loadIndexCoverage();
    const coverage = answer.result;
    target.innerHTML = indexHtml(answer.run, summary);
    const hiding = coverage.notes.filter(k => k.hidesUses);
    if (hiding.length) show("hiding", kindsHtml(t("coverage.hiding"), t("coverage.hiding.line"), hiding));
    if (coverage.parseProblemTotal > 0) show("parse", parseHtml(coverage));
    show("statuses", statusesHtml(coverage));
    const others = coverage.notes.filter(k => !k.hidesUses);
    if (others.length) show("others", kindsHtml(t("coverage.others"), t("coverage.others.line"), others));
  } catch (e) {
    const failure = document.createElement("p");
    failure.className = "failure";
    target.replaceChildren(failure);
    showFailure(failure, e, () => { void render(summary); });
    return;
  } finally {
    markDone(target);
  }
  // A link to a part of the page (`#kind-CALL_NOT_A_NAME`, `#parse`) opens it once it is there.
  const wanted = location.hash ? document.getElementById(decodeURIComponent(location.hash.slice(1))) : null;
  if (wanted instanceof HTMLDetailsElement) wanted.open = true;
  wanted?.scrollIntoView();
}

await (async () => {
  await initI18n();
  const summary = await showBanner();
  await render(summary);
})();

