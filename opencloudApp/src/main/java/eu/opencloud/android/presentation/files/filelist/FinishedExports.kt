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
import java.util.UUID

/**
 * Tells which export result to report since the work was last looked at, so the file list can show
 * it when notifications are not allowed. An export that had already finished when it was first seen
 * is left out, its result belongs to an earlier visit. A cancelled one was stopped on purpose.
 */
class FinishedExports {
    private val unfinished = HashSet<UUID>()

    // Only one snackbar can be read at a time, so of several results a failure is the one reported.
    fun newlyFinished(works: List<WorkInfo>): WorkInfo.State? {
        val finished = works.filter { it.state.isFinished && unfinished.remove(it.id) }
        works.filterNot { it.state.isFinished }.mapTo(unfinished) { it.id }
        val states = finished.map { it.state }.filter { it != WorkInfo.State.CANCELLED }
        return states.find { it == WorkInfo.State.FAILED } ?: states.firstOrNull()
    }
}
