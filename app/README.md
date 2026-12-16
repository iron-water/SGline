# SGline application

Finite-A4 handwritten math notes with LaTeX typesetting, pen talk, local QuickJS calculation sandboxing, and open Markdown/ink files.

The companion knowledge-graph application (**Starry**) lives in its own repository and reads SGline's open-file note vaults (`note.md`) without locking notes into a database.

## Capabilities

- **Finite A4 pages** — Notes use discrete A4 sheets (`595 × 842 pt`) arranged in a `page_grid`; pulling past an edge switches to or creates one adjacent sheet on release. Oversized legacy sheets are preserved non-destructively.
- **Ink & retained rendering** — Pressure-aware pen and highlighter (`perfect_freehand`), palm rejection, stroke/area eraser, lasso selection, undo/redo, 192 pt retained paper tiles (`PaperTiles`), and isolate-offloaded ink JSON codec.
- **Text, math & interactive components** — Markdown text blocks with inline `$…$`, display LaTeX formula blocks (`flutter_math_fork`), live formula editor, declarative `sgline-ui` widgets (`plot`, `slider`, `reveal`, `choice`, `buttons`, `result`), and QuickJS-ng (`sg_js`) sandboxed `sgline-compute` evaluation.
- **AI (BYOK)** — OpenAI-compatible multimodal streaming with API key stored in the platform keystore; supports page/lasso handwriting transcription, whole-note Markdown transcription, and on-paper **Pen Talk** (`笔谈`) with follow-ups ([spec](docs/PEN_TALK.md)).
- **Open files** — Every note is a plain folder: `note.md` (YAML frontmatter + block anchors + Markdown), `ink/page-NNN.ink.json`, `assets/`, and optional `preview.jpg`. Unknown frontmatter keys (including external Starry concept links) are preserved verbatim. See [docs/format.md](docs/format.md).

## Running

Flutter 3.47+ / Dart 3.13+. Set package mirrors if needed, then run:

```bash
cd app
flutter pub get
flutter test
flutter run -d <device>
flutter build apk --profile --target-platform android-arm64 --dart-define=SG_PERF=true
```

To build the host QuickJS shared library (`build/native/sg_js.dll` on Windows) so host sandbox tests execute instead of skipping:

```bat
app\tool\build_js_sandbox_host.cmd
```

Application ID: `app.sgline.notes`.

## Layout

```text
lib/core/       pure Dart: model, file format, vault, AI transport, history, QuickJS FFI
lib/ink/        geometry, input/palm/stylus buttons, ops (eraser/lasso), retained render, SVG
lib/features/   editor (canvas, pen talk, compute, export), library sheet, settings
lib/ui/         theme ("Ink & Vellum"), paper styles, shared components
native/         QuickJS-ng core + sg_js.c sandbox wrapper
test/           codec round-trip, finite A4, retained paper, QuickJS, pen-talk & UI tests
tool/           host QuickJS build script and local gateway probe helpers
```
