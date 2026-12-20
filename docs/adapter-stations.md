# Adapter stations: what the companion builds, and what must already stand

Audit of the 16 bundled adapter packs (`core/src/main/resources/playertwo/adapters/`):
72 recipe types in total. `AdapterStationTest` pins every type's mode and station and
checks the planner behaviour below for all 72; this file is the human-readable half.

## The building rule

- **Placeable (10 types)** — `station` / `station_tool` modes. The planner crafts the
  station if it is missing, the companion carries it, places it, works it and picks it
  back up (`placedStations` in `EntityBody`). Only vanilla (7), Farmer's Delight (2)
  and Tech Reborn's iron alloy furnace (1) work this way.
- **No station (3 types)** — `hand`, `apply`, `polish`.
- **Standing only (59 types)** — `machine` / `drop` / `transform` / `pedestal` / `cast`.
  The station must already be built, complete and powered/supplied by somebody else.
  The planner refuses these routes without a standing station, even if the companion
  carries the machine or could craft it: an unpowered machine put down by the companion
  would do nothing.
- **Machine setups (Create, AE2, Mekanism)** — the build goal (`docs/building.md`) raises
  the setups for Create (press/saw/mixer/compactor/crushing wheels + a minimal rotation
  line), AE2 (inscriber/charger + power, a minimal ME network) and Mekanism (machine +
  cable + power), and an explicit order blocked only by one of those stations builds the
  setup first, then uses it (`Blueprints.forRecipe`).
- **Buildable structure (9 stations)** — via the build goal's layouts
  (`Blueprints.forStation`, `docs/building.md`): Botania's terra plate, alfheim portal and
  runic altar, Ars Nouveau's enchanting apparatus and imbuement chamber, and a tier 2 blood
  altar (tier 1 and 3 are build orders, not planner layouts), Tinkers' smeltery (the melt
  station behind a faucet; a bare casting table is never built into one), and IE's coke oven
  and crude blast furnace (27-brick cubes, hammer-formed; both work once built, needing no
  power network). Where the structure is plain blocks in fixed cells, the planner gathers
  its materials and builds it where the companion stands (`Step.Build`), priced as a detour so
  a standing station wins. Building never recurses into itself: a station being built cannot
  supply its own materials (blank runes are made on the altar they upgrade, so they must be
  carried or got another way).
- **No other structure building** — no power supply for the six modded structures above: a
  spark is an entity, not a layout block, so the terra plate gets no spark or mana; alfheim
  pools and the runic altar's pool go down empty (mana generation is not building); Ars
  source jars go down empty (a sourcelink setup is source generation); a blood altar gets no
  LP (filling it takes sacrifice into an owner's soul network, and the companion has none to
  bind an orb to; tiers 4–5 also need demon-realm caps). Scaffolding, flattening, torches and
  crop planting are not structure building.
- The planner only knows a station block is standing nearby (scan radius 20), or that it
  built one itself. Power, rotation, mana, source, LP, heat and pedestals around it are not
  modelled: if they are missing, execution fails at the station with a message, it does not
  supply them.

## Per mod

| Mod | Adapter types (mode: station) | Builds / places? | In-game scenario coverage | Gaps |
|---|---|---|---|---|
| Vanilla | hand crafting; station: crafting table, furnace, blast furnace, smoker, campfire, smithing table, stonecutter | Yes: crafts, places, picks back up | Base set (all 4 loaders, nightly): table standing and crafted, furnace crafted and placed (iron, outcomes), placed blast furnace / smoker / campfire / stonecutter / smithing table each picked back up | None for adapter types. Brewing, enchanting, anvil and grindstone work are separate goals, not adapter recipe types: their stations are used standing or placed from a carried one, the bookshelf ring around an enchanting table must already stand, and the base set covers enchanting at a ringed table plus anvil combining (grindstone and brewing-stand placement have no scenario) |
| Farmer's Delight | station_tool: cutting board; station: cooking pot | Planner/placement yes for both | Pack: cutting board placed, pumpkin sliced, board picked back up | Cooking pot unproven: it needs heat underneath and a container (bowl) in its serving slot, neither is in the adapter (no shape, fuel or heat), so placing the pot alone will not cook |
| Create | machine: millstone, depot (pressing), mechanical saw, basin (mixing, compacting); drop: crushing wheel; apply; polish | Yes: press, saw, mixer, compactor and crushing-wheel setups with a minimal rotation line (carried creative motor, else a water wheel to put water to); millstone standing only | Create set + pack: driven millstone, depot under driven press, sandpaper polish, item application; pack: blaze burner refuel; build-then-use press, saw, mixer, compactor, crushing wheels | Heated mixing needs a blaze burner under the basin (not in the layout); a water wheel alone is under the mixer's minimum speed and needs gearing up |
| Botania | drop: mana pool, petal apothecary, terra plate, alfheim portal, runic altar; transform: pure daisy | Terra plate, alfheim portal (frame + pylons on pools) and runic altar (spreader + pool) layouts built from materials; pool, apothecary and daisy standing only | Botania set + pack: pure daisy, filled mana pool, petal apothecary, build-then-use terra plate / alfheim portal / runic altar; pack: gourmaryllis refuel | Spark and mana for the plate, mana in the alfheim/runic pools are harness-supplied in scenarios and the player's in game; endoflame refuel is list-only in the unit test |
| Tech Reborn | machine: grinder, compressor, extractor, assembly machine, industrial blast furnace, industrial centrifuge, chemical reactor, distillation tower, implosion compressor, industrial electrolyzer, industrial grinder, industrial sawmill, rolling machine, solid canning machine, vacuum freezer, wire mill, fusion control computer; station: iron alloy furnace | Only the iron alloy furnace | Fabric Tech Reborn set (1.20.1 and 1.21.1 nightly; not in the Forge pack): solid fuel generator refuel, alloy furnace standing and placed-and-picked-up, powered compressor, powered grinder | Other 15 machine types share the same machine path but have no scenario; several are multiblock machines in the mod (industrial blast/centrifuge/electrolyzer/grinder, distillation tower, implosion compressor, fusion reactor), so a single setblock controller is not a proven complete structure |
| Mekanism | machine: enrichment chamber, crusher, combiner, precision sawmill, metallurgic infuser, osmium compressor | Yes: any of the six, facing the companion, basic universal cable behind it and power behind the cable (carried creative cube, else a heat generator the refuel order feeds) | Pack: metallurgic infuser, enrichment chamber, heat generator refuel; build-then-use enrichment chamber and infuser on a refuelled heat generator | Crushing, combining, sawing, compressing layouts share the proven machine/power path but have no build-then-use scenario; gas/chemical supply beyond the infuser's item stand-ins is not modelled |
| Thermal | machine: pulverizer, sawmill, smelter, furnace, centrifuge | No | Pack: pulverizer, stirling dynamo refuel | Sawmill, smelter, furnace, centrifuge untested (same machine path) |
| AE2 | machine: inscriber, charger; drop: water (transform) | Yes: inscriber/charger + power beside it (carried creative cell, else a vibration chamber to feed); minimal ME network (interface + drive + power, carried storage cell fitted into the drive) | Pack: charger, fluix transform in water, vibration chamber refuel; ME network haul and autocraft; build-then-use inscriber, charger and ME network (unload into the fitted cell) | No controller/cable/pattern-provider building — larger networks must already stand; an ME network built without a carried storage cell stores nothing |
| Immersive Engineering | machine: coke oven, blast furnace, alloy smelter | Yes: coke oven and crude blast furnace (27-brick cubes, hammer-formed, planner-built when a route needs one); alloy kiln no | Pack: coke oven built by the coal-coke plan and run, blast furnace built from blast bricks and steel made in it | Alloy kiln untested (same machine path, not built); improved blast furnace not built; creosote is left in the coke oven (no bucket work), so a full tank stops it; charcoal is not planned as blast fuel, only coal coke |
| Powah | machine: energizing orb; refuel: 7 furnator tiers | No | Pack: starter furnator refuel | Energizing orb untested: it needs energizing rods around it, each powered — a structure the companion does not build. Other furnator tiers share the refuel code, list-only |
| Ender IO | machine: sag mill, alloy smelter | No | Pack: sag mill (capacitor installed in the fixture, as a player would leave it), stirling generator refuel | Alloy smelter untested (same machine path). Both machines also need a capacitor installed before they run at all; the companion offers a carried one, but the pack machine refused it through item storage, so a capacitor-less standing machine is still a dead end |
| Industrial Foregoing | machine: dissolution chamber | No | Pack: dissolution chamber (latex by bucket), pitiful generator refuel | The adapter covers only the dissolution chamber; other machines have no adapter, and there is no fluid/latex network building |
| Mystical Agriculture | machine: seed reprocessor; pedestal: infusion altar + infusion pedestals | No | Pack: seed reprocessor, infusion on a pedestal ring | The 8-pedestal ring and lever must already stand (the harness builds them); the planner does not check pedestals, execution fails if they are missing |
| Ars Nouveau | drop: scribe's table (glyph); pedestal: enchanting apparatus, imbuement chamber, both with arcane pedestals | Apparatus (core + 8 pedestals + source jar) and imbuement chamber (8 touching pedestals + source jar two blocks south) layouts built from materials; scribe's table standing only | Pack: glyph picked and unpicked on the scribe's table, imbuement chamber standing, build-then-use apparatus and imbuement chamber, volcanic sourcelink refuel | Source in the jar is harness-supplied in scenarios and the player's in game; no sourcelink/source network building |
| Blood Magic | machine: altar, alchemy table | Blood altar tiers 1–3 layouts built from materials (planner builds tier 2); alchemy table standing only | Pack: build a tier 3 blood altar and infuse a slate on it | LP is harness-supplied in the scenario; in game it needs sacrifice into an owner's soul network, which the companion does not have. Tiers 4–5 (demon-realm caps) and the alchemy table (LP network) have no layout |
| Tinkers' Construct | cast: seared table, seared basin; melting via smeltery/foundry controller, drains, fuel tanks | Yes: the smallest smeltery (1x1, table + basin), planner-built when a melt route needs one; a bare casting table is never built into one | Pack (Forge only): casting from a fed tank, melt raw iron and cast, smeltery report, cast out into block and ingots, alloying, carrying lava into the fuel tank, and building a smeltery from its parts then melting iron in it | Foundry/scorched variants and Fabric/NeoForge smeltery work are manual-only (see TESTING.md); the controller is cast, not crafted, so a from-nothing smeltery build can stall on getting one |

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
