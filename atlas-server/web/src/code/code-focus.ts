// The names of a piece of code reached from the keyboard: one name only in the Tab order (the one last reached), the
// arrows moving from name to name (left and right) and from line to line (up and down), Enter or Space showing it.
// A name split in several pieces (its colors change inside it) counts once, by its first piece.

export interface NameFocus {
  /** Moves to the next ([delta] 1) or previous (-1) name: from the one in focus, else from the screen's top. */
  step(delta: 1 | -1): void;
  /** Moves to the first name on [line] or after it. */
  focusLine(line: number): void;
  /** Makes the first name the one in the Tab order, after the code changed. */
  reset(): void;
}

/** The pieces of [root] that start a name, in reading order. */
function nameStarts(root: HTMLElement) {
  return [...root.querySelectorAll<HTMLElement>(".occ")].filter(piece => {
    const before = piece.previousElementSibling as HTMLElement | null;
    return !(before?.classList.contains("occ") && before.dataset.o === piece.dataset.o);
  });
}

/** The first piece of the name [piece] is part of. */
function startOf(piece: HTMLElement) {
  let start = piece;
  for (let before = start.previousElementSibling as HTMLElement | null; before?.classList.contains("occ") && before.dataset.o === start.dataset.o;
    before = start.previousElementSibling as HTMLElement | null) start = before;
  return start;
}

const lineOf = (piece: HTMLElement) => piece.closest<HTMLElement>(".ln");

/** Wires the names of [root]; [show] is called with the name chosen (clicked, or Enter or Space on it). */
export function setupNameFocus(root: HTMLElement, show: (piece: HTMLElement) => void): NameFocus {
  let current: HTMLElement | null = null;
  const make = (piece: HTMLElement) => {
    if (current && current !== piece) current.tabIndex = -1;
    piece.tabIndex = 0;
    current = piece;
  };
  const go = (piece: HTMLElement | undefined) => {
    if (!piece) return;
    make(piece);
    piece.focus({ preventScroll: true });
    piece.scrollIntoView({ block: "nearest", inline: "nearest" });
  };
  root.addEventListener("click", e => {
    const piece = (e.target as Element).closest<HTMLElement>(".occ");
    if (!piece || !root.contains(piece)) return;
    make(startOf(piece));
    show(piece);
  });
  root.addEventListener("keydown", e => {
    const piece = (e.target as Element).closest<HTMLElement>(".occ");
    if (!piece || e.ctrlKey || e.metaKey || e.altKey) return;
    if (e.key === "Enter" || e.key === " ") {
      e.preventDefault();
      show(piece);
      return;
    }
    const names = nameStarts(root);
    const at = names.indexOf(startOf(piece));
    let next: HTMLElement | undefined;
    if (e.key === "ArrowRight") next = names[at + 1];
    else if (e.key === "ArrowLeft") next = names[at - 1];
    else if (e.key === "ArrowDown") next = names.slice(at + 1).find(n => lineOf(n) !== lineOf(piece));
    else if (e.key === "ArrowUp") {
      let j = at - 1;
      while (j >= 0 && lineOf(names[j]) === lineOf(piece)) j--;
      while (j > 0 && lineOf(names[j - 1]) === lineOf(names[j])) j--;
      next = names[j];
    } else return;
    e.preventDefault();
    go(next);
  });
  return {
    step(delta) {
      const names = nameStarts(root);
      const active = document.activeElement instanceof HTMLElement && root.contains(document.activeElement)
        ? document.activeElement.closest<HTMLElement>(".occ") : null;
      if (active) {
        go(names[names.indexOf(startOf(active)) + delta]);
        return;
      }
      const top = Number.parseFloat(getComputedStyle(document.documentElement).getPropertyValue("--stick-top")) || 0;
      go(delta > 0 ? names.find(n => n.getBoundingClientRect().top >= top) : [...names].reverse().find(n => n.getBoundingClientRect().bottom <= innerHeight));
    },
    focusLine(line) {
      const row = root.querySelector<HTMLElement>(`.ln[data-line="${line}"]`);
      if (!row) return;
      const names = nameStarts(root);
      go(names.find(n => {
        const at = Number(lineOf(n)?.dataset.line);
        return at >= line;
      }));
    },
    reset() {
      current = null;
      const first = nameStarts(root)[0];
      if (first) make(first);
    }
  };
}
