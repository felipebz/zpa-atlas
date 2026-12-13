// The server's Content-Security-Policy refuses a style attribute written in HTML. A bar is written with its size in
// `data-bar-width` (a percentage) or `data-bar-grow` (a flex-grow), and sized here through the DOM, which the policy
// allows, as soon as it is on the page.

/** Sizes the bars of [root], and [root] itself when it is one. */
export function sizeBars(root: Element | Document) {
  if (root instanceof HTMLElement) sizeBar(root);
  for (const bar of root.querySelectorAll<HTMLElement>("[data-bar-width], [data-bar-grow]")) sizeBar(bar);
}

function sizeBar(element: HTMLElement) {
  const { barWidth, barGrow } = element.dataset;
  if (barWidth !== undefined) element.style.width = `${barWidth}%`;
  if (barGrow !== undefined) element.style.flexGrow = barGrow;
}

if (typeof document !== "undefined") {
  new MutationObserver(records => {
    for (const record of records) {
      for (const node of record.addedNodes) if (node instanceof Element) sizeBars(node);
    }
  }).observe(document, { childList: true, subtree: true });
  sizeBars(document);
}
