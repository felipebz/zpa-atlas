//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * The decoded texts of a run, in a temporary file beside the index: each is written once, as its file is read, and read
 * back whole when a phase needs it, so that the heap holds one file's text at a time instead of every file's. Only the
 * offsets and lengths of the [size] texts are kept in memory.
 */
internal class SourceTextStore private constructor(private val file: Path, private val channel: FileChannel) : AutoCloseable {
    private class Where(val at: Long, val length: Int)

    private val texts = HashMap<String, Where>()
    private val lock = Any()

    /** Keeps [text] for [path], replacing a text kept before for it. */
    fun put(path: String, text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        synchronized(lock) {
            val at = channel.size()
            var buffer = ByteBuffer.wrap(bytes)
            var written = 0L
            while (buffer.hasRemaining()) written += channel.write(buffer, at + written)
            texts[path] = Where(at, bytes.size)
        }
    }

    /** The text kept for [path]; a read per call, so callers hold one file's text at a time. */
    fun get(path: String): String {
        val where = synchronized(lock) { texts[path] } ?: throw IllegalStateException("No text was kept for $path")
        val bytes = ByteArray(where.length)
        val buffer = ByteBuffer.wrap(bytes)
        var read = 0L
        while (buffer.hasRemaining()) {
            val count = channel.read(buffer, where.at + read)
            check(count >= 0) { "The text kept for $path ends early" }
            read += count
        }
        return String(bytes, StandardCharsets.UTF_8)
    }

    /** How many texts the store holds. */
    val size: Int get() = synchronized(lock) { texts.size }

    override fun close() {
        runCatching { channel.close() }
        Files.deleteIfExists(file)
    }

    companion object {
        /** A store in a temporary file beside [beside], which the run deletes when it closes. */
        fun create(beside: Path): SourceTextStore {
            val absolute = beside.toAbsolutePath()
            Files.createDirectories(absolute.parent)
            val file = Files.createTempFile(absolute.parent, absolute.fileName.toString(), ".texts.tmp")
            return SourceTextStore(file, FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE))
        }
    }
}
