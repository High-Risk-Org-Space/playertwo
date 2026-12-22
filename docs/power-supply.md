# Power supply: charcoal, mana, LP and lava

What it does: the companion makes its own common fuel and fills a blood altar, instead of
every supply being the player's job. Example: told "get 8 charcoal" next to two trees with
nothing but cobblestone in its pack, it fells logs, crafts a furnace, burns planks from the
same trees to smelt the first charcoal, and hands back a stockpile; told "build a tier 1
blood altar then sacrifice 1000 lp then get 1 blank slate" with a sacrificial dagger, a
stone and some bread, it builds the altar, gives five hearts of its own health to fill it,
eats to recover, and infuses the slate.

## Charcoal, the common fuel

- **Bootstrap**: a plain furnace burns planks (one and a half smelts each) as well as coal
  and charcoal (eight each), and the planner now prices fuel by how long it burns
  (`"minecraft:oak_planks@1.5"` in `adapters/minecraft.json`). So charcoal no longer needs
  coal or charcoal to already exist: logs in, planks for the fire, charcoal out. The vanilla
  blast furnace and smoker refuse wood, so they keep coal/charcoal fuel only.
- **Stockpile**: "get 16 charcoal" is an ordinary order; "keep 16 charcoal stocked" is a
  stock rule, topped up from trees when idle. Charcoal then feeds furnaces, generators the
  refuel order knows, and the blast furnace below.
- **Coke oven** (Immersive Engineering): logs through a standing (or planner-built) coke
  oven also make charcoal; the creosote those runs leave is bucketed out only by a creosote
  bucket order (two coal or four logs a bucket), not by a charcoal or coal-coke order. The planner picks whichever
  route is cheaper here; a furnace is usually quicker, an oven already standing wins when
  no furnace route is to hand.
- **Blast furnace** (IE): steel burns one coal coke **or four charcoal** per 60-second run
  (a charcoal covers 15 seconds). The adapter declares that as an uneven extra input
  (`immersiveengineering:coal_coke|minecraft:charcoal@4`); the planner gathers one kind at
  its own count. The alloy kiln burns charcoal or coal from its fuel slot, modelled as
  ordinary furnace fuel in the adapter pack, and a plan needing the kiln builds it.

## Mana

- **Planner-built Botania stations generate their own**: a terra plate or runic altar the
  planner raises carries four endoflames firing into its pool, an alfheim portal eight
  (a generation line into each pylon pool, west as well as east), drop-fed charcoal as
  the build completes (8 for the altar, ~9,600 mana against an elemental rune's 5,200;
  16 for the plate/portal, ~19,200), and the plate gets a spark placed on it and one
  on its pool. Explicit build orders stay bare; the mana setup is its own order, refuel-fed.
- **Standing stations are supplied too**: a mana pool, runic altar, terra plate or alfheim
  portal found standing with an empty pool and no endoflames generating into it gets a
  supply line planned and built anchored on the standing station (both pools for the
  portal, pool and sparks for the plate), instead of a craft throwing its inputs at a dry
  pool. Pools the world scan reports already charged (200,000 / 500,000 mana) are used
  as they stand, with no supply built and no fuel gathered for mana already there.
- **Scale**: one charcoal is ~1,200 mana over 40 seconds in an endoflame (30 mana/s a
  flower generated, but one basic spreader delivers only ~80 mana/s into the pool —
  160-mana bursts, arena-measured). Terrasteel is 500,000 mana (~417 charcoal, ~104
  minutes at four endoflames through one spreader) and opening the alfheim portal
  200,000 (~167 charcoal, ~21 minutes at eight endoflames through two spreaders;
  east-only generation would be ~42). The planner gathers
  that charcoal — less the build's drop-feed and any mana already in the pools — as
  carried fuel before the craft, which then waits on the pool refuelling the endoflames
  from it (never queueing more than two pieces a flower, so none despawns uneaten) and
  throws its inputs only once the pool can pay. Generation stopping short fails with the
  pool's mana against what is needed and the shortfall in charcoal; the brain then
  gathers a batch of charcoal, refuels, and retries (bounded rounds), rather than leaving
  the craft dead on fuel nobody planned for.

## Blood altar LP

- **Order**: "sacrifice" (1,000 LP), "sacrifice 5000 lp", "fill the blood altar"
  (10,000 LP, a tier 1–3 altar's base capacity), chained like any order:
  "build a tier 1 blood altar then sacrifice then get 1 blank slate".
- **Mob first**: with a dagger of sacrifice carried and an adult mob standing by the altar,
  the mob is sacrificed (Blood Magic pays per health left: a cow is about 1,000 LP, a
  villager about 2,000, most monsters far less per heart, more with runes of sacrifice). The companion does not herd mobs to the altar;
  the mob has to already be there, as in a pen built against it.
- **Then its own health**: with a sacrificial dagger carried, one heart per 200 LP, at most
  one heart a second, standing within two blocks of the altar. It stops at three hearts to
  eat, and stops altogether — saying how much went in — when it is too hurt and has nothing
  to eat. There is no passive regeneration to lean on: LP costs food and time. Ask for what
  the next recipe needs; filling past the altar's capacity wastes hearts.
- The daggers must be carried (or got first: a sacrificial dagger is an ordinary craft; a
  dagger of sacrifice is itself an altar infusion, so it comes after a first fill).
  Blood Magic refuses fake players, so the daggers alone fill nothing through the
  stand-in: the companion pays the heart (or kills the mob by the altar, dagger in hand)
  and the LP is credited through the altar's own sacrifice entry point at the dagger's rate. Runes of sacrifice
  therefore don't raise the yield, and filling past the altar's capacity wastes hearts.
- **Soul network, through a bound orb**: "charge the blood orb" (1,000 LP),
  "charge the blood orb 5000 lp", "fill the soul network" — the companion seats the
  highest-tier bound orb it carries in a nearby altar, sacrifices as above, waits while
  the altar drains through the orb into the network it is bound to (a weak orb takes
  2 LP a tick, so 1,000 LP is about half a minute of draining, plus a few seconds for
  the altar's buffer to finish feeding the tank), then takes the orb back,
  binding intact. The alchemy table spends that network the same way: a recipe order
  places the table (both halves), installs the best bound orb carried, and refuses at
  once — before any inputs go in — if the orb is unbound or below the recipe's orb tier.
- **Hard limit**: binding is the owner's one right-click. Blood Magic's binding handler
  and the orb's own use both refuse fake players, and the companion is not a player with
  a network of its own, so it cannot bind an orb or start a network, and it will not
  forge a binding. Hand it an orb you have bound and it can charge and spend your
  network; an unbound orb is refused with that reason, not sacrificed into an altar that
  drains nowhere. The network's exact LP is not read back: charging is judged by the
  altar draining back to what it held before.

## Smeltery lava

- `refuel` (and melting that finds the tank cold) now buckets lava out of a nearby lava
  source into the fuel tank when an empty bucket is carried and no tank or carried
  container holds fuel. It stands beside the lava, never in it, and the source block is
  spent as a bucket spends it. A lava bucket is also a planner source now
  ("get a lava bucket" fills one at a lava source), like a water bucket.
- Blazing blood (the hotter fuel) is not supplied: it comes from a blaze melted in the
  smeltery, which is not work the companion does.

## Pitiful generators and the dissolution chamber

- A pitiful generator makes 30 FE/t. The dissolution chamber draws more than that per
  tick, so one generator beside it starves: arena-measured at 60 FE stored in 60 s
  beside, on top of, facing the chamber, and wired through a cable — adjacency and
  facing were never the problem, the rate was. Three generators around the chamber
  make 90 FE/t, at or above the draw, and run it; the adapter setup also pre-charges
  the chamber for 20 s before inputs go in, so the work buffer starts ahead. The
  latex processing unit draws 20 FE/t, which one pitiful generator sustains.
- Charcoal is valid pitiful fuel and is inserted like any generator fuel; the refuel
  order tops every standing pitiful generator up from carried charcoal. A biofuel
  generator (160 FE/t) is refuelled by inserting a biofuel bucket, which the bioreactor
  route makes from seeds and water.
- Draws the setups are sized against: stonework factory 60 FE/t (two pitiful
  generators, pre-charged 10 s), sewage composter / spores recreator / resourceful
  furnace 40 FE/t (two), dye mixer 30 FE/t and bioreactor / water condensator (one).

## Tests

- Core: `PowerSupplyTest` — charcoal planned from logs alone burning planks, blast-furnace
  fuel counts (four charcoal pass, three fail, one coal coke passes), coke-oven charcoal
  standing and planner-built, lava bucket from a lava source, sacrifice and charge-orb
  parsing/codec, a mana-short craft gathering charcoal, refuelling and retrying.
  `BuildTest` — mana arithmetic (417/167 charcoal, ~104/~21 minutes), sustained charcoal
  gathered by the planner beyond the drop-feed, both alfheim pools generated into, a
  standing empty pool supplied and a charged pool used as it stands.
- Arena: `tools/ci/build_scenarios.py` — planner builds a powered runic altar and makes a
  water rune from generated mana; planner terra plate / alfheim portal generate past the
  drop-feed's 19,200 mana from gathered charcoal while the craft waits (both alfheim
  pools polled, west included — terrasteel-scale mana itself is ~104 minutes at 20 TPS,
  so the scenario proves the sustained rate, not the ingot); a standing empty mana pool
  is supplied and infuses manasteel. Targeted shard:
  `[set:botania][scenario:planner (builds a powered|supplies a standing)]`.
- Arena: `tools/ci/power_scenarios.py` — charcoal stockpile from gathered logs (base and
  pack sets); pack: self-sacrifice and mob-sacrifice slate infusions with no harness LP,
  a bound orb charged by sacrifice and spent twice at a placed alchemy table (the orb
  arrives bound, as an owner's click leaves it; no harness LP), an unbound orb refused,
  charcoal in a built coke oven, steel in a blast furnace burning charcoal, lava bucketed
  from a pool into the smeltery. Targeted shard:
  `[set:pack][scenario:charcoal|blood altar|blood orb|blast furnace burning|bucket lava]`.
