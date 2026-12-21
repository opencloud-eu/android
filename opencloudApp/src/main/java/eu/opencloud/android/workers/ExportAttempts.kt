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

/**
 * Counts how often an export was started since it last completed a file. A stopped export keeps
 * its job so that it can go on, which would let one that can never finish run forever without the
 * user being told. WorkManager does not count a run it interrupted itself, so the count is kept in
 * the job. A completed file starts it again, since Android 15 stops a big export after six hours in
 * the foreground and then every ten minutes.
 *
 * A run that ended on a temporary failure gives its attempt back, a server that is down for a while
 * must not use up the attempts. Those runs are counted on their own instead, and with WorkManager's
 * backoff it takes eight hours or more of them before the export is given up.
 */
internal object ExportAttempts {
    const val MAX_ATTEMPTS = 5
    const val MAX_TEMPORARY_FAILURES = 10

    fun start(job: OCExportJob): OCExportJob? =
        (job.attemptCount + 1).takeIf { it <= MAX_ATTEMPTS }?.let { job.copy(attemptCount = it) }

    fun temporaryFailure(job: OCExportJob): OCExportJob? =
        (job.temporaryFailureCount + 1).takeIf { it <= MAX_TEMPORARY_FAILURES }
            ?.let { takeBack(job).copy(temporaryFailureCount = it) }

    fun progress(job: OCExportJob): OCExportJob = job.copy(attemptCount = 0, temporaryFailureCount = 0)

    fun takeBack(job: OCExportJob): OCExportJob = job.copy(attemptCount = (job.attemptCount - 1).coerceAtLeast(0))
}
