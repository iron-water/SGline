# SGline

[English](README.md) · [应用说明](app/README.md) · [开放文件格式](app/docs/format.md) · [纸边笔谈规格](app/docs/PEN_TALK.md)

**SGline** 是一款聚焦**有限 A4 手写推演**、**纸边 AI 笔谈**、**QuickJS-ng 本地计算沙箱**与**开放 Markdown / 墨迹文件夹**的本地优先数学笔记应用。

项目遵循 MIT 公理设计（Axiomatic Design）与严格下三角依赖矩阵，将书写可靠性、开放文件存储与上层 AI 编排彻底正交隔离。

---

## 核心特性

- **有限 A4 纸面与稳定手势（`595 × 842 pt`）**：每页按 `page_grid` 组织；单指主动拉过页边可切换邻页或松手新增一页；双指连续缩放单页、三指捏合连续缩放全本总览；书写与 AI 回复绝不自动扩画布或推挤既有排版。
- **保留式分块墨迹引擎**：压感钢笔与荧光笔（`perfect_freehand`）、手掌误触抑制、笔画/区域橡皮擦、套索选区、撤销/重做、S Pen 侧键橡皮、192 pt 保留纸砖 `PaperTiles` 与独立 isolate 墨迹编解码。
- **数学公式、Markdown 与声明式计算组件**：支持行内 `$…$` 与块级 LaTeX 公式（`flutter_math_fork`）及符号键盘实时预览；支持声明式 `sgline-ui`（`plot`、`slider`、`reveal`、`choice`、`buttons`、`result`）与 **QuickJS-ng**（`app/native/sg_js.c`）隔离求值 `sgline-compute`。
- **纸边 AI 笔谈（Pen Talk，BYOK）**：圈选或指定页边问题向兼容 OpenAI 多模态接口发起流式请求（密钥托管于 Android Keystore / 平台安全存储）；回答直接作为普通 Markdown/LaTeX 块落在提问下方，支持纯文本上下文追问及停止/重试/清理。
- **开放文件互操作与零锁定**：每篇笔记就是普通文件夹（`note.md` + `ink/*.ink.json` + `assets/`），无私有数据库锁死。对未知 frontmatter 字段（包括伴侣星图应用 [**Starry**](https://github.com/iron-water/Starry) 写入的 `sgline.concepts` 概念锚点）原样无损保留。

---

## 架构概览（严格下三角矩阵）

```mermaid
flowchart LR
    DP1["DP1 core/model<br/>NoteDoc · PageGrid · InkStroke"] --> DP2["DP2 core/{format,vault,history,math,ai,compute}"]
    DP2 --> DP3["DP3 ui + l10n<br/>Palette · PaperPainter · ARB"]
    DP1 --> DP4["DP4 ink/*<br/>输入 · 擦除套索 · PaperTiles · SVG"]
    DP3 --> DP4
    DP2 --> DP5["DP5 features/*<br/>编辑器 · 笔谈状态机 · 书架 · 设置"]
    DP4 --> DP5
    DP5 --> DP6["DP6 app.dart + main.dart<br/>GoRouter (/canvas, /settings)"]
```

- `app/lib/ink/` 严格禁止反向引入 `features/`、`core/ai/`、`core/compute/`、`core/vault/` 或 `flutter_riverpod`（由 [scripts/check-architecture.ps1](scripts/check-architecture.ps1) 机械检查）。

---

## 仓库目录

| 路径 | 职责 |
|---|---|
| [`app/lib/core/`](app/lib/core) | 纯 Dart 数据模型、`note.md` 与墨迹编解码、笔记目录存储、版本历史、AI 接口传输、QuickJS FFI 沙箱 |
| [`app/lib/ink/`](app/lib/ink) | 独立墨迹子系统：几何采样、防误触与触控笔按键、擦除/套索算子、分块保留渲染、SVG 导出 |
| [`app/lib/features/`](app/lib/features) | 业务模块：`editor/`（有限 A4 编辑器、笔谈控制器、计算卡渲染、PNG/PDF/Markdown 导出）、`library/`、`settings/` |
| [`app/lib/ui/`](app/lib/ui) | `"Ink & Vellum"` 纸墨主题、横线/方格/点阵纸纹、矢量图标 |
| [`app/native/`](app/native) | QuickJS-ng 引擎与 `sg_js.c` 沙箱封装 |
| [`app/test/`](app/test) | 宿主机单元测试与 Widget 测试（编解码往返、有限 A4 手势、保留渲染、QuickJS、笔谈状态机等） |
| [`app/tool/`](app/tool) | 宿主机 QuickJS 动态库构建脚本与可选网关探测工具 |
| [`scripts/`](scripts) | 架构下三角守卫（`check-architecture.ps1`）、离线回归入口（`test-offline.ps1`）、隐私守卫（`ci/privacy-guard.ps1`） |

---

## 快速开始

### 环境要求

- **Flutter** `>= 3.47.0` / **Dart** `>= 3.13.0`
- **PowerShell (`pwsh`)**（用于执行仓库离线校验脚本）
- 可选 C 工具链（Windows MSVC Build Tools 或 POSIX `gcc`/`clang`）：仅当需要在宿主机实跑 QuickJS 原生沙箱用例时编译 `sg_js`

### 获取依赖并运行

```bash
cd app
flutter pub get
flutter gen-l10n
flutter run -d <device-id>
```

应用 ID：`app.sgline.notes`。

安卓真机帧率与手感评估请使用 AOT Profile 构建（勿以 Debug JIT 衡量流畅度）：

```bash
cd app
flutter build apk --profile --target-platform android-arm64 --dart-define=SG_PERF=true
```

### 编译宿主机 QuickJS 沙箱动态库

```bat
app\tool\build_js_sandbox_host.cmd
```

执行后会在 `app/build/native/` 生成 `sg_js.dll`，宿主机测试将真实执行 QuickJS 隔离计算断言而非跳过。

---

## 离线验证

在仓库根目录执行：

```powershell
pwsh -NoProfile -File scripts/test-offline.ps1
pwsh -NoProfile -File scripts/ci/privacy-guard.ps1
```

`test-offline.ps1` 会依次检查：
1. 严格下三角无环模块依赖矩阵（`scripts/check-architecture.ps1`）。
2. `flutter analyze`（零警告零提示）。
3. `flutter test --no-pub` 离线单元与组件测试集（未配置 `SGLINE_LIVE_BASE` 与 `SGLINE_LIVE_MODEL` 环境变量时，联网多模态实测自动跳过并计入提示）。

---

## 开放文件与星图协同

每篇笔记在磁盘上保持人类可读的目录结构：

```text
<note-folder>/
  note.md               # YAML frontmatter + 锚点区块 + Markdown / LaTeX
  ink/
    page-001.ink.json   # 页面物理尺寸与向量笔画
  assets/               # 附件资源
  preview.jpg           # 可选封面缩略图
```

SGline 在读写 `note.md` 时通过 `extra` 映射原样透传外部属性，可与独立星图应用 [**Starry**](https://github.com/iron-water/Starry) 无缝挂载同一笔记目录互操作。格式细节见 [app/docs/format.md](app/docs/format.md)。

---

## 开源协议与致谢

本项目基于 [APACHE2.0NC-1.0](LICENSE) 开源（Apache 2.0 条款 + 排除 Anthropic 使用，见 https://github.com/tacticodotai/apache2.0nc）；包含 **QuickJS-ng** 与 Flutter 生态依赖在内的第三方许可证说明见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。
