package eu.opencloud.android.workers

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import eu.opencloud.android.data.executeRemoteOperation
import eu.opencloud.android.data.providers.LocalStorageProvider
import eu.opencloud.android.domain.exceptions.CancelledException
import eu.opencloud.android.domain.exceptions.ForbiddenException
import eu.opencloud.android.domain.exceptions.LocalFileNotFoundException
import eu.opencloud.android.domain.exceptions.NetworkErrorException
import eu.opencloud.android.domain.exceptions.NoConnectionWithServerException
import eu.opencloud.android.domain.exceptions.NoNetworkConnectionException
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
import eu.opencloud.android.domain.transfers.TransferRepository
import eu.opencloud.android.domain.transfers.model.TransferResult
import eu.opencloud.android.domain.transfers.model.TransferStatus
import eu.opencloud.android.lib.common.OpenCloudClient
import eu.opencloud.android.lib.common.operations.RemoteOperationResult
import eu.opencloud.android.lib.resources.files.RemoteFile
import eu.opencloud.android.lib.resources.files.UploadFileFromFileSystemOperation
import eu.opencloud.android.testutil.OC_TRANSFER
import eu.opencloud.android.usecases.transfers.uploads.CancelUploadUseCase
import eu.opencloud.android.usecases.transfers.uploads.UploadFileFromSystemUseCase
import eu.opencloud.android.usecases.transfers.uploads.UploadFilesFromSystemUseCase
import eu.opencloud.android.utils.RemoteFileUtils
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class UploadAttemptTest {
    @get:Rule val folder = TemporaryFolder()
    private var stopped = false
    private val worker = mockk<CoroutineWorker> {
        every { isStopped } answers { stopped }
        every { runAttemptCount } returns 0
    }
    private val repository = mockk<TransferRepository>(relaxed = true)
    private val notifications = mutableListOf<Throwable>()
    private val earlierCopy = RemoteFileUtils.EarlierCopy(size = 3, sha1Hex = "abc123")

    private fun attempt(
        status: TransferStatus = TransferStatus.TRANSFER_QUEUED,
        upload: suspend (CoroutineScope) -> Unit,
    ) = runBlocking {
        worker.runUploadAttempt(42L, status, repository, { notifications.add(it) }, {}, upload)
    }

    private fun assertNoFailure() {
        assertTrue(notifications.isEmpty())
        verify(exactly = 0) { repository.updateTransferWhenFinished(any(), TransferStatus.TRANSFER_FAILED, any(), any()) }
    }

    @Test
    fun stoppedPutDoesNotNotifyOrFinishOrRequeueTheTransfer() {
        val file = folder.newFile().apply { writeText("staged bytes") }
        val put = UploadFileFromFileSystemOperation(file.path, "/test", "text/plain", "1", null)
        val client = mockk<OpenCloudClient>(relaxed = true)
        assertThrows(CancellationException::class.java) {
            attempt {
                stopped = true
                put.cancel()
                val response = put.execute(client)
                assertEquals(RemoteOperationResult.ResultCode.CANCELLED, response.code)
                executeRemoteOperation { response }
            }
        }
        assertTrue(file.exists())
        assertNoFailure()
        verify(exactly = 0) {
            repository.updateTransferStatusToEnqueuedById(any())
            repository.updateTransferWhenFinished(any(), any(), any(), any())
        }
    }

    @Test
    fun explicitCancellationRemovesTheTransferAndDoesNotScheduleAnotherAttempt() {
        val transfer = OC_TRANSFER.copy(id = 42L)
        val workId = UUID.randomUUID()
        val info = mockk<WorkInfo> {
            every { id } returns workId
            every { tags } returns setOf("42", transfer.accountName, UploadFileFromFileSystemWorker::class.java.name)
        }
        val manager = mockk<WorkManager>(relaxed = true)
        every { manager.getWorkInfos(any<WorkQuery>()).get() } returns listOf(info)
        every { manager.cancelWorkById(workId) } answers {
            stopped = true
            mockk()
        }
        val storage = mockk<LocalStorageProvider>(relaxed = true)
        val cancelUpload = CancelUploadUseCase(manager, repository, storage)
        assertThrows(CancellationException::class.java) {
            attempt {
                cancelUpload(CancelUploadUseCase.Params(transfer))
                throw CancelledException()
            }
        }
        verify(exactly = 1) {
            manager.cancelWorkById(workId)
            storage.deleteCacheIfNeeded(transfer)
            repository.deleteTransferById(42L)
        }
        verify(exactly = 0) { repository.updateTransferStatusToEnqueuedById(any()) }
        assertNoFailure()
    }

    @Test
    fun coroutineCancellationWinsEvenIfBlockingOperationReturnsNetworkError() {
        assertThrows(CancellationException::class.java) {
            attempt {
                kotlinx.coroutines.currentCoroutineContext().cancel()
                throw IOException()
            }
        }
        assertNoFailure()
        verify(exactly = 0) { repository.updateTransferStatusToEnqueuedById(any()) }
    }

    @Test
    fun strayCancellationWhileStillRunningIsRetriedInsteadOfLeavingTheTransferInProgress() {
        // Nobody stopped the worker, so letting this escape doWork() would end the work as FAILED
        // while the transfer row still says "in progress" and no notification explains it.
        assertEquals(Result.retry(), attempt { throw IOException(CancellationException()) })
        verify(exactly = 1) { repository.updateTransferStatusToEnqueuedById(42L) }
        assertNoFailure()
    }

    @Test
    fun unexpectedErrorsAreRecordedAsFailedInsteadOfLeavingTheTransferInProgress() {
        val error = NoClassDefFoundError("missing")

        assertEquals(Result.failure(), attempt { throw error })

        assertEquals(listOf<Throwable>(error), notifications)
        verify(exactly = 1) {
            repository.updateTransferWhenFinished(42L, TransferStatus.TRANSFER_FAILED, any(), TransferResult.UNKNOWN)
        }
    }

    @Test
    fun retriesStopAtTheCapSoAnUploadThatNeverSucceedsEndsAsFailed() {
        every { worker.runAttemptCount } returns MAX_UPLOAD_RUN_ATTEMPTS - 2
        assertEquals(Result.retry(), attempt { throw SocketTimeoutException() })
        assertNoFailure()

        every { worker.runAttemptCount } returns MAX_UPLOAD_RUN_ATTEMPTS - 1
        assertEquals(Result.failure(), attempt { throw SocketTimeoutException() })

        assertEquals(1, notifications.size)
        verify(exactly = 1) { repository.updateTransferStatusToEnqueuedById(42L) }
        verify(exactly = 1) {
            repository.updateTransferWhenFinished(42L, TransferStatus.TRANSFER_FAILED, any(), any())
        }
    }

    @Test
    fun transientServerAnswersAreRetriedAndOtherHttpCodesAreNot() {
        for (error in listOf(
            ServiceUnavailableException(), SpecificServiceUnavailableException("maintenance"), TooEarlyException(),
            UnhandledHttpCodeException(408), UnhandledHttpCodeException(429), UnhandledHttpCodeException(500),
            UnhandledHttpCodeException(502), UnhandledHttpCodeException(503), UnhandledHttpCodeException(504),
        )) {
            assertEquals(error.javaClass.simpleName, UploadFailureAction.RETRY, error.uploadFailureAction())
        }
        for (error in listOf(UnhandledHttpCodeException(400), UnhandledHttpCodeException(413), UnhandledHttpCodeException())) {
            assertEquals(UploadFailureAction.FALLBACK, error.uploadFailureAction())
        }
    }

    @Test
    fun translatedDnsTimeoutAndInterruptedResponseAreRetried() {
        for (error in listOf(UnknownHostException(), SocketTimeoutException(), EOFException())) {
            val result = attempt { executeRemoteOperation { RemoteOperationResult<Unit>(error) } }
            assertEquals(Result.retry(), result)
        }
        verify(exactly = 3) { repository.updateTransferStatusToEnqueuedById(42L) }
        assertNoFailure()
    }

    @Test
    fun nestedNetworkFailuresAndInterruptedRequestsBypassTusFallback() {
        for (error in listOf(
            ServerNotReachableException(), NoNetworkConnectionException(), NoConnectionWithServerException(),
            ServerConnectionTimeoutException(), ServerResponseTimeoutException(), NetworkErrorException(),
            CancelledException(), IOException(),
        )) {
            assertEquals(UploadFailureAction.RETRY, IllegalStateException(error).uploadFailureAction())
        }
    }

    @Test
    fun permanentErrorsDoNotRetryOrFallBackToPut() {
        val errors = listOf(
            UnauthorizedException(), LocalFileNotFoundException(), FileNotFoundException(), SecurityException(),
            ForbiddenException(), SpecificForbiddenException(), QuotaExceededException(),
        )
        for (error in errors) {
            assertEquals(UploadFailureAction.FAIL, IOException(error).uploadFailureAction())
            assertEquals(Result.failure(), attempt { throw error })
        }
        assertEquals(errors, notifications)
        verify(exactly = 0) { repository.updateTransferStatusToEnqueuedById(any()) }
        verify(exactly = 1) {
            repository.updateTransferWhenFinished(42L, TransferStatus.TRANSFER_FAILED, any(), TransferResult.CREDENTIAL_ERROR)
            repository.updateTransferWhenFinished(42L, TransferStatus.TRANSFER_FAILED, any(), TransferResult.QUOTA_EXCEEDED)
        }
    }

    @Test
    fun singleAndMultipleSharesQueueOneUniqueRequestPerFileWithNetworkBackoff() {
        val files = List(3) { folder.newFile().apply { writeText("document $it") } }
        val manager = mockk<WorkManager>(relaxed = true)
        val requests = mutableListOf<OneTimeWorkRequest>()
        val names = mutableListOf<String>()
        every { repository.saveTransfer(any()) } returnsMany listOf(1L, 2L, 3L)
        every {
            manager.enqueueUniqueWork(capture(names), ExistingWorkPolicy.KEEP, capture(requests))
        } returns mockk()
        val share = UploadFilesFromSystemUseCase(UploadFileFromSystemUseCase(manager), repository)
        for (batch in listOf(files.take(1), files.drop(1))) {
            share(UploadFilesFromSystemUseCase.Params("test", batch.map { it.absolutePath }, "/docs/", null))
        }
        assertEquals(listOf("upload_file_system_1", "upload_file_system_2", "upload_file_system_3"), names)
        assertEquals(files.size, requests.size)
        requests.forEachIndexed { index, request ->
            val spec = request.workSpec
            assertEquals(UploadFileFromFileSystemWorker::class.java.name, spec.workerClassName)
            assertEquals(files[index].absolutePath, spec.input.getString(UploadFileFromFileSystemWorker.KEY_PARAM_LOCAL_PATH))
            assertEquals(index + 1L, spec.input.getLong(UploadFileFromFileSystemWorker.KEY_PARAM_UPLOAD_ID, -1))
            assertEquals(NetworkType.CONNECTED, spec.constraints.requiredNetworkType)
            assertEquals(BackoffPolicy.EXPONENTIAL, spec.backoffPolicy)
            assertEquals(10_000L, spec.backoffDelayDuration)
        }
    }

    @Test
    fun retryUploadsStagedBytesOnceAndSkipsReplayOfCompletedTransfer() {
        val file = folder.newFile().apply { writeText("shared document") }
        MockWebServer().use { server ->
            val baseUrl = server.url("/").toString().removeSuffix("/")
            val client = OpenCloudClient(Uri.parse(baseUrl), null, true, null, ApplicationProvider.getApplicationContext())
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(201).addHeader("ETag", "uploaded"))
            assertEquals(Result.retry(), attempt { throw ServerConnectionTimeoutException() })
            assertEquals(Result.success(), attempt {
                val path = RemoteFileUtils.getAvailableRemotePath(client, "/test", baseUrl, true)
                val put = UploadFileFromFileSystemOperation(file.path, path, "text/plain", "1", null, baseUrl)
                executeRemoteOperation { put.execute(client) }
            })
            assertEquals(Result.success(), attempt(TransferStatus.TRANSFER_SUCCEEDED) { error("Repeated upload") })
            assertEquals(2, server.requestCount)
            assertEquals("PROPFIND", server.takeRequest().method)
            val put = server.takeRequest()
            assertEquals("PUT", put.method)
            assertArrayEquals(file.readBytes(), put.body.readByteArray())
        }
        verify(exactly = 1) {
            repository.updateTransferWhenFinished(42L, TransferStatus.TRANSFER_SUCCEEDED, any(), TransferResult.UPLOADED)
        }
        assertNoFailure()
    }

    @Test
    fun deniedNameCheckDoesNotAllowOverwrite() {
        MockWebServer().use { server ->
            val baseUrl = server.url("/").toString().removeSuffix("/")
            val client = OpenCloudClient(Uri.parse(baseUrl), null, true, null, ApplicationProvider.getApplicationContext())
            server.enqueue(MockResponse().setResponseCode(403))
            assertEquals(Result.failure(), attempt { RemoteFileUtils.getAvailableRemotePath(client, "/test", baseUrl, true) })
            assertTrue(notifications.single() is ForbiddenException)
            assertEquals(1, server.requestCount)
        }
    }

    private fun remoteFile(sha1: String, size: Long = 3, etag: String = "etag-$sha1") =
        RemoteFile(
            remotePath = "/test/a.pdf", length = size, etag = etag, owner = "user",
            checksums = listOf("MD5:ffff", "SHA1:${sha1.uppercase()}"),
        )

    private fun existsAnswer() = MockResponse().setResponseCode(207).setBody(
        """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:"><d:response><d:href>/test/a.pdf</d:href>""" +
            """<d:propstat><d:prop><d:getcontentlength>3</d:getcontentlength></d:prop>""" +
            """<d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response></d:multistatus>"""
    )

    private fun <T> withServer(block: (MockWebServer, OpenCloudClient, String) -> T): T =
        MockWebServer().use { server ->
            val baseUrl = server.url("/").toString().removeSuffix("/")
            val client = OpenCloudClient(Uri.parse(baseUrl), null, true, null, ApplicationProvider.getApplicationContext())
            block(server, client, baseUrl)
        }

    @Test
    fun retryRecognisesItsOwnEarlierCopyInsteadOfUploadingARenamedDuplicate() = withServer { server, client, baseUrl ->
        // Attempt 1 stored a.pdf but its response was lost. Attempt 2 must not create "a (1).pdf".
        server.enqueue(existsAnswer())

        val resolution = RemoteFileUtils.resolveRemotePath(
            client, "/test/a.pdf", baseUrl, true, earlierCopy,
        ) { remoteFile("abc123") }

        assertEquals(RemoteFileUtils.RemotePathResolution("/test/a.pdf", alreadyUploaded = true, etag = "etag-abc123"), resolution)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun retryFindsItsEarlierCopyUnderTheRenamedName() = withServer { server, client, baseUrl ->
        server.enqueue(existsAnswer())
        server.enqueue(existsAnswer())
        val read = mutableListOf<String>()

        val resolution = RemoteFileUtils.resolveRemotePath(
            client, "/test/a.pdf", baseUrl, true, earlierCopy,
        ) { path ->
            read += path
            if (path == "/test/a (1).pdf") remoteFile("abc123") else remoteFile("other")
        }

        assertEquals("/test/a (1).pdf", resolution.path)
        assertTrue(resolution.alreadyUploaded)
        assertEquals(listOf("/test/a.pdf", "/test/a (1).pdf"), read)
    }

    @Test
    fun retryStillRenamesAroundADifferentFileWithTheSameName() = withServer { server, client, baseUrl ->
        // Same name, but different content (other checksum, or same checksum with another size).
        for (other in listOf(remoteFile("other"), remoteFile("abc123", size = 4))) {
            server.enqueue(existsAnswer())
            server.enqueue(MockResponse().setResponseCode(404))

            val resolution = RemoteFileUtils.resolveRemotePath(client, "/test/a.pdf", baseUrl, true, earlierCopy) { other }

            assertEquals(RemoteFileUtils.RemotePathResolution("/test/a (1).pdf"), resolution)
        }
    }

    @Test
    fun firstAttemptNeverLooksForAnEarlierCopy() = withServer { server, client, baseUrl ->
        server.enqueue(existsAnswer())
        server.enqueue(MockResponse().setResponseCode(404))

        val resolution = RemoteFileUtils.resolveRemotePath(client, "/test/a.pdf", baseUrl, true, earlierCopy = null) {
            error("No earlier attempt, nothing to compare with")
        }

        assertEquals(RemoteFileUtils.RemotePathResolution("/test/a (1).pdf"), resolution)
    }

    @Test
    fun nameWithoutExtensionGetsTheSuffixAtTheEnd() = withServer { server, client, baseUrl ->
        server.enqueue(existsAnswer())
        server.enqueue(MockResponse().setResponseCode(404))

        assertEquals("/test/notes (1)", RemoteFileUtils.getAvailableRemotePath(client, "/test/notes", baseUrl, true))
    }
}
