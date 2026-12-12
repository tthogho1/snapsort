package com.snapsort.testutil

import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.content.UriPermission
import android.content.res.AssetManager
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.facebook.react.bridge.ActivityEventListener
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.JavaOnlyArray
import com.facebook.react.bridge.JavaOnlyMap
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.snapsort.bridge.SnapSortModule
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** Records how a JS Promise was settled, so a test can wait for it with a timeout. */
class PromiseProbe {
    data class Rejection(
        val code: String,
        val message: String?,
        val error: Throwable?,
    )

    private val resolved = CompletableFuture<Any?>()
    private val rejected = CompletableFuture<Rejection>()
    val resolveCalls = AtomicInteger()
    val rejectCalls = AtomicInteger()
    val promise: Promise = mockk(relaxed = true)

    init {
        every { promise.resolve(any()) } answers {
            resolveCalls.incrementAndGet()
            resolved.complete(firstArg())
            Unit
        }
        every { promise.reject(any<String>(), any<String>(), any<Throwable>()) } answers {
            rejectCalls.incrementAndGet()
            rejected.complete(Rejection(firstArg(), secondArg(), thirdArg()))
            Unit
        }
        every { promise.reject(any<String>(), any<String>()) } answers {
            rejectCalls.incrementAndGet()
            rejected.complete(Rejection(firstArg(), secondArg(), null))
            Unit
        }
    }

    val isSettled: Boolean get() = resolved.isDone || rejected.isDone

    private fun awaitSettled(timeoutMs: Long) {
        try {
            CompletableFuture.anyOf(resolved, rejected).get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            throw AssertionError("the promise was not settled within $timeoutMs ms")
        }
    }

    /** The resolved value; fails when the promise was rejected or not settled in time. */
    fun awaitResolved(timeoutMs: Long = 10_000): Any? {
        awaitSettled(timeoutMs)
        if (rejected.isDone) throw AssertionError("expected resolve but the promise was rejected: ${rejected.get()}")
        return resolved.get()
    }

    /** The rejection; fails when the promise was resolved or not settled in time. */
    fun awaitRejected(timeoutMs: Long = 10_000): Rejection {
        awaitSettled(timeoutMs)
        if (resolved.isDone) throw AssertionError("expected reject but the promise was resolved with ${resolved.get()}")
        return rejected.get()
    }
}

/** A map handed to JS (the tests replace Arguments.createMap with JavaOnlyMap), as a plain Map. */
fun Any?.asStore(): Map<String, Any?> = (this as JavaOnlyMap).toHashMap()

/** `errors` of a SaveResult as (field, code) pairs. */
fun Map<String, Any?>.errorPairs(): List<Pair<String?, String?>> {
    val a = this["errors"] as JavaOnlyArray
    return (0 until a.size()).map {
        val m = a.getMap(it)!!
        m.getString("field") to m.getString("code")
    }
}

/**
 * The real [SnapSortModule] over an [IntegrationEnv]: [com.snapsort.common.ServiceLocator] points
 * at the env's real components, and the Android/React boundary is faked: a ContentResolver whose
 * persisted permissions the test controls, a DocumentFile name, an Activity, `emitDeviceEvent`.
 */
class ModuleSide(
    private val env: IntegrationEnv,
    assets: AssetManager? = null,
) : AutoCloseable {
    /** Events sent to JS (one map per `emitDeviceEvent` that did not fail). */
    val events = CopyOnWriteArrayList<Map<String, Any?>>()

    /** Number of `emitDeviceEvent` calls, including the ones that failed. */
    val emitAttempts = AtomicInteger()

    /** The first [failEmitsUntil] `emitDeviceEvent` calls throw. */
    @Volatile var failEmitsUntil = 0
    val resolver = mockk<ContentResolver>(relaxed = true)
    val activity = mockk<Activity>(relaxed = true)
    val ctx = mockk<ReactApplicationContext>(relaxed = true)
    private val listenerSlot = slot<ActivityEventListener>()
    val persisted = CopyOnWriteArrayList<UriPermission>()

    /** What `DocumentFile.fromTreeUri(...).name` returns. */
    @Volatile var folderName: String? = "A"

    /** `DocumentFile.fromTreeUri` returns null. */
    @Volatile var noDocument = false
    val module: SnapSortModule

    init {
        // Arguments.createMap() would create a native-backed map; JavaOnlyMap is its JVM stand-in.
        mockkStatic(Arguments::class)
        every { Arguments.createMap() } answers { JavaOnlyMap() }
        every { Arguments.createArray() } answers { JavaOnlyArray() }
        env.stubServiceLocator()
        every { resolver.persistedUriPermissions } answers { persisted.toList() }
        every { ctx.contentResolver } returns resolver
        every { ctx.currentActivity } returns activity
        every { ctx.assets } returns (assets ?: env.appContext.assets)
        every { ctx.addActivityEventListener(capture(listenerSlot)) } returns Unit
        every { ctx.emitDeviceEvent(any(), any()) } answers {
            val attempt = emitAttempts.incrementAndGet()
            if (attempt <= failEmitsUntil) throw IllegalStateException("the JS bridge is down")
            events += secondArg<Any?>().asStore()
            Unit
        }
        mockkStatic(DocumentFile::class)
        every { DocumentFile.fromTreeUri(any(), any()) } answers {
            if (noDocument) {
                null
            } else {
                mockk<DocumentFile>().also { d -> every { d.name } answers { folderName } }
            }
        }
        module = SnapSortModule(ctx)
    }

    /** The OS grants a persistable permission on [uri]. */
    fun grant(
        uri: Uri,
        read: Boolean = true,
    ) {
        persisted +=
            mockk<UriPermission>().also {
                every { it.uri } returns uri
                every { it.isReadPermission } returns read
            }
    }

    /** The folder picker returns to the app. */
    fun result(
        code: Int = PICK_REQUEST,
        resultCode: Int = Activity.RESULT_OK,
        data: Intent? = Intent().setData(Uri.parse(PICKED)),
    ) = listenerSlot.captured.onActivityResult(activity, code, resultCode, data)

    override fun close() {
        runCatching { module.invalidate() }
    }

    companion object {
        const val PICK_REQUEST = 0x5a5a
        const val PICKED = "content://com.android.externalstorage.documents/tree/primary%3ADCIM%2FNew"
    }
}
