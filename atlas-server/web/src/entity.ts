import type {
    Answer,
    ColumnPlace,
    Documentation,
    EntityDetail,
    EntitySummary,
    FormsGlobalModule,
    FormsInfo,
    GroupPage,
    KeyColumn,
    Member,
    OccurrencePage,
    Overload,
    PlaceGroup,
    PlaceGroupsPage,
    PlaceSource,
    TableKey,
    ValueGroup,
    Verdict,
    WrittenColumn,
    WrittenColumnsPage
} from "./api";
import {api, ApiFailure, columnPlaceGroups, errorMessage} from "./api";
import {codeLineNode} from "./code-line";
import {shownLine} from "./text-search";
import type {DeclaredFact} from "./declared-view";
import {declaredFacts, memberType, parameterDefaults, returnType} from "./declared-view";
import {docFromKey, docPlace, docSummary} from "./doc-view";
import {showBanner} from "./banner";
import {loadCodes, usageRoles} from "./codes";
import {
    entityLink,
    fillHtml,
    formsNameLink,
    kindBadge,
    kindLabel,
    listNameOptions,
    placeHtml,
    relationLabel,
    roleHint,
    roleLabel,
    specBodyLinks,
    statementLabel,
    statusHint,
    statusLabel,
    valueKindLabel
} from "./entity-html";
import type {Place, RoutineOrder, RoutineRow} from "./entity-view";
import {
    entityPath,
    entityTags,
    isBodyOwn,
    localOf,
    membersGapKey,
    places,
    routineRows,
    usageLineKey,
    usesGapKey
} from "./entity-view";
import {columnPlace, referencedColumn, referencingColumn, shownDeleteRule} from "./keys-view";
import {showFormsTree} from "./forms";
import type {DataSourceView} from "./forms-view";
import {blockView, firstUnit, FORMS_TREE_KINDS, formsCrumbs, formsName, globalUseRows, itemView} from "./forms-view";
import {kindOrder} from "./kinds";
import {
    codeBreaksHtml,
    entityHref,
    esc,
    fileHref,
    getOrPut,
    lineHref,
    lineLink,
    lineTitle,
    literalText,
    nameBreaksHtml,
    partBreaksHtml,
    queryHref,
    scrollTable,
    stackCell
} from "./html";
import {formatNumber, initI18n, t} from "./i18n";
import {
    compareNote,
    compareUnitText,
    DEFAULT_VERDICTS,
    type DetailPart,
    fileName,
    functionsCode,
    functionsText,
    groupCountsText,
    howText,
    moreText,
    optionSizedText,
    PLACE_SOURCES,
    placeDetail,
    placesTotal,
    rowAt,
    shownText,
    sizeShown,
    verdictButtons,
    VERDICTS,
    viewOf
} from "./places-view";
import {displayParts, parentKeyOf} from "./names";
import {currentProject, setPageTitle} from "./project";
import {browserStorage, recordOpened} from "./recent";
import type {UsesBlock} from "./uses";
import {setupUseRows, usesBlock} from "./uses";
import type {ScopeName, Side, UsesFilters} from "./uses-state";
import {usesFiltersOf, usesSearch} from "./uses-state";
import {focusedChip, refocus, renderChips} from "./facets";
import {announce, markBusy, markDone, showFailure} from "./region";
import {certaintyHtml, showReach} from "./answer-head";
import type {UrlChange} from "./url-state";
import {onUrlChange, withParams, writeUrl} from "./url-state";
import type {EntityView} from "./entity-views";
import {chosenView, firstView, READ_WRITTEN_KINDS, VIEWS, viewSearch} from "./entity-views";
import {selectTab, setupTabs} from "./tabs";
import {openImpact} from "./impact";
import {showUsageGroups} from "./uses-groups";
import {codeHalves} from "./code-view";
import {showEntityCode, stepCodeName} from "./entity-code";
import type {SignaturePart} from "./signature-view";
import {overloadSignatures} from "./signature-view";
import type {ReadsMatrix} from "./reads-view";
import {readsMatrix} from "./reads-view";
import type {UsesContext} from "./uses-view";

/** A spec and its body, either of which may be missing. */
interface SpecBody<T> {
  spec: T | null;
  body: T | null;
}

setupUseRows();

const key = new URLSearchParams(location.search).get("key") ?? "";
const SUBPROGRAM_KINDS = ["PROCEDURE", "FUNCTION"];
const VIEWED_KINDS = ["TABLE", "VIEW", "MATERIALIZED_VIEW", "OBJECT_TABLE", "UNKNOWN_RELATION", "COLUMN"];
const state: {
  roles: Set<string>; statuses: Set<string>; implementations: boolean; children: boolean; views: boolean; after: number | null;
  scopes: ScopeName[]; direct: UsesBlock | null; ambiguous: UsesBlock | null; own: string;
  /** The side listed, for a package or a type (null for other entities, which have no switch). */
  side: Side | null; kind: string; display: string;
  /** How the reader asked to see the uses (null: by routine when they are more than a page), and how they are shown. */
  grouping: "routine" | "list" | null; grouped: boolean;
} = {
  roles: new Set(), statuses: new Set(), implementations: false, children: false, views: false, after: null,
  scopes: [], direct: null, ambiguous: null, own: "", side: null, kind: "", display: "", grouping: null, grouped: false
};

/** A section's heading and the line saying what it holds. */
function sectionHead(title: string, line: string) {
  return `<h2>${esc(title)}</h2><p class="sec-line">${esc(line)}</p>`;
}

/** A list of entity links in columns under its heading. */
function linkList(title: string, line: string, items: string[]) {
  if (items.length === 0) return "";
  return sectionHead(title, line) + `<ul class="cols">${items.map(item => `<li>${item}</li>`).join("")}</ul>`;
}

/** A spec and its body (either may be missing) in their order, grouped by [keyOf]. */
function specBodyGroups<T>(list: T[], keyOf: (item: T) => string) {
  const groups = new Map<string, SpecBody<T>>();
  for (const item of list) {
    const k = keyOf(item);
    const parent = parentKeyOf(k);
    const group = getOrPut(groups, parent, () => ({ spec: null, body: null }));
    if (k === parent) group.spec = item;
    else group.body = item;
  }
  return [...groups.values()];
}

/**
 * One fact of what the declaration says, the text as written in code: a cut text links the definition's line, where
 * the whole one is; a default taken from the spec says so; a body that differs from its spec says what the spec says.
 */
function declaredFactHtml(fact: DeclaredFact, entity: EntityDetail) {
  let html = fillHtml("entity.declared." + fact.label, { text: `<code class="decl">${esc(fact.text)}</code>` });
  const definition = entity.definitions[0];
  if (fact.cut) {
    html += definition && !fact.fromSpec
      ? ` <a href="${lineHref(definition.path, definition.span.startLine, definition.code)}" ` +
        `title="${esc(t("entity.declared.cutTitle"))}">${esc(t("entity.declared.whole"))}</a>`
      : ` <span class="muted" title="${esc(t("entity.declared.cutTitle"))}">${esc(t("entity.declared.cut"))}</span>`;
  }
  if (fact.fromSpec) html += ` <span class="muted">${esc(t("entity.declared.fromSpec"))}</span>`;
  if (fact.spec !== null) {
    html += ` <span class="muted">(${fact.spec === "" ? esc(t("entity.declared.specNone"))
      : fillHtml("entity.declared.specSays", { text: `<code class="decl">${esc(fact.spec)}</code>` })})</span>`;
  }
  return html;
}

/**
 * The header: the path from the schema, the title with its kind and tags, a routine's parameter names and a function's
 * return type, what a declaration says (type, default or initial value), where it is (the spec and the body, each half
 * linking to its page when it is another; inside Forms code, the code page at the line), its uses, and the actions. A
 * Forms object reads as in the Form Builder: its own name, under its module's title and the objects that hold it, the
 * full path as the tooltip; a module by its title, its file (its code a link away) the first fact; a global, which
 * belongs to no module, as its code writes it (`:GLOBAL.ROUTE_USER`), with nothing above it.
 */
function headerHtml(entity: EntityDetail, direct: number) {
  const path = entityPath(entity);
  const forms = entity.forms;
  // A Forms global belongs to no module and has no schema: named as its code writes it, with nothing above it.
  const global = entity.kind === "FORMS_GLOBAL";
  const formsNamed = forms !== null || global;
  // A Forms object's path starts at its module: it has no schema.
  const crumbs = [
    ...(global ? [] : forms !== null ? formsCrumbs(entity).map(name => formsNameLink(name)) : [
      `<span>${esc(t("entity.schema", { schema: path.schema ?? t("entity.schemaUnknown") }))}</span>`,
      // A holder shows its name only: the link already leads to the right overload.
      ...path.ancestors.map(a => `<a href="${entityHref(a.key)}" title="${esc(a.display)}">${esc(a.name)}</a>`)
    ]),
    `<span aria-current="page">${esc(formsNamed ? formsName(entity, forms).label : path.name)}</span>`
  ];
  const parts = displayParts(entity.display, entity.name);
  const title = formsNamed ? formsName(entity, forms).label : parts.base;
  const tags = entityTags(entity).map(tag => tag === "external"
    ? `<span class="badge external">${esc(t("entity.external"))}</span>`
    : tag === "private" ? `<span class="badge">${esc(t("entity.tag.private"))}</span>` : `<span class="badge">${esc(t("entity.overload.body"))}</span>`);
  const returns = returnType(entity.kind, entity.declared);
  const overloads = specBodyGroups(entity.overloads, o => o.entity.key);
  const returnsHtml = returns === null ? "" : ` return ${esc(returns)}`;
  let signature = "";
  if (overloads.length >= 2) signature = overloadSwitchHtml(entity, overloads, returnsHtml);
  else if (SUBPROGRAM_KINDS.includes(entity.kind) && parts.params !== null) {
    signature = `<div class="ent-sig">(${esc(parts.params.map(p => p.name).join(", "))})${returnsHtml}</div>`;
  }
  const declared = declaredFacts(entity.kind, entity.declared).map(f => `<span>${declaredFactHtml(f, entity)}</span>`);
  const statusOf = (p: Place) => p.partner ? null : entity.definitions.find(d => d.path === p.path && d.span.startLine === p.line)?.status ?? null;
  // The uses become the "Used by" section's total once it loads (with a package's members, or a routine's other half).
  const facts = [...places(entity).map(p => placeHtml(p, entity, statusOf(p))), `<span id="ent-uses">${esc(t("search.usages", { count: direct }))}</span>`];
  // A Forms module's file, whose code the file page shows: its first piece of code once the tree says which.
  if (forms !== null && entity.kind === "FORMS_MODULE") {
    facts.unshift(fillHtml("forms.file", {
      path: `<a class="mono" id="formsFile" href="${fileHref(forms.path)}">${esc(forms.path).replace(/\//g, "/<wbr>")}</a>`
    }));
  }
  // A body's own variable, constant or type is not part of the package's interface: said in words, first.
  if (isBodyOwn(entity)) facts.unshift(`<span class="private-note">${esc(t("entity.privateBody"))}</span>`);
  // A routine's own variable or constant: whose it is, first.
  const local = localOf(entity);
  if (local) facts.unshift(fillHtml("entity.localOf." + entity.kind, { routine: `<a class="mono" href="${entityHref(local.key)}">${esc(local.name)}</a>` }));
  // Uses the index could not record cannot be ruled out: said beside the count, so it is not read as the whole answer.
  const gap = usesGapKey(entity.usesIncomplete);
  if (gap !== null) facts.push(`<span class="uses-gap">${esc(t(gap))}</span>`);
  // A type whose attribute list may be partial says so: its contents are not the whole shape.
  const members = membersGapKey(entity.membersIncomplete);
  if (members !== null) facts.push(`<span class="uses-gap">${esc(t(members))}</span>`);
  return `<nav class="crumbs" aria-label="${esc(t("entity.path"))}">${crumbs.join(`<span class="sep" aria-hidden="true">›</span>`)}</nav>
    <div class="ent-title"><h1><span class="ename" title="${esc(entity.display)}"><span class="name">${nameBreaksHtml(title)}</span></span></h1>${kindBadge(entity.kind)}${tags.join("")}</div>
    ${signature}
    ${declared.length ? `<div class="ent-decl">${declared.join("")}</div>` : ""}
    <div class="ent-facts">${facts.map(f => `<span>${f}</span>`).join("")}</div>
    <div class="ent-actions"><a class="button" id="openQuery" href="${queryHref({ entity: entity.key })}">${esc(t("entity.openUses"))}</a>` +
    `<button class="copy quiet" title="${esc(entity.key)}">${esc(t("entity.copyKey"))}</button></div>`;
}

/**
 * The documentation under the header: each comment as written (its line breaks and indentation kept), what it is (the
 * other half's is marked) and a link to its line (inside Forms code, its unit's own line on the code page); a long one
 * folds, with "more".
 */
function documentationHtml(docs: Documentation[]) {
  return docs.map(doc => {
    const from = docFromKey(doc);
    const said = docPlace(doc);
    const place = `<a href="${lineHref(doc.path, doc.line, doc.code)}" title="${esc(lineTitle(doc.path, doc.line, doc.code))}">` +
      `${esc(t(said.key, { line: said.line }))}</a>`;
    return `<div class="doc"><div class="doc-src">${from ? `<b>${esc(t(from))}</b> · ` : ""}${place}</div>` +
      `<pre class="doc-text folded">${esc(doc.text)}</pre><button type="button" class="doc-more quiet" aria-expanded="false" hidden>${esc(t("doc.more"))}</button></div>`;
  }).join("");
}

/** Shows "more" under each folded comment taller than the fold, and opens or closes it. */
function setupDocFolds(container: HTMLElement) {
  for (const doc of container.querySelectorAll<HTMLElement>(".doc")) {
    const text = doc.querySelector<HTMLElement>(".doc-text")!;
    const button = doc.querySelector<HTMLButtonElement>(".doc-more")!;
    button.hidden = text.scrollHeight <= text.clientHeight + 1;
    button.addEventListener("click", () => {
      const open = text.classList.toggle("folded") === false;
      button.setAttribute("aria-expanded", String(open));
      button.textContent = t(open ? "doc.less" : "doc.more");
    });
  }
}

/**
 * A routine's parameters as a table (number, name, mode, type, and the default when one of them has one); each name
 * links to the parameter entity. On a phone it stacks (`table.stack`, see app.css): each parameter a block of its own,
 * the number and the name, then the mode, the type and the default, marked as such since the header row is gone.
 */
function parametersHtml(entity: EntityDetail, params: { name: string; mode?: string; type: string }[]) {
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

/**
 * The routine's parameters as its overloads tell it from the others, with types, the parameters that differ marked;
 * opening on every overload, the one shown marked, each a link to its spec and its body that keeps the view shown.
 */
function overloadSwitchHtml(entity: EntityDetail, groups: SpecBody<Overload>[], returnsHtml: string) {
  const shown = (g: SpecBody<Overload>) => (g.spec ?? g.body)!.entity;
  const signatures = overloadSignatures(groups.map(g => shown(g).display), entity.name);
  const listHtml = (parts: SignaturePart[]) =>
    "(" + parts.map(p => p.differs ? `<mark class="differs">${esc(p.text)}</mark>` : esc(p.text)).join(", ") + ")";
  const at = groups.findIndex(g => g.spec?.self || g.body?.self);
  const href = (key: string) => entityHref(key) + "&view=" + currentView;
  const link = (o: Overload | null, label: string) => {
    if (!o) return "";
    const current = o.self ? ' aria-current="page"' : "";
    return ` <a href="${href(o.entity.key)}"${current} aria-label="${esc(t(label) + " " + o.entity.display)}">${esc(t(label))}</a>`;
  };
  const items = groups.map((g, i) =>
    `<li${i === at ? ' class="current"' : ""}><span class="mono">${listHtml(signatures[i])}</span>${link(g.spec, "entity.overload.spec")}${link(g.body, "entity.overload.body")}</li>`);
  return `<details class="overloads"><summary><span class="overload-at">${esc(t("entity.overloadAt", { at: at + 1, count: groups.length }))}</span> ` +
    `<span class="ent-sig">${listHtml(signatures[Math.max(at, 0)])}${returnsHtml}</span></summary>` +
    `<ul>${items.join("")}</ul></details>`;
}

/** A row of the routines table: a routine's spec and body as one, its uses the sum of both. */
interface RoutineEntry extends RoutineRow {
  html: string;
}

let routines: RoutineEntry[] = [];
let routineOrder: RoutineOrder = "az";
/** Whether the header shows the first load's total of "Used by" yet; later loads, with filters, leave it. */
let headerCounted = false;

function routineTableRows() {
  const shown = routineRows(routines, document.querySelector<HTMLInputElement>("#sec-routines .filter")?.value ?? "", routineOrder);
  return shown.length === 0 ? `<tr><td colspan="3" class="muted">${esc(t("entity.routines.none"))}</td></tr>` : shown.map(r => r.html).join("");
}

/**
 * The member tables: routines (procedures and functions together) with a filter and an order, then one table per other
 * kind; a Forms object of the module [forms] by its own name.
 */
function contentsSections(members: Member[], forms: FormsInfo | null): string {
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

function triggersHtml(entity: EntityDetail, own: boolean) {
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
function keysHtml(entity: EntityDetail, own: string | null) {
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
function referencedByHtml(entity: EntityDetail, own: string | null) {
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
function formsDataHtml(entity: EntityDetail) {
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
function formsGlobalHtml(key: string, uses: FormsGlobalModule[]) {
  const count = (n: number, query: Record<string, string> | null) =>
    `<td class="num">${query === null ? esc(formatNumber(n)) : `<a href="${queryHref(query)}">${esc(formatNumber(n))}</a>`}</td>`;
  return sectionHead(t("forms.global"), t("forms.global.line")) + scrollTable(
    `<thead><tr><th>${esc(t("forms.global.module"))}</th><th>${esc(t("forms.global.file"))}</th>` +
    `<th class="num">${esc(t("forms.global.writes"))}</th><th class="num">${esc(t("forms.global.reads"))}</th></tr></thead><tbody>` +
    globalUseRows(key, uses).map(row => `<tr><td>${entityLink(row.module)}</td>` +
      `<td class="grow"><a class="mono" href="${fileHref(row.path)}">${esc(row.path).replace(/\//g, "/<wbr>")}</a></td>` +
      count(row.writes, row.writesQuery) + count(row.reads, row.readsQuery) + `</tr>`).join("") + `</tbody>`, "compact");
}

function renderEntity(entity: EntityDetail) {
  setPageTitle(t("page.entity.titleWith", { name: formsName(entity, entity.forms).label }));
  recordOpened(browserStorage(), currentProject(), entity);
  const set = (id: string, html: string) => { document.getElementById(id)!.innerHTML = html; };
  const u = entity.usage;
  const direct = u.byStatus.reduce((n, c) => n + c.count, 0);
  set("header", headerHtml(entity, direct));
  const documentation = document.getElementById("documentation")!;
  documentation.innerHTML = documentationHtml(entity.documentation);
  setupDocFolds(documentation);
  const params = SUBPROGRAM_KINDS.includes(entity.kind) ? displayParts(entity.display, entity.name).params ?? [] : null;
  set("parameters", params === null ? "" : parametersHtml(entity, params));
  // A subprogram's parameters are in its parameter table, not repeated under its contents; a Forms module's, block's
  // or item's objects are in its tree.
  const tree = FORMS_TREE_KINDS.includes(entity.kind);
  const members = params !== null ? entity.children.filter(m => m.entity.kind !== "PARAMETER")
    : tree ? entity.children.filter(m => !m.entity.kind.startsWith("FORMS_")) : entity.children;
  const contents = contentsSections(members, entity.forms);
  set("contents", contents);
  // The objects of a Forms module, block or item; a module's file then leads to its first piece of code.
  if (tree) {
    void showFormsTree(document.getElementById("forms")!, entity.key).then(shown => {
      const file = document.getElementById("formsFile") as HTMLAnchorElement | null;
      const unit = shown && firstUnit(shown);
      if (file && unit && entity.forms) file.href = fileHref(entity.forms.path, unit);
    });
  }
  // What a Forms data block or item makes Forms query and write with no code.
  set("formsData", formsDataHtml(entity));
  // A Forms global, used in many modules: each one, its file, how often it sets and reads the global.
  set("formsGlobal", entity.formsGlobal?.length ? formsGlobalHtml(entity.key, entity.formsGlobal) : "");
  // Inside its module a Forms object is named by its own name, the full path as the tooltip.
  const inModule = (e: EntitySummary) => entity.forms !== null && e.key.startsWith(entity.forms.module.key + "/");
  set("relations", linkList(t("entity.relations"), t("entity.relations.line"), entity.relations.map(r =>
    `<span title="${esc(r.kind)}">${esc(relationLabel(r.kind))}</span> ${r.direction === "OUT" ? "→" : "←"} ` +
    (inModule(r.entity) ? formsNameLink(formsName(r.entity, entity.forms)) : entityLink(r.entity)))));
  // A trigger lists its events; a relation or a column, the triggers that fire on it.
  const own = entity.kind === "TRIGGER";
  set("triggers", triggersHtml(entity, own));
  // A view's base relations, and the views over a relation: both from the SQL reads of the view queries.
  set("viewReads", linkList(t("entity.reads"), t("entity.reads.line"), entity.reads.map(e => entityLink(e))));
  set("views", linkList(t("entity.views"), t("entity.views.line"), entity.views.map(e => entityLink(e))));
  // A view column's sources, and the view columns computed from a column: one hop of the stored lineage.
  set("baseColumns", linkList(t("entity.baseColumns"), t("entity.baseColumns.line"), entity.baseColumns.map(e => entityLink(e))));
  set("viewColumns", linkList(t("entity.viewColumns"), t("entity.viewColumns.line"), entity.viewColumns.map(e => entityLink(e))));
  // A PL/SQL target: the columns whose value is read into it.
  set("receives", linkList(t("receives.title"), t("receives.line"), entity.receives.map(e => entityLink(e))));
  // The dictionary's keys: a relation's own and those referencing it; a column's, those it is in and those referencing it.
  const column = entity.kind === "COLUMN" ? entity.key : null;
  set("keys", keysHtml(entity, column));
  set("referencedBy", referencedByHtml(entity, column));
  document.getElementById("usage")!.hidden = false;
  void showReach(document.getElementById("usesReach")!, entity.key);
  document.querySelector("#usage > .sec-line")!.textContent = t(usageLineKey(entity.kind));
  // Under the total too: the list below may not be every use.
  const usesGap = document.getElementById("usesGap")!;
  const gapKey = usesGapKey(entity.usesIncomplete);
  usesGap.hidden = gapKey === null;
  usesGap.textContent = gapKey === null ? "" : t(gapKey);

  state.own = u.asCandidate > 0
    ? t("usage.summary", { direct: t("usage.direct", { count: direct }), candidate: t("usage.candidate", { count: u.asCandidate }) })
    : t("usage.direct", { count: direct });

  // A parameter follows the same parameter of its routine's spec or body: its uses are on the body's side.
  state.implementations = [...SUBPROGRAM_KINDS, "PACKAGE", "PARAMETER"].includes(entity.kind);
  state.children = ["PACKAGE", "TYPE"].includes(entity.kind);
  // A package or a type lists the uses from other programs first; its own spec and body are the other side.
  state.kind = entity.kind;
  state.display = entity.display;
  state.side = ["PACKAGE", "TYPE"].includes(entity.kind) ? "OUTSIDE" : null;
  state.scopes = [
    [...SUBPROGRAM_KINDS, "PACKAGE", "PARAMETER"].includes(entity.kind) && "implementations",
    entity.children.length > 0 && "children",
    VIEWED_KINDS.includes(entity.kind) && "views"
  ].filter((scope): scope is ScopeName => Boolean(scope));
  // What the section shows first; the address may ask for other filters.
  firstFilters = currentFilters();
  applyFilters(usesFiltersOf(location.search, firstFilters, state.scopes));
  const grouping = new URLSearchParams(location.search).get("group");
  state.grouping = grouping === "routine" || grouping === "list" ? grouping : null;

  // What a parameter is passed and what a column is written: the same groups, from different rows.
  const valuesTitle = entity.kind === "PARAMETER" ? "values.title.passed" : entity.kind === "COLUMN" ? "values.title.written" : null;
  if (valuesTitle) loadValues(valuesTitle);
  // Where a column's value is read into in PL/SQL, compared with the column's size: the places where it lands alone
  // count for the section, those where it is one part of a concatenation join the list when the reader asks.
  const placeCount = entity.kind === "COLUMN" ? placesTotal(entity.placesByClass) : 0;
  const joinedCount = entity.kind === "COLUMN" ? entity.concatenatedPlaces : 0;
  if (placeCount + joinedCount > 0) setupPlaces(placeCount === 0);
  if (entity.kind === "COLUMN") loadWritten();

  // A column's places sit with where its value goes until their first page says the column has a size to compare.
  if (placeCount + joinedCount > 0) document.getElementById("view-flow")!.append(document.getElementById("places")!);
  const overview = [...document.getElementById("view-overview")!.children].some(section => section.innerHTML.trim() !== "");
  offered = [
    ...(overview || tree ? ["overview" as const] : []),
    "uses",
    ...(codeHalves(entity).length > 0 ? ["code" as const] : []),
    ...(READ_WRITTEN_KINDS.has(entity.kind) || valuesTitle ? ["reads" as const] : []),
    ...(entity.kind === "COLUMN" ? ["flow" as const] : []),
    "impact"
  ];
  counts.uses = direct;
  counts.size = placeCount;
  firstOffered = firstView(entity.kind, offered, direct);
  shownEntity = entity;
  showView(chosenView(location.search, offered, firstOffered, sectionView(location.hash)), "replace");
  followSection();
}

/** The views the entity has, the one it opens on, the one shown, and the counts their tabs show. */
let offered: EntityView[] = [];
let firstOffered: EntityView = "uses";
let currentView: EntityView = "uses";
const counts: Partial<Record<EntityView, number>> = {};

/** The view a section is in (`#places`), for a link to it; null for none. */
function sectionView(hash: string): EntityView | null {
  const section = hash.length > 1 ? document.getElementById(decodeURIComponent(hash.slice(1))) : null;
  return (section?.closest<HTMLElement>(".ent-view")?.dataset.view as EntityView | undefined) ?? null;
}

/** The tabs of the views offered, the one shown selected; none when there is one view only. */
function renderTabs() {
  const tabs = document.getElementById("tabs")!;
  const focused = tabs.contains(document.activeElement);
  tabs.hidden = offered.length < 2;
  tabs.innerHTML = offered.map(view => {
    const count = counts[view] === undefined ? "" : ` <span class="count">${esc(formatNumber(counts[view]))}</span>`;
    return `<button type="button" role="tab" data-view="${view}" id="tab-${view}" aria-controls="view-${view}">${esc(t("view." + view))}${count}</button>`;
  }).join("");
  selectTab(tabs, "view", currentView);
  if (focused) document.getElementById("tab-" + currentView)!.focus();
}

/**
 * Shows [view], the others hidden, its tab selected and the address naming it ([change]); the impact loads the first
 * time it is shown, and so do the reads and writes.
 */
function showView(view: EntityView, change: UrlChange) {
  currentView = view;
  for (const panel of document.querySelectorAll<HTMLElement>(".ent-view")) {
    panel.hidden = panel.dataset.view !== view;
    panel.setAttribute("aria-labelledby", "tab-" + panel.dataset.view);
  }
  renderTabs();
  writeUrl(location.pathname + viewSearch(location.search, view, firstOffered) + location.hash, change);
  if (view === "impact") openImpact();
  if (view === "reads") void showReadsWrites();
  if (view === "code" && !codeOpened && shownEntity) {
    codeOpened = true;
    void showEntityCode(document.getElementById("code")!, shownEntity, new URLSearchParams(location.search).get("half"),
      half => writeUrl(location.pathname + withParams(location.search, { half }) + location.hash, "replace"));
  }
}

/** The entity shown, for its code, and whether its code has been read. */
let shownEntity: EntityDetail | null = null;
let codeOpened = false;
let pressedG = 0;

/**
 * The page's keys: `g` then `c`, `u` or `i` opens the code, the uses or the impact; in the code, `n` and `N` move to
 * the next and previous name, `s` and `b` show the spec and the body, `o` the whole of the object the code is in.
 */
document.addEventListener("keydown", e => {
  if (e.ctrlKey || e.metaKey || e.altKey || (e.target as Element).closest("input, textarea, select, [contenteditable]")) return;
  if (e.key === "g") { pressedG = Date.now(); return; }
  const jump: Record<string, EntityView> = { c: "code", u: "uses", i: "impact" };
  if (jump[e.key] && Date.now() - pressedG < 1000 && offered.includes(jump[e.key])) {
    pressedG = 0;
    showView(jump[e.key], "push");
    document.getElementById("tab-" + jump[e.key])?.focus();
    return;
  }
  if (currentView !== "code") return;
  if (e.key === "n" || e.key === "N") {
    e.preventDefault();
    stepCodeName(e.key === "n" ? 1 : -1);
    return;
  }
  const keyed: Record<string, string> = { s: '#code button[data-half="spec"]', b: '#code button[data-half="body"]', o: "#code a.code-whole" };
  if (keyed[e.key]) document.querySelector<HTMLElement>(keyed[e.key])?.click();
});

let readsAsked = false;

/**
 * How the code reads and writes the entity: its uses (those the index resolved to it) by the kind of SQL statement they
 * are in and by role, each count leading to those uses on the Uses page. Read the first time the view opens.
 */
async function showReadsWrites() {
  if (readsAsked) return;
  readsAsked = true;
  const target = document.getElementById("readsWrites")!;
  const head = sectionHead(t("reads.title"), t("reads.line"));
  target.innerHTML = head + `<p class="muted">${esc(t("banner.loading"))}</p>`;
  markBusy(target);
  const scope = ["SELF", ...(firstFilters?.scopes ?? []).map(s => s.toUpperCase())].join(",");
  try {
    const page = (await api<Answer<GroupPage>>("api/occurrences/groups", { key, scope, groupBy: "STATEMENT_KIND,ROLE", candidates: false, limit: 500 })).result;
    target.innerHTML = head + readsWritesHtml(readsMatrix(page.groups));
  } catch (e) {
    target.innerHTML = head + `<p class="failure"></p>`;
    showFailure(target.querySelector<HTMLElement>(".failure")!, e, () => { readsAsked = false; void showReadsWrites(); });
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

/** Offers [view] once what it holds is known (the size, from the first page of the places). */
function offerView(view: EntityView) {
  if (!offered.includes(view)) offered.splice(VIEWS.filter(v => offered.includes(v) || v === view).indexOf(view), 0, view);
  renderTabs();
}

setupTabs(document.getElementById("tabs")!, "view", value => showView(value as EntityView, "replace"));

/**
 * A link to a section (`#places`) is followed once that section has loaded, and kept in view while what is above it
 * loads, until the reader scrolls or presses a key.
 */
function followSection() {
  let wanted = location.hash.length > 1 ? document.getElementById(decodeURIComponent(location.hash.slice(1))) : null;
  if (!wanted?.closest(".ent-view")) return;
  const stop = () => { wanted = null; };
  for (const type of ["wheel", "touchstart", "keydown", "mousedown"]) addEventListener(type, stop, { once: true, passive: true });
  new ResizeObserver(() => {
    if (wanted && wanted.offsetHeight > 0) wanted.scrollIntoView();
  }).observe(document.getElementById("content")!);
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

document.getElementById("header")!.addEventListener("click", async e => {
  const button = (e.target as Element).closest<HTMLButtonElement>("button.copy");
  if (!button) return;
  if (!navigator.clipboard) {
    prompt(t("entity.copyKey"), key);
    return;
  }
  try {
    await navigator.clipboard.writeText(key);
  } catch {
    prompt(t("entity.copyKey"), key);
    return;
  }
  button.textContent = t("entity.copied");
  setTimeout(() => { button.textContent = t("entity.copyKey"); }, 1500);
});

// ---- values passed to a parameter or written to a column ----------------------------------------------------------

const VALUES_SHOWN = 20;

function valueLabel(group: ValueGroup) {
  const literal = literalText(group.valueKind, group.value);
  if (literal !== null) return `<span class="mono">${esc(literal)}</span>`;
  if (group.valueKind === "NAME") return `<span class="mono">${esc(group.value)}</span>${namedHtml(group)}`;
  if (group.valueKind === "FIELD") return fillHtml(group.field ? "values.field" : "values.fieldUnknown", {
    field: `<span class="mono">${esc(group.field ?? "")}</span>`, record: `<span class="mono">${esc(group.value)}</span>`
  }) + namedHtml(group);
  return `<span class="muted">${esc(t("values.kind." + group.valueKind))}</span>`;
}

/**
 * What a `NAME` or `FIELD` group names, when the index knows it: the entity (for a record written whole, the record),
 * and the column a row record's field stands for or why it is not known.
 */
function namedHtml(group: ValueGroup) {
  const parts: string[] = [];
  if (group.entity) parts.push(fillHtml("values.names", { entity: entityLink(group.entity) }));
  if (group.column) parts.push(fillHtml("values.column", { column: entityLink(group.column) }));
  else if (group.columnReason) parts.push(esc(t("values.columnUnknown", { reason: group.columnReason })));
  return parts.length === 0 ? "" : ` <span class="muted">${parts.join(" · ")}</span>`;
}

function valueRowsHtml(groups: ValueGroup[], from: number, to: number) {
  return groups.slice(from, to).map((g, offset) => {
    const i = from + offset;
    return `<tr><td><span class="badge" title="${esc(g.valueKind)}">${esc(valueKindLabel(g.valueKind))}</span></td>${stackCell(valueLabel(g), null, "grow")}` +
      `${stackCell(esc(formatNumber(g.count)), t("values.count"))}<td><a href="#" data-group="${i}">${esc(t("values.sites"))}</a></td></tr>
      <tr hidden data-calls="${i}"><td colspan="4" class="whole"><button class="more" hidden>${esc(t("usage.more"))}</button></td></tr>`;
  }).join("");
}

async function loadValues(title: string) {
  const target = document.getElementById("values")!;
  const head = sectionHead(t(title), t(title.replace(".title.", ".line.")));
  const groups = (await api<Answer<ValueGroup[]>>("api/values", { key })).result;
  if (groups.length === 0) {
    target.innerHTML = head + `<p class="muted">${esc(t("values.none"))}</p>`;
    return;
  }
  target.innerHTML = head + `<div class="scroll"><table class="compact stack"><tbody>${valueRowsHtml(groups, 0, VALUES_SHOWN)}</tbody></table></div>` +
    (groups.length > VALUES_SHOWN ? `<p><a href="#" data-show-all>${esc(t("values.showAll", { count: groups.length }))}</a></p>` : "");
  const blocks = new Map<number, UsesBlock>();
  target.addEventListener("click", e => {
    if ((e.target as Element).closest("a[data-show-all]")) {
      e.preventDefault();
      target.querySelector("tbody")!.insertAdjacentHTML("beforeend", valueRowsHtml(groups, VALUES_SHOWN, groups.length));
      (e.target as Element).closest("p")!.remove();
      return;
    }
    const link = (e.target as Element).closest<HTMLAnchorElement>("a[data-group]");
    if (link) {
      e.preventDefault();
      const index = Number(link.dataset.group);
      const row = target.querySelector<HTMLTableRowElement>(`tr[data-calls="${index}"]`)!;
      row.hidden = !row.hidden;
      if (!row.hidden && !blocks.has(index)) {
        const block = usesBlock();
        blocks.set(index, block);
        row.firstElementChild!.prepend(block.element);
        loadValueSites(groups[index], block, row, null);
      }
      return;
    }
    const more = (e.target as Element).closest<HTMLButtonElement>("tr[data-calls] button.more");
    if (more) {
      const index = Number(more.closest("tr")!.dataset.calls);
      loadValueSites(groups[index], blocks.get(index)!, more.closest("tr")!, more.dataset.after);
    }
  });
}

/** One page of the calls or writes that give [group]'s value, appended to its "who uses" [block]. */
async function loadValueSites(group: ValueGroup, block: UsesBlock, row: Element, after: string | null | undefined) {
  const page = (await api<Answer<OccurrencePage>>("api/value-sites", {
    key, kind: group.valueKind, value: group.value, entity: group.entity?.key, field: group.field, column: group.column?.key,
    columnReason: group.columnReason, after, limit: 100
  })).result;
  block.append(page.rows);
  const more = row.querySelector<HTMLButtonElement>("button.more")!;
  more.hidden = page.nextAfter === null;
  if (page.nextAfter !== null) more.dataset.after = String(page.nextAfter);
}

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
async function loadWritten() {
  const target = document.getElementById("written")!;
  const head = sectionHead(t("written.title"), t("written.line"));
  const page = (await api<Answer<WrittenColumnsPage>>("api/written-columns", { key, limit: 1000 })).result;
  const notFollowed = page.notFollowed.reduce((sum, c) => sum + c.count, 0);
  const note = (page.nextOffset !== null ? `<p class="muted">${esc(t("written.cut", { count: page.rows.length }))}</p>` : "") +
    (notFollowed > 0 ? `<p class="muted">${esc(t("written.notFollowed", { count: notFollowed }))}</p>` : "");
  target.innerHTML = head + (page.rows.length === 0 ? `<p class="muted">${esc(t("written.none"))}</p>`
    : `<div class="scroll"><table class="compact stack"><tbody>${page.rows.map(writtenRowHtml).join("")}</tbody></table></div>`) + note;
}

// ---- the places a column's value is read into ------------------------------------------------------------------------

/** Routines per page of places. */
const PLACE_GROUPS = 15;
/** How long a keystroke in the size or the words waits for the next before the places are asked again, in milliseconds. */
const PLACES_TYPING = 300;

/**
 * What the places are asked for (the verdicts listed, the size compared, null for the column's, the words, how the
 * value arrives, and whether concatenated places join), and what the list shows: the first page of the last answer
 * (the size compared and the column's unit), each row's place by its `data-place`, the next page's offset. [asked]
 * counts the questions, so that an answer to an older one is dropped.
 */
const placeState: {
  verdicts: Set<Verdict>; size: number | null; text: string; source: PlaceSource | null; concatenated: boolean;
  page: PlaceGroupsPage | null; rows: ColumnPlace[]; next: number | null; asked: number; typing: number;
} = {
  verdicts: new Set(DEFAULT_VERDICTS), size: null, text: "", source: null, concatenated: false,
  page: null, rows: [], next: null, asked: 0, typing: 0
};

/** A view column read in place of the page's column: the view (a link when its key is known) and the column, linked. */
function throughViewHtml(read: EntitySummary) {
  const { view, viewKey, column } = viewOf(read);
  const viewName = `<span class="mono parts">${partBreaksHtml(view)}</span>`;
  return fillHtml("places.through", {
    view: viewKey === null ? viewName : `<a href="${entityHref(viewKey)}">${viewName}</a>`,
    column: `<a class="mono parts" href="${entityHref(read.key)}">${partBreaksHtml(column)}</a>`
  });
}

/**
 * The section's frame, filled once: the verdict buttons, the note on sizes without a written unit, the size compared,
 * the filters (words, how the value arrives, the concatenated places), the line of counts, the groups and "more".
 */
function placesFrameHtml() {
  const sources = [`<option value="">${esc(t("places.source.any"))}</option>`,
    ...PLACE_SOURCES.map(s => `<option value="${s}">${esc(t("places.source." + s))}</option>`)].join("");
  return sectionHead(t("places.title"), t("places.line")) +
    `<div class="place-verdicts" role="group" aria-label="${esc(t("places.verdicts"))}"></div>` +
    `<p class="place-option muted" hidden></p>` +
    `<div class="place-compare"><label>${esc(t("places.compare"))} <input type="number" class="place-size" min="1" step="1" inputmode="numeric"></label>` +
    ` <span class="place-unit"></span> <span class="place-note muted"></span></div>` +
    `<div class="tools place-filters"><input type="search" class="filter place-text" placeholder="${esc(t("places.filter.text"))}" aria-label="${esc(t("places.filter.text"))}">` +
    `<select class="place-source" aria-label="${esc(t("places.filter.source"))}">${sources}</select>` +
    `<label class="place-joined"><input type="checkbox"> <span></span></label></div>` +
    `<p class="place-shown muted"></p><div class="place-groups"></div>` +
    `<button type="button" class="more-rows place-more" hidden></button>`;
}

/** The verdict buttons, each with its count, the ones listed pressed; SMALLER, CALLER_DECIDES and UNKNOWN in their colors. */
function verdictButtonsHtml(page: PlaceGroupsPage) {
  return verdictButtons(t, page.counts, page.size).map(b =>
    `<button type="button" class="v-${esc(b.verdict)}" data-verdict="${esc(b.verdict)}" aria-pressed="${placeState.verdicts.has(b.verdict)}" ` +
    `title="${esc(b.title)}">${esc(b.label)} <span class="count">${esc(formatNumber(b.count))}</span></button>`).join("");
}

/** What the answer says above the list: the verdict counts, the default unit's note, the size compared, the concatenated count and the line of counts. */
function renderPlacesHead(holder: HTMLElement, page: PlaceGroupsPage) {
  const verdicts = holder.querySelector<HTMLElement>(".place-verdicts")!;
  // A pressed button keeps the focus across the new answer.
  const focused = (document.activeElement as HTMLElement | null)?.dataset?.verdict;
  verdicts.innerHTML = verdictButtonsHtml(page);
  if (focused) verdicts.querySelector<HTMLElement>(`button[data-verdict="${focused}"]`)?.focus();
  const option = holder.querySelector<HTMLElement>(".place-option")!;
  const optionText = optionSizedText(t, page);
  option.hidden = optionText === null;
  option.textContent = optionText ?? "";
  holder.querySelector<HTMLInputElement>(".place-size")!.placeholder = page.column.length === null ? "" : String(page.column.length);
  holder.querySelector(".place-unit")!.textContent = compareUnitText(t, page.column.unit);
  const note = compareNote(t, page);
  holder.querySelector(".place-note")!.innerHTML = esc(note.text) +
    (note.back === null ? "" : ` <button type="button" class="place-back">${esc(note.back)}</button>`);
  holder.querySelector(".place-joined span")!.textContent = t("places.filter.concatenated", { count: page.concatenatedCount });
  holder.querySelector(".place-shown")!.textContent = shownText(t, page);
}

/**
 * One place, in four parts: its size against the size compared (a bar, the number, and the unit when it is not the
 * column's; `%TYPE`, the parameter's mode or `?` for the verdicts that have none); the target as written (a link when
 * it has an entity) with its field; how the value arrives, with the functions it goes through, "+ other text" and
 * "via view"; and its line, linking to the file (for a parameter, the call that passes the column). Focusable: its detail opens under it.
 */
function placeRowHtml(p: ColumnPlace, index: number, page: PlaceGroupsPage, groupPath: string) {
  const shown = sizeShown(t, p, page.size, page.column.unit);
  const bar = shown.fill === null ? "" : `<span class="place-bar"><i style="width:${Math.round(shown.fill * 100)}%"></i></span>`;
  const size = `<span class="place-sz">${bar}<span class="place-n">${esc(shown.text)}</span></span>`;
  const written = `<span class="mono">${codeBreaksHtml(p.targetWritten)}</span>`;
  const target = (p.target ? `<a href="${entityHref(p.target.key)}" title="${esc(p.target.display)}">${written}</a>` : written) +
    (p.field ? `<span class="mono">.${nameBreaksHtml(p.field)}</span>` : "");
  const functions = functionsCode(p);
  const how = esc(howText(t, p)) +
    (functions === null ? "" : ` <code class="place-fn" title="${esc(functionsText(t, p, page.size))}">${esc(functions)}</code>`) +
    (p.concatenated ? ` <span class="place-mark">${esc(t("places.otherText"))}</span>` : "") +
    (p.viaView ? ` <span class="place-mark">${esc(t("places.viaView"))}</span>` : "");
  // A parameter's line is the call that passes the column; the target's is in the detail. A place in no code leads to its item.
  const line = rowAt(t, p, groupPath);
  const at = "path" in line ? `<a href="${lineHref(line.path, line.line, line.code)}" title="${esc(line.path)}">${esc(line.text)}</a>`
    : line.entity === null ? esc(line.text) : `<a href="${entityHref(line.entity.key)}" title="${esc(line.entity.display)}">${esc(line.text)}</a>`;
  return `<div class="place-row v-${esc(p.verdict)}" data-place="${index}" tabindex="0" aria-expanded="false" aria-controls="place-detail-${index}">` +
    `${size}<span class="place-target">${target}</span><span class="place-how">${how}</span><span class="place-at">${at}</span>` +
    (p.shown?.text ? `<span class="place-code uline"></span>` : "") + `</div>`;
}

/** What a place's row leaves out, under it when opened ([placeDetail]): each line's parts as HTML. */
function placeDetailHtml(p: ColumnPlace, index: number) {
  const part = (piece: DetailPart): string => {
    if ("text" in piece) return esc(piece.text);
    if ("code" in piece) return `<code class="decl">${codeBreaksHtml(piece.code)}</code>`;
    if ("hint" in piece) return `<abbr class="hint" title="${esc(piece.title)}">${esc(piece.hint)}</abbr>`;
    if ("entity" in piece) return `<a class="mono" href="${entityHref(piece.entity.key)}" title="${esc(piece.entity.display)}">${partBreaksHtml(piece.label)}</a>`;
    if ("view" in piece) return throughViewHtml(piece.view);
    return placeHtml({ half: null, path: piece.path, line: piece.line, col: 0, partner: null, file: true, code: piece.codeAt }, p.target ?? p.read, null);
  };
  const lines = placeDetail(t, p, placeState.page?.size ?? null).map(line => `<div${line.className ? ` class="${line.className}"` : ""}${line.title ? ` title="${esc(line.title)}"` : ""}>` +
    line.parts.map(part).join("") + `</div>`);
  return `<div class="place-detail" id="place-detail-${index}">${lines.join("")}</div>`;
}

/**
 * One routine's places: a header that folds them (the routine's short name with its parameters when overloads need
 * them, then quiet its package and its file; the full name and the path as the tooltip; its counts on the right), and
 * a row per place in line order.
 */
function placeGroupHtml(g: PlaceGroup, page: PlaceGroupsPage) {
  const rows = g.rows.map(p => placeRowHtml(p, placeState.rows.push(p) - 1, page, g.path)).join("");
  const title = g.container === null ? g.path : `${g.container.display}\n${g.path}`;
  const params = g.parameters === null ? "" : `<span class="params">${partBreaksHtml(g.parameters)}</span>`;
  // An anonymous block or a script is named by its file already.
  const file = g.container === null ? "" : `<span class="place-file">${esc(fileName(g.path))}</span>`;
  const pack = g.packageName === null ? "" : `<span class="place-pkg">${nameBreaksHtml(g.packageName)}</span>`;
  const where = pack + (pack && file ? `<span class="place-sep" aria-hidden="true"> · </span>` : "") + file;
  return `<div class="place-grp"><div class="place-grp-h" role="button" tabindex="0" aria-expanded="true" title="${esc(title)}">` +
    `<span class="place-grp-name"><span class="mono">${nameBreaksHtml(g.routine)}</span>${params}` +
    (where ? ` <span class="place-where">${where}</span>` : "") + `</span>` +
    `<span class="grp-n muted">${esc(groupCountsText(t, g))}</span></div><div class="place-rows">${rows}</div></div>`;
}

/**
 * Asks for the places with what the reader chose and shows them: from the start ([more] false: the head and the first
 * groups, replacing the list), or the next groups after those shown. An answer to an older question is dropped.
 */
async function loadPlaceGroups(more: boolean) {
  const holder = document.getElementById("places")!;
  const groups = holder.querySelector<HTMLElement>(".place-groups")!;
  const moreButton = holder.querySelector<HTMLButtonElement>(".place-more")!;
  const ask = more ? placeState.asked : ++placeState.asked;
  moreButton.disabled = true;
  let page: PlaceGroupsPage | null;
  try {
    page = await columnPlaceGroups(key, {
      size: placeState.size, verdicts: VERDICTS.filter(v => placeState.verdicts.has(v)), text: placeState.text, source: placeState.source,
      concatenated: placeState.concatenated, offset: more ? placeState.next ?? 0 : 0, limit: PLACE_GROUPS
    });
  } catch (e) {
    if (ask !== placeState.asked) return;
    const message = `<p class="muted">${esc(t("error.message", { error: errorMessage(e) }))}</p>`;
    if (more) groups.insertAdjacentHTML("beforeend", message);
    else groups.innerHTML = message;
    moreButton.disabled = false;
    return;
  }
  if (ask !== placeState.asked) return;
  moreButton.disabled = false;
  if (page === null) {
    groups.innerHTML = `<p class="muted">${esc(t("places.none"))}</p>`;
    moreButton.hidden = true;
    return;
  }
  if (!more) {
    placeState.page = page;
    placeState.rows = [];
    renderPlacesHead(holder, page);
    placeSize(holder, page);
    groups.innerHTML = page.groups.length === 0 ? `<p class="muted">${esc(t("places.empty"))}</p>` : "";
  }
  const first = placeState.rows.length;
  groups.insertAdjacentHTML("beforeend", page.groups.map(g => placeGroupHtml(g, placeState.page!)).join(""));
  // Each row's line of code, as "Used by" shows it: colored, the piece it reads marked.
  for (let index = first; index < placeState.rows.length; index++) {
    const shown = placeState.rows[index].shown;
    const holder = groups.querySelector<HTMLElement>(`.place-row[data-place="${index}"] .place-code`);
    if (!holder || !shown?.text) continue;
    holder.append(codeLineNode(shownLine(shown.text, [[shown.from, shown.to ?? shown.text.length]], shown.colors)));
    if (shown.stale) holder.insertAdjacentHTML("beforeend", ` <span class="badge warn-badge">${esc(t("text.stale"))}</span>`);
  }
  placeState.next = page.nextOffset;
  moreButton.hidden = page.nextOffset === null;
  moreButton.textContent = moreText(t, page.groupsLeft, PLACE_GROUPS);
}

/**
 * Where the places go once their first page says whether the column has a size to compare with (a DATE has none):
 * with one, a view of their own, the verdicts and the size compared; without, they stay with where the value goes,
 * listed without verdicts.
 */
function placeSize(holder: HTMLElement, page: PlaceGroupsPage) {
  const sized = page.column.length !== null;
  holder.classList.toggle("unsized", !sized);
  if (!sized || holder.closest("#view-size")) return;
  document.getElementById("view-size")!.append(holder);
  offerView("size");
  // A link to the places followed them into the view where they now are.
  if (currentView === "flow" && location.hash === "#places") showView("size", "replace");
}

/** Asks for the places again after a pause in the typing. */
function loadPlacesSoon() {
  window.clearTimeout(placeState.typing);
  placeState.typing = window.setTimeout(() => loadPlaceGroups(false), PLACES_TYPING);
}

/** Opens or closes a place's detail, made the first time it opens. */
function togglePlace(row: HTMLElement) {
  const open = row.getAttribute("aria-expanded") !== "true";
  row.setAttribute("aria-expanded", String(open));
  const index = Number(row.dataset.place);
  const detail = document.getElementById("place-detail-" + index);
  if (detail) detail.hidden = !open;
  else row.insertAdjacentHTML("afterend", placeDetailHtml(placeState.rows[index], index));
}

/** Folds or unfolds a routine's places. */
function toggleGroup(head: HTMLElement) {
  head.setAttribute("aria-expanded", String(head.getAttribute("aria-expanded") !== "true"));
}

/**
 * The places the page's column is read into, compared with a size: the frame once, its controls each asking again
 * (the size and the words after a pause in the typing), then the first groups. A column whose value is only ever
 * one part of a concatenation ([joinedOnly]) lists those places from the start.
 */
function setupPlaces(joinedOnly: boolean) {
  const holder = document.getElementById("places")!;
  holder.innerHTML = placesFrameHtml();
  placeState.concatenated = joinedOnly;
  holder.querySelector<HTMLInputElement>(".place-joined input")!.checked = joinedOnly;
  holder.addEventListener("click", e => {
    const target = e.target as Element;
    const verdict = target.closest<HTMLButtonElement>("button[data-verdict]");
    if (verdict) {
      const name = verdict.dataset.verdict as Verdict;
      const shown = (placeState.page?.counts ?? []).map(c => c.name);
      // At least one of the verdicts shown stays listed: an empty list asks for nothing.
      if (placeState.verdicts.has(name) && !shown.some(v => v !== name && placeState.verdicts.has(v))) return;
      if (!placeState.verdicts.delete(name)) placeState.verdicts.add(name);
      verdict.setAttribute("aria-pressed", String(placeState.verdicts.has(name)));
      loadPlaceGroups(false);
      return;
    }
    if (target.closest("button.place-back")) {
      window.clearTimeout(placeState.typing);
      holder.querySelector<HTMLInputElement>(".place-size")!.value = "";
      placeState.size = null;
      loadPlaceGroups(false);
      return;
    }
    if (target.closest("button.place-more")) {
      loadPlaceGroups(true);
      return;
    }
    if (target.closest("a, button, input, select, label")) return;
    const head = target.closest<HTMLElement>(".place-grp-h");
    if (head) {
      toggleGroup(head);
      return;
    }
    const row = target.closest<HTMLElement>(".place-row");
    if (row) togglePlace(row);
  });
  holder.addEventListener("keydown", e => {
    if (e.key !== "Enter" && e.key !== " ") return;
    const target = e.target as HTMLElement;
    if (target.matches(".place-row")) togglePlace(target);
    else if (target.matches(".place-grp-h")) toggleGroup(target);
    else return;
    e.preventDefault();
  });
  holder.addEventListener("input", e => {
    const target = e.target as HTMLInputElement;
    if (target.matches(".place-size")) {
      const text = target.value.trim();
      const size = Number(text);
      if (text !== "" && !(Number.isInteger(size) && size > 0)) return;
      placeState.size = text === "" ? null : size;
      loadPlacesSoon();
    } else if (target.matches(".place-text")) {
      placeState.text = target.value.trim();
      loadPlacesSoon();
    }
  });
  holder.addEventListener("change", e => {
    const target = e.target as HTMLInputElement | HTMLSelectElement;
    if (target.matches(".place-source")) placeState.source = (target.value || null) as PlaceSource | null;
    else if (target.matches(".place-joined input")) placeState.concatenated = (target as HTMLInputElement).checked;
    else return;
    loadPlaceGroups(false);
  });
  loadPlaceGroups(false);
}

// ---- "who uses" filters and pages ---------------------------------------------------------------------------------

function renderScope() {
  const toggle = (name: ScopeName) =>
    `<button type="button" class="chip ${state[name] ? "on" : ""}" data-scope="${name}" aria-pressed="${state[name]}">${esc(t("usage.scope." + name))}</button>`;
  document.getElementById("scope")!.innerHTML = state.scopes.length === 0 ? ""
    : `<span role="group" aria-label="${esc(t("usage.scope"))}">${esc(t("usage.scope"))} ${state.scopes.map(toggle).join("")}</span>`;
}

/** The switch between the uses by routine and as one list, shown when there are more uses than a page. */
function renderGrouping(shown: boolean) {
  const button = (value: "routine" | "list", label: string) => {
    const pressed = (value === "routine") === state.grouped;
    return `<button type="button" data-grouping="${value}" aria-pressed="${pressed}">${esc(t(label))}</button>`;
  };
  document.getElementById("grouping")!.innerHTML = !shown ? ""
    : `<span class="seg" role="group" aria-label="${esc(t("usage.grouping"))}">${button("routine", "usage.grouping.routine")}${button("list", "usage.grouping.list")}</span>`;
}

/** The count of [side] in a page's `bySide` facet. */
const sideCount = (page: OccurrencePage, side: Side) => page.facets.bySide?.find(c => c.value === side)?.count ?? 0;

/**
 * The switch between the uses from outside and those inside the package or type, each with its count; none when
 * neither side has a use.
 */
function renderSide(page: OccurrencePage) {
  const target = document.getElementById("side")!;
  if (!state.side || sideCount(page, "OUTSIDE") + sideCount(page, "INSIDE") === 0) {
    target.innerHTML = "";
    return;
  }
  const inside = state.kind === "TYPE" ? "usage.side.insideType" : "usage.side.insidePackage";
  const button = (side: Side, label: string) =>
    `<button type="button" data-side="${side}" aria-pressed="${state.side === side}">${esc(t(label, { count: sideCount(page, side) }))}</button>`;
  target.innerHTML = `<span class="seg" role="group" aria-label="${esc(t("usage.side"))}">${button("OUTSIDE", "usage.side.outside")}${button("INSIDE", inside)}</span>`;
}

/**
 * How the rows read: a package or a type groups the uses from outside by calling program, each row naming the member
 * it hits and the routine it is in, and its own uses by calling routine; other entities group by calling routine.
 */
const usesContext = (): UsesContext => ({
  grouping: state.side === "OUTSIDE" ? "program" : "routine", page: { key, kind: state.kind, display: state.display }
});

/** The filters of the uses as chosen now. */
function currentFilters(): UsesFilters {
  return {
    roles: [...state.roles], statuses: [...state.statuses],
    scopes: state.scopes.filter(scope => state[scope]), side: state.side
  };
}

function applyFilters(filters: UsesFilters) {
  state.roles = new Set(filters.roles);
  state.statuses = new Set(filters.statuses);
  for (const scope of state.scopes) state[scope] = filters.scopes.includes(scope);
  state.side = filters.side;
}

/** What the uses show first, before the address or the reader filters them; null until the entity is shown. */
let firstFilters: UsesFilters | null = null;

/**
 * Loads the uses: from the start ([reset]) with the filters chosen, which the address then holds, or the next page.
 * A failure is said in the section with a way to try again; the total is said to assistive technology.
 */
async function showUsages(reset: boolean) {
  const section = document.getElementById("usage")!;
  const error = document.getElementById("usesError")!;
  if (reset && firstFilters) {
    const search = withParams(usesSearch(location.search, currentFilters(), firstFilters), { group: state.grouping });
    writeUrl(location.pathname + search + location.hash, "replace");
  }
  const pressed = focusedChip("#usage");
  // The first load is part of the page; a later one is said when it comes.
  const later = headerCounted;
  markBusy(section);
  try {
    await loadUsages(reset);
    error.hidden = true;
    if (reset && later) announce(document.getElementById("total")!.textContent ?? "");
  } catch (e) {
    showFailure(error, e, () => { void showUsages(reset); });
  } finally {
    markDone(section);
  }
  refocus(pressed);
}

async function loadUsages(reset: boolean) {
  const scope = ["SELF"];
  if (state.implementations) scope.push("IMPLEMENTATIONS");
  if (state.children) scope.push("CHILDREN");
  if (state.views) scope.push("VIEWS");
  const query = {
    key, scope: scope.join(","), roles: [...state.roles].join(","), status: [...state.statuses].join(","), candidates: true, side: state.side
  };
  // The rows on screen stay until the new ones come: a failed request leaves them as they were.
  const answer = await api<Answer<OccurrencePage>>("api/occurrences", { ...query, after: reset ? null : state.after, limit: 100 });
  if (reset) {
    state.direct = usesBlock(usesContext());
    state.ambiguous = usesBlock(usesContext());
    document.getElementById("direct")!.replaceChildren(state.direct.element);
    document.getElementById("ambiguousRows")!.replaceChildren(state.ambiguous.element);
    document.getElementById("ambiguous")!.hidden = true;
  }
  const page = answer.result;
  renderScope();
  renderSide(page);
  const filtered = state.roles.size > 0 || state.statuses.size > 0;
  renderChips("roleChips", page.facets.byRole, state.roles, { name: t("usage.roles"), attribute: "role", label: roleLabel, hint: roleHint });
  renderChips("statusChips", page.facets.byStatus, state.statuses, { name: t("usage.statuses"), attribute: "status", label: statusLabel, hint: statusHint });
  if (filtered) {
    document.getElementById("statusChips")!.insertAdjacentHTML("beforeend", ` <button type="button" class="link" id="clear">${esc(t("filters.clear"))}</button>`);
  }
  if (reset) {
    showTotals(page, scope.length > 1, filtered);
    document.getElementById("usesCertainty")!.innerHTML = certaintyHtml(page.facets.byStatus);
    // Many uses read by routine, the most first, each routine's uses loading when it opens; the reader may ask either way.
    state.grouped = state.grouping === "routine" || (state.grouping === null && page.nextAfter !== null);
    renderGrouping(page.nextAfter !== null || state.grouped);
    for (const id of ["direct", "ambiguous", "more"]) document.getElementById(id)!.classList.toggle("by-routine", state.grouped);
    const groups = document.getElementById("usesGroups")!;
    groups.hidden = !state.grouped;
    if (state.grouped) {
      await showUsageGroups(groups, query, usesContext());
      await linkQuery();
      return;
    }
  }
  const direct = page.rows.filter(r => !r.viaCandidate);
  const ambiguous = page.rows.filter(r => r.viaCandidate);
  if (direct.length) document.querySelector("#direct > p.muted")?.remove();
  state.direct!.append(direct);
  state.ambiguous!.append(ambiguous);
  if (ambiguous.length) document.getElementById("ambiguous")!.hidden = false;
  // Without filters the summary line already says there is no direct use; one side can still be empty while the other is not.
  const otherSide = state.side !== null && sideCount(page, "OUTSIDE") + sideCount(page, "INSIDE") > 0;
  if (reset && direct.length === 0 && (filtered || otherSide)) {
    document.getElementById("direct")!.insertAdjacentHTML("afterbegin", `<p class="muted">${esc(t("usage.noDirect"))}</p>`);
  }
  await linkQuery();
  state.after = page.nextAfter;
  document.getElementById("more")!.hidden = page.nextAfter === null;
}

/**
 * The summary line and the section count give the listed total; with members, implementations or views in scope
 * ([scoped]) it is more than the entity's own uses, which the line keeps beside it, and so it is with filters, which
 * list fewer. With the switch, the section counts both sides.
 */
function showTotals(page: OccurrencePage, scoped: boolean, filtered: boolean) {
  const bothSides = state.side ? sideCount(page, "OUTSIDE") + sideCount(page, "INSIDE") : page.total;
  const listed = t("usage.listed", { count: page.total });
  let line: string;
  if (filtered) line = t(scoped ? "usage.scopedFiltered" : "usage.filtered", { listed, own: state.own });
  else if (scoped) line = t("usage.scoped", { listed, own: state.own });
  else line = t("usage.own", { own: state.own });
  document.getElementById("total")!.textContent = line;
  counts.uses = bothSides;
  renderTabs();
  // The header's count is a fact about the object: the total of the first, unfiltered load, kept while filters change;
  // a package or a type names both numbers.
  if (!headerCounted) {
    document.getElementById("ent-uses")!.textContent = state.side && bothSides > 0
      ? t("usage.sides", { count: bothSides, outside: sideCount(page, "OUTSIDE") })
      : t("search.usages", { count: bothSides });
    headerCounted = true;
  }
}

/**
 * "Open in Uses" with the filters chosen. The query has no filter for spec and body or for uses through views: it
 * covers the entity and, with members, its contents.
 */
async function linkQuery() {
  const open = document.getElementById("openQuery") as HTMLAnchorElement;
  try {
    const roles = state.roles.size ? [...state.roles] : usageRoles(await loadCodes());
    open.href = queryHref({
      entity: key, inside: state.children ? "true" : "", roles: roles.join(","), statuses: [...state.statuses].join(",")
    });
    open.title = t(state.children ? "query.open.withContents" : "query.open.entityOnly");
  } catch (e) {
    // Without the code lists the link cannot name the default roles: it shows why instead.
    open.removeAttribute("href");
    open.textContent = t("error.message", { error: errorMessage(e) });
  }
}

document.getElementById("usage")!.addEventListener("click", e => {
  if ((e.target as HTMLElement).id === "clear") {
    e.preventDefault();
    state.roles.clear();
    state.statuses.clear();
    void showUsages(true);
    return;
  }
  const grouping = (e.target as Element).closest<HTMLElement>("button[data-grouping]");
  if (grouping) {
    state.grouping = grouping.dataset.grouping as "routine" | "list";
    void showUsages(true);
    return;
  }
  const side = (e.target as Element).closest<HTMLElement>("button[data-side]");
  if (side) {
    if (side.dataset.side !== state.side) {
      state.side = side.dataset.side as Side;
      void showUsages(true);
    }
    return;
  }
  const chip = (e.target as Element).closest<HTMLElement>(".chip");
  if (!chip) return;
  if (chip.dataset.scope) state[chip.dataset.scope as ScopeName] = !state[chip.dataset.scope as ScopeName];
  for (const [attribute, set] of [["role", state.roles], ["status", state.statuses]] satisfies [string, Set<string>][]) {
    const value = chip.dataset[attribute];
    if (value) set.has(value) ? set.delete(value) : set.add(value);
  }
  void showUsages(true);
});
document.getElementById("more")!.addEventListener("click", () => showUsages(false));

// Back or forward to another address of the page: the uses follow its filters (a link to a section changes none).
onUrlChange(() => {
  if (!firstFilters) return;
  const view = chosenView(location.search, offered, firstOffered, null);
  if (view !== currentView) showView(view, "replace");
  const wanted = usesFiltersOf(location.search, firstFilters, state.scopes);
  if (JSON.stringify(wanted) === JSON.stringify(currentFilters())) return;
  applyFilters(wanted);
  void showUsages(true);
});

(async () => {
  await initI18n();
  showBanner();
  if (!key) {
    setPageTitle(t("page.entity.titleMissing"));
    document.getElementById("header")!.textContent = t("entity.missingKey");
    return;
  }
  // The roles "open in query" names by default come from the code lists, read beside the entity.
  loadCodes().catch(() => {});
  const header = document.getElementById("header")!;
  header.setAttribute("aria-busy", "true");
  header.textContent = t("banner.loading");
  try {
    const answer = await api<Answer<EntityDetail>>("api/entity", { key });
    renderEntity(answer.result);
  } catch (e) {
    setPageTitle(t(e instanceof ApiFailure && e.status === 404 ? "page.entity.titleFailed" : "page.entity.titleError"));
    header.innerHTML = `<p role="alert">${esc(t("error.message", { error: errorMessage(e) }))}</p>`;
    return;
  } finally {
    header.removeAttribute("aria-busy");
  }
  await showUsages(true);
})();
