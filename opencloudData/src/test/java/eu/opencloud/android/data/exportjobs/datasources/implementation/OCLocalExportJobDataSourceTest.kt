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

import eu.opencloud.android.domain.exportjobs.model.OCExportJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OCLocalExportJobDataSourceTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var directory: File
    private lateinit var dataSource: OCLocalExportJobDataSource

    private val job = OCExportJob(
        id = "0b5f4c1e-8d0a-4e57-9a43-2f6f3b7f0c11",
        accountName = "user@cloud.example",
        fileIds = listOf(3L, 5L, 8L),
        targetFolderTreeUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload",
        exportRootUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload/document/primary%3ADownload%2Freport.pdf",
        attemptCount = 2,
        temporaryFailureCount = 4,
        writtenDocuments = mapOf(
            "content://com.android.externalstorage.documents/tree/primary%3ADownload/document/primary%3ADownload%2Freport.pdf" to 1766390400000L,
        ),
        activeRun = "5d0a9c3e-2b1f-4f7a-8e6d-9c4b3a2f1e0d",
    )

    @Before
    fun setUp() {
        directory = File(temporaryFolder.root, "export_jobs")
        dataSource = OCLocalExportJobDataSource(directory)
    }

    @Test
    fun `a saved job is read back unchanged`() {
        dataSource.saveExportJob(job)

        assertEquals(job, dataSource.getExportJobById(job.id))
    }

    @Test
    fun `saving a job again replaces it`() {
        dataSource.saveExportJob(job)
        dataSource.saveExportJob(job.copy(attemptCount = 3))

        assertEquals(3, dataSource.getExportJobById(job.id)?.attemptCount)
        assertEquals(listOf(job.id), dataSource.getExportJobIdsForAccount(job.accountName))
    }

    @Test
    fun `updating a stored job replaces it`() {
        dataSource.saveExportJob(job)

        val updated = dataSource.updateExportJobIfExists(job.copy(attemptCount = 3))

        assertTrue(updated)
        assertEquals(3, dataSource.getExportJobById(job.id)?.attemptCount)
    }

    @Test
    fun `updating a job that was removed does not bring it back`() {
        dataSource.saveExportJob(job)
        dataSource.deleteExportJobsForAccount(job.accountName)

        val updated = dataSource.updateExportJobIfExists(job.copy(attemptCount = 3))

        assertFalse(updated)
        assertNull(dataSource.getExportJobById(job.id))
    }

    @Test
    fun `the run a job names updates it`() {
        dataSource.saveExportJob(job)

        val updated = dataSource.updateExportJobOfRun(job.copy(attemptCount = 3), job.activeRun)

        assertTrue(updated)
        assertEquals(3, dataSource.getExportJobById(job.id)?.attemptCount)
    }

    @Test
    fun `a run that another run took the job from does not overwrite it`() {
        val nextRun = job.copy(activeRun = "0b6f2e7d-3c4a-4e1b-9a8d-7f6e5d4c3b2a")
        dataSource.saveExportJob(nextRun)

        val updated = dataSource.updateExportJobOfRun(job.copy(attemptCount = 3), job.activeRun)

        assertFalse(updated)
        assertEquals(nextRun, dataSource.getExportJobById(job.id))
    }

    @Test
    fun `an unknown job is null`() {
        assertNull(dataSource.getExportJobById("c2a1d5a0-1b7e-4a52-a7f3-2d8f6f9a1e44"))
    }

    @Test
    fun `only the jobs of the given account are listed`() {
        val otherJob = job.copy(id = "6d7e2b9a-3c4f-4f0e-8b1a-9e2c5d7f1a33", accountName = "other@cloud.example")
        dataSource.saveExportJob(job)
        dataSource.saveExportJob(otherJob)

        assertEquals(listOf(job.id), dataSource.getExportJobIdsForAccount(job.accountName))
    }

    @Test
    fun `a deleted job is gone and leaves no file behind`() {
        dataSource.saveExportJob(job)

        dataSource.deleteExportJobById(job.id)

        assertNull(dataSource.getExportJobById(job.id))
        assertTrue(directory.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `deleting the jobs of an account keeps those of other accounts`() {
        val otherJob = job.copy(id = "6d7e2b9a-3c4f-4f0e-8b1a-9e2c5d7f1a33", accountName = "other@cloud.example")
        dataSource.saveExportJob(job)
        dataSource.saveExportJob(otherJob)

        dataSource.deleteExportJobsForAccount(job.accountName)

        assertNull(dataSource.getExportJobById(job.id))
        assertEquals(otherJob, dataSource.getExportJobById(otherJob.id))
    }

    @Test
    fun `an unreadable job file is ignored`() {
        dataSource.saveExportJob(job)
        File(directory, "${job.id}.json").writeText("{\"id\":\"${job.id}\",\"accountName\":")

        assertNull(dataSource.getExportJobById(job.id))
        assertTrue(dataSource.getExportJobIdsForAccount(job.accountName).isEmpty())
    }

    @Test
    fun `a job that was never fully written is not listed`() {
        directory.mkdirs()
        File(directory, "${job.id}.json.tmp").writeText("{}")

        assertTrue(dataSource.getExportJobIdsForAccount(job.accountName).isEmpty())
    }
}
