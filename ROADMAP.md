# Roadmap

- **Whole-chain progression & proof (current primary focus)**: Prove one companion completing the full player-like chain from spawn to killing and respawning the Ender Dragon (and killing it again) across varied seeds — both in the 7 parallel checkpointed segments (`foundation`, `iron`, `diamond`, `enchant`, `nether`, `pearls`, `finale`; see [tools/ci/SEGMENTS.md](tools/ci/SEGMENTS.md)) and unseeded start-to-finish. Current blockers tracked in [docs/topology.md](docs/topology.md) and open PRs (#168, #174, #175, #179, #208).
- **Navigation cleanup**: Unified costed-move navigation (`Navigate`, `ApproachPath`, `PathCommitment` — walk, dig, scaffold, bridge, pillar, swim, climb ladder/vine, portal legs) is implemented on `dev`. Remaining work: retire the legacy secondary pathfinder beside main and eliminate the remaining water walk-out teleport fallbacks ([KNOWN_ISSUES.md](KNOWN_ISSUES.md)).
- **Event overlay coverage**: The deterministic per-tick event overlay (`dev.playertwo.core.event`, PR #218) is implemented on `dev` (see [docs/event-overlay-spec.md](docs/event-overlay-spec.md)). Remaining work: broaden varied in-game scenario proof across all 13 events.
- **Machine stations**: Support for Thermal, Immersive Engineering, and Ender IO machines, plus additional modded altars beyond the current bundled adapters.
- **Multiblock building from a see-through preview**: Build multiblock structures guided by a ghost/preview layout (Tinkers' smeltery first, reading layouts from each mod).
- **Botania upkeep**: Mana generation upkeep beyond Endoflame and Gourmaryllis.
- **Shared-server telemetry**: Per-player telemetry opt-out and join notice on multiplayer servers.
