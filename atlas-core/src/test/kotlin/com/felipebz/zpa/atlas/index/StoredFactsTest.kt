//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.atlas.PlacesFixture
import com.felipebz.zpa.atlas.dictionary.DictionarySynonym
import com.felipebz.zpa.atlas.model.*
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * The facts store: what it keeps of a file comes back whole, its dictionary relations included (the cache codec keeps
 * those apart), and its temporary file is deleted when the run closes it.
 */
class StoredFactsTest {
    @TempDir
    lateinit var temp: Path

    private val span = SourceSpan(3, 2, 3, 9)

    private fun facts(): FileFacts {
        val relation = PlacesFixture.dictionary.relations.first().relation
        return FileFacts(
            path = "shop/yard.sql",
            sha256 = "abc",
            sizeBytes = 42,
            encoding = "UTF-8",
            parseStatus = ParseStatus.RECOVERED,
            recoveredRegions = 1,
            compilationSchema = "SHOP",
            units = listOf(UnitFact(UnitKind.PROCEDURE, "YARD", "db:SHOP.YARD", SourceSpan(1, 0, 10, 8), "SHOP")),
            statements = listOf(StatementFact(0, 0, "db:SHOP.YARD", StatementKind.SELECT, SourceSpan(2, 2, 2, 20), "hash")),
            occurrences = listOf(
                OccurrenceFact(
                    0, "db:SHOP.YARD", 0, span, "v", "db:SHOP.T", setOf(Role.READ, Role.WRITE), Status.RESOLVED, Origin.STATIC, null,
                    candidateKeys = listOf("db:SHOP.U"),
                    arguments = listOf(CallArgumentFact(1, "p", "db:SHOP.P.P", SourceSpan(3, 4, 3, 5), ValueKind.NAME, "v")),
                    nameSpan = SourceSpan(3, 3, 3, 4),
                    writtenValues = listOf(WrittenValueFact(1, ValueKind.NUMBER, "1", SourceSpan(3, 6, 3, 7)))
                )
            ),
            entities = listOf(EntityFact("db:SHOP.T", EntityKind.TABLE, "SHOP", "T", null, "T", false, 0)),
            relations = listOf(RelationFact("db:SHOP.A", RelationKind.CONTAINS, "db:SHOP.B")),
            coverage = listOf(CoverageFact("KIND", "message")),
            dictionaryRelations = listOf(relation),
            dictionarySynonyms = listOf(DictionarySynonym("SHOP", "S", "SHOP", "T", "TABLE")),
            triggerEvents = listOf(TriggerEventFact("db:SHOP.TRG", TriggerTiming.BEFORE, TriggerLevel.ROW, "INSERT", "db:SHOP.T.C")),
            declaredTexts = listOf(DeclaredTextFact("db:SHOP.T.C", "VARCHAR2 10", null, false)),
            docComments = listOf(DocCommentFact("db:SHOP.YARD", false, DocShape.ABOVE, 1, "doc", false)),
            usesGaps = listOf(UsesGapFact("db:SHOP.YARD", listOf("NOT_EXTRACTED"))),
            membersGaps = listOf(MembersGapFact("db:SHOP.TY", listOf("ALTER_TYPE"))),
            declaredShapes = listOf(DeclaredShapeFact("db:SHOP.T.C", TypeShape.Sized("VARCHAR2", 10, "CHAR"))),
            placesLeftOut = mapOf("EXPRESSION" to 2),
            kind = FileKind.DB_SOURCE,
            queryBlocks = listOf(QueryBlockFact(0, 0, null, BlockRole.TOP, BlockRows.INTO, SourceSpan(2, 2, 4, 10), null))
        )
    }

    @Test
    fun `the facts of a file come back whole, their dictionary relations included`() {
        val original = facts()
        StoredFacts.create(temp.resolve("store.db")).use { store ->
            store.put(EncodedFacts.of(original))
            assertThat(store.paths).containsExactly("shop/yard.sql")

            val decoded = store.get("shop/yard.sql")
            assertThat(decoded.path).isEqualTo(original.path)
            assertThat(decoded.sha256).isEqualTo(original.sha256)
            assertThat(decoded.sizeBytes).isEqualTo(original.sizeBytes)
            assertThat(decoded.encoding).isEqualTo(original.encoding)
            assertThat(decoded.parseStatus).isEqualTo(ParseStatus.RECOVERED)
            assertThat(decoded.recoveredRegions).isEqualTo(1)
            assertThat(decoded.compilationSchema).isEqualTo("SHOP")
            assertThat(decoded.units).isEqualTo(original.units)
            assertThat(decoded.statements).isEqualTo(original.statements)
            assertThat(decoded.occurrences).isEqualTo(original.occurrences)
            assertThat(decoded.entities).isEqualTo(original.entities)
            assertThat(decoded.relations).isEqualTo(original.relations)
            assertThat(decoded.coverage).isEqualTo(original.coverage)
            assertThat(decoded.dictionarySynonyms).isEqualTo(original.dictionarySynonyms)
            assertThat(decoded.triggerEvents).isEqualTo(original.triggerEvents)
            assertThat(decoded.declaredTexts).isEqualTo(original.declaredTexts)
            assertThat(decoded.docComments).isEqualTo(original.docComments)
            assertThat(decoded.usesGaps).isEqualTo(original.usesGaps)
            assertThat(decoded.membersGaps).isEqualTo(original.membersGaps)
            assertThat(decoded.declaredShapes).isEqualTo(original.declaredShapes)
            assertThat(decoded.placesLeftOut).isEqualTo(original.placesLeftOut)
            assertThat(decoded.queryBlocks).isEqualTo(original.queryBlocks)
            assertThat(decoded.formsObjects).isEmpty()
            assertThat(decoded.intos).isEmpty()
            assertThat(decoded.predicates).isEmpty()
            // The codec keeps the dictionary relations apart from the facts: the store puts them back.
            assertThat(decoded.dictionaryRelations).isEqualTo(original.dictionaryRelations)

            assertThatThrownBy { store.get("shop/other.sql") }.isInstanceOf(IllegalStateException::class.java)
        }
        assertThat(Files.list(temp).use { files -> files.anyMatch { it.fileName.toString().endsWith(".facts.tmp") } }).isFalse()
    }
}
