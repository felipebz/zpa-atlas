import type {Answer, WrittenColumn, WrittenColumnsPage} from "../shared/api";
import {api} from "../shared/api";
import {entityLink, fillHtml} from "../shared/entity-html";
import {esc, lineLink, stackCell} from "../shared/html";
import {t} from "../shared/i18n";
import {key, sectionHead} from "./entity-shared";

// ---- the columns written with a column's value -------------------------------------------------------------------------

/** One column written with the page column's value: the column and its type, how the value gets there, and how sure. */
function writtenRowHtml(row: WrittenColumn) {
  const through = row.through ? " " + fillHtml("written.through", { entity: entityLink(row.through) }) : "";
  const parameter = row.parameter ? " " + fillHtml("written.parameter", { entity: entityLink(row.parameter) }) : "";
  const how = `${esc(t("written.via." + row.via))}${through}${parameter}`;
  const sure = row.sure ? `<span class="badge">${esc(t("written.sure"))}</span>`
    : `<span class="muted">${esc(t("written.notSure", { reasons: row.doubts.map(d => t("written.doubt." + d)).join("; ") }))}</span>`;
  const steps = [...row.functions, ...(row.concatenated ? ["||"] : [])];
  const changed = steps.length > 0 ? ` <span class="muted mono">${esc(steps.join(", "))}</span>` : "";
  const where = row.line === null ? `<span class="mono">${esc(row.path)}</span>` : `${esc(row.path)} ${lineLink(row.path, row.line, t("written.lineTitle"))}`;
  const type = `<span class="mono">${esc(row.type.datatype ?? "")}</span>`;
  return `<tr>${stackCell(entityLink(row.column, { partBreaks: true }), null, "grow")}${stackCell(type, t("written.type"))}` +
    `${stackCell(how, t("written.how"))}${stackCell(sure + changed, t("written.sureness"))}${stackCell(where, t("written.where"))}</tr>`;
}

/** The columns written with the page column's value, one link away: the sure ones first, the others with their reason. */
export async function loadWritten() {
  const target = document.getElementById("written")!;
  const head = sectionHead(t("written.title"), t("written.line"));
  const page = (await api<Answer<WrittenColumnsPage>>("api/written-columns", { key, limit: 1000 })).result;
  const notFollowed = page.notFollowed.reduce((sum, c) => sum + c.count, 0);
  const note = (page.nextOffset !== null ? `<p class="muted">${esc(t("written.cut", { count: page.rows.length }))}</p>` : "") +
    (notFollowed > 0 ? `<p class="muted">${esc(t("written.notFollowed", { count: notFollowed }))}</p>` : "");
  target.innerHTML = head + (page.rows.length === 0 ? `<p class="muted">${esc(t("written.none"))}</p>`
    : `<div class="scroll"><table class="compact stack"><tbody>${page.rows.map(writtenRowHtml).join("")}</tbody></table></div>`) + note;
}
