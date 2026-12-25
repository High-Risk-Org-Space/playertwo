# Finding: biome/xyz scope and locator items

Finding is biome/xyz-scoped. A find target is one of:

- a biome id (`find biome minecraft:desert`, `find desert biome`),
- a structure id (`find structure minecraft:village_plains`),
- xyz coordinates (existing go-to),
- existing named exploration (stronghold, fortress, cardinal, portal).

Anything else is excluded from the finding queue with a named reason
("not biome/xyz-locatable") and fails immediately — never wandering,
never eye-throwing at an unknown kind.

## Locator items (compasses)

A locator item is adapter-declared data, not a compass executor:
`locators: { "<item id>": "biome" | "structure" }` in an adapter pack
(Nature's Compass = biome, Explorer's Compass = structure; any mod's
locator item declares the same way).

Route for a biome/structure target, in order:

1. Carried locator of matching kind whose item data already names this
   target: use it through the general Using path (held item use, as a
   player right-clicks), read the found coordinates from its item data,
   navigate xyz to them. Success when arrived / standing in the biome.
2. No carried locator, but one is obtainable (registered item with a
   planner route): obtain one through the planner (storage first, like
   any prerequisite), then route 1. An obtained-but-uncalibrated locator
   whose data names no target cannot be GUI-selected by a companion;
   that is recorded and route 3 runs — no invented calibration.
3. Fallback: biome/xyz search — systematic ring/bearing legs
   (SearchPlan) checking the biome at each leg endpoint, habitat-ordered where habitat
   data exists. Exhaustion fails with the searched coverage named.

Item-data reading is generic: target id and x/z (optional y) are read
from whatever keys the locator mod wrote; no per-mod key table. A
locator naming a different target is not used for this target.

## Proof

- Unit: scope decision (biome/structure/xyz in, other excluded named),
  locator data parsing varied key names, route choice carried /
  obtainable / fallback / excluded.
- Scenarios: compass carried (declared locator item with target data)
  found and navigated; no compass fallback ring search finds biome;
  excluded target fails named with no wandering.
