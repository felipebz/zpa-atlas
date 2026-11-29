import type {Count} from "./api";
import type {Facet} from "./facets-view";
import {chipSelector, chipsHtml} from "./facets-view";
import {formatNumber} from "./i18n";

export type {Facet} from "./facets-view";

/** The chips of [facet] into the element [id] ([chipsHtml]). */
export function renderChips(id: string, counts: Count[], selected: Set<string>, facet: Facet) {
  document.getElementById(id)!.innerHTML = chipsHtml(counts, selected, facet, formatNumber);
}

/**
 * The selector of the chip inside [scope] that has the focus, or null: chips are drawn anew when they filter, and the
 * one pressed from the keyboard gets the focus back ([refocus]).
 */
export function focusedChip(scope: string) {
  const button = document.activeElement?.closest<HTMLElement>(`${scope} button.chip, ${scope} button[data-side], ${scope} button[data-grouping]`);
  return button ? chipSelector(scope, button) : null;
}

/** Gives the focus to the element [selector] finds, if there is one. */
export function refocus(selector: string | null) {
  if (selector) document.querySelector<HTMLElement>(selector)?.focus();
}
