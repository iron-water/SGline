# SGline

[简体中文](README.zh-CN.md) · [Application Guide](app/README.md) · [Open Format Spec](app/docs/format.md) · [Pen Talk Spec](app/docs/PEN_TALK.md)

**SGline** is a finite-A4 handwritten mathematics notebook with on-paper AI **Pen Talk** (`笔谈`), an embedded **QuickJS-ng** local compute sandbox, and an open Markdown + ink folder format (`note.md` + `ink/*.ink.json`).

Built under MIT Axiomatic Design principles with a strict lower-triangular dependency guard so handwriting reliability and local open files stay isolated from AI orchestration and UI workflows.

---

## Key Capabilities

- **Finite A4 Sheets (`595 × 842 pt`)** — Pages live in a discrete `page_grid`. Pulling past a page boundary switches to an adjacent sheet or creates one on release; two-finger pinch zooms continuously within a sheet, and three-finger pinch opens a continuous notebook overview. Writing or AI answers never expand or shift pages automatically.
- **Retained Ink Engine** — Pressure-aware pen and highlighter (`perfect_freehand`), palm rejection, stroke/area erasers, lasso selection, undo/redo, stylus barrel-button eraser, 192 pt retained `PaperTiles`, and worker-isolate ink JSON decoding.
- **Math, Markdown & Declarative Compute** — LaTeX formula blocks (`flutter_math_fork`) with live symbol-palette editing, inline `$…$` Markdown blocks, declarative `sgline-ui` widgets (`plot`, `slider`, `reveal`, `choice`, `buttons`, `result`), and sandboxed `sgline-compute` evaluation powered by **QuickJS-ng** (`app/native/sg_js.c`).
- **Paper-Margin Pen Talk & BYOK AI** — Circle or ask about handwritten math with OpenAI-compatible multimodal endpoints (API keys stored in Android Keystore / OS secure storage). Streaming replies land as normal Markdown blocks beneath your question, support pure-text follow-ups, and can be stopped, retried, or cleared.
- **Open-File Vault & Interop** — Every note is a plain directory (`note.md`, `ink/page-NNN.ink.json`, `assets/`, optional `preview.jpg`). Unknown YAML frontmatter keys—including external knowledge-graph `sgline.concepts` metadata managed by companion app [**Starry**](https://github.com/iron-water/Starry)—are preserved verbatim without lock-in.

---

## Architecture (Lower-Triangular Matrix)

```mermaid
flowchart LR
    DP1["DP1 core/model<br/>NoteDoc · PageGrid · InkStroke"] --> DP2["DP2 core/{format,vault,history,math,ai,compute}"]
    DP2 --> DP3["DP3 ui + l10n<br/>Palette · PaperPainter · ARB"]
    DP1 --> DP4["DP4 ink/*<br/>Input · Ops · PaperTiles · SVG"]
    DP3 --> DP4
    DP2 --> DP5["DP5 features/*<br/>Editor · PenTalk · Library · Settings"]
    DP4 --> DP5
    DP5 --> DP6["DP6 app.dart + main.dart<br/>GoRouter (/canvas, /settings)"]
```

- `app/lib/ink/` is strictly forbidden from importing `features/`, `core/ai/`, `core/compute/`, `core/vault/`, or `flutter_riverpod` (enforced by [scripts/check-architecture.ps1](scripts/check-architecture.ps1)).
- Local documentation notes outside the public repository boundaries are omitted by repository hygiene rules; public specs live in [app/README.md](app/README.md), [app/docs/format.md](app/docs/format.md), and [app/docs/PEN_TALK.md](app/docs/PEN_TALK.md).

---

## Repository Layout

| Path | Responsibility |
|---|---|
| [`app/lib/core/`](app/lib/core) | Pure-Dart domain models, `note.md`/ink codecs, file vault, version history, BYOK AI transport, QuickJS FFI sandbox |
| [`app/lib/ink/`](app/lib/ink) | Pure handwriting subsystem: geometry, palm/stylus input, eraser/lasso ops, retained tile rendering, SVG export |
| [`app/lib/features/`](app/lib/features) | Application features: `editor/` (canvas, pen talk, compute cards, PNG/PDF/Markdown export), `library/`, `settings/` |
| [`app/lib/ui/`](app/lib/ui) | `"Ink & Vellum"` theme, ruled/grid/dot paper painters, icon primitives |
| [`app/native/`](app/native) | Embedded QuickJS-ng runtime and `sg_js.c` host/Android sandbox wrapper |
| [`app/test/`](app/test) | Host widget & unit tests (codecs, finite A4 gestures, ink ops, QuickJS sandbox, pen talk state machine) |
| [`app/tool/`](app/tool) | Host shared-library build script (`build_js_sandbox_host.cmd`) and optional vision gateway probe |
| [`scripts/`](scripts) | Lower-triangular architecture guard (`check-architecture.ps1`), offline verification (`test-offline.ps1`), privacy guard (`ci/privacy-guard.ps1`) |

---

## Getting Started

### Prerequisites

- **Flutter** `>= 3.47.0` / **Dart** `>= 3.13.0`
- **PowerShell (`pwsh`)** for verification scripts
- Optional C toolchain (Visual Studio Build Tools `cl.exe` on Windows, `gcc`/`clang` on POSIX) if building `sg_js` for host QuickJS tests

### Install & Run

```bash
cd app
flutter pub get
flutter gen-l10n
flutter run -d <device-id>
```

Application ID: `app.sgline.notes`.

For on-device tablet profiling (AOT profile mode rather than debug JIT):

```bash
cd app
flutter build apk --profile --target-platform android-arm64 --dart-define=SG_PERF=true
```

### Host QuickJS Sandbox Library

To build `app/build/native/sg_js.dll` on Windows so host sandbox tests execute instead of skipping:

```bat
app\tool\build_js_sandbox_host.cmd
```

---

## Offline Verification

Run the offline verification suite from the repository root:

```powershell
pwsh -NoProfile -File scripts/test-offline.ps1
pwsh -NoProfile -File scripts/ci/privacy-guard.ps1
```

`test-offline.ps1` verifies:
1. Strictly acyclic, lower-triangular Dart module dependencies (`scripts/check-architecture.ps1`).
2. `flutter analyze` across `app/` (0 warnings/infos).
3. `flutter test --no-pub` across `app/test/`.

*(Live multimodal API round-trip tests skip automatically when `SGLINE_LIVE_BASE` and `SGLINE_LIVE_MODEL` environment variables are unset.)*

---

## Open-File Format

Each note is stored as a standalone folder inside your vault directory:

```text
<note-folder>/
  note.md               # YAML frontmatter + anchor-tagged blocks + Markdown/LaTeX
  ink/
    page-001.ink.json   # Page dimensions & vector stroke samples
  assets/               # Attached resources
  preview.jpg           # Optional cover thumbnail
```

SGline preserves unknown YAML frontmatter keys (`extra`) on read and write so external tools—such as [**Starry**](https://github.com/iron-water/Starry) tagging `sgline.concepts`—can share the same vault directory safely. See [app/docs/format.md](app/docs/format.md).

---

## License & Notices

Released under [APACHE2.0NC-1.0](LICENSE) — Apache 2.0 terms with an Anthropic exclusion (https://github.com/tacticodotai/apache2.0nc). Third-party components (including Flutter ecosystem packages and **QuickJS-ng**) are credited in [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
