# Finding, systematic search & long-range exploration

Covers how the companion locates unseen resources, biomes, and structures — both for ordinary resource gathering (`SearchPlan`) and for whole-chain progression (stronghold triangulation, nether fortress sweeps, and portal travel into the Nether and End).

## Scope & locator items (compasses)

Finding is biome/xyz-scoped. A `find` target is one of:
- a biome id (`find biome minecraft:desert`, `find desert biome`),
- a structure id (`find structure minecraft:village_plains`),
- xyz coordinates (go-to),
- named exploration (`stronghold`, `fortress`, cardinal travel, portal travel).

Anything else is excluded from the finding queue with a named reason (`"not biome/xyz-locatable"`) and fails immediately — never wandering, never throwing eyes at an unknown kind.

### Adapter-declared locator items
A locator item is adapter-declared data, not a compass executor:
`locators: { "<item id>": "biome" | "structure" }` in an adapter pack (`naturescompass.json` = biome, `explorerscompass.json` = structure; any mod's locator declares the same way).

Route for a biome/structure target, in order:
1. **Carried matching locator with target data:** Use through the general Using path (held item use, as a player right-clicks), read the found coordinates from its item data, and navigate xyz to them. Success when arrived / standing in the biome.
2. **Obtainable locator (no carried match):** Obtain one through the planner (storage first), then route 1. An obtained-but-uncalibrated locator whose data names no target cannot be GUI-selected by a companion; that is recorded and route 3 runs (no invented calibration).
3. **Fallback biome/xyz search:** Systematic ring/bearing legs (`SearchPlan`) checking the biome at each leg endpoint, habitat-ordered where habitat data exists. Exhaustion fails with searched coverage named.

Item-data reading is generic (target id and x/z/optional y read from whatever keys the locator mod wrote; no per-mod key table). A locator naming a different target is not used.

## Systematic search process (`SearchPlan`)

### Habitat model
Each source declares a search kind (`PROSPECT` / `SURFACE` / `WATERSIDE` / `CAST` / `SEEN`) and habitat (dimension, surface/underground, waterside, biome class).
- Habitat presence is derived from the dimension's biome data: mob spawn settings, structure spawn overrides whose biomes occur here, placed-feature config block states (nested providers included), and terrain families — no species table.
- Unseen price and ring budget derive from habitat fraction (habitat biomes / dimension biomes, surface rules included), never equal price for rare vs common (e.g. red sand vs sand).
- A source absent in this dimension is infinite-cost unseen (still gatherable if seen). `CAST` and `GROW` sources are manufactured, not habitat-searched. Unknown registry data fails open rather than inventing absence.

### Starting position, rings & coverage
- **Starting position:** Surface/waterside/cast-fluid/mob search starting underground escapes to the surface first (using the single surface classification in [planner-and-stability-spec.md](planner-and-stability-spec.md)); `PROSPECT` digs to worldgen level, branch-mines, and relocates; `SEEN`-only with none in sight fails with that reason.
- **Rings & bearings:** Ring 0 scans around the anchor. Rings expand around the **original anchor** (radius 40, then +32 per ring; scan radius 20 so chord coverage overlaps radially). Each ring has eight bearing legs in order; every leg target is the ring edge on that bearing from the original anchor, never from wherever the previous leg ended. The anchor never relocates during a job, and random local legs never override a ring leg.
- **Terrain matching:** Waterside legs target water edges; surface legs stay on surface heightmap; mob legs dwell at endpoints for spawns.
- **Reachability & coverage:** Leg targets must be in loaded chunks or heading into loadable terrain; unreachable legs (nav skip/blocked) record reason and advance bearing, never re-picking the same leg on unchanged state. Coverage is recorded per ring/bearing as searched chunk-grid cells; progress is coverage increase only.
- **Exhaustion & give-up:** Completing all bearings on a ring expands to the next ring. Give-up occurs when the rarity-derived radius budget (unknown habitat 264) or hard cap is exhausted, or when the habitat does not occur in this dimension; the source is excluded with recorded reason. Timer alone never exhausts while coverage increases; coverage alone never exceeds the hard cap.

### Search failure evidence
Every search failure dump records: goal, source/search kind, anchor, ring/bearing, leg target, coverage, last leg outcome, and position/class.

## Long-range exploration & portal travel (whole-chain progression)

Used by the whole-chain `nether` and `finale` segments ([SEGMENTS.md](../tools/ci/SEGMENTS.md)):
- **Plays-fair rule (no server structure lookup):** The companion never queries the server for stronghold or fortress coordinates directly.
- **Stronghold (`find the stronghold`):** Throws an eye of ender through the fake player's ordinary item use and observes the eye entity's flight bearing. The first leg walks forward *and sideways* (128 + 192) so the second throw is not collinear; once triangulated, it walks toward the estimate in 256-block hops without wasting eyes at intermediate hops (re-throwing after ~768 blocks on very long journeys or upon arrival, with a confirmation throw on top; straight up/down = below here). Eyes are recovered after throws (~1/5 shatter). Capped at twelve throws per order. Requires an eye of ender in hand (chained via `"get 1 eye of ender then find the stronghold"`).
- **Nether fortress (`find a fortress`):** Sweeps long east-west legs (512 blocks) stepping south 384 between legs to cross north-south fortress strips, sampling already-loaded chunks every second block within 28 blocks for nether brick or a blaze. Six legs bound one order; ordering again continues from where it stopped.
- **Cardinal travel (`explore east 512`):** Walks a leg up to 4096 blocks.
- **Chunk loading:** `AreaKeeper#keepAhead` holds expiring tickets just ahead of the heading so terrain loads before walking into it; nothing is force-loaded permanently and no teleport skips a leg. Blocked exploration legs sidestep up to four times (32 blocks laterally) before reporting the blockage (fortress sweeps advance to the next leg).
- **Portal travel (`enter the nether`, `return to the overworld`, `enter the end`):**
  - Nether/overworld travel uses unified `body.navigate(targetDim, null)` (scan radius 40, light an unlit frame with flint and steel, wait out cooldown). A nether trip remembers scaled overworld portal coordinates as `nether_portal`, so returning walks back toward those coordinates first.
  - `enter the end` digs a staircase down from where `find the stronghold` ended (plugging fluids, turning aside, and relocating the shaft if all directions flood), explores connected stronghold passages by BFS once stronghold stone-brick rooms/corridors are entered (without x-ray), scans exposed frames in loaded chunks at step 1, approaches via `body.travelNav`, fills empty frames with carried eyes of ender, and steps through. Fails honestly at `y=-45`, when fluids exhaust shaft relocations, or when out of eyes.

### Known exploration limits
- Long exploration legs still sidestep around large oceans, lava lakes, deep ravines, and nether cliffs rather than boating or safe-Y nether tunnelling; end-frame approach uses unified `travelNav`.
- Eye-of-ender bearing accuracy over ~12 blocks of flight can be noisy at long range (hence capped legs + confirmation throw).
- Structure detection is block-based in loaded chunks (player-built nether brick counts; deeply buried fortresses with no exposed brick in the sampled volume can be missed; modded nether strip layouts may differ).
- Search state is not persisted across restart/death (the goal itself survives via the goal codec and restarts from the current position).
- Real compass mods are not yet harness-proven (unit + stand-in scenario only); uncalibrated compasses fall back to ring search; structure fallback has no in-sight detection yet. Stronghold triangulation is unit-tested on synthetic bearings and exercised in the `finale` whole-chain segment rather than a standalone real-world arena.
