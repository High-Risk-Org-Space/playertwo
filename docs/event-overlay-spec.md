# Event overlay: facts in, State decides, intent out

What it does: puts one event layer above the topology owners
(Navigation, Breaking, Placing, Finding, Fighting, Ranching, Farming,
Crafting, Inventory, Using, Interaction, plus Perception, Planning,
Communication and State), so every "something changed" reaches the
companion the same way instead of each owner inventing its own
interrupt. Example: a zombie walks up while the companion is mining
iron; Perception emits a threat fact, State decides "interrupt, fight,
then resume the same goal and step", Fighting executes that intent and
emits its outcome, and mining continues on the plan it already had.

## The three roles

| Role | Who | Rule |
|---|---|---|
| Emit facts | Topology owners (sources) | A fact says what is true ("threat 4 blocks away", "tool broke", "night fell"), never what to do. Sources do not interrupt each other. |
| Decide | State | Each fact is classified exactly once: ignore, queue, interrupt, or replan. Only State may interrupt a goal, replace an order, or ask Planning for a new plan. |
| Execute intent | Physical categories | An intent is one category action (fight, eat, swap tool, deposit, sleep). Executing it emits an outcome fact (done/failed, with the concrete problem), which State classifies like any other fact. |

## Tick queue

| Property | Rule |
|---|---|
| Deterministic | Facts are drained once per tick in a fixed order: priority class, then first-seen tick, then arrival sequence. Same facts in, same decisions out, every run. |
| Priority | Survival > order > goal > idle. A survival fact never waits behind an idle interest; an order never waits behind goal bookkeeping. |
| Coalescing | The same fact (same kind, same subject) repeated before it drains is one entry with a repeat count, first-seen tick kept. A repeated fact is evidence of a state, not a new decision, so it cannot loop the brain. |
| Interrupt vs replan | Interrupt pauses the current step and resumes the same goal and plan afterwards. Replan asks Planning for a new plan, and only for the affected step unless the goal itself changed. The classification and its reason are recorded for every fact. |
| Bus log | Every fact, coalesced repeat count, decision and outcome is written to the EventRing bus log, so a failure dump shows fact -> decision -> intent -> outcome in order. |
| Subscribers | Subscribers observe facts without deciding. Instinct is the survival subscriber: it turns survival facts plus vitals into a reflex (fight/flee/eat/escape), which State still classifies as the interrupt it is. |

## Behaviour catalogue

| Fact (source) | State decision | Intent and resume |
|---|---|---|
| Threat seen (Perception) | Interrupt (survival) | Fight if it can be taken, flee if badly hurt or hopelessly outnumbered bare-handed; then resume the same goal, same plan, same step. |
| Hunger low (State) | Queue between steps | Eat what is carried between plan steps; with nothing carried, Planning obtains a quantified amount of food. The step in progress is not abandoned mid-action. |
| Starving (State) | Interrupt (survival) | Eat now, or obtain food now if nothing is carried; resume the same goal afterwards. |
| Health low / harmful effect (State) | Interrupt (survival) | Drink/eat the cure carried (potion, milk, food); a totem is held, not spent by choice; with no cure and health still falling, retreat. Resume the same goal. |
| Tool low / tool broke (Inventory, Breaking) | Queue, step unchanged | Swap to a carried spare, else Planning crafts a spare as a prerequisite of the same step. No whole-plan replan for a broken tool. |
| Inventory full (Inventory) | Queue, step unchanged | Deposit surplus at base storage, then continue the same step. Only pack pressure plus worn tools together make it a base trip. |
| Nightfall (Perception) | Ignore for an active goal; queue when idle/following | Sleep only when idle or following and a bed is available. An active goal continues through the night (torch reflex aside). |
| Order replaced / queued / cancelled (Communication) | Interrupt / queue / cancel (order priority) | Replace ends the current goal and starts the new one; queue runs after the current goal; cancel drops the named queued goal, or the current one, and moves on. Survival still outranks an order for the tick it lands on. |
| Player left / returned (Perception) | Queue | Following pauses while the player is gone (no chasing a stale position, no idle chores started for an absent player); on return, following resumes. An active goal is unaffected. |
| Seen world changed (Perception) | Replan affected step only, with reason | Memory updates first; if the change touches the current step's target or source, that step replans and the reason names the change. Later steps keep their plan. |
| Step failed (physical owner) | Replan or stop, never blind retry | The outcome carries the concrete problem. Retry only when recorded state changed since the failure (inventory, position, seen world, tools); on unchanged state the identical step is not re-chosen. |
| Weather / fire / lava / fall hazard (Perception, State) | Interrupt (survival) reflex | Escape fire/lava, surface, break the fall, get under cover; then resume the same goal and step. |
| Interest seen (Perception) | Ignore, remember | Recorded in memory/POI only. It becomes work only if the current goal needs it or the companion is idle and picks it as a chore. |
| Goal done (Planning) | Queue report | Report done, then idle/follow. Idle chores never run while a goal is active, queued, or resumable. |

## Checkpoint: exact why (before this change)

Hypothesis: reactions are wired point-to-point, so whether something
interrupts, queues or is ignored depends on which owner noticed it,
and repeats are handled ad hoc per owner.

Evidence from code on the topology branch:

1. `Companion.survive()` polls `Instinct.decide(vitals)` directly each
   tick; threat, hunger, fire and darkness bypass any queue, ordering
   or coalescing, and the decision is only a debug line.
2. `Companion.baseTrip()` is a second private state check (worn tools
   plus full pack) with its own hysteresis and logging, beside
   `body.autoDeposit(...)` calls in the goal dispatch — inventory-full
   has two unrelated paths.
3. Orders enter through `setGoal`/`enqueue`/`skip`/`cancelQueued`
   method calls, not facts, so an order and a threat landing on the
   same tick have no defined order between them.
4. `EventRing` records what the body did, but nothing records the
   fact that caused a decision or the classification chosen; a dump
   shows the reflex, not why it outranked the goal.
5. Nightfall, player leaving, seen-world changes and interests have
   no single entry point: schedule, follow, seen index and POI code
   each read the world on their own schedule.

Falsifier: the catalogue above implemented as one queue with the
stated ordering, coalescing and classifications, exercised by tests
that would fail if a threat replanned instead of resuming, a broken
tool replanned the whole plan, nightfall slept through an active
goal, or a repeated fact produced repeated decisions.

## Falsifiers

Core tests (`EventOverlayTest`), grouped with the existing unit suite:

- Threat interrupts mining: decision is interrupt + fight (or flee
  when badly hurt), resume same goal, plan untouched.
- Tool break with a spare: swap, step unchanged, replan scope none;
  without a spare: craft-spare prerequisite, still no whole replan.
- Nightfall while following with a bed: sleep queued; nightfall
  during an active goal: ignored, goal continues; no bed: no sleep.
- Repeated fact: the same threat published every tick coalesces to
  one entry with a repeat count and one decision — no loop.
- Priority: survival drains before order before goal before idle,
  deterministically, regardless of arrival order within the tick.
- Hunger between steps vs starving interrupt; health/effect cure,
  totem held, retreat; inventory-full deposit with step unchanged;
  order replace/queue/cancel; player leave pauses follow, return
  resumes; seen change replans only the affected step with reason;
  step failure retries only on changed state; fire/lava/fall/weather
  reflex resumes; interest is memory-only unless goal/idle; goal
  done reports then idle/follow, and idle is refused while a goal is
  active.
- Instinct as survival subscriber: survival facts produce the reflex;
  non-survival facts produce none.
- Companion integration: a threat fact during an obtain goal leaves
  goal and plan intact after the reflex tick; decisions land in the
  EventRing bus log.

Parallel tests: scenario tests shard 4–10 per machine, at most 10
machines, where the scenario matrix exists (topology branch); the
overlay falsifiers themselves are unit tests and run grouped in the
core suite. No heavy local build: proof runs on GitHub-hosted CI.
