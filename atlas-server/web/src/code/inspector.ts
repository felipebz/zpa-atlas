import type {Answer, EntityDetail, EntitySummary, FileOccurrence, FileView} from "../shared/api";
import {api, errorMessage} from "../shared/api";
import type {NameOptions} from "../shared/entity-html";
import {kindBadgeNode, listNameOptions, nameNodes, placeHtml, roleLabel, statusBadge} from "../shared/entity-html";
import {places} from "../entity/entity-view";
import {declaredLine} from "../shared/declared-view";
import {innermost, occurrencesOf, routineMemberName} from "./file-view";
import {formsDefinition} from "../forms/forms-view";
import {entityHref, getOrPut} from "../shared/html";
import {formatNumber, t} from "../shared/i18n";

// The inspector: a panel beside the code (below it on a narrower screen) that says what the name in focus is: how
// sure the index is of it, the entity it names (a link to its page), its declaration and its places, its uses in the
// code shown, and its ways out. It stays open while the reader moves from name to name; Escape closes it and gives the
// focus back to the name. File text only ever enters the DOM as text nodes.

/** The code a name is in: what its occurrences say, and the pieces of code each one covers, by occurrence index. */
export interface CodeNames {
  view: FileView;
  pieces: Map<number, HTMLElement[]>;
}

export interface Inspector {
  /** Shows what [piece], a name of [names], is; the panel opens if it was closed. */
  open(piece: HTMLElement, names: CodeNames): void;
  /** Closes the panel, the focus back on the name it showed. */
  close(): void;
}

const details = new Map<string, Promise<EntityDetail>>();

/** The entity detail of [key], fetched once for the page. */
function detail(key: string) {
  return getOrPut(details, key, () => {
    const asked = api<Answer<EntityDetail>>("api/entity", { key }).then(a => a.result);
    asked.catch(() => details.delete(key));
    return asked;
  });
}

function el<K extends keyof HTMLElementTagNameMap>(tag: K, className?: string | null, text?: string | null) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined && text !== null) node.textContent = text;
  return node;
}

/** An element holding trusted HTML built by the page's own helpers (which escape every value). */
function html(markup: string) {
  const holder = el("span");
  holder.innerHTML = markup;
  return holder;
}

/** Turns [panel] into the page's inspector, closed. */
export function createInspector(panel: HTMLElement): Inspector {
  const titleId = `${panel.id || "inspector"}-title`;
  panel.classList.add("inspector");
  panel.setAttribute("role", "complementary");
  panel.setAttribute("aria-labelledby", titleId);
  panel.hidden = true;
  const head = el("div", "insp-head");
  const title = el("h2", "insp-title");
  title.id = titleId;
  const close = el("button", "insp-close", "×");
  close.type = "button";
  head.append(title, close);
  const body = el("div", "insp-body");
  body.setAttribute("aria-live", "polite");
  panel.replaceChildren(head, body);

  let shown: HTMLElement | null = null;
  let names: CodeNames | null = null;
  /** The uses of the entity of the name shown, in reading order, and the one stepped to. */
  let uses: { order: number[]; current: number; position: HTMLElement } | null = null;

  const setMarked = (index: number, mark: boolean, current: boolean) => {
    for (const piece of names?.pieces.get(index) ?? []) {
      piece.classList.toggle("in-use", mark);
      piece.classList.toggle("in-use-current", mark && current);
    }
  };
  const clearUses = () => {
    if (!uses) return;
    for (const index of uses.order) setMarked(index, false, false);
    uses = null;
  };
  const showPosition = () => {
    if (uses) uses.position.textContent = t("inspector.usePosition", { position: uses.current + 1, count: uses.order.length });
  };
  const stepUse = (delta: number) => {
    if (!uses) return;
    setMarked(uses.order[uses.current], true, false);
    uses.current = (uses.current + delta + uses.order.length) % uses.order.length;
    setMarked(uses.order[uses.current], true, true);
    showPosition();
    names?.pieces.get(uses.order[uses.current])?.[0]?.scrollIntoView({ block: "center" });
  };

  /** Marks every use of the entity [entity] in the code, [clicked] the current one; the line that steps through them. */
  const markUses = (view: FileView, entity: number, clicked: number) => {
    const order = occurrencesOf(view.occurrences, entity);
    const current = Math.max(0, order.indexOf(clicked));
    const line = el("div", "file-uses");
    line.append(el("b", null, t("inspector.inFile")), " ", el("span", null, t("inspector.uses", { count: order.length })));
    const position = el("span", "muted");
    const step = (delta: number, label: string, text: string) => {
      const button = el("button", "step", text);
      button.type = "button";
      button.title = label;
      button.setAttribute("aria-label", label);
      button.disabled = order.length < 2;
      button.addEventListener("click", () => stepUse(delta));
      return button;
    };
    line.append(step(-1, t("inspector.previous"), "‹"), position, step(1, t("inspector.next"), "›"));
    uses = { order, current, position };
    order.forEach((index, i) => setMarked(index, true, i === current));
    showPosition();
    return line;
  };

  const occurrenceBlock = (view: FileView, o: FileOccurrence, index: number, marked: number | null) => {
    const block = el("div", "occurrence");
    const status = el("div", "insp-status");
    status.appendChild(html(statusBadge(o.status, o.reason)));
    if (o.roles.length) {
      const roles = el("span", "muted", o.roles.map(roleLabel).join(", "));
      roles.title = o.roles.join(", ");
      status.appendChild(roles);
    }
    block.appendChild(status);
    if (o.entity !== null) {
      block.appendChild(entityBlock(view.entities[o.entity], undefined, index === marked ? markUses(view, o.entity, index) : undefined));
    } else if (o.candidates.length) {
      block.appendChild(el("div", "muted", t("inspector.candidates")));
      // Candidates are often overloads: their parameter lists show as much as tells them apart.
      const candidates = o.candidates.map(i => view.entities[i]);
      const options = listNameOptions(candidates);
      for (const candidate of candidates) block.appendChild(entityBlock(candidate, options(candidate)));
    } else {
      block.appendChild(el("div", "muted", t("inspector.noEntity")));
    }
    return block;
  };

  const doClose = () => {
    if (panel.hidden) return;
    panel.hidden = true;
    clearUses();
    shown?.focus();
    shown = null;
  };
  close.addEventListener("click", doClose);
  const onKey = (e: KeyboardEvent) => {
    if (!panel.isConnected) { document.removeEventListener("keydown", onKey); return; }
    if (e.key === "Escape" && !panel.hidden) {
      e.preventDefault();
      doClose();
    }
  };
  document.addEventListener("keydown", onKey);

  return {
    open(piece, codeNames) {
      clearUses();
      shown = piece;
      names = codeNames;
      const view = codeNames.view;
      const indexes = piece.dataset.o!.split(",").map(Number);
      // A piece may lie under several names (`l_pair.a` is the record's and the field's): the innermost is the one chosen.
      const marked = innermost(view.occurrences, indexes);
      const line = piece.closest<HTMLElement>(".ln")?.dataset.line;
      // The panel is made before the page's texts load.
      close.title = t("inspector.close");
      close.setAttribute("aria-label", close.title);
      title.textContent = line ? t("inspector.title", { line: formatNumber(Number(line)) }) : t("inspector.name");
      body.replaceChildren(...indexes.map(i => occurrenceBlock(view, view.occurrences[i], i, marked)));
      panel.hidden = false;
    },
    close: doClose
  };
}

/**
 * The inspector's header for [entity]: its kind and its name, a link to its page; a routine's parameter or local
 * (variable, constant, cursor, type) by its name alone, since its routine is the one being read.
 */
function entityHeader(entity: EntitySummary, options?: NameOptions) {
  const head = el("div", "entity");
  head.appendChild(kindBadgeNode(entity.kind));
  const name = el("a", "insp-name");
  name.href = entityHref(entity.key);
  const member = routineMemberName(entity);
  if (member !== null) {
    name.textContent = member;
    name.title = entity.display;
  } else {
    name.appendChild(nameNodes(entity, options));
  }
  head.appendChild(name);
  if (entity.external) head.appendChild(el("span", "badge external", t("entity.external")));
  return head;
}

/** Where [entity] is, as its page's header says it (`Declared in the spec, pkg/a.pks, line 1`), loaded on demand. */
function definitionLinks(own: EntityDetail, target: HTMLElement, declared: HTMLElement) {
  const line = declaredLine(own.kind, own.declared);
  if (line !== null) {
    declared.textContent = line;
    declared.hidden = false;
  }
  // The file is not the entity's own: every place names its file.
  const all = places(own).map(p => ({ ...p, file: true }));
  if (all.length === 0) {
    // An item or a parameter is defined by its module, not by code: its kind and its path, leading to its page.
    const forms = formsDefinition(own);
    if (forms === null) {
      target.replaceChildren(el("span", "muted", t("inspector.noDefinition")));
      return;
    }
    const path = el("a", "mono", forms.path);
    path.href = entityHref(own.key);
    target.replaceChildren(el("span", null, t(forms.kindKey) + " "), path);
    return;
  }
  const list = el("ul");
  for (const place of all) {
    const item = el("li");
    item.appendChild(html(placeHtml(place, own, null)));
    list.appendChild(item);
  }
  target.replaceChildren(list);
}

/** An entity with its declaration, its places, its uses in the code when [usesLine] gives them, and its ways out. */
function entityBlock(entity: EntitySummary, options?: NameOptions, usesLine?: HTMLElement) {
  const block = el("div", "target");
  block.appendChild(entityHeader(entity, options));
  const declared = el("div", "declared mono");
  declared.hidden = true;
  block.appendChild(declared);
  const definitions = el("div", "definitions");
  definitions.appendChild(el("span", "muted", t("inspector.loading")));
  block.appendChild(definitions);
  if (usesLine) block.appendChild(usesLine);
  const actions = el("div", "actions");
  const usesLink = el("a", "button", t("usage.title"));
  usesLink.href = entityHref(entity.key) + "&view=uses";
  const impact = el("a", "button", t("view.impact"));
  impact.href = entityHref(entity.key) + "&view=impact";
  const copy = el("button", "quiet", t("entity.copyKey"));
  copy.type = "button";
  copy.title = entity.key;
  copy.addEventListener("click", async () => {
    try {
      await navigator.clipboard.writeText(entity.key);
      copy.textContent = t("entity.copied");
      setTimeout(() => { copy.textContent = t("entity.copyKey"); }, 1500);
    } catch {
      prompt(t("entity.copyKey"), entity.key);
    }
  });
  actions.append(usesLink, impact, copy);
  block.appendChild(actions);
  detail(entity.key).then(own => {
    definitionLinks(own, definitions, declared);
    const count = own.usage.byStatus.reduce((n, c) => n + c.count, 0);
    // A routine's body has no uses of its own (its calls name the spec): no count rather than a zero.
    if (count > 0) usesLink.textContent = t("inspector.usedBy", { count });
  }, e => definitions.replaceChildren(el("span", "muted", t("error.message", { error: errorMessage(e) }))));
  return block;
}
