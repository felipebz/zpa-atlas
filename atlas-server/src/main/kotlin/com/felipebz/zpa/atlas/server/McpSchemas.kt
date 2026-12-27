//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.query.*
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.*

/** The input schemas of the tools of [AtlasMcpTools], one function per tool; the code lists come from [codes]. */
internal class McpSchemas(private val codes: Codes) {
    fun searchEntities() = schema(listOf("name")) {
        string(
            "name",
            "A name prefix (run_job), or a dotted name (pack_process.run_job; the first part may be the schema)."
        )
        enumString("kind", producedCodes(codes.entityKinds), "Only entities of this kind.")
        boolean("include_external", "Include entities outside the indexed sources (dictionary only). Default true.")
        boolean("exact", "Only the entities named exactly as asked (for a dotted name, its last part). Default false.")
        integer("offset", 0..Int.MAX_VALUE, 0, OFFSET_DESCRIPTION)
        size("limit", 1..McpLimits.SEARCH_MAX, McpLimits.SEARCH_DEFAULT)
    }

    fun getEntity() = schema(listOf("key")) {
        string("key", KEY_DESCRIPTION)
        size(
            "list_limit",
            1..McpLimits.LIST_MAX,
            McpLimits.LIST_DEFAULT,
            "Items kept in each list of the answer; result.truncated gives the size of a cut list."
        )
    }

    fun findReferencingKeys() = schema(listOf("key")) {
        string("key", "A TABLE, VIEW or COLUMN key, as search_entities or another answer gives it.")
        integer("offset", 0..Int.MAX_VALUE, 0, OFFSET_DESCRIPTION)
        size("limit", 1..McpLimits.REFERENCING_MAX, McpLimits.REFERENCING_DEFAULT)
        integer(
            "depth",
            1..AtlasIndex.REFERENCING_DEPTH_MAX,
            1,
            "Levels to follow: 1, the foreign keys to this key; 2, also those to the keys of their tables that hold the columns carrying it; and so on."
        )
    }

    fun findDependencies() = schema(listOf("key")) {
        string("key", "The key of a package, routine, type, trigger, view, cursor or Forms object, as search_entities or another answer gives it.")
        enumArray("roles", producedCodes(codes.roles), "Only the uses with any of these roles (SQL_UPDATE, CALL…); all by default.")
        enumArray(
            "kinds", producedCodes(codes.entityKinds), "Only the uses of entities of these kinds (TABLE and COLUMN, SEQUENCE…); all by " +
                "default. A use with no entity has no kind: it is then left out."
        )
        pathFilters("Rows, total, uses, byKind, byStatus, byOrigin and undecided count those files only; usesIncomplete does not change.")
        integer("offset", 0..Int.MAX_VALUE, 0, OFFSET_DESCRIPTION)
        size("limit", 1..McpLimits.DEPENDENCIES_MAX, McpLimits.DEPENDENCIES_DEFAULT)
    }

    fun findColumnPlaces() = schema(listOf("key")) {
        string("key", "A COLUMN key (a table's or a view's), as search_entities or another answer gives it.")
        enumArray(
            "group_by",
            PlaceDimension.entries.map { it.name },
            "One to three dimensions: counts of the places listed instead of rows, by TARGET (its entity's key; " +
                "without one, its written name), FILE (a Forms module's), VERDICT or COLUMN (the column read: this one or a view's).",
            minItems = 1,
            maxItems = 3
        )
        integer("offset", 0..Int.MAX_VALUE, 0, OFFSET_DESCRIPTION)
        size("limit", 1..McpLimits.PLACES_MAX, McpLimits.PLACES_DEFAULT, "Rows a page; with group_by, groups a page (at most ${McpLimits.GROUP_MAX}).")
        integer(
            "size",
            1..Int.MAX_VALUE,
            null,
            "The size to compare each place with, in the column's unit; the column's by default."
        )
        enumArray(
            "verdicts",
            Verdict.entries.map { it.name },
            "The verdicts to list; all but FOLLOWS by default.",
            minItems = 1
        )
        boolean(
            "concatenated",
            "false (the default): the places the value lands in alone; true: those where it is one part " +
                "of a concatenation (a message built from several columns) too, which a column may have thousands of."
        )
        stringArray("growing", GROWING_DESCRIPTION + " A place anchored to one of them (%TYPE) then has verdict FOLLOWS, as one anchored to this column.")
        boolean(
            "together",
            "true: the places of every member of the set find_written_columns gives with together true at the same size " +
                "are listed with the column's (read says which column a row reads), each against the same S, and the members " +
                "join growing; counts, totals, fitsUpTo and group_by (COLUMN: by member) cover them all. A target that takes " +
                "several of them at one place is a row for each, with alsoReads naming the others; sharedPlaces counts those " +
                "rows. The answer's together gives members, rounds, stopped, and past the first ${McpLimits.TOGETHER_PLACES_MAX} members " +
                "notCovered and notice: their places are not listed."
        )
        pathFilters("Rows, counts, fitsUpTo, totals and groups count those files only; the together set and growing do not change.")
    }

    fun findKeyLookups() = schema(listOf("key")) {
        string("key", "A TABLE or VIEW key, as search_entities or another answer gives it.")
        stringArray("columns", "The columns K to look the table up by, by name or key; its primary key by default.")
        enumArray("coverage", LookupCoverage.entries.map { it.name }, "FULL: references comparing all of K; PARTIAL: some of K. [FULL] by default.", minItems = 1)
        enumArray("verdicts", LookupVerdict.entries.map { it.name }, "The verdicts to list; all by default.", minItems = 1)
        enumArray(
            "group_by",
            LookupDimension.entries.map { it.name },
            "One to three dimensions: counts by verdict, routine, file or caughtBy (NONE: no handler) instead of rows.",
            minItems = 1,
            maxItems = 3
        )
        pathFilters("Rows, byVerdict, total and groups count those files only; K does not change.")
        integer("offset", 0..Int.MAX_VALUE, 0, OFFSET_DESCRIPTION)
        size("limit", 1..McpLimits.LOOKUPS_MAX, McpLimits.LOOKUPS_DEFAULT, "Rows a page; with group_by, groups a page (at most ${McpLimits.GROUP_MAX}).")
    }

    fun findOccurrences() = schema(emptyList()) {
        queryFilters()
        integer("after", null, null, AFTER_DESCRIPTION)
        size("limit", 1..McpLimits.FIND_MAX, McpLimits.FIND_DEFAULT)
    }

    fun findUsages() = schema(listOf("key")) {
        usageFilters()
        integer("after", null, null, AFTER_DESCRIPTION)
        size("limit", 1..McpLimits.FIND_MAX, McpLimits.FIND_DEFAULT)
    }

    fun groupUsages() = schema(listOf("key", "group_by")) {
        usageFilters()
        enumArray(
            "group_by",
            producedCodes(codes.groupDimensions),
            "One to three dimensions, as in group_occurrences.",
            minItems = 1,
            maxItems = 3
        )
        integer("offset", 0..Int.MAX_VALUE, 0, OFFSET_DESCRIPTION)
        size("limit", 1..McpLimits.GROUP_MAX, McpLimits.GROUP_DEFAULT, GROUP_PAGE_DESCRIPTION)
    }

    fun findImpact() = schema(listOf("key")) {
        string("key", KEY_DESCRIPTION)
        enumArray(
            "include",
            USAGE_SCOPES.map { it.name },
            "What the first hop adds to the entity, as in find_usages; the same default by kind."
        )
        enumArray(
            "roles",
            producedCodes(codes.roles),
            "The first hop's uses have any of these roles. Without it, every role but DEFINITION and DECLARATION."
        )
        enumArray("statuses", producedCodes(codes.statuses), "The first hop's uses have one of these statuses.")
        size(
            "max_depth",
            1..McpLimits.IMPACT_DEPTH_MAX,
            McpLimits.IMPACT_DEPTH_DEFAULT,
            "Hops followed; nodes at this depth stop with DEPTH_LIMIT."
        )
        enumString(
            "stop",
            ImpactStop.entries.map { it.name },
            "Only the nodes that stop for this reason, such as ENTRY_POINT; levels and stops still count the whole graph."
        )
        integer("offset", 0..Int.MAX_VALUE, 0, OFFSET_DESCRIPTION)
        size("limit", 1..McpLimits.IMPACT_MAX, McpLimits.IMPACT_DEFAULT)
        boolean(
            "keys",
            "Every node gives its full key, and via.uses is a key, as the index answers; use it with stop or offset to get the keys of the nodes another tool will be called on. Default false: n and name."
        )
        boolean(
            "follow_triggers",
            "Default true: a DML trigger node is followed through the writes that fire it. False: every trigger stops with TRIGGER, as calls alone reach code."
        )
        pathFilters("A use in a file left out is no hop, at every depth: its container is no node unless another use reaches it.")
    }

    fun findWrittenColumns() = schema(listOf("key")) {
        string("key", "A COLUMN key, as search_entities or another answer gives it.")
        integer("size", 1..Int.MAX_VALUE, null, "The size of the column's value to compare each written column with, in the column's unit; the column's by default.")
        integer("hops", 1..McpLimits.WRITTEN_HOPS_MAX, 1, "How many links to follow: 1, the columns written from this one; 2 and 3 follow each of them on.")
        enumArray(
            "group_by",
            WrittenDimension.entries.map { it.name },
            "One or two dimensions: counts of every row instead of rows, by COLUMN (the written column) or FILE " +
                "(a write's file; a row with writes in several files counts in each).",
            minItems = 1,
            maxItems = 2
        )
        integer("offset", 0..Int.MAX_VALUE, 0, OFFSET_DESCRIPTION)
        size("limit", 1..McpLimits.WRITTEN_MAX, McpLimits.WRITTEN_DEFAULT, "Rows a page; with group_by, groups a page (at most ${McpLimits.GROUP_MAX}).")
        stringArray("growing", GROWING_DESCRIPTION + " A written column among them has verdict FOLLOWS: it needs no look of its own.")
        boolean(
            "together",
            "true: instead of rows, the set of columns that must grow with this one to size S (size, else its own). Round " +
                "after round, a column joins when a value of size S does not fit it and, for a column of the set, it is the " +
                "column its foreign key references (PARENT) or one whose foreign key references it (CHILD), at the same " +
                "position, or a column written with its value, surely (WRITTEN); a view's column follows its tables and never " +
                "joins. leftOut: the linked columns that stay out, why FITS (holds S), CUT (S is cut on the way, without an error), DOUBTS (written with doubts, does not " +
                "fit), UNKNOWN (fit not known). notFollowed: writes of the members' values not followed on. stopped: past " +
                "${GROW_SET_BOUND} columns, or after ${GROW_SET_BUDGET_MILLIS / 1000} s following writes. offset and limit page the " +
                "members; hops, growing and group_by do not go with it."
        )
    }

    fun findSourceColumns() = schema(listOf("key")) {
        string("key", "The key of a COLUMN, or of a target: a variable, parameter, record field, Forms item, parameter or global.")
        string("field", "For a record or collection variable, the field to list alone, as the rows' field gives it (CODE); every field without it.")
        integer("hops", 1..McpLimits.WRITTEN_HOPS_MAX, 1, "How many links to follow: 1, the columns written to it; 2 and 3 go on from each of them. " +
            "For a much written column 3 may pass the time limit: ask with fewer, then go on from a row's column.")
        enumArray(
            "group_by",
            WrittenDimension.entries.map { it.name },
            "One or two dimensions: counts of every row instead of rows, by COLUMN (the source column) or FILE " +
                "(a write's file; a row with writes in several files counts in each).",
            minItems = 1,
            maxItems = 2
        )
        integer("offset", 0..Int.MAX_VALUE, 0, OFFSET_DESCRIPTION)
        size("limit", 1..McpLimits.WRITTEN_MAX, McpLimits.WRITTEN_DEFAULT, "Rows a page; with group_by, groups a page (at most ${McpLimits.GROUP_MAX}).")
    }

    fun getValues() = schema(listOf("key")) {
        string("key", "A PARAMETER or COLUMN key, as search_entities or another answer gives it.")
        size("limit", 1..McpLimits.VALUES_MAX, McpLimits.VALUES_DEFAULT, GROUP_LIMIT_DESCRIPTION)
        pathFilters("Groups, counts and totalGroups count the values written or passed in those files only.")
    }

    fun findValueSites() = schema(listOf("key", "value_kind")) {
        string("key", "A PARAMETER or COLUMN key, as search_entities or another answer gives it.")
        enumString("value_kind", producedCodes(codes.valueKinds), "The valueKind of a get_values group.")
        string(
            "value", "The value of that group, exactly as get_values gives it: S, not 'S'. Required for STRING, " +
                "NUMBER, BOOLEAN, NAME and FIELD; ignored for the other kinds."
        )
        string("entity", "The key of the group's entity; left out when the group has none.")
        string("field", "The group's field; left out when the group has none.")
        string("column", "The key of the group's column; left out when the group has none.")
        string("column_reason", "The group's columnReason; left out when the group has none.")
        pathFilters("Rows and total count those files only.")
        integer("after", null, null, AFTER_DESCRIPTION)
        size("limit", 1..McpLimits.FIND_MAX, McpLimits.FIND_DEFAULT)
    }

    private fun SchemaBuilder.usageFilters() {
        string("key", KEY_DESCRIPTION)
        // The default by kind restates defaultUsageScopes: change both together.
        enumArray(
            "include",
            USAGE_SCOPES.map { it.name },
            "Entities added to the one asked for: IMPLEMENTATIONS its spec or " +
                "body (for a parameter, the same parameter of its routine's spec or body), CHILDREN its contents, VIEWS the view " +
                "columns computed from it and the views reading it, transitively. Default by kind, as the entity page: " +
                "IMPLEMENTATIONS for a procedure, function or parameter, IMPLEMENTATIONS and CHILDREN " +
                "for a package, CHILDREN for a type, none otherwise; [] for the entity alone. The answer's included lists what was followed."
        )
        enumArray(
            "roles",
            producedCodes(codes.roles),
            "The occurrence has any of these roles. Without it, every role but DEFINITION and DECLARATION."
        )
        enumArray("statuses", producedCodes(codes.statuses), "The occurrence has one of these statuses.")
        boolean("candidates", "Include AMBIGUOUS occurrences where one of the entities is a candidate. Default true.")
        pathFilters("Rows, total, facets and groups count those files only; included and usesIncomplete do not change.")
        enumString(
            "via", UsagePath.entries.map { it.name }, "DIRECT: only rows on the entity, its spec or body, or its " +
                "contents; THROUGH_VIEWS: only rows reached through a view (viaView). Default both."
        )
    }

    fun groupOccurrences() = schema(listOf("group_by")) {
        queryFilters()
        enumArray(
            "group_by",
            producedCodes(codes.groupDimensions),
            "One to three dimensions.",
            minItems = 1,
            maxItems = 3
        )
        integer("offset", 0..Int.MAX_VALUE, 0, OFFSET_DESCRIPTION)
        size("limit", 1..McpLimits.GROUP_MAX, McpLimits.GROUP_DEFAULT, GROUP_PAGE_DESCRIPTION)
    }

    fun searchText() = schema(listOf("text")) {
        string(
            "text",
            "A literal piece of text, 3 characters or more, compared without case; * is a character like any other."
        )
        string("path", "Only files whose path starts with this, or with * a pattern of the whole path.")
        pathFilters("With path, a file matches both; rows, total and files count those files only.")
        string("container", "Only lines inside this entity key (a package, a subprogram), its contents included.")
        string(
            "container_name",
            "Only lines inside every entity this dotted name matches (pack, pack.proc, * as wildcard), contents included."
        )
        integer("after", null, null, AFTER_DESCRIPTION)
        size("limit", 1..McpLimits.TEXT_MAX, McpLimits.TEXT_DEFAULT)
    }

    fun getSource() = schema(emptyList()) {
        string("path", "A file path as an answer gives it (relative to the sources folder); with line.")
        integer("line", 1..Int.MAX_VALUE, null, "The line, from 1; the first of a range with end_line. With key: where to go on from (nextLine).")
        string("key", "In place of path and line: an entity key; the lines of its definition, its body's when it has one.")
        string(
            "name",
            "In place of key: a routine's, package's, trigger's or type's name, as search_entities reads it (pack.proc, proc); " +
                "refused, with their keys, when it names several (overloads, two schemas)."
        )
        integer(
            "end_line",
            1..Int.MAX_VALUE,
            null,
            "The last line of a range, such as a span's endLine; ${McpLimits.SOURCE_LINES_MAX} lines at most at once, then nextLine."
        )
        size(
            "context",
            0..McpLimits.SOURCE_CONTEXT_MAX,
            null,
            "Lines shown before line and after end_line (or line): ${McpLimits.SOURCE_CONTEXT_DEFAULT} by default, none with end_line."
        )
    }

    private fun SchemaBuilder.queryFilters() {
        string("entity", "Occurrences of this entity key.")
        boolean("inside", "With entity: also its contents (a package's members, a table's columns). Default false.")
        enumArray("entity_kinds", producedCodes(codes.entityKinds), "The occurrence's entity has one of these kinds.")
        string(
            "name",
            "The entity's name, or a dotted name (company.st_active, hr.company.st_active); * is a wildcard."
        )
        string("schema", "The entity's schema, exact.")
        boolean("external", "true: only entities outside the indexed sources; false: only inside.")
        string("container", "Occurrences inside this entity key (a package, a subprogram).")
        string("container_name", "Occurrences inside every entity this dotted name matches, as for name.")
        boolean("container_inside", "container and container_name include their contents. Default true.")
        enumArray("unit_kinds", producedCodes(codes.unitKinds), "The occurrence is in a unit of one of these kinds.")
        string("path", "The file path: a prefix, or with * a pattern of the whole path.")
        pathFilters("With path, a file matches both; rows, total, facets and groups count those files only.")
        enumArray(
            "roles",
            producedCodes(codes.roles),
            "The occurrence has any of these roles. Without it, every role, definitions included."
        )
        enumArray("statuses", producedCodes(codes.statuses), "The occurrence has one of these statuses.")
        stringArray("reasons", "The occurrence has one of these reasons (such as NOT_IN_DICTIONARY).")
        enumArray(
            "origins",
            producedCodes(codes.origins),
            "STATIC for code, DYNAMIC_LITERAL for a name inside dynamic SQL text, " +
                "FORMS_IMPLICIT for what Forms does for a data block without code (no line)."
        )
        enumArray(
            "statement_kinds",
            producedCodes(codes.statementKinds),
            "The occurrence is in a SQL statement of one of these kinds."
        )
        enumString("value_kind", producedCodes(codes.valueKinds), "A value written or passed of this kind.")
        string("value", "The value written or passed, exact or with *; with value_kind, or any kind with text.")
        boolean(
            "candidates",
            "An AMBIGUOUS occurrence matches the entity filters through its candidates. Default true."
        )
    }

    /** The codes of [list] the indexer produces: the reserved ones are never stored. */
    private fun producedCodes(list: List<Code>) = list.filterNot { it.reserved }.map { it.code }

    companion object {
        private const val KEY_DESCRIPTION = "An entity key, as search_entities or another answer gives it."
        private const val AFTER_DESCRIPTION = "The nextAfter of the previous page."
        private const val OFFSET_DESCRIPTION = "The nextOffset of the previous page."
        private const val GROWING_DESCRIPTION = "The COLUMN keys that grow in the same change, each to hold a value of " +
            "size S: the referencing columns (find_referencing_keys), the written columns (find_written_columns) the " +
            "change also widens. The column asked about may be among them; a key that is not a column is refused."
        private const val GROUP_LIMIT_DESCRIPTION = "The first groups by count; totalGroups counts them all."
        private const val GROUP_PAGE_DESCRIPTION = "The groups by count, a page at a time (nextOffset); totalGroups counts them all."

        /** The scopes find_usages, group_usages and find_impact can add to the entity asked for (`include`). */
        val USAGE_SCOPES = listOf(Scope.IMPLEMENTATIONS, Scope.CHILDREN, Scope.VIEWS)
    }
}

/** A tool's input schema, built property by property. */
private class SchemaBuilder {
    val properties = LinkedHashMap<String, JsonObject>()

    fun string(name: String, description: String) {
        properties[name] = buildJsonObject { put("type", "string"); put("description", description) }
    }

    fun boolean(name: String, description: String) {
        properties[name] = buildJsonObject { put("type", "boolean"); put("description", description) }
    }

    fun integer(name: String, range: IntRange?, default: Int?, description: String? = null) {
        properties[name] = buildJsonObject {
            put("type", "integer")
            if (range != null) {
                put("minimum", range.first)
                if (range.last != Int.MAX_VALUE) put("maximum", range.last)
            }
            if (default != null) put("default", default)
            if (description != null) put("description", description)
        }
    }

    /** A size argument: its description says its maximum, at which a larger value is answered. */
    fun size(name: String, range: IntRange, default: Int?, description: String? = null) =
        integer(name, range.first..Int.MAX_VALUE, default, listOfNotNull(description, "At most ${range.last}: more is answered at ${range.last}, with capped.").joinToString(" "))

    fun enumString(name: String, values: List<String>, description: String) {
        properties[name] = buildJsonObject {
            put("type", "string")
            putJsonArray("enum") { values.forEach { add(JsonPrimitive(it)) } }
            put("description", description)
        }
    }

    fun enumArray(
        name: String,
        values: List<String>,
        description: String,
        minItems: Int? = null,
        maxItems: Int? = null
    ) {
        properties[name] = buildJsonObject {
            put("type", "array")
            putJsonObject("items") {
                put("type", "string")
                putJsonArray("enum") { values.forEach { add(JsonPrimitive(it)) } }
            }
            if (minItems != null) put("minItems", minItems)
            if (maxItems != null) put("maxItems", maxItems)
            put("description", description)
        }
    }

    /** The path filter every tool that lists code takes, as [Arguments.paths] reads it. */
    fun pathFilters(effect: String) {
        stringArray("paths", "Only files one of these matches: a path prefix (src/app/), or with * a pattern of the whole path. $effect")
        stringArray("exclude_paths", "Leave out files one of these matches, as paths (src/test/): leaves tests out. With paths, both apply.")
    }

    fun stringArray(name: String, description: String) {
        properties[name] = buildJsonObject {
            put("type", "array")
            putJsonObject("items") { put("type", "string") }
            put("description", description)
        }
    }
}

private fun schema(required: List<String>, block: SchemaBuilder.() -> Unit): ToolSchema {
    val builder = SchemaBuilder().apply(block)
    return ToolSchema(properties = JsonObject(builder.properties), required = required.ifEmpty { null })
}
