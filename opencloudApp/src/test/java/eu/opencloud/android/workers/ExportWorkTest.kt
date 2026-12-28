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

import androidx.work.NetworkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ExportWorkTest {

    @Test
    fun `a new export runs without a network, local copies can be saved offline`() {
        val request = ExportWork.request(JOB_ID, ACCOUNT_NAME)

        assertEquals(NetworkType.NOT_REQUIRED, request.workSpec.constraints.requiredNetworkType)
    }

    @Test
    fun `a retried export waits for a network and keeps its identity`() {
        val workId = UUID.randomUUID()

        val request = ExportWork.request(JOB_ID, ACCOUNT_NAME, workId = workId, waitForNetwork = true)

        assertEquals(workId, request.id)
        assertEquals(NetworkType.CONNECTED, request.workSpec.constraints.requiredNetworkType)
        assertEquals(JOB_ID, request.workSpec.input.getString(ExportFilesToDeviceWorker.KEY_PARAM_EXPORT_JOB_ID))
        assertTrue(request.tags.containsAll(listOf(ACCOUNT_NAME, ExportWork.TAG, ExportWork.JOB_TAG_PREFIX + JOB_ID)))
    }

    @Test
    fun `the job id is read back from the tags of its work`() {
        val request = ExportWork.request(JOB_ID, ACCOUNT_NAME)

        assertEquals(JOB_ID, ExportWork.jobId(request.tags))
    }

    companion object {
        private const val JOB_ID = "8d3e"
        private const val ACCOUNT_NAME = "admin@cloud.example.com"
    }
}
