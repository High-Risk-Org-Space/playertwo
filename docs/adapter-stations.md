# Adapter stations: what the companion builds, and what must already stand

Audit of the 16 bundled adapter packs (`core/src/main/resources/playertwo/adapters/`):
71 recipe types in total. `AdapterStationTest` pins every type's mode and station and
checks the planner behaviour below for all 71; this file is the human-readable half.

## The building rule

- **Placeable (10 types)** — `station` / `station_tool` modes. The planner crafts the
  station if it is missing, the companion carries it, places it, works it and picks it
  back up (`placedStations` in `EntityBody`). Only vanilla (7), Farmer's Delight (2)
  and Tech Reborn's iron alloy furnace (1) work this way.
- **No station (3 types)** — `hand`, `apply`, `polish`.
- **Standing only (58 types)** — `machine` / `drop` / `transform` / `pedestal` / `cast`.
  The station must already be built, complete and powered/supplied by somebody else, unless
  the pack declares a **setup** for the type (below). Without one the planner refuses these
  routes without a standing station, even if the companion carries the machine: an unpowered
  machine put down by the companion would do nothing.
- **Buildable with a setup (24 types)** — a recipe type may declare `setup` in its adapter
  pack: blocks placed around the station (a generator beside a machine, casing around a
  multiblock controller, heat under a cooking pot), items installed into it (a capacitor, a
  serving bowl) and buckets poured into it, with fuel for the generators. The planner then
  gathers the station and every setup piece through the usual routes, the companion builds
  the arrangement, works it, and packs it all back up. Thermal (5), Ender IO (2), Powah
  energizing, Farmer's Delight cooking and Tech Reborn (15 of 17; fusion excluded) work
  this way, pinned by `MachineSetupTest`. A standing station needs no setup gathered, but
  gaps around one are filled from what is carried. **Still no structure building** for the
  rest — no smeltery, coke oven, terra plate, portal, pedestal ring, ME network or rotation
  network. (The separate build goal — shelter and nether portal frame, see
  `docs/building.md` — places blueprint blocks, but no adapter uses it to raise a structure.)
- The planner only knows a station block is standing nearby (scan radius 20). Beyond a
  declared setup, power, rotation, mana, source, LP, heat and pedestals around it are not
  modelled: if they are missing, execution fails at the station with a message.

## Per mod

| Mod | Adapter types (mode: station) | Builds / places? | In-game scenario coverage | Gaps |
|---|---|---|---|---|
| Vanilla | hand crafting; station: crafting table, furnace, blast furnace, smoker, campfire, smithing table, stonecutter | Yes: crafts, places, picks back up | Base set (all 4 loaders, nightly): table standing and crafted, furnace crafted and placed (iron, outcomes), placed blast furnace / smoker / campfire / stonecutter / smithing table each picked back up | None for adapter types. Brewing, enchanting, anvil and grindstone work are separate goals, not adapter recipe types: their stations are used standing or placed from a carried one, the bookshelf ring around an enchanting table must already stand, and the base set covers enchanting at a ringed table plus anvil combining (grindstone and brewing-stand placement have no scenario) |
| Farmer's Delight | station_tool: cutting board; station: cooking pot | Yes: pot placed over a campfire or magma block it sets down, bowl installed in the serving slot, all picked back up | Pack: cutting board placed, pumpkin sliced, board picked back up; cooking pot built over a campfire, vegetable soup cooked | Stuffed pumpkin needs a pumpkin as its serving container, not the bowl the setup installs, so that one recipe will not serve |
| Create | machine: millstone, depot (pressing), mechanical saw, basin (mixing, compacting); drop: crushing wheel; apply; polish | No | Create set + pack: driven millstone, depot under driven press, sandpaper polish, item application; pack: blaze burner refuel | Cutting, mixing, compacting, crushing untested (saw, basin with mixer/press and heat, crushing-wheel pair layouts). No rotation network building |
| Botania | drop: mana pool, petal apothecary, terra plate, alfheim portal, runic altar; transform: pure daisy | No (transform only sets input blocks around the daisy) | Botania set + pack: pure daisy, filled mana pool, petal apothecary; pack: gourmaryllis refuel | Terra plate (mana pylons + pool), elven portal structure, runic altar (spreader-fed mana + wand) untested; endoflame refuel is list-only in the unit test |
| Tech Reborn | machine: grinder, compressor, extractor, assembly machine, industrial blast furnace, industrial centrifuge, chemical reactor, distillation tower, implosion compressor, industrial electrolyzer, industrial grinder, industrial sawmill, rolling machine, solid canning machine, vacuum freezer, wire mill, fusion control computer; station: iron alloy furnace | Yes except fusion: single-block machines get a solid fuel generator beside them; blast furnace/distillation tower get their 3x3x4 casing, implosion/vacuum their 3x3x3 casing under the controller, industrial grinder/sawmill their casing with water in the middle and a bucket in the tank | Fabric Tech Reborn set: solid fuel generator refuel, alloy furnace standing and placed, powered compressor/grinder standing; built from materials: wire mill, vacuum freezer casing, blast furnace casing | Fusion reactor has no setup (coil ring plus a start charge far beyond a minimal generator) and must stand complete. Blast furnace casing is basic tier, so high-heat recipes may not reach temperature; the other built types share the proven paths but have no scenario each |
| Mekanism | machine: enrichment chamber, crusher, combiner, precision sawmill, metallurgic infuser, osmium compressor | No | Pack: metallurgic infuser, enrichment chamber, heat generator refuel | Crushing, combining, sawing, compressing untested (same machine path); gas/chemical supply beyond the infuser's item stand-ins, and power/cable building, are not modelled |
| Thermal | machine: pulverizer, sawmill, smelter, furnace, centrifuge | Yes: stirling dynamo set down beside the machine facing it, fuelled with coal/charcoal, both picked back up | Pack: pulverizer standing powered, stirling dynamo refuel; pulverizer and dynamo built from materials | Sawmill, smelter, furnace, centrifuge share the setup and machine path but have no build scenario each |
| AE2 | machine: inscriber, charger; drop: water (transform) | No | Pack: charger, fluix transform in water, vibration chamber refuel; ME network haul and autocraft (storage, not an adapter recipe) | Inscriber untested (presses in top/bottom slots are sided); no ME network building — drive, controller, cables and cells must already stand (the harness builds them) |
| Immersive Engineering | machine: coke oven, alloy smelter | No | None in game; unit classification and alloy recipe-shape parsing only | Both are formed multiblocks in the mod: a single setblock is not a formed structure, and the companion neither builds nor forms it. Needs a formed-structure fixture before a scenario can prove use |
| Powah | machine: energizing orb; refuel: 7 furnator tiers | Yes: starter energizing rod pointing at the orb, starter cable and furnator behind the rod feeding it coal, all picked back up | Pack: starter furnator refuel; orb, rod, cable and furnator built from materials, energized steel made | One starter rod/furnator is slow for high-energy recipes (blazing/niotic crystals); other furnator tiers share the refuel code, list-only |
| Ender IO | machine: sag mill, alloy smelter | Yes: stirling generator beside the machine, a capacitor installed into it, both picked back up | Pack: sag mill standing (capacitor in the fixture), stirling generator refuel; sag mill and alloy smelter each built from materials with generator and capacitor | None for the two adapter types |
| Industrial Foregoing | machine: dissolution chamber | No | Pack: dissolution chamber (latex by bucket), pitiful generator refuel | The adapter covers only the dissolution chamber; other machines have no adapter, and there is no fluid/latex network building |
| Mystical Agriculture | machine: seed reprocessor; pedestal: infusion altar + infusion pedestals | No | Pack: seed reprocessor, infusion on a pedestal ring | The 8-pedestal ring and lever must already stand (the harness builds them); the planner does not check pedestals, execution fails if they are missing |
| Ars Nouveau | drop: scribe's table (glyph); pedestal: enchanting apparatus, imbuement chamber, both with arcane pedestals | No | Pack: glyph picked and unpicked on the scribe's table, imbuement chamber, volcanic sourcelink refuel | Enchanting apparatus untested (pedestals plus a source supply); no source network building |
| Blood Magic | machine: altar, alchemy table | No | None in game; unit classification only | Both need LP in the owner's network (and the altar's tier structure around it for higher tiers). No LP fixture exists in the harness, and the companion does not build the altar structure |
| Tinkers' Construct | cast: seared table, seared basin; melting via smeltery/foundry controller, drains, fuel tanks | No: uses a complete smeltery behind a faucet | Pack (Forge only): casting from a fed tank, melt raw iron and cast, smeltery report, cast out into block and ingots, alloying, carrying lava into the fuel tank | Building a smeltery from scratch, foundry/scorched variants, and Fabric/NeoForge smeltery work are manual-only (see TESTING.md); the harness builds the 1x1 smeltery in every scenario |

Refuelling knows 17 blocks. Scenario-proven: Tech Reborn solid fuel generator, Botania
gourmaryllis, Thermal stirling dynamo, Ender IO stirling generator, AE2 vibration
chamber, Powah starter furnator, Mekanism heat generator, Create blaze burner, Ars
Nouveau volcanic sourcelink, Industrial Foregoing pitiful generator, and the smeltery
fuel tanks. List-only (unit test): Botania endoflame and the other six Powah furnators.

## Where the scenarios run

Nightly (`release-nightly.yml`, Cloudflare-dispatched, 4 shards over
`tools/ci/run_tests.sh`): base scenarios on all four loaders, Fabric mod sets for
Create / Botania / Tech Reborn, and the `pack` set on a production Forge 1.20.1 server
with all target mods together (`tools/ci/forge_pack.sh`; Tech Reborn is not in the
pack). On a PR, `[scenario:<regex>]` plus `[set:pack|create|botania|techreborn]` runs
the matching mod scenarios with the mods installed, the same way the nightly does.
