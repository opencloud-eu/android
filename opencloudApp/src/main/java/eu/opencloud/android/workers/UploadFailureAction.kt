package eu.opencloud.android.workers

import eu.opencloud.android.domain.exceptions.CancelledException
import eu.opencloud.android.domain.exceptions.ForbiddenException
import eu.opencloud.android.domain.exceptions.LocalFileNotFoundException
import eu.opencloud.android.domain.exceptions.NetworkErrorException
import eu.opencloud.android.domain.exceptions.NoConnectionWithServerException
import eu.opencloud.android.domain.exceptions.NoNetworkConnectionException
import eu.opencloud.android.domain.exceptions.OAuth2ErrorAccessDeniedException
import eu.opencloud.android.domain.exceptions.OAuth2ErrorException
import eu.opencloud.android.domain.exceptions.QuotaExceededException
import eu.opencloud.android.domain.exceptions.ServerConnectionTimeoutException
import eu.opencloud.android.domain.exceptions.ServerNotReachableException
import eu.opencloud.android.domain.exceptions.ServerResponseTimeoutException
import eu.opencloud.android.domain.exceptions.ServiceUnavailableException
import eu.opencloud.android.domain.exceptions.SpecificForbiddenException
import eu.opencloud.android.domain.exceptions.SpecificServiceUnavailableException
import eu.opencloud.android.domain.exceptions.TooEarlyException
import eu.opencloud.android.domain.exceptions.UnauthorizedException
import eu.opencloud.android.domain.exceptions.UnhandledHttpCodeException
import kotlinx.coroutines.CancellationException
import java.io.FileNotFoundException
import java.io.IOException

internal enum class UploadFailureAction { RETRY, FAIL, FALLBACK }

/**
 * WorkManager counts every run, restarts after a stop included, so this bounds stops and retries together.
 * With the 10 s exponential backoff (capped at 5 h by WorkManager), this many back-to-back retries span about a day.
 * After that a retryable error is reported as a failure, which the user can still retry by hand.
 */
internal const val MAX_UPLOAD_RUN_ATTEMPTS = 15

// Answers that mean "try again later": overload, maintenance, or a proxy whose backend is restarting.
private val TRANSIENT_HTTP_CODES = setOf(408, 429, 500, 502, 503, 504)

// Bounded so that a malformed cause cycle cannot hang the classifier.
private const val MAX_CAUSE_DEPTH = 16

internal fun Throwable.causeChain(): Sequence<Throwable> = generateSequence(this) { it.cause }.take(MAX_CAUSE_DEPTH)

// RemoteOperationHandler translates network errors into domain exceptions without an IOException cause.
internal fun Throwable.uploadFailureAction(): UploadFailureAction {
    var action = UploadFailureAction.FALLBACK
    for (error in causeChain()) {
        when {
            error.isPermanentUploadError() -> action = UploadFailureAction.FAIL
            error.isTransientUploadError() -> if (action != UploadFailureAction.FAIL) action = UploadFailureAction.RETRY
        }
    }
    return action
}

private fun Throwable.isPermanentUploadError(): Boolean = when (this) {
    is UnauthorizedException, is OAuth2ErrorException, is OAuth2ErrorAccessDeniedException,
    is ForbiddenException, is SpecificForbiddenException, is SecurityException,
    is QuotaExceededException, is LocalFileNotFoundException, is FileNotFoundException -> true
    else -> false
}

private fun Throwable.isTransientUploadError(): Boolean = when (this) {
    // Every caller checks for a stopped worker first, so a CancellationException seen here is a stray one
    // from the transport. Letting it escape doWork() would end the work as FAILED with the transfer stuck in progress.
    is CancellationException, is CancelledException, is IOException,
    is NoConnectionWithServerException, is NoNetworkConnectionException, is ServerNotReachableException,
    is ServerConnectionTimeoutException, is ServerResponseTimeoutException, is NetworkErrorException,
    is ServiceUnavailableException, is SpecificServiceUnavailableException, is TooEarlyException -> true
    is UnhandledHttpCodeException -> httpCode in TRANSIENT_HTTP_CODES
    else -> false
}
