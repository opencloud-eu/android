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
 * Everything below a folder this export created belongs to the export, so a document found there
 * was written by an earlier run of it that was stopped: a file of the size the server reports is
 * complete and kept, any other one is written again in place. That makes a run that starts over
 * cheap without any record of which files are done. A destination folder is listed at most once,
 * one the export has just created not at all, and the names are kept in memory from there.
 */
internal class ExportTreeWriter(
    private val destination: ExportDestination,
    private val source: ExportSource,
    private val isStopped: () -> Boolean,
) {
    var exportedCount = 0
        private set
    var failedCount = 0
        private set

    /** Exports [items] into [directory], a folder this export created. */
    fun exportInto(directory: String, items: List<OCFile>) {
        exportInto(directory, destination.children(directory), items)
    }

    private fun exportInto(directory: String, documents: List<ExportDestination.Entry>, items: List<OCFile>) {
        val existing = documents.associateBy { it.name.lowercase() }
        // Names are given out from the server listing alone, so that a run that starts over
        // maps every item onto the document the earlier run used for it.
        val namesInUse = mutableSetOf<String>()
        for (item in items) {
            if (isStopped()) return
            val name = ExportDocumentNames.available(item.fileName, namesInUse)
            namesInUse += name
            export(item, directory, existing[name.lowercase()]) { name }
        }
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
        if (existing != null && existing.size == file.length) return

        var content: ExportContent? = null
        try {
            content = source.content(file)
            if (isStopped()) return
            val document = existing?.document
                ?: destination.createFile(parent, newName())?.also(onCreated)
                ?: throw IOException("Could not create a document for ${file.remotePath}")
            write(content.file, document)
            exportedCount++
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
     * Copies [source] into [document]. An incomplete document is removed again; one left behind by
     * a process that was killed is caught by its size on the next run.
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
            destination.delete(document)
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
