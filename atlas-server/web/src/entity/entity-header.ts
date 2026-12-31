import type {Documentation, EntityDetail, Overload} from "../shared/api";
import type {DeclaredFact} from "../shared/declared-view";
import {declaredFacts, returnType} from "../shared/declared-view";
import {docFromKey, docPlace} from "./doc-view";
import {fillHtml, formsNameLink, kindBadge, placeHtml} from "../shared/entity-html";
import type {Place} from "./entity-view";
import {entityPath, entityTags, isBodyOwn, localOf, membersGapKey, places, usesGapKey} from "./entity-view";
import {formsCrumbs, formsName} from "../forms/forms-view";
import {entityHref, esc, fileHref, lineHref, lineTitle, nameBreaksHtml, queryHref} from "../shared/html";
import {t} from "../shared/i18n";
import {displayParts} from "../shared/names";
import type {SignaturePart} from "./signature-view";
import {overloadSignatures} from "./signature-view";
import type {SpecBody} from "./entity-shared";
import {specBodyGroups, SUBPROGRAM_KINDS} from "./entity-shared";

// The header of an entity's page: where it is, what it is, its overloads; and its documentation under it.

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
export function headerHtml(entity: EntityDetail, direct: number) {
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
      path: `<a class="mono" id="formsFile" href="${fileHref(forms.path)}">${esc(forms.path).replaceAll("/", "/<wbr>")}</a>`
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
export function documentationHtml(docs: Documentation[]) {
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
export function setupDocFolds(container: HTMLElement) {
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
 * The routine's parameters as its overloads tell it from the others, with types, the parameters that differ marked;
 * opening on every overload, the one shown marked, each a link to its spec and its body (the page keeps the view
 * shown in them, [keepView]).
 */
function overloadSwitchHtml(entity: EntityDetail, groups: SpecBody<Overload>[], returnsHtml: string) {
  const shown = (g: SpecBody<Overload>) => (g.spec ?? g.body)!.entity;
  const signatures = overloadSignatures(groups.map(g => shown(g).display), entity.name);
  const listHtml = (parts: SignaturePart[]) =>
    "(" + parts.map(p => p.differs ? `<mark class="differs">${esc(p.text)}</mark>` : esc(p.text)).join(", ") + ")";
  const at = groups.findIndex(g => g.spec?.self || g.body?.self);
  const link = (o: Overload | null, label: string) => {
    if (!o) return "";
    const current = o.self ? ' aria-current="page"' : "";
    return ` <a href="${entityHref(o.entity.key)}" data-key="${esc(o.entity.key)}"${current} aria-label="${esc(t(label) + " " + o.entity.display)}">${esc(t(label))}</a>`;
  };
  const items = groups.map((g, i) =>
    `<li${i === at ? ' class="current"' : ""}><span class="mono">${listHtml(signatures[i])}</span>${link(g.spec, "entity.overload.spec")}${link(g.body, "entity.overload.body")}</li>`);
  return `<details class="overloads"><summary><span class="overload-at">${esc(t("entity.overloadAt", { at: at + 1, count: groups.length }))}</span> ` +
    `<span class="ent-sig">${listHtml(signatures[Math.max(at, 0)])}${returnsHtml}</span></summary>` +
    `<ul>${items.join("")}</ul></details>`;
}
