//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.index

import com.felipebz.zpa.atlas.index.TempFiles.STALE
import com.felipebz.zpa.atlas.writer.AtlasWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant

/** The temporary files a run leaves beside its index when it is killed: a later run removes the old ones. */
internal object TempFiles {
    /** Only files this old are stale: a run still working keeps its own. */
    private val STALE = Duration.ofHours(1)

    /**
     * Removes the files beside [beside] that a run of it left behind ([beside]'s name, then any part, `.index.tmp`,
     * `.facts.tmp`, `.text.tmp` or `.texts.tmp`), last modified before [now] minus [STALE]. Gives how many it removed.
     */
    fun removeStale(beside: Path, now: Instant = Instant.now()): Int {
        val absolute = beside.toAbsolutePath()
        val folder = absolute.parent ?: return 0
        if (!Files.isDirectory(folder)) return 0
        val stale = stale(absolute.fileName.toString(), FileTime.from(now.minus(STALE)))
        var removed = 0
        Files.list(folder).use { files ->
            for (file in files) if (stale(file) && Files.deleteIfExists(file)) removed++
        }
        return removed
    }

    private fun stale(prefix: String, cutoff: FileTime): (Path) -> Boolean = { file ->
        val name = file.fileName.toString()
        name.startsWith(prefix) &&
            (name.endsWith(AtlasWriter.TEMPORARY) || name.endsWith(".facts.tmp") || name.endsWith(".text.tmp") || name.endsWith(".texts.tmp")) &&
            Files.getLastModifiedTime(file) < cutoff
    }
}
