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
| Navigate any terrain | Partial | A* refuses lava/portal/block-entity/fluid cells; greedy fallback second path; nav suite no audited pass |
| Dig any block, right tool | Partial | Passage digging drops without right tool; no shears kind; guards in callers not mineCell |
| Place any block | Cannot as stated | Scaffold material list; default-state placement, no support/orientation; no place order |
| Find/search any item/block/mob/habitat | Partial | Biome habitat targeting + rarity prior/ring budget derived from habitat fraction (lane D); leg biome only when loaded, no unloaded-biome prediction |
| Gather/harvest | Partial | Interact sampled incl. tool-consumed vs retained (shear); loot priced by yield/danger/rarity, generated vs structure-only derived, area harvest derived-facts (lane D); interact probe tool set still enumerated; silk-touch-only drops (packed ice) not planner-representable |
| Hunt/kill any mob | Partial | Tactics table 3 species; bosses excluded; loot-item exclusion table |
| Lure animals | Cannot | No tempt/lead/pen mechanism at all |
| Breed/ranch | Partial | Herd where found, >=2 ready adults within 48; never brought home |
| Farm/grow | Partial | GROW only CropBlock with own-item seed; hardcoded soils; natural growth not proven |
| Craft any recipe | Partial | 89 recipe types / 16 adapter packs whitelist; synthetic menu execution loses components |
| Smelt/process | Partial | Fuel table coal/charcoal/named planks only |
| Build structures | Partial | Named blueprints only, no arbitrary layout |
| Store/retrieve/deposit | Partial | Remembered containers, range limits, name-regex storage recognition, stale snapshots |
| Equip adequate armour/weapon | Partial | Sword-only weapon adequacy; full-set iron armour fixed tier; no shield/enchant adequacy |
| Eat/heal/survive | Partial | Instant heal, no hunger model; golden apples excluded; no potion/milk/totem |
| Swim | Partial | One proven arena; teleport fallback; drowning failures recorded |
| Climb ladder/vine | Not proven | No climbable handling; pillar/stair only |
| Pillar/bridge | Partial | Scaffold list bound; teardown may abandon |
| Sleep/bed | Cannot | No sleeping; bed only sets respawn, only if wool carried |
| Interact stations/machines | Partial | Standing powered stations or 13 blueprint layouts; enchant/brew fail without prerequisites |
| Follow/come/stay | Not proven | Come = follow indefinitely; teleport fallback; no dedicated scenario |
| Quantified obtain X of Y | Partial | Depth/node bounds; cyclic production unplannable; source exclusions |

## Rules

- Derivation over tables: registries, tags, loot sampling, biome data.
  A hardcoded id list bounding a primitive is an exception to remove or
  name here, never a capability.
- Varied falsifiers: a primitive test varies material/mob/context; one
  example proves that example only.
- Exact why per failure, hypothesis and falsifier in checkpoint before
  behaviour push. No task patches.
