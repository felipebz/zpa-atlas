// How a catalog message becomes text, without the page: what `t` does once it has the message and the locale.

/** A message: plain text, or one text per plural category (and exact forms such as "=0"). */
export type Message = string | Record<string, string>;
export type Catalog = Record<string, Message>;

/** The values a message may fill in; `count` selects its plural form. */
export type Params = { count?: number; [name: string]: string | number | null | undefined };

/** A translator: the text of a catalog key with its values filled in. */
export type Say = (key: string, params?: Params) => string;

/** The placeholders that hold a place in a file: written as the file page writes its line numbers, without grouping. */
const POSITIONS = new Set(["line", "column"]);

/**
 * [message] as text: `count` selects the exact form (`=0`) or else the plural category; placeholders {name} are filled
 * from [params], numbers formatted except [POSITIONS]. A placeholder without a value stays as written; [key] stands for
 * a missing form.
 */
export function formatMessage(message: Message, key: string, params: Params, plurals: Intl.PluralRules, numbers: Intl.NumberFormat) {
  if (typeof message === "object") {
    // An exact form ("=0") wins over the plural category (Portuguese "one" covers 0 and 1).
    const count = params.count ?? 0;
    message = message["=" + count] ?? message[plurals.select(count)] ?? message.other ?? key;
  }
  return message.replace(/\{(\w+)\}/g, (match, name) => {
    const value = params[name];
    if (value === undefined || value === null) return match;
    return typeof value === "number" && !POSITIONS.has(name) ? numbers.format(value) : String(value);
  });
}

/** [text] with each ISO 8601 instant in it (`2026-11-29T00:27:22.536746949Z`) replaced by what [format] makes of it. */
export function replaceInstants(text: string, format: (iso: string) => string) {
  return text.replace(/\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2}(?:\.\d+)?)?(?:Z|[+-]\d{2}:\d{2})/g, format);
}

/**
 * How long before [now] the instant [then] (both in milliseconds) was, in the largest whole unit up to years: what
 * `Intl.RelativeTimeFormat` writes as `2 days ago`. Under a minute is `0 minute`, which it writes as `this minute`.
 */
export function elapsed(then: number, now: number): { value: number; unit: Intl.RelativeTimeFormatUnit } {
  const minutes = Math.max(0, Math.floor((now - then) / 60_000));
  const units: [Intl.RelativeTimeFormatUnit, number][] = [["year", 525_600], ["month", 43_200], ["week", 10_080], ["day", 1_440], ["hour", 60]];
  for (const [unit, size] of units) if (minutes >= size) return { value: -Math.floor(minutes / size), unit };
  return { value: -minutes, unit: "minute" };
}

/** A translator over [catalog] in [locale], for code that runs without the page (tests). */
export function sayIn(catalog: Catalog, locale: string): Say {
  const plurals = new Intl.PluralRules(locale);
  const numbers = new Intl.NumberFormat(locale);
  return (key, params) => formatMessage(catalog[key] ?? key, key, params ?? {}, plurals, numbers);
}
