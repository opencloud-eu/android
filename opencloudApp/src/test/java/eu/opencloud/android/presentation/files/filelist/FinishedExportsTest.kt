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
package eu.opencloud.android.presentation.files.filelist

import androidx.work.WorkInfo
import androidx.work.WorkInfo.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

class FinishedExportsTest {

    private val finishedExports = FinishedExports()
    private val workId = UUID.randomUUID()

    @Test
    fun `an export that finishes while it is watched is reported once`() {
        finishedExports.newlyFinished(listOf(work(State.RUNNING)))

        assertEquals(State.FAILED, finishedExports.newlyFinished(listOf(work(State.FAILED))))
        assertNull(finishedExports.newlyFinished(listOf(work(State.FAILED))))
    }

    @Test
    fun `an export that had finished before it was watched is not reported`() {
        assertNull(finishedExports.newlyFinished(listOf(work(State.SUCCEEDED))))
    }

    @Test
    fun `an export that was waiting for a retry is reported when it succeeds`() {
        finishedExports.newlyFinished(listOf(work(State.ENQUEUED)))
        finishedExports.newlyFinished(listOf(work(State.RUNNING)))

        assertEquals(State.SUCCEEDED, finishedExports.newlyFinished(listOf(work(State.SUCCEEDED))))
    }

    @Test
    fun `a cancelled export is not reported`() {
        finishedExports.newlyFinished(listOf(work(State.RUNNING)))

        assertNull(finishedExports.newlyFinished(listOf(work(State.CANCELLED))))
    }

    @Test
    fun `of two exports that finish together the failed one is reported`() {
        val otherId = UUID.randomUUID()
        finishedExports.newlyFinished(listOf(work(State.RUNNING), WorkInfo(otherId, State.RUNNING, emptySet())))

        val reported = finishedExports.newlyFinished(listOf(WorkInfo(otherId, State.SUCCEEDED, emptySet()), work(State.FAILED)))

        assertEquals(State.FAILED, reported)
    }

    private fun work(state: State) = WorkInfo(workId, state, emptySet())
}
