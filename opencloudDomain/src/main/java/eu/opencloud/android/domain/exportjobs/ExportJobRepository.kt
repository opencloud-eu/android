/**
 * openCloud Android client application
 *
 * Copyright (C) 2026 OpenCloud GmbH.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License version 2,
 * as published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package eu.opencloud.android.domain.exportjobs

import eu.opencloud.android.domain.exportjobs.model.OCExportJob

interface ExportJobRepository {
    fun saveExportJob(exportJob: OCExportJob)

    /** Stores [exportJob] only when it is still there, and returns whether it was. */
    fun updateExportJobIfExists(exportJob: OCExportJob): Boolean

    /** Stores [exportJob] only while the stored job still names [run] as its active run, and returns whether it did. */
    fun updateExportJobOfRun(exportJob: OCExportJob, run: String): Boolean
    fun getExportJobById(id: String): OCExportJob?
    fun getExportJobIdsForAccount(accountName: String): List<String>
    fun deleteExportJobById(id: String)
    fun deleteExportJobsForAccount(accountName: String)
}
