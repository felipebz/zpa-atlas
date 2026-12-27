import {withParams} from "../shared/url-state";

// The views of an entity's page, one question each, without the page: which ones an entity has, which one opens
// first, and the address that names the one shown.

export type EntityView = "overview" | "uses" | "depends" | "code" | "reads" | "flow" | "size" | "lookups" | "impact";

export const VIEWS: EntityView[] = ["overview", "uses", "depends", "code", "reads", "flow", "size", "lookups", "impact"];

/** The kinds a statement looks up by their columns: their page lists those lookups. */
export const LOOKED_UP_KINDS = new Set(["TABLE", "VIEW", "MATERIALIZED_VIEW", "OBJECT_TABLE"]);

/** The kinds whose page is first of all their contents (members, columns, a module's objects): they open on them. */
const CONTAINER_KINDS = new Set(["PACKAGE", "TYPE", "TABLE", "VIEW", "MATERIALIZED_VIEW", "OBJECT_TABLE", "UNKNOWN_RELATION", "FORMS_MODULE", "FORMS_BLOCK"]);

/** The kinds whose value is read and written: their page counts how the code reads and writes them. */
export const READ_WRITTEN_KINDS = new Set([
  "COLUMN", "TABLE", "VIEW", "MATERIALIZED_VIEW", "OBJECT_TABLE", "UNKNOWN_RELATION", "PARAMETER", "PACKAGE_VARIABLE", "LOCAL_VARIABLE",
  "RECORD_FIELD", "FORMS_ITEM", "FORMS_GLOBAL", "FORMS_PARAMETER"
]);

/** The kinds a column's value is written to: their page lists the columns it comes from. */
export const SOURCE_KINDS = new Set([
  "COLUMN", "LOCAL_VARIABLE", "PACKAGE_VARIABLE", "PARAMETER", "RECORD_FIELD", "ATTRIBUTE", "FORMS_ITEM", "FORMS_PARAMETER", "FORMS_GLOBAL"
]);

/** The view an entity of [kind] with [uses] uses opens on, among those it has ([offered]): its code when nothing uses it. */
export function firstView(kind: string, offered: EntityView[], uses: number): EntityView {
  if (CONTAINER_KINDS.has(kind) && offered.includes("overview")) return "overview";
  if (uses === 0 && offered.includes("code")) return "code";
  return offered.includes("uses") ? "uses" : offered[0];
}

/**
 * The view the page shows: the one [search] names (`view=impact`) when the entity has it, else the one a link to a
 * section is in ([sectionView]), else the first.
 */
export function chosenView(search: string, offered: EntityView[], first: EntityView, sectionView: EntityView | null): EntityView {
  const named = new URLSearchParams(search).get("view") as EntityView | null;
  if (named && offered.includes(named)) return named;
  if (sectionView && offered.includes(sectionView)) return sectionView;
  return first;
}

/** [search] naming [view], left out when it is the [first]. */
export function viewSearch(search: string, view: EntityView, first: EntityView) {
  return withParams(search, { view: view === first ? null : view });
}
