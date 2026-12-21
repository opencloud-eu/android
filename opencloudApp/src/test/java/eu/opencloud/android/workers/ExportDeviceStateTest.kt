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

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import eu.opencloud.android.utils.DOWNLOAD_NOTIFICATION_CHANNEL_ID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
class ExportDeviceStateTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val notificationManager = context.getSystemService(NotificationManager::class.java)

    @Test
    fun `a network that reaches the internet counts as online`() {
        activeNetworkHas(NetworkCapabilities.NET_CAPABILITY_INTERNET, NetworkCapabilities.NET_CAPABILITY_VALIDATED)

        assertTrue(ExportWork.isOnline(context))
    }

    @Test
    fun `a network behind a sign-in page does not count as online`() {
        activeNetworkHas(NetworkCapabilities.NET_CAPABILITY_INTERNET, NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)

        assertFalse(ExportWork.isOnline(context))
    }

    @Test
    fun `a local network without internet access counts as online`() {
        activeNetworkHas(NetworkCapabilities.NET_CAPABILITY_INTERNET)

        assertTrue(ExportWork.isOnline(context))
    }

    @Test
    fun `the result is notified when notifications and the download channel are on`() {
        downloadChannel(NotificationManager.IMPORTANCE_LOW)

        assertTrue(ExportWork.notifiesResult(context))
    }

    @Test
    fun `the result is not notified when notifications are off`() {
        downloadChannel(NotificationManager.IMPORTANCE_LOW)
        shadowOf(notificationManager).setNotificationsEnabled(false)

        assertFalse(ExportWork.notifiesResult(context))
    }

    @Test
    fun `the result is not notified when only the download channel is off`() {
        downloadChannel(NotificationManager.IMPORTANCE_NONE)

        assertFalse(ExportWork.notifiesResult(context))
    }

    private fun activeNetworkHas(vararg capabilities: Int) {
        val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
        val networkCapabilities = ShadowNetworkCapabilities.newInstance()
        capabilities.forEach { shadowOf(networkCapabilities).addCapability(it) }
        shadowOf(connectivityManager).setNetworkCapabilities(connectivityManager.activeNetwork, networkCapabilities)
    }

    private fun downloadChannel(importance: Int) {
        notificationManager.createNotificationChannel(NotificationChannel(DOWNLOAD_NOTIFICATION_CHANNEL_ID, "Downloads", importance))
    }
}
