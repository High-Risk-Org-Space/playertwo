#!/bin/bash
# A NeoForge dev server with Polymorph (test only, never shipped) and a conflicting recipe, then the choosing scenarios.
set -eu
IDS=$(python3 -I tools/dev/resolve_mods.py 1.21.1 --loader neoforge polymorph)
echo "mods: $IDS"
SCENARIO_SET=polymorph python3 tools/ci/scenarios.py neoforge-1.21.1 "-PtestMods-neoforge=$IDS"
