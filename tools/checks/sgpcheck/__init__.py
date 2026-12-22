"""Independent SGP v1 checks for SGline (``tools/checks``).

Nothing in this package imports ``tools/sgp``.  The wire decoder in
:mod:`sgpcheck.wire` is written from ``store/FORMAT.md`` alone; agreement
with ``tools/sgp`` is established only through on-disk bytes and a
black-box CLI cross-check (:mod:`sgpcheck.crosscheck`).
"""

__all__ = ["wire", "replay", "checks", "evidence", "stress", "crosscheck", "cli"]
