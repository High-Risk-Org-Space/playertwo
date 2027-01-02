#!/usr/bin/env python3
"""Shrink a checkpoint world before artifact upload.

A checkpoint is items-only by design (defined starts); the saved world only
exists so a segment can resume where the companion stood (pos/dim in
checkpoint.json). Uploading the whole world cost 15.2 MB for diamond alone,
including DIM1 the companion never entered. Keep what resume needs: the
current dimension's region/entity/poi files within one region (512 blocks)
of the companion, plus level data. Drop other dimensions, far regions,
logs and session files. Returns (kept_bytes, removed_bytes).
"""
import pathlib
import re
import shutil

REGION = re.compile(r"^r\.(-?\d+)\.(-?\d+)\.mca$")
DIM_DIRS = {"minecraft:overworld": None, "minecraft:the_nether": "DIM-1", "minecraft:the_end": "DIM1"}


def prune(world: pathlib.Path, dim: str, pos) -> tuple[int, int]:
    removed = 0

    def drop(p: pathlib.Path):
        nonlocal removed
        if p.is_dir():
            removed += sum(f.stat().st_size for f in p.rglob("*") if f.is_file())
            shutil.rmtree(p)
        elif p.exists():
            removed += p.stat().st_size
            p.unlink()

    keep_dim = DIM_DIRS.get(dim)
    for name in ("DIM-1", "DIM1"):
        if name != keep_dim:
            drop(world / name)
    for name in ("session.lock",):
        drop(world / name)
    for log in world.rglob("*.log"):
        drop(log)

    if pos:
        cx, cz = int(pos[0]) // 512, int(pos[2]) // 512
        roots = [world] + ([world / keep_dim] if keep_dim else [])
        for root in roots:
            for sub in ("region", "entities", "poi"):
                d = root / sub
                if not d.is_dir():
                    continue
                for f in d.iterdir():
                    m = REGION.match(f.name)
                    if m and (abs(int(m.group(1)) - cx) > 1 or abs(int(m.group(2)) - cz) > 1):
                        drop(f)

    kept = sum(f.stat().st_size for f in world.rglob("*") if f.is_file())
    return kept, removed
