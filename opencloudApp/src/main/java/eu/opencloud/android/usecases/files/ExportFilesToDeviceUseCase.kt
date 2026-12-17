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
package eu.opencloud.android.usecases.files

import androidx.annotation.VisibleForTesting
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import eu.opencloud.android.domain.BaseUseCaseWithResult
import eu.opencloud.android.domain.exportjobs.ExportJobRepository
import eu.opencloud.android.domain.exportjobs.model.OCExportJob
import eu.opencloud.android.workers.ExportFilesToDeviceWorker
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Enqueues an [ExportFilesToDeviceWorker] that copies the selected files and folders into a
 * device folder the user picked through the Storage Access Framework. Addresses
 * opencloud-eu/android#180.
 *
 * The selection is not bounded (select all has no item limit), so [prepareExport] persists it
 * before the Storage Access Framework picker is opened. Only the generated job id survives in the
 * Fragment state and later travels through WorkManager. Once the picker returns, invoking this use
 * case attaches the selected tree URI and enqueues the worker.
 */
class ExportFilesToDeviceUseCase(
    private val workManager: WorkManager,
    private val exportJobRepository: ExportJobRepository,
) : BaseUseCaseWithResult<Unit, ExportFilesToDeviceUseCase.Params>() {

    /**
     * Persists an unbounded selection before the external folder picker is launched.
     */
    fun prepareExport(accountName: String, fileIds: List<Long>): String? = synchronized(ENQUEUE_LOCK) {
        if (fileIds.isEmpty()) return@synchronized null

        deleteAbandonedExportJobs(accountName)
        val exportJobId = UUID.randomUUID().toString()
        LIVE_JOB_IDS.add(exportJobId)
        exportJobRepository.saveExportJob(
            OCExportJob(
                id = exportJobId,
                accountName = accountName,
                fileIds = fileIds,
            )
        )
        exportJobId
    }

    /**
     * Claims a selection again whose picker was opened before this process was started.
     */
    fun retainPendingExport(exportJobId: String) {
        LIVE_JOB_IDS.add(exportJobId)
    }

    @VisibleForTesting
    fun forgetLiveJobs() {
        LIVE_JOB_IDS.clear()
    }

    /**
     * Removes a selection whose picker was cancelled. A job that already has a target URI belongs
     * to WorkManager and is left alone.
     */
    fun discardPendingExport(exportJobId: String) {
        synchronized(ENQUEUE_LOCK) {
            exportJobRepository.getExportJobById(exportJobId)
                ?.takeIf { it.targetFolderTreeUri.isBlank() }
                ?.let {
                    exportJobRepository.deleteExportJobById(exportJobId)
                    LIVE_JOB_IDS.remove(exportJobId)
                }
        }
    }

    // Collecting jobs without work and attaching work to the prepared job must not interleave.
    override fun run(params: Params) = synchronized(ENQUEUE_LOCK) { enqueueExport(params) }

    private fun enqueueExport(params: Params) {
        if (params.targetFolderTreeUri.isBlank()) return

        val preparedJob = exportJobRepository.getExportJobById(params.exportJobId) ?: run {
            LIVE_JOB_IDS.remove(params.exportJobId)
            Timber.e("The pending export job ${params.exportJobId} does not exist, nothing is enqueued")
            return
        }
        if (preparedJob.fileIds.isEmpty()) return

        deleteAbandonedExportJobs(preparedJob.accountName)

        try {
            enqueueWork(preparedJob.copy(targetFolderTreeUri = params.targetFolderTreeUri))
        } catch (throwable: Throwable) {
            // A job that never got its work would wait for nothing until the next export collects it.
            exportJobRepository.deleteExportJobById(params.exportJobId)
            throw throwable
        } finally {
            LIVE_JOB_IDS.remove(params.exportJobId)
        }
    }

    private fun enqueueWork(exportJob: OCExportJob) {
        val exportJobId = exportJob.id
        if (!exportJobRepository.updateExportJobIfExists(exportJob)) {
            Timber.w("The export job $exportJobId was removed together with its account, nothing is enqueued")
            return
        }

        val inputData = workDataOf(
            ExportFilesToDeviceWorker.KEY_PARAM_EXPORT_JOB_ID to exportJobId,
        )

        val exportWork = OneTimeWorkRequestBuilder<ExportFilesToDeviceWorker>()
            .setInputData(inputData)
            .addTag(exportJob.accountName)
            // A bare numeric tag is the namespace of the transfer ids (see ClearFailedTransfersUseCase),
            // so the job id is prefixed to keep exports out of it.
            .addTag(EXPORT_JOB_TAG_PREFIX + exportJobId)
            .build()

        // The unique name is the job, exactly as the upload use cases key theirs by transfer id.
        // Exports must not be chained: a work whose predecessor failed is never run by
        // WorkManager, so one item that could not be exported would silently swallow the whole
        // next export. Exports running next to each other cannot lose anything, each one only
        // writes into a folder or document it created itself.
        val uniqueWorkName = EXPORT_WORK_NAME_PREFIX + exportJobId
        workManager.enqueueUniqueWork(uniqueWorkName, ExistingWorkPolicy.KEEP, exportWork)
        // In WorkManager 2.8.1 enqueueUniqueWork and getWorkInfosByTag go to the same serial task
        // executor, so once this returns deleteAbandonedExportJobs sees the work of this job.
        Timber.i("Export of ${exportJob.fileIds.size} item(s) to a device folder has been enqueued as job $exportJobId.")
    }

    /**
     * Removes the jobs of this account whose work does not exist anymore.
     *
     * A job is normally consumed by the worker itself, but work that is cancelled before it ever
     * runs (or while it runs, which the worker survives on purpose so that it can be run again)
     * leaves its job behind. Nothing else prunes them, so they are collected here. Missing work
     * alone does not make a job abandoned, though: one that is still waiting for the folder picker
     * never had any, so [LIVE_JOB_IDS] has to say which jobs are still being used.
     */
    private fun deleteAbandonedExportJobs(accountName: String) {
        val storedJobIds = exportJobRepository.getExportJobIdsForAccount(accountName)
        if (storedJobIds.isEmpty()) return

        val pendingJobIds = runCatching {
            workManager.getWorkInfosByTag(accountName).get()
                .filterNot { it.state.isFinished }
                .flatMap { workInfo -> workInfo.tags.mapNotNull { it.removePrefixOrNull(EXPORT_JOB_TAG_PREFIX) } }
                .toSet()
        }.getOrElse {
            // Without the state of the work nothing may be removed, a job of a running export
            // would be taken away from it.
            Timber.w(it, "Could not read the state of the exports of the account, no job is removed")
            return
        }

        storedJobIds.filterNot { LIVE_JOB_IDS.contains(it) || pendingJobIds.contains(it) }.forEach { abandonedJobId ->
            Timber.i("Export job $abandonedJobId has no work anymore, it is removed")
            exportJobRepository.deleteExportJobById(abandonedJobId)
        }
    }

    private fun String.removePrefixOrNull(prefix: String): String? =
        if (startsWith(prefix)) substring(prefix.length) else null

    data class Params(
        val exportJobId: String,
        val targetFolderTreeUri: String,
    )

    companion object {
        private const val EXPORT_JOB_TAG_PREFIX = "export_job_"
        private const val EXPORT_WORK_NAME_PREFIX = "export_to_device_"
        private val ENQUEUE_LOCK = Any()

        // The use case is injected per use, so this has to be static. Job ids are never used twice,
        // so a leftover entry can only ever protect a job that is gone anyway.
        private val LIVE_JOB_IDS: MutableSet<String> = ConcurrentHashMap.newKeySet()
    }
}
