import type {Count, DependencyPage, EntitySummary, UndecidedUses, UsedEntity} from "../shared/api";
import {dependencies} from "../shared/api";
import {kindLabel, originLabel, reasonLabel, roleHint, roleLabel, statusLabel} from "../shared/entity-html";
import {entityHref, esc, nameBreaksHtml, queryHref} from "../shared/html";
import {formatNumber, t} from "../shared/i18n";
import {markBusy, markDone, showFailure} from "../shared/region";
import {
    builtInQuery,
    gapReasons,
    memberName,
    mostFirst,
    namesText,
    undecidedQuery,
    usedQuery
} from "./dependencies-view";
import {key, sectionHead} from "./entity-shared";
import {usesGapKey} from "./entity-view";

// "What it uses" on an entity's page: the entities outside it that its code names, each count leading to its lines on
// the Uses page.

/** Rows per page. */
const ROWS = 50;

let first: DependencyPage | null = null;
let rows: UsedEntity[] = [];
let next: number | null = null;

/** Reads the first page of what the entity uses, for the count of its tab ([onCount]: the entities listed) and its view. */
export function setupDependencies(onCount: (count: number) => void) {
  const target = document.getElementById("dependencies")!;
  target.addEventListener("click", e => {
    if ((e.target as Element).closest("button.dep-more")) void more(target);
  });
  load(target, onCount);
}

function load(target: HTMLElement, onCount: (count: number) => void) {
  target.innerHTML = head() + `<p class="muted">${esc(t("banner.loading"))}</p>`;
  markBusy(target);
  dependencies(key, 0, ROWS).then(page => {
    if (!page) return;
    first = page;
    rows = page.rows;
    next = page.nextOffset;
    onCount(page.total);
    render(target);
  }, e => {
    target.innerHTML = head() + `<p class="failure"></p>`;
    showFailure(target.querySelector<HTMLElement>(".failure")!, e, () => load(target, onCount));
  }).finally(() => markDone(target));
}

const head = () => sectionHead(t("depends.title"), t("depends.line"));

async function more(target: HTMLElement) {
  if (next === null) return;
  const button = target.querySelector<HTMLButtonElement>("button.dep-more")!;
  button.disabled = true;
  try {
    const page = await dependencies(key, next, ROWS);
    if (!page) return;
    rows = [...rows, ...page.rows];
    next = page.nextOffset;
    render(target);
  } catch (e) {
    button.disabled = false;
    showFailure(target.querySelector<HTMLElement>(".dep-error")!, e, () => void more(target));
  }
}

function render(target: HTMLElement) {
  const page = first!;
  const gap = usesGapKey(gapReasons(page.usesIncomplete));
  const gapLine = gap === null ? "" : `<p class="uses-gap">${esc(t(gap))}</p>`;
  if (page.uses === 0) {
    target.innerHTML = head() + gapLine + `<p class="muted">${esc(t("depends.none"))}</p>`;
    return;
  }
  const container = page.container.key;
  const kinds = mostFirst(page.byKind).map(c => `<li>${esc(kindLabel(c.value))} <span class="count">${esc(formatNumber(c.count))}</span></li>`).join("");
  const summary = `<p class="muted dep-total">${esc(t("depends.total", { entities: t("depends.entities", { count: page.total }), uses: t("depends.uses", { count: page.uses }) }))}</p>` +
    (kinds ? `<ul class="dep-kinds">${kinds}</ul>` : "");
  const shown = rows.length < page.total
    ? `<p class="muted">${esc(t("depends.shown", { shown: formatNumber(rows.length), total: formatNumber(page.total) }))}</p>` : "";
  target.innerHTML = head() + gapLine + summary + undecidedHtml(container, page) +
    `<ul class="dep-rows">${rows.map(row => rowHtml(container, row)).join("")}</ul>` + shown +
    `<p class="dep-error" hidden></p>` +
    (next === null ? "" : `<button type="button" class="more-rows dep-more">${esc(t("usage.more"))}</button>`);
}

/**
 * The uses no entity was decided for, one line per status with a count per reason, each leading to them; then the
 * uses of Oracle's built-ins, supplied packages and supplied types.
 */
function undecidedHtml(container: string, page: DependencyPage) {
  const items = page.undecided.map(u => `<li><span class="badge st-${esc(u.status)}">${esc(statusLabel(u.status))}</span> ` +
    reasonsHtml(container, u) + ` <span class="muted dep-names">${esc(namesText(u.names, u.nameCount))}</span></li>`).join("");
  const undecided = items ? `<div class="dep-undecided"><p>${esc(t("depends.undecided"))}</p><ul>${items}</ul></div>` : "";
  const builtIns = page.builtIns === null ? "" : `<p class="dep-builtins">${esc(t("depends.builtIns"))} ` +
    `<a class="count" href="${queryHref(builtInQuery(container))}">${esc(t("depends.uses", { count: page.builtIns.count }))}</a> ` +
    `<span class="muted dep-names">${esc(namesText(page.builtIns.names, page.builtIns.nameCount))}</span></p>`;
  return undecided + builtIns;
}

/** A status's uses by reason, each count leading to them; those without a reason, a count alone. */
function reasonsHtml(container: string, uses: UndecidedUses) {
  const reasoned = uses.reasons.reduce((n, r) => n + r.count, 0);
  return mostFirst(uses.reasons).map(r => `<a class="count" href="${queryHref(undecidedQuery(container, uses.status, r.value))}" title="${esc(r.value)}">` +
    `${esc(reasonLabel(r.value))} ${esc(formatNumber(r.count))}</a>`).join(" · ") +
    (uses.count > reasoned ? ` <span class="count">${esc(t("depends.uses", { count: uses.count - reasoned }))}</span>` : "");
}

function rowHtml(container: string, row: UsedEntity) {
  const entity = row.entity;
  const members = row.members.length === 0 ? ""
    : `<ul class="dep-members">${row.members.map(m => memberHtml(container, entity, m)).join("")}</ul>`;
  return `<li class="dep-row"><div class="dep-head">${nameLink(entity, entity.display)} <span class="badge">${esc(kindLabel(entity.kind))}</span>` +
    `${entity.external ? ` <span class="badge external">${esc(t("entity.external"))}</span>` : ""}${notes(row)} ` +
    `<a class="count dep-count" href="${queryHref(usedQuery(container, entity.key, true))}">${esc(t("depends.uses", { count: row.count }))}</a></div>` +
    rolesHtml(container, entity.key, true, row.roles) + members + `</li>`;
}

function memberHtml(container: string, owner: EntitySummary, member: UsedEntity) {
  return `<li>${nameLink(member.entity, memberName(owner, member.entity))} <span class="muted">${esc(kindLabel(member.entity.kind))}</span>${notes(member)} ` +
    `<a class="count dep-count" href="${queryHref(usedQuery(container, member.entity.key, false))}">${esc(t("depends.uses", { count: member.count }))}</a>` +
    rolesHtml(container, member.entity.key, false, member.roles) + `</li>`;
}

function nameLink(entity: EntitySummary, label: string) {
  return `<a href="${entityHref(entity.key)}" title="${esc(entity.display)}">${nameBreaksHtml(label)}</a>`;
}

/** The statuses other than resolved and the origins other than static, as badges. */
function notes(used: UsedEntity) {
  return used.statuses.map(s => ` <span class="badge st-${esc(s.value)}">${esc(statusLabel(s.value))} ${esc(formatNumber(s.count))}</span>`).join("") +
    used.origins.map(o => ` <span class="badge uncertain">${esc(originLabel(o.value))} ${esc(formatNumber(o.count))}</span>`).join("");
}

function rolesHtml(container: string, entity: string, inside: boolean, roles: Count[]) {
  if (roles.length === 0) return "";
  return `<ul class="dep-roles">${mostFirst(roles).map(r =>
    `<li><a href="${queryHref(usedQuery(container, entity, inside, r.value))}" title="${esc(roleHint(r.value) ?? r.value)}">` +
    `${esc(roleLabel(r.value))} <span class="count">${esc(formatNumber(r.count))}</span></a></li>`).join("")}</ul>`;
}
