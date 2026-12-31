import type {
    Code,
    Codes,
    Count,
    EntityDetail,
    EntitySummary,
    Facets,
    IndexCoverage,
    OccurrencePage,
    OccurrenceRow,
    RunAnswer,
    SearchHit,
    TextHit,
    TextPage
} from "../../src/shared/api";

// Answers as the server writes them, with what each test does not care about filled in.

export const run: RunAnswer = {
  run: { finishedAt: "2026-05-04T10:00:00Z", atlasVersion: "1", zpaVersion: "1", compilationSchema: "SHOP", metadataOrigin: "dictionary" },
  result: {
    schemaVersion: 1, sourcesRoot: "src", startedAt: "2026-05-04T09:00:00Z", filesByParseStatus: [{ value: "OK", count: 3 }], occurrencesByStatus: [],
    coverageByKind: [], parseProblems: [], parseProblemTotal: 0
  },
  tabWidth: 4
};

const list = (...values: string[]): Code[] => values.map(code => ({ code, reserved: false }));

export const codes: Codes = {
  roles: list("DEFINITION", "CALL", "READ", "WRITE"), statuses: list("RESOLVED", "UNRESOLVED"), entityKinds: list("TABLE", "COLUMN", "PACKAGE", "PROCEDURE"),
  unitKinds: list("PACKAGE_BODY"), origins: list("CODE"), statementKinds: list("SELECT"), valueKinds: list("STRING"), groupDimensions: list("ENTITY", "CONTAINER", "ROLE"),
  reasons: [], parseStatuses: [], lookupVerdicts: [], relationKinds: [], formsDataTypes: [], formsItemKinds: [], formsOperations: [], formsOperationStates: []
};

export const coverage: IndexCoverage = { parseProblems: [], parseProblemTotal: 0, notes: [], occurrencesByStatus: [], unresolvedByReason: [] };

export function entity(key: string, kind: string): EntitySummary {
  const display = key.slice("db:".length);
  return { key, kind, display, external: false, name: display.split("(")[0].split(".").pop()! };
}

export const hit = (key: string, kind: string): SearchHit => ({ ...entity(key, kind), usages: 1, memberUsages: null });

export const facets = (values: Partial<Facets> = {}): Facets =>
  ({ byRole: [], byStatus: [], byOrigin: [], byEntityKind: [], byUnitKind: [], byReason: [], ...values });

/** A use at [line] of the routine [container], its written name `USE_<id>`. */
export function use(id: number, container = "db:SHOP.ORDERS_API.SAVE()"): OccurrenceRow {
  return {
    id, path: "shop/orders_api.pkb", span: { startLine: id, startCol: 2, endLine: id, endCol: 8 }, written: "USE_" + id, roles: ["READ"], status: "RESOLVED",
    reason: null, origin: "CODE", matched: null, viaCandidate: false, viaView: false, entity: null, container: entity(container, "PROCEDURE"),
    unit: { kind: "PACKAGE_BODY", name: "ORDERS_API", entity: entity("db:SHOP.ORDERS_API", "PACKAGE") }, statementKind: null, candidates: [], arguments: [],
    values: [], code: null, statement: null
  };
}

export const uses = (rows: OccurrenceRow[], fields: Partial<OccurrencePage> = {}): OccurrencePage =>
  ({ rows, nextAfter: null, total: rows.length, facets: facets(), usesIncomplete: null, ...fields });

export function detail(key: string, kind: string, fields: Partial<EntityDetail> = {}): EntityDetail {
  const byStatus: Count[] = [{ value: "RESOLVED", count: 2 }];
  return {
    ...entity(key, kind), schema: "SHOP", parent: null, ancestors: [], children: [], relations: [], definitions: [], overloads: [], partners: [],
    usage: { byRole: [], byStatus, asCandidate: 0 }, triggerEvents: [], reads: [], views: [], baseColumns: [], viewColumns: [], keys: [], referencedBy: [],
    referencedByIncomplete: null, declared: null, documentation: [], usesIncomplete: null, membersIncomplete: null, placesByClass: [], concatenatedPlaces: 0,
    receives: [], forms: null, ...fields
  };
}

export const textHit = (id: number, path: string, text: string): TextHit =>
  ({ id, path, line: id, text, entity: null, stale: false, colors: null, code: null });

export const textPage = (rows: TextHit[], fields: Partial<TextPage> = {}): TextPage =>
  ({ rows, nextAfter: null, total: rows.length, wholeIndex: false, files: 1, fileLines: {}, ...fields });
