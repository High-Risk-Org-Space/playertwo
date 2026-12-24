# Primitive components spec

User direction 2026-12-24 20:42 AEDT: spec the general primitives as
components first, then rebuild callers on them.

Root cause this replaces: primitives are methods inside a 10,345-line
`EntityBody`; callers (WorkRunner, Survivor, Explorer, DragonFight,
EnchantWork, SmelteryWork, Logistics, AreaKeeper, Graves) each add guards
and exception tables, so "dig" behaves differently depending who asked.
Audit: `docs/general-capability-spec.md` — no primitive universal.

## Component rules (every primitive)

1. One component owns the primitive. Callers state intent (target, count,
   constraints the *player* set) and receive a result; callers cannot add
   guards that change primitive semantics. A caller needing different
   behaviour means the component contract is incomplete — extend the
   contract, never fork the behaviour.
2. Derivation over tables: registries, block/item tags, loot sampling,
   biome/dimension data, recipe data. A hardcoded id list bounding a
   primitive is a defect to remove, or a named exception in the capability
   matrix — never silent.
3. Every call records decision reason: intent, chosen means, why, outcome.
   Repeats collapse in the dump; identical re-production on unchanged
   state is refused at production with recorded cause (root-mechanisms
   spec), ban is safety net only.
4. Executing a planned step must not alter remaining plan without outside
   influence or chance outcome; every plan/path change records cause class
   (outside / chance / self-induced). Self-induced is a defect.
5. Storage is planner-owned: scanned and used first at plan time; chest
   fetch is an ordinary plan step. No per-step readiness patching.
6. Idle during an ordered goal means the goal already failed: tests catch
   idle-enter immediately and fail with dump. Idle is never a fallback.
7. Failure is a value: component returns FAILED with concrete problem
   (what, where, blocked reason per direction where spatial), never
   silent retry, never wander-as-progress.
8. Progress is measurable state change (position, inventory, target
   health, coverage), recorded; activity without progress fails fast.
9. Caps are game ticks/days, progress-based where the game is chance-based.
10. A primitive is "can do" only when varied falsifiers pass (materials /
    mobs / contexts varied) and no exception table bounds it. One arena
    example proves that example.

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
Intent: realise a layout (blueprint or player-specified cells) at anchor.
Arbitrary cell list is the primitive; named blueprints are data over it.
Materials planner-aggregated, missing gathered, placement via Place with
state, scaffold via Navigate, progress per cell recorded.
Falsifiers: arbitrary layout, oriented blocks, build over water/height,
partial materials.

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
