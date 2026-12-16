"""Delete two blocks that the two-dock redesign made obsolete.

The pen-talk status bar and the live-mode toggle are gone: the AI is summoned
by the lasso (semi-auto) or by a handwritten "??" (auto), so there is no toggle
and no persistent status strip. Removing them by marker keeps the edit reviewable
instead of hand-deleting ~300 lines.

Run once:
    python app/tool/strip_pen_talk_bar.py
"""

import os

TARGET = os.path.join(
    os.path.dirname(__file__), "..", "lib", "features", "editor", "editor_screen.dart"
)
TARGET = os.path.abspath(TARGET)

# (start marker, end marker) — the slice [start, end) is removed.
BLOCKS = [
    (
        "  Future<void> _togglePenTalk() async {",
        "  void _onLiveStroke(InkStroke stroke) {",
    ),
    (
        "/// Floating pen-talk status and controls.",
        "class _PenTalkOverlay extends StatelessWidget {",
    ),
]


def main():
    text = open(TARGET, encoding="utf-8").read()
    removed = 0
    for start_marker, end_marker in BLOCKS:
        start = text.find(start_marker)
        if start < 0:
            print(f"start not found: {start_marker[:40]}")
            continue
        end = text.find(end_marker, start)
        if end < 0:
            print(f"end not found for: {start_marker[:40]}")
            continue
        removed += end - start
        text = text[:start] + text[end:]
    open(TARGET, "w", encoding="utf-8").write(text)
    print(f"removed {removed} characters")


if __name__ == "__main__":
    main()
