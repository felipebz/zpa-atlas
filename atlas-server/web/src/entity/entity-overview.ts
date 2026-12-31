import type {
    EntityDetail,
    EntitySummary,
    FormsGlobalModule,
    FormsInfo,
    KeyColumn,
    Member,
    TableKey
} from "../shared/api";
import type {DeclaredFact} from "../shared/declared-view";
import {memberType, parameterDefaults} from "../shared/declared-view";
import {docFromKey, docSummary} from "./doc-view";
import {
    entityLink,
    fillHtml,
    formsNameLink,
    kindBadge,
    kindLabel,
    listNameOptions,
    specBodyLinks
} from "../shared/entity-html";
import type {RoutineOrder, RoutineRow} from "./entity-view";
import {isBodyOwn, routineRows, usesGapKey} from "./entity-view";
import {columnPlace, referencedColumn, referencingColumn, shownDeleteRule} from "./keys-view";
import type {DataSourceView} from "../forms/forms-view";
import {blockView, formsName, globalUseRows, itemView} from "../forms/forms-view";
import {kindOrder} from "../shared/kinds";
import {
    codeBreaksHtml,
    entityHref,
    esc,
    fileHref,
    getOrPut,
    nameBreaksHtml,
    queryHref,
    scrollTable,
    stackCell
} from "../shared/html";
import {formatNumber, t} from "../shared/i18n";
import {sectionHead, specBodyGroups, SUBPROGRAM_KINDS} from "./entity-shared";

// The overview of an entity's page: its parameters, its contents, its triggers, its keys, what Forms does with it.

/**
 * A routine's parameters as a table (number, name, mode, type, and the default when one of them has one); each name
 * links to the parameter entity. On a phone it stacks (`table.stack`, see styles/stack.css): each parameter a block of its own,
 * the number and the name, then the mode, the type and the default, marked as such since the header row is gone.
 */
export function parametersHtml(entity: EntityDetail, params: { name: string; mode?: string; type: string }[]) {
  if (params.length === 0) return sectionHead(t("entity.parameters"), t("entity.parameters.line")) + `<p class="muted">${esc(t("entity.parameters.none"))}</p>`;
  const defaults = parameterDefaults(params, entity.children);
  const head = sectionHead(t("entity.parameters"), t(defaults ? "entity.parameters.lineDefaults" : "entity.parameters.line"));
  const byName = new Map(entity.children.map((m): [string, EntitySummary] => [m.entity.name, m.entity]));
  const unquoted = (name: string) => name.startsWith('"') && name.endsWith('"') ? name.slice(1, -1) : name;
  // The default in code, like the type beside it; what is said about it in words.
  const defaultCell = (fact: DeclaredFact | null) => {
    if (!fact) return `<td class="pdefault"></td>`;
    const cut = fact.cut ? ` <span class="note" title="${esc(t("entity.declared.cutTitle"))}">${esc(t("entity.declared.cut"))}</span>` : "";
    const from = fact.fromSpec ? ` <span class="note">${esc(t("entity.declared.fromSpec"))}</span>` : "";
    const spec = fact.spec === null ? "" : ` <span class="note">(${fact.spec === "" ? esc(t("entity.declared.specNone"))
      : fillHtml("entity.declared.specSays", { text: `<span class="mono">${codeBreaksHtml(fact.spec)}</span>` })})</span>`;
    return stackCell(`${codeBreaksHtml(fact.text)}${cut}${from}${spec}`, t("entity.parameters.default"), "mono pdefault");
  };
  return head + `<table class="params stack"><thead><tr><th class="num">${esc(t("entity.parameters.number"))}</th><th>${esc(t("entity.parameters.name"))}</th>` +
    `<th>${esc(t("entity.parameters.mode"))}</th><th>${esc(t("entity.parameters.type"))}</th>` +
    `${defaults ? `<th>${esc(t("entity.parameters.default"))}</th>` : ""}</tr></thead><tbody>${params.map((p, i) => {
      const child = byName.get(p.name) ?? byName.get(unquoted(p.name));
      // A name breaks only after an underscore, a type or default only where its code has a break point.
      const name = child ? `<a class="mono" href="${entityHref(child.key)}">${nameBreaksHtml(p.name)}</a>` : `<span class="mono">${nameBreaksHtml(p.name)}</span>`;
      // A parameter written without a mode is IN.
      const mode = p.mode ? esc(p.mode) : `<span class="muted">IN</span>`;
      const doc = child ? docSummary(entity.children.find(m => m.entity.key === child.key)?.documentation ?? []) : null;
      const docRow = !doc ? "" : `<tr class="pdoc"><td></td><td colspan="${defaults ? 4 : 3}">${esc(doc.text)}` +
        `${doc.from ? ` <span class="note">${esc(t(docFromKey(doc)!))}</span>` : ""}` +
        `${doc.more ? ` <a class="note" href="${entityHref(child!.key)}">${esc(t("doc.more"))}</a>` : ""}</td></tr>`;
      // A type breaks at the same points as a default: a dot, a percent sign, a comma (company.company_name%type).
      return `<tr${doc ? ` class="with-doc"` : ""}><td class="num">${i + 1}</td><td class="pname">${name}</td><td class="mono pmode">${mode}</td>` +
        `<td class="mono ptype">${codeBreaksHtml(p.type)}</td>` +
        `${defaults ? defaultCell(defaults[i]) : ""}</tr>${docRow}`;
    }).join("")}</tbody></table>`;
}

/** A row of the routines table: a routine's spec and body as one, its uses the sum of both. */
interface RoutineEntry extends RoutineRow {
  html: string;
}

let routines: RoutineEntry[] = [];
let routineOrder: RoutineOrder = "az";

function routineTableRows() {
  const shown = routineRows(routines, document.querySelector<HTMLInputElement>("#sec-routines .filter")?.value ?? "", routineOrder);
  return shown.length === 0 ? `<tr><td colspan="3" class="muted">${esc(t("entity.routines.none"))}</td></tr>` : shown.map(r => r.html).join("");
}

/**
 * The member tables: routines (procedures and functions together) with a filter and an order, then one table per other
 * kind; a Forms object of the module [forms] by its own name.
 */
export function contentsSections(members: Member[], forms: FormsInfo | null): string {
  const byKind = new Map<string, Member[]>();
  for (const member of members) getOrPut(byKind, member.entity.kind, () => []).push(member);
  const uses = (n: number) => `<td class="num">${esc(formatNumber(n))}</td>`;
  const head = (kindColumn: boolean) => `<thead><tr>${kindColumn ? `<th class="c-kind"></th>` : ""}<th>${esc(t("search.column.name"))}</th><th class="num">${esc(t("search.column.usages"))}</th></tr></thead>`;
  let html = "";
  const routineMembers = members.filter(m => SUBPROGRAM_KINDS.includes(m.entity.kind));
  if (routineMembers.length) {
    const options = listNameOptions(routineMembers.map(m => m.entity), { relative: true });
    routines = specBodyGroups(routineMembers, m => m.entity.key).map(g => {
      const shown = (g.spec ?? g.body)!.entity;
      const usages = (g.spec?.usages ?? 0) + (g.body?.usages ?? 0);
      return {
        name: shown.name, key: shown.key, usages,
        html: `<tr><td class="c-kind">${kindBadge(shown.kind, true)}</td><td>${entityLink(shown, { ...options(shown), noBadge: true })}` +
          `${specBodyLinks(g.spec?.entity ?? null, g.body?.entity ?? null)}</td>${uses(usages)}</tr>`
      };
    });
    html += `<section id="sec-routines" class="sec">${sectionHead(t("entity.routines"), t("entity.routines.line"))}
      <div class="tools"><input type="search" class="filter" placeholder="${esc(t("entity.routines.filter"))}" aria-label="${esc(t("entity.routines.filter"))}">
      <span class="seg" role="group" aria-label="${esc(t("entity.sort"))}"><button type="button" data-order="az" aria-pressed="true">${esc(t("entity.sort.az"))}</button>` +
      `<button type="button" data-order="uses" aria-pressed="false">${esc(t("entity.sort.uses"))}</button></span></div>
      <table class="members">${head(true)}<tbody>${routineTableRows()}</tbody></table></section>`;
  }
  const kinds = [...byKind].filter(([kind]) => !SUBPROGRAM_KINDS.includes(kind))
    .sort(([a], [b]) => kindOrder(a) - kindOrder(b) || (a < b ? -1 : a > b ? 1 : 0));
  for (const [kind, list] of kinds) {
    const title = t("entity.group." + kind) === "entity.group." + kind ? kindLabel(kind) : t("entity.group." + kind);
    const options = listNameOptions(list.map(m => m.entity), { relative: true });
    html += `<section id="sec-${esc(kind)}" class="sec">${sectionHead(title, t("entity.group.line"))}
      <table class="members">${head(false)}<tbody>${list.map(m => {
        // A package variable's or constant's type, or a column's datatype, follows its name, wrapping under it on a phone.
        const type = memberType(m);
        // A body's own variable, constant or type: marked private, never the "body" badge of a spec member's other half.
        // A Forms object, inside its module: its own name.
        const name = isBodyOwn(m.entity)
          ? `${entityLink(m.entity, { ...options(m.entity), noBodyBadge: true })} <span class="badge">${esc(t("entity.tag.private"))}</span>`
          : m.entity.kind.startsWith("FORMS_") ? formsNameLink(formsName(m.entity, forms)) : entityLink(m.entity, options(m.entity));
        const gap = usesGapKey(m.usesIncomplete);
        const gapBadge = gap === null ? "" : ` <span class="badge gap" title="${esc(t(gap))}">${esc(t("entity.tag.usesIncomplete"))}</span>`;
        return `<tr><td>${name}${gapBadge}${type === null ? "" : ` <span class="mono mtype">${esc(type)}</span>`}</td>${uses(m.usages)}</tr>`;
      }).join("")}</tbody></table></section>`;
  }
  return html;
}

export function triggersHtml(entity: EntityDetail, own: boolean) {
  if (entity.triggerEvents.length === 0) return "";
  const title = own ? "trigger.events" : "trigger.firing";
  return sectionHead(t(title), t(title + ".line")) + scrollTable(entity.triggerEvents.map(e =>
    `<tr>${own ? "" : `<td>${entityLink(e.trigger)}</td>`}<td>${esc(t("trigger.timing." + e.timing))}</td><td>${esc(e.level ? t("trigger.level." + e.level) : "")}</td>
     <td class="grow">${esc(e.event)}${e.column ? " " + esc(t("trigger.of")) + " " + entityLink(e.column) : ""}</td></tr>`).join(""), "compact stack");
}

/** What the rows of both key sections show of a key: a relation's own, or a foreign key referencing one. */
type KeyLike = Pick<TableKey, "name" | "enabled" | "table" | "relation" | "deleteRule"> & { columns: KeyColumn[] };

/** A key's name, with a badge when the constraint is disabled. */
function keyNameHtml(key: KeyLike) {
  const disabled = key.enabled ? "" : ` <span class="badge warn-badge" title="${esc(t("keys.disabledTitle"))}">${esc(t("keys.disabled"))}</span>`;
  return `<span class="mono">${nameBreaksHtml(key.name)}</span>${disabled}`;
}

/** The relation a key is on: a link to its entity, else its name, said not to be in the index. */
function keyTableHtml(key: KeyLike) {
  return key.relation ? entityLink(key.relation)
    : `<span class="mono">${codeBreaksHtml(key.table)}</span> <span class="muted">(${esc(t("keys.outside"))})</span>`;
}

/** A column of [key]: a link to its entity, else its name; [whole] names its table too (`HR.ORDERS.ORDER_ID`). */
function keyColumnHtml(key: KeyLike, column: KeyColumn, whole: boolean) {
  if (column.column) return entityLink(column.column, { relative: !whole });
  return `<span class="mono">${codeBreaksHtml(whole ? key.table + "." + column.name : column.name)}</span>`;
}

/** A key's columns in order, by name under the table the row names; [own], the page's column, marked. */
function keyColumnsHtml(key: KeyLike, own: string | null) {
  return key.columns.map(c => {
    const name = keyColumnHtml(key, c, false);
    return c.column !== null && c.column.key === own ? `<mark>${name}</mark>` : name;
  }).join(", ");
}

/** Where the page's column sits in a key of several columns (`column 2 of 2`); nothing for a key of one column. */
function columnPlaceHtml(place: { position: number; count: number } | null) {
  return place === null || place.count < 2 ? "" : ` <span class="muted">${esc(t("keys.position", place))}</span>`;
}

/** A foreign key's delete rule as SQL writes it, when other than `NO ACTION`. */
function deleteRuleHtml(key: KeyLike & { kind?: string }) {
  const rule = shownDeleteRule(key);
  return rule === null ? "" : ` <span class="mono">ON DELETE ${esc(rule)}</span>`;
}

/**
 * Where a foreign key points. On a relation's page: the referenced key's table and columns, and its name; on a
 * column's page ([own]), the column this one references, at its position in the referenced key. When the dictionary
 * did not give the referenced key, its name and a note saying so.
 */
function referenceHtml(fk: TableKey, own: string | null) {
  const target = fk.references;
  if (!target) return `→ <span class="mono">${codeBreaksHtml(fk.referencedName ?? "")}</span> <span class="muted">(${esc(t("keys.notGiven"))})</span>${deleteRuleHtml(fk)}`;
  const targetName = ` <span class="mono muted">${nameBreaksHtml(target.name)}</span>`;
  const column = own === null ? null : referencedColumn(fk, own);
  if (column) return `→ ${fillHtml("keys.references", { column: keyColumnHtml(target, column, true) })}${targetName}${deleteRuleHtml(fk)}`;
  return `→ ${keyTableHtml(target)} (${keyColumnsHtml(target, null)})${targetName}${deleteRuleHtml(fk)}`;
}

/**
 * A relation's keys, or the keys a column is a column of: per key its name, its kind, its columns in order (the page's
 * column marked, with its position) and, for a foreign key, what it references. A row wraps on a phone (`table.stack`).
 */
export function keysHtml(entity: EntityDetail, own: string | null) {
  if (entity.keys.length === 0) return "";
  return sectionHead(t("entity.keys"), t(own === null ? "entity.keys.line" : "entity.keys.lineColumn")) + scrollTable(entity.keys.map(k =>
    `<tr><td>${keyNameHtml(k)}</td><td>${esc(t("keys.kind." + k.kind))}</td>` +
    `<td class="grow">(${keyColumnsHtml(k, own)})${own === null ? "" : columnPlaceHtml(columnPlace(k, own))}</td>` +
    `<td class="grow">${k.kind === "FOREIGN_KEY" ? referenceHtml(k, own) : ""}</td></tr>`).join(""), "compact stack keys");
}

/**
 * The foreign keys that reference a relation's keys, or a column ([own]): per key its table and
 * columns (on a column's page, the column that references this one, with its position), its name, the key it
 * references and its delete rule. When the loading user may not have seen every table, a note says there may be more,
 * even over an empty list; a relation or column without a key it could be referenced by shows nothing.
 */
export function referencedByHtml(entity: EntityDetail, own: string | null) {
  const gap = entity.referencedByIncomplete?.[0] ?? null;
  if (entity.referencedBy.length === 0 && gap === null) return "";
  const note = gap === null ? "" : `<p class="uses-gap">${esc(t("keys.incomplete." + gap))}</p>`;
  const head = sectionHead(t("entity.referencedBy"), t(own === null ? "entity.referencedBy.line" : "entity.referencedBy.lineColumn")) + note;
  if (entity.referencedBy.length === 0) return head + `<p class="muted">${esc(t("keys.noneSeen"))}</p>`;
  return head + scrollTable(entity.referencedBy.map(fk => {
    const column = own === null ? null : referencingColumn(fk, entity.name);
    const columns = column ? keyColumnHtml(fk, column.column, false) + columnPlaceHtml(column) : `(${keyColumnsHtml(fk, null)})`;
    return `<tr><td>${keyTableHtml(fk)}</td><td class="grow">${columns}</td><td>${keyNameHtml(fk)}</td>` +
      `<td>→ <span class="mono">${codeBreaksHtml(fk.references)}</span>${deleteRuleHtml(fk)}</td></tr>`;
  }).join(""), "compact stack keys");
}

/** A block's data source or DML target: its relation linked, else its name as written, its type beside it unless a table. */
function dataSourceHtml(source: DataSourceView) {
  const name = source.entity ? entityLink(source.entity) : `<span class="mono">${codeBreaksHtml(source.written)}</span>`;
  return source.typeKey === null ? name : `${name} <span class="muted">(${esc(t(source.typeKey))})</span>`;
}

/**
 * What a Forms data block or item makes Forms query and write with no code: a block's relations, its four operations
 * (done by Forms, replaced by its trigger, not allowed, not followed) and its WHERE and ORDER BY as written; an item's
 * kind, its column and what Forms does with it. Nothing for any other object.
 */
export function formsDataHtml(entity: EntityDetail) {
  const fact = (label: string, value: string) => `<tr><th scope="row">${esc(t(label))}</th><td>${value}</td></tr>`;
  const clause = (label: string, text: string | null) => text === null ? "" : `<h3>${esc(t(label))}</h3><pre class="forms-clause">${esc(text)}</pre>`;
  if (entity.formsBlock) {
    const block = blockView(entity.formsBlock);
    const operations = block.operations.map(o => fact(o.operationKey,
      esc(t(o.stateKey)) + (o.trigger ? " " + formsNameLink(formsName(o.trigger, entity.forms)) : ""))).join("");
    return sectionHead(t("forms.data"), t("forms.data.blockLine")) +
      `<table class="forms-data compact"><tbody>${fact("forms.data.source", dataSourceHtml(block.source))}${fact("forms.data.target", dataSourceHtml(block.target))}` +
      `${operations}</tbody></table>${clause("forms.data.where", block.where)}${clause("forms.data.orderBy", block.orderBy)}`;
  }
  if (entity.formsItem) {
    const item = itemView(entity.formsItem);
    const rows = [fact("forms.data.kind", esc(t(item.kindKey)))];
    if (item.column !== null) rows.push(fact("forms.data.column", entityLink(item.column)));
    if (item.targetColumn !== null) rows.push(fact("forms.data.targetColumn", entityLink(item.targetColumn)));
    for (const done of item.done) rows.push(fact(done.key, esc(t(done.yes ? "forms.data.yes" : "forms.data.no"))));
    // An item that is no database item, or stands for no column (a button), has nothing Forms reads or writes.
    const none = item.column === null ? `<p class="muted">${esc(t(item.database ? "forms.data.noColumn" : "forms.data.notDatabase"))}</p>` : "";
    return sectionHead(t("forms.data"), t("forms.data.itemLine")) + `<table class="forms-data compact"><tbody>${rows.join("")}</tbody></table>${none}`;
  }
  return "";
}

/** The modules whose code uses a Forms global: each module, its file, and how many of its uses set and read the global. */
export function formsGlobalHtml(key: string, uses: FormsGlobalModule[]) {
  const count = (n: number, query: Record<string, string> | null) =>
    `<td class="num">${query === null ? esc(formatNumber(n)) : `<a href="${queryHref(query)}">${esc(formatNumber(n))}</a>`}</td>`;
  return sectionHead(t("forms.global"), t("forms.global.line")) + scrollTable(
    `<thead><tr><th>${esc(t("forms.global.module"))}</th><th>${esc(t("forms.global.file"))}</th>` +
    `<th class="num">${esc(t("forms.global.writes"))}</th><th class="num">${esc(t("forms.global.reads"))}</th></tr></thead><tbody>` +
    globalUseRows(key, uses).map(row => `<tr><td>${entityLink(row.module)}</td>` +
      `<td class="grow"><a class="mono" href="${fileHref(row.path)}">${esc(row.path).replaceAll("/", "/<wbr>")}</a></td>` +
      count(row.writes, row.writesQuery) + count(row.reads, row.readsQuery) + `</tr>`).join("") + `</tbody>`, "compact");
}

document.getElementById("contents")!.addEventListener("input", e => {
  if (!(e.target as Element).matches("#sec-routines .filter")) return;
  document.querySelector("#sec-routines tbody")!.innerHTML = routineTableRows();
});

document.getElementById("contents")!.addEventListener("click", e => {
  const button = (e.target as Element).closest<HTMLButtonElement>("#sec-routines button[data-order]");
  if (!button) return;
  routineOrder = button.dataset.order as RoutineOrder;
  for (const b of document.querySelectorAll("#sec-routines button[data-order]")) b.setAttribute("aria-pressed", String(b === button));
  document.querySelector("#sec-routines tbody")!.innerHTML = routineTableRows();
});
