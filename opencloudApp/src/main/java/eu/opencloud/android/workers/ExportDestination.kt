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

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.webkit.MimeTypeMap
import timber.log.Timber
import java.io.IOException
import java.io.OutputStream

/** The device folder an export writes into. Documents are addressed by their URI. */
internal interface ExportDestination {
    /** Every document directly inside [directory], read with one query. */
    fun children(directory: String): List<Entry>

    /** [document], or null when it is not there anymore. */
    fun entry(document: String): Entry?

    fun createDirectory(parent: String, name: String): String?

    fun createFile(parent: String, name: String): String?

    /** Opens [document] for writing from its start, dropping what it held. */
    fun openOutput(document: String): OutputStream?

    /** Returns false when [document] could not be removed. */
    fun delete(document: String): Boolean

    data class Entry(
        val document: String,
        val name: String,
        val isDirectory: Boolean,
        val size: Long,
        val lastModified: Long,
    )
}

/**
 * An [ExportDestination] on a folder tree the user granted through the Storage Access Framework.
 * It queries the provider directly: DocumentFile answers every name and size with a query of its
 * own, which makes a folder of n documents cost n queries.
 */
internal class DocumentTreeExportDestination(
    private val contentResolver: ContentResolver,
    private val treeUri: Uri,
) : ExportDestination {

    val root: String = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri)).toString()

    override fun children(directory: String): List<ExportDestination.Entry> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getDocumentId(Uri.parse(directory)))
        // Without a listing every document would look missing and be written a second time.
        return query(childrenUri) ?: throw IOException("Could not list $directory")
    }

    override fun entry(document: String): ExportDestination.Entry? = try {
        query(Uri.parse(document))?.firstOrNull()
    } catch (exception: Exception) {
        // Providers report a document that was removed in different ways, some by throwing.
        Timber.w(exception, "$document cannot be read anymore")
        null
    }

    override fun createDirectory(parent: String, name: String): String? =
        DocumentsContract.createDocument(contentResolver, Uri.parse(parent), Document.MIME_TYPE_DIR, name)?.toString()

    // The type is taken from the name: providers append the extension of any other type to it,
    // and the export would then not find the document by its name when it starts over.
    override fun createFile(parent: String, name: String): String? {
        val extension = name.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: MIME_OCTET_STREAM
        return DocumentsContract.createDocument(contentResolver, Uri.parse(parent), mimeType, name)?.toString()
    }

    // "wt" and not "w": some providers keep the old end of a longer document with plain "w".
    override fun openOutput(document: String): OutputStream? {
        val descriptor = contentResolver.openFileDescriptor(Uri.parse(document), MODE_WRITE_TRUNCATE) ?: return null
        return object : ParcelFileDescriptor.AutoCloseOutputStream(descriptor) {
            // Android ignores errors while it closes the file, and a full disk may only show up then.
            override fun close() {
                try {
                    if (fd.valid()) Os.fsync(fd)
                } catch (exception: ErrnoException) {
                    // A pipe cannot be synced, and some providers hand one out.
                    if (exception.errno != OsConstants.EINVAL && exception.errno != OsConstants.EROFS) {
                        throw IOException("Could not write $document completely", exception)
                    }
                } finally {
                    super.close()
                }
            }
        }
    }

    override fun delete(document: String): Boolean =
        try {
            DocumentsContract.deleteDocument(contentResolver, Uri.parse(document))
        } catch (exception: Exception) {
            Timber.w(exception, "Could not remove the incomplete document $document")
            false
        }

    private fun query(uri: Uri): List<ExportDestination.Entry>? =
        contentResolver.query(uri, PROJECTION, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        ExportDestination.Entry(
                            document = DocumentsContract.buildDocumentUriUsingTree(treeUri, cursor.getString(0)).toString(),
                            name = cursor.getString(1).orEmpty(),
                            isDirectory = cursor.getString(2) == Document.MIME_TYPE_DIR,
                            size = if (cursor.isNull(3)) 0 else cursor.getLong(3),
                            lastModified = if (cursor.isNull(4)) 0 else cursor.getLong(4),
                        )
                    )
                }
            }
        }

    private companion object {
        const val MODE_WRITE_TRUNCATE = "wt"
        const val MIME_OCTET_STREAM = "application/octet-stream"
        val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )
    }
}
