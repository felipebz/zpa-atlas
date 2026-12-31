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
import com.felipebz.zpa.atlas.extract.sha256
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
     * Where column values are read into PL/SQL, now that every target, type and cursor of every file is known. What only
     * the following uses (the entity kinds, the declared shapes by key) is let go once it returns, before the index is
     * written.
     *
     * The direct places and the record fields of a file are those an earlier run left in [facts] while the keys they were
     * decided by say the same ([FilePlaces]), and are decided and left there otherwise. What goes through routines
     * is followed whole every time: most files are linked by calls.
     */
    fun of(
        facts: StoredFacts, globalEntities: List<EntityFact>, resolved: Map<String, ProjectExternalRelation>, dictionary: AtlasDictionary,
        lengthSemantics: String
    ): Result {
        val said = Said(globalEntities)
        facts.forEachOutline(said::add)
        val relationColumns = resolved.mapValues { (key, relation) -> relation.rowFields.sortedBy { it.position.asInt }.map { "$key.${it.name.exact()}" } }
        val dictionaryTexts = HashMap<String, String>()
        for ((key, relation) in resolved) for (column in relation.columns) column.datatype.ifPresent {
            dictionaryTexts["$key.${column.name.exact()}"] = ColumnDatatypes.text(it)
        }
        val types = PlaceTypes(said.declarations, said.kinds, relationColumns, dictionaryTexts)
        val lengths = PlaceLengths(said.declaring, types, dictionary.lengthSemantics, lengthSemantics)
        val direct = DirectPlaces(types, lengths)
        val decided = decided(facts, direct, types.answers(lengths.declaredIn))
        val places = HashMap<String, List<ColumnPlaceFact>>()
        val placesLeftOut = HashMap<String, Map<String, Int>>()
        for ((path, own) in decided) {
            if (own.places.isNotEmpty()) places[path] = own.places
            if (own.leftOut.isNotEmpty()) placesLeftOut[path] = own.leftOut
        }
        // Through routines, across files: the targets inside them of the columns passed to their IN parameters, and what
        // comes back out of them through RETURN and OUT parameters to their callers.
        val flow = RoutineFlow(types, direct, said.routines)
        for ((path, passed) in said.arguments) flow.addCalls(path, passed)
        val (followed, followedLeftOut) = flow.result(places)
        for ((path, found) in followed) places[path] = places[path].orEmpty() + found
        for ((path, counts) in followedLeftOut) placesLeftOut[path] = TreeMap(placesLeftOut[path].orEmpty()).apply { counts.forEach { (k, v) -> merge(k, v, Int::plus) } }
        return Result(places, placesLeftOut, facts::valueFields, said.modules) { path ->
            sha256(encoded { string(decided.getValue(path).checksum); places(followed[path].orEmpty()); counts(placesLeftOut[path].orEmpty()) })
        }
    }

    /** What the files say together, gathered file by file ([add]) after the entities of the whole run. */
    private class Said(globalEntities: List<EntityFact>) {
        val kinds = HashMap<String, EntityKind>()
        val modules = HashSet<String>()
        val declarations = PlaceTypes.Declarations()
        val declaring = PlaceLengths.Declaring()
        val routines = RoutineFlow.Routines()

        /** The `INTO`s that pass values into routines and out of them, by file. */
        val arguments = ArrayList<Pair<String, List<IntoFact>>>()

        init {
            for (entity in globalEntities) kinds.putIfAbsent(entity.key, entity.kind)
        }

        fun add(file: FileOutline) {
            for (entity in file.entities) kinds.putIfAbsent(entity.key, entity.kind)
            modules += FormsReferences.moduleKeys(file.entities)
            declarations.add(file)
            declaring.add(file)
            routines.add(file)
            if (file.arguments.isNotEmpty()) arguments += file.path to file.arguments
        }
    }

    /** The places of each file by its own facts, by path: those of an earlier run where [answers] are the same, and new ones elsewhere. */
    private fun decided(facts: StoredFacts, direct: DirectPlaces, answers: KeyAnswers): Map<String, FilePlaces> {
        val paths = facts.paths
        val before: List<Optional<FilePlaces>> = paths.parallelStream().map { Optional.ofNullable(facts.placesBefore(it)) }.toList()
        val known = answers.of(before.map { it.map(FilePlaces::lookups).orElse(NO_LOOKUPS) })
        return paths.indices.toList().parallelStream().map { index ->
            before[index].filter { it.answers == known[index] }.orElseGet { decide(facts, paths[index], direct, answers) }
        }.toList().let { all -> paths.indices.associateTo(LinkedHashMap()) { paths[it] to all[it] } }
    }

    private fun decide(facts: StoredFacts, path: String, all: DirectPlaces, answers: KeyAnswers): FilePlaces {
        val file = facts.get(path)
        val lookups = Lookups()
        val direct = all.telling(lookups)
        val fields = valueFields(file, direct)
        val (found, expressions) = direct.of(file)
        val counts = TreeMap(file.placesLeftOut)
        expressions.forEach { (shape, count) -> counts.merge(shape, count, Int::plus) }
        val (keys, answer) = answers.of(lookups.keys)
        val encoded = FilePlaces.encode(found, counts, fields, keys, answer)
        facts.putPlaces(path, encoded)
        return FilePlaces.decode(encoded)
    }

    private fun valueFields(file: FileFacts, direct: DirectPlaces): Map<ValueAt, ValueField> {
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
                entity != null && direct.kindOf(entity) !in RECORD_HOLDERS -> ValueField(null)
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

    /** The places by file path, what is not followed, by file path and shape, and what the files' values name. */
    class Result(
        val places: Map<String, List<ColumnPlaceFact>>,
        val placesLeftOut: Map<String, Map<String, Int>>,
        /** The record fields the values of a file name, with the columns of row records' fields, by value: read when asked. */
        val valueFields: (path: String) -> Map<ValueAt, ValueField>,
        /** The Forms modules of the run, by key. */
        val modules: Set<String>,
        /** A checksum of what the rest says of a file, its modules aside. */
        val checksum: (path: String) -> String
    )

    private val NO_LOOKUPS = LongArray(0)

    /** Why a record written whole has no field: the record is not known (in a dynamic text, or a name the index does not bind). */
    private const val RECORD_NOT_KNOWN = "RECORD_NOT_KNOWN"

    /** The kinds of entity whose value may be a record whose field the code names. */
    private val RECORD_HOLDERS = setOf(
        EntityKind.LOCAL_VARIABLE, EntityKind.LOCAL_CONSTANT, EntityKind.PACKAGE_VARIABLE, EntityKind.PACKAGE_CONSTANT, EntityKind.PARAMETER,
        EntityKind.RECORD_FIELD, EntityKind.ATTRIBUTE
    )
}
