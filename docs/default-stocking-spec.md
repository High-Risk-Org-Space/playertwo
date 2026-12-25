# Default stocking spec (Inventory)

What it does: the companion keeps a working kit without being told —
one tool for each digging type (pickaxe, axe, shovel, hoe, shears),
a spare when the held copies are nearly worn out, and basic supplies
(torches from storage; food/scaffold/arrows keep targets stay inventory policy). Example: its only axe is at
5% durability and a stone axe sits in the base chest; before the next
goal it withdraws that axe. With no chest axe but planks and sticks
carried, it crafts one. The goal it was on does not change.

## Behaviour

- Stock is measured as durability coverage, not copy count: the sum of
  remaining-durability fractions over every adequate copy of a kind,
  counting all adequate tiers together (a fresh diamond pickaxe plus a
  half-worn stone pickaxe is 1.5 coverage, not "2 pickaxes").
- Adequate means stone tier or better where such a tool exists for the
  kind; a lone wooden tool still counts its remaining durability, and
  the spare obtained is the cheapest adequate tier the planner can
  reach, not a copy of the best held tier.
- When coverage drops below one full tool, it is restored to one full
  tool plus spare coverage sized by replacement cost: the planner's cost to obtain one more adequate
  copy here and now. Cheap replacement (materials carried, chest
  nearby) needs little spare coverage; expensive replacement (long
  gather chain) needs up to a second full tool of coverage. No fixed
  copy counts.
- Missing kind: obtain one adequate copy first; spare coverage is
  assessed once a copy is held, so a fresh companion does not craft
  two of everything before doing anything else.
- Low durability: when coverage falls below one full tool, obtain
  enough fresh copies to restore target coverage. A fresh single
  tool triggers no spare expedition. A tool breaking mid-goal is the same
  assessment with coverage dropped; the planner's tool readiness for
  the current step already re-obtains, and stocking tops coverage
  back up at the next idle gate — the goal and its step are unchanged.
- Source order is the planner's ordinary order: remembered storage
  first (withdraw from chest), then peer spares, then craft/gather.
  Stocking adds no source rules of its own.
- Basic supplies top up to the one inventory policy's keep target
  (torches) only from remembered storage — stocking never sends the
  companion gathering supplies across the map; gathering supplies is
  an idle want / order, and food is the hunger chore.
- Deposit excess stays the inventory policy's job: copies above the
  coverage target are surplus and auto-deposit at base. Keep-copy
  counts derive from the same coverage target, so stocking and
  deposit cannot fight (obtain spare, deposit spare, repeat).
- Stocking runs at the idle gate (following, no active/queued goal)
  and as free-tool quick craft when the whole plan is withdraw/craft
  from what is held or stored. It never interrupts an active goal;
  idle during a goal is a goal failure, not stocking time.

## Falsifiers

- Unit: coverage counts all adequate tiers; worn single copy needs a
  spare; two fresh copies need none; expensive replacement raises
  target coverage over cheap; missing kind needs exactly one first;
  stored adequate copy is named as withdraw source.
- Scenario: low-durability axe + chest axe -> spare withdrawn, then
  ordered goal proceeds; low pickaxe + carried materials -> spare
  crafted; missing hoe/shears stocked from chest before an order.
