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

## Checkpoint 2026-12-24 lane D: find/gather remaining tables

Evidence is code at dev 66ba826 (PR #206 merged); no new failure run is
claimed. Exact why per remaining table, hypothesis, falsifier:

1. Biome rarity targeting / red-sand prior. `habitatScore` orders ring
   bearings by loaded biome only; unseen pricing is `registerPriors`:
   logs 1.3, red_sand 10.0 by id, base-stone/dirt/sand 1.0, four ore
   tags 1.5, everything else flat unseen 10 (block) / 2 (mob). So a
   mooshroom prices like a cow and jungle log like oak: rarity is not
   in the price, which is why id tables accreted. Hypothesis: prior
   derived from habitat fraction (biomes of its best dimension whose
   spawn settings / placed features / carvers / structure overrides /
   surface rules contain the source, over that dimension's biome
   count) prices rare above common for every source kind, red sand
   included, with no id check. Falsifier: unit fractions varied
   (1, 1/2, 1/4, 1/20, 0) strictly monotone; arena glass/sand route
   never plans red_sand unseen while common sand route exists; beef
   route never plans mooshroom unseen over cow.
2. Loot exclusion table. Block stick/string (cobweb/tripwire) and mob
   stick/coal/iron/gold/diamond/emerald/redstone/lapis/raw ores/arrow,
   mooshroom-beef and non-spider-string are deleted at sampling, so a
   seen incidental source is unplannable and a modded equivalent needs
   a new table row. They existed because flat unseen-mob factor 2 made
   incidental loot outbid primary routes. Hypothesis: sampled yield +
   danger cost + rarity prior prices incidental loot honestly (witch
   stick, wither-skeleton coal, skeleton arrow, iron-golem ingot all
   lose to craft/mine; seen cobweb/dead-bush remain gatherable).
   Falsifier: planner unit cases for those four routings; arena stick
   order with logs and leaves in sight crafts, never strips leaves or
   hunts; string order with spider in sight hunts spider.
3. Generated-crafted set. `GENERATED_CRAFTED` (24 ids) decides which
   crafted-looking blocks count as worldgen material; a modded bulk
   block or a missing vanilla id silently loses its natural source.
   Hypothesis: placed-feature/carver/surface-rule config graphs derive
   bulk-generated blocks; structure-template palettes derive
   structure-placed blocks, which keep a seen-only dismantling source
   (hay, bookshelf, prismarine, obsidian) and never an unseen search.
   Falsifier: unit route derivation (bulk vs structure-only vs placed);
   arena packed-ice/hay seen gathered, unseen hay never searched while
   growing is available (existing falsifier stays green).
4. Search ring bound. `SearchPlan.MAX_RADIUS = 264` for every source:
   a common source is searched as far as a badlands-only one before
   exclusion, and a rare one is excluded at the same radius however
   sparse its habitat. Hypothesis: ring budget derived from habitat
   fraction (common exhausts early and falls to the next route, rare
   searches further, unknown keeps 264) bounds give-up by expected
   habitat density, coverage semantics unchanged. Falsifier: unit
   exhaustion legs varied by fraction, monotone, anchor/bearing order
   unchanged; existing beyond-bound sand/cane arenas still pass.
5. Area-harvest hardcoded jobs. WorkRunner predicates name sugar
   cane/bamboo/cactus, melon/pumpkin+stem, cocoa age, tall grass,
   snow layer, amethyst cluster; a modded column crop or cluster is
   unharvestable by area order. Hypothesis: one area-harvest decision
   from derived facts (family match, sampled drop, ripe age, column
   renewable base, stem fruit, replaceable plant, layer, max-yield
   variant) covers all six and modded equivalents; cocoa replant is
   the generic ripe-age replant. Falsifier: unit fact matrix varied
   (column base left, unripe left, bud left, placed fruit left);
   arena quantified cane/cocoa/snow/amethyst/grass routes stay green.
6. Shear/collect planner. INTERACT tool is always planned consumed
   per action, so 8 wool demands ~4 shears; entity interact removes
   the tool and hands back whatever the hand holds, and never absorbs
   the drops (wool on the ground is not collected by the step).
   Hypothesis: sampling derives tool-consumed vs tool-retained (hand
   still holds the tool after the real interaction: shears retained,
   bucket/bottle/bowl transformed); planner ensures a retained tool
   once and collects drops in the step. Falsifier: planner unit
   8 wool / 1 shears vs 2 milk / 2 buckets; arena shear 4 wool with
   one shears and multiple sheep, milk arena unchanged.

### Lane D falsifier run 51573553239 exact why (gate green, 11/16 scenarios)

- shovel snow / packed ice: block loot sampled with no tool in default
  state only, so tool-gated drops never become sources (snow layer
  needs a shovel, packed ice needs silk touch: sources=[] / snow_block
  only, blocked unseen). Tall grass likewise: seeds drop from the
  upper half, default-state sampling missed it, so wheat-seeds plan
  searched unseen short_grass (yield 0.083, radius 72/104) past the
  tall grass in sight. Fix derivation, not ids: sample state variants
  (age/half/layers/honey max) x tool variants (hand, correct-kind tool,
  shears), per-item max yield. Silk-touch-only self-drops remain a
  named gap: planner cannot represent a silk requirement yet, so the
  packed-ice arena is replaced by a shovel-gated generated block.
- habitat leather: cow hunt step failed (beef, no leather), replan
  chose RANCH cow at half mob cost plus a wheat-grow chain whose seed
  search (short_grass unseen) consumed the cap. Ranch cost 0.5x hunt
  underprices breed+grow+butcher; derivation: ranch action costs more
  than a hunt, POI herd factor is what makes ranching win at base.
- arrow craft: plan was correct (craft, skeleton not hunted) but the
  arena carried no crafting table, so it searched unseen oak_log in a
  flat arena to cap. Falsifier setup fix: carry the table; the loot
  pricing assertion is unchanged.
- Passed as designed: shear many/one shears, stick craft, sand route
  not red sand, habitat/waterside/search-beyond-bound, shear/milk/
  cane/pumpkin/cocoa/amethyst.

### Lane D run 51579978993: 14/16, snow layer + tall grass remain

Leather, arrow, snow-block, shear-many now pass. Snowball sources
still list only snow_block (blocked unseen) and tall-grass seeds
still plan unseen short_grass: tool/state variant sampling produced
no snow-layer or tall-grass source. Hypothesis: loot sampled with a
null entity context drops nothing / throws for these tables, unlike
mob sampling which passes a fake player. Falsifier: sample block
loot with the fake player as entity (same context execution uses);
snow and tall-grass arenas must pass, others unchanged.

### Lane D run 51583041747: snow fixed, tall grass + leather remain

Fake-player loot context fixed snow layer. Tall grass still plans
unseen short_grass; leather passed previous run (213s) and failed
this run at cap (cow spawn/leather chance variance, not a new route
in dump). Tall-grass exact why is not distinguishable from dump:
source absent vs sampled yield losing to short_grass. Only telemetry
ships next: block-source skip reasons and per-item source list for
seed-class items at reload, then rerun tall grass alone.

Tall-grass cause found in code: half-variant sampling compared the
enum value's toString to "upper"; the serialized name is the stable
form, so the upper-half state was never sampled and its seed drop
never became a source. Fix compares serialized name.

Tall grass seed chance is 12.5% either half, same as short grass.
Remaining causes are sampled-yield noise at 48 samples (route choice
between equal-yield sources flips on noise) and seen pricing: two
seen blocks factor 1.15 vs unseen common ~1.25, so in-sight barely
beats searching. Fix: 192 loot samples and seen factor capped 0.9
for any seen source (abundance tiers unchanged above that).

Dump sources list proves tall_grass/large_fern sources absent while
short_grass/fern exist: double-plant blocks are skipped whole, most
likely a variant-sampling exception discarding the block. Fix:
per-state sampling isolation so one bad variant never discards a
block's other states.

Sampling notes prove tall_grass/large_fern are generated, both half
states sampled, yet no drops from any tool variant: their loot does
not materialise through getDrops at the sampling origin. General
fallback: when sampling yields nothing, derive drops from the
block's loot-table data (item entries, chance and tool conditions),
so data-declared drops are sources even when sampling cannot see
them. Packed ice/blue ice remain silk-gated in that data and are
not claimed.

Loot-table fallback works: tall_grass source yield 0.125 exists.
Remaining exact why is twofold: plan was made before the first
seen scan (seen=0 for a plant four blocks away, unseen short grass
won), and the arena held one plant whose seed drop is 12.5%, so
even the right route usually yields nothing. Fix: scan seen on the
first tick, and the falsifier arena holds a patch of tall grass so
it proves the seen route rather than a coin flip.

Shear/milk exact why: plan and seen source correct (cow seen=1
factor 0.9), companion stops two blocks from the animal, but
interact approach demanded distance <=2 while candidate interaction
allows <=3; navigation to the animal's own cell stalls in that band
and the watchdog fails the step. Fix: approach threshold matches
interaction reach (3 blocks), one reach definition.
## Use held item / hunger / Navigate legs (2026-12-24 22:52 AEDT)

User evidence: potion/hunger/follow-portal were not primitives —
`useItemOn` only, potion loaded not drunk, hunger read the owner's food,
portal was POI/AreaKeeper travel, not a Navigate move. Exact why, from code
on dev 2d39379:

- Eating was `Survivor.eat()`: instant `heal(nutrition)`, shrink stack,
  bowl special-cased by id regex. No use duration, no drink, no potion,
  no milk, no totem; `Sustenance` decided but nothing executed its
  DRINK/CURE/HOLD_DEATH_SAVE actions.
- Hunger did not exist on the companion: `Vitals.ownerFood` was the
  owner's food level and `Instinct` fed the owner; the companion itself
  never got hungry, never regenerated or starved from food, and the
  planner never obtained food for it.
- Portal travel was a caller-side special: follow/come/goTo/explore/
  logistics each called `travelViaPortal(dim)` when dimensions differed,
  and `voxelWorld.clearCost` returned INF for portal cells unless already
  portal-travelling — the route planner could not price a portal move.
  Swim was already a costed ApproachPath move; follow used it only
  incidentally through gotoEntity in the same dimension.

### Use held item
Intent: use the held item the way a player right-clicks air: eat, drink,
or hold. Derivation: the item's use animation + components (food
nutrition/saturation/effects, potion effects, cure, death-save) as the
platform reports them — never an id table, never a per-item executor.
One executor: hold in the derived hand (death-save in offhand, consumable
in main), use for the item's use duration, finish through the item's own
finish-using behaviour (effects, cure, remainder container), then apply
the player-only consequence the game does not apply to a mob: nutrition
into the companion's own hunger. Sustenance/planner state intent only.
Falsifiers (varied): food restores own hunger not instant health,
drinkable potion applies its effect and leaves the bottle, milk cures,
totem held in offhand saves from lethal damage, harmful food refused.

### Hunger (companion body state)
The companion has its own food level (0..20), saturation and exhaustion,
persisted with it and carried across dimensions. Exhaustion accrues from
activity like a player's (moving, sprinting, swimming, jumping, taking
damage, regenerating); crossing the threshold spends saturation, then
food. Food >= 18 regenerates health at exhaustion cost; food 0 starves
toward 1 health. Sustenance and the planner read this state, never the
owner's. Hungry with nothing consumable carried, the planner obtains
food through the quantified-obtain planner (candidates derived from item
nutrition data, cheapest adequate route by planner cost) — no food id
table, no vague "get food" order: X amount of a chosen item.
Falsifiers: hunger drops under activity, eating own food raises it,
planner obtains food when hungry and none is carried, owner hunger
changing does not change companion decisions.

### Navigate legs: portal + swim as costed moves
Navigate intent carries dimension: reach (dimension, cell/entity).
One route is legs in one costed plan: same-dimension ApproachPath legs
(walk/dig/bridge/pillar/swim/climb — swim priced per cell, already) and
portal transit legs (approach the portal cell through ApproachPath with
the portal cell priced as a move, stand in it, dimension changes,
replan the next leg on the other side). A portal cell is never a free
passage cell in a same-dimension route (dimension change is a priced
consequence, not a shortcut the planner takes by accident); it is a
move only when the route's target dimension differs or the goal cell is
the portal itself. Follow/come/goTo state (owner/place dimension+cell)
to Navigate and nothing else: no teleport, no caller-side portal
special, AreaKeeper chunk-keeping is route infrastructure inside the
portal leg, not a caller concern.
Falsifiers: follow owner through a portal to the other dimension,
follow across water (swim leg in the same plan), goto a place in
another dimension via portal, same-dimension route does not cross a
portal it passes.


Merge exact why (run 51596869513): dev dig-derivation assumed
totals held raw sample sums; lane D totals hold per-sample yield.
Merged code divided yield by SAMPLES again, so every tool looked
materially better than hand, overwrote yields to toolYield*SAMPLES
(192) and declared bare kind tools the planner cannot obtain
("can't find the tool for minecraft:sugar_cane", 8 scenarios).
Fix: one totals semantics (per-sample yield) in the merged loop,
tool declared as kind:wood.
