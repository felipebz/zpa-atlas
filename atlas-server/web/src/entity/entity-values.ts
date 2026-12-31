import type {Answer, OccurrencePage, ValueGroup} from "../shared/api";
import {api} from "../shared/api";
import {entityLink, fillHtml, valueKindLabel} from "../shared/entity-html";
import {esc, literalText, stackCell} from "../shared/html";
import {formatNumber, t} from "../shared/i18n";
import {showFailure} from "../shared/region";
import type {UsesBlock} from "../uses/uses";
import {usesBlock} from "../uses/uses";
import {key, sectionFailure, sectionHead} from "./entity-shared";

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

export async function loadValues(title: string) {
  const target = document.getElementById("values")!;
  const head = sectionHead(t(title), t(title.replace(".title.", ".line.")));
  let groups: ValueGroup[];
  try {
    groups = (await api<Answer<ValueGroup[]>>("api/values", { key })).result;
  } catch (e) {
    sectionFailure(target, head, e, () => void loadValues(title));
    return;
  }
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
        void loadValueSites(groups[index], block, row, null);
      }
      return;
    }
    const more = (e.target as Element).closest<HTMLButtonElement>("tr[data-calls] button.more");
    if (more) {
      const index = Number(more.closest("tr")!.dataset.calls);
      void loadValueSites(groups[index], blocks.get(index)!, more.closest("tr")!, more.dataset.after);
    }
  });
}

/** One page of the calls or writes that give [group]'s value, appended to its "who uses" [block]. */
async function loadValueSites(group: ValueGroup, block: UsesBlock, row: Element, after: string | null | undefined) {
  const more = row.querySelector<HTMLButtonElement>("button.more")!;
  let page: OccurrencePage;
  more.disabled = true;
  try {
    page = (await api<Answer<OccurrencePage>>("api/value-sites", {
      key, kind: group.valueKind, value: group.value, entity: group.entity?.key, field: group.field, column: group.column?.key,
      columnReason: group.columnReason, after, limit: 100
    })).result;
  } catch (e) {
    const failure = document.createElement("p");
    failure.className = "failure";
    more.hidden = true;
    more.before(failure);
    showFailure(failure, e, () => {
      failure.remove();
      void loadValueSites(group, block, row, after);
    });
    return;
  } finally {
    more.disabled = false;
  }
  block.append(page.rows);
  more.hidden = page.nextAfter === null;
  if (page.nextAfter !== null) more.dataset.after = String(page.nextAfter);
}
