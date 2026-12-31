import type {Answer, IndexCoverage, PackageUses, SearchHit, SearchPage} from "../shared/api";
import {api, errorMessage} from "../shared/api";
import {showBanner} from "../shared/banner";
import {loadCodes, searchKinds} from "../shared/codes";
import type {NameOptions} from "../shared/entity-html";
import {entityLink, kindBadge, kindLabel, listNameOptions, specBodyLinks} from "../shared/entity-html";
import {coverageHref, esc, langSuffix, qualifierHtml} from "../shared/html";
import {loadIndexCoverage} from "../shared/answer-head";
import {initI18n, t} from "../shared/i18n";
import type {HitGroup} from "../shared/names";
import {groupHits, shownName} from "../shared/names";
import {currentProject} from "../shared/project";
import {browserStorage, openedLast} from "../shared/recent";
import {announce, markBusy, markDone, showFailure} from "../shared/region";
import type {UrlChange} from "../shared/url-state";
import {onUrlChange, writeUrl} from "../shared/url-state";

const LIMIT = 200;

const kindSelect = document.getElementById("kind") as HTMLSelectElement;

/** A hit as two lines: its name, kind and uses, then the program it is in. */
function hitRow(group: HitGroup<SearchHit>, options?: NameOptions) {
  const h = (group.spec ?? group.body)!;
  const shown = shownName(h.display, h.name, options);
  const container = shown.qualifier.replace(/\.$/, "");
  const containerBody = shown.parts.qualifierBody ? ` <span class="badge">${esc(t("entity.overload.body"))}</span>` : "";
  return `<li>
    <div class="hit-head">
      <span class="hit-name">${entityLink(h, { ...options, relative: true, noBadge: true })}${specBodyLinks(group.spec, group.body)}</span>
      ${kindBadge(h.kind)}
      <span class="hit-uses">${esc(t("search.usages", { count: group.usages }))}</span>
    </div>
    ${container ? `<div class="hit-in muted">${qualifierHtml(container)}${containerBody}</div>` : ""}
  </li>`;
}

/** The rows of [hits]; two rows whose name and container would read the same show more of their parameters. */
function hitRows(hits: SearchHit[]) {
  const groups = groupHits(hits);
  const options = listNameOptions(groups.map(g => (g.spec ?? g.body)!));
  return groups.map(g => hitRow(g, options((g.spec ?? g.body)!))).join("");
}

/**
 * The home panels: the objects this viewer opened last (left out when there are none), what the index may not cover
 * (a link to the coverage page), and the project's most used packages.
 */
async function home(panels: HTMLElement) {
  const recent = openedLast(browserStorage(), currentProject());
  const [packages, coverage] = await Promise.allSettled([
    api<Answer<PackageUses[]>>("api/top-packages").then(a => a.result),
    loadIndexCoverage().then(a => a.result)
  ]);
  const recentHtml = recent.length === 0 ? "" : (() => {
    const entities = recent.map(o => ({ ...o, external: false }));
    const options = listNameOptions(entities);
    return `<section class="card home-panel"><h2>${esc(t("home.recent"))}</h2><ul class="plain">${entities.map(e =>
      `<li>${kindBadge(e.kind, true)}<span class="grow">${entityLink(e, options(e))}</span></li>`).join("")}</ul></section>`;
  })();
  let packagesHtml: string;
  if (packages.status === "rejected") packagesHtml = `<p class="muted">${esc(t("error.message", { error: errorMessage(packages.reason) }))}</p>`;
  else if (packages.value.length === 0) packagesHtml = `<p class="muted">${esc(t("search.empty"))}</p>`;
  else packagesHtml = `<ul class="plain">${packages.value.map(p =>
    `<li><span class="grow">${entityLink(p.entity)}</span><span class="muted num">${esc(t("search.usages", { count: p.uses }))}</span></li>`).join("")}</ul>`;
  panels.innerHTML = recentHtml + coverageHtml(coverage) +
    `<section class="card home-panel"><h2>${esc(t("home.packages"))}</h2>${packagesHtml}</section>`;
  panels.hidden = false;
}

/** What the index may not cover: the kinds of notes that may hide uses, the files that did not parse, and the page. */
function coverageHtml(coverage: PromiseSettledResult<IndexCoverage>) {
  if (coverage.status === "rejected") {
    return `<section class="card home-panel"><h2>${esc(t("home.coverage"))}</h2><p class="muted">${esc(t("error.message", { error: errorMessage(coverage.reason) }))}</p></section>`;
  }
  const hiding = coverage.value.notes.filter(n => n.hidesUses && n.items > 0).length;
  const lines = [hiding > 0 ? `<li class="gap">⚠ ${esc(t("home.coverageGaps", { count: hiding }))}</li>` : `<li>✔ ${esc(t("home.coverageNone"))}</li>`];
  if (coverage.value.parseProblemTotal > 0) lines.push(`<li class="gap">⚠ ${esc(t("banner.parse", { count: coverage.value.parseProblemTotal }))}</li>`);
  return `<section class="card home-panel home-coverage"><h2>${esc(t("home.coverage"))}</h2><ul class="plain">${lines.join("")}</ul>` +
    `<p><a href="${coverageHref()}">${esc(t("home.coverageOpen"))}</a></p></section>`;
}

/** No name starts with [q]: the search is by the start of a name, so the way on is the text search. */
function noneHtml(q: string) {
  return `<p class="muted">${esc(t("search.noneStarts", { q }))}</p>` +
    `<p><a href="text?text=${encodeURIComponent(q)}${langSuffix()}">${esc(t("search.inCode", { q }))}</a></p>`;
}

/** What a search that found [count] hits says to assistive technology. */
function foundText(count: number) {
  if (count === 0) return t("search.empty");
  return count === LIMIT ? t("search.limited", { count: LIMIT }) : t("search.found", { count });
}

/** Only the latest search fills the results. */
let searched = 0;

/** Searches what the form says; the address becomes the search ([change] as [writeUrl] says), or the home page without text. */
async function search(change: UrlChange) {
  const q = (document.getElementById("q") as HTMLInputElement).value.trim();
  const results = document.getElementById("results")!;
  const panels = document.getElementById("home")!;
  const submit = document.querySelector<HTMLButtonElement>("#search > button")!;
  const lang = new URLSearchParams(location.search).get("lang");
  const ran = ++searched;
  if (!q) {
    writeUrl(lang ? "?lang=" + encodeURIComponent(lang) : location.pathname, change);
    results.innerHTML = "";
    await home(panels);
    return;
  }
  panels.hidden = true;
  const external = (document.getElementById("external") as HTMLInputElement).checked;
  const params = new URLSearchParams({ q, kind: kindSelect.value, external: String(external) });
  if (lang) params.set("lang", lang);
  writeUrl("?" + params, change);
  results.innerHTML = `<p class="muted">${esc(t("banner.loading"))}</p>`;
  markBusy(results);
  submit.disabled = true;
  try {
    const answer = await api<Answer<SearchPage>>("api/entities", { q, kind: kindSelect.value, external, limit: LIMIT });
    if (ran !== searched) return;
    const hits = answer.result.rows;
    results.innerHTML = hits.length === 0 ? noneHtml(q) :
      `<ol class="hits">${hitRows(hits)}</ol>` +
      (hits.length === LIMIT ? `<p class="muted">${esc(t("search.limited", { count: LIMIT }))}</p>` : "");
    announce(foundText(hits.length));
  } catch (e) {
    if (ran !== searched) return;
    results.innerHTML = `<p class="failure"></p>`;
    showFailure(results.querySelector<HTMLElement>(".failure")!, e, () => { void search("replace"); });
  } finally {
    if (ran === searched) {
      markDone(results);
      submit.disabled = false;
    }
  }
}

document.getElementById("search")!.addEventListener("submit", e => { e.preventDefault(); void search("push"); });

/** The form as the address says: its text, kind and whether external objects count. */
function readAddress() {
  const initial = new URLSearchParams(location.search);
  (document.getElementById("q") as HTMLInputElement).value = initial.get("q") ?? "";
  kindSelect.value = initial.get("kind") || "";
  (document.getElementById("external") as HTMLInputElement).checked = initial.get("external") !== "false";
}

onUrlChange(() => {
  readAddress();
  void search("replace");
});

await (async () => {
  const codes = loadCodes();
  codes.catch(() => {});
  await initI18n();
  // Without the code lists the kind select offers "all kinds" only, and the results say why.
  let failure: string | null = null;
  const kinds = await codes.then(searchKinds, e => { failure = errorMessage(e); return []; });
  for (const kind of kinds) kindSelect.insertAdjacentHTML("beforeend", `<option value="${esc(kind)}">${esc(kindLabel(kind))}</option>`);
  void showBanner();
  document.getElementById("searchHint")!.innerHTML = t("home.searchHint");
  if (new URLSearchParams(location.search).get("q")) readAddress();
  await search("replace");
  if (failure !== null) {
    document.getElementById("results")!.insertAdjacentHTML("afterbegin", `<p class="muted">${esc(t("error.message", { error: failure }))}</p>`);
  }
})();
