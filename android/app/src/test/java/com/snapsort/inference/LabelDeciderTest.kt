package com.snapsort.inference

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LabelDeciderTest {
    private val labels = listOf("cat", "dog", "bird")

    private fun d(
        classId: Int,
        score: Float,
    ) = RawDetection(classId, score)

    private fun <T> permutations(items: List<T>): List<List<T>> {
        if (items.size <= 1) return listOf(items)
        return items.indices.flatMap { i ->
            permutations(items.filterIndexed { j, _ -> j != i }).map { listOf(items[i]) + it }
        }
    }

    @Test
    fun `UT-DECIDE-001 しきい値以上の検出が 1 件ならそのラベルを返す`() {
        val r = LabelDecider.decide(listOf(d(1, 0.9f)), labels, 0.5f)
        assertEquals(Classification("dog", 0.9f, 0.9f), r, "UT-DECIDE-001")
    }

    @Test
    fun `UT-DECIDE-002 スコアがしきい値ちょうどの検出は採用する`() {
        val r1 = LabelDecider.decide(listOf(d(2, 0.5f)), labels, 0.5f)
        assertEquals(Classification("bird", 0.5f, 0.5f), r1, "UT-DECIDE-002 0.5")
        val r2 = LabelDecider.decide(listOf(d(0, 0.1f)), labels, 0.1f)
        assertEquals(Classification("cat", 0.1f, 0.1f), r2, "UT-DECIDE-002 0.1")
        val r3 = LabelDecider.decide(listOf(d(0, 0.95f)), labels, 0.95f)
        assertEquals(Classification("cat", 0.95f, 0.95f), r3, "UT-DECIDE-002 0.95")
    }

    @Test
    fun `UT-DECIDE-003 スコアがしきい値の直下の検出は採用せず unknown にする`() {
        val below = Math.nextDown(0.5f)
        val r = LabelDecider.decide(listOf(d(1, below)), labels, 0.5f)
        assertEquals(Classification("unknown", null, below), r, "UT-DECIDE-003")
    }

    @Test
    fun `UT-DECIDE-004 検出が 0 件のとき unknown・confidence=null・topScore=0`() {
        val r = LabelDecider.decide(emptyList(), labels, 0.5f)
        assertEquals(Classification("unknown", null, 0f), r, "UT-DECIDE-004")
    }

    @Test
    fun `UT-DECIDE-005 すべての検出がしきい値未満のとき topScore は全検出の最大スコア`() {
        val dets = listOf(d(0, 0.2f), d(1, 0.45f), d(2, 0.3f))
        val expected = Classification("unknown", null, 0.45f)
        assertEquals(expected, LabelDecider.decide(dets, labels, 0.5f), "UT-DECIDE-005 original")
        assertEquals(expected, LabelDecider.decide(dets.reversed(), labels, 0.5f), "UT-DECIDE-005 reversed")
        assertEquals(expected, LabelDecider.decide(listOf(dets[1], dets[2], dets[0]), labels, 0.5f), "UT-DECIDE-005 shuffled")
    }

    @Test
    fun `UT-DECIDE-006 複数の候補があるとき最大スコアの検出を採用する`() {
        val dets = listOf(d(0, 0.6f), d(2, 0.9f), d(1, 0.7f))
        val expected = Classification("bird", 0.9f, 0.9f)
        assertEquals(expected, LabelDecider.decide(dets, labels, 0.5f), "UT-DECIDE-006 original")
        assertEquals(expected, LabelDecider.decide(dets.reversed(), labels, 0.5f), "UT-DECIDE-006 reversed")
    }

    @Test
    fun `UT-DECIDE-007 スコアが同じ場合は classId の小さい方を採用する`() {
        val dets = listOf(d(2, 0.8f), d(0, 0.8f), d(1, 0.8f))
        val perms = permutations(dets)
        assertEquals(6, perms.size, "UT-DECIDE-007 permutation count")
        for (p in perms) {
            assertEquals(Classification("cat", 0.8f, 0.8f), LabelDecider.decide(p, labels, 0.5f), "UT-DECIDE-007 $p")
        }
    }

    @Test
    fun `UT-DECIDE-008 しきい値ちょうどのスコアが同点のときも classId の小さい方を採用する`() {
        val r = LabelDecider.decide(listOf(d(2, 0.5f), d(1, 0.5f)), labels, 0.5f)
        assertEquals(Classification("dog", 0.5f, 0.5f), r, "UT-DECIDE-008")
    }

    @Test
    fun `UT-DECIDE-009 しきい値を変えると候補が切り替わる`() {
        val dets = listOf(d(0, 0.55f), d(1, 0.75f))
        assertEquals(Classification("dog", 0.75f, 0.75f), LabelDecider.decide(dets, labels, 0.5f), "UT-DECIDE-009 0.5")
        assertEquals(Classification("dog", 0.75f, 0.75f), LabelDecider.decide(dets, labels, 0.6f), "UT-DECIDE-009 0.6")
        assertEquals(Classification("unknown", null, 0.75f), LabelDecider.decide(dets, labels, 0.8f), "UT-DECIDE-009 0.8")
    }

    @Test
    fun `UT-DECIDE-010 同一クラスの検出が複数あるときは最大スコアを confidence とする`() {
        val r = LabelDecider.decide(listOf(d(1, 0.6f), d(1, 0.85f), d(1, 0.7f)), labels, 0.5f)
        assertEquals(Classification("dog", 0.85f, 0.85f), r, "UT-DECIDE-010")
    }

    @Test
    fun `UT-DECIDE-011 採用時はしきい値未満の検出が topScore に影響しない`() {
        val r = LabelDecider.decide(listOf(d(0, 0.3f), d(1, 0.8f)), labels, 0.5f)
        assertEquals(0.8f, r.confidence, "UT-DECIDE-011 confidence")
        assertEquals(0.8f, r.topScore, "UT-DECIDE-011 topScore")
    }

    @Test
    fun `UT-DECIDE-012 スコア 1_0 の採用としきい値 0_95 直下の不採用`() {
        val r1 = LabelDecider.decide(listOf(d(0, 1.0f)), labels, 0.95f)
        assertEquals(Classification("cat", 1.0f, 1.0f), r1, "UT-DECIDE-012 1.0")
        val below = Math.nextDown(0.95f)
        val r2 = LabelDecider.decide(listOf(d(0, below)), labels, 0.95f)
        assertEquals(Classification("unknown", null, below), r2, "UT-DECIDE-012 below")
    }

    @Test
    fun `UT-DECIDE-013 しきい値の下限 0_10・上限 0_95 の両端で判定できる`() {
        val low = LabelDecider.decide(listOf(d(0, 0.1f)), labels, 0.1f)
        assertEquals(Classification("cat", 0.1f, 0.1f), low, "UT-DECIDE-013 low adopt")
        val lowUp = LabelDecider.decide(listOf(d(0, 0.1f)), labels, Math.nextUp(0.1f))
        assertEquals(Classification("unknown", null, 0.1f), lowUp, "UT-DECIDE-013 low reject")
        val high = LabelDecider.decide(listOf(d(0, 0.95f)), labels, 0.95f)
        assertEquals(Classification("cat", 0.95f, 0.95f), high, "UT-DECIDE-013 high adopt")
        val highUp = LabelDecider.decide(listOf(d(0, 0.95f)), labels, Math.nextUp(0.95f))
        assertEquals(Classification("unknown", null, 0.95f), highUp, "UT-DECIDE-013 high reject")
    }

    @Test
    fun `UT-DECIDE-014 ラベル範囲外の classId の検出は候補にしない`() {
        val a = LabelDecider.decide(listOf(d(5, 0.95f), d(1, 0.7f)), labels, 0.5f)
        assertEquals(Classification("dog", 0.7f, 0.7f), a, "UT-DECIDE-014 A")
        val b = LabelDecider.decide(listOf(d(-1, 0.9f)), labels, 0.5f)
        assertEquals(Classification("unknown", null, 0.9f), b, "UT-DECIDE-014 B")
        val c = LabelDecider.decide(listOf(d(3, 0.9f)), labels, 0.5f)
        assertEquals(Classification("unknown", null, 0.9f), c, "UT-DECIDE-014 C")
    }

    @Test
    fun `UT-DECIDE-015 labels が空のときはすべて unknown になる`() {
        val r = LabelDecider.decide(listOf(d(0, 0.9f)), emptyList(), 0.5f)
        assertEquals(Classification("unknown", null, 0.9f), r, "UT-DECIDE-015")
    }

    @Test
    fun `UT-DECIDE-016 入力のリストを変更せず、同じ入力で同じ結果を返す`() {
        val dets = listOf(d(0, 0.6f), d(2, 0.9f), d(1, 0.7f))
        val copy = dets.toList()
        val r1 = LabelDecider.decide(dets, labels, 0.5f)
        val r2 = LabelDecider.decide(dets, labels, 0.5f)
        assertEquals(r1, r2, "UT-DECIDE-016 same result")
        assertEquals(copy, dets, "UT-DECIDE-016 input unchanged")
    }

    @Test
    fun `UT-DECIDE-017 UNKNOWN_LABEL の値は unknown である`() {
        assertEquals("unknown", LabelDecider.UNKNOWN_LABEL, "UT-DECIDE-017")
    }
}
