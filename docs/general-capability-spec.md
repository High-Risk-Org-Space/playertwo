# General capability spec

Capability means a general primitive with no exceptions: digging stuff,
placing stuff, finding stuff, killing mobs, luring animals. A segment pass
or one arena example is not a capability claim. Every primitive below is
can-do only when proven across varied materials/mobs/contexts and no
exception table bounds it; otherwise partial with the exception named, or
cannot/not proven.

## Matrix (partial audit 2026-12-24, dev 2d39379 + this branch)

Verdict per primitive contract in `primitive-components-spec.md`; the
exception column names the binding contract gap only, never a list of
remaining items. A named item in a report means the contract is incomplete.

| Primitive | Verdict | Binding exception |
|---|---|---|
| Navigate any terrain | Partial | Portal transit + swim costed moves in one route plan (Navigate legs; goto-across-water + portal_trip pass runs 51584078352/51586162045); lava/block-entity cells still refused; follow through portal/water leg units only (no owner in harness) |
| Dig any block, right tool | Partial | Tool choice/requirement now derived from sampled loot per kind; varied-material falsifier denominator still small |
| Place any block | Partial | One placeCell component (support/state/multi-cell/read-back); placement-context shapes beyond orientation variants unproven |
| Find/search any item/block/mob/habitat | Partial | Biome habitat targeting + rarity prior/ring budget derived from habitat fraction (lane D); leg biome only when loaded, no unloaded-biome prediction |
| Gather/harvest | Partial | Interact sampled incl. tool-consumed vs retained (shear); loot priced by yield/danger/rarity, generated vs structure-only derived, area harvest derived-facts (lane D); interact probe tool set still enumerated; silk-touch-only drops (packed ice) not planner-representable |
| Hunt/kill any mob | Partial | Tactics derived from mob traits; boss-class and varied-species proof denominator small; owned by hunt lane |
| Lure animals | Cannot | Tempt/lead/pen contract not implemented; owned by hunt/lure/farm lane |
| Breed/ranch | Partial | Herd-home contract incomplete; owned by hunt/lure/farm lane |
| Farm/grow | Partial | Growth derivation bounded to declared crop classes; owned by hunt/lure/farm lane |
| Craft any recipe | Partial | Derived recipe-type execution unproven on a modded unknown type (no vanilla falsifier exists) |
| Smelt/process | Partial | Fuel derived from burn-time data; sided machine IO proof denominator small |
| Build structures | Partial | Declared structure recipes derive cells/orientation/formed pattern (Tinkers' smeltery, Botania terra plate, IE coke oven); arbitrary layout order is regular building (repeated Place), not build capability; remaining named layouts are still Java tables and pack-override declarations for named orders are unproven |
| Store/retrieve/deposit | Partial | Container recognition/staleness contract incomplete |
| Equip adequate armour/weapon | Partial | Loadout derived incl. shield/enchant and wired; threat-adequacy proof denominator small |
| Eat/heal/survive | Partial | Own hunger + use-held-item derived from animation/components: hungry eats, milk cure, potion drink, totem offhand, planner obtains food (runs 51584078352/51586162045); death-save mirrors vanilla totem rule in Compat |
| Swim/climb/pillar/bridge | Partial | Swim priced per cell in ApproachPath (goto-across-water pass); stuck-in-water teleport last resort remains in swim() housekeeping, not Navigate/follow |
| Sleep/bed | Partial | Sleep/come/stay merged PR #211; varied-context proof denominator small |
| Interact stations/machines | Partial | Prerequisites planner-obtained incl. derived repair material and levels; powered-station contract still declaration-bound |
| Follow/come/stay | Partial | Come terminates; follow/come state (dimension, cell) to Navigate, no teleport/portal special caller; follow-through-portal/water unproven in game (no owner in harness) |
| Quantified obtain X of Y | Partial | No depth table; cycle detection + named search-resource bound remain |

## Rules

- Derivation over tables: registries, tags, loot sampling, biome data.
  A hardcoded id list bounding a primitive is an exception to remove or
  name here, never a capability.
- Varied falsifiers: a primitive test varies material/mob/context; one
  example proves that example only.
- Exact why per failure, hypothesis and falsifier in checkpoint before
  behaviour push. No task patches.

## Lane B checkpoint (2026-12-24, dev 66ba826): craft/build/interact gaps

Exact why, from code at dev 66ba826 (not from segment outcomes):

1. Craft adapter whitelist. `AdapterRegistry.supportFor` returns UNSUPPORTED
   for any recipe type no adapter pack declares, and the planner skips those
   recipes (`Planner` recipe loop: `if (!sup.supported()) continue`). The
   recipes themselves are loaded with ingredients and result through the
   vanilla recipe interface (`KnowledgeLoader.loadRecipes`), so the missing
   fact is only which station runs the type. Hypothesis: a station can be
   derived from registry data — a block-entity block in the recipe type's own
   namespace whose id path names the process (exact path, or one path
   containing the other as whole tokens) — and the generic machine executor
   (insert inputs, wait, extract result) runs it standing-only, so a wrong
   derivation fails at the station with a reason instead of crafting for
   free. Ambiguous or unmatched types stay unsupported and are named by
   planner explain (`I can't use <type> recipes`), never silently dropped
   from the reason. Falsifiers: unit cases varied over exact/contained/
   ambiguous/cross-namespace/declared-pack-wins; no vanilla scenario can
   falsify this (every vanilla type is declared), so the matrix stays
   Partial until a modded unknown type passes in CI.
2. Synthetic menu component loss. `EntityBody.handCraft` removes ingredient
   ids and mints a plain output stack (`giveItem(r.output(), ...)`); the
   menu-only station path (crafting table, stonecutter, smithing table)
   calls the same code. Exact why an enchanted diamond sword upgraded at a
   smithing table comes out unenchanted, and a banner/map/shulker crafted
   from component-bearing inputs loses those components: the game recipe is
   never assembled, only its output id is minted. Same mint-by-id pattern
   where an actual stack was already obtained (furnace result, cast result,
   pedestal result, machine extraction, drop/transform/apply/polish
   results). Hypothesis: executing the real recipe through its real menu
   (crafting/smithing/stonecutter) with the actual carried stacks, and
   keeping obtained stacks as they are, preserves components with inputs
   consumed exactly as the recipe states. Falsifier: enchant a diamond
   sword, smith it to netherite, then grindstone it — the grind only
   succeeds if the enchantment survived smithing.
3. Arbitrary build order syntax. `Goal.Build` already is the arbitrary
   cell-list primitive and named blueprints are data over it, but no order
   syntax can state a layout: `CommandParser` only matches named builds.
   Hypothesis: a layout order (`build layout <item> at <x> <y> <z>
   [facing <dir> | [state]], ...`) parsed into exact placements reuses the
   whole build primitive (materials planner-aggregated, placement with
   state) with no new execution path. Duplicate cells and unknown items
   refuse the order instead of guessing. Falsifiers: parser units varied
   (facing/state/negative offsets/duplicate/unknown) plus a scenario
   building a mixed layout with an oriented stair.
4. Interact prerequisites. Enchant/anvil/grindstone goals dispatch straight
   to the body (`Companion.tick`), which fails when the station, lapis, or
   repair material is not already carried/standing — prerequisites are
   never planner-obtained, unlike a build's materials or an encode order's
   blank pattern. Exact why `enchant diamond sword` beside a chest of lapis
   fails with "I need lapis lazuli": nothing fetches it storage-first.
   Hypothesis: prerequisites declared as adapter data (station alternatives
   + consumables per interaction) and obtained through the same
   `executePlan` path before the body call make enchant/anvil/grindstone
   behave like every other quantified need; what cannot be obtained still
   fails naming the missing prerequisite from the body. Experience levels
   and anvil repair material (derived from the damaged item) are not
   item-plannable here and stay named failures. Falsifiers: enchant with
   lapis only in storage; grindstone crafted from carried materials as a
   prerequisite; parser/registry units for the declaration.

### Lane B falsifier failures, run 51572946969 (gate + Fast PR Gate green; 3/8 scenarios pass)

Pass: stonecutter, carried grindstone, arbitrary layout. Fail, exact why from dump:

1. Smithing (existing + new scenario): step FAILED at once, inputs handed back,
   "I'm missing ingredients". Cause: smithing recipes expose no ingredients
   through the vanilla recipe interface (the same fact KnowledgeLoader reads
   template/base/addition from the data file for), so menuCraft saw zero
   ingredient slots and refused. Fix: menu slots fall back to the core
   recipe's inputs (template/base/addition order) when the game recipe
   exposes none. Falsifier: same two smithing scenarios.
2. Enchant (existing + lapis-from-storage): lapis fetch from chest worked
   (plan Gather CHEST, lapis=3 carried), then "I can't see an enchanting
   table" — after moving (idle chore / chest trip) the ring occludes the
   table and stationFor only looked at visible blocks, with no memory of
   the station the scan had seen. Fix: scan sightings of interaction
   stations register a station POI (visible-only sensing, remembered), and
   EnchantWork finds its station through findStation (seen, else POI
   verified still standing), so navigation walks to the doorway.
   Falsifier: same two enchant scenarios.
3. Brewing placed: "I need blaze powder" with wart still carried. Cause:
   the stand converts blaze powder to its fuel gauge immediately, emptying
   the fuel slot, so the new prerequisite check demanded another powder
   before loading the ingredient, forever. Fix: prerequisite is the fuel
   gauge (read from the block entity), not the slot; fetch only when the
   gauge is empty and no powder is carried or in the slot.
   Falsifier: same brewing scenario.

## Partial-audit checkpoint (2026-12-24, dev 2d39379): unowned gaps

Exact why, from code at dev 2d39379. A named remaining item means the
primitive contract below is incomplete; each maps to the general contract
in `primitive-components-spec.md`, never to a per-item patch.

1. Dig tool choice. `ToolCatalog.KINDS` has no shears kind and
   `KnowledgeLoader.registerTools` registers only tiered pick/axe/shovel/
   hoe/sword classes, so no source can require shears and
   `loadBlockSources` samples drops with an empty hand only: an item only
   a tool yields (leaves via shears) has no block source at all.
   `EntityBody.equipBestTool` scores by catalog tier (unknown kind = 99)
   among speed>1 stacks, so a carried axe outranks shears on leaves and
   the drop is lost. Hypothesis: tool requirement and tool choice derive
   from sampled loot per tool kind (hand vs each registered kind's
   representative), and choice prefers expected yield, then cheapest
   adequate tool. Falsifiers: core units varied over yield/speed/tier;
   scenario obtaining two leaf species carrying shears plus an axe.
2. Place state/support. Build placement is `setBlock(defaultState
   withState(spec))` in the build caller, bed two-cell handling lives in
   that caller, scaffold placement is a second default-state path, and
   torch placement carries its own canSurvive guard in Survivor: four
   semantics for one primitive, none checking support or reading the
   placed state back. Hypothesis: one `placeCell` component derives a
   survivable state (spec, else orientation variants that can survive),
   places support first when no state survives, handles multi-cell
   block classes, consumes the item and reads the state back; callers
   state intent only. Falsifiers: layout scenario varied over floating
   torch (support derived), door (two-cell), oriented stair, sign.
3. Equip shield/enchant. `EquipAdequacy` (core) already counts shield
   block and enchant protection, but nothing in mc-common calls it:
   `Survivor.wearArmour` compares raw `ArmorItem.getDefense()` only and
   never touches the offhand, so an enchanted piece loses to a plain
   higher-defense piece and a carried shield is never worn. Hypothesis:
   loadout choice is the core component over derived pieces (defense,
   toughness, enchant protection, blocks), wired into Survivor.
   Falsifiers: core units varied over enchant/shield/durability;
   scenario carrying shield plus two chestplates, decision logged.
4. Interact prerequisites beyond declared data. Anvil repair material
   is derived from the damaged item (`isValidRepairItem`) but only
   searched in the pack, and experience-level cost is only named at
   failure: neither is planner-obtained, unlike lapis. Hypothesis:
   the body declares dynamic prerequisites (repair-material alternatives
   with derived count; a structured level blocker) and the brain obtains
   them storage-first — levels via obtained experience bottles thrown
   and absorbed — then retries once. Falsifiers: core prerequisite units;
   scenario repairing with material only in storage; scenario enchanting
   from level 0 with bottles only in storage.
5. Obtain bounds. `Planner.MAX_DEPTH=16` bounds a chain whose real
   bound is the cycle check (an item cannot repeat on the stack) plus
   the searched-node resource limit, which already reports as a named
   problem. A legitimate chain deeper than 16 is refused by table, not
   by evidence. Hypothesis: removing the depth table, keeping cycle
   detection and the named search bound, plans deep chains and still
   names cyclic/resource failures. Falsifier: synthetic recipe chain
   deeper than the old bound, varied with a cyclic chain.
6. Craft derived-type proof and build order: build layout order proven
   in PR #210 (run 51575398956); derived recipe-type execution remains
   unproven on a modded unknown type because no vanilla scenario can
   falsify it — that stays a named exception, not a remaining item.

### Partial-audit falsifier failure, run 51580139426 (gate + Fast PR Gate)

`BigPackTest.staysQuickOnATangledGraph` timed out: removing the depth
table also removed the search pruning that keeps a 4000-item tangled
graph quick on the server tick. Exact why: cycle detection bounds one
chain, not the branching search. Fix: iterative deepening — start at
the old depth, double only when the depth bound was hit and the
searched-node resource limit was not exhausted (a deep legitimate chain
searches few nodes; a tangled infeasible search exhausts nodes first
and never deepens). Falsifier: same BigPackTest plus the 24-deep chain.

## Build taxonomy checkpoint (2026-12-25, dev a87deb0)

Taxonomy (user direction): **regular building** is repeating the Place
primitive over a stated layout (shelter, arbitrary `build layout` order).
That proves Place repeated, not a build capability. **Build capability**
is constructing a modded multi-block structure following its recipe:
required blocks at required positions with required orientation, materials
obtained through the planner, placement through the Place primitive, and a
formed validation read back from the mod's own data / adapter declaration
before success is reported. Examples: a Tinkers' Construct smeltery (walls,
controller, tank, drains facing out), an Immersive Engineering coke oven
(27 bricks hammered into a formed block), a Botania terra plate (3x3 base
pattern under the plate). Industrial Foregoing plants are single-block
machines plus a declared setup arrangement, not a formed multi-block
recipe, so they are regular building + setup, not build-capability proof.

Exact why the current verdict overclaims, from code at dev a87deb0:

- The matrix row "Build structures | Partial | Arbitrary layout order
  proven (PR #210)" credits regular building as build capability. A layout
  order has no recipe, no required pattern and no formed state.
- Multi-block layouts are a structure-specific table in Java:
  `Blueprints.smelteryLike/cube/terraPlate/cokeOven/...` hardcode every
  cell. No adapter declaration carries a structure recipe, so a mod (or a
  pack) cannot declare one and the planner cannot derive one from data.
- Formed validation exists only for the hammer finish
  (`EntityBody.buildFormed` checks `Goal.Finish.formed`). A smeltery or
  terra plate reports "Built" when its cells are placed, whether or not
  the pattern the mod requires actually stands (orientation included);
  nothing reads a declared formed pattern back.

Hypothesis: one generic structure-recipe derivation — adapter packs declare
`structures` (cells with block/position/state, an optional forming finish,
and formed-validation cells) and one derivation turns a declaration into
the existing `Goal.Build`; materials come from the planner exactly as any
build's do, placement is the existing Place primitive (`placeCell`), and
success requires the declared formed cells to read back as declared. No
structure-specific executor and no per-structure Java table for declared
structures. Falsifiers (varied, different mods/shapes): Tinkers' smeltery
build-then-melt, IE coke oven planned-and-formed from a coal-coke order,
Botania terra plate build-then-use; unit derivation denominator stated
where a shape cannot run in the harness. A declaration whose formed cells
do not read back must fail naming expected vs found, never report built.

### Build falsifier failures, runs 51591779741 / 51592661284

Gate (core tests incl. StructureRecipeTest) green both runs. Pack
scenarios: first run server watchdog-killed at 60 s in idle-chore
planning at spawn (`pickIdleChore -> planAny -> buildStation ->
raiseLayout`, before any order); second run all three structures placed
and formed-verified (smeltery 5 cells, coke oven 1 cell logged) but
early-aborted at ~46 s wall on the spawn tick's idle-enter (t=1, before
the harness stay/order landed). Exact why: `goal_failure_reason` treated
any idle-enter in a poll batch as idle during an unresolved ordered
goal, including the pre-order spawn tick whose log line reaches the
reader after the order was sent. Fix: stateful detector arms on the
first ordered goal-start, disarms on successful goal-finished, re-arms
on a queued goal; idle-enter only fails while armed. Falsifier:
test_stall cases varied over pre-order idle / idle during goal / idle
after success / re-armed queued goal, then the same three pack
scenarios. The idle-chore planner cost at spawn in the full pack is a
separate named risk if it recurs.
Pack-set rerun (51594175502) watchdog-killed again in the same spawn
idle-chore planning: that planner bound is a separate defect (idle
wants planned over the full pack knowledge on the spawn tick), not the
structure derivation. Falsifiers therefore run in the smaller sets the
harness supports per mod — tinkers (smeltery) and botania (terra plate)
— two mods/shapes build-then-use with formed-pattern log required; the
coke oven's formed verification already logged in pack run 51592661284
before the harness abort, and its planner derivation is unit-proven.
Tinkers-set smeltery falsifier passed (run 51594954041): build from
declared recipe, formed pattern verified, iron melted.
Botania-set terra plate falsifier failed first run (51595613010):
8 base cells placed, companion fell into the sunk centre hole with
centre+plate left; same-level sidestep cannot exit a placed ring, and
skipping the occupied cell looped to the 2400-tick no-place bound.
Fix in the generic build approach: when the remaining cell is the one
the body occupies and no sidestep exists, navigate out of the
footprint at anchor height through unified navigation, then place the
centre from outside. No structure-specific code.
