# SGline

[English](README.md) · [页面格式](store/FORMAT.md) · [公式引擎](math/README.md) · [笔谈协议](ai/src/main/assets/harness/PROTOCOL.md) · [Starry 规则](ai/src/main/assets/starry/PROTOCOL.md)

SGline 是本地优先的 Android 数学笔记原型。Kotlin、Jetpack Compose 和 Jetpack Ink 提供固定 595 × 842 pt 的 A4 纸面。在 x86_64 模拟器上用鼠标即可操作。应用 ID 为 `sgline.app`，首次启动从空书架开始，旧 Flutter 笔记不会自动迁移。

公式排版为纯 Kotlin，分叉自 [huarangmeng/latex](https://github.com/huarangmeng/latex) release-1.9.1，并在 `math/` 内按 SGline 适配。QuickJS-ng 保留原有的 C/JNI 接口。

## 试写一页

界面默认使用简体中文。在 **设置 → 语言** 选择 **English** 即可切换，重启后会保留选择。已有笔记和课程标题保持原文。

1. 从书架点 **新的一页**，在纸上拖动写两笔。点 **圆盘** 在最近光标位置打开工具，也可以直接用工具条和菜单。按住 **撤销** 拖动可逐步回退。
2. 书写可以完全离线。联网提问前，先在 **设置** 填入 HTTPS 服务地址、模型和 API 密钥。默认使用 DeepSeek Flash，关闭思考。密钥由 Android Keystore 保护。测试连接不会发送笔记。点 **问** 提问时可能会把正面图像、局部截图和相关课程信息发给所选服务商并产生费用。希望只在手动提问时发送，可保持主动模式关闭。也可以点 **问** 旁的箭头，选择 **载入回放文件** 在本地回放。
3. 点 **插入** 添加 LaTeX 公式、选择、填空、分步提示、函数图、几何图、思维导图或 [QuickJS 自定义组件](app/src/main/kotlin/sgline/app/custom/PROTOCOL.md)。点 **背面** 写草稿，翻回正面，再翻页重开。
4. 在 **课程** 增删章节、编辑条目，切到 **星图** 查看先修关系。AI 从课程条目读取学习记忆。整理默认手动触发，自动整理需先关联笔记本，再到设置中开启空闲或充电条件。历史保留最近 20 份快照。编辑器里点 **侧栏 → 更多 → 整理成一页** 可另存整理稿，长按摘录或手写切片后点 **回原页**。
5. 点 **传到电脑** 启动[配对网页](app/src/main/kotlin/sgline/app/transfer/PROTOCOL.md)。服务使用明文 HTTP，请仅在可信网络使用，用完关闭面板。模拟器可用 `adb forward tcp:0 tcp:<应用显示的端口>` 转发，在电脑浏览器打开返回的本机端口，输入六位配对码。

## Windows 构建

需要 PowerShell 7、JDK 21、Android SDK 36、NDK 27.0.12077973、CMake 3.22.1、Python 3.10+ 及 Node.js 20+。环境脚本优先使用 Android Studio 自带的 JBR 与当前用户目录下的 Android SDK。其他安装方式请配置 `JAVA_HOME` 与 `ANDROID_HOME`。在仓库根目录执行下列命令。

```powershell
. ./scripts/android-env.ps1
./gradlew.bat --no-daemon :app:assembleDebug
adb install -r -t app/build/android/outputs/apk/debug/app-debug.apk
adb shell am start -n sgline.app/.MainActivity
```

NDK 和 CMake 用于构建 QuickJS-ng。公式引擎直接绘制到 Android Canvas。最后两条命令适用于已启动且只连接了一台 x86_64 模拟器的情况。最低 API 28，目标 API 36。目前只在 API 36 x86_64 验收过。真笔延迟、真实手写圈准率、平板帧率和长期可靠性仍待实测。

## 自动验证

离线验证需预先缓存 Gradle 依赖（含测试依赖）并备好 NDK/CMake 工具链。全新环境在上述构建后联网执行 `./gradlew.bat --no-daemon testDebugUnitTest :scene:test :store:test assembleDebugAndroidTest`。通过 `emulator -list-avds` 查找已安装的 x86_64 模拟器。

```powershell
pwsh -NoProfile -File scripts/test-offline.ps1 -Avd '<AVD 名称>' -Output out/verification
python scripts/verify-run.py out/verification app/build/android/outputs/apk/debug/app-debug.apk
```

省略 `-Avd` 时，执行宿主回归并编译设备测试。传入 `-Avd` 后，脚本还会启动只读模拟器，执行设备测试、界面操作、配对互传和连续 20 次写完一笔即强停重开。每轮请使用新的输出目录。要在下一次构建后复核，请留存同轮 APK 并把路径传给验证器。验证器核对安装包摘要、设备结果、页面日志、互传文件、操作记录与强停恢复证据。

界面使用思源黑体（Noto Sans SC）可变字体子集，提供 400、500、600、700 四档字重。运行 `python scripts/check-ui-font.py` 可核查字重范围和仓库内的字符覆盖情况。个人笔记可能包含额外字符。

[公式模块](math/README.md)用 190 条数学样板验证排版、子项位置与流式更新。Android 仪器测试用同一批样板检查 Canvas 绘制，并通过离线 AI 回放核对子式圈画。[KaTeX 排版对照](tools/layout_compare/README.md)使用本机浏览器和官方 KaTeX 包。[字体生成器](tools/math-fonts/README.md)校验 19 个内置字体并重建指标。

## 代码入口

| 模块 | 职责 |
| --- | --- |
| `scene` | 纸面坐标、编号、编辑、目标与历史 |
| `store` | `.sgp` 追加事务、快照与残尾恢复 |
| `math` | 分叉自 huarangmeng/latex 的纯 Kotlin 公式引擎，负责解析、排版、绘制、子式外框与源码范围 |
| `canvas` | 输入适配、Jetpack Ink、五层合成与离屏渲染 |
| `ai` | HTTPS 与 SSE、QuickJS-ng（C/JNI）、JS harness、会话日志与工具响应回放 |
| `app` | Compose 界面、笔记管理、落纸校验、元件、学习与互传 |

多条纸缝可以同时展开，各自滚动和书写。缝内笔迹使用 SGP 的 tag 3，旧版读取器可能拒绝打开这类页面。跨版本打开笔记前请保留备份。

原始页面日志可能含有背面草稿、已撤销记录和临时回答，应保留在本机。对外分享使用过滤后的导出。另见 [SGP 工具](tools/sgp/README.md)、[独立校验器](tools/checks/README.md)、[Starry 重算](tools/starry/README.md)、[MCP 服务](tools/mcp/README.md) 和 [Obsidian 插件原型](tools/obsidian/README.md)。

[APACHE2.0NC-1.0](LICENSE)（Apache 2.0 条款 + 排除 Anthropic 使用：https://github.com/tacticodotai/apache2.0nc）· [第三方许可](THIRD-PARTY-NOTICES.md)
