import type {Count, EntityCoverage, IndexCoverage} from "./api";
import type {Say} from "./i18n-format";

// The head of an answer, without the page: how sure its parts are, and what it may not include.

/** The statuses in the order a reader weighs them: what is proven, then what is in doubt, then what was not found. */
export const STATUS_ORDER = ["RESOLVED", "AMBIGUOUS", "UNVERIFIED", "PARTIAL_SOURCE", "DYNAMIC", "EXTERNAL", "UNRESOLVED"];

/** The counts of [byStatus] with a count, in [STATUS_ORDER] (a status it does not know last, by name). */
export function certaintyParts(byStatus: Count[]): Count[] {
  const rank = (status: string) => STATUS_ORDER.includes(status) ? STATUS_ORDER.indexOf(status) : STATUS_ORDER.length;
  return byStatus.filter(c => c.count > 0).sort((a, b) => rank(a.value) - rank(b.value) || (a.value < b.value ? -1 : 1));
}

/**
 * A line of what an answer may not include: its [text]; where it leads ([href], a part of the coverage page); whether
 * it is a [gap] or a check that found nothing; and, for the entity's own checks, which list opens under it ([list]).
 */
export interface ReachLine {
  text: string;
  href: string | null;
  gap: boolean;
  list?: "unresolved" | "mentions";
}

/**
 * What an answer about uses may not include: the files that did not parse cleanly and the kinds of notes that may hide
 * uses, from the whole [index]; then, for an [entity], the unresolved names that end in its name and the lines that
 * name it where the index tied no name (said even when there is none: that is worth knowing too). A name too short
 * for the text index has no line of mentions.
 */
export function reachLines(index: IndexCoverage, entity: EntityCoverage | null, say: Say): ReachLine[] {
  const lines: ReachLine[] = [];
  if (index.parseProblemTotal > 0) lines.push({ text: say("reach.parse", { count: index.parseProblemTotal }), href: "#parse", gap: true });
  for (const kind of index.notes.filter(k => k.hidesUses && k.items > 0)) {
    lines.push({ text: say("reach.kind", { label: kindLabel(kind.kind, say), count: kind.items }), href: "#kind-" + kind.kind, gap: true });
  }
  if (!entity) return lines;
  const name = entity.name;
  lines.push(entity.unresolved > 0
    ? { text: say("reach.unresolved", { count: entity.unresolved, name }), href: null, gap: true, list: "unresolved" }
    : { text: say("reach.unresolved.none", { name }), href: null, gap: false });
  if (entity.mentionsRead > 0 || entity.mentions > 0) {
    const read = entity.mentionsComplete ? "" : " " + say("reach.mentionsRead", { read: entity.mentionsRead });
    lines.push(entity.mentions > 0
      ? { text: say("reach.mentions", { count: entity.mentions, name }) + read, href: null, gap: true, list: "mentions" }
      : { text: say("reach.mentions.none", { name }) + read, href: null, gap: false });
  }
  return lines;
}

/** A kind of coverage note in words, else its code. */
export function kindLabel(kind: string, say: Say) {
  const key = "coverageKind." + kind;
  const label = say(key);
  return label === key ? kind : label;
}
