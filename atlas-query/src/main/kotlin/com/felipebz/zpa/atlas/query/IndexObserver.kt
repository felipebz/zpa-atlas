//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.query

/**
 * Told of every time an [AtlasIndex] opens its file, on the thread of the read: the run the file holds, or why it could
 * not be read. A read opens the file once, so the run is that of the file served at that moment; nothing is read for
 * the observer alone.
 */
interface IndexObserver {
    /** The file opened, of [schemaVersion] (the one this module reads), and holds [run]. */
    fun opened(schemaVersion: Int, run: RunStamp)

    /** The file did not open, or holds no run, or a run of another schema version ([SchemaMismatchException]). */
    fun failed(error: Exception)
}
