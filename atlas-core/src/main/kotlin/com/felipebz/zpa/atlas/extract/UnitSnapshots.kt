//
// SPDX-FileCopyrightText: 2026 Felipe Zorzo
// SPDX-License-Identifier: Apache-2.0
//

package com.felipebz.zpa.atlas.extract

import com.felipebz.zpa.api.project.ProjectArgumentType
import com.felipebz.zpa.api.project.ProjectCallResolution
import com.felipebz.zpa.api.project.ProjectExternalMetadata
import com.felipebz.zpa.api.project.ProjectIdentifier
import com.felipebz.zpa.api.project.ProjectSnapshot
import com.felipebz.zpa.api.project.ProjectTypedCallResolution

/**
 * The project as seen from a unit: [of] gives [snapshot] preferring the unit's schema ([ProjectSnapshot.preferring]),
 * where zpa reads an unqualified name first and through which `S.x` reaches an unowned `x` compiling in `S`. Every
 * lookup by name of the extraction goes through it. One preferred snapshot per schema, built on first use and reused
 * by every unit of that schema. [metadata] is the run's external metadata, which types the formals [narrow] compares.
 */
class UnitSnapshots(private val snapshot: ProjectSnapshot, private val metadata: ProjectExternalMetadata) {
    private val bySchema = HashMap<String, ProjectSnapshot>()

    /**
     * The snapshot for a unit compiling in [unitSchema], an exact dictionary name (the unit's written owner, else its
     * file's schema, as `ProjectExternalContext.compilationSchema` gives it); the plain snapshot for null.
     */
    fun of(unitSchema: String?): ProjectSnapshot =
        if (unitSchema == null) snapshot
        else synchronized(bySchema) { bySchema.getOrPut(unitSchema) { snapshot.preferring(ProjectIdentifier.fromSource("\"$unitSchema\"")) } }

    /** [resolution], issued by [of] for [unitSchema], narrowed by the types of its actuals as zpa narrows a call of that unit. */
    fun narrow(unitSchema: String?, resolution: ProjectCallResolution, argumentTypes: List<ProjectArgumentType>): ProjectTypedCallResolution =
        of(unitSchema).narrowCall(resolution, argumentTypes, metadata, unitSchema?.let { ProjectIdentifier.fromSource("\"$it\"") })
}
