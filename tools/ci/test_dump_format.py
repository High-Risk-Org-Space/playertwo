#!/usr/bin/env python3
"""Synthetic spam case for the visible failure dump: run 50764279066 had 614 lines, 170 of
them periodic snapshots. The formatter must bound that without losing decisions/reasons."""
import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).parent))
from dump_format import clean_section, collapse, meaningful_debug


class DumpFormatTest(unittest.TestCase):
    def test_snapshot_spam_is_omitted_with_count_and_section_bounded(self):
        lines = ["[09:03:34] [Server thread/INFO] (Minecraft) state: pos=12, 15, 58",
                 "[09:03:34] [Server thread/INFO] (Minecraft) block map 3x3 by layer:"]
        for i in range(170):
            lines.append(f"[09:03:{i % 60:02d}] [Server thread/INFO] (playertwo) debug "
                         f"09:03:{i % 60:02d} [Player Two] snapshot pos=12, 15, 58 target=none "
                         f"nav=idle mining={i / 100} health=20.0 inv={{oak_log=1}}")
        lines.append("[09:03:35] [Server thread/INFO] (Minecraft)   t=1 decision/brain goal-start -- ordered goal")
        out = clean_section(lines)
        self.assertLessEqual(len(out), 6, out)
        self.assertTrue(any("block map 3x3" in l for l in out))
        self.assertTrue(any("goal-start" in l for l in out))
        self.assertTrue(any("snapshot lines omitted" in l and "170" in l for l in out))

    def test_repeated_debug_lines_collapse_and_snapshots_excluded(self):
        lines = []
        for i in range(100):
            lines.append(f"[09:00:{i % 60:02d}] [Server thread/INFO] (playertwo) debug "
                         f"09:00:{i % 60:02d} [Player Two] problem: couldn't find oak_log")
            lines.append(f"[09:00:{i % 60:02d}] [Server thread/INFO] (playertwo) debug "
                         f"09:00:{i % 60:02d} [Player Two] snapshot pos=1, 2, 3 nav=idle")
        out, total = meaningful_debug(lines, ("problem:",), limit=40)
        self.assertEqual(total, 100)
        self.assertEqual(len(out), 1, out)
        self.assertIn("[x100]", out[0])

    def test_collapse_keeps_distinct_decisions_in_order(self):
        out = collapse(["goal Build[shelter]", "plan for shelter", "goal Build[shelter]",
                        "step FAILED: Gather[oak_log]"], 20)
        self.assertEqual(len(out), 3, out)
        self.assertIn("[x2]", out[0])
        self.assertIn("step FAILED", out[2])


if __name__ == "__main__":
    unittest.main()
