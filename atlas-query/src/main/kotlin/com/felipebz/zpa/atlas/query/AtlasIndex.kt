//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

import java.nio.file.Path
import java.sql.Connection
import java.time.Duration

/**
 * Read-only queries over one index file. No connection is kept: each call opens a read-only connection and closes it,
 * so the indexer can replace the file between requests (on Windows a move fails while the file is open).
 *
 * @param sourcesRoot the folder the indexed paths are relative to, or null when sources are not available
 * @param queryTimeout how long an occurrence query may run before it is interrupted ([QueryTimeoutException])
 * @param colorer what colors a file's text for [file]; null when the server colors none
 * @param moduleTexts what rebuilds a Forms module's text from its file; null when the server reads none
 * @param observer told of every open of the file; null when nothing watches
 */
class AtlasIndex(
    val database: Path,
    val sourcesRoot: Path?,
    private val queryTimeout: Duration = DEFAULT_QUERY_TIMEOUT,
    /** The most nodes [impactView] answers. */
    private val maxViewNodes: Int = MAX_VIEW_NODES,
    private val colorer: CodeColorer? = null,
    private val moduleTexts: ModuleTexts? = null,
    private val observer: IndexObserver? = null
) {
    /** The colors of the whole texts colored last, for every request: a text is colored once while it stays. */
    private val colorCache = ColorCache()

    /**
     * The run summary last read, with the run it was read from. Its counts scan every occurrence, a second or more on
     * a large index, and they cannot change while the file holds the same run: `index` writes a new file, with a new
     * stamp, on every run.
     */
    @Volatile
    private var summary: Answer<RunSummary>? = null

    /** The run of the index and its counts; read again only when the file holds another run than the last read. */
    fun run(): Answer<RunSummary> = read { connection, stamp ->
        summary?.takeIf { it.run == stamp }?.result ?: runSummary(connection).also { summary = Answer(stamp, it) }
    }

    /** [topPackages] last read, with the run it was read from: like the summary, it scans every occurrence. */
    @Volatile
    private var packages: Answer<List<PackageUses>>? = null

    /** The indexed files whose path holds [text], ignoring case, those whose name starts with it first; at most [limit]. */
    fun files(text: String, limit: Int): Answer<List<FileParse>> = read { connection, _ -> findFiles(connection, text, limit) }

    /**
     * The project's own packages most used from outside (uses of the package and its members from other units and from
     * scripts in no unit, not from the package's own spec or body), at most [TOP_PACKAGES], each with its member of most
     * uses from outside; read again only when the file holds another run than the last read.
     */
    fun topPackages(): Answer<List<PackageUses>> = read { connection, stamp ->
        packages?.takeIf { it.run == stamp }?.result ?: topPackages(connection, TOP_PACKAGES).also { packages = Answer(stamp, it) }
    }

    /** [coverage] last read, with the run it was read from: it counts the unresolved occurrences of the whole index. */
    @Volatile
    private var coverage: Answer<IndexCoverage>? = null

    /**
     * What the index does not cover ([IndexCoverage]): the files that did not parse cleanly, the coverage notes by kind,
     * the occurrences by status and the unresolved ones by reason; read again only when the file holds another run.
     */
    fun coverage(): Answer<IndexCoverage> {
        val summary = run().result
        return read { connection, stamp ->
            coverage?.takeIf { it.run == stamp }?.result
                ?: CoverageReader(connection).index(summary.occurrencesByStatus, summary.parseProblemTotal).also { coverage = Answer(stamp, it) }
        }
    }

    /** The coverage notes of [kind], by file (the notes of the whole index first): [limit] from [offset], with their count. */
    fun coverageNotes(kind: String, offset: Int = 0, limit: Int = 50): Answer<CoverageNotePage> {
        if (limit !in 1..500) throw InvalidQueryException(LIMIT_UP_TO_500)
        checkOffset(offset)
        return read { connection, _ -> CoverageReader(connection).notes(kind, offset, limit) }
    }

    /**
     * What may be a use of the entity [key] that the index did not tie to it ([EntityCoverage]): the unresolved
     * occurrences of its name, and the lines that name it where the index tied no name; null when no entity has [key].
     */
    fun entityCoverage(key: String): Answer<EntityCoverage?> = read(timed = true) { connection, _ -> CoverageReader(connection).entity(key) }

    /** The run stamp alone: the index opens and has the schema version this module reads. Cheap, for a health check. */
    fun stamp(): RunStamp = read { _, stamp -> stamp }.run

    /**
     * Without a dot, [q] is a case-insensitive prefix of the entity name. With a dot, the last segment is a name
     * prefix and the segments before it name the parent chain (the leftmost may be the schema); when nothing
     * matches, [q] is a case-insensitive substring of the display. With [exact], only the entities named as asked (the
     * name, the last segment, or the display). Exact name matches first, a database entity before a Forms one, then
     * declared before external, then by name and by display, both ignoring case (`_` before the letters), then by key:
     * [limit] hits from [offset], with the count of every match.
     */
    fun searchEntities(
        q: String, kind: String? = null, includeExternal: Boolean = true, limit: Int = 50, offset: Int = 0, exact: Boolean = false
    ): Answer<SearchPage> {
        if (q.isBlank()) throw InvalidQueryException("The search text must not be empty")
        if (limit !in 1..200) throw InvalidQueryException("limit must be between 1 and 200")
        checkOffset(offset)
        if (kind != null && kind !in ENTITY_KINDS) throw InvalidQueryException("Unknown entity kind: $kind")
        val text = q.trim()
        val segments = text.split('.')
        return read { connection, _ -> EntityReader(connection).searchEntities(text, segments, SearchFilter(kind, includeExternal, exact), offset, limit) }
    }

    fun entity(key: String): Answer<EntityDetail?> = read { connection, _ -> EntityReader(connection).entity(key) }

    /** Where the code of [key] is ([EntityReader.codeDefinitions]): its definitions and its other half's, the spec first; null for an unknown key. */
    fun codeDefinitions(key: String): Answer<List<Location>?> = read { connection, _ -> EntityReader(connection).codeDefinitions(key) }

    /**
     * A page of the foreign keys that reference the dictionary keys of [key] (a relation's keys, or those a column is a
     * column of), [depth] levels deep (1 to [REFERENCING_DEPTH_MAX]: a level goes on from a table whose own primary or
     * unique key holds the columns that carry [key]'s, see [EntityReader]), by level then table and name: [limit] of
     * them from [offset], each column with the column it references, each row with the keys of its table that hold its
     * columns. Null when there is no such entity.
     */
    fun referencingKeys(key: String, offset: Int = 0, limit: Int = 100, depth: Int = 1): Answer<ReferencingKeyPage?> {
        checkOffset(offset)
        if (limit !in 1..500) throw InvalidQueryException(LIMIT_UP_TO_500)
        if (depth !in 1..REFERENCING_DEPTH_MAX) throw InvalidQueryException("depth must be between 1 and $REFERENCING_DEPTH_MAX")
        return read { connection, _ -> EntityReader(connection).referencingKeys(key, offset, limit, depth) }
    }

    /**
     * The places the value of the column [key] is read into in PL/SQL ([ColumnPlace]), its own and those of the view
     * columns computed from it, each with its [Verdict] against the size [filter] asks for, those [filter] lists grouped
     * by routine: [limit] groups from [offset]. Null when there is no such entity.
     */
    fun columnPlaceGroups(key: String, filter: PlaceFilter = PlaceFilter(), offset: Int = 0, limit: Int = 15): Answer<PlaceGroupsPage?> {
        checkPage(filter, offset, limit)
        return read { connection, _ ->
            val page = PlaceReader(connection).groups(key, filter, offset, limit) ?: return@read null
            // Each row's line of code, every file read once for the page.
            val texts = SourceReader(connection, sourcesRoot, moduleTexts, colorCache).placeLines(page.groups.flatMap { g -> g.rows.mapNotNull { it.shown } }.toSet(), colorer)
            page.copy(groups = page.groups.map { g -> g.copy(rows = g.rows.map { row -> row.copy(shown = row.shown?.let { texts[it] ?: it }) }) })
        }
    }

    /**
     * The columns written with the value of the column [key] ([WrittenColumnsReader]), [hops] links away at most (1 to
     * 3), [limit] rows (1 to 1000) from [offset], each against the size [size] (the column's when null); a column of
     * [growing] (keys of the columns that grow with it) follows. With [countAll], every row is found, and
     * [WrittenColumnsPage.total] counts them. Null when there is no such entity.
     */
    fun writtenColumns(
        key: String, size: Int? = null, hops: Int = 1, offset: Int = 0, limit: Int = 100, growing: Set<String> = emptySet(), countAll: Boolean = false
    ): Answer<WrittenColumnsPage?> {
        if (size != null && size < 1) throw InvalidQueryException("size must be at least 1")
        if (hops !in 1..3) throw InvalidQueryException("hops must be between 1 and 3")
        checkOffset(offset)
        if (limit !in 1..1000) throw InvalidQueryException("limit must be between 1 and 1000")
        return read { connection, stamp ->
            writtenColumnsReader(connection, stamp).read(key, size, hops, offset, limit, growing, countAll)
        }
    }

    /**
     * The columns [writtenColumns] lists for the same arguments, every one of them, counted by [dimensions]
     * ([WrittenDimension], one or two); [limit] groups from [offset]. Null when there is no such entity.
     */
    fun writtenColumnGroups(
        key: String, size: Int? = null, hops: Int = 1, growing: Set<String> = emptySet(), dimensions: List<WrittenDimension>, offset: Int = 0, limit: Int = 100
    ): Answer<WrittenColumnGroupsPage?> {
        if (size != null && size < 1) throw InvalidQueryException("size must be at least 1")
        if (hops !in 1..3) throw InvalidQueryException("hops must be between 1 and 3")
        checkOffset(offset)
        checkGroups(dimensions, limit)
        return read { connection, stamp ->
            writtenColumnsReader(connection, stamp).groups(key, size, hops, growing, dimensions, offset, limit)
        }
    }

    /**
     * The columns that must grow with the column [key] to the size [size] (the column's when null), as [GrowSetReader]
     * builds them. Null when there is no such entity.
     */
    fun growSet(key: String, size: Int? = null): Answer<GrowSet?> {
        if (size != null && size < 1) throw InvalidQueryException("size must be at least 1")
        return read(timed = true) { connection, stamp ->
            GrowSetReader(connection, writtenColumnsReader(connection, stamp)).read(key, size)
        }
    }

    /**
     * The columns whose value lands in the column or PL/SQL target [key] ([SourceColumnsReader]), in its [field] alone for
     * a record: the links of [writtenColumns] read backward, [hops] away at most (1 to 3), [limit] rows (1 to 1000) from
     * [offset], and what else lands there, counted. Null when there is no such entity; an entity of a kind no value is
     * written to is refused.
     */
    fun sourceColumns(key: String, field: String? = null, hops: Int = 1, offset: Int = 0, limit: Int = 100): Answer<SourceColumnsPage?> {
        if (hops !in 1..3) throw InvalidQueryException("hops must be between 1 and 3")
        checkOffset(offset)
        if (limit !in 1..1000) throw InvalidQueryException("limit must be between 1 and 1000")
        return read(timed = true) { connection, stamp -> SourceColumnsReader(connection, writtenColumnsReader(connection, stamp)).read(key, field, hops, offset, limit) }
    }

    /**
     * The columns [sourceColumns] lists for the same arguments, every one of them, counted by [dimensions]
     * ([WrittenDimension], one or two); [limit] groups from [offset]. Null when there is no such entity.
     */
    fun sourceColumnGroups(
        key: String, field: String? = null, hops: Int = 1, dimensions: List<WrittenDimension>, offset: Int = 0, limit: Int = 100
    ): Answer<SourceColumnGroupsPage?> {
        if (hops !in 1..3) throw InvalidQueryException("hops must be between 1 and 3")
        checkOffset(offset)
        checkGroups(dimensions, limit)
        return read(timed = true) { connection, stamp -> SourceColumnsReader(connection, writtenColumnsReader(connection, stamp)).groups(key, field, hops, dimensions, offset, limit) }
    }

    private fun writtenColumnsReader(connection: Connection, stamp: RunStamp) = WrittenColumnsReader(connection) {
        argumentReach?.takeIf { it.run == stamp }?.result ?: WrittenColumnsReader.argumentReach(connection).also { argumentReach = Answer(stamp, it) }
    }

    /** [WrittenColumnsReader.argumentReach] last read, with the run it was read from: it scans every argument of the index. */
    @Volatile
    private var argumentReach: Answer<Map<Long, Int>>? = null

    /** As [columnPlaceGroups], as rows: by verdict, then by file and line, [limit] from [offset]. */
    fun columnPlaces(key: String, filter: PlaceFilter = PlaceFilter(), offset: Int = 0, limit: Int = 100): Answer<ColumnPlacePage?> {
        checkPage(filter, offset, limit)
        return read { connection, _ -> PlaceReader(connection).rows(key, filter, offset, limit) }
    }

    /**
     * The places [columnPlaces] lists for the same [filter], counted by [dimensions] ([PlaceDimension], one to three);
     * [limit] groups from [offset]. Null when there is no such entity.
     */
    fun columnPlaceCounts(key: String, filter: PlaceFilter = PlaceFilter(), dimensions: List<PlaceDimension>, offset: Int = 0, limit: Int = 100): Answer<PlaceCountsPage?> {
        checkPage(filter, offset, 1)
        checkGroups(dimensions, limit)
        return read { connection, _ -> PlaceReader(connection).grouped(key, filter, dimensions, offset, limit) }
    }

    /**
     * The statements that look the table or view [key] up by [columns] (its primary key when empty), one row per table
     * reference, with the verdict of a second row with the same values ([KeyLookupVerdicts]); [limit] rows from
     * [offset]. Null when there is no such entity.
     */
    fun keyLookups(key: String, columns: List<String> = emptyList(), filter: KeyLookupFilter = KeyLookupFilter(), offset: Int = 0, limit: Int = 100): Answer<KeyLookupPage?> {
        checkOffset(offset)
        if (limit !in 1..500) throw InvalidQueryException(LIMIT_UP_TO_500)
        return read(timed = true) { connection, _ -> KeyLookupReader(connection).page(key, columns, filter, offset, limit) }
    }

    /** The lookups [keyLookups] lists for the same arguments, counted by [dimensions]. Null when there is no such entity. */
    fun keyLookupGroups(
        key: String, columns: List<String> = emptyList(), filter: KeyLookupFilter = KeyLookupFilter(), dimensions: List<LookupDimension>,
        offset: Int = 0, limit: Int = 100
    ): Answer<GroupPage?> {
        checkOffset(offset)
        checkGroups(dimensions, limit)
        return read(timed = true) { connection, _ -> KeyLookupReader(connection).groups(key, columns, filter, dimensions, offset, limit) }
    }

    private fun checkOffset(offset: Int) {
        if (offset < 0) throw InvalidQueryException("offset must not be negative")
    }

    private fun checkPage(filter: PlaceFilter, offset: Int, limit: Int) {
        checkOffset(offset)
        if (limit !in 1..500) throw InvalidQueryException(LIMIT_UP_TO_500)
        if (filter.size != null && filter.size < 1) throw InvalidQueryException("size must be at least 1")
        if (filter.source != null && filter.source !in PLACE_SOURCES) throw InvalidQueryException("source must be one of ${PLACE_SOURCES.joinToString(", ")}")
    }

    /**
     * "Who uses" [key], as [filter] keeps it: occurrences of the entities in its scope (the entity itself, plus
     * `IMPLEMENTS` partners in either direction, plus transitive `CONTAINS` descendants, plus with [Scope.VIEWS]
     * transitively the view columns whose `VIEW_BASE` edges reach one of them and the views whose query reads a table,
     * view or object table among them), and with its candidates the `AMBIGUOUS` occurrences where one of them is a
     * candidate. What [Scope.VIEWS] adds gets no children: a join view's columns from another relation stay out. An occurrence hit
     * several ways reports one hit: a direct one before a candidate one, one not added by [Scope.VIEWS] before one
     * added by it ([OccurrenceRow.viaView]). Rows are in occurrence id order, which is source order. Facets count the
     * whole filtered set: roles under the status filter only, statuses under the role filter only. With [side], only
     * the rows on that side of [key] ([UsageSide]: in the units whose entity is [key], a package's or type's spec and
     * body, or elsewhere), and the facets count that side. With [sides], `bySide` counts both sides under the role and
     * status filters, and each row's [UnitRef.entity] names the program it is in. With [container], the page lists only
     * the rows in that container (`occurrence.container_entity_id`), as a group of [groupUsages] by `CONTAINER` holds
     * them; the total and the facets still count every row.
     */
    fun occurrences(
        key: String,
        filter: UsageFilter = UsageFilter(),
        after: Long? = null,
        limit: Int = 100,
        side: UsageSide? = null,
        sides: Boolean = false,
        container: UsageContainer? = null
    ): Answer<OccurrencePage?> {
        if (limit !in 1..500) throw InvalidQueryException(LIMIT_UP_TO_500)
        val roleFilter = usageRoles(filter.roles, filter.statuses)
        return read { connection, _ ->
            UsageReader(connection).occurrences(key, roleFilter, filter, side, sides, after, limit, container)
        }
    }

    /**
     * The rows [occurrences] lists for the same arguments, grouped and counted as [groupOccurrences] groups: `ROLE`
     * counts a row under each of its roles the role filter keeps, `ENTITY` is the matched entity (on a row through a
     * view, the view or view column). With [side], only the rows on that side, as [occurrences] keeps them. Null when
     * there is no such entity.
     */
    fun groupUsages(
        key: String,
        dimensions: List<GroupDimension>,
        filter: UsageFilter = UsageFilter(),
        limit: Int = 100,
        offset: Int = 0,
        side: UsageSide? = null
    ): Answer<GroupPage?> {
        checkGroups(dimensions, limit)
        checkOffset(offset)
        val roleFilter = usageRoles(filter.roles, filter.statuses)
        return read(timed = true) { connection, _ ->
            UsageReader(connection).groupUsages(key, roleFilter, filter, dimensions, offset, limit, side)
        }
    }

    /**
     * The transitive impact of [key]: who uses it, who uses those, and so on, breadth first, up to code nothing in the
     * index uses, as [options] says. The first hop is "who uses" as [occurrences] lists it, for the options' roles,
     * statuses and scopes, candidates included. From the second hop on, the walk follows the uses
     * that run a node, not those that only name it: calls of a routine or a type, SQL on a view or materialized view,
     * reading a cursor. A node is the container of a use (`occurrence.container_entity_id`), a spec and its bodies being
     * one node named by the spec; the entity and its spec or bodies are never nodes. A use Forms makes without code
     * (`FORMS_IMPLICIT`) has its block or item as container, so the block or item is the node, reached through a use
     * without a line. A view is followed as a whole: from
     * a column, every user of a view computed from it, not only the users of the view columns computed from that column.
     * With [ImpactOptions.followTriggers], a DML trigger is followed through the writes that fire it ([TriggerWrites]):
     * an INSERT, UPDATE, DELETE or MERGE of its table (a data block's that Forms runs without code included), directly, through a
     * synonym or through a view with one base, and with its
     * events (`UPDATE OF` columns included); the hop is not certain when the table or the event is not. A trigger no
     * such write fires is an entry point. Without it, and for system triggers, the walk stops at the trigger, as it does
     * at package-level code and code outside any container ([ImpactStop]).
     *
     * The whole graph is computed on each call, so [offset] pages in its order (depth, then key or path); [stop] keeps
     * only the nodes of one stop reason, while [ImpactGraph.levels] and [ImpactGraph.stops] count the whole graph. A
     * graph too large for the time limit ends with [QueryTimeoutException]. Null when there is no such entity.
     */
    fun impact(
        key: String,
        options: ImpactOptions = ImpactOptions(),
        stop: ImpactStop? = null,
        offset: Int = 0,
        limit: Int = 100
    ): Answer<ImpactGraph?> {
        checkOffset(offset)
        if (limit !in 1..500) throw InvalidQueryException(LIMIT_UP_TO_500)
        val roleFilter = checkImpact(options)
        return read(timed = true) { connection, _ ->
            ImpactReader(connection).impact(key, roleFilter, options, stop, offset, limit)
        }
    }

    /**
     * [impact] with every node of the graph in its order, without stop, offset or limit: for a caller that numbers the
     * nodes of the whole graph and pages them itself. The graph is computed once, and refused with
     * [GraphTooLargeException] as soon as its walk passes the node limit of [impactView].
     */
    fun impactGraph(key: String, options: ImpactOptions = ImpactOptions()): Answer<ImpactGraph?> {
        val roleFilter = checkImpact(options)
        return read(timed = true) { connection, _ ->
            ImpactReader(connection).impact(key, roleFilter, options, null, 0, Int.MAX_VALUE, nodeCap = maxViewNodes)
        }
    }

    /**
     * The whole impact graph of [key] in one compact answer ([ImpactView]), for a page that shows it at once: the graph
     * of [impactGraph] for [include], [maxDepth] and [followTriggers], computed once. A graph of more than
     * the index's node limit ([MAX_VIEW_NODES] by default) is refused with [GraphTooLargeException] as soon as the walk
     * passes it, so that one answer stays one a browser can hold and a refusal costs no more than the limit. Null when
     * there is no such entity.
     */
    fun impactView(
        key: String,
        include: List<Scope>? = null,
        maxDepth: Int = 10,
        followTriggers: Boolean = true
    ): Answer<ImpactView?> {
        val options = ImpactOptions(include = include, maxDepth = maxDepth, followTriggers = followTriggers)
        val roleFilter = checkImpact(options)
        return read(timed = true) { connection, _ ->
            ImpactReader(connection).impact(key, roleFilter, options, null, 0, Int.MAX_VALUE, nodeCap = maxViewNodes)
                ?.let { ImpactViewBuilder(connection).build(it, followTriggers) }
        }
    }

    /**
     * What the entity [key] uses: the entities outside it that its code names, the other way round from [occurrences].
     * Its code is that of the entity and its body (a routine's spec has none of its own), with everything they contain;
     * a use there of its own entities (itself, its spec or body, its members, locals and parameters) is left out, a use
     * no entity was decided for is counted in [DependencyPage.undecided]. A column is listed under its table or view, a
     * member under its package or type. Rows by count, [offset] and [limit] paging them; null when there is no such
     * entity.
     *
     * @throws InvalidQueryException for an entity that holds no code (a table, a column, a variable), which uses nothing
     */
    fun dependencies(key: String, filter: DependencyFilter = DependencyFilter(), offset: Int = 0, limit: Int = 100): Answer<DependencyPage?> {
        checkOffset(offset)
        if (limit !in 1..1000) throw InvalidQueryException("limit must be between 1 and 1000")
        filter.roles.firstOrNull { it !in ROLES }?.let { throw InvalidQueryException("Unknown role: $it") }
        filter.kinds.firstOrNull { it !in ENTITY_KINDS }?.let { throw InvalidQueryException("Unknown kind: $it") }
        return read(timed = true) { connection, _ -> DependencyReader(connection).dependencies(key, filter, offset, limit) }
    }

    /** The roles a usage filter keeps: [roles], else every usage role; an unknown role or status is an error. */
    private fun usageRoles(roles: Set<String>?, statuses: Set<String>?): Set<String> {
        roles?.firstOrNull { it !in ROLES }?.let { throw InvalidQueryException("Unknown role: $it") }
        statuses?.firstOrNull { it !in STATUSES }?.let { throw InvalidQueryException("Unknown status: $it") }
        return roles?.ifEmpty { null } ?: USAGE_ROLES
    }

    /** Checks [options] as every impact answer does; the roles of its first hop ([usageRoles]). */
    private fun checkImpact(options: ImpactOptions): Set<String> {
        if (options.maxDepth !in 1..50) throw InvalidQueryException("maxDepth must be between 1 and 50")
        options.include?.firstOrNull { it == Scope.SELF }?.let { throw InvalidQueryException("Unknown include: SELF") }
        return usageRoles(options.roles, options.statuses)
    }

    private fun checkGroups(dimensions: List<*>, limit: Int) {
        checkDimensions(dimensions)
        if (limit !in 1..1000) throw InvalidQueryException("limit must be between 1 and 1000")
    }

    /**
     * The values an entity receives: for a `PARAMETER`, the arguments bound to it (and, for a parameter of a body
     * subprogram, to the same-named parameter of its specification, where calls bind); for a `COLUMN`, the values its
     * writes write. Grouped by value kind and value, most frequent first; `BIND` and `EXPRESSION` are one group each, and
     * a `NAME` is grouped by what it names (the entity, the field, the column a row record's field stands for) as well as
     * by the name as written. Empty for any other kind; null when there is no such entity.
     */
    fun values(key: String, paths: PathFilter = PathFilter()): Answer<List<ValueGroup>?> = read { connection, _ -> UsageReader(connection).values(key, paths) }

    /**
     * What could give [key] a value that [values] and [valueSites] do not compare ([NotCompared]), in the files [paths]
     * keeps, through the same spec or body twins and views; null when there is no such entity.
     */
    fun notCompared(key: String, paths: PathFilter = PathFilter()): Answer<NotCompared?> = read { connection, _ -> UsageReader(connection).notCompared(key, paths) }

    /**
     * The calls or writes that give [key] the value [value] (of [valueKind]; ignored for `NULL`, `BIND`, `EXPRESSION` and
     * `DEFAULT`), and what it names, [name], as [values] groups them: a page of occurrences in source order, as "who uses"
     * rows. Only the values of that one group: a field of [name] left null is one the group does not have, so a name that
     * names nothing lists none of the values of the same name that name something. Null when there is no such entity.
     */
    fun valueSites(
        key: String, valueKind: String, value: String?, after: Long? = null, limit: Int = 100, name: NameGroup = NameGroup(),
        paths: PathFilter = PathFilter()
    ): Answer<OccurrencePage?> {
        if (limit !in 1..500) throw InvalidQueryException(LIMIT_UP_TO_500)
        if (valueKind !in VALUE_KINDS) throw InvalidQueryException("Unknown value kind: $valueKind")
        val anyValue = valueKind in VALUES_UNSHOWN
        if (!anyValue && value == null) throw InvalidQueryException("Missing parameter: value")
        val match = UsageReader.ValueMatch(valueKind, value, anyValue, name)
        return read { connection, _ -> UsageReader(connection).valueSites(key, match, after, limit, paths) }
    }

    /** The units lines [line] to [endLine] of [path] are in ([SourceReader.lineUnits]): empty for a file not indexed. */
    fun lineUnits(path: String, line: Int, endLine: Int): Answer<List<LineUnit>> =
        read { connection, _ -> SourceReader(connection, sourcesRoot, moduleTexts, colorCache).lineUnits(path, line, endLine) }

    /**
     * The lines of an indexed file from [line] to [endLine] (to [line] when null), [context] more on each side, at most
     * [SOURCE_LINES_MAX] in all; null when sources are not available (no root, or no file). With [colors], each line's
     * colored spans ([SourceSnippet.colors]); none when there is no colorer.
     *
     * @throws InvalidQueryException when [path] is not a file of the index or leaves the sources root
     */
    fun source(path: String, line: Int, context: Int = 3, colors: Boolean = false, endLine: Int? = null): Answer<SourceSnippet?> {
        if (line < 1) throw InvalidQueryException("line must be at least 1")
        if (context !in 0..50) throw InvalidQueryException("context must be between 0 and 50")
        if (endLine != null && endLine < line) throw InvalidQueryException("endLine must not be before line")
        val first = (line - context).coerceAtLeast(1)
        val last = (endLine ?: line) + context
        if (last - first + 1 > SOURCE_LINES_MAX) throw InvalidQueryException("At most $SOURCE_LINES_MAX lines at once")
        return read { connection, _ -> SourceReader(connection, sourcesRoot, moduleTexts, colorCache).source(path, first, last, colorer.takeIf { colors }) }
    }

    /**
     * The line each occurrence of [ids] starts on, as indexed (served or not, changed since or not), in the order of
     * [ids] (an id the index does not have is left out, and so is a use without a line, `FORMS_IMPLICIT`): what a page
     * of uses shows of every row with one request. With
     * [colors], each line's colored spans, as the text search colors its rows; none when there is no colorer.
     */
    fun occurrenceLines(ids: List<Long>, colors: Boolean = false): Answer<List<OccurrenceLine>> {
        if (ids.size > 500) throw InvalidQueryException("At most 500 ids")
        return read { connection, _ -> SourceReader(connection, sourcesRoot, moduleTexts, colorCache).occurrenceLines(ids.distinct(), colorer.takeIf { colors }) }
    }

    /**
     * The whole of an indexed file with its occurrences at their name spans and the objects it declares, or null when
     * sources are not available. A stale file has no occurrences and no objects: their lines would point at the wrong
     * text. With [colors], the text's colored spans, read now from the text served; none when there is no colorer or
     * it cannot read the text.
     *
     * @throws InvalidQueryException when [path] is not a file of the index or leaves the sources root
     */
    fun file(path: String, colors: Boolean = false): Answer<FileView?> =
        read { connection, _ -> SourceReader(connection, sourcesRoot, moduleTexts, colorCache).file(path, colorer.takeIf { colors }) }

    /**
     * The objects of the Forms module, block or item [key] as a tree, in the order of the module's file ([FormsTree]);
     * null when [key] is none of these.
     */
    fun formsTree(key: String): Answer<FormsTree?> = read { connection, _ -> FormsReader(connection).tree(key) }

    /**
     * The code page of the Forms module file [path] ([FormsFile]): the module's tree and one piece of its code, [key]
     * ([unitKind] telling a package's halves apart) or else the first in the tree's order, numbered from 1 with its
     * occurrences; with [colors], its colored spans. Null when [path] is not a Forms module, or its text cannot be read
     * (no sources).
     */
    fun formsFile(path: String, key: String? = null, unitKind: String? = null, colors: Boolean = false): Answer<FormsFile?> =
        read { connection, _ -> FormsReader(connection).file(path, key, unitKind, SourceReader(connection, sourcesRoot, moduleTexts, colorCache), colorer.takeIf { colors }) }

    /**
     * The lines of the indexed files that contain [text], a literal piece of text compared without case (`*` and every
     * other character stand for themselves), in file and line order. The text is the one the indexer decoded, whole
     * files with comments, strings and inactive conditional branches; one line at a time, so a text that spans a line
     * break is never found. [paths] (the files kept), [container] (a key) and [containerName] (a dotted
     * name) narrow it, a container with its contents; [TextPage.wholeIndex] says none was given. With [colors], each
     * row carries its line's colors ([TextHit.colors]); none when there is no colorer.
     *
     * @throws InvalidQueryException when [text] has fewer than three characters, which a trigram index cannot find
     */
    fun searchText(
        text: String,
        paths: PathFilter = PathFilter(),
        container: String? = null,
        containerName: String? = null,
        after: Long? = null,
        limit: Int = 100,
        colors: Boolean = false
    ): Answer<TextPage> {
        if (text.codePointCount(0, text.length) < MIN_TEXT) throw InvalidQueryException("The text must have at least $MIN_TEXT characters: the text index cannot find a shorter one")
        if (limit !in 1..500) throw InvalidQueryException(LIMIT_UP_TO_500)
        if (after != null && after < 0) throw InvalidQueryException("after must not be negative")
        if (containerName != null && containerName.split('.').size > OccurrenceQuerySql.MAX_SEGMENTS) {
            throw InvalidQueryException("containerName has more than ${OccurrenceQuerySql.MAX_SEGMENTS} segments")
        }
        return read(timed = true) { connection, _ ->
            TextSearchReader(connection, sourcesRoot, moduleTexts, colorCache).search(text, paths, container, containerName, after, limit, colorer.takeIf { colors })
        }
    }

    // ---- the occurrence query -----------------------------------------------------------------------------------

    /**
     * A page of the occurrences that [query] matches, in occurrence id order (source order), filtered and paged in SQL.
     * With [summary], [OccurrencePage.total] and the facets count the whole matching set; unlike "who uses", every
     * facet counts with every filter applied, its own included. Without it, total is -1 and the facets are empty:
     * [querySummary] gives them in a request of its own.
     */
    fun queryOccurrences(query: OccurrenceQuery, after: Long? = null, limit: Int = 100, summary: Boolean = true): Answer<OccurrencePage> {
        if (limit !in 1..500) throw InvalidQueryException(LIMIT_UP_TO_500)
        validate(query)
        return read(timed = true) { connection, _ -> OccurrenceQueryReader(connection).queryOccurrences(query, after, limit, summary) }
    }

    /** The number of occurrences [query] matches and its facets, as [queryOccurrences] with summary gives them. */
    fun querySummary(query: OccurrenceQuery): Answer<QuerySummary> {
        validate(query)
        return read(timed = true) { connection, _ -> OccurrenceQueryReader(connection).querySummary(query) }
    }

    /**
     * The occurrences [query] matches, grouped by one to three [dimensions] and counted; the first [limit] groups by
     * count, descending, then by their values. `ROLE` counts an occurrence once under each of its roles that passes the
     * roles filter; `VALUE` groups the matching value rows (an occurrence counts once in each of its values' groups,
     * `BIND` and `EXPRESSION` one group each). `ENTITY` is the matched entity: the candidate for an occurrence matched
     * through one, null for an occurrence without entity.
     */
    fun groupOccurrences(query: OccurrenceQuery, dimensions: List<GroupDimension>, limit: Int = 100, offset: Int = 0): Answer<GroupPage> {
        checkGroups(dimensions, limit)
        checkOffset(offset)
        validate(query)
        return read(timed = true) { connection, _ -> OccurrenceQueryReader(connection).groupOccurrences(query, dimensions, offset, limit) }
    }

    private fun <T> read(timed: Boolean = false, body: (Connection, RunStamp) -> T): Answer<T> = readIndex(database, queryTimeout, timed, observer, body)

    companion object {
        val DEFAULT_QUERY_TIMEOUT: Duration = Duration.ofSeconds(10)

        /** The index schema version this module reads; it must equal the writer's `SCHEMA_VERSION`. */
        const val SCHEMA_VERSION = 42

        /** How a place's value arrives ([ColumnPlace.source]), the values [PlaceFilter.source] takes. */
        val PLACE_SOURCES = listOf("SELECT_INTO", "FETCH", "RETURNING", "ASSIGNMENT", "IN_ARGUMENT", "OUT_ARGUMENT", "RETURNED", "BLOCK_QUERY")

        /** The fewest characters a text search takes: one trigram. */
        const val MIN_TEXT = 3

        private const val LIMIT_UP_TO_500 = "limit must be between 1 and 500"

        /** The most nodes [impactView] answers by default. */
        const val MAX_VIEW_NODES = 50_000

        /** The most packages [topPackages] answers: a home page panel. */
        const val TOP_PACKAGES = 6

        /**
         * The most levels [referencingKeys] follows. Every table is followed once, which already ends the walk; the cap
         * keeps an answer a key change can act on: past it, rows are mostly tables far from the change.
         */
        const val REFERENCING_DEPTH_MAX = 5

        /** The most lines [source] reads at once. */
        const val SOURCE_LINES_MAX = 1000

        /** Decodes an indexed file with the charset recorded for it (`source_file.encoding`); a leading BOM is dropped. */
        fun decode(bytes: ByteArray, encoding: String): String =
            String(bytes, java.nio.charset.Charset.forName(encoding)).let { if (it.startsWith('\uFEFF')) it.substring(1) else it }
    }
}
