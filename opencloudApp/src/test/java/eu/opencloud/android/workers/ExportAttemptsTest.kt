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

import eu.opencloud.android.domain.exportjobs.model.OCExportJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExportAttemptsTest {

    private val job = OCExportJob(id = "job", accountName = "account", fileIds = listOf(1L))

    @Test
    fun `every start is counted`() {
        assertEquals(1, ExportAttempts.start(job)?.attemptCount)
    }

    @Test
    fun `an export started too often without completing a file is given up`() {
        assertNull(ExportAttempts.start(job.copy(attemptCount = ExportAttempts.MAX_ATTEMPTS)))
    }

    @Test
    fun `a run that lost its connection does not count`() {
        val started = ExportAttempts.start(job.copy(attemptCount = 2))!!

        assertEquals(2, ExportAttempts.takeBack(started).attemptCount)
    }

    @Test
    fun `a run that completed a file before it lost its connection keeps the count at zero`() {
        assertEquals(0, ExportAttempts.takeBack(job.copy(attemptCount = 0)).attemptCount)
    }

    @Test
    fun `a temporary failure gives the attempt back and is counted on its own`() {
        val failed = ExportAttempts.temporaryFailure(job.copy(attemptCount = 2, temporaryFailureCount = 1))!!

        assertEquals(1, failed.attemptCount)
        assertEquals(2, failed.temporaryFailureCount)
    }

    @Test
    fun `an export that keeps failing temporarily is given up`() {
        assertNull(ExportAttempts.temporaryFailure(job.copy(temporaryFailureCount = ExportAttempts.MAX_TEMPORARY_FAILURES)))
    }

    @Test
    fun `a completed file starts both counts again`() {
        val progressed = ExportAttempts.progress(job.copy(attemptCount = 3, temporaryFailureCount = 4))

        assertEquals(0, progressed.attemptCount)
        assertEquals(0, progressed.temporaryFailureCount)
    }
}
