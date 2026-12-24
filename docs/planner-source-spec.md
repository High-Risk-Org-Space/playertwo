# Planner source specification

Spec first: what should happen in every source-choice situation, before
implementation. A failure is the exact why from evidence (plan steps chosen,
source prices, seen counts), measured against this spec.

## Plain rules

- Quantified goals only: get X amount of X item, resolved through the one
  planner's source model (chest, harvest, grow, gather, craft).
- Exact yield = continue plan. Surplus covering a later same-item step =
  replan to drop that step. No other wording, no other trigger.
- A source nobody has seen is a search, and search is priced honestly:
  finding a village hay bale is not more efficient than growing wheat when
  seeds, hoe, and a plot are available. Why search hay blocks at all when
  none are in sight? Go farming.

## Source situations (wheat as the worked example; rule is general)

| Situation | Correct source |
|---|---|
| Item in chest/storage | Fetch from chest. Beats every production route. |
| Ripe crop in sight | Harvest it. Beats growing and beats dismantling. |
| Hay block in sight | Gather hay, craft wheat (9 per bale). Seen dismantling is legitimate and cheap. |
| No hay in sight; seeds + hoe + plot/waterside soil available | Grow: plant, wait, harvest. Never search for unseen hay. |
| No hay in sight; seeds carried, no plot yet | Make the plot (till waterside soil / place water) and grow. Still not a hay search. |
| No seeds carried | Gather seeds from grass (common, in sight or prior-priced), then grow. A village search is not the seed route. |
| No seeds, no grass, no plot, nothing in sight | Exploration is the honest remaining route, priced as search with failure chance, recorded as such; any source found in sight then prices as seen. |
| Unseen structure/village block generally (hay bale, bookshelf, …) | Seen-only: counted on only when actually in sight. Unseen, it must not send the companion wandering after a village instead of using a known production route. |
| Bulk worldgen material unseen (logs, stone, gravel, ore at spawn level) | Search/prospect is the designed route, priced by prior/prospect cost — these generate everywhere, unlike village blocks. |
| Chance outcome (branch mining returns nothing, drop coin flip lost) | Replan is legitimate, with recorded reason and cause class (outside/chance vs plan's own execution). Example: branch mining returns nothing → obtain sticks/tools, never hand-digging. |
| Step yields exactly the planned amount | Continue the plan unchanged. |
| Step yields surplus covering a later same-item step | Replan to drop that later step; record that reason. |

## Pricing honesty

- Breaking cost is not search cost. Multiplying a 1.5 breaking cost by an
  unseen factor and dividing by a 9-item yield priced unseen hay at ~1.7 per
  wheat against grow at 12 per wheat (audit 3, run 51443388421: plan
  [Gather hay_block, Craft wheat] chosen over GROW with seeds+hoe carried
  and plot at spawn; hay search wandered away, grow then failed, exclusions
  cleared, identical plan re-chosen, cycle).
- Structure/village dismantling sources are therefore seen-only (infinite
  unseen cost), not merely expensive: no finite multiplier on breaking cost
  honestly prices "a village may not exist in this direction".
- Grow yield is the ripe yield (wheat 1 per plant), not an average over
  growth ages; grow cost includes planting and waiting. Source order stays
  chest fetch < ripe harvest < grow < wild/search.
- Seen abundance still matters: the kind filling the view is cheaper in
  bulk; seeing a source is never worse than not seeing it.

## Evidence required on failure

Plan steps chosen, each candidate source's price and seen count, inventory
(seeds/hoe), plot availability, and the recorded reason for every replan
with cause class. "Chose hay" without those numbers is not a diagnosis.

Seed is revolving: harvest returns seed and the plot is replanted, so one
seed grows any quantified amount sequentially. The planner must not demand
one seed per wanted item upfront; holding 3 seeds for 5 wheat means plant
now, not search grass for 2 more seeds first.

## Growth situations

| Situation | Correct behaviour |
|---|---|
| Ripe crop in sight | Harvest it; replant while more wanted. |
| Seeds + hoe + waterside plot + bonemeal carried | Plant, bonemeal the growing crop, harvest, replant. Bonemeal use is player-like, but proves only plant+bonemeal+harvest. |
| Seeds + hoe + waterside plot, no bonemeal | Plant, wait for natural growth, harvest, replant. This requires chunks that actually random-tick; an arena where crop age never advances (age 0 at randomTickSpeed 2000, light 15) is a harness gap, not companion proof either way. Natural growth proof is a separate no-bonemeal scenario and must pass on its own. |
| Dark plot (brightness < 9) | Light it with a carried torch before expecting growth. |
| Dry plot | Prefer the waterside plot; dry farmland grows too slowly to count on. |
| No seeds | Gather seeds from grass, then grow. Village hay search is not the seed route. |
| Hay in sight | Gather hay, craft wheat: legitimate and cheap. |
| Hay not in sight, growing available | Grow; never search unseen hay. |
| Chest holds the item | Fetch from chest; beats planting. |
