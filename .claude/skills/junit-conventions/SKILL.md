---
name: junit-conventions
description: 実行手段=junit のテスト実装プロファイル（配置・命名・トレーサビリティ・Robolectric/MockK の使い分け・決定性方針・実行コマンド/レポート・Tの症状カタログ・診断方法）。test-to-code が junit（Android アプリの Kotlin コード＝推論の前後処理・ネイティブモジュールを JVM 上でテスト）でコードを書くとき、test-runner が junit で診断するときに必ず参照する。JUnit 5 + Robolectric + MockK、`./gradlew testDebugUnitTest`（端末不要のローカルテスト）を前提とする。
---

# 実装プロファイル：junit（Kotlin / JUnit 5 + Robolectric + MockK）

実行手段=junit のときの**ツール固有の作法**をまとめる。ループ・分類スキーム（T/I/E）・「assert を緩めない」「ID対応」などツール非依存の原則は [[test-loop]] / test-to-code / test-runner 側が持つ。本書はそれらを **JVM 上のローカルテスト（`src/test`）で具体化**する。端末上で動かすテストは `android-instrumented` の領域。

## ディレクトリ・配置
- テスト: `android/app/src/test/java/com/snapsort/<対象パッケージ>/<対象クラス>Test.kt`（パッケージは対象と同じにする。`internal` も検査できる）
- テスト用データ: `android/app/src/test/resources/fixtures/`（小さな画像・期待値 JSON など）
- 前提: `app/build.gradle` の `testImplementation` に `junit-jupiter`・`mockk`・`robolectric`・`kotlinx-coroutines-test` を追加済みであること。Robolectric を JUnit 5 で使う場合は `junit-vintage-engine` も追加し、`@RunWith(RobolectricTestRunner::class)` のクラスは JUnit 4 の `org.junit.Test` を使う（未導入なら E）
- `testOptions { unitTests { includeAndroidResources = true; all { useJUnitPlatform() } } }` を設定済みであること
- レポートの出力先: `android/app/build/test-results/testDebugUnitTest/*.xml`（JUnit XML）・`android/app/build/reports/tests/testDebugUnitTest/index.html`

## 命名・トレーサビリティ
- テスト関数名はバッククォート付きで「ケースID テスト内容」（例: ``fun `UT-NMS-001 重複する同一クラスの枠を1つに抑制する`()``）
- JUnit 5 では `@DisplayName` を併用してもよいが、**関数名の先頭にケースIDを必ず置く**（JUnit XML の `<testcase name>` が関数名になるため）
- 同じ観点のケースは `@Nested inner class Nms { ... }` でまとめてよい（Robolectric を使うクラスでは使わない）

## Robolectric と純 JVM の使い分け
- `YoloPostprocessor` / `CocoLabels` など **Android 非依存の純 Kotlin は Robolectric を使わない**（速く決定的）
- `Bitmap` / `Context` / `AssetManager` に触れる `ImagePreprocessor` / `DetectorModule` は `@RunWith(RobolectricTestRunner::class)` + `@Config(sdk = [34])` で実行する
- **TFLite の `Interpreter` は JVM 上で実モデルを動かさない**（ネイティブライブラリが JVM 用に無い）。`YoloDetector` を MockK で差し替えるか、推論結果の配列を直接 `YoloPostprocessor` に渡す。実モデルでの推論は `android-instrumented` に委ねる
- Robolectric の `Bitmap` はピクセル操作が簡易実装（`graphicsMode` が LEGACY の場合）。ピクセル値を検査するテストは `@GraphicsMode(GraphicsMode.Mode.NATIVE)` を付ける

## モック・決定性方針（フレーキー禁止）
- 依存の差し替えは MockK（`mockk<Promise>(relaxed = true)` → `verify { promise.reject("E_NOT_READY", any<String>()) }`）
- `ReactApplicationContext` は `mockk(relaxed = true)` で作り、`applicationContext` / `assets` は Robolectric の `ApplicationProvider.getApplicationContext()` から返す
- シングルトン（`DetectorHolder`）は各テストの `@AfterEach` / `@After` で `reset()` する。テスト間で状態を持ち越さない
- コルーチンは `runTest` + `StandardTestDispatcher`。`DetectorModule` には Dispatcher を注入できる形を前提とし、`Dispatchers.setMain` を使ったら `resetMain()` で戻す
- 浮動小数は `assertEquals(expected, actual, 1e-4f)` のように許容誤差つきで比較する
- NMS・検出結果の順序に意味がない比較は、confidence 等でソートしてから比較する
- 乱数・現在時刻は使わない。パラメータ化は `@ParameterizedTest` + `@MethodSource` で、引数にケースIDを含めて失敗メッセージに出す

## 実行コマンド・レポート（結果の正本）
- 実行は `android/` で `./gradlew testDebugUnitTest`
- 単一: `./gradlew testDebugUnitTest --tests "com.snapsort.inference.YoloPostprocessorTest"`（関数名にスペースを含むためクラス単位またはワイルドカード `--tests "*UT-NMS-001*"` で指定）
- 結果は仕様書に書き戻さず、JUnit XML を正本とする

## 雛形
```kotlin
package com.snapsort.inference

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class YoloPostprocessorTest {
    private fun cand(x1: Float, y1: Float, x2: Float, y2: Float, conf: Float, cls: Int) =
        Candidate(x1, y1, x2, y2, conf, cls)

    @Test
    fun `UT-NMS-001 重複する同一クラスの枠を1つに抑制する`() {
        val input = listOf(
            cand(0.10f, 0.10f, 0.50f, 0.50f, 0.90f, 0),
            cand(0.12f, 0.12f, 0.52f, 0.52f, 0.60f, 0),
        )
        val out = YoloPostprocessor.nonMaxSuppression(input, iouThreshold = 0.45f)
        assertEquals(1, out.size, "UT-NMS-001")
        assertEquals(0.90f, out[0].confidence, 1e-6f, "UT-NMS-001")
    }
}
```

```kotlin
package com.snapsort.detector

import androidx.test.core.app.ApplicationProvider
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DetectorModuleTest {
    @After fun tearDown() = DetectorHolder.reset()

    @Test
    fun `UT-DETECT-001 未初期化で detectImage を呼ぶと E_NOT_READY で失敗する`() {
        val ctx = mockk<ReactApplicationContext>(relaxed = true)
        every { ctx.applicationContext } returns ApplicationProvider.getApplicationContext()
        val promise = mockk<Promise>(relaxed = true)

        DetectorModule(ctx).detectImage("content://media/external/images/media/1", promise)

        verify(exactly = 1) { promise.reject("E_NOT_READY", any<String>()) }
        verify(exactly = 0) { promise.resolve(any()) }
    }
}
```

## test-runner 向け：Tの症状カタログと診断方法
失敗時、**Gradle 出力・JUnit XML のアサーション差分・スタックトレース・コンパイルエラーを読んで**分類する（端末・実画面の確認は不要）。HTML レポート（`build/reports/tests/`）に標準出力も残る。

| 症状 | 分類 | 例 |
|---|---|---|
| f32 の厳密一致で落ちる | **T** | `assertEquals(0.9f, conf)` → 許容誤差つき比較にする |
| 順序非保証の比較で落ちる | **T** | NMS 結果を入力順と比較 → ソートしてから比較 |
| Android API を Robolectric なしで呼んでいる | **T** | `Method ... not mocked`、`Bitmap.createBitmap` で `RuntimeException: Stub!` → `@RunWith(RobolectricTestRunner::class)` を付ける |
| JVM 上で TFLite を動かそうとしている | **T** | `UnsatisfiedLinkError: libtensorflowlite_jni` → Interpreter をモックするか android-instrumented に回す |
| シングルトン・Dispatcher の後始末漏れ | **T** | 単独では通るが一括実行で落ちる → `reset()` / `resetMain()` を追加 |
| JUnit 4/5 の混在ミス | **T** | Robolectric クラスに `org.junit.jupiter.api.Test` を使いテストが0件 → `org.junit.Test` にする |
| 仕様書の期待値と実装の挙動が食い違う | **I** | 仕様は `E_NOT_READY` で reject を期待するが、実装は `IllegalStateException` を投げてクラッシュ |
| 依存の欠落・Gradle 設定不備・SDK 未導入 | **E** | `Unresolved reference: mockk`、`useJUnitPlatform` 未設定、`ANDROID_HOME` 未設定、Robolectric の android-all jar 取得失敗（オフライン） |

T の直し方（test-to-code 向け）：**期待値（assert）は変えず、テスト側の前提（比較方法・ランナー・モック・後始末）を直す**。
