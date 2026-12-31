import type {Answer, CallArgument, CodeAt, EntitySummary, OccurrenceLine, OccurrenceRow} from "../shared/api";
import {api} from "../shared/api";
import {sourceLine} from "../shared/banner";
import {codeLineNode} from "../code/code-line";
import {
    entityLink,
    kindBadge,
    listNameOptions,
    nameHtml,
    originLabel,
    roleLabel,
    statusBadge,
    unitKindLabel,
    valueKindLabel
} from "../shared/entity-html";
import {entityHref, esc, fileHref, lineLink, literalText, nameBreaksHtml} from "../shared/html";
import {formatNumber, t} from "../shared/i18n";
import {shownLine} from "../code/text-search";
import type {UsesContext, UsesGroup} from "./uses-view";
import {
    argumentChip,
    ARGUMENTS_SHOWN,
    enclosingRoutine,
    groupOf,
    nameLength,
    programWithin,
    rowLine,
    rowNaming,
    shownStatement,
    useMark
} from "./uses-view";

// ---- "who uses" rows, grouped by the program they are in ----------------------------------------------------------

/** One argument as a chip: the parameter's name in bold, then the value; the whole value is the tooltip. */
function argumentHtml(argument: CallArgument, hidden: boolean) {
  const chip = argumentChip(argument);
  const value = chip.look === "expression" ? `<span class="muted">${esc(valueKindLabel("EXPRESSION"))}</span>`
    : chip.look === "string" ? `<span class="s">${esc(chip.text)}</span>` : esc(chip.text);
  const title = (chip.name ? chip.name + " => " : "") + (chip.look === "expression" ? valueKindLabel("EXPRESSION") : chip.whole);
  return `<span class="arg"${hidden ? " hidden" : ""} title="${esc(title)}">${chip.name ? `<b>${esc(chip.name)}</b> ` : ""}${value}</span>`;
}

/** The arguments of a call as chips; past [ARGUMENTS_SHOWN], a `+N` chip opens the rest. */
function argumentsHtml(args: CallArgument[] | null | undefined) {
  if (!args || args.length === 0) return "";
  const rest = args.length - ARGUMENTS_SHOWN;
  const more = rest > 0
    ? `<button type="button" class="arg more-args" title="${esc(t("usage.moreArguments", { count: rest }))}">+${esc(formatNumber(rest))}</button>` : "";
  return `<div class="args">${args.map((a, i) => argumentHtml(a, i >= ARGUMENTS_SHOWN)).join("")}${more}</div>`;
}

export interface UsesBlock {
  element: HTMLDivElement;
  append(rows: OccurrenceRow[]): void;
}

/**
 * One group of a block: its element, its count of rows so far, and the files they are in (a Forms module's by the code
 * its first row is in, whose code page it opens).
 */
interface GroupState {
  element: HTMLElement;
  count: number;
  files: { path: string; code: CodeAt | null }[];
  /** For a script group: the kinds of its units (a file may hold SQL statements and anonymous blocks). */
  units: string[];
}

/**
 * A "who uses" list: every row under a header naming the program it is in ([UsesContext.grouping]) and its files, with
 * the group's count of rows on the right. The groups are shared across [append] calls, so later pages fill the same
 * groups. [context] also says how each row names what it hit ([rowNaming]).
 */
export function usesBlock(context: UsesContext = {}): UsesBlock {
  const element = document.createElement("div");
  element.className = "uses";
  element.hidden = true;
  const groups = new Map<string, GroupState>();
  return {
    element,
    append(rows) {
      const placed = new Map<number, { row: OccurrenceRow; element: HTMLElement }>();
      for (const row of rows) {
        const group = groupOf(row, context.grouping);
        let state = groups.get(group.key);
        if (!state) {
          const holder = document.createElement("div");
          holder.className = "grp";
          if (!context.headless) holder.innerHTML = groupHeaderHtml(group, context);
          element.appendChild(holder);
          state = { element: holder, count: 0, files: [], units: [] };
          groups.set(group.key, state);
        }
        state.element.insertAdjacentHTML("beforeend", useRowHtml(row, context));
        const shownRow = state.element.lastElementChild as HTMLElement;
        // A use Forms makes without code has no line to show.
        if (row.span !== null) placed.set(row.id, { row, element: shownRow });
        rowsShown.set(shownRow, row);
        state.count++;
        if (context.headless) continue;
        if (!state.files.some(file => file.path === row.path)) {
          state.files.push({ path: row.path, code: row.code });
          state.element.querySelector(".grp-files")!.innerHTML = state.files.map(file => fileLink(file.path, file.code)).join(", ");
        }
        if (!group.program && row.unit !== null && !state.units.includes(row.unit.kind)) {
          state.units.push(row.unit.kind);
          const units = state.element.querySelector<HTMLElement>(".grp-units")!;
          units.textContent = state.units.map(unitKindLabel).join(", ");
          units.title = state.units.join(", ");
        }
        const count = state.element.querySelector<HTMLElement>(".grp-n")!;
        count.textContent = formatNumber(state.count);
        count.title = t("usage.listed", { count: state.count });
      }
      if (rows.length) element.hidden = false;
      void showLines(placed);
    }
  };
}

/** The row each "who uses" row element shows, for its marks. */
const rowsShown = new WeakMap<HTMLElement, OccurrenceRow>();

/** What [row] marks on [line]: its span, ended at the entity's own name when the row is a chain's start; nothing without a span. */
function rowMark(row: OccurrenceRow, line: string) {
  return row.span === null ? [] : useMark(row.span, line, { written: row.written, length: nameLength(row.written, (row.matched ?? row.entity)?.name) });
}

/**
 * The line of each row just placed, as indexed, fetched for the whole page at once: without its leading whitespace,
 * colored, the row's use marked. A file changed since indexing keeps its line and mark and says it changed; a line the
 * index holds no text for leaves the row as it was.
 */
async function showLines(placed: Map<number, { row: OccurrenceRow; element: HTMLElement }>) {
  if (placed.size === 0) return;
  let lines: OccurrenceLine[];
  try {
    lines = (await api<Answer<OccurrenceLine[]>>("api/occurrence-lines", { ids: [...placed.keys()].join(","), colors: true })).result;
  } catch {
    return;
  }
  for (const line of lines) {
    const target = placed.get(line.id);
    if (!target || line.text === null) continue;
    const holder = target.element.querySelector<HTMLElement>(".uline")!;
    holder.append(codeLineNode(shownLine(line.text, rowMark(target.row, line.text), line.colors)));
    if (line.stale) holder.insertAdjacentHTML("beforeend", `<span class="badge warn-badge">${esc(t("text.stale"))}</span>`);
    holder.hidden = false;
  }
}

const fileLink = (path: string, code: CodeAt | null) =>
  `<a class="mono" href="${fileHref(path, code)}">${esc(path).replaceAll("/", "/<wbr>")}</a>`;

/**
 * A program's short name: without its schema, its owner package kept (dropped too when the owner is the page's own
 * entity), no "body" badge; the tooltip keeps the full display. A Forms object by its full path in its module
 * (`DATA_DESK/COMPANY`).
 */
export function programHtml(program: EntitySummary, context: UsesContext) {
  if (program.kind.startsWith("FORMS_")) {
    return `<a class="mono" href="${entityHref(program.key)}" title="${esc(program.display)}">${nameBreaksHtml(program.display).replaceAll("/", "/<wbr>")}</a>`;
  }
  const within = programWithin(program, context.page);
  return `<a href="${entityHref(program.key)}">${nameHtml(program, { within: within ? { display: within } : undefined, noBodyBadge: true })}</a>`;
}

/** A group's header: the program (kind square, short name), else the kinds of its script units; then its files. */
function groupHeaderHtml(group: UsesGroup, context: UsesContext) {
  const title = group.program ? `${kindBadge(group.program.kind, true)} ${programHtml(group.program, context)}` : `<span class="grp-units"></span>`;
  return `<div class="grp-h"><div class="grp-name"><div>${title}</div><div class="grp-files muted"></div></div><span class="grp-n muted"></span></div>`;
}

function useRowHtml(row: OccurrenceRow, context: UsesContext) {
  // A column write with literal values: `= 'S'`, one per row of a multi-row insert.
  const literals = row.values.map(v => literalText(v.valueKind, v.value)).filter(v => v !== null);
  const written = literals.length === 0 ? "" : `<div class="muted mono">= ${esc(literals.join(", "))}</div>`;
  const naming = rowNaming(row, context);
  const name = naming === "entity" ? entityLink(row.matched)
    : naming === "member" ? `<a class="member mono" href="${entityHref(row.matched!.key)}" title="${esc(row.matched!.display)}">${esc(row.matched!.name ?? row.written)}</a>`
    : naming === "written" ? `<span class="mono">${esc(row.written)}</span>` : "";
  // Grouped by program, a row in one of the program's routines says which.
  const routine = context.grouping === "program" ? enclosingRoutine(row) : null;
  const inRoutine = routine
    ? ` <span class="muted">${esc(t("usage.in"))}</span> <a class="mono" href="${entityHref(routine.key)}" title="${esc(routine.display)}">${esc(routine.name ?? routine.display)}</a>` : "";
  const head = name || inRoutine ? `<div class="w">${name}${inRoutine}</div>` : "";
  // The view column or view the row was reached through.
  const via = row.viaView ? `<div class="muted">${esc(t("usage.via"))} ${entityLink(row.matched)}</div>` : "";
  // Candidates are often overloads of one name: each shows as much of its parameters as tells it from the others.
  const candidateOptions = listNameOptions(row.candidates);
  const others = row.viaCandidate
    ? `<div class="muted">${esc(t("usage.candidates"))} ${row.candidates.map(c => entityLink(c, candidateOptions(c))).join(", ")}</div>` : "";
  const statement = shownStatement(row);
  const statementHtml = statement
    ? ` <span class="muted" title="${esc(statement)}">${esc(t("usage.inStatement." + statement))}</span>` : "";
  const status = row.status === "RESOLVED" ? "" : " " + statusBadge(row.status, row.reason);
  // Inside Forms code the line leads to the code page of its unit at its own line, the number it has there. A use
  // Forms makes without code is on no line: no link and no snippet, the row says Forms made it.
  const at = rowLine(row);
  const implicit = at === null ? `<div><span class="badge implicit" title="${esc(row.origin)}">${esc(originLabel("FORMS_IMPLICIT"))}</span></div>` : "";
  const link = at === null ? "" : lineLink(row.path, at.line, t("usage.at", { line: at.shown, column: at.column }), at.code);
  const snip = at === null ? `<span></span>`
    : `<button type="button" class="snip" title="${esc(t("source.show"))}" aria-label="${esc(t("source.showAt", { line: at.shown }))}" aria-expanded="false"></button>`;
  const statementLines = row.statement ? ` data-from="${row.statement.from}" data-to="${row.statement.to}"` : "";
  return `<div class="use${at === null ? "" : " opens"}" data-path="${esc(row.path)}"${at === null ? "" : ` data-line="${at.line}"`}${statementLines}>${snip}<span class="at">${link}</span>
    <div class="what"><div class="uline" hidden></div>${implicit}${head}${argumentsHtml(row.arguments)}${written}${via}${others}</div>
    <span class="how" title="${esc(row.roles.join(", "))}">${esc(row.roles.map(roleLabel).join(", "))}${statementHtml}${status}</span></div>`;
}

/** Lines of a statement shown above and below the row's own line, at most. */
const STATEMENT_ABOVE = 8;
const STATEMENT_BELOW = 4;

/**
 * The clicks of "who uses" rows, registered on the document by the page before its own listeners: a row's source
 * opens under it and closes with a click anywhere on the row (but on its links and buttons) or on its toggle, and a
 * `+N` chip shows the rest of the arguments. The source of a use in a SQL statement is the statement, cut at a few
 * lines around the row's own; elsewhere two lines around it.
 */
export function setupUseRows() {
  document.addEventListener("click", e => {
    const target = e.target as Element;
    const moreArgs = target.closest("button.more-args");
    if (moreArgs) {
      moreArgs.parentElement!.querySelectorAll(".arg[hidden]").forEach(arg => arg.removeAttribute("hidden"));
      moreArgs.remove();
      return;
    }
    let button = target.closest<HTMLElement>("button.snip");
    if (!button) {
      // The rest of the row opens it too, but its links and buttons, and a selection of its text.
      const row = target.closest<HTMLElement>(".use.opens");
      if (!row || target.closest("a, button, input, label") || getSelection()?.toString()) return;
      button = row.querySelector<HTMLElement>("button.snip");
      if (!button) return;
    }
    const row = button.closest<HTMLElement>(".use")!;
    const next = row.nextElementSibling;
    if (next?.classList.contains("snippet")) {
      next.remove();
      button.setAttribute("aria-expanded", "false");
      return;
    }
    row.insertAdjacentHTML("afterend", `<div class="snippet"></div>`);
    const shown = rowsShown.get(row);
    const line = Number(row.dataset.line);
    const mark = shown && ((text: string) => rowMark(shown, text));
    if (row.dataset.from) {
      const range = { from: Math.max(Number(row.dataset.from), line - STATEMENT_ABOVE), to: Math.min(Number(row.dataset.to), line + STATEMENT_BELOW) };
      void sourceLine(row.dataset.path!, line, row.nextElementSibling as HTMLElement, Math.max(line - range.from, range.to - line), mark, range);
    } else {
      void sourceLine(row.dataset.path!, line, row.nextElementSibling as HTMLElement, 2, mark);
    }
    button.setAttribute("aria-expanded", "true");
  });
}
