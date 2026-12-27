//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.query.AtlasIndex

/**
 * What the agent reads of the tools: the server's instructions and each tool's description, and the notes they share.
 * Every text is sent as is, in `initialize` and `tools/list`.
 */
internal object McpToolTexts {
    const val INSTRUCTIONS =
        "zpa-atlas indexes Oracle PL/SQL and tables: who calls, reads, writes what, with what values.\n" +
            "- search_entities: key from name (pack.proc, tab.col).\n" +
            "- get_entity: kind, definitions (spec, bodies), members, columns, declaration, docs, views; " +
            "a column's datatype, NOT NULL, keys. find_referencing_keys: foreign keys to them.\n" +
            "- find_column_places: where a column's value lands, if it holds or cuts a size (size, else today's); " +
            "find_written_columns: columns written with it (grow too); together: all growing with it (keys, " +
            "writes, rounds), their places: find_column_places together.\n" +
            "- find_source_columns: where a column's or variable's value comes from.\n" +
            "- find_usages: who uses an entity (spec, body, members, views); group_usages: counts by routine, " +
            "file, view; find_dependencies: what it uses. find_impact: callers' callers to entry points.\n" +
            "- find_key_lookups: each lookup by a table's key, a duplicate's effect.\n" +
            "- find_occurrences, group_occurrences: across code (a package's writes, calls by name pattern, CRUD " +
            "matrix).\n" +
            "- get_values: what a parameter or column gets; find_value_sites: its lines. A column's " +
            "computation: its writes (group_usages, find_usages, write roles), not get_values.\n" +
            "- get_source: lines of a file, entity (key) or routine (name), only on the server, not on the local " +
            "disk.\n" +
            "- search_text: other text (XML tags, messages, comments, SQL strings) in container_name " +
            "(package, routine), path.\n" +
            "- paths keeps, exclude_paths drops files (tests) in code lists; uncounted.\n" +
            "Order: group_, find_, get_source.\n" +
            "Row file: path, line: span.startLine (none: Forms use, no code). Left out: nulls; false, [] in list " +
            "items; an entity's display if key minus db:/forms:, name if key ends so, external false. Keyless " +
            "entity: in the row's container (else routine), key = that key.name; keyless code: in that unit. A " +
            "type may be its datatype; counts: {value: count}. Result: cutForSize: cut at ${McpAnswers.MAX_CHARS} " +
            "chars (go on: nextAfter/nextOffset/nextLine; lower list limit; lines cut); capped: a size argument " +
            "at its maximum. Refused: isError, {\"error\": message}."

    const val NARROW = "The whole index was searched: pass the package or routine name as container_name, or a " +
        "file or folder as path, to search only there."

    /** What the index does not answer, said by the tools that would otherwise seem to. */
    private const val NOT_ANSWERED =
        "Not indexed: reports, Forms menus and object libraries, and code outside the indexed sources; dynamic SQL is partial. " +
            "A status other than RESOLVED means the index is not sure: say so in the answer."

    private const val PATH_FILTER =
        "paths keeps some files, exclude_paths leaves some out (tests), each path prefixes or * patterns; what they " +
            "leave out is not counted."

    private const val PATHS =
        "Its paths are on the server, relative to its sources folder: read the text with get_source, not from a local disk."

    private const val KEYS =
        "Entity keys: db:SCHEMA.NAME; a member as db:SCHEMA.PACKAGE.MEMBER, a column as db:SCHEMA.TABLE.COLUMN. " +
            "A procedure or function ends with its parameter list, db:HR.PKG.RUN(P_A IN NUMBER,P_B IN VARCHAR2); " +
            "its parameters add .P_A, its body @BODY after the list; #2, #3 tell apart the same signature. " +
            "What a package body declares for itself is db:HR.PKG.G_X@BODY; a field of its record type adds .F. " +
            "~ is an unknown schema (db:~.DBMS_SQL). Through a database link: db:SCHEMA.NAME@LINK, or db:NAME@LINK. " +
            "Forms: forms:ORDERS/BLOCK/ITEM/TRIGGER, forms:ORDERS/PROGRAM_UNIT (a package with its members), " +
            "forms:ORDERS/PARAMETER/P, forms::GLOBAL.G (a global)."

    private const val STATUSES =
        "status: RESOLVED is proven; the others say why the index is not sure: UNVERIFIED (not checked, no " +
            "dictionary), AMBIGUOUS (several candidates, in candidates), UNRESOLVED (not found; reason says why), " +
            "EXTERNAL (beyond a database link), DYNAMIC (dynamic SQL), PARTIAL_SOURCE (code the parser recovered)."

    private const val ROLES =
        "roles: DECLARATION (a package spec and what it declares), DEFINITION (any other declaration: a local, a " +
            "type, a body); READ, WRITE (a variable, or a column in SQL); CALL; SQL_SELECT, SQL_INSERT, SQL_UPDATE, " +
            "SQL_DELETE, SQL_MERGE, SQL_LOCK (a table, view or column in that statement); TYPE_USE (as a type, %TYPE, " +
            "%ROWTYPE); RAISE, HANDLE (exceptions); IMPLICIT: its other roles, made without the name written (select *, " +
            "insert without a column list); DDL_CREATE, DDL_ALTER, DDL_DROP, " +
            "DDL_TRUNCATE, DDL_ANALYZE (the object of a DDL statement)."

    private const val IMPLICIT_USES =
        "origin FORMS_IMPLICIT: a use Forms makes without code (a data block's query or DML of its table; an item's " +
            "read or write of its column), with no span, unit or line; container is the block or " +
            "item, path the module's file."

    private const val FORMS_NAMES =
        "Forms code: :BLOCK.ITEM, :ITEM, :PARAMETER.P, :GLOBAL.G are READ/WRITE uses; GO_BLOCK, GO_ITEM, " +
            "EXECUTE_TRIGGER, CALL_FORM, OPEN_FORM, NEW_FORM with a literal CALL the block, item, trigger or module. " +
            "Missing: NO_SUCH_* or MODULE_NOT_INDEXED."

    const val SEARCH = "Finds entities by name, for the key the other tools need: needs name, a prefix (run_job) or a dotted " +
        "name (pack.run_job, tab.col, schema.tab.col). The entities named exactly as asked come first (for a dotted name, " +
        "those whose own name is its last part, under the parents it names), a database one before a Forms one, then " +
        "those of the indexed sources before the others, by name; exact true keeps those alone. A page at a time " +
        "(nextOffset, absent on the last page); total counts every match. Each hit: key, kind, name, external (outside the indexed sources: dictionary only), " +
        "usages (uses of its own name: occurrences but definitions and declarations) and, for a package, type, table or view, " +
        "memberUsages (uses of its members, counted alike; a package's callers are there). It finds tables, views, columns, packages, " +
        "procedures, functions, parameters, types, object type attributes, package variables and constants (a body's own " +
        "included), sequences, synonyms, triggers and Forms objects (modules, blocks, items, parameters, globals, " +
        "triggers, program units); a routine's own variables only with kind, or under their routine's dotted name. $KEYS"

    const val ENTITY = "What one entity is: needs its key. Its kind, parent, definitions (file and line), overloads, children (members " +
        "or columns, with their uses), relations, triggers and the views that read it. For a routine spec, its bodies " +
        "(never cut); for a body, its spec. declared (entity, child): as written: type " +
        "(a return type); value, a default or initial value, valueCut if cut; valueFrom SPEC: a " +
        "body's parameter takes its spec's default; specText: the spec's, where a body differs. documentation (entity, " +
        "child): its doc comment, then the other half's (from SPEC or BODY) if different. usesIncomplete (entity, " +
        "child): why uses may be more. membersIncomplete (object type): attributes may be more. keys (dictionary): a " +
        "table's keys, or a column's; referencedBy: foreign keys to them, cut, columns by name (find_referencing_keys: all, with types, triggers); " +
        "referencedByIncomplete: there may be more. placesByClass (column): where its value lands alone, by class; " +
        "concatenatedPlaces: where it is in a || (find_column_places lists both); receives: columns read " +
        "into this target. formsBlock: source, target, operations DONE (by Forms, no code), REPLACED (trigger), " +
        "NOT_ALLOWED, NOT_FOLLOWED; formsItem: column, read, insertWrite, updateWrite; formsGlobal: the modules using " +
        "it, writes, reads. $PATHS $KEYS"

    const val WRITTEN =
        "The columns written with a column's value, which must grow with it: needs a COLUMN key. Row: column, " +
            "type (datatype, length, unit, scale as in find_column_places), via: SAME_STATEMENT " +
            "(insert-select, update set b = a, merge), TRIGGER_ROW (:new.a), TARGET (read into variable, field, Forms " +
            "item, global: through; block DML: no line), PARAMETER (target passed; parameter written; passedThrough: " +
            "earlier, in order), RECORD (written whole: field at the column's position); written (as " +
            "written); path, line: first write's value. sure (a write surely carries it) or doubts: " +
            "TARGET_WRITTEN_ELSEWHERE, TARGET_HOLDS_OTHER_COLUMNS, FORMS_GLOBAL, VALUE_CHANGED (functions, outer first, " +
            "or ||), EXPRESSION, TYPE_ONLY (a field by type alone, none read into it). verdict of size S (size, else the " +
            "column's), as find_column_places (number to text: chars S needs): SMALLER, CUT, FITS, UNKNOWN (verdictReason), " +
            "FOLLOWS (growing); room (concatenated). viaView. parents: columns its foreign keys reference, type " +
            "(grow too). The column itself is left out. notFollowed (all rows): TARGET_NOT_KNOWN, " +
            "ARGUMENT_NOT_BOUND (overload undecided, arguments untaken), CALL_NOT_RESOLVED (no routine), " +
            "CALLERS_NOT_FOLLOWED (OUT parameter an unbound Forms call reaches), ROUTINE_NOT_INDEXED (no body), " +
            "FIELD_NOT_KNOWN (element field in expression), READ_IN_EXPRESSION (argument reading it, or " +
            "parameter written, in one), COLUMN_ARGUMENT (itself passed: SQL, :new.a); Oracle's calls not counted. A short list is " +
            "not all. hops 2, 3 follow on (from, hop); again (true only): reached " +
            "earlier, not followed on. Rows by hop, column followed, sure first, paged (nextOffset), total: all rows. " +
            "group_by COLUMN, FILE instead: count, writes, sure (as a row), verdict (worst), totalGroups. " +
            "together: the set to grow with it to S: members (column, type if known, round, reason " +
            "PARENT|CHILD|WRITTEN, from, foreignKey, path, line), paged, total, rounds, byReason; leftOut (why FITS, " +
            "CUT, DOUBTS, UNKNOWN; verdict, doubts), byWhy; notFollowed; stopped. find_column_places together: it as growing."

    const val SOURCES =
        "Where a value comes from: the columns whose value is written to a column or lands in a PL/SQL target. It needs " +
            "the key of a COLUMN, variable, parameter, record field, Forms item or global. Row: column (the source), its " +
            "type, to (what it is written to), via, through, parameter, functions, concatenated, sure or doubts, path, " +
            "line: find_written_columns' link, read backward. Besides columns: otherValues counts what else is written " +
            "or passed there, by get_values' valueKind (STRING, NUMBER, NULL, BOOLEAN, BIND, DEFAULT, FIELD, EXPRESSION " +
            "reading no column, NAME: constant, SYSDATE, sequence, parameter without calls), FORMS_ITEM (item no " +
            "column is read into, nor code sets), SELF (its own value back: no row); notFollowed what may hide a column. A short list is not all. via: SAME_STATEMENT, " +
            "TRIGGER_ROW (:new.a), TARGET (read into through; none: into the target asked, its field), PARAMETER " +
            "(through passed; none: the column itself; passedThrough: earlier parameters, in order), RECORD (written whole). " +
            "written: as written; writes: how many, path, line the first's (none: Forms block DML). sure: a write surely " +
            "carries it; doubts: TARGET_WRITTEN_ELSEWHERE, TARGET_HOLDS_OTHER_COLUMNS, FORMS_GLOBAL, VALUE_CHANGED " +
            "(functions, outer first, or ||), EXPRESSION (one part), TYPE_ONLY (a field by type alone). viaView: by a view's column. " +
            "notFollowed: READ_IN_EXPRESSION (passed, or a parameter written, inside one), COLUMN_ARGUMENT (a column " +
            "itself passed on the way: SQL, :new.a), ASSIGNED (it, or a name written or passed, even in an expression, set in code: find_usages, " +
            "role WRITE), NO_VALUE (value not read), THROUGH_VIEW (view's column written: ask it), TARGET_NOT_KNOWN (declaration without key), " +
            "FIELD_NOT_KNOWN (element field in expression), ARGUMENT_NOT_BOUND, CALL_NOT_RESOLVED, CALLERS_NOT_FOLLOWED " +
            "(calls binding none). hops 2, 3 go on from each column (hop, to; counts too); " +
            "again: reached earlier, not followed on. Rows by hop, to, sure first, paged (nextOffset), total. group_by " +
            "COLUMN, FILE instead: count, writes, sure, totalGroups."

    const val PLACES =
        "Where a column's value lands in PL/SQL: needs a COLUMN key. Row: variable, parameter, field, Forms item, global " +
            "taking it: placeClass, verdict vs S (size, else the column's; number: integer digits), CUT: fits, but SUBSTR, " +
            "LPAD, RPAD cuts S silently; fitsUpTo: largest S taken whole (none: S moot). Rows by verdict, file, line; " +
            "viaView; counts by verdict, fitsUpTo; parents: columns its foreign keys reference (type; grow too). group_by " +
            "TARGET, FILE, VERDICT, COLUMN (read): groups (values, count), totalGroups. placeClass (its verdicts): FIXED_SIZE " +
            "(length, precision, PLS_INTEGER; Forms number: Maximum Length): SMALLER, MASKED, FITS, UNKNOWN, OWN_SIZE (no S); " +
            "ANCHORED_ELSEWHERE (other column's %TYPE, typeSource): its size vs S (none: FITS), FOLLOWS in growing (together: " +
            "find_written_columns' set, this column, places too: alsoReads, sharedPlaces, together); NO_SIZE (NUMBER, CLOB, " +
            "DATE): FITS; ANCHORED_TO_COLUMN (%TYPE, %ROWTYPE, cursor record): FOLLOWS; CALLER_DECIDES (OUT, IN OUT, no size: " +
            "callers' arguments: rows; callersNotFollowed FORMS_CODE: a call binds none; find_usages on its container): same; " +
            "UNKNOWN (reason): UNKNOWN. verdict: SMALLER (< S; number to text, Forms number: < chars S needs (+ point, scale; " +
            "a minus sign not counted)), MASKED (fits; maskDigits < S), FITS (>= S, or what lands), UNKNOWN, verdictReason " +
            "UNIT_MISMATCH (< 4 bytes/CHAR), OTHER_COLUMN_UNKNOWN, NO_LENGTH, OTHER_KIND (text to number), " +
            "LENGTH_NOT_LITERAL. source: SELECT_INTO, FETCH, RETURNING, ASSIGNMENT, OUT_ARGUMENT, IN_ARGUMENT (argumentOf, " +
            "routine; callCount, one: callPath:callLine), RETURNED (callCount), BLOCK_QUERY (Forms item, no line). line " +
            "(target), shownLine (argument, column, target), code, shownCode (Forms unit, line). declaredType, length, unit " +
            "(BYTE, CHAR, DIGITS), unitSource (WRITTEN; COMPILED: unitCompiledIn; OPTION: unwritten, optionUnit), " +
            "comparedSize, comparedUnit, functions (outer first; SUBSTR: kept, keptUnit; pad: exactLength), concatenated (||; " +
            "room left). optionUnit (bare length's unit), optionSized (places it sizes)."

    const val KEY_LOOKUPS =
        "What breaks if a table's key stops being unique: needs the key of a TABLE or VIEW; columns, K, default to " +
            "its primary key (with none in the index, pass columns). One row per table reference whose WHERE, ON or " +
            "HAVING compares columns of K by equality (= or an IN list, not with its own row's column): coverage FULL " +
            "(all of K, the default) or PARTIAL. Each row: path, line, endLine, statementKind, routine, code (in Forms " +
            "code: its unit's key and line there); role and rows of its query block; verdict, what a second row with the " +
            "same K does; decidedBy, the role of the block above that decided it; caughtBy for RAISES (the routine's " +
            "TOO_MANY_ROWS or OTHERS handler; none: it propagates); columns: each column of K with comparedWith " +
            "(VARIABLE, CURSOR_PARAMETER, COLUMN, LITERAL, CONSTANT, SUBQUERY, FUNCTION, EXPRESSION, UNKNOWN), operator " +
            "(IN_LIST; none: =), entity (no kind for COLUMN), and marks underOr, optional (col = NVL(:p, col)) and " +
            "functions on the column; a column with its name alone is not compared by equality. verdict: RAISES (SELECT " +
            "INTO, RETURNING INTO, scalar subquery: TOO_MANY_ROWS, ORA-01427), AGGREGATE_CHANGES (COUNT, SUM without " +
            "GROUP BY), DOUBLES_ROWS (several rows, K joined to another table's columns: each row twice), MORE_ROWS " +
            "(cursor or FOR loop, view, OPEN FOR, BULK COLLECT, INSERT ... SELECT), CHANGES_ALL (UPDATE, DELETE, MERGE of " +
            "the table: every duplicate), TAKES_ONE (ROWNUM = 1, FETCH FIRST 1, cursor fetched once: one, silently), " +
            "PARTIAL_KEY (part of K: several rows by design), UNKNOWN (a cursor read elsewhere), NO_EFFECT (IN or EXISTS " +
            "subquery). byVerdict counts the coverage asked; verdicts filters the rows. Rows by verdict, file, line, a " +
            "page at a time (nextOffset); group_by (VERDICT, ROUTINE, FILE, CAUGHT_BY: caughtBy, NONE when none) counts " +
            "instead, each group naming its routine by key. Not seen: dynamic SQL, joins by USING, a Forms block's own " +
            "query and its master-detail relations, the rows a view's query reads (only a view's own columns). Read the " +
            "lines with get_source, on the server."

    const val REFERENCING = "The foreign keys to the keys of a table or view, or to those a column is in: needs the key of the TABLE, " +
        "VIEW or COLUMN. Whole (get_entity cuts referencedBy): by level, table, name, paged (nextOffset); total: " +
        "every level. Each row: level, owner, name, relation (its entity; not indexed: table, OWNER.NAME), enabled, " +
        "deleteRule, references (OWNER.NAME; past level 1, a childKeys key a level up), columns in key order: name, " +
        "column (its entity; left out when relation's key.name; notIndexed if none), references (the column at its " +
        "position there; left out if same name), type (as find_column_places gives); childKeys: the row's table's " +
        "primary or unique keys holding its columns, by name (kind, columns: its tables entry's keys; whole if not " +
        "indexed), holds ALL, or PART with inside, those in it: it changes with the referenced one. tables: each " +
        "row's table once: relation, keys, triggerEvents, byRole as get_entity gives them. depth (at most " +
        "${AtlasIndex.REFERENCING_DEPTH_MAX}) goes from a table whose childKeys key holds the columns carrying the " +
        "asked key (all; for a column, its referencing one) to that key's foreign keys, each table once. For a " +
        "column, each row's referencing column follows its type and size. incomplete (TABLES_NOT_VISIBLE): the loader " +
        "did not see every table's constraints. Only declared keys (not a unique index alone); for an undeclared key, " +
        "search_entities with the column's name, exact true, kind COLUMN. $KEYS"

    const val FIND = "Occurrences across the code (definitions, calls, reads, writes) matching filters " +
        "ANDed: needs at least one filter; for the whole index, use group_occurrences. Rows in id order, " +
        "a page at a time (nextAfter, absent on the last page); total and facets count every match, facets.byStatus their statuses. Rows carry status and reason. A call's arguments name their parameter (P_A): its key " +
        "is the row's entity key plus .P_A. $IMPLICIT_USES $FORMS_NAMES $PATHS $STATUSES $ROLES $NOT_ANSWERED"

    const val USAGES = "Who calls, reads or writes one entity, for impact analysis: needs its key. It follows the entity's spec " +
        "or body, its contents and the views built on it (include; by kind by default), so use it rather than " +
        "find_occurrences for one entity. One hop only: for the callers of the callers, up to the entry points, use " +
        "find_impact. Rows as in find_occurrences, in source order, a page at a time (nextAfter); definitions and " +
        "declarations left out unless roles asks for them. viaView is true on a row reached through a view (a view " +
        "column computed from the entity, or a view reading it), viaCandidate on an AMBIGUOUS row where the entity is " +
        "one of the candidates. For a table, CHILDREN with VIEWS also follows the view columns computed from its " +
        "columns. A package body's own variable or constant is used only inside its body. usesIncomplete: entities in " +
        "scope with uses beyond the rows (key, reasons); included: what was followed. $IMPLICIT_USES $FORMS_NAMES " +
        "$PATHS $STATUSES $NOT_ANSWERED"

    const val IMPACT = "Impact analysis: who calls the callers of an entity, transitively, up to the entry points (code " +
        "nothing in the index calls, run from Forms, jobs or other systems): needs its key. The first hop is who uses " +
        "the entity, as find_usages; then the walk follows the uses that run each node: calls of a routine or type, SQL " +
        "on a view, reading a cursor, and for a DML trigger the INSERT, UPDATE, DELETE or MERGE that fire it (its " +
        "table, through a synonym or a one-base view; UPDATE OF by the SET columns; via.fires names the events; for a " +
        "trigger asked for, they are the first hop). A node is a routine (spec and body as one), view, trigger, type, " +
        "package, Forms block or item (via.origin FORMS_IMPLICIT, no line) or, for script code, the file. A view " +
        "reached from a column is followed as a whole. Each node has n (its number in the whole graph, the same on " +
        "every page), name (the display without the parameter list, @BODY kept for a private routine; key too, only " +
        "when another node has the same name), its depth (the shortest path), via (one use on that " +
        "path: uses, the n of the node it uses, or 0 on the first hop, with usesName when that hop matched another " +
        "entity than the one asked for; file and line), certain (some path of RESOLVED uses only) and stop: FOLLOWED " +
        "(code outside its own cycle uses it), ENTRY_POINT (nothing in the index calls it but itself or the routines " +
        "it calls back, so only outside code can; for a trigger, nothing writes its table), TRIGGER (a system trigger, " +
        "or follow_triggers=false; trigger gives table and events), PACKAGE_LEVEL (package initialization or " +
        "declarations, not followed), DEPTH_LIMIT, NO_CONTAINER (a script file). levels counts nodes per depth and " +
        "stops per reason. Paged (nextOffset); refused past 50,000 nodes. $PATHS $PATH_FILTER A use in a file left out is no hop."

    private const val GROUP_VALUES =
        "Each group's values, one per dimension: entity (ENTITY, CONTAINER), unit and path (UNIT), path (FILE), " +
            "valueKind and text (VALUE), text otherwise. A STATEMENT_KIND without text: in no SQL statement; with a " +
            "SQL_ role, a Forms block's own query or DML (origin FORMS_IMPLICIT)."

    const val DEPENDENCIES =
        "What one entity uses, the other way round from find_usages: needs its key (a package, routine, type, " +
            "trigger, view, cursor, Forms module or object). Only what is outside it: a use of itself, its spec " +
            "or body, its members, locals and parameters, and its own definitions are left out (find_occurrences " +
            "with container lists those too). undecided: uses UNRESOLVED, AMBIGUOUS or DYNAMIC (dynamic SQL not " +
            "read, or read with gaps), or with no entity, by status, with reasons {reason: count} and names " +
            "(written, count, an AMBIGUOUS one's candidates; nameCount counts all): what it uses may be more. A " +
            "dynamic statement whose text was read whole is not counted: what it uses is in the rows. Each row: " +
            "entity used, count (its uses and its members'), roles {role: count}, statuses and origins other than " +
            "RESOLVED and STATIC (DYNAMIC_LITERAL: read from the text of dynamic SQL), members: what it contains " +
            "that is used, each with count and roles (a table's columns, a package's routines; a package holding " +
            "this entity lists none: its members are rows). Rows by count, a page at a time (nextOffset); total " +
            "counts rows, uses every use counted, byStatus and byOrigin those uses, byKind the entities listed " +
            "(rows and members). builtIns: uses of Oracle built-ins, supplied packages and types the sources do not " +
            "declare (reason ORACLE_BUILT_IN), count and names. usesIncomplete: its entities whose uses may be " +
            "incomplete (key, reasons): names their code hides are not counted either. container: where its code " +
            "is (a routine's body); the lines behind a row: find_occurrences with that container, entity the " +
            "row's key, inside true, statuses RESOLVED, UNVERIFIED, EXTERNAL and PARTIAL_SOURCE, roles as wanted " +
            "(a member: its key, inside false). A table, column, variable or other kind without code is refused. " +
            "$PATHS"

    const val GROUP_USAGES = "Counts who uses one entity, by routine, file or view: needs key and group_by (one to three " +
        "dimensions, as in group_occurrences). The rows find_usages lists for the same arguments, grouped; ENTITY is " +
        "the entity a row matched, so on a row through a view it names the view or view column. Example, who uses a " +
        "table through views, by view and routine, in one call: key the table, include [VIEWS], via THROUGH_VIEWS, " +
        "group_by ENTITY, CONTAINER. For a table, CHILDREN with VIEWS also follows the view columns computed from its " +
        "columns. include defaults by kind as in find_usages; the answer's included lists what was followed. A page at a " +
        "time (nextOffset). $GROUP_VALUES $PATH_FILTER"

    private const val VALUE_WHY =
        "Use it, not find_occurrences' value_kind and value filters, which match any argument or written value of an " +
            "occurrence, not this parameter's or column's; a body subprogram's parameter counts its spec's arguments " +
            "too (calls bind the spec), a column the writes through the views that reach it."

    private const val VALUE_KIND_NOTES =
        "STRING, NUMBER, BOOLEAN, NAME and FIELD carry a value: a string without its quotes (S, not 'S'), a number " +
            "as a canonical number (1.5 for 1.50), TRUE or FALSE, a name as an identifier, upper case unless quoted " +
            "(R.CODE, L(I).CODE). FIELD is a column written by a record whole (insert ... values r, update ... set row " +
            "= r, values l(i)), with no text of its own: value is the record (R), field its field at the column's " +
            "position (by position, not by name). BIND, EXPRESSION, NULL and DEFAULT carry none, and each is one group: " +
            "BIND a bind variable, EXPRESSION anything computed, NULL null or '', DEFAULT the keyword DEFAULT (the " +
            "column's default)."

    private const val VALUE_NAMES =
        "A NAME or FIELD is grouped by what it names too, when known: entity (a variable, constant, parameter, " +
            "column, Forms item or global; for R.CODE, L(I).CODE or a FIELD, the record), field; for a row record's " +
            "field (cursor FOR loop record, %ROWTYPE variable, cursor's row), column, the column it stands for, or " +
            "columnReason, why not (ROWTYPE, CURSOR, STAR, NO_COLUMN, EXPRESSION_*, SEVERAL_COLUMNS, FUNCTION_RESULT, " +
            "RECORD_NOT_KNOWN, OTHER, ...). A local V of two routines is two groups; an unresolved name has only its value."

    private const val NOT_COMPARED =
        "notCompared counts what may carry other values, each left out at 0: names, the NAME and FIELD values by what " +
            "they name (PARAMETER, COLUMN: get_values on it; CONSTANT: get_entity; VARIABLE, RECORD, FORMS: find_usages " +
            "with write roles; UNRESOLVED, OTHER), expressions, binds, defaults (DEFAULT); for a column withoutValue, " +
            "writes giving no value, by reason, and formsItems, Forms items saving it (find_usages on each, write " +
            "roles); for a parameter parameterDefault: calls leaving it out pass its default. Dynamic SQL not read " +
            "is tied to no column."

    const val VALUES = "The values passed to a PARAMETER or written to a COLUMN: needs its key. Groups by valueKind and value, " +
        "most frequent first, each with its count; totalGroups counts every group. Without notCompared the groups are " +
        "every value passed or written; with it, follow its counts (as find_value_sites tells). $VALUE_NAMES $VALUE_WHY " +
        "$VALUE_KIND_NOTES Then find_value_sites, with a group's valueKind and value (and its entity and column keys), " +
        "lists where it comes from. Any other kind of entity is refused."

    const val VALUE_SITES = "Where a PARAMETER is passed or a COLUMN is written with one value: needs key and value_kind (and " +
        "value for STRING, NUMBER, BOOLEAN, NAME and FIELD), from one get_values group; for BIND, EXPRESSION, NULL " +
        "and DEFAULT every row of the kind matches. total 0 without notCompared: nothing passes or writes that value; " +
        "with notCompared, follow its counts. For a NAME or FIELD, also the group's entity and column keys, field and " +
        "column_reason, each left out when the group has none: a group without entity lists only its own rows. " +
        "$VALUE_WHY $NOT_COMPARED Rows as in find_usages, in source order, a page at a time (nextAfter). On a " +
        "parameter's row, arguments keeps only the argument bound to that parameter (or to its spec or body twin): " +
        "the call's other arguments are left out. A column's row is whole, with the values written. An argument or " +
        "value that is a NAME or FIELD carries entity, field, column and columnReason as get_values groups do. " +
        "Any other kind of entity is refused. $PATHS $PATH_FILTER"

    const val GROUP = "Counts occurrences across the code, by routine, entity, role, file, status or value: needs group_by " +
        "(one to three dimensions); takes the filters of find_occurrences, and without any it counts the whole index " +
        "(the answer has wholeIndex). A CRUD matrix of a package: container_name or container the package, roles " +
        "SQL_SELECT, SQL_INSERT, SQL_UPDATE, SQL_DELETE, group_by CONTAINER, ENTITY, ROLE. ROLE counts an occurrence " +
        "once per role. A group value without entity is an occurrence tied to no entity; add STATUS to group_by to " +
        "tell proven occurrences from the others. To follow an entity's spec or body, contents or views, use " +
        "group_usages. $GROUP_VALUES $PATH_FILTER $STATUSES $NOT_ANSWERED"

    const val TEXT = "Lines of the indexed sources that contain a piece of text, without case: needs text. For text that is " +
        "not an entity or a value: an XML tag ('<vFixTag>' or XMLElement(\"vFixTag\")), a message, a comment, SQL inside " +
        "a string. Scope it in the same call: the package or routine the question names as container_name (pack or " +
        "pack.proc, as written), a file or folder as path; search the whole index only when the question names no " +
        "unit (the answer then has wholeIndex and narrow). Then call get_source on a row's path and line to read " +
        "around it. Each line is searched alone, so a text across a line break is never found; whole files are " +
        "searched as indexed, comments, strings and inactive conditional compilation branches included. The filters " +
        "combine with AND, a container with its contents. Each row: path, line, text, and entity, the innermost " +
        "package, routine, trigger, view, type or cursor the line is in, when known; stale is true when the file " +
        "changed since indexing. Rows in file and line order, a page at a time (nextAfter); total counts every line " +
        "found. $PATHS $PATH_FILTER"

    const val SOURCE = "The text of an indexed file: needs path and line, or key, or name, as another answer gives them. With name (pack.proc, " +
        "proc, as search_entities reads it), the routine, package, trigger or type it names, as with its key; several " +
        "(overloads, two schemas) are refused, with their keys. With key, an " +
        "entity's definition: its body's when it has one (a routine's, a package's), else its only one (a table the sources " +
        "create: its CREATE); definitions lists each (path, line, endLine, unitKind; shown: the one read), the spec one " +
        "call away with path; an entity with nothing in the sources is refused. With path and end_line, the " +
        "lines from line to end_line (a span's startLine and endLine), ${McpLimits.SOURCE_LINES_MAX} at most at once, " +
        "with no lines around them unless context is given: nextLine, when present, is the line to go on from, with the " +
        "same end_line (with key: key and line). The files are on the server, not on the local disk: path " +
        "is relative to the server's sources folder. Each line: line, text as the index read it and, in Forms code, " +
        "code (its unit's key and its line there); stale is true when the file changed since it was indexed. units: the " +
        "innermost package, routine, trigger, view, type or cursor of each run of lines (line, endLine, entity), as " +
        "search_text gives a line's; a line in none has none."
}
