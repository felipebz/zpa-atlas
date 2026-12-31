//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.atlas.dictionary.DictionarySynonym
import com.felipebz.zpa.atlas.model.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream


private const val MAX_STRING_BYTES = 1 shl 26
private const val BUFFER_BYTES = 1 shl 16

/** The bytes [write] writes. */
internal fun encoded(write: FactsOutput.() -> Unit): ByteArray {
    val bytes = ByteArrayOutputStream()
    FactsOutput(bytes).apply(write).flush()
    return bytes.toByteArray()
}

/**
 * What [read] reads of the whole of [bytes].
 *
 * @throws DamagedCacheException when they are not what [encoded] gives
 */
internal fun <T> decoded(bytes: ByteArray, read: FactsInput.() -> T): T = try {
    FactsInput(ByteArrayInputStream(bytes)).let { input -> input.read().also { input.end() } }
} catch (e: DamagedCacheException) {
    throw e
} catch (e: EOFException) {
    throw DamagedCacheException("it ends early", e)
} catch (e: IllegalArgumentException) {
    throw DamagedCacheException("it holds a value this build does not know: ${e.message}", e)
}

/**
 * Writes what the facts cache keeps to [stream], through a buffer of its own. Strings are written once and then referred
 * to by number; whole ints by their 7-bit groups ([count] those that are never negative, [int] the others zigzagged), so
 * that small ones take one byte.
 */
internal class FactsOutput(private val stream: OutputStream) {
    private val pool = HashMap<String, Int>()
    private val buffer = ByteArray(BUFFER_BYTES)
    private var position = 0

    fun global(global: CacheGlobal) {
        string(global.preparation)
        strings(global.schemas.sorted())
        strings(global.omitted.sorted())
        count(global.typeMembers.size)
        for ((key, type) in global.typeMembers.toSortedMap()) {
            string(key)
            string(type.members)
            nullable(type.supertype)
        }
        map(global.sourceRelations.toSortedMap())
        map(global.sourceSynonyms.toSortedMap())
    }

    fun plan(plan: FilePlan) {
        string(plan.path)
        string(plan.sha256)
        list(plan.declarations) { string(it.rendering); string(it.name); strings(it.references.sorted()) }
        string(plan.catalogDigest)
        nullable(plan.reader)
        list(plan.relations) { relation(it) }
        list(plan.synonyms) { synonym(it) }
        string(plan.factsChecksum)
        boolean(plan.failed)
    }

    private fun relation(it: RelationReference) {
        string(it.schema); string(it.name); string(it.key)
    }

    private fun synonym(it: DictionarySynonym) {
        string(it.owner); string(it.name); string(it.targetOwner); string(it.targetName); string(it.targetType)
    }

    fun flush() {
        stream.write(buffer, 0, position)
        position = 0
    }

    private fun room(bytes: Int) {
        if (position + bytes > buffer.size) flush()
    }

    fun byte(value: Int) {
        room(1)
        buffer[position++] = value.toByte()
    }

    fun boolean(value: Boolean) = byte(if (value) 1 else 0)

    fun count(value: Int) = long(value.toLong())

    fun int(value: Int) = long(((value shl 1) xor (value shr 31)).toLong() and 0xFFFFFFFFL)

    /** [value], never negative, by its 7-bit groups, the lowest first, each but the last with its high bit set. */
    fun long(value: Long) {
        room(10)
        var rest = value
        while (rest and 0x7FL.inv() != 0L) {
            buffer[position++] = ((rest and 0x7F) or 0x80).toByte()
            rest = rest ushr 7
        }
        buffer[position++] = rest.toByte()
    }

    fun bytes(value: ByteArray) {
        count(value.size)
        if (value.size > buffer.size) {
            flush()
            stream.write(value)
            return
        }
        room(value.size)
        System.arraycopy(value, 0, buffer, position, value.size)
        position += value.size
    }

    /** A string written before as its number plus one; a new one as 0 and its UTF-8 bytes. */
    fun string(value: String) {
        val known = pool[value]
        if (known != null) {
            count(known + 1)
            return
        }
        pool[value] = pool.size
        count(0)
        bytes(value.toByteArray(Charsets.UTF_8))
    }

    fun nullable(value: String?) {
        boolean(value != null)
        if (value != null) string(value)
    }

    fun nullableInt(value: Int?) {
        boolean(value != null)
        if (value != null) int(value)
    }

    fun strings(values: Collection<String>) {
        count(values.size)
        values.forEach { string(it) }
    }

    fun map(values: Map<String, String>) {
        count(values.size)
        values.forEach { (key, value) -> string(key); string(value) }
    }

    fun span(span: SourceSpan) {
        int(span.startLine)
        int(span.startCol)
        int(span.endLine)
        int(span.endCol)
    }

    fun <T> list(values: List<T>, write: (T) -> Unit) {
        count(values.size)
        values.forEach(write)
    }

    fun facts(facts: FileFacts) {
        string(facts.path)
        string(facts.sha256)
        long(facts.sizeBytes)
        string(facts.encoding)
        string(facts.parseStatus.name)
        string(facts.kind.name)
        int(facts.recoveredRegions)
        nullable(facts.compilationSchema)
        units(facts.units)
        list(facts.statements) {
            int(it.localId); int(it.unitIndex); nullable(it.containerKey); string(it.kind.name); span(it.span)
            string(it.normalizedHash)
        }
        list(facts.occurrences) { occurrence(it) }
        entities(facts.entities)
        relations(facts.relations)
        list(facts.coverage) { string(it.kind); string(it.message) }
        list(facts.dictionaryRelations) { relation(RelationReference.of(it)) }
        list(facts.dictionarySynonyms) { synonym(it) }
        triggerEvents(facts.triggerEvents)
        declaredTexts(facts.declaredTexts)
        list(facts.docComments) {
            string(it.entityKey); boolean(it.inBody); string(it.shape.name); int(it.line); string(it.text); boolean(it.textCut)
        }
        usesGaps(facts.usesGaps)
        membersGaps(facts.membersGaps)
        declaredShapes(facts.declaredShapes)
        intos(facts.intos)
        list(facts.placesLeftOut.entries.toList()) { string(it.key); int(it.value) }
        list(facts.formsObjects) {
            string(it.entityKey); nullableInt(it.codeFirstLine); nullableInt(it.codeLastLine); nullable(it.unitKind?.name)
            boolean(it.block != null)
            it.block?.let { block ->
                boolean(block.database); string(block.sourceType.name); string(block.sourceName); nullable(block.sourceKey)
                string(block.targetType.name); string(block.targetName); nullable(block.targetKey); boolean(block.queryAllowed)
                boolean(block.insertAllowed); boolean(block.updateAllowed); boolean(block.deleteAllowed); string(block.where)
                string(block.orderBy)
            }
            boolean(it.item != null)
            it.item?.let { item ->
                boolean(item.database); string(item.columnName); string(item.kind.name); boolean(item.insertAllowed)
                boolean(item.updateAllowed); nullable(item.columnKey); nullable(item.targetColumnKey)
            }
        }
        list(facts.formsUses) {
            string(it.containerKey); string(it.written); nullable(it.entityKey); strings(it.roles.map { role -> role.name }); string(it.status.name)
            nullable(it.reason)
        }
        list(facts.queryBlocks) {
            int(it.localId); int(it.statementLocalId); nullableInt(it.parentLocalId); string(it.role.name); nullable(it.rows?.name); span(it.span)
            nullable(it.caughtBy?.name)
        }
        list(facts.predicates) {
            int(it.blockLocalId); string(it.clause.name); int(it.columnOccurrence); nullableInt(it.sourceOccurrence); string(it.operator.name)
            boolean(it.negated); string(it.comparedWith.name); nullable(it.otherKey); boolean(it.underOr); strings(it.columnFunctions)
            boolean(it.otherFunction); boolean(it.optional)
        }
    }

    private fun units(facts: List<UnitFact>) =
        list(facts) { string(it.kind.name); string(it.name); nullable(it.entityKey); span(it.span); nullable(it.compilationSchema) }

    private fun entities(facts: List<EntityFact>) = list(facts) {
        string(it.key); string(it.kind.name); nullable(it.schemaName); string(it.name); nullable(it.parentKey); string(it.display)
        boolean(it.external); int(it.precedence)
    }

    private fun relations(facts: List<RelationFact>) = list(facts) { string(it.fromKey); string(it.kind.name); string(it.toKey) }

    private fun triggerEvents(facts: List<TriggerEventFact>) =
        list(facts) { string(it.triggerKey); string(it.timing.name); nullable(it.level?.name); string(it.event); nullable(it.columnKey) }

    private fun declaredTexts(facts: List<DeclaredTextFact>) = list(facts) { string(it.entityKey); nullable(it.datatype); nullable(it.value); boolean(it.valueCut) }

    private fun usesGaps(facts: List<UsesGapFact>) = list(facts) { string(it.entityKey); strings(it.reasons) }

    private fun membersGaps(facts: List<MembersGapFact>) = list(facts) { string(it.entityKey); strings(it.reasons) }

    private fun declaredShapes(facts: List<DeclaredShapeFact>) = list(facts) { string(it.entityKey); shape(it.shape) }

    private fun intos(facts: List<IntoFact>) {
        list(facts) { into ->
            string(into.source.name); boolean(into.bulk); int(into.unitIndex); nullable(into.containerKey)
            nullableInt(into.statementLocalId); list(into.branches) { items -> list(items) { item(it) } }; nullable(into.cursorKey)
            list(into.targets) { target(it) }
            boolean(into.row != null); into.row?.let { target(it) }; nullable(into.rowField); nullable(into.expression); strings(into.functions); nullable(into.parameterKey); nullable(into.fromParameter); nullable(into.cursorKind); nullable(into.cursorType)
            boolean(into.call != null); into.call?.let { span(it) }
            boolean(into.resultOf != null); into.resultOf?.let { span(it) }
            boolean(into.keeps)
        }
    }

    fun outline(outline: FileOutline) {
        string(outline.path)
        units(outline.units)
        entities(outline.entities)
        relations(outline.relations)
        triggerEvents(outline.triggerEvents)
        declaredTexts(outline.declaredTexts)
        usesGaps(outline.usesGaps)
        membersGaps(outline.membersGaps)
        declaredShapes(outline.declaredShapes)
        list(outline.declared) { string(it.key); int(it.unitIndex); boolean(it.definition) }
        list(outline.undecidedCalls) { strings(it) }
        intos(outline.arguments)
        strings(outline.moduleCalls)
        int(outline.mostRows)
        int(outline.notes)
    }

    fun places(places: List<ColumnPlaceFact>) = list(places) {
        nullableInt(it.unitIndex); nullable(it.containerKey); nullableInt(it.statementLocalId); nullableSpan(it.span); string(it.columnKey)
        string(it.source.name); boolean(it.bulk); nullable(it.targetKey); string(it.targetWritten); nullable(it.field); string(it.placeClass.name)
        nullable(it.declaredType); nullableInt(it.length); nullable(it.unit); nullableInt(it.scale); nullable(it.typeSourceKey)
        nullable(it.parameterMode); nullable(it.reason); strings(it.functions); nullable(it.argumentOf); nullable(it.localParameter)
        nullableInt(it.callCount); nullable(it.callPath); nullableInt(it.callLine); nullable(it.unitSource?.name)
        boolean(it.unitCompiledIn != null); it.unitCompiledIn?.let { unit -> string(unit.owner); string(unit.name); string(unit.type) }
        boolean(it.number); nullableInt(it.maskDigits)
    }

    fun counts(counts: Map<String, Int>) = list(counts.toSortedMap().entries.toList()) { string(it.key); int(it.value) }

    fun valueFields(fields: Map<ValueAt, ValueField>) =
        list(fields.entries.sortedWith(compareBy({ it.key.span }, { it.key.position ?: -1 }))) { (at, field) ->
            span(at.span); nullableInt(at.position); nullable(field.field); nullable(field.columnKey); nullable(field.reason)
        }

    /** [values] whole: hashes, which no shorter form fits. */
    fun longs(values: LongArray) = bytes(LongSet.bytes(values))

    private fun nullableSpan(span: SourceSpan?) {
        boolean(span != null)
        span?.let { span(it) }
    }

    fun item(item: QueryItem) {
        nullable(item.name); nullable(item.columnKey); nullable(item.expression); boolean(item.opaque); strings(item.functions); nullable(item.combined); list(item.parts) { item(it) }; nullable(item.notColumn); boolean(item.routine)
    }

    /** An `INTO` target, or the record of an assignment. */
    fun target(target: IntoTarget) {
        span(target.span); string(target.written); nullable(target.entityKey); strings(target.path); boolean(target.element)
        boolean(target.local != null); target.local?.let { shape(it) }; nullable(target.declaredType); nullable(target.reason)
        nullable(target.localKey)
    }

    /** A [TypeShape], its variant first, then its fields, nested shapes written the same way. */
    fun shape(shape: TypeShape) {
        fun optional(nested: TypeShape?) {
            boolean(nested != null)
            nested?.let { shape(it) }
        }
        when (shape) {
            is TypeShape.Anchored -> {
                byte(0); boolean(shape.rowType); nullable(shape.anchorKey); optional(shape.local); strings(shape.path); nullable(shape.reason)
            }
            is TypeShape.Sized -> {
                byte(1); string(shape.type); nullableInt(shape.length); nullable(shape.unit); nullableInt(shape.scale); boolean(shape.number); nullableInt(shape.maskDigits)
            }
            is TypeShape.Unsized -> {
                byte(2); string(shape.type)
            }
            is TypeShape.Named -> {
                byte(3); nullable(shape.typeKey); optional(shape.local); nullable(shape.reason)
            }
            is TypeShape.Record -> {
                byte(4); list(shape.fields) { string(it.name); nullable(it.key); optional(it.local) }
            }
            is TypeShape.Collection -> {
                byte(5); shape(shape.element)
            }
            is TypeShape.CursorRow -> {
                byte(6); list(shape.items) { item(it) }
            }
            is TypeShape.Unknown -> {
                byte(7); string(shape.reason); boolean(shape.strongCursor)
            }
            is TypeShape.OutParameter -> {
                byte(8); string(shape.mode); shape(shape.type)
            }
        }
    }

    fun occurrence(it: OccurrenceFact) {
        int(it.unitIndex)
        nullable(it.containerKey)
        nullableInt(it.statementLocalId)
        span(it.span)
        string(it.written)
        nullable(it.entityKey)
        strings(it.roles.map { role -> role.name })
        string(it.status.name)
        string(it.origin.name)
        nullable(it.reason)
        strings(it.candidateKeys)
        list(it.arguments) { argument ->
            int(argument.ordinal); nullable(argument.label); nullable(argument.parameterKey); span(argument.span)
            string(argument.valueKind.name); nullable(argument.value); valueName(argument.name)
        }
        boolean(it.nameSpan != null)
        it.nameSpan?.let { span(it) }
        list(it.writtenValues) { value -> int(value.row); string(value.valueKind.name); nullable(value.value); span(value.span); valueName(value.name)
            list(value.reads) { read -> span(read.span); strings(read.functions) }
        }
        nullable(it.unvaluedReason)
    }

    private fun valueName(name: ValueName?) {
        boolean(name != null)
        if (name == null) return
        nullable(name.entityKey); nullable(name.field)
        boolean(name.row != null); name.row?.let { target(it) }
        nullableInt(name.position)
    }
}

/** Reads what [FactsOutput] writes from [stream], through a buffer of its own. */
internal class FactsInput(private val stream: InputStream) {
    private val pool = ArrayList<String>()
    private val buffer = ByteArray(BUFFER_BYTES)
    private var position = 0
    private var limit = 0

    fun global(): CacheGlobal {
        val preparation = string()
        val schemas = strings().toSet()
        val omitted = strings().toSet()
        val types = count()
        val typeMembers = buildMap { repeat(types) { put(string(), TypeSummary(string(), nullable())) } }
        return CacheGlobal(preparation, schemas, omitted, typeMembers, map(), map())
    }

    fun plan() = FilePlan(
        string(), string(), list { CachedDeclaration(string(), string(), strings().toSet()) }, string(), nullable(), list { relation() }, list { synonym() },
        string(), boolean()
    )

    private fun relation() = RelationReference(string(), string(), string())

    private fun synonym() = DictionarySynonym(string(), string(), string(), string(), string())

    /** Checks that nothing is left to read. */
    fun end() {
        if (position < limit || stream.read() != -1) throw DamagedCacheException("it does not end where it should")
    }

    /** Makes [bytes] bytes, at most the buffer's size, readable from [position]. */
    private fun fill(bytes: Int) {
        System.arraycopy(buffer, position, buffer, 0, limit - position)
        limit -= position
        position = 0
        while (limit < bytes) {
            val read = stream.read(buffer, limit, buffer.size - limit)
            if (read < 0) throw EOFException()
            limit += read
        }
    }

    fun byte(): Int {
        if (position == limit) fill(1)
        return buffer[position++].toInt()
    }

    fun boolean(): Boolean = when (byte()) {
        0 -> false
        1 -> true
        else -> throw DamagedCacheException("a boolean that is neither")
    }

    fun count(): Int = varint().also { if (it < 0) throw DamagedCacheException("a count of ${it.toUInt()}") }

    fun int(): Int = varint().let { (it ushr 1) xor -(it and 1) }

    /** The 32 bits [FactsOutput.long] wrote in at most five groups. */
    private fun varint(): Int {
        var at = position
        if (limit - at < 5) return slowVarint()
        val bytes = buffer
        var group = bytes[at++].toInt()
        if (group >= 0) {
            position = at
            return group
        }
        var result = group and 0x7F
        var shift = 7
        while (true) {
            group = bytes[at++].toInt()
            result = result or ((group and 0x7F) shl shift)
            if (group >= 0) break
            shift += 7
            if (shift > 28) throw DamagedCacheException("a number too long")
        }
        if (shift == 28 && group > 0x0F) throw DamagedCacheException("a number too long")
        position = at
        return result
    }

    private fun slowVarint(): Int = long().let {
        if (it > 0xFFFFFFFFL) throw DamagedCacheException("a number too long")
        it.toInt()
    }

    fun long(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val group = byte()
            result = result or ((group and 0x7F).toLong() shl shift)
            if (group and 0x80 == 0) return result
            shift += 7
            if (shift > 56) throw DamagedCacheException("a number too long")
        }
    }

    private fun size(): Int = count().also { if (it > MAX_STRING_BYTES) throw DamagedCacheException("a string of $it bytes") }

    fun bytes(): ByteArray = bytes(size())

    private fun bytes(size: Int): ByteArray {
        val bytes = ByteArray(size)
        var done = minOf(size, limit - position)
        System.arraycopy(buffer, position, bytes, 0, done)
        position += done
        while (done < size) {
            val read = stream.read(bytes, done, size - done)
            if (read < 0) throw EOFException()
            done += read
        }
        return bytes
    }

    fun string(): String {
        val reference = count()
        if (reference > 0) return pool.getOrNull(reference - 1) ?: throw DamagedCacheException("a string it has not defined")
        val size = size()
        val text = if (size <= buffer.size) {
            if (limit - position < size) fill(size)
            String(buffer, position, size, Charsets.UTF_8).also { position += size }
        } else {
            String(bytes(size), Charsets.UTF_8)
        }
        return text.also { pool += it }
    }

    fun nullable(): String? = if (boolean()) string() else null

    fun nullableInt(): Int? = if (boolean()) int() else null

    fun strings(): List<String> = List(count()) { string() }

    fun map(): Map<String, String> {
        val pairs = count()
        return LinkedHashMap<String, String>().apply { repeat(pairs) { put(string(), string()) } }
    }

    fun span() = SourceSpan(int(), int(), int(), int())

    fun <T> list(read: () -> T): List<T> = List(count()) { read() }

    fun facts(): Pair<FileFacts, List<RelationReference>> {
        val path = string()
        val sha256 = string()
        val sizeBytes = long()
        val encoding = string()
        val parseStatus = enumValueOf<ParseStatus>(string())
        val kind = enumValueOf<FileKind>(string())
        val recoveredRegions = int()
        val compilationSchema = nullable()
        val units = units()
        val statements = list { StatementFact(int(), int(), nullable(), enumValueOf(string()), span(), string()) }
        val occurrences = list { occurrence() }
        val entities = entities()
        val relations = relations()
        val coverage = list { CoverageFact(string(), string()) }
        val dictionaryRelations = list { relation() }
        val synonyms = list { synonym() }
        val triggerEvents = triggerEvents()
        val declaredTexts = declaredTexts()
        val docComments = list { DocCommentFact(string(), boolean(), enumValueOf(string()), int(), string(), boolean()) }
        val usesGaps = usesGaps()
        val membersGaps = membersGaps()
        val declaredShapes = declaredShapes()
        val intos = intos()
        val placesLeftOut = list { string() to int() }.toMap()
        val formsObjects = list {
            FormsObjectFact(string(), nullableInt(), nullableInt(), nullable()?.let { enumValueOf<UnitKind>(it) },
                if (boolean()) {
                    FormsBlockFact(boolean(), enumValueOf(string()), string(), nullable(), enumValueOf(string()), string(), nullable(),
                        boolean(), boolean(), boolean(), boolean(), string(), string())
                } else null,
                if (boolean()) {
                    FormsItemFact(boolean(), string(), enumValueOf(string()), boolean(), boolean(), nullable(), nullable())
                } else null)
        }
        val formsUses = list {
            FormsUseFact(string(), string(), nullable(), strings().mapTo(LinkedHashSet()) { enumValueOf(it) }, enumValueOf(string()), nullable())
        }
        val queryBlocks = list {
            QueryBlockFact(int(), int(), nullableInt(), enumValueOf(string()), nullable()?.let { enumValueOf<BlockRows>(it) }, span(),
                nullable()?.let { enumValueOf<CaughtBy>(it) })
        }
        val predicates = list {
            PredicateFact(int(), enumValueOf(string()), int(), nullableInt(), enumValueOf(string()), boolean(), enumValueOf(string()), nullable(),
                boolean(), strings(), boolean(), boolean())
        }
        return FileFacts(
            path, sha256, sizeBytes, encoding, parseStatus, recoveredRegions, compilationSchema, units, statements, occurrences, entities,
            relations, coverage, emptyList(), synonyms, triggerEvents, declaredTexts, docComments, usesGaps, membersGaps, declaredShapes, intos, placesLeftOut,
            kind, formsObjects, formsUses, queryBlocks, predicates
        ) to dictionaryRelations
    }

    private fun units() = list { UnitFact(enumValueOf(string()), string(), nullable(), span(), nullable()) }

    private fun entities() = list { EntityFact(string(), enumValueOf(string()), nullable(), string(), nullable(), string(), boolean(), int()) }

    private fun relations() = list { RelationFact(string(), enumValueOf(string()), string()) }

    private fun triggerEvents() = list { TriggerEventFact(string(), enumValueOf(string()), nullable()?.let { enumValueOf(it) }, string(), nullable()) }

    private fun declaredTexts() = list { DeclaredTextFact(string(), nullable(), nullable(), boolean()) }

    private fun usesGaps() = list { UsesGapFact(string(), strings()) }

    private fun membersGaps() = list { MembersGapFact(string(), strings()) }

    private fun declaredShapes() = list { DeclaredShapeFact(string(), shape()) }

    private fun intos() = list {
        IntoFact(enumValueOf(string()), boolean(), int(), nullable(), nullableInt(), list { list { item() } }, nullable(),
            list { target() }, if (boolean()) target() else null, nullable(), nullable(), strings(), nullable(), nullable(), nullable(), nullable(),
            if (boolean()) span() else null, if (boolean()) span() else null, boolean())
    }

    fun outline() = FileOutline(
        path = string(), units = units(), entities = entities(), relations = relations(), triggerEvents = triggerEvents(), declaredTexts = declaredTexts(),
        usesGaps = usesGaps(), membersGaps = membersGaps(), declaredShapes = declaredShapes(),
        declared = list { FileOutline.Declared(string(), int(), boolean()) }, undecidedCalls = list { strings() }, arguments = intos(),
        moduleCalls = strings(), mostRows = int(), notes = int()
    )

    fun places() = list {
        ColumnPlaceFact(
            nullableInt(), nullable(), nullableInt(), if (boolean()) span() else null, string(), enumValueOf(string()), boolean(), nullable(), string(),
            nullable(), enumValueOf(string()), nullable(), nullableInt(), nullable(), nullableInt(), nullable(), nullable(), nullable(), strings(),
            nullable(), nullable(), nullableInt(), nullable(), nullableInt(), nullable()?.let { enumValueOf<UnitSource>(it) },
            if (boolean()) CompiledUnit(string(), string(), string()) else null, boolean(), nullableInt()
        )
    }

    fun counts(): Map<String, Int> = list { string() to int() }.toMap()

    fun valueFields(): Map<ValueAt, ValueField> = list { ValueAt(span(), nullableInt()) to ValueField(nullable(), nullable(), nullable()) }.toMap()

    fun longs(): LongArray = LongSet.hashes(bytes())

    fun item(): QueryItem = QueryItem(nullable(), nullable(), nullable(), boolean(), strings(), nullable(), list { item() }, nullable(), boolean())

    fun target(): IntoTarget =
        IntoTarget(span(), string(), nullable(), strings(), boolean(), if (boolean()) shape() else null, nullable(), nullable(), nullable())

    fun shape(): TypeShape {
        fun optional(): TypeShape? = if (boolean()) shape() else null
        return when (val variant = byte()) {
            0 -> TypeShape.Anchored(boolean(), nullable(), optional(), strings(), nullable())
            1 -> TypeShape.Sized(string(), nullableInt(), nullable(), nullableInt(), boolean(), nullableInt())
            2 -> TypeShape.Unsized(string())
            3 -> TypeShape.Named(nullable(), optional(), nullable())
            4 -> TypeShape.Record(list { ShapeField(string(), nullable(), optional()) })
            5 -> TypeShape.Collection(shape())
            6 -> TypeShape.CursorRow(list { item() })
            7 -> TypeShape.Unknown(string(), boolean())
            8 -> TypeShape.OutParameter(string(), shape())
            else -> throw DamagedCacheException("a type shape of variant $variant")
        }
    }

    fun occurrence() = OccurrenceFact(
        unitIndex = int(),
        containerKey = nullable(),
        statementLocalId = nullableInt(),
        span = span(),
        written = string(),
        entityKey = nullable(),
        roles = strings().mapTo(LinkedHashSet()) { enumValueOf(it) },
        status = enumValueOf(string()),
        origin = enumValueOf(string()),
        reason = nullable(),
        candidateKeys = strings(),
        arguments = list { CallArgumentFact(int(), nullable(), nullable(), span(), enumValueOf(string()), nullable(), valueName()) },
        nameSpan = if (boolean()) span() else null,
        writtenValues = list { WrittenValueFact(int(), enumValueOf(string()), nullable(), span(), valueName(), list { WrittenRead(span(), strings()) }) },
        unvaluedReason = nullable()
    )

    private fun valueName(): ValueName? = if (boolean()) ValueName(nullable(), nullable(), if (boolean()) target() else null, nullableInt()) else null
}
