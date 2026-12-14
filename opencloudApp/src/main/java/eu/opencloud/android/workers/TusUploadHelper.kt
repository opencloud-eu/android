package eu.opencloud.android.workers

import eu.opencloud.android.data.executeRemoteOperation
import eu.opencloud.android.domain.capabilities.model.OCCapability
import eu.opencloud.android.domain.exceptions.FileNotFoundException
import eu.opencloud.android.domain.transfers.TransferRepository
import eu.opencloud.android.domain.transfers.model.OCTransfer
import eu.opencloud.android.lib.common.OpenCloudClient
import eu.opencloud.android.lib.common.http.HttpConstants
import eu.opencloud.android.lib.common.network.OnDatatransferProgressListener
import eu.opencloud.android.lib.common.operations.RemoteOperationResult
import eu.opencloud.android.lib.resources.files.chunks.ChunkedUploadFromFileSystemOperation
import eu.opencloud.android.lib.resources.files.tus.CreateTusUploadRemoteOperation
import eu.opencloud.android.lib.resources.files.tus.GetTusUploadOffsetRemoteOperation
import eu.opencloud.android.lib.resources.files.tus.PatchTusUploadChunkRemoteOperation
import eu.opencloud.android.lib.resources.files.tus.TusChecksumHelper
import kotlinx.coroutines.CancellationException
import timber.log.Timber
import java.io.File
import kotlin.math.min

/**
 * Shared helper encapsulating the TUS upload flow so workers can reuse the same implementation.
 */
class TusUploadHelper(
    private val transferRepository: TransferRepository,
    private val isStopped: () -> Boolean = { false },
) {
    @Volatile
    private var cancelled = false
    @Volatile
    private var activePatchOperation: PatchTusUploadChunkRemoteOperation? = null

    fun cancel() {
        cancelled = true
        Timber.d("TUS: upload cancellation requested")
        activePatchOperation?.cancel()
    }

    private fun isCancelled(): Boolean = cancelled || isStopped()

    private fun ensureNotCancelled() {
        if (isCancelled()) throw CancellationException("TUS upload cancelled")
    }

    /**
     * Runs the full TUS upload flow. On success the method returns normally. On failure an exception
     * is thrown so the caller can decide whether to retry or surface the error.
     */
    @Throws(Exception::class)
    fun upload(
        client: OpenCloudClient,
        transfer: OCTransfer,
        uploadId: Long,
        localPath: String,
        remotePath: String,
        fileSize: Long,
        mimeType: String,
        lastModified: String?,
        tusSupport: OCCapability.TusSupport?,
        progressListener: OnDatatransferProgressListener?,
        progressCallback: ((Long, Long) -> Unit)? = null,
        spaceWebDavUrl: String? = null,
    ) : String? {
        ensureNotCancelled()
        val fileChecksum = TusChecksumHelper.parseStoredChecksum(transfer.tusUploadChecksum)
            ?.takeIf { it.uploadAlgorithm == TusChecksumHelper.SHA1_WIRE_ALGORITHM }
        Timber.d("TUS: starting upload for %s size=%d", remotePath, fileSize)

        val (resolvedTusUrl, createdOffset) = prepareUpload(
            client = client,
            transfer = transfer,
            uploadId = uploadId,
            localPath = localPath,
            remotePath = remotePath,
            fileSize = fileSize,
            mimeType = mimeType,
            lastModified = lastModified,
            spaceWebDavUrl = spaceWebDavUrl,
            fileChecksum = fileChecksum,
            tusSupport = tusSupport,
        )

        // A successful POST must be persisted even if the worker stopped while it was in flight.
        ensureNotCancelled()
        val offset = createdOffset ?: fetchCurrentOffset(client, resolvedTusUrl, uploadId)
        if (offset !in 0L..fileSize) {
            // This session cannot belong to the file we have (e.g. the source changed). Keeping it would
            // make every retry fail the same way, so drop it and let the next attempt start a new one.
            clearTusState(uploadId)
            throw java.io.IOException("TUS: invalid offset $offset for file size $fileSize")
        }
        Timber.d("TUS: resume offset %d / %d", offset, fileSize)
        progressCallback?.invoke(offset, fileSize)

        val (finalOffset, finalEtag) = performUploadLoop(
            client = client,
            resolvedTusUrl = resolvedTusUrl,
            localPath = localPath,
            fileSize = fileSize,
            tusSupport = tusSupport,
            progressListener = progressListener,
            progressCallback = progressCallback,
            initialOffset = offset,
            uploadId = uploadId,
            checksumAlgorithm = fileChecksum?.uploadAlgorithm,
        )

        // From here on the server holds every byte. A stop that arrives now must not turn a finished
        // upload into a cancelled one: a replay could find the session gone and upload the file again.
        verifyUploadCompletion(finalOffset, fileSize)

        val etag = finalizeEtag(client, remotePath, spaceWebDavUrl, finalEtag, fileSize)
        clearTusState(uploadId, checkCancelled = false)
        return etag
    }

    private fun prepareUpload(
        client: OpenCloudClient,
        transfer: OCTransfer,
        uploadId: Long,
        localPath: String,
        remotePath: String,
        fileSize: Long,
        mimeType: String,
        lastModified: String?,
        spaceWebDavUrl: String?,
        fileChecksum: TusChecksumHelper.StoredChecksum?,
        tusSupport: OCCapability.TusSupport?,
    ): Pair<String, Long?> {
        var tusUrl = transfer.tusUploadUrl
        var createdOffset: Long? = null

        if (tusUrl.isNullOrBlank()) {
            val fileName = File(remotePath).name
            val metadata = linkedMapOf(
                "filename" to fileName,
                "mimetype" to mimeType,
            )
            lastModified?.takeIf { it.isNotBlank() }?.let { metadata["mtime"] = it }
            fileChecksum?.let { metadata["checksum"] = it.metadataValue }

            Timber.d(
                "TUS: creating upload resource filename=%s size=%d metadata=%s",
                fileName,
                fileSize,
                metadata
            )

            val collectionUrl = resolveTusCollectionUrl(
                client = client,
                spaceWebDavUrl = spaceWebDavUrl
            )

            // Use creation-with-upload like the browser does for OpenCloud compatibility.
            // The data part of a creation-with-upload POST follows the same rules as a PATCH
            // (TUS spec), so it carries Upload-Checksum for the first chunk just like the
            // PATCH requests do for the remaining ones — and like a PATCH it must respect
            // the server's max_chunk_size (DEFAULT_FIRST_CHUNK is 10 MiB, but e.g. OpenCloud
            // advertises 10_000_000, slightly smaller).
            val serverMaxChunk = tusSupport?.maxChunkSize?.takeIf { it > 0 }?.toLong() ?: Long.MAX_VALUE
            val firstChunkSize = minOf(CreateTusUploadRemoteOperation.DEFAULT_FIRST_CHUNK, fileSize, serverMaxChunk)
            val creationResult = executeRemoteOperation {
                CreateTusUploadRemoteOperation(
                    file = File(localPath),
                    remotePath = remotePath,
                    mimetype = mimeType,
                    metadata = metadata,
                    useCreationWithUpload = true,
                    firstChunkSize = firstChunkSize,
                    tusUrl = "",
                    collectionUrlOverride = collectionUrl,
                    checksumAlgorithm = fileChecksum?.uploadAlgorithm,
                ).execute(client)
            }

            if (creationResult == null) {
                throw java.io.IOException("TUS: unable to create upload resource for $remotePath")
            }

            tusUrl = creationResult.uploadUrl
            createdOffset = creationResult.uploadOffset
            val metadataString = metadata.entries.joinToString(";") { (key, value) -> "$key=$value" }

            transferRepository.updateTusState(
                id = uploadId,
                tusUploadUrl = tusUrl,
                tusUploadLength = fileSize,
                tusUploadMetadata = metadataString,
                tusUploadChecksum = fileChecksum?.storageValue,
                tusResumableVersion = "1.0.0",
                tusUploadExpires = null,
                tusUploadConcat = null,
            )
        }

        val resolvedTusUrl = tusUrl ?: throw IllegalStateException("TUS: missing upload URL for $remotePath")
        return Pair(resolvedTusUrl, createdOffset)
    }

    private fun fetchCurrentOffset(client: OpenCloudClient, tusUrl: String, uploadId: Long): Long {
        ensureNotCancelled()
        val result = GetTusUploadOffsetRemoteOperation(tusUrl).execute(client)
        ensureNotCancelled()
        return try {
            executeRemoteOperation { result }
        } catch (e: FileNotFoundException) {
            // Only a missing session warrants restarting the upload. A failed HEAD has no known offset.
            clearTusState(uploadId)
            throw java.io.IOException("TUS: upload session lost (404), forcing restart", e)
        }
    }

    private fun verifyUploadCompletion(offset: Long, fileSize: Long) {
        if (offset != fileSize) {
            Timber.e("TUS: upload loop exited but offset=%d != fileSize=%d", offset, fileSize)
            throw java.io.IOException("TUS: upload incomplete - offset $offset does not match file size $fileSize")
        }
    }

    private fun finalizeEtag(
        client: OpenCloudClient,
        remotePath: String,
        spaceWebDavUrl: String?,
        finalEtag: String?,
        fileSize: Long
    ): String? {
        var resultEtag = finalEtag
        // The worker resolves a missing ETag later if it can, so a stopped worker skips the extra request.
        if (resultEtag.isNullOrBlank() && !isCancelled()) {
            Timber.d("TUS: no etag from PATCH, attempting PROPFIND for %s (spaceWebDavUrl=%s)", remotePath, spaceWebDavUrl)
            try {
                val readOp = eu.opencloud.android.lib.resources.files.ReadRemoteFileOperation(
                    remotePath = remotePath,
                    spaceWebDavUrl = spaceWebDavUrl,
                )
                val readResult = readOp.execute(client)
                if (readResult.isSuccess && readResult.data != null) {
                    resultEtag = readResult.data!!.etag
                    Timber.d("TUS: fetched ETag via PROPFIND: %s", resultEtag)
                } else {
                    Timber.w("TUS PROPFIND failed. code=%s, httpCode=%d", readResult.code, readResult.httpCode)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "TUS: exception during PROPFIND for ETag")
            }
        }

        Timber.i("TUS: upload completed for %s (size=%d) resulting etag=%s", remotePath, fileSize, resultEtag)
        return resultEtag
    }

    private fun performUploadLoop(
        client: OpenCloudClient,
        resolvedTusUrl: String,
        localPath: String,
        fileSize: Long,
        tusSupport: OCCapability.TusSupport?,
        progressListener: OnDatatransferProgressListener?,
        progressCallback: ((Long, Long) -> Unit)?,
        initialOffset: Long,
        uploadId: Long,
        checksumAlgorithm: String?,
    ): Pair<Long, String?> {
        var offset = initialOffset
        var lastEtag: String? = null
        val serverMaxChunk = tusSupport?.maxChunkSize?.takeIf { it > 0 }?.toLong()
        val httpOverride = tusSupport?.httpMethodOverride
        var consecutiveFailures = 0

        while (offset < fileSize) {
            ensureNotCancelled()
            val remaining = fileSize - offset
            val chunkSize = min(DEFAULT_CHUNK_SIZE, min(remaining, serverMaxChunk ?: Long.MAX_VALUE))
            Timber.d("TUS: uploading chunk=%d at offset=%d remaining=%d", chunkSize, offset, remaining)

            val patchOperation = PatchTusUploadChunkRemoteOperation(
                localPath = localPath,
                uploadUrl = resolvedTusUrl,
                offset = offset,
                chunkSize = chunkSize,
                httpMethodOverride = httpOverride,
                checksumAlgorithm = checksumAlgorithm,
            ).apply {
                progressListener?.let { addDataTransferProgressListener(it) }
            }
            activePatchOperation = patchOperation
            val patchResult = try {
                ensureNotCancelled()
                patchOperation.execute(client)
            } finally {
                activePatchOperation = null
            }
            // The transport can report an aborted PATCH as a normal error result. A PATCH the server
            // acknowledged is kept even if a stop arrived meanwhile: the next check ends the loop.
            if (!patchResult.isSuccess) ensureNotCancelled()
            lastEtag = patchOperation.etag.takeIf { it.isNotBlank() }
            if (checksumAlgorithm != null && isChecksumFailure(patchResult.httpCode)) {
                clearTusState(uploadId)
                throw java.io.IOException(
                    "TUS: checksum upload rejected with HTTP ${patchResult.httpCode} at offset $offset"
                )
            }
            if (!patchResult.isSuccess || patchResult.data == null || patchResult.data!! < offset) {
                throwIfPermanentFailure(patchResult)
                consecutiveFailures++
                Timber.w(
                    "TUS: PATCH failed at offset %d (retry %d/%d)",
                    offset,
                    consecutiveFailures,
                    MAX_RETRIES
                )

                // Try to recover the offset from server
                val recoveredOffset = tryRecoverOffset(
                    client = client,
                    tusUrl = resolvedTusUrl,
                    currentOffset = offset,
                    totalSize = fileSize,
                    progressCallback = progressCallback,
                    uploadId = uploadId,
                )

                if (recoveredOffset != null && recoveredOffset > offset) {
                    // Server has progressed beyond our current offset, update and reset retry counter
                    Timber.d("TUS: server advanced from %d to %d, continuing", offset, recoveredOffset)
                    offset = recoveredOffset
                    consecutiveFailures = 0
                    continue
                } else if (recoveredOffset != null && recoveredOffset == offset) {
                    // Server is at same offset, we need to retry the same chunk
                    Timber.d("TUS: server confirmed offset %d, will retry same chunk", offset)
                    // Don't update offset, will retry after backoff
                } else if (recoveredOffset != null && recoveredOffset < offset) {
                    // Server is behind our position (e.g. crash/data loss). Rewind and continue.
                    Timber.w("TUS: server offset %d is behind current %d. Rewinding...", recoveredOffset, offset)
                    offset = recoveredOffset
                    consecutiveFailures = 0
                    continue
                } else {
                    // Recovery failed or returned invalid offset
                    Timber.w("TUS: offset recovery failed (recovered=%s, current=%d)", recoveredOffset, offset)
                }

                // Check if we've exhausted retries. This retry loop is meant for transient
                // network failures; local read errors (e.g. cache file deleted mid-upload)
                // also end up here, but since the request body propagates them (PR #157)
                // patchResult.exception carries the real cause — chain it so the final
                // failure doesn't blame the network for a local problem.
                if (consecutiveFailures >= MAX_RETRIES) {
                    throw givingUpError(patchResult, offset)
                }

                // Exponential backoff before retry
                ensureNotCancelled()
                val delayMs = min(MAX_RETRY_DELAY_MS, BASE_RETRY_DELAY_MS shl (consecutiveFailures - 1))
                try {
                    Thread.sleep(delayMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    ensureNotCancelled()
                    throw java.io.IOException(
                        "TUS: interrupted while retrying at offset $offset",
                        InterruptedException("TUS retry interrupted")
                    )
                }
                continue
            }

            // Success - validate the returned offset
            val newOffset = patchResult.data!!
            if (newOffset < offset) {
                Timber.e("TUS: server returned offset %d less than current %d, upload corrupted", newOffset, offset)
                throw java.io.IOException("TUS: server offset went backwards from $offset to $newOffset")
            }
            if (newOffset > fileSize) {
                Timber.e("TUS: server returned offset %d exceeds file size %d", newOffset, fileSize)
                throw java.io.IOException("TUS: server offset $newOffset exceeds file size $fileSize")
            }

            offset = newOffset
            progressCallback?.invoke(offset, fileSize)
            consecutiveFailures = 0
        }
        return Pair(offset, lastEtag)
    }

    private fun throwIfPermanentFailure(result: RemoteOperationResult<Long>) {
        // A lost response or offset conflict can be reconciled by HEAD. Authorization and quota failures cannot.
        try {
            executeRemoteOperation { result }
        } catch (e: Exception) {
            if (e.uploadFailureAction() == UploadFailureAction.FAIL) throw e
        }
    }

    /**
     * A transport failure stays an IOException, which the worker retries later. An answer from the server
     * (413, 5xx, ...) is thrown as the domain exception for it, so the worker can fall back to a plain PUT,
     * retry it if it is transient, or fail it. Wrapping it in an IOException would retry it forever.
     */
    private fun givingUpError(result: RemoteOperationResult<Long>, offset: Long): Exception {
        val message = "TUS: giving up after $MAX_RETRIES retries at offset $offset"
        result.exception?.let { return java.io.IOException(message, it) }
        return try {
            executeRemoteOperation { result }
            java.io.IOException(message, IllegalStateException("TUS: max retries exceeded"))
        } catch (e: Exception) {
            e
        }
    }

    private fun isChecksumFailure(httpCode: Int): Boolean =
        httpCode == HttpConstants.HTTP_BAD_REQUEST || httpCode == HttpConstants.HTTP_CHECKSUM_MISMATCH

    private fun resolveTusCollectionUrl(
        client: OpenCloudClient,
        spaceWebDavUrl: String?,
    ): String {
        // For OpenCloud, TUS works on the WebDAV space endpoint
        // Use the space WebDAV URL if available, otherwise fall back to user files
        val base = (spaceWebDavUrl?.takeIf { it.isNotBlank() }
            ?: client.userFilesWebDavUri.toString()).trim()

        // Use the space root directly for TUS (no trailing slash for OpenCloud)
        val normalizedBase = base.trimEnd('/')

        Timber.d("TUS: using collection endpoint: %s", normalizedBase)

        return normalizedBase
    }

    private fun tryRecoverOffset(
        client: OpenCloudClient,
        tusUrl: String,
        currentOffset: Long,
        totalSize: Long,
        progressCallback: ((Long, Long) -> Unit)?,
        uploadId: Long,
    ): Long? {
        val newOffset = try {
            fetchCurrentOffset(client, tusUrl, uploadId)
        } catch (e: Exception) {
            if (e.uploadFailureAction() != UploadFailureAction.FALLBACK) throw e
            Timber.w(e, "TUS: recover offset failed")
            return null
        }
        if (newOffset !in 0L..totalSize) {
            Timber.w("TUS: invalid recovered offset %d (total=%d)", newOffset, totalSize)
            return null
        }
        if (newOffset > currentOffset) progressCallback?.invoke(newOffset, totalSize)
        return newOffset
    }

    private fun clearTusState(uploadId: Long, checkCancelled: Boolean = true) {
        if (checkCancelled) ensureNotCancelled()
        transferRepository.updateTusState(
            id = uploadId,
            tusUploadUrl = null,
            tusUploadLength = null,
            tusUploadMetadata = null,
            tusUploadChecksum = null,
            tusResumableVersion = null,
            tusUploadExpires = null,
            tusUploadConcat = null,
        )
    }


    companion object {
        const val DEFAULT_CHUNK_SIZE = ChunkedUploadFromFileSystemOperation.CHUNK_SIZE
        private const val MAX_RETRIES = 5
        private const val BASE_RETRY_DELAY_MS = 250L
        private const val MAX_RETRY_DELAY_MS = 2_000L
        private const val METADATA_FILENAME_PREFIX = "filename="
        private const val METADATA_MIMETYPE_SEPARATOR = ";mimetype="

        /**
         * The path a stored TUS session uploads to. The session was created for whichever name was free at
         * that moment, which can differ from the name the worker is asked for again on a retry (the file may
         * even exist by now because of this very upload), so the stored metadata decides. Null if the
         * metadata does not say.
         */
        fun remotePathOfSession(requestedPath: String, tusUploadMetadata: String?): String? {
            val metadata = tusUploadMetadata ?: return null
            if (!metadata.startsWith(METADATA_FILENAME_PREFIX)) return null
            val nameEnd = metadata.indexOf(METADATA_MIMETYPE_SEPARATOR)
            if (nameEnd < METADATA_FILENAME_PREFIX.length) return null
            val name = metadata.substring(METADATA_FILENAME_PREFIX.length, nameEnd)
            if (name.isBlank() || '/' in name) return null
            return requestedPath.substringBeforeLast('/', "") + "/" + name
        }

        fun shouldAttemptTusUpload(
            fileSize: Long,
            tusSupport: OCCapability.TusSupport?,
            tusUploadUrl: String?,
        ): Boolean =
            !tusUploadUrl.isNullOrBlank() || (tusSupport != null && fileSize >= DEFAULT_CHUNK_SIZE)
    }
}
