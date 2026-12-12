package com.snapsort.testutil

import android.content.ContentResolver
import android.content.UriPermission
import android.database.MatrixCursor
import android.net.Uri
import android.provider.DocumentsContract
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * An in-memory documents provider for the camera-capture integration tests (IT-CAM-*), wired to a
 * [ContentResolver] mock and to `DocumentsContract.createDocument` / `deleteDocument`, so the real
 * [com.snapsort.pipeline.SafFolderAccess] runs unchanged on top of it.
 *
 * It behaves like a real provider where the app depends on it:
 * - every folder is a tree `content://snapsort.test/tree/<folder>`; files are flat children of it;
 * - creating a file whose name is taken does not fail: the new file gets another name
 *   (`name (1).jpg`), which is what `SafFolderAccess.createUniqueFile` has to cope with;
 * - the `size` column is the number of bytes written so far (0 right after creation);
 * - persisted URI permissions are controlled with [grant] / [revokeAll].
 *
 * Failures are injected with [beforeCreate], [createFailure], [createsNothing] and [deleteMode].
 * Needs Robolectric (Uri, MatrixCursor). Close it (or call `unmockkAll`) to drop the static mocks.
 */
class TestDocumentProvider : AutoCloseable {
    class Doc(
        val id: String,
        val folder: String,
        var name: String,
        val mime: String,
    ) {
        @Volatile var bytes: ByteArray = ByteArray(0)
    }

    /** An output stream handed out by [ContentResolver.openOutputStream]; remembers whether it was closed. */
    inner class Stream(
        val doc: Doc,
    ) : OutputStream() {
        @Volatile var closed = false

        override fun write(b: Int) {
            synchronized(lock) { doc.bytes += b.toByte() }
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            synchronized(lock) { doc.bytes += b.copyOfRange(off, off + len) }
        }

        override fun close() {
            closed = true
        }
    }

    enum class DeleteMode { REAL, RETURN_FALSE, THROW_SECURITY }

    private val lock = Any()
    private val docs = LinkedHashMap<String, Doc>()
    private val folders = LinkedHashSet<String>()
    private val nextId = AtomicInteger()

    val persisted = CopyOnWriteArrayList<UriPermission>()
    val streams = CopyOnWriteArrayList<Stream>()
    val createCalls = AtomicInteger()
    val deleteCalls = AtomicInteger()

    /** Runs at the start of every `createDocument` with the wanted name (it may block or throw). */
    @Volatile var beforeCreate: (String) -> Unit = {}

    /** `createDocument` throws this (SecurityException, FileNotFoundException, ...). */
    @Volatile var createFailure: Throwable? = null

    /** `createDocument` returns null. */
    @Volatile var createsNothing = false

    @Volatile var deleteMode = DeleteMode.REAL

    val resolver: ContentResolver = mockk()

    init {
        every { resolver.persistedUriPermissions } answers { persisted.toList() }
        every { resolver.query(any(), any(), null, null, null) } answers {
            val uri = firstArg<Uri>()
            val projection = secondArg<Array<String>>()
            synchronized(lock) {
                if (uri.lastPathSegment == "children") {
                    val folder = uri.pathSegments[1]
                    MatrixCursor(projection).also { c ->
                        docs.values.filter { it.folder == folder }.forEach { c.addRow(row(it, projection)) }
                    }
                } else {
                    MatrixCursor(projection).also { c -> docs[uri.lastPathSegment.orEmpty()]?.let { c.addRow(row(it, projection)) } }
                }
            }
        }
        every { resolver.openOutputStream(any(), "w") } answers {
            val uri = firstArg<Uri>()
            synchronized(lock) {
                val doc = docs[uri.lastPathSegment.orEmpty()] ?: throw FileNotFoundException("no such document: $uri")
                doc.bytes = ByteArray(0)
                Stream(doc).also { streams += it }
            }
        }
        every { resolver.openInputStream(any()) } answers {
            val uri = firstArg<Uri>()
            val doc = synchronized(lock) { docs[uri.lastPathSegment.orEmpty()] } ?: throw FileNotFoundException("no such document: $uri")
            ByteArrayInputStream(doc.bytes)
        }
        // Only these two are replaced; the Uri builders of DocumentsContract stay real.
        mockkStatic(DocumentsContract::class)
        every { DocumentsContract.createDocument(any<ContentResolver>(), any(), any(), any()) } answers {
            create(secondArg(), thirdArg(), arg(3))
        }
        every { DocumentsContract.deleteDocument(any<ContentResolver>(), any()) } answers { delete(secondArg()) }
    }

    // ---- setup helpers ----

    fun addFolder(folder: String) {
        synchronized(lock) { folders += folder }
    }

    /** The tree URI the app stores as the target folder. */
    fun tree(folder: String): Uri = Uri.parse("content://$AUTHORITY/tree/$folder")

    /** A persisted permission of the OS on [folder]. */
    fun grant(
        folder: String,
        read: Boolean = true,
        write: Boolean = true,
    ) {
        val uri = tree(folder)
        persisted +=
            mockk<UriPermission>().also {
                every { it.uri } returns uri
                every { it.isReadPermission } returns read
                every { it.isWritePermission } returns write
            }
    }

    fun revokeAll() = persisted.clear()

    /** A file that exists before the test (e.g. a photo the user took earlier). */
    fun addFile(
        folder: String,
        name: String,
        bytes: ByteArray,
        mime: String = "image/jpeg",
    ): Doc =
        synchronized(lock) {
            folders += folder
            Doc("d${nextId.incrementAndGet()}", folder, name, mime).also {
                it.bytes = bytes
                docs[it.id] = it
            }
        }

    // ---- inspection ----

    /** (name, bytes) of every file in [folder], by name. */
    fun files(folder: String): List<Pair<String, ByteArray>> =
        synchronized(lock) {
            docs.values
                .filter { it.folder == folder }
                .map { it.name to it.bytes }
                .sortedBy { it.first }
        }

    fun names(folder: String): List<String> = files(folder).map { it.first }

    fun find(
        folder: String,
        name: String,
    ): Doc? = synchronized(lock) { docs.values.firstOrNull { it.folder == folder && it.name == name } }

    val totalFiles: Int get() = synchronized(lock) { docs.size }

    override fun close() {
        runCatching { io.mockk.unmockkStatic(DocumentsContract::class) }
    }

    // ---- provider behaviour ----

    private fun row(
        doc: Doc,
        projection: Array<String>,
    ): Array<Any?> =
        projection
            .map { column ->
                when (column) {
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID -> doc.id
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME -> doc.name
                    DocumentsContract.Document.COLUMN_MIME_TYPE -> doc.mime
                    DocumentsContract.Document.COLUMN_SIZE -> doc.bytes.size.toLong()
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED -> MODIFIED
                    else -> null
                }
            }.toTypedArray()

    private fun create(
        parent: Uri,
        mime: String,
        wanted: String,
    ): Uri? {
        createCalls.incrementAndGet()
        beforeCreate(wanted)
        createFailure?.let { throw it }
        if (createsNothing) return null
        val folder = parent.pathSegments[1]
        return synchronized(lock) {
            if (folder !in folders) throw FileNotFoundException("no such folder: $parent")
            val taken =
                docs.values
                    .filter { it.folder == folder }
                    .map { it.name }
                    .toSet()
            val name = if (wanted !in taken) wanted else alternative(wanted, taken)
            val doc = Doc("d${nextId.incrementAndGet()}", folder, name, mime)
            docs[doc.id] = doc
            Uri.parse("content://$AUTHORITY/tree/$folder/document/${doc.id}")
        }
    }

    /** `name.jpg` -> `name (1).jpg`, `name (2).jpg`, ... like the providers of the platform. */
    private fun alternative(
        wanted: String,
        taken: Set<String>,
    ): String {
        val dot = wanted.lastIndexOf('.')
        val stem = if (dot > 0) wanted.substring(0, dot) else wanted
        val ext = if (dot > 0) wanted.substring(dot) else ""
        return generateSequence(1) { it + 1 }.map { "$stem ($it)$ext" }.first { it !in taken }
    }

    private fun delete(uri: Uri): Boolean {
        deleteCalls.incrementAndGet()
        when (deleteMode) {
            DeleteMode.RETURN_FALSE -> return false
            DeleteMode.THROW_SECURITY -> throw SecurityException("delete is not allowed")
            DeleteMode.REAL -> Unit
        }
        return synchronized(lock) { docs.remove(uri.lastPathSegment.orEmpty()) != null }
    }

    companion object {
        const val AUTHORITY = "snapsort.test"
        const val MODIFIED = 1_700_000_000_000L
    }
}
