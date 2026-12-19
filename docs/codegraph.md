# CodeGraph Indexer & Query CLI

`tools/codegraph/codegraph.py` is a lightweight, zero-daemon, Python stdlib code indexer that stores symbols, imports, and references in a single local SQLite database (`.codegraph/index.db`, gitignored).

It is designed for fast agent/developer navigation across `core/`, `mc-common/`, loader modules (`platform-*`, `compat-*`, `fabric-*`, `forge-*`, `neoforge-*`), and `tools/` without needing a background process, external packages, or a Gradle build.

## Usage

```sh
# Build or incrementally update .codegraph/index.db
python3 tools/codegraph/codegraph.py build

# Force a full rebuild
python3 tools/codegraph/codegraph.py build --full

# Find symbol definitions (exact match, falls back to substring)
python3 tools/codegraph/codegraph.py symbol <name> [--kind class|interface|enum|method|function|...]

# Find callers / reference sites
python3 tools/codegraph/codegraph.py refs <name>

# Inspect imports, resolved internal dependencies, and reverse dependents
python3 tools/codegraph/codegraph.py deps <file>
```

Add `--json` to any subcommand for machine-readable output. Use `--root DIR` or `--db PATH` to target another workspace or database path.

## Incremental Indexing

On each `build`, the tool skips files whose `(mtime_ns, size)` match the index without reading them from disk. If metadata changes, it compares the SHA-256 hash before re-parsing, and prunes rows for deleted files.

## Supported Languages & Scope

- **Java / Kotlin** (`.java`, `.kt`, `.kts`): regex-based parser after stripping comments and string literals (preserving line numbers). Tracks packages, imports, types, constructors/methods, call sites, and type references.
- **Python** (`.py`): stdlib `ast` parser. Tracks classes, functions/methods, imports, calls, and identifier references.
- **JavaScript** (`.js`, `.mjs`, `.cjs`): comment/string-stripped parser. Tracks imports/`require`, classes, functions/arrow functions/methods, and call sites.

Build, VCS, cache, and index directories (`.git`, `.gradle`, `build`, `run`, `.codegraph`, `__pycache__`, etc.) are automatically skipped.

## Tests

```sh
python3 -m unittest tools/codegraph/test_codegraph.py
```
