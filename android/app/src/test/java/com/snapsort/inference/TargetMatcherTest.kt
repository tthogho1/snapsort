package com.snapsort.inference

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** docs/tests/unit/target-matcher.md (UT-TM-001..016). Pure Kotlin. */
class TargetMatcherTest {
    private val labels = listOf("cat", "dog", "bird")

    private fun d(
        classId: Int,
        score: Float,
    ) = RawDetection(classId, score)

    private fun match(
        detections: List<RawDetection>,
        targets: Set<String>,
        threshold: Float = 0.5f,
        labels: List<String> = this.labels,
    ) = TargetMatcher.match(detections, labels, targets, threshold)

    private fun <T> permutations(items: List<T>): List<List<T>> {
        if (items.size <= 1) return listOf(items)
        return items.indices.flatMap { i ->
            permutations(items.filterIndexed { j, _ -> j != i }).map { listOf(items[i]) + it }
        }
    }

    @Test
    fun `UT-TM-001 対象ラベルの検出がしきい値以上なら TargetHit を返す`() {
        assertEquals(TargetHit("dog", 0.9f), match(listOf(d(1, 0.9f)), setOf("dog")), "UT-TM-001")
    }

    @Test
    fun `UT-TM-002 スコアがしきい値ちょうどの検出は採用する`() {
        assertEquals(TargetHit("bird", 0.5f), match(listOf(d(2, 0.5f)), setOf("bird")), "UT-TM-002 0.5")
        assertEquals(TargetHit("cat", 0.1f), match(listOf(d(0, 0.1f)), setOf("cat"), 0.1f), "UT-TM-002 0.1")
        assertEquals(TargetHit("cat", 0.95f), match(listOf(d(0, 0.95f)), setOf("cat"), 0.95f), "UT-TM-002 0.95")
    }

    @Test
    fun `UT-TM-003 スコアがしきい値の直下の検出は採用しない`() {
        assertNull(match(listOf(d(1, Math.nextDown(0.5f))), setOf("dog")), "UT-TM-003 below")
        assertNull(match(listOf(d(1, 0.5f)), setOf("dog"), Math.nextUp(0.5f)), "UT-TM-003 threshold above")
    }

    @Test
    fun `UT-TM-004 対象ラベルの集合が空なら、高スコアの検出があっても null`() {
        assertNull(match(listOf(d(0, 0.99f), d(1, 0.9f)), emptySet()), "UT-TM-004")
    }

    @Test
    fun `UT-TM-005 対象外の物体の方がスコアが高くても、対象が写っていれば拾う`() {
        assertEquals(TargetHit("cat", 0.6f), match(listOf(d(2, 0.95f), d(0, 0.6f)), setOf("cat")), "UT-TM-005")
    }

    @Test
    fun `UT-TM-006 対象外のラベルだけが写っているときは null`() {
        assertNull(match(listOf(d(1, 0.99f), d(2, 0.8f)), setOf("cat")), "UT-TM-006")
    }

    @Test
    fun `UT-TM-007 対象が複数あるときは、写っている対象のうち最高スコアを返す`() {
        val input = listOf(d(0, 0.6f), d(1, 0.8f), d(2, 0.7f))
        val targets = setOf("cat", "bird")
        assertEquals(TargetHit("bird", 0.7f), match(input, targets), "UT-TM-007 forward")
        assertEquals(TargetHit("bird", 0.7f), match(input.reversed(), targets), "UT-TM-007 reversed")
    }

    @Test
    fun `UT-TM-008 対象のうち、しきい値以上のものだけが候補になる`() {
        val input = listOf(d(0, 0.45f), d(2, 0.55f))
        val targets = setOf("cat", "bird")
        assertEquals(TargetHit("bird", 0.55f), match(input, targets, 0.5f), "UT-TM-008 0.5")
        assertNull(match(input, targets, 0.6f), "UT-TM-008 0.6")
    }

    @Test
    fun `UT-TM-009 スコアが同じ場合は classId の小さい方を採用する`() {
        val input = listOf(d(2, 0.8f), d(0, 0.8f), d(1, 0.8f))
        for (p in permutations(input)) {
            assertEquals(TargetHit("cat", 0.8f), match(p, setOf("cat", "dog", "bird")), "UT-TM-009 $p")
        }
    }

    @Test
    fun `UT-TM-010 しきい値ちょうどで同点のときも classId の小さい方を採用する`() {
        assertEquals(TargetHit("dog", 0.5f), match(listOf(d(2, 0.5f), d(1, 0.5f)), setOf("dog", "bird")), "UT-TM-010")
    }

    @Test
    fun `UT-TM-011 同じクラスの検出が複数あるときは最高スコアを返す`() {
        assertEquals(TargetHit("dog", 0.85f), match(listOf(d(1, 0.6f), d(1, 0.85f), d(1, 0.7f)), setOf("dog")), "UT-TM-011")
    }

    @Test
    fun `UT-TM-012 ラベル範囲外の classId は無視する`() {
        assertEquals(TargetHit("dog", 0.7f), match(listOf(d(5, 0.95f), d(1, 0.7f)), setOf("dog")), "UT-TM-012 A")
        val all = setOf("cat", "dog", "bird")
        assertNull(match(listOf(d(-1, 0.9f)), all), "UT-TM-012 B")
        assertNull(match(listOf(d(3, 0.9f)), all), "UT-TM-012 C")
    }

    @Test
    fun `UT-TM-013 検出が 0 件、またはラベル一覧が空のときは null`() {
        assertNull(match(emptyList(), setOf("cat")), "UT-TM-013 A")
        assertNull(match(listOf(d(0, 0.9f)), setOf("cat"), labels = emptyList()), "UT-TM-013 B")
    }

    @Test
    fun `UT-TM-014 対象の集合にモデルにないラベルが含まれていても無視する`() {
        val input = listOf(d(0, 0.9f))
        assertNull(match(input, setOf("giraffe")), "UT-TM-014 giraffe only")
        assertEquals(TargetHit("cat", 0.9f), match(input, setOf("giraffe", "cat")), "UT-TM-014 giraffe+cat")
    }

    @Test
    fun `UT-TM-015 ラベル名の比較は大文字小文字・前後の空白を区別する（完全一致）`() {
        val input = listOf(d(0, 0.9f))
        assertNull(match(input, setOf("Cat"), labels = listOf("cat")), "UT-TM-015 case")
        assertNull(match(input, setOf(" cat"), labels = listOf("cat")), "UT-TM-015 space")
        assertEquals(
            TargetHit("犬", 0.8f),
            match(listOf(d(1, 0.8f)), setOf("犬"), labels = listOf("猫", "犬")),
            "UT-TM-015 multibyte",
        )
    }

    @Test
    fun `UT-TM-016 入力のリスト・集合を変更せず、同じ入力で同じ結果を返す`() {
        val input = listOf(d(0, 0.6f), d(1, 0.8f), d(2, 0.7f))
        val targets = setOf("cat", "bird")
        val inputCopy = input.toList()
        val labelsCopy = labels.toList()
        val targetsCopy = targets.toList()

        val first = match(input, targets)
        val second = match(input, targets)

        assertEquals(first, second, "UT-TM-016 same result")
        assertEquals(inputCopy, input, "UT-TM-016 detections")
        assertEquals(labelsCopy, labels, "UT-TM-016 labels")
        assertEquals(targetsCopy, targets.toList(), "UT-TM-016 targets")
    }
}
