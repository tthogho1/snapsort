package com.snapsort.settings

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.snapsort.pipeline.SafFolderAccess
import com.snapsort.testutil.SafGrants
import com.snapsort.testutil.TestDocs
import com.snapsort.testutil.TestSupport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 結合テスト: 設定フロー（docs/tests/integration/settings-flow.md, android-instrumented の IT-SET-042）。
 * 実物の ContentResolver と、androidTest に登録したテスト用 DocumentsProvider（フォルダ A・B）を使う。
 * 関数名は API 29 以下の DEX 制約を避けるため snake_case（先頭がケース ID）。
 */
@RunWith(AndroidJUnit4::class)
class SettingsFlowInstrumentedTest {
    private val resolver get() = TestSupport.target.contentResolver
    private val saf get() = SafFolderAccess(resolver)

    @Before
    fun setUp() {
        SafGrants.releaseAll()
    }

    @After
    fun tearDown() {
        SafGrants.releaseAll()
    }

    @Test
    fun it_set_042_persisted_permission_follows_take_and_release_on_the_real_resolver() {
        val a = TestDocs.treeUri("A")
        val b = TestDocs.treeUri("B")

        SafGrants.stage("A")
        SafGrants.stage("B")

        // step 1: no permission yet
        assertFalse("A without a permission", saf.hasPersistedPermission(a))
        assertFalse("B without a permission", saf.hasPersistedPermission(b))

        // step 2: take A (read-write), then B (read only), then release A
        SafGrants.grantAndTake("A", write = true)
        assertTrue("A after take", saf.hasPersistedPermission(a))
        assertFalse("B is still not taken", saf.hasPersistedPermission(b))
        assertEquals("the granted folder can really be listed", 3, saf.listChildren(a).size)

        SafGrants.grantAndTake("B", write = false)
        val readOnly = resolver.persistedUriPermissions.first { it.uri == b }
        assertTrue("B is persisted for reading", readOnly.isReadPermission)
        assertFalse("B is persisted without writing", readOnly.isWritePermission)
        assertTrue("a read-only permission counts as valid", saf.hasPersistedPermission(b))

        SafGrants.release("A")
        assertFalse("A after release", saf.hasPersistedPermission(a))
        assertTrue("B is not affected by releasing A", saf.hasPersistedPermission(b))

        // step 3: release both
        SafGrants.release("B")
        assertFalse("A at the end", saf.hasPersistedPermission(a))
        assertFalse("B at the end", saf.hasPersistedPermission(b))
    }
}
