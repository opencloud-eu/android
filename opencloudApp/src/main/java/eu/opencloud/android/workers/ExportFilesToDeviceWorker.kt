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

import android.accounts.Account
import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import eu.opencloud.android.R
import eu.opencloud.android.data.executeRemoteOperation
import eu.opencloud.android.domain.exportjobs.ExportJobRepository
import eu.opencloud.android.domain.exportjobs.model.OCExportJob
import eu.opencloud.android.domain.files.model.OCFile
import eu.opencloud.android.domain.files.usecases.GetFileByIdUseCase
import eu.opencloud.android.domain.files.usecases.GetFileByRemotePathUseCase
import eu.opencloud.android.domain.files.usecases.GetRemoteFolderContentUseCase
import eu.opencloud.android.domain.files.usecases.GetWebDavUrlForSpaceUseCase
import eu.opencloud.android.lib.common.OpenCloudAccount
import eu.opencloud.android.lib.common.OpenCloudClient
import eu.opencloud.android.lib.common.SingleSessionManager
import eu.opencloud.android.lib.resources.files.DownloadRemoteFileOperation
import eu.opencloud.android.presentation.authentication.AccountUtils
import eu.opencloud.android.utils.DOWNLOAD_NOTIFICATION_CHANNEL_ID
import eu.opencloud.android.utils.FileStorageUtils
import eu.opencloud.android.utils.NOTIFICATION_TIMEOUT_STANDARD
import eu.opencloud.android.utils.NotificationUtils
import eu.opencloud.android.utils.NotificationUtils.createBasicNotification
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import timber.log.Timber
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Exports (saves) the files and folders selected by the user into a device folder chosen through
 * the Storage Access Framework (ACTION_OPEN_DOCUMENT_TREE). Folders are recreated recursively.
 * Files that are not already available locally, or whose local copy is outdated, are downloaded
 * first and then copied into the target tree. Addresses opencloud-eu/android#180.
 *
 * The export only ever writes into documents it created itself, so nothing the user already has
 * in the picked folder is replaced or mixed with it: a single selected file or folder is created
 * there under a free name, several selected items go into a new export folder. Which document that
 * is gets stored in the export job, so that a run the system stopped goes on in it, and
 * [ExportTreeWriter] tells from the documents themselves how far the earlier run got.
 *
 * The selection is not passed through the WorkManager input data (it is unbounded and WorkManager
 * only accepts 10 KiB), but stored as an export job; only the job id is passed here. The job also
 * counts how often it was started without completing a file, so that an export that cannot finish
 * is given up and reported instead of being restarted forever.
 */
class ExportFilesToDeviceWorker(
    private val appContext: Context,
    private val workerParameters: WorkerParameters,
) : CoroutineWorker(appContext, workerParameters), KoinComponent {

    private val exportJobRepository: ExportJobRepository by inject()
    private val getFileByIdUseCase: GetFileByIdUseCase by inject()
    private val getFileByRemotePathUseCase: GetFileByRemotePathUseCase by inject()
    private val getRemoteFolderContentUseCase: GetRemoteFolderContentUseCase by inject()
    private val getWebdavUrlForSpaceUseCase: GetWebDavUrlForSpaceUseCase by inject()

    private lateinit var account: Account
    private lateinit var activeExportJob: OCExportJob
    private val remoteFolders = RemoteFolderListings(::listRemoteFolderOnce)
    private val temporaryDownloadRoots = mutableSetOf<File>()
    private val downloadSessionToken = UUID.randomUUID().toString()
    private val writtenDocuments = mutableMapOf<String, Long>()
    private var failedCount = 0
    private var abandonJob = false
    private var retryJob = false

    private val serverSource = object : ExportSource {
        override fun listFolder(folder: OCFile): List<OCFile> = listFolderContentFromServer(folder)

        override fun content(file: OCFile): ExportContent {
            val content = obtainCurrentContent(file)
            return ExportContent(File(content.path), isTemporary = content.fileToDiscard != null)
        }
    }

    override suspend fun doWork(): Result {
        val exportJobId = workerParameters.inputData.getString(KEY_PARAM_EXPORT_JOB_ID) ?: return Result.failure()

        return try {
            val exportJob = exportJobRepository.getExportJobById(exportJobId) ?: run {
                // Without its selection the export cannot be run, and silently doing nothing would
                // leave the user waiting for files that are never written.
                Timber.e("The export job $exportJobId does not exist anymore, nothing is exported")
                notifyResult(failed = true)
                return Result.failure()
            }
            // Exporting a selection is a long, user triggered piece of work. Without a foreground
            // notification it is bound to the ten minutes a background worker gets, which a big
            // selection exceeds easily, and it would be stopped and started again forever.
            startForeground()
            runExportJob(exportJob)
        } finally {
            try {
                // WorkManager ignores the result of an interrupted worker and reschedules it, so
                // the job has to survive a stop. It is only consumed when this run really finished,
                // or when the export was given up.
                if (abandonJob || (!isStopped && !retryJob)) {
                    exportJobRepository.deleteExportJobById(exportJobId)
                }
            } finally {
                deleteTemporaryDownloads()
            }
        }
    }

    private fun runExportJob(exportJob: OCExportJob): Result {
        account = AccountUtils.getOpenCloudAccountByName(appContext, exportJob.accountName) ?: return Result.failure()
        if (exportJob.fileIds.isEmpty() || exportJob.targetFolderTreeUri.isBlank()) return Result.failure()

        ExportDownloadFolders.deleteAll(id, File(FileStorageUtils.getTemporalPath(account.name, null)))

        activeExportJob = ExportAttempts.start(exportJob)?.copy(activeRun = downloadSessionToken) ?: run {
            Timber.e(
                "The export of job ${exportJob.id} was started ${ExportAttempts.MAX_ATTEMPTS} times without completing a file, it is given up"
            )
            abandonJob = true
            notifyResult(failed = true)
            return Result.failure()
        }
        writtenDocuments += exportJob.writtenDocuments
        // Taking the job over keeps a stopped run that is still finishing from writing it. Only the
        // run that read it last can take it: the other one was stopped, and its result is ignored.
        if (!exportJobRepository.updateExportJobOfRun(activeExportJob, exportJob.activeRun)) {
            Timber.w("The export job ${exportJob.id} was taken over by another run or removed")
            retryJob = true
            return Result.retry()
        }
        val earlierRunEndedCleanly = exportJob.activeRun.isEmpty()

        var writer: ExportTreeWriter? = null
        return try {
            val destination = DocumentTreeExportDestination(appContext.contentResolver, Uri.parse(exportJob.targetFolderTreeUri))
            // An SD card may not be mounted yet when the export goes on after a reboot.
            if (exportJob.exportRootUri.isNotBlank() && destination.entry(destination.root) == null) {
                throw RetryableExportException(IllegalStateException("The target folder cannot be read at the moment"))
            }
            writer = ExportTreeWriter(
                destination,
                serverSource,
                ::resetAttemptCount,
                writtenDocuments,
                earlierRunEndedCleanly = earlierRunEndedCleanly,
            ) { isStopped }
            val selection = exportJob.fileIds.mapNotNull(::selectedItem)
            if (exportJob.fileIds.size == 1) {
                selection.firstOrNull()?.let { item ->
                    writer.exportSelection(item, destination.root, exportJob.exportRootUri.ifBlank { null }, ::rememberExportRoot)
                }
            } else if (selection.isNotEmpty()) {
                val exportFolder = exportFolder(destination)
                if (exportFolder == null) {
                    Timber.e("Could not create the export folder in the target folder")
                    failedCount += selection.size
                } else {
                    writer.exportInto(exportFolder, selection)
                }
            }
            failedCount += writer.failedCount

            if (isStopped) {
                // The remaining items were skipped, so this run must not be reported as a success.
                Timber.w("Export to a device folder was stopped before finishing, it will be run again")
                // A run stopped because the connection went away must not use up an attempt.
                if (!ExportWork.isOnline(appContext)) activeExportJob = ExportAttempts.takeBack(activeExportJob)
                saveEndOfRun(writer, earlierRunEndedCleanly)
                return Result.retry()
            }

            Timber.i("Export to a device folder finished, ${writer.exportedCount} file(s) written, $failedCount failed")
            notifyResult(failed = failedCount > 0)
            // Anything that could not be exported leaves the target folder incomplete, so it is
            // reported as a failure instead of a silent partial success. Exports are not chained,
            // so this never keeps another export from running.
            if (failedCount > 0) Result.failure() else Result.success()
        } catch (retryable: RetryableExportException) {
            activeExportJob = ExportAttempts.temporaryFailure(activeExportJob) ?: run {
                Timber.e(
                    retryable.cause,
                    "Export job ${exportJob.id} failed again after ${ExportAttempts.MAX_TEMPORARY_FAILURES} retries, it is given up",
                )
                abandonJob = true
                notifyResult(failed = true)
                return Result.failure()
            }
            retryJob = true
            saveEndOfRun(writer, earlierRunEndedCleanly)
            if (!ExportWork.isOnline(appContext)) waitForNetworkBeforeRetry()
            Timber.w(
                retryable.cause,
                "A temporary server or network failure interrupted the export; it will be retried",
            )
            Result.retry()
        } catch (throwable: Throwable) {
            Timber.e(throwable, "Export to device failed")
            notifyResult(failed = true)
            Result.failure()
        }
    }

    /**
     * Returns the export folder of a selection of several items, the one an earlier run created
     * when there is one. A new one is named after the time it was created.
     */
    private fun exportFolder(destination: DocumentTreeExportDestination): String? {
        activeExportJob.exportRootUri.takeIf { it.isNotBlank() }
            ?.let(destination::entry)
            ?.takeIf { it.isDirectory }
            ?.let { return it.document }

        val timestamp = SimpleDateFormat(EXPORT_FOLDER_TIMESTAMP_PATTERN, Locale.ROOT).format(Date())
        val name = ExportDocumentNames.available(
            appContext.getString(R.string.export_folder_name, timestamp),
            destination.children(destination.root).mapTo(HashSet()) { it.name },
        )
        return destination.createDirectory(destination.root, name)?.also(::rememberExportRoot)
    }

    private fun rememberExportRoot(document: String) {
        activeExportJob = activeExportJob.copy(exportRootUri = document)
        saveActiveExportJob()
    }

    // The next run lists and downloads again, starting it before the device is back online would
    // only fail once more. WorkManager applies the update to the next run of this work.
    private fun waitForNetworkBeforeRetry() {
        WorkManager.getInstance(appContext).updateWork(
            ExportWork.request(activeExportJob.id, activeExportJob.accountName, workId = id, waitForNetwork = true)
        )
    }

    private fun resetAttemptCount() {
        if (activeExportJob.attemptCount == 0 && activeExportJob.temporaryFailureCount == 0) return
        activeExportJob = ExportAttempts.progress(activeExportJob)
        saveActiveExportJob()
    }

    /**
     * Marks the job as ended cleanly when the run before this one did and this run left no cut off
     * document behind. Documents a killed run cut off may lie anywhere in the tree, so after such a
     * run the job stays marked until it is done.
     */
    private fun saveEndOfRun(writer: ExportTreeWriter?, earlierRunEndedCleanly: Boolean) {
        if (earlierRunEndedCleanly && writer?.leftIncompleteDocument != true) {
            activeExportJob = activeExportJob.copy(activeRun = "")
        }
        saveActiveExportJob()
    }

    // A job that is gone was removed together with its account, and one that names another run
    // belongs to the run WorkManager started after stopping this one.
    private fun saveActiveExportJob() {
        activeExportJob = activeExportJob.copy(writtenDocuments = writtenDocuments.toMap())
        exportJobRepository.updateExportJobOfRun(activeExportJob, downloadSessionToken)
    }

    private fun selectedItem(fileId: Long): OCFile? {
        val storedFile = getFileByIdUseCase(GetFileByIdUseCase.Params(fileId)).getDataOrNull()
        if (storedFile == null) {
            Timber.e("File with id $fileId is not in the database anymore, it cannot be exported")
            failedCount++
            return null
        }

        // Selected folders are listed directly from the server when they are traversed.
        return if (storedFile.isFolder) storedFile else currentRemoteFile(storedFile)
    }

    /**
     * Returns a directly selected file as currently reported by the server, or null when it does
     * not exist anymore.
     *
     * The database is not authoritative: it only holds what the last refresh of the containing
     * folder reported, so a file changed on another client in the meantime would be exported from
     * an outdated local copy without anybody noticing. Every folder holding a selected file is
     * therefore listed once with a read-only Depth: 1 PROPFIND before its version is looked at.
     *
     * Listing is best effort though. Saving files that are already on the device is a local action
     * that has to keep working without a server, so a folder that cannot be listed
     * leaves the stored file as it is; [obtainCurrentContent] then only exports it when the stored
     * version validators prove the local copy to be the current one, and fails it otherwise.
     */
    private fun currentRemoteFile(localFile: OCFile): OCFile? {
        val parentRemotePath = localFile.getParentRemotePath()
        val remoteChildren = try {
            remoteFolders.get(parentRemotePath, localFile.spaceId)
        } catch (throwable: Throwable) {
            Timber.w(
                throwable,
                "The folder holding ${localFile.remotePath} could not be listed; only a proven-current local copy is exported",
            )
            return localFile
        }

        val remoteFile = remoteChildren.firstOrNull { candidate ->
            candidate.remotePath == localFile.remotePath ||
                (candidate.remoteId != null && candidate.remoteId == localFile.remoteId)
        }
        if (remoteFile == null) {
            Timber.e("${localFile.remotePath} does not exist anymore, it cannot be exported")
            failedCount++
            return null
        }
        return remoteFile.withLocalPropertiesFrom(localFile)
    }

    private fun listRemoteFolderOnce(remotePath: String, spaceId: String?): List<OCFile> {
        val result = getRemoteFolderContentUseCase(
            GetRemoteFolderContentUseCase.Params(
                remotePath = remotePath,
                accountName = account.name,
                spaceId = spaceId,
            )
        )
        result.getThrowableOrNull()?.let { throwable ->
            if (isTemporaryExportFailure(throwable)) throw RetryableExportException(throwable)
            throw throwable
        }
        return result.getDataOrNull().orEmpty()
    }

    private fun OCFile.withLocalPropertiesFrom(localFile: OCFile): OCFile = apply {
        copyLocalPropertiesFrom(localFile)
        // The remote model carries the current server eTag in remoteEtag. etag continues to
        // describe the locally synchronized content, so obtainCurrentContent can compare them.
        etag = localFile.etag
        needsToUpdateThumbnail = localFile.needsToUpdateThumbnail
    }

    private fun localStateFor(remoteFile: OCFile): OCFile {
        val localFile = getFileByRemotePathUseCase(
            GetFileByRemotePathUseCase.Params(
                owner = account.name,
                remotePath = remoteFile.remotePath,
                spaceId = remoteFile.spaceId,
            )
        ).getDataOrNull()
        return if (localFile == null) remoteFile else remoteFile.withLocalPropertiesFrom(localFile)
    }

    private fun deleteTemporaryDownloads() {
        temporaryDownloadRoots.forEach { root ->
            if (root.exists() && !root.deleteRecursively()) {
                Timber.w("Could not remove the export download directory ${root.absolutePath}")
            }
        }
        temporaryDownloadRoots.clear()
    }

    /**
     * Returns the current content of [folder] as known by the server.
     *
     * The database is not authoritative here: a folder that was never opened has no children
     * stored, and the descendants of a folder may have changed since the last refresh, so an
     * export driven by the database alone silently omits files. The subtree is therefore walked
     * folder by folder with a read-only Depth: 1 PROPFIND per folder (openCloud disables Depth:
     * infinity by default). Local state is merged into matching server entries in memory, without
     * reconciling Room or deleting anything from local storage. Lookup failures are thrown so that
     * the folder is reported as failed instead of exported as an empty one.
     */
    private fun listFolderContentFromServer(folder: OCFile): List<OCFile> =
        remoteFolders.get(folder.remotePath, folder.spaceId).map(::localStateFor)

    /**
     * Returns a local path holding the content [ocFile] currently has on the server, downloading
     * it when needed.
     *
     * [OCFile.etag] is the version of the locally synchronized content while [OCFile.remoteEtag]
     * is the version known for the server, so the local copy is only reused when both match.
     * Otherwise exporting the local copy would silently save content that is outdated.
     *
     * Downloads always remain isolated and disposable. Exporting is a read-only action, so it must
     * not move content into the shared cache or update Room while another download, upload, or
     * DocumentsProvider writer may be working on the same file.
     */
    private fun obtainCurrentContent(ocFile: OCFile): ContentToExport {
        val currentPath = ocFile.storagePath?.takeUnless { it.isBlank() }
        // [mayReuseLocalCopy] is what checks that the local copy is actually there and usable.
        if (ocFile.isAvailableLocally && currentPath != null &&
            !ocFile.etag.isNullOrBlank() && ocFile.etag == ocFile.remoteEtag &&
            mayReuseLocalCopy(ocFile, currentPath)
        ) {
            return ContentToExport(path = currentPath, fileToDiscard = null)
        }

        val temporalFolder = File(FileStorageUtils.getTemporalPath(account.name, ocFile.spaceId))
        val downloadRoot = ExportDownloadFolders.of(id, downloadSessionToken, temporalFolder)
        temporaryDownloadRoots += downloadRoot
        val temporalFolderPath = downloadRoot.absolutePath + File.separator
        try {
            val spaceWebDavUrl = getWebdavUrlForSpaceUseCase(
                GetWebDavUrlForSpaceUseCase.Params(accountName = account.name, spaceId = ocFile.spaceId)
            )
            val downloadOperation = DownloadRemoteFileOperation(ocFile.remotePath, temporalFolderPath, spaceWebDavUrl)
            // A cancelled export would otherwise keep downloading until the file is complete.
            downloadOperation.addDatatransferProgressListener { _, _, _, _ ->
                if (isStopped) downloadOperation.cancel()
            }
            executeRemoteOperation { downloadOperation.execute(getClient()) }
        } catch (throwable: Throwable) {
            if (isTemporaryExportFailure(throwable)) throw RetryableExportException(throwable)
            throw throwable
        }
        val temporalFile = File(temporalFolderPath + ocFile.remotePath)
        return ContentToExport(path = temporalFile.absolutePath, fileToDiscard = temporalFile)
    }

    /**
     * Whether the existing local content may be used as the export source. It may not when the
     * file is not on disk at all or when it is in conflict. A copy that was changed on this device
     * and is not uploaded yet may be used: the caller has checked that the server still has the
     * version it is based on, so the local one is the newer of the two.
     */
    private fun mayReuseLocalCopy(ocFile: OCFile, currentPath: String): Boolean =
        File(currentPath).exists() && ocFile.etagInConflict == null

    private fun getClient(): OpenCloudClient = SingleSessionManager.getDefaultSingleton()
        .getClientFor(OpenCloudAccount(AccountUtils.getOpenCloudAccountByName(appContext, account.name), appContext), appContext)

    /**
     * Announces the export as running work. Besides telling the user what is going on, this takes
     * the export out of the ten minutes a background worker is granted, which a large selection
     * exceeds long before it is done. It stays best effort: the system may refuse to start
     * foreground work, and the export itself does not depend on it.
     */
    private suspend fun startForeground() {
        try {
            setForeground(
                ForegroundInfo(
                    notificationId(PROGRESS_NOTIFICATION_SALT),
                    buildProgressNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                )
            )
        } catch (throwable: Throwable) {
            Timber.w(throwable, "Could not run the export to a device folder in the foreground")
        }
    }

    private fun buildProgressNotification(): Notification =
        NotificationUtils.newNotificationBuilder(appContext, DOWNLOAD_NOTIFICATION_CHANNEL_ID)
            .setContentTitle(appContext.getString(R.string.export_files_in_progress_ticker))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .build()

    private fun notifyResult(failed: Boolean) {
        val titleRes = if (failed) R.string.export_files_failed_ticker else R.string.export_files_succeeded_ticker
        createBasicNotification(
            context = appContext,
            contentTitle = appContext.getString(titleRes),
            notificationChannelId = DOWNLOAD_NOTIFICATION_CHANNEL_ID,
            notificationId = notificationId(RESULT_NOTIFICATION_SALT),
            intent = null,
            contentText = "",
            timeOut = if (failed) null else NOTIFICATION_TIMEOUT_STANDARD,
        )
    }

    /**
     * Content ready to be written into the target folder. [fileToDiscard] is set when it lives in
     * a temporary file that has to be removed once the export of this file is over.
     */
    private data class ContentToExport(
        val path: String,
        val fileToDiscard: File?,
    )

    private fun notificationId(salt: Int): Int =
        ((id.hashCode() xor salt) and Int.MAX_VALUE).coerceAtLeast(1)

    companion object {
        const val KEY_PARAM_EXPORT_JOB_ID = "KEY_PARAM_EXPORT_JOB_ID"
        private const val EXPORT_FOLDER_TIMESTAMP_PATTERN = "yyyy-MM-dd HH-mm-ss"
        private const val PROGRESS_NOTIFICATION_SALT = 0x20000000
        private const val RESULT_NOTIFICATION_SALT = 0x60000000
    }
}
