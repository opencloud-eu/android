/**
 * openCloud Android client application
 *
 * @author David González Verdugo
 * @author Juan Carlos Garrote Gascón
 *
 * Copyright (C) 2023 ownCloud GmbH.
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

package eu.opencloud.android.utils

import eu.opencloud.android.data.executeRemoteOperation
import eu.opencloud.android.lib.common.OpenCloudClient
import eu.opencloud.android.lib.common.operations.RemoteOperationResult.ResultCode
import eu.opencloud.android.lib.resources.files.CheckPathExistenceRemoteOperation
import eu.opencloud.android.lib.resources.files.ReadRemoteFileOperation
import eu.opencloud.android.lib.resources.files.RemoteFile

object RemoteFileUtils {
    /** What a retried upload looks like on the server if an earlier attempt already delivered it. */
    data class EarlierCopy(val size: Long, val sha1Hex: String)

    /**
     * @param alreadyUploaded true if [path] holds the bytes of an earlier attempt of this same upload
     * @param etag ETag of that copy, only meaningful when [alreadyUploaded]
     */
    data class RemotePathResolution(
        val path: String,
        val alreadyUploaded: Boolean = false,
        val etag: String = "",
    )

    /**
     * Checks if remotePath does not exist in the server and returns it, or adds
     * a suffix to it in order to avoid the server file is overwritten.
     *
     * @param openCloudClient
     * @param remotePath
     * @return
     */
    fun getAvailableRemotePath(
        openCloudClient: OpenCloudClient,
        remotePath: String,
        spaceWebDavUrl: String? = null,
        isUserLogged: Boolean,
    ): String = resolveRemotePath(
        openCloudClient = openCloudClient,
        remotePath = remotePath,
        spaceWebDavUrl = spaceWebDavUrl,
        isUserLogged = isUserLogged,
        earlierCopy = null,
    ).path

    /**
     * Like [getAvailableRemotePath], for an upload that may have been attempted before. A response lost
     * after the server stored the file leaves that file behind, and renaming around it would upload the
     * same bytes a second time. When [earlierCopy] is given, a candidate that already holds exactly those
     * bytes is reported as the finished upload instead of being skipped.
     */
    fun resolveRemotePath(
        openCloudClient: OpenCloudClient,
        remotePath: String,
        spaceWebDavUrl: String? = null,
        isUserLogged: Boolean,
        earlierCopy: EarlierCopy?,
        readFile: (String) -> RemoteFile? = { path -> readRemoteFile(openCloudClient, path, spaceWebDavUrl) },
    ): RemotePathResolution {
        val pos = remotePath.lastIndexOf(".")

        fun candidate(count: Int): String = when {
            count == 0 -> remotePath
            pos >= 0 -> "${remotePath.substringBeforeLast('.', "")} ($count).${remotePath.substring(pos + 1)}"
            else -> "$remotePath ($count)"
        }

        var count = 0
        while (true) {
            val path = candidate(count)
            val exists = existsFile(
                openCloudClient = openCloudClient,
                remotePath = path,
                spaceWebDavUrl = spaceWebDavUrl,
                isUserLogged = isUserLogged,
            )
            if (!exists) return RemotePathResolution(path)
            if (earlierCopy != null) {
                val file = readFile(path)
                if (file != null && file.isCopyOf(earlierCopy)) {
                    return RemotePathResolution(path, alreadyUploaded = true, etag = file.etag.orEmpty())
                }
            }
            count++
        }
    }

    private fun RemoteFile.isCopyOf(copy: EarlierCopy): Boolean =
        length == copy.size && checksums.any { it.equals("SHA1:${copy.sha1Hex}", ignoreCase = true) }

    private fun readRemoteFile(client: OpenCloudClient, remotePath: String, spaceWebDavUrl: String?): RemoteFile? {
        val result = ReadRemoteFileOperation(remotePath = remotePath, spaceWebDavUrl = spaceWebDavUrl).execute(client)
        // Gone between the existence check and now: nothing to compare with.
        if (result.code == ResultCode.FILE_NOT_FOUND) return null
        return executeRemoteOperation { result }
    }

    private fun existsFile(
        openCloudClient: OpenCloudClient,
        remotePath: String,
        spaceWebDavUrl: String?,
        isUserLogged: Boolean,
    ): Boolean {
        val existsOperation =
            CheckPathExistenceRemoteOperation(
                remotePath = remotePath,
                isUserLoggedIn = isUserLogged,
                spaceWebDavUrl = spaceWebDavUrl,
            )
        val result = existsOperation.execute(openCloudClient)
        if (result.code == ResultCode.FILE_NOT_FOUND) return false
        return executeRemoteOperation { result }
    }
}
