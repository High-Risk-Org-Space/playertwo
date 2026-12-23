# Playthrough segment specification

Spec first: this document defines what should happen in every segment situation
before implementation. A failure report must state the exact why from evidence
(milestone line, failure dump, plan/navigation change reasons), measured against
this spec — not a plausible explanation.

## Checkpoint definition

A checkpoint is **items only**: inventory plus chest storage. It is not a world
snapshot and not a seed. World and seed must not matter: a brand-new world plus
the iron-kit inventory must continue the diamond route, and likewise for every
segment. Segment testing therefore runs across varied worlds/seeds with a
defined starting inventory and a defined target per segment.

Each segment spawns in a fresh world (any seed), receives exactly its defined
starting inventory, a chest beside spawn holding its defined chest items, and
one order chain (its target milestones). Nothing else is seeded: no structures,
no POIs, no terrain edits, no prior world state. If a segment only passes on
one seed or needs world state from a previous segment, that is a failure of
the companion or of this spec's starting kit, and the dump must show which.

Unseeded start-to-finish (`SEGMENT=all`, fresh world, nothing given) is the
final integration proof only, not the segment-testing workflow.

## Segments: defined start, defined target

Starting inventories are defined in `SEGMENT_START_STATES` in
`tools/ci/playthrough.py` and must match this table. A segment's start is the
previous segment's defined end state: its milestone outputs plus the working
kit a player would be carrying at that point.

| Segment | Defined start (inventory; chest) | Target milestones |
|---|---|---|
| foundation | nothing | shelter; first base kit (chest, furnace, stone sword, 8 torch) |
| iron | base kit: chest, furnace, stone sword, 8 torch, stone pickaxe, wooden axe, crafting table, planks/logs/dirt/cobble/sticks; chest: logs, cobble | iron age kit (iron pickaxe, iron sword, shield, bucket) |
| diamond | iron kit: iron pickaxe/sword, shield, bucket, table, furnace, 16 torch, stone pickaxe, cobble/dirt/planks/sticks, cooked beef; chest: cobble, logs | diamond pickaxe; diamond gear (sword + full armour); bow, 64 arrows, 16 cooked beef, 64 cobblestone |
| enchant | diamond kit: diamond pickaxe/sword/full armour, bow, 64 arrows, 16 cooked beef, 64 cobble, shield, bucket, table, furnace, 16 torch, dirt, sticks; chest: cobble | 3 lapis, enchanting table, enchant diamond sword |
| nether | diamond kit (as enchant) | flint and steel, portal frame, enter nether, find fortress, 12 blaze rods, 6 ghast tears, return to overworld |
| pearls | diamond kit (as enchant) | 24 ender pearls |
| finale | diamond kit + 12 blaze rods, 6 ghast tears, 24 ender pearls, flint and steel, 10 obsidian, enchanting table, 3 lapis; chest: cobble | 20 eyes of ender, 28 glass, find stronghold, enter end, dragon fight, respawn dragon, dragon fight again |

## Expected behaviour in every situation

- Segments run in parallel, fail-fast off. No segment gates another; all
  failures are reported together in one run.
- Seeds vary: the same segment with the same defined start must reach its
  target on any seed. A seed-specific failure is reported with seed, segment,
  milestone, and dump evidence; it is not hidden by rerunning a known seed.
- Proof is by milestone completion lines, inventory, and dimension — never by
  marker alone. A PASS whose inventory/log does not show the target items is
  not proof.
- Plan stability: executing a planned step must not alter the remaining plan
  without outside influence. Chance outcomes (e.g. branch mining returns
  nothing) legitimately replan, but every plan/navigation change records why
  and whether the cause was outside influence or the plan's own execution.
  Self-induced plan change is the defect; the dump must make it visible.
- Established repeat/loop/stall fails fast with a dump, in game ticks, without
  false-aborting legitimate progressing work (branch mining, smelting,
  growing, long travel).
- Caps are game ticks/days from observed pass/progress evidence. Raising a cap
  is not a fix.

## Failure evidence

Every segment failure produces: milestone line (pass/stall, game ticks, cap,
dimension, position, goal, inventory), failure dump (state, plan step,
have/need, block map, decision/action timeline with repeats collapsed), and
the segment's defined start state and seed. Reports group all segment
failures from a run together, each with exact cause from that evidence,
what was attempted, and why it did not fix it.
