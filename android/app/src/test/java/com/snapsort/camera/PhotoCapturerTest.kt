package com.snapsort.camera

import android.net.Uri
import com.snapsort.common.AppException
import com.snapsort.common.AppLogger
import com.snapsort.common.ErrorCode
import com.snapsort.data.Settings
import com.snapsort.data.SettingsRepository
import com.snapsort.pipeline.SafFolderAccess
import com.snapsort.testutil.LogBox
import com.snapsort.testutil.TestClock
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * docs/tests/unit/photo-capturer.md (UT-CAP-001..015).
 * SettingsRepository, SafFolderAccess, CaptureFileNamer and the OutputStream are MockK mocks; AppLogger
 * is the real one writing to a LogBox. Dispatchers.IO is the real one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PhotoCapturerTest {
    private companion object {
        const val TREE = "content://example/tree/primary%3APictures"
        const val BASE = "SNAP_20261207_140509"
        const val NAME = "$BASE.jpg"
        const val TIMEOUT_MS = 10_000L
    }

    private class Rig(
        targetFolder: String? = TREE,
    ) {
        val events = CopyOnWriteArrayList<String>()
        val logs = LogBox()
        val settings = mockk<SettingsRepository>()
        val saf = mockk<SafFolderAccess>()
        val namer = mockk<CaptureFileNamer>()
        val out = mockk<OutputStream>()
        val created = SafFolderAccess.CreatedFile(Uri.parse("content://example/doc/1"), NAME)
        val writeCalls = AtomicInteger()
        val capturer: PhotoCapturer

        init {
            coEvery { settings.current() } returns Settings(targetFolderUri = targetFolder)
            every { namer.baseName() } returns BASE
            every { saf.hasPersistedWritePermission(any()) } answers {
                events.add("perm")
                true
            }
            every { saf.createUniqueFile(any(), any(), any(), any()) } answers {
                events.add("create")
                created
            }
            every { saf.openOutputStream(any()) } answers {
                events.add("open")
                out
            }
            every { saf.delete(any()) } answers {
                events.add("delete")
                true
            }
            every { out.close() } answers {
                events.add("close")
                Unit
            }
            capturer = PhotoCapturer(settings, saf, namer, logs.logger(TestClock()))
        }

        /** The `writeJpeg` of a capture: records the call, then runs [block]. */
        fun writer(block: suspend (OutputStream) -> Unit = {}): suspend (OutputStream) -> Unit =
            { o ->
                events.add("write")
                writeCalls.incrementAndGet()
                block(o)
            }

        fun capture(write: suspend (OutputStream) -> Unit = writer()): CaptureOutcome = runBlocking { capturer.capture(write) }

        fun failingWriter(error: Throwable) = writer { throw error }

        fun deleteCalls() = events.count { it == "delete" }

        fun noSafWriteCalls() {
            verify(exactly = 0) { saf.createUniqueFile(any(), any(), any(), any()) }
            verify(exactly = 0) { saf.openOutputStream(any()) }
            verify(exactly = 0) { saf.delete(any()) }
        }
    }

    private class CancelResult(
        val outcome: CaptureOutcome?,
        val cancelled: Boolean,
    )

    /** Starts a capture whose writeJpeg never finishes by itself, cancels the job and waits for it. */
    private fun cancelWhileWriting(rig: Rig): CancelResult {
        var outcome: CaptureOutcome? = null
        var cancelled = false
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val job =
                launch(Dispatchers.Default) {
                    outcome =
                        rig.capturer.capture(
                            rig.writer {
                                started.complete(Unit)
                                gate.await()
                            },
                        )
                }
            withTimeout(TIMEOUT_MS) { started.await() }
            job.cancel()
            job.join()
            cancelled = job.isCancelled
        }
        return CancelResult(outcome, cancelled)
    }

    private fun warns(rig: Rig) = rig.logs.at(AppLogger.Level.WARN)

    private fun errors(rig: Rig) = rig.logs.at(AppLogger.Level.ERROR)

    // ------------------------------------------------------------------------------------------

    @Test
    fun `UT-CAP-001 撮影に成功すると Saved にファイル名を入れて返す`() {
        val rig = Rig()
        var received: OutputStream? = null

        val outcome = rig.capture(rig.writer { received = it })

        assertEquals("UT-CAP-001 outcome", CaptureOutcome.Saved(NAME), outcome)
        verify(exactly = 1) { rig.saf.createUniqueFile(Uri.parse(TREE), BASE, "jpg", "image/jpeg") }
        assertSame("UT-CAP-001 stream passed as is", rig.out, received)
        verify(exactly = 1) { rig.saf.openOutputStream(rig.created.uri) }
        assertEquals("UT-CAP-001 order", listOf("perm", "create", "open", "write", "close"), rig.events.toList())
        verify(exactly = 0) { rig.saf.delete(any()) }
    }

    @Test
    fun `UT-CAP-002 対象フォルダが未設定なら E_FOLDER_NOT_SET`() {
        val rig = Rig(targetFolder = null)

        val outcome = rig.capture()

        assertEquals("UT-CAP-002 outcome", CaptureOutcome.Failed(ErrorCode.E_FOLDER_NOT_SET), outcome)
        verify(exactly = 0) { rig.saf.hasPersistedWritePermission(any()) }
        rig.noSafWriteCalls()
        assertEquals("UT-CAP-002 writeJpeg not called", 0, rig.writeCalls.get())
        val w = warns(rig)
        assertEquals("UT-CAP-002 one WARN", 1, w.size)
        assertTrue("UT-CAP-002 message", w[0].message.contains("no target folder"))
        assertTrue("UT-CAP-002 code", w[0].message.contains("code=E_FOLDER_NOT_SET"))
    }

    @Test
    fun `UT-CAP-003 書き込み権限がなければ FOLDER_PERMISSION_LOST`() {
        val rig = Rig()
        every { rig.saf.hasPersistedWritePermission(any()) } returns false

        val outcome = rig.capture()

        assertEquals("UT-CAP-003 outcome", CaptureOutcome.Failed(ErrorCode.FOLDER_PERMISSION_LOST), outcome)
        rig.noSafWriteCalls()
        assertEquals("UT-CAP-003 writeJpeg not called", 0, rig.writeCalls.get())
        assertTrue("UT-CAP-003 WARN code", warns(rig).any { it.message.contains("code=FOLDER_PERMISSION_LOST") })
    }

    @Test
    fun `UT-CAP-004 createUniqueFile が AppException を投げたらそのコードで失敗にする`() {
        val errors =
            listOf(
                AppException(ErrorCode.E_CAPTURE_FAILED, "no free file name"),
                AppException(ErrorCode.FOLDER_PERMISSION_LOST, "folder not writable"),
            )
        for (error in errors) {
            val rig = Rig()
            every { rig.saf.createUniqueFile(any(), any(), any(), any()) } throws error

            val outcome = rig.capture()

            val tag = "UT-CAP-004 ${error.errorCode}"
            assertEquals("$tag outcome", CaptureOutcome.Failed(error.errorCode), outcome)
            verify(exactly = 0) { rig.saf.openOutputStream(any()) }
            verify(exactly = 0) { rig.saf.delete(any()) }
            assertEquals("$tag writeJpeg not called", 0, rig.writeCalls.get())
            assertTrue("$tag WARN code", warns(rig).any { it.message.contains("code=${error.errorCode.code}") })
        }
    }

    @Test
    fun `UT-CAP-005 openOutputStream が失敗したら作ったファイルを消して E_CAPTURE_FAILED`() {
        val rig = Rig()
        every { rig.saf.openOutputStream(any()) } throws FileNotFoundException("cannot open")

        val outcome = rig.capture()

        assertEquals("UT-CAP-005 outcome", CaptureOutcome.Failed(ErrorCode.E_CAPTURE_FAILED), outcome)
        verify(exactly = 1) { rig.saf.delete(rig.created.uri) }
        assertEquals("UT-CAP-005 writeJpeg not called", 0, rig.writeCalls.get())
        val e = errors(rig)
        assertTrue("UT-CAP-005 ERROR code", e.any { it.message.contains("code=E_CAPTURE_FAILED") })
        assertTrue("UT-CAP-005 ERROR carries the exception", e.any { it.error is FileNotFoundException })
    }

    @Test
    fun `UT-CAP-006 writeJpeg が失敗したらストリームを閉じ、作ったファイルを消す`() {
        val failures = listOf(IOException("disk full"), IllegalStateException("camera closed"))
        for (failure in failures) {
            val rig = Rig()

            val outcome = rig.capture(rig.failingWriter(failure))

            val tag = "UT-CAP-006 ${failure.message}"
            assertEquals("$tag outcome", CaptureOutcome.Failed(ErrorCode.E_CAPTURE_FAILED), outcome)
            verify(exactly = 1) { rig.out.close() }
            verify(exactly = 1) { rig.saf.delete(rig.created.uri) }
            assertTrue("$tag close before delete", rig.events.indexOf("close") < rig.events.indexOf("delete"))
            assertTrue("$tag ERROR code", errors(rig).any { it.message.contains("code=E_CAPTURE_FAILED") })
        }
    }

    @Test
    fun `UT-CAP-007 writeJpeg が AppException を投げたらそのコードを返し、ファイルを消す`() {
        val rig = Rig()

        val outcome = rig.capture(rig.failingWriter(AppException(ErrorCode.FOLDER_PERMISSION_LOST, "revoked")))

        assertEquals("UT-CAP-007 outcome", CaptureOutcome.Failed(ErrorCode.FOLDER_PERMISSION_LOST), outcome)
        verify(exactly = 1) { rig.saf.delete(rig.created.uri) }
        assertTrue("UT-CAP-007 WARN code", warns(rig).any { it.message.contains("code=FOLDER_PERMISSION_LOST") })
        assertTrue("UT-CAP-007 no ERROR", errors(rig).isEmpty())
    }

    @Test
    fun `UT-CAP-008 想定外の例外は E_CAPTURE_FAILED にして投げ直さない`() {
        // (label, set up the failure, a file was created before the failure)
        val cases: List<Triple<String, (Rig) -> Unit, Boolean>> =
            listOf(
                Triple("settings.current", { r -> coEvery { r.settings.current() } throws IllegalStateException("boom") }, false),
                Triple(
                    "hasPersistedWritePermission",
                    { r -> every { r.saf.hasPersistedWritePermission(any()) } throws RuntimeException("boom") },
                    false,
                ),
                Triple(
                    "createUniqueFile",
                    { r -> every { r.saf.createUniqueFile(any(), any(), any(), any()) } throws IllegalArgumentException("boom") },
                    false,
                ),
                Triple("close", { r -> every { r.out.close() } throws IOException("close failed") }, true),
            )
        for ((label, setUp, createdBefore) in cases) {
            val rig = Rig()
            setUp(rig)

            val outcome = rig.capture()

            val tag = "UT-CAP-008 $label"
            assertEquals("$tag outcome", CaptureOutcome.Failed(ErrorCode.E_CAPTURE_FAILED), outcome)
            if (createdBefore) {
                verify(exactly = 1) { rig.saf.delete(rig.created.uri) }
            } else {
                verify(exactly = 0) { rig.saf.delete(any()) }
            }
            assertTrue("$tag ERROR logged", errors(rig).isNotEmpty())
        }
    }

    @Test
    fun `UT-CAP-009 取り消されたら作ったファイルを消して CancellationException を再送出する`() {
        val rig = Rig()

        val result = cancelWhileWriting(rig)

        assertTrue("UT-CAP-009 job cancelled", result.cancelled)
        assertNull("UT-CAP-009 no Saved / Failed is returned", result.outcome)
        verify(exactly = 1) { rig.out.close() }
        verify(exactly = 1) { rig.saf.delete(rig.created.uri) }
    }

    @Test
    fun `UT-CAP-010 ファイル作成の最中に取り消されても、作成は取り消されず、作られたファイルが消える`() {
        val rig = Rig()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val createFinished = AtomicInteger()
        every { rig.saf.createUniqueFile(any(), any(), any(), any()) } answers {
            started.countDown()
            check(release.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) { "the test did not release createUniqueFile" }
            createFinished.incrementAndGet()
            rig.created
        }
        var outcome: CaptureOutcome? = null
        var cancelled = false

        runBlocking {
            val job = launch(Dispatchers.Default) { outcome = rig.capturer.capture(rig.writer()) }
            assertTrue("UT-CAP-010 createUniqueFile started", started.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
            job.cancel()
            release.countDown()
            job.join()
            cancelled = job.isCancelled
        }

        assertEquals("UT-CAP-010 createUniqueFile ran to the end", 1, createFinished.get())
        assertTrue("UT-CAP-010 job cancelled", cancelled)
        assertNull("UT-CAP-010 no outcome", outcome)
        verify(exactly = 0) { rig.saf.openOutputStream(any()) }
        assertEquals("UT-CAP-010 writeJpeg not called", 0, rig.writeCalls.get())
        verify(exactly = 1) { rig.saf.delete(rig.created.uri) }
    }

    @Test
    fun `UT-CAP-011 削除に失敗したらログを残し、元の失敗を返す`() {
        val removeWarning = "could not remove $NAME of a failed capture"

        val failing = Rig()
        every { failing.saf.delete(any()) } returns false
        val failedOutcome = failing.capture(failing.failingWriter(IOException("disk full")))
        assertEquals("UT-CAP-011 false: outcome", CaptureOutcome.Failed(ErrorCode.E_CAPTURE_FAILED), failedOutcome)
        val w = warns(failing).filter { it.message.contains(removeWarning) }
        assertEquals("UT-CAP-011 false: one WARN", 1, w.size)
        assertTrue("UT-CAP-011 false: code", w[0].message.contains("code=E_CAPTURE_FAILED"))

        val removing = Rig()
        val removedOutcome = removing.capture(removing.failingWriter(IOException("disk full")))
        assertEquals("UT-CAP-011 true: outcome", CaptureOutcome.Failed(ErrorCode.E_CAPTURE_FAILED), removedOutcome)
        assertTrue("UT-CAP-011 true: no WARN", warns(removing).none { it.message.contains(removeWarning) })
    }

    @Test
    fun `UT-CAP-012 取り消し時の削除失敗でも CancellationException が優先して伝わる`() {
        val rig = Rig()
        every { rig.saf.delete(any()) } returns false

        val result = cancelWhileWriting(rig)

        assertTrue("UT-CAP-012 job cancelled", result.cancelled)
        val w = warns(rig).filter { it.message.contains("could not remove") }
        assertEquals("UT-CAP-012 one WARN", 1, w.size)
    }

    @Test
    fun `UT-CAP-013 ログの各行に同じ captureId が付き、撮影ごとに変わる`() {
        val rig = Rig()
        val capRegex = Regex("""\[cap=([0-9a-f]{8})]""")

        fun capsOf(lines: List<LogBox.Line>) = lines.map { capRegex.find(it.message)?.groupValues?.get(1) }

        rig.capture()
        val firstLines = rig.logs.lines.toList()
        rig.capture()
        val secondLines = rig.logs.lines.drop(firstLines.size)
        every { rig.saf.delete(any()) } returns false
        rig.capture(rig.failingWriter(AppException(ErrorCode.FOLDER_PERMISSION_LOST, "revoked")))
        val thirdLines = rig.logs.lines.drop(firstLines.size + secondLines.size)

        for ((i, lines) in listOf(firstLines, secondLines, thirdLines).withIndex()) {
            assertTrue("UT-CAP-013 capture ${i + 1} has log lines", lines.isNotEmpty())
            assertTrue("UT-CAP-013 capture ${i + 1} every line has cap=<8>", capsOf(lines).all { it != null })
            assertEquals("UT-CAP-013 capture ${i + 1} same cap", 1, capsOf(lines).toSet().size)
        }
        val thirdWarns = thirdLines.count { it.level == AppLogger.Level.WARN }
        assertEquals("UT-CAP-013 third: failure WARN and removal WARN", 2, thirdWarns)
        val ids = listOf(firstLines, secondLines, thirdLines).map { capsOf(it).first() }
        assertEquals("UT-CAP-013 all captures differ", 3, ids.toSet().size)
        assertTrue(
            "UT-CAP-013 INFO saved",
            firstLines.any { it.level == AppLogger.Level.INFO && it.message.contains("saved $NAME") },
        )
        assertTrue("UT-CAP-013 no URI in the log", rig.logs.lines.none { it.message.contains("content://") })
    }

    @Test
    fun `UT-CAP-014 失敗の後でも次の撮影が成功する`() {
        val rig = Rig()
        val second = SafFolderAccess.CreatedFile(Uri.parse("content://example/doc/2"), "${BASE}_1.jpg")
        var calls = 0
        every { rig.saf.createUniqueFile(any(), any(), any(), any()) } answers {
            if (calls++ == 0) rig.created else second
        }

        val first = rig.capture(rig.failingWriter(IOException("disk full")))
        val next = rig.capture()

        assertEquals("UT-CAP-014 first", CaptureOutcome.Failed(ErrorCode.E_CAPTURE_FAILED), first)
        verify(exactly = 1) { rig.saf.delete(rig.created.uri) }
        assertEquals("UT-CAP-014 second", CaptureOutcome.Saved(second.displayName), next)
        verify(exactly = 0) { rig.saf.delete(second.uri) }
        assertNotEquals("UT-CAP-014 names differ", rig.created.displayName, second.displayName)
    }

    @Test
    fun `UT-CAP-015 openOutputStream の最中に取り消されても、開いたストリームを閉じ、作ったファイルを消す`() {
        val rig = Rig()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val openFinished = AtomicInteger()
        every { rig.saf.openOutputStream(any()) } answers {
            rig.events.add("open")
            started.countDown()
            check(release.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)) { "the test did not release openOutputStream" }
            openFinished.incrementAndGet()
            rig.out
        }
        var outcome: CaptureOutcome? = null
        var cancelled = false

        runBlocking {
            val job = launch(Dispatchers.Default) { outcome = rig.capturer.capture(rig.writer()) }
            assertTrue("UT-CAP-015 openOutputStream started", started.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
            job.cancel()
            release.countDown()
            job.join()
            cancelled = job.isCancelled
        }

        assertEquals("UT-CAP-015 openOutputStream ran to the end", 1, openFinished.get())
        assertTrue("UT-CAP-015 job cancelled", cancelled)
        assertNull("UT-CAP-015 no Saved / Failed is returned", outcome)
        assertEquals("UT-CAP-015 writeJpeg not called", 0, rig.writeCalls.get())
        verify(exactly = 1) { rig.out.close() }
        verify(exactly = 1) { rig.saf.delete(rig.created.uri) }
        assertTrue("UT-CAP-015 close before delete", rig.events.indexOf("close") < rig.events.indexOf("delete"))
    }
}
