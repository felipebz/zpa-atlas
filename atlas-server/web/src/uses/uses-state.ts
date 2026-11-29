import {listParam, withParams} from "../shared/url-state";

// The filters of an entity's "who uses" in the page's address: roles, statuses, the scope and, for a package or a
// type, the side; each written only when it differs from what the page shows first.

export type ScopeName = "implementations" | "children" | "views";
/** Where the uses of a package or type are listed from: other programs, or its own spec and body. */
export type Side = "OUTSIDE" | "INSIDE";

export interface UsesFilters {
  roles: string[];
  statuses: string[];
  /** The parts of the scope switched on, beside the entity itself. */
  scopes: ScopeName[];
  side: Side | null;
}

const SCOPES: ScopeName[] = ["implementations", "children", "views"];
/** The scope parameter for the entity alone, every part switched off: an empty value would mean "as first shown". */
const SELF = "self";

/** The filters [search] sets, over [first], what the page shows without any; a scope part [offered] lacks is left off. */
export function usesFiltersOf(search: string, first: UsesFilters, offered: ScopeName[]): UsesFilters {
  const scope = new URLSearchParams(search).get("scope");
  const side = new URLSearchParams(search).get("side");
  return {
    roles: listParam(search, "roles"),
    statuses: listParam(search, "status"),
    scopes: scope === null ? first.scopes : SCOPES.filter(s => offered.includes(s) && scope.split(",").includes(s)),
    side: first.side !== null && (side === "OUTSIDE" || side === "INSIDE") ? side : first.side
  };
}

/** [search] with [filters] written, those equal to [first] left out. */
export function usesSearch(search: string, filters: UsesFilters, first: UsesFilters) {
  const sameScope = filters.scopes.length === first.scopes.length && filters.scopes.every(s => first.scopes.includes(s));
  return withParams(search, {
    roles: filters.roles.join(","),
    status: filters.statuses.join(","),
    scope: sameScope ? null : SCOPES.filter(s => filters.scopes.includes(s)).join(",") || SELF,
    side: filters.side === first.side ? null : filters.side
  });
}
