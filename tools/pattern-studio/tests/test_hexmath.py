import sys
import unittest
from pathlib import Path

STUDIO_DIR = Path(__file__).resolve().parents[1]
if str(STUDIO_DIR) not in sys.path:
    sys.path.insert(0, str(STUDIO_DIR))

from core.hexmath import (
    DIRS,
    points_from,
    random_pattern,
    shape_key,
    sig_from_points,
    undirected_edges,
)


class HexMathTests(unittest.TestCase):
    def test_roundtrip_all_dirs(self) -> None:
        for d in DIRS:
            for sig in ("", "w", "qaq", "qaqwawadqa", "deeeeewqaq", "wedwaq"):
                pts = points_from(d, sig)
                got_dir, got_sig = sig_from_points(pts)
                self.assertEqual(got_dir, d)
                self.assertEqual(got_sig, sig)

    def test_shape_key_rotation_and_reversal_invariant(self) -> None:
        base = shape_key("NORTH_EAST", "qaq")
        for d in DIRS:
            self.assertEqual(shape_key(d, "qaq"), base)
        # Tracing the exact same edges in reverse produces "ede" from NORTH_WEST
        self.assertEqual(shape_key("NORTH_WEST", "ede"), base)
        self.assertNotEqual(shape_key("EAST", "waaw"), base)

    def test_duplicate_edge_detection(self) -> None:
        # Triangle then re-traverse edge: 'aa' closes triangle (3 segments) + 'a' overlaps
        pts = points_from("EAST", "aaaw")
        _, dup = undirected_edges(pts)
        self.assertTrue(dup)

        pts_ok = points_from("EAST", "qaq")
        _, dup_ok = undirected_edges(pts_ok)
        self.assertFalse(dup_ok)

    def test_random_pattern_avoids_forbidden(self) -> None:
        forbidden_sigs = {"qaq", "waaw"}
        forbidden_shapes = {shape_key("EAST", "qaq"), shape_key("EAST", "waaw")}
        for _ in range(10):
            pat = random_pattern(
                5,
                forbidden_sigs=forbidden_sigs,
                forbidden_shapes=forbidden_shapes,
                seed=None,
            )
            self.assertIsNotNone(pat)
            self.assertEqual(len(pat["signature"]), 4)
            self.assertNotIn(pat["signature"], forbidden_sigs)
            self.assertNotIn(shape_key(pat["startDir"], pat["signature"]), forbidden_shapes)
            pts = points_from(pat["startDir"], pat["signature"])
            _, dup = undirected_edges(pts)
            self.assertFalse(dup)


if __name__ == "__main__":
    unittest.main()
