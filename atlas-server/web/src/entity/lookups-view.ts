import type {Count, EntitySummary, KeyComparison, KeyLookupRow} from "../shared/api";
import {codeUnitName} from "../forms/forms-view";
import type {Say} from "../shared/i18n-format";
import {listParam, withParams} from "../shared/url-state";

// The statements that look a table up by its key, without the page: what the address asks for, and how a verdict
// and a comparison read.

/** The verdicts in the order the answer lists them, when the codes could not be read. */
export const LOOKUP_VERDICTS = ["RAISES", "AGGREGATE_CHANGES", "DOUBLES_ROWS", "MORE_ROWS", "CHANGES_ALL", "TAKES_ONE", "PARTIAL_KEY", "UNKNOWN", "NO_EFFECT"];

/**
 * What the lookups list is asked for: the columns of the key (empty for the primary key), the coverages, the
 * verdicts listed (empty for all).
 */
export interface LookupState {
  columns: string[];
  coverage: string[];
  verdicts: string[];
}

/** The state [search] names: `lcols`, `lcov` (full when absent) and `lv`. */
export function lookupState(search: string): LookupState {
  const coverage = listParam(search, "lcov").filter(c => c === "FULL" || c === "PARTIAL");
  return { columns: listParam(search, "lcols"), coverage: coverage.length ? coverage : ["FULL"], verdicts: listParam(search, "lv") };
}

/** [search] naming [state]; what is the default (the primary key, full coverage, every verdict) is left out. */
export function lookupSearch(search: string, state: LookupState) {
  const full = state.coverage.length === 1 && state.coverage[0] === "FULL";
  return withParams(search, { lcols: state.columns.join(","), lcov: full ? null : state.coverage.join(","), lv: state.verdicts.join(",") });
}

/**
 * How the column picker lists [columns]: [shown], the primary key's columns in key order, then the other [checked]
 * ones by name; [folded], the rest by name, under a control that opens them. A checked column is never folded.
 */
export function pickerColumns(columns: string[], primaryKey: string[], checked: string[]) {
  const upper = (names: string[]) => new Set(names.map(n => n.toUpperCase()));
  const key = upper(primaryKey);
  const ticked = upper(checked);
  const byName = [...columns].sort((a, b) => a.localeCompare(b));
  const keyColumns = primaryKey.filter(k => columns.some(c => c.toUpperCase() === k.toUpperCase()));
  const others = byName.filter(c => !key.has(c.toUpperCase()));
  return {
    shown: [...keyColumns, ...others.filter(c => ticked.has(c.toUpperCase()))],
    folded: others.filter(c => !ticked.has(c.toUpperCase()))
  };
}

/** The address of the lookups view of the entity at [href] (`entity?key=…`), listing the verdict [verdict]. */
export function verdictHref(href: string, verdict: string) {
  return href + "&view=lookups&lv=" + encodeURIComponent(verdict);
}

/** The counts of [byVerdict] in [order], those with none left out but the verdicts of [keep], which count 0 when absent. */
export function orderedCounts(byVerdict: Count[], order: string[], keep: string[] = []): Count[] {
  const rank = (v: string) => (order.includes(v) ? order.indexOf(v) : order.length);
  const absent = keep.filter(v => !byVerdict.some(c => c.value === v)).map(value => ({ value, count: 0 }));
  return [...byVerdict, ...absent].filter(c => c.count > 0 || keep.includes(c.value)).sort((a, b) => rank(a.value) - rank(b.value));
}

/**
 * Where a lookup's line link goes: the line of its table reference, the one its code line shows, else its statement's;
 * inside Forms code, its unit at its own line. The text names the file, or the unit when it is not the row's routine.
 */
export function lookupAt(say: Say, row: Pick<KeyLookupRow, "path" | "line" | "occurrenceLine" | "code" | "occurrenceCode" | "routine">) {
  const line = row.occurrenceLine ?? row.line;
  const code = row.occurrenceLine === null ? row.code : row.occurrenceCode;
  const shownLine = code?.line ?? line;
  const text = code && code.key === row.routine?.key ? say("lookups.at", { line: shownLine })
    : say("lookups.atFile", { file: code ? codeUnitName(code.key) : row.path.slice(row.path.lastIndexOf("/") + 1), line: shownLine });
  return { line, code, text };
}

/**
 * A Forms routine's name split for a list outside its module: [context], the module and the block and item it is in
 * (`DEPOT_DESK/DEPOT/YARD_ID/`), and its own [name] (`WHEN-VALIDATE-ITEM`), a key collision's `#2` left out; null for
 * a routine of the database, which reads by its qualified name.
 */
export function formsRoutineParts(routine: Pick<EntitySummary, "key" | "display">) {
  if (!routine.key.startsWith("forms:")) return null;
  const display = routine.display.replace(/#\d+$/, "");
  const cut = display.lastIndexOf("/") + 1;
  return { context: display.slice(0, cut), name: display.slice(cut) };
}

/** The verdict in words. */
export function verdictText(say: Say, verdict: string) {
  return say("lookups.verdict." + verdict);
}

/** What catches a raised error, in words: the handler, or nothing in the routine. */
export function caughtText(say: Say, caughtBy: string | null) {
  return say(caughtBy ? "lookups.caught." + caughtBy : "lookups.caught.none");
}

/**
 * How a key column is compared, in words: the operator and what is on the other side (its name when it has one), then
 * the marks (under OR, optional, the functions on the column); "not compared" for a column the lookup leaves out.
 */
export function comparisonText(say: Say, c: KeyComparison) {
  if (!c.comparedWith) return { what: say("lookups.notCompared"), marks: [] as string[] };
  const operator = c.operator === "IN_LIST" ? "IN" : "=";
  const other = say("lookups.with." + c.comparedWith);
  const what = c.entity ? `${operator} ${c.entity.name} (${other})` : `${operator} ${other}`;
  const marks: string[] = [];
  if (c.underOr) marks.push(say("lookups.mark.or"));
  if (c.optional) marks.push(say("lookups.mark.optional"));
  if (c.functions) marks.push(say("lookups.mark.functions", { functions: c.functions }));
  return { what, marks };
}

/**
 * Where [name] is in [line], without case, as a whole name: no letter, digit, `_`, `$` or `#` touches it. A quoted
 * name may hold any character, so it is matched literally.
 */
export function tableNameAt(line: string, name: string): [number, number] | null {
  const literal = name.replace(/[.*+?^${}()|[\]\\]/g, String.raw`\$&`);
  const found = new RegExp(String.raw`(?<![\p{L}\p{N}_$#])${literal}(?![\p{L}\p{N}_$#])`, "iu").exec(line);
  return found ? [found.index, found.index + found[0].length] : null;
}
