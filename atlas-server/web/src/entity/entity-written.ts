import type {Answer, ColumnLink, SourceColumn, SourceColumnsPage, WrittenColumnsPage} from "../shared/api";
import {api} from "../shared/api";
import {entityLink, fillHtml, valueKindLabel} from "../shared/entity-html";
import {esc, lineLink, stackCell} from "../shared/html";
import {formatNumber, t} from "../shared/i18n";
import {key, sectionFailure, sectionHead} from "./entity-shared";

// ---- the columns written with a column's value, and those a value comes from -------------------------------------------

/** One link between two columns, by the [column] at its other end: its type, how the value gets there, and how sure. */
function linkRowHtml(row: ColumnLink, how: string) {
  const sure = row.sure ? `<span class="badge">${esc(t("written.sure"))}</span>`
    : `<span class="muted">${esc(t("written.notSure", { reasons: row.doubts.map(d => t("written.doubt." + d)).join("; ") }))}</span>`;
  const steps = [...row.functions, ...(row.concatenated ? ["||"] : [])];
  const changed = steps.length > 0 ? ` <span class="muted mono">${esc(steps.join(", "))}</span>` : "";
  const where = row.line === null ? `<span class="mono">${esc(row.path)}</span>` : `${esc(row.path)} ${lineLink(row.path, row.line, t("written.lineTitle"))}`;
  const type = `<span class="mono">${esc(row.type.datatype ?? "")}</span>`;
  return `<tr>${stackCell(entityLink(row.column, { partBreaks: true }), null, "grow")}${stackCell(type, t("written.type"))}` +
    `${stackCell(how, t("written.how"))}${stackCell(sure + changed, t("written.sureness"))}${stackCell(where, t("written.where"))}</tr>`;
}

/** How the value of [row] gets there: in one statement, through a target, a parameter. */
function howHtml(row: ColumnLink) {
  const through = row.through ? " " + fillHtml("written.through", { entity: entityLink(row.through) }) : "";
  const parameter = row.parameter ? " " + fillHtml("written.parameter", { entity: entityLink(row.parameter) }) : "";
  return `${esc(t("written.via." + row.via))}${through}${parameter}`;
}

/** How the value of [row] gets into what the page shows: as [howHtml] says, or read into it, into its field for a record. */
function sourceHowHtml(row: SourceColumn) {
  if (row.via !== "TARGET" || row.through) return howHtml(row);
  return row.field ? fillHtml("sources.intoField", { field: `<span class="mono">${esc(row.field)}</span>` }) : esc(t("sources.into"));
}

const tableHtml = (rows: string[]) => `<div class="scroll"><table class="compact stack"><tbody>${rows.join("")}</tbody></table></div>`;

/** The columns written with the page column's value, one link away: the sure ones first, the others with their reason. */
export async function loadWritten() {
  const target = document.getElementById("written")!;
  const head = sectionHead(t("written.title"), t("written.line"));
  let page: WrittenColumnsPage;
  try {
    page = (await api<Answer<WrittenColumnsPage>>("api/written-columns", { key, limit: 1000 })).result;
  } catch (e) {
    sectionFailure(target, head, e, () => void loadWritten());
    return;
  }
  const notFollowed = page.notFollowed.reduce((sum, c) => sum + c.count, 0);
  const note = (page.nextOffset !== null ? `<p class="muted">${esc(t("written.cut", { count: page.rows.length }))}</p>` : "") +
    (notFollowed > 0 ? `<p class="muted">${esc(t("written.notFollowed", { count: notFollowed }))}</p>` : "");
  target.innerHTML = head + (page.rows.length === 0 ? `<p class="muted">${esc(t("written.none"))}</p>`
    : tableHtml(page.rows.map(row => linkRowHtml(row, howHtml(row))))) + note;
}

/** The kinds of value whose name alone would not say what they are here. */
const EXPLAINED = new Set(["NAME", "EXPRESSION", "FORMS_ITEM", "SELF"]);

/** [counts] as a list, each named by [name]. */
function countsHtml(line: string, counts: { value: string; count: number }[], name: (value: string) => string) {
  if (counts.length === 0) return "";
  return `<p class="muted">${esc(line)}</p><ul>${counts.map(c => `<li>${esc(name(c.value))}: ${esc(formatNumber(c.count))}</li>`).join("")}</ul>`;
}

/**
 * The columns whose value lands in the page's column or PL/SQL target, one link away, the sure ones first, then what
 * else lands there: the values that are no column's, and what could not be followed, so that a short list is not read
 * as all of it.
 */
export async function loadSources() {
  const target = document.getElementById("sources")!;
  const head = sectionHead(t("sources.title"), t("sources.line"));
  let page: SourceColumnsPage;
  try {
    page = (await api<Answer<SourceColumnsPage>>("api/source-columns", { key, limit: 1000 })).result;
  } catch (e) {
    sectionFailure(target, head, e, () => void loadSources());
    return;
  }
  target.innerHTML = head + (page.rows.length === 0 ? `<p class="muted">${esc(t("sources.none"))}</p>`
    : tableHtml(page.rows.map(row => linkRowHtml(row, sourceHowHtml(row))))) +
    (page.nextOffset !== null ? `<p class="muted">${esc(t("sources.cut", { count: page.rows.length, total: page.total }))}</p>` : "") +
    countsHtml(t("sources.others"), page.otherValues, value => EXPLAINED.has(value) ? t("sources.other." + value) : valueKindLabel(value)) +
    countsHtml(t("sources.notFollowed"), page.notFollowed, reason => t("sources.notFollowed." + reason));
}
