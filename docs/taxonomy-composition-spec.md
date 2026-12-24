# Taxonomy: goals compose primitives

Direction (2026-12-25): enchanting is not a single category or action.
Using an enchanting table is the interact-with-block primitive. An
enchanted-item goal composes obtaining the item and materials
(inventory/storage, craft, mine — whatever the planner prices cheapest),
interacting with the table, and, for a desired outcome, rerolling or
combining on an anvil. Audit every category the same way: goals compose
primitives; no goal-named executor or category (enchant, smelt, ranch,
farm, hunt, build, sleep, …) is an executor. Planner steps expose
primitives only.

This file is the taxonomy layer over `primitive-components-spec.md` and
`general-capability-spec.md`. Those two files, plus `Planner.java`,
`Source.java`, `EntityBody.java`, `WorkRunner.java`, `Survivor.java`,
`KnowledgeLoader.java`, `MobTactics.java`, `SeenIndex.java`,
`tools/ci/scenarios.py` and the adapter data, are touched by open
PRs #208/#209 and are not edited here; the exceptions that leaves are
named at the end, not hidden.

## Checkpoint: exact why (dev a87deb0, before this change)

Hypothesis: the goal-named categories are dispatch labels, not actions;
every one decomposes into the same small primitive set, and the places
that treat a category as one action are exactly where prerequisites,
rerolls and substitutions get lost.

Quoted evidence from code at dev a87deb0:

1. `Companion.tick` dispatched goals to single goal-named body
   executors: `body.enchant(...)`, `body.anvil(...)`,
   `body.grindstone(...)`, `body.sleep()`, `body.smeltery(...)`,
   `body.build(...)`, `body.craft(...)`, `body.gather(...)`,
   `body.job(...)`, `body.dragonFight()`, `body.sacrifice(...)`, …
   `Body` declared each as its own method, so "enchant" looked like one
   action with one executor (`EnchantWork.enchant`), and a wanted
   enchantment the table was not showing was a terminal failure
   ("the table isn't showing …") with no reroll composition.
2. Planner steps were three composition nodes, not primitives:
   `Step.Gather`, `Step.Craft`, `Step.Build`. A smelting recipe and a
   crafting recipe were both "Craft"; a ranch source and a mined block
   were both "Gather", distinguished only inside `EntityBody.gather`'s
   `switch (source.kind())` (`huntStep`, `ranchStep`, `growStep`,
   `interactStep`, `mineStep`).
3. Categories existed as data with executor semantics: `Source.Kind`
   {BLOCK, MOB, INTERACT, RANCH, GROW, FISHING, CHEST, PEER},
   `Jobs.ALL` (farm, trees, breed, butcher, brew, guard, haul, …) with
   `Jobs.skillOf` mapping them to farming/mining/husbandry/combat/
   fishing/crafting/hauling, `WorkRunner`'s per-job switch, and
   `CompanionMenu.JOB_CATEGORIES`.
4. The primitive spec itself listed Hunt, Lure/breed/ranch, Craft,
   Smelt/process, Build, Sleep, Eat/heal/survive, Gather/harvest and
   Quantified obtain as "primitives" — each is a goal composition:
   sleep is obtain/place a bed + interact with it + wait; smelting is
   transfer inputs and fuel into a block + wait + transfer out; ranch
   is interact-with-entity (feed) + wait + attack the surplus + pick
   up; build is place repeated over a cell list; hunt is navigate +
   attack + pick up.

Falsifier: a decomposition that covers every `Goal`, every `Step`,
every `Source.Kind` and every `Jobs.ALL` entry using only the primitive
set below, plus an end-to-end enchanted-item goal (materials from
storage, table interaction, reroll on an unwanted offer, anvil
combination) driven through the real `Companion` dispatch. If any
category needs a primitive named after its outcome, the hypothesis is
wrong and that primitive must be justified as a player action.

## Primitives (the only executors)

A primitive is one player-like action with no outcome in its name.
Repetition, sequencing, choice and obtaining prerequisites are
composition, owned by the planner/brain, never by the primitive.

| Primitive | Player action |
|---|---|
| `Navigate(target, mode)` | Move the body to a cell/entity/place/dimension (walk/dig/scaffold/swim/portal are costed means inside navigation), follow, come, or hold position |
| `Dig(block, item, count)` | Break blocks |
| `Place(item, count, state)` | Place block items with intended state |
| `InteractWithBlock(block, item, option)` | Use a block: station menu (enchanting table, anvil, grindstone, furnace, brewing stand, machine, pattern provider), bed, door, lever, container, altar |
| `InteractWithEntity(entity, item, count)` | Use a held item on an entity: feed/breed, milk, shear, lead, trade |
| `Attack(entity, item, count)` | Hit entities |
| `UseHeldItem(item, count)` | Eat, drink, throw, cast, shoot, bonemeal a held item |
| `Transfer(from, to, item, count)` | Move items: container↔inventory, inventory↔slot (equip), drop, pick up, deliver |
| `Wait(condition)` | Let game time pass for a stated condition: growth, processing, sleep, breeding cooldown |
| `Observe(target)` | Look: scan containers, read a station, search coverage |

Composition nodes (not executors): `Obtain(item, count)` — a quantified
sub-goal the one planner expands into steps, each step expanding into
primitives; `RepeatUntil(condition, body, reroll, maxAttempts)`;
`Choice(alternatives)` — routes priced by the planner, e.g. table
reroll versus anvil combination for a desired enchantment.

## Audit: every category decomposed

| Category (was) | Composition (primitives only) |
|---|---|
| Enchant | Obtain(item) + Obtain(lapis) + Obtain(table) or Navigate(standing table) + Place(bookshelves if carried) + InteractWithBlock(enchanting_table, item, wanted); desired outcome: RepeatUntil(offered, reroll = Obtain(book)+InteractWithBlock(table, book), or strip = InteractWithBlock(grindstone, item)); combination route: Obtain(second copy/book) + Obtain(anvil) + InteractWithBlock(anvil, item, combine) |
| Anvil repair/combine | Obtain(item ×1 or ×2) + Obtain(repair material derived from item) + Obtain(anvil) + InteractWithBlock(anvil, item, repair/combine) |
| Grindstone | Obtain(item) + Obtain(grindstone) + InteractWithBlock(grindstone, item) |
| Smelt / process / brew | Obtain(inputs) + Obtain(fuel) + Navigate/Place(station) + Transfer(inputs+fuel → station) + Wait(processed) + Transfer(station → inventory); brewing is the same with its station and fuel gauge |
| Craft | Obtain(inputs) + Navigate/Place(station) + InteractWithBlock(station, inputs) or Transfer(grid) + Transfer(result → inventory); hand crafting is Transfer only |
| Build / blueprint / shelter / portal frame / machine setup | Obtain(materials, aggregated) + Navigate(anchor) + Place per cell (state) + InteractWithBlock/UseHeldItem for forming tools; named layouts are data (cell lists), not executors. Regular building (shelter, stated layout) is Place repeated and is not build capability; build capability is a modded multi-block structure following its declared recipe (cells/orientation/forming finish) with the formed pattern verified before success |
| Sleep | Obtain(bed) + Place(bed) + InteractWithBlock(bed) + Wait(wake); respawn is a consequence of the interaction, not a separate action |
| Hunt / kill / guard / butcher / dragon fight | Navigate(entity) + Attack(entity) repeated + Transfer(drops → inventory); guard is Navigate(area) + Attack(hostile) on Observe; dragon is Navigate/Dig/Place/Attack composed, crystals first |
| Ranch / breed / lure | Navigate(herd) + InteractWithEntity(animal, tempt food) to lure + Place(pen/gate) + InteractWithEntity(adult, breeding food) + Wait(grow) + Attack(surplus) + Transfer(drops) |
| Farm / grow / harvest | Dig(ripe) + Place(seed) + UseHeldItem(bonemeal, optional) + Wait(ripe); production is a quantified Obtain, priced against storage/wild/grow |
| Gather / mine / prospect | Navigate(source, search legs) + Dig(block) + Transfer(drops); prospecting is Navigate with dig as a costed move to ore level |
| Fish | Navigate(water) + UseHeldItem(rod) + Wait(bite) + Transfer(catch) |
| Shear / milk / honey | Navigate(entity/block) + InteractWithEntity(sheep, shears) / InteractWithEntity(cow, bucket) / InteractWithBlock(hive, bottle) + Transfer |
| Store / retrieve / unload / sort / haul / deliver / fill / empty / provide / keep | Navigate(container/place) + Observe(container) + Transfer(↔) repeated; keep/provide add a stock condition, not an action |
| Equip / eat / heal / survive | Transfer(item → slot); UseHeldItem(food/potion/milk); survival reflexes are Navigate/Dig/Place/UseHeldItem with a recorded reason |
| Follow / come / stay / go to / explore / retrieve | Navigate(owner/place/death spot, mode); explore is Navigate legs + Observe; retrieve adds Transfer(drops/grave → inventory) |
| Flatten / clear / break area | Dig per cell above the mark + Transfer(drops) |
| Refuel | Obtain(fuel) + Navigate(burner) + Transfer(fuel → burner) repeated |
| Sacrifice / charge orb | Obtain(dagger/orb) + Navigate(altar) + InteractWithBlock(altar, dagger/orb) + UseHeldItem(food) to recover |
| Smeltery report/empty | Observe(controller) or Transfer(molten → cast) + InteractWithBlock(controller/faucet) + Transfer(solid → inventory) |
| Encode pattern | Obtain(blank pattern) + InteractWithBlock(pattern provider, pattern) |
| Scan storage | Navigate(containers) + Observe(container) repeated |
| Torch / extinguish | Place(torch) per dark cell; Dig/Transfer(water) on fire cells |
| Collect drops | Navigate(drop) + Transfer(drop → inventory) repeated |
| Job / duty / work order | A schedule over compositions above; the job name is an order label, never an executor |
| Obtain X of Y | The planner: storage Transfer first, else Dig/Attack/Interact/Place+Wait/InteractWithBlock per source, aggregated once |

## Rules

1. No new executor, step type, source kind, job or menu category may be
   named after a goal or outcome. New capability = a new composition,
   or a justified new primitive (a player action) with varied
   falsifiers.
2. Planner steps expose `primitives()`; the brain records the primitive
   expansion in the decision trace for every step it executes.
3. Goal dispatch in `Companion` goes through `Body.execute(Primitive)`.
   Goal-named `Body` methods remain only as the platform implementation
   behind that dispatch until the files that implement them
   (`EntityBody`, `WorkRunner`, `Survivor` — open PRs #208/#209) can be
   split internally; nothing above `Body` may call them.
4. A desired outcome is a RepeatUntil/Choice composition with a bounded
   attempt count and a recorded reason per attempt — never a terminal
   failure on the first unwanted chance outcome, and never an unbounded
   retry on unchanged state.
5. Prerequisites (item, station, consumables, levels, repair material)
   are Obtain sub-goals through the one planner, storage first, for
   every composition — enchanting included.

## What changed here

- `plan/Primitive.java`, `plan/Composition.java`: the primitive set and
  the decomposition of every `Step`, `Source.Kind`, `Goal` and job,
  including `Composition.enchantedItem(item, wanted)` with reroll and
  anvil-combination routes.
- `Step.primitives()`: planner steps expose primitives only.
- `Body.execute(Primitive)`: one primitive dispatch; goal-named methods
  are implementation detail behind it.
- `Companion`: goal dispatch via primitives; step execution records the
  primitive expansion; an enchant goal with a wanted enchantment
  rerolls (enchant a book to change the offers, or grind an
  already-enchanted item clean) up to a bounded attempt count instead
  of failing on the first unwanted offer.
- `EnchantWork`/`SmelteryWork`: reframed as interact-with-block
  implementations with a primitive entry point (class names stay: the
  referencing file, `EntityBody`, is in open PRs #208/#209).
- `CompanionMenu.JOB_CATEGORIES` renamed `JOB_SHORTCUTS` (menu
  shortcuts over job compositions, not categories with executors).

## Falsifiers (`TaxonomyCompositionTest`, core)

Varied, not one example: every `Source.Kind`, every `Step` type, every
`Jobs.ALL` entry and a sample of every `Goal` kind decompose to
primitives only, with no outcome-named primitive; smelting, building,
ranching, growing, hunting and sleeping compositions checked by shape;
enchanted-item goal end to end through `Companion` with a fake body —
sword and lapis from storage, unwanted offer rerolled with a book from
storage, lapis topped up, desired interaction retried; already-enchanted
item ground clean and retried; reroll bound terminates with the reason;
anvil combination obtains the second copy from storage before
interacting. In-game scenario proof (enchanting, ring, lapis/bottles
from storage, smithing preservation) already exists in
`tools/ci/scenarios.py`, which PR #208/#209 touch, so no scenario is
added here; the reroll path needs a scenario once those merge.

## Named exceptions (blocked on open PRs #208/#209)

- `EntityBody.gather`'s per-kind executors (`huntStep`, `ranchStep`,
  `growStep`, `mineStep`, `interactStep`), `craft`'s station executors,
  `WorkRunner`'s per-job switch and `Survivor` still exist internally.
  They are reachable only through `Body.execute`/step dispatch now, but
  splitting them into primitive components inside those files waits for
  #208/#209 to merge; until then the capability matrix must not claim
  the internals are primitive-only.
- `Step.Gather/Craft/Build` remain the planner's internal search nodes
  (`Planner.java` is in #209); they expose primitives only, but
  replacing the node types themselves is the follow-up.
- `Source.Kind.RANCH/GROW` remain source declarations (`Source.java` is
  in #209); they decompose to primitives here, and renaming the kinds
  to their primitive sequences is the follow-up.
- `primitive-components-spec.md` / `general-capability-spec.md` still
  list compositions as primitives; both are in #209, so this file
  supersedes their taxonomy until they can be edited.
