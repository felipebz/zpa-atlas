//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import kotlinx.serialization.Serializable

/**
 * The uses [AtlasIndex.dependencies] counts: those with any of these [roles] (every use when empty), of entities of
 * these [kinds] (every entity when empty; a use no entity was decided for has no kind, so it is then left out), in the
 * files [paths] keeps.
 */
data class DependencyFilter(
    val roles: Set<String> = emptySet(),
    val kinds: Set<String> = emptySet(),
    val paths: PathFilter = PathFilter()
)

/**
 * What [entity] uses: the entities outside it that its code names, a page of [rows] by count. [container] is the
 * entity its code is in (a routine's body, else [entity] itself): the occurrences behind a row are those inside it,
 * its contents included, of a decided status, whose entity is the row's or one its row's entity contains. [total]
 * counts the rows, [uses] every use counted (the undecided ones too), [byStatus] and [byOrigin] those uses, [byKind]
 * the entities listed, rows and members. A dynamic statement whose text was read whole is not counted: what its text
 * uses is in the rows. [undecided] holds the uses no entity was decided for, and those `UNRESOLVED`, `AMBIGUOUS` or
 * `DYNAMIC` that the index gave an entity standing for the name, by status; [builtIns] the uses of Oracle's built-ins,
 * supplied packages and types that the sources do not declare (reason `ORACLE_BUILT_IN`), which are not rows even when an
 * entity stands for them. [usesIncomplete] names the entities of [entity] whose recorded uses may be incomplete, and
 * why: the names their code hides are not counted either.
 */
@Serializable
data class DependencyPage(
    val entity: EntitySummary,
    val container: EntitySummary,
    val rows: List<UsedEntity>,
    val total: Int,
    val uses: Long,
    val byKind: List<Count>,
    val byStatus: List<Count>,
    val byOrigin: List<Count>,
    val undecided: List<UndecidedUses>,
    val builtIns: BuiltInUses?,
    val offset: Int,
    val nextOffset: Int?,
    val usesIncomplete: List<UsesGap>? = null
)

/**
 * An entity used: [count] uses, its own and its [members]', [roles] counting the uses with each role; only uses of a decided status (not `UNRESOLVED`, `AMBIGUOUS` or
 * `DYNAMIC`) are rows. The members are
 * the entities it contains that are used, at any depth: the columns of a table or view, the members of a package or
 * type, the program units of a Forms library; a package or type that holds the asked entity lists none, its members
 * being rows of their own. [statuses] and
 * [origins] count only the uses whose status is not `RESOLVED` and whose origin is not `STATIC` (`DYNAMIC_LITERAL`: read from the
 * text of dynamic SQL).
 */
@Serializable
data class UsedEntity(
    val entity: EntitySummary,
    val count: Long,
    val roles: List<Count>,
    val statuses: List<Count> = emptyList(),
    val origins: List<Count> = emptyList(),
    val members: List<UsedEntity> = emptyList()
)

/**
 * The [count] uses of one [status] that no entity was decided for, by [reasons], and the first [names] as written, the
 * most used first, of [nameCount] in all.
 */
@Serializable
data class UndecidedUses(val status: String, val count: Long, val reasons: List<Count>, val names: List<UndecidedName>, val nameCount: Int)

/** The [count] uses of Oracle's built-ins, supplied packages and types, and the first [names] as written, of [nameCount]. */
@Serializable
data class BuiltInUses(val count: Long, val names: List<UndecidedName>, val nameCount: Int)

/**
 * A name as [written] that no entity was decided for, [count] times, by [roles] and, when not `STATIC`, [origins]; an
 * `AMBIGUOUS` one has the first of its [candidates].
 */
@Serializable
data class UndecidedName(
    val written: String,
    val count: Long,
    val roles: List<Count>,
    val origins: List<Count> = emptyList(),
    val candidates: List<EntitySummary> = emptyList()
)
