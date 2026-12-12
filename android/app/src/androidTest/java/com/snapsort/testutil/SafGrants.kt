package com.snapsort.testutil

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.snapsort.MainActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Folder access through the real system flow, as a user gets it.
 *
 * - [stage] puts the test photos in real shared storage (Pictures, snapsort-it folders) with shell commands,
 *   and does not return before the folder is listed by the shell and by the external-storage provider.
 * - [grantAndTake] starts the system folder picker (ACTION_OPEN_DOCUMENT_TREE) from an Activity of the app
 *   under test, taps "Use this folder" and "Allow" in the picker through UiAutomation, and persists the
 *   permission with takePersistableUriPermission, which is what SnapSortModule does after a pick.
 * - [release] and [releaseAll] give the permission back and delete the staged folders.
 */
object SafGrants {
    private const val REQUEST_CODE = 4242
    private const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private const val READ_WRITE = READ or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private const val PICKER_FLAGS =
        READ_WRITE or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
    private const val PICK_TIMEOUT_MS = 40_000L
    private const val STAGE_TIMEOUT_MS = 10_000L
    private const val POLL_MS = 200L
    private const val RETRY_CLICK_MS = 1_500L
    private const val NAVIGATE_AFTER_MS = 8_000L
    private const val NANOS_PER_MILLI = 1_000_000L
    private const val MAX_DUMPED_NODES = 80
    private const val PICKER_PACKAGE_PART = "documentsui"

    private val resolver get() = TestSupport.target.contentResolver
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val useFolder = Regex("(?i)use this folder|.*フォルダを使用.*")
    private val storageRoot = Regex(".*(sdk|SDK|Android SDK|Internal storage|内部ストレージ).*")
    private val showRoots = Regex("Show roots|ルートを表示")

    /** Creates the folder [root] in shared storage with its photos (an earlier copy is replaced) and waits until it is visible. */
    fun stage(root: String) {
        val dir = TestDocs.devicePath(root)
        Shell.script("rm -rf $dir\nmkdir -p $dir\n")
        val names = TestDocs.names(root)
        if (names.isEmpty()) {
            // An empty folder (the camera tests save into it): nothing to copy.
            verifyStaged(root, names)
            return
        }
        val first = names.first()
        Shell.write("$dir/$first", TestSupport.readTestAsset(TestDocs.assetOf(root, first)))
        if (root == "p300") {
            // 300 copies of one photo: copied on the device in one script instead of 299 writes.
            Shell.script("cd $dir\nfor n in ${names.drop(1).joinToString(" ")}; do cp $first \$n; done\n")
        } else {
            names.drop(1).forEach { Shell.write("$dir/$it", TestSupport.readTestAsset(TestDocs.assetOf(root, it))) }
        }
        verifyStaged(root, names)
    }

    /** Picks the staged folder [root] in the system picker and persists the permission (read-only when [write] is false). */
    fun grantAndTake(
        root: String,
        write: Boolean = true,
    ): Uri {
        val tree = TestDocs.treeUri(root)
        val intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .putExtra(DocumentsContract.EXTRA_INITIAL_URI, TestDocs.documentUri(root))
                .addFlags(PICKER_FLAGS)
        dismissStalePicker()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { it.startActivityForResult(intent, REQUEST_CODE) }
            runBlocking { completePick(tree, TestDocs.dirName(root), write) }
        } finally {
            scenario.close()
        }
        return tree
    }

    fun release(root: String) {
        runCatching { resolver.releasePersistableUriPermission(TestDocs.treeUri(root), READ_WRITE) }
    }

    /** Gives back every test folder (persisted permission) and deletes the staged folders from shared storage. */
    fun releaseAll() {
        TestDocs.rootIds.forEach {
            release(it)
            Shell.run("rm -rf ${TestDocs.devicePath(it)}")
        }
    }

    /** The shell lists the folder, and so does the external-storage provider (when it may be asked). */
    private fun verifyStaged(
        root: String,
        names: List<String>,
    ) {
        val expected = names.toSet()
        var shellSeen = emptySet<String>()
        var providerSeen: Set<String>? = emptySet()
        runBlocking {
            awaitUntil("the staged folder ${TestDocs.devicePath(root)} to be listed", STAGE_TIMEOUT_MS, POLL_MS) {
                shellSeen =
                    Shell
                        .run("ls ${TestDocs.devicePath(root)}")
                        .lines()
                        .filter { it.isNotBlank() }
                        .toSet()
                providerSeen = if (shellSeen == expected) listedByProvider(root) else emptySet()
                shellSeen == expected && (providerSeen == null || providerSeen == expected)
            }
        }
    }

    /** The photo names the external-storage provider reports, or null when the test may not query it. */
    private fun listedByProvider(root: String): Set<String>? {
        val children = DocumentsContract.buildChildDocumentsUri(TestDocs.STORAGE_AUTHORITY, TestDocs.folderDocumentId(root))
        automation.adoptShellPermissionIdentity()
        try {
            val cursor = resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            return cursor?.use {
                val found = mutableSetOf<String>()
                while (it.moveToNext()) found += it.getString(0)
                found
            } ?: emptySet()
        } catch (e: SecurityException) {
            return null
        } catch (e: IllegalArgumentException) {
            return emptySet()
        } finally {
            automation.dropShellPermissionIdentity()
        }
    }

    /** A picker left on screen by an earlier failure would hide the next one: go back until it is gone. */
    private fun dismissStalePicker() {
        repeat(3) {
            val root = automation.rootInActiveWindow
            if (root?.packageName?.contains(PICKER_PACKAGE_PART) != true) return
            automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            runCatching {
                runBlocking {
                    awaitUntil("the stale picker to close", 3_000, POLL_MS) {
                        automation.rootInActiveWindow?.packageName?.contains(PICKER_PACKAGE_PART) != true
                    }
                }
            }
        }
    }

    /**
     * Drives the picker until the system has granted the tree to the app, which is when persisting it works.
     * A tap that had no effect is simply repeated, so a slow or reloading picker cannot leave the test stuck.
     */
    private suspend fun completePick(
        tree: Uri,
        dirName: String,
        write: Boolean,
    ) {
        val startedNs = System.nanoTime()
        var lastClickNs = 0L
        val granted =
            withTimeoutOrNull(PICK_TIMEOUT_MS) {
                while (!tryTake(tree, write)) {
                    val nowNs = System.nanoTime()
                    val waitedMs = (nowNs - startedNs) / NANOS_PER_MILLI
                    val sinceClickMs = (nowNs - lastClickNs) / NANOS_PER_MILLI
                    if (sinceClickMs >= RETRY_CLICK_MS && clickNextStep(dirName, waitedMs)) lastClickNs = nowNs
                    delay(POLL_MS)
                }
                true
            }
        if (granted != true) {
            throw AssertionError("the picker did not grant $dirName in ${PICK_TIMEOUT_MS}ms. Screen: ${describeWindow()}")
        }
    }

    private fun tryTake(
        tree: Uri,
        write: Boolean,
    ): Boolean =
        try {
            resolver.takePersistableUriPermission(tree, if (write) READ_WRITE else READ)
            true
        } catch (e: SecurityException) {
            false
        }

    /** One tap: "Allow" if the confirmation is shown, else "Use this folder"; after a while, walk to the folder like a user. */
    private fun clickNextStep(
        dirName: String,
        waitedMs: Long,
    ): Boolean {
        if (tryClick { it.viewIdResourceName == "android:id/button1" }) return true
        if (tryClick(textIs(useFolder))) return true
        if (waitedMs < NAVIGATE_AFTER_MS) return false
        return tryClick(textIs(Regex(Regex.escape(dirName)))) ||
            tryClick(textIs(Regex("Pictures"))) ||
            tryClick(textIs(storageRoot)) ||
            tryClick(textIs(showRoots))
    }

    private fun textIs(regex: Regex): (AccessibilityNodeInfo) -> Boolean =
        { node -> regex.matches(node.text?.toString().orEmpty()) || regex.matches(node.contentDescription?.toString().orEmpty()) }

    private fun tryClick(match: (AccessibilityNodeInfo) -> Boolean): Boolean {
        val node = find(match) ?: return false
        val clickable = generateSequence(node) { it.parent }.firstOrNull { it.isClickable } ?: return false
        return clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /** Searches the window in front, unless it is the app's own (its texts must never be mistaken for the picker's). */
    private fun find(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val root = automation.rootInActiveWindow ?: return null
        if (root.packageName == TestSupport.target.packageName) return null
        return search(root, match)
    }

    private fun search(
        node: AccessibilityNodeInfo,
        match: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        if (match(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            search(child, match)?.let { return it }
        }
        return null
    }

    /** The texts, descriptions and IDs of the window in front, for the failure message. */
    private fun describeWindow(): String {
        val root = automation.rootInActiveWindow ?: return "no active window"
        val labels = mutableListOf<String>()
        collectLabels(root, labels)
        return "package=${root.packageName} nodes=${labels.take(MAX_DUMPED_NODES).joinToString(" | ")}"
    }

    private fun collectLabels(
        node: AccessibilityNodeInfo,
        out: MutableList<String>,
    ) {
        val label = listOfNotNull(node.text, node.contentDescription, node.viewIdResourceName).joinToString("/")
        if (label.isNotEmpty()) out += label
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { collectLabels(it, out) }
        }
    }
}
