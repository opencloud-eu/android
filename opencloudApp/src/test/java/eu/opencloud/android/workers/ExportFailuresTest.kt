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

import eu.opencloud.android.domain.exceptions.ServiceUnavailableException
import eu.opencloud.android.domain.exceptions.TooEarlyException
import eu.opencloud.android.domain.exceptions.UnhandledHttpCodeException
import eu.opencloud.android.domain.exceptions.UnknownErrorException
import eu.opencloud.android.lib.common.network.CertificateCombinedException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import javax.net.ssl.SSLPeerUnverifiedException

class ExportFailuresTest {

    @Test
    fun `a bad gateway, a gateway timeout and too many requests are temporary`() {
        listOf(429, 502, 504).forEach { httpCode ->
            assertTrue("HTTP $httpCode", isTemporaryExportFailure(UnhandledHttpCodeException(httpCode)))
        }
    }

    @Test
    fun `an internal server error is final`() {
        assertFalse(isTemporaryExportFailure(UnhandledHttpCodeException(500)))
    }

    @Test
    fun `an unavailable service and a broken connection are temporary`() {
        assertTrue(isTemporaryExportFailure(ServiceUnavailableException()))
        assertTrue(isTemporaryExportFailure(IOException()))
    }

    @Test
    fun `a file the server is still processing is temporary`() {
        assertTrue(isTemporaryExportFailure(TooEarlyException()))
    }

    @Test
    fun `a temporary failure is found behind its wrapper`() {
        assertTrue(isTemporaryExportFailure(IllegalStateException(UnhandledHttpCodeException(502))))
    }

    @Test
    fun `a certificate that does not match the server is final`() {
        val hostnameMismatch = CertificateCombinedException(null).apply {
            initCause(SSLPeerUnverifiedException("Hostname cloud.example.com not verified"))
        }

        assertFalse(isTemporaryExportFailure(hostnameMismatch))
    }

    @Test
    fun `an unknown error is final`() {
        assertFalse(isTemporaryExportFailure(UnknownErrorException()))
        assertFalse(isTemporaryExportFailure(null))
    }
}
