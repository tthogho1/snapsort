package com.snapsort.pipeline

import android.net.Uri
import com.snapsort.common.AppException
import com.snapsort.common.ErrorCode
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class FolderScannerTest {
    private fun file(
        name: String,
        mime: String,
    ) = ScannedFile(name, mockk<Uri>(), name, mime, 1L, 0L)

    @Test
    fun `jpeg and png are always supported, case-insensitively`() {
        listOf("image/jpeg", "image/png", "IMAGE/JPEG").forEach { assertTrue(FolderScanner.isSupported(it, 26), it) }
    }

    @Test
    fun `heic and heif need API 28`() {
        assertFalse(FolderScanner.isSupported("image/heic", 27))
        assertFalse(FolderScanner.isSupported("image/heif", 27))
        assertTrue(FolderScanner.isSupported("image/heic", 28))
        assertTrue(FolderScanner.isSupported("image/heif", 34))
    }

    @Test
    fun `other types are not supported`() {
        listOf("image/gif", "image/webp", "video/mp4", "application/pdf", "").forEach {
            assertFalse(FolderScanner.isSupported(it, 34), it)
        }
    }

    @Test
    fun `select filters and sorts by display name`() {
        val files =
            listOf(
                file("c.jpg", "image/jpeg"),
                file("notes.txt", "text/plain"),
                file("a.png", "image/png"),
                file("b.heic", "image/heic"),
                file("clip.mp4", "video/mp4"),
            )
        assertEquals(listOf("a.png", "b.heic", "c.jpg"), FolderScanner.select(files, 34).map { it.displayName })
        assertEquals(listOf("a.png", "c.jpg"), FolderScanner.select(files, 26).map { it.displayName })
    }

    // ---- spec-traceable cases (docs/tests/unit/folder-scanner.md) ----

    private fun doc(
        id: String,
        name: String,
        mime: String = "image/jpeg",
        size: Long? = 1L,
        modified: Long = 0L,
    ) = ScannedFile(id, mockk<Uri>(), name, mime, size, modified)

    private fun names(list: List<ScannedFile>) = list.map { it.displayName }

    @Test
    fun `UT-SCAN-001 JPEG と PNG は常に対象`() {
        val out = FolderScanner.select(listOf(doc("1", "a.jpg"), doc("2", "b.png", "image/png")), 26)
        assertEquals(listOf("a.jpg", "b.png"), names(out), "UT-SCAN-001")
    }

    @Test
    fun `UT-SCAN-002 HEIC HEIF は API 28 以上だけ対象`() {
        val heif = listOf(doc("1", "a.heic", "image/heic"), doc("2", "b.heif", "image/heif"))
        for (sdk in listOf(26, 27)) {
            assertTrue(FolderScanner.select(heif, sdk).isEmpty(), "UT-SCAN-002 sdk=$sdk")
        }
        for (sdk in listOf(28, 35)) {
            assertEquals(2, FolderScanner.select(heif, sdk).size, "UT-SCAN-002 sdk=$sdk")
        }
        assertEquals(28, FolderScanner.HEIF_MIN_SDK, "UT-SCAN-002")
    }

    @Test
    fun `UT-SCAN-003 対象外の MIME は除外する`() {
        val mimes =
            listOf(
                "image/gif",
                "image/webp",
                "image/bmp",
                "image/jpg",
                "image/*",
                "video/mp4",
                "application/pdf",
                "text/plain",
                "application/octet-stream",
                "",
            )
        val files = mimes.mapIndexed { i, m -> doc("d$i", "f$i", m) }
        assertTrue(FolderScanner.select(files, 35).isEmpty(), "UT-SCAN-003")
    }

    @Test
    fun `UT-SCAN-004 MIME の判定は大文字小文字を区別しない`() {
        val mimes = listOf("IMAGE/JPEG", "Image/Png", "IMAGE/HEIC", "image/HEIF")
        val files = mimes.mapIndexed { i, m -> doc("d$i", "f$i", m) }
        val out = FolderScanner.select(files, 35)
        assertEquals(4, out.size, "UT-SCAN-004")
        assertEquals(mimes, out.map { it.mimeType }, "UT-SCAN-004 mime unchanged")
    }

    @Test
    fun `UT-SCAN-005 表示名の順に並べ 同じ名前は元の順を保つ`() {
        val abc = FolderScanner.select(listOf(doc("1", "c.jpg"), doc("2", "a.jpg"), doc("3", "b.jpg")), 35)
        assertEquals(listOf("a.jpg", "b.jpg", "c.jpg"), names(abc), "UT-SCAN-005")
        val same =
            FolderScanner.select(
                listOf(doc("d1", "x.jpg"), doc("d2", "x.jpg"), doc("a", "a.jpg"), doc("d3", "x.jpg")),
                35,
            )
        assertEquals(listOf("a", "d1", "d2", "d3"), same.map { it.documentId }, "UT-SCAN-005 stable")
    }

    @Test
    fun `UT-SCAN-006 文字列の順序は辞書順（大文字が先 数字は文字として比較）`() {
        fun sorted(vararg n: String) = names(FolderScanner.select(n.mapIndexed { i, s -> doc("d$i", s) }, 35))
        assertEquals(listOf("IMG_1.jpg", "IMG_10.jpg", "IMG_2.jpg"), sorted("IMG_2.jpg", "IMG_10.jpg", "IMG_1.jpg"), "UT-SCAN-006 a")
        assertEquals(listOf("A.jpg", "B.jpg", "a.jpg", "b.jpg"), sorted("b.jpg", "B.jpg", "a.jpg", "A.jpg"), "UT-SCAN-006 b")
        assertEquals(listOf("a.jpg", "あ.jpg", "写真2.jpg"), sorted("写真2.jpg", "あ.jpg", "a.jpg"), "UT-SCAN-006 c")
    }

    private fun mixed() =
        listOf(
            doc("1", "b.png", "image/png"),
            doc("2", "notes.txt", "text/plain"),
            doc("3", "a.heic", "image/heic"),
            doc("4", "c.jpg", "image/jpeg"),
            doc("5", "d.gif", "image/gif"),
        )

    @Test
    fun `UT-SCAN-007 絞り込みと並べ替えを同時に行う`() {
        assertEquals(listOf("b.png", "c.jpg"), names(FolderScanner.select(mixed(), 27)), "UT-SCAN-007")
    }

    @Test
    fun `UT-SCAN-008 空の一覧 対象なしの一覧`() {
        assertTrue(FolderScanner.select(emptyList(), 35).isEmpty(), "UT-SCAN-008 empty")
        val videos = (1..3).map { doc("v$it", "v$it.mp4", "video/mp4") }
        assertTrue(FolderScanner.select(videos, 35).isEmpty(), "UT-SCAN-008 none supported")
    }

    @Test
    fun `UT-SCAN-009 入力の一覧を変更しない`() {
        val list = listOf(doc("1", "c.jpg"), doc("2", "a.jpg", "video/mp4"), doc("3", "b.jpg"))
        val copy = list.toList()
        val first = FolderScanner.select(list, 35)
        val second = FolderScanner.select(list, 35)
        assertEquals(copy, list, "UT-SCAN-009")
        assertEquals(first, second, "UT-SCAN-009")
    }

    @Test
    fun `UT-SCAN-010 scan は listChildren の結果に select を適用する`() {
        val saf = mockk<SafFolderAccess>()
        val tree = mockk<Uri>()
        every { saf.listChildren(tree) } returns mixed()
        val out = FolderScanner(saf, sdkInt = 27).scan(tree)
        assertEquals(listOf("b.png", "c.jpg"), names(out), "UT-SCAN-010")
        verify(exactly = 1) { saf.listChildren(tree) }
    }

    @Test
    fun `UT-SCAN-011 フォルダの権限エラーはそのまま伝える`() {
        val saf = mockk<SafFolderAccess>()
        val tree = mockk<Uri>()
        val error = AppException(ErrorCode.FOLDER_PERMISSION_LOST, "folder not found")
        every { saf.listChildren(tree) } throws error
        val thrown = assertThrows<AppException>("UT-SCAN-011") { FolderScanner(saf, sdkInt = 35).scan(tree) }
        assertSame(error, thrown, "UT-SCAN-011")
        assertEquals(ErrorCode.FOLDER_PERMISSION_LOST, thrown.errorCode, "UT-SCAN-011")
    }

    @Test
    fun `UT-SCAN-012 サイズ不明の写真も対象から外さない`() {
        val out = FolderScanner.select(listOf(doc("1", "a.jpg", size = null, modified = 0L)), 35)
        assertEquals(1, out.size, "UT-SCAN-012")
        assertNull(out.single().sizeBytes, "UT-SCAN-012")
    }

    @Test
    fun `UT-SCAN-013 0 バイトのファイルは対象から除く`() {
        val empties =
            listOf(
                doc("1", "empty.jpg", "image/jpeg", size = 0L),
                doc("2", "empty.png", "image/png", size = 0L),
                doc("3", "empty.heic", "image/heic", size = 0L),
            )
        for (file in empties) {
            assertTrue(FolderScanner.select(listOf(file), 35).isEmpty(), "UT-SCAN-013 ${file.displayName}")
        }
        assertTrue(FolderScanner.select(empties, 35).isEmpty(), "UT-SCAN-013 all")
    }

    @Test
    fun `UT-SCAN-014 サイズが 1 バイト以上なら残し、サイズ不明（null）も残す`() {
        val files =
            listOf(
                doc("1", "a.jpg", size = 0L),
                doc("2", "b.jpg", size = 1L),
                doc("3", "c.jpg", size = Long.MAX_VALUE),
                doc("4", "d.jpg", size = null),
                doc("5", "e.jpg", size = 0L),
            )
        val out = FolderScanner.select(files, 35)
        assertEquals(listOf("b.jpg", "c.jpg", "d.jpg"), names(out), "UT-SCAN-014")
        assertNull(out.last().sizeBytes, "UT-SCAN-014 null stays null")
    }

    @Test
    fun `UT-SCAN-015 0 バイトの除外と MIME の絞り込み・並べ替えを同時に行う`() {
        val saf = mockk<SafFolderAccess>()
        val tree = mockk<Uri>()
        every { saf.listChildren(tree) } returns
            listOf(
                doc("d1", "SNAP_20261207_140510.jpg", "image/jpeg", size = 0L),
                doc("d2", "SNAP_20261207_140509.jpg", "image/jpeg", size = 2048L),
                doc("d3", "memo.txt", "text/plain", size = 10L),
                doc("d4", "a.heic", "image/heic", size = 100L),
                doc("d5", "IMG_1.png", "image/png", size = null),
            )
        val out = FolderScanner(saf, sdkInt = 27).scan(tree)
        assertEquals(listOf("IMG_1.png", "SNAP_20261207_140509.jpg"), names(out), "UT-SCAN-015")
        verify(exactly = 1) { saf.listChildren(tree) }
    }
}
