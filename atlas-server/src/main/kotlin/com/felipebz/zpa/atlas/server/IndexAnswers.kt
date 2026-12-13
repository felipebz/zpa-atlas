//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.server

import io.ktor.server.application.*
import io.ktor.util.*
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * The threads the answers that read an index run on: [parallelism] of their own, so that a burst of expensive answers
 * waits for them as suspended calls and leaves the threads the page, `/health` and the static files are answered on.
 * Past [parallelism] running and [queue] waiting, a new answer is refused with [IndexBusyException].
 */
internal class IndexAnswers(
    val parallelism: Int = maxOf(2, Runtime.getRuntime().availableProcessors()),
    val queue: Int = parallelism * 4
) {
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(parallelism)
    private val admitted = AtomicInteger()
    private val running = AtomicInteger()

    val active: Int get() = running.get()

    val waiting: Int get() = (admitted.get() - running.get()).coerceAtLeast(0)

    suspend fun <T> run(body: suspend () -> T): T {
        if (admitted.incrementAndGet() > parallelism + queue) {
            admitted.decrementAndGet()
            throw IndexBusyException()
        }
        try {
            return withContext(dispatcher) {
                running.incrementAndGet()
                try {
                    body()
                } finally {
                    running.decrementAndGet()
                }
            }
        } finally {
            admitted.decrementAndGet()
        }
    }

    companion object {
        /** Seconds a refused caller is told to wait. */
        const val RETRY_AFTER_SECONDS = 5

        private val key = AttributeKey<IndexAnswers>("IndexAnswers")

        /** The answers of [application], made the first time they are asked for. */
        fun of(application: Application): IndexAnswers = application.attributes.computeIfAbsent(key) { IndexAnswers() }

        internal fun install(application: Application, answers: IndexAnswers) = application.attributes.put(key, answers)
    }
}

/** Every thread for index answers is taken, and as many answers wait for one as may. */
internal class IndexBusyException : RuntimeException("The server is busy answering other requests; try again in a few seconds.")
