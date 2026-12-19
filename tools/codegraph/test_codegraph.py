#!/usr/bin/env python3
"""Lightweight unit tests for tools/codegraph/codegraph.py."""

from __future__ import annotations

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

TOOL_PATH = Path(__file__).resolve().parent / "codegraph.py"
sys.path.insert(0, str(TOOL_PATH.parent))

import codegraph  # noqa: E402


class CodeGraphTest(unittest.TestCase):
    def _write(self, root: Path, rel: str, content: str) -> Path:
        p = root / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(content, encoding="utf-8")
        return p

    def _make_sample_repo(self, root: Path) -> None:
        self._write(
            root,
            "core/src/main/java/com/example/core/Planner.java",
            """package com.example.core;

public interface Planner {
    void planStep(String goal);
}
""",
        )
        self._write(
            root,
            "core/src/main/java/com/example/core/SimplePlanner.java",
            """package com.example.core;

public class SimplePlanner implements Planner {
    public SimplePlanner() {
    }

    @Override
    public void planStep(String goal) {
        helper(goal);
    }

    private void helper(String goal) {
    }
}
""",
        )
        self._write(
            root,
            "mc-common/src/main/java/com/example/mc/Runner.java",
            """package com.example.mc;

import com.example.core.Planner;
import com.example.core.SimplePlanner;

public class Runner {
    private final Planner planner = new SimplePlanner();

    public void tick() {
        planner.planStep("mine");
    }
}
""",
        )
        self._write(
            root,
            "tools/helper.py",
            """def compute_score(x, y):
    return x + y


class Scorer:
    def score(self, a):
        return compute_score(a, 1)
""",
        )
        self._write(
            root,
            "tools/app.py",
            """from helper import Scorer

def main():
    s = Scorer()
    return s.score(4)
""",
        )
        self._write(
            root,
            "tools/web/util.js",
            """export function greet(name) {
    return "hi " + name;
}
""",
        )
        self._write(
            root,
            "tools/web/main.mjs",
            """import { greet } from "./util.js";

export function run() {
    return greet("world");
}
""",
        )
        # Ignored directory should not be indexed
        self._write(root, "build/Ignored.java", "class Ignored {}")

    def test_build_incremental_and_removal(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            db = root / ".codegraph" / "index.db"
            self._make_sample_repo(root)

            stats1 = codegraph.build_index(root, db, full=False)
            self.assertEqual(stats1["scanned"], 7)
            self.assertEqual(stats1["parsed"], 7)
            self.assertEqual(stats1["skipped"], 0)
            self.assertEqual(stats1["removed"], 0)
            self.assertTrue(db.exists())

            # Second run with no changes should skip all files without re-parsing
            stats2 = codegraph.build_index(root, db, full=False)
            self.assertEqual(stats2["scanned"], 7)
            self.assertEqual(stats2["parsed"], 0)
            self.assertEqual(stats2["skipped"], 7)

            # Touching mtime without changing content should still avoid re-parsing
            target = root / "tools/helper.py"
            st = target.stat()
            os.utime(target, ns=(st.st_atime_ns, st.st_mtime_ns + 5_000_000_000))
            stats3 = codegraph.build_index(root, db, full=False)
            self.assertEqual(stats3["parsed"], 0)
            self.assertEqual(stats3["skipped"], 7)

            # Modifying content should re-parse only that file
            target.write_text(
                target.read_text(encoding="utf-8") + "\ndef extra():\n    return 42\n",
                encoding="utf-8",
            )
            stats4 = codegraph.build_index(root, db, full=False)
            self.assertEqual(stats4["parsed"], 1)
            self.assertEqual(stats4["skipped"], 6)

            # Deleting a file should prune it from the index
            (root / "tools/web/main.mjs").unlink()
            stats5 = codegraph.build_index(root, db, full=False)
            self.assertEqual(stats5["scanned"], 6)
            self.assertEqual(stats5["removed"], 1)

    def test_symbol_refs_and_deps_queries(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            db = root / ".codegraph" / "index.db"
            self._make_sample_repo(root)
            codegraph.build_index(root, db, full=True)

            conn = codegraph.connect_db(db)
            try:
                # Java symbol lookup
                planner_syms = codegraph.query_symbol(conn, "Planner")
                self.assertEqual(len(planner_syms), 1)
                self.assertEqual(planner_syms[0]["kind"], "interface")
                self.assertEqual(planner_syms[0]["line"], 3)

                plan_step_syms = codegraph.query_symbol(conn, "planStep")
                self.assertTrue(any(s["path"].endswith("SimplePlanner.java") for s in plan_step_syms))

                # Python & JS symbol lookup
                self.assertEqual(codegraph.query_symbol(conn, "compute_score")[0]["kind"], "function")
                self.assertEqual(codegraph.query_symbol(conn, "greet")[0]["kind"], "function")

                # Ignored directory excluded
                self.assertEqual(codegraph.query_symbol(conn, "Ignored"), [])

                # References lookup
                plan_refs = codegraph.query_refs(conn, "planStep")
                self.assertTrue(any(r["path"].endswith("Runner.java") for r in plan_refs))
                greet_refs = codegraph.query_refs(conn, "greet")
                self.assertTrue(any(r["path"].endswith("main.mjs") for r in greet_refs))

                # Java deps & reverse dependents
                runner_deps = codegraph.query_deps(conn, "mc-common/src/main/java/com/example/mc/Runner.java")
                self.assertIsNotNone(runner_deps)
                self.assertIn("core/src/main/java/com/example/core/Planner.java", runner_deps["dependencies"])
                self.assertIn("core/src/main/java/com/example/core/SimplePlanner.java", runner_deps["dependencies"])

                planner_deps = codegraph.query_deps(conn, "Planner.java")
                self.assertIn("mc-common/src/main/java/com/example/mc/Runner.java", planner_deps["dependents"])
                self.assertIn("core/src/main/java/com/example/core/SimplePlanner.java", planner_deps["dependents"])

                # Python deps & reverse dependents
                app_deps = codegraph.query_deps(conn, "tools/app.py")
                self.assertIn("tools/helper.py", app_deps["dependencies"])
                helper_deps = codegraph.query_deps(conn, "tools/helper.py")
                self.assertIn("tools/app.py", helper_deps["dependents"])

                # JS deps & reverse dependents
                main_deps = codegraph.query_deps(conn, "tools/web/main.mjs")
                self.assertIn("tools/web/util.js", main_deps["dependencies"])
                util_deps = codegraph.query_deps(conn, "tools/web/util.js")
                self.assertIn("tools/web/main.mjs", util_deps["dependents"])
            finally:
                conn.close()

    def test_cli_json_end_to_end(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            db = root / ".codegraph" / "index.db"
            self._make_sample_repo(root)

            res = subprocess.run(
                [sys.executable, str(TOOL_PATH), "build", "--root", str(root), "--db", str(db), "--json"],
                check=True,
                capture_output=True,
                text=True,
            )
            payload = json.loads(res.stdout)
            self.assertEqual(payload["totals"]["files"], 7)

            sym_res = subprocess.run(
                [sys.executable, str(TOOL_PATH), "symbol", "Runner", "--root", str(root), "--db", str(db), "--json"],
                check=True,
                capture_output=True,
                text=True,
            )
            syms = json.loads(sym_res.stdout)
            self.assertEqual(syms[0]["kind"], "class")


if __name__ == "__main__":
    unittest.main()
