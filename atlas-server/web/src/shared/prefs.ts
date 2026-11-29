import {browserStorage} from "./recent";

// The reader's choices of how the pages look, kept in the browser: the theme (the system's, light or dark) and the
// density of the lists. Each page's head applies the stored ones before it paints (see the inline script in the HTML),
// so that a dark page never flashes light.

export type Theme = "system" | "light" | "dark";
export type Density = "comfortable" | "compact";

const THEME_KEY = "atlas.theme";
const DENSITY_KEY = "atlas.density";

function stored(key: string) {
  try {
    return browserStorage()?.getItem(key) ?? null;
  } catch {
    return null;
  }
}

function store(key: string, value: string | null) {
  try {
    if (value === null) browserStorage()?.removeItem(key);
    else browserStorage()?.setItem(key, value);
  } catch {
    // Storage refused: the choice lasts until the page closes.
  }
}

export function theme(): Theme {
  const value = stored(THEME_KEY);
  return value === "light" || value === "dark" ? value : "system";
}

export function density(): Density {
  return stored(DENSITY_KEY) === "compact" ? "compact" : "comfortable";
}

/** Shows the pages in [chosen], and keeps it; the system's theme is no attribute at all. */
export function setTheme(chosen: Theme) {
  store(THEME_KEY, chosen === "system" ? null : chosen);
  if (chosen === "system") delete document.documentElement.dataset.theme;
  else document.documentElement.dataset.theme = chosen;
}

export function setDensity(chosen: Density) {
  store(DENSITY_KEY, chosen === "comfortable" ? null : chosen);
  if (chosen === "comfortable") delete document.documentElement.dataset.density;
  else document.documentElement.dataset.density = chosen;
}

/** The theme after [current] in the top bar's switch: the system's, then light, then dark. */
export function nextTheme(current: Theme): Theme {
  return current === "system" ? "light" : current === "light" ? "dark" : "system";
}
