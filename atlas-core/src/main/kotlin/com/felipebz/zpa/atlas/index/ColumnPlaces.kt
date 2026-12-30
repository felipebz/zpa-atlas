//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.api.project.ProjectExternalRelation
import com.felipebz.zpa.atlas.dictionary.AtlasDictionary
import com.felipebz.zpa.atlas.dictionary.ColumnDatatypes
import com.felipebz.zpa.atlas.extract.FormsReferences
import com.felipebz.zpa.atlas.extract.exact
import com.felipebz.zpa.atlas.model.*
import java.util.*

/**
 * The places column values are read into ([ColumnPlaceFact]), decided once every file is scanned, since a target, its
 * type, an anchor or a cursor may be declared in another file: those of each file's own statements ([DirectPlaces]),
 * then those a value reaches through routines ([RoutineFlow]). A place's class ([PlaceClass], whose rules it follows)
 * comes from the target's type followed to where it ends ([PlaceTypes]); a character length written without a unit
 * counts in the unit the declaring unit was compiled with ([PlaceLengths]).
 */
internal object ColumnPlaces {
    /**
     * Where column values are read into PL/SQL, now that every target, type and cursor of every file is known: the places
     * by file path, what is not followed, by file path and shape, and the record fields values name, with the columns
     * of row records' fields, by file path and value ([ValueAt]). What only the following uses (the entity kinds, the
     * declared shapes by key) is let go once it returns, before the index is written.
     *
     * Reading a file's facts back is most of the time this takes, so they are read twice only: once to gather what the
     * files declare, once to decide what each reads.
     */
    fun of(
        facts: FactsSource, globalEntities: List<EntityFact>, resolved: Map<String, ProjectExternalRelation>, dictionary: AtlasDictionary,
        lengthSemantics: String
    ): Result {
        val kinds = HashMap<String, EntityKind>()
        for (entity in globalEntities) kinds.putIfAbsent(entity.key, entity.kind)
        val modules = HashSet<String>()
        val declarations = PlaceTypes.Declarations()
        val declaring = PlaceLengths.Declaring()
        val routines = RoutineFlow.Routines()
        facts.forEach { file ->
            for (entity in file.entities) kinds.putIfAbsent(entity.key, entity.kind)
            modules += FormsReferences.moduleKeys(file)
            declarations.add(file)
            declaring.add(file)
            routines.add(file)
        }
        val relationColumns = resolved.mapValues { (key, relation) -> relation.rowFields.sortedBy { it.position.asInt }.map { "$key.${it.name.exact()}" } }
        val dictionaryTexts = HashMap<String, String>()
        for ((key, relation) in resolved) for (column in relation.columns) column.datatype.ifPresent {
            dictionaryTexts["$key.${column.name.exact()}"] = ColumnDatatypes.text(it)
        }
        val types = PlaceTypes(declarations, kinds, relationColumns, dictionaryTexts)
        val direct = DirectPlaces(types, PlaceLengths(declaring, types, dictionary.lengthSemantics, lengthSemantics))
        val flow = RoutineFlow(types, direct, routines)
        val places = HashMap<String, List<ColumnPlaceFact>>()
        val placesLeftOut = HashMap<String, Map<String, Int>>()
        val valueFields = HashMap<String, Map<ValueAt, ValueField>>()
        facts.forEach { file ->
            val decided = valueFields(file, direct, kinds)
            if (decided.isNotEmpty()) valueFields[file.path] = decided
            val (found, expressions) = direct.of(file)
            if (found.isNotEmpty()) places[file.path] = found
            val counts = TreeMap(file.placesLeftOut)
            expressions.forEach { (shape, count) -> counts.merge(shape, count, Int::plus) }
            if (counts.isNotEmpty()) placesLeftOut[file.path] = counts
            flow.addCalls(file)
        }
        // Through routines, across files: the targets inside them of the columns passed to their IN parameters, and what
        // comes back out of them through RETURN and OUT parameters to their callers.
        val (followed, followedLeftOut) = flow.result(places)
        for ((path, found) in followed) places[path] = places[path].orEmpty() + found
        for ((path, counts) in followedLeftOut) placesLeftOut[path] = TreeMap(placesLeftOut[path].orEmpty()).apply { counts.forEach { (k, v) -> merge(k, v, Int::plus) } }
        return Result(places, placesLeftOut, valueFields, modules)
    }

    private fun valueFields(file: FileFacts, direct: DirectPlaces, kinds: Map<String, EntityKind>): Map<ValueAt, ValueField> {
        val decided = HashMap<ValueAt, ValueField>()
        fun decide(span: SourceSpan, name: ValueName?) {
            val position = name?.position
            if (position != null) {
                decided[ValueAt(span, position)] = name.row?.takeIf { it.entityKey != null || it.local != null }?.let { direct.positionField(it, position) }
                    ?: ValueField(null, reason = RECORD_NOT_KNOWN)
                return
            }
            val field = name?.field ?: return
            val entity = name.entityKey
            decided[ValueAt(span)] = when {
                entity != null && kinds[entity] !in RECORD_HOLDERS -> ValueField(null)
                name.row != null -> direct.fieldColumn(name.row, field)
                else -> ValueField(field)
            }
        }
        for (occurrence in file.occurrences) {
            for (argument in occurrence.arguments) decide(argument.span, argument.name)
            for (written in occurrence.writtenValues) decide(written.span, written.name)
        }
        return decided
    }

    data class Result(
        val places: Map<String, List<ColumnPlaceFact>>,
        val placesLeftOut: Map<String, Map<String, Int>>,
        val valueFields: Map<String, Map<ValueAt, ValueField>>,
        /** The Forms modules of the run, by key. */
        val modules: Set<String>
    )

    /** Why a record written whole has no field: the record is not known (in a dynamic text, or a name the index does not bind). */
    private const val RECORD_NOT_KNOWN = "RECORD_NOT_KNOWN"

    /** The kinds of entity whose value may be a record whose field the code names. */
    private val RECORD_HOLDERS = setOf(
        EntityKind.LOCAL_VARIABLE, EntityKind.LOCAL_CONSTANT, EntityKind.PACKAGE_VARIABLE, EntityKind.PACKAGE_CONSTANT, EntityKind.PARAMETER,
        EntityKind.RECORD_FIELD, EntityKind.ATTRIBUTE
    )
}
