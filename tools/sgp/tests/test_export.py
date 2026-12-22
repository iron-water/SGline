import hashlib
import json
import re
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from sgp.export import (  # noqa: E402
    EXPORT_FORMAT,
    SAMPLE_MANIFEST_FORMAT,
    VERIFY_FORMAT,
    export_local,
    export_public,
    history_stats,
    page_stats,
    verify_report,
)
from sgp.format import build_sgp_bytes, read_sgp_bytes  # noqa: E402
from sgp.scene import Page, replay, edit_from_json, page_from_json  # noqa: E402
from sgp.synth import BASE_SEED, PRESET_NAMES, build_preset  # noqa: E402

_CACHE = {}


def preset(name, seed=BASE_SEED):
    key = (name, seed)
    if key not in _CACHE:
        edits = tuple(build_preset(name, seed))
        _CACHE[key] = (edits, replay(edits))
    return _CACHE[key]


class ExportTests(unittest.TestCase):
    def test_public_export_filters_back_temporary_and_history(self):
        for name in PRESET_NAMES:
            edits, page = preset(name)
            doc = export_public(page)
            self.assertEqual(doc["format"], EXPORT_FORMAT)
            self.assertEqual(doc["scope"], "export")
            self.assertEqual(doc["width"], 595.0)
            self.assertEqual(doc["height"], 842.0)
            self.assertEqual(set(doc), {"format", "scope", "width", "height", "items"})
            self.assertEqual(len(doc["items"]), len(page.exportable()), name)
            ids = [i["id"] for i in doc["items"]]
            self.assertEqual(ids, [i.id for i in page.exportable()], name)
            for item in doc["items"]:
                self.assertEqual(item["side"], "FRONT")
                self.assertTrue(item["kept"])
            text = json.dumps(doc, ensure_ascii=False, allow_nan=False)
            self.assertIn('"items"', text)
            self.assertNotIn("edits", doc)
            self.assertNotIn("answers", doc)

    def test_draft_public_export_excludes_back_and_temporary_items(self):
        edits, page = preset("draft")
        doc = export_public(page)
        exported_ids = {i["id"] for i in doc["items"]}
        hidden = {i.id for i in page.items if i.side.name == "BACK" or not i.kept}
        self.assertGreaterEqual(len(hidden), 10)
        self.assertTrue(exported_ids.isdisjoint(hidden))
        # the AI answer in this preset is temporary, so nothing AI-authored is exported
        self.assertTrue(any(i.author.name == "AI" for i in page.items))
        self.assertTrue(all(i["author"] == "USER" for i in doc["items"]))

    def test_item_json_shape_and_color_format(self):
        edits, page = preset("notes")
        doc = export_public(page)
        color_re = re.compile(r"^#[0-9a-f]{8}$")
        kinds = set()
        for item in doc["items"]:
            if item["type"] == "stroke":
                self.assertEqual(
                    set(item),
                    {"type", "id", "box", "author", "side", "qa", "kept", "points", "brush", "started", "line"},
                )
                self.assertRegex(item["brush"]["color"], color_re)
                self.assertIn(item["brush"]["tool"], ("PEN", "HIGHLIGHTER"))
                self.assertGreaterEqual(len(item["points"]), 1)
                pt = item["points"][0]
                self.assertEqual(set(pt), {"x", "y", "pressure", "tilt", "ms"})
                self.assertEqual(pt["ms"], 0)
                self.assertEqual(set(item["box"]), {"left", "top", "right", "bottom"})
            else:
                kinds.add(item["kind"])
                self.assertEqual(
                    set(item),
                    {"type", "id", "kind", "box", "body", "author", "side", "qa", "kept", "seam", "folded", "source"},
                )
        self.assertEqual(kinds, {"text", "formula", "image"})

    def test_local_export_roundtrips_full_history_and_page(self):
        for name in PRESET_NAMES:
            edits, page = preset(name)
            doc = export_local(edits, page)
            self.assertEqual(doc["scope"], "local")
            self.assertEqual(doc["format"], EXPORT_FORMAT)
            self.assertEqual(len(doc["edits"]), len(edits), name)
            self.assertEqual(page_from_json(doc["page"]), page, name)
            roundtripped = tuple(edit_from_json(e) for e in doc["edits"])
            self.assertEqual(roundtripped, edits, name)
            self.assertEqual(doc["page"]["answers"], [json.loads(json.dumps(a)) for a in doc["page"]["answers"]])
            json.dumps(doc, ensure_ascii=False, allow_nan=False)

    def test_stats_and_answers(self):
        edits, page = preset("notes")
        stats = page_stats(page)
        self.assertEqual(stats["items"], len(page.items))
        self.assertEqual(stats["strokes"] + stats["objects"], stats["items"])
        self.assertEqual(stats["points"], sum(len(i.points) for i in page.items if hasattr(i, "points")))
        self.assertEqual(stats["front"] + stats["back"], stats["items"])
        self.assertEqual(stats["kept"] + stats["temporary"], stats["items"])
        self.assertEqual(stats["exportable"], len(page.exportable()))
        self.assertEqual(stats["answers"], 2)
        self.assertEqual(stats["user"] + stats["ai"], stats["items"])
        hist = history_stats(edits)
        self.assertEqual(hist["records"], len(edits))
        self.assertEqual(hist["put_items"], sum(len(e.put) for e in edits))
        self.assertEqual(hist["removed_ids"], sum(len(e.remove) for e in edits))
        self.assertEqual(hist["answers"], sum(1 for e in edits if e.answer is not None))

    def test_verify_report(self):
        edits, page = preset("derivation")
        data = build_sgp_bytes(edits)
        result = read_sgp_bytes(data)
        report = verify_report(file_name="derivation.sgp", data=data, result=result)
        self.assertEqual(report["format"], VERIFY_FORMAT)
        self.assertTrue(report["ok"])
        self.assertEqual(report["status"], "ok")
        self.assertEqual(report["bytes"], len(data))
        self.assertEqual(report["good_bytes"], len(data))
        self.assertEqual(report["tail_bytes"], 0)
        self.assertEqual(report["sha256"], hashlib.sha256(data).hexdigest())
        self.assertEqual(report["frames"], len(edits))
        self.assertEqual(report["scene"], page_stats(page))
        self.assertEqual(report["history"], history_stats(edits))
        self.assertNotIn("tail", report)
        # truncated final frame reports a tail but stays readable
        short = data[:-5]
        short_result = read_sgp_bytes(short)
        report2 = verify_report(file_name="short.sgp", data=short, result=short_result)
        self.assertTrue(report2["ok"])
        self.assertEqual(report2["status"], "tail")
        self.assertEqual(report2["tail_bytes"], len(short) - short_result.good_bytes)
        self.assertEqual(report2["frames"], len(edits) - 1)
        self.assertEqual(report2["tail"]["offset"], short_result.good_bytes)
        self.assertEqual(report2["tail"]["bytes"], short_result.tail_bytes)
        self.assertTrue(report2["tail"]["reason"])
        # signature prefix report
        prefix = b"SGP1\r"
        report3 = verify_report(file_name="p.sgp", data=prefix, result=read_sgp_bytes(prefix))
        self.assertEqual(report3["status"], "signature_prefix")
        self.assertEqual(report3["tail"]["bytes"], 5)


if __name__ == "__main__":
    unittest.main()
