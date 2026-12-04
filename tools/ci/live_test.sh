#!/bin/bash
# Headless server scenario: a fresh world, one companion, no owner, nothing to do but its idle chores.
# usage: live_test.sh <gradle-module> [minutes] [gradle flags...]   Logs land in ci-out/.
set -u
MOD=$1; MIN=${2:-12}; shift 2 2>/dev/null; FLAGS="$*"
OUT=$PWD/ci-out; mkdir -p "$OUT"
RUN=$PWD/$MOD/run; mkdir -p "$RUN"; rm -rf "$RUN/world" "$RUN/config/playertwo" # the scenarios may have run here first
echo "eula=true" > "$RUN/eula.txt"
WORLD=777; [ "${SEED:-1}" -gt 4 ] && WORLD=$((1000 + SEED))
echo "world seed $WORLD"
printf "level-seed=$WORLD\nlevel-type=minecraft\\:normal\nonline-mode=false\nspawn-protection=0\ndifficulty=normal\nserver-port=%s\n" "${MC_PORT:-25565}" > "$RUN/server.properties"
LOG=$OUT/server-$MOD.log; FIFO=$(mktemp -u); mkfifo "$FIFO"
(
  until grep -q 'Done (' "$LOG" 2>/dev/null; do sleep 2; done
  send() { echo "$1"; sleep "${2:-3}"; }
  send "forceload add -112 -112 112 112" 1
  # wait for the chunks to be generated, so that never eats into the play-through
  ready="execute"; for x in $(seq -112 32 112); do for z in $(seq -112 32 112); do ready="$ready if loaded $x -60 $z"; done; done
  for _ in $(seq 1 300); do send "$ready run say WORLD READY" 3; grep -q 'WORLD READY' "$LOG" && break; done
  send "companion debug on" 1
  send "companion spawn" 1
  for _ in $(seq 1 $((MIN * 2))); do
    send "time query gametime" 0 # for tps.py
    send "companion status" 30
    grep -q 'step SUCCESS: Craft\[recipe=Recipe\[id=minecraft:iron_pickaxe' "$LOG" && break # nothing left to progress to
  done
  send "companion debug trace" 3
  echo stop
) > "$FIFO" &
sh ./gradlew --no-daemon --console=plain $FLAGS ":$MOD:runServer" < "$FIFO" > "$LOG" 2>&1
echo "exit $?" >> "$LOG"
grep -E "Player Two @" "$LOG" | tail -1 | tee "$OUT/final-status-$MOD.txt"
cp "$RUN/logs/playertwo-debug.log" "$OUT/debug-$MOD.log" 2>/dev/null || true
# The run only passes if the companion got somewhere and didn't spin on a failing step.
FAILS=$(grep -c 'step FAILED' "$LOG")
echo "came up for air: $(grep -c 'instinct SURFACE' "$LOG"), seconds recorded in danger: $(grep -c 'diag air=' "$LOG"), deaths: $(grep -c "CompanionEntity.*died:" "$LOG")"
grep "CompanionEntity.*died:" "$LOG" | sed 's/.*died: //'
grep -q "CompanionEntity.*died:.*drowned" "$LOG" && { echo "it drowned"; exit 1; }
echo "failed steps: $FAILS"
grep -q 'step SUCCESS: Craft\[recipe=Recipe\[id=minecraft:stone_pickaxe' "$LOG" || { echo "never made a stone pickaxe"; exit 1; } # by the end it may have worn out
[ "$FAILS" -le 30 ] || { echo "too many failed steps"; exit 1; }
