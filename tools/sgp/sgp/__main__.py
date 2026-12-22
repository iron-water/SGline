"""``python -m sgp`` entry point (run from tools/sgp or with PYTHONPATH)."""

from .cli import main

if __name__ == "__main__":
    raise SystemExit(main())
