# Agent Workflow Rules (`playertwo`)

## Parallel Fix & Testing Workflow
1. **Cut an integration test branch from `dev`** (e.g. `test/<wave-name>`).
2. **Develop parallel fix branches from that test branch** (one component or fix area per branch, disjoint file scopes).
3. **Keep local checks fast — never run local Minecraft scenario servers:**
   - This is a public repo. Do **not** run `tools/ci/scenarios.py`, `playthrough.py`, `runServer`, or `runClient` locally.
   - Local verification is limited to fast checks: `:core:test`, `python3 tools/ci/check_entitybody_map.py`, `python3 tools/ci/check_exec.py`, `python3 tools/ci/check_scenarios.py`, `python3 tools/ci/test_failfast.py`, and loader compiles (`fabric-1.21.1`, `neoforge-1.21.1`, `fabric-1.20.1`, `forge-1.20.1`).
4. **Merge completed fix branches into the test branch**, then run **one combined parallel scenario test pass on GitHub Actions VMs** using multi-companion execution (same world, multiple companions per instance doing different tasks across VM shards). Ordinary PRs run only `Fast PR Gate` (`pr-fast.yml`); add an explicit `[scenario:<regex>]` or `[set:<name>]` marker to the PR title/body to trigger targeted scenario shards in `build.yml`. Do not push temporary `gaptest/*` branches to start CI.
   - The whole-chain playthrough (dragon / spawn-to-Ender-Dragon, including `playthrough-segments.yml`) is **manual-trigger only** (`workflow_dispatch`). Trigger it only after the component gaps are solved.
   - Short component runs: manually dispatch **build** (workflow_dispatch) on any branch with `component` (one component, or `all` for the full base + outcomes matrix) and/or `scenario_filter` (scenario-name regex). Only the matching scenarios run, in a few shards. Dispatch from `dev` with `git_ref=<branch>` to reuse the `dev` Gradle cache; a dispatch on a feature branch can only reuse that branch's own cache.
5. **Merge the test branch into `dev`** via PR once the GitHub Actions run passes.

## Architecture & Git Hygiene
- Respect `docs/entitybody-topology-map.md` and keep `python3 tools/ci/check_entitybody_map.py` passing; put fixes in their extracted owner components rather than `EntityBody.java`.
- Never amend, `git reset --hard`, or force-push after pushing; add a normal follow-up commit and squash-merge.
- See `TESTING.md` for harness flags, benchmark tracking, and fail-fast conventions.
