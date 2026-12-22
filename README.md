# SGline

[简体中文](README.zh-CN.md) · [Page format](store/FORMAT.md) · [Formula engine](math/README.md) · [Pen Talk](ai/src/main/assets/harness/PROTOCOL.md) · [Starry](ai/src/main/assets/starry/PROTOCOL.md)

SGline is a local mathematics notebook for Android. This prototype uses Kotlin, Jetpack Compose and Jetpack Ink. Each page has a fixed 595 × 842 pt writing area. You can try it with a mouse on an x86_64 emulator. The app ID is `sgline.app` and the debug build starts with an empty shelf. It does not migrate Flutter notebooks.

Formula layout is pure Kotlin, forked from [huarangmeng/latex](https://github.com/huarangmeng/latex) release-1.9.1 and adapted for SGline in `math/`. QuickJS-ng retains its C/JNI bridge.

## Try a page

1. Choose **新的一頁** on the shelf and drag twice on the page. Open **圓盤** at the last pointer position or use the toolbar and menus. Hold **復原** and drag to rewind.
2. Tap **問 AI**. The built-in offline example circles a target, writes a short answer in green and puts a longer explanation in an expandable gap. Try **留下**, **改指向** and **只看我寫的**. The example illustrates placement using a fixed problem. It does not recognize your handwriting or contact a model. **AI 設定** also accepts a recorded tool response.
3. Use **插入** for LaTeX, multiple choice, fill-in questions, step hints, a function plot, geometry, a mind map or a [custom component](app/src/main/kotlin/sgline/app/custom/PROTOCOL.md). Turn to **背面** for a private draft. Flip back and reopen the note.
4. Open **側欄** to search, visit **課程與主題**, record evidence from the current page, review **AI 記得的** or make a separate **整理成一頁** draft. The sample course includes ten topics.
5. Use **傳到電腦** to start the [paired web interface](app/src/main/kotlin/sgline/app/transfer/PROTOCOL.md). Use a trusted network only. The local service uses plain HTTP. Close the panel to stop sharing. On an emulator, forward the port shown by the app with `adb forward tcp:0 tcp:<app-port>` and open the returned local port in a browser.

## Build on Windows

Use PowerShell 7, JDK 21, Android SDK 36, NDK 27.0.12077973, CMake 3.22.1, Python 3.10+ and Node.js 20+. The environment script prefers the installed Android Studio runtime and the Android SDK under the current Windows profile. Set `JAVA_HOME` and `ANDROID_HOME` when using other locations. Run from the repository root.

```powershell
. ./scripts/android-env.ps1
./gradlew.bat --no-daemon :app:assembleDebug
adb install -r -t app/build/android/outputs/apk/debug/app-debug.apk
adb shell am start -n sgline.app/.MainActivity
```

The NDK and CMake build QuickJS-ng. The formula engine paints directly to Android Canvas. The last two commands assume a single running x86_64 emulator. The project targets API 36 and supports API 28 or later at build time. Only API 36 x86_64 has been exercised so far. Physical pen latency, recognition accuracy, tablet frame timing and long-term durability remain unmeasured.

## Verify

The offline suite requires a populated Gradle cache, including test dependencies, and the NDK/CMake toolchain. For a first checkout, run `./gradlew.bat --no-daemon testDebugUnitTest :scene:test :store:test assembleDebugAndroidTest` with network access after setting up the build environment. Choose an installed x86_64 AVD from `emulator -list-avds`.

```powershell
pwsh -NoProfile -File scripts/test-offline.ps1 -Avd '<avd-name>' -Output out/verification
python scripts/verify-run.py out/verification app/build/android/outputs/apk/debug/app-debug.apk
```

With no `-Avd`, the script runs host checks and builds the device tests. Supplying `-Avd` also starts a read-only emulator overlay, runs instrumentation, exercises the UI and paired transfer, and force-stops the app after each of 20 strokes. Use a fresh output directory for each run. Keep the APK alongside its report if you need to verify it after rebuilding. The verifier checks the APK hash, instrumented test output, page history, transfers, interactions and recovery records.

The [formula module](math/README.md) tests 190 mathematical examples, subexpression placement and streaming updates on the JVM. Android instrumentation exercises the same examples on Canvas and checks subexpression selection with offline AI replay. The optional [KaTeX comparison](tools/layout_compare/README.md) uses a local browser and the official KaTeX package. The [font generator](tools/math-fonts/README.md) verifies all 19 bundled faces and rebuilds their metrics.

## Source map

| Module | Responsibility |
| --- | --- |
| `scene` | Page geometry, item IDs, editing, targets and history |
| `store` | Append-only `.sgp` transactions, snapshots and interrupted-tail recovery |
| `math` | Parsing, layout, drawing, subexpression boxes and source ranges in the Kotlin fork of huarangmeng/latex |
| `canvas` | Input adapters, Jetpack Ink, five-layer rendering and page snapshots |
| `ai` | QuickJS-ng (C/JNI), JS harness, session journal, recorded calls and Starry rules |
| `app` | Compose screens, notebook lifecycle, validated paper edits, components, study and sharing |

Raw page logs may contain private drafts, discarded edits and temporary responses. Keep them local. Use the filtered export for sharing. See the [SGP tools](tools/sgp/README.md), [independent checks](tools/checks/README.md), [Starry replay](tools/starry/README.md), [MCP server](tools/mcp/README.md) and [Obsidian plugin prototype](tools/obsidian/README.md).

[APACHE2.0NC-1.0](LICENSE) (Apache 2.0 terms with an Anthropic exclusion: https://github.com/tacticodotai/apache2.0nc) · [Third-party notices](THIRD-PARTY-NOTICES.md)
