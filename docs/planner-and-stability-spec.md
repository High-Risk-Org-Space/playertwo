# Planner & execution stability specification

Unified specification for quantified planning, requirement aggregation, honest source pricing, growth, execution stability, and root failure mechanisms. Every failure report must state the exact why from dump evidence against these rules.

## Core rules & root mechanisms

- **Quantified goals only:** Get X amount of Y item, resolved through the one planner's source model (chest, harvest, grow, gather, craft, cast, hunt, ranch, trade, interact).
- **Upfront aggregation:** The goal is one thing, one set, or one base. The planner aggregates the total requirement for the goal and gathers/crafts the total once — never "get 4 planks now and 4 more later" unless a split is forced by source availability or dependency order.
- **Yield & remaining plan stability:**
  - Exact yield = continue the remaining plan unchanged.
  - Surplus over the total = done; surplus covering a later same-item step = replan to drop that step (recorded).
  - Executing a planned step must not alter the remaining plan without **outside influence** (world changed, survival preemption, owner order) or a **chance outcome** (empty branch mine, drop roll lost). Every plan/path change records its cause class (`outside` / `chance` / `self-induced`) and reason. Self-induced change is a defect.
- **Idle in tests:** Idle is a goal-failure signal, not a behaviour goal. In every harness (scenarios, segments/playthrough, nav-perf), before proof is satisfied, goal-finished with failure or idle-enter while an ordered goal/milestone is unresolved fails immediately with a dump. Exempt only orders that are themselves follow/stay/idle. Proof already satisfied passes first.
- **Identical plan/path production refused:** Being produced again is the defect; banning repeats is only a safety net.
  - A step failure must change planner inputs before any replan (source exclusion, recorded state change in searched area, position class, inventory/tools, storage, seen sources, dimension, or dependent world cells), or fail terminally with the concrete problem. Clearing exclusions wholesale is not a state change.
  - If the planner would produce identical steps for the same goal on an unchanged state fingerprint after a failure, that plan is refused at production with cause recorded.
  - In navigation, committed paths execute; invalidation records cause class (`SELF`/`OUTSIDE`/`CHANCE`). `PathCommitment`'s identical-path ban is a safety net, and skipped work cells are consulted at navigation entry so callers pick another target or fail with reason rather than re-requesting the skipped cell.
- **Storage ownership:** Storage is scanned and priced first by the planner at plan time (nearby containers glanced; chest fetch is an ordinary plan step ahead of gathering/crafting for materials, tools, and held equipment alike). No per-step readiness patching.
- **Prospect relocation (one mechanism):** Abort/wedge/exhaustion is consumed once and recorded; the move targets new ground (never rotating in place); the gather step executes the move even if prospecting itself would refuse, and the move survives job switches; arrival/expiry is recorded; then branch mining resumes from the new ground.

## Requirement aggregation situations

| Situation | Correct plan |
|---|---|
| Same item needed by several recipe branches (planks for table, sticks, pickaxe head) | One aggregated requirement: total planks gathered/crafted once, before first use. |
| Same recipe run for several branches | One craft step with total runs, ingredients aggregated before it. |
| Same source gathered for several branches (logs, cobble, ore) | One gather step with total count. |
| Chest holds part, rest must be produced | Split by source is forced by availability: fetch what storage holds, produce the remainder. Only legitimate same-item split; plan shows both sources. |
| Tool/station must be crafted before a gather/craft that needs it | Dependency order preserved: aggregation never moves a step before its tool, station, or ingredients. |
| Ingredient alternatives differ per branch (oak vs birch planks) | One kind chosen for the aggregated total where possible; mixing kinds only when availability forces it. |
| Chance yield surplus (tree yields more logs than planned) | Exact yield continues plan; surplus covering a later same-item step replans to drop that step (recorded). Aggregation makes this rare. |
| Chance shortfall (branch mining returns nothing) | Replan with recorded reason and cause class `chance`; obtain tools/materials, never hand-digging. |
| Inventory already holds part of the total | Aggregate net requirement: total minus held, gathered once. |
| Set/base goal (armour set, base kit, shelter materials) | Aggregate across the whole set/base, not per piece: total iron/planks/cobble once. |

## Source selection, pricing honesty & growth

### Pricing honesty
- **Unseen search is priced honestly:** Breaking cost is not search cost. Structure/village dismantling sources (hay bale, bookshelf, etc.) are **seen-only** (infinite unseen cost), so the planner never wanders after a hypothetical village when a known production route exists.
- **Source order:** chest fetch < ripe harvest < grow < wild/search. Seen abundance still matters (seeing a source is never worse than not seeing it).
- **Grow yield & revolving seeds:** Grow yield is the ripe yield (e.g. 1 wheat per plant), not an average over growth ages; grow cost includes planting and waiting. Seed is revolving (harvest returns seed and replants), so holding 3 seeds for 5 wheat means plant now rather than searching grass for 2 more seeds first.

### Source situations (wheat as worked example; rule is general)

| Situation | Correct source |
|---|---|
| Item in chest/storage | Fetch from chest. Beats every production route. |
| Ripe crop in sight | Harvest it; replant while more wanted. Beats growing and dismantling. |
| Hay block in sight | Gather hay, craft wheat (9 per bale). Seen dismantling is legitimate and cheap. |
| No hay in sight; seeds + hoe + plot/waterside soil available | Grow: plant, wait, harvest. Never search unseen hay. |
| No hay in sight; seeds carried, no plot yet | Make the plot (till waterside soil / place water) and grow. |
| No seeds carried | Gather seeds from grass (common, in sight or prior-priced), then grow. Never village-search for seeds. |
| No seeds, no grass, no plot, nothing in sight | Exploration is the honest remaining route, priced as search with failure chance; any source found in sight then prices as seen. |
| Unseen structure/village block (hay bale, bookshelf, ...) | Seen-only: counted only when actually in sight. |
| Bulk worldgen material unseen (logs, stone, gravel, ore at spawn level) | Search/prospect is the designed route, priced by habitat/prospect cost. |
| Ore at spawn level, unseen | Prospect: dig to worldgen level, branch-mine, excavate exposed veins. Never x-ray hidden ore. |
| Bulk surface material (sand, red sand, gravel, dirt), unseen | Surface search on exposed terrain/shoreline/desert. Never branch-mine underground. Common sand beats biome-restricted red sand when both unseen. |
| Waterside plant (sugar cane), unseen | Waterside surface search along water edges; record searched shoreline and relocate to unsearched water. |
| Obsidian, seen / unseen | Seen: mine with diamond-tier pickaxe. Unseen: find lava + water and cast obsidian (or find seen obsidian while searching). Never plan as gatherable in place without a route. |
| Worn armour / offhand | Counted in planner inventory; equipping must not alter the remaining plan. |
| Tool missing/broken for source | Fail right-tool, planner crafts replacement, same source retried (source not excluded). Equipment adequacy is planner work (sword not fists, armour before endermen). |
| Source search fails, another route exists | Exclude that source for this state, replan through another route, record why. |
| Every route excluded | Fail the goal with the concrete blocked reason. Exclusions clear only on recorded state change (moved to unsearched area, new tools/inventory, dimension/position class changed), never on a timer/rest alone. |

### Growth situations

| Situation | Correct behaviour |
|---|---|
| Ripe crop in sight | Harvest it; replant while more wanted. |
| Seeds + hoe + waterside plot + bonemeal carried | Plant, bonemeal the growing crop, harvest, replant. (Proves plant+bonemeal+harvest only.) |
| Seeds + hoe + waterside plot, no bonemeal | Plant, wait for natural growth, harvest, replant. Requires chunks that actually random-tick; natural growth is proved in a separate no-bonemeal scenario. |
| Dark plot (brightness < 9) | Light it with a carried torch before expecting growth. |
| Dry plot | Prefer waterside plot; dry farmland grows too slowly to count on. |

## Path & escape situations

### Path situations

| Situation | Correct behaviour |
|---|---|
| Same committed path requested again | Continue it; executing a node only consumes that node. |
| Different target while a path is committed | Refuse or preempt explicitly with recorded cause; never alternate targets resetting dig progress. |
| Step blocked, no distance improvement | Invalidate with cause class `self-induced`; identical path on unchanged fingerprint is banned; work cell skipped and consulted at `travelNav`/`startApproach` entry; caller picks another target or step fails with reason. |
| Survival preemption | Invalidate with cause class `outside`; after survival, original target may replan (state changed by preemption). |
| World changed under path (scaffold removed, floor placed/mined) | Invalidate with cause; fingerprint oscillation does not evade the ban. |
| Job ended / goal changed | Invalidate with cause; a later identical request for a new goal is a new plan, not a loop. |
| Path completed | No ban; same route may be committed again later. |
| String-pull execution passes nodes | Index advances to farthest passed clear node; progress never invalidates the path. |

### Escape situations (one surface/underground classification)

Surface/underground is one classification shared by every caller (hunt, gather, idle, watchdog, ascend): **surface** means open sky overhead, an open ground neighbour at about this height, and not walled in a shaft well below surrounding ground. Heightmap median alone is not surface, and enclosed alone is not underground.

| Situation | Correct behaviour |
|---|---|
| Underground, surface prey/resource wanted | Escape/ascend once, order retained, hunt/gather resumes at surface. |
| At surface by the one classification | Escape is complete and exits; no caller re-enters escape from the same state. |
| Bottom of open shaft (sky visible, walled, well below ground) | Still underground; ascend. |
| Roofed at surface height (canopy/overhang) | Not underground escape: walk out / dig roof locally; do not pillar through a shelter roof. |
| In water under open sky | Swim out; not escape. Underground aquifer is not an exit. |
| Escape wedged, no height gain | Rotate staircase, bounded; give up with cooldown recorded; same state does not re-enter escape until state changes. |
| Owner underground nearby | Follow owner; do not climb away. |

## Evidence required on failure

Every planner/path/stability failure dump must include: goal/order, full plan steps (with aggregated counts and any forced same-item split reason), remaining plan, candidate source prices and seen counts, have/need, position and position class, target, nav state, repeat counts, and the recorded cause class (`outside` / `chance` / `self-induced`) for every plan/path change.
