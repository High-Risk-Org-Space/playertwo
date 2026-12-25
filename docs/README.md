# Player Two Documentation

The current primary focus of Player Two is **whole-chain progression**: one companion performing all player-like behaviour from spawn to killing and respawning the Ender Dragon (and fighting it again), proven across independent checkpoints and unseeded start-to-finish runs.

## Whole-chain progression & live status
- [Playthrough segment specification](../tools/ci/SEGMENTS.md) — The 7 checkpointed whole-chain segments (`foundation`, `iron`, `diamond`, `enchant`, `nether`, `pearls`, `finale` — ending in Ender Dragon kill, respawn, and second kill) and failure evidence rules.
- [Player Two topology](topology.md) — Live status table of all 11 Physical categories, Perception, Planning, Communication, State management, and the 13 Events, including current limits and open PRs.
- [EntityBody topology map](entitybody-topology-map.md) — Method-to-owner assignment for `EntityBody.java` (machine-checked by `tools/ci/check_entitybody_map.py`).
- [Known issues](../KNOWN_ISSUES.md) & [Roadmap](../ROADMAP.md) — Remaining known bugs and upcoming priorities.

## Core architecture & specifications
- [Architecture, taxonomy & primitive contracts](architecture-spec.md) — The 11 categories + State management, goal composition (`Composition`, `ComponentMap`), component & taxonomy rules, primitive contracts, proof standard, and falsifiers.
- [Planner & execution stability](planner-and-stability-spec.md) — Quantified goals, upfront requirement aggregation, honest source pricing & growth rules, execution stability, idle-in-tests, storage ownership, escape classification, and prospect relocation.
- [Event overlay](event-overlay-spec.md) — Deterministic per-tick fact queue (`EventQueue`, `FactEvent`, `StateDecider`, `Instinct`) and interrupt/replan catalogue.
- [Finding & exploration](finding-and-exploration.md) — Biome/xyz/structure scope, adapter-declared locator items (compasses), systematic ring/bearing search (`SearchPlan`), stronghold/fortress/cardinal exploration, and portal travel into the Nether and End.
- [Default stocking](default-stocking-spec.md) — Durability-coverage tool stocking and spare replacement cost policy.
- [Order-name perception](order-name-perception-spec.md) — Exhaustive live-registry item/block display-name and ID resolution.
- [POI & base production design](poi-design.md) — Shared & player-assigned POIs (`base`, `farm`, `ranch`, `mine`) and current implementation gaps.

## Building, modded stations & power
- [Building](building.md) — Blueprints, arbitrary layouts, planner integration, machine setups, and formed multiblock structures.
- [Adapter stations](adapter-stations.md) — Audit of all 18 bundled adapter packs (89 recipe types pinned by `AdapterStationTest`), station readiness, and per-mod coverage.
- [Power supply](power-supply.md) — Charcoal, Botania mana, Blood Magic LP, Tinkers' smeltery lava, and generator refuelling.

## Tooling, testing & decisions
- [Automated testing & publishing](../TESTING.md) — Fast gate, `[scenario:]` intention tests, whole-chain segments, nightly shards, and Ed25519-signed `dev` publishing.
- [CodeGraph indexer & query CLI](codegraph.md) — Local zero-daemon symbol/reference indexer (`tools/codegraph/codegraph.py`).
- [Rejected ideas](rejected-ideas.md) — Explicitly rejected directions so they are not re-proposed.
