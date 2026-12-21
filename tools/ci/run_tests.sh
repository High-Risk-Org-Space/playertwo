#!/bin/bash
# Run the in-game checks on this one machine, several servers at a time. Each runs in its own copy of the built checkout, on
# its own port. Checks whose inputs already passed are skipped (a manual run does them all).
# usage: run_tests.sh <parallel> [play-through minutes]     Logs land in ci-out/, passed keys in ci-out/passed.txt.
set -u
PARALLEL=$1; MINUTES=${2:-15}
# "[parallel:<n>]" in the commit message: how many servers each VM runs at once
more=$(printf '%s\n' "${HEAD_MESSAGE:-}" | sed -n 's/.*\[parallel:\([0-9]*\)\].*/\1/p' | head -1); PARALLEL=${more:-$PARALLEL}
ROOT=$PWD; export ROOT MINUTES
# Fail in seconds, not per-check, if a directly-run script lost its executable bit (#109/#111/#112/#116).
python3 -I tools/ci/check_exec.py || exit 1
mkdir -p ci-out slots
echo "cpus: $(nproc)"; free -h

# keys of everything that passed in earlier runs
if [ "${GITHUB_EVENT_NAME:-}" != workflow_dispatch ] && [ -z "${FULL:-}" ]; then  # FULL=1 (nightly): run everything
  for id in $(gh api "repos/$GITHUB_REPOSITORY/actions/artifacts?per_page=100" -q '[.artifacts[]|select((.name|startswith("passed-")) and (.expired|not))][:30][].id'); do
    gh api "repos/$GITHUB_REPOSITORY/actions/artifacts/$id/zip" > slots/p.zip && unzip -p slots/p.zip passed.txt >> slots/known.txt
  done
fi
touch slots/known.txt

# one task per line: name | inputs that decide the result | command
SHARED="core/src core/build.gradle mc-common gradle gradlew settings.gradle build.gradle gradle.properties tools/ci/run_tests.sh tools/ci/check_exec.py"
# Grouped by kind, so that dealing them round-robin gives every VM a similar mix.
MODULES="fabric-1.21.1 neoforge-1.21.1 fabric-1.20.1 forge-1.20.1"
{
  for kind in scenarios live; do
    for m in $MODULES; do
      flags=; [ $m = forge-1.20.1 ] && flags=-PwithForge
      own="$SHARED compat-${m#*-} platform-${m%%-*} $m"
      [ $kind = scenarios ] && echo "$m-scenarios|$own tools/ci/scenarios.py|python3 tools/ci/scenarios.py $m $flags" \
        || echo "$m-live|$own tools/ci/live_test.sh|tools/ci/live_test.sh $m $MINUTES $flags"
    done
  done
  BAGS="travelersbackpack sophisticated-backpacks-unoffical-fabric-port"
  for t in "1.20.1 create-fabric" "1.20.1 botania" "1.20.1 hephaestus" "1.20.1 techreborn" "1.21.1 techreborn" "1.20.1 inmis $BAGS" "1.21.1 inmis $BAGS"; do
    set -- $t
    echo "mods-$1-$2|$SHARED compat-$1 platform-fabric fabric-$1 tools/dev tools/ci/mods_test.sh tools/ci/scenarios.py|tools/ci/mods_test.sh $t"
  done
  echo "forge-bags|$SHARED compat-1.20.1 platform-forge forge-1.20.1 tools/ci/forge_pack.sh tools/ci/pack_mods.py tools/ci/scenarios.py|tools/ci/forge_pack.sh backpacks"
  for t in fallingtree tree-harvester treechop; do
    echo "forge-trees-$t|$SHARED compat-1.20.1 platform-forge forge-1.20.1 tools/ci/forge_pack.sh tools/ci/pack_mods.py tools/ci/scenarios.py|tools/ci/forge_pack.sh trees $t"
  done
  echo "neoforge-bags|$SHARED compat-1.21.1 platform-neoforge neoforge-1.21.1 tools/ci/scenarios.py tools/dev|tools/ci/neoforge_bags.sh"
  echo "neoforge-veinminer|$SHARED compat-1.21.1 platform-neoforge neoforge-1.21.1 tools/ci/neoforge_veinminer.sh tools/ci/scenarios.py tools/dev|tools/ci/neoforge_veinminer.sh"
  echo "neoforge-polymorph|$SHARED compat-1.21.1 platform-neoforge neoforge-1.21.1 tools/ci/neoforge_polymorph.sh tools/ci/scenarios.py tools/dev|tools/ci/neoforge_polymorph.sh"
  echo "forge-pack|$SHARED compat-1.20.1 platform-forge forge-1.20.1 tools/ci/forge_pack.sh tools/ci/pack_mods.py tools/ci/scenarios.py|tools/ci/forge_pack.sh"
  # Alone in meaning: the numbers are only comparable between runs with the same number of servers at once.
  echo "fabric-1.21.1-outcomes|$SHARED compat-1.21.1 platform-fabric fabric-1.21.1 tools/ci/scenarios.py|env SCENARIO_SET=outcomes TICK_RATE=10000 RANDOM_TICK=30 python3 tools/ci/scenarios.py fabric-1.21.1"
  echo "fabric-1.21.1-dragon|$SHARED compat-1.21.1 platform-fabric fabric-1.21.1 tools/ci/scenarios.py|env SCENARIO_SET=dragon TICK_RATE=10000 python3 tools/ci/scenarios.py fabric-1.21.1"
  echo "fabric-1.21.1-playthrough|$SHARED compat-1.21.1 platform-fabric fabric-1.21.1 tools/ci/playthrough.py|python3 tools/ci/playthrough.py fabric-1.21.1"
  echo "forge-perf|$SHARED compat-1.20.1 platform-forge forge-1.20.1 tools/ci/scenarios.py|env SCENARIO_SET=perf python3 tools/ci/scenarios.py forge-1.20.1 -PwithForge"
  echo "forge-client|$SHARED compat-1.20.1 platform-forge forge-1.20.1 tools/ci/client_test.sh tools/ci/clienttest|tools/ci/client_test.sh"
  echo "forge-water|$SHARED compat-1.20.1 platform-forge forge-1.20.1 tools/ci/scenarios.py|env SCENARIO_SET=water python3 tools/ci/scenarios.py forge-1.20.1 -PwithForge"
  echo "unit|$SHARED|sh ./gradlew --no-daemon --console=plain :core:test"
} > slots/all.txt
# "[only:<regex>]" in the commit message narrows the run to the checks whose names match
only=$(printf '%s\n' "${HEAD_MESSAGE:-}" | sed -n 's/.*\[only:\([^]]*\)\].*/\1/p' | head -1)
# "[repeat:<n>]" runs each selected check n times, whether or not it passed before: for faults that only show sometimes
repeat=$(printf '%s\n' "${HEAD_MESSAGE:-}" | sed -n 's/.*\[repeat:\([0-9]*\)\].*/\1/p' | head -1)
export REPEAT=${repeat:-}
awk -F'|' -v only="${only:-.}" -v n="${repeat:-0}" 'BEGIN { OFS = "|" } $1 ~ only { if (!n) print; else { name = $1; for (i = 1; i <= n; i++) { $1 = name "-run" i; print } } }' slots/all.txt | awk -v s="${SHARD:-1}" -v n="${SHARDS:-1}" '(NR - 1) % n == s - 1' > slots/tasks.txt
touch ci-out/summary.txt
[ -s slots/tasks.txt ] || [ -z "${only:-}" ] || echo "no checks on this VM match [only:$only]"

run_one() {
  IFS='|' read -r name inputs cmd <<< "$1"
  key=$name-$(git -C "$ROOT" ls-files -s -- $inputs | sha256sum | cut -c1-20)
  if [ -z "$REPEAT" ] && grep -qxF "$key" "$ROOT/slots/known.txt"; then echo "| $name | skipped, already passed | | |" >> "$ROOT/ci-out/summary.txt"; return; fi
  dir=$ROOT/slots/$name
  rsync -a --exclude .git --exclude /slots --exclude /ci-out --exclude run "$ROOT/" "$dir/"
  start=$(date +%s)
  # each repeated copy gets its own seed (1 when not repeating)
  case $name in *-run*) export SEED=${name##*-run} ;; *) export SEED=1 ;; esac
  echo "start $name (seed $SEED)"
  (cd "$dir" && MC_PORT=$2 timeout 90m $cmd) > "$ROOT/ci-out/$name.out" 2>&1; rc=$?
  secs=$(($(date +%s) - start))
  mkdir -p "$ROOT/ci-out/$name"
  cp -r "$dir"/ci-out/. "$dir"/core/build/reports/tests "$ROOT/ci-out/$name/" 2>/dev/null
  tps=$(python3 -I "$ROOT/tools/ci/tps.py" $(find "$ROOT/ci-out/$name" -name 'server-*.log' -o -name 'scenarios-*.log'))
  if [ $rc = 0 ]; then result=pass; case "${HEAD_MESSAGE:-}" in *"[scenario:"*|*"[repeat:"*) ;; *) echo "$key" >> "$ROOT/ci-out/passed.txt";; esac; else result="FAIL ($rc)"; fi
  echo "| $name | $result in ${secs}s | $tps |" >> "$ROOT/ci-out/summary.txt"
  echo "done $name: $result in ${secs}s, TPS average | worst: $tps"
  rm -rf "$dir"
}
export -f run_one

# each server defaults to a quarter of the machine's memory; cap them so several fit
export _JAVA_OPTIONS=-Xmx$([ "$PARALLEL" -gt 2 ] && echo 2g || echo 3g)
awk '{ printf "%s%c%d%c", $0, 0, 25600 + NR, 0 }' slots/tasks.txt | xargs -r -0 -n 2 -P "$PARALLEL" bash -c 'run_one "$1" "$2"' _

{ echo "### VM ${SHARD:-1} of ${SHARDS:-1}: $PARALLEL at a time, $((SECONDS / 60)) min"; echo "| check | result | average TPS | worst TPS |"; echo "|---|---|---|---|"
  sort ci-out/summary.txt; echo; cat ci-out/*/scenarios-*.md 2>/dev/null; } >> "${GITHUB_STEP_SUMMARY:-/dev/stdout}"
! grep -q FAIL ci-out/summary.txt
