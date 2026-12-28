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

import timber.log.Timber
import java.io.File
import java.util.UUID

/**
 * The folders an export downloads into, below the temporary folder of the account or of a space.
 * Every run has its own, because a stopped run may still be writing when the next one starts.
 */
internal object ExportDownloadFolders {

    fun of(workId: UUID, run: String, temporalFolder: File): File = File(temporalFolder, prefix(workId) + run)

    /** Deletes what the runs of [workId] downloaded, including runs whose process was killed. */
    fun deleteAll(workId: UUID, accountFolder: File) {
        val spaceFolders = accountFolder.directories()
        (spaceFolders + spaceFolders.flatMap { it.directories() })
            .filter { it.name.startsWith(prefix(workId)) }
            .forEach { folder ->
                if (!folder.deleteRecursively()) Timber.w("Could not remove the export download folder $folder")
            }
    }

    private fun prefix(workId: UUID) = "export-$workId-"

    private fun File.directories(): List<File> = listFiles { file -> file.isDirectory }.orEmpty().toList()
}
