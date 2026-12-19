#!/usr/bin/env python3
"""Lightweight, zero-daemon CodeGraph indexer and CLI query tool.

Uses only the Python standard library and stores the index in a single SQLite
database (default: `.codegraph/index.db`). Designed to be gentle on disk I/O
via incremental mtime/size/SHA-256 checks.
"""

from __future__ import annotations

import argparse
import ast
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3
import sys
import time
from typing import Dict, Iterable, List, Optional, Sequence, Tuple

SCHEMA_VERSION = "1"
DEFAULT_DB_REL = Path(".codegraph") / "index.db"

IGNORE_DIRS = {
    ".git",
    ".gradle",
    ".idea",
    ".stonecutter",
    ".codegraph",
    "__pycache__",
    "node_modules",
    "build",
    "dist",
    "out",
    "run",
    "logs",
    "kaggle",
    ".venv",
    "venv",
}

EXT_LANG = {
    ".java": "java",
    ".kt": "kotlin",
    ".kts": "kotlin",
    ".py": "python",
    ".js": "javascript",
    ".mjs": "javascript",
    ".cjs": "javascript",
}

JAVA_KEYWORDS = {
    "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char",
    "class", "const", "continue", "default", "do", "double", "else", "enum",
    "extends", "false", "final", "finally", "float", "for", "goto", "if",
    "implements", "import", "instanceof", "int", "interface", "long", "native",
    "new", "null", "package", "private", "protected", "public", "record",
    "return", "sealed", "short", "static", "strictfp", "super", "switch",
    "synchronized", "this", "throw", "throws", "transient", "true", "try",
    "var", "void", "volatile", "while", "yield", "permits", "non-sealed",
    "override", "fun", "val", "object", "companion", "data", "internal",
    "open", "when", "in", "is", "as", "out", "lateinit", "suspend", "inline",
    "reified", "crossinline", "noinline", "init", "constructor", "by", "it",
}

JS_KEYWORDS = {
    "async", "await", "break", "case", "catch", "class", "const", "continue",
    "debugger", "default", "delete", "do", "else", "export", "extends", "false",
    "finally", "for", "from", "function", "get", "if", "import", "in",
    "instanceof", "let", "new", "null", "of", "return", "set", "static",
    "super", "switch", "this", "throw", "true", "try", "typeof", "undefined",
    "var", "void", "while", "with", "yield",
}

JAVA_MODIFIERS = {
    "public", "protected", "private", "static", "final", "abstract", "native",
    "synchronized", "transient", "volatile", "strictfp", "default", "sealed",
    "non-sealed", "open", "internal", "override", "suspend", "inline", "data",
    "companion", "operator", "infix", "tailrec", "external", "expect", "actual",
}

SCHEMA_SQL = """
CREATE TABLE IF NOT EXISTS meta (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS files (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    path TEXT NOT NULL UNIQUE,
    lang TEXT NOT NULL,
    package TEXT,
    mtime_ns INTEGER NOT NULL,
    size INTEGER NOT NULL,
    sha256 TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS symbols (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    file_id INTEGER NOT NULL REFERENCES files(id) ON DELETE CASCADE,
    name TEXT NOT NULL,
    qualname TEXT NOT NULL,
    kind TEXT NOT NULL,
    line INTEGER NOT NULL,
    signature TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS imports (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    file_id INTEGER NOT NULL REFERENCES files(id) ON DELETE CASCADE,
    target TEXT NOT NULL,
    alias TEXT,
    line INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS refs (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    file_id INTEGER NOT NULL REFERENCES files(id) ON DELETE CASCADE,
    symbol_name TEXT NOT NULL,
    line INTEGER NOT NULL,
    kind TEXT NOT NULL,
    context TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_symbols_name ON symbols(name);
CREATE INDEX IF NOT EXISTS idx_symbols_file ON symbols(file_id);
CREATE INDEX IF NOT EXISTS idx_imports_file ON imports(file_id);
CREATE INDEX IF NOT EXISTS idx_imports_target ON imports(target);
CREATE INDEX IF NOT EXISTS idx_refs_name ON refs(symbol_name);
CREATE INDEX IF NOT EXISTS idx_refs_file ON refs(file_id);
"""


def find_repo_root(start: Path) -> Path:
    cur = start.resolve()
    for parent in (cur, *cur.parents):
        if (parent / ".git").exists():
            return parent
    return cur


def connect_db(db_path: Path) -> sqlite3.Connection:
    db_path.parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(str(db_path))
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA foreign_keys = ON")
    conn.execute("PRAGMA journal_mode = WAL")
    conn.execute("PRAGMA synchronous = NORMAL")
    conn.executescript(SCHEMA_SQL)
    row = conn.execute("SELECT value FROM meta WHERE key = 'schema_version'").fetchone()
    if row is None:
        conn.execute(
            "INSERT INTO meta(key, value) VALUES ('schema_version', ?)",
            (SCHEMA_VERSION,),
        )
    elif row["value"] != SCHEMA_VERSION:
        conn.executescript(
            """
            DELETE FROM refs;
            DELETE FROM imports;
            DELETE FROM symbols;
            DELETE FROM files;
            """
        )
        conn.execute(
            "UPDATE meta SET value = ? WHERE key = 'schema_version'",
            (SCHEMA_VERSION,),
        )
    return conn


def iter_source_files(root: Path) -> Iterable[Path]:
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = sorted(
            d for d in dirnames if d not in IGNORE_DIRS and not d.startswith(".gradle")
        )
        base = Path(dirpath)
        for fname in sorted(filenames):
            ext = Path(fname).suffix.lower()
            if ext in EXT_LANG:
                yield base / fname


def strip_comments_and_strings(text: str, *, allow_hash: bool = False, allow_backtick: bool = False) -> str:
    """Replace comments and string/char literals with spaces while preserving newlines."""
    out: List[str] = []
    i = 0
    n = len(text)
    while i < n:
        ch = text[i]
        nxt = text[i + 1] if i + 1 < n else ""

        if ch == "/" and nxt == "/":
            out.append("  ")
            i += 2
            while i < n and text[i] != "\n":
                out.append(" ")
                i += 1
        elif ch == "/" and nxt == "*":
            out.append("  ")
            i += 2
            while i < n:
                if text[i] == "*" and i + 1 < n and text[i + 1] == "/":
                    out.append("  ")
                    i += 2
                    break
                out.append("\n" if text[i] == "\n" else " ")
                i += 1
        elif allow_hash and ch == "#":
            out.append(" ")
            i += 1
            while i < n and text[i] != "\n":
                out.append(" ")
                i += 1
        elif ch in ('"', "'") or (allow_backtick and ch == "`"):
            quote = ch
            # Triple-quoted string (Kotlin)
            if quote == '"' and text[i : i + 3] == '"""':
                out.append("   ")
                i += 3
                while i < n:
                    if text[i : i + 3] == '"""':
                        out.append("   ")
                        i += 3
                        break
                    out.append("\n" if text[i] == "\n" else " ")
                    i += 1
            else:
                out.append(" ")
                i += 1
                while i < n:
                    c = text[i]
                    if c == "\\":
                        out.append(" ")
                        if i + 1 < n:
                            out.append("\n" if text[i + 1] == "\n" else " ")
                            i += 2
                        else:
                            i += 1
                        continue
                    if c == quote:
                        out.append(" ")
                        i += 1
                        break
                    out.append("\n" if c == "\n" else " ")
                    i += 1
        else:
            out.append(ch)
            i += 1
    return "".join(out)


def compact_snippet(raw_line: str, limit: int = 120) -> str:
    s = " ".join(raw_line.strip().split())
    if len(s) > limit:
        return s[: limit - 3] + "..."
    return s


def _line_number_at(text: str, offset: int) -> int:
    return text.count("\n", 0, offset) + 1


def parse_python(text: str) -> Tuple[Optional[str], List[Tuple], List[Tuple], List[Tuple]]:
    raw_lines = text.splitlines()
    symbols: List[Tuple] = []
    imports: List[Tuple] = []
    refs: List[Tuple] = []
    seen_refs = set()

    try:
        tree = ast.parse(text)
    except SyntaxError:
        return None, symbols, imports, refs

    class Visitor(ast.NodeVisitor):
        def __init__(self) -> None:
            self.scope: List[str] = []

        def _qual(self, name: str) -> str:
            return ".".join([*self.scope, name]) if self.scope else name

        def _line_ctx(self, lineno: int) -> str:
            if 1 <= lineno <= len(raw_lines):
                return compact_snippet(raw_lines[lineno - 1])
            return ""

        def _add_ref(self, name: str, lineno: int, kind: str) -> None:
            key = (lineno, name)
            if key in seen_refs:
                return
            seen_refs.add(key)
            refs.append((name, lineno, kind, self._line_ctx(lineno)))

        def visit_ClassDef(self, node: ast.ClassDef) -> None:
            bases = [ast.unparse(b) for b in node.bases] if node.bases else []
            sig = f"class {node.name}({', '.join(bases)})" if bases else f"class {node.name}"
            symbols.append((node.name, self._qual(node.name), "class", node.lineno, compact_snippet(sig)))
            self.scope.append(node.name)
            self.generic_visit(node)
            self.scope.pop()

        def _visit_func(self, node: ast.AST, name: str, args: ast.arguments, is_async: bool) -> None:
            kind = "method" if self.scope else "function"
            prefix = "async def " if is_async else "def "
            try:
                arg_str = ast.unparse(args)
            except Exception:
                arg_str = "..."
            sig = f"{prefix}{name}({arg_str})"
            symbols.append((name, self._qual(name), kind, node.lineno, compact_snippet(sig)))
            self.scope.append(name)
            self.generic_visit(node)
            self.scope.pop()

        def visit_FunctionDef(self, node: ast.FunctionDef) -> None:
            self._visit_func(node, node.name, node.args, is_async=False)

        def visit_AsyncFunctionDef(self, node: ast.AsyncFunctionDef) -> None:
            self._visit_func(node, node.name, node.args, is_async=True)

        def visit_Import(self, node: ast.Import) -> None:
            for alias in node.names:
                imports.append((alias.name, alias.asname, node.lineno))

        def visit_ImportFrom(self, node: ast.ImportFrom) -> None:
            dots = "." * (node.level or 0)
            mod = f"{dots}{node.module or ''}"
            for alias in node.names:
                if alias.name == "*":
                    target = f"{mod}.*" if mod and not mod.endswith(".") else f"{mod}*"
                elif mod and not mod.endswith("."):
                    target = f"{mod}.{alias.name}"
                else:
                    target = f"{mod}{alias.name}"
                imports.append((target, alias.asname, node.lineno))

        def visit_Call(self, node: ast.Call) -> None:
            if isinstance(node.func, ast.Name):
                self._add_ref(node.func.id, node.lineno, "call")
            elif isinstance(node.func, ast.Attribute):
                self._add_ref(node.func.attr, node.lineno, "call")
            self.generic_visit(node)

        def visit_Name(self, node: ast.Name) -> None:
            if isinstance(node.ctx, ast.Load) and len(node.id) >= 2:
                self._add_ref(node.id, node.lineno, "ref")

    Visitor().visit(tree)
    return None, symbols, imports, refs


_JAVA_PKG_RE = re.compile(r"\bpackage\s+([A-Za-z_][\w.]*)\s*;?")
_JAVA_IMPORT_RE = re.compile(
    r"\bimport\s+(?:static\s+)?([A-Za-z_][\w.*]*)(?:\s+as\s+([A-Za-z_]\w*))?\s*;?"
)
_JAVA_TYPE_RE = re.compile(
    r"\b(?:@interface|interface|class|enum|record|object)\s+([A-Za-z_]\w*)"
)
_JAVA_METHOD_RE = re.compile(
    r"^\s*(?:@[A-Za-z_]\w*(?:\([^)]*\))?\s+)*"
    r"(?:(?:public|protected|private|static|final|abstract|synchronized|native|default|strictfp|override|open|internal|suspend|inline|operator|infix|tailrec|external|expect|actual)\s+)*"
    r"(?:<[^>]+>\s+)?"
    r"(?:([A-Za-z_][\w.<>,\[\]\s?]*?)\s+)?"
    r"([A-Za-z_]\w*)\s*\(([^;{]*)\)\s*(?:throws\s+[^{;]+)?\s*\{"
)
_KT_FUN_RE = re.compile(r"\bfun\s+(?:<[^>]+>\s+)?(?:[A-Za-z_][\w.<>,?\s]*\.)?([A-Za-z_]\w*)\s*\(")
_CALL_RE = re.compile(r"(?:\b([A-Za-z_]\w*)\s*\(|\:\:\s*([A-Za-z_]\w*))")
_TYPE_REF_RE = re.compile(r"\b([A-Z][A-Za-z0-9_]+)\b")


def parse_java_or_kotlin(text: str, lang: str) -> Tuple[Optional[str], List[Tuple], List[Tuple], List[Tuple]]:
    clean = strip_comments_and_strings(text)
    raw_lines = text.splitlines()
    clean_lines = clean.splitlines()

    package: Optional[str] = None
    symbols: List[Tuple] = []
    imports: List[Tuple] = []
    refs: List[Tuple] = []
    seen_refs = set()
    seen_syms = set()

    pkg_m = _JAVA_PKG_RE.search(clean)
    if pkg_m:
        package = pkg_m.group(1)

    for m in _JAVA_IMPORT_RE.finditer(clean):
        lineno = _line_number_at(clean, m.start())
        imports.append((m.group(1), m.group(2), lineno))

    # Walk lines tracking enclosing type scope via brace depth
    scope_stack: List[Tuple[str, int]] = []  # (name, open_depth)
    depth = 0

    for idx, cline in enumerate(clean_lines):
        lineno = idx + 1
        rline = raw_lines[idx] if idx < len(raw_lines) else cline
        stripped = cline.strip()

        if stripped and not stripped.startswith("package ") and not stripped.startswith("import "):
            type_m = _JAVA_TYPE_RE.search(cline)
            if type_m:
                name = type_m.group(1)
                kw_m = re.search(r"\b(@interface|interface|class|enum|record|object)\s+" + re.escape(name), cline)
                kind = kw_m.group(1) if kw_m else "class"
                if kind == "@interface":
                    kind = "annotation"
                parent = scope_stack[-1][0] if scope_stack else None
                qual = f"{parent}.{name}" if parent else (f"{package}.{name}" if package else name)
                if (name, lineno) not in seen_syms:
                    seen_syms.add((name, lineno))
                    sig = compact_snippet(rline.rstrip("{").strip())
                    symbols.append((name, qual, kind, lineno, sig))
                # Push only if opening brace is on this or next lines; approximate with current depth + 1
                if "{" in cline:
                    scope_stack.append((qual, depth + 1))
                elif idx + 1 < len(clean_lines) and "{" in clean_lines[idx + 1]:
                    scope_stack.append((qual, depth + 1))
            elif lang == "kotlin" and _KT_FUN_RE.search(cline):
                fm = _KT_FUN_RE.search(cline)
                if fm:
                    name = fm.group(1)
                    parent = scope_stack[-1][0] if scope_stack else None
                    qual = f"{parent}.{name}" if parent else (f"{package}.{name}" if package else name)
                    kind = "method" if parent else "function"
                    if (name, lineno) not in seen_syms:
                        seen_syms.add((name, lineno))
                        symbols.append((name, qual, kind, lineno, compact_snippet(rline.rstrip("{").strip())))
            else:
                mm = _JAVA_METHOD_RE.match(cline)
                if mm:
                    ret_part = (mm.group(1) or "").strip()
                    name = mm.group(2)
                    if name not in JAVA_KEYWORDS and name not in JAVA_MODIFIERS:
                        parent = scope_stack[-1][0] if scope_stack else None
                        parent_simple = parent.rsplit(".", 1)[-1] if parent else None
                        if not ret_part and parent_simple and name == parent_simple:
                            kind = "constructor"
                        elif ret_part and ret_part.split()[-1] in JAVA_KEYWORDS and ret_part.split()[-1] not in ("void", "int", "long", "double", "float", "boolean", "byte", "short", "char", "var"):
                            kind = ""
                        else:
                            kind = "method"
                        if kind:
                            qual = f"{parent}.{name}" if parent else (f"{package}.{name}" if package else name)
                            if (name, lineno) not in seen_syms:
                                seen_syms.add((name, lineno))
                                symbols.append((name, qual, kind, lineno, compact_snippet(rline.rstrip("{").strip())))

            # Extract references from non-import/package lines
            ctx = compact_snippet(rline)
            for cm in _CALL_RE.finditer(cline):
                sym = cm.group(1) or cm.group(2)
                if sym and sym not in JAVA_KEYWORDS:
                    key = (lineno, sym)
                    if key not in seen_refs:
                        seen_refs.add(key)
                        refs.append((sym, lineno, "call", ctx))
            for tm in _TYPE_REF_RE.finditer(cline):
                sym = tm.group(1)
                if sym not in JAVA_KEYWORDS:
                    key = (lineno, sym)
                    if key not in seen_refs:
                        seen_refs.add(key)
                        refs.append((sym, lineno, "type", ctx))

        # Update brace depth and pop closed scopes
        depth += cline.count("{") - cline.count("}")
        if depth < 0:
            depth = 0
        while scope_stack and depth < scope_stack[-1][1]:
            scope_stack.pop()

    return package, symbols, imports, refs


_JS_IMPORT_FROM_RE = re.compile(r"""\b(?:import|export)\s+(?:[^'"]*?\s+from\s+)?['"]([^'"]+)['"]""")
_JS_REQUIRE_RE = re.compile(r"""\brequire\(\s*['"]([^'"]+)['"]\s*\)""")
_JS_CLASS_RE = re.compile(r"\bclass\s+([A-Za-z_$][\w$]*)")
_JS_FUNC_RE = re.compile(r"\b(?:async\s+)?function\s*\*?\s*([A-Za-z_$][\w$]*)\s*\(")
_JS_ARROW_RE = re.compile(
    r"\b(?:const|let|var)\s+([A-Za-z_$][\w$]*)\s*=\s*(?:async\s*)?(?:\([^)]*\)|[A-Za-z_$][\w$]*)\s*=>"
)
_JS_METHOD_RE = re.compile(
    r"^\s*(?:(?:static|async|get|set)\s+)*([A-Za-z_$][\w$]*)\s*\([^)]*\)\s*\{"
)


def parse_javascript(text: str) -> Tuple[Optional[str], List[Tuple], List[Tuple], List[Tuple]]:
    clean = strip_comments_and_strings(text, allow_backtick=True)
    raw_lines = text.splitlines()
    clean_lines = clean.splitlines()

    symbols: List[Tuple] = []
    imports: List[Tuple] = []
    refs: List[Tuple] = []
    seen_refs = set()
    seen_syms = set()

    # Imports need original text because strip_comments_and_strings blanks quoted strings
    text_no_comments = _strip_comments_only(text)
    for m in _JS_IMPORT_FROM_RE.finditer(text_no_comments):
        lineno = _line_number_at(text_no_comments, m.start())
        imports.append((m.group(1), None, lineno))
    for m in _JS_REQUIRE_RE.finditer(text_no_comments):
        lineno = _line_number_at(text_no_comments, m.start())
        imports.append((m.group(1), None, lineno))

    scope_stack: List[Tuple[str, int]] = []
    depth = 0
    for idx, cline in enumerate(clean_lines):
        lineno = idx + 1
        rline = raw_lines[idx] if idx < len(raw_lines) else cline
        stripped = cline.strip()
        if not stripped:
            continue

        cm = _JS_CLASS_RE.search(cline)
        if cm:
            name = cm.group(1)
            qual = f"{scope_stack[-1][0]}.{name}" if scope_stack else name
            if (name, lineno) not in seen_syms:
                seen_syms.add((name, lineno))
                symbols.append((name, qual, "class", lineno, compact_snippet(rline.rstrip("{").strip())))
            if "{" in cline:
                scope_stack.append((qual, depth + 1))
        else:
            fm = _JS_FUNC_RE.search(cline) or _JS_ARROW_RE.search(cline)
            if fm:
                name = fm.group(1)
                parent = scope_stack[-1][0] if scope_stack else None
                qual = f"{parent}.{name}" if parent else name
                kind = "method" if parent else "function"
                if (name, lineno) not in seen_syms:
                    seen_syms.add((name, lineno))
                    symbols.append((name, qual, kind, lineno, compact_snippet(rline.rstrip("{").strip())))
            elif scope_stack:
                mm = _JS_METHOD_RE.match(cline)
                if mm and mm.group(1) not in JS_KEYWORDS:
                    name = mm.group(1)
                    qual = f"{scope_stack[-1][0]}.{name}"
                    if (name, lineno) not in seen_syms:
                        seen_syms.add((name, lineno))
                        symbols.append((name, qual, "method", lineno, compact_snippet(rline.rstrip("{").strip())))

        ctx = compact_snippet(rline)
        for call_m in re.finditer(r"\b([A-Za-z_$][\w$]*)\s*\(", cline):
            sym = call_m.group(1)
            if sym not in JS_KEYWORDS:
                key = (lineno, sym)
                if key not in seen_refs:
                    seen_refs.add(key)
                    refs.append((sym, lineno, "call", ctx))

        depth += cline.count("{") - cline.count("}")
        if depth < 0:
            depth = 0
        while scope_stack and depth < scope_stack[-1][1]:
            scope_stack.pop()

    return None, symbols, imports, refs


def _strip_comments_only(text: str) -> str:
    out: List[str] = []
    i = 0
    n = len(text)
    while i < n:
        ch = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if ch == "/" and nxt == "/":
            out.append("  ")
            i += 2
            while i < n and text[i] != "\n":
                out.append(" ")
                i += 1
        elif ch == "/" and nxt == "*":
            out.append("  ")
            i += 2
            while i < n:
                if text[i] == "*" and i + 1 < n and text[i + 1] == "/":
                    out.append("  ")
                    i += 2
                    break
                out.append("\n" if text[i] == "\n" else " ")
                i += 1
        else:
            out.append(ch)
            i += 1
    return "".join(out)


def parse_file(path: Path, lang: str) -> Tuple[Optional[str], List[Tuple], List[Tuple], List[Tuple]]:
    text = path.read_text(encoding="utf-8", errors="replace")
    if lang == "python":
        return parse_python(text)
    if lang in ("java", "kotlin"):
        return parse_java_or_kotlin(text, lang)
    if lang == "javascript":
        return parse_javascript(text)
    return None, [], [], []


def build_index(root: Path, db_path: Path, full: bool = False) -> Dict[str, object]:
    t0 = time.perf_counter()
    conn = connect_db(db_path)

    if full:
        conn.executescript("DELETE FROM refs; DELETE FROM imports; DELETE FROM symbols; DELETE FROM files;")

    existing = {
        row["path"]: (row["id"], row["mtime_ns"], row["size"], row["sha256"])
        for row in conn.execute("SELECT id, path, mtime_ns, size, sha256 FROM files")
    }

    seen_paths = set()
    scanned = 0
    parsed = 0
    skipped = 0
    touched_meta = 0
    removed = 0

    with conn:
        for file_path in iter_source_files(root):
            scanned += 1
            rel = file_path.relative_to(root).as_posix()
            seen_paths.add(rel)
            lang = EXT_LANG[file_path.suffix.lower()]
            st = file_path.stat()
            mtime_ns = st.st_mtime_ns
            size = st.st_size

            prev = existing.get(rel)
            if prev is not None and prev[1] == mtime_ns and prev[2] == size:
                skipped += 1
                continue

            raw_bytes = file_path.read_bytes()
            sha256 = hashlib.sha256(raw_bytes).hexdigest()

            if prev is not None and prev[3] == sha256:
                conn.execute(
                    "UPDATE files SET mtime_ns = ?, size = ? WHERE id = ?",
                    (mtime_ns, size, prev[0]),
                )
                skipped += 1
                touched_meta += 1
                continue

            text = raw_bytes.decode("utf-8", errors="replace")
            if lang == "python":
                package, symbols, imports, refs = parse_python(text)
            elif lang in ("java", "kotlin"):
                package, symbols, imports, refs = parse_java_or_kotlin(text, lang)
            else:
                package, symbols, imports, refs = parse_javascript(text)

            if prev is not None:
                file_id = prev[0]
                conn.execute("DELETE FROM symbols WHERE file_id = ?", (file_id,))
                conn.execute("DELETE FROM imports WHERE file_id = ?", (file_id,))
                conn.execute("DELETE FROM refs WHERE file_id = ?", (file_id,))
                conn.execute(
                    "UPDATE files SET lang = ?, package = ?, mtime_ns = ?, size = ?, sha256 = ? WHERE id = ?",
                    (lang, package, mtime_ns, size, sha256, file_id),
                )
            else:
                cur = conn.execute(
                    "INSERT INTO files(path, lang, package, mtime_ns, size, sha256) VALUES (?, ?, ?, ?, ?, ?)",
                    (rel, lang, package, mtime_ns, size, sha256),
                )
                file_id = cur.lastrowid

            if symbols:
                conn.executemany(
                    "INSERT INTO symbols(file_id, name, qualname, kind, line, signature) VALUES (?, ?, ?, ?, ?, ?)",
                    [(file_id, *s) for s in symbols],
                )
            if imports:
                conn.executemany(
                    "INSERT INTO imports(file_id, target, alias, line) VALUES (?, ?, ?, ?)",
                    [(file_id, *imp) for imp in imports],
                )
            if refs:
                conn.executemany(
                    "INSERT INTO refs(file_id, symbol_name, line, kind, context) VALUES (?, ?, ?, ?, ?)",
                    [(file_id, *r) for r in refs],
                )
            parsed += 1

        stale = [p for p in existing if p not in seen_paths]
        if stale:
            conn.executemany("DELETE FROM files WHERE path = ?", [(p,) for p in stale])
            removed = len(stale)

    totals = {
        "files": conn.execute("SELECT COUNT(*) FROM files").fetchone()[0],
        "symbols": conn.execute("SELECT COUNT(*) FROM symbols").fetchone()[0],
        "imports": conn.execute("SELECT COUNT(*) FROM imports").fetchone()[0],
        "refs": conn.execute("SELECT COUNT(*) FROM refs").fetchone()[0],
    }
    conn.close()

    elapsed_ms = round((time.perf_counter() - t0) * 1000.0, 2)
    db_bytes = db_path.stat().st_size if db_path.exists() else 0

    return {
        "db": str(db_path),
        "db_bytes": db_bytes,
        "elapsed_ms": elapsed_ms,
        "scanned": scanned,
        "parsed": parsed,
        "skipped": skipped,
        "removed": removed,
        "totals": totals,
    }


def query_symbol(
    conn: sqlite3.Connection, name: str, kind: Optional[str] = None, limit: int = 50
) -> List[Dict[str, object]]:
    params: List[object] = [name]
    where = "s.name = ?"
    if kind:
        where += " AND s.kind = ?"
        params.append(kind)
    rows = conn.execute(
        f"""
        SELECT f.path, s.line, s.kind, s.name, s.qualname, s.signature
        FROM symbols s
        JOIN files f ON f.id = s.file_id
        WHERE {where}
        ORDER BY f.path, s.line
        LIMIT ?
        """,
        (*params, limit),
    ).fetchall()

    if not rows:
        params = [f"%{name}%"]
        where = "s.name LIKE ? COLLATE NOCASE"
        if kind:
            where += " AND s.kind = ?"
            params.append(kind)
        rows = conn.execute(
            f"""
            SELECT f.path, s.line, s.kind, s.name, s.qualname, s.signature
            FROM symbols s
            JOIN files f ON f.id = s.file_id
            WHERE {where}
            ORDER BY CASE WHEN lower(s.name) = lower(?) THEN 0 ELSE 1 END, f.path, s.line
            LIMIT ?
            """,
            (*params, name, limit),
        ).fetchall()

    return [dict(r) for r in rows]


def query_refs(conn: sqlite3.Connection, name: str, limit: int = 100) -> List[Dict[str, object]]:
    rows = conn.execute(
        """
        SELECT f.path, r.line, r.kind, r.symbol_name, r.context
        FROM refs r
        JOIN files f ON f.id = r.file_id
        WHERE r.symbol_name = ?
        ORDER BY f.path, r.line
        LIMIT ?
        """,
        (name, limit),
    ).fetchall()
    return [dict(r) for r in rows]


def _build_resolution_maps(conn: sqlite3.Connection):
    files_by_path: Dict[str, sqlite3.Row] = {}
    java_fqcn_to_paths: Dict[str, List[str]] = {}
    java_pkg_to_paths: Dict[str, List[str]] = {}
    py_mod_to_paths: Dict[str, List[str]] = {}

    for row in conn.execute("SELECT id, path, lang, package FROM files"):
        p = row["path"]
        files_by_path[p] = row
        stem = Path(p).stem
        if row["lang"] in ("java", "kotlin") and row["package"]:
            pkg = row["package"]
            java_pkg_to_paths.setdefault(pkg, []).append(p)
            java_fqcn_to_paths.setdefault(f"{pkg}.{stem}", []).append(p)
        elif row["lang"] == "python":
            no_ext = p[:-3] if p.endswith(".py") else p
            mod = no_ext.replace("/", ".")
            if mod.endswith(".__init__"):
                mod = mod[: -len(".__init__")]
            # Also index suffixes starting from common roots (e.g. tools/foo/bar.py -> foo.bar)
            parts = mod.split(".")
            for i in range(len(parts)):
                sub = ".".join(parts[i:])
                py_mod_to_paths.setdefault(sub, []).append(p)

    # Map Java/Kotlin top-level/nested symbols to their file path
    for row in conn.execute(
        """
        SELECT s.qualname, f.path
        FROM symbols s
        JOIN files f ON f.id = s.file_id
        WHERE f.lang IN ('java', 'kotlin') AND s.kind IN ('class', 'interface', 'enum', 'record', 'annotation', 'object')
        """
    ):
        java_fqcn_to_paths.setdefault(row["qualname"], []).append(row["path"])

    return files_by_path, java_fqcn_to_paths, java_pkg_to_paths, py_mod_to_paths


def _resolve_import_targets(
    src_path: str,
    src_lang: str,
    target: str,
    files_by_path: Dict[str, sqlite3.Row],
    java_fqcn_to_paths: Dict[str, List[str]],
    java_pkg_to_paths: Dict[str, List[str]],
    py_mod_to_paths: Dict[str, List[str]],
) -> List[str]:
    hits: List[str] = []
    if src_lang in ("java", "kotlin"):
        if target.endswith(".*"):
            pkg = target[:-2]
            hits.extend(java_pkg_to_paths.get(pkg, []))
        elif target in java_fqcn_to_paths:
            hits.extend(java_fqcn_to_paths[target])
        else:
            # Handle static import like pkg.Class.MEMBER
            parts = target.rsplit(".", 1)
            if len(parts) == 2 and parts[0] in java_fqcn_to_paths:
                hits.extend(java_fqcn_to_paths[parts[0]])
    elif src_lang == "python":
        if target.startswith("."):
            dots = len(target) - len(target.lstrip("."))
            rest = target.lstrip(".")
            base_dir = Path(src_path).parent
            for _ in range(dots - 1):
                base_dir = base_dir.parent
            if rest:
                cand_base = (base_dir / rest.replace(".", "/")).as_posix()
                for cand in (f"{cand_base}.py", f"{cand_base}/__init__.py"):
                    if cand in files_by_path:
                        hits.append(cand)
                parent_rest = rest.rsplit(".", 1)[0] if "." in rest else ""
                cand_parent = (base_dir / parent_rest.replace(".", "/")).as_posix() if parent_rest else base_dir.as_posix()
                for cand in (f"{cand_parent}.py", f"{cand_parent}/__init__.py"):
                    if cand in files_by_path:
                        hits.append(cand)
        else:
            clean_t = target[:-2] if target.endswith(".*") else target
            hits.extend(py_mod_to_paths.get(clean_t, []))
            if not hits and "." in clean_t:
                hits.extend(py_mod_to_paths.get(clean_t.rsplit(".", 1)[0], []))
    elif src_lang == "javascript":
        if target.startswith("."):
            base = Path(src_path).parent / target
            candidates = [
                os.path.normpath(base.as_posix()),
                os.path.normpath(base.as_posix() + ".js"),
                os.path.normpath(base.as_posix() + ".mjs"),
                os.path.normpath(base.as_posix() + ".cjs"),
                os.path.normpath((base / "index.js").as_posix()),
                os.path.normpath((base / "index.mjs").as_posix()),
            ]
            for c in candidates:
                c_posix = c.replace("\\", "/")
                if c_posix in files_by_path:
                    hits.append(c_posix)
    return [h for h in dict.fromkeys(hits) if h != src_path]


def query_deps(conn: sqlite3.Connection, file_arg: str) -> Optional[Dict[str, object]]:
    files_by_path, java_fqcn, java_pkg, py_mod = _build_resolution_maps(conn)
    norm = file_arg.replace("\\", "/").lstrip("./")

    target_path = None
    if norm in files_by_path:
        target_path = norm
    else:
        matches = [p for p in files_by_path if p.endswith("/" + norm) or Path(p).name == norm]
        if len(matches) == 1:
            target_path = matches[0]
        elif len(matches) > 1:
            return {"error": f"Ambiguous file '{file_arg}'", "matches": sorted(matches)}
        else:
            return None

    target_row = files_by_path[target_path]
    imp_rows = conn.execute(
        "SELECT target, alias, line FROM imports WHERE file_id = ? ORDER BY line",
        (target_row["id"],),
    ).fetchall()

    imports_list = [dict(r) for r in imp_rows]
    internal_deps = set()
    for r in imp_rows:
        for hit in _resolve_import_targets(
            target_path, target_row["lang"], r["target"], files_by_path, java_fqcn, java_pkg, py_mod
        ):
            internal_deps.add(hit)

    # Reverse dependents via resolved imports across all files
    reverse_deps = set()
    for row in conn.execute(
        """
        SELECT f.path, f.lang, i.target
        FROM imports i
        JOIN files f ON f.id = i.file_id
        WHERE f.path != ?
        """,
        (target_path,),
    ):
        hits = _resolve_import_targets(
            row["path"], row["lang"], row["target"], files_by_path, java_fqcn, java_pkg, py_mod
        )
        if target_path in hits:
            reverse_deps.add(row["path"])

    # Also detect same-package Java/Kotlin references to top-level types declared in target_path
    if target_row["lang"] in ("java", "kotlin") and target_row["package"]:
        top_types = [
            r["name"]
            for r in conn.execute(
                """
                SELECT name FROM symbols
                WHERE file_id = ? AND kind IN ('class', 'interface', 'enum', 'record', 'annotation', 'object')
                """,
                (target_row["id"],),
            )
        ]
        if top_types:
            placeholders = ",".join("?" for _ in top_types)
            for row in conn.execute(
                f"""
                SELECT DISTINCT f.path
                FROM refs r
                JOIN files f ON f.id = r.file_id
                WHERE f.package = ? AND f.path != ? AND r.symbol_name IN ({placeholders})
                """,
                (target_row["package"], target_path, *top_types),
            ):
                reverse_deps.add(row["path"])

    return {
        "file": target_path,
        "lang": target_row["lang"],
        "package": target_row["package"],
        "imports": imports_list,
        "dependencies": sorted(internal_deps),
        "dependents": sorted(reverse_deps),
    }


def _resolve_paths(args: argparse.Namespace) -> Tuple[Path, Path]:
    root = Path(args.root).resolve() if args.root else find_repo_root(Path.cwd())
    db = Path(args.db) if args.db else (root / DEFAULT_DB_REL)
    if not db.is_absolute():
        db = Path.cwd() / db
    return root, db


def _require_db(db_path: Path) -> sqlite3.Connection:
    if not db_path.exists():
        print(
            f"Index not found at {db_path}. Run `python3 tools/codegraph/codegraph.py build` first.",
            file=sys.stderr,
        )
        sys.exit(2)
    return connect_db(db_path)


def cmd_build(args: argparse.Namespace) -> int:
    root, db = _resolve_paths(args)
    stats = build_index(root, db, full=args.full)
    if args.json:
        print(json.dumps(stats, indent=2))
    else:
        t = stats["totals"]
        mode = "full" if args.full else "incremental"
        kb = stats["db_bytes"] / 1024.0
        print(
            f"CodeGraph build ({mode}) complete in {stats['elapsed_ms']} ms\n"
            f"  DB:       {stats['db']} ({kb:.1f} KiB)\n"
            f"  Scanned:  {stats['scanned']} (parsed {stats['parsed']}, skipped {stats['skipped']}, removed {stats['removed']})\n"
            f"  Indexed:  {t['files']} files, {t['symbols']} symbols, {t['imports']} imports, {t['refs']} refs"
        )
    return 0


def cmd_symbol(args: argparse.Namespace) -> int:
    _, db = _resolve_paths(args)
    conn = _require_db(db)
    try:
        rows = query_symbol(conn, args.name, kind=args.kind, limit=args.limit)
    finally:
        conn.close()
    if args.json:
        print(json.dumps(rows, indent=2))
        return 0
    if not rows:
        print(f"No symbols found matching '{args.name}'.")
        return 1
    for r in rows:
        print(f"{r['path']}:{r['line']} [{r['kind']}] {r['signature']}")
    return 0


def cmd_refs(args: argparse.Namespace) -> int:
    _, db = _resolve_paths(args)
    conn = _require_db(db)
    try:
        rows = query_refs(conn, args.name, limit=args.limit)
    finally:
        conn.close()
    if args.json:
        print(json.dumps(rows, indent=2))
        return 0
    if not rows:
        print(f"No references found for '{args.name}'.")
        return 1
    for r in rows:
        print(f"{r['path']}:{r['line']} [{r['kind']}] {r['context']}")
    return 0


def cmd_deps(args: argparse.Namespace) -> int:
    _, db = _resolve_paths(args)
    conn = _require_db(db)
    try:
        res = query_deps(conn, args.file)
    finally:
        conn.close()
    if res is None:
        print(f"File not found in index: {args.file}", file=sys.stderr)
        return 1
    if "error" in res:
        if args.json:
            print(json.dumps(res, indent=2))
        else:
            print(f"{res['error']}: {', '.join(res['matches'])}", file=sys.stderr)
        return 1
    if args.json:
        print(json.dumps(res, indent=2))
        return 0

    print(f"File: {res['file']} ({res['lang']})")
    if res["package"]:
        print(f"Package: {res['package']}")
    print(f"Imports ({len(res['imports'])}):")
    for imp in res["imports"]:
        alias = f" as {imp['alias']}" if imp["alias"] else ""
        print(f"  L{imp['line']}: {imp['target']}{alias}")
    print(f"Internal dependencies ({len(res['dependencies'])}):")
    for d in res["dependencies"]:
        print(f"  -> {d}")
    print(f"Reverse dependents ({len(res['dependents'])}):")
    for d in res["dependents"]:
        print(f"  <- {d}")
    return 0


def build_parser() -> argparse.ArgumentParser:
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--root", help="Repository root directory (default: auto-detect .git)")
    common.add_argument("--db", help=f"SQLite index path (default: <root>/{DEFAULT_DB_REL.as_posix()})")
    common.add_argument("--json", action="store_true", help="Emit JSON output")

    parser = argparse.ArgumentParser(
        prog="codegraph",
        description="Lightweight, zero-daemon CodeGraph indexer and CLI query tool.",
        parents=[common],
    )
    sub = parser.add_subparsers(dest="command", required=True)

    p_build = sub.add_parser("build", help="Build or incrementally update the index", parents=[common])
    p_build.add_argument("--full", action="store_true", help="Force a full rebuild")
    p_build.set_defaults(func=cmd_build)

    p_sym = sub.add_parser("symbol", help="Look up symbol definitions", parents=[common])
    p_sym.add_argument("name", help="Symbol name (exact match, falls back to substring)")
    p_sym.add_argument("--kind", help="Filter by kind (class, interface, enum, method, function, etc.)")
    p_sym.add_argument("--limit", type=int, default=50, help="Max results (default: 50)")
    p_sym.set_defaults(func=cmd_symbol)

    p_refs = sub.add_parser("refs", help="Find callers / reference sites for a symbol", parents=[common])
    p_refs.add_argument("name", help="Exact symbol name")
    p_refs.add_argument("--limit", type=int, default=100, help="Max results (default: 100)")
    p_refs.set_defaults(func=cmd_refs)

    p_deps = sub.add_parser("deps", help="Show imports, internal dependencies, and reverse dependents", parents=[common])
    p_deps.add_argument("file", help="Relative file path or unique filename")
    p_deps.set_defaults(func=cmd_deps)

    return parser


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    return int(args.func(args))


if __name__ == "__main__":
    raise SystemExit(main())
