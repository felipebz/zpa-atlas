// The answers of the API, as `atlas-query`'s `Model.kt` serializes them: one type per class the page reads, with the
// same name and fields. The server writes every field (`explicitNulls`, `encodeDefaults`), so a nullable Kotlin field
// is `T | null`, never optional; a `Long` or `Int` is a number.

import {signInFor, signInWorked} from "./session";

/** The run an answer comes from; every API response carries it. */
export interface RunStamp {
  finishedAt: string;
  atlasVersion: string;
  zpaVersion: string;
  compilationSchema: string | null;
  metadataOrigin: string | null;
}

/** A query result with the run it was read from. */
export interface Answer<T> {
  run: RunStamp;
  result: T;
}

export interface Count {
  value: string;
  count: number;
}

/** `/api/run`: the run and its counts, and the width the page shows a tab with by default (2, 4 or 8). */
export interface RunAnswer extends Answer<RunSummary> {
  tabWidth: number;
}

export interface RunSummary {
  schemaVersion: number;
  sourcesRoot: string;
  startedAt: string;
  filesByParseStatus: Count[];
  occurrencesByStatus: Count[];
  coverageByKind: Count[];
  /** The files whose parse failed or was recovered, by path, cut at a cap; [parseProblemTotal] counts them all. */
  parseProblems: FileParse[];
  parseProblemTotal: number;
}

export interface FileParse {
  path: string;
  parseStatus: string;
}

/** What the index does not cover, for the whole index (`/api/coverage`). */
export interface IndexCoverage {
  /** The files whose parse failed or was recovered, cut at a cap; [parseProblemTotal] counts them all. */
  parseProblems: FileParse[];
  parseProblemTotal: number;
  /** By kind, those that may hide uses first. */
  notes: CoverageKind[];
  occurrencesByStatus: Count[];
  unresolvedByReason: Count[];
}

/**
 * The coverage notes of one kind: how many, in how many files, how many things they count, and whether what they leave
 * out may be a use of an object.
 */
export interface CoverageKind {
  kind: string;
  notes: number;
  files: number;
  items: number;
  hidesUses: boolean;
}

export interface CoverageNotePage {
  kind: string;
  total: number;
  rows: { path: string | null; message: string }[];
}

/**
 * What may be a use of an entity the index did not tie to it (`/api/entity-coverage`): the unresolved occurrences of
 * its name, and the lines that name it where the index tied no name; [mentionsComplete] false when only the first
 * [mentionsRead] lines holding the text were read.
 */
export interface EntityCoverage {
  name: string;
  unresolved: number;
  unresolvedShown: { path: string; line: number; written: string; reason: string | null; code?: CodeAt | null }[];
  mentions: number;
  mentionsShown: { path: string; line: number; text: string; code?: CodeAt | null }[];
  mentionsRead: number;
  mentionsComplete: boolean;
}

/** A package of the project with its uses (its own and its members'), and its member of most uses. */
export interface PackageUses {
  entity: EntitySummary;
  uses: number;
  topMember: EntitySummary | null;
  topMemberUses: number;
}

export interface EntitySummary {
  key: string;
  kind: string;
  display: string;
  external: boolean;
  /** The entity's own name (`entity.name`), the end of [display]: `P_A`, `RUN_JOB`, `NOTIFY_REQ@FAR.EXAMPLE.COM`. */
  name: string;
}

export interface SearchHit {
  key: string;
  kind: string;
  display: string;
  external: boolean;
  usages: number;
  name: string;
  memberUsages: number | null;
}

/** A page of entity search hits (`api/entities`): [rows] from [offset] of the [total] that match; [nextOffset] is null on the last page. */
export interface SearchPage {
  total: number;
  offset: number;
  nextOffset: number | null;
  rows: SearchHit[];
}

/** One-based lines, zero-based columns, exclusive end column, as stored. */
export interface Span {
  startLine: number;
  startCol: number;
  endLine: number;
  endCol: number;
}

export interface Location {
  path: string;
  span: Span;
  roles: string[];
  status: string;
  written: string;
  /** The kind of the unit it sits in: `PACKAGE` (a spec), `PACKAGE_BODY`, `TYPE`, `TYPE_BODY`…; null outside any unit. */
  unitKind: string | null;
  /** In a Forms module, the code the location is in and its line there; null elsewhere. */
  code: CodeAt | null;
}

/**
 * Where a line of a Forms module's text is in the code it belongs to (a trigger, a program unit, a record group query):
 * the code's entity [key], [unitKind] `PACKAGE` or `PACKAGE_BODY` for a package's halves (else absent or null), and
 * the [line] in the code's own text, numbered from 1.
 */
export interface CodeAt {
  key: string;
  line: number;
  unitKind?: string | null;
}

/** The Forms module an object belongs to: the module, its title (its internal name, else the name it is known by) and its file. */
export interface FormsInfo {
  module: EntitySummary;
  title: string;
  path: string;
}

/** The groups of a [FormsTree], as the Form Builder's Object Navigator has them. */
export type FormsGroupKind = "TRIGGERS" | "LIBRARIES" | "BLOCKS" | "ITEMS" | "PARAMETERS" | "PROGRAM_UNITS" | "RECORD_GROUPS";

/**
 * A Forms object in a [FormsTree], with the objects under it by group (a block's triggers and items, an item's
 * triggers). A package is two nodes, its specification and its body, told apart by [unitKind] as in [CodeAt].
 */
export interface FormsNode {
  entity: EntitySummary;
  groups: FormsGroup[];
  unitKind?: string | null;
}

/** The objects of a group of a [FormsTree], in the order of the module file. */
export interface FormsGroup {
  kind: FormsGroupKind;
  nodes: FormsNode[];
}

/** The objects of a Forms module, block or item (`api/forms-tree`); groups without objects are left out. */
export interface FormsTree {
  root: EntitySummary;
  groups: FormsGroup[];
}

/**
 * One piece of code of a Forms module (a trigger, a program unit's specification or body, a record group query):
 * entity [key], [unitKind] as in [CodeAt], and [view], its own text numbered from 1 with its occurrences, entities and
 * colors as `api/file` gives a whole file's.
 */
export interface FormsCode {
  key: string;
  unitKind: string | null;
  view: FileView;
}

/**
 * The code page of a Forms module file (`api/forms-file`): the module, its objects, and the piece of code asked for,
 * else the first in the tree's order; [code] null when the module has none.
 */
export interface FormsFile {
  forms: FormsInfo;
  tree: FormsTree;
  code: FormsCode | null;
}

/** A routine's other half: its body (`IN`) or, for a body, its spec (`OUT`), with its definitions. */
export interface Partner {
  entity: EntitySummary;
  direction: string;
  definitions: Location[];
}

export interface RelationLink {
  kind: string;
  direction: string;
  entity: EntitySummary;
}

export interface Overload {
  entity: EntitySummary;
  body: boolean;
  self: boolean;
}

/** A `CONTAINS` child, its uses (occurrences that are not a definition or declaration), what its declaration says and its documentation. */
export interface Member {
  entity: EntitySummary;
  usages: number;
  declared: Declared | null;
  documentation: Documentation[];
  /** zpa's reasons why its uses may be incomplete; null when nothing says so. */
  usesIncomplete: string[] | null;
}

/**
 * A declaration's documentation comment: its text (markers, separator and annotation lines left out, line breaks
 * kept), where it is, and `from` `SPEC` or `BODY` when it is the other half's (null when it is the declaration's own).
 */
export interface Documentation {
  text: string;
  textCut: boolean;
  /** `ABOVE`, `AFTER_IS`, `AFTER_BEGIN` or `END_OF_LINE`. */
  shape: string;
  path: string;
  line: number;
  from: string | null;
  /** In a Forms module, the code [line] is in and its line there; null elsewhere. */
  code?: CodeAt | null;
}

/** A declaration's type and value as the index keeps them: written, not resolved or evaluated. */
export interface DeclaredText {
  type: string | null;
  value: string | null;
  /** The value was too long and ends with `…`: the whole text is in the file. */
  valueCut: boolean;
}

/**
 * What a declaration says: a function's or cursor's return type, else its type; a parameter's default, or a variable's,
 * constant's or field's initial value.
 */
export interface Declared extends DeclaredText {
  /** `SPEC` when the value is the default the spec writes and this body's parameter leaves out. */
  valueFrom: string | null;
  /** On a body that says otherwise than its spec: what the spec says. */
  specText: DeclaredText | null;
}

export interface UsageSummary {
  byRole: Count[];
  byStatus: Count[];
  asCandidate: number;
}

/** One event of a trigger: its [timing], level (null for compound and system triggers) and column for `UPDATE OF`. */
export interface TriggerEvent {
  trigger: EntitySummary;
  timing: string;
  level: string | null;
  event: string;
  column: EntitySummary | null;
}

/** A column of a key, in key order; [column] is null when the index has no entity for it. */
export interface KeyColumn {
  name: string;
  column: EntitySummary | null;
}

/**
 * A primary, unique or foreign key the dictionary gave, on the relation [table] (`OWNER.TABLE`, always set; [relation]
 * is its entity, null when the index has none). A foreign key's [deleteRule] (`NO ACTION`, `CASCADE`, `SET NULL`) and
 * [referencedName] (`OWNER.NAME` of the key it references) are set; [references] is that key (whose own [references]
 * is null), null when the dictionary did not give it. A column at position i of a foreign key references the column
 * at position i of [references]. Other kinds of key have the three null.
 */
export interface TableKey {
  owner: string;
  name: string;
  kind: "PRIMARY_KEY" | "UNIQUE" | "FOREIGN_KEY";
  table: string;
  relation: EntitySummary | null;
  columns: KeyColumn[];
  /** The constraint's status is `ENABLED`. */
  enabled: boolean;
  deleteRule: string | null;
  referencedName: string | null;
  references: TableKey | null;
}

/** A column of a referencing foreign key: its entity, null when the index has none, and the column it [references] at the same position. */
export interface ReferencingColumn {
  name: string;
  column: EntitySummary | null;
  references: string | null;
  /** Its type as the index knows it; null when it does not. */
  type: ColumnSize | null;
}

/** A foreign key that references a key of the page's relation or column; [references] names that key (`OWNER.NAME`), one of the page's keys. */
export interface ReferencingKey {
  owner: string;
  name: string;
  table: string;
  relation: EntitySummary | null;
  columns: ReferencingColumn[];
  enabled: boolean;
  deleteRule: string | null;
  references: string;
  /** Listed by find_referencing_keys: 1 for a key of the entity asked about, 2 for a key of a level 1 table, …; null elsewhere. */
  level: number | null;
  /** The primary and unique keys of its table that hold its columns; null elsewhere. */
  childKeys: ChildKey[] | null;
}

/** A primary or unique key of a referencing foreign key's table: [holds] `ALL` its columns, or `PART`, those in [inside]. */
export interface ChildKey {
  name: string;
  kind: string;
  columns: string[];
  holds: string;
  inside: string[] | null;
}

export interface EntityDetail {
  key: string;
  kind: string;
  schema: string | null;
  name: string;
  display: string;
  external: boolean;
  parent: EntitySummary | null;
  /** The entities that hold it, outermost first, its parent last. */
  ancestors: EntitySummary[];
  children: Member[];
  relations: RelationLink[];
  definitions: Location[];
  overloads: Overload[];
  partners: Partner[];
  usage: UsageSummary;
  triggerEvents: TriggerEvent[];
  reads: EntitySummary[];
  views: EntitySummary[];
  baseColumns: EntitySummary[];
  viewColumns: EntitySummary[];
  /** A relation's own keys (primary, then unique, then foreign, by name); a column's, the keys it is a column of. */
  keys: TableKey[];
  /** The foreign keys whose referenced key is one of a relation's keys (its own included), or, for a column, contains it. */
  referencedBy: ReferencingKey[];
  /** Why [referencedBy] may not be all of them (`TABLES_NOT_VISIBLE`); null when nothing says so. */
  referencedByIncomplete: string[] | null;
  declared: Declared | null;
  /** Its own documentation first, then the other half's when it says something else; the other half's alone when it has none. */
  documentation: Documentation[];
  /**
   * zpa's reasons (CONDITIONAL_COMPILATION, …) why uses the index did not record cannot be ruled out; null when nothing
   * says so. Body globals and parameters have it; a parameter also gets its spec's or body's, whose uses it shows.
   */
  usesIncomplete: string[] | null;
  /** A standalone object type's: why its listed attributes may not be all (NOT_EXTRACTED, ALTER_TYPE); null when complete. */
  membersIncomplete: string[] | null;
  /**
   * A column's places (where PL/SQL reads its value into a target) counted by class, in the order FIXED_SIZE, UNKNOWN,
   * ANCHORED_ELSEWHERE, NO_SIZE, ANCHORED_TO_COLUMN when present; empty for any other entity.
   */
  placesByClass: Count[];
  /** For a column, how many places its value is one part of a concatenation in: apart from [placesByClass]. */
  concatenatedPlaces: number;
  /** For a variable, parameter, field or other PL/SQL target: the columns whose value is read into it, by key. */
  receives: EntitySummary[];
  /** For an object of a Forms module (the module included), the module; null otherwise. */
  forms: FormsInfo | null;
  /** For a Forms database block, what Forms queries and writes for it without code; absent otherwise. */
  formsBlock?: FormsBlock;
  /** For a Forms item, the column it stands for and what Forms does with it; absent otherwise. */
  formsItem?: FormsItem;
  /** For a Forms global (`:GLOBAL.ROUTE_USER`), the modules whose code uses it, by module name; absent otherwise. */
  formsGlobal?: FormsGlobalModule[];
}

/** The uses of a Forms global in one module: the module, its file, how many of its uses set the global and how many read it. */
export interface FormsGlobalModule {
  module: EntitySummary;
  path: string;
  writes: number;
  reads: number;
}

/**
 * A Forms block's data source or DML target: its [type] (`NONE`, `TABLE`, `PROCEDURE`, `QUERY`,
 * `TRANSACTIONAL_TRIGGERS`, `UNKNOWN`), its [name] as written, and its relation when the block is on a table.
 */
export interface FormsDataSource {
  type: string;
  name: string;
  entity?: EntitySummary | null;
}

/**
 * One of a Forms block's four operations (`QUERY`, `INSERT`, `UPDATE`, `DELETE`) and its [state]: `DONE` by Forms
 * without code, `REPLACED` by the block's [trigger], `NOT_ALLOWED`, or `NOT_FOLLOWED` by the index.
 */
export interface FormsOperation {
  operation: string;
  state: string;
  trigger?: EntitySummary | null;
}

/** What a Forms database block queries and writes: its source, its DML target, its four operations, its WHERE and ORDER BY ("" for none). */
export interface FormsBlock {
  source: FormsDataSource;
  target: FormsDataSource;
  operations: FormsOperation[];
  where: string;
  orderBy: string;
}

/**
 * What a Forms item says of its data: a [database] item or not, its [kind], its column as written ("": the item's own
 * name), the source's [column] and the DML target's [targetColumn] when another relation, and whether Forms reads it
 * in the block's query and writes it in its insert and its update.
 */
export interface FormsItem {
  database: boolean;
  kind: string;
  columnName: string;
  column?: EntitySummary | null;
  targetColumn?: EntitySummary | null;
  read: boolean;
  insertWrite: boolean;
  updateWrite: boolean;
}

/** The unit an occurrence is in; [entity] is its package, routine, view, trigger or type, null for a script. */
export interface UnitRef {
  kind: string;
  name: string;
  entity?: EntitySummary | null;
}

export interface CallArgument {
  ordinal: number;
  label: string | null;
  parameter: EntitySummary | null;
  span: Span;
  valueKind: string;
  /** The literal's value, or the name or bind as written; null for `NULL` and `EXPRESSION`. */
  value: string | null;
  /** For a `NAME`: the entity it names (for a record's field, the record), when the index knows it. */
  entity: EntitySummary | null;
  /** For a `NAME` that is a record's field: the field, as written after the record. */
  field: string | null;
  /** For a row record's field (a cursor `FOR` loop record, a `%ROWTYPE` variable, a cursor's row): the column it stands for. */
  column: EntitySummary | null;
  /** For a row record's field whose column is not known: why. */
  columnReason: string | null;
}

/**
 * The arguments bound to a parameter, or the values written to a column, that pass the same value: [value] null for
 * `NULL`, `BIND` and `EXPRESSION`; a `NAME` by what it names when the index knows it, else by the name as written.
 */
export interface ValueGroup {
  valueKind: string;
  value: string | null;
  count: number;
  /** For a `NAME`: the entity it names (for a record's field, the record), when the index knows it. */
  entity: EntitySummary | null;
  /** For a `NAME` that is a record's field: the field, as written after the record. */
  field: string | null;
  /** For a row record's field (a cursor `FOR` loop record, a `%ROWTYPE` variable, a cursor's row): the column it stands for. */
  column: EntitySummary | null;
  /** For a row record's field whose column is not known: why. */
  columnReason: string | null;
}

/** A column's declared type and its size: [length] in [unit], [scale] for a number. */
export interface ColumnSize {
  datatype: string | null;
  length: number | null;
  unit: string | null;
  scale: number | null;
}

/** A link between two columns, by the [column] at its other end: how the value gets there, and how sure the index is. */
export interface ColumnLink {
  column: EntitySummary;
  type: ColumnSize;
  hop: number;
  via: string;
  through: EntitySummary | null;
  written: string | null;
  parameter: EntitySummary | null;
  path: string;
  line: number | null;
  writes: number;
  viaView: boolean;
  sure: boolean;
  doubts: string[];
  functions: string[];
  concatenated: boolean;
  again: boolean;
  /** For PARAMETER: the parameters the value is passed through before [parameter], in order; absent when passed to it directly. */
  passedThrough?: EntitySummary[] | null;
}

/** A column written with the value of [from] ([WrittenColumnsPage]), and whether `S` fits. */
export interface WrittenColumn extends ColumnLink {
  from: EntitySummary;
  verdict: string | null;
  verdictReason: string | null;
  room: number | null;
}

/** The columns written with a column's value, the sure ones first, and what could not be followed. */
export interface WrittenColumnsPage {
  column: ColumnSize;
  size: number | null;
  sizeGiven: boolean;
  hops: number;
  rows: WrittenColumn[];
  offset: number;
  /** Where the next page starts; null on the last. */
  nextOffset: number | null;
  notFollowed: { value: string; count: number }[];
  /** The columns the column's foreign keys reference; null when it is in none. */
  parents: ParentColumn[] | null;
}

/** A column whose value is written to [to] ([SourceColumnsPage]). */
export interface SourceColumn extends ColumnLink {
  to: EntitySummary;
  /** For a record, the field the column is read into. */
  field: string | null;
}

/** The columns whose value lands in a column or a PL/SQL target, the sure ones first, and what else lands there, counted. */
export interface SourceColumnsPage {
  hops: number;
  rows: SourceColumn[];
  total: number;
  offset: number;
  nextOffset: number | null;
  /** The values that are no column's, by value kind. */
  otherValues: { value: string; count: number }[];
  /** What a column's value may be behind, by reason. */
  notFollowed: { value: string; count: number }[];
}

/** A column a foreign key of the page's column references: by [foreignKey], the column it [references], and its type. */
export interface ParentColumn {
  foreignKey: string;
  references: string | null;
  column: EntitySummary | null;
  type: ColumnSize | null;
}

/** How a place's target is declared, in the order the backend sorts places in. */
export type PlaceClass = "FIXED_SIZE" | "UNKNOWN" | "CALLER_DECIDES" | "ANCHORED_ELSEWHERE" | "NO_SIZE" | "ANCHORED_TO_COLUMN";

/**
 * What a place's target means for a size S of the column: smaller than S, taking a value cut on the way without an error, decided by each caller (an `OUT` parameter),
 * not known, holds S, follows the column (`%TYPE`), or a size of its own when S is not known.
 */
export type Verdict = "SMALLER" | "CUT" | "MASKED" | "CALLER_DECIDES" | "UNKNOWN" | "FITS" | "FOLLOWS" | "OWN_SIZE";

/** What a size counts: bytes, characters, or a number's digits before the point. */
export type SizeUnit = "BYTE" | "CHAR" | "DIGITS";

/** How a column's value arrives in a place: by a statement of code, or, for `BLOCK_QUERY`, by a Forms data block's own query into an item. */
export type PlaceSource = "SELECT_INTO" | "FETCH" | "RETURNING" | "ASSIGNMENT" | "IN_ARGUMENT" | "OUT_ARGUMENT" | "RETURNED" | "BLOCK_QUERY";

/**
 * A place a column's value is read into, in PL/SQL (`SELECT … INTO`, `FETCH … INTO`, `RETURNING … INTO`) or in a Forms
 * module (an item, parameter or global target; an item its block's query fills), and how its target is declared.
 */
export interface ColumnPlace {
  /** The column read: the page's column, or a view column computed from it ([viaView]). */
  read: EntitySummary;
  viaView: boolean;
  source: PlaceSource;
  /** `BULK COLLECT INTO`. */
  bulk: boolean;
  /**
   * Where the target is written: the file relative to the sources, one-based line, zero-based column. Line and column
   * are null for a place in no code (`BLOCK_QUERY`), whose [container] and [target] are the item.
   */
  path: string;
  line: number | null;
  column: number | null;
  /** The routine around it. */
  container: EntitySummary | null;
  /** The target as written: `l_code`, `l_pair.code`, `r_ord`. */
  targetWritten: string;
  /** The target's entity; null for a variable of an anonymous block. */
  target: EntitySummary | null;
  /** The field of a record target that takes the column (`CODE` of `r_ord`). */
  field: string | null;
  placeClass: PlaceClass;
  /** The target's (or field's) declaration as written: `varchar2(12)`, `orders.code%type`, `t_code`. */
  declaredType: string | null;
  /** For FIXED_SIZE, when known; for a number, the digits it holds before the point. */
  length: number | null;
  /** The unit of [length], resolved when none is written ([unitSource] says from where). */
  unit: SizeUnit | null;
  /** A number's scale: with [length], what to compare with the column's `NUMBER(p,s)`. */
  scale: number | null;
  /** The entity whose declaration decides the type: the column an anchor ends at, or the variable, field or type that writes the size. */
  typeSource: EntitySummary | null;
  /** `OUT` or `IN OUT` for a parameter target: each caller's argument holds the value too, and decides its type and size when the class is CALLER_DECIDES. */
  parameterMode: string | null;
  /** The value functions the column is read through, outer first (`NVL`; `UPPER`, `TRIM`); empty when read directly. */
  functions: string[];
  /**
   * For source `OUT_ARGUMENT`: the `OUT` or `IN OUT` parameter the argument is passed for, and the routine called. For
   * `IN_ARGUMENT`: the `IN` parameter and its routine. For `RETURNED`: only the routine, the function whose result it is.
   */
  argumentOf: EntitySummary | null;
  routine: EntitySummary | null;
  /** For `IN_ARGUMENT`: how many calls pass the column to [argumentOf]; for `RETURNED`, how many write the result here; and one of them. */
  callCount: number | null;
  callPath: string | null;
  callLine: number | null;
  /** The column's value is a part of a concatenation written into the target (`'C:' || code`): other text lands with it. */
  concatenated: boolean;
  /** For UNKNOWN, why: TARGET_UNDECIDED, DECLARATION_UNKNOWN, ANCHOR_UNRESOLVED, … */
  reason: string | null;
  /** What the target means for the size compared. */
  verdict: Verdict;
  /** The largest size S at which the place takes the whole value: FITS or FOLLOWS up to it; null when the verdict does not depend on S. */
  fitsUpTo: number | null;
  /** Why the verdict is UNKNOWN when the target's declaration is known: a unit, a length or a kind that does not compare. */
  verdictReason: "UNIT_MISMATCH" | "OTHER_COLUMN_UNKNOWN" | "NO_LENGTH" | "OTHER_KIND" | "LENGTH_NOT_LITERAL" | null;
  /** The size compared: the target's own, or the other column's for ANCHORED_ELSEWHERE. */
  comparedSize: number | null;
  comparedUnit: SizeUnit | null;
  /** Where an unwritten unit came from: the setting a unit was compiled with, or the index's default; null for numbers and sizeless targets. */
  unitSource: "WRITTEN" | "COMPILED" | "OPTION" | null;
  /** For COMPILED: the unit whose setting gave it (`type` such as `PACKAGE BODY`, `PACKAGE`, `PROCEDURE`). */
  unitCompiledIn: { owner: string; name: string; type: string } | null;
  /** For a concatenated place that fits: the size less S, room left for the other text. */
  room: number | null;
  /** Through SUBSTR or SUBSTRB: the most of the value they keep, in keptUnit, which the size is compared with too. */
  kept?: number | null;
  keptUnit?: "CHAR" | "BYTE" | null;
  /** Through LPAD or RPAD: the characters every value has, which the size is compared with alone. */
  exactLength?: number | null;
  /** The line of code the row shows (the call's argument for a parameter, else where its statement reads the column, else the target), with the piece to mark. */
  shown: PlaceLine | null;
  /** In a Forms module, the code [line] is in and its line there; null elsewhere. */
  code?: CodeAt | null;
  /** Likewise for [callLine]. */
  callCode?: CodeAt | null;
  /** For a parameter place ([parameterMode]) whose callers are not all listed: why (FORMS_CODE, a call of its Forms routine binds no argument); null where they are. */
  callersNotFollowed?: "FORMS_CODE" | null;
  /** For a Forms numeric item with a format mask the index reads: the digits it shows before the decimal separator. */
  maskDigits?: number | null;
  /** The other columns asked about whose value the same target takes at this place; null when only [read]'s (the page asks for one column). */
  alsoReads?: EntitySummary[] | null;
}

/** A row's line of code: where, the columns it marks (`to` null: to the end of the line), and its indexed text and colors when the page asked. */
export interface PlaceLine {
  path: string;
  line: number;
  from: number;
  to: number | null;
  text: string | null;
  stale: boolean | null;
  colors: number[][] | null;
  /** In a Forms module, the code [line] is in and its line there; null elsewhere. */
  code?: CodeAt | null;
}

/** A verdict and how many places have it. */
export interface VerdictCount {
  name: Verdict;
  count: number;
}

/** The places of one routine (or, for an anonymous block or a script, one file), in line order. */
export interface PlaceGroup {
  /** The routine; null for an anonymous block or a script. */
  container: EntitySummary | null;
  /** The routine's short name (no schema, no parameters), or the file name when [container] is null. */
  routine: string;
  packageName: string | null;
  /** The parameter names (`(P_ID, P_OUT)`), only for overloads of one package with the same name. */
  parameters: string | null;
  /** The file, relative to the sources. */
  path: string;
  /** In this group, under all filters. */
  smaller: number;
  masked: number;
  places: number;
  rows: ColumnPlace[];
}

/**
 * A page of a column's places grouped by routine (`api/places`), compared with a size S: [size] is the S used (null when
 * the column's is not known and none was given). [counts] count by verdict under every filter but the verdict one
 * ([totalPlaces] and [totalRoutines] too); [places] and [routines], with every filter. [nextOffset] is null on the last page.
 */
export interface PlaceGroupsPage {
  column: { datatype: string | null; length: number | null; unit: SizeUnit | null; scale: number | null };
  size: number | null;
  sizeGiven: boolean;
  counts: VerdictCount[];
  verdicts: Verdict[];
  places: number;
  routines: number;
  totalPlaces: number;
  totalRoutines: number;
  /** The places where the value is one part of a concatenation, under the words and the source filters. */
  concatenatedCount: number;
  /**
   * The unit a size written without one counts in by default, and how many places (under all filters but the verdict one)
   * took it; both null for a column whose type does not hold text (a number, a date).
   */
  optionUnit: "BYTE" | "CHAR" | null;
  optionSized: number | null;
  offset: number;
  groups: PlaceGroup[];
  nextOffset: number | null;
  groupsLeft: number;
  /** How many places fit up to each size. */
  fitsUpTo: SizeCount[];
  /** The columns the column's foreign keys reference; null when it is in none. */
  parents: ParentColumn[] | null;
}

/** How many places fit up to [size]. */
export interface SizeCount {
  size: number;
  count: number;
}

/**
 * What the places of a column are asked for: the size S to compare with (null for the column's), the verdicts listed,
 * words that must all appear in the target, routine, package or file, how the value arrives (null for any), whether
 * the places where it is one part of a concatenation are included, and the page, in groups.
 */
export interface PlaceQuery {
  size: number | null;
  verdicts: Verdict[];
  text: string;
  source: PlaceSource | null;
  concatenated: boolean;
  offset: number;
  limit: number;
}

/**
 * A use as a row. A use Forms makes without code (origin `FORMS_IMPLICIT`: a data block's query or DML, an item's
 * column) is on no line: its [span], [unit], [statementKind] and [code] are null, its [container] the block or item.
 */
export interface OccurrenceRow {
  id: number;
  path: string;
  span: Span | null;
  written: string;
  roles: string[];
  status: string;
  reason: string | null;
  origin: string;
  /** The entity in scope this row hit (the occurrence entity, or the candidate); null for a query row without entity. */
  matched: EntitySummary | null;
  viaCandidate: boolean;
  viaView: boolean;
  entity: EntitySummary | null;
  container: EntitySummary | null;
  unit: UnitRef | null;
  statementKind: string | null;
  candidates: EntitySummary[];
  arguments: CallArgument[];
  /** For a column write: the value written, one per row of its statement. */
  values: WrittenValue[];
  /** In a Forms module, the code the row is in and its line there; null elsewhere. */
  code: CodeAt | null;
  /** The lines of the SQL statement the row is in, as its span counts them; null outside a statement. */
  statement: { from: number; to: number } | null;
}

export interface WrittenValue {
  row: number;
  valueKind: string;
  value: string | null;
  /** For a `NAME`: the entity it names (for a record's field, the record), when the index knows it. */
  entity: EntitySummary | null;
  /** For a `NAME` that is a record's field: the field, as written after the record. */
  field: string | null;
  /** For a row record's field (a cursor `FOR` loop record, a `%ROWTYPE` variable, a cursor's row): the column it stands for. */
  column: EntitySummary | null;
  /** For a row record's field whose column is not known: why. */
  columnReason: string | null;
}

/** Counts over a set of occurrences, roles split; the occurrence query fills every list, "who uses" the first two. */
export interface Facets {
  byRole: Count[];
  byStatus: Count[];
  byOrigin: Count[];
  byEntityKind: Count[];
  byUnitKind: Count[];
  byReason: Count[];
  /** "Who uses": the rows by side (`OUTSIDE`, `INSIDE`), under the role and status filters. */
  bySide?: Count[] | null;
}

export interface OccurrencePage {
  rows: OccurrenceRow[];
  nextAfter: number | null;
  total: number;
  facets: Facets;
  /** The entities in scope whose uses may be incomplete, with zpa's reasons; null when none. */
  usesIncomplete: { key: string; reasons: string[] }[] | null;
}

export interface QuerySummary {
  total: number;
  facets: Facets;
}

/** The value of one dimension of a group; the fields the dimension does not use are null. */
export interface GroupValue {
  text: string | null;
  entity: EntitySummary | null;
  unit: UnitRef | null;
  path: string | null;
  valueKind: string | null;
}

export interface OccurrenceGroup {
  values: GroupValue[];
  count: number;
}

export interface GroupPage {
  dimensions: string[];
  groups: OccurrenceGroup[];
  totalGroups: number;
  offset: number;
  nextOffset: number | null;
}

/** A stored code, and whether only a later phase of the indexer produces it. */
export interface Code {
  code: string;
  reserved: boolean;
}

/** Every code the index stores, by enum, in the writer's order (`/api/codes`, which has no run stamp). */
export interface Codes {
  roles: Code[];
  statuses: Code[];
  entityKinds: Code[];
  unitKinds: Code[];
  origins: Code[];
  statementKinds: Code[];
  valueKinds: Code[];
  groupDimensions: Code[];
  reasons: Code[];
  parseStatuses: Code[];
  /** What a second row with the same key does to a statement that looks the table up by it, in [KeyLookupRow.verdict]'s order. */
  lookupVerdicts: Code[];
  relationKinds: Code[];
  formsDataTypes: Code[];
  formsItemKinds: Code[];
  formsOperations: Code[];
  formsOperationStates: Code[];
}

/** How one column of the key is compared by a lookup: its name alone when not by equality. */
export interface KeyComparison {
  column: string;
  comparedWith: string | null;
  operator: string | null;
  entity: EntitySummary | null;
  underOr: boolean | null;
  optional: boolean | null;
  functions: string | null;
}

/** One table reference that looks the table up by the key, as `api/key-lookups` gives it. */
export interface KeyLookupRow {
  path: string;
  line: number;
  endLine: number;
  statementKind: string;
  routine: EntitySummary | null;
  role: string;
  rows: string | null;
  coverage: "FULL" | "PARTIAL";
  verdict: string;
  decidedBy: string | null;
  caughtBy: string | null;
  columns: KeyComparison[];
  occurrence: number | null;
  occurrenceLine: number | null;
  /** For a lookup in Forms code, its unit and [line]'s line inside it. */
  code: CodeAt | null;
  /** The same for [occurrenceLine], the line of the code line the page shows. */
  occurrenceCode: CodeAt | null;
}

/**
 * What an entity uses: the entities outside it its code names, a page of [rows] by count. [container] is where its
 * code is (a routine's body): the lines behind a row are the uses inside it of the row's entity and what it contains.
 */
export interface DependencyPage {
  entity: EntitySummary;
  container: EntitySummary;
  rows: UsedEntity[];
  total: number;
  uses: number;
  byKind: Count[];
  byStatus: Count[];
  byOrigin: Count[];
  undecided: UndecidedUses[];
  /** The uses of Oracle's built-ins, supplied packages and types the sources do not declare. */
  builtIns: { count: number; names: UndecidedName[]; nameCount: number } | null;
  offset: number;
  nextOffset: number | null;
  usesIncomplete: { key: string; reasons: string[] }[] | null;
}

/** An entity used, its uses and those of the [members] it contains; [statuses] and [origins] other than RESOLVED and STATIC. */
export interface UsedEntity {
  entity: EntitySummary;
  count: number;
  roles: Count[];
  statuses: Count[];
  origins: Count[];
  members: UsedEntity[];
}

/** The uses of one [status] no entity was decided for, by [reasons], with the first [names] of [nameCount]. */
export interface UndecidedUses {
  status: string;
  count: number;
  reasons: Count[];
  names: UndecidedName[];
  nameCount: number;
}

/** A name as written that no entity stands for, its uses, and an ambiguous one's first candidates. */
export interface UndecidedName {
  written: string;
  count: number;
  roles: Count[];
  origins: Count[];
  candidates: EntitySummary[];
}

/** A page of what [key] uses. */
export async function dependencies(key: string, offset: number, limit: number): Promise<DependencyPage | null> {
  return (await api<Answer<DependencyPage | null>>("api/dependencies", { key, offset, limit })).result;
}

/** The lookups of a table by [columns] (its primary key, or those asked for: [columnsFrom]), counted [byVerdict]. */
export interface KeyLookupPage {
  table: EntitySummary;
  columns: string[];
  columnsFrom: "PRIMARY_KEY" | "ASKED";
  byVerdict: Count[];
  total: number;
  offset: number;
  rows: KeyLookupRow[];
  nextOffset: number | null;
}

/** What the lookups are asked for: the columns (the primary key when empty), the coverages and the verdicts (all when empty). */
export interface KeyLookupQuery {
  columns: string[];
  coverage: string[];
  verdicts: string[];
  offset: number;
  limit: number;
}

export async function keyLookups(key: string, query: KeyLookupQuery): Promise<KeyLookupPage | null> {
  const { columns, coverage, verdicts, offset, limit } = query;
  return (await api<Answer<KeyLookupPage | null>>("api/key-lookups", {
    key, columns: columns.join(","), coverage: coverage.join(","), verdicts: verdicts.join(","), offset, limit
  })).result;
}

export interface SourceLine {
  line: number;
  text: string;
  /** In a Forms module, the code the line is in and its line there; null elsewhere. */
  code?: CodeAt | null;
}

export interface SourceSnippet {
  path: string;
  lines: SourceLine[];
  stale: boolean;
  /** With `colors=true`: one list per line, each `[startCol, endCol, color]`; null when unreadable. */
  colors?: number[][][] | null;
}

/** The line an occurrence starts on, as the server reads its file now (`api/occurrence-lines`). */
export interface OccurrenceLine {
  id: number;
  /** Null when the file cannot be read or no longer has the line. */
  text: string | null;
  /** The file changed since indexing: the occurrence's span may no longer be at its place. Null when unreadable. */
  stale: boolean | null;
  colors: number[][] | null;
}

/** One occurrence of a [FileView]: the span of its name, and [entity] and [candidates] as indexes into [FileView.entities]. */
export interface FileOccurrence {
  at: number[];
  roles: string[];
  status: string;
  reason: string | null;
  entity: number | null;
  candidates: number[];
}

export interface FileView {
  path: string;
  stale: boolean;
  lines: string[];
  entities: EntitySummary[];
  occurrences: FileOccurrence[];
  /** How the indexer's parse of the file went: `OK`, `RECOVERED` or `FAILED`. */
  parseStatus: string;
  objects: FileObject[];
  /** With `colors=true`: `[startLine, startCol, endLine, endCol, color]` (see [CODE_COLORS]); null when not read. */
  colors: number[][] | null;
  /** `DB_SOURCE`, or `FORMS_MODULE`: a Forms module's page is the code page of its units ([FormsFile]), never its whole text. */
  kind: "DB_SOURCE" | "FORMS_MODULE";
}

/** An object the file declares at its top level, with the members it declares directly. */
export interface FileObject {
  unitKind: string;
  entity: EntitySummary;
  line: number;
  members: { entity: EntitySummary; line: number }[];
}

/** The colors of [FileView.colors], by their number: the analyzer's highlighter's kinds of text. */
export const CODE_COLORS = ["keyword", "literal", "comment", "doc"] as const;

/** One line a text search found: [id] is what `after` takes; [stale] is null when the server cannot read the file. */
export interface TextHit {
  id: number;
  path: string;
  line: number;
  text: string;
  entity: EntitySummary | null;
  stale: boolean | null;
  /** With `colors=true`: `[startCol, endCol, color]` on the line (see [CODE_COLORS]); null when not read. */
  colors?: number[][] | null;
  /** In a Forms module, the code the line is in and its line there; null elsewhere. */
  code: CodeAt | null;
}

export interface TextPage {
  rows: TextHit[];
  nextAfter: number | null;
  total: number;
  wholeIndex: boolean;
  /** The files the lines are in. */
  files: number;
  /** Each file of [rows] with its count of lines found, later pages included. */
  fileLines: Record<string, number>;
}

// ---- requests ------------------------------------------------------------------------------------------------------

/** The JSON the API answers is whatever the caller says it is: [T] is the caller's description of the answer. */
export async function api<T>(path: string, params?: Record<string, string | number | boolean | null | undefined>): Promise<T> {
  const url = new URL(path, window.location.href);
  for (const [k, v] of Object.entries(params || {})) {
    if (v !== null && v !== undefined && v !== "") url.searchParams.set(k, String(v));
  }
  const response = await fetch(url);
  if (response.status === 401 && await signInFor(response.status)) return new Promise<T>(() => {});
  const body = await response.json();
  if (!response.ok) throw new ApiFailure(body.error || response.statusText, response.status, body);
  signInWorked();
  return body;
}

/** A request the API refused: its message, HTTP status and error body. */
export class ApiFailure extends Error {
  constructor(message: string, readonly status: number, readonly body: { error?: string; timeout?: boolean; tooLarge?: boolean; nodes?: number; limit?: number }) {
    super(message);
  }
}

/** The text of an error caught from a request or a parse. */
export function errorMessage(e: unknown) {
  return e instanceof Error ? e.message : String(e);
}

/** One page of the places the column [key]'s value is read into, grouped by routine; null when the server has none to give. */
export async function columnPlaceGroups(key: string, query: PlaceQuery): Promise<PlaceGroupsPage | null> {
  const { size, verdicts, text, source, concatenated, offset, limit } = query;
  return (await api<Answer<PlaceGroupsPage | null>>("api/places", { key, size, verdicts: verdicts.join(","), text, source, concatenated, offset, limit })).result;
}
