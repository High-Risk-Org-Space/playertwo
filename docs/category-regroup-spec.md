# Category regroup: goals compose categories

What it does: sorts every companion behaviour into exactly eleven
categories, with state management kept separate, and makes every goal a composition of those categories
instead of its own executor. Example: "enchant this sword" is not an
enchanting executor; it is inventory (fetch sword and lapis
from storage, or craft/break them through the planner) plus interaction
(use the enchanting table), repeated or combined on an anvil
until the wanted outcome. "Get 64 dirt" (obtain) is likewise a goal the
planner composes from breaking/finding/crafting/ranching/farming/inventory, never a
category.

## The eleven categories (exactly these), plus state management separate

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

No other category exists. In particular there is no enchanting category
and no obtain category: both are goals composed above. There is no build
category: building a structure is placing driven by a planner or mod
recipe layout. Crafting includes smelting/processing/repair, so there is
no smelt executor category either; the station interaction inside a craft
is interaction machinery, priced and sequenced by the planner.

## Checkpoint: exact why (dev a87deb0, before this change)

Hypothesis: the code is organised by goal names and historical packages,
not by these categories, so the same category is split across packages
and goal-named executors hide their prerequisites and retries.

Quoted evidence from code at dev a87deb0:

1. `Body` (core/brain) declares one method per goal name:
   `enchant(...)`, `anvil(...)`, `grindstone(...)`, `sleep()`,
   `smeltery(...)`, `dragonFight()`, `sacrifice(...)`, `flatten()`,
   `refuel()`, `gather(...)`, `craft(...)`, `build(...)`, `job(...)`.
   `Companion.tick` dispatches each `Goal` to its namesake method, so
   "enchant" reads as one action; its prerequisites (item, lapis,
   levels, table, bookshelves) are re-derived inside
   `Companion.tickInteract` and `EnchantWork`, not composed.
2. Planner steps are three composition nodes, not categories:
   `Step.Gather`, `Step.Craft`, `Step.Build`. A mined block, a killed
   mob, a bred animal and a grown crop are all "Gather", separated only
   by `Source.Kind` {BLOCK, MOB, INTERACT, RANCH, GROW, FISHING, CHEST,
   PEER} and a switch inside `EntityBody.gather`. Storage retrieval
   (inventory) is a Gather too.
3. Packages cut across categories: `core/survival` mixes dig
   (DigToolChoice), inventory (EquipAdequacy), use item (UseHeldItem,
   Sustenance), kill (MobTactics) and state (Hunger, Vitals, Instinct);
   `core/work` mixes inventory (Restock, InventoryPolicy), find
   (Pois) and goal scheduling (Jobs, Orders, Schedule);
   `core/progress` holds Enchanting (interaction offer choice)
   beside Experience; `mc-common` is one flat package of 35 classes
   spanning every category, with `EntityBody` alone at 11,034 lines
   implementing most executors for all eleven categories.
4. Jobs are a second taxonomy beside goals: `Jobs.ALL` (farm, trees,
   breed, butcher, brew, guard, haul, …) with `Jobs.skillOf` mapping to
   farming/mining/husbandry/combat/fishing/crafting/hauling — none of
   which are the eleven categories plus separate state management.
5. Tests run unsharded: the `scenario` job in `.github/workflows/
   build.yml` runs every scenario matching the marker on one machine,
   one after another in a single server (259 base scenarios at
   a87deb0, counted by enumerating `tools/ci/scenarios.py` definitions);
   the nightly uses 4 machines, each running whole suites.

Falsifier: a mapping that assigns every existing executor, goal, step,
source kind, job and component class to the eleven categories plus separate state management (or to
the goal/planner layer, or to infrastructure that is not behaviour),
with no goal-named category; composition of every goal from categories
only, checked exhaustively in core tests; and a CI matrix where each
machine runs 4–10 scenarios with at most 10 machines at once. If some
behaviour needs a twelfth category, the hypothesis is wrong and that
category must be justified as a player action, not an outcome.

## Mapping: goals compose categories

`core/category/Composition.java` is the executable form of this table;
`Companion` records the composition in the decision trace when a goal
starts. Prerequisites are obtained through the one planner (storage
first) for every composition.

| Goal | Composition (categories in order) |
|---|---|
| Obtain X of Y | Planner composition: inventory (storage first), else finding + breaking / fighting / ranching / farming / crafting / placing, per priced source |
| Follow / Come / Stay / GoTo | State management + navigation (follow repeats; come arrives and stops) |
| Sleep | Inventory (obtain bed if none standing) + placing + interaction (bed) + state management (wait/wake) |
| Enchant | Inventory (item, lapis, table/bookshelves; crafting/finding/breaking via planner) + navigation + interaction (table); wanted outcome: repeat (reroll) or crafting (anvil combine/repair) |
| Anvil / Grindstone | Inventory (item, repair material/second copy) + interaction; repair/combine itself is crafting |
| EncodePattern | Inventory (blank pattern) + interaction (pattern provider) |
| Smeltery | Finding/navigation + interaction (controller) + inventory (cast output) |
| Sacrifice / ChargeOrb | Inventory (dagger/orb) + navigation + interaction (altar) + using (eat to recover) |
| Flatten | Navigation + breaking (per cell above the mark) + inventory (collect drops) |
| Refuel | Inventory (fuel) + navigation + interaction (feed burners) |
| Unload / Deliver / Scan | Navigation + inventory (store / deliver / look into containers) |
| Explore | Finding + navigation legs |
| Retrieve | Finding (death spot) + navigation + inventory (pick back up) |
| DragonFight | Navigation + breaking/placing (crystals, perch) + fighting + using, composed |
| RespawnDragon | Crafting (end crystals) + placing (four on portal edges) |
| Build | Inventory (materials aggregated via planner) + navigation + placing per cell, driven by the planner/mod recipe layout; interaction/using for forming tools |
| Farm (legacy vague) | Refused with clarification: production is Obtain (farming inside the planner), item + amount required |
| Job / Duty | A schedule over compositions; the job name is an order label, never an executor (mapping below) |

Planner steps: `Step.Gather` by source kind — BLOCK:
finding+navigation+breaking; MOB: finding+navigation+fighting; INTERACT:
navigation+ranching; RANCH: ranching; GROW: farming; FISHING:
navigation+using; CHEST/PEER: inventory. `Step.Craft`:
inventory+navigation+crafting (station interaction inside). `Step.Build`:
placing driven by the layout (cell by cell).

Jobs: farm/sugarcane/melon/cocoa/honey/grass/snow → farming;
trees/break/amethyst → breaking; shear/milk/breed → ranching; butcher →
ranching+fighting; fish → using; guard → state+navigation+fighting;
collect/fill/empty/provide/keep/haul/sort → inventory; torch → placing;
extinguish → breaking/using; use → interaction; brew/refuel → crafting.
Production
jobs stay refused as vague orders (see Farm above).

## Mapping: packages and components

`core/category/ComponentMap.java` assigns every main-source class in
`core` and `mc-common` to one category, or to GOAL (goal/planner/brain
layer), or INFRASTRUCTURE (not behaviour: chat, menus, telemetry,
persistence, rendering). A core test scans both source trees and fails
if a class is unmapped or a mapping is stale, so new executors cannot
appear outside the taxonomy.

Package summary (primary category; ComponentMap is per class):

| Package | Category / layer |
|---|---|
| core/nav | Navigation |
| core/explore → core/category/finding | Finding |
| core/prospect | Finding (ore depth for breaking) |
| core/blueprint, core/machine | Placing (layouts and machine connections) |
| core/storage, core/work (Restock/InventoryPolicy) | Inventory |
| core/survival | Split by class: breaking, fighting, using, inventory, state |
| core/progress | Interaction (table offers), state (experience) |
| core/knowledge, core/adapter | Planner/goal layer (recipes, sources, station declarations) |
| core/plan | Planner/goal layer (composition) |
| core/brain | Goal layer (goals, dispatch, parser) + state |
| core/work (Jobs/Orders/Schedule/Pois) | Goal layer + finding (POIs) |
| core/report, core/telemetry, core/llm, core/game | Infrastructure |
| mc (flat) | Split by class in ComponentMap; EntityBody/WorkRunner/Survivor span categories (see exceptions) |

## What changed here

- `core/category/Category.java`: the eleven categories plus separate state management, exactly.
- `core/category/Composition.java`: every Goal, Step, Source.Kind and
  job decomposed into categories; exhaustive switches, so a new goal
  cannot compile without a composition.
- `core/category/ComponentMap.java`: every component class mapped;
  completeness enforced by test against the source trees.
- `Body.interact(station, item, option)`: the interaction dispatch. `Companion` sends enchanting-table, anvil, grindstone
  and bed goals through it; the goal-named `Body` methods remain only
  as the platform implementation behind that dispatch until
  `EntityBody` can be split (exception below). Nothing above `Body`
  calls them for those goals any more.
- `Companion` records each goal's category composition in the decision
  trace at goal start.
- Package moves for components whose referencers are not in the open
  PRs below: `core/explore/Exploration` → `core/category/finding/`,
  `core/machine/MachineGroupLayout` → `core/category/placing/`,
  `core/work/Restock` → `core/category/inventory/`,
  `core/survival/Hunger` → `core/category/state/`,
  `core/progress/Enchanting` → `core/category/interaction/TableOffers`
  (goal-named class deleted; choosing between table offers is
  interaction support), `mc/SwimMoveControl` →
  `mc/category/navigation/`, `mc/Bag` → `mc/category/inventory/`
  (both widened to public; the flat mc package was package-private).
  `mc/Graves` stays: it reads package-private fields across
  CompanionEntity/WorldData/RosterStore, so moving it means widening
  that whole surface — part of the EntityBody split below.
- CI sharding: `tools/ci/shard_scenarios.py` enumerates the scenario
  definitions for the requested set/module, takes those matching the
  marker regex, and partitions them into shards of 4–10 scenarios
  (a matched set of ≤10 stays one shard). `build.yml` runs a prepare
  job that emits the shard matrix, then the scenario job as a matrix
  with `max-parallel: 10` — at most 10 machines at once, each running
  4–10 scenarios, each shard selecting exactly its scenarios by an
  anchored name regex. Playthrough without a scenario regex is one
  whole-chain run and is not sharded.

## Falsifiers

Core (`CategoryCompositionTest`): exactly eleven categories plus
separate state management, none named for enchanting/obtain/build;
every Goal type, Source.Kind, Step type and Jobs.ALL entry composes
from categories only; varied shapes — enchant goal is
inventory+navigation+interaction+crafting (not a category), obtain
composes planner categories, sleep is
inventory+placing+interaction+state, dragon fight is
navigation+breaking/placing+using+fighting, ranching/farming/crafting/
placing steps map to their categories, follow/come/stay are
state+navigation; ComponentMap
covers exactly the classes in both source trees; interaction
dispatch routes table/anvil/grindstone/bed and refuses unknown
stations.

CI (`tools/ci/test_shard_scenarios.py`, run in the gate): shard sizes
are 4–10 for matched counts 11, 40, 100 and 259; shards are disjoint
and complete; each shard regex matches exactly its scenarios and no
others; enumeration of the base set finds the real scenario list
(unique names, >200 at a87deb0) including dynamically named ones.

In-game scenario proof is unchanged behaviour (dispatch routing only);
the sharded matrix itself is exercised by running this branch's
scenario job with a marker matching more than ten scenarios.

## Named exceptions (blocked on open PRs #208/#209)

Open at a87deb0: #208 (hunt/lure/breed/grow), #209 (find/gather) and
#215 (declared multi-block structure recipes; touches Blueprints,
Companion, Goal, EntityBody) touch `EntityBody`, `KnowledgeLoader`, `Survivor`, `MobTactics`,
`SeenIndex`, `Knowledge`, `Source`, `ToolCatalog`, `Planner`,
`SearchDerivation`, `SearchPlan`, `WorkRunner`, `tools/ci/
scenarios.py`, the adapter data, and the primitive/general/search
specs. Those files are not edited here. Consequences, not hidden:

- `EntityBody` (11,034 lines) still implements most category executors
  in one class, including goal-named `enchant/anvil/grindstone/
  smeltery/dragonFight/job/gather` methods and the per-source-kind
  gather switch. The split has started ahead of #208/#209/#215 merging
  (user priority): `docs/entitybody-topology-map.md` assigns every one
  of its 418 methods to exactly one topology owner (eleven categories,
  Perception Sight/Memory/Recognition, Planning, Communication, state
  management; four unassigned shared-platform methods named), enforced
  by `tools/ci/check_entitybody_map.py` in the gate. Communication
  (Reporter) and Perception Recognition pure helpers are extracted;
  the rest extract owner by owner in the map's order, rebasing over
  #208/#209/#215 as they merge. Until an owner lands, the capability
  matrix must not claim its internals are regrouped.
- `EnchantWork`, `SmelteryWork`, `DragonFight` keep their names: their
  only referencer is `EntityBody`. They are interaction /
  fighting compositions in ComponentMap, renamed when EntityBody splits.
- `Step.Gather/Craft/Build` and `Source.Kind.RANCH/GROW` remain planner
  node/source names (`Planner.java`, `Source.java` in #209); they
  expose category compositions here, renaming the nodes is follow-up.
- Core classes referenced from `EntityBody`/`Survivor`/`WorkRunner`
  (nav, survival, blueprint, storage, machine connections, …) stay in
  their packages for the same reason; ComponentMap records their
  category, and the package move follows the EntityBody split.
- `primitive-components-spec.md` / `general-capability-spec.md` still
  describe compositions as primitives; both are in #209, so this file
  supersedes their taxonomy until they can be edited.
