---
name: android-instrumented-conventions
description: 実行手段=android-instrumented のテスト実装プロファイル（配置・命名・トレーサビリティ・実モデル/テスト画像の扱い・決定性方針・端末の準備・実行コマンド/レポート・Tの症状カタログ・診断方法）。test-to-code が android-instrumented（Android 端末・エミュレータ上で動かす Kotlin のテスト＝実モデルの読み込み⇔推論⇔ネイティブモジュールの連携）でコードを書くとき、test-runner が android-instrumented で診断するときに必ず参照する。AndroidX Test（AndroidJUnit4）+ `./gradlew connectedDebugAndroidTest` を前提とする。
---

# 実装プロファイル：android-instrumented（AndroidX Test / 端末上の JUnit 4）

実行手段=android-instrumented のときの**ツール固有の作法**をまとめる。ループ・分類スキーム（T/I/E）・「assert を緩めない」「ID対応」などツール非依存の原則は [[test-loop]] / test-to-code / test-runner 側が持つ。本書はそれらを **端末上の instrumented テスト（`src/androidTest`）で具体化**する。JVM で済むロジックは `junit`、画面操作のシナリオは `maestro` の領域。

## ディレクトリ・配置
- テスト: `android/app/src/androidTest/java/com/snapsort/<対象パッケージ>/<対象>InstrumentedTest.kt`
- テスト用データ: `android/app/src/androidTest/assets/fixtures/`（テスト画像など）。テスト APK 側の assets なので `InstrumentationRegistry.getInstrumentation().context.assets` で読む
- **モデルは本体 APK の assets（`app/src/main/assets/yolov8n.tflite`）を使い、テスト側に複製しない**。本体側は `targetContext.assets` で読む
- 前提: `androidTestImplementation` に `androidx.test.ext:junit`・`androidx.test:runner`・`androidx.test:rules`・`kotlinx-coroutines-test` を追加し、`defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"` を設定済みであること（未導入なら E）
- レポートの出力先: `android/app/build/outputs/androidTest-results/connected/debug/*.xml`（JUnit XML）・`android/app/build/reports/androidTests/connected/debug/index.html`

## 命名・トレーサビリティ
- テスト関数名はバッククォート付きで「ケースID テスト内容」（例: ``fun `IT-NATIVE-001 実モデルの読み込みから検出結果の返却まで`()``）
- instrumented テストは **JUnit 4**（`org.junit.Test`、`@RunWith(AndroidJUnit4::class)`）を使う
- **関数名の先頭のケースIDが仕様書との紐づけキー**。端末上で一部の記号を含む関数名が使えない場合（DEX の制約で API 29 以下はスペース不可）、`it_native_001_model_load_to_detection` のスネークケースにし、先頭にケースIDを残す

## 端末の準備
- 実行前に `adb devices` で1台以上 `device` 状態であることを確認する。0台なら E（実行役は端末を起動しない。test-loop の環境確認で `emulator -avd <名前> -no-window -no-audio` などで起動する）
- エミュレータは API 26 以上・x86_64 イメージを使う。CI では `reactivecircus/android-emulator-runner` を使う
- アニメーションは無効化する（`adb shell settings put global animator_duration_scale 0` ほか2項目、または `testOptions { animationsDisabled = true }`）

## 実モデル・決定性方針（フレーキー禁止）
- 実モデルを要するテストは本体 assets から読み込む。**ファイルが LFS ポインタ（先頭が `version https://git-lfs`）なら E**（環境未整備）。テスト側で取得しない
- GPU Delegate の有無で数値が揺れるため、**検出結果の数値比較は CPU 固定**（`YoloDetector(context, useGpu = false)`）で行う。GPU 経路はクラッシュしないこと・ラベルの一致のみを検査する
- 推論結果の座標・信頼度は厳密値を期待しない。仕様書の期待結果どおり「ラベルが含まれる」「範囲 0〜1」「件数が N 以上」で検査する
- テスト画像は端末のキャッシュ（`targetContext.cacheDir`）に書き出してから `file://` URI で渡す。各テストの `@After` で書き出したファイルと `cacheDir/crops/` を削除する
- `DetectorHolder` などのシングルトンは `@After` で `reset()` / `release()` する
- 非同期（Promise・コルーチン）は `CountDownLatch` か `runBlocking` + `withTimeout(10_000)` で待つ。`Thread.sleep` での待機は禁止
- `DetectorModule` の Promise は、結果を記録するテスト用 `Promise` 実装（`RecordingPromise`）を `src/androidTest/.../testutil/` に用意して使う

## 実行コマンド・レポート（結果の正本）
- 実行は `android/` で `./gradlew connectedDebugAndroidTest`
- 単一クラス: `./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.snapsort.detector.DetectorModuleInstrumentedTest`
- 実行は端末へのインストールを含むため重い（数分）。test-loop の「実行コスト上の注意」に従う
- 結果は仕様書に書き戻さず、JUnit XML を正本とする。失敗時の Logcat は `adb logcat -d -s Detector TestRunner AndroidRuntime` で取得し報告に添える

## 雛形
```kotlin
package com.snapsort.detector

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.snapsort.testutil.RecordingPromise
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DetectorModuleInstrumentedTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val target = inst.targetContext
    private val written = mutableListOf<File>()

    private fun fixture(name: String): String {
        val out = File(target.cacheDir, name)
        inst.context.assets.open("fixtures/$name").use { i -> out.outputStream().use { i.copyTo(it) } }
        written += out
        return "file://${out.absolutePath}"
    }

    @After fun tearDown() {
        written.forEach { it.delete() }
        File(target.cacheDir, "crops").deleteRecursively()
        DetectorHolder.reset()
    }

    @Test
    fun `IT-NATIVE-001 実モデルの読み込みから検出結果の返却まで`() {
        val module = DetectorModule(TestReactContext.create(target), useGpu = false)

        val init = RecordingPromise().also { module.init(it) }
        assertTrue("IT-NATIVE-001 init resolved: ${init.error}", init.await(10_000).resolved)

        val res = RecordingPromise().also { module.detectImage(fixture("person.jpg"), it) }
        val dets = res.await(10_000).detections()
        assertTrue("IT-NATIVE-001 person", dets.any { it.label == "person" })
        dets.forEach { d ->
            val (x1, y1, x2, y2) = d.bbox
            assertTrue("IT-NATIVE-001 bbox range $d", 0f <= x1 && x1 < x2 && x2 <= 1f && 0f <= y1 && y1 < y2 && y2 <= 1f)
            assertTrue("IT-NATIVE-001 crop exists", File(android.net.Uri.parse(d.cropUri).path!!).exists())
        }
    }
}
```

## test-runner 向け：Tの症状カタログと診断方法
失敗時、**Gradle 出力・JUnit XML・Logcat（`adb logcat -d`）を読んで**分類する。クラッシュ（`Process crashed`）は Logcat の `AndroidRuntime` タグのスタックトレースで原因箇所を特定する。

| 症状 | 分類 | 例 |
|---|---|---|
| assets の取り違え | **T** | `FileNotFoundException: fixtures/person.jpg` を `targetContext.assets` で開いている → `inst.context.assets` にする（モデルはその逆） |
| 非同期を待たずに検査、またはタイムアウトが短すぎる | **T** | Promise 未解決のまま検査して落ちる → `await(10_000)` で待つ |
| GPU の数値揺れで厳密比較が落ちる | **T** | confidence の厳密一致 → CPU 固定にし、仕様書どおりの範囲検査にする |
| 後始末漏れで後続テストが落ちる | **T** | `DetectorHolder` が前テストの状態を持ち越す → `@After` で `reset()` |
| 関数名が端末上で使えない | **T** | `ClassFormatError` / DEX のエラー（API 29 以下で関数名にスペース）→ スネークケース＋先頭ケースIDにする |
| 仕様書の期待値と実装の挙動が食い違う | **I** | 仕様は `cropUri` のファイル存在を期待するが、実装は切り出しを保存していない／人物画像で person を返さない |
| 端末なし・モデル未取得・ビルド不備 | **E** | `No connected devices!`、`INSTALL_FAILED_INSUFFICIENT_STORAGE`、モデルが LFS ポインタで `ByteBuffer is not a valid flatbuffer model`、エミュレータの ABI 不一致 |

T の直し方（test-to-code 向け）：**期待値（assert）は変えず、テスト側の前提（読み込み元・待ち方・CPU 固定・後始末）を直す**。
