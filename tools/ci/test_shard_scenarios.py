#!/usr/bin/env python3
"""Falsifiers for shard_scenarios: 4-10 tests per shard, disjoint and complete,
each shard regex matching exactly its own scenarios, and enumeration reading
the real scenario definitions (including dynamically named ones)."""
import os
import re
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import shard_scenarios as shard


def check_partition(count):
    names = [f"scenario {i}" for i in range(count)]
    shards = shard.partition(names)
    flat = [name for part in shards for name in part]
    assert flat == names, (count, "shards must be disjoint, complete and in order")
    if count <= 10:
        assert len(shards) == (1 if count else 0), (count, shards)
    else:
        for part in shards:
            assert 4 <= len(part) <= 10, (count, len(part))
    return shards


def main():
    for count in (0, 1, 4, 10, 11, 13, 40, 99, 100, 101, 259):
        check_partition(count)

    # A shard regex matches exactly its scenarios, even with regex characters
    # and names that are prefixes of other names.
    names = ["climb shaft (glass)", "climb shaft", "dig 3x3 deep", "a.b", "aXb"]
    pattern = re.compile(shard.shard_regex(names[:3]))
    assert [n for n in names if pattern.search(n)] == names[:3]
    # A name with "]" shards exactly: re.escape emits "\\]", and the
    # "[scenario:...]" marker parsers accept an escaped bracket, so the
    # regex round-trips through the marker unchanged.
    bracket = shard.shard_regex(["dig 3x3 [deep]", "dig 3x3"])
    assert [n for n in ["dig 3x3 [deep]", "dig 3x3", "dig 3x3 [deep] x"]
            if re.search(bracket, n)] == ["dig 3x3 [deep]", "dig 3x3"]
    marker = f"[scenario:{bracket}]"
    picked = re.search(r"\[scenario:((?:\\\]|[^\]])*)\]", marker)
    assert picked and picked[1] == bracket, (marker, picked)

    # Enumeration reads the real definitions: base set is large, names unique,
    # dynamically named scenarios present. Run in a scratch directory because
    # scenarios.py writes its run folder relative to the working directory.
    with tempfile.TemporaryDirectory() as scratch:
        os.chdir(scratch)
        base = shard.enumerate_scenarios("fabric-1.21.1", "")
        assert len(base) > 200, len(base)
        assert len(base) == len(set(base)), "duplicate base scenario names"
        assert any(name.startswith("climb for logs over a floor of ") for name in base), \
            "dynamically named scenarios must be enumerated"
        water = shard.enumerate_scenarios("fabric-1.21.1", "water")
        assert water and all(name.startswith("stay alive:") for name in water), water

        # A broad marker over the base set shards to 4-10 each, complete.
        shards = shard.partition(base)
        assert sum(len(part) for part in shards) == len(base)
        assert all(4 <= len(part) <= 10 for part in shards)
        for part in shards:
            pattern = re.compile(shard.shard_regex(part))
            assert [n for n in base if pattern.search(n)] == part

    print("test_shard_scenarios: partition, regex exactness and enumeration ok")


if __name__ == "__main__":
    main()
