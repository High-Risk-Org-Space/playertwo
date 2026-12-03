#!/bin/bash
# A NeoForge dev server with the backpack mods (test only, never shipped), then the backpack scenarios.
set -eu
IDS=$(python3 -I tools/dev/resolve_mods.py 1.21.1 --loader neoforge travelersbackpack sophisticated-backpacks)
echo "mods: $IDS"
SCENARIO_SET=backpacks python3 tools/ci/scenarios.py neoforge-1.21.1 "-PtestMods-neoforge=$IDS"
