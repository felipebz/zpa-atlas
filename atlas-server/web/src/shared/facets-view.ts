import type {Count} from "./api";
import {esc} from "./html";

// The facet chips of an answer, without the page: one toggle button per value, after the facet's name.

/** A facet: its [name], the `data-` [attribute] holding a value, how a value reads, and what it means where its words do not say. */
export interface Facet {
  name: string;
  attribute: string;
  label: (value: string) => string;
  hint?: (value: string) => string | null;
}

/**
 * The chips of [facet] for [counts], the [selected] values pressed, each count written by [format]: empty when a single
 * value would filter nothing and none is selected. A selected value stays (count 0) even when another filter leaves it
 * out of the counts.
 */
export function chipsHtml(counts: Count[], selected: Set<string>, facet: Facet, format: (count: number) => string) {
  if (counts.length <= 1 && selected.size === 0) return "";
  const listed = new Set(counts.map(c => c.value));
  const all = counts.concat([...selected].filter(v => !listed.has(v)).map(v => ({ value: v, count: 0 })));
  const chips = all.map(c => {
    const on = selected.has(c.value);
    const hint = facet.hint?.(c.value);
    const title = hint ? " title=\"" + esc(hint) + "\"" : "";
    return `<button type="button" class="chip ${on ? "on" : ""}" aria-pressed="${on}" data-${facet.attribute}="${esc(c.value)}"` +
      `${title}>${esc(facet.label(c.value))} (${esc(format(c.count))})</button>`;
  }).join("");
  return `<span class="facet-name muted">${esc(facet.name)}:</span> <span role="group" aria-label="${esc(facet.name)}">${chips}</span>`;
}

/** The selector of the chip [button] inside the element [scope] (`#usage`), to find it again once the chips are drawn anew. */
export function chipSelector(scope: string, button: { dataset: Record<string, string | undefined> }) {
  const [name, value] = Object.entries(button.dataset)[0] ?? [];
  if (!name) return null;
  const attribute = name.replace(/[A-Z]/g, c => "-" + c.toLowerCase());
  const quoted = (value ?? "").replace(/["\\]/g, String.raw`\$&`);
  return `${scope} button[data-${attribute}="${quoted}"]`;
}
