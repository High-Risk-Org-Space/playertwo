# Long-range exploration: stronghold, fortress, cardinal travel

What it does: `p2 find the stronghold` throws eyes of ender and triangulates from their flight,
`p2 find a fortress` sweeps east-west looking for nether brick, and `p2 explore east 512` walks a
long leg in one direction. Example: give it an eye of ender, say "find the stronghold", and it
throws, walks an offset leg, throws again, and reports where the two bearings cross.

## Why it was needed

Gathering only ever looked nearby: block scans reach 20 blocks, the seen-count scan 12, and
wandering picks a random point 12-26 blocks away (the one horizon scan, for trees, samples 96
blocks but only in chunks already loaded). Nothing located a structure and nothing travelled
further than a marked place, so end-game progression (blaze rods, eyes, the stronghold) had no
way to start.

## Design choice: plays-fair, no structure lookup

The server can answer "where is the nearest stronghold" directly, and that was rejected: the
companion only targets blocks it could see, and reading structure positions would break that
rule in the place it matters most. Instead:

- **Stronghold**: the eye is thrown through the ordinary item use a player makes (via the same
  fake player used for block breaking, so other mods' hooks see a normal action), and only the
  eye entity's flight is observed — the bearing a player would read off it. The first leg walks
  forward *and sideways* (160 + 96): walking straight at the target keeps both bearings on one
  line, which never triangulates. Later legs cap at 256 blocks toward the triangulated estimate,
  with a confirmation throw on top of it; an eye that goes straight up/down means "below here".
  The eye is fetched back after each throw (about one in five shatters, as for a player).
- **Fortress**: no item points at a fortress, so it does what players do — long east/west legs
  (512) stepping south 384 between them, because fortresses generate in north-south strips and
  crossing strips finds one sooner than wandering. Nether-brick blocks (or a blaze) are counted
  only in chunks already loaded, sampled every second block within 28 blocks; a cluster ends the
  sweep and it walks to it. Six legs bound one order; ordering again sweeps on from wherever it
  stopped.
- **Cardinal travel**: a leg of up to 4096 blocks, walked in the usual navigation hops.

Chunk loading: a busy companion already holds the chunks around it (per-owner allowance,
expiring tickets — see `AreaKeeper`). Exploration additionally holds the chunks just ahead of
the heading, so ground exists before it is walked into, like a player's view distance. Nothing
is force-loaded permanently and no teleport is used to skip a leg: a blocked leg sidesteps up to
four times, then reports the blockage (a fortress sweep instead moves on to its next leg).

## Limits (known, not hidden)

- Terrain is still vanilla mob pathfinding in 16-block hops: oceans, lava lakes, deep ravines
  and nether cliffs can block a leg. It sidesteps and reports; it does not bridge, boat, or dig
  through. Nether travel in particular is only as good as the ground at its current height —
  there is no tunnelling at a safe Y yet.
- It needs an eye of ender in hand to start a stronghold search ("get 1 eye of ender then find
  the stronghold" chains through the planner). It does not yet decide on its own to go and get
  blaze rods/pearls first.
- Bearing accuracy is the eye's flight over ~12 blocks, so early estimates can be off by a lot
  at long range; the capped legs and confirmation throw are there to converge, capped at six
  throws per order.
- Structure detection is block-based: player-built nether brick / mossy stone brick counts, and
  a fortress buried in terrain with no brick within the sampled volume is walked past.
- The fortress sweep assumes the vanilla strip layout; modded nether generation may not match.
- Search state is not saved: a restart or death mid-search restarts the search from wherever the
  companion is (the goal itself survives, via the goal codec).
- Arena proof is simulated for the fortress (nether brick placed in a flat overworld arena) and
  for the eye (a flat world with structures off, so the eye correctly refuses to fly and is not
  consumed). Real stronghold triangulation is unit-tested on synthetic bearings; a real-world
  run is still owed before calling the stronghold leg proven.

## Portal travel and entering the end

What it does: `p2 enter the nether`, `p2 return to the overworld` and `p2 enter the end` are
explicit portal orders. Example: after "build a nether portal", "enter the nether" lights the
frame with carried flint and steel and steps through; after wandering to a fortress,
"return to the overworld" walks back toward the remembered portal before stepping through.

- Nether/overworld travel reuses the nearby-portal trip (scan radius 40, light an unlit frame,
  wait out the cooldown). A successful nether trip remembers roughly where the overworld portal
  is as the marked place `nether_portal` (scaled coordinates), so a return from far away first
  walks a leg to its scaled nether coordinates, then looks for the portal itself. If no portal
  is remembered and none is nearby, the order fails saying so.
- "Enter the end" digs a staircase down from where it stands (where "find the stronghold"
  left it), scanning already-loaded chunks for end portal frames as it goes, walks to the
  frames, fills empty ones with carried eyes of ender, and steps through the opened portal.
  It fails honestly when it digs to y=-45 without finding a portal room, when fluids block
  every staircase direction, or when it runs out of eyes. No structure positions are read:
  frames are only counted in loaded chunks, like fortress brick.
- The whole chain is exercised by `tools/ci/playthrough.py` (`[set:playthrough]`): fresh
  world, nothing seeded, milestones base kit through dragon respawn and a second fight,
  each proved by completion lines/inventory/dimension, with a failure dump at the stall.
