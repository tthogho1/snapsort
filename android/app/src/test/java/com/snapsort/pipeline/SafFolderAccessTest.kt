package com.snapsort.pipeline

import android.content.ContentResolver
import android.content.UriPermission
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.DocumentsContract
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream

/**
 * docs/tests/unit/saf-folder-access.md (UT-SAF-001..018).
 * ContentResolver is a MockK mock, DocumentsContract's static methods are replaced with mockkStatic,
 * and cursors are MatrixCursors. A provider that renames a clashing name (`name (1).jpg`) is
 * reproduced by what createDocument returns and what the display-name query answers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SafFolderAccessTest {
    private companion object {
        const val TREE = "content://example/tree/primary%3APictures"
        const val TREE_DOC_ID = "primary:Pictures"
        const val BASE = "SNAP_20261207_140509"
        const val MIME = "image/jpeg"
        const val ID = DocumentsContract.Document.COLUMN_DOCUMENT_ID
        const val NAME = DocumentsContract.Document.COLUMN_DISPLAY_NAME
        const val MIME_COL = DocumentsContract.Document.COLUMN_MIME_TYPE
        const val SIZE = DocumentsContract.Document.COLUMN_SIZE
        const val MODIFIED = DocumentsContract.Document.COLUMN_LAST_MODIFIED
        const val MAX_ATTEMPTS = 100
    }

    private val tree: Uri = Uri.parse(TREE)
    private val folderUri: Uri = Uri.parse("$TREE/document/primary%3APictures")
    private val childrenUri: Uri = Uri.parse("$TREE/document/primary%3APictures/children")
    private val resolver = mockk<ContentResolver>()
    private val saf = SafFolderAccess(resolver)
    private val nameCursors = mutableListOf<Cursor>()

    @Before
    fun setUp() {
        mockkStatic(DocumentsContract::class)
        every { DocumentsContract.getTreeDocumentId(tree) } returns TREE_DOC_ID
        every { DocumentsContract.buildDocumentUriUsingTree(tree, any()) } answers {
            Uri.parse("$TREE/document/${secondArg<String>()}")
        }
        every { DocumentsContract.buildDocumentUriUsingTree(tree, TREE_DOC_ID) } returns folderUri
        every { DocumentsContract.buildChildDocumentsUriUsingTree(tree, TREE_DOC_ID) } returns childrenUri
    }

    @After
    fun tearDown() = unmockkAll()

    private fun perm(
        uri: Uri,
        read: Boolean,
        write: Boolean,
    ): UriPermission =
        mockk<UriPermission>().also {
            every { it.uri } returns uri
            every { it.isReadPermission } returns read
            every { it.isWritePermission } returns write
        }

    private val other: Uri = Uri.parse("content://example/tree/primary%3ADCIM")

    private fun doc(n: Int): Uri = Uri.parse("content://example/doc/$n")

    private fun wanted(n: Int) = if (n == 0) "$BASE.jpg" else "${BASE}_$n.jpg"

    private fun renamed(n: Int) = wanted(n).replace(".jpg", " (1).jpg")

    private fun listing(vararg rows: Array<Any?>): MatrixCursor =
        MatrixCursor(arrayOf(ID, NAME, MIME_COL, SIZE, MODIFIED)).apply { rows.forEach { addRow(it) } }

    private fun row(
        id: String?,
        name: String?,
        mime: String?,
        size: Long?,
        modified: Long?,
    ): Array<Any?> = arrayOf(id, name, mime, size, modified)

    private fun nameCursor(name: String?): Cursor = MatrixCursor(arrayOf(NAME)).apply { addRow(arrayOf<Any?>(name)) }

    /**
     * A provider for [attempts] creations: the first [taken] names are already used, so the provider
     * renames the new file (`name (1).jpg`); the next one gets the wanted name.
     */
    private fun provider(
        attempts: Int,
        taken: Int,
    ) {
        for (n in 0 until attempts) {
            every { DocumentsContract.createDocument(resolver, folderUri, MIME, wanted(n)) } returns doc(n + 1)
            every { resolver.query(doc(n + 1), any(), null, null, null) } answers {
                nameCursor(if (n < taken) renamed(n) else wanted(n)).also { nameCursors += it }
            }
        }
        every { DocumentsContract.deleteDocument(resolver, any()) } returns true
    }

    private fun createCalls(count: Int) {
        verify(exactly = count) { DocumentsContract.createDocument(any<ContentResolver>(), any(), any(), any()) }
    }

    private fun create() = saf.createUniqueFile(tree, BASE, "jpg", MIME)

    // ---- 3-1. permissions ----

    @Test
    fun `UT-SAF-001 hasPersistedPermission は読み取り権限のある同じ URI のときだけ true`() {
        val cases =
            listOf(
                Triple("same URI, read", listOf(perm(tree, read = true, write = false)), true),
                Triple("same URI, write only", listOf(perm(tree, read = false, write = true)), false),
                Triple("other URI, read", listOf(perm(other, read = true, write = false)), false),
                Triple("empty list", emptyList<UriPermission>(), false),
                Triple("second of several", listOf(perm(other, true, false), perm(tree, true, false)), true),
            )
        for ((label, permissions, expected) in cases) {
            every { resolver.persistedUriPermissions } returns permissions
            assertEquals("UT-SAF-001 $label", expected, saf.hasPersistedPermission(tree))
        }
    }

    @Test
    fun `UT-SAF-002 hasPersistedWritePermission は書き込み権限のある同じ URI のときだけ true`() {
        val cases =
            listOf(
                Triple("same URI, write only", listOf(perm(tree, read = false, write = true)), true),
                Triple("same URI, read only", listOf(perm(tree, read = true, write = false)), false),
                Triple("same URI, read and write", listOf(perm(tree, read = true, write = true)), true),
                Triple("other URI, write", listOf(perm(other, read = false, write = true)), false),
                Triple("empty list", emptyList<UriPermission>(), false),
                Triple("second of several", listOf(perm(other, false, true), perm(tree, false, true)), true),
            )
        for ((label, permissions, expected) in cases) {
            every { resolver.persistedUriPermissions } returns permissions
            assertEquals("UT-SAF-002 $label", expected, saf.hasPersistedWritePermission(tree))
        }
    }

    // ---- 3-2. listing and reading ----

    @Test
    fun `UT-SAF-003 listChildren は直下のファイルを ScannedFile に変換する`() {
        val cursor =
            listing(
                row("d1", "a.jpg", "image/jpeg", 1234L, 1_700_000_000_000L),
                row("dir1", "sub", DocumentsContract.Document.MIME_TYPE_DIR, null, null),
                row("d2", "b.png", "image/png", 10L, 5L),
            )
        every { resolver.query(childrenUri, any(), null, null, null) } returns cursor

        val out = saf.listChildren(tree)

        assertEquals("UT-SAF-003 names", listOf("a.jpg", "b.png"), out.map { it.displayName })
        val a = out[0]
        assertEquals("UT-SAF-003 a id", "d1", a.documentId)
        assertEquals("UT-SAF-003 a uri", Uri.parse("$TREE/document/d1"), a.documentUri)
        assertEquals("UT-SAF-003 a mime", "image/jpeg", a.mimeType)
        assertEquals("UT-SAF-003 a size", 1234L, a.sizeBytes)
        assertEquals("UT-SAF-003 a modified", 1_700_000_000_000L, a.lastModified)
        assertEquals("UT-SAF-003 b uri", Uri.parse("$TREE/document/d2"), out[1].documentUri)
        verify(exactly = 1) { resolver.query(childrenUri, any(), null, null, null) }
        assertTrue("UT-SAF-003 cursor closed", cursor.isClosed)
    }

    @Test
    fun `UT-SAF-004 listChildren は欠けた列を既定値で補う`() {
        val cursor =
            listing(
                row("x1", "no-mime", null, 1L, 1L),
                row(null, "no-id", "image/jpeg", 1L, 1L),
                row("d3", null, "image/jpeg", 1L, 1L),
                row("d4", "no-size.jpg", "image/jpeg", null, 1L),
                row("d5", "no-modified.jpg", "image/jpeg", 1L, null),
            )
        every { resolver.query(childrenUri, any(), null, null, null) } returns cursor

        val out = saf.listChildren(tree)

        assertEquals("UT-SAF-004 rows kept", listOf("d3", "d4", "d5"), out.map { it.documentId })
        assertEquals("UT-SAF-004 name falls back to the document id", "d3", out[0].displayName)
        assertNull("UT-SAF-004 size stays null", out[1].sizeBytes)
        assertEquals("UT-SAF-004 modified defaults to 0", 0L, out[2].lastModified)
    }

    @Test
    fun `UT-SAF-005 listChildren は 0 件のフォルダで空のリスト`() {
        val cursor = listing()
        every { resolver.query(childrenUri, any(), null, null, null) } returns cursor

        assertTrue("UT-SAF-005 empty", saf.listChildren(tree).isEmpty())
        assertTrue("UT-SAF-005 cursor closed", cursor.isClosed)
    }

    @Test
    fun `UT-SAF-006 listChildren は読み取れないフォルダで FOLDER_PERMISSION_LOST`() {
        val security = SecurityException("revoked")
        val illegal = IllegalArgumentException("gone")
        val cases =
            listOf(
                Triple("SecurityException", security, "folder permission revoked"),
                Triple("IllegalArgumentException", illegal, "folder not found"),
                Triple("null", null, "folder cannot be listed"),
            )
        for ((label, error, message) in cases) {
            if (error != null) {
                every { resolver.query(childrenUri, any(), null, null, null) } throws error
            } else {
                every { resolver.query(childrenUri, any(), null, null, null) } returns null
            }

            val thrown = assertThrows(AppException::class.java) { saf.listChildren(tree) }

            assertEquals("UT-SAF-006 $label code", ErrorCode.FOLDER_PERMISSION_LOST, thrown.errorCode)
            assertEquals("UT-SAF-006 $label message", message, thrown.message)
            if (error != null) assertSame("UT-SAF-006 $label cause", error, thrown.cause)
        }
    }

    @Test
    fun `UT-SAF-007 openInputStream は開けたストリームを返し、開けなければ FileNotFoundException`() {
        val uri = doc(1)
        val stream: InputStream = ByteArrayInputStream(byteArrayOf(1))
        every { resolver.openInputStream(uri) } returns stream
        assertSame("UT-SAF-007 stream", stream, saf.openInputStream(uri))

        every { resolver.openInputStream(uri) } returns null
        val thrown = assertThrows(FileNotFoundException::class.java) { saf.openInputStream(uri) }
        assertTrue("UT-SAF-007 message has the URI", thrown.message.orEmpty().contains(uri.toString()))
    }

    // ---- 3-3. createUniqueFile ----

    @Test
    fun `UT-SAF-008 createUniqueFile は希望の名前で作成し、一覧しない`() {
        provider(attempts = 1, taken = 0)

        val file = create()

        assertEquals("UT-SAF-008 result", SafFolderAccess.CreatedFile(doc(1), "$BASE.jpg"), file)
        createCalls(1)
        verify(exactly = 1) { DocumentsContract.createDocument(resolver, folderUri, MIME, "$BASE.jpg") }
        verify(exactly = 0) { resolver.query(childrenUri, any(), any(), any(), any()) }
        verify(exactly = 0) { DocumentsContract.deleteDocument(any<ContentResolver>(), any()) }
        assertTrue("UT-SAF-008 name cursor closed", nameCursors.single().isClosed)
    }

    @Test
    fun `UT-SAF-009 プロバイダーが別名にしたらそのファイルを消して _1 で作り直す`() {
        provider(attempts = 2, taken = 1)

        val file = create()

        assertEquals("UT-SAF-009 result", SafFolderAccess.CreatedFile(doc(2), "${BASE}_1.jpg"), file)
        createCalls(2)
        verify(exactly = 1) { DocumentsContract.deleteDocument(resolver, doc(1)) }
        verify(exactly = 0) { DocumentsContract.deleteDocument(resolver, doc(2)) }
        verifyOrder {
            DocumentsContract.createDocument(resolver, folderUri, MIME, "$BASE.jpg")
            DocumentsContract.deleteDocument(resolver, doc(1))
            DocumentsContract.createDocument(resolver, folderUri, MIME, "${BASE}_1.jpg")
        }
    }

    @Test
    fun `UT-SAF-010 続けて名前が取られていれば _2, _3 と進む`() {
        provider(attempts = 3, taken = 2)

        val file = create()

        assertEquals("UT-SAF-010 result", SafFolderAccess.CreatedFile(doc(3), "${BASE}_2.jpg"), file)
        verifyOrder {
            DocumentsContract.createDocument(resolver, folderUri, MIME, "$BASE.jpg")
            DocumentsContract.createDocument(resolver, folderUri, MIME, "${BASE}_1.jpg")
            DocumentsContract.createDocument(resolver, folderUri, MIME, "${BASE}_2.jpg")
        }
        verify(exactly = 1) { DocumentsContract.deleteDocument(resolver, doc(1)) }
        verify(exactly = 1) { DocumentsContract.deleteDocument(resolver, doc(2)) }
        verify(exactly = 0) { DocumentsContract.deleteDocument(resolver, doc(3)) }
    }

    @Test
    fun `UT-SAF-011 場合A 100 回目（_99）で希望どおりなら成功する`() {
        provider(attempts = MAX_ATTEMPTS, taken = MAX_ATTEMPTS - 1)
        val file = create()
        assertEquals("UT-SAF-011 A result", SafFolderAccess.CreatedFile(doc(MAX_ATTEMPTS), "${BASE}_99.jpg"), file)
        createCalls(MAX_ATTEMPTS)
        verify(exactly = MAX_ATTEMPTS - 1) { DocumentsContract.deleteDocument(any<ContentResolver>(), any()) }
    }

    @Test
    fun `UT-SAF-011 場合B 100 回すべて別名なら諦めて E_CAPTURE_FAILED`() {
        provider(attempts = MAX_ATTEMPTS, taken = MAX_ATTEMPTS)
        val thrown = assertThrows(AppException::class.java) { create() }
        assertEquals("UT-SAF-011 B code", ErrorCode.E_CAPTURE_FAILED, thrown.errorCode)
        assertTrue("UT-SAF-011 B message", thrown.message.orEmpty().contains("no free file name"))
        createCalls(MAX_ATTEMPTS)
        verify(exactly = MAX_ATTEMPTS) { DocumentsContract.deleteDocument(any<ContentResolver>(), any()) }
    }

    @Test
    fun `UT-SAF-012 表示名の問い合わせが null なら希望の名前で成功とみなす`() = displayNameUnknown("null cursor") { null }

    @Test
    fun `UT-SAF-012 表示名の問い合わせが 0 行なら希望の名前で成功とみなす`() = displayNameUnknown("no rows") { MatrixCursor(arrayOf(NAME)) }

    @Test
    fun `UT-SAF-012 表示名の値が null なら希望の名前で成功とみなす`() = displayNameUnknown("null value") { nameCursor(null) }

    private fun displayNameUnknown(
        label: String,
        makeCursor: () -> Cursor?,
    ) {
        every { DocumentsContract.createDocument(resolver, folderUri, MIME, "$BASE.jpg") } returns doc(1)
        every { DocumentsContract.deleteDocument(resolver, any()) } returns true
        every { resolver.query(doc(1), any(), null, null, null) } answers { makeCursor() }

        val file = create()

        assertEquals("UT-SAF-012 $label", SafFolderAccess.CreatedFile(doc(1), "$BASE.jpg"), file)
        verify(exactly = 0) { DocumentsContract.deleteDocument(any<ContentResolver>(), any()) }
        createCalls(1)
    }

    @Test
    fun `UT-SAF-013 プロバイダーがファイルを作らなければ E_CAPTURE_FAILED`() {
        every { DocumentsContract.createDocument(resolver, folderUri, MIME, any()) } returns null

        val thrown = assertThrows(AppException::class.java) { create() }

        assertEquals("UT-SAF-013 code", ErrorCode.E_CAPTURE_FAILED, thrown.errorCode)
        assertEquals("UT-SAF-013 message", "provider created no file", thrown.message)
        createCalls(1)
        verify(exactly = 0) { DocumentsContract.deleteDocument(any<ContentResolver>(), any()) }
    }

    @Test
    fun `UT-SAF-014 書き込めないフォルダ（SecurityException）は FOLDER_PERMISSION_LOST`() {
        val security = SecurityException("no write")
        every { DocumentsContract.createDocument(resolver, folderUri, MIME, "$BASE.jpg") } throws security
        val first = assertThrows(AppException::class.java) { create() }
        assertEquals("UT-SAF-014 security code", ErrorCode.FOLDER_PERMISSION_LOST, first.errorCode)
        assertEquals("UT-SAF-014 security message", "folder not writable", first.message)
        assertSame("UT-SAF-014 security cause", security, first.cause)
    }

    @Test
    fun `UT-SAF-014 見つからないフォルダ（FileNotFoundException）は FOLDER_PERMISSION_LOST`() {
        val notFound = FileNotFoundException("gone")
        every { DocumentsContract.createDocument(resolver, folderUri, MIME, "$BASE.jpg") } throws notFound
        val second = assertThrows(AppException::class.java) { create() }
        assertEquals("UT-SAF-014 not found code", ErrorCode.FOLDER_PERMISSION_LOST, second.errorCode)
        assertEquals("UT-SAF-014 not found message", "folder not found", second.message)
        assertSame("UT-SAF-014 not found cause", notFound, second.cause)
    }

    @Test
    fun `UT-SAF-014 2 回目の試行で SecurityException でも FOLDER_PERMISSION_LOST で、別名のファイルは削除済み`() {
        val laterSecurity = SecurityException("revoked meanwhile")
        provider(attempts = 1, taken = 1)
        every { DocumentsContract.createDocument(resolver, folderUri, MIME, "${BASE}_1.jpg") } throws laterSecurity
        val third = assertThrows(AppException::class.java) { create() }
        assertEquals("UT-SAF-014 later code", ErrorCode.FOLDER_PERMISSION_LOST, third.errorCode)
        assertSame("UT-SAF-014 later cause", laterSecurity, third.cause)
        verify(exactly = 1) { DocumentsContract.deleteDocument(resolver, doc(1)) }
    }

    @Test
    fun `UT-SAF-015 別名のファイルの削除に失敗しても次の名前を試す`() {
        provider(attempts = 2, taken = 1)
        every { DocumentsContract.deleteDocument(resolver, doc(1)) } throws SecurityException("cannot delete")

        val file = create()

        assertEquals("UT-SAF-015 result", SafFolderAccess.CreatedFile(doc(2), "${BASE}_1.jpg"), file)
    }

    // ---- 3-4. writing and deleting ----

    @Test
    fun `UT-SAF-016 openOutputStream は書き込みモード w で開く`() {
        val uri = doc(1)
        val stream: OutputStream = ByteArrayOutputStream()
        every { resolver.openOutputStream(uri, "w") } returns stream
        assertSame("UT-SAF-016 stream", stream, saf.openOutputStream(uri))
        verify(exactly = 1) { resolver.openOutputStream(uri, "w") }

        every { resolver.openOutputStream(uri, "w") } returns null
        val thrown = assertThrows(FileNotFoundException::class.java) { saf.openOutputStream(uri) }
        assertTrue("UT-SAF-016 message has the URI", thrown.message.orEmpty().contains(uri.toString()))
    }

    @Test
    fun `UT-SAF-017 delete は結果を真偽で返し、失敗を例外にしない`() {
        val uri = doc(1)

        every { DocumentsContract.deleteDocument(resolver, uri) } returns true
        assertTrue("UT-SAF-017 true", saf.delete(uri))

        every { DocumentsContract.deleteDocument(resolver, uri) } returns false
        assertFalse("UT-SAF-017 false", saf.delete(uri))

        every { DocumentsContract.deleteDocument(resolver, uri) } throws FileNotFoundException("gone")
        assertFalse("UT-SAF-017 FileNotFoundException", saf.delete(uri))

        every { DocumentsContract.deleteDocument(resolver, uri) } throws SecurityException("denied")
        assertFalse("UT-SAF-017 SecurityException", saf.delete(uri))
    }

    @Test
    fun `UT-SAF-018 delete は想定外の例外を握りつぶさない`() {
        val uri = doc(1)
        every { DocumentsContract.deleteDocument(resolver, uri) } throws IllegalArgumentException("bad uri")

        assertThrows(IllegalArgumentException::class.java) { saf.delete(uri) }
    }
}
