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

import eu.opencloud.android.domain.files.model.MIME_DIR
import eu.opencloud.android.domain.files.model.OCFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream

class ExportTreeWriterTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var destination: FakeDestination
    private lateinit var source: FakeSource
    private lateinit var writer: ExportTreeWriter

    @Before
    fun setUp() {
        destination = FakeDestination()
        source = FakeSource(temporaryFolder.newFolder())
        writer = ExportTreeWriter(destination, source) { false }
    }

    @Test
    fun `files and folders are written into the export folder`() {
        source.addFolder("/Music", source.addFile("/Music/a.mp3", "aaa"), source.addFolder("/Music/Live", source.addFile("/Music/Live/b.mp3", "bb")))
        val exportFolder = destination.addDirectory(destination.root, "export")

        writer.exportInto(exportFolder, listOf(source.file("/Music"), source.addFile("/notes.txt", "n")))

        assertEquals(
            setOf("export/Music/a.mp3=aaa", "export/Music/Live/b.mp3=bb", "export/notes.txt=n"),
            destination.files(),
        )
        assertEquals(3, writer.exportedCount)
        assertEquals(0, writer.failedCount)
    }

    @Test
    fun `a file completed by an earlier run is not written again`() {
        val exportFolder = destination.addDirectory(destination.root, "export")
        destination.addFile(exportFolder, "a.mp3", "aaa")

        writer.exportInto(exportFolder, listOf(source.addFile("/a.mp3", "aaa")))

        assertTrue(source.downloaded.isEmpty())
        assertEquals(setOf("export/a.mp3=aaa"), destination.files())
    }

    @Test
    fun `a file cut off by an earlier run is written again in its place`() {
        val exportFolder = destination.addDirectory(destination.root, "export")
        destination.addFile(exportFolder, "a.mp3", "a")

        writer.exportInto(exportFolder, listOf(source.addFile("/a.mp3", "aaa")))

        assertEquals(setOf("export/a.mp3=aaa"), destination.files())
    }

    @Test
    fun `a document changed on the device after an earlier run wrote it is kept`() {
        val exportFolder = destination.addDirectory(destination.root, "export")
        val item = source.addFile("/a.txt", "aaa")
        writer.exportInto(exportFolder, listOf(item))
        destination.change(destination.documentNamed("a.txt"), "aaa and mine")

        ExportTreeWriter(destination, source, writtenDocuments = writer.writtenDocuments) { false }.exportInto(exportFolder, listOf(item))

        assertEquals(setOf("export/a.txt=aaa and mine"), destination.files())
        assertEquals(listOf("/a.txt"), source.downloaded)
    }

    @Test
    fun `a complete document an earlier run did not record is kept once it is changed`() {
        val exportFolder = destination.addDirectory(destination.root, "export")
        val item = source.addFile("/a.txt", "aaa")
        destination.addFile(exportFolder, "a.txt", "aaa")
        writer.exportInto(exportFolder, listOf(item))
        destination.change(destination.documentNamed("a.txt"), "aaa and mine")

        ExportTreeWriter(destination, source, writtenDocuments = writer.writtenDocuments) { false }.exportInto(exportFolder, listOf(item))

        assertEquals(setOf("export/a.txt=aaa and mine"), destination.files())
        assertTrue(source.downloaded.isEmpty())
    }

    @Test
    fun `a document an earlier run wrote is written again when the server version changed`() {
        val exportFolder = destination.addDirectory(destination.root, "export")
        writer.exportInto(exportFolder, listOf(source.addFile("/a.txt", "aaa")))

        ExportTreeWriter(destination, source, writtenDocuments = writer.writtenDocuments) { false }
            .exportInto(exportFolder, listOf(source.addFile("/a.txt", "bbbb")))

        assertEquals(setOf("export/a.txt=bbbb"), destination.files())
    }

    @Test
    fun `a document someone put in place of a file that failed is kept after a run that ended cleanly`() {
        source.failingForNow += "/a.txt"
        val exportFolder = destination.addDirectory(destination.root, "export")
        val item = source.addFile("/a.txt", "aaa")
        assertThrows(RetryableExportException::class.java) { writer.exportInto(exportFolder, listOf(item)) }
        source.failingForNow.clear()
        destination.addFile(exportFolder, "a.txt", "mine")

        val next = ExportTreeWriter(destination, source, writtenDocuments = writer.writtenDocuments, earlierRunEndedCleanly = true) { false }
        next.exportInto(exportFolder, listOf(item))

        assertEquals(setOf("export/a.txt=mine"), destination.files())
        assertEquals(1, next.failedCount)
    }

    @Test
    fun `a local copy of another size an earlier run wrote is written again after a run that ended cleanly`() {
        val exportFolder = destination.addDirectory(destination.root, "export")
        val item = source.addFile("/a.txt", "aaa")
        source.localEdits["/a.txt"] = "aaa and mine"
        writer.exportInto(exportFolder, listOf(item))

        val next = ExportTreeWriter(destination, source, writtenDocuments = writer.writtenDocuments, earlierRunEndedCleanly = true) { false }
        next.exportInto(exportFolder, listOf(item))

        assertEquals(0, next.failedCount)
        assertEquals(listOf("/a.txt", "/a.txt"), source.downloaded)
    }

    @Test
    fun `a cut off document that cannot be removed is reported`() {
        destination.failingWrites += "a.mp3"
        destination.failingDeletes += "a.mp3"
        val exportFolder = destination.addDirectory(destination.root, "export")

        writer.exportInto(exportFolder, listOf(source.addFile("/a.mp3", "aaa")))

        assertTrue(writer.leftIncompleteDocument)
    }

    @Test
    fun `a folder started by an earlier run is completed`() {
        val exportFolder = destination.addDirectory(destination.root, "export")
        val music = destination.addDirectory(exportFolder, "Music")
        destination.addFile(music, "a.mp3", "aaa")
        source.addFolder("/Music", source.addFile("/Music/a.mp3", "aaa"), source.addFile("/Music/b.mp3", "bb"))

        writer.exportInto(exportFolder, listOf(source.file("/Music")))

        assertEquals(setOf("export/Music/a.mp3=aaa", "export/Music/b.mp3=bb"), destination.files())
        assertEquals(listOf("/Music/b.mp3"), source.downloaded)
    }

    @Test
    fun `every destination folder is listed once`() {
        val files = (1..50).map { source.addFile("/Music/$it.mp3", "x") }
        source.addFolder("/Music", *files.toTypedArray())
        val exportFolder = destination.addDirectory(destination.root, "export")
        destination.addDirectory(exportFolder, "Music")

        writer.exportInto(exportFolder, listOf(source.file("/Music")))

        assertEquals(2, destination.listings)
    }

    @Test
    fun `a folder the export has just created is not listed`() {
        source.addFolder("/Music", source.addFile("/Music/a.mp3", "aaa"))
        val exportFolder = destination.addDirectory(destination.root, "export")

        writer.exportInto(exportFolder, listOf(source.file("/Music")))

        assertEquals(1, destination.listings)
    }

    @Test
    fun `an export that starts over finds the documents whose names the device changed`() {
        val exportFolder = destination.addDirectory(destination.root, "export")
        val items = listOf(source.addFile("/file:1.txt", "a"), source.addFile("/file_1.txt", "bb"), source.addFile("/what?.txt", "c"))
        writer.exportInto(exportFolder, items)

        ExportTreeWriter(destination, source) { false }.exportInto(exportFolder, items)

        assertEquals(setOf("export/file_1.txt=a", "export/file_1 (1).txt=bb", "export/what_.txt=c"), destination.files())
        assertEquals(3, source.downloaded.size)
    }

    @Test
    fun `a folder of an earlier run that cannot be listed fails alone`() {
        source.addFolder("/s1", source.addFile("/s1/a.txt", "a"))
        source.addFolder("/s2", source.addFile("/s2/b.txt", "b"))
        val exportFolder = destination.addDirectory(destination.root, "export")
        destination.unlistable += destination.addDirectory(exportFolder, "s1")

        writer.exportInto(exportFolder, listOf(source.file("/s1"), source.file("/s2")))

        assertEquals(setOf("export/s2/b.txt=b"), destination.files())
        assertEquals(1, writer.failedCount)
    }

    @Test
    fun `names that differ only in case are numbered`() {
        val exportFolder = destination.addDirectory(destination.root, "export")

        writer.exportInto(exportFolder, listOf(source.addFile("/a/Report.pdf", "1"), source.addFile("/b/report.pdf", "2")))

        assertEquals(setOf("export/Report.pdf=1", "export/report (1).pdf=2"), destination.files())
    }

    @Test
    fun `a folder whose content cannot be listed is not created`() {
        source.addFolder("/Broken")
        source.unlistable += "/Broken"
        val exportFolder = destination.addDirectory(destination.root, "export")

        writer.exportInto(exportFolder, listOf(source.file("/Broken"), source.addFile("/ok.txt", "ok")))

        assertEquals(setOf("export/", "export/ok.txt=ok"), destination.entries())
        assertEquals(1, writer.failedCount)
    }

    @Test
    fun `a write that fails leaves no incomplete document behind`() {
        val exportFolder = destination.addDirectory(destination.root, "export")
        destination.failingWrites += "a.mp3"

        writer.exportInto(exportFolder, listOf(source.addFile("/a.mp3", "aaa"), source.addFile("/b.mp3", "bb")))

        assertEquals(setOf("export/b.mp3=bb"), destination.files())
        assertEquals(1, writer.failedCount)
    }

    @Test
    fun `a single selection gets a free name next to the documents already there`() {
        destination.addFile(destination.root, "report.pdf", "mine")
        val created = mutableListOf<String>()

        writer.exportSelection(source.addFile("/report.pdf", "theirs"), destination.root, previous = null, onCreated = created::add)

        assertEquals(setOf("report.pdf=mine", "report (1).pdf=theirs"), destination.files())
        assertEquals(listOf(destination.documentNamed("report (1).pdf")), created)
    }

    @Test
    fun `a single selection goes on in the document an earlier run created`() {
        destination.addFile(destination.root, "report.pdf", "mine")
        val previous = destination.addFile(destination.root, "report (1).pdf", "the")
        val created = mutableListOf<String>()

        writer.exportSelection(source.addFile("/report.pdf", "theirs"), destination.root, previous, created::add)

        assertEquals(setOf("report.pdf=mine", "report (1).pdf=theirs"), destination.files())
        assertTrue(created.isEmpty())
    }

    @Test
    fun `a selected folder is created under a free name and filled`() {
        destination.addDirectory(destination.root, "Music")
        source.addFolder("/Music", source.addFile("/Music/a.mp3", "aaa"))
        val created = mutableListOf<String>()

        writer.exportSelection(source.file("/Music"), destination.root, previous = null, onCreated = created::add)

        assertEquals(setOf("Music/", "Music (1)/", "Music (1)/a.mp3=aaa"), destination.entries())
        assertEquals(listOf(destination.documentNamed("Music (1)")), created)
    }

    @Test
    fun `a vault inside a folder is left out`() {
        val vault = source.addFolder("/Documents/Private.vault", source.addFile("/Documents/Private.vault/x1", "encrypted")).copy(isVault = true)
        source.addFolder("/Documents", vault, source.addFile("/Documents/a.txt", "a"))

        writer.exportSelection(source.file("/Documents"), destination.root, previous = null, onCreated = {})

        assertEquals(setOf("Documents/", "Documents/a.txt=a"), destination.entries())
        assertEquals(listOf("/Documents/a.txt"), source.downloaded)
        assertEquals(0, writer.failedCount)
    }

    @Test
    fun `every completed file is progress`() {
        var progress = 0
        writer = ExportTreeWriter(destination, source, onProgress = { progress++ }) { false }
        val exportFolder = destination.addDirectory(destination.root, "export")
        destination.addFile(exportFolder, "a.mp3", "aaa")
        destination.failingWrites += "b.mp3"

        writer.exportInto(
            exportFolder,
            listOf(source.addFile("/a.mp3", "aaa"), source.addFile("/b.mp3", "bb"), source.addFile("/c.mp3", "c")),
        )

        assertEquals(1, progress)
    }

    @Test
    fun `a file the next run would write again is no progress`() {
        var progress = 0
        writer = ExportTreeWriter(destination, source, onProgress = { progress++ }) { false }
        val exportFolder = destination.addDirectory(destination.root, "export")

        writer.exportInto(exportFolder, listOf(source.addFile("/a.mp3", "aaa").copy(length = 5)))

        assertEquals(1, writer.exportedCount)
        assertEquals(0, progress)
    }

    @Test
    fun `nothing is written once the export is stopped`() {
        writer = ExportTreeWriter(destination, source) { true }
        val exportFolder = destination.addDirectory(destination.root, "export")

        writer.exportInto(exportFolder, listOf(source.addFile("/a.mp3", "aaa")))

        assertFalse(destination.files().any { it.startsWith("export/a.mp3") })
    }

    @Test
    fun `an item that fails for now does not keep the rest from being saved`() {
        source.failingForNow += "/b.mp3"
        val exportFolder = destination.addDirectory(destination.root, "export")
        val items = listOf(source.addFile("/a.mp3", "aaa"), source.addFile("/b.mp3", "bb"), source.addFile("/c.mp3", "c"))

        assertThrows(RetryableExportException::class.java) { writer.exportInto(exportFolder, items) }

        assertEquals(setOf("export/a.mp3=aaa", "export/c.mp3=c"), destination.files())
    }

    @Test
    fun `an item that fails for now inside a folder does not keep the items after the folder from being saved`() {
        source.failingForNow += "/Music/a.mp3"
        source.addFolder("/Music", source.addFile("/Music/a.mp3", "aaa"), source.addFile("/Music/b.mp3", "bb"))
        val exportFolder = destination.addDirectory(destination.root, "export")

        assertThrows(RetryableExportException::class.java) {
            writer.exportInto(exportFolder, listOf(source.file("/Music"), source.addFile("/c.mp3", "c")))
        }

        assertEquals(setOf("export/Music/b.mp3=bb", "export/c.mp3=c"), destination.files())
    }

    @Test
    fun `two items in a row that fail for now end the run`() {
        source.failingForNow += setOf("/a.mp3", "/b.mp3")
        val exportFolder = destination.addDirectory(destination.root, "export")
        val items = listOf(source.addFile("/a.mp3", "aaa"), source.addFile("/b.mp3", "bb"), source.addFile("/c.mp3", "c"))

        assertThrows(RetryableExportException::class.java) { writer.exportInto(exportFolder, items) }

        assertTrue(destination.files().isEmpty())
        assertEquals(listOf("/a.mp3", "/b.mp3"), source.downloaded)
    }

    private class FakeSource(private val downloads: File) : ExportSource {
        private val files = mutableMapOf<String, OCFile>()
        private val folderContent = mutableMapOf<String, List<OCFile>>()
        private val contents = mutableMapOf<String, String>()
        val unlistable = mutableSetOf<String>()
        val failingForNow = mutableSetOf<String>()
        val localEdits = mutableMapOf<String, String>()
        val downloaded = mutableListOf<String>()

        fun file(remotePath: String): OCFile = files.getValue(remotePath)

        fun addFile(remotePath: String, content: String): OCFile =
            ocFile(remotePath, "audio/mpeg", content.length.toLong()).also {
                files[remotePath] = it
                contents[remotePath] = content
            }

        fun addFolder(remotePath: String, vararg children: OCFile): OCFile =
            ocFile(remotePath, MIME_DIR, 0).also {
                files[remotePath] = it
                folderContent[remotePath] = children.toList()
            }

        override fun listFolder(folder: OCFile): List<OCFile> {
            if (folder.remotePath in unlistable) throw IllegalStateException("PROPFIND failed")
            return folderContent.getValue(folder.remotePath)
        }

        override fun content(file: OCFile): ExportContent {
            downloaded += file.remotePath
            if (file.remotePath in failingForNow) throw RetryableExportException(IOException("The proxy cut the download off"))
            val content = localEdits[file.remotePath] ?: contents.getValue(file.remotePath)
            val download = File(downloads, downloaded.size.toString()).apply { writeText(content) }
            return ExportContent(download, isTemporary = true)
        }

        private fun ocFile(remotePath: String, mimeType: String, length: Long) = OCFile(
            owner = "user@cloud.example",
            length = length,
            modificationTimestamp = 0,
            remotePath = remotePath,
            mimeType = mimeType,
        )
    }

    private class FakeDestination : ExportDestination {
        private class Node(val name: String, val isDirectory: Boolean, val parent: String?, var content: String = "", var lastModified: Long = 0)

        private val nodes = linkedMapOf<String, Node>()
        private var nextDocument = 0
        private var clock = 0L
        val failingWrites = mutableSetOf<String>()
        val failingDeletes = mutableSetOf<String>()
        val unlistable = mutableSetOf<String>()
        var listings = 0
        val root = add(null, "", isDirectory = true)

        fun addDirectory(parent: String, name: String): String = add(parent, name, isDirectory = true)

        fun addFile(parent: String, name: String, content: String): String =
            add(parent, name, isDirectory = false).also { nodes.getValue(it).content = content }

        fun change(document: String, content: String) {
            nodes.getValue(document).apply {
                this.content = content
                lastModified = ++clock
            }
        }

        fun documentNamed(name: String): String = nodes.entries.single { it.value.name == name }.key

        fun files(): Set<String> = nodes.filterValues { !it.isDirectory }.map { (document, node) -> "${path(document)}=${node.content}" }.toSet()

        fun entries(): Set<String> = nodes.filter { it.key != root }.map { (document, node) ->
            if (node.isDirectory) "${path(document)}/" else "${path(document)}=${node.content}"
        }.toSet()

        private fun path(document: String): String {
            val node = nodes.getValue(document)
            val parent = node.parent?.takeIf { it != root } ?: return node.name
            return path(parent) + "/" + node.name
        }

        private fun add(parent: String?, name: String, isDirectory: Boolean): String {
            if (parent != null && nodes.values.any { it.parent == parent && it.name.equals(name, ignoreCase = true) }) {
                throw IllegalStateException("$name is already in the folder")
            }
            return "document-${nextDocument++}".also { nodes[it] = Node(name, isDirectory, parent) }
        }

        private fun entryOf(document: String, node: Node) =
            ExportDestination.Entry(document, node.name, node.isDirectory, node.content.length.toLong(), node.lastModified)

        override fun children(directory: String): List<ExportDestination.Entry> {
            listings++
            if (directory in unlistable) throw IllegalArgumentException("Missing file $directory")
            return nodes.filterValues { it.parent == directory }.map { (document, node) -> entryOf(document, node) }
        }

        override fun entry(document: String): ExportDestination.Entry? = nodes[document]?.let { entryOf(document, it) }

        override fun createDirectory(parent: String, name: String): String = add(parent, storedName(parent, name), isDirectory = true)

        override fun createFile(parent: String, name: String): String = add(parent, storedName(parent, name), isDirectory = false)

        // What the external storage provider does with a requested name: characters a FAT file
        // system does not allow become "_", and a name that is taken gets a number.
        private fun storedName(parent: String, requested: String): String {
            val valid = requested.map { if (it in "\"*/:<>?\\|") '_' else it }.joinToString("")
            val taken = nodes.values.filter { it.parent == parent }.map { it.name.lowercase() }.toSet()
            if (valid.lowercase() !in taken) return valid
            val base = valid.substringBeforeLast('.')
            val extension = valid.removePrefix(base)
            return generateSequence(1) { it + 1 }.map { "$base ($it)$extension" }.first { it.lowercase() !in taken }
        }

        override fun openOutput(document: String): OutputStream {
            val node = nodes.getValue(document)
            return object : ByteArrayOutputStream() {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (node.name in failingWrites) throw IOException("The disk is full")
                    super.write(b, off, len)
                }

                override fun close() {
                    super.close()
                    node.content = toString(Charsets.UTF_8.name())
                    node.lastModified = ++clock
                }
            }
        }

        override fun delete(document: String): Boolean {
            if (nodes[document]?.name in failingDeletes) return false
            nodes.remove(document)
            return true
        }
    }
}
