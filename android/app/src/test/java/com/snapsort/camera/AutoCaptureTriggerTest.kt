package com.snapsort.camera

import com.snapsort.camera.AutoCaptureTrigger.State
import com.snapsort.inference.TargetHit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** docs/tests/unit/auto-capture-trigger.md (UT-ACT-001..020). Pure Kotlin; time is passed in. */
class AutoCaptureTriggerTest {
    private val hit = TargetHit("cat", 0.9f)

    /** `H` at [t]. */
    private fun AutoCaptureTrigger.h(
        t: Long,
        busy: Boolean = false,
        h: TargetHit = hit,
    ) = onFrame(h, busy, t)

    /** `-` at [t]. */
    private fun AutoCaptureTrigger.none(
        t: Long,
        busy: Boolean = false,
    ) = onFrame(null, busy, t)

    /** Fired by `H H` at t=0, 200. */
    private fun fired(trigger: AutoCaptureTrigger = AutoCaptureTrigger()) =
        trigger.also {
            it.h(0)
            assertEquals(hit, it.h(200))
        }

    @Test
    fun `UT-ACT-001 既定値は設計書 5-1-1 のとおり、初期状態は WATCHING`() {
        assertEquals(2, AutoCaptureTrigger.FRAMES_TO_FIRE, "UT-ACT-001 fire")
        assertEquals(3, AutoCaptureTrigger.FRAMES_TO_REARM, "UT-ACT-001 rearm")
        assertEquals(2000L, AutoCaptureTrigger.REARM_MILLIS, "UT-ACT-001 millis")
        assertEquals(State.WATCHING, AutoCaptureTrigger().state, "UT-ACT-001 state")
    }

    @Test
    fun `UT-ACT-002 引数が不正なら生成できない`() {
        assertThrows(IllegalArgumentException::class.java) { AutoCaptureTrigger(framesToFire = 0) }
        assertThrows(IllegalArgumentException::class.java) { AutoCaptureTrigger(framesToRearm = 0) }
        assertThrows(IllegalArgumentException::class.java) { AutoCaptureTrigger(rearmMillis = -1) }
        val boundary = AutoCaptureTrigger(framesToFire = 1, framesToRearm = 1, rearmMillis = 0)
        assertEquals(State.WATCHING, boundary.state, "UT-ACT-002 boundary")
    }

    @Test
    fun `UT-ACT-003 対象が 2 フレーム続けて写ったら 2 フレーム目で発火する`() {
        val t = AutoCaptureTrigger()
        val h1 = TargetHit("cat", 0.8f)
        val h2 = TargetHit("cat", 0.9f)

        assertNull(t.onFrame(h1, false, 0), "UT-ACT-003 first")
        assertEquals(State.WATCHING, t.state, "UT-ACT-003 state 1")
        assertEquals(h2, t.onFrame(h2, false, 200), "UT-ACT-003 second")
        assertEquals(State.WAITING_FOR_ABSENCE, t.state, "UT-ACT-003 state 2")
    }

    @Test
    fun `UT-ACT-004 1 フレームだけの検出（単発の誤検出）では発火しない`() {
        val t = AutoCaptureTrigger()
        var time = 0L
        repeat(3) {
            assertNull(t.h(time), "UT-ACT-004 H $time")
            time += 200
            assertNull(t.none(time), "UT-ACT-004 - $time")
            time += 200
        }
        assertEquals(State.WATCHING, t.state, "UT-ACT-004")
    }

    @Test
    fun `UT-ACT-005 途切れたら連続数を数え直す`() {
        val t = AutoCaptureTrigger()
        assertNull(t.h(0), "UT-ACT-005 1")
        assertNull(t.none(200), "UT-ACT-005 2")
        assertNull(t.h(400), "UT-ACT-005 3")
        assertEquals(hit, t.h(600), "UT-ACT-005 4")
    }

    @Test
    fun `UT-ACT-006 busy のフレームは数えず、連続数も 0 に戻す`() {
        val a = AutoCaptureTrigger()
        assertNull(a.h(0), "UT-ACT-006 A1")
        assertNull(a.h(200, busy = true), "UT-ACT-006 A2")
        assertNull(a.h(400), "UT-ACT-006 A3")
        assertEquals(State.WATCHING, a.state, "UT-ACT-006 A state")
        assertEquals(hit, a.h(600), "UT-ACT-006 A fires on next H")

        val b = AutoCaptureTrigger()
        assertNull(b.h(0, busy = true), "UT-ACT-006 B1")
        assertNull(b.h(200, busy = true), "UT-ACT-006 B2")
        assertNull(b.h(400), "UT-ACT-006 B3")
        assertEquals(State.WATCHING, b.state, "UT-ACT-006 B state")
        assertEquals(hit, b.h(600), "UT-ACT-006 B4")
    }

    @Test
    fun `UT-ACT-007 発火後、対象が写り続けている間は発火しない`() {
        val t = fired()
        var time = 400L
        repeat(100) {
            assertNull(t.h(time), "UT-ACT-007 t=$time")
            time += 200
        }
        assertEquals(20200L, time - 200, "UT-ACT-007 last frame")
        assertEquals(State.WAITING_FOR_ABSENCE, t.state, "UT-ACT-007")
    }

    @Test
    fun `UT-ACT-008 対象が 3 フレーム以上かつ 2 秒以上写らなければ WATCHING に戻る`() {
        val t = fired()
        var time = 400L
        while (time <= 2200L) {
            assertNull(t.none(time), "UT-ACT-008 return value t=$time")
            val expected = if (time < 2200L) State.WAITING_FOR_ABSENCE else State.WATCHING
            assertEquals(expected, t.state, "UT-ACT-008 state t=$time")
            time += 200
        }
    }

    private fun boundaryTrigger(base: Long): AutoCaptureTrigger {
        val t = AutoCaptureTrigger()
        t.h(base - 1000)
        assertEquals(hit, t.h(base), "fired")
        assertNull(t.none(base + 100))
        assertNull(t.none(base + 200))
        return t
    }

    @Test
    fun `UT-ACT-009 再監視の時間条件の境界（ちょうど 2000 ms と 1999 ms）`() {
        val a = boundaryTrigger(1000)
        a.none(2999)
        assertEquals(State.WAITING_FOR_ABSENCE, a.state, "UT-ACT-009 A")

        val b = boundaryTrigger(1000)
        b.none(3000)
        assertEquals(State.WATCHING, b.state, "UT-ACT-009 B")
    }

    @Test
    fun `UT-ACT-010 再監視のフレーム数の境界（2 フレームと 3 フレーム）`() {
        val t = fired()
        t.none(5000)
        t.none(6000)
        assertEquals(State.WAITING_FOR_ABSENCE, t.state, "UT-ACT-010 A")
        t.none(7000)
        assertEquals(State.WATCHING, t.state, "UT-ACT-010 B")
    }

    @Test
    fun `UT-ACT-011 不在の途中で対象が写ったら、不在の数えと時間を最初からやり直す（ちらつきで再発火しない）`() {
        val t = fired()
        for (time in listOf(400L, 600L, 800L, 1000L)) assertNull(t.none(time), "UT-ACT-011 - $time")
        assertNull(t.h(1200), "UT-ACT-011 H")
        assertEquals(State.WAITING_FOR_ABSENCE, t.state, "UT-ACT-011 after H")

        var time = 1400L
        while (time <= 3000L) {
            assertNull(t.none(time), "UT-ACT-011 - $time")
            assertEquals(State.WAITING_FOR_ABSENCE, t.state, "UT-ACT-011 state t=$time")
            time += 200
        }
        assertNull(t.none(3200), "UT-ACT-011 t=3200")
        assertEquals(State.WATCHING, t.state, "UT-ACT-011 t=3200")
    }

    @Test
    fun `UT-ACT-012 再監視の時間は、最後に対象を見た時刻から数える`() {
        val t = fired()
        assertNull(t.h(5000), "UT-ACT-012 H")
        assertEquals(State.WAITING_FOR_ABSENCE, t.state, "UT-ACT-012 H state")
        for (time in listOf(5200L, 5400L, 5600L, 6800L, 6999L)) {
            t.none(time)
            assertEquals(State.WAITING_FOR_ABSENCE, t.state, "UT-ACT-012 t=$time")
        }
        t.none(7000)
        assertEquals(State.WATCHING, t.state, "UT-ACT-012 t=7000")
    }

    @Test
    fun `UT-ACT-013 待機中の busy は無関係で、対象なしのフレームは不在として数える`() {
        val a = fired()
        a.none(2200, busy = true)
        a.none(2400, busy = true)
        assertEquals(State.WAITING_FOR_ABSENCE, a.state, "UT-ACT-013 A before")
        a.none(2600, busy = true)
        assertEquals(State.WATCHING, a.state, "UT-ACT-013 A")

        val b = fired()
        assertNull(b.h(400, busy = true), "UT-ACT-013 B")
        assertEquals(State.WAITING_FOR_ABSENCE, b.state, "UT-ACT-013 B state")
        // lastSeenAt is now 400: 3 absent frames at 2200..2600 would be >= 2000 ms only from t=2400
        b.none(2200)
        b.none(2300)
        b.none(2399)
        assertEquals(State.WAITING_FOR_ABSENCE, b.state, "UT-ACT-013 B 1999 ms")
        b.none(2400)
        assertEquals(State.WATCHING, b.state, "UT-ACT-013 B 2000 ms")
    }

    @Test
    fun `UT-ACT-014 再監視した後は、再び 2 フレーム連続で発火する（1 回の登場につき 1 枚）`() {
        val t = fired()
        var time = 400L
        while (time <= 2400L) {
            t.none(time)
            time += 200
        }
        assertEquals(State.WATCHING, t.state, "UT-ACT-014 precondition")

        assertNull(t.h(2600), "UT-ACT-014 2600")
        assertEquals(hit, t.h(2800), "UT-ACT-014 2800")
        assertEquals(State.WAITING_FOR_ABSENCE, t.state, "UT-ACT-014 2800 state")
        assertNull(t.h(3000), "UT-ACT-014 3000")
        t.none(3200)
        t.none(3400)
        assertEquals(State.WAITING_FOR_ABSENCE, t.state, "UT-ACT-014 two absent frames")
    }

    @Test
    fun `UT-ACT-015 発火後は、時間が経っても対象が写っている限り待機を続ける`() {
        val t = fired()
        assertNull(t.h(100000), "UT-ACT-015")
        assertEquals(State.WAITING_FOR_ABSENCE, t.state, "UT-ACT-015")
    }

    @Test
    fun `UT-ACT-016 reset は待機中でも WATCHING に戻し、連続数を消す`() {
        val a = fired()
        a.reset()
        assertEquals(State.WATCHING, a.state, "UT-ACT-016 A state")
        assertNull(a.h(400), "UT-ACT-016 A1")
        assertEquals(hit, a.h(600), "UT-ACT-016 A2")

        val b = AutoCaptureTrigger()
        assertNull(b.h(0), "UT-ACT-016 B setup")
        b.reset()
        assertNull(b.h(200), "UT-ACT-016 B")
        assertEquals(State.WATCHING, b.state, "UT-ACT-016 B state")
    }

    @Test
    fun `UT-ACT-017 reset を挟んでも、次のサイクルの不在の数えは持ち越されない`() {
        val t = fired()
        t.none(3000)
        t.none(3200)
        t.reset()
        assertNull(t.h(4000), "UT-ACT-017 H1")
        assertEquals(hit, t.h(4200), "UT-ACT-017 H2")
        t.none(7000)
        t.none(7200)
        assertEquals(State.WAITING_FOR_ABSENCE, t.state, "UT-ACT-017")
    }

    @Test
    fun `UT-ACT-018 引数を変えたトリガー 1 フレームで発火し、時間 0・1 フレームで戻る`() {
        val t = AutoCaptureTrigger(framesToFire = 1, framesToRearm = 1, rearmMillis = 0)
        assertEquals(hit, t.h(0), "UT-ACT-018 t=0")
        assertEquals(State.WAITING_FOR_ABSENCE, t.state, "UT-ACT-018 t=0 state")
        assertNull(t.h(1), "UT-ACT-018 t=1")
        t.none(2)
        assertEquals(State.WATCHING, t.state, "UT-ACT-018 t=2")
    }

    @Test
    fun `UT-ACT-019 発火したフレームの対象（ラベル・スコア）をそのまま返す`() {
        val t = AutoCaptureTrigger()
        assertNull(t.onFrame(TargetHit("cat", 0.6f), false, 0), "UT-ACT-019 first")
        assertEquals(TargetHit("dog", 0.95f), t.onFrame(TargetHit("dog", 0.95f), false, 200), "UT-ACT-019 second")
    }

    @Test
    fun `UT-ACT-020 大きな時刻でも判定が崩れない`() {
        val base = 2_592_000_000L
        val a = AutoCaptureTrigger()
        a.h(base)
        assertEquals(hit, a.h(base + 1000), "UT-ACT-020 fire")
        val fireTime = base + 1000
        a.none(fireTime + 100)
        a.none(fireTime + 200)
        a.none(fireTime + 1999)
        assertEquals(State.WAITING_FOR_ABSENCE, a.state, "UT-ACT-020 1999 ms")

        val b = AutoCaptureTrigger()
        b.h(base)
        assertEquals(hit, b.h(fireTime), "UT-ACT-020 fire b")
        b.none(fireTime + 100)
        b.none(fireTime + 200)
        b.none(fireTime + 2000)
        assertEquals(State.WATCHING, b.state, "UT-ACT-020 2000 ms")
    }
}
