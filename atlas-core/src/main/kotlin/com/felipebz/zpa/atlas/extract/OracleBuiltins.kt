//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.extract

import com.felipebz.zpa.atlas.extract.OracleBuiltins.NAMES
import com.felipebz.zpa.atlas.extract.OracleBuiltins.PARAMETERLESS
import com.felipebz.zpa.atlas.extract.OracleBuiltins.STANDARD_ROUTINES
import com.felipebz.zpa.atlas.extract.OracleBuiltins.isOracleName
import com.felipebz.zpa.atlas.model.OccurrenceFact
import com.felipebz.zpa.atlas.model.Reason
import com.felipebz.zpa.atlas.model.Role
import com.felipebz.zpa.atlas.model.Status

/**
 * The functions Oracle provides under their own name: the SQL functions (and the conditions written like calls) the
 * Oracle SQL Language Reference documents from 11g Release 2 on, every `SYS_` name, and the functions of PL/SQL's
 * `STANDARD` package that SQL does not have (`SQLCODE`, `SQLERRM`, `XOR`). A called name outside this list is a
 * routine of the code or of another schema, never told by its name.
 */
internal object OracleBuiltins {
    private val NAMES = hashSetOf(
        "ABS", "ACOS", "ADD_MONTHS", "ANY_VALUE", "APPENDCHILDXML", "APPROX_COUNT", "APPROX_COUNT_DISTINCT",
        "APPROX_COUNT_DISTINCT_AGG", "APPROX_COUNT_DISTINCT_DETAIL", "APPROX_MEDIAN", "APPROX_PERCENTILE",
        "APPROX_PERCENTILE_AGG", "APPROX_PERCENTILE_DETAIL", "APPROX_RANK", "APPROX_SUM", "ASCII", "ASCIISTR", "ASIN",
        "ATAN", "ATAN2", "AVG", "BFILENAME", "BIN_TO_NUM", "BITAND", "BITMAP_BIT_POSITION", "BITMAP_BUCKET_NUMBER",
        "BITMAP_CONSTRUCT_AGG", "BITMAP_COUNT", "BITMAP_OR_AGG", "BIT_AND_AGG", "BIT_OR_AGG", "BIT_XOR_AGG",
        "BOOLEAN_AND_AGG", "BOOLEAN_OR_AGG", "CALENDAR", "CALENDAR_ADD_X_PERIODS", "CALENDAR_SINCE",
        "CALENDAR_START_END", "CALENDAR_X_OF_Y", "CARDINALITY", "CAST", "CEIL", "CHARTOROWID", "CHECKSUM", "CHR",
        "CLUSTER_DETAILS", "CLUSTER_DISTANCE", "CLUSTER_ID", "CLUSTER_PROBABILITY", "CLUSTER_SET", "COALESCE",
        "COLLATION", "COLLECT", "COMPOSE", "CONCAT", "CONVERT", "CON_DBID_TO_ID", "CON_GUID_TO_ID",
        "CON_ID_TO_CON_NAME", "CON_ID_TO_DBID", "CON_ID_TO_GUID", "CON_ID_TO_UID", "CON_NAME_TO_ID", "CON_UID_TO_ID",
        "CORR", "CORR_K", "CORR_S", "COS", "COSH", "COSINE_DISTANCE", "COUNT", "COVAR_POP", "COVAR_SAMP", "CUBE_TABLE",
        "CUME_DIST", "CUMULATE", "CURRENT_DATE", "CURRENT_TIMESTAMP", "CV", "DATAOBJ_TO_MAT_PARTITION",
        "DATAOBJ_TO_PARTITION", "DATEADD", "DATEDIFF", "DBTIMEZONE", "DECODE", "DECOMPOSE", "DELETEXML", "DENSE_RANK",
        "DEPTH", "DEREF", "DOMAIN_CHECK", "DOMAIN_CHECK_TYPE", "DOMAIN_DISPLAY", "DOMAIN_NAME", "DOMAIN_ORDER", "DUMP",
        "EMPTY_BLOB", "EMPTY_CLOB", "EVERY", "EXISTS", "EXISTSNODE", "EXP", "EXTRACT", "EXTRACTVALUE",
        "FEATURE_COMPARE", "FEATURE_DETAILS", "FEATURE_ID", "FEATURE_SET", "FEATURE_VALUE", "FIRST", "FIRST_VALUE",
        "FISCAL", "FISCAL_ADD_X_PERIODS", "FISCAL_START_END", "FISCAL_X_OF_Y", "FLOOR", "FROM_TZ", "FROM_VECTOR",
        "GRAPHQL", "GREATEST", "GROUPING", "GROUPING_ID", "GROUP_ID", "HEXTORAW", "HOP", "INITCAP", "INNER_PRODUCT",
        "INSERTCHILDXML", "INSERTCHILDXMLAFTER", "INSERTCHILDXMLBEFORE", "INSERTXMLAFTER", "INSERTXMLBEFORE", "INSTR",
        "INSTR2", "INSTR4", "INSTRB", "INSTRC", "IS_UUID", "ITERATION_NUMBER", "JSON", "JSON_ARRAY", "JSON_ARRAYAGG",
        "JSON_DATAGUIDE", "JSON_MERGEPATCH", "JSON_OBJECT", "JSON_OBJECTAGG", "JSON_QUERY", "JSON_SCALAR",
        "JSON_SERIALIZE", "JSON_TABLE", "JSON_TRANSFORM", "JSON_VALUE", "KURTOSIS_POP", "KURTOSIS_SAMP", "L1_DISTANCE",
        "L2_DISTANCE", "LAG", "LAST", "LAST_DAY", "LAST_VALUE", "LEAD", "LEAST", "LENGTH", "LENGTH2", "LENGTH4",
        "LENGTHB", "LENGTHC", "LISTAGG", "LN", "LNNVL", "LOCALTIMESTAMP", "LOG", "LOWER", "LPAD", "LTRIM", "MAKE_REF",
        "MAX", "MEDIAN", "MIN", "MOD", "MONTHS_BETWEEN", "MULTISET", "NANVL", "NCHR", "NEW_TIME", "NEXT_DAY", "NLSSORT",
        "NLS_CHARSET_DECL_LEN", "NLS_CHARSET_ID", "NLS_CHARSET_NAME", "NLS_COLLATION_ID", "NLS_COLLATION_NAME",
        "NLS_INITCAP", "NLS_LOWER", "NLS_UPPER", "NTH_VALUE", "NTILE", "NULLIF", "NUMTODSINTERVAL", "NUMTOYMINTERVAL",
        "NVL", "NVL2", "ORA_CHECK_DATA_PRIVILEGE", "ORA_DM_PARTITION_NAME", "ORA_DST_AFFECTED", "ORA_DST_CONVERT",
        "ORA_DST_ERROR", "ORA_END_USER_CONTEXT", "ORA_HASH", "ORA_INVOKING_USER", "ORA_INVOKING_USERID",
        "ORA_IS_COLUMN_AUTHORIZED", "PATH", "PERCENTILE_CONT", "PERCENTILE_DISC", "PERCENT_RANK", "POWER",
        "POWERMULTISET", "POWERMULTISET_BY_CARDINALITY", "PREDICTION", "PREDICTION_BOUNDS", "PREDICTION_COST",
        "PREDICTION_DETAILS", "PREDICTION_PROBABILITY", "PREDICTION_SET", "PRESENTNNV", "PRESENTV", "PREVIOUS", "RANK",
        "RATIO_TO_REPORT", "RAWTOHEX", "RAWTONHEX", "RAW_TO_UUID", "REF", "REFTOHEX", "REGEXP_COUNT", "REGEXP_INSTR",
        "REGEXP_LIKE", "REGEXP_REPLACE", "REGEXP_SUBSTR", "REGR_AVGX", "REGR_AVGY", "REGR_COUNT", "REGR_INTERCEPT",
        "REGR_R2", "REGR_SLOPE", "REGR_SXX", "REGR_SXY", "REGR_SYY", "REMAINDER", "REPLACE", "RETAIL",
        "RETAIL_ADD_X_PERIODS", "RETAIL_DAY_EXISTS", "RETAIL_START_END", "RETAIL_X_OF_Y", "ROUND", "ROUND_TIES_TO_EVEN",
        "ROWIDTOCHAR", "ROWIDTONCHAR", "ROW_NUMBER", "RPAD", "RTRIM", "SCN_TO_TIMESTAMP", "SESSIONS", "SESSIONTIMEZONE",
        "SET", "SIGN", "SIN", "SINH", "SKEWNESS_POP", "SKEWNESS_SAMP", "SOUNDEX", "SQLCODE", "SQLERRM", "SQRT",
        "STANDARD_HASH", "STATS_BINOMIAL_TEST", "STATS_CROSSTAB", "STATS_F_TEST", "STATS_KS_TEST", "STATS_MODE",
        "STATS_MW_TEST", "STATS_ONE_WAY_ANOVA", "STATS_T_TEST_INDEP", "STATS_T_TEST_INDEPU", "STATS_T_TEST_ONE",
        "STATS_T_TEST_PAIRED", "STATS_WSR_TEST", "STDDEV", "STDDEV_POP", "STDDEV_SAMP", "SUBSTR", "SUBSTR2", "SUBSTR4",
        "SUBSTRB", "SUBSTRC", "SUM", "SYSDATE", "SYSTIMESTAMP", "SYS_CONTEXT", "SYS_GUID", "TABLE", "TAN", "TANH",
        "THE", "TIMESTAMPDIFF", "TIMESTAMP_TO_SCN", "TIME_BUCKET", "TO_APPROX_COUNT_DISTINCT", "TO_APPROX_PERCENTILE",
        "TO_BINARY_DOUBLE", "TO_BINARY_FLOAT", "TO_BLOB", "TO_BOOLEAN", "TO_CHAR", "TO_CLOB", "TO_DATE",
        "TO_DSINTERVAL", "TO_LOB", "TO_MULTI_BYTE", "TO_NCHAR", "TO_NCLOB", "TO_NUMBER", "TO_SINGLE_BYTE",
        "TO_TIMESTAMP", "TO_TIMESTAMP_TZ", "TO_UTC_TIMESTAMP_TZ", "TO_VECTOR", "TO_YMINTERVAL", "TRANSLATE", "TREAT",
        "TRIM", "TRUNC", "TUMBLE", "TZ_OFFSET", "UID", "UNISTR", "UPDATEXML", "UPPER", "USER", "USERENV", "UUID",
        "UUID_TO_RAW", "VALIDATE_CONVERSION", "VALUE", "VARIANCE", "VAR_POP", "VAR_SAMP", "VECTOR", "VECTOR_CHUNKS",
        "VECTOR_DIMENSION_COUNT", "VECTOR_DIMENSION_FORMAT", "VECTOR_DIMS", "VECTOR_DISTANCE", "VECTOR_EMBEDDING",
        "VECTOR_NORM", "VECTOR_SERIALIZE", "VSIZE", "WIDTH_BUCKET", "XMLAGG", "XMLCAST", "XMLCDATA", "XMLCOLATTVAL",
        "XMLCOMMENT", "XMLCONCAT", "XMLDIFF", "XMLELEMENT", "XMLEXISTS", "XMLFOREST", "XMLISVALID", "XMLPARSE",
        "XMLPATCH", "XMLPI", "XMLQUERY", "XMLROOT", "XMLSEQUENCE", "XMLSERIALIZE", "XMLTABLE", "XMLTRANSFORM", "XOR"
    )

    /** Whether [name] (upper-cased) is an Oracle built-in function. */
    fun isBuiltin(name: String): Boolean = name in NAMES || name.startsWith("SYS_")

    /**
     * The packages and object types Oracle supplies, by the prefixes of their names (`DBMS_`, `UTL_`, `APEX_` …) and by
     * name (`HTP`, `XMLTYPE`, `JSON_OBJECT_T` …): a package of the code could take such a name, which Oracle's own
     * names keep for theirs.
     */
    private val SUPPLIED_PREFIXES = listOf("DBMS_", "UTL_", "OWA_", "APEX_", "CTX_", "SDO_", "ORD_", "WPG_")
    private val SUPPLIED_TYPES = hashSetOf(
        "XMLTYPE", "ANYDATA", "ANYTYPE", "URITYPE", "HTTPURITYPE", "DBURITYPE", "XDBURITYPE", "JSON_OBJECT_T", "JSON_ARRAY_T",
        "JSON_ELEMENT_T", "JSON_SCALAR_T", "JSON_KEY_LIST", "ANYDATASET", "DBMSOUTPUT_LINESARRAY", "ORA_NAME_LIST_T", "XMLSEQUENCETYPE"
    )
    private val SUPPLIED = hashSetOf("STANDARD", "OWA", "HTP", "HTF") + SUPPLIED_TYPES

    /**
     * The functions of [NAMES] and [STANDARD_ROUTINES] that take no argument, which PL/SQL reads as a name alone
     * (`SYSDATE`, `SQLCODE`, `INSERTING`, `ORA_SYSEVENT`): the only names alone a read takes.
     */
    private val PARAMETERLESS = hashSetOf(
        "CURRENT_DATE", "CURRENT_TIMESTAMP", "DBTIMEZONE", "LOCALTIMESTAMP", "SESSIONTIMEZONE", "SQLCODE", "SQLERRM", "SYSDATE",
        "SYSTIMESTAMP", "UID", "USER", "INSERTING", "UPDATING", "DELETING", "ORA_CLIENT_IP_ADDRESS", "ORA_DATABASE_NAME",
        "ORA_DES_ENCRYPTED_PASSWORD", "ORA_DICT_OBJ_NAME", "ORA_DICT_OBJ_OWNER", "ORA_DICT_OBJ_TYPE", "ORA_INSTANCE_NUM",
        "ORA_IS_CREATING_NESTED_TABLE", "ORA_LOGIN_USER", "ORA_SERVER_ERROR_DEPTH", "ORA_SYSEVENT", "ORA_WITH_GRANT_OPTION"
    )

    /**
     * The procedures and functions of `STANDARD` and `DBMS_STANDARD` called by their name alone that are no SQL
     * function: `RAISE_APPLICATION_ERROR`, the trigger predicates, the event attribute functions (`ORA_SQL_TXT` …), and
     * `GETANYTYPEFROMPERSISTENT`, a function of `SYS`.
     */
    private val STANDARD_ROUTINES = hashSetOf(
        "RAISE_APPLICATION_ERROR", "INSERTING", "UPDATING", "DELETING", "GETANYTYPEFROMPERSISTENT",
        "ORA_CLIENT_IP_ADDRESS", "ORA_DATABASE_NAME", "ORA_DES_ENCRYPTED_PASSWORD", "ORA_DICT_OBJ_NAME", "ORA_DICT_OBJ_NAME_LIST",
        "ORA_DICT_OBJ_OWNER", "ORA_DICT_OBJ_OWNER_LIST", "ORA_DICT_OBJ_TYPE", "ORA_GRANTEE", "ORA_INSTANCE_NUM", "ORA_IS_ALTER_COLUMN",
        "ORA_IS_CREATING_NESTED_TABLE", "ORA_IS_DROP_COLUMN", "ORA_IS_SERVERERROR", "ORA_LOGIN_USER", "ORA_PARTITION_POS",
        "ORA_PRIVILEGE_LIST", "ORA_REVOKEE", "ORA_SERVER_ERROR", "ORA_SERVER_ERROR_DEPTH", "ORA_SERVER_ERROR_MSG",
        "ORA_SERVER_ERROR_NUM_PARAMS", "ORA_SERVER_ERROR_PARAM", "ORA_SERVER_ERROR_POSITION", "ORA_SQL_TXT", "ORA_SYSEVENT",
        "ORA_WITH_GRANT_OPTION"
    )

    /**
     * Whether the called name [segments] (upper-cased) is Oracle's own: a built-in function written alone, or a member
     * of an Oracle-supplied package or type, with `SYS.` before it or not.
     */
    fun isOracleOwn(segments: List<String>): Boolean = when {
        segments.size == 1 -> isBuiltin(segments[0])
        segments.size == 2 -> isSupplied(segments[0])
        segments.size == 3 -> segments[0] == "SYS" && isSupplied(segments[1])
        else -> false
    }

    /**
     * Whether the name [segments] (upper-cased), used with [roles], is Oracle's own:
     * - a name of `SYS` (`SYS.ODCINUMBERLIST`), a schema the code keeps no objects in;
     * - a member of a supplied package or type, by its name or its prefix (`DBMS_SQL.DESC_TAB4`), as for a call;
     * - written alone, by its whole name only: in a call, a built-in function as [isOracleOwn] takes it, a routine of
     *   `STANDARD` or `DBMS_STANDARD`, or a supplied type's constructor; in a type use, a supplied type, never a
     *   function's name; in any other use (a read), a function that takes no argument ([PARAMETERLESS]).
     */
    private fun isOracleName(segments: List<String>, roles: Set<Role>): Boolean {
        if (segments.size >= 2 && segments[0] == "SYS") return true
        if (segments.size > 1) return isOracleOwn(segments)
        val name = segments[0]
        return when {
            Role.CALL in roles -> isBuiltin(name) || name in STANDARD_ROUTINES || name in SUPPLIED_TYPES
            Role.TYPE_USE in roles -> name in SUPPLIED_TYPES
            else -> name in PARAMETERLESS
        }
    }

    /** The key prefixes of the entities that stand for Oracle's own names: those of `SYS` and `PUBLIC`, and the unknown schema. */
    private val ORACLE_SCHEMAS = listOf("db:SYS.", "db:PUBLIC.", "db:~.")

    private val GUESSED_STATUSES = setOf(Status.UNRESOLVED, Status.PARTIAL_SOURCE)

    private val DDL_ROLES = setOf(Role.DDL_CREATE, Role.DDL_ALTER, Role.DDL_DROP, Role.DDL_TRUNCATE, Role.DDL_ANALYZE)

    /**
     * The reason of [occurrence] as stored: `ORACLE_BUILT_IN` for a name the project does not have (`UNRESOLVED` or,
     * in code that only part-parses, `PARTIAL_SOURCE`, with `NOT_IN_PROJECT`) that is Oracle's own ([isOracleName]), whatever its role but a DDL statement's object, which
     * is an object of the code, and unless the dictionary gives it an object of another schema; its own reason
     * otherwise.
     */
    fun storedReason(occurrence: OccurrenceFact): String? {
        if (occurrence.status !in GUESSED_STATUSES || occurrence.reason != Reason.NOT_IN_PROJECT.name) return occurrence.reason
        if (occurrence.roles.any { it in DDL_ROLES } || '@' in occurrence.written) return occurrence.reason
        // The dictionary's object of another schema (a package DBMS_RANDOM of the application's own) is the code's.
        if (occurrence.entityKey != null && ORACLE_SCHEMAS.none { occurrence.entityKey.startsWith(it) }) return occurrence.reason
        val segments = occurrence.written.split('.').map { normalizeIdentifier(it.trim()) }
        return if (isOracleName(segments, occurrence.roles)) Reason.ORACLE_BUILT_IN.name else occurrence.reason
    }

    private fun isSupplied(name: String) = name in SUPPLIED || SUPPLIED_PREFIXES.any { name.startsWith(it) }
}
