//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.writer

import com.felipebz.zpa.atlas.model.SourceSpan
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.*

/** Where the rows built from the facts go: a database ([RowWriter]) or a checksum ([RowChecksum]). */
internal interface RowSink {
    fun insert(sql: String): RowInsert

    /** Called between rows: a sink that gathers them hands them over here once there are enough. */
    fun flushIfFull()
}

/** The statement [sql], as the caller fills it: its parameters keep their values from one row to the next. */
internal abstract class RowInsert(val sql: String) : AutoCloseable {
    internal val width = sql.count { it == '?' }
    protected val row = arrayOfNulls<Any>(width)

    fun setLong(index: Int, value: Long) {
        row[index - 1] = value
    }

    fun setInt(index: Int, value: Int) {
        row[index - 1] = value
    }

    fun setString(index: Int, value: String) {
        row[index - 1] = value
    }

    fun setBytes(index: Int, value: ByteArray) {
        row[index - 1] = value
    }

    fun setNull(index: Int) {
        row[index - 1] = null
    }

    fun setNullableString(index: Int, value: String?) {
        row[index - 1] = value
    }

    fun setNullableLong(index: Int, value: Long?) {
        row[index - 1] = value
    }

    fun setSpan(index: Int, span: SourceSpan) {
        setInt(index, span.startLine)
        setInt(index + 1, span.startCol)
        setInt(index + 2, span.endLine)
        setInt(index + 3, span.endCol)
    }

    /** Adds the row the parameters hold. */
    abstract fun add()

    override fun close() = Unit
}

/** The checksum of the rows added since the last [take], each with its statement: the same for the same rows in the same order. */
internal class RowChecksum : RowSink {
    private val digest = MessageDigest.getInstance("SHA-256")
    private val buffer = ByteBuffer.allocate(1 shl 16)

    /** How many rows were added since the last [take]. */
    var rows = 0
        private set

    private inner class Insert(sql: String) : RowInsert(sql) {
        private val statement = sql.hashCode()

        override fun add() {
            room(Int.SIZE_BYTES).putInt(statement)
            for (value in row) put(value)
            rows++
        }
    }

    override fun insert(sql: String): RowInsert = Insert(sql)

    override fun flushIfFull() = Unit

    fun put(value: Long) {
        room(1 + Long.SIZE_BYTES).put(1).putLong(value)
    }

    fun take(): String {
        drain()
        rows = 0
        return HexFormat.of().formatHex(digest.digest())
    }

    private fun put(value: Any?) {
        when (value) {
            null -> room(1).put(0)
            is Number -> put(value.toLong())
            is String -> {
                room(1 + Int.SIZE_BYTES).put(2).putInt(value.length)
                for (char in value) room(Char.SIZE_BYTES).putChar(char)
            }
            else -> error("Not a value of a row: ${value.javaClass}")
        }
    }

    private fun room(bytes: Int): ByteBuffer {
        if (buffer.remaining() < bytes) drain()
        return buffer
    }

    private fun drain() {
        digest.update(buffer.flip())
        buffer.clear()
    }
}
