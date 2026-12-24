# Search process spec (every situation)

Written after three consecutive search-beyond-bound arena failures
(51508071991, 51510039764, 51512134569). No search behaviour change
until this spec is implemented as one mechanism and its falsifier
arena passes. A merged PR is not proof.

## Habitat model
Each source declares search kind (PROSPECT/SURFACE/WATERSIDE/CAST/SEEN)
and habitat: where it generates (dimension, surface/underground,
waterside, biome class when known). Unseen search only goes where the
habitat can occur; seen sources are gathered directly. Pricing uses
habitat rarity, never equal price for rare vs common (red sand): unseen
price and ring budget derive from habitat fraction (biomes that are its
habitat / dimension biomes, surface rules included), no id table.
Habitat presence is derived for every source kind from the dimension's
biome data: mob spawn settings, structure spawn overrides whose biomes
occur here, placed-feature config block states (nested providers
included), and terrain families. No species table. A source absent
here is infinite-cost unseen and gathered normally when seen; CAST and
GROW sources are manufactured, not habitat-searched. Unknown registry
data fails open (no block) rather than inventing absence.

## Starting position
- Surface/waterside/cast-fluid/mob search starting underground escapes
  first (one surface classification), then searches on the surface.
- Prospect search digs to worldgen level, branch-mines, relocates.
- Seen-only source with none in sight fails with that reason.

## Direction and ring selection
Search is systematic coverage, not random wander:
- Ring 0: scan radius around anchor.
- Rings expand around the ORIGINAL anchor (radius 40, then +32 per ring;
  scan radius 20 so chord coverage overlaps radially). Each ring is
  eight bearing legs in order; every leg target is ring edge on that
  bearing from the ORIGINAL anchor, not from wherever a leg ended.
  The anchor never relocates during a job.
- A leg is one navigation goto; arrival, expiry, or nav failure is
  recorded with reason. Random local legs never override a ring leg.
- Waterside legs target water edges; surface legs stay on surface
  heightmap; mob legs dwell at endpoints for spawns.

## Leg target reachability
Leg target must be in loaded chunk or heading into loadable terrain;
unreachable leg (nav skip/blocked) records reason and advances
bearing, never re-picks same leg on unchanged state.

## Coverage recording
Coverage = searched cells (chunk grid) per ring/bearing, recorded in
decision events: ring, bearing, leg target, arrival/expiry, covered
count, target seen or not. Progress is coverage increase only.

## Exhaustion, relocation, give-up
- Exhaustion: ring coverage complete (all bearings) with target unseen
  expands to the next ring.
- Give-up: rarity-derived radius budget (unknown habitat 264) or hard cap exhausted, or habitat does
  not occur in this dimension; source excluded with recorded reason.
  Leg expiry/nav-skip/no-progress advances the bearing with the outcome
  recorded; it never re-picks the same leg or resets the anchor.
- Timer alone never exhausts while coverage is increasing; coverage
  alone never extends past hard cap.

## Evidence
Every search failure dump shows: goal, source/search kind, anchor,
ring/bearing, leg target, coverage, last leg outcome, position/class.
If dump cannot distinguish leg override vs nav failure vs habitat
absence, only telemetry/arena changes ship.
