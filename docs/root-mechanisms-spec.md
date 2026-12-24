# Root mechanisms spec

What it does: the companion's default behaviour is specified whole, so failures
surface as one named cause instead of patches per task.

## Idle in tests
Idle is a goal-failure signal, not a behaviour goal. In every harness
(scenarios, segments/playthrough, nav-perf), before proof is satisfied:
goal-finished with failure, or idle-enter while an ordered goal/milestone is
unresolved, fails immediately with dump. Exempt only orders that are
themselves follow/stay/idle. Proof already satisfied passes first; idle after
a successful finish in the same poll batch is after resolution.

## Identical plan/path production
Being produced again is the defect; banning repeats is only a safety net.
- A step failure must change planner inputs before any replan: source
  exclusion, recorded state change (position class, inventory, storage,
  dimension), or terminal failure with the concrete problem.
- If the planner would produce identical steps for the same goal on an
  unchanged state fingerprint after a failure, that plan is refused at
  production, recorded with cause, and the goal fails with its problem —
  never executed again hoping.
- Navigation: committed path executes; invalidation records cause class
  (SELF/OUTSIDE/CHANCE). Identical path retry/ban in PathCommitment is the
  safety net under a navigation planner that must not re-derive the same
  route on unchanged state without a recorded reason.

## Storage ownership
Storage is scanned and used first by the planner at plan time: glance at
nearby containers, planner receives stored contents, fetching from storage
is an ordinary plan step (chest source) ahead of gathering/crafting, for
materials, tools and held equipment alike. No per-step readiness patching:
execution runs the plan the planner chose; if storage state changes
materially, that is a state change and replanning records it.

## Prospect relocation, one mechanism
Relocate means: abort/wedge/exhaustion consumed once, recorded; move target
on new ground (never rotate in place); the gather step executes the move
even if prospecting itself would refuse, and the move survives job switches;
arrival/expiry recorded; then branch pattern resumes from the new ground.
No re-picking the identical step on unchanged abort state.
