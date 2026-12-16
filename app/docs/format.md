# SGline — open file format v1

A vault is a plain folder. Every note is a folder containing `note.md` (Markdown with
YAML frontmatter), ink sidecars under `ink/`, and images under `assets/`. Any Markdown
editor can open a note and ignore the block anchors.

## Layout

```
Vault/
  sgline.vault.json          {"v":1,"id":"<uuid>","name":"Math"}
  Algebra/Groups/               ← folder = note
    note.md
    ink/page-001.ink.json
    assets/img-01.png
    preview.jpg                 ← 480px thumbnail of page 1 (optional)
  .sgline/
    index.json                  derived cache, safe to delete
    trash/                      deleted notes (restorable)
    cache/                      rendered PNGs for AI/export (safe to delete)
```

## `note.md`

```markdown
---
sgline_note: 1
id: 0192f3c1-7a2e-7c3d-9f10-2b6c4d8e1a55
title: Group homomorphisms
created: 2026-10-22T09:12:00+08:00
updated: 2026-10-22T10:03:11+08:00
tags: [algebra, groups]
pages:
  - { id: p1, paper: dot, w: 1240, h: 1754, ink: ink/page-001.ink.json }
sgline: { concepts: [gd12, gp06], version: 1 }
---
<!-- wt:b1 math {"page":1,"rect":[112,96,1016,168]} -->
$$\varphi(g_1g_2)=\varphi(g_1)\varphi(g_2)$$
<!-- wt:b2 text {"page":1,"rect":[112,300,1016,420]} -->
A **homomorphism** preserves the operation. See $\ker\varphi$.
```

Rules:

- Frontmatter keys SGline defines: `sgline_note`, `id`, `title`, `created`, `updated`, `tags`,
  `author`, `cover`, `pages`. **Unknown keys are preserved verbatim** on save
  (including external `sgline` concept links managed by Starry).
- A note is a grid of pages (`page_grid` / `pages[]`). `w/h` are the page size
  in points (1/72"); standard pages are A4 (`595 × 842`). Oversized legacy pages
  are preserved non-destructively.
- `pages[].paper` is one of `blank|dot|rule|grid|graph`.
- `pages[].ink` is a vault-relative path; omit for ink-free pages.
- Text outside block anchors (hand-written Markdown) is preserved and is rendered after
  the anchored blocks of the same page, so a note edited externally never loses content.
- Block anchors are HTML comments: `<!-- wt:<blockId> <kind> <json-meta> -->`. `kind` is
  `text`, `math`, or (reserved) `concept`. `json-meta` carries `page` (1-based),
  `rect` = `[x, y, w, h]` in page points, and optional `size` for text font size.
- A math block body is the LaTeX source only (no `$$` delimiters). A text block body is
  Markdown with `$...$` inline math.

### Pen-talk blocks

“笔谈” answers are ordinary text/math blocks; no new block kind is introduced. Extra
anchor keys carry the conversation:

```json
{"page":1,"rect":[48,520,499,64],"role":"assistant","source":"pen-talk",
 "turn":3,"mode":"hint","turnStart":true,"aiModel":"qwen3-vl-plus"}
```

- `role` is `assistant`; `source` is `pen-talk`.
- `turn` groups every text/math block produced by one answer.
- `mode` is `solve|hint|check|explain`; `turnStart` marks the first block of a turn.
- `stopped: true` marks an answer the user stopped mid-stream.
- Readers that do not know these keys still render the Markdown/LaTeX normally. The app
  rebuilds multi-turn context from them after reopening a note.

## `ink/page-NNN.ink.json`

```json
{"v":1,"page":"p1","size":[1240,1754],
 "strokes":[{"id":"s9k2","brush":"pen","color":"#1B1A17","w":3.2,
   "opts":{"thinning":0.65,"streamline":0.5,"smoothing":0.5,"simulatePressure":false},
   "pts":[[112.4,480.2,0.31],[113.1,481.9,0.35]]}]}
```

- Coordinates are page points, rounded to 2 decimals. Pressure is `0..1` at 2 decimals,
  `-1` when unknown. `pts` entries are `[x, y, pressure]`; an optional 4th value is tilt
  in radians.
- `brush` is `pen` or `highlighter`. Highlighter strokes render multiplied and are drawn
  under pen strokes.
- `v` is the sidecar schema version. v1 is described here; readers must reject unknown
  major versions rather than dropping data.
- Strokes are drawn in array order; z-order is array order.

## Atomically writing

Write `path.tmp`, flush, then rename over `path`. Never truncate a note in place. Keep a
`contentHash` (sha-256 of the bytes read) per open note to detect external edits.

## Migration

`sgline_note` (frontmatter) and `v` (ink) are independent integers. A file with a higher
version than the app supports must be opened read-only with a warning.
