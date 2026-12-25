# Architecture, taxonomy & primitive contracts

Every companion behaviour belongs to **eleven Physical categories**, with **State management** kept separate. Goals do not own private executors: every goal is a composition of those categories and primitives (`core/src/main/java/dev/playertwo/core/category/Composition.java`).

For the live implementation status and current limits of each category, see [topology.md](topology.md). For per-method ownership inside `EntityBody.java`, see [entitybody-topology-map.md](entitybody-topology-map.md).

## The eleven categories (plus State management separate)

| Category | Covers |
|---|---|
| Navigation | Move to a place/entity/coordinate, any terrain: swim, climb, pillar, bridge, breaking/scaffolding as costed moves |
| Breaking | Break blocks with an adequate tool |
| Placing | Place block items with intended state/facing; a multi-block structure is placing driven by a planner or mod recipe layout, formed if needed |
| Finding | Locate biome, coordinate, structure, block, entity, container contents; compass/eye triangulation |
| Fighting | Fight and kill a mob, by its traits |
| Ranching | Lure, pen, breed, cull, gather from animals (milk, shear, honey) |
| Farming | Grow plants: plant, tend, wait, harvest, replant |
| Crafting | Recipes through menus, including smelting/processing/repair/combining at a station |
| Inventory | Store, retrieve, equip adequate gear, stocking/restock, deliver, sort |
| Using | Eat, drink, throw, hold, cast, shoot a held item |
| Interaction | Use a standing block: enchanting table, anvil, grindstone, bed, door, machine, altar, container |
| State management (separate) | Follow/come/stay, hunger and vitals, current goal/order state — the state the categories run under, not a behaviour category |

No other behaviour category exists:
- There is no **enchanting** category and no **obtain** category: both are goals composed above.
- There is no **build** category: building a structure is Placing driven by a planner or mod recipe layout.
- Crafting includes smelting/processing/repair; station interaction inside a craft is Interaction machinery priced and sequenced by the planner.

## Goal composition

`Composition.java` is the executable form of this table; `Companion` records the composition in the decision trace when a goal starts. Prerequisites are obtained through the one planner (storage first) for every composition.

| Goal | Composition (categories in order) |
|---|---|
| Obtain X of Y | Planner composition: Inventory (storage first), else Finding + Breaking / Fighting / Ranching / Farming / Crafting / Placing, per priced source |
| Follow / Come / Stay / GoTo | State management + Navigation (follow repeats; come arrives and stops) |
| Sleep | Inventory (obtain bed if none standing) + Placing + Interaction (bed) + State management (wait/wake) |
| Enchant | Inventory (item, lapis, table/bookshelves; Crafting/Finding/Breaking via planner) + Navigation + Interaction (table); wanted outcome: repeat (reroll) or Crafting (anvil combine/repair) |
| Anvil / Grindstone | Inventory (item, repair material/second copy) + Interaction; repair/combine itself is Crafting |
| EncodePattern | Inventory (blank pattern) + Interaction (pattern provider) |
| Smeltery | Finding/Navigation + Interaction (controller) + Inventory (cast output) |
| Sacrifice / ChargeOrb | Inventory (dagger/orb) + Navigation + Interaction (altar) + Using (eat to recover) |
| Flatten | Navigation + Breaking (per cell above the mark) + Inventory (collect drops) |
| Refuel | Inventory (fuel) + Navigation + Interaction (feed burners) |
| Unload / Deliver / Scan | Navigation + Inventory (store / deliver / look into containers) |
| Explore | Finding + Navigation legs |
| Retrieve | Finding (death spot) + Navigation + Inventory (pick back up) |
| DragonFight | Navigation + Breaking/Placing (crystals, perch) + Fighting + Using, composed |
| RespawnDragon | Crafting (end crystals) + Placing (four on portal edges) |
| Build | Inventory (materials aggregated via planner) + Navigation + Placing per cell, driven by the planner/mod recipe layout; Interaction/Using for forming tools |
| Farm (legacy vague) | Refused with clarification: production is Obtain (Farming inside the planner), item + amount required |
| Job / Duty | A schedule over compositions; the job name is an order label, never an executor |

Planner steps expand to categories/primitives:
- `Step.Gather`: `BLOCK` -> Finding+Navigation+Breaking; `MOB` -> Finding+Navigation+Fighting; `INTERACT` -> Navigation+Ranching; `RANCH` -> Ranching; `GROW` -> Farming; `FISHING` -> Navigation+Using; `CHEST`/`PEER` -> Inventory.
- `Step.Craft`: Inventory+Navigation+Crafting (station interaction inside).
- `Step.Build`: Placing driven by the layout (cell by cell).

Jobs map onto the same categories: `farm/sugarcane/melon/cocoa/honey/grass/snow` -> Farming; `trees/break/amethyst` -> Breaking; `shear/milk/breed` -> Ranching; `butcher` -> Ranching+Fighting; `fish` -> Using; `guard` -> State+Navigation+Fighting; `collect/fill/empty/provide/keep/haul/sort` -> Inventory; `torch` -> Placing; `extinguish` -> Breaking/Using; `use` -> Interaction; `brew/refuel` -> Crafting. Production jobs stay refused as vague orders.

## Packages & ComponentMap

`core/src/main/java/dev/playertwo/core/category/ComponentMap.java` assigns every main-source class in `core` and `mc-common` to one category, `GOAL` (goal/planner/brain layer), or `INFRASTRUCTURE` (chat, menus, telemetry, persistence, rendering). `CategoryCompositionTest` scans both source trees and fails if any class is unmapped or stale.

| Package | Category / layer |
|---|---|
| `core/nav` | Navigation |
| `core/category/finding`, `core/prospect` | Finding (ore depth for Breaking) |
| `core/blueprint`, `core/machine`, `core/category/placing` | Placing (layouts and machine connections) |
| `core/storage`, `core/category/inventory`, `core/work` (`InventoryPolicy`) | Inventory |
| `core/survival` | Split by class: Breaking, Fighting, Using, Inventory, State |
| `core/category/interaction`, `core/progress` | Interaction (table offers), State (experience) |
| `core/category/state` | State management (`Hunger`) |
| `core/event` | Event overlay (`EventQueue`, `FactEvent`, `StateDecider`) |
| `core/knowledge`, `core/adapter`, `core/plan` | Planner/goal layer (recipes, sources, station declarations, composition) |
| `core/brain` | Goal layer (goals, dispatch, parser) + State |
| `core/work` (`Jobs`, `Orders`, `Schedule`, `Pois`) | Goal layer + Finding (POIs) |
| `core/report`, `core/telemetry`, `core/llm`, `core/game` | Infrastructure |
| `mc-common` | Split by class in `ComponentMap`; `mc/category/*` owns extracted handlers; `EntityBody` methods are mapped in [entitybody-topology-map.md](entitybody-topology-map.md) |

## Taxonomy & component rules

### Taxonomy rules
1. No new executor, step type, source kind, job, or menu category may be named after a goal or outcome. New capability = a new composition, or a justified new primitive with varied falsifiers.
2. Planner steps expose `primitives()`; the brain records the primitive expansion in the decision trace for every step it executes.
3. Goal dispatch in `Companion` goes through `Body.execute(Primitive)`. Nothing above `Body` calls goal-named platform methods directly.
4. A desired outcome is a RepeatUntil/Choice composition with a bounded attempt count and a recorded reason per attempt — never a terminal failure on the first unwanted chance outcome, and never an unbounded retry on unchanged state.
5. Prerequisites (item, station, consumables, levels, repair material) are Obtain sub-goals through the one planner, storage first, for every composition.

### Component rules (every primitive)
1. **Single owner:** One component owns each primitive. Callers state intent (target, count, player constraints) and receive a result; callers never add guards that fork primitive semantics.
2. **Derivation over tables:** Use registries, block/item tags, loot sampling, biome/dimension data, and recipe data. A hardcoded ID list bounding a primitive is either a defect to remove or a named exception in [topology.md](topology.md) — never silent.
3. **Recorded decisions:** Every call records intent, chosen means, why, and outcome. Repeats collapse in dumps; identical re-production on unchanged state is refused at production ([planner-and-stability-spec.md](planner-and-stability-spec.md)).
4. **Plan stability:** Executing a planned step must not alter the remaining plan without outside influence or chance outcome; every change records cause class (`outside` / `chance` / `self-induced`).
5. **Planner-owned storage:** Storage is scanned and priced at plan time; chest fetch is an ordinary plan step, not per-step readiness patching.
6. **Idle is failure during goals:** Idle during an ordered goal fails tests immediately with a dump; idle is never a fallback.
7. **Failure is a value:** Components return `FAILED` with a concrete problem (what, where, blocked reason per direction where spatial), never silent retry or wander-as-progress.
8. **Measurable progress:** Progress is state change (position, inventory, target health, coverage); activity without progress fails fast.
9. **Evidence-based caps:** Caps are game ticks/days, progress-based where chance-based.
10. **Varied falsifiers:** A primitive is "can do" only when varied falsifiers pass across materials/mobs/contexts and no exception table bounds it. One arena example proves only that example.

## Contracts

### Navigate
Intent: reach cell/entity/area, any range, any terrain.
Means in one costed plan: walk, sprint, jump, swim, dive, climb
(ladder/vine/scaffolding), dig, pillar, bridge, stair, door/gate open,
boat/mount where derived available. Digging is a costed move, not a
fallback. No cell type refused by table: lava/fluid/portal/block-entity
cells are priced by consequence (damage, dimension change, destruction),
not banned; a route that would kill or strand is infeasible with reason.
Ownership: placed scaffold is recorded by the component and torn down or
left by recorded decision; never dig own scaffold unless route says so.
Result: arrived / failed with per-direction blocked reasons + block map.
Falsifiers: random-terrain seeds varied, water/cliff/cave/city/long,
ladder/vine shaft, lava-adjacent, death = FAIL immediately.

### Dig
Intent: remove block at cell, optionally keep drops.
Component selects right tool from carried/stored (planner ensures
adequacy before), including shears/silk-touch derivation from block tags
and loot rules; passage digging that would lose required drops is priced
as such in navigation, never silently lossy. Never dig straight up/down
without support check (falling block, fluid, void below priced).
Unbreakable (bedrock-class, derived from destroy time) fails with reason.
Falsifiers: varied materials/tools, ore with/without right tier, leaves
shears, gravel/sand column, fluid-adjacent, block-entity.

### Place
Intent: place block item at cell with intended state (facing, support,
waterlogged derived from placement rules, not default-state only).
Any carried block item is placeable; scaffold choice is cheapest adequate
full-cube (or derived support) block, teardown recorded. Placement that
needs support first places support via Navigate/Place recursively.
Result: placed with state read back / failed reason (no support, occupied,
protected, no item).
Falsifiers: glass-only scaffold, torch/sign/door/stair orientation,
falling block, block needing support face, place order by name.

### Find / search
Intent: locate item/block/mob/habitat not currently seen.
Habitat derived from biome/dimension data (spawn settings, placed
features, terrain families); biome targeting, not dimension-only.
Systematic ring/bearing coverage from original anchor, leg outcomes
recorded, random legs never override ring leg, exhaustion relocates
anchor with budget, exclusion only after budget. Seen sources always
gatherable regardless habitat derivation.
Falsifiers: beyond-bound sand/sugar cane/calcite, wrong-dimension source
never searched, mob habitat, structure-only seen-only.

### Gather / harvest
Intent: obtain N of item from a source kind (block, mob, ranch, grow,
chest, craft, cast, interact, shear/collect derived from loot/interaction
data). Planner aggregates total need once; extra yield = done.
Harvest leaves renewable supply (replant saplings/seeds, leave breeding
pair) by derivation from growth rules.
Falsifiers: log species varied, shear sheep, milk, honey, crop ripe/
unripe, tree replant.

### Hunt / kill
Intent: kill mob(s) for loot or defence, any species.
Tactics derived from mob attributes (health, damage, speed, ranged,
flight, teleport, explosion, armour) — no species table. Equipment
adequacy from target threat (weapon tier, armour, shield, ranged).
Bosses are high-threat, not excluded; fight components (dragon) compose
Navigate/Dig/Place/Hunt, no private movement.
Falsifiers: passive, hostile melee, ranged, flying, teleporting,
explosive, water mob, boss-class arena.

### Lure / breed / ranch
Intent: bring animals to a place, breed, keep herd.
Lure: tempt item derived from breeding/food data, lead where item
exists, pen/gate placement via Place, pathing herd via Navigate.
Breed: ready adults derived from age/love state; herd brought home to
POI, not only where found. Never breed below replacement pair.
Falsifiers: cow/pig/sheep/chicken lure across terrain/water, pen entry,
breed to count, ranch production near base.

### Craft
Intent: execute recipe N runs at required station.
Recipe types derived from recipe data/adapter declaration; unknown type
fails naming type, never silently unplannable. Station readiness:
standing station used, else planner crafts/places it. Components not
lost by synthetic menus: inputs consumed = recipe, output read back.
Falsifiers: shaped/shapeless/smelting/stonecutting/smithing/brewing/
modded adapter, station absent, partial ingredients in storage.

### Smelt / process
Intent: process inputs through station (furnace family, machines).
Fuel derived from fuel data (burn time), any fuel item; batch sizing by
replacement cost. Machine sides from recipe needs six-side grid, no
hardcoded sides; conduits/grouped placement optimise existing layout.
Falsifiers: varied fuels, blast/smoker, machine with sided IO, refuel.

### Build
Two different things share the goal type; only one is a build capability.

Regular building: realise a stated layout (shelter, arbitrary
`build layout` cells) at anchor. That is repeating the Place primitive;
it proves Place repeated, never build capability. Arbitrary cell list is
the primitive; materials planner-aggregated, missing gathered, placement
via Place with state, scaffold via Navigate, progress per cell recorded.

Build capability: construct a modded multi-block structure following its
recipe. The recipe is data — an adapter pack declares `structures`:
required cells (block, position, orientation state), an optional forming
finish (tool used on a cell until it becomes the formed block), and the
formed validation pattern that must read back standing. One derivation
turns a declaration into the build goal; the planner obtains the
materials, Place places the cells, and success requires the formed
pattern verified against the world, naming expected vs found on mismatch.
No structure-specific executor, no per-structure cell table in code for a
declared structure. A declaration with no formed pattern is refused: it
is regular building. Single-block machines plus a declared setup
arrangement (Industrial Foregoing plants) are regular building + setup,
not formed multi-block recipes.
Falsifiers: varied multi-block structures, different mods/shapes
(Tinkers' smeltery oriented drains/controller, IE coke oven hammer-formed
cube planned from a product order, Botania terra plate flat pattern),
each build-then-use with the formed-pattern log required; an invented
declaration deriving with no code knowing it; refused declarations
(no formed pattern, duplicate cell, finish outside the pattern).
Denominator stated where a shape cannot run in the harness.

### Store / retrieve
Intent: deposit/withdraw N of item, know stored contents.
Containers derived from block-entity/container data, not name regex.
Remembered contents refreshed on glance/open, staleness recorded;
range is Navigate cost, not a hard limit. Deposit excess, withdraw
before gathering (planner-owned), reserved/stock rules honoured.
Falsifiers: chest/barrel/shulker/modded container, full container,
stale memory, far storage.

### Equip
Intent: wear/wield adequate gear for task threat and tool need.
Adequacy derived: tool tier vs block, weapon damage/speed vs mob,
armour/shield/enchant protection vs threat, durability replacement cost
counting all adequate tiers. Worn/offhand counted in inventory.
Falsifiers: sword/axe/bow/trident adequacy, armour before endermen,
tool about to break mid-task.

### Eat / heal / survive
Intent: maintain health/hunger, react to hazards.
Food derived from nutrition data (golden apples edible), hunger model,
potion/milk/totem derived from effects. Survival reflexes compose
Navigate/Dig/Place (escape, pillar, water bucket) with recorded reason;
never idle/follow during unresolved ordered goal.
Falsifiers: hunger, poison/fire/fall/drowning, low health mid-hunt.

### Swim / climb / pillar / bridge
Subsumed by Navigate means; listed because audit found gaps: climbable
blocks (ladder/vine/scaffolding) are route moves with cost; pillar
finishing (near-top) must complete or fail with reason, no cycle;
bridge teardown recorded. No teleport fallback in any primitive —
teleport is a player-visible failure, test FAIL.
Falsifiers: ladder/vine shaft, deep water, pillar to exact height,
bridge gap varied widths.

### Sleep
Intent: sleep in bed at night, set respawn.
Bed derived from block data, placed via Place, sleep when game allows,
wake recorded; respawn set independent of wool carried (planner obtains
bed like any item).
Falsifiers: night sleep, day refusal reason, bed absent -> obtain.

### Interact
Intent: use block/entity (station, machine, villager, portal, bed,
door, lever) with held item where recipe/interaction data requires.
Held-equipment alternatives declared on source, planner storage-first.
Falsifiers: enchant/brew/anvil/grindstone, portal entry, trade,
machine GUI process.

### Follow / come / stay
Intent: follow owner at distance, come to owner/place, stay put.
Come terminates on arrival; follow re-paths via Navigate, no teleport;
stay holds position, survival reflexes only. Dedicated scenarios.
Falsifiers: follow across terrain/water/height, come exact arrival,
stay while owner moves away.

### Quantified obtain
Intent: X amount of X item through one planner.
Sources: chest, harvest, plant-and-wait, gather, craft, cast, hunt,
ranch, trade, interact — priced honestly (known farming beats unseen
hay/village; habitat/waterside/surface/prospect search kinds declared).
No vague orders. Depth/node bounds are resource limits reported as
problem, not silent infeasibility; cyclic production detected and named.
Falsifiers: random quantified goals, storage-first, aggregation,
extra-yield-done, identical-plan production refusal.

## Rebuild order (dependency)

1. Navigate + Dig + Place (movement substrate; pillar near-top stall is
   first falsifier) — callers Survivor/Explorer/DragonFight/WorkRunner
   movement deleted onto it.
2. Find/search + Gather (source execution on substrate).
3. Hunt/kill + Lure/breed + Equip + Eat/survive.
4. Craft + Smelt/process + Interact + Store/retrieve.
5. Build + Sleep + Follow/come/stay.
6. Quantified obtain planner audit over rebuilt primitives; segments as
   proof only after primitives pass varied falsifiers.

Each stage: contract in code (component interface in core, implementation
in mc-common), caller guards deleted, varied falsifiers in CI, exact why
per failure in checkpoint before behaviour push, merge only on falsifier
pass. EntityBody shrinks stage by stage; no new behaviour added to it.

## Proof standard

- Varied falsifier per primitive in CI (scenario tags), denominator
  stated (materials/mobs/contexts tried).
- Capability matrix updated only from falsifier evidence.
- Segments/whole chain are integration proof after primitives, never a
  substitute: a segment pass does not make a primitive universal, a
  segment failure names the primitive contract gap.

## Falsifiers & remaining exceptions

- **Core unit falsifiers:** `CategoryCompositionTest` (every `core` and `mc-common` class mapped in `ComponentMap`; exactly 11 categories + State separate) and `TaxonomyCompositionTest` (goals compose primitives; planner steps expose `primitives()`; no goal-named executors).
- **EntityBody map check:** `tools/ci/check_entitybody_map.py` runs in `pr-fast.yml` and `build.yml` and fails if `EntityBody.java` and [entitybody-topology-map.md](entitybody-topology-map.md) disagree.
- **Remaining named exception:** `WorkRunner` / `Survivor` / `EntityBody` still share some Fighting/Ranching/Farming logic pending open PR **#208** (`primitives/hunt-lure-breed-grow`). (PR #209 `primitives/find-gather-remaining` is already merged on `dev`.)
