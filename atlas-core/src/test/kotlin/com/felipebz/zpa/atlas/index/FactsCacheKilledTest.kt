//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.atlas.Fixture
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.sql.SQLException
import kotlin.io.path.copyTo
import kotlin.io.path.name
import kotlin.random.Random

/** What a run killed while it writes the facts cache leaves: the cache before, or none, never a mix of the two. */
class FactsCacheKilledTest {
    @TempDir
    lateinit var temp: Path

    private val header = CacheHeader(mapOf("build" to "1"), CacheGlobal("READY []", setOf("SHOP"), emptySet(), emptyMap()), "1", "1")
    private val cache get() = temp.resolve("atlas.db.facts")

    /** Bytes that take room on disk however they are packed: the cache does not fit in SQLite's memory. */
    private fun bytes(seed: Int) = Random(seed).nextBytes(100_000)

    private fun entry(path: String, seed: Int): CacheEntry {
        val plan = FilePlan(path, "sha $seed", emptyList(), "", null, emptyList(), emptyList(), "", false)
        return CacheEntry(path, encoded { plan(plan) }, bytes(seed), encoded { strings(listOf("$seed")) }, bytes(seed + 100))
    }

    private fun entries(seed: Int) = (0 until 200).asSequence().map { entry("file$it.sql", seed + it % 5) }

    private fun state(cache: Path) = FactsCache.open(cache).use { open ->
        open.header.inputs to open.plans().map { plan ->
            Triple(plan.path, plan.sha256, open.bundle(plan.path).contentEquals(bytes(plan.sha256.removePrefix("sha ").toInt())))
        }
    }

    /** What a run killed now would leave of the cache, in a folder of its own. */
    private fun killed(name: String): Path {
        val folder = Files.createDirectory(temp.resolve(name))
        Files.list(temp).use { files -> files.filter { it.name.startsWith(cache.name) }.toList() }.forEach { it.copyTo(folder.resolve(it.name)) }
        return folder.resolve(cache.name)
    }

    @Test
    fun `a run killed while it updates the cache leaves the one before, which the next run rolls back`() {
        FactsCache.write(cache, header, entries(0))
        val before = state(cache)
        assertThat(before.second).hasSize(200).allMatch { it.third }
        val untouched = Files.readAllBytes(cache)
        var left: Path? = null
        FactsCache.open(cache).use { open ->
            open.update(CacheHeader(mapOf("build" to "2"), header.global, "2", "2"), listOf("file0.sql"), entries(50).drop(1).onEachIndexed { index, _ ->
                if (index == 150) left = killed("killed")
            })
        }
        // The pages of the update were being written, with those they replace in the journal.
        assertThat(Files.readAllBytes(left!!)).isNotEqualTo(untouched)
        assertThat(state(left)).isEqualTo(before)
        val after = state(cache)
        assertThat(after.first).isEqualTo(mapOf("build" to "2"))
        assertThat(after.second).hasSize(199).allMatch { it.third && it.second.removePrefix("sha ").toInt() >= 50 }
    }

    @Test
    fun `a cache written whole after a run was killed is not rolled back by what that run left`() {
        FactsCache.write(cache, header, entries(0))
        var left: Path? = null
        FactsCache.open(cache).use { open ->
            open.update(header, emptyList(), entries(50).onEachIndexed { index, _ -> if (index == 150) left = killed("killed") })
        }
        FactsCache.write(left!!, header, entries(20).take(10))
        assertThat(state(left).second).hasSize(10).allMatch { it.third && it.second.removePrefix("sha ").toInt() in 20..24 }
        assertThat(Fixture.query(left, "PRAGMA integrity_check")).containsExactly("ok")
    }

    @Test
    fun `of two runs at the same time, the first to end leaves the cache the other read`() {
        FactsCache.write(cache, header, entries(0).take(10))
        val before = state(cache)
        FactsCache.open(cache).use { last ->
            last.plans()
            FactsCache.open(cache).use { first ->
                assertThatThrownBy { first.update(header, emptyList(), sequenceOf(entry("file1.sql", 50))) }.isInstanceOf(SQLException::class.java)
            }
            assertThat(state(cache)).isEqualTo(before)
            last.update(header, emptyList(), sequenceOf(entry("file2.sql", 60)))
        }
        assertThat(state(cache).second.map { it.second }).isEqualTo(before.second.map { if (it.first == "file2.sql") "sha 60" else it.second })
    }
}
