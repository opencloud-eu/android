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

import eu.opencloud.android.domain.exceptions.NetworkErrorException
import eu.opencloud.android.domain.exceptions.NoConnectionWithServerException
import eu.opencloud.android.domain.exceptions.NoNetworkConnectionException
import eu.opencloud.android.domain.exceptions.ServerConnectionTimeoutException
import eu.opencloud.android.domain.exceptions.ServerNotReachableException
import eu.opencloud.android.domain.exceptions.ServerResponseTimeoutException
import eu.opencloud.android.domain.exceptions.ServiceUnavailableException
import eu.opencloud.android.domain.exceptions.SpecificServiceUnavailableException
import eu.opencloud.android.domain.exceptions.TooEarlyException
import eu.opencloud.android.domain.exceptions.UnhandledHttpCodeException
import eu.opencloud.android.lib.common.network.CertificateCombinedException
import java.io.IOException

// A proxy answers 502 and 504 while its backend restarts, 429 asks to come back later.
private val TEMPORARY_HTTP_CODES = setOf(429, 502, 504)

/**
 * Whether [throwable] is a server or network failure that goes away by itself. The export is then
 * run again later instead of failing the files that were due while it lasted.
 */
internal fun isTemporaryExportFailure(throwable: Throwable?): Boolean = when (throwable) {
    null -> false
    is IOException,
    is NoConnectionWithServerException,
    is NoNetworkConnectionException,
    is ServerNotReachableException,
    is ServerConnectionTimeoutException,
    is ServerResponseTimeoutException,
    is ServiceUnavailableException,
    is SpecificServiceUnavailableException,
    is TooEarlyException,
    is NetworkErrorException -> true
    is UnhandledHttpCodeException -> throwable.httpCode in TEMPORARY_HTTP_CODES
    // A hostname that does not match the certificate arrives with an SSLPeerUnverifiedException
    // as its cause, which is an IOException, and it will not match any better next time.
    is CertificateCombinedException -> false
    else -> isTemporaryExportFailure(throwable.cause?.takeUnless { it === throwable })
}
