"""Entry point: ``python tools/checks/run.py <command>``.

Adds ``tools/checks`` to ``sys.path`` so the package runs without installing.
"""

from __future__ import annotations

import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from sgpcheck.cli import main  # noqa: E402

if __name__ == "__main__":
    raise SystemExit(main())
