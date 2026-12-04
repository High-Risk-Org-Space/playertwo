#!/bin/bash
# A NeoForge dev server with VeinMiner (test only, never shipped), then the vein scenario.
set -eu
IDS=$(python3 -I tools/dev/resolve_mods.py 1.21.1 --loader neoforge veinminer)
echo "mods: $IDS"
SCENARIO_SET=veinminer python3 tools/ci/scenarios.py neoforge-1.21.1 "-PtestMods-neoforge=$IDS"
