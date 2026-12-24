# Plan, path, source-search and escape stability specification

Spec first (2026-12-24): what should happen in every situation, before
implementation. Evidence: segment run 51483212093, foundation+iron pass
both seeds, diamond/enchant/nether/pearls/finale fail both, every cause
self-induced. A failure is measured against this spec with the exact why
from the dump in the same check that reports it; deferring the cause to a
later check is an incomplete check.

## Core rules

- One plan, one fixed quantified goal. The planner aggregates the total
  need for the goal (item, set, base) and gathers the total once; it never
  splits one need into "some now, some later". Exact yield continues the
  plan; surplus over the total means done, not closer to done and not a
  replan trigger by itself.
- Executing a planned step must not alter the remaining plan. Remaining
  plan after step A is the plan before A minus A. The remaining plan may
  change only for outside influence (world changed, survival preemption,
  owner order) or a chance outcome (empty branch mine, drop roll lost),
  and every change records which class and why.
- Idle never runs while an ordered goal/milestone is unresolved. A goal
  that finishes with a failure, or idle-enter before proof, aborts the
  test immediately with a dump (harness enforcement, PR #184).
- A failed plan/path is never re-chosen or re-executed on unchanged
  state. State change means a recorded change in searched area, position
  class (surface/underground/dimension), inventory/tools, seen sources,
  or the world cells the plan depends on. Clearing exclusions wholesale
  is not a state change.
- Conversely, a path invalidated by its own execution or by survival
  must not ban the sole legitimate approach forever: the ban applies to
  the identical plan on truly unchanged state, the skip is consulted at
  every navigation entry so the same work cell is not re-picked, and the
  caller must pick another target or fail the step with a reason instead
  of re-requesting the skipped cell.

## Path situations

| Situation | Correct behaviour |
|---|---|
| Same committed path requested again | Continue it; executing a node only consumes that node. |
| Different target while a path is committed | Refuse or preempt explicitly with recorded cause; never alternate targets resetting dig progress. |
| Step blocked, no distance improvement | Invalidate with cause class self-induced; identical path on unchanged fingerprint is banned; work cell skipped and skip consulted at travelNav/startApproach entry; caller picks another target or step fails with reason. No skipApproach repeat. |
| Survival preemption | Invalidate with cause class outside; after survival, the original target may replan (state changed by preemption); identical replan ban does not starve it. |
| World changed under path (scaffold removed, floor placed/mined) | Invalidate with cause; fingerprint oscillation does not evade the ban. |
| Job ended / goal changed | Invalidate with cause; a later identical request for a new goal is a new plan, not a loop. |
| Path completed | No ban; same route may be committed again later. |
| String-pull execution passes nodes | Index advances to farthest passed clear node; progress along the path never invalidates it. |

## Planner / source-search situations

Search method is part of the source declaration, priced honestly. Seen
beats unseen; a known production route beats unseen search (grow beats
unseen hay). Failed search records the searched area/state; the identical
plan is not re-chosen until state changes, and relocation moves the
search to unsearched ground instead of repeating it.

| Source situation | Search method |
|---|---|
| Ore at spawn level, unseen | Prospect: dig to worldgen level, branch-mine, excavate exposed veins. Never x-ray hidden ore. Empty branch is a chance outcome: relocate/resupply, recorded. |
| Bulk surface material (sand, red sand, gravel, dirt), unseen | Surface search: walk exposed terrain/shoreline/desert, dig exposed blocks. Never branch-mine underground where it does not generate. Common sand preferred over biome-restricted red sand when both unseen. |
| Waterside plant (sugar cane), unseen | Waterside surface search along water edges. Never underground wander. Searched shoreline recorded; relocate to unsearched water. |
| Logs/plants, unseen | Surface search; underground with none in sight means escape to surface first, one classification (below). |
| Obsidian, seen | Mine it with diamond-tier pickaxe. |
| Obsidian, unseen | Search route exists: find lava + water and cast obsidian (pour water on lava source, mine the cast block), or find seen obsidian while searching. A source with no search route must not be planned as if gatherable in place; gather failing "couldn't find or reach" with no route is a planner spec gap, not chance. |
| Structure/village block (hay bale, bookshelf), unseen | Seen-only; never search when a known production route exists. |
| Chest/storage holds item | Fetch first; storage deposited must remain reachable or the deposit was the defect. |
| Worn armour / offhand | Counted in planner inventory; equipping must not alter the remaining plan. |
| Tool missing/broken for source | Fail right-tool, planner crafts replacement, same source retried; source not excluded. Equipment adequacy is planner work (sword not fists, armour before endermen). |
| Source search fails, another route exists | Exclude that source for this state, replan through another route, record why. |
| Every route excluded | Fail the goal with the concrete blocked reason. Exclusions clear only on recorded state change (moved to unsearched area, new tools/inventory, dimension/position class changed), never on a timer/rest alone into the identical plan. Ordered-goal rest/retry must move/explore or change state between attempts, bounded. |
| Chance outcome (empty branch, drop lost) | Replan legitimate, cause class chance recorded; resupply tools instead of hand-digging. |

## Escape situations (one classification)

Surface/underground is one classification used by every caller (hunt,
gather, idle, watchdog, ascend): surface means open sky overhead, an
open ground neighbour at about this height, and not walled in a shaft
well below surrounding ground. Heightmap median alone is not surface,
and enclosed alone is not underground.

| Situation | Correct behaviour |
|---|---|
| Underground, surface prey/resource wanted | Escape/ascend once, order retained, hunt/gather resumes at surface. |
| At surface by the one classification | Escape is complete and exits; no caller re-enters escape from the same state. Ascend-complete and hunt-underground must never alternate with no state change. |
| Bottom of open shaft (sky visible, walled, well below ground) | Still underground; ascend. |
| Roofed at surface height (canopy/overhang) | Not underground escape: walk out / dig roof locally; do not pillar through a shelter roof. |
| In water under open sky | Swim out; not escape. Underground aquifer is not an exit. |
| Escape wedged, no height gain | Rotate staircase, bounded; give up with cooldown recorded, and the same state does not re-enter escape until state changes. |
| Owner underground nearby | Follow owner; do not climb away. |

## Evidence required on failure

Goal/order, plan steps and remaining plan, have/need, position and
position class, target, nav state, repeat counts, and the recorded cause
class (outside / chance / self-induced) for every plan/path change, in
the same check that reports the failure.
