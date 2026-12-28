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

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.workDataOf
import eu.opencloud.android.utils.DOWNLOAD_NOTIFICATION_CHANNEL_ID
import java.util.UUID

/**
 * The work request of an export. A new export may run offline, files already on the device can be
 * saved without a server. Once a run failed while the device was offline, the next one waits for a
 * connection.
 */
internal object ExportWork {
    const val TAG = "export_to_device"

    // A bare numeric tag is the namespace of the transfer ids (see ClearFailedTransfersUseCase),
    // so the job id is prefixed to keep exports out of it.
    const val JOB_TAG_PREFIX = "export_job_"

    fun request(
        exportJobId: String,
        accountName: String,
        workId: UUID? = null,
        waitForNetwork: Boolean = false,
    ): OneTimeWorkRequest = OneTimeWorkRequestBuilder<ExportFilesToDeviceWorker>()
        .setInputData(workDataOf(ExportFilesToDeviceWorker.KEY_PARAM_EXPORT_JOB_ID to exportJobId))
        .addTag(accountName)
        .addTag(TAG)
        .addTag(JOB_TAG_PREFIX + exportJobId)
        .apply { workId?.let(::setId) }
        .setConstraints(
            Constraints.Builder()
                .setRequiredNetworkType(if (waitForNetwork) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED)
                .build()
        )
        .build()

    fun jobId(tags: Set<String>): String? =
        tags.firstOrNull { it.startsWith(JOB_TAG_PREFIX) }?.removePrefix(JOB_TAG_PREFIX)

    fun isOnline(context: Context): Boolean {
        val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
        // Only a network behind a sign-in page counts as offline. One that is not validated may still
        // reach a server in the same network, and the work would wait there for a validated one forever.
        return capabilities != null &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
    }

    fun notifiesResult(context: Context): Boolean {
        val notificationManager = NotificationManagerCompat.from(context)
        return notificationManager.areNotificationsEnabled() &&
            notificationManager.getNotificationChannelCompat(DOWNLOAD_NOTIFICATION_CHANNEL_ID)?.importance !=
            NotificationManagerCompat.IMPORTANCE_NONE
    }
}
