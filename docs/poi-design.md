# POI and base production design

Whole-chain proof shows the companion can progress alone. With a real player,
behaviour around the player matters as much: the player assigns where things
go, and the companion builds a consistent base production loop near those
places instead of improvising wherever it happens to stand.

## Player-assigned POIs (design direction, 2026-12-22)

- The player can assign POI locations: base, mine/tunnel entrance, farm,
  ranch, storage, construction sites.
- Example flow: when the planner invokes branch mining and no mine POI is
  assigned, the companion asks the player for a preferred mine location. The
  player right-clicks a block; that block becomes the mine POI and the
  companion sets up the branch mine from there (staircase down to the ore's
  worldgen level, then branch tunnels).
- The existing shift+right-click "mark" mechanism (container/destination
  marking in `CompanionEntity`) is the interaction to extend: an asked
  question arms the next block click as the answer, with a timeout after
  which the companion picks its own site near base and says so.
- Assigned POIs persist per owner and are shared by companions (the POI
  registry already does this); planner costs should account for POI distance
  so production near base beats distant wild sources.

## Mine access staircase

- When materials allow (cobblestone or similar carried/stockpiled), the mine
  access staircase is built with actual stair blocks top to bottom, so the
  player and companion walk down smoothly without jumping up block steps.
- Block-step staircases remain the fallback while digging (no materials yet,
  escaping, prospecting in the wild); a permanent mine POI entrance gets
  finished with stairs once the branch level is reached and material exists.

## Base production loop

Near the base POI, maintained as consistent production rather than one-off
gathering:

- House/shelter with bed (respawn point) and chests (storage POI).
- Farm: wheat (bread + breeding), carrots, potatoes; tilled waterside plots,
  replanted on harvest, registered as farm POI.
- Ranch: fenced pen, animals lured in with their food, bred, surplus culled
  for meat/feathers; breeding pair always kept. Wheat loop feeds breeding;
  production is preferred over wild hunting.
- Mine POI near base: staircase to ore level, branch mining, veins excavated
  when exposed in tunnel walls. Never x-ray: hidden ore is never targeted by
  position; the seen index only counts blocks with line of sight.

## Current state vs this design (updated 2026-12-25)

Implemented: shelter with chest+bed and respawn proof in the whole-chain
shelter milestone; storage POI registration for the shelter chest; farm
planting/harvest/replant with farm POI; ranch breeding and surplus culling
with ranch POI, planner-preferred over wild hunting (half cost); mine POI on
prospect relocation; branch mining to worldgen level; POI registry persisted
and shared.

Gaps (explicit follow-ups, not yet proven):

1. Player-assigned POIs: `/companion poi` (`EntityBody.assignPoi` + `Pois.assign` with `assigned=true` protection) is implemented on `dev`. The interactive ask-then-right-click flow is not yet implemented.
   Scenario spec: order a branch-mined ore with no mine POI; companion asks;
   simulated player click sets the mine POI; companion staircases from that
   block and branch-mines; POI persists across a second order.
2. Stair-block mine entrance: not implemented; access is block steps.
   Scenario spec: cobblestone stocked, mine POI assigned; entrance staircase
   cells are stair blocks top to bottom and walkable without jumping.
3. Fenced ranch with luring: pen building + herd luring are in progress in open PR #208 (`primitives/hunt-lure-breed-grow`); not yet merged on `dev`. Scenario spec: cows nearby,
   wheat carried; pen built near base, cows lured in, bred, surplus culled,
   pair remains inside the fence.
4. Farm/ranch/mine siting near base: POIs register wherever the work first
   happened, not chosen near base. Scenario spec: base assigned, then food
   and ore orders; farm/ranch/mine POIs end within a bounded radius of base.
5. Idle production maintenance: idle wants are stock tags only; idle does
   not tend farm/ranch or restock storage. Scenario spec: ripe crops and
   surplus animals with no active order; idle harvests/replants and culls to
   storage, never during an active goal.
