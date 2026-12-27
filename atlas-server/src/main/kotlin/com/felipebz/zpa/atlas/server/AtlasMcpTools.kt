//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.query.*
import com.felipebz.zpa.atlas.server.McpAnswers.ToolJson
import com.felipebz.zpa.atlas.server.McpAnswers.toolAnswer
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.*

/**
 * The tools: what `tools/list` shows of each ([McpToolTexts], [McpSchemas]) and what answers a call, on the threads of
 * [answers]; every answer at most [maxChars] characters, but for a single row. Each call is counted in [metrics] when
 * given.
 */
internal class AtlasMcpTools(
    private val index: AtlasIndex,
    private val maxChars: Int = McpAnswers.MAX_CHARS,
    private val answers: IndexAnswers = IndexAnswers(),
    private val metrics: AtlasMetrics? = null
) {
    private val schemas = McpSchemas(indexCodes())

    /** One tool: what `tools/list` shows of it, and what answers a call, from the call's [Arguments]. */
    class Tool(val name: String, val description: String, val schema: ToolSchema, val body: (Arguments) -> JsonElement)

    /** The tools, in the order `tools/list` gives them, each answering from this index. */
    val tools: List<Tool> = listOf(
        tool("search_entities", McpToolTexts.SEARCH, schemas.searchEntities(), ::searchEntities),
        tool("get_entity", McpToolTexts.ENTITY, schemas.getEntity(), ::getEntity),
        tool("find_referencing_keys", McpToolTexts.REFERENCING, schemas.findReferencingKeys(), ::findReferencingKeys),
        tool("find_column_places", McpToolTexts.PLACES, schemas.findColumnPlaces(), ::findColumnPlaces),
        tool("find_written_columns", McpToolTexts.WRITTEN, schemas.findWrittenColumns(), ::findWrittenColumns),
        tool("find_source_columns", McpToolTexts.SOURCES, schemas.findSourceColumns(), ::findSourceColumns),
        tool("find_key_lookups", McpToolTexts.KEY_LOOKUPS, schemas.findKeyLookups(), ::findKeyLookups),
        tool("find_occurrences", McpToolTexts.FIND, schemas.findOccurrences(), ::findOccurrences),
        tool("find_usages", McpToolTexts.USAGES, schemas.findUsages(), ::findUsages),
        tool("find_dependencies", McpToolTexts.DEPENDENCIES, schemas.findDependencies(), ::findDependencies),
        tool("group_usages", McpToolTexts.GROUP_USAGES, schemas.groupUsages(), ::groupUsages),
        tool("group_occurrences", McpToolTexts.GROUP, schemas.groupOccurrences(), ::groupOccurrences),
        tool("get_source", McpToolTexts.SOURCE, schemas.getSource(), ::getSource),
        tool("search_text", McpToolTexts.TEXT, schemas.searchText(), ::searchText),
        tool("get_values", McpToolTexts.VALUES, schemas.getValues(), ::getValues),
        tool("find_value_sites", McpToolTexts.VALUE_SITES, schemas.findValueSites(), ::findValueSites),
        tool("find_impact", McpToolTexts.IMPACT, schemas.findImpact(), ::findImpact)
    )

    /** A tool whose answer says, in its result, which size arguments were answered at their maximum (capped). */
    private fun tool(name: String, description: String, schema: ToolSchema, body: (Arguments) -> JsonElement) =
        Tool(name, description, schema) { args -> body(args).let { answer -> if (args.capped.isEmpty()) answer else answer.jsonObject.withResult(CAPPED, capped(args)) } }

    private fun capped(args: Arguments) = JsonObject(args.capped.mapValues { JsonPrimitive(it.value) })

    private fun budget(args: Arguments) =
        if (args.capped.isEmpty()) maxChars else maxChars - McpAnswers.length(capped(args)) - ",\"$CAPPED\":".length

    fun register(server: Server) {
        for (tool in tools) {
            val accepted = tool.schema.properties?.keys.orEmpty()
            server.addTool(tool.name, tool.description, tool.schema, toolAnnotations = READ_ONLY) {
                call(tool.name) {
                    tool.body(
                        Arguments(tool.name, accepted, it.arguments)
                    )
                }
            }
        }
    }

    // ---- the calls --------------------------------------------------------------------------------------------------

    private fun searchEntities(args: Arguments): JsonElement {
        val offset = args.int("offset", 0..Int.MAX_VALUE) ?: 0
        val answer = index.searchEntities(
            args.requiredString("name"), args.string("kind"), args.boolean("include_external") ?: true,
            args.size("limit", 1..McpLimits.SEARCH_MAX, McpLimits.SEARCH_DEFAULT), offset, args.boolean("exact") ?: false
        )
        // The offset counts hits, so a cut page goes on right after its last hit kept.
        return fitResultList(args, toolAnswer(answer), ROWS, nextOffset(offset))
    }

    private fun getEntity(args: Arguments): JsonElement {
        val key = args.requiredString("key")
        val listLimit = args.size("list_limit", 1..McpLimits.LIST_MAX, McpLimits.LIST_DEFAULT)
        val read = index.entity(key)
        val detail = read.result ?: throw unknownEntity(key)

        // The bodies of a spec (IMPLEMENTS links coming in; the same body in two files gives two) and the spec of a body
        // (the link going out), with their files and lines, as their own fields. No list limit cuts them (see truncateLists).
        fun place(partner: Partner) = JsonObject(
            mapOf(
                "key" to JsonPrimitive(partner.entity.key),
                "definitions" to McpAnswers.compact(ToolJson.encodeToJsonElement(partner.definitions))
            )
        )
        val (bodies, specs) = detail.partners.partition { it.direction == "IN" }
        var full = toolAnswer(Answer(read.run, detail.copy(partners = emptyList())))
        // The foreign keys to its keys in brief: each column by its name, without the type find_referencing_keys gives.
        full = full.withResult(REFERENCED_BY, JsonArray(full.result()[REFERENCED_BY]?.jsonArray.orEmpty().map { key ->
            val fields = key.jsonObject
            JsonObject(fields + ("columns" to JsonArray(fields["columns"]?.jsonArray.orEmpty().map { it.jsonObject.getValue("name") })))
        }))
        if (bodies.isNotEmpty()) full = full.withResult(BODIES, JsonArray(bodies.map(::place)))
        specs.firstOrNull()?.let { full = full.withResult("spec", place(it)) }
        // Over the size cap, every list is cut to the largest limit that fits, down to one item each; the marker says the
        // limit kept and the one asked for. A smaller limit never gives a longer answer, so the largest is searched by halves.
        fun marked(limit: Int): JsonObject {
            val fitted = truncateLists(full, limit)
            return if (limit == listLimit) fitted else McpAnswers.markCut(
                fitted, JsonObject(mapOf("listLimit" to JsonPrimitive(limit), "asked" to JsonPrimitive(listLimit)))
            )
        }
        val budget = budget(args)
        fun fits(limit: Int) = McpAnswers.length(marked(limit)) <= budget
        if (fits(listLimit)) return marked(listLimit)
        var low = 1
        var high = listLimit - 1
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (fits(middle)) low = middle else high = middle - 1
        }
        return marked(low)
    }

    private fun findDependencies(args: Arguments): JsonElement {
        val key = args.requiredString("key")
        val offset = args.int("offset", 0..Int.MAX_VALUE) ?: 0
        val filter = DependencyFilter(args.list("roles").toSet(), args.list("kinds").toSet(), args.paths())
        val answer = index.dependencies(key, filter, offset, args.size("limit", 1..McpLimits.DEPENDENCIES_MAX, McpLimits.DEPENDENCIES_DEFAULT))
        if (answer.result == null) throw unknownEntity(key)
        // The offset counts rows, so a cut page goes on right after its last row kept.
        return fitResultList(args, toolAnswer(answer), ROWS, nextOffset(offset))
    }

    private fun findReferencingKeys(args: Arguments): JsonElement {
        val key = args.requiredString("key")
        val offset = args.int("offset", 0..Int.MAX_VALUE) ?: 0
        val answer = index.referencingKeys(
            key,
            offset,
            args.size("limit", 1..McpLimits.REFERENCING_MAX, McpLimits.REFERENCING_DEFAULT),
            args.int("depth", 1..AtlasIndex.REFERENCING_DEPTH_MAX) ?: 1
        )
        if (answer.result == null) throw unknownEntity(key)
        val trimmed = withTableKeys(toolAnswer(answer).let { a -> a.withResult(ROWS, JsonArray(a.result().getValue(ROWS).jsonArray.map { referencingRow(it.jsonObject) })) })
        // The offset counts rows, so a cut page goes on right after its last row kept, and tells the tables of those rows only.
        val ofKept: (JsonObject, JsonArray) -> JsonObject = { a, rows ->
            val kept = rows.mapNotNullTo(HashSet()) { it.jsonObject["relation"]?.jsonObject?.get("key")?.jsonPrimitive?.content }
            nextOffset(offset)(a, rows).withResult(TABLES, JsonArray(a.result()[TABLES]?.jsonArray.orEmpty().filter {
                it.jsonObject.getValue("relation").jsonObject.getValue("key").jsonPrimitive.content in kept
            }))
        }
        val fitted = fitResultList(args, trimmed, ROWS, ofKept)
        val cut = fitted.result()["cutForSize"]?.jsonObject ?: return fitted
        // The cut counts the tables of every row; those of the rows left out go too, which may leave room for more rows.
        val all = trimmed.result().getValue(ROWS).jsonArray
        var best = fitted
        for (count in cut.getValue("kept").jsonPrimitive.int + 1 until all.size) {
            val rows = JsonArray(all.take(count))
            val next = McpAnswers.markCut(ofKept(trimmed.withResult(ROWS, rows), rows), JsonObject(mapOf("kept" to JsonPrimitive(count), "of" to JsonPrimitive(all.size))))
            if (McpAnswers.length(next) > budget(args)) break
            best = next
        }
        return best
    }

    /**
     * A foreign key's [row] without what its relation gives: its `table` (the relation's key without `db:`) and each
     * column's entity (the relation's key, a dot and the column's name), and its `references` where it is the column's
     * own name; a column the index does not have is `notIndexed`.
     */
    private fun referencingRow(row: JsonObject): JsonObject {
        val relation = row["relation"]?.jsonObject?.get("key")?.jsonPrimitive?.content
        val columns = row["columns"]?.jsonArray?.map { item ->
            val column = item.jsonObject
            val name = column["name"]?.jsonPrimitive?.content
            when (column["column"]?.jsonObject?.get("key")?.jsonPrimitive?.content) {
                null -> JsonObject(column + ("notIndexed" to JsonPrimitive(true)))
                "$relation.$name" -> JsonObject(column - "column")
                else -> column
            }.let { c -> if (c["references"]?.jsonPrimitive?.content == name) JsonObject(c - "references") else c }
        }
        val table = row["table"]?.jsonPrimitive?.content
        val out = if (table != null && relation != null && relation == "db:$table") row - "table" else row
        return JsonObject(if (columns == null) out else out + ("columns" to JsonArray(columns)))
    }

    /**
     * [answer] with each table's primary and unique keys (name, kind, columns) once, as `keys` in its `tables` entry, and
     * in a row of that table each `childKeys` item reduced to its name, holds and inside. A row of a table the index
     * does not have keeps its childKeys whole.
     */
    private fun withTableKeys(answer: JsonObject): JsonObject {
        val result = answer.result()
        val keys = LinkedHashMap<String, LinkedHashMap<String, JsonObject>>()
        val rows = result.getValue(ROWS).jsonArray.map { item ->
            val row = item.jsonObject
            val relation = row["relation"]?.jsonObject?.get("key")?.jsonPrimitive?.content
            val childKeys = row["childKeys"]?.jsonArray
            if (relation == null || childKeys == null) return@map row
            val own = keys.getOrPut(relation) { LinkedHashMap() }
            JsonObject(row + ("childKeys" to JsonArray(childKeys.map { child ->
                val fields = child.jsonObject
                own.getOrPut(fields.getValue("name").jsonPrimitive.content) { JsonObject(fields.filterKeys { it in KEY_FIELDS }) }
                JsonObject(fields.filterKeys { it !in KEY_FIELDS || it == "name" })
            })))
        }
        val tables = result[TABLES]?.jsonArray?.map { item ->
            val table = item.jsonObject
            val own = keys[table["relation"]?.jsonObject?.get("key")?.jsonPrimitive?.content]
            if (own.isNullOrEmpty()) table else JsonObject(table + ("keys" to JsonArray(own.values.toList())))
        }
        val withRows = answer.withResult(ROWS, JsonArray(rows))
        return if (tables == null) withRows else withRows.withResult(TABLES, JsonArray(tables))
    }

    private fun findColumnPlaces(args: Arguments): JsonElement {
        val key = args.requiredString("key")
        val offset = args.int("offset", 0..Int.MAX_VALUE) ?: 0
        val concatenated = args.boolean("concatenated") ?: false
        val verdicts = args.list("verdicts").takeIf { it.isNotEmpty() }?.let(PlaceFilter::verdicts)
        val size = args.int("size", 1..Int.MAX_VALUE)
        // With together, the set that grows with the column joins growing, read here rather than copied by the agent.
        val set = if (args.boolean("together") == true) index.growSet(key, size).result ?: throw unknownEntity(key) else null
        val members = set?.members.orEmpty().map { it.column.key }
        val covered = members.take(McpLimits.TOGETHER_PLACES_MAX).toSet()
        val filter = PlaceFilter(size, verdicts, concatenated = concatenated, growing = args.list("growing").toSet() + members, alsoRead = covered, paths = args.paths())
        if (args.has("group_by")) {
            val dimensions = args.requiredList("group_by").map { value -> enumValue<PlaceDimension>(value, "group_by") }
            val counted = index.columnPlaceCounts(key, filter, dimensions, offset, args.size("limit", 1..McpLimits.GROUP_MAX, McpLimits.GROUP_DEFAULT))
            val counts = counted.result ?: throw unknownEntity(key)
            // The groups are in a fixed order, so a cut page goes on at the offset after its last group kept.
            return fitResultList(args, together(otherPlaces(toolAnswer(counted), concatenated, counts.concatenatedCount), set), GROUPS, nextOffset(offset))
        }
        val answer = index.columnPlaces(
            key,
            filter,
            offset,
            args.size("limit", 1..McpLimits.PLACES_MAX, McpLimits.PLACES_DEFAULT)
        )
        val page = answer.result ?: throw unknownEntity(key)
        // Each row's shown line by its number alone (and in Forms code, the code it is in): an agent reads the code with get_source.
        val lined = toolAnswer(answer).let { a ->
            a.withResult(ROWS, JsonArray(a.result().getValue(ROWS).jsonArray.map(::shownFlattened)))
        }
        // The offset counts rows, so a cut page goes on right after its last row kept.
        return fitResultList(args, together(otherPlaces(lined, concatenated, page.concatenatedCount), set), ROWS, nextOffset(offset))
    }

    /** [answer] saying how big the [set] taken as growing is, and whether it stopped at its bound. */
    private fun together(answer: JsonObject, set: GrowSet?) = if (set == null) answer else answer.withResult("together", buildJsonObject {
        put("members", set.members.size)
        put("rounds", set.rounds)
        set.stopped?.let { put("stopped", it) }
        val uncovered = set.members.size - McpLimits.TOGETHER_PLACES_MAX
        if (uncovered > 0) {
            put("notCovered", uncovered)
            put("notice", "Only the places of the first ${McpLimits.TOGETHER_PLACES_MAX} members are listed; the $uncovered after them " +
                "(find_written_columns with together and offset ${McpLimits.TOGETHER_PLACES_MAX}) are not, though they still count as growing.")
        }
    })

    // The concatenated places are never left unsaid: thousands of them behind "3 places" would mislead.
    private fun otherPlaces(answer: JsonObject, concatenated: Boolean, count: Int) = if (concatenated || count == 0) answer else answer.withResult(
        "otherPlaces", JsonPrimitive("$count place(s) where the value is one part of a concatenation: ask again with concatenated true")
    )

    private fun findWrittenColumns(args: Arguments): JsonElement {
        val key = args.requiredString("key")
        val offset = args.int("offset", 0..Int.MAX_VALUE) ?: 0
        val size = args.int("size", 1..Int.MAX_VALUE)
        val hops = args.int("hops", 1..McpLimits.WRITTEN_HOPS_MAX) ?: 1
        val growing = args.list("growing").toSet()
        if (args.boolean("together") == true) return growSet(args, key, size, offset)
        if (args.has("group_by")) {
            val dimensions = args.requiredList("group_by").map { value -> enumValue<WrittenDimension>(value, "group_by") }
            val counted = index.writtenColumnGroups(key, size, hops, growing, dimensions, offset, args.size("limit", 1..McpLimits.GROUP_MAX, McpLimits.GROUP_DEFAULT))
            if (counted.result == null) throw unknownEntity(key)
            // The groups are in a fixed order, so a cut page goes on at the offset after its last group kept.
            return fitResultList(args, toolAnswer(counted), GROUPS, nextOffset(offset))
        }
        val answer = index.writtenColumns(key, size, hops, offset, args.size("limit", 1..McpLimits.WRITTEN_MAX, McpLimits.WRITTEN_DEFAULT), growing, countAll = true)
        val page = answer.result ?: throw unknownEntity(key)
        // The offset counts rows in a fixed order, so a cut page goes on right after its last row kept.
        return fitResultList(args, withoutFalseAgain(toolAnswer(answer)).withResult("total", JsonPrimitive(page.total)), ROWS, nextOffset(offset))
    }

    /** [answer] without the `again` of each row where it is false, as on almost every row: left out, as a null field is. */
    private fun withoutFalseAgain(answer: JsonObject) = answer.withResult(ROWS, JsonArray(answer.result().getValue(ROWS).jsonArray.map { row ->
        row.jsonObject.let { if (it["again"] == JsonPrimitive(false)) JsonObject(it - "again") else it }
    }))

    private fun findSourceColumns(args: Arguments): JsonElement {
        val key = args.requiredString("key")
        val field = args.string("field")
        val offset = args.int("offset", 0..Int.MAX_VALUE) ?: 0
        val hops = args.int("hops", 1..McpLimits.WRITTEN_HOPS_MAX) ?: 1
        if (args.has("group_by")) {
            val dimensions = args.requiredList("group_by").map { value -> enumValue<WrittenDimension>(value, "group_by") }
            val counted = index.sourceColumnGroups(key, field, hops, dimensions, offset, args.size("limit", 1..McpLimits.GROUP_MAX, McpLimits.GROUP_DEFAULT))
            if (counted.result == null) throw unknownEntity(key)
            // The groups are in a fixed order, so a cut page goes on at the offset after its last group kept.
            return fitResultList(args, toolAnswer(counted), GROUPS, nextOffset(offset))
        }
        val answer = index.sourceColumns(key, field, hops, offset, args.size("limit", 1..McpLimits.WRITTEN_MAX, McpLimits.WRITTEN_DEFAULT))
        if (answer.result == null) throw unknownEntity(key)
        // The offset counts rows in a fixed order, so a cut page goes on right after its last row kept.
        return fitResultList(args, withoutFalseAgain(toolAnswer(answer)), ROWS, nextOffset(offset))
    }

    /** The set that grows with the column [key] to [size], its members [offset] on, a page at a time. */
    private fun growSet(args: Arguments, key: String, size: Int?, offset: Int): JsonElement {
        if (args.has("group_by") || args.has("hops") || args.list("growing").isNotEmpty()) {
            throw InvalidQueryException("together takes neither group_by, hops nor growing: the set follows every link until none joins")
        }
        val limit = args.size("limit", 1..McpLimits.WRITTEN_MAX, McpLimits.WRITTEN_DEFAULT)
        val answer = index.growSet(key, size)
        val set = answer.result ?: throw unknownEntity(key)
        val page = set.members.drop(offset).take(limit)
        val paged = toolAnswer(answer.copy(result = set.copy(members = page))).withResult("total", JsonPrimitive(set.members.size)).let { a ->
            if (offset + page.size < set.members.size) a.withResult(NEXT_OFFSET, JsonPrimitive(offset + page.size)) else a
        }
        // The members are in a fixed order, so a cut page goes on right after its last member kept.
        return fitResultList(args, paged, "members", nextOffset(offset))
    }

    private fun findKeyLookups(args: Arguments): JsonElement {
        val key = args.requiredString("key")
        val offset = args.int("offset", 0..Int.MAX_VALUE) ?: 0
        val columns = args.list("columns")
        val coverage = args.list("coverage").map { value -> enumValue<LookupCoverage>(value, "coverage") }.toSet().ifEmpty { setOf(LookupCoverage.FULL) }
        val verdicts = args.list("verdicts").map { value -> enumValue<LookupVerdict>(value, "verdicts") }.toSet().ifEmpty { null }
        val filter = KeyLookupFilter(coverage, verdicts, args.paths())
        if (args.has("group_by")) {
            val dimensions = args.requiredList("group_by").map { value -> enumValue<LookupDimension>(value, "group_by") }
            val limit = args.size("limit", 1..McpLimits.GROUP_MAX, McpLimits.GROUP_DEFAULT)
            val answer = index.keyLookupGroups(key, columns, filter, dimensions, offset, limit)
            if (answer.result == null) throw unknownEntity(key)
            // The groups are in a fixed order, so a cut page goes on at the offset after its last group kept.
            return fitResultList(args, toolAnswer(answer), GROUPS, nextOffset(offset))
        }
        val read = index.keyLookups(key, columns, filter, offset, args.size("limit", 1..McpLimits.LOOKUPS_MAX, McpLimits.LOOKUPS_DEFAULT))
        val page = read.result ?: throw unknownEntity(key)
        // The occurrence of each row is for a page, which shows its code line; an agent reads the lines with get_source.
        val answer = read.copy(result = page.copy(rows = page.rows.map { it.copy(occurrence = null, occurrenceLine = null, occurrenceCode = null) }))
        // An equality leaves its operator out, and a column compared with a column the kind of its entity.
        val trimmed = toolAnswer(answer).let { a ->
            a.withResult(ROWS, JsonArray(a.result().getValue(ROWS).jsonArray.map { row ->
                val columns = row.jsonObject["columns"]?.jsonArray ?: return@map row
                JsonObject(row.jsonObject + ("columns" to JsonArray(columns.map { comparison(it.jsonObject) })))
            }))
        }
        // The rows are in a fixed order, so a cut page goes on right after its last row kept.
        return fitResultList(args, trimmed, ROWS, nextOffset(offset))
    }

    private fun comparison(column: JsonObject): JsonObject {
        var out = if (column["operator"] == JsonPrimitive("EQUAL")) column - "operator" else column.toMap()
        val entity = column["entity"] as? JsonObject
        if (entity != null && column["comparedWith"] == JsonPrimitive("COLUMN") && entity["kind"] == JsonPrimitive("COLUMN")) {
            out = out + ("entity" to JsonObject(entity - "kind"))
        }
        return JsonObject(out)
    }

    private inline fun <reified E : Enum<E>> enumValue(value: String, argument: String): E =
        enumValues<E>().firstOrNull { it.name == value }
            ?: throw InvalidQueryException("Unknown $argument value: $value; one of ${enumValues<E>().joinToString(", ") { it.name }}")

    private fun findOccurrences(args: Arguments): JsonElement {
        val query = args.occurrenceQuery()
        val after = args.long("after")
        val limit = args.size("limit", 1..McpLimits.FIND_MAX, McpLimits.FIND_DEFAULT)
        // A client that drops the arguments it does not know (a misspelled filter) would otherwise list the whole index.
        if (!filtered(query)) {
            throw InvalidQueryException(
                "find_occurrences needs at least one filter: ${QUERY_FILTERS.joinToString(", ")} " +
                    "(limit, after and exclude_paths alone are not filters; for counts over the whole index, use group_occurrences)"
            )
        }
        val answer = index.queryOccurrences(query, after, limit, summary = true)
        // after is an occurrence id (rows come in id order), so a cut page goes on right after its last row kept.
        return fitResultList(args, toolAnswer(answer), ROWS, nextAfter)
    }

    private fun findUsages(args: Arguments): JsonElement {
        val key = args.requiredString("key")
        val include = include(args, key)
        val answer = index.occurrences(
            key,
            usageFilter(args, include),
            args.long("after"),
            args.size("limit", 1..McpLimits.FIND_MAX, McpLimits.FIND_DEFAULT)
        )
        if (answer.result == null) throw unknownEntity(key)
        val answered = JsonObject(toolAnswer(answer) + ("included" to included(include)))
        // after is an occurrence id here too (rows in id order), so a cut page goes on right after its last row kept.
        return fitResultList(args, answered, ROWS, nextAfter)
    }

    private fun groupUsages(args: Arguments): JsonElement {
        val key = args.requiredString("key")
        val dimensions = dimensions(args)
        val include = include(args, key)
        val offset = args.int("offset", 0..Int.MAX_VALUE) ?: 0
        val answer = index.groupUsages(
            key,
            dimensions,
            usageFilter(args, include),
            args.size("limit", 1..McpLimits.GROUP_MAX, McpLimits.GROUP_DEFAULT),
            offset
        )
        if (answer.result == null) throw unknownEntity(key)
        val answered = JsonObject(toolAnswer(answer) + ("included" to included(include)))
        // The groups are in a fixed order, so a cut page goes on at the offset after its last group kept.
        return fitResultList(args, answered, GROUPS, nextOffset(offset))
    }

    private fun unknownEntity(key: String) =
        ToolException("Unknown entity: $key. Entity keys come from search_entities or from earlier answers.")

    private fun included(include: List<Scope>) = JsonArray(include.map { JsonPrimitive(it.name) })

    /** The uses find_usages and group_usages keep: the roles, statuses, candidates and via asked for, over [include]. */
    private fun usageFilter(args: Arguments, include: List<Scope>) = UsageFilter(
        args.list("roles").toSet(),
        args.list("statuses").toSet().ifEmpty { null },
        (include + Scope.SELF).toSet(),
        args.boolean("candidates") ?: true,
        via(args),
        args.paths()
    )

    private fun via(args: Arguments) = args.string("via")?.let { value ->
        UsagePath.entries.firstOrNull { it.name == value } ?: throw InvalidQueryException("Unknown via value: $value")
    }

    private fun dimensions(args: Arguments) = args.requiredList("group_by").map { value ->
        GroupDimension.entries.firstOrNull { it.name == value }
            ?: throw InvalidQueryException("Unknown group_by dimension: $value")
    }

    /** The include asked for, else the entity page's default for the kind: a package's usages are its members'. */
    private fun include(args: Arguments, key: String): List<Scope> =
        if (args.has("include")) {
            args.list("include").map { value ->
                McpSchemas.USAGE_SCOPES.firstOrNull { it.name == value }
                    ?: throw InvalidQueryException("Unknown include value: $value")
            }
        } else {
            defaultUsageScopes(index.entity(key).result?.kind ?: throw unknownEntity(key))
        }

    private fun groupOccurrences(args: Arguments): JsonElement {
        val dimensions = dimensions(args)
        val query = args.occurrenceQuery()
        val offset = args.int("offset", 0..Int.MAX_VALUE) ?: 0
        val answer = index.groupOccurrences(
            query,
            dimensions,
            args.size("limit", 1..McpLimits.GROUP_MAX, McpLimits.GROUP_DEFAULT),
            offset
        )
        // Without a filter the groups are the whole index's: said in the answer, for an agent that thought it sent one.
        val whole = !filtered(query) && query.paths.isEmpty
        val answered = toolAnswer(answer).let { if (whole) JsonObject(it + ("wholeIndex" to JsonPrimitive(true))) else it }
        return fitResultList(args, answered, GROUPS, nextOffset(offset))
    }

    /** Whether [query] narrows the occurrences: a modifier alone (inside, container_inside, candidates) does not. */
    private fun filtered(query: OccurrenceQuery) =
        query.copy(inside = false, containerInside = true, candidates = true, paths = PathFilter(query.paths.keep)) != OccurrenceQuery()

    private fun findImpact(args: Arguments): JsonElement {
        val key = args.requiredString("key")
        val include = include(args, key)
        val stop = args.string("stop")?.let { value ->
            ImpactStop.entries.firstOrNull { it.name == value }
                ?: throw InvalidQueryException("Unknown stop value: $value")
        }
        val offset = args.int("offset", 0..Int.MAX_VALUE) ?: 0
        val limit = args.size("limit", 1..McpLimits.IMPACT_MAX, McpLimits.IMPACT_DEFAULT)
        val keys = args.boolean("keys") ?: false
        val followTriggers = args.boolean("follow_triggers") ?: true
        // The whole graph, so that a node keeps its number whatever the page and the stop filter.
        val answer = index.impactGraph(
            key,
            ImpactOptions(
                args.list("roles").toSet(), args.list("statuses").toSet().ifEmpty { null }, include,
                args.size("max_depth", 1..McpLimits.IMPACT_DEPTH_MAX, McpLimits.IMPACT_DEPTH_DEFAULT), followTriggers, args.paths()
            )
        )
        val graph = answer.result ?: throw unknownEntity(key)
        val impact = McpImpact(graph.entity, graph.nodes, keys)
        val kept = graph.nodes.indices.filter { stop == null || graph.nodes[it].stop == stop.name }
        val page = kept.drop(offset).take(limit)
        val paged = graph.copy(
            total = kept.size,
            offset = offset,
            nodes = emptyList(),
            nextOffset = (offset + page.size).takeIf { it < kept.size })
        val nodes = McpAnswers.compact(JsonArray(page.map { impact.node(it) })).jsonArray
        val full = toolAnswer(answer.copy(result = paged)).withResult(NODES, nodes)
        // The nodes are in a fixed order, so a cut page goes on at the offset after its last node kept.
        return fitResultList(args, full, NODES, nextOffset(offset))
    }

    private fun getValues(args: Arguments): JsonElement {
        val key = args.requiredString("key")
        val limit = args.size("limit", 1..McpLimits.VALUES_MAX, McpLimits.VALUES_DEFAULT)
        requireValueEntity(key, "get_values")
        val answer = index.values(key, args.paths())
        if (answer.result == null) throw unknownEntity(key)
        val full = toolAnswer(answer)
        val groups = full.getValue(RESULT).jsonArray
        val page = JsonObject(
            mapOf(GROUPS to JsonArray(groups.take(limit)), "totalGroups" to JsonPrimitive(groups.size)) + notCompared(key, args)
        )
        return fitResultList(args, JsonObject(full + (RESULT to page)), GROUPS)
    }

    private fun findValueSites(args: Arguments): JsonElement {
        val key = args.requiredString("key")
        val valueKind = args.requiredString("value_kind")
        val value = args.string("value")
        if (value == null && valueKind in VALUE_TEXT_KINDS) throw InvalidQueryException("Missing argument: value")
        val after = args.long("after")
        val limit = args.size("limit", 1..McpLimits.FIND_MAX, McpLimits.FIND_DEFAULT)
        val entity = requireValueEntity(key, "find_value_sites")
        val name = NameGroup(args.string("entity"), args.string("field"), args.string("column"), args.string("column_reason"))
        val answer = index.valueSites(key, valueKind, value, after, limit, name, args.paths())
        val page = answer.result ?: throw unknownEntity(key)
        // A call's other arguments say nothing about this parameter, and with long signatures they are most of a row.
        val kept = if (entity.kind != "PARAMETER") answer else boundKeys(entity).let { keys ->
            answer.copy(result = page.copy(rows = page.rows.map { row -> row.copy(arguments = row.arguments.filter { it.parameter?.key in keys }) }))
        }
        // after is an occurrence id here too (rows in id order), so a cut page goes on right after its last row kept.
        val told = toolAnswer(kept)
        val withPending = JsonObject(told + (RESULT to JsonObject(told.getValue(RESULT).jsonObject + notCompared(key, args))))
        return fitResultList(args, withPending, ROWS, nextAfter)
    }

    /**
     * The answer's notCompared ([com.felipebz.zpa.atlas.query.AtlasIndex.notCompared]) for [key], each zero count left
     * out; nothing when no write or argument could carry a value other than the ones the groups list.
     */
    private fun notCompared(key: String, args: Arguments): Map<String, JsonElement> {
        val counts = index.notCompared(key, args.paths()).result?.takeUnless { it.isEmpty } ?: return emptyMap()
        val encoded = ToolJson.encodeToJsonElement(counts).jsonObject.filterValues { it !is JsonObject || it.isNotEmpty() }
        return mapOf(NOT_COMPARED to JsonObject(encoded))
    }

    /**
     * [key]'s entity, which must be a PARAMETER or a COLUMN: the index answers no values for another kind, and an
     * empty answer would read as "no values". A call that needs only the check drops the entity.
     */
    private fun requireValueEntity(key: String, tool: String): EntityDetail {
        val entity = index.entity(key).result ?: throw unknownEntity(key)
        if (entity.kind !in VALUE_ENTITY_KINDS) throw ToolException("$tool answers for a PARAMETER or a COLUMN; $key is a ${entity.kind}.")
        return entity
    }

    /** The keys of [parameter] and of its twin: the parameter of the same name in its subprogram's spec or body. */
    private fun boundKeys(parameter: EntityDetail): Set<String> {
        val subprogram = parameter.parent?.let { index.entity(it.key).result } ?: return setOf(parameter.key)
        val twins =
            subprogram.relations.filter { it.kind == "IMPLEMENTS" }.mapNotNull { index.entity(it.entity.key).result }
                .flatMap { it.children }.map { it.entity }
                .filter { it.kind == "PARAMETER" && it.name == parameter.name }
        return setOf(parameter.key) + twins.map { it.key }
    }

    private fun searchText(args: Arguments): JsonElement {
        val answer = index.searchText(
            args.requiredString("text"), args.paths().copy(path = args.string("path")), args.string("container"), args.string("container_name"),
            args.long("after"), args.size("limit", 1..McpLimits.TEXT_MAX, McpLimits.TEXT_DEFAULT)
        )
        // A scoped search leaves wholeIndex out, as group_occurrences does; an unscoped one says how to narrow it.
        val full = toolAnswer(answer)
        val scoped = if (answer.result.wholeIndex) full.withResult("narrow", JsonPrimitive(McpToolTexts.NARROW))
        else JsonObject(full + (RESULT to JsonObject(full.result() - "wholeIndex")))
        // Long lines are cut first, as get_source cuts them; then rows, the page going on after the last row kept.
        val lines = McpAnswers.fitLines(scoped, ROWS)
        return fitResultList(args, lines, ROWS, nextAfter)
    }

    private fun getSource(args: Arguments): JsonElement {
        args.string("key")?.let { return entitySource(args, it) }
        args.string("name")?.let { return entitySource(args, codeByName(it)) }
        val path = args.requiredString("path")
        val line = args.requiredInt("line")
        if (line < 1) throw InvalidQueryException("line must be at least 1")
        val endLine = args.int("end_line")
        if (endLine != null && endLine < line) throw InvalidQueryException("end_line must not be before line")
        // A range is read as asked: no lines around it unless context is given, so going on from nextLine repeats none.
        val context = args.size("context", 0..McpLimits.SOURCE_CONTEXT_MAX, if (endLine != null) 0 else McpLimits.SOURCE_CONTEXT_DEFAULT)
        return sourceLines(args, path, line, endLine, context)
    }

    /**
     * The key of the one routine, package, trigger or type [name] gives, as search_entities reads a name exactly (a spec
     * and its body are one); refused, with their keys, when it gives none or several.
     */
    private fun codeByName(name: String): String {
        val hits = index.searchEntities(name, exact = true, limit = 200).result.rows.filter { it.kind in CODE_KINDS }
        val own = hits.filter { !it.external }.ifEmpty { hits }
        val keys = own.groupBy { it.key.removeSuffix("@BODY") }.map { (spec, halves) -> halves.firstOrNull { it.key == spec }?.key ?: halves.first().key }
        return when (keys.size) {
            1 -> keys.single()
            0 -> throw ToolException("No routine, package, trigger or type is named $name; search_entities finds an entity by name.")
            else -> throw ToolException("$name names ${keys.size} routines; pass the key of one: ${keys.joinToString(", ")}")
        }
    }

    /**
     * The lines of the definition of the entity [key]: its body's when it has one (a routine's or a package's, where
     * its code is), else its only definition (for a table the sources create, its `CREATE` statement); from line when given (nextLine), within the definition. Every definition
     * is listed, the one read marked, so the spec is one call away.
     */
    private fun entitySource(args: Arguments, key: String): JsonElement {
        val definitions = index.codeDefinitions(key).result ?: throw unknownEntity(key)
        if (definitions.isEmpty()) {
            if (key.startsWith("forms:")) {
                throw ToolException("$key has no code lines: a Forms item, block or parameter is defined by the properties of its module " +
                    "(get_entity gives its declared type and properties, and the module's path).")
            }
            throw ToolException("$key has nothing in the indexed files: no definition and no CREATE statement. get_entity tells what it is.")
        }
        val shown = definitions.last()
        val from = args.int("line") ?: shown.span.startLine
        if (from !in shown.span.startLine..shown.span.endLine) {
            throw InvalidQueryException("line must be within the definition, lines ${shown.span.startLine} to ${shown.span.endLine}")
        }
        val to = args.int("end_line")?.coerceAtMost(shown.span.endLine) ?: shown.span.endLine
        if (to < from) throw InvalidQueryException("end_line must not be before line")
        val read = sourceLines(args, shown.path, from, to, args.size("context", 0..McpLimits.SOURCE_CONTEXT_MAX, 0)).jsonObject
        val listed = JsonArray(definitions.map { d ->
            JsonObject(buildMap {
                put("path", JsonPrimitive(d.path))
                put("line", JsonPrimitive(d.span.startLine))
                put("endLine", JsonPrimitive(d.span.endLine))
                (d.code?.unitKind ?: d.unitKind)?.let { put("unitKind", JsonPrimitive(it)) }
                if (d === shown) put("shown", JsonPrimitive(true))
            })
        })
        return read.withResult("definitions", listed)
    }

    /** Lines [line] to [endLine] (or [line]) of [path], [context] lines around, cut to fit, with nextLine when the range goes on. */
    private fun sourceLines(args: Arguments, path: String, line: Int, endLine: Int?, context: Int): JsonElement {
        val first = (line - context).coerceAtLeast(1)
        val wanted = (endLine ?: line) + context
        val last = minOf(wanted, first + McpLimits.SOURCE_LINES_MAX - 1)
        // One line past the last when the range goes on, to tell whether the file has more.
        val answer = index.source(path, first, 0, endLine = if (last < wanted) last + 1 else last)
        val snippet = answer.result
            ?: throw ToolException("Source not available for $path: the server has no sources folder, or the file is not there.")
        val more = snippet.lines.size > last - first + 1
        val shown = if (more) snippet.lines.dropLast(1) else snippet.lines
        val read = toolAnswer(if (more) answer.copy(result = snippet.copy(lines = shown)) else answer)
        val told = if (more) read.withResult(NEXT_LINE, JsonPrimitive(last + 1)) else read
        // The unit of each run of lines, once per run.
        val units = shown.lastOrNull()?.let { index.lineUnits(path, shown.first().line, it.line).result }.orEmpty()
        val united = if (units.isEmpty()) told else told.withResult(UNITS, McpAnswers.compact(ToolJson.encodeToJsonElement(units)))
        // Long lines are cut first; then lines, the range going on after the last line kept, its units with it.
        return fitResultList(args, McpAnswers.fitSource(united), LINES) { a, lines ->
            val end = lines.last().jsonObject.getValue("line").jsonPrimitive.int
            val kept = a.withResult(NEXT_LINE, JsonPrimitive(end + 1))
            val runs = a.result()[UNITS]?.jsonArray ?: return@fitResultList kept
            kept.withResult(UNITS, JsonArray(runs.filter { it.jsonObject.getValue("line").jsonPrimitive.int <= end }.map { run ->
                val fields = run.jsonObject
                if (fields.getValue("endLine").jsonPrimitive.int > end) JsonObject(fields + ("endLine" to JsonPrimitive(end))) else run
            }))
        }
    }

    private fun JsonObject.result() = getValue(RESULT).jsonObject

    private fun JsonObject.withResult(name: String, value: JsonElement) =
        JsonObject(this + (RESULT to JsonObject(result() + (name to value))))

    /**
     * [answer] with the result's [list] cut to fit [args]'s [budget], at least one item; [afterCut] tells where a cut page
     * goes on (see [nextAfter] and [nextOffset]).
     */
    private fun fitResultList(
        args: Arguments,
        answer: JsonObject,
        list: String,
        afterCut: (JsonObject, JsonArray) -> JsonObject = { it, _ -> it }
    ) =
        McpAnswers.fitList(
            answer,
            budget(args),
            { it.result().getValue(list).jsonArray },
            { a, items -> a.withResult(list, items) },
            afterCut
        )

    /** The next page of rows in id order starts right after the last row kept. */
    private val nextAfter: (JsonObject, JsonArray) -> JsonObject =
        { a, rows -> a.withResult(NEXT_AFTER, rows.last().jsonObject.getValue("id")) }

    /** The next page of a list in a fixed order starts at the first item not kept: the offset counts items. */
    private fun nextOffset(offset: Int): (JsonObject, JsonArray) -> JsonObject =
        { a, items -> a.withResult(NEXT_OFFSET, JsonPrimitive(offset + items.size)) }

    /** [row] with its `shown` place as `shownLine` and, in Forms code, `shownCode`. */
    private fun shownFlattened(row: JsonElement): JsonObject {
        val fields = row.jsonObject
        val shown = fields["shown"]?.jsonObject
        return JsonObject(
            fields - "shown" + listOfNotNull(
                shown?.get("line")?.let { "shownLine" to it },
                shown?.get("code")?.let { "shownCode" to it })
        )
    }

    /**
     * Every list of an entity answer cut to [limit] items; `truncated` gives the full size of each list that was cut,
     * so a package with hundreds of members stays one answer the agent can read. The bodies of a spec are kept whole:
     * where they are is what the answer is asked for, and there are few.
     */
    private fun truncateLists(answer: JsonObject, limit: Int): JsonObject {
        val result = answer.getValue(RESULT).jsonObject
        val cut = LinkedHashMap<String, Int>()
        val lists = result.mapValues { (name, value) ->
            if (value is JsonArray && value.size > limit && name != BODIES && name != USES_INCOMPLETE) {
                cut[name] = value.size
                JsonArray(value.take(limit))
            } else {
                value
            }
        }
        if (cut.isEmpty()) return answer
        return JsonObject(answer + (RESULT to JsonObject(lists + ("truncated" to JsonObject(cut.mapValues { JsonPrimitive(it.value) })))))
    }

    /**
     * Runs [body], the call of [tool], on the threads of [answers]; a refused request is an error result the agent can
     * act on, not a protocol error: `isError`, and the JSON `{"error": message}` ([ApiError], as `/api` writes its
     * errors), whatever refused it. The call is counted by how it ended: answered, refused for its arguments, refused
     * for another reason (an unknown entity or project, a query too long, an impact graph too large, an index of
     * another schema version, a server too busy to take it), or failed.
     */
    internal suspend fun call(tool: String, body: () -> JsonElement): CallToolResult = try {
        answers.run { answer(tool, body) }
    } catch (e: IndexBusyException) {
        metrics?.toolCall(tool, AtlasMetrics.ToolOutcome.REFUSED, 0L)
        refusal(e.message!!)
    }

    private fun answer(tool: String, body: () -> JsonElement): CallToolResult = run {
        val started = System.nanoTime()
        var outcome = AtlasMetrics.ToolOutcome.ERROR
        try {
            val answer = body()
            outcome = AtlasMetrics.ToolOutcome.OK
            if (metrics != null && cut(answer)) metrics.resultCut(tool)
            CallToolResult(content = listOf(TextContent(ToolJson.encodeToString(JsonElement.serializer(), answer))))
        } catch (e: ToolException) {
            outcome = AtlasMetrics.ToolOutcome.REFUSED
            refusal(e.message!!)
        } catch (e: InvalidQueryException) {
            outcome = AtlasMetrics.ToolOutcome.INVALID_ARGUMENTS
            refusal(e.message ?: "Invalid request")
        } catch (e: QueryTimeoutException) {
            outcome = AtlasMetrics.ToolOutcome.REFUSED
            refusal(e.message!!)
        } catch (e: GraphTooLargeException) {
            outcome = AtlasMetrics.ToolOutcome.REFUSED
            refusal("The graph has at least ${e.nodes} nodes, more than ${e.limit}: lower max_depth or narrow include")
        } catch (e: SchemaMismatchException) {
            outcome = AtlasMetrics.ToolOutcome.REFUSED
            refusal(e.message!!)
        } finally {
            metrics?.toolCall(tool, outcome, System.nanoTime() - started)
        }
    }

    /** Whether [answer] was cut to fit: its `cutForSize`, in its result or, for an answer without one, beside its list. */
    private fun cut(answer: JsonElement): Boolean {
        val fields = answer as? JsonObject ?: return false
        return "cutForSize" in fields || (fields[RESULT] as? JsonObject)?.containsKey("cutForSize") == true
    }

    private fun refusal(message: String) =
        CallToolResult(content = listOf(TextContent(ToolJson.encodeToString(ApiError.serializer(), ApiError(message)))), isError = true)

    companion object {
        /** The arguments of find_occurrences and group_occurrences that narrow the occurrences. */
        private val QUERY_FILTERS = listOf(
            "entity", "entity_kinds", "name", "schema", "external", "container", "container_name",
            "unit_kinds", "path", "paths", "roles", "statuses", "reasons", "origins", "statement_kinds", "value_kind", "value"
        )

        /** Every tool only reads the index. */
        val READ_ONLY =
            ToolAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false)

        /** The field of a spec's answer that lists its bodies. */
        private const val BODIES = "bodies"

        /** The field that says why an entity's recorded uses may be incomplete; a cut would hide a reason. */
        private const val USES_INCOMPLETE = "usesIncomplete"

        // The fields of an answer the tools read, cut or add.
        private const val RESULT = "result"
        private const val ROWS = "rows"
        private const val GROUPS = "groups"
        private const val NOT_COMPARED = "notCompared"
        private const val NODES = "nodes"
        private const val NEXT_AFTER = "nextAfter"
        private const val NEXT_OFFSET = "nextOffset"
        private const val NEXT_LINE = "nextLine"
        private const val LINES = "lines"
        private const val UNITS = "units"
        private const val TABLES = "tables"
        private const val REFERENCED_BY = "referencedBy"
        private const val CAPPED = "capped"

        private val VALUE_ENTITY_KINDS = setOf("PARAMETER", "COLUMN")

        /** The value kinds that carry a value: find_value_sites needs one for them. */
        private val VALUE_TEXT_KINDS = setOf("STRING", "NUMBER", "BOOLEAN", "NAME", "FIELD")
    }
}

/** The kinds get_source finds by name: those that are code. */
private val CODE_KINDS = setOf("PROCEDURE", "FUNCTION", "PACKAGE", "TRIGGER", "TYPE", "FORMS_TRIGGER", "FORMS_PROGRAM_UNIT")

/** The fields of a table's key that its `tables` entry gives once, not each row. */
private val KEY_FIELDS = setOf("name", "kind", "columns")
