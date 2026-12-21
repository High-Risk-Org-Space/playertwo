# Adapter stations: what the companion builds, and what must already stand

Audit of the 16 bundled adapter packs (`core/src/main/resources/playertwo/adapters/`):
74 recipe types in total. `AdapterStationTest` pins every type's mode and station and
checks the planner behaviour below for all 74; this file is the human-readable half.

## The building rule

- **Placeable (10 types)** — `station` / `station_tool` modes. The planner crafts the
  station if it is missing, the companion carries it, places it, works it and picks it
  back up (`placedStations` in `EntityBody`). Only vanilla (7), Farmer's Delight (2)
  and Tech Reborn's iron alloy furnace (1) work this way.
- **No station (3 types)** — `hand`, `apply`, `polish`.
- **Standing only (61 types)** — `machine` / `drop` / `transform` / `pedestal` / `cast`.
  The station must already be built, complete and powered/supplied by somebody else, unless
  the pack declares a **setup** for the type or `Blueprints.forStation`/`forRecipe` has a
  buildable layout (below). Without one the planner refuses these routes without a standing
  station, even if the companion carries the machine or could craft it: an unpowered machine
  put down by the companion would do nothing.
- **Machine setups (Create, AE2, Mekanism)** — the build goal (`docs/building.md`) raises
  the setups for Create (press/saw/mixer/compactor/crushing wheels + a minimal rotation
  line), AE2 (inscriber/charger + power, a minimal ME network, a controller network with
  cable, drive, pattern provider, assembler and crafting storage) and Mekanism (machine +
  cable + power; the purification chamber with its electrolytic separator, pressurized tube
  and water), and an explicit order blocked only by one of those stations builds the
  setup first, then uses it (`Blueprints.forRecipe`).
- **Buildable with a setup (26 types)** — a recipe type may declare `setup` in its adapter
  pack: blocks placed around the station (a generator beside a machine, casing around a
  multiblock controller, heat under a cooking pot), items installed into it or its placed
  blocks (a capacitor, a serving bowl) and buckets poured into it, with fuel for the
  generators (topped up from carried fuel while a long run waits). Where placed blocks are
  tiers, the pack may declare each tier's heat and the arrangement's heat bonus; a recipe
  whose data file declares a heat is then planned with a tier that reaches it. The planner
  gathers the station and every setup piece through the usual routes, the companion builds
  the arrangement, works it, and packs it all back up. Thermal (5), Ender IO (2), Powah
  energizing, Farmer's Delight cooking and Tech Reborn (all 17 machine types, fusion
  included) work this way, pinned by `MachineSetupTest`. A standing station needs no
  setup gathered, but gaps around one are filled from what is carried.
- **Buildable structure (10 stations)** — the exception, via the build goal's layouts
  (`Blueprints.forStation`, `docs/building.md`): Botania's terra plate, alfheim portal and
  runic altar, Ars Nouveau's enchanting apparatus and imbuement chamber, and a tier 2 blood
  altar (tier 1 and 3 are build orders, not planner layouts), Tinkers' smeltery and foundry
  (the melt station behind a faucet; a bare casting table is never built into one), and IE's coke oven,
  crude blast furnace (27-brick cubes, hammer-formed) and alloy kiln (a 2×2×2 of kiln bricks,
  hammer-formed; all three work once built, needing no power network — the kiln burns furnace
  fuel the adapter models). The improved blast furnace is a build order only (reinforced cube
  plus a hopper on top centre, hammer-formed); standing, it counts as the blast-furnace
  station through the pack's `station_aliases`, so a steel order uses it, while a plan that
  must build still raises the crude furnace, which needs no steel of its own. Preheaters are
  not fitted: unpowered they do nothing and no LV supply is built for them. Where the structure is plain blocks in fixed cells, the planner gathers
  its materials and builds it where the companion stands (`Step.Build`), priced as a detour so
  a standing station wins. Building never recurses into itself: a station being built cannot
  supply its own materials (blank runes are made on the altar they upgrade, so they must be
  carried or got another way).
- **Power supplies are their own build orders** — the mana setup (four endoflames on sunk
  dirt around a spreader firing west into a pool) and the source setup (volcanic sourcelink
  beside a source jar) are semi-permanent generation the refuel order drop-feeds with
  charcoal, built explicitly beside whatever they should feed (`docs/building.md`). The
  planner builds one by itself only for Ars: its apparatus/imbuement layouts carry a
  volcanic sourcelink beside the jar, drop-fed 16 charcoal (2,128 source) as the build
  completes, so a planner-built chamber can run its first recipe. The other structures
  still go down unpowered: a spark is an entity, not a layout block, so the terra plate
  gets no spark or mana; alfheim pools and the runic altar's pool go down empty until a
  mana setup (or the player) fills a pool for them; a
  blood altar also goes down empty, but LP is a separate order: `sacrifice` fills it from
  a mob by the altar or the companion's own health (`docs/power-supply.md`); a soul network
  to bind an orb to is still the owner's, and tiers 4–5 need demon-realm caps. Scaffolding,
  flattening, torches and crop planting are not structure building.
- The planner only knows a station block is standing nearby (scan radius 20), or that it
  built one itself. Beyond a declared setup or a machine-setup layout, power, rotation,
  mana, source, LP and heat around it are not modelled: if they are missing, execution fails
  at the station with a message.

## Per mod

| Mod | Adapter types (mode: station) | Builds / places? | In-game scenario coverage | Gaps |
|---|---|---|---|---|
| Vanilla | hand crafting; station: crafting table, furnace, blast furnace, smoker, campfire, smithing table, stonecutter | Yes: crafts, places, picks back up | Base set (all 4 loaders, nightly): table standing and crafted, furnace crafted and placed (iron, outcomes), placed blast furnace / smoker / campfire / stonecutter / smithing table each picked back up | None for adapter types. Brewing, enchanting, anvil and grindstone work are separate goals, not adapter recipe types: their stations are used standing or placed from a carried one, the bookshelf ring around an enchanting table must already stand, and the base set covers enchanting at a ringed table plus anvil combining (grindstone and brewing-stand placement have no scenario) |
| Farmer's Delight | station_tool: cutting board; station: cooking pot | Yes: pot placed over a campfire or magma block it sets down, bowl installed in the serving slot, all picked back up | Pack: cutting board placed, pumpkin sliced, board picked back up; cooking pot built over a campfire, vegetable soup cooked | Stuffed pumpkin needs a pumpkin as its serving container, not the bowl the setup installs, so that one recipe will not serve |
| Create | machine: millstone, depot (pressing), mechanical saw, basin (mixing, compacting); drop: crushing wheel; apply; polish | Yes: press, saw, mixer, compactor and crushing-wheel setups with a geared rotation line (carried creative motor, else a water wheel with a contained water channel built beside it — every layout's source sits on a horizontal shaft line a wheel can drive); mixing basin on a carried blaze burner or a cobblestone base; millstone standing only | Create set + pack: driven millstone, depot under driven press, sandpaper polish, item application; pack: blaze burner refuel; build-then-use press, saw, mixer, compactor, crushing wheels, press, saw, mixer and crushing wheels again on a water wheel, heated mixing (brass) on a charcoal-fed blaze burner, superheated mixing on a blaze cake (20 cobblestone to a bucket of lava, bucketed from the basin) | Charcoal only heats a blaze burner (80 s a piece) — superheated recipes need a blaze cake (160 s), and refuel spends a carried cake before charcoal; heat itself is not modelled by the planner, so a heated or superheated order wants the refuel done first, as the scenarios chain it. A fluid result comes out by the bucket: the recipe is scaled to a bucket's worth of runs plus an empty bucket |
| Botania | drop: mana pool, petal apothecary, terra plate, alfheim portal, runic altar; transform: pure daisy | Terra plate, alfheim portal (frame + pylons on pools) and runic altar (spreader + pool) layouts built from materials; mana setup (endoflames + spreader + pool) built as a semi-permanent supply the refuel order feeds; apothecary and daisy standing only | Botania set + pack: pure daisy, filled mana pool, petal apothecary, build-then-use terra plate / alfheim portal / runic altar, build a mana setup and infuse manasteel from its generated mana (no harness mana); pack: gourmaryllis refuel | Spark and mana for the plate, mana in the alfheim/runic pools are harness-supplied in scenarios and the player's (or a mana setup's pool, repointed by hand) in game; one refuel round is ~4,800 mana, so terrasteel-scale mana is many rounds |
| Tech Reborn | machine: grinder, compressor, extractor, assembly machine, industrial blast furnace, industrial centrifuge, chemical reactor, distillation tower, implosion compressor, industrial electrolyzer, industrial grinder, industrial sawmill, rolling machine, solid canning machine, vacuum freezer, wire mill, fusion control computer; station: iron alloy furnace | Yes: single-block machines get a solid fuel generator beside them (fuel topped up from carried coal on long runs); blast furnace/distillation tower get their 3x3x4 casing, implosion/vacuum their 3x3x3 casing under the controller, industrial grinder/sawmill their casing with water in the middle and a bucket in the tank; fusion gets its 16-coil ring (default size 6) around the controller with a creative solar panel inside it as the charge source. Blast furnace casing is tiered by the recipe's declared heat: 34 cells at 40/68/95 plus 500 for the lava core reach 1860/2812/3730, so standard casing covers heats to 1700, advanced to 2500, industrial the 3000 maximum | Fabric Tech Reborn set: solid fuel generator refuel, alloy furnace standing and placed, powered compressor/grinder standing; built from materials, one scenario per machine type: wire mill, grinder, compressor, extractor, assembly machine, centrifuge, chemical reactor, rolling machine, solid canning machine, vacuum freezer, industrial grinder, industrial sawmill, industrial electrolyzer, implosion compressor, blast furnace in standard casing and in industrial casing at heat 3000, and the fusion ring charged and fused | Fusion's start charge is 40-80M at an 8192/t input cap, far beyond any single survival generator (quantum solar 512/t, plasma 400/t), so a from-materials build needs a carried creative panel; a standing ring on a real power network is used as it stands and waited on for up to 600s of charging. The distillation tower's only recipe turns 32 cells into 32 cells of other fluids, which an Obtain order cannot target, so it has a setup but no scenario. Filled cells go in and come out with their fluid, but the planner still sees plain cells: carrying the wrong fluid fails at the machine, and a standing blast furnace in too cold a casing is not upgraded |
| Mekanism | machine: enrichment chamber, crusher, combiner, precision sawmill, metallurgic infuser, osmium compressor, purification chamber | Yes: any of the six single machines, facing the companion, basic universal cable behind it and power behind the cable (carried creative cell/cube, else one heat generator the refuel order feeds a full load of charcoal — about 900 J a piece against a 10 kJ run, so a dozen-plus a run; its ~112 J/t against a machine's 50 J/t needs no second generator or energy-cube buffer); the purification chamber with its oxygen supply built in (electrolytic separator, basic pressurized tubes over it into its top face, universal cables behind both, a gathered water bucket poured into the separator, creative cell/cube power only — no charcoal generator runs the pair) | Pack: metallurgic infuser, enrichment chamber, heat generator refuel; build-then-use enrichment chamber and infuser on a creative cell and again on a charcoal-fed heat generator; crusher, combiner, precision sawmill and osmium compressor build-then-use on creative power; purification chamber build-then-use on creative power, oxygen piped from the separator (no flint carried) | Gas beyond oxygen is not modelled: no hydrogen chloride (injection), sulfuric acid/slurry chain (dissolution/washing/crystallizing), chemical infuser/oxidizer or gas storage; the separator's hydrogen fills its tank and stops it once full, and refilling its water after the first bucket is the player's; a purification chamber standing without an oxygen supply plans and then fails at use time, like an unpowered mana structure |
| Thermal | machine: pulverizer, sawmill, smelter, furnace, centrifuge | Yes: stirling dynamo set down beside the machine facing it, fuelled with coal/charcoal, both picked back up | Pack: pulverizer standing powered, stirling dynamo refuel; pulverizer and dynamo built from materials | Sawmill, smelter, furnace, centrifuge share the setup and machine path but have no build scenario each |
| AE2 | machine: inscriber, charger; drop: water (transform) | Yes: inscriber/charger + power beside it (carried creative cell, else a vibration chamber the refuel order feeds charcoal — 8,000 AE a piece, ramping to 40 AE/t, against 1,000 AE an inscriber run and 1,600 AE a charger run); minimal ME network (interface + drive + power) and controller ME network (interface, pattern provider and 1k crafting storage on the controller faces, fluix glass cable clicked onto the controller top face with the drive on top of the cable touching nothing else, molecular assembler over the provider, power); a 1k storage cell is gathered with either network (a carried cell is fitted instead, contents intact) and encoded patterns carried at build time are fitted into the provider | Pack: charger, fluix transform in water, vibration chamber refuel; ME network haul and autocraft; build-then-use inscriber, charger, ME network and controller network (unload into the fitted cell, controller/cable/provider probed standing), each again on a charcoal-fed vibration chamber | Encoding a blank pattern is still terminal work (no pattern encoding terminal use); larger networks than the one-cable controller layout (dense cable runs, P2P, spatial) must already stand; a cable bus holding only other parts counts as the cable cell done |
| Immersive Engineering | machine: coke oven, blast furnace, alloy smelter | Yes: coke oven and crude blast furnace (27-brick cubes, hammer-formed, planner-built when a route needs one), alloy kiln (2×2×2 kiln bricks, hammer-formed, planner-built, charcoal/coal fuel modelled), improved blast furnace as a build order (reinforced cube + hopper, hammer-formed; standing it aliases the blast-furnace station) | Pack: coke oven built by the coal-coke plan and run, charcoal made in a built coke oven, creosote bucketed out of a built coke oven (two coal, coal coke taken out with it), blast furnace built from blast bricks and steel made in it on coal coke and on charcoal, alloy kiln built and constantan alloyed in it, improved blast furnace built and steel made in it | Preheaters are not fitted to the improved furnace (they need an LV supply; unpowered they do nothing); creosote only leaves by the bucket order — a coke run ordered for coal coke or charcoal still leaves it in the tank, so repeated runs without a bucket order can fill it; blast fuel is one coal coke or four charcoal per run |
| Powah | machine: energizing orb; refuel: 7 furnator tiers | Yes: starter energizing rod on top of a starter cable with a starter furnator beside it feeding it coal, all picked back up | Pack: starter furnator refuel; orb, rod, cable and furnator built from materials, energized steel made | One starter rod/furnator is slow for high-energy recipes (blazing/niotic crystals); other furnator tiers share the refuel code, list-only |
| Ender IO | machine: sag mill, alloy smelter | Yes: stirling generator beside the machine, a capacitor installed into both machine and generator, all picked back up | Pack: sag mill standing (capacitor in the fixture), stirling generator refuel; sag mill and alloy smelter each built from materials with generator and capacitors | None for the two adapter types |
| Industrial Foregoing | machine: dissolution chamber | No | Pack: dissolution chamber (latex by bucket), pitiful generator refuel | The adapter covers only the dissolution chamber; other machines have no adapter, and there is no fluid/latex network building |
| Mystical Agriculture | machine: seed reprocessor; pedestal: infusion altar + infusion pedestals | No | Pack: seed reprocessor, infusion on a pedestal ring | The 8-pedestal ring and lever must already stand (the harness builds them); the planner does not check pedestals, execution fails if they are missing |
| Ars Nouveau | drop: scribe's table (glyph); pedestal: enchanting apparatus, imbuement chamber, both with arcane pedestals | Apparatus (core + 8 pedestals + source jar) and imbuement chamber (8 touching pedestals + source jar two blocks south) layouts built from materials; the planner-built variants add a volcanic sourcelink beside the jar, drop-fed 16 charcoal as they complete; source setup (volcanic sourcelink + source jar) built as a semi-permanent supply the refuel order feeds; scribe's table standing only | Pack: glyph picked and unpicked on the scribe's table, imbuement chamber standing, build-then-use apparatus and imbuement chamber, volcanic sourcelink refuel, build a source setup and imbue a source gem from its generated source (no harness source), planner builds a powered imbuement chamber and imbues a source gem from generated source (no build order, no harness source) | Source in the explicit apparatus/chamber layouts' jars is harness-supplied in scenarios; a standing chamber with an empty jar still wants a source setup (or refuel orders) beside it — the planner only supplies source for a station it builds itself. No source relays or other sourcelinks |
| Blood Magic | machine: altar, alchemy table | Blood altar tiers 1–3 layouts built from materials (planner builds tier 2); alchemy table standing only | Pack: build a tier 3 blood altar and infuse a slate on it (harness LP); build a tier 1 altar, fill it by self-sacrifice and infuse a slate; mob sacrifice into a slate | The sacrifice order fills the altar (mob by the altar, else its own health and food); a soul network (blood orbs, alchemy table) is still the owner's. Tiers 4–5 (demon-realm caps) and the alchemy table have no layout |
| Tinkers' Construct | cast: seared table, seared basin (scorched table/basin count as the same stations); retextured casting basin (the smeltery/foundry controllers); melting via smeltery/foundry controller, drains, fuel tanks | Yes: the smallest smeltery (1x1, table + basin, corners omitted) and a foundry in scorched blocks (same layout plus the corners and edges a foundry must include: full 3x3 floor and wall corners), planner-built when a melt route needs one; a bare casting table is never built into one. A controller is cast in a basin over a consumed brick block (360 mB molten copper for a smeltery controller, 1000 mB molten obsidian for a foundry controller), so the planner gets one from a fed tank or a standing smeltery/foundry | Pack (Forge 1.20.1): casting from a fed tank, melt raw iron and cast, smeltery report, cast out into block and ingots, alloying, carrying lava into the fuel tank, bucketing lava from a pool into it, building a smeltery and a foundry from their parts then melting iron in each, melting in a standing scorched foundry, and casting both controllers from fed tanks. Fabric 1.20.1 (Hephaestus, the Fabric port; `tinkers` set): building a smeltery and a foundry from parts and melting iron in each | No from-nothing controller: the first controller still needs molten copper/obsidian from somewhere (a fed tank, a seared melter, another smeltery) — building one is not modelled. Upstream Tinkers' Construct ships Forge/NeoForge 1.20.1 only (checked on Modrinth 2026-12-21), so there is no NeoForge 1.21.1 or Fabric build to run against; Fabric proof is Hephaestus 1.20.1 (beta), whose droplet fluid amounts are normalised to millibuckets at load |

Refuelling knows 17 blocks. Scenario-proven: Tech Reborn solid fuel generator, Botania
gourmaryllis and endoflame (in the mana setup), Thermal stirling dynamo, Ender IO
stirling generator, AE2 vibration chamber, Powah starter furnator, Mekanism heat
generator, Create blaze burner, Ars Nouveau volcanic sourcelink (standing and in the
source setup), Industrial Foregoing pitiful generator, and the smeltery fuel tanks.
List-only (unit test): the other six Powah furnators.

## Where the scenarios run

Nightly (`release-nightly.yml`, Cloudflare-dispatched, 4 shards over
`tools/ci/run_tests.sh`): base scenarios on all four loaders, Fabric mod sets for
Create / Botania / Tech Reborn / Hephaestus (Tinkers), and the `pack` set on a production Forge 1.20.1 server
with all target mods together (`tools/ci/forge_pack.sh`; Tech Reborn is not in the
pack). On a PR, `[scenario:<regex>]` plus `[set:pack|create|botania|techreborn|tinkers]` runs
the matching mod scenarios with the mods installed, the same way the nightly does.
