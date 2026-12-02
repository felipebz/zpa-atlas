import type {Answer, EntityDetail, EntitySummary, KeyLookupPage, KeyLookupRow, OccurrenceLine} from "../shared/api";
import {api, errorMessage, keyLookups} from "../shared/api";
import {codeLineNode} from "../code/code-line";
import {shownLine} from "../code/text-search";
import {loadCodes} from "../shared/codes";
import {entityHref, esc, lineHref, lineTitle, nameBreaksHtml} from "../shared/html";
import {entityLink} from "../shared/entity-html";
import {formatNumber, t} from "../shared/i18n";
import {writeUrl} from "../shared/url-state";
import {key, sectionHead} from "./entity-shared";
import type {LookupState} from "./lookups-view";
import {
    caughtText,
    comparisonText,
    formsRoutineParts,
    LOOKUP_VERDICTS,
    lookupAt,
    lookupSearch,
    lookupState,
    orderedCounts,
    pickerColumns,
    verdictHref,
    verdictText
} from "./lookups-view";

// ---- what a duplicate key breaks: the card of the overview and the lookups view ------------------------------------

/** Rows per page of the lookups list. */
const LOOKUP_ROWS = 50;

let entity: EntityDetail;
let order: string[] = LOOKUP_VERDICTS;
let state: LookupState = { columns: [], coverage: ["FULL"], verdicts: [] };
/** The rows shown and the next page's offset; [asked] counts the questions, so that an older answer is dropped. */
let rows: KeyLookupRow[] = [];
let next: number | null = null;
let asked = 0;
let opened = false;
/** The reader unchecked every column: the list waits for a choice rather than taking the primary key. */
let noColumns = false;
let countTab: (count: number) => void = () => {};

/** Whether the index gives the table a primary key, which the lookups use when no columns are chosen. */
const hasPrimaryKey = () => entity.keys.some(k => k.kind === "PRIMARY_KEY");
const primaryKey = () => entity.keys.filter(k => k.kind === "PRIMARY_KEY").flatMap(k => k.columns.map(c => c.name));

/**
 * Fills the card of the overview for [table]: the lookups by its primary key, counted by verdict, each count a link to
 * the list; one line when it has no primary key or no lookups. [onCount] gets the number of lookups for the view's tab.
 */
export function setupLookups(table: EntityDetail, onCount: (count: number) => void) {
  entity = table;
  countTab = onCount;
  void loadCodes().then(codes => { if (codes.lookupVerdicts.length) order = codes.lookupVerdicts.map(c => c.code); }, () => {});
  const card = document.getElementById("lookups")!;
  const head = sectionHead(t("lookups.title"), t("lookups.line"));
  if (!hasPrimaryKey()) {
    card.innerHTML = head + `<p class="muted">${esc(t("lookups.noKey"))}</p>`;
    return;
  }
  card.innerHTML = head + `<p class="muted">${esc(t("banner.loading"))}</p>`;
  keyLookups(key, { columns: [], coverage: ["FULL"], verdicts: [], offset: 0, limit: 1 }).then(page => {
    if (!page) return;
    onCount(page.total);
    const counts = orderedCounts(page.byVerdict, order);
    card.innerHTML = head + (counts.length === 0 ? `<p class="muted">${esc(t("lookups.none"))}</p>`
      : `<p class="lk-keyline muted">${esc(t("lookups.byKey", { columns: page.columns.join(", ") }))}</p>` +
        `<ul class="lk-counts">${counts.map(c => `<li class="v-${esc(c.value)}"><a href="${esc(verdictHref(entityHref(key), c.value))}">` +
          `<span class="count">${esc(formatNumber(c.count))}</span> ${esc(verdictText(t, c.value))}</a></li>`).join("")}</ul>`);
  }, e => { card.innerHTML = head + `<p class="warn inline" role="alert">${esc(t("error.message", { error: errorMessage(e) }))}</p>`; });
}

/** Shows the lookups view: its frame once, then the list the address asks for. */
export function openLookups() {
  const holder = document.getElementById("lookupsList")!;
  if (!opened) {
    opened = true;
    holder.innerHTML = frameHtml();
    holder.addEventListener("change", onChange);
    holder.addEventListener("click", onClick);
  }
  state = lookupState(location.search);
  noColumns = false;
  showState(holder);
  void load(holder, false);
}

/** The view's frame: the columns to look the table up by, partial lookups, the verdict buttons, the list. */
function frameHtml() {
  return sectionHead(t("lookups.title"), t("lookups.viewLine")) +
    `<fieldset class="lk-columns"><legend>${esc(t("lookups.columns"))}</legend><div class="lk-picker"></div></fieldset>` +
    `<label class="check lk-partial"><input type="checkbox" name="lkpartial"> <span>${esc(t("lookups.partial"))}</span></label>` +
    `<div class="lk-verdicts" role="group" aria-label="${esc(t("lookups.verdicts"))}"></div>` +
    `<p class="lk-shown muted"></p><div class="lk-rows"></div>` +
    `<button type="button" class="more-rows lk-more" hidden>${esc(t("usage.more"))}</button>`;
}

/** The columns checked: those chosen, else the primary key's, none once the reader unchecked them all. */
function checkedColumns() {
  if (noColumns) return [];
  return state.columns.length ? state.columns : primaryKey();
}

/** The choices of [state] in the frame. */
function showState(holder: HTMLElement) {
  showPicker(holder);
  holder.querySelector<HTMLInputElement>("input[name=lkpartial]")!.checked = state.coverage.includes("PARTIAL");
}

/**
 * The column picker: the key's columns and the checked ones, then the others folded under a control, which stays open
 * when it was; the button back to the primary key.
 */
function showPicker(holder: HTMLElement) {
  const picker = holder.querySelector<HTMLElement>(".lk-picker")!;
  const wasOpen = picker.querySelector("details")?.open ?? false;
  const checked = checkedColumns();
  const ticked = new Set(checked.map(c => c.toUpperCase()));
  const columns = entity.children.filter(c => c.entity.kind === "COLUMN").map(c => c.entity.name);
  const { shown, folded } = pickerColumns(columns, primaryKey(), checked);
  const box = (name: string) => `<label class="check"><input type="checkbox" name="lkcol" value="${esc(name)}"${ticked.has(name.toUpperCase()) ? " checked" : ""}> ` +
    `<span class="mono">${esc(name)}</span></label>`;
  picker.innerHTML = `<div class="lk-shown-columns">${shown.map(box).join("")}` +
    (hasPrimaryKey() ? `<button type="button" class="lk-pk">${esc(t("lookups.primaryKey"))}</button>` : "") + `</div>` +
    (folded.length ? `<details class="lk-others"${wasOpen ? " open" : ""}><summary>${esc(t("lookups.otherColumns", { count: folded.length }))}</summary>` +
      `<div class="lk-folded">${folded.map(box).join("")}</div></details>` : "");
}

function onChange(e: Event) {
  const holder = e.currentTarget as HTMLElement;
  const input = e.target as HTMLInputElement;
  if (input.name === "lkcol") {
    const boxes = [...holder.querySelectorAll<HTMLInputElement>("input[name=lkcol]")];
    const picked = boxes.filter(b => b.checked).map(b => b.value);
    const pk = primaryKey();
    const same = picked.length === pk.length && picked.every(c => pk.includes(c));
    noColumns = picked.length === 0;
    state = { ...state, columns: same ? [] : picked };
    showPicker(holder);
  } else if (input.name === "lkpartial") {
    state = { ...state, coverage: input.checked ? ["FULL", "PARTIAL"] : ["FULL"] };
  } else {
    return;
  }
  changed(holder);
}

function onClick(e: Event) {
  const holder = e.currentTarget as HTMLElement;
  const target = e.target as HTMLElement;
  const verdict = target.closest<HTMLElement>("button[data-verdict]")?.dataset.verdict;
  if (verdict) {
    const listed = new Set(state.verdicts);
    if (listed.has(verdict)) listed.delete(verdict); else listed.add(verdict);
    state = { ...state, verdicts: [...listed] };
    changed(holder);
  } else if (target.closest(".lk-pk")) {
    state = { ...state, columns: [] };
    noColumns = false;
    showState(holder);
    changed(holder);
  } else if (target.closest(".lk-more")) {
    void load(holder, true);
  }
}

/** The address follows the new choice, and the list is asked again. */
function changed(holder: HTMLElement) {
  writeUrl(location.pathname + lookupSearch(location.search, state) + location.hash, "replace");
  void load(holder, false);
}

/** Asks the list for [state]: its first page, or with [more] the next one. */
async function load(holder: HTMLElement, more: boolean) {
  const list = holder.querySelector<HTMLElement>(".lk-rows")!;
  const shown = holder.querySelector<HTMLElement>(".lk-shown")!;
  const moreButton = holder.querySelector<HTMLButtonElement>(".lk-more")!;
  if (!more && checkedColumns().length === 0) {
    asked++;
    holder.querySelector(".lk-verdicts")!.innerHTML = "";
    shown.textContent = t("lookups.chooseColumns");
    list.innerHTML = "";
    moreButton.hidden = true;
    return;
  }
  const question = ++asked;
  let page: KeyLookupPage | null;
  try {
    page = await keyLookups(key, { ...state, offset: more ? next ?? 0 : 0, limit: LOOKUP_ROWS });
  } catch (e) {
    if (question !== asked) return;
    shown.innerHTML = `<span class="warn inline" role="alert">${esc(t("error.message", { error: errorMessage(e) }))}</span>`;
    return;
  }
  if (question !== asked || !page) return;
  if (!more) {
    rows = [];
    list.innerHTML = "";
    verdictButtons(holder, page);
  }
  if (!more) countTab(page.total);
  const first = rows.length;
  rows.push(...page.rows);
  next = page.nextOffset;
  list.insertAdjacentHTML("beforeend", page.rows.map((row, i) => rowHtml(row, first + i)).join(""));
  shown.textContent = page.total === 0 ? t("lookups.empty")
    : t("lookups.shown", { count: rows.length, total: page.total, columns: page.columns.join(", ") });
  moreButton.hidden = next === null;
  void showLines(list, page, first);
}

/**
 * The verdict buttons, each with its count under the columns and coverage asked; the ones listed pressed, those
 * among them with no lookup too, so that the filter shows and can be undone.
 */
function verdictButtons(holder: HTMLElement, page: KeyLookupPage) {
  const listed = new Set(state.verdicts);
  const counts = orderedCounts(page.byVerdict, order, state.verdicts);
  holder.querySelector(".lk-verdicts")!.innerHTML = counts.map(c =>
    `<button type="button" class="v-${esc(c.value)}" data-verdict="${esc(c.value)}" aria-pressed="${listed.has(c.value)}">` +
    `${esc(verdictText(t, c.value))} <span class="count">${esc(formatNumber(c.count))}</span></button>`).join("");
}

/**
 * One lookup: its verdict (and, for one that raises, what catches it), the routine and the line, each key column with
 * what it is compared with and its marks, then the code line, filled by [showLines].
 */
function rowHtml(row: KeyLookupRow, index: number) {
  const caught = row.verdict === "RAISES" ? ` <span class="lk-caught">${esc(caughtText(t, row.caughtBy))}</span>` : "";
  const routine = row.routine ? `<span class="muted">${esc(t("usage.in"))}</span> ${routineLink(row.routine)}` : "";
  const where = lookupAt(t, row);
  const at = `<a class="lk-at" href="${esc(lineHref(row.path, where.line, where.code))}" title="${esc(lineTitle(row.path, where.line, where.code))}">${esc(where.text)}</a>`;
  const columns = row.columns.map(c => {
    const shown = comparisonText(t, c);
    return `<li><span class="mono">${esc(c.column)}</span> ${esc(shown.what)}` +
      shown.marks.map(m => ` <span class="place-mark">${esc(m)}</span>`).join("") + `</li>`;
  }).join("");
  return `<div class="lk-row v-${esc(row.verdict)}" data-row="${index}">` +
    `<div class="lk-top"><span class="lk-verdict">${esc(verdictText(t, row.verdict))}</span>${caught}` +
    `<span class="lk-where">${routine}${routine ? `<span class="muted" aria-hidden="true"> · </span>` : ""}${at}</span></div>` +
    `<ul class="lk-cols">${columns}</ul><div class="lk-code uline" hidden></div></div>`;
}

/**
 * A lookup's routine as a link: a Forms one with its module, block and item muted before its name, so that two
 * triggers of the same name tell apart; one of the database by its qualified name, as other lists show it.
 */
function routineLink(routine: EntitySummary) {
  const forms = formsRoutineParts(routine);
  if (!forms) return entityLink(routine, { noBodyBadge: true });
  const context = esc(forms.context).replace(/\//g, "/<wbr>");
  return `<a href="${esc(entityHref(routine.key))}"><span class="ename" title="${esc(routine.display)}">` +
    `<span class="qualifier">${context}</span><span class="name">${nameBreaksHtml(forms.name)}</span></span></a>`;
}

/** The code lines of the rows from [first] on, in one request, the table's name marked. */
async function showLines(list: HTMLElement, page: KeyLookupPage, first: number) {
  const ids = page.rows.map(r => r.occurrence).filter((id): id is number => id !== null);
  if (ids.length === 0) return;
  let lines: OccurrenceLine[];
  try {
    lines = (await api<Answer<OccurrenceLine[]>>("api/occurrence-lines", { ids: ids.join(","), colors: true })).result;
  } catch {
    return;
  }
  const byId = new Map(lines.map(l => [l.id, l]));
  const name = new RegExp(`\\b${page.table.name.replace(/[$#]/g, "\\$&")}\\b`, "i");
  page.rows.forEach((row, i) => {
    const line = row.occurrence === null ? undefined : byId.get(row.occurrence);
    if (!line?.text) return;
    const holder = list.querySelector<HTMLElement>(`.lk-row[data-row="${first + i}"] .lk-code`);
    if (!holder) return;
    const found = name.exec(line.text);
    holder.append(codeLineNode(shownLine(line.text, found ? [[found.index, found.index + found[0].length]] : null, line.colors)));
    holder.hidden = false;
  });
}
