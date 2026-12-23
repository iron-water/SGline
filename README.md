# SGline

[简体中文](README.zh-CN.md) · [Page format](store/FORMAT.md) · [Formula engine](math/README.md) · [Pen Talk](ai/src/main/assets/harness/PROTOCOL.md) · [Starry](ai/src/main/assets/starry/PROTOCOL.md)

SGline is a local mathematics notebook for Android. This prototype uses Kotlin, Jetpack Compose and Jetpack Ink. Each page has a fixed 595 × 842 pt writing area. You can try it with a mouse on an x86_64 emulator. The app ID is `sgline.app` and the debug build starts with an empty shelf. It does not migrate Flutter notebooks.

Formula layout is pure Kotlin, forked from [huarangmeng/latex](https://github.com/huarangmeng/latex) release-1.9.1 and adapted for SGline in `math/`. QuickJS-ng retains its C/JNI bridge.

## Try a page

The interface opens in Simplified Chinese. Choose **设置 → 语言 → English** to switch languages. The choice persists across launches and leaves your notes and course titles unchanged.

1. Choose **New page** on the shelf and drag twice on the page. Open **Tools** at the last pointer position or use the toolbar and menus. Hold **Undo** and drag to rewind.
2. Writing works offline. For live questions, choose **Settings** and enter an HTTPS endpoint, model and API key. The default is DeepSeek Flash with thinking off. The Android Keystore protects the local key. Testing the connection sends no notes. Asking a question can send front-page images, crops and relevant course context to the configured provider and may incur charges. Leave proactive mode off to control when requests run. To try a local response, open the arrow beside **Ask** and choose **Load recording**.
3. Use **Insert** for LaTeX, multiple choice, fill-in questions, step hints, a function plot, geometry, a mind map or a [custom component](app/src/main/kotlin/sgline/app/custom/PROTOCOL.md). Tap the folded corner at the top right to write a private draft on the back. Flip back and reopen the note.
4. Open **Courses** to add chapters, edit entries and view prerequisites in **Map**. Course memory comes from those entries. AI review is manual by default. Automatic review requires a linked notebook and an idle or charging trigger in settings. The history keeps up to 20 snapshots. From the editor, choose **Sidebar → More → Organize onto a page** to create a separate draft. Long-press a copied passage or ink excerpt, then choose **Go to source**.
5. Use **Computer transfer** to start the [paired web interface](app/src/main/kotlin/sgline/app/transfer/PROTOCOL.md). Use a trusted network only. The local service uses plain HTTP. Close the panel to stop sharing. On an emulator, forward the port shown by the app with `adb forward tcp:0 tcp:<app-port>` and open the returned local port in a browser.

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

The interface uses a Noto Sans SC variable font subset with weights 400, 500, 600 and 700. Run `python scripts/check-ui-font.py` to check the font’s weight range and character coverage against the repository. Personal notebooks can contain additional characters.

The [formula module](math/README.md) tests 190 mathematical examples, subexpression placement and streaming updates on the JVM. Android instrumentation exercises the same examples on Canvas and checks subexpression selection with offline AI replay. The optional [KaTeX comparison](tools/layout_compare/README.md) uses a local browser and the official KaTeX package. The [font generator](tools/math-fonts/README.md) verifies all 19 bundled faces and rebuilds their metrics.

## Source map

| Module | Responsibility |
| --- | --- |
| `scene` | Page geometry, item IDs, editing, targets and history |
| `store` | Append-only `.sgp` transactions, snapshots and interrupted-tail recovery |
| `math` | Parsing, layout, drawing, subexpression boxes and source ranges in the Kotlin fork of huarangmeng/latex |
| `canvas` | Input adapters, Jetpack Ink, five-layer rendering and page snapshots |
| `ai` | HTTPS and SSE, QuickJS-ng (C/JNI), JS harness, session journal and recorded calls |
| `app` | Compose screens, notebook lifecycle, validated paper edits, components, study and sharing |

Multiple paper gaps can be open at once. You can scroll and write inside each one. Ink in a gap uses SGP tag 3. Older readers may reject these pages. Keep a backup before opening a note in a different version.

Raw page logs may contain private drafts, discarded edits and temporary responses. Keep them local. Use the filtered export for sharing. See the [SGP tools](tools/sgp/README.md), [independent checks](tools/checks/README.md), [Starry replay](tools/starry/README.md), [MCP server](tools/mcp/README.md) and [Obsidian plugin prototype](tools/obsidian/README.md).

[APACHE2.0NC-1.0](LICENSE) (Apache 2.0 terms with an Anthropic exclusion: https://github.com/tacticodotai/apache2.0nc) · [Third-party notices](THIRD-PARTY-NOTICES.md)
