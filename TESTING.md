# Automated testing and publishing

## Tiers
| Tier | When | What |
|---|---|---|
| Basic gate | every push to any branch (`build.yml`) and every PR to dev/main (`pr-fast.yml`) | `:core:test`, the telemetry worker test, builds of fabric-1.21.1, neoforge-1.21.1, fabric-1.20.1, forge-1.20.1 (`-PwithForge`) |
| Intention test | a `[scenario:...]` marker | only the matching scenario(s), on one module |
| Whole-chain segments | push / PR / manual (`playthrough-segments.yml`) | the 7 parallel checkpointed segments (`foundation` through `finale` dragon kill/respawn/kill; see `tools/ci/SEGMENTS.md`) |
| Comprehensive | nightly (`release-nightly.yml`) | the full `tools/ci/run_tests.sh` suite, 4 shards |

### Scenario markers
Put these in the commit message **or** the PR title/body (a squash merge looks the PR up, so the marker survives):
- `[scenario:<regex>]` matches scenario names in `tools/ci/scenarios.py`; several markers are OR-ed. A regex that matches nothing fails.
- `[module:<name>]` optional; default `fabric-1.21.1`. Use `forge-1.20.1`, `neoforge-1.21.1` or `fabric-1.20.1` only for loader-specific behaviour.
- `[set:<name>]` optional scenario set (e.g. `water`; `dragon` is the seeded End arena fight/respawn/fight, run at high tick rate like `outcomes`). The mod sets `pack`, `create`, `botania`, `techreborn` and `tinkers` (Hephaestus on Fabric 1.20.1) run with their mods installed, the way the nightly installs them (pack = production Forge server with all target mods; the named sets = Fabric dev servers).
A new behaviour adds its scenario in the same PR. Opening, reopening or editing a PR re-runs the marker. Other mod-specific sets (backpacks, trees, ...) are only covered nightly.
Adapter station/building coverage per mod is in `docs/adapter-stations.md`; `AdapterStationTest` pins all 89 adapter recipe types (across 18 bundled adapter packs) in the basic gate.

## Publishing (dev only)
- Only `dev` publishes. Other branches build and test only. A newer push to a branch cancels its older gate/scenario run.
- After the gate passes and all four jars exist, the publish job checks the run's SHA is still the tip of `dev`, signs the jars, writes `SHA256SUMS`
  (jars and `.sig` files), and creates one pre-release `0.1+<run> dev <sha>` (as a draft, made public only once complete and the tip check passes again).
  A second job uploads the four jars to Modrinth as alpha versions (keeps the checksum check and the refusal to upload to a non-private project).
- A failed gate, a missing jar or a superseded run publishes nothing. To redo a Modrinth upload: run `build` by hand with `modrinth_tag`.

## Signing
Jars get a detached Ed25519 signature `<jar>.sig` (line 1: public key hex, line 2: signature hex) made in the publish job from the `SIGNING_KEY_PRIVATE`
secret. It checks that a jar came out of this CI; it is not Java `jarsigner` signing. The secret may be a PKCS#8 PEM or an unencrypted OpenSSH ed25519
key (armor lines optional); it is converted in that one step, in a temp file that is shredded afterwards, and never printed.
- The public key is committed as `tools/signing/release.pub`; the publish job refuses to sign if the secret's key doesn't match it.
- Its SHA-256 fingerprint is pinned in `PINNED_FINGERPRINT` in `tools/playertwo_update.py` (currently `a7c161e6...b254d`).
- Rotating the key means replacing the secret, `release.pub` and the pinned fingerprint, and updating the script on every machine that runs it.

## Nightly
`release-nightly.yml` is dispatched by the Cloudflare dispatcher (and by hand: Actions > release-nightly > Run workflow). It skips when `dev` still equals the commit recorded in the tag
`nightly-last-tested`; the `force` input overrides that, and `only` (a check-name regex, e.g. `^unit$`) narrows a manual run. The workflow file must be on `main` for the schedule/dispatch to exist.
On failure it opens (or comments on) **one issue per failing check**, titled `Nightly failure: <check>`, with the failing commit range, a link to
the run's `test-logs-*` artifacts, and the scenario **failure dump**: on any scenario failure/timeout `scenarios.py` captures, before the next arena,
`companion status` in every dimension (position/goal/inventory), the companion's `why` answer (goal, current plan step, what comes next, the trouble),
a debug snapshot, the debug trace tail, and the scenario's recent plan/step/problem debug lines. The dump is printed to the job log, appended to the
step summary, saved as `ci-out/failure-<scenario>.txt` in the artifacts, and carried into the nightly issue. Diagnose from that trace, not from the
end-state inventory alone. Labels: `nightly-failure` + `auto-fix` for the monitor bot.
Bot contract: work on a separate branch; merge only if the targeted `[scenario:]` and the fast gate pass; mark attempts with `autofix-attempt-1`/`-2`;
after attempt 2 the next nightly failure removes `auto-fix` and adds `needs-human`.
Test the reporting with `force_failure`: it opens `[test] Nightly failure: forced-failure` labelled `test-issue`, without `auto-fix`, so the bot ignores it
(close it afterwards).

## Watcher (`tools/playertwo_update.py`)
`python tools/playertwo_update.py "<instance folder>" [--autostart]` keeps one instance on the newest **dev** build. It detects loader and game version from
CurseForge, Modrinth app profiles (`app.db`, `profile.json`, `modrinth.index.json`) or an installed jar (`--target=` overrides). Before installing it checks
`SHA256SUMS`, then that the `.sig` was made by the key whose fingerprint is pinned in the script, then the signature itself. Any failure is logged and nothing is installed.

# Manual Testing

Checks that still need a real Minecraft client rather than headless scenarios.

## Reports
- Run `/companion report <message>` in a real client and verify the report links, `[Open folder]` button, and auto-upload to the private repo when `config/playertwo/report.properties` has a `token=` (telemetry sends task outcomes, 48×48×48 block maps and scrubbed failure logs, but not the full `debug.log` or `game.log`).

## Telemetry
- Approve a test install's 32-hex `installId` in the Cloudflare D1 database (`tools/telemetry/README.md`), run a real game session, finish and fail a few tasks, and confirm events, failure maps and failure logs arrive in D1. Check a failure log row contains no player/companion names, marked place names or coordinates (fail a `goto` to a marked place far from origin to make this easy to spot).
- Verify the one-time in-game telemetry notice appears, clicking the install ID copies it to the clipboard, and `/companion telemetry off` stops sending.
- Crash reporting: force a crash in playertwo code (or hand-write `config/playertwo/pending-crashes.json`), restart, start a world, and confirm one `crash: ...` row arrives in the D1 `failures` table and the pending file is gone. Repeat with telemetry off: nothing arrives and the pending file is deleted unsent.

## Vein mining & Polymorph
- Verify VeinMiner and Polymorph integration outside NeoForge 1.21.1 (Fabric 1.20.1, Fabric 1.21.1, Forge 1.20.1).
- Test FTB Ultimine and other vein-mining mods against ore veins and multi-block targets.

## Tinkers' Construct smeltery and foundry
- Automated: pack set (Forge 1.20.1) casts the first smeltery controller in a planner-built
  seared melter and the first foundry controller in a planner-built scorched alloyer, builds
  the smeltery/foundry with each and melts iron, builds both from parts, melts in a standing
  scorched foundry, and casts both controllers from fed tanks; `tinkers` set (Hephaestus, Fabric
  1.20.1) casts the first controller in a melter, builds both from parts and melts iron. Upstream Tinkers' Construct is Forge/NeoForge
  1.20.1 only (Modrinth, checked 2026-12-21): no NeoForge 1.21.1 build exists to test against, and
  the Fabric proof is the Hephaestus port, not upstream.
- Still manual: making/fetching casts from scratch, and temporary station pickup after
  smeltery/casting work finishes.
