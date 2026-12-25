# EntityBody topology map: every method, one owner

What it does: assigns every method of the 11,045-line `EntityBody` god
class to exactly one topology owner, so the class can be separated owner
by owner without changing what callers ask for. Example: `enchant` is
Interaction, `huntStep` is Fighting, `ranchStep` is Ranching, `scanSeen`
is Perception Sight, `registerPoi` is Perception Memory, `idOf` is
Perception Recognition, `gather` is Planning dispatch (it routes a
priced source to the owning category), and `say`/`fail`/`decision` are
Communication.

Rules for the separation:

- One owner per category/system. A method moves to its owner class;
  `EntityBody` keeps only a delegating wrapper where the `Body` interface
  or existing callers need the name, with identical semantics.
- Callers express intent (goal, step, station, target). Guards stay
  inside the owner that owns the state they read; no guard moves to a
  caller where it would change when or whether work happens.
- Shared state moves with its owner. Cross-owner reads go through the
  owner's intent-level methods, not its fields.
- `tools/ci/check_entitybody_map.py` re-extracts every method and fails
  if this map and the code disagree, so a new method cannot land
  unassigned and a moved method must update its row.

## Owners

| Owner | Methods | Lines | Home | State |
|---|---:|---:|---|---|
| Navigation | 47 | 1394 | mc/category/navigation/ | in EntityBody, extraction pending |
| Breaking | 18 | 499 | mc/category/breaking/ | in EntityBody, extraction pending |
| Placing | 38 | 1519 | mc/category/placing/ | in EntityBody, extraction pending |
| Finding | 30 | 669 | mc/category/finding/ | in EntityBody, extraction pending |
| Fighting | 9 | 185 | mc/category/fighting/ | in EntityBody, extraction pending |
| Ranching | 2 | 184 | mc/category/ranching/ | in EntityBody, extraction pending |
| Farming | 9 | 276 | mc/category/farming/ | in EntityBody, extraction pending |
| Crafting | 52 | 1664 | mc/category/crafting/ | in EntityBody, extraction pending |
| Inventory | 50 | 658 | mc/category/inventory/ | in EntityBody, extraction pending |
| Using | 12 | 155 | mc/category/using/ | in EntityBody, extraction pending |
| Interaction | 34 | 883 | mc/category/interaction/ | in EntityBody, extraction pending |
| Perception: Sight | 8 | 82 | mc/category/perception/ (Sight) | in EntityBody, extraction pending |
| Perception: Memory | 7 | 66 | mc/category/perception/ (Memory) | in EntityBody, extraction pending |
| Perception: Recognition | 25 | 148 | mc/category/perception/ (Recognition) | Recognition extracted for pure helpers: idOf/isAe2Cable/isAe2Part/isWornOut/enumValue |
| Planning | 28 | 446 | core planner/brain; EntityBody dispatch stays thin | in EntityBody, extraction pending |
| Communication | 26 | 326 | mc/category/communication/Reporter | Reporter extracted: fail/problem/clearProblem/say/debug(line)/dbg/event/decision/recentEvents |
| State management | 20 | 201 | mc/category/state/ | in EntityBody, extraction pending |
| Events | 3 | - | core/event/ (FactEvent, EventQueue, StateDecider) | overlay above all owners: facts in, State decides ignore/queue/interrupt/replan, intent outcomes back; Instinct is the survival subscriber; EventRing is the bus log |
| UNASSIGNED | 4 | 17 | shared platform, named below | named below; shared platform, no category owner |

## Unassigned, named

| Method | Why no owner |
|---|---|
| EntityBody | Wires the owners together; shrinks as owners extract |
| level | Shared platform accessor for the companion's dimension |
| fakePlayer | Shared platform: stand-in player so claims/protections apply |
| mayChange | Shared platform permission check used by Breaking and Placing |

## Every method

| Method | Owner | Lines |
|---|---|---:|
| cellFingerprint | Navigation | 1 |
| skipBlocked | Navigation | 1 |
| EntityBody | UNASSIGNED | 9 |
| level | UNASSIGNED | 1 |
| fail | Communication | 1 |
| problem | Communication | 1 |
| fakePlayer | UNASSIGNED | 6 |
| mayChange | UNASSIGNED | 1 |
| isSpoil | Perception: Recognition | 4 |
| tossForRoom | Inventory | 5 |
| tossedForRoom | Inventory | 4 |
| tossSpoilFor | Inventory | 78 |
| spoilCapped | Inventory | 3 |
| keepOrDrop | Inventory | 8 |
| freeSlots | Inventory | 5 |
| travel | Navigation | 19 |
| navSkippedNear | Navigation | 1 |
| travelNav | Navigation | 1 |
| travelNav | Navigation | 134 |
| gotoWithinReach | Navigation | 62 |
| gotoEntity | Navigation | 5 |
| usingHeldItem | Using | 1 |
| useHeldItem | Using | 34 |
| useHeldItemStep | Using | 31 |
| hungerNeed | Using | 4 |
| foodCandidates | Using | 16 |
| restrict | Planning | 1 |
| vitals | State management | 1 |
| react | State management | 1 |
| attack | Fighting | 1 |
| survivor | State management | 1 |
| awayFromBase | Navigation | 5 |
| returnToBase | Navigation | 13 |
| dragonFight | Fighting | 1 |
| respawnDragon | Placing | 1 |
| retrieve | Inventory | 72 |
| noteFought | Fighting | 1 |
| placeTorch | Using | 1 |
| deliver | Inventory | 1 |
| scanDue | Inventory | 1 |
| scanStorage | Inventory | 1 |
| stored | Inventory | 1 |
| glanceStorage | Inventory | 1 |
| peerSpares | Inventory | 1 |
| borrow | Inventory | 1 |
| withdraw | Inventory | 1 |
| stockRules | Inventory | 3 |
| dayTime | State management | 1 |
| job | Planning | 1 |
| explore | Finding | 1 |
| carriedLocators | Finding | 12 |
| locatorNeed | Finding | 16 |
| useLocator | Using | 20 |
| biomeHere | Perception: Sight | 4 |
| work | Planning | 1 |
| goTo | Navigation | 20 |
| dimensionId | Finding | 1 |
| portalTravelling | Navigation | 1 |
| clearPortal | Navigation | 4 |
| portalFailed | Navigation | 6 |
| navigate | Navigation | 27 |
| portalLeg | Navigation | 136 |
| shortDim | Finding | 1 |
| isPortalBlockIn | Perception: Recognition | 4 |
| isPortalBlock | Perception: Recognition | 4 |
| destinationGuess | Finding | 8 |
| scanPortal | Finding | 70 |
| portalAxis | Perception: Recognition | 5 |
| approachFor | Navigation | 18 |
| moveToApproach | Navigation | 16 |
| ignitePortal | Interaction | 15 |
| enterPortal | Navigation | 21 |
| nextOrder | Planning | 7 |
| offShift | Planning | 8 |
| debug | Communication | 7 |
| debug | Communication | 4 |
| dbg | Communication | 6 |
| event | Communication | 13 |
| event | Communication | 3 |
| decision | Communication | 9 |
| recentEvents | Communication | 1 |
| resetMining | Breaking | 7 |
| switchMiningCell | Breaking | 9 |
| patient | Planning | 1 |
| stillPatient | Planning | 1 |
| markWork | Planning | 1 |
| stuckAbort | Planning | 6 |
| watchdog | Planning | 42 |
| activity | Communication | 14 |
| doing | Communication | 13 |
| blockName | Perception: Recognition | 1 |
| digging | Breaking | 1 |
| toolDurability | Inventory | 10 |
| debugSnapshot | Communication | 11 |
| failureDumpLines | Communication | 101 |
| digReason | Communication | 16 |
| diagnose | Communication | 8 |
| diag | Communication | 16 |
| symbol | Communication | 7 |
| overhead | Communication | 8 |
| teleportToAir | State management | 8 |
| safetyReflex | State management | 48 |
| tickServer | State management | 51 |
| absorbFresh | State management | 10 |
| absorbXp | State management | 9 |
| pickUpItems | Inventory | 17 |
| scanSeen | Perception: Sight | 19 |
| stateFingerprint | Planning | 8 |
| inventory | Inventory | 18 |
| qualifiedId | Perception: Recognition | 5 |
| wornOut | Inventory | 10 |
| toolCopies | Inventory | 19 |
| count | Inventory | 1 |
| idOf | Perception: Recognition | 1 |
| ownerIdleTicks | State management | 1 |
| say | Communication | 6 |
| followOwner | State management | 21 |
| threatTo | State management | 7 |
| stay | State management | 1 |
| comeToOwner | State management | 12 |
| sleep | Interaction | 28 |
| place | Placing | 1 |
| swim | Navigation | 20 |
| solid | Navigation | 1 |
| nearestDrySpot | Navigation | 11 |
| open | Navigation | 1 |
| anchorGoal | Planning | 1 |
| anchorIdle | Planning | 10 |
| registerPoi | Perception: Memory | 6 |
| noteStorage | Perception: Memory | 5 |
| poiAt | Perception: Memory | 5 |
| refreshPoiFactors | Perception: Memory | 21 |
| assignPoi | Perception: Memory | 11 |
| clearPoi | Perception: Memory | 9 |
| poiSummary | Perception: Memory | 9 |
| gather | Planning | 132 |
| endJob | Planning | 2 |
| searchStep | Planning | 57 |
| waterEdgeNear | Breaking | 13 |
| castStep | Breaking | 46 |
| mineStep | Breaking | 159 |
| pathTo | Navigation | 10 |
| reachesBlock | Navigation | 6 |
| standSpotsFor | Navigation | 21 |
| crouch | Navigation | 4 |
| giveUp | Planning | 7 |
| planKey | Planning | 5 |
| pathFingerprint | Planning | 11 |
| commitPath | Planning | 32 |
| clearApproach | Planning | 15 |
| completeApproach | Planning | 9 |
| skipApproach | Planning | 17 |
| noteProgress | Planning | 1 |
| startApproach | Planning | 31 |
| followApproach | Navigation | 323 |
| corridorClear | Navigation | 22 |
| arrived | Navigation | 22 |
| passedClearNode | Navigation | 17 |
| placementNeeded | Navigation | 18 |
| voxelWorld | Navigation | 91 |
| obstruction | Navigation | 8 |
| wantedBlocks | Finding | 10 |
| isOre | Finding | 4 |
| isBulk | Finding | 4 |
| nearWater | Finding | 4 |
| groundUnder | Finding | 9 |
| exposed | Perception: Sight | 4 |
| visible | Perception: Sight | 12 |
| prospecting | Finding | 1 |
| relocateProspect | Finding | 20 |
| prospectMoveStep | Finding | 14 |
| prospect | Finding | 90 |
| worldgenOreLevel | Finding | 23 |
| sampleOreDensity | Finding | 54 |
| average | Finding | 3 |
| fieldOfType | Finding | 12 |
| intField | Finding | 12 |
| unsafe | Breaking | 10 |
| destroyProgress | Breaking | 8 |
| mineCell | Breaking | 40 |
| lavaUnsafe | Breaking | 6 |
| blockedEvent | Communication | 8 |
| digCells | Breaking | 99 |
| holdPosition | State management | 5 |
| fallingColumnAbove | Breaking | 8 |
| clearFalling | Breaking | 20 |
| fallingAbove | Breaking | 9 |
| torchIfDark | Using | 7 |
| noteStairBlocked | Communication | 8 |
| dumpStairBlocked | Communication | 18 |
| stairDown | Navigation | 8 |
| stairUp | Navigation | 21 |
| branch | Navigation | 31 |
| surfaceAround | Perception: Sight | 8 |
| surfaceHere | Perception: Sight | 12 |
| escapeCoolingDown | Navigation | 4 |
| ascend | Navigation | 81 |
| escapeSurfaceCell | Navigation | 37 |
| escapeStairStep | Navigation | 36 |
| scaffoldCount | Inventory | 8 |
| restock | Inventory | 37 |
| findScaffoldBlock | Inventory | 25 |
| planksFromLogs | Inventory | 16 |
| givesScaffold | Perception: Recognition | 5 |
| climbToward | Navigation | 53 |
| dropAhead | Navigation | 5 |
| headroomBlocker | Navigation | 8 |
| scaffoldStanding | Inventory | 1 |
| isScaffold | Perception: Recognition | 1 |
| scaffoldSize | Inventory | 1 |
| placeCell | Placing | 3 |
| placeCell | Placing | 75 |
| survivableState | Perception: Recognition | 12 |
| setPropValue | Interaction | 4 |
| placeScaffold | Placing | 11 |
| tearDownScaffold | Placing | 78 |
| finishTidy | Navigation | 7 |
| tidyUp | Navigation | 36 |
| unfinished | Navigation | 1 |
| grownTree | Perception: Recognition | 22 |
| aimAtTrunk | Farming | 19 |
| replantTree | Farming | 21 |
| footOfTree | Perception: Recognition | 8 |
| treeModActs | Farming | 5 |
| treeBox | Perception: Recognition | 5 |
| fell | Farming | 18 |
| finishTree | Farming | 16 |
| tryReplant | Farming | 42 |
| waitingForTree | Farming | 39 |
| nextOfVein | Farming | 9 |
| findBlock | Finding | 1 |
| findBlock | Finding | 1 |
| findStation | Finding | 23 |
| findBlock | Finding | 25 |
| flattenAt | Breaking | 1 |
| flatten | Breaking | 33 |
| removable | Perception: Recognition | 5 |
| nextToFlatten | Breaking | 14 |
| buildKey | Placing | 9 |
| blockedCells | Placing | 12 |
| beginBuild | Placing | 112 |
| chooseShelterSite | Placing | 26 |
| shelterSiteScore | Placing | 36 |
| shelterPrepCells | Placing | 17 |
| clearShelterSite | Placing | 26 |
| nearestBlock | Perception: Sight | 12 |
| ensureBuildAnchor | Placing | 7 |
| clearProblem | Communication | 1 |
| escapeIfUnderground | State management | 9 |
| undergroundHere | State management | 1 |
| startEscape | State management | 12 |
| buildCellDone | Placing | 17 |
| stateMatches | Perception: Recognition | 9 |
| propName | Perception: Recognition | 3 |
| withState | Placing | 9 |
| setProp | Placing | 3 |
| buildFormed | Placing | 6 |
| formedMismatch | Placing | 12 |
| isAe2Cable | Perception: Recognition | 3 |
| isAe2Part | Perception: Recognition | 7 |
| takeCarried | Inventory | 7 |
| linkSourceRelay | Interaction | 19 |
| fitStorageCell | Interaction | 13 |
| fitPatterns | Interaction | 12 |
| encodePattern | Interaction | 54 |
| fitSideConfigs | Placing | 88 |
| enumValue | Perception: Recognition | 5 |
| relativeSide | Interaction | 19 |
| fitSeparatorWater | Interaction | 56 |
| fitAlloyerHeat | Interaction | 14 |
| enableIfFacing | Interaction | 26 |
| enableFacingIn | Interaction | 26 |
| dumpBeFields | Communication | 26 |
| fittedLens | Interaction | 19 |
| putIntoComponent | Interaction | 76 |
| configurePipe | Interaction | 67 |
| fitIndustrialForegoing | Interaction | 60 |
| cellHoldsAny | Perception: Recognition | 7 |
| cellHolds | Perception: Recognition | 9 |
| sparkOver | Interaction | 6 |
| fitSparks | Interaction | 35 |
| fitGeneratorExtras | Interaction | 52 |
| remainingBuild | Placing | 89 |
| build | Placing | 331 |
| growStep | Farming | 107 |
| interactStep | Ranching | 94 |
| approachDrops | Inventory | 28 |
| wander | Finding | 1 |
| enclosedHere | Perception: Sight | 4 |
| forestHeading | Finding | 29 |
| withinWanderBound | Finding | 5 |
| wanderGoto | Finding | 7 |
| wanderLocal | Finding | 17 |
| wander | Finding | 96 |
| digYield | Breaking | 16 |
| equipBestTool | Inventory | 31 |
| cleanEmpty | Inventory | 3 |
| placeBlock | Placing | 4 |
| dropNear | Inventory | 3 |
| nearestDrop | Inventory | 14 |
| approachDrop | Inventory | 20 |
| ranchStep | Ranching | 90 |
| huntStep | Fighting | 112 |
| acquirePrey | Fighting | 25 |
| fight | Fighting | 1 |
| meleeHit | Fighting | 8 |
| lookAtLegs | Fighting | 4 |
| swingAt | Fighting | 32 |
| craft | Crafting | 16 |
| chooseInputs | Crafting | 36 |
| handCraft | Crafting | 34 |
| gameRecipe | Crafting | 7 |
| menuCraft | Crafting | 60 |
| assembleInMenu | Crafting | 30 |
| removeItems | Crafting | 19 |
| stackOf | Crafting | 5 |
| giveItem | Crafting | 1 |
| takeStacks | Crafting | 24 |
| stationCraft | Crafting | 97 |
| pour | Crafting | 9 |
| faucetFor | Crafting | 16 |
| feeding | Crafting | 6 |
| smeltery | Interaction | 1 |
| enchant | Interaction | 1 |
| anvil | Interaction | 1 |
| grindstone | Interaction | 1 |
| interactionNeeds | Interaction | 3 |
| levelBlocker | State management | 1 |
| experienceLevel | State management | 1 |
| experienceItem | Using | 7 |
| gainLevels | Using | 30 |
| waitingAt | Crafting | 1 |
| item | Crafting | 3 |
| castCraft | Crafting | 50 |
| pulse | Crafting | 11 |
| bloodAltarTier | Crafting | 27 |
| sourceAt | Crafting | 5 |
| placeBeside | Placing | 13 |
| arsSupply | Crafting | 71 |
| pedestalCraft | Crafting | 49 |
| walkToStation | Crafting | 17 |
| walkTo | Crafting | 12 |
| itemOf | Perception: Recognition | 3 |
| stationParts | Crafting | 10 |
| stationInventory | Crafting | 44 |
| hasSlots | Crafting | 6 |
| slotsOf | Crafting | 6 |
| insertManual | Crafting | 21 |
| extractManual | Crafting | 17 |
| insertStation | Crafting | 23 |
| extractStation | Crafting | 39 |
| drainCreosote | Crafting | 16 |
| feedBlaze | Crafting | 27 |
| nearbyBlock | Perception: Sight | 11 |
| feedOxidizer | Crafting | 20 |
| topUpGasSupply | Crafting | 29 |
| configureIndustrialForegoing | Crafting | 72 |
| setField | Interaction | 11 |
| machineStep | Crafting | 342 |
| manaCharcoalNeeded | Crafting | 1 |
| manaAt | Crafting | 5 |
| poolMana | Crafting | 8 |
| endoflamesNear | Crafting | 8 |
| feedEndoflames | Crafting | 22 |
| manaPreWait | Crafting | 42 |
| portalOpen | Perception: Recognition | 7 |
| dropCraft | Crafting | 89 |
| useOn | Using | 1 |
| useOn | Using | 3 |
| useOn | Using | 20 |
| transformCraft | Crafting | 32 |
| refuel | Crafting | 62 |
| altarLp | Interaction | 5 |
| altarCredit | Interaction | 19 |
| altarDiag | Communication | 11 |
| sacrifice | Interaction | 132 |
| orbTier | Interaction | 3 |
| orbBound | Interaction | 1 |
| alchemyOrb | Interaction | 8 |
| chargeOrb | Interaction | 77 |
| insertStationOrb | Interaction | 9 |
| retrieveOrb | Interaction | 10 |
| applyCraft | Crafting | 24 |
| polishCraft | Crafting | 30 |
| toolStationStep | Crafting | 36 |
| loadFuel | Crafting | 21 |
| unloadAt | Inventory | 1 |
| keep | Inventory | 1 |
| isScaffoldBlock | Perception: Recognition | 7 |
| scaffoldItem | Inventory | 29 |
| isWornOut | Inventory | 3 |
| toolCategory | Perception: Recognition | 6 |
| toolScore | Inventory | 6 |
| reservedItems | Inventory | 35 |
| policy | Inventory | 3 |
| protectedToolSlots | Inventory | 31 |
| surplus | Inventory | 24 |
| spareItems | Inventory | 19 |
| hasBetterOrEqualTool | Inventory | 13 |
| takeSpare | Inventory | 24 |
| unload | Inventory | 1 |
| unpackSurplus | Inventory | 8 |
| autoDeposit | Inventory | 23 |
| unloadStep | Inventory | 1 |
| releaseStation | Placing | 28 |
| pickupPlaced | Placing | 14 |
| activeSetup | Planning | 3 |
| logCharge | Communication | 9 |
| stationEnergy | Crafting | 6 |
| setupCell | Placing | 3 |
| setupCellFor | Placing | 14 |
| placeStationWithSetup | Placing | 57 |
| chooseVariant | Planning | 24 |
| standingCasingHeat | Placing | 14 |
| ensureSetup | Placing | 121 |
| pairAlchemyTable | Placing | 13 |
| installInto | Placing | 74 |
| facingToward | Placing | 12 |
| placeableStandCell | Placing | 17 |
| makeRoom | Placing | 102 |
| relocateForRoom | Placing | 34 |
| deriveRecipeTypesOnce | Planning | 12 |
| nearbyStations | Finding | 123 |
| placeBlockAt | Placing | 6 |
| placeStation | Placing | 25 |

## Extraction order

1. Communication (Reporter) and Perception Recognition pure helpers —
   done first, least coupling, semantics identical.
2. Perception Sight/Memory, Finding, Inventory — read-mostly state with
   clear boundaries (seen index, POIs, remembered storage).
3. Using, Interaction, Fighting, Ranching, Farming — bounded executors
   already partly in EnchantWork/DragonFight/Survivor/WorkRunner.
4. Breaking, Placing, Crafting, Navigation — the coupled core: approach,
   scaffold, station setup and path commitment share state, so they
   extract last, one owner at a time, each with varied scenario
   falsifiers from its category.
5. Planning dispatch and State management thin out as owners land;
   EntityBody ends as wiring plus `Body` delegation.
