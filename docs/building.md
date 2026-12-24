# Building

What it does: "build a shelter" / "build a nether portal" / "build a create press" / "build a terra plate" / "build a smeltery" / "build a coke oven" — the companion gathers the materials
through the planner (the same way it gets anything else), walks back to where the order was
given, and places the blocks. Example: told to build a shelter empty-handed next to a birch
forest, it fells birch, crafts birch planks, and puts up a 5×5 hut with a doorway; told to build
a portal with no obsidian, it goes and mines obsidian first (diamond pickaxe permitting);
told to get coal coke with coke bricks and an engineer's hammer in its pack and no oven
standing, it builds and forms the coke oven first, because the planner puts the build in the plan.

## Arbitrary layouts

What it does: "build layout stone bricks at 0 0 0, oak stairs at 1 0 0 facing north,
glass at 0 1 0" — the companion gathers exactly those blocks and places each at its
offset from where it stood when the order started. Example: a two-block step with a
glass pane above it, stated in one order, no named blueprint needed.

Each cell is `<item> at <x> <y> <z>`, optionally `facing <direction>`, or a state list
in brackets joined with '+' (`oak_stairs[facing=north+half=top] at 1 0 0`). Cells are
exact: that block, that state. An unknown item, a repeated cell, or an offset beyond
64 refuses the whole order rather than guessing at part of it.

## Regular building vs build capability

What it does: two kinds of order share the build goal. Regular building — a shelter, a
stated `build layout` — repeats the place-block primitive over stated cells; proving it
proves placing, not building. Build capability is constructing a modded multi-block
structure following its recipe: required blocks at required positions with required
orientation, materials gathered through the planner, cells placed through the same
place primitive, and a formed pattern read back from the world before "Built" is
reported. Example: "build a smeltery" follows the Tinkers' declaration (controller and
drains facing out) and only reports built when that pattern stands; "get coal coke"
with no oven standing plans the IE coke oven from its declaration, hammers the cube
into form, and verifies the formed block.

Structure recipes are adapter data, not code tables: a pack declares `structures`
(required `cells`, an optional forming `finish`, and the `formed` validation pattern)
and one generic derivation turns a declaration into a build. Declared so far: the
Tinkers' smeltery, the Botania terra plate, and the IE coke oven. A declaration with
no formed pattern is refused at load — that is regular building. Layouts not yet
declared (foundry, alfheim portal, blood altar tiers, machine setups, Industrial
Foregoing plants — single-block machines plus a setup arrangement, not a formed
multi-block recipe) remain named layouts below; they are not build-capability proof
until declared and formed-verified the same way.

## The goal

`Goal.Build(name, placements, finish)` is the general place-blocks-at-positions goal. A
placement is an offset from where the companion stood when the order started, an item, whether
the cell must hold that block exactly, and optionally which way it must face. `finish` is null
unless the placed blocks still need forming into a machine with a tool (an IE cube hammered
into a coke oven); the tool is gathered like a material and kept.

- **Exact** cells (portal frame, every multiblock cell) must end up as that block, facing the
  way the layout says where it says one (a smeltery drain's hole faces out); a wrong block in
  the way is mined out first (containers/machines and protected blocks stop the build with a
  reason instead).
- **Loose** cells (shelter) are satisfied by any solid block already standing, so building
  against a cliff or an existing wall fills the gaps and never tears anything down.

The brain (`Companion.tickBuild`) resolves placeholder items, asks the body how many blocks are
still missing (`Body.remainingBuild`, so standing cells aren't gathered for), gathers the
shortfall through the planner (`executePlan`, shared with Obtain), then calls `Body.build` one
tick at a time. The body anchors the layout at the companion's position when the order starts,
places the first unfinished cell in reach (layout order: walls before roof, portal sides before
its bottom row), steps out of a cell it is standing in, and walks/travels to the next cell when
nothing is in reach. It gives up with a reason if a cell can't be reached, can't be changed
(claims/protection), or is blocked by something it may not break.

Placeholder materials (`Blueprints.GROUPS`) resolve in preference tiers: for a shelter, any
planks first (cheapest plan wins, so the local tree species and what's already carried beat
abstractly cheaper wood that isn't here), then cobblestone, then dirt. If gathering the chosen
material fails here, the next tier is tried instead of abandoning the build. An exact material
(obsidian) has no substitute: failure ends the order with the reason.

Layouts (`core/src/main/java/dev/playertwo/core/blueprint/Blueprints.java`):

- **Shelter**: 5×5 hut centred on the companion, walls two high, flat roof, one-wide doorway in
  the south wall, 55 blocks. No floor (the ground is the floor), no door block, no levelling:
  on a slope the walls can float or bury a course. Flatten first for a tidy site.
- **Portal frame**: minimal 10-block frame (corners omitted, as players build it to save
  obsidian), interior two wide × three tall, east–west plane, bottom row sunk into the ground.
  Lighting it and travelling through are not part of this goal.
- **Smeltery** (Tinkers' Construct): the smallest working one, north of the companion — 1×1
  interior over a seared-brick floor, controller north, fuel tank west, drains east and south
  with faucets over a casting table and basin, corners omitted. 9 blocks. It still needs lava
  in the tank and a cast before it makes anything; melt/cast work fetches both. The controller
  itself is cast, not crafted (a brick block consumed in a basin under 360 mB of molten copper):
  the planner casts one from a fed tank, a standing smeltery/foundry, or — the first one,
  from nothing — a seared melter it builds itself (below).
- **Foundry** (Tinkers' Construct): the same layout in scorched blocks with a foundry
  controller (cast likewise, under molten obsidian), plus the corners and edges a foundry must
  include where a smeltery may omit them (full 3×3 floor, four wall corners) — 21 blocks. Scorched table/basin run the same casting
  recipes as seared ones, so melt/cast/report/empty/refuel work on a foundry as on a smeltery;
  `check the foundry` and `empty the foundry` are understood too. A foundry does not alloy:
  an alloy pour behind a foundry faucet fails with that said, rather than waiting.
- **Seared melter** (Tinkers' Construct): a heater at ground level with charcoal fitted as
  the build completes, the melter on top of it, faucets east and south over a casting table
  and basin — 6 blocks. Solid fuel burns at 800 degrees, enough for copper (500) and iron
  (800); it holds one fluid and does not alloy. This is how the first smeltery controller is
  cast: 360 mB of molten copper over seared bricks in the basin, planned and built by the
  planner when a route needs a controller and none stands. A standing melter on a fuel tank
  is used too, its tank topped up like a smeltery's.
- **Scorched alloyer** (Tinkers' Construct): a fuel tank at ground level with a lava bucket
  poured in as the build completes, the alloyer on top, ingredient tanks west and north,
  faucets east and south over a scorched basin and table — 8 blocks. At lava heat (1000
  degrees) it combines the fluids in its side tanks: water (a catalyst, not consumed) and
  lava make molten obsidian, which casts the first foundry controller over scorched bricks.
  Only alloy parts that come in a bucket are fed this way.
- **Coke oven** (Immersive Engineering): 27 coke bricks in a 3×3×3 cube, hammered on the centre
  of the front face to form it. Coal in, coal coke out (90 s a run) and 500 mB of creosote a
  run in its tank: "get a creosote bucket" runs two coal (or four logs) and fills a carried
  empty bucket from the tank, taking the coal coke out with it. A run ordered for the coke
  alone still leaves the creosote behind.
- **Blast furnace** (Immersive Engineering, crude): 27 blast bricks in a cube, hammered the
  same way. Iron plus one coal coke per run makes steel (60 s); slag is taken out with the
  steel. The crude furnace takes no automated input, so it is loaded through its own
  inventory slots, as a player loads it through its screen.
- **Improved blast furnace** (Immersive Engineering): the same cube in reinforced blast
  bricks with a hopper on top of the centre block, hammered on the front face's middle layer.
  Standing, it counts as the blast-furnace station (the adapter pack aliases it), so a steel
  order loads it through the top and takes steel and slag out; a plan that must build one
  still raises the crude furnace, which needs no steel of its own. Preheaters are not fitted:
  they need an LV supply to do anything, and none is built here.
- **Alloy kiln** (Immersive Engineering): 8 kiln bricks in a 2×2×2 cube, hammered on the
  front face's top block. Two metals over charcoal or coal fuel (modelled in the adapter
  pack) alloy in about ten seconds; a plan needing one builds it, like the coke oven.

## Planner integration

Seven stations are buildable (`Blueprints.forStation`): the coke oven, the crude blast furnace,
the alloy kiln, the smeltery/foundry behind a melt faucet, and the seared melter / scorched
alloyer behind theirs (how the first controllers are cast). When a plan needs one and none is standing nearby, the
planner plans its materials and forming tool, then a `Step.Build`, then the recipe — building
once is priced dearer than using a standing machine or a simpler route, so it only happens
when the route needs it. Every other standing-only machine (anything needing power, rotation,
mana, source or LP the companion cannot supply) is still refused without one standing. A bare
casting table is not a smeltery and is never "built" into one.
- **Terra plate** (Botania): 3×3 base sunk one block (livingrock centre/corners, lapis edges),
  plate on top. The explicit layout is bare. The planner-built variant adds a mana pool four
  blocks east with a generation line (spreader, four endoflames on sunk dirt) firing into it,
  drop-fed 16 charcoal (~19,200 mana), and a spark placed on the plate and one on the pool —
  a spark is an entity, so the body places it like a player as the build completes.
- **Alfheim portal** (Botania): livingwood frame (8 logs, 3 glimmering) in the east–west plane,
  gateway core at the bottom centre, a natura pylon on a mana pool four blocks out on each
  side. Explicit pools go down empty; opening takes a wand click (the elven-trade adapter
  carries that requirement) and 200,000 mana from the pools. The planner-built variant adds
  a generation line firing into each pylon pool (east and west, eight endoflames), drop-fed
  16 charcoal.
- **Runic altar** (Botania): altar, mana spreader two blocks east, mana pool east of the
  spreader. A freshly placed spreader fires west before any wand binding, so the altar is in
  its line of fire. The explicit layout's pool goes down empty; the planner-built variant
  adds a second spreader east of the pool with four endoflames firing into it, drop-fed 8
  charcoal (~9,600 mana, an elemental rune is 5,200). No spark: the altar is fed by its
  spreader drawing on the pool.
  Terrasteel (500,000 mana, ~417 charcoal, ~104 minutes at four endoflames) and a portal
  opening (200,000, ~167, ~21 minutes at eight) are not one drop-feed: the planner gathers
  the sustained charcoal as carried fuel, the craft waits on the pool refuelling the
  flowers from it, and only throws its inputs once the pool can pay — thrown early they
  despawn in five minutes with the mana drawn lost. A station found standing with an empty
  pool gets the same supply line built anchored on it (both pools for the portal); pools
  already charged are used as they stand. When generation stops short the craft fails
  saying how much mana the pools hold of how much is needed and the shortfall in charcoal,
  and the brain gathers a batch, refuels, and retries.
- **Enchanting apparatus** (Ars Nouveau): arcane core sunk under the apparatus, eight arcane
  pedestals in a ring two blocks out, source jar three blocks south (source reach is ten).
- **Imbuement chamber** (Ars Nouveau): eight pedestals in the blocks touching the chamber
  (it sees no further, unlike the apparatus), source jar two blocks south, because the
  chamber only draws source from within two.
  Both explicit layouts' jars go down empty. The planner-built variants are powered: a
  volcanic sourcelink two blocks east of the jar, drop-fed 16 charcoal (2,128 source —
  a source gem is 500, an essence imbuement 2,000) as the build completes, so the recipe
  the planner built the station for can actually run. The refuel order tops it up after.
- **Infusion altar** (Mystical Agriculture): altar, eight infusion pedestals three blocks
  out (axes and (2,2) diagonals) and a floor lever beside the altar to start the infusion.
  The planner builds it when a seed route needs one, and a standing altar without its
  pedestals no longer counts as usable — the ring is raised where the companion stands.
- **Blood altar** (Blood Magic), tiers 1–5, as the mod checks them: bare altar; eight blank
  runes in a ring one block below; twenty more runes two below and wider, four stone-brick
  pillars capped with glowstone; twenty-eight more runes three below at five out, four
  taller pillars capped with large bloodstone brick (56 runes in all); fifty-two more
  runes four below at eight out with a hellforged block at each corner of that ring (108
  runes; the corners are hellforged metal, not beacons). "build a blood altar" means
  tier 2, and a plan that needs the altar builds the tier its recipe declares. The tier 4/5
  caps come from the demon-realm loop, so they must be carried or got another way, and
  the tier 5 ring needs four blocks of clearance under the anchor (not bedrock). LP is
  not building: the altar goes down empty and the `sacrifice` order fills it afterwards,
  from a mob by the altar or the companion's own health; `charge the blood orb` fills the
  soul network of a bound orb seated in it (see `docs/power-supply.md`). Binding an orb
  stays the owner's right-click.

The planner uses the same layouts (`Blueprints.forStation`): a recipe whose station is one of
these thirteen no longer needs the station standing — the plan gathers the structure materials,
adds a `Step.Build` (hammering the IE cubes into form), then crafts on the result, priced as a detour so a standing station or a
plainer route wins. Building must not recurse into itself (blank runes are made on the altar
they upgrade), so a station being built cannot supply its own materials. The Ars and Botania
layouts carry their supply (above); a blood altar still goes down empty and wants a `sacrifice`
order, and a station found standing is used as it stands — a standing plate, portal or altar
with an empty pool wants a mana setup or refuel orders beside it, exactly as a standing Ars
chamber with an empty jar wants a source setup.


Build orders queue, persist across restarts (`GoalCodec`), and report done/failed like other
finite goals. The anchor does not persist: a build resumed after a restart or revival re-anchors
where the companion then stands and may rebuild there; cells already standing at the new site
still count. Telemetry does not record build tasks yet (the worker's task allowlist would need
`"build"` added in the same change).

## Machine setups

The same goal builds working machine setups, east of where the companion stands, every cell exact
and oriented (a placement may carry blockstate properties — `axis=z`, `facing=west` — because a
shaft or saw facing the wrong way is a decoration). Materials are gathered through the planner like
any build, so a setup can be ordered empty-handed wherever its parts are gettable.

- **Create** (`build a create press|saw|mixer|compactor`, `build create crushing wheels`): depot +
  press, blade-up saw (its filter is set from a carried sample of the wanted output, since an
  input with several cutting recipes otherwise yields a random one), basin + mixer (driven by a
  cogwheel beside it, geared up by two large-cogwheel stages — the mixer has no shaft socket
  and will not turn below 32 RPM, so a water wheel's 8 RPM needs both stages), basin +
  press for compacting, and a counter-rotating crushing-wheel pair (one wheel fed through a
  cogwheel pair, the extra mesh reversing it against the other)
  with the drop gap between them. The press, compactor and saw are geared up one cogwheel step
  from their source (small cog in the machine's socket, large cog diagonally beside it), so a
  water wheel's 8 RPM becomes 16 RPM at the machine — 128 of the wheel's 256 SU for a press, so
  one wheel is enough. A carried creative motor is used if there is one, and then no water
  channel is built; otherwise a water wheel is gathered and the layout builds its channel with
  it: cobblestone walls containing a water source (poured from a carried bucket, the
  empty bucket returned) one block above and beside the wheel, flowing down its face, with
  the walls continuing to the ground as a pit around the outflow so it cannot flood the
  machine or wash dropped items away. Every
  layout's source sits on a horizontal shaft line a wheel can drive — the mixer's two gear
  stages drop its drive to basin height before turning north, and the crusher's feed gears up
  one cogwheel stage (at a wheel's raw 8 RPM the valid pair never pulls an item through; at
  16 RPM it crushes, drawing exactly the wheel's 256 SU) before turning north through one
  more gearbox — so mixer and crushing wheels get the same channel as the press. The
  mixing basin stands on a carried blaze burner if there is one, else a
  cobblestone base, one block up so the burner can be fed: charcoal heats it for heated recipes
  at 80 s a piece (its furnace burn time), and only a blaze cake superheats it (160 s, then
  250 s of normal heat) — no amount of charcoal reaches superheated, and the refuel order feeds
  a carried blaze cake before charcoal, so carrying both spends the cake first. Create's
  superheated recipe is fluid out (cobblestone to lava, 50 mB a piece): the planner scales it
  to a bucket's worth — 20 cobblestone plus an empty bucket — and the bucket is filled from
  the basin's tank. Heat is not modelled by the planner, so chain the refuel first:
  "build a create mixer then refuel then get a lava bucket".
  a carried blaze cake before charcoal, so carrying both spends the cake first.
- **AE2** (`build an ae2 inscriber|charger`, `build an me network`,
  `build an me controller network`, `build a large me network`,
  `encode a pattern for <item>`): machine + power beside it (carried creative cell, else a
  vibration chamber the refuel order feeds charcoal); the ME network is an interface, a drive
  and power — no controller, an ad-hoc network carries those two. The controller network adds
  the controller with an interface west, a pattern provider north and 1k crafting storage
  east, one fluix glass cable over the controller and the drive on top of the cable (the
  drive touches nothing but the cable, so storage only works through the controller's
  channels), and a molecular assembler over the provider. The large network runs a two-cable
  fluix smart dense spine over the controller (32 channels where glass carries 8) with a
  drive on top, a second drive, interface, pattern provider and assembler branching off the
  spine, 1k and 4k crafting storage, and an ME terminal and a pattern encoding terminal
  fitted as parts on glass-cable branches south of the spine (parts cannot attach to a dense cable). Cables and terminals are parts, not blocks, so
  each is shift-clicked onto the AE2 block or cable bus it connects to, like a player places
  parts against a machine — a plain click is swallowed by the block's own use — and a part
  cell counts as done only where the bus there actually holds that part. Any network gathers
  a 1k storage cell per drive with the build and fits it into the drive — a cell already
  carried is fitted instead, with its contents intact, since the actual carried stack is
  moved — and encoded patterns carried at build time are fitted into the providers the same
  way. The encode order gathers a blank pattern through the planner where none is carried,
  writes the item's crafting recipe onto it (or, where no crafting recipe makes it, the
  machine recipe the planner knows, as a processing pattern for a provider facing that
  machine) through AE2's pattern API — the same encoding its pattern encoding terminal
  writes in its GUI — and fits it into a pattern provider standing nearby, so autocrafting
  needs no terminal work from anybody; a provider already holding a pattern for the item is
  reported and no blank is spent. P2P tunnels and spatial IO are not built or linked: both
  must already stand. A vibration chamber is a real supply at this scale: 5 AE per fuel burn
  tick (one charcoal is 8,000 AE) ramping to 40 AE/t under load, against 1,000 AE for an
  inscriber run and 1,600 AE for a charger run.
- **Mekanism** (`build a mekanism enrichment chamber|crusher|combiner|precision sawmill|
  metallurgic infuser|osmium compressor|purification chamber|chemical injection chamber|
  chemical dissolution chamber|chemical oxidizer|chemical infuser|electrolytic separator|
  rotary condensentrator|chemical washer|chemical crystallizer|basic chemical tank`):
  declared through the six-side connection model, not hand-routed. Each machine lists the
  connections it needs (the adapter pack declares the same per recipe type), every kind of
  connection owns one side on every machine — power south, liquid on top, gas in west,
  second gas in east, gas out north, a separator's two gas outputs west and east, slurry in
  west and out east, items hand-fed — and the layout routes the universal cable, mechanical
  pipe and pressurized tube runs between the cells beside the machines on those sides,
  keeping tube networks carrying different chemicals one cell apart so they never merge.
  As the build completes, each machine's own side configuration is set to the assigned
  sides (NONE everywhere the layout connects nothing, byproduct gas outputs included, so
  they fill their tanks instead of ejecting into a neighbouring tube), read back to check.
  Grouped chains (purification, injection, slurry) are placed, not positioned by hand:
  each machine is declared by block and needs, links name what their conduit carries, and
  placement searches candidate cells for the arrangement routing with fewest new conduit
  cells, then smallest footprint, clear access in front of each machine and room to expand.
  The naive east row is always a candidate, so a group is never worse than the row. A link
  may join a standing pipeline carrying the same thing (power joins a standing cable), and
  laying no new conduit scores better than a parallel run, so beside an existing plant the
  group settles against its pipelines; with nothing around it builds the compact greenfield
  layout. A standing pipeline carrying something else is never joined.
  Facing therefore decides nothing: every machine faces north, and a separator's chlorine
  or an oxidizer's brine gas leaves on the configured side, not whichever face the default
  configuration ejects from. The power source stands behind the cable network facing north,
  so a heat generator's output face points into the cable (carried creative cell/cube, else
  a heat generator the refuel order feeds). One heat generator runs one machine: burning
  fuel it settles at about 112 J/t against a basic machine's 50 J/t, and its own buffer plus
  the machine's already cover the gaps, so neither a second generator nor an energy-cube
  buffer is built. The earlier arena stall was total fuel, not rate — a charcoal becomes
  80 mB of lava worth only about 900 J, so one 10 kJ enrichment or infusing run needs about
  a dozen charcoal; fed four coal it ran dry a third of the way through. A full refuel load
  of 16 charcoal finishes with room to spare. The purification chamber is the first gas
  chain: an electrolytic separator east of it, its oxygen output tubing to the chamber's
  west side, its hydrogen output tubing into a basic chemical tank so hydrogen has
  somewhere to go instead of filling the separator and stopping it, cables on both
  machines' south sides and the source behind the network. A water bucket is gathered with
  the build and poured into the separator as it completes (empty bucket back), about
  500 mB of oxygen against the roughly 200 mB a purification run spends, so a clump order
  builds the whole chain and runs it with no flint carried; carried water buckets top the
  separator up while a batch waits. A purification chamber standing without a separator
  nearby is not a working station to the planner: a clump order builds the chain instead of
  failing at the bare chamber. The chemical injection chamber builds its hydrogen chloride
  chain south of it: salt in two chemical oxidizers becomes gaseous brine, a rotary
  condensentrator condenses it to liquid brine for a separator, whose chlorine meets a
  second separator's hydrogen in a chemical infuser (which input each gas takes is the
  recipe's; which side it arrives on is the model's). A run spends about 200 mB of hydrogen
  chloride, which is 140 salt gathered with the recipe and fed to the oxidizers as they
  empty; salt itself is the player's to supply. The chemical dissolution chamber builds the
  slurry chain: dissolution, washer and crystallizer east along a row, slurry out of each
  east side into the next west side, and the sulfuric acid chain south of them (sulfur dust
  oxidizer, two infusers, separator oxygen, condensentrator water vapour switched to
  decondentrating as the build completes). One ore and one sulfur dust make five crystals;
  the washer's five buckets of water are poured in as the build completes and topped up
  from carried buckets. The oxidizer, infuser, separator, condensentrator, washer and
  crystallizer also build as single machines with their connections configured, and a basic
  chemical tank builds alone as gas storage. Power in every gas layout is a carried creative
  cell/cube only: a heat generator's ~112 J/t cannot run these chains together, so the
  layouts say so instead of building setups that stall.

These setups are static and semi-permanent: they stay standing where built (unlike the
adapter-declared setups, which are packed back up), and refuelling them is the refuel order's
job from then on.

- **FE generators** (`build a thermal|ender io|powah|techreborn|pitiful generator`, `build a
  power plant` for the thermal one): a machine with its charcoal generator beside it in the
  adapter setup's proven geometry — pulverizer + stirling dynamo facing it, SAG mill + stirling
  generator facing it, energizing orb + rod over a cable + furnator, grinder + solid fuel
  generator, dissolution chamber + three pitiful generators around it (one was arena-disproven as chamber power — 60 FE stored in 60 s beside, on top, facing, and cabled — because 30 FE/t can never keep the chamber's work buffer ahead of its draw; three make 90 FE/t and run it). Unlike the adapter setups, which pack
  up after one recipe, these stay standing as a semi-permanent plant. The build also gathers
  and fits the extras (`Blueprints.extras`): 4 charcoal into the generator, and for Ender IO a
  basic capacitor into both mill and generator (neither runs without one); extras a standing
  block already holds are not gathered again. After that the `refuel` order (or a standing
  refuel work order) tops the generator up with carried charcoal, which the planner can make
  from logs (the furnace burns planks from the same trees for the first batch, so no coal/charcoal seed is needed — see `docs/power-supply.md`) — so "get 8 charcoal then build a thermal generator then refuel then get 1
  thermal:iron_dust" runs the pulverizer on generated power with nothing creative supplied.
- **Industrial Foregoing plants** (`build a latex line`, `build a stonework factory`,
  `build a laser drill`, `build a fluid laser drill`): the latex line stands the fluid
  extractor ringed with logs, two mechanical pipes into the latex processing unit and a
  pitiful generator on each machine, with a gathered water bucket poured into the unit as
  it completes, so dry rubber follows from piped latex with no latex bucket carried. The
  stonework factory stands with two pitiful generators and its water and lava buckets
  poured in; generation/crush/smelt actions are set per obtain order. The laser drill
  stands its drill one up and two north of the ore laser base with a pitiful generator
  each side of the drill, a white lens fitted and mining depth set to 10; output is
  weighted by biome and depth, never promised. The fluid laser drill is the same layout
  over a fluid laser base and is a build order only (lava is nether-biome gated, ether
  gas wants a wither under the base).

Planner integration: an explicit order whose only blocker is one of these stations not standing
nearby builds the setup first (once per order chain, only when every material is carried or
plannable here), tops carried fuel up to a full refuel load of charcoal and refuels it if the
source burns fuel, then resumes the order against the standing station. The planner itself still
never treats a carried machine as a working station — the setup has to actually be built and
powered first.

## Power supplies

Mana and source generation are explicit build orders of their own, semi-permanent: built once
east of where the companion stands, left standing (never picked back up), and fed by the refuel
order whenever fuel is carried. The planner builds a supply on its own for Ars and Botania, as
part of the apparatus/imbuement and terra plate/alfheim/runic layouts above, and supplies a
standing Botania station's empty pool the same way; a standing Ars jar still wants the
explicit setup built beside it (or refuel orders) before the craft is ordered.

- **Mana setup** (`build a mana setup`, `build an endoflame setup`): mana pool, mana spreader
  two blocks east of it, and four endoflames on dirt sunk into the ground around the spreader
  (the dirt is their soil, so it stands on a stone floor too). The flowers auto-bind to the
  spreader on placement — no wand work — and a freshly placed spreader fires west, so its
  bursts land in the pool across the one-block gap. One refuel round drop-feeds each flower
  one coal or charcoal: about 1,200 mana per charcoal over 40 seconds, roughly 4,800 mana a
  round in the pool, which then pays for infusion directly or feeds whatever the player points
  at it. Beside a terra plate it fills a pool a spark network can draw on; half a pool per
  terrasteel is still ~104 refuel rounds of four, whoever arranges the sparks — which is
  why a planner-ordered terrasteel gathers its ~417 charcoal and refuels itself instead.
- **Source setup** (`build a source setup`, `build a volcanic sourcelink setup`): source jar
  with a volcanic sourcelink two blocks east, inside the five blocks a sourcelink pushes
  source into a jar. The sourcelink burns fuel dropped beside it; the refuel order drop-feeds
  it one coal or charcoal at a time, 133 source each (burn time / 12), so filling the
  10,000-source jar takes about 75 charcoal fed over repeated refuel orders (the refuel job
  keeps feeding while fuel is carried). A lava bucket would be worth 1,666 source but is not
  drop-feedable fuel the companion carries, and the sourcelink's heat turning stone under it
  to magma and then lava takes ~150 fuel items, so charcoal is the practical feed. Machines
  draw on the jar by their own reach — imbuement chamber within two blocks, enchanting
  apparatus within ten — so where it is built decides what it feeds.

## Tests

- Core: `BuildTest` — layouts, parsing, codec round-trip, gather-then-place, material
  fall-through, exact material with no substitute, standing cells not gathered for, forming a
  coke oven (hammer gathered, kept), and the planner building the oven a coal-coke route needs
  (and not rebuilding a standing one).
  `MachineSetupTest` — machine layouts/orientation, orders, recipe-to-setup mapping, and an Obtain
  building the missing press then using it.
- Arena: `tools/ci/build_scenarios.py` (registered into `scenarios.py` by one hook line) —
  shelter from carried planks, shelter gathering its own timber, portal frame from carried
  obsidian, portal frame mining its obsidian. Targeted shard:
  `[scenario:build a]`. The modded structures are build-then-use arenas in the same file:
  terra plate, alfheim portal and runic altar in the `botania` set (and `pack`), enchanting
  apparatus, imbuement chamber and tier 3, 4 and 5 blood altars in `pack`. Materials are carried; the
  harness supplies only the power the layout leaves empty, once the build reports done.
  The power supplies are the exception, in the same file: the mana setup (`botania` set and
  `pack`) and source setup (`pack`) get no harness power at all — the pool/jar numbers are
  polled into a scoreboard as evidence while a refuel round's charcoal generates the mana a
  manasteel infusion spends, and five refuels generate the source a source-gem imbuement
  drains back out of the jar. Targeted shard:
  `[set:pack][scenario:generated (mana|source)]`. The planner-powered Botania stations are
  in the same file (`botania` set and `pack`): a water rune from generated mana with no
  build order and no harness mana, the powered terra plate / alfheim portal generating past
  the drop-feed's 19,200 mana from gathered charcoal while the craft waits on the pool
  (both alfheim pools polled, west included; terrasteel-scale mana is ~104 minutes at
  20 TPS, so the scenario proves the sustained rate, not the ingot), and a standing empty
  mana pool supplied by the planner infusing manasteel. Targeted shard:
  `[set:botania][scenario:planner (builds a powered|supplies a standing)]`.
- Arena: `tools/ci/machine_scenarios.py` — build-then-use for the Create press, saw, mixer,
  compactor and crushing wheels (pack and Create sets), AE2 inscriber, charger, ME network and
  controller network, and Mekanism enrichment chamber, metallurgic infuser, crusher, combiner,
  precision sawmill, osmium compressor and purification chamber (oxygen piped, no flint) on a
  creative cell (pack set).
  Targeted shard: `[set:pack][scenario:build and use]`.
- Arena: `tools/ci/power_scenarios.py` — build-then-refuel-then-use for the thermal, Ender IO,
  Powah and pitiful plants (pack set) and the TechReborn plant (techreborn set), each proving
  the product, the station, and machine + generator still standing afterwards; plus a thermal
  plant gathering its charcoal from arena trees. Targeted shard:
  `[set:pack][scenario:generator plant]`, `[set:techreborn][scenario:generator plant]`.
  Core: `PowerBlueprintTest` — layouts, extras, orders, codec.

## Playthrough milestone hook (not wired)

`tools/ci/playthrough.py` proves milestones by inventory, which a build can't satisfy (its
blocks leave the inventory). Wiring a shelter milestone needs a log-proved milestone there, e.g.
after "first base kit":

```python
("shelter", "build a shelter", {}, False),  # proved by "Built the shelter." in the log, not inventory
```

with the milestone loop also accepting `name == "shelter" and "Built the shelter." in log`.
That file is owned by the playthrough lane, so the hook is documented here instead of edited in;
the order, the completion line, and the anchor debug line (`build shelter anchored at x, y, z`)
are already in place for it. A portal milestone belongs after diamond pickaxe and likewise
proves by `Built the portal frame.`


Materials come from carried inventory first, then nearby chests and storage: before
planning an obtain or a build's materials, the companion glances into containers within
fetch range and withdraws what they hold, and only gathers or crafts what storage cannot
cover.
