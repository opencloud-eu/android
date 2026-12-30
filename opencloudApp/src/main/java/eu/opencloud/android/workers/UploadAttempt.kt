package eu.opencloud.android.workers

import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker.Result
import eu.opencloud.android.domain.transfers.TransferRepository
import eu.opencloud.android.domain.transfers.model.TransferResult
import eu.opencloud.android.domain.transfers.model.TransferStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import timber.log.Timber

internal suspend fun CoroutineWorker.ensureUploadActive() {
    currentCoroutineContext().ensureActive()
    if (isStopped) throw CancellationException("Upload worker stopped")
}

internal suspend fun CoroutineWorker.runUploadAttempt(
    uploadId: Long,
    status: TransferStatus,
    repository: TransferRepository,
    notifyFailure: (Throwable) -> Unit,
    onSuccess: () -> Unit,
    upload: suspend (CoroutineScope) -> Unit,
): Result {
    // WorkManager may replay a stopped request after the server already acknowledged the upload.
    if (status == TransferStatus.TRANSFER_SUCCEEDED) return Result.success()

    val progressScope = CoroutineScope(Dispatchers.IO + SupervisorJob(currentCoroutineContext().job))
    try {
        ensureUploadActive()
        repository.updateTransferStatusToInProgressById(uploadId)
        upload(progressScope)
    } catch (error: Throwable) {
        Timber.w(
            "Upload id=%d attempt=%d exception=%s cause=%s stopped=%b",
            uploadId, runAttemptCount + 1, error.javaClass.simpleName,
            error.causeChain().last().javaClass.simpleName, isStopped,
        )
        // A stopped request belongs to WorkManager. Explicit cancellation also deletes the transfer.
        ensureUploadActive()
        if (error.uploadFailureAction() == UploadFailureAction.RETRY) {
            if (runAttemptCount + 1 < MAX_UPLOAD_RUN_ATTEMPTS) {
                repository.updateTransferStatusToEnqueuedById(uploadId)
                return Result.retry()
            }
            Timber.w("Upload id=%d still failing after %d runs, reporting it as failed", uploadId, runAttemptCount + 1)
        }
        repository.updateTransferWhenFinished(
            id = uploadId,
            status = TransferStatus.TRANSFER_FAILED,
            transferEndTimestamp = System.currentTimeMillis(),
            lastResult = TransferResult.fromThrowable(error),
        )
        notifyFailure(error)
        return Result.failure()
    } finally {
        progressScope.cancel()
    }

    repository.updateTransferWhenFinished(
        id = uploadId,
        status = TransferStatus.TRANSFER_SUCCEEDED,
        transferEndTimestamp = System.currentTimeMillis(),
        lastResult = TransferResult.UPLOADED,
    )
    onSuccess()
    return Result.success()
}
