/** The filters and mode of a query, as the page URL carries them. */
export type QueryParams = Record<string, string>;

/** The filters behind "more filters"; the URL setting any of them opens it. */
export const MORE = ["entityKinds", "schema", "external", "candidates", "unitKinds", "containerInside", "path", "statuses", "reasons", "origins",
  "statementKinds", "valueKind", "value"];
/** The filters set in [params] that "more filters" holds. */
export const moreSet = (params: QueryParams) => MORE.filter(name => params[name] !== undefined);

/** The filters of [params]: everything but the answer's own mode. */
export function filtersOf(params: QueryParams) {
  const { mode, groupBy, ...filters } = params;
  return filters;
}

/**
 * Whether [text], typed where a name goes, is an entity's key (`db:HR.COMPANY`, `forms:ROUTE_DESK/STOPS/CITY`,
 * `forms::GLOBAL.ROUTE_USER`): the filter is then that entity, not a name.
 */
export const isEntityKey = (text: string) => text.startsWith("db:") || text.startsWith("forms:");

/** What only modifies another filter: `inside` an entity, `containerInside` a container, `candidates` the entity filters. */
const MODIFIERS = new Set(["inside", "containerInside", "candidates"]);

/** Whether [params] narrows the query: a modifier alone does not, so it leaves the whole index. */
export const hasFilter = (params: QueryParams) => Object.keys(filtersOf(params)).some(name => !MODIFIERS.has(name));

/** The mode of [params] that a Run of other filters keeps: groups with their dimensions, or nothing for a list. */
export function modeOf(params: QueryParams | null): QueryParams {
  return params?.mode === "groups" ? { mode: params.mode, groupBy: params.groupBy } : {};
}

/**
 * The mode the bar sets: groups by its [dimensions] (repeats and empty selects left out), or a list. Without any
 * dimension it is a list, so the page never asks for groups with an empty `groupBy`.
 */
export function modeChosen(view: string, dimensions: string[]): QueryParams {
  const groupBy = [...new Set(dimensions.filter(Boolean))].join(",");
  return view === "groups" && groupBy ? { mode: "groups", groupBy } : {};
}

/** What groups are by when no dimension is chosen: the routine using it for one entity, else the entity used. */
export function defaultGroupBy(params: QueryParams) {
  return params.entity ? "CONTAINER" : "ENTITY";
}

/**
 * The query of the page's [search] string: every parameter but `lang` and those with an empty value (an empty value
 * is no filter), and the [defaultGroupBy] for groups without dimensions.
 */
export function paramsOf(search: string): QueryParams {
  const params: QueryParams = {};
  for (const [name, value] of new URLSearchParams(search)) if (value !== "" && name !== "lang") params[name] = value;
  if (params.mode === "groups" && !params.groupBy) params.groupBy = defaultGroupBy(params);
  return params;
}
