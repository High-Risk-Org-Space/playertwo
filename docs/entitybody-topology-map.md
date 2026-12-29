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
| Navigation | 47 | 47 | mc/category/navigation/ (Navigation) | extracted; EntityBody keeps delegating wrappers |
| Breaking | 18 | 18 | mc/category/breaking/ (Breaking) | extracted; EntityBody keeps delegating wrappers |
| Placing | 39 | 39 | mc/category/placing/ (Placer) | extracted; EntityBody keeps delegating wrappers |
| Finding | 23 | 23 | mc/category/finding/ (Finder) | extracted; EntityBody keeps delegating wrappers |
| Fighting | 9 | 9 | mc/category/fighting/ (Fighting) | extracted; EntityBody keeps delegating wrappers |
| Ranching | 2 | 2 | mc/category/ranching/ (Ranching) | extracted; EntityBody keeps delegating wrappers |
| Farming | 9 | 9 | mc/category/farming/ (Farming) | extracted; EntityBody keeps delegating wrappers |
| Crafting | 52 | 52 | mc/category/crafting/ (Crafter) | extracted; EntityBody keeps delegating wrappers |
| Inventory | 43 | 43 | mc/category/inventory/ (Inventory) | extracted; EntityBody keeps delegating wrappers |
| Using | 12 | 155 | mc/category/using/ | extracted; EntityBody keeps delegating wrappers |
| Interaction | 34 | 34 | mc/category/interaction/ (Interaction) | extracted; EntityBody keeps delegating wrappers |
| Perception: Sight | 9 | 9 | mc/category/perception/ (Sight) | extracted; EntityBody keeps delegating wrappers |
| Perception: Memory | 7 | 7 | mc/category/perception/ (Memory) | extracted; EntityBody keeps delegating wrappers |
| Perception: Recognition | 25 | 72 | mc/category/perception/ (Recognition) | extracted; EntityBody keeps delegating wrappers |
| Planning | 28 | 28 | mc/category/planning/ (Planning) | extracted; EntityBody keeps delegating wrappers |
| Communication | 26 | 32 | mc/category/communication/Reporter | extracted; EntityBody keeps delegating wrappers |
| State management | 20 | 20 | mc/category/state/ (State) | extracted; EntityBody keeps delegating wrappers |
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
| escaping | State management | 1 |
| fakePlayer | UNASSIGNED | 6 |
| mayChange | UNASSIGNED | 1 |
| isSpoil | Perception: Recognition | 3 |
| tossedForRoom | Inventory | 1 |
| tossSpoilFor | Inventory | 1 |
| spoilCapped | Inventory | 1 |
| keepOrDrop | Inventory | 1 |
| freeSlots | Inventory | 1 |
| travel | Navigation | 1 |
| navSkippedNear | Navigation | 1 |
| travelNav | Navigation | 1 |
| travelNav | Navigation | 1 |
| gotoWithinReach | Navigation | 1 |
| gotoEntity | Navigation | 1 |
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
| awayFromBase | Navigation | 1 |
| returnToBase | Navigation | 1 |
| dragonFight | Fighting | 1 |
| respawnDragon | Placing | 1 |
| retrieve | Inventory | 1 |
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
| stockRules | Inventory | 1 |
| dayTime | State management | 1 |
| job | Planning | 1 |
| explore | Finding | 1 |
| carriedLocators | Finding | 1 |
| locatorNeed | Finding | 1 |
| useLocator | Using | 20 |
| biomeHere | Perception: Sight | 1 |
| work | Planning | 1 |
| goTo | Navigation | 1 |
| dimensionId | Finding | 1 |
| portalTravelling | Navigation | 1 |
| clearPortal | Navigation | 1 |
| portalFailed | Navigation | 1 |
| navigate | Navigation | 1 |
| portalLeg | Navigation | 1 |
| shortDim | Finding | 1 |
| isPortalBlockIn | Perception: Recognition | 3 |
| isPortalBlock | Perception: Recognition | 3 |
| destinationGuess | Finding | 1 |
| scanPortal | Finding | 1 |
| portalAxis | Perception: Recognition | 3 |
| approachFor | Navigation | 1 |
| moveToApproach | Navigation | 1 |
| ignitePortal | Interaction | 1 |
| enterPortal | Navigation | 1 |
| nextOrder | Planning | 1 |
| offShift | Planning | 1 |
| debug | Communication | 1 |
| debug | Communication | 1 |
| dbg | Communication | 1 |
| event | Communication | 3 |
| event | Communication | 3 |
| decision | Communication | 3 |
| recentEvents | Communication | 1 |
| resetMining | Breaking | 1 |
| switchMiningCell | Breaking | 1 |
| patient | Planning | 1 |
| stillPatient | Planning | 1 |
| markWork | Planning | 1 |
| stuckAbort | Planning | 1 |
| watchdog | Planning | 1 |
| activity | Communication | 1 |
| doing | Communication | 1 |
| blockName | Perception: Recognition | 1 |
| digging | Breaking | 1 |
| toolDurability | Inventory | 1 |
| debugSnapshot | Communication | 1 |
| failureDumpLines | Communication | 1 |
| digReason | Communication | 1 |
| diagnose | Communication | 1 |
| diag | Communication | 1 |
| symbol | Communication | 1 |
| overhead | Communication | 1 |
| teleportToAir | State management | 1 |
| safetyReflex | State management | 1 |
| tickServer | State management | 1 |
| absorbFresh | State management | 1 |
| absorbXp | State management | 1 |
| pickUpItems | Inventory | 1 |
| scanSeen | Perception: Sight | 1 |
| stateFingerprint | Planning | 1 |
| inventory | Inventory | 1 |
| qualifiedId | Perception: Recognition | 3 |
| wornOut | Inventory | 1 |
| toolCopies | Inventory | 1 |
| count | Inventory | 1 |
| idOf | Perception: Recognition | 1 |
| ownerIdleTicks | State management | 1 |
| say | Communication | 1 |
| followOwner | State management | 1 |
| threatTo | State management | 1 |
| stay | State management | 1 |
| comeToOwner | State management | 1 |
| sleep | Interaction | 1 |
| place | Placing | 1 |
| swim | Navigation | 1 |
| solid | Navigation | 1 |
| nearestDrySpot | Navigation | 1 |
| open | Navigation | 1 |
| anchorGoal | Planning | 1 |
| anchorIdle | Planning | 1 |
| registerPoi | Perception: Memory | 1 |
| noteStorage | Perception: Memory | 1 |
| poiAt | Perception: Memory | 1 |
| refreshPoiFactors | Perception: Memory | 1 |
| assignPoi | Perception: Memory | 1 |
| clearPoi | Perception: Memory | 1 |
| poiSummary | Perception: Memory | 1 |
| gather | Planning | 1 |
| endJob | Planning | 1 |
| searchStep | Planning | 1 |
| waterEdgeNear | Breaking | 1 |
| castStep | Breaking | 1 |
| mineStep | Breaking | 1 |
| pathTo | Navigation | 1 |
| reachesBlock | Navigation | 1 |
| standSpotsFor | Navigation | 1 |
| crouch | Navigation | 1 |
| giveUp | Planning | 1 |
| planKey | Planning | 1 |
| pathFingerprint | Planning | 1 |
| commitPath | Planning | 1 |
| clearApproach | Planning | 1 |
| completeApproach | Planning | 1 |
| skipApproach | Planning | 1 |
| noteProgress | Planning | 1 |
| startApproach | Planning | 1 |
| followApproach | Navigation | 1 |
| corridorClear | Navigation | 1 |
| arrived | Navigation | 1 |
| passedClearNode | Navigation | 1 |
| placementNeeded | Navigation | 1 |
| voxelWorld | Navigation | 1 |
| obstruction | Navigation | 1 |
| wantedBlocks | Finding | 1 |
| isOre | Finding | 1 |
| isBulk | Finding | 1 |
| nearWater | Finding | 1 |
| groundUnder | Finding | 1 |
| exposed | Perception: Sight | 1 |
| visible | Perception: Sight | 1 |
| prospecting | Finding | 1 |
| relocateProspect | Finding | 1 |
| prospectMoveStep | Finding | 1 |
| prospect | Finding | 1 |
| unsafe | Breaking | 1 |
| destroyProgress | Breaking | 1 |
| mineCell | Breaking | 1 |
| lavaUnsafe | Breaking | 1 |
| blockedEvent | Communication | 1 |
| digCells | Breaking | 1 |
| holdPosition | State management | 1 |
| fallingColumnAbove | Breaking | 1 |
| clearFalling | Breaking | 1 |
| fallingAbove | Breaking | 1 |
| torchIfDark | Using | 7 |
| noteStairBlocked | Communication | 1 |
| dumpStairBlocked | Communication | 1 |
| stairDown | Navigation | 1 |
| stairUp | Navigation | 1 |
| branch | Navigation | 1 |
| surfaceAround | Perception: Sight | 1 |
| surfaceHere | Perception: Sight | 1 |
| escapeCoolingDown | Navigation | 1 |
| ascend | Navigation | 1 |
| escapeSurfaceCell | Navigation | 1 |
| escapeStairStep | Navigation | 1 |
| scaffoldCount | Inventory | 1 |
| restock | Inventory | 1 |
| planksFromLogs | Inventory | 1 |
| givesScaffold | Perception: Recognition | 4 |
| climbToward | Navigation | 1 |
| dropAhead | Navigation | 1 |
| headroomBlocker | Navigation | 1 |
| scaffoldStanding | Inventory | 1 |
| isScaffold | Perception: Recognition | 1 |
| scaffoldSize | Inventory | 1 |
| placeCell | Placing | 1 |
| placeCell | Placing | 1 |
| survivableState | Perception: Recognition | 3 |
| setPropValue | Interaction | 1 |
| placeScaffold | Placing | 1 |
| tearDownScaffold | Placing | 1 |
| finishTidy | Navigation | 1 |
| tidyUp | Navigation | 1 |
| unfinished | Navigation | 1 |
| grownTree | Perception: Recognition | 3 |
| aimAtTrunk | Farming | 1 |
| replantTree | Farming | 1 |
| footOfTree | Perception: Recognition | 3 |
| treeModActs | Farming | 1 |
| treeBox | Perception: Recognition | 3 |
| fell | Farming | 1 |
| finishTree | Farming | 1 |
| tryReplant | Farming | 1 |
| waitingForTree | Farming | 1 |
| nextOfVein | Farming | 1 |
| findBlock | Finding | 1 |
| findBlock | Finding | 1 |
| findStation | Finding | 1 |
| findBlock | Finding | 1 |
| flattenAt | Breaking | 1 |
| flatten | Breaking | 1 |
| removable | Perception: Recognition | 5 |
| nextToFlatten | Breaking | 1 |
| buildKey | Placing | 1 |
| blockedCells | Placing | 1 |
| beginBuild | Placing | 1 |
| chooseShelterSite | Placing | 1 |
| shelterSiteScore | Placing | 1 |
| shelterPrepCells | Placing | 1 |
| clearShelterSite | Placing | 1 |
| nearestBlock | Perception: Sight | 1 |
| ensureBuildAnchor | Placing | 1 |
| clearProblem | Communication | 1 |
| escapeIfUnderground | State management | 1 |
| undergroundHere | State management | 1 |
| startEscape | State management | 1 |
| buildCellDone | Placing | 1 |
| stateMatches | Perception: Recognition | 3 |
| propName | Perception: Recognition | 3 |
| withState | Placing | 1 |
| setProp | Placing | 1 |
| buildFormed | Placing | 1 |
| formedMismatch | Placing | 1 |
| isAe2Cable | Perception: Recognition | 3 |
| isAe2Part | Perception: Recognition | 3 |
| takeCarried | Inventory | 1 |
| linkSourceRelay | Interaction | 1 |
| fitStorageCell | Interaction | 1 |
| fitPatterns | Interaction | 1 |
| encodePattern | Interaction | 1 |
| fitSideConfigs | Placing | 1 |
| enumValue | Perception: Recognition | 3 |
| relativeSide | Interaction | 1 |
| fitSeparatorWater | Interaction | 1 |
| fitAlloyerHeat | Interaction | 1 |
| enableIfFacing | Interaction | 1 |
| enableFacingIn | Interaction | 1 |
| dumpBeFields | Communication | 1 |
| fittedLens | Interaction | 1 |
| putIntoComponent | Interaction | 1 |
| configurePipe | Interaction | 1 |
| fitIndustrialForegoing | Interaction | 1 |
| cellHoldsAny | Perception: Recognition | 3 |
| cellHolds | Perception: Recognition | 3 |
| sparkOver | Interaction | 1 |
| fitSparks | Interaction | 1 |
| fitGeneratorExtras | Interaction | 1 |
| remainingBuild | Placing | 1 |
| build | Placing | 1 |
| growStep | Farming | 1 |
| interactStep | Ranching | 1 |
| approachDrops | Inventory | 1 |
| approachingDrop | Inventory | 1 |
| enclosedHere | Perception: Sight | 1 |
| withinWanderBound | Finding | 1 |
| wanderLocal | Finding | 1 |
| digYield | Breaking | 1 |
| equipBestTool | Inventory | 1 |
| cleanEmpty | Inventory | 1 |
| placeBlock | Placing | 1 |
| dropNear | Inventory | 1 |
| approachDrop | Inventory | 1 |
| ranchStep | Ranching | 1 |
| huntStep | Fighting | 1 |
| acquirePrey | Fighting | 1 |
| fight | Fighting | 1 |
| meleeHit | Fighting | 1 |
| lookAtLegs | Fighting | 1 |
| swingAt | Fighting | 1 |
| craft | Crafting | 1 |
| chooseInputs | Crafting | 1 |
| handCraft | Crafting | 1 |
| gameRecipe | Crafting | 1 |
| menuCraft | Crafting | 1 |
| assembleInMenu | Crafting | 1 |
| removeItems | Crafting | 1 |
| stackOf | Crafting | 1 |
| giveItem | Crafting | 1 |
| takeStacks | Crafting | 1 |
| stationCraft | Crafting | 1 |
| pour | Crafting | 1 |
| faucetFor | Crafting | 1 |
| feeding | Crafting | 1 |
| smeltery | Interaction | 1 |
| enchant | Interaction | 1 |
| anvil | Interaction | 1 |
| grindstone | Interaction | 1 |
| interactionNeeds | Interaction | 1 |
| levelBlocker | State management | 1 |
| experienceLevel | State management | 1 |
| experienceItem | Using | 7 |
| gainLevels | Using | 30 |
| waitingAt | Crafting | 1 |
| item | Crafting | 1 |
| castCraft | Crafting | 1 |
| pulse | Crafting | 1 |
| bloodAltarTier | Crafting | 1 |
| sourceAt | Crafting | 1 |
| placeBeside | Placing | 1 |
| arsSupply | Crafting | 1 |
| pedestalCraft | Crafting | 1 |
| walkToStation | Crafting | 1 |
| walkTo | Crafting | 1 |
| itemOf | Perception: Recognition | 3 |
| stationParts | Crafting | 1 |
| stationInventory | Crafting | 1 |
| hasSlots | Crafting | 1 |
| slotsOf | Crafting | 1 |
| insertManual | Crafting | 1 |
| extractManual | Crafting | 1 |
| insertStation | Crafting | 1 |
| extractStation | Crafting | 1 |
| drainCreosote | Crafting | 1 |
| feedBlaze | Crafting | 1 |
| nearbyBlock | Perception: Sight | 1 |
| feedOxidizer | Crafting | 1 |
| topUpGasSupply | Crafting | 1 |
| configureIndustrialForegoing | Crafting | 1 |
| setField | Interaction | 1 |
| machineStep | Crafting | 1 |
| manaCharcoalNeeded | Crafting | 1 |
| manaAt | Crafting | 1 |
| poolMana | Crafting | 1 |
| endoflamesNear | Crafting | 1 |
| feedEndoflames | Crafting | 1 |
| manaPreWait | Crafting | 1 |
| portalOpen | Perception: Recognition | 3 |
| dropCraft | Crafting | 1 |
| useOn | Using | 1 |
| useOn | Using | 3 |
| useOn | Using | 20 |
| transformCraft | Crafting | 1 |
| refuel | Crafting | 1 |
| altarLp | Interaction | 1 |
| altarCredit | Interaction | 1 |
| altarDiag | Communication | 1 |
| sacrifice | Interaction | 1 |
| orbTier | Interaction | 1 |
| orbBound | Interaction | 1 |
| alchemyOrb | Interaction | 1 |
| chargeOrb | Interaction | 1 |
| insertStationOrb | Interaction | 1 |
| retrieveOrb | Interaction | 1 |
| applyCraft | Crafting | 1 |
| polishCraft | Crafting | 1 |
| toolStationStep | Crafting | 1 |
| loadFuel | Crafting | 1 |
| unloadAt | Inventory | 1 |
| keep | Inventory | 1 |
| isScaffoldBlock | Perception: Recognition | 3 |
| scaffoldItem | Inventory | 1 |
| toolCategory | Perception: Recognition | 3 |
| policy | Inventory | 1 |
| surplus | Inventory | 1 |
| spareItems | Inventory | 1 |
| takeSpare | Inventory | 1 |
| unload | Inventory | 1 |
| unpackSurplus | Inventory | 1 |
| autoDeposit | Inventory | 1 |
| unloadStep | Inventory | 1 |
| releaseStation | Placing | 1 |
| pickupPlaced | Placing | 1 |
| activeSetup | Planning | 1 |
| logCharge | Communication | 1 |
| stationEnergy | Crafting | 1 |
| setupCell | Placing | 1 |
| setupCellFor | Placing | 1 |
| placeStationWithSetup | Placing | 1 |
| chooseVariant | Planning | 1 |
| standingCasingHeat | Placing | 1 |
| ensureSetup | Placing | 1 |
| pairAlchemyTable | Placing | 1 |
| installInto | Placing | 1 |
| facingToward | Placing | 1 |
| placeableStandCell | Placing | 1 |
| makeRoom | Placing | 1 |
| relocateForRoom | Placing | 1 |
| deriveRecipeTypesOnce | Planning | 1 |
| nearbyStations | Finding | 1 |
| placeBlockAt | Placing | 1 |
| placeStation | Placing | 1 |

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
