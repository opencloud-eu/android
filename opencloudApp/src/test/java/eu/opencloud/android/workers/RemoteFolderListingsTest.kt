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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class RemoteFolderListingsTest {

    private val requests = mutableListOf<Pair<String, String?>>()

    @Test
    fun `a folder is asked for once`() {
        val content = listOf(
            OCFile(owner = "user@cloud.example", length = 1, modificationTimestamp = 0, remotePath = "/a/x.txt", mimeType = "text/plain")
        )
        val listings = RemoteFolderListings { remotePath, spaceId -> requests += remotePath to spaceId; content }

        listings.get("/a/", "space")
        val second = listings.get("/a/", "space")

        assertSame(content, second)
        assertEquals(listOf("/a/" to "space"), requests)
    }

    @Test
    fun `a folder that could not be listed is not asked for again`() {
        val timeout = IllegalStateException("The server did not answer")
        val listings = RemoteFolderListings { remotePath, spaceId -> requests += remotePath to spaceId; throw timeout }

        repeat(3) { assertSame(timeout, assertThrows(IllegalStateException::class.java) { listings.get("/a/", null) }) }

        assertEquals(listOf("/a/" to null), requests)
    }

    @Test
    fun `folders of different spaces are listed separately`() {
        val listings = RemoteFolderListings { remotePath, spaceId -> requests += remotePath to spaceId; emptyList() }

        listings.get("/", "personal")
        listings.get("/", "project")

        assertEquals(listOf("/" to "personal", "/" to "project"), requests)
    }
}
