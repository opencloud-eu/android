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

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import eu.opencloud.android.domain.capabilities.model.OCCapability
import eu.opencloud.android.domain.exceptions.ForbiddenException
import eu.opencloud.android.domain.exceptions.QuotaExceededException
import eu.opencloud.android.domain.exceptions.ServerNotReachableException
import eu.opencloud.android.domain.exceptions.UnauthorizedException
import eu.opencloud.android.domain.exceptions.UnhandledHttpCodeException
import eu.opencloud.android.domain.transfers.TransferRepository
import eu.opencloud.android.lib.common.OpenCloudClient
import eu.opencloud.android.lib.common.network.OnDatatransferProgressListener
import eu.opencloud.android.lib.resources.files.tus.TusChecksumHelper
import eu.opencloud.android.testutil.OC_TRANSFER
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.QueueDispatcher
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class TusUploadHelperTest {

    private lateinit var server: MockWebServer
    private lateinit var transferRepository: TransferRepository

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = QueueDispatcher().apply { setFailFast(true) }
        server.start()
        transferRepository = mockk(relaxed = true)
        every { transferRepository.updateTusState(any(), any(), any(), any(), any(), any(), any(), any()) } returns Unit
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun upload_createsCheckedSessionWithFirstChunkChecksumAndClearsTusState() {
        val localFile = tempFileWithBytes(byteArrayOf(1, 2, 3, 4, 5))
        val sha1Hex = TusChecksumHelper.sha1Hex(localFile)
        val storedChecksum = TusChecksumHelper.storedSha1(sha1Hex).storageValue
        val uploadUrl = "/uploads/new-session"
        // creation-with-upload: the whole 5-byte file fits in the creation POST,
        // so the server acknowledges Upload-Offset 5 and no PATCH follows.
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .addHeader("Location", uploadUrl)
                .addHeader("Upload-Offset", "5")
        )
        server.enqueue(MockResponse().setResponseCode(404))
        val progress = mutableListOf<Long>()

        val resultEtag = TusUploadHelper(transferRepository).upload(
            client = newClient(),
            transfer = OC_TRANSFER.copy(tusUploadUrl = null, tusUploadChecksum = storedChecksum),
            uploadId = UPLOAD_ID,
            localPath = localFile.absolutePath,
            remotePath = "/Photos/image.jpg",
            fileSize = localFile.length(),
            mimeType = "image/jpeg",
            lastModified = "1700000000",
            tusSupport = tusSupport(),
            progressListener = null,
            progressCallback = { offset, _ -> progress += offset },
            spaceWebDavUrl = server.url("/dav/spaces/personal").toString(),
        )

        assertNull(resultEtag)
        assertEquals(listOf(5L), progress)

        val createRequest = server.takeRequest()
        assertEquals("POST", createRequest.method)
        assertEquals("/dav/spaces/personal/Photos", createRequest.path)
        assertEquals("0", createRequest.getHeader("Upload-Offset"))
        assertEquals("5", createRequest.getHeader("Upload-Length"))
        assertTrue(createRequest.getHeader("Upload-Metadata")!!.contains("checksum"))
        assertEquals(
            TusChecksumHelper.uploadChecksumHeader(
                file = localFile,
                offset = 0,
                length = 5,
                algorithm = TusChecksumHelper.SHA1_WIRE_ALGORITHM,
            ),
            createRequest.getHeader("Upload-Checksum")
        )
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), createRequest.body.readByteArray())

        verify {
            transferRepository.updateTusState(
                id = UPLOAD_ID,
                tusUploadUrl = server.url(uploadUrl).toString(),
                tusUploadLength = 5,
                tusUploadMetadata = "filename=image.jpg;mimetype=image/jpeg;mtime=1700000000;checksum=SHA1 $sha1Hex",
                tusUploadChecksum = storedChecksum,
                tusResumableVersion = "1.0.0",
                tusUploadExpires = null,
                tusUploadConcat = null,
            )
            transferRepository.updateTusState(
                id = UPLOAD_ID,
                tusUploadUrl = null,
                tusUploadLength = null,
                tusUploadMetadata = null,
                tusUploadChecksum = null,
                tusResumableVersion = null,
                tusUploadExpires = null,
                tusUploadConcat = null,
            )
        }
    }

    @Test
    fun upload_resumesExistingSessionFromServerOffset() {
        val localFile = tempFileWithBytes(byteArrayOf(1, 2, 3, 4, 5))
        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", "2"))
        server.enqueue(
            MockResponse()
                .setResponseCode(204)
                .addHeader("Upload-Offset", "5")
                .addHeader("ETag", "\"remote-etag\"")
        )
        val progress = mutableListOf<Long>()

        val resultEtag = resumeUpload(localFile) { offset, _ -> progress += offset }

        assertEquals("remote-etag", resultEtag)
        assertEquals(listOf(2L, 5L), progress)

        val headRequest = server.takeRequest()
        assertEquals("HEAD", headRequest.method)
        assertEquals("/uploads/existing-session", headRequest.path)

        val patchRequest = server.takeRequest()
        assertEquals("PATCH", patchRequest.method)
        assertEquals("/uploads/existing-session", patchRequest.path)
        assertEquals("2", patchRequest.getHeader("Upload-Offset"))
        assertNull(patchRequest.getHeader("Upload-Checksum"))
        assertArrayEquals(byteArrayOf(3, 4, 5), patchRequest.body.readByteArray())

        verify(exactly = 1) {
            transferRepository.updateTusState(
                id = UPLOAD_ID,
                tusUploadUrl = null,
                tusUploadLength = null,
                tusUploadMetadata = null,
                tusUploadChecksum = null,
                tusResumableVersion = null,
                tusUploadExpires = null,
                tusUploadConcat = null,
            )
        }
    }

    @Test
    fun upload_cancelledAfterChunkResumesAtLastServerOffsetWithoutResendingBytes() {
        val file = tempFileWithBytes(byteArrayOf(1, 2, 3, 4, 5))
        val helper = TusUploadHelper(transferRepository)
        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", "0"))
        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", "3"))

        assertThrows(CancellationException::class.java) {
            resumeUpload(file, helper) { offset, _ -> if (offset == 3L) helper.cancel() }
        }
        assertEquals(2, server.requestCount)
        assertEquals("HEAD", server.takeRequest().method)
        assertArrayEquals(byteArrayOf(1, 2, 3), server.takeRequest().body.readByteArray())
        verifySessionUnchanged()

        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", "3"))
        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", "5").addHeader("ETag", "done"))
        assertEquals("done", resumeUpload(file))
        assertEquals(4, server.requestCount)
        assertEquals("HEAD", server.takeRequest().method)
        val patch = server.takeRequest()
        assertEquals("PATCH", patch.method)
        assertEquals("/uploads/existing-session", patch.path)
        assertEquals("3", patch.getHeader("Upload-Offset"))
        assertArrayEquals(byteArrayOf(4, 5), patch.body.readByteArray())
    }

    @Test
    fun upload_cancelledDuringPatchSkipsOffsetRecovery() {
        val helper = TusUploadHelper(transferRepository)
        val file = tempFileWithBytes(byteArrayOf(1, 2, 3))
        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", "0"))
        server.enqueue(MockResponse().setResponseCode(409))

        assertThrows(CancellationException::class.java) {
            resumeUpload(file, helper, listener = OnDatatransferProgressListener { _, _, _, _ -> helper.cancel() })
        }
        assertTrue(server.requestCount <= 2)
        verifySessionUnchanged()
    }

    @Test
    fun upload_stopAtFinalOffsetStillCompletesAndClearsSession() {
        val helper = TusUploadHelper(transferRepository)
        val file = tempFileWithBytes(byteArrayOf(1, 2, 3))
        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", "3"))

        // The server already has every byte, so the stop must not turn this into a cancelled upload.
        assertNull(resumeUpload(file, helper) { _, _ -> helper.cancel() })
        assertEquals(1, server.requestCount)
        verifySessionCleared()
    }

    @Test
    fun upload_stopAfterFinalPatchKeepsTheFinishedUpload() {
        val helper = TusUploadHelper(transferRepository)
        val file = tempFileWithBytes(byteArrayOf(1, 2, 3))
        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", "0"))
        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", "3").addHeader("ETag", "done"))

        val etag = resumeUpload(file, helper) { offset, _ -> if (offset == 3L) helper.cancel() }

        assertEquals("done", etag)
        assertEquals(2, server.requestCount)
        verifySessionCleared()
    }

    @Test
    fun upload_offsetBeyondFileSizeDropsTheSessionInsteadOfRetryingItForever() {
        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", "9"))

        assertThrows(IOException::class.java) { resumeUpload(tempFileWithBytes(byteArrayOf(1, 2))) }
        assertEquals(1, server.requestCount)
        verifySessionCleared()
    }

    @Test
    fun upload_serverErrorsAfterRetriesSurfaceAsTheServerErrorNotAnIoException() {
        val file = tempFileWithBytes(byteArrayOf(1, 2, 3))
        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", "0"))
        repeat(5) {
            server.enqueue(MockResponse().setResponseCode(500))
            server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", "0"))
        }

        val thrown = assertThrows(UnhandledHttpCodeException::class.java) { resumeUpload(file) }

        assertEquals(500, thrown.httpCode)
        // The worker retries this later (transient) instead of looping inside TUS or giving up silently.
        assertEquals(UploadFailureAction.RETRY, thrown.uploadFailureAction())
        assertEquals(11, server.requestCount)
    }

    @Test
    fun remotePathOfSession_followsTheNameTheSessionWasCreatedFor() {
        val metadata = "filename=report (1).pdf;mimetype=application/pdf;mtime=1700000000;checksum=sha1 abc"

        assertEquals(
            "/docs/report (1).pdf",
            TusUploadHelper.remotePathOfSession("/docs/report.pdf", metadata),
        )
        assertEquals(
            "/report (1).pdf",
            TusUploadHelper.remotePathOfSession("/report.pdf", metadata),
        )
        assertNull(TusUploadHelper.remotePathOfSession("/docs/report.pdf", null))
        assertNull(TusUploadHelper.remotePathOfSession("/docs/report.pdf", "mimetype=application/pdf"))
        assertNull(TusUploadHelper.remotePathOfSession("/docs/report.pdf", "filename=;mimetype=application/pdf"))
    }

    @Test
    fun upload_failedHeadPropagatesNetworkErrorWithoutPatchingFromZero() {
        val client = mockk<OpenCloudClient>(relaxed = true)
        every { client.account } returns null
        every { client.executeHttpMethod(any()) } throws UnknownHostException()

        assertThrows(ServerNotReachableException::class.java) {
            resumeUpload(tempFileWithBytes(byteArrayOf(1, 2, 3)), client = client)
        }
        verify(exactly = 1) { client.executeHttpMethod(any()) }
        verifySessionUnchanged()
    }

    @Test
    fun upload_permanentPatchFailuresPropagateWithoutOffsetRecovery() {
        val file = tempFileWithBytes(byteArrayOf(1, 2, 3))
        for ((status, error) in listOf(
            401 to UnauthorizedException::class.java,
            403 to ForbiddenException::class.java,
            507 to QuotaExceededException::class.java,
        )) {
            server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", "0"))
            server.enqueue(MockResponse().setResponseCode(status))
            assertThrows(error) { resumeUpload(file) }
            assertEquals("HEAD", server.takeRequest().method)
            assertEquals("PATCH", server.takeRequest().method)
        }
        assertEquals(6, server.requestCount)
        verifySessionUnchanged()
    }

    @Test
    fun upload_offsetConflictStillRecoversFromServer() {
        val file = tempFileWithBytes(byteArrayOf(1, 2, 3, 4, 5))
        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", "0"))
        server.enqueue(MockResponse().setResponseCode(409))
        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", "3"))
        server.enqueue(MockResponse().setResponseCode(204).addHeader("Upload-Offset", "5").addHeader("ETag", "done"))

        assertEquals("done", resumeUpload(file))
        assertEquals(4, server.requestCount)
        assertEquals("HEAD", server.takeRequest().method)
        assertEquals("PATCH", server.takeRequest().method)
        assertEquals("HEAD", server.takeRequest().method)
        assertArrayEquals(byteArrayOf(4, 5), server.takeRequest().body.readByteArray())
    }

    @Test
    fun upload_missingSessionClearsStateForRestart() {
        server.enqueue(MockResponse().setResponseCode(404))

        assertThrows(IOException::class.java) { resumeUpload(tempFileWithBytes(byteArrayOf(1, 2))) }
        assertEquals(1, server.requestCount)
        verify(exactly = 1) { transferRepository.updateTusState(UPLOAD_ID, null, null, null, null, null, null, null) }
    }

    @Test
    fun upload_checksumMismatchClearsTusStateAndThrows() {
        val localFile = tempFileWithBytes(byteArrayOf(1, 2, 3, 4, 5))
        val sha1Hex = TusChecksumHelper.sha1Hex(localFile)
        val storedChecksum = TusChecksumHelper.storedSha1(sha1Hex).storageValue
        val uploadUrl = "/uploads/checksum-mismatch"
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .addHeader("Location", uploadUrl)
                .addHeader("Upload-Offset", "0")
        )
        server.enqueue(MockResponse().setResponseCode(460))

        val thrown = assertThrows(IOException::class.java) {
            TusUploadHelper(transferRepository).upload(
                client = newClient(),
                transfer = OC_TRANSFER.copy(tusUploadUrl = null, tusUploadChecksum = storedChecksum),
                uploadId = UPLOAD_ID,
                localPath = localFile.absolutePath,
                remotePath = "/Photos/image.jpg",
                fileSize = localFile.length(),
                mimeType = "image/jpeg",
                lastModified = "1700000000",
                tusSupport = tusSupport(),
                progressListener = null,
                progressCallback = null,
                spaceWebDavUrl = server.url("/dav/spaces/personal").toString(),
            )
        }

        assertTrue(thrown.message!!.contains("checksum"))
        server.takeRequest()
        val patchRequest = server.takeRequest()
        assertEquals("PATCH", patchRequest.method)
        assertEquals(
            TusChecksumHelper.uploadChecksumHeader(
                file = localFile,
                offset = 0,
                length = 5,
                algorithm = TusChecksumHelper.SHA1_WIRE_ALGORITHM,
            ),
            patchRequest.getHeader("Upload-Checksum")
        )
        verify {
            transferRepository.updateTusState(
                id = UPLOAD_ID,
                tusUploadUrl = null,
                tusUploadLength = null,
                tusUploadMetadata = null,
                tusUploadChecksum = null,
                tusResumableVersion = null,
                tusUploadExpires = null,
                tusUploadConcat = null,
            )
        }
    }

    @Test
    fun shouldAttemptTusUpload_usesFallbackForSmallFilesWithoutPendingSession() {
        val shouldAttemptTusUpload = TusUploadHelper.shouldAttemptTusUpload(
            fileSize = TusUploadHelper.DEFAULT_CHUNK_SIZE - 1,
            tusSupport = tusSupport(),
            tusUploadUrl = null,
        )

        assertFalse(shouldAttemptTusUpload)
    }

    @Test
    fun shouldAttemptTusUpload_usesTusForLargeFilesWithServerSupport() {
        val shouldAttemptTusUpload = TusUploadHelper.shouldAttemptTusUpload(
            fileSize = TusUploadHelper.DEFAULT_CHUNK_SIZE,
            tusSupport = tusSupport(),
            tusUploadUrl = null,
        )

        assertTrue(shouldAttemptTusUpload)
    }

    @Test
    fun shouldAttemptTusUpload_resumesPendingSessionsWithoutServerSupport() {
        val shouldAttemptTusUpload = TusUploadHelper.shouldAttemptTusUpload(
            fileSize = 1,
            tusSupport = null,
            tusUploadUrl = "https://server.test/uploads/session",
        )

        assertTrue(shouldAttemptTusUpload)
    }

    private fun resumeUpload(
        file: File,
        helper: TusUploadHelper = TusUploadHelper(transferRepository),
        client: OpenCloudClient = newClient(),
        listener: OnDatatransferProgressListener? = null,
        progress: ((Long, Long) -> Unit)? = null,
    ): String? = helper.upload(
        client = client,
        transfer = OC_TRANSFER.copy(tusUploadUrl = server.url("/uploads/existing-session").toString()),
        uploadId = UPLOAD_ID,
        localPath = file.absolutePath,
        remotePath = "/Photos/image.jpg",
        fileSize = file.length(),
        mimeType = "image/jpeg",
        lastModified = null,
        tusSupport = tusSupport(maxChunkSize = 3),
        progressListener = listener,
        progressCallback = progress,
    )

    private fun verifySessionCleared() {
        verify(exactly = 1) { transferRepository.updateTusState(UPLOAD_ID, null, null, null, null, null, null, null) }
    }

    private fun verifySessionUnchanged() {
        verify(exactly = 0) { transferRepository.updateTusState(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    private fun newClient(): OpenCloudClient =
        OpenCloudClient(
            Uri.parse(server.url("/").toString().removeSuffix("/")),
            null,
            true,
            null,
            ApplicationProvider.getApplicationContext()
        )

    private fun tempFileWithBytes(bytes: ByteArray): File =
        File.createTempFile("tus-helper", ".bin").apply {
            writeBytes(bytes)
        }

    private fun tusSupport(maxChunkSize: Int = 10): OCCapability.TusSupport =
        OCCapability.TusSupport(
            version = "1.0.0",
            resumable = "1.0.0",
            extension = "creation,creation-with-upload",
            maxChunkSize = maxChunkSize,
            httpMethodOverride = null
        )

    companion object {
        private const val UPLOAD_ID = 42L
    }
}
