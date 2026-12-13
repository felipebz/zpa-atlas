//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import com.felipebz.zpa.atlas.Fixture
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.put
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import kotlin.time.Duration.Companion.seconds

/** The threads index answers run on: a burst of them waits there, past a limit is refused, and the rest keeps answering. */
class IndexAnswersTest {
    /** Runs [test] while [answers] has every thread taken by answers that block it until it ends, as index reads do. */
    private suspend fun <T> busy(answers: IndexAnswers, test: suspend () -> T): T = coroutineScope {
        val gate = CountDownLatch(1)
        val held = List(answers.parallelism) { launch { answers.run { gate.await() } } }
        withTimeout(5.seconds) { while (answers.active < answers.parallelism) delay(1) }
        try {
            test()
        } finally {
            gate.countDown()
            held.joinAll()
        }
    }

    @Test
    fun `past the threads an answer waits, and past the queue it is refused`(): Unit = runBlocking {
        val answers = IndexAnswers(parallelism = 1, queue = 1)
        val gate = CountDownLatch(1)
        val held = launch { answers.run { gate.await() } }
        withTimeout(5.seconds) { while (answers.active < 1) delay(1) }
        val waiting = async { answers.run { "answered" } }
        withTimeout(5.seconds) { while (answers.waiting < 1) delay(1) }
        assertThat(runCatching { answers.run { "never" } }.exceptionOrNull()).isInstanceOf(IndexBusyException::class.java)
        gate.countDown()
        held.join()
        assertThat(waiting.await()).isEqualTo("answered")
        assertThat(answers.active).isZero()
        assertThat(answers.waiting).isZero()
    }

    @Test
    fun `a busy server refuses the api with 503 and Retry-After, and still answers health and the page`() = testApplication {
        val answers = IndexAnswers(parallelism = 1, queue = 0)
        application {
            IndexAnswers.install(this, answers)
            atlasModule(ServerFixture.index)
        }
        busy(answers) {
            val refused = client.get("/api/run")
            assertThat(refused.status).isEqualTo(HttpStatusCode.ServiceUnavailable)
            assertThat(refused.headers[HttpHeaders.RetryAfter]).isEqualTo("5")
            assertThat(refused.bodyAsText()).contains("busy")
            assertThat(client.get("/health").status).isEqualTo(HttpStatusCode.OK)
            assertThat(client.get("/").status).isEqualTo(HttpStatusCode.OK)
        }
        assertThat(client.get("/api/run").status).isEqualTo(HttpStatusCode.OK)
    }

    @Test
    fun `with projects, each project's api is bounded, and its pages are not`() = testApplication {
        val answers = IndexAnswers(parallelism = 1, queue = 0)
        val project = ServedProject("yard", ServerFixture.temp.resolve("fixture.db"), Fixture.sources)
        application {
            IndexAnswers.install(this, answers)
            atlasProjectsModule(listOf(project), McpSettings(), null)
        }
        busy(answers) {
            assertThat(client.get("/p/yard/api/run").status).isEqualTo(HttpStatusCode.ServiceUnavailable)
            assertThat(client.get("/api/projects").status).isEqualTo(HttpStatusCode.ServiceUnavailable)
            assertThat(client.get("/p/yard/").status).isEqualTo(HttpStatusCode.OK)
            assertThat(client.get("/health").status).isEqualTo(HttpStatusCode.OK)
        }
        assertThat(client.get("/p/yard/api/run").status).isEqualTo(HttpStatusCode.OK)
    }

    @Test
    fun `a tool call on a busy server is refused, and answers once a thread is free`() {
        val answers = IndexAnswers(parallelism = 1, queue = 0)
        mcp(answers = answers) { client ->
            busy(answers) {
                assertThat(client.call("search_entities", args { put("name", "run_job") }).error()).contains("busy")
            }
            assertThat(client.call("search_entities", args { put("name", "run_job") }).isError).isNotEqualTo(true)
        }
    }
}
