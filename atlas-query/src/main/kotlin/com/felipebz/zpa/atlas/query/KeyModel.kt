//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query


import kotlinx.serialization.Serializable

/**
 * A primary, unique or foreign key the dictionary gives: its [owner] and [name], [kind] (`PRIMARY_KEY`, `UNIQUE`,
 * `FOREIGN_KEY`), the relation it is on ([table] `OWNER.TABLE`, [relation] its entity, null when the index has none:
 * the dictionary did not read it), its [columns] in key order, whether it is [enabled]. A foreign key also has its
 * [deleteRule] (`NO ACTION`, `CASCADE`, `SET NULL`), [referencedName] (`OWNER.NAME`) and the key it [references], null
 * when the dictionary did not give that key; a referenced key's own [references] is null. A column at position i of a
 * foreign key references the column at position i of the referenced key.
 */
@Serializable
data class TableKey(
    val owner: String,
    val name: String,
    val kind: String,
    val table: String,
    val relation: EntitySummary?,
    val columns: List<KeyColumn>,
    val enabled: Boolean,
    val deleteRule: String?,
    val referencedName: String?,
    val references: TableKey?
)

/** A column of a key: its dictionary [name], and its entity, null when the index has none. */
@Serializable
data class KeyColumn(val name: String, val column: EntitySummary?)

/**
 * A foreign key that references a key of the entity asked about: its [owner] and [name], the relation it is on ([table]
 * `OWNER.TABLE`, [relation] its entity, null when the index has none), its [columns] in key order, whether it is
 * [enabled], its [deleteRule], and the key it [references] (`OWNER.NAME`). Listed by `find_referencing_keys`, also its
 * [level] (1 for a key of the entity asked about, 2 for a key of a level 1 table, and so on) and the [childKeys], the
 * primary and unique keys of its table that hold its columns (empty when none does); null elsewhere.
 */
@Serializable
data class ReferencingKey(
    val owner: String,
    val name: String,
    val table: String,
    val relation: EntitySummary?,
    val columns: List<ReferencingColumn>,
    val enabled: Boolean,
    val deleteRule: String?,
    val references: String,
    val level: Int? = null,
    val childKeys: List<ChildKey>? = null
)

/**
 * A primary or unique key of a referencing foreign key's table that holds its columns: [name] (`OWNER.NAME`), [kind]
 * (`PRIMARY_KEY`, `UNIQUE`), its [columns] in key order, and [holds]: `ALL` when every column of the foreign key is in
 * it, `PART` when only some are, those listed in [inside]. Only keys the dictionary declares: a unique index without a
 * constraint is none.
 */
@Serializable
data class ChildKey(val name: String, val kind: String, val columns: List<String>, val holds: String, val inside: List<String>? = null)

/**
 * A column of a referencing foreign key: its [name], its entity, the column it [references] (by name), at the same
 * position of the referenced key, and its [type] as the index knows it (null when it does not).
 */
@Serializable
data class ReferencingColumn(val name: String, val column: EntitySummary?, val references: String?, val type: ColumnSize? = null)

/**
 * A page of the foreign keys referencing the keys of a relation or a column ([EntityDetail.referencedBy]), by level,
 * then table and name: [total] of them over every level, [rows] from [offset], [nextOffset] the offset of the next page
 * (null on the last), and [incomplete] as [EntityDetail.referencedByIncomplete]. [tables] tells once each table of the
 * rows that is an entity, whatever the number of its foreign keys on the page.
 */
@Serializable
data class ReferencingKeyPage(
    val total: Int,
    val offset: Int,
    val rows: List<ReferencingKey>,
    val nextOffset: Int?,
    val incomplete: List<String>?,
    val tables: List<ReferencingTable> = emptyList()
)

/**
 * A table of referencing foreign keys ([ReferencingKey.relation]): the [triggerEvents] the index knows on it and its
 * uses by role ([byRole]), as [EntityDetail.triggerEvents] and [UsageSummary.byRole] give them.
 */
@Serializable
data class ReferencingTable(val relation: EntitySummary, val triggerEvents: List<TriggerEvent>, val byRole: List<Count>)
