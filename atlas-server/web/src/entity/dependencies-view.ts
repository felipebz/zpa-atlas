import type {Count, EntitySummary} from "../shared/api";

// "What it uses" on an entity's page, without the page: which entities have it, the Uses page queries behind its
// counts, and the order it shows them in.

/** The kinds whose code the index holds, which the index answers what they use for. */
export const DEPENDENCY_KINDS = new Set([
  "PACKAGE", "PROCEDURE", "FUNCTION", "TYPE", "TRIGGER", "VIEW", "MATERIALIZED_VIEW", "CURSOR", "FORMS_MODULE", "FORMS_BLOCK",
  "FORMS_ITEM", "FORMS_TRIGGER", "FORMS_PROGRAM_UNIT", "FORMS_RECORD_GROUP", "FORMS_LIBRARY"
]);

/** The statuses of a use whose entity was decided: the only ones a row counts. */
export const DECIDED_STATUSES = "RESOLVED,UNVERIFIED,EXTERNAL,PARTIAL_SOURCE";

/**
 * The Uses page filters of the lines behind a count: the decided uses inside [container] of [entity] and, for a row
 * ([inside]), of what it contains, with [role] when given.
 */
export function usedQuery(container: string, entity: string, inside: boolean, role?: string): Record<string, string> {
  return { container, entity, ...(inside ? { inside: "true" } : {}), statuses: DECIDED_STATUSES, ...(role ? { roles: role } : {}) };
}

/** The Uses page filters of the uses inside [container] of one [status] and [reason] no entity was decided for. */
export function undecidedQuery(container: string, status: string, reason: string): Record<string, string> {
  return { container, statuses: status, reasons: reason };
}

/** The Uses page filters of the uses inside [container] of Oracle's built-ins, supplied packages and types. */
export function builtInQuery(container: string): Record<string, string> {
  return { container, reasons: "ORACLE_BUILT_IN" };
}

/** Up to [shown] names as written, an ellipsis when [total] has more. */
export function namesText(names: { written: string }[], total: number, shown = 6): string {
  return names.slice(0, shown).map(n => n.written).join(", ") + (total > shown ? ", …" : "");
}

/** [counts] the most first, then by name. */
export function mostFirst(counts: Count[]): Count[] {
  return [...counts].sort((a, b) => b.count - a.count || (a.value < b.value ? -1 : a.value > b.value ? 1 : 0));
}

/** How a member is named in its row: its key after the row's (`CODE` in a table's row, `RECS.ID` deeper), else its name. */
export function memberName(row: EntitySummary, member: EntitySummary): string {
  const prefix = row.key + (member.key.startsWith(row.key + "/") ? "/" : ".");
  return member.key.startsWith(prefix) ? member.key.slice(prefix.length).replace(/\(.*\)/, "").replace(/@BODY$/, "") : member.name;
}

/** The reasons of every entity of the asked one whose uses may be incomplete, each once. */
export function gapReasons(gaps: { reasons: string[] }[] | null): string[] {
  return [...new Set((gaps ?? []).flatMap(g => g.reasons))];
}
