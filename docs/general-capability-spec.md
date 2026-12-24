# General capability spec

Capability means a general primitive with no exceptions: digging stuff,
placing stuff, finding stuff, killing mobs, luring animals. A segment pass
or one arena example is not a capability claim. Every primitive below is
can-do only when proven across varied materials/mobs/contexts and no
exception table bounds it; otherwise partial with the exception named, or
cannot/not proven.

## Matrix (audit 2026-12-24, dev 2dde874)

| Primitive | Verdict | Binding exception |
|---|---|---|
| Navigate any terrain | Partial | Portal transit + swim are costed moves in one route plan (Navigate legs, ApproachPath PORTAL_COST; goto across water + portal_trip pass, runs 51584078352/51586162045); lava/block-entity cells still refused; follow through portal/water has no owner in scenario harness, leg units only |
| Dig any block, right tool | Partial | Passage digging drops without right tool; no shears kind; guards in callers not mineCell |
| Place any block | Cannot as stated | Scaffold material list; default-state placement, no support/orientation; no place order |
| Find/search any item/block/mob/habitat | Partial | Biome habitat targeting + derived search routes (find-gather lane); ring bound 264, exhaustion budget |
| Gather/harvest | Partial | Interact sources interaction-sampled (milk/shear/honey); mob loot exclusion + generated-crafted tables remain; hardcoded area-harvest jobs |
| Hunt/kill any mob | Partial | Tactics table 3 species; bosses excluded; loot-item exclusion table |
| Lure animals | Cannot | No tempt/lead/pen mechanism at all |
| Breed/ranch | Partial | Herd where found, >=2 ready adults within 48; never brought home |
| Farm/grow | Partial | GROW only CropBlock with own-item seed; hardcoded soils; natural growth not proven |
| Craft any recipe | Partial | Declared adapter types plus station derived from registry data for undeclared types (ambiguous/unmatched stay unsupported, named); menu execution preserves components (smithing enchantment proven by grindstone, run 51575398956); derived-type execution not yet proven on a modded unknown type |
| Smelt/process | Partial | Fuel table coal/charcoal/named planks only |
| Build structures | Partial | Arbitrary layout order syntax proven (exact cells, oriented stair, run 51575398956); placement state/support limits of Place primitive remain |
| Store/retrieve/deposit | Partial | Remembered containers, range limits, name-regex storage recognition, stale snapshots |
| Equip adequate armour/weapon | Partial | Sword-only weapon adequacy; full-set iron armour fixed tier; no shield/enchant adequacy |
| Eat/heal/survive | Partial | Own hunger state + use-held-item primitive derived from animation/components: hungry eats, milk cure, healing potion drink, totem offhand, planner obtains food (scenarios pass runs 51584078352/51586162045); death-save derivation mirrors vanilla totem rule in Compat (no component this version) |
| Swim | Partial | Swim priced per cell in ApproachPath, goto-across-water scenario pass run 51584078352; stuck-in-water teleport last resort remains in swim() housekeeping, not in Navigate/follow |
| Climb ladder/vine | Not proven | No climbable handling; pillar/stair only |
| Pillar/bridge | Partial | Scaffold list bound; teardown may abandon |
| Sleep/bed | Cannot | No sleeping; bed only sets respawn, only if wool carried |
| Interact stations/machines | Partial | Enchant/anvil/grindstone prerequisites planner-obtained storage-first (lapis from chest proven, run 51575398956), brew fuel/bottles fetched; XP levels and anvil repair material still named failures, powered stations still standing/blueprint |
| Follow/come/stay | Partial | Come terminates, follow/come state (dimension, cell) to Navigate, no teleport/portal special caller; no owner in scenario harness so follow-through-portal/water unproven in game, Navigate leg units + goto/portal scenarios only |
| Quantified obtain X of Y | Partial | Depth/node bounds; cyclic production unplannable; source exclusions |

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
