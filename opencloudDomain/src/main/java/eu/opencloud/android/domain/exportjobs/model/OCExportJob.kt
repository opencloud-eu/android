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
package eu.opencloud.android.domain.exportjobs.model

/**
 * A pending "save to device folder" job. The selection is stored here instead of being passed
 * to the worker, because WorkManager limits the serialized input data to 10 KiB and the
 * selection has no upper bound. Only [id] travels through WorkManager.
 *
 * [exportRootUri] is the document the export created in the picked folder, so that a run that
 * was stopped goes on writing into it. [attemptCount] is how often the export was started since it
 * last completed a file, so that one that can never finish is given up instead of being restarted
 * forever. [temporaryFailureCount] does the same for runs that ended on a server or network failure
 * that should have gone away by itself. [writtenDocuments] holds the modification time every
 * completed document had right after it was written, so that one edited on the device before the
 * next run is not replaced. [activeRun] names the run that is writing. It stays set when that run
 * is killed or cannot remove a document it cut off, and from then on until the job is done, so the
 * later runs finish such documents.
 */
data class OCExportJob(
    val id: String,
    val accountName: String,
    val fileIds: List<Long>,
    val targetFolderTreeUri: String = "",
    val exportRootUri: String = "",
    val attemptCount: Int = 0,
    val temporaryFailureCount: Int = 0,
    val writtenDocuments: Map<String, Long> = emptyMap(),
    val activeRun: String = "",
)
