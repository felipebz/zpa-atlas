import type {ColumnPlace, EntitySummary, PlaceGroup, PlaceGroupsPage, PlaceSource, Verdict} from "../shared/api";
import {columnPlaceGroups, errorMessage} from "../shared/api";
import {codeLineNode} from "../code/code-line";
import {shownLine} from "../code/text-search";
import {fillHtml, placeHtml} from "../shared/entity-html";
import {codeBreaksHtml, entityHref, esc, lineHref, nameBreaksHtml, partBreaksHtml} from "../shared/html";
import {formatNumber, t} from "../shared/i18n";
import type {DetailPart} from "./places-view";
import {
    compareNote,
    compareUnitText,
    DEFAULT_VERDICTS,
    fileName,
    functionsCode,
    functionsText,
    groupCountsText,
    howText,
    moreText,
    optionSizedText,
    PLACE_SOURCES,
    placeDetail,
    rowAt,
    shownText,
    sizeShown,
    verdictButtons,
    VERDICTS,
    viewOf
} from "./places-view";
import {key, sectionHead} from "./entity-shared";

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
  const bar = shown.fill === null ? "" : `<span class="place-bar"><i data-bar-width="${Math.round(shown.fill * 100)}"></i></span>`;
  const sized = `<span class="place-sz">${bar}<span class="place-n">${esc(shown.text)}</span></span>`;
  // A number item's mask, under its length: the digits it shows decide the verdict as much as the length.
  const size = shown.mask === undefined ? sized : `<span class="place-szm">${sized}<span class="place-mask">${esc(shown.mask)}</span></span>`;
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
 * listed without verdicts; [setupPlaces]'s `onSized` is told when they move.
 */
function placeSize(holder: HTMLElement, page: PlaceGroupsPage) {
  const sized = page.column.length !== null;
  holder.classList.toggle("unsized", !sized);
  if (!sized || holder.closest("#view-size")) return;
  document.getElementById("view-size")!.append(holder);
  placesSized();
}

/** Told when the places move to a view of their own. */
let placesSized: () => void = () => {};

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
 * one part of a concatenation ([joinedOnly]) lists those places from the start; [onSized] is told when the column
 * turns out to have a size to compare with.
 */
export function setupPlaces(joinedOnly: boolean, onSized: () => void) {
  placesSized = onSized;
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
      void loadPlaceGroups(false);
      return;
    }
    if (target.closest("button.place-back")) {
      window.clearTimeout(placeState.typing);
      holder.querySelector<HTMLInputElement>(".place-size")!.value = "";
      placeState.size = null;
      void loadPlaceGroups(false);
      return;
    }
    if (target.closest("button.place-more")) {
      void loadPlaceGroups(true);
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
    void loadPlaceGroups(false);
  });
  void loadPlaceGroups(false);
}
