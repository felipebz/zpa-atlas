import type {Answer, EntityDetail, FileObject, FileView, FormsFile} from "../shared/api";
import {api, errorMessage} from "../shared/api";
import type {CodeContext, CodeHalf} from "./code-view";
import {chosenHalf, codeContext, codeHalves, markedLines} from "./code-view";
import {halfOf} from "./entity-view";
import {renderFormsTree} from "../forms/forms";
import type {CodeUnit} from "../forms/forms-view";
import {nodeId, unitNode} from "../forms/forms-view";
import {kindBadge, listNameOptions, nameHtml} from "../shared/entity-html";
import {segmentClass, segmentsByLine} from "../code/file-view";
import {entityHref, esc, getOrPut, lineHref} from "../shared/html";
import {formatNumber, t} from "../shared/i18n";
import {markBusy, markDone} from "../shared/region";
import type {NameFocus} from "../code/code-focus";
import {setupNameFocus} from "../code/code-focus";
import {createInspector} from "../code/inspector";

// An entity's own code, cut from its file with the file's colors and numbers, and the ways out to the whole of the
// object it is in: that object's first line, kept on top; the lines above and below, opening in place; the object's
// own code page, the entity's lines marked; its members beside the code. Its names open the inspector, which takes
// the members' place while open. File text only enters the DOM as text nodes.

/** The names of the code shown, from the keyboard. */
let names: NameFocus | null = null;

/** Moves to the next ([delta] 1) or previous (-1) name of the code shown. */
export function stepCodeName(delta: 1 | -1) {
  names?.step(delta);
}

/** Lines a fold adds at a time. */
const FOLD_STEP = 20;
const NARROW = window.matchMedia("(max-width: 700px)");

/** The code a half is in: a file's text, or a Forms module's piece of code with the module's objects. */
interface Source {
  view: FileView;
  forms: FormsFile | null;
}

const sources = new Map<string, Promise<Source>>();

function source(half: CodeHalf) {
  const unit = half.unit;
  if (unit === null) {
    return getOrPut(sources, half.path, () => api<Answer<FileView>>("api/file", { path: half.path, colors: true }).then(a => ({ view: a.result, forms: null })));
  }
  return getOrPut(sources, `${half.path}|${unit.key}|${unit.unitKind ?? ""}`, async () => {
    const forms = (await api<Answer<FormsFile>>("api/forms-file", { path: half.path, key: unit.key, unitKind: unit.unitKind, colors: true })).result;
    if (forms.code === null) throw new Error(half.path);
    return { view: forms.code.view, forms };
  });
}

/** Line [line] of [half]: in its file, or in its piece of Forms code. */
function lineOf(half: CodeHalf, line: number) {
  return lineHref(half.path, line, half.unit ? { ...half.unit, line } : null);
}

/**
 * The objects around a half's code: a file's own, or, for Forms code, the piece of code itself, the object every line
 * of it is in.
 */
function objectsOf(half: CodeHalf, source: Source): FileObject[] {
  const unit = half.unit;
  if (unit === null || source.forms === null) return source.view.objects;
  const node = unitNode(source.forms.tree, { key: unit.key, unitKind: unit.unitKind ?? null });
  return [{ unitKind: unit.unitKind ?? "", entity: node?.entity ?? source.forms.tree.root, line: 1, members: [] }];
}

/** The page of the code [half] of an object's member, or of the object itself. */
function codeHref(key: string, half: string | null, hash = "") {
  return entityHref(key) + "&view=code" + (half ? "&half=" + half : "") + hash;
}

/**
 * Fills [target] with [entity]'s code: the half the address [asked] for, or the one it opens on; switching halves
 * shows the other and tells [chosen], for the address.
 */
export async function showEntityCode(target: HTMLElement, entity: EntityDetail, asked: string | null, chosen: (half: string) => void) {
  const halves = codeHalves(entity);
  const shown = chosenHalf(halves, entity.kind, asked);
  if (shown === null) {
    target.innerHTML = `<p class="muted">${esc(t("code.none"))}</p>`;
    return;
  }
  target.innerHTML = `<p class="muted">${esc(t("banner.loading"))}</p>`;
  markBusy(target);
  let code: Source;
  try {
    code = await source(shown);
  } catch (e) {
    target.innerHTML = `<p class="failure">${esc(t("source.unavailable", { error: errorMessage(e) }))}</p>`;
    return;
  } finally {
    markDone(target);
  }
  const view = code.view;
  const context = codeContext(objectsOf(shown, code), view.lines.length, shown);
  target.innerHTML = toolsHtml(halves, shown, context, view) + (view.stale ? `<p class="warn inline">${esc(t("source.stale"))}</p>` : "") +
    fromHtml(shown, context) +
    `<div class="code-layout"><div class="code-main"></div><aside class="code-inspector" hidden></aside>` +
    `${code.forms ? formsOutlineHtml(shown, context, code.forms) : outlineHtml(entity, shown, context)}</div>` +
    `<p class="muted code-keys">${t("code.keys")}</p>`;
  const main = target.querySelector<HTMLElement>(".code-main")!;
  const pieces = new Map<number, HTMLElement[]>();
  main.append(...codeNodes(view, shown, context, pieces));
  const inspector = createInspector(target.querySelector<HTMLElement>(".code-inspector")!);
  names = setupNameFocus(main, piece => inspector.open(piece, { view, pieces }));
  names.reset();
  if (code.forms) showFormsOutline(target, shown, code.forms);
  for (const button of target.querySelectorAll<HTMLButtonElement>("button[data-half]")) {
    button.addEventListener("click", () => {
      chosen(button.dataset.half!);
      void showEntityCode(target, entity, button.dataset.half!, chosen);
    });
  }
  target.querySelector<HTMLInputElement>(".code-outline .filter")?.addEventListener("input", e => {
    const words = (e.target as HTMLInputElement).value.trim().toLowerCase();
    for (const item of target.querySelectorAll<HTMLElement>(".code-members li[data-name]")) item.hidden = !item.dataset.name!.includes(words);
  });
  target.querySelector(".code-lines .hl")?.scrollIntoView({ block: "center" });
}

function halfLabel(half: CodeHalf) {
  return `${esc(t(half.half === "spec" ? "code.spec" : "code.body"))} <span class="count">${esc(formatNumber(half.from))}–${esc(formatNumber(half.to))}</span>`;
}

function toolsHtml(halves: CodeHalf[], shown: CodeHalf, context: CodeContext, view: FileView) {
  const switcher = halves.length < 2 ? "" : `<span class="seg" role="group" aria-label="${esc(t("code.halves"))}">` + halves.map(h =>
    `<button type="button" data-half="${h.half}" aria-pressed="${h === shown}">${halfLabel(h)}</button>`).join("") + "</span>";
  const where = `<span class="muted"><span class="mono">${esc(shown.path)}</span> · ${esc(t("code.lines", { shown: shown.to - shown.from + 1, count: view.lines.length }))}</span>`;
  const whole = context.object && !context.self
    ? `<a class="button code-whole" href="${codeHref(context.object.entity.key, shown.half, `#L${shown.from}-L${shown.to}`)}">⤢ ${esc(t("code.whole", { name: context.object.entity.name }))}</a>` : "";
  return `<div class="tools code-tools">${switcher}${where}<span class="code-actions">${whole}` +
    `<a class="button" href="${lineOf(shown, shown.from)}">${esc(t("code.openFile"))} ↗</a></span></div>`;
}

/** On an object's page reached from one of its members: whose lines are marked, and the way back to it. */
function fromHtml(shown: CodeHalf, context: CodeContext) {
  const marked = markedLines(location.hash);
  if (!marked || !context.self) return "";
  const member = context.object!.members.find(m => m.line === marked.from);
  // Forms code lists no members: the lines alone, the way back is the browser's.
  if (!member) return `<p class="code-from">${esc(t("code.marked", { from: formatNumber(marked.from), to: formatNumber(marked.to) }))}</p>`;
  return `<p class="code-from">${t("code.from", { name: nameHtml(member.entity, { relative: true, noBadge: true }), from: esc(formatNumber(marked.from)), to: esc(formatNumber(marked.to)) })}` +
    ` <a href="${codeHref(member.entity.key, shown.half)}">${esc(t("code.back"))}</a></p>`;
}

/** The members of the object around the code, in file order, the entity marked; folded on a phone. */
function outlineHtml(entity: EntityDetail, shown: CodeHalf, context: CodeContext) {
  const object = context.object;
  if (object === null || object.members.length === 0) return "";
  const options = listNameOptions(object.members.map(m => m.entity), { relative: true, noBadge: true });
  const current = (m: FileObject["members"][number]) => m.entity.key === entity.key || m.line === shown.from;
  const items = object.members.map(m => `<li data-name="${esc(m.entity.name.toLowerCase())}"${current(m) ? ' class="current"' : ""}>` +
    `${kindBadge(m.entity.kind, true)} <a href="${codeHref(m.entity.key, shown.half)}"${current(m) ? ' aria-current="page"' : ""}>${nameHtml(m.entity, options(m.entity))}</a>` +
    `<span class="num">${esc(formatNumber(m.line))}</span></li>`).join("");
  const whole = `<a class="code-all${context.self ? " current" : ""}" href="${codeHref(object.entity.key, shown.half)}"${context.self ? ' aria-current="page"' : ""}>` +
    `${kindBadge(object.entity.kind, true)} ${esc(t("code.all"))}<span class="num">${esc(t("code.lineCount", { count: context.end - object.line + 1 }))}</span></a>`;
  return `<details class="code-outline"${NARROW.matches ? "" : " open"}><summary>${esc(t("code.outline", { name: object.entity.name }))} ` +
    `<span class="muted">${esc(t("code.members", { count: object.members.length }))}</span></summary>${whole}` +
    `<input type="text" class="filter" aria-label="${esc(t("code.filter"))}" placeholder="${esc(t("code.filter"))}"><ul class="code-members">${items}</ul></details>`;
}

/** The whole of the piece of Forms code, then the module's objects ([showFormsOutline]); folded on a phone. */
function formsOutlineHtml(shown: CodeHalf, context: CodeContext, forms: FormsFile) {
  const object = context.object!;
  const whole = `<a class="code-all${context.self ? " current" : ""}" href="${codeHref(object.entity.key, shown.half)}"${context.self ? ' aria-current="page"' : ""}>` +
    `${kindBadge(object.entity.kind, true)} ${esc(t("code.all"))}<span class="num">${esc(t("code.lineCount", { count: context.end }))}</span></a>`;
  return `<details class="code-outline"${NARROW.matches ? "" : " open"}><summary>${esc(t("code.outline", { name: forms.forms.title }))}</summary>` +
    `${whole}<div class="fpane"></div></details>`;
}

/** The module's objects as its page shows them, the piece of code shown marked; a piece of code opens its own code. */
function showFormsOutline(target: HTMLElement, shown: CodeHalf, forms: FormsFile) {
  const href = (unit: CodeUnit) => codeHref(unit.key, halfOf(unit));
  const tree = renderFormsTree(target.querySelector<HTMLElement>(".code-outline .fpane")!, forms.tree, {
    href, choose: unit => location.assign(href(unit))
  });
  tree.mark(nodeId(shown.unit!.key, shown.unit!.unitKind));
}

/** The context line, the folds and the lines of [shown]. */
function codeNodes(view: FileView, shown: CodeHalf, context: CodeContext, pieces: Map<number, HTMLElement[]>): HTMLElement[] {
  const segments = segmentsByLine(view.lines, view.occurrences, view.colors);
  const marked = markedLines(location.hash);
  const row = (number: number) => {
    const line = document.createElement("div");
    line.className = "ln";
    line.dataset.line = String(number);
    if (marked && number >= marked.from && number <= marked.to) line.classList.add("hl");
    const anchor = document.createElement("a");
    anchor.className = "num";
    anchor.textContent = String(number);
    anchor.href = lineOf(shown, number);
    anchor.tabIndex = -1;
    const code = document.createElement("span");
    code.className = "code";
    const text = view.lines[number - 1] ?? "";
    let at = 0;
    for (const segment of segments.get(number) ?? []) {
      if (segment.from > at) code.append(text.slice(at, segment.from));
      const piece = document.createElement("span");
      piece.className = segmentClass(segment, view.occurrences);
      piece.textContent = text.slice(segment.from, segment.to);
      if (segment.occurrences.length) {
        piece.dataset.o = segment.occurrences.join(",");
        piece.tabIndex = -1;
        piece.setAttribute("role", "button");
        for (const index of segment.occurrences) getOrPut(pieces, index, () => []).push(piece);
      }
      code.append(piece);
      at = segment.to;
    }
    if (at < text.length) code.append(text.slice(at));
    line.append(anchor, code);
    return line;
  };
  const nodes: HTMLElement[] = [];
  const object = context.object;
  if (object && !context.self) {
    const pinned = document.createElement("div");
    pinned.className = "code-context file-src mono";
    pinned.append(row(object.line));
    pinned.insertAdjacentHTML("beforeend",
      `<a class="code-within" href="${codeHref(object.entity.key, shown.half, `#L${shown.from}-L${shown.to}`)}">${esc(t("code.within", { name: object.entity.name }))} ›</a>`);
    nodes.push(pinned);
  }
  const source = document.createElement("div");
  source.className = "file-src mono";
  const lines = document.createElement("div");
  lines.className = "file-lines code-lines";
  for (let n = shown.from; n <= shown.to; n++) lines.append(row(n));
  source.append(lines);
  const range = { top: shown.from, bottom: shown.to };
  const members = (from: number, to: number) => object?.members.filter(m => m.line >= from && m.line <= to).length ?? 0;
  const fold = (up: boolean) => {
    const holder = document.createElement("div");
    holder.className = "code-fold";
    const render = () => {
      const left = up ? range.top - context.start : context.end - range.bottom;
      if (left <= 0) { holder.remove(); return; }
      const count = up ? members(context.start, range.top - 1) : members(range.bottom + 1, context.end);
      const about = t(up ? "code.above" : "code.below", { count: left }) +
        (count && object ? ": " + t("code.routines", { count, name: object.entity.name }) : "");
      holder.innerHTML = `<span class="muted">⋯ ${esc(about)}</span><span><button type="button" class="link" data-step="some">${esc(t(up ? "code.moreUp" : "code.moreDown", { count: Math.min(FOLD_STEP, left) }))}</button>` +
        ` · <button type="button" class="link" data-step="all">${esc(t(up ? "code.toStart" : "code.toEnd"))}</button></span>`;
    };
    holder.addEventListener("click", e => {
      const step = (e.target as Element).closest<HTMLElement>("button[data-step]")?.dataset.step;
      if (!step) return;
      const left = up ? range.top - context.start : context.end - range.bottom;
      const take = step === "all" ? left : Math.min(FOLD_STEP, left);
      if (up) {
        const added = [];
        for (let n = range.top - take; n < range.top; n++) added.push(row(n));
        lines.prepend(...added);
        range.top -= take;
      } else {
        for (let n = range.bottom + 1; n <= range.bottom + take; n++) lines.append(row(n));
        range.bottom += take;
      }
      render();
    });
    render();
    return holder;
  };
  nodes.push(fold(true), source, fold(false));
  return nodes;
}
