//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.query.PlaceVerdicts
import com.felipebz.zpa.atlas.server.McpAnswers.compact
import com.felipebz.zpa.atlas.server.McpAnswers.compactObject
import kotlinx.serialization.json.*

/**
 * The shape and the size of a tool answer. An answer is the JSON of the `/api` result made compact for an agent:
 * signatures make keys long, and a key repeated in every argument of a call row grows with the square of the parameter
 * count. Then a cap keeps the answer within what an agent reads at once, whatever the signatures.
 */
internal object McpAnswers {
    /** The longest answer by default, in characters: about 20,000 tokens of JSON, under the 25,000 Claude Code accepts. */
    const val MAX_CHARS = 60_000

    /** The longest JSON string of a source line; a longer line is cut. */
    const val SOURCE_LINE_MAX = 500

    /** The JSON of a tool answer: the `/api` model, a null field left out to save the agent's context. */
    val ToolJson = Json { explicitNulls = false; encodeDefaults = true }

    /**
     * [answer] as a tool gives it, before any cut for size: its JSON made compact by [compact], without the run stamp
     * the page shows in its banner. Nothing in it changes an agent's next call: a changed file is told per row
     * (stale), and the atlas version is in serverInfo.
     */
    inline fun <reified T> toolAnswer(answer: T): JsonObject = JsonObject(compact(ToolJson.encodeToJsonElement(answer)).jsonObject - "run")

    /**
     * [element] made smaller for an agent, every part kept or rebuilt from the rest:
     * - an entity's `display` is left out where it is its key without `db:` or `forms:`, its `name` where its key ends
     *   with it (after a dot or a slash, before a parameter list and `@BODY`), and `external` where false;
     * - in the items of a list (rows, groups, columns), false flags and empty lists are left out;
     * - in a row with a `container` (else a `routine`), an entity inside it is given by kind and name alone: its key is
     *   the container's key, a dot and its name, its display likewise; a `code`, `shownCode` or `callCode` whose unit is
     *   that container has its line alone;
     * - a type whose length, unit and scale its datatype writes is that datatype alone;
     * - a list of counts, each a value and its count, is an object of each value's count;
     * - each call argument's `parameter` is reduced to its name: a row's `entity` is the subprogram called, so its key
     *   plus `.` plus the name is the parameter's key; where it is not, the argument also carries `parameterKey`.
     */
    fun compact(element: JsonElement): JsonElement = compact(element, null, false)

    /** The entity a row's other entities may be inside: its key and display. */
    private class Scope(val key: String, val display: String)

    private fun compact(element: JsonElement, scope: Scope?, inItem: Boolean): JsonElement = when (element) {
        is JsonArray -> countMap(element) ?: JsonArray(element.map { compact(it, scope, true) })
        is JsonObject -> typeText(element) ?: compactObject(element, scope, inItem)
        else -> element
    }

    /** What [compactObject] reads of an object: its key, display and name as an entity, and whether it is one. */
    private class Shape(value: JsonObject, outer: Scope?) {
        val key = (value["key"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val display = (value["display"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val name = (value["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val entity = key != null && value["kind"] is JsonPrimitive
        val inside = entity && outer != null && name != null && key == "${outer.key}.$name"
        val outerDisplay = outer?.display
    }

    private fun compactObject(value: JsonObject, outer: Scope?, inItem: Boolean): JsonObject {
        val shape = Shape(value, outer)
        val rowEntity = (value["entity"] as? JsonObject)?.get("key")?.jsonPrimitive?.content
        val scopeField = if (inItem) listOf("container", "routine").firstOrNull { (value[it] as? JsonObject)?.get("key") is JsonPrimitive } else null
        val scope = scopeField?.let { scopeOf(value.getValue(it).jsonObject) }
        val inner = scope ?: outer
        val out = LinkedHashMap<String, JsonElement>()
        for ((field, element) in value) {
            val kept = when {
                shape.entity && entityLeavesOut(shape, field, element) -> null
                field == "arguments" && element is JsonArray -> JsonArray(element.map { argument(it.jsonObject, rowEntity, inner) })
                field in CODE_FIELDS && element is JsonObject && element["key"]?.jsonPrimitive?.content == inner?.key -> JsonObject(element - "key")
                field == scopeField -> compact(element, outer, inItem)
                else -> compact(element, inner, inItem)
            }
            if (kept != null && !(inItem && isEmptyOrFalse(kept))) out[field] = kept
        }
        return JsonObject(out)
    }

    private fun scopeOf(entity: JsonObject): Scope {
        val key = entity.getValue("key").jsonPrimitive.content
        return Scope(key, entity["display"]?.jsonPrimitive?.content ?: key.removePrefix("db:"))
    }

    /** Whether an entity ([shape]) leaves its [field] out: what its key, its container or a false flag already says. */
    private fun entityLeavesOut(shape: Shape, field: String, element: JsonElement): Boolean {
        val key = shape.key ?: return false
        return when (field) {
            "key" -> shape.inside
            "display" -> shape.display == bare(key) || shape.inside && shape.display == "${shape.outerDisplay}.${shape.name}"
            "name" -> !shape.inside && shape.name != null && endsWithName(key, shape.name)
            "external" -> element == JsonPrimitive(false)
            else -> false
        }
    }

    private fun isEmptyOrFalse(element: JsonElement) = element == JsonPrimitive(false) || element is JsonArray && element.isEmpty()

    private val CODE_FIELDS = setOf("code", "shownCode", "callCode")

    /** A list of counts (`[{"value": "READ", "count": 3}]`) as an object of each value's count (`{"READ": 3}`). */
    private fun countMap(list: JsonArray): JsonObject? {
        if (list.isEmpty()) return null
        val counts = LinkedHashMap<String, JsonElement>()
        for (item in list) {
            val count = item as? JsonObject ?: return null
            if (count.size != 2) return null
            val value = (count["value"] as? JsonPrimitive)?.takeIf { it.isString } ?: return null
            counts[value.content] = count["count"] as? JsonPrimitive ?: return null
        }
        return JsonObject(counts).takeIf { it.size == list.size }
    }

    /** [key] without its `db:` or `forms:`. */
    private fun bare(key: String) = key.removePrefix("db:").removePrefix("forms:")

    /** Whether [key] ends with [name], after a dot or a slash, but for a parameter list and `@BODY` after it. */
    private fun endsWithName(key: String, name: String): Boolean {
        val end = key.removeSuffix("@BODY").let { k -> if (k.endsWith(")")) k.substringBefore("(") else k }
        return end.endsWith(".$name") || end.endsWith("/$name")
    }
    private val TYPE_FIELDS = setOf("datatype", "length", "unit", "scale")

    /** A column type ([com.felipebz.zpa.atlas.query.ColumnSize]) as its datatype alone, when the datatype writes its length, unit and scale. */
    private fun typeText(value: JsonObject): JsonPrimitive? {
        val datatype = (value["datatype"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (!TYPE_FIELDS.containsAll(value.keys)) return null
        val written = PlaceVerdicts.size(datatype, "BYTE")?.takeIf { it.unitWritten } ?: return null
        fun int(field: String) = value[field]?.jsonPrimitive?.intOrNull
        val same = written.length == int("length") && written.unit == value["unit"]?.jsonPrimitive?.contentOrNull &&
            (written.scale ?: 0) == (int("scale") ?: 0)
        return if (same) JsonPrimitive(datatype) else null
    }

    private fun argument(argument: JsonObject, called: String?, scope: Scope?): JsonObject {
        val out = LinkedHashMap<String, JsonElement>()
        for ((name, field) in argument) {
            val parameter = field as? JsonObject
            if (name == "parameter" && parameter != null) {
                val parameterName = parameter.getValue("name")
                out[name] = parameterName
                val parameterKey = parameter.getValue("key").jsonPrimitive.content
                if (called == null || parameterKey != "$called.${parameterName.jsonPrimitive.content}") out["parameterKey"] = JsonPrimitive(parameterKey)
            } else {
                val kept = compact(field, scope, true)
                if (!isEmptyOrFalse(kept)) out[name] = kept
            }
        }
        return JsonObject(out)
    }

    /**
     * [answer] with [list] (read and replaced by [get] and [put]) cut to its first items that keep the whole answer
     * within [maxChars], at least one. A cut answer gets `cutForSize` ([mark], in its result by default): the items
     * kept and the items the list had. Row ids count at their longest ([measured]). [afterCut] adjusts the answer for the
     * items kept (a page's `nextAfter`).
     */
    fun fitList(
        answer: JsonObject,
        maxChars: Int,
        get: (JsonObject) -> JsonArray,
        put: (JsonObject, JsonArray) -> JsonObject,
        afterCut: (JsonObject, JsonArray) -> JsonObject = { it, _ -> it },
        mark: (JsonObject, JsonObject) -> JsonObject = ::markCut
    ): JsonObject {
        if (measured(answer) <= maxChars) return answer
        val items = get(answer)
        val marker = cutMarker(items.size, items.size)
        var budget = maxChars - measured(put(answer, JsonArray(emptyList()))) - length(marker) - ",\"cutForSize\":".length
        var kept = 0
        for (item in items) {
            budget -= measured(item) + (if (kept > 0) 1 else 0)
            if (budget < 0 && kept > 0) break
            kept++
        }
        if (kept == items.size) return answer
        val keptItems = JsonArray(items.take(kept))
        return mark(afterCut(put(answer, keptItems), keptItems), cutMarker(kept, items.size))
    }

    private fun cutMarker(kept: Int, of: Int) = JsonObject(mapOf("kept" to JsonPrimitive(kept), "of" to JsonPrimitive(of)))

    /** [answer] with the fields of [marker] in its result's `cutForSize`, beside those a cut before put there. */
    fun markCut(answer: JsonObject, marker: JsonObject): JsonObject {
        val result = answer.getValue("result").jsonObject
        val cut = result["cutForSize"]?.jsonObject.orEmpty()
        return JsonObject(answer + ("result" to JsonObject(result + ("cutForSize" to JsonObject(cut + marker)))))
    }

    /** [snippet]'s lines with each text cut so its JSON string is at most [SOURCE_LINE_MAX] characters; `cutForSize` counts them. */
    fun fitSource(snippet: JsonObject): JsonObject = fitLines(snippet, "lines")

    /** The `text` of each item of the result's [list] cut as [fitSource] cuts a line. */
    fun fitLines(snippet: JsonObject, list: String): JsonObject {
        val result = snippet.getValue("result").jsonObject
        var cut = 0
        val lines = JsonArray(result.getValue(list).jsonArray.map { line ->
            val text = line.jsonObject.getValue("text").jsonPrimitive.content
            if (length(JsonPrimitive(text)) <= SOURCE_LINE_MAX) return@map line
            cut++
            var end = minOf(text.length, SOURCE_LINE_MAX)
            while (length(JsonPrimitive(text.take(end) + "…")) > SOURCE_LINE_MAX) end -= maxOf(1, end / 10)
            JsonObject(line.jsonObject + ("text" to JsonPrimitive(text.take(end) + "…")))
        })
        if (cut == 0) return snippet
        return markCut(JsonObject(snippet + ("result" to JsonObject(result + (list to lines)))), JsonObject(mapOf("lines" to JsonPrimitive(cut))))
    }

    /**
     * The length of [element] with every row id at its longest: the ids an incremental run keeps are not a full run's,
     * and the digits they have must not decide where an answer is cut.
     */
    private fun measured(element: JsonElement): Int {
        val text = ToolJson.encodeToString(JsonElement.serializer(), element)
        return text.length + ROW_ID.findAll(text).sumOf { ROW_ID_DIGITS - it.groupValues[1].length }
    }

    /** A row id in an answer's JSON; in a string, its quotes would be escaped. */
    private val ROW_ID = Regex("\"(?:id|occurrence|nextAfter)\":(\\d+)")

    /** The digits of 2^53, which the ids of an index stay below. */
    private const val ROW_ID_DIGITS = 16

    fun length(element: JsonElement) = ToolJson.encodeToString(JsonElement.serializer(), element).length
}
