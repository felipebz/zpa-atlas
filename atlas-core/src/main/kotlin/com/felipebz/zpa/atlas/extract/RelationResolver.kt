//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.extract

import com.felipebz.zpa.api.project.ProjectExternalLookup
import com.felipebz.zpa.api.project.ProjectExternalRelation
import com.felipebz.zpa.api.project.ProjectIdentifier
import com.felipebz.zpa.api.project.ProjectSnapshot
import com.felipebz.zpa.atlas.dictionary.AtlasDictionary
import com.felipebz.zpa.atlas.dictionary.ColumnDatatypes
import com.felipebz.zpa.atlas.dictionary.DictionaryRelationKind
import com.felipebz.zpa.atlas.dictionary.DictionarySynonym
import com.felipebz.zpa.atlas.model.*

/** A relation name as written: `[schema.]name[@link]`, each part normalized. */
data class WrittenRelation(val schema: String?, val name: String, val link: String?) {
    /** `DUAL` or `SYS.DUAL` without a database link: no table, so the code that names it uses nothing. */
    val isDual: Boolean get() = link == null && name == "DUAL" && (schema == null || schema == "SYS")
}

data class ResolvedRelation(
    val entityKey: String,
    /** The schema of the relation entity, null when unknown. */
    val schema: String?,
    val status: Status,
    val reason: String?,
    /** The relation of the dictionary, or the table created in the sources, when the lookup found it. */
    val relation: ProjectExternalRelation?,
    /** The name is a synonym of the sources that reaches no relation: its entity is the synonym, which has no column. */
    val synonymOfNoRelation: Boolean = false
)

data class ResolvedColumn(val entityKey: String?, val status: Status, val reason: String?)

/** Entity precedence when several sources produce the same key: lower wins. */
object Precedence {
    const val DECLARED = 0
    const val SOURCE = 1
    const val DICTIONARY = 2
    const val MENTIONED = 3
}

/**
 * Resolves relation and column names as zpa reads them ([ProjectSnapshot.findRelation]): the dictionary's relation, else
 * the table created in the sources; nothing here is shared between files. An entity a result
 * refers to is added to [entities], except for dictionary relations: those are only recorded in [dictionaryRelations],
 * and the run adds their entities once, after the scan (the synonyms followed are recorded by [synonyms]).
 *
 * A name that is not a relation may be a synonym of a table or a view, followed to its final target in Oracle's order:
 * a synonym of the schema, then (only when the schema is complete, so that its own objects are known) a public
 * synonym. A synonym created in the sources comes first, even before a relation of the dictionary of the same owner
 * and name. The result, and every column read through it, is the target's. A synonym of anything else (a package) is
 * not a relation.
 */
class RelationResolver(
    private val dictionary: AtlasDictionary,
    private val snapshot: () -> ProjectSnapshot,
    private val synonyms: SynonymResolver,
    private val entities: MutableList<EntityFact>,
    private val relations: MutableList<RelationFact>
) {
    private val found = LinkedHashMap<String, ProjectExternalRelation>()

    /** The distinct relations this file resolved, of the dictionary or the sources, by entity key, in first-resolution order. */
    val dictionaryRelations: Collection<ProjectExternalRelation> get() = found.values

    fun resolve(written: WrittenRelation, unitSchema: String?): ResolvedRelation {
        if (written.link != null) {
            val key = "db:" + listOfNotNull(written.schema, written.name).joinToString(".") + "@" + written.link
            mentioned(key, EntityKind.UNKNOWN_RELATION, written.schema, written.name + "@" + written.link, null)
            return ResolvedRelation(key, written.schema, Status.EXTERNAL, "DB_LINK", null)
        }
        val schema = written.schema ?: unitSchema
        if (schema == null) {
            val key = dbKey(UNKNOWN_SCHEMA, written.name)
            mentioned(key, EntityKind.UNKNOWN_RELATION, null, written.name, null)
            return ResolvedRelation(key, null, Status.UNVERIFIED, "SCHEMA_UNKNOWN", null)
        }
        val lookup = findRelation(schema, written.name)
        // A synonym created in the sources hides the dictionary's relation of the same owner and name.
        val hidden = synonyms.writtenInSources(schema, written.name)
        if ((lookup.status != ProjectExternalLookup.Status.FOUND || hidden) && schema != AtlasDictionary.PUBLIC) {
            val publicAllowed = written.schema == null && lookup.status == ProjectExternalLookup.Status.RELATION_NOT_FOUND
            synonyms.follow(written.name, schema, SynonymResolver.RELATIONS, publicAllowed)?.let { return relation(it.owner, it.name) }
        }
        // A synonym of something that is not a relation: Oracle rejects the statement, as for a dictionary synonym.
        if (hidden) return notInDictionary(schema, written.name).copy(synonymOfNoRelation = true)
        return relation(schema, written.name, lookup)
    }

    /**
     * The relation a DDL statement names (`DROP TABLE`, `TRUNCATE TABLE`): Oracle does not follow a synonym there, so
     * neither does this. Null when the name is an object of another kind: a synonym created in the sources (it hides
     * the dictionary's relation of that name), a dictionary relation whose kind is not one of [kinds], or a name whose
     * `OBJECT_TYPE` is not one of [objectTypes]. Otherwise as [resolve] answers a relation.
     */
    fun resolveOwn(written: WrittenRelation, unitSchema: String?, kinds: Set<DictionaryRelationKind>, objectTypes: Set<String>): ResolvedRelation? {
        val schema = written.schema ?: unitSchema ?: return resolve(written, null)
        if (synonyms.writtenInSources(schema, written.name)) return null
        val lookup = findRelation(schema, written.name)
        if (lookup.status == ProjectExternalLookup.Status.FOUND) {
            if (dictionary.kindOf(lookup.relation.get()) !in kinds) return null
        } else if (dictionary.objectType(schema, written.name).let { it != null && it !in objectTypes }) {
            return null
        }
        return relation(schema, written.name, lookup)
    }

    private fun findRelation(schema: String, name: String): ProjectExternalLookup =
        snapshot().findRelation(identifier(schema), identifier(name), dictionary.metadata)

    private fun findColumn(relation: ProjectExternalRelation, column: String): ProjectExternalLookup =
        snapshot().findColumn(relation.schema, relation.name, identifier(column), dictionary.metadata)

    private fun relation(schema: String, name: String, lookup: ProjectExternalLookup = findRelation(schema, name)): ResolvedRelation {
        val key = dbKey(schema, name)
        return when (lookup.status) {
            ProjectExternalLookup.Status.FOUND -> {
                val relation = lookup.relation.get()
                addDictionaryRelation(relation)
                ResolvedRelation(dictionaryKey(relation), schema, Status.RESOLVED, null, relation)
            }
            ProjectExternalLookup.Status.RELATION_NOT_FOUND -> notInDictionary(schema, name)
            else -> {
                mentioned(key, EntityKind.UNKNOWN_RELATION, schema, name, null)
                ResolvedRelation(key, schema, Status.UNVERIFIED, null, null)
            }
        }
    }

    private fun notInDictionary(schema: String, name: String): ResolvedRelation {
        val key = dbKey(schema, name)
        mentioned(key, EntityKind.UNKNOWN_RELATION, schema, name, null)
        return ResolvedRelation(key, schema, Status.UNRESOLVED, "NOT_IN_DICTIONARY", null)
    }

    fun resolveColumn(relation: ResolvedRelation, column: String): ResolvedColumn {
        val key = relation.entityKey + "." + column
        val dictionaryRelation = relation.relation
        if (dictionaryRelation == null) {
            // A synonym holds no column: the read stays as unresolved as its relation, with no entity.
            if (relation.synonymOfNoRelation) return ResolvedColumn(null, Status.UNRESOLVED, "RELATION_UNRESOLVED")
            mentioned(key, EntityKind.COLUMN, relation.schema, column, relation.entityKey)
            return when (relation.status) {
                Status.EXTERNAL -> ResolvedColumn(key, Status.EXTERNAL, relation.reason)
                // A column of a relation the dictionary lacks is as unresolved as the relation (not an edge).
                Status.UNRESOLVED -> ResolvedColumn(key, Status.UNRESOLVED, "RELATION_UNRESOLVED")
                else -> ResolvedColumn(key, Status.UNVERIFIED, relation.reason)
            }
        }
        val lookup = findColumn(dictionaryRelation, column)
        return when (lookup.status) {
            ProjectExternalLookup.Status.FOUND -> ResolvedColumn(relation.entityKey + "." + lookup.column.get().name.exact(), Status.RESOLVED, null)
            ProjectExternalLookup.Status.COLUMN_NOT_FOUND -> {
                mentioned(key, EntityKind.COLUMN, relation.schema, column, relation.entityKey)
                ResolvedColumn(key, Status.UNRESOLVED, "NOT_IN_DICTIONARY")
            }
            else -> {
                mentioned(key, EntityKind.COLUMN, relation.schema, column, relation.entityKey)
                ResolvedColumn(key, Status.UNVERIFIED, null)
            }
        }
    }

    /**
     * Whether the dictionary relation of [relation] has [column]: true or false when the dictionary can tell (a
     * relation with complete columns), null otherwise (no dictionary relation, partial columns, a hidden `SYS_`
     * name). Adds no entity.
     */
    fun hasColumn(relation: ResolvedRelation, column: String): Boolean? {
        val dictionaryRelation = relation.relation ?: return null
        return when (findColumn(dictionaryRelation, column).status) {
            ProjectExternalLookup.Status.FOUND -> true
            ProjectExternalLookup.Status.COLUMN_NOT_FOUND -> false
            else -> null
        }
    }

    /** Records a relation the file refers to, of the dictionary or the sources; its entities are emitted once per run. */
    fun addDictionaryRelation(relation: ProjectExternalRelation) {
        found.putIfAbsent(dictionaryKey(relation), relation)
    }

    private fun mentioned(key: String, kind: EntityKind, schema: String?, name: String, parentKey: String?) {
        entities += EntityFact(key, kind, schema, name, parentKey, key.removePrefix("db:"), external = true, precedence = Precedence.MENTIONED)
        if (parentKey != null) relations += RelationFact(parentKey, RelationKind.CONTAINS, key)
    }

    companion object {
        /** A source spelling already normalized: quoted so that it is taken exactly. */
        fun identifier(normalized: String): ProjectIdentifier = ProjectIdentifier.fromSource("\"" + normalized + "\"")

        fun dictionaryKey(relation: ProjectExternalRelation): String =
            dbKey(relation.schema.exact(), relation.name.exact())

        /** The entities a synonym target is looked up in: by key, and the standalone subprograms by `db:OWNER.NAME`. */
        class SynonymTargets(entities: Collection<EntityFact>) {
            private val keys = HashSet<String>(entities.size * 2)
            private val standalone = HashMap<String, String>()

            init {
                for (entity in entities) {
                    keys += entity.key
                    if (entity.parentKey == null && (entity.kind == EntityKind.FUNCTION || entity.kind == EntityKind.PROCEDURE)) {
                        val paren = entity.key.indexOf('(')
                        if (paren > 0) standalone.merge(entity.key.substring(0, paren), entity.key) { a, b -> if (a < b) a else b }
                    }
                }
            }

            fun find(base: String): String? = if (base in keys) base else standalone[base]
        }

        /**
         * The synonym entity (schema `PUBLIC` for a public one) and its `SYNONYM_FOR` relation to the next hop. The hop is
         * the entity of [known] named `OWNER.NAME`, else the standalone function or procedure of that name (its key
         * carries the signature; the smallest key when several are declared), else `db:OWNER.NAME`: an entity the files
         * mention, or none, in which case the relation is left out when written.
         */
        fun addDictionarySynonym(synonym: DictionarySynonym, entities: MutableList<EntityFact>, relations: MutableList<RelationFact>, known: SynonymTargets = SynonymTargets(entities)) {
            val entity = synonymEntity(synonym)
            entities += entity
            val base = dbKey(synonym.targetOwner, synonym.targetName)
            val target = known.find(base) ?: base
            relations += RelationFact(entity.key, RelationKind.SYNONYM_FOR, target)
        }

        /** The entity of a dictionary synonym: `db:OWNER.NAME`, owner `PUBLIC` for a public one. */
        fun synonymEntity(synonym: DictionarySynonym): EntityFact = synonymEntity(synonym.owner, synonym.name, Precedence.DICTIONARY)

        /** The entity of the synonym [owner].[name], whether the dictionary or the sources give it: one key for both. */
        fun synonymEntity(owner: String, name: String, precedence: Int): EntityFact {
            val key = dbKey(owner, name)
            return EntityFact(key, EntityKind.SYNONYM, owner, name, null, "$owner.$name", external = false, precedence = precedence)
        }

        /**
         * The relation entity with all its columns (`CONTAINS`), and each column's datatype ([ColumnDatatypes]) with
         * ` NOT NULL` when the dictionary says so, as its declared text. A table created in the sources
         * ([Precedence.SOURCE]) has its columns' datatypes as its `CREATE TABLE` writes them, recorded by its file.
         */
        fun addDictionaryRelation(
            dictionary: AtlasDictionary, relation: ProjectExternalRelation, entities: MutableList<EntityFact>, relations: MutableList<RelationFact>,
            declaredTexts: MutableList<DeclaredTextFact>, precedence: Int = Precedence.DICTIONARY
        ) {
            val schema = relation.schema.exact()
            val name = relation.name.exact()
            val key = dictionaryKey(relation)
            entities += EntityFact(key, dictionary.kindOf(relation).entityKind, schema, name, null, "$schema.$name", external = false, precedence = precedence)
            for (column in relation.columns) {
                val columnName = column.name.exact()
                val columnKey = "$key.$columnName"
                entities += EntityFact(columnKey, EntityKind.COLUMN, schema, columnName, key, "$schema.$name.$columnName", external = false, precedence = precedence)
                relations += RelationFact(key, RelationKind.CONTAINS, columnKey)
                if (precedence == Precedence.DICTIONARY) column.datatype.ifPresent { datatype ->
                    val notNull = if (dictionary.isNotNull(schema, name, columnName)) " NOT NULL" else ""
                    declaredTexts += DeclaredTextFact(columnKey, ColumnDatatypes.text(datatype) + notNull, null, false)
                }
            }
        }
    }
}
