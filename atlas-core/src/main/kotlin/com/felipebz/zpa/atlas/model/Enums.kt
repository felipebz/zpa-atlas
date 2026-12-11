//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.model

/**
 * Every enumeration stored in the index. Each value is listed in the `CHECK` constraint of its column, including the
 * values that only later phases produce ([reserved]), so that adding a producer never needs a schema migration.
 */
interface StoredEnum {
    val name: String
}

enum class FileKind(val reserved: Boolean = false) : StoredEnum {
    DB_SOURCE,
    FORMS_MODULE
}

enum class ParseStatus : StoredEnum {
    OK,
    RECOVERED,
    FAILED
}

enum class UnitKind(val reserved: Boolean = false) : StoredEnum {
    PACKAGE,
    PACKAGE_BODY,
    PROCEDURE,
    FUNCTION,
    TRIGGER,
    TYPE,
    TYPE_BODY,
    VIEW,
    MATERIALIZED_VIEW,
    ANONYMOUS_BLOCK,
    SQL_STATEMENT,

    /** Tokens the parser could not recognize (a `RECOVERY` region); kept so that declarations found there have a unit. */
    UNPARSED,
    FORMS_TRIGGER,
    FORMS_PROGRAM_UNIT
}

enum class EntityKind(val reserved: Boolean = false) : StoredEnum {
    SCHEMA(reserved = true),
    TABLE,
    VIEW,
    MATERIALIZED_VIEW,
    OBJECT_TABLE,
    COLUMN,
    SYNONYM,
    SEQUENCE,
    TRIGGER,
    PACKAGE,
    PROCEDURE,
    FUNCTION,
    PARAMETER,
    TYPE,
    RECORD_FIELD,
    /** An attribute of a standalone object type, written in its `CREATE TYPE`. */
    ATTRIBUTE,
    PACKAGE_VARIABLE,
    PACKAGE_CONSTANT,
    EXCEPTION,
    CURSOR,
    LOCAL_VARIABLE,
    LOCAL_CONSTANT,
    LABEL(reserved = true),
    FORMS_MODULE,
    FORMS_BLOCK,
    FORMS_ITEM,
    FORMS_TRIGGER,
    FORMS_PROGRAM_UNIT,
    FORMS_LIBRARY,
    FORMS_RECORD_GROUP,
    FORMS_PARAMETER,
    FORMS_GLOBAL,
    UNKNOWN_RELATION
}

enum class RelationKind(val reserved: Boolean = false) : StoredEnum {
    CONTAINS,
    IMPLEMENTS,
    OVERLOAD_OF(reserved = true),
    SYNONYM_FOR,

    /** A view column to a column its value is computed from (another view's column included: one hop per view). */
    VIEW_BASE,
    TRIGGER_ON,
    FORMS_BLOCK_TABLE,
    FORMS_ITEM_COLUMN,
    FORMS_ATTACHED_LIBRARY
}

enum class Role(val reserved: Boolean = false) : StoredEnum {
    DEFINITION,
    DECLARATION,
    READ,
    WRITE,
    CALL,
    SQL_SELECT,
    SQL_INSERT,
    SQL_UPDATE,
    SQL_DELETE,
    SQL_MERGE,
    SQL_LOCK,
    TYPE_USE,
    RAISE,
    HANDLE,
    IMPLICIT,
    DDL_CREATE,
    DDL_ALTER,
    DDL_DROP,
    DDL_TRUNCATE,
    DDL_ANALYZE
}

enum class Status(val reserved: Boolean = false) : StoredEnum {
    RESOLVED,
    UNVERIFIED,
    AMBIGUOUS,
    UNRESOLVED,
    EXTERNAL,
    DYNAMIC,
    PARTIAL_SOURCE
}

enum class Origin(val reserved: Boolean = false) : StoredEnum {
    STATIC,
    DYNAMIC_LITERAL,
    FORMS_IMPLICIT,
    HEURISTIC(reserved = true)
}

/**
 * Why an occurrence has its status (`occurrence.reason`): every reason the indexer writes. The extractors write them
 * as text; a test indexes the fixture and fails on a reason missing here.
 */
enum class Reason : StoredEnum {
    // The name is not found, or not what it is used as.
    NOT_IN_PROJECT,
    // A name Oracle provides (a built-in function, a STANDARD or DBMS_STANDARD routine, a supplied package's member or type, a SYS name) that the sources do not declare.
    ORACLE_BUILT_IN,
    NOT_IN_DICTIONARY,
    UNKNOWN_MEMBER,
    WRONG_KIND,
    QUALIFIER_MISMATCH,
    RELATION_UNRESOLVED,
    NO_APPLICABLE_CANDIDATE,
    INVALID_NOTATION,
    LOCAL_SUBPROGRAM,
    // A name of a Forms module's own objects that the module does not have, or a module the index does not have.
    NO_SUCH_BLOCK,
    NO_SUCH_ITEM,
    NO_SUCH_PARAMETER,
    NO_SUCH_TRIGGER,
    MODULE_NOT_INDEXED,
    // Several candidates.
    AMBIGUOUS,
    AMBIGUOUS_TARGET,
    AMBIGUOUS_COLUMN,
    PRIVATE_OVERLOADS,
    // Several triggers of the name EXECUTE_TRIGGER gives: which one runs depends on the focus, which the index does not follow.
    TRIGGER_DEPENDS_ON_FOCUS,
    // Found, or not checkable, with something the index could not see.
    PRIVATE_SINGLE,
    SCHEMA_UNKNOWN,
    COLUMNS_UNKNOWN,
    COLUMN_NOT_EXCLUDED,
    // A name of static SQL zpa leaves undecided, read as the one column (or one of the columns) a source whose columns are not known may give.
    COLUMN_CANDIDATE,
    COLUMN_CANDIDATES,
    PARTIAL_DECLARATIONS,
    // The one trigger of the name EXECUTE_TRIGGER gives, on a block or an item: it runs only when the focus is there.
    TRIGGER_NEEDS_FOCUS,
    INCOMPLETE_INDEX,
    DB_LINK,
    // What became of a dynamic statement's text.
    PARSED,
    PARSED_WITH_HOLES,
    PARSED_HOLES_DROPPED,
    NOT_PARSED,
    EXPRESSION,
    VARIABLE_PARSED,
    VARIABLE_PARSED_WITH_HOLES,
    VARIABLE_PARSED_HOLES_DROPPED,
    VARIABLE_NOT_PARSED,
    VARIABLE_NO_LITERAL,
    VARIABLE_SEVERAL_WRITES,
    VARIABLE_VALUE_NOT_IN_CODE,
    VARIABLE_NEVER_WRITTEN,
    VARIABLE_UNSEEN_WRITE,
    VARIABLE_NOT_CHARACTER,
    VARIABLE_NOT_LOCAL,
    VARIABLE_UNRESOLVED
}

enum class TriggerTiming : StoredEnum {
    BEFORE,
    AFTER,
    INSTEAD_OF,
    COMPOUND
}

/** `FOR EACH ROW` or not; none for compound and system triggers. */
enum class TriggerLevel : StoredEnum {
    ROW,
    STATEMENT
}

/**
 * Where a declaration's documentation comment is: the block right [ABOVE] it, the first block after the `IS`/`AS` of
 * a package or a routine ([AFTER_IS]) or after a routine's `BEGIN` ([AFTER_BEGIN]), or the comment ending its own line
 * ([END_OF_LINE]).
 */
enum class DocShape : StoredEnum {
    ABOVE,
    AFTER_IS,
    AFTER_BEGIN,
    END_OF_LINE
}

/**
 * What a call argument passes or a column write writes; see `ExpressionValues`. `DEFAULT` is only written, and so is
 * `FIELD`: the field of a record written whole (`insert into t values r`, `update t set row = r`) at the column's
 * position, which has no text of its own in the code.
 */
enum class ValueKind : StoredEnum {
    STRING,
    NUMBER,
    NULL,
    BOOLEAN,
    NAME,
    BIND,
    EXPRESSION,
    DEFAULT,
    FIELD
}

enum class StatementKind : StoredEnum {
    SELECT,
    INSERT,
    UPDATE,
    DELETE,
    MERGE,
    LOCK,
    DYNAMIC,
    DDL
}

/** The kind of a key the dictionary gives (`ALL_CONSTRAINTS.CONSTRAINT_TYPE` `P`, `U`, `R`). */
enum class KeyKind(val constraintType: String) : StoredEnum {
    PRIMARY_KEY("P"),
    UNIQUE("U"),
    FOREIGN_KEY("R");

    companion object {
        fun of(constraintType: String): KeyKind = entries.first { it.constraintType == constraintType }
    }
}

/**
 * How the PL/SQL target a column's value is read into is declared ([com.felipebz.zpa.atlas.index.ColumnPlaces]), in
 * the order a page lists them: [FIXED_SIZE] a length or precision of its own (or a
 * predefined bounded type, `PLS_INTEGER`), [UNKNOWN] not decided, [CALLER_DECIDES] an `OUT` or `IN OUT` parameter whose
 * type keeps no size (a character or raw type, `NUMBER` without precision), whose callers' arguments hold the value (a
 * parameter whose type keeps a numeric precision is classed by its type, as a variable is), [ANCHORED_ELSEWHERE] anchored to another column, [NO_SIZE] a type without a size
 * (`NUMBER`, `CLOB`, `DATE`), [ANCHORED_TO_COLUMN] anchored to the column itself (`%TYPE`, a `%ROWTYPE` of its table, a
 * cursor record over it, or an anchor to something so anchored).
 */
enum class PlaceClass : StoredEnum {
    FIXED_SIZE,
    UNKNOWN,
    CALLER_DECIDES,
    ANCHORED_ELSEWHERE,
    NO_SIZE,
    ANCHORED_TO_COLUMN
}

/**
 * Where the unit of a character length comes from: [WRITTEN] in the declaration (`10 CHAR`, or a type that has one,
 * `NVARCHAR2`, `RAW`), [COMPILED] the `NLS_LENGTH_SEMANTICS` the dictionary says the unit declaring it was compiled with
 * (`ALL_PLSQL_OBJECT_SETTINGS`), [OPTION] the index's `--nls-length-semantics`.
 */
enum class UnitSource : StoredEnum {
    WRITTEN,
    COMPILED,
    OPTION
}

/**
 * What reads a column's value into a PL/SQL target: `SELECT … INTO`, `FETCH … INTO`, `RETURNING … INTO`, or an
 * assignment `target := r.f` of a field of a row record (a cursor `FOR` loop record or a `%ROWTYPE` variable), or the
 * `RETURN` of a function, whose return type keeps a numeric precision, giving back a value a column holds (an assignment
 * to the function's result: the target is the function, written `RETURN`).
 */
enum class PlaceSource : StoredEnum {
    SELECT_INTO,
    FETCH,
    RETURNING,
    ASSIGNMENT,
    /** The argument a call passes for an `OUT` or `IN OUT` parameter whose place leaves its size to the callers. */
    OUT_ARGUMENT,
    /** A target inside a routine that a column's value, passed to the routine's `IN` parameter, is written into. */
    IN_ARGUMENT,
    /** A target a function's result is written into, the function returning a column's value. */
    RETURNED,
    /** A Forms item its data block's query reads the column into, without code. */
    BLOCK_QUERY
}

/**
 * Where a query block of a statement stands: [TOP] the statement's own (each branch of a set operation, or the statement
 * itself for DML), [SCALAR] a subquery whose value is one value (in an expression, a select list, the right of a `SET`
 * or of a comparison), [PREDICATE] the subquery of `IN`, `EXISTS`, `ANY`, `SOME` or `ALL`, [INLINE_VIEW] a subquery in
 * `FROM` or `USING`, [WITH] a query the `WITH` clause names, [OTHER] anything else (the query of an `INSERT`).
 */
enum class BlockRole : StoredEnum {
    TOP,
    SCALAR,
    PREDICATE,
    INLINE_VIEW,
    WITH,
    OTHER
}

/**
 * How the rows of a query block come back to the code: [INTO] into variables, one row expected (`SELECT INTO`, or
 * `RETURNING INTO` of an `UPDATE` or `DELETE`); [ONE_ROW] always one row (an aggregate without `GROUP BY`); [LIMITED]
 * cut to its first row (`ROWNUM = 1`, `FETCH FIRST 1 ROW`); [CURSOR_ONCE] the query of a cursor its file fetches once
 * per `OPEN`; [CURSOR_LOOP] the query of a cursor fetched in a loop that does not open it again, or of a `FOR` loop;
 * [CURSOR_ELSEWHERE] the query of a cursor its file never fetches nor loops over (a package's cursor that other files
 * use), or of a package's cursor a routine fetches without opening it; [MANY] every row (a view,
 * `OPEN FOR`, `BULK COLLECT`, a cursor fetched several times); [DML] the rows a DML statement changes.
 */
enum class BlockRows : StoredEnum {
    INTO,
    ONE_ROW,
    LIMITED,
    CURSOR_ONCE,
    CURSOR_LOOP,
    CURSOR_ELSEWHERE,
    MANY,
    DML
}

/**
 * The handler of an enclosing block of the routine that catches a query's error about its rows, without raising it
 * again: one naming `TOO_MANY_ROWS`, or `OTHERS`.
 */
enum class CaughtBy : StoredEnum {
    TOO_MANY_ROWS,
    OTHERS
}

/** The clause a comparison is in: `WHERE`, a join's `ON`, or `HAVING`. */
enum class PredicateClause : StoredEnum {
    WHERE,
    ON,
    HAVING
}

/**
 * The operator of a comparison: [EQUAL] `=`, [COMPARISON] the other relational operators, [IN_LIST] `IN` a list (or
 * `= ANY` a list), [IN_SUBQUERY] `IN` a subquery (or a relational operator with `ANY`, `SOME`, `ALL` and a subquery),
 * [BETWEEN], [LIKE], [IS_NULL] `IS NULL` (and `IS TRUE`, `IS FALSE`), [OTHER] the rest (`MEMBER OF`, `IS OF`, …).
 */
enum class PredicateOperator : StoredEnum {
    EQUAL,
    COMPARISON,
    IN_LIST,
    IN_SUBQUERY,
    BETWEEN,
    LIKE,
    IS_NULL,
    OTHER
}

/**
 * What a column is compared with, the strongest part of the other side deciding: [SUBQUERY], [COLUMN] a column of
 * another table reference, [VARIABLE] a variable, parameter, field, Forms item or bind, [CURSOR_PARAMETER] a parameter
 * of the cursor whose query it is, [FUNCTION] the result of a project function, [UNKNOWN] a name the index does not
 * decide, [CONSTANT] a named constant, [SAME_ROW] a column of the same table reference, [EXPRESSION] an expression
 * with no names (`SYSDATE`, a built-in function of literals), [LITERAL], [NONE] no other side (`IS NULL`).
 */
enum class ComparedWith : StoredEnum {
    SUBQUERY,
    COLUMN,
    VARIABLE,
    CURSOR_PARAMETER,
    FUNCTION,
    UNKNOWN,
    CONSTANT,
    SAME_ROW,
    EXPRESSION,
    LITERAL,
    NONE
}

/** The `occurrence.roles` text: the sorted, comma-separated role names. */
fun Collection<Role>.encode(): String = map { it.name }.toSortedSet().joinToString(",")
