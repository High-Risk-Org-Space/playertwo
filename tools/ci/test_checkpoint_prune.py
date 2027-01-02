#!/usr/bin/env python3
import pathlib
import sys
import tempfile

sys.path.insert(0, str(pathlib.Path(__file__).parent))
from checkpoint_prune import prune


def make(root, rel, size):
    p = root / rel
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_bytes(b"x" * size)


with tempfile.TemporaryDirectory() as td:
    world = pathlib.Path(td) / "world"
    make(world, "level.dat", 100)
    make(world, "session.lock", 10)
    make(world, "region/r.0.0.mca", 1000)       # companion region, keep
    make(world, "region/r.1.0.mca", 1000)       # neighbour, keep
    make(world, "region/r.5.5.mca", 5000)       # far explored, drop
    make(world, "entities/r.-4.0.mca", 5000)    # far, drop
    make(world, "DIM1/region/r.0.0.mca", 9000)  # never entered, drop
    make(world, "DIM-1/region/r.0.0.mca", 9000) # drop in overworld
    kept, removed = prune(world, "minecraft:overworld", [10, 64, 10])
    assert (world / "region/r.0.0.mca").exists()
    assert (world / "region/r.1.0.mca").exists()
    assert not (world / "region/r.5.5.mca").exists()
    assert not (world / "DIM1").exists() and not (world / "DIM-1").exists()
    assert kept == 2100 and removed == 28010, (kept, removed)

with tempfile.TemporaryDirectory() as td:
    world = pathlib.Path(td) / "world"
    make(world, "region/r.0.0.mca", 1000)
    make(world, "DIM1/region/r.0.0.mca", 2000)
    make(world, "DIM1/region/r.9.9.mca", 7000)
    kept, removed = prune(world, "minecraft:the_end", [0, 64, 0])
    assert (world / "DIM1/region/r.0.0.mca").exists()   # current dim kept
    assert not (world / "DIM1/region/r.9.9.mca").exists()
    assert kept == 3000 and removed == 7000, (kept, removed)

print("checkpoint prune ok")
