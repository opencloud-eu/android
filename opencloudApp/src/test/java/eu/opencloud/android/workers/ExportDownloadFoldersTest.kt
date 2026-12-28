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
package eu.opencloud.android.workers

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class ExportDownloadFoldersTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var accountFolder: File
    private val workId = UUID.randomUUID()

    @Before
    fun setUp() {
        accountFolder = temporaryFolder.newFolder()
    }

    @Test
    fun `the downloads of all earlier runs are deleted in every space`() {
        val withoutSpace = download(workId, "run1", accountFolder)
        val inSpace = download(workId, "run2", File(accountFolder, "space1"))

        ExportDownloadFolders.deleteAll(workId, accountFolder)

        assertFalse(withoutSpace.exists())
        assertFalse(inSpace.exists())
    }

    @Test
    fun `the downloads of other exports and pending uploads are kept`() {
        val otherExport = download(UUID.randomUUID(), "run1", File(accountFolder, "space1"))
        val upload = File(accountFolder, "space1/Photos/a.jpg").apply {
            parentFile?.mkdirs()
            writeText("a")
        }

        ExportDownloadFolders.deleteAll(workId, accountFolder)

        assertTrue(otherExport.exists())
        assertTrue(upload.exists())
    }

    @Test
    fun `an account without a temporary folder is fine`() {
        ExportDownloadFolders.deleteAll(workId, File(accountFolder, "missing"))
    }

    private fun download(workId: UUID, run: String, temporalFolder: File): File =
        ExportDownloadFolders.of(workId, run, temporalFolder).also {
            File(it, "Videos").mkdirs()
            File(it, "Videos/a.mp4").writeText("half")
        }
}
