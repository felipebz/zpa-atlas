import {errorMessage} from "./api";
import {t} from "./i18n";

// The parts of a page that load on their own: marked busy while they load, a failure said at once with a way to try
// again, and what they found said to assistive technology.

let live: HTMLElement | null = null;
let pending: number | undefined;

/**
 * Says [text] politely to assistive technology, once, after what the page is doing settles; a later text replaces
 * one not said yet. The page shows the same thing elsewhere: the region itself is hidden.
 */
export function announce(text: string) {
  if (!live) {
    live = document.createElement("p");
    live.className = "visually-hidden";
    live.setAttribute("role", "status");
    document.body.append(live);
  }
  const region = live;
  // Emptied first and filled a moment later: a region must be in the page before its text changes, and the same text
  // twice is said again.
  region.textContent = "";
  clearTimeout(pending);
  pending = window.setTimeout(() => { region.textContent = text; }, 100);
}

/** Marks [element] as loading, for assistive technology, until [markDone]. */
export function markBusy(element: HTMLElement) {
  element.setAttribute("aria-busy", "true");
}

export function markDone(element: HTMLElement) {
  element.removeAttribute("aria-busy");
}

/**
 * Fills [element] with the failure [e] (or [message], when the page words it), said at once, and a button that calls
 * [retry]; shows [element] if it was hidden.
 */
export function showFailure(element: HTMLElement, e: unknown, retry: () => void, message?: string) {
  const text = document.createElement("span");
  text.textContent = (message ?? t("error.message", { error: errorMessage(e) })) + " ";
  const button = document.createElement("button");
  button.type = "button";
  button.className = "retry";
  button.textContent = t("region.retry");
  button.addEventListener("click", retry);
  element.setAttribute("role", "alert");
  element.replaceChildren(text, button);
  element.hidden = false;
}
