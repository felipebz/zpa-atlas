import type {Answer, Count, EntityCoverage, IndexCoverage} from "./api";
import {api} from "./api";
import {reasonLabel, statusHint, statusLabel} from "./entity-html";
import {certaintyParts, reachLines} from "./answer-head-view";
import {coverageHref, esc, lineHref, lineLink, lineTitle} from "./html";
import {formatNumber, t} from "./i18n";
import {showFailure} from "./region";

// The head of an answer: how sure its parts are, as a bar, and what it may not include, from the index's coverage
// and the entity's own checks.

/** A mark for each status beside its color, so that the bar reads without colors too. */
const MARKS: Record<string, string> = {
  RESOLVED: "✔", AMBIGUOUS: "◐", UNVERIFIED: "?", PARTIAL_SOURCE: "⚠", DYNAMIC: "~", EXTERNAL: "↗", UNRESOLVED: "✖"
};

let indexCoverage: Promise<Answer<IndexCoverage>> | null = null;

/** The whole index's coverage, asked once per page. */
export function loadIndexCoverage() {
  indexCoverage ??= api<Answer<IndexCoverage>>("api/coverage");
  indexCoverage.catch(() => { indexCoverage = null; });
  return indexCoverage;
}

/** How sure the parts of an answer are: a bar of [byStatus] and its legend, each status with its mark, count and words. */
export function certaintyHtml(byStatus: Count[]) {
  const parts = certaintyParts(byStatus);
  const total = parts.reduce((sum, c) => sum + c.count, 0);
  if (total === 0) return "";
  const bar = parts.map(c => `<i class="st-${esc(c.value)}" style="flex-grow: ${c.count}"></i>`).join("");
  const legend = parts.map(c => `<span class="certainty-part st-text-${esc(c.value)}" title="${esc(statusHint(c.value) ?? c.value)}">` +
    `${MARKS[c.value] ?? "•"} ${esc(formatNumber(c.count))} ${esc(statusLabel(c.value))}</span>`).join("");
  return `<div class="certainty"><div class="certainty-bar" aria-hidden="true">${bar}</div><p class="certainty-legend">${legend}</p></div>`;
}

/**
 * Fills [target] with what the answer about the uses of [key] (or of nothing in particular) may not include; a failure
 * to read it is said there, with a way to try again, and leaves the answer as it is.
 */
export async function showReach(target: HTMLElement, key: string | null) {
  try {
    const [index, entity] = await Promise.all([
      loadIndexCoverage(),
      key ? api<Answer<EntityCoverage>>("api/entity-coverage", { key }) : Promise.resolve(null)
    ]);
    target.innerHTML = reachHtml(index.result, entity?.result ?? null);
  } catch (e) {
    const failure = document.createElement("p");
    failure.className = "failure";
    target.replaceChildren(failure);
    showFailure(failure, e, () => { void showReach(target, key); });
  }
}

function reachHtml(index: IndexCoverage, entity: EntityCoverage | null) {
  const items = reachLines(index, entity, t).map(line => {
    const text = line.href ? `<a href="${coverageHref(line.href)}">${esc(line.text)}</a>` : esc(line.text);
    const list = line.list && entity ? listHtml(line.list, entity) : "";
    return `<li class="${line.gap ? "gap" : "none"}"><span class="reach-mark" aria-hidden="true">${line.gap ? "⚠" : "✔"}</span> ${text}${list}</li>`;
  }).join("");
  return `<div class="reach"><p class="reach-title">${esc(t("reach.title"))}</p><ul>${items}</ul>` +
    `<p class="reach-more"><a href="${coverageHref()}">${esc(t("coverage.title"))}</a></p></div>`;
}

function unresolvedRow(u: EntityCoverage["unresolvedShown"][number]) {
  const reason = u.reason ? ' <span class="muted">' + esc(reasonLabel(u.reason)) + "</span>" : "";
  return `<li>${lineLink(u.path, u.line, lineTitle(u.path, u.line, u.code), u.code)} <span class="mono">${esc(u.path)}</span> <code>${esc(u.written)}</code>${reason}</li>`;
}

function mentionRow(m: EntityCoverage["mentionsShown"][number]) {
  return `<li><a class="mono" href="${lineHref(m.path, m.line, m.code)}" title="${esc(lineTitle(m.path, m.line, m.code))}">` +
    `${esc(m.path)}:${m.code ? m.code.line : m.line}</a> <code>${esc(m.text)}</code></li>`;
}

/** The first unresolved names or mentions of [entity], folded under their line. */
function listHtml(list: "unresolved" | "mentions", entity: EntityCoverage) {
  const rows = list === "unresolved" ? entity.unresolvedShown.map(unresolvedRow) : entity.mentionsShown.map(mentionRow);
  const shown = list === "unresolved" ? entity.unresolvedShown.length : entity.mentionsShown.length;
  const total = list === "unresolved" ? entity.unresolved : entity.mentions;
  const more = total > shown ? `<li class="muted">${esc(t("reach.more", { count: total - shown }))}</li>` : "";
  return `<details class="reach-list"><summary>${esc(t("reach.show", { count: shown }))}</summary><ul>${rows.join("")}${more}</ul></details>`;
}
