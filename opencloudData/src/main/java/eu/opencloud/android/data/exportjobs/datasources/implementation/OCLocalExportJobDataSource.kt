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
package eu.opencloud.android.data.exportjobs.datasources.implementation

import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.JsonClass
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.Moshi
import eu.opencloud.android.data.exportjobs.datasources.LocalExportJobDataSource
import eu.opencloud.android.domain.exportjobs.model.OCExportJob
import timber.log.Timber
import java.io.File
import java.io.IOException

/**
 * Keeps every export job in a JSON file of its own, named after the job id. A job only lives
 * until its export is done, so it needs no table and no migration.
 */
class OCLocalExportJobDataSource(
    private val directory: File,
) : LocalExportJobDataSource {

    @Synchronized
    override fun saveExportJob(exportJob: OCExportJob) {
        write(exportJob)
    }

    // Checked and written under the same lock that removing the jobs of an account takes.
    @Synchronized
    override fun updateExportJobIfExists(exportJob: OCExportJob): Boolean {
        if (!jobFile(exportJob.id).isFile) return false
        write(exportJob)
        return true
    }

    @Synchronized
    override fun updateExportJobOfRun(exportJob: OCExportJob, run: String): Boolean {
        if (read(jobFile(exportJob.id))?.activeRun != run) return false
        write(exportJob)
        return true
    }

    private fun write(exportJob: OCExportJob) {
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IOException("Could not create the export job folder ${directory.absolutePath}")
        }
        // Written aside and renamed, so a reader never sees half a job.
        val partialFile = File(directory, exportJob.id + PARTIAL_SUFFIX)
        partialFile.writeText(adapter.toJson(ExportJobJson.from(exportJob)))
        if (!partialFile.renameTo(jobFile(exportJob.id))) {
            partialFile.delete()
            throw IOException("Could not store the export job ${exportJob.id}")
        }
    }

    @Synchronized
    override fun getExportJobById(id: String): OCExportJob? = read(jobFile(id))

    @Synchronized
    override fun getExportJobIdsForAccount(accountName: String): List<String> =
        jobFiles().mapNotNull(::read).filter { it.accountName == accountName }.map { it.id }

    @Synchronized
    override fun deleteExportJobById(id: String) {
        jobFile(id).delete()
    }

    @Synchronized
    override fun deleteExportJobsForAccount(accountName: String) {
        jobFiles().filter { read(it)?.accountName == accountName }.forEach { it.delete() }
    }

    private fun jobFile(id: String) = File(directory, id + JOB_SUFFIX)

    private fun jobFiles(): List<File> =
        directory.listFiles { file -> file.name.endsWith(JOB_SUFFIX) }.orEmpty().toList()

    private fun read(file: File): OCExportJob? {
        if (!file.isFile) return null
        return try {
            adapter.fromJson(file.readText())?.toModel()
        } catch (exception: IOException) {
            Timber.w(exception, "The export job file ${file.name} cannot be read")
            null
        } catch (exception: JsonDataException) {
            Timber.w(exception, "The export job file ${file.name} is not a valid job")
            null
        }
    }

    @JsonClass(generateAdapter = true)
    internal data class ExportJobJson(
        val id: String,
        val accountName: String,
        val fileIds: List<Long>,
        val targetFolderTreeUri: String,
        val exportRootUri: String,
        val attemptCount: Int,
        val temporaryFailureCount: Int = 0,
        val writtenDocuments: Map<String, Long> = emptyMap(),
        val activeRun: String = "",
    ) {
        fun toModel() = OCExportJob(
            id = id,
            accountName = accountName,
            fileIds = fileIds,
            targetFolderTreeUri = targetFolderTreeUri,
            exportRootUri = exportRootUri,
            attemptCount = attemptCount,
            temporaryFailureCount = temporaryFailureCount,
            writtenDocuments = writtenDocuments,
            activeRun = activeRun,
        )

        companion object {
            fun from(exportJob: OCExportJob) = ExportJobJson(
                id = exportJob.id,
                accountName = exportJob.accountName,
                fileIds = exportJob.fileIds,
                targetFolderTreeUri = exportJob.targetFolderTreeUri,
                exportRootUri = exportJob.exportRootUri,
                attemptCount = exportJob.attemptCount,
                temporaryFailureCount = exportJob.temporaryFailureCount,
                writtenDocuments = exportJob.writtenDocuments,
                activeRun = exportJob.activeRun,
            )
        }
    }

    companion object {
        const val EXPORT_JOBS_FOLDER = "export_jobs"
        private const val JOB_SUFFIX = ".json"
        private const val PARTIAL_SUFFIX = ".json.tmp"
        private val adapter: JsonAdapter<ExportJobJson> = Moshi.Builder().build().adapter(ExportJobJson::class.java)
    }
}
