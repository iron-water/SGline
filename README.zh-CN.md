# SGline

[English](README.md) · [页面格式](store/FORMAT.md) · [公式引擎](math/README.md) · [笔谈协议](ai/src/main/assets/harness/PROTOCOL.md) · [Starry 规则](ai/src/main/assets/starry/PROTOCOL.md)

SGline 是本地优先的 Android 数学笔记原型。Kotlin、Jetpack Compose 和 Jetpack Ink 提供固定 595 × 842 pt 的 A4 纸面。在 x86_64 模拟器上用鼠标即可操作。应用 ID 为 `sgline.app`，首次启动从空书架开始，旧 Flutter 笔记不会自动迁移。

## 试写一页

1. 从书架点 **新的一頁**，在纸上拖动写两笔。点 **圓盤** 在最近光标位置打开工具，也可以直接用工具条和菜单。按住 **復原** 拖动可倒带。
2. 点 **問 AI**，看圈画、绿色短答和可展开的纸缝长答。试试 **留下**、**改指向** 和 **只看我寫的**。内置离线示例使用固定题目演示落笔位置，不识别手写内容，也不连接模型。在 **AI 設定** 可载入本机录制的工具响应。
3. 点 **插入** 添加 LaTeX 公式、选择、填空、分步提示、函数图、几何图、思维导图或 [QuickJS 自制元件](app/src/main/kotlin/sgline/app/custom/PROTOCOL.md)。点 **背面** 写草稿，翻回正面，再翻页重开。
4. 在 **側欄** 搜索或打开 **課程與主題**。从示例课程的十个主题选择一个，给当前页追加学习证据，到 **AI 記得的** 查看、修改或删除摘要。**整理成一頁** 会另存一份整理稿。
5. 点 **傳到電腦** 启动[配对网页](app/src/main/kotlin/sgline/app/transfer/PROTOCOL.md)。服务使用明文 HTTP，请仅在可信网络使用，用完关闭面板。模拟器可用 `adb forward tcp:0 tcp:<应用显示的端口>` 转发，在电脑浏览器打开返回的本机端口，输入六位配对码。

## Windows 构建

需要 PowerShell 7、JDK 21、Android SDK 36、NDK 27.0.12077973、CMake 3.22.1、Rust 和 Cargo、rustup、Python 3.10+ 及 Node.js 20+。环境脚本优先使用 Android Studio 自带的 JBR 与当前用户目录下的 Android SDK。其他安装方式请配置 `JAVA_HOME` 与 `ANDROID_HOME`。在仓库根目录执行下列命令。

```powershell
. ./scripts/android-env.ps1
rustup target add x86_64-linux-android
./gradlew.bat --no-daemon :app:assembleDebug
adb install -r -t app/build/android/outputs/apk/debug/app-debug.apk
adb shell am start -n sgline.app/.MainActivity
```

最后两条命令适用于已启动且只连接了一台 x86_64 模拟器的情况。最低 API 28，目标 API 36。本原型只在 API 36 x86_64 验收。真笔延迟、真实手写圈准率、平板帧率和长期可靠性仍待实测。

## 自动验证

离线验证需预先缓存 Gradle 和 Cargo 依赖，包括测试依赖。全新环境在上述构建后联网执行 `cargo fetch --locked --manifest-path math/native/Cargo.toml` 与 `./gradlew.bat --no-daemon testDebugUnitTest :scene:test :store:test assembleDebugAndroidTest`。通过 `emulator -list-avds` 查找已安装的 x86_64 模拟器。

```powershell
pwsh -NoProfile -File scripts/test-offline.ps1 -Avd '<AVD 名称>' -Output out/verification
python scripts/verify-run.py out/verification app/build/android/outputs/apk/debug/app-debug.apk
```

省略 `-Avd` 时，执行宿主回归并编译设备测试。传入 `-Avd` 后，脚本还会启动只读模拟器，执行设备测试、界面操作、配对互传和连续 20 次写完一笔即强停重开。每轮请使用新的输出目录。要在下一次构建后复核，请留存同轮 APK 并把路径传给验证器。验证器核对安装包摘要、设备结果、页面日志、互传文件、操作记录与强停恢复证据。

## 代码入口

| 模块 | 职责 |
| --- | --- |
| `scene` | 纸面坐标、编号、编辑、目标与历史 |
| `store` | `.sgp` 追加事务、快照与残尾恢复 |
| `math` | RaTeX 分叉、Rust/JNI 二进制排版、绘制与子式外框 |
| `canvas` | 输入适配、Jetpack Ink、五层合成与离屏渲染 |
| `ai` | QuickJS-ng、JS harness、会话日志、工具响应回放与 Starry 规则 |
| `app` | Compose 界面、笔记管理、落纸校验、元件、学习与互传 |

原始页面日志可能含有背面草稿、已撤销记录和临时回答，应保留在本机。对外分享使用过滤后的导出。另见 [SGP 工具](tools/sgp/README.md)、[独立校验器](tools/checks/README.md)、[Starry 重算](tools/starry/README.md)、[MCP 服务](tools/mcp/README.md) 和 [Obsidian 插件原型](tools/obsidian/README.md)。

[APACHE2.0NC-1.0](LICENSE)（Apache 2.0 条款 + 排除 Anthropic 使用：https://github.com/tacticodotai/apache2.0nc）· [第三方许可](THIRD-PARTY-NOTICES.md)
