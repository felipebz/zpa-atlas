import type {OccurrenceGroup} from "../shared/api";

// How the code reads and writes an entity, without the page: its uses counted by the kind of SQL statement they are in
// and by role, a use under each of its roles.

/** The roles the matrix shows first, in this order; the others follow by name. */
const FIRST_ROLES = ["READ", "WRITE"];

export interface ReadsMatrix {
  /** The roles counted, one column each: those of SQL statements left out, the statement kind says them. */
  roles: string[];
  /** One row per statement kind (null: in no SQL statement), the most uses first, the uses in none last. */
  rows: { statement: string | null; counts: Record<string, number>; total: number }[];
}

/** The matrix of [groups], counted by `STATEMENT_KIND` then `ROLE`. */
export function readsMatrix(groups: OccurrenceGroup[]): ReadsMatrix {
  const rows = new Map<string | null, { statement: string | null; counts: Record<string, number>; total: number }>();
  const roles = new Set<string>();
  for (const group of groups) {
    const statement = group.values[0]?.text ?? null;
    const role = group.values[1]?.text;
    if (!role || role.startsWith("SQL_")) continue;
    roles.add(role);
    const row = rows.get(statement) ?? { statement, counts: {}, total: 0 };
    row.counts[role] = (row.counts[role] ?? 0) + group.count;
    row.total += group.count;
    rows.set(statement, row);
  }
  const rank = (role: string) => FIRST_ROLES.includes(role) ? FIRST_ROLES.indexOf(role) : FIRST_ROLES.length;
  return {
    roles: [...roles].sort((a, b) => rank(a) - rank(b) || (a < b ? -1 : 1)),
    rows: [...rows.values()].sort((a, b) => Number(a.statement === null) - Number(b.statement === null) || b.total - a.total)
  };
}
