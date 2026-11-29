// A tab list as the WAI-ARIA pattern has it: the selected tab alone in the Tab order, the arrows, Home and End moving
// between the tabs and selecting the one reached.

/** The tabs (`[role=tab]`) of [list] that are shown. */
const tabsOf = (list: HTMLElement) => [...list.querySelectorAll<HTMLElement>("[role=tab]")].filter(tab => !tab.hidden);

/** Marks the tab of [list] whose `data-[attribute]` is [value] selected, the others not, and only it in the Tab order. */
export function selectTab(list: HTMLElement, attribute: string, value: string) {
  for (const tab of list.querySelectorAll<HTMLElement>("[role=tab]")) {
    const selected = tab.dataset[attribute] === value;
    tab.setAttribute("aria-selected", String(selected));
    tab.tabIndex = selected ? 0 : -1;
    tab.classList.toggle("on", selected);
  }
}

/**
 * Wires the tabs of [list]: a click, or an arrow, Home or End reaching a tab, calls [choose] with its
 * `data-[attribute]` value (which then selects it, [selectTab]); the focus follows the keys.
 */
export function setupTabs(list: HTMLElement, attribute: string, choose: (value: string) => void) {
  list.setAttribute("role", "tablist");
  list.addEventListener("click", e => {
    const tab = (e.target as Element).closest<HTMLElement>("[role=tab]");
    if (tab && list.contains(tab)) choose(tab.dataset[attribute]!);
  });
  list.addEventListener("keydown", e => {
    const tabs = tabsOf(list);
    const at = tabs.indexOf(document.activeElement as HTMLElement);
    if (at < 0) return;
    const steps: Record<string, number> = { ArrowRight: (at + 1) % tabs.length, ArrowLeft: (at - 1 + tabs.length) % tabs.length, Home: 0, End: tabs.length - 1 };
    const next = steps[e.key];
    if (next === undefined) return;
    e.preventDefault();
    tabs[next].focus();
    choose(tabs[next].dataset[attribute]!);
  });
}
