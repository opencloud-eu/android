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

import eu.opencloud.android.domain.files.model.OCFile

/**
 * The server folders one run of an export has listed. Each folder is asked for once, and a failed
 * listing is remembered as well: a server that does not answer would otherwise cost the full
 * timeout again for every selected file in that folder.
 */
internal class RemoteFolderListings(
    private val list: (remotePath: String, spaceId: String?) -> List<OCFile>,
) {
    private val listings = mutableMapOf<Pair<String, String?>, Result<List<OCFile>>>()

    fun get(remotePath: String, spaceId: String?): List<OCFile> =
        listings.getOrPut(remotePath to spaceId) { runCatching { list(remotePath, spaceId) } }.getOrThrow()
}
