# Building

What it does: "build a shelter" / "build a nether portal" / "build a smeltery" / "build a coke
oven" / "build a blast furnace" — the companion gathers the materials through the planner (the
same way it gets anything else), walks back to where the order was given, and places the blocks.
Example: told to build a shelter empty-handed next to a birch forest, it fells birch, crafts
birch planks, and puts up a 5×5 hut with a doorway; told to get coal coke with coke bricks and
an engineer's hammer in its pack and no oven standing, it builds and forms the coke oven first,
because the planner puts the build in the plan.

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
  itself is cast, not crafted, so a from-nothing build can stall on getting one — carried or
  stored parts are used as they are.
- **Coke oven** (Immersive Engineering): 27 coke bricks in a 3×3×3 cube, hammered on the centre
  of the front face to form it. Coal in, coal coke out (90 s a run); creosote stays in the oven
  (no bucket work yet), so a full creosote tank eventually stops it.
- **Blast furnace** (Immersive Engineering, crude): 27 blast bricks in a cube, hammered the
  same way. Iron plus one coal coke per run makes steel (60 s); slag is taken out with the
  steel. The crude furnace takes no automated input, so it is loaded through its own
  inventory slots, as a player loads it through its screen. The improved furnace (reinforced bricks, hopper, preheaters) is not built.

## Planner integration

Three stations are buildable (`Blueprints.forStation`): the coke oven, the crude blast furnace
and the smeltery behind a melt faucet. When a plan needs one and none is standing nearby, the
planner plans its materials and forming tool, then a `Step.Build`, then the recipe — building
once is priced dearer than using a standing machine or a simpler route, so it only happens
when the route needs it. Every other standing-only machine (anything needing power, rotation,
mana, source or LP the companion cannot supply) is still refused without one standing. A bare
casting table is not a smeltery and is never "built" into one.

Build orders queue, persist across restarts (`GoalCodec`), and report done/failed like other
finite goals. The anchor does not persist: a build resumed after a restart or revival re-anchors
where the companion then stands and may rebuild there; cells already standing at the new site
still count. Telemetry does not record build tasks yet (the worker's task allowlist would need
`"build"` added in the same change).

## Tests

- Core: `BuildTest` — layouts, parsing, codec round-trip, gather-then-place, material
  fall-through, exact material with no substitute, standing cells not gathered for, forming a
  coke oven (hammer gathered, kept), and the planner building the oven a coal-coke route needs
  (and not rebuilding a standing one).
- Arena: `tools/ci/build_scenarios.py` (registered into `scenarios.py` by one hook line) —
  shelter from carried planks, shelter gathering its own timber, portal frame from carried
  obsidian, portal frame mining its obsidian. Targeted shard: `[scenario:build a]`.
- Arena (pack set, Forge with the mods): `tools/ci/multiblock_scenarios.py` — build a smeltery
  from its parts and melt iron in it, build a coke oven because the coal-coke plan needs one
  (no build order given), build a blast furnace from blast bricks and make steel in it.
  Targeted shard: `[scenario:build a (smeltery|blast furnace)|coal coke] [set:pack]`.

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
