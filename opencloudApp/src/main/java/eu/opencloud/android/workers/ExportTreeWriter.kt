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
import timber.log.Timber
import java.io.File
import java.io.IOException

/**
 * Writes server files and folders into a device folder through [destination].
 *
 * A document found below a folder this export created was written by an earlier run of it or put
 * there on the device. One the export recorded in [writtenDocuments] is kept while it has the size
 * the server reports, written again when the server version changed, and left alone once its
 * modification time shows it was edited on the device. An unrecorded one of the right size is taken
 * as complete. One of another size was cut off by an earlier run and is written again, unless every
 * earlier run ended cleanly: such runs remove what they could not finish, so the document was made
 * on the device. It is kept and its item counts as failed. A destination folder is listed at most
 * once, one the export has just created not at all, and the names are kept in memory from there.
 *
 * [onProgress] is called for every file that is written completely, so that the next run skips it.
 * [writtenDocuments] maps every document written to the end to the modification time it had then.
 * [leftIncompleteDocument] tells that a document cut off by a failure could not be removed.
 */
internal class ExportTreeWriter(
    private val destination: ExportDestination,
    private val source: ExportSource,
    private val onProgress: () -> Unit = {},
    val writtenDocuments: MutableMap<String, Long> = mutableMapOf(),
    private val earlierRunEndedCleanly: Boolean = false,
    private val isStopped: () -> Boolean,
) {
    var exportedCount = 0
        private set
    var failedCount = 0
        private set
    var leftIncompleteDocument = false
        private set

    private var lastFailure: RetryableExportException? = null
    private var exportedAtLastFailure = -1

    /** Exports [items] into [directory], a folder this export created. */
    fun exportInto(directory: String, items: List<OCFile>) {
        exportInto(directory, destination.children(directory), items)
    }

    private fun exportInto(directory: String, documents: List<ExportDestination.Entry>, items: List<OCFile>) {
        val existing = documents.associateBy { it.name.lowercase() }
        // Names are given out from the server listing alone, so that a run that starts over
        // maps every item onto the document the earlier run used for it.
        val namesInUse = mutableSetOf<String>()
        var postponed: RetryableExportException? = null
        // Files in a vault are encrypted and cannot be read outside the web vault app.
        for (item in items.filterNot { it.isVault }) {
            if (isStopped()) return
            val name = ExportDocumentNames.available(item.fileName, namesInUse)
            namesInUse += name
            try {
                export(item, directory, existing[name.lowercase()]) { name }
            } catch (retryable: RetryableExportException) {
                throwIfRepeated(retryable)
                postponed = retryable
            }
        }
        postponed?.let { throw it }
    }

    /**
     * One item the server never delivers must not keep the others from being saved, so the export
     * goes on after it and fails at the end. Two failures without a file written in between are more
     * likely the network, they end the run right away.
     */
    private fun throwIfRepeated(retryable: RetryableExportException) {
        if (retryable === lastFailure) return
        if (exportedCount == exportedAtLastFailure) throw retryable
        lastFailure = retryable
        exportedAtLastFailure = exportedCount
    }

    /**
     * Exports a single selected item straight into [parent], the folder the user picked, which may
     * hold documents of its own. [previous] is the document an earlier run created for the item.
     * Without one, a document is created under a free name and handed to [onCreated], so that a run
     * that starts over writes into it instead of next to it.
     */
    fun exportSelection(item: OCFile, parent: String, previous: String?, onCreated: (String) -> Unit) {
        val earlier = previous?.let(destination::entry)?.takeIf { it.isDirectory == item.isFolder }
        export(item, parent, earlier, onCreated) {
            ExportDocumentNames.available(item.fileName, destination.children(parent).mapTo(HashSet()) { it.name })
        }
    }

    private fun export(
        item: OCFile,
        parent: String,
        existing: ExportDestination.Entry?,
        onCreated: (String) -> Unit = {},
        newName: () -> String,
    ) {
        if (item.isFolder) {
            exportFolder(item, parent, existing?.takeIf { it.isDirectory }, onCreated, newName)
        } else {
            exportFile(item, parent, existing?.takeUnless { it.isDirectory }, onCreated, newName)
        }
    }

    private fun exportFolder(
        folder: OCFile,
        parent: String,
        existing: ExportDestination.Entry?,
        onCreated: (String) -> Unit,
        newName: () -> String,
    ) {
        // Listed before the directory is created: a folder that could not be listed must not leave
        // an empty directory behind that looks like a complete export of an empty folder.
        val children = try {
            source.listFolder(folder)
        } catch (retryable: RetryableExportException) {
            if (isStopped()) return
            throw retryable
        } catch (throwable: Throwable) {
            if (isStopped()) return
            Timber.e(throwable, "Could not list the content of ${folder.remotePath}")
            failedCount++
            return
        }

        if (existing != null) {
            val documents = try {
                destination.children(existing.document)
            } catch (throwable: Throwable) {
                if (isStopped()) return
                Timber.e(throwable, "Could not list the folder an earlier run created for ${folder.remotePath}")
                failedCount++
                return
            }
            exportInto(existing.document, documents, children)
            return
        }

        val directory = try {
            destination.createDirectory(parent, newName())?.also(onCreated)
        } catch (throwable: Throwable) {
            Timber.e(throwable, "Could not create the folder for ${folder.remotePath}")
            null
        } ?: run {
            failedCount++
            return
        }
        exportInto(directory, emptyList(), children)
    }

    private fun exportFile(
        file: OCFile,
        parent: String,
        existing: ExportDestination.Entry?,
        onCreated: (String) -> Unit,
        newName: () -> String,
    ) {
        if (existing != null) {
            if (existing.size == file.length) {
                // The record of a run that was killed is lost, the next edit must still be noticed.
                writtenDocuments.putIfAbsent(existing.document, existing.lastModified)
                return
            }
            val written = writtenDocuments[existing.document]
            if (written == null && earlierRunEndedCleanly) {
                Timber.w("${file.remotePath} is not saved, a document the export did not write has its name")
                failedCount++
                return
            }
            if (written != null && written != existing.lastModified) {
                Timber.i("${file.remotePath} was changed on the device after it was exported, it is kept")
                return
            }
        }

        var content: ExportContent? = null
        try {
            content = source.content(file)
            if (isStopped()) return
            val document = existing?.document
                ?: destination.createFile(parent, newName())?.also(onCreated)
                ?: throw IOException("Could not create a document for ${file.remotePath}")
            write(content.file, document)
            exportedCount++
            destination.entry(document)?.let { writtenDocuments[document] = it.lastModified }
            if (content.file.length() == file.length) onProgress()
        } catch (retryable: RetryableExportException) {
            if (isStopped()) return
            throw retryable
        } catch (throwable: Throwable) {
            if (isStopped()) {
                Timber.w("Export of ${file.remotePath} was interrupted, it is written again")
                return
            }
            Timber.e(throwable, "Export failed for ${file.remotePath}")
            failedCount++
        } finally {
            content?.takeIf { it.isTemporary }?.file?.delete()
        }
    }

    /**
     * Copies [source] into [document]. An incomplete document is removed again; one that cannot be
     * removed, or one left behind by a process that was killed, is caught by its size on the next run.
     */
    private fun write(source: File, document: String) {
        try {
            val output = destination.openOutput(document) ?: throw IOException("Could not open $document for writing")
            output.use {
                source.inputStream().use { input ->
                    val buffer = ByteArray(COPY_BUFFER_SIZE)
                    while (true) {
                        // WorkManager starts a stopped export again while this run may still be
                        // writing, so two runs must not write the same document for long.
                        if (isStopped()) throw IOException("The export was stopped while writing $document")
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                    }
                }
            }
        } catch (throwable: Throwable) {
            if (!destination.delete(document)) leftIncompleteDocument = true
            throw throwable
        }
    }

    private companion object {
        const val COPY_BUFFER_SIZE = 8 * 1024
    }
}

/** Where the server content of an export comes from. */
internal interface ExportSource {
    /** The current server content of [folder]; throws when it cannot be listed. */
    fun listFolder(folder: OCFile): List<OCFile>

    /** A local file holding the current server content of [file]. */
    fun content(file: OCFile): ExportContent
}

/** [file] holds the content to export; it is removed afterwards when [isTemporary]. */
internal data class ExportContent(val file: File, val isTemporary: Boolean)

/** A temporary server or network failure, after which the whole export is tried again later. */
internal class RetryableExportException(cause: Throwable) : Exception(cause)
