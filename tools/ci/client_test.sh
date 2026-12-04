#!/bin/bash
# A real Forge 1.20.1 client (with JEI) on a virtual display, played by tools/ci/clienttest: menus, shift-click marking, the
# JEI key and paid revival. usage: client_test.sh    Log and screenshots land in ci-out/. Needs Xvfb (installed if missing).
set -u
OUT=$PWD/ci-out; mkdir -p "$OUT"
RUN=$PWD/forge-1.20.1/run; rm -rf "$RUN/saves" "$RUN/screenshots" "$RUN/config/playertwo"; mkdir -p "$RUN"
command -v xvfb-run >/dev/null || { sudo apt-get update -qq && sudo apt-get install -y -qq xvfb libgl1-mesa-dri >/dev/null; }
printf 'onboardAccessibility:false\npauseOnLostFocus:false\ntutorialStep:none\nguiScale:2\nrenderDistance:4\nsimulationDistance:5\nmaxFps:30\nsoundCategory_master:0.0\nnarrator:0\nskipMultiplayerWarning:true\n' > "$RUN/options.txt"
# Forge's early loading window can't be created on a software-rendered virtual display; the game's own window can.
mkdir -p "$RUN/config"; echo 'earlyWindowControl = false' > "$RUN/config/fml.toml"
LOG=$OUT/client.log
timeout 1200 xvfb-run -a -s '-screen 0 1280x720x24' sh ./gradlew --no-daemon --console=plain -PwithForge -PclientTest :forge-1.20.1:runClient > "$LOG" 2>&1 || true
cp -r "$RUN/screenshots" "$OUT/screenshots" 2>/dev/null
grep -o 'CLIENTCHECK .*' "$LOG" | tee "$OUT/client-checks.txt"
grep -q 'CLIENTCHECK DONE PASS' "$LOG" || { grep -E 'Exception|ERROR' "$LOG" | head -40; tail -40 "$LOG"; exit 1; }
