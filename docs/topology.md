# Player Two topology

## Physical

| Category | What's implemented | Limits |
|---|---|---|
| Navigation | One planner: walk, dig through, scaffold, bridge, pillar, swim, climb ladder/vine, portal leg, as costed moves at any range; glass-only shaft pillar, ladder climb, goto across water, portal trip pass | Lava/portal cells refused by list; second simpler pathfinder remains beside main; swim housekeeping teleport last resort outside Navigation |
| Breaking | Dig any block; tool from sampled drops per tool kind (shears leaves, not axe); prospect/branch-mine at ore level, excavate exposed veins, never x-ray | Few material/tool combinations tested together (obsidian+gravel+leaves one job untested) |
| Placing | Support first, orientation/state derived, two-cell door/bed, stair, torch support; layout order repeats placing; multi-block structure is placing driven by planner/mod recipe | Declared structures proven smeltery + terra plate formed; remaining named layouts Java tables |
| Finding | Biome/xyz search: habitat from spawn/feature/structure data, bearings habitat-first full coverage, waterside/cast routes; calcite beyond sight, waterside sugar cane pass; Nature's/Explorer's Compass locator items via general Using, planner obtains locator first, fallback biome/xyz search; find biome/structure orders | Fixed search distance; real compass mods not harness-proven (stand-in scenario only); uncalibrated compass cannot be GUI-calibrated, fallback search covers it; structure fallback no in-sight detection; non-biome/xyz targets excluded named |
| Fighting | Tactics from mob traits (height/flying/ranged/fire/projectile/explosive/gaze): shelter-melee, bow/snowball range, deflect, keep range; sword/armour adequacy before hunting | PR #208 open, 3/7 scenarios failing overall; wither fight fails damage/positioning |
| Ranching | Lure with derived breeding food, lead herd home, pen any carried fence, breed, cull; gather milk/shear/honey/stew discovered by interaction sampling | PR #208 open; river lure and breed-to-count variance fail |
| Farming | Grow any age-property bonemealable plant, soil/ripe derived, sweet berries pass; replant saplings, farm POI near base | PR #208 open; potato natural growth fails cap |
| Crafting | Real menus, components preserved (enchanted sword to netherite), smelt/blast/smoke any burning fuel from registry, repair material, derived recipe types | Unknown mod recipe type unproven (no vanilla falsifier); sided machine insertion lightly tested |
| Inventory | Containers by capability not name, planner storage-first, far chest priced by distance, fetch lapis/repair material, equip shield/enchant/weapon durability; default stocking: basic supplies + tool per digging kind, durability coverage across tiers, spare sized by replacement cost, storage-first | Gear choice lightly tested across threats |
| Using | One use-held-item: eat, drink potion, milk cure, hold totem, duration/animation derived; hungry-eats, potion, milk, totem pass | Varied items/contexts lightly tested |
| Interaction | Enchanting table open/item+lapis/pick, anvil repair, sleep: placed bed, else obtain bed via planner, place generally, sleep/respawn; day refuse reason; block useOn no-gain failure | Powered machines need declaration |

## Perception

| Category | What's implemented | Limits |
|---|---|---|
| Sight | Blocks/mobs in range, line-of-sight blocked by walls, seen index for blocks/mobs, visible sensing per block | Partially-seen structure recognition weak (portal frame 5/14 seen); no hearing |
| Memory | Places/chests/POIs/stations/contents remembered, updated on re-seeing, shared POI base/farm/ranch/mine | Memory not one owned component, scattered |
| Recognition | Item/block display names + ids from live registries exhaustive 1480; mob traits measured; block/tool/food/fuel properties derived from data | Trait set incomplete for unknown mod behaviour; recognition scattered across callers |

## Planning

| Category | What's implemented | Limits |
|---|---|---|
| Goal composition | Quantified X of Y composed from capabilities, storage-first, total need aggregated up front, one fixed goal, extra yield = done | Search-resource bound named on failure |
| Replanning | Replan reasons recorded/classified, identical plan on unchanged state refused at production, cycle named | Executing step altering remaining plan still unproven in general |
| Costing | Sources priced chest/harvest/grow/gather/craft, navigation distance, stocking replacement cost counting adequate tiers | Rarity derived merged |

## Communication

| Category | What's implemented | Limits |
|---|---|---|
| Orders | Chat orders, display name + id, quantified goals, follow/come/stay/sleep orders | — |
| Reporting | Problem/progress/done, failure dump goal/plan/position/repeats/block map | Report plainness varies |
| GUI | Inventory/tasks/status/settings, planner popup, ctrl+click restock marks/targets persist | Lightly varied client+server |

## State management

| Category | What's implemented | Limits |
|---|---|---|
| Follow/come/stay | State repeatedly using Navigation, come arrives stops, follow walks no teleport | Follow through portal/water untested (legs unit only) |
| Body state | Hunger/saturation/exhaustion, health, effects; planner obtains food when hungry, survival reads own state | Lightly varied |
| Goal state | Current goal/plan step have/need, idle in test = immediate goal failure with dump; 7 whole-chain segments (`foundation`..`finale` dragon kill/respawn/kill) wired in `tools/ci/playthrough.py` (`tools/ci/SEGMENTS.md`) | Segment integration and unseeded whole-chain proof not done (open PRs #168, #174, #175, #179, #208) |

## Events

| Event | Behaviour | Limits |
|---|---|---|
| Threat seen/attacked | Stop step, fight/flee by trait, heal if low; threat gone resume same goal/step | Implemented PR #218 merged; varied in-game proof small |
| Hunger low | Eat carried food between steps; none planner adds food goal; starving interrupt now | Implemented PR #218 merged; varied in-game proof small |
| Health low/effect gained | Potion/milk, hold totem, retreat fight; recovered resume | Implemented PR #218 merged; varied in-game proof small |
| Tool low/broke | Swap spare inventory/chest; none craft spare; goal step unchanged | Implemented PR #218 merged; varied in-game proof small |
| Inventory full | Deposit excess base chest, keep stocking set, return same step | Implemented PR #218 merged; varied in-game proof small |
| Nightfall/dawn | Idle/follow + bed known sleep; goal active continue with light; dawn wake resume | Implemented PR #218 merged; varied in-game proof small |
| Order received/cancelled | New goal replace/queue; cancel stop to ordered follow/stay | Implemented PR #218 merged; varied in-game proof small |
| Player leaves/returns | Follow pause at stay point/resume; goal continues unless follow was goal | Implemented PR #218 merged; varied in-game proof small |
| Seen world change | Update memory; plan relied on it replan affected step only, reason recorded | Implemented PR #218 merged; varied in-game proof small |
| Step failed | Report concrete problem; retry only state changed, else replan/fail, never identical repeat | Implemented PR #218 merged; varied in-game proof small |
| Fire/lava/fall/weather | Reflex shelter/water/clutch/move out, then resume | Implemented PR #218 merged; varied in-game proof small |
| Interest seen | Memory/POI only; divert only goal needs it or idle | Implemented PR #218 merged; varied in-game proof small |
| Goal done | Report, idle/follow; idle same behaviours, never during active goal | Implemented PR #218 merged; varied in-game proof small |
