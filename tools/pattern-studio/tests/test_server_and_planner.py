import json
import sys
import tempfile
import threading
import unittest
import urllib.request
from http.server import ThreadingHTTPServer
from pathlib import Path

STUDIO_DIR = Path(__file__).resolve().parents[1]
if str(STUDIO_DIR) not in sys.path:
    sys.path.insert(0, str(STUDIO_DIR))

from core.env_config import save_repo_paths
from server import StudioState, make_handler


class ServerAndPlannerTests(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)

        # Repo 1: kt-make + json + active ActionTags
        r1 = self.root / "demo_kt"
        (r1 / "fabric/src/main/resources").mkdir(parents=True)
        (r1 / "fabric/src/main/resources/fabric.mod.json").write_text('{"id": "demo_kt"}', encoding="utf-8")
        (r1 / "common/src/main/kotlin/demo/registry").mkdir(parents=True)
        (r1 / "common/src/main/kotlin/demo/registry/DemoActions.kt").write_text(
            "package demo.registry\n\n"
            "import at.petrak.hexcasting.api.casting.math.HexDir\n\n"
            "object DemoActions {\n"
            '    val FIRST = make("first", HexDir.EAST, "qaq", OpFirst())\n\n'
            "    private fun make(name: String, dir: HexDir, sig: String, action: Any) = Unit\n"
            "}\n",
            encoding="utf-8",
        )
        (r1 / "common/src/main/kotlin/demo/datagen").mkdir(parents=True)
        (r1 / "common/src/main/kotlin/demo/datagen/DemoActionTags.kt").write_text(
            "package demo.datagen\n\n"
            "import demo.registry.DemoActions\n\n"
            "class DemoActionTags {\n"
            "    override fun addTags() {\n"
            "        for (entry in arrayOf(\n"
            "            DemoActions.FIRST,\n"
            "        )) {}\n"
            "    }\n"
            "}\n",
            encoding="utf-8",
        )
        (r1 / "common/src/main/resources/assets/demo_kt/lang").mkdir(parents=True)
        (r1 / "common/src/main/resources/assets/demo_kt/lang/en_us.json").write_text(
            '{\n  "hexcasting.action.demo_kt:first": "First",\n  "demo_kt.page.first": "Desc"\n}\n',
            encoding="utf-8",
        )

        # Repo 2: flatten.json5 + commented ActionTags
        r2 = self.root / "demo_flat"
        (r2 / "fabric/src/main/resources").mkdir(parents=True)
        (r2 / "fabric/src/main/resources/fabric.mod.json").write_text('{"id": "demo_flat"}', encoding="utf-8")
        (r2 / "common/src/main/kotlin/flat/registry").mkdir(parents=True)
        (r2 / "common/src/main/kotlin/flat/registry/FlatActions.kt").write_text(
            "package flat.registry\n"
            "import at.petrak.hexcasting.api.casting.math.HexDir\n"
            "object FlatActions {\n"
            '    val ALPHA = make("alpha", HexDir.NORTH_EAST, "waaw", OpAlpha())\n'
            "    private fun make(n: String, d: HexDir, s: String, a: Any) = Unit\n"
            "}\n",
            encoding="utf-8",
        )
        (r2 / "common/src/main/kotlin/flat/datagen").mkdir(parents=True)
        (r2 / "common/src/main/kotlin/flat/datagen/FlatActionTags.kt").write_text(
            "package flat.datagen\nclass FlatActionTags {\n  override fun addTags() {\n    /* for (entry in arrayOf()) {} */\n  }\n}\n",
            encoding="utf-8",
        )
        (r2 / "common/src/main/resources/assets/demo_flat/lang").mkdir(parents=True)
        (r2 / "common/src/main/resources/assets/demo_flat/lang/en_us.flatten.json5").write_text(
            "{\n  demo_flat: {\n    book: {\n      page: {\n        alpha: \"Alpha desc\",\n      },\n    },\n  },\n  hexcasting: {\n    action: {\n      \"demo_flat:\": {\n        alpha: \"Alpha\",\n      },\n    },\n  },\n}\n",
            encoding="utf-8",
        )

        self.env_path = self.root / ".env"
        save_repo_paths([str(r1), str(r2)], self.env_path)
        self.state = StudioState(self.env_path)
        self.httpd = ThreadingHTTPServer(("127.0.0.1", 0), make_handler(self.state))
        self.port = self.httpd.server_port
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()
        self.tmp.cleanup()

    def _req(self, path: str, body: dict | None = None) -> dict:
        url = f"http://127.0.0.1:{self.port}{path}"
        data = None if body is None else json.dumps(body).encode("utf-8")
        req = urllib.request.Request(
            url,
            data=data,
            headers={"Content-Type": "application/json"} if data else {},
            method="GET" if data is None else "POST",
        )
        with urllib.request.urlopen(req, timeout=5) as resp:
            return json.loads(resp.read().decode("utf-8"))

    def test_end_to_end_check_preview_and_apply(self) -> None:
        projs = self._req("/api/projects")
        self.assertEqual(len(projs["profiles"]), 2)

        pats = self._req("/api/patterns")
        self.assertEqual(pats["count"], 2)

        # Exact conflict across repos
        chk = self._req("/api/check", {"startDir": "WEST", "signature": "waaw", "isGreatSpell": False})
        self.assertFalse(chk["valid"])
        self.assertTrue(any(c["kind"] == "exact" for c in chk["conflicts"]))

        # Shape conflict warning vs error for great spell
        chk_warn = self._req("/api/check", {"startDir": "NORTH_WEST", "signature": "ede", "isGreatSpell": False})
        self.assertTrue(chk_warn["valid"])
        self.assertEqual(len(chk_warn["warnings"]), 1)

        chk_err = self._req("/api/check", {"startDir": "NORTH_WEST", "signature": "ede", "isGreatSpell": True})
        self.assertFalse(chk_err["valid"])

        # Random avoids existing
        rnd = self._req("/api/random", {"segments": 5, "avoidShape": True})
        self.assertTrue(rnd["check"]["valid"])

        # Preview & apply to demo_kt (including great spell tag)
        payload = {
            "projectId": "demo_kt",
            "id": "second",
            "startDir": rnd["startDir"],
            "signature": rnd["signature"],
            "opExpr": "OpSecond()",
            "opImport": "demo.actions.OpSecond",
            "isGreatSpell": True,
            "langs": {"en_us": {"name": "Second Spell", "page": "Second desc."}},
        }
        prev = self._req("/api/preview", payload)
        self.assertEqual(len(prev["changes"]), 3)
        hashes = {c["relPath"]: c["beforeHash"] for c in prev["changes"]}

        applied = self._req("/api/apply", {**payload, "expectedHashes": hashes})
        self.assertTrue(applied["ok"])
        self.assertEqual(len(applied["written"]), 3)

        lang_after = json.loads(
            (self.root / "demo_kt/common/src/main/resources/assets/demo_kt/lang/en_us.json").read_text("utf-8")
        )
        self.assertEqual(lang_after["hexcasting.action.demo_kt:second"], "Second Spell")
        self.assertEqual(lang_after["demo_kt.page.second"], "Second desc.")

        # Preview on demo_flat with great spell produces snippet instead of modifying commented ActionTags
        prev_flat = self._req(
            "/api/preview",
            {
                "projectId": "demo_flat",
                "id": "sub/gamma",
                "startDir": "EAST",
                "signature": "qeweq",
                "opExpr": "OpGamma()",
                "isGreatSpell": True,
                "langs": {"en_us": {"name": "Gamma", "page": "Gamma desc."}},
            },
        )
        self.assertEqual(len(prev_flat["changes"]), 2)
        self.assertEqual(len(prev_flat["snippets"]), 1)

        # Bootstrap + edit existing pattern (including self-conflict exclusion & removing great spell tag)
        boot = self._req("/api/bootstrap")
        self.assertEqual(boot["count"], 3)
        sec_pat = next(p for p in boot["patterns"] if p["fullId"] == "demo_kt:second")
        self.assertTrue(sec_pat["isGreatSpell"])
        self.assertTrue(sec_pat["editable"])
        self.assertEqual(sec_pat["langs"]["en_us"]["name"], "Second Spell")

        edit_payload = {
            "mode": "edit",
            "originalId": "second",
            "projectId": "demo_kt",
            "id": "second",
            "constName": sec_pat["constName"],
            "startDir": "SOUTH_EAST",
            "signature": sec_pat["signature"],  # same sig as before; must NOT self-conflict!
            "opExpr": "OpSecondV2()",
            "isGreatSpell": False,
            "langs": {"en_us": {"name": "Second Spell Renamed", "page": "Updated desc."}},
        }
        edit_prev = self._req("/api/preview", edit_payload)
        self.assertEqual(len(edit_prev["changes"]), 3)  # actions, en_us.json, DemoActionTags.kt
        edit_hashes = {c["relPath"]: c["beforeHash"] for c in edit_prev["changes"]}
        edit_applied = self._req("/api/apply", {**edit_payload, "expectedHashes": edit_hashes})
        self.assertTrue(edit_applied["ok"])

        boot_after = self._req("/api/bootstrap")
        sec_after = next(p for p in boot_after["patterns"] if p["fullId"] == "demo_kt:second")
        self.assertEqual(sec_after["startDir"], "SOUTH_EAST")
        self.assertEqual(sec_after["opExpr"], "OpSecondV2()")
        self.assertFalse(sec_after["isGreatSpell"])
        self.assertEqual(sec_after["displayName"], "Second Spell Renamed")

        # Repo add / remove / discover APIs
        extra = self.root / "demo_extra"
        (extra / "fabric/src/main/resources").mkdir(parents=True)
        (extra / "fabric/src/main/resources/fabric.mod.json").write_text('{"id": "demo_extra"}', encoding="utf-8")
        (extra / "common/src/main/kotlin/extra").mkdir(parents=True)
        (extra / "common/src/main/kotlin/extra/ExtraActions.kt").write_text(
            'package extra\nobject ExtraActions {\n  val X = make("x", HexDir.EAST, "q", OpX())\n}\n',
            encoding="utf-8",
        )
        disc = self._req("/api/discover-repos")
        self.assertTrue(any(c["modid"] == "demo_extra" for c in disc["candidates"]))
        added = self._req("/api/add-repo", {"path": str(extra)})
        self.assertEqual(len(added["profiles"]), 3)
        self.assertEqual(added["count"], 4)
        removed = self._req("/api/remove-repo", {"path": str(extra)})
        self.assertEqual(len(removed["profiles"]), 2)
        self.assertEqual(removed["count"], 3)


if __name__ == "__main__":
    unittest.main()
