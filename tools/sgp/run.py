#!/usr/bin/env python3
"""Run the SGP tool from the repository root without setting PYTHONPATH:

    python tools/sgp/run.py generate
    python tools/sgp/run.py export <page.sgp>
    python tools/sgp/run.py verify <page.sgp>
"""

import sys
from pathlib import Path

_HERE = Path(__file__).resolve().parent
if str(_HERE) not in sys.path:
    sys.path.insert(0, str(_HERE))

from sgp.cli import main  # noqa: E402

if __name__ == "__main__":
    raise SystemExit(main())
