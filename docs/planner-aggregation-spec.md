# Planner requirement aggregation specification

Spec first: what a plan for one goal must look like, before implementation.
A failure is the exact why from evidence (the plan steps), measured against
this spec.

## Plain rule

The goal is one thing, one set, or one base. The planner aggregates the
total requirement for the goal and gathers the total once. A plan must not
say get 4 planks now and 4 more later — there is no point in not getting 8
now. Same-item split steps, and surplus replans caused by them, are symptoms
of the planner not consolidating requirements; fixing the replan trigger
alone is not the root fix.

Exact yield = continue plan. Surplus covering a later same-item step =
replan to drop that step. With aggregation, a later same-item step should
not exist in the first place unless a split is forced (below).

## Every situation

| Situation | Correct plan |
|---|---|
| Same item needed by several recipe branches (planks for table, sticks, and pickaxe head) | One aggregated requirement: total planks gathered/crafted once, before first use. |
| Same recipe run for several branches | One craft step with total runs, ingredients aggregated before it. |
| Same source gathered for several branches (logs, cobble, ore) | One gather step with total count. |
| Chest holds part, rest must be produced | Split by source is forced by availability: fetch what storage holds, produce the remainder. This is the only legitimate same-item split, and the plan shows both sources. |
| Tool/station must be crafted before a gather/craft that needs it | Dependency order preserved: aggregation never moves a step before its tool, station, or ingredients. |
| Ingredient alternatives differ per branch (oak vs birch planks) | One kind chosen for the aggregated total where possible; mixing kinds only when availability forces it. |
| Chance yield surplus (tree yields more logs than planned) | Exact yield = continue plan. Surplus covering a later same-item step = replan to drop that step, recorded. Aggregation makes this rare, not routine. |
| Chance shortfall (branch mining returns nothing) | Replan with recorded reason and cause class; obtain tools/materials, never hand-digging. |
| Inventory already holds part of the total | Aggregate net requirement: total minus held, gathered once. |
| Set/base goal (armour set, base kit, shelter materials) | Aggregate across the whole set/base, not per piece: total iron/planks/cobble once. |

## Evidence required on failure

The full plan step list with counts, the aggregated total per item, and any
same-item split with the forcing reason (source capacity, dependency).
A plan with same-item split steps and no forcing reason is the defect,
whatever execution then does.
