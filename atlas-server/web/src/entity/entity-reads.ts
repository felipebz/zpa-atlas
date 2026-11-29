import type {Answer, GroupPage} from "../shared/api";
import {api} from "../shared/api";
import {roleHint, roleLabel, statementLabel} from "../shared/entity-html";
import {esc, queryHref} from "../shared/html";
import {formatNumber, t} from "../shared/i18n";
import {markBusy, markDone, showFailure} from "../shared/region";
import type {ReadsMatrix} from "./reads-view";
import {readsMatrix} from "./reads-view";
import {key, sectionHead} from "./entity-shared";

// "Reads and writes" on an entity's page: its uses counted by statement and role.

let readsAsked = false;

/**
 * How the code reads and writes the entity: its uses (those the index resolved to it) by the kind of SQL statement they
 * are in and by role, in the [scopes] "Used by" shows first, each count leading to those uses on the Uses page. Read
 * the first time the view opens.
 */
export async function showReadsWrites(scopes: string[]) {
  if (readsAsked) return;
  readsAsked = true;
  const target = document.getElementById("readsWrites")!;
  const head = sectionHead(t("reads.title"), t("reads.line"));
  target.innerHTML = head + `<p class="muted">${esc(t("banner.loading"))}</p>`;
  markBusy(target);
  const scope = ["SELF", ...scopes.map(s => s.toUpperCase())].join(",");
  try {
    const page = (await api<Answer<GroupPage>>("api/occurrences/groups", { key, scope, groupBy: "STATEMENT_KIND,ROLE", candidates: false, limit: 500 })).result;
    target.innerHTML = head + readsWritesHtml(readsMatrix(page.groups));
  } catch (e) {
    target.innerHTML = head + `<p class="failure"></p>`;
    showFailure(target.querySelector<HTMLElement>(".failure")!, e, () => { readsAsked = false; void showReadsWrites(scopes); });
  } finally {
    markDone(target);
  }
}

function readsWritesHtml(matrix: ReadsMatrix) {
  if (matrix.rows.length === 0) return `<p class="muted">${esc(t("reads.none"))}</p>`;
  const roleHead = (role: string) => `<th class="num" title="${esc(roleHint(role) ?? role)}">${esc(roleLabel(role))}</th>`;
  const head = `<thead><tr><th>${esc(t("reads.statement"))}</th>${matrix.roles.map(roleHead).join("")}</tr></thead>`;
  const rows = matrix.rows.map(row => {
    const label = row.statement === null ? `<span class="muted">${esc(t("reads.noStatement"))}</span>` : esc(statementLabel(row.statement));
    const cells = matrix.roles.map(role => {
      const count = row.counts[role];
      if (!count) return `<td class="num muted">—</td>`;
      const text = esc(formatNumber(count));
      // The Uses page filters by statement kind; the uses in no statement have no such filter, so they stay a number.
      return row.statement === null ? `<td class="num">${text}</td>`
        : `<td class="num"><a href="${queryHref({ entity: key, roles: role, statementKinds: row.statement })}">${text}</a></td>`;
    }).join("");
    return `<tr><td>${label}</td>${cells}</tr>`;
  }).join("");
  return `<table class="compact reads-matrix">${head}<tbody>${rows}</tbody></table>`;
}
