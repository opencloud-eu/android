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

internal object ExportDocumentNames {

    private const val INVALID_FAT_CHARACTERS = "\"*/:<>?\\|"

    /**
     * Returns [fileName], or when a document of that name is already there, the first free name in
     * the "report (1).pdf" form Android's own file providers use. Names are compared ignoring case
     * because shared storage on most devices does.
     *
     * Characters a FAT file system does not allow are replaced the way the external storage
     * provider replaces them anyway, and dots at the end are dropped like it does, so that the name
     * asked for is the name stored. An export that starts over looks its documents up by name and
     * would not find them otherwise.
     */
    fun available(fileName: String, namesInUse: Set<String>): String {
        val validName = fileName.map { if (it < ' ' || it == '\u007f' || it in INVALID_FAT_CHARACTERS) '_' else it }
            .joinToString("").trimEnd('.').ifEmpty { "_" }
        val taken = namesInUse.mapTo(HashSet()) { it.lowercase() }
        if (validName.lowercase() !in taken) return validName

        val separatorIndex = validName.lastIndexOf('.')
        val hasExtension = separatorIndex > 0 && separatorIndex < validName.length - 1
        val baseName = if (hasExtension) validName.substring(0, separatorIndex) else validName
        val extension = if (hasExtension) validName.substring(separatorIndex) else ""
        return generateSequence(1) { it + 1 }
            .map { number -> "$baseName ($number)$extension" }
            .first { candidate -> candidate.lowercase() !in taken }
    }
}
