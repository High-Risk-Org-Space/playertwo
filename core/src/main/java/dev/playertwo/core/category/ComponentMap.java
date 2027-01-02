package dev.playertwo.core.category;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Every main-source component class in core and mc-common, assigned to one of
 * the eleven {@link Category categories} plus separate state management, a separate system * (perception, planning, communication), the goal/planner layer, or
 * infrastructure that is not behaviour (docs/architecture-spec.md). A core
 * test scans both source trees and fails on an unmapped or stale entry, so a
 * new executor cannot appear outside the taxonomy. Classes still spanning
 * categories say so in their note; their split waits on open PRs #208/#209.
 */
public final class ComponentMap {
    private ComponentMap() {}

    /** Where a component sits: a category, the goal/planner layer, or infrastructure. */
    public sealed interface Placement {
        record Of(Category category) implements Placement {}
        record GoalLayer() implements Placement {}
        record Infrastructure() implements Placement {}
        record System(String name) implements Placement {}
    }

    /** One component class and where it sits. */
    public record Component(String path, String className, Placement placement, String note) {}

    private static Component c(String path, String className, Placement placement, String note) {
        return new Component(path, className, placement, note);
    }

    private static Placement cat(Category category) { return new Placement.Of(category); }

    private static final Placement GOAL = new Placement.GoalLayer();
    private static final Placement INFRA = new Placement.Infrastructure();

    public static final List<Component> ALL = List.of(
            c("core/src/main/java/dev/playertwo/core/adapter/AdapterRegistry.java", "AdapterRegistry", GOAL, "adapter packs declaring recipes, stations and sources to the planner"),
            c("core/src/main/java/dev/playertwo/core/adapter/Melting.java", "Melting", cat(Category.CRAFTING), "smeltery melting/alloying model behind craft"),
            c("core/src/main/java/dev/playertwo/core/adapter/RecipeJson.java", "RecipeJson", GOAL, "reads mod recipe data for the planner"),
            c("core/src/main/java/dev/playertwo/core/adapter/RecipeSupport.java", "RecipeSupport", cat(Category.CRAFTING), "how a recipe type is performed: hand, station, station+tool"),
            c("core/src/main/java/dev/playertwo/core/blueprint/Blueprints.java", "Blueprints", cat(Category.PLACING), "named multi-block layouts"),
            c("core/src/main/java/dev/playertwo/core/PlotScopes.java", "PlotScopes", INFRA, "parallel test plot identity kept across dimension travel and death"),
            c("core/src/main/java/dev/playertwo/core/brain/Address.java", "Address", GOAL, "who an order addresses"),
            c("core/src/main/java/dev/playertwo/core/brain/Body.java", "Body", GOAL, "physical interface; category dispatch, platform implements"),
            c("core/src/main/java/dev/playertwo/core/brain/CommandParser.java", "CommandParser", GOAL, "chat words to goals"),
            c("core/src/main/java/dev/playertwo/core/brain/Companion.java", "Companion", GOAL, "brain: goal state, planning, category dispatch"),
            c("core/src/main/java/dev/playertwo/core/brain/Explain.java", "Explain", GOAL, "plain-words account of the current goal and plan"),
            c("core/src/main/java/dev/playertwo/core/brain/Goal.java", "Goal", GOAL, "goal definitions; goals compose categories"),
            c("core/src/main/java/dev/playertwo/core/brain/GoalCodec.java", "GoalCodec", GOAL, "goal persistence codec"),
            c("core/src/main/java/dev/playertwo/core/brain/Manage.java", "Manage", GOAL, "management verbs in chat"),
            c("core/src/main/java/dev/playertwo/core/brain/PerceptionCheck.java", "PerceptionCheck", INFRA, "order-name perception self-check"),
            c("core/src/main/java/dev/playertwo/core/brain/Roster.java", "Roster", cat(Category.STATE_MANAGEMENT), "companion roster state"),
            c("core/src/main/java/dev/playertwo/core/brain/Settings.java", "Settings", cat(Category.STATE_MANAGEMENT), "per-installation settings state"),
            c("core/src/main/java/dev/playertwo/core/brain/Status.java", "Status", GOAL, "step outcome shared by brain and body"),
            c("core/src/main/java/dev/playertwo/core/category/Category.java", "Category", GOAL, "the eleven categories plus separate state management"),
            c("core/src/main/java/dev/playertwo/core/category/ComponentMap.java", "ComponentMap", GOAL, "this map"),
            c("core/src/main/java/dev/playertwo/core/category/Composition.java", "Composition", GOAL, "goal/step/source/job decomposition into categories"),
            c("core/src/main/java/dev/playertwo/core/category/finding/DryShoreSearch.java", "DryShoreSearch", cat(Category.FINDING), "pure geometric helpers for dry-ground, shore, seafloor, and ceilinged floor scans"),
            c("core/src/main/java/dev/playertwo/core/category/finding/Exploration.java", "Exploration", cat(Category.FINDING), "long-range exploration maths: bearings, triangulation"),
            c("core/src/main/java/dev/playertwo/core/category/finding/Locator.java", "Locator", cat(Category.FINDING), "biome/xyz scope and declared locator-item route"),
            c("core/src/main/java/dev/playertwo/core/category/finding/StrongholdFrontier.java", "StrongholdFrontier", cat(Category.FINDING), "pure 4x4x4 corridor frontier and exact-block doorway tracker for stronghold exploration"),
            c("core/src/main/java/dev/playertwo/core/category/interaction/TableOffers.java", "TableOffers", cat(Category.INTERACTION), "choosing between enchanting-table offers"),
            c("core/src/main/java/dev/playertwo/core/category/inventory/DefaultStocking.java", "DefaultStocking", cat(Category.INVENTORY), "default kit: tool per digging kind, spare coverage by replacement cost"),
            c("core/src/main/java/dev/playertwo/core/category/inventory/Restock.java", "Restock", cat(Category.INVENTORY), "restock marks and target counts"),
            c("core/src/main/java/dev/playertwo/core/category/placing/MachineGroupLayout.java", "MachineGroupLayout", cat(Category.PLACING), "grouped-machine placement layout"),
            c("core/src/main/java/dev/playertwo/core/category/placing/ScaffoldReservation.java", "ScaffoldReservation", cat(Category.PLACING), "single source of truth for own scaffold, 1-thick floor protection, build cell reservations, valid scaffold items, restock re-entrancy, and elevated teardown"),
            c("core/src/main/java/dev/playertwo/core/category/state/Hunger.java", "Hunger", cat(Category.STATE_MANAGEMENT), "own hunger state"),
            c("core/src/main/java/dev/playertwo/core/event/EventQueue.java", "EventQueue", new Placement.System("Events"), "tick queue: priority drain, coalescing, bus log, subscribers"),
            c("core/src/main/java/dev/playertwo/core/event/FactEvent.java", "FactEvent", new Placement.System("Events"), "fact catalogue: kind, source owner, priority class"),
            c("core/src/main/java/dev/playertwo/core/event/StateDecider.java", "StateDecider", cat(Category.STATE_MANAGEMENT), "State classification: ignore/queue/interrupt/replan with intent"),
            c("core/src/main/java/dev/playertwo/core/game/FiveInRow.java", "FiveInRow", INFRA, "board game, not companion behaviour"),
            c("core/src/main/java/dev/playertwo/core/knowledge/Availability.java", "Availability", GOAL, "source availability pricing for the planner"),
            c("core/src/main/java/dev/playertwo/core/knowledge/Filled.java", "Filled", cat(Category.INVENTORY), "filled-container contents model"),
            c("core/src/main/java/dev/playertwo/core/knowledge/Ingredient.java", "Ingredient", cat(Category.CRAFTING), "one recipe slot"),
            c("core/src/main/java/dev/playertwo/core/knowledge/Knowledge.java", "Knowledge", GOAL, "recipes and sources the planner knows"),
            c("core/src/main/java/dev/playertwo/core/knowledge/Recipe.java", "Recipe", cat(Category.CRAFTING), "a recipe"),
            c("core/src/main/java/dev/playertwo/core/knowledge/SeenIndex.java", "SeenIndex", cat(Category.FINDING), "remembered seen blocks/entities for search"),
            c("core/src/main/java/dev/playertwo/core/knowledge/Source.java", "Source", GOAL, "a way to get an item; decomposes by kind"),
            c("core/src/main/java/dev/playertwo/core/knowledge/ToolCatalog.java", "ToolCatalog", cat(Category.BREAKING), "which items satisfy a tool requirement"),
            c("core/src/main/java/dev/playertwo/core/knowledge/ToolCoveragePolicy.java", "ToolCoveragePolicy", cat(Category.INVENTORY), "unified tier/durability coverage rule for planner spares and worn-tool checks"),
            c("core/src/main/java/dev/playertwo/core/llm/BundledModel.java", "BundledModel", INFRA, "bundled chat model"),
            c("core/src/main/java/dev/playertwo/core/llm/HttpLlmClient.java", "HttpLlmClient", INFRA, "chat-to-goal language model client"),
            c("core/src/main/java/dev/playertwo/core/llm/LlmClient.java", "LlmClient", INFRA, "language model client interface"),
            c("core/src/main/java/dev/playertwo/core/machine/MachineConnections.java", "MachineConnections", cat(Category.PLACING), "six-side machine connection model for layouts"),
            c("core/src/main/java/dev/playertwo/core/nav/ApproachPath.java", "ApproachPath", cat(Category.NAVIGATION), "voxel pathfinding to within reach"),
            c("core/src/main/java/dev/playertwo/core/nav/Navigate.java", "Navigate", cat(Category.NAVIGATION), "route decision as costed legs"),
            c("core/src/main/java/dev/playertwo/core/nav/PathCommitment.java", "PathCommitment", cat(Category.NAVIGATION), "one committed path at a time"),
            c("core/src/main/java/dev/playertwo/core/nav/ProgressGate.java", "ProgressGate", cat(Category.NAVIGATION), "deterministic tick-clock progress/stall detector keyed by observable metrics"),
            c("core/src/main/java/dev/playertwo/core/nav/SkipRegistry.java", "SkipRegistry", cat(Category.NAVIGATION), "skipped-cell reasons and state change"),
            c("core/src/main/java/dev/playertwo/core/plan/Composition.java", "Composition", GOAL, "goal decomposition into primitives"),
            c("core/src/main/java/dev/playertwo/core/plan/Estimates.java", "Estimates", GOAL, "rough item prices for the planner"),
            c("core/src/main/java/dev/playertwo/core/plan/ExclusionGate.java", "ExclusionGate", GOAL, "failed-source exclusion until state changes"),
            c("core/src/main/java/dev/playertwo/core/plan/HabitatRarity.java", "HabitatRarity", cat(Category.FINDING), "habitat fraction prices unseen sources and sizes the search ring"),
            c("core/src/main/java/dev/playertwo/core/plan/Plan.java", "Plan", GOAL, "an ordered plan of steps"),
            c("core/src/main/java/dev/playertwo/core/plan/Planner.java", "Planner", GOAL, "the one planner composing categories"),
            c("core/src/main/java/dev/playertwo/core/plan/Preferences.java", "Preferences", cat(Category.STATE_MANAGEMENT), "player-editable preferences"),
            c("core/src/main/java/dev/playertwo/core/plan/Primitive.java", "Primitive", GOAL, "primitive action set from taxonomy composition"),
            c("core/src/main/java/dev/playertwo/core/plan/SearchCoverage.java", "SearchCoverage", cat(Category.FINDING), "search coverage and exhaustion model"),
            c("core/src/main/java/dev/playertwo/core/plan/SearchDerivation.java", "SearchDerivation", cat(Category.FINDING), "how an unseen source is searched for"),
            c("core/src/main/java/dev/playertwo/core/plan/SearchPlan.java", "SearchPlan", cat(Category.FINDING), "systematic unseen-source search"),
            c("core/src/main/java/dev/playertwo/core/plan/Step.java", "Step", GOAL, "planner step nodes; decompose into categories"),
            c("core/src/main/java/dev/playertwo/core/progress/Experience.java", "Experience", cat(Category.STATE_MANAGEMENT), "own experience level state"),
            c("core/src/main/java/dev/playertwo/core/progress/Progress.java", "Progress", cat(Category.STATE_MANAGEMENT), "growth: stats and skill state"),
            c("core/src/main/java/dev/playertwo/core/prospect/OreDepth.java", "OreDepth", cat(Category.FINDING), "where to branch-mine, from worldgen data"),
            c("core/src/main/java/dev/playertwo/core/report/DecisionLogCoalescer.java", "DecisionLogCoalescer", INFRA, "repeated decision-event log lines collapsed to first + xN"),
            c("core/src/main/java/dev/playertwo/core/report/EventRing.java", "EventRing", INFRA, "failure-dump event ring"),
            c("core/src/main/java/dev/playertwo/core/report/MovementTrail.java", "MovementTrail", INFRA, "failure-dump movement trail"),
            c("core/src/main/java/dev/playertwo/core/report/Report.java", "Report", INFRA, "report packing"),
            c("core/src/main/java/dev/playertwo/core/report/SnapshotWindow.java", "SnapshotWindow", INFRA, "failure-dump state snapshots"),
            c("core/src/main/java/dev/playertwo/core/storage/Storage.java", "Storage", cat(Category.INVENTORY), "remembered container contents"),
            c("core/src/main/java/dev/playertwo/core/survival/DigToolChoice.java", "DigToolChoice", cat(Category.BREAKING), "which carried stack breaks a block"),
            c("core/src/main/java/dev/playertwo/core/survival/EquipAdequacy.java", "EquipAdequacy", cat(Category.INVENTORY), "equip adequate weapon/armour/shield"),
            c("core/src/main/java/dev/playertwo/core/survival/Instinct.java", "Instinct", cat(Category.STATE_MANAGEMENT), "survival reflex decisions over vitals"),
            c("core/src/main/java/dev/playertwo/core/survival/MobTactics.java", "MobTactics", cat(Category.FIGHTING), "fighting by mob traits"),
            c("core/src/main/java/dev/playertwo/core/survival/Sustenance.java", "Sustenance", cat(Category.USING), "eat/drink/heal decisions"),
            c("core/src/main/java/dev/playertwo/core/survival/UseHeldItem.java", "UseHeldItem", cat(Category.USING), "what using a held item means, from item data"),
            c("core/src/main/java/dev/playertwo/core/survival/Vitals.java", "Vitals", cat(Category.STATE_MANAGEMENT), "felt state: health, hunger, effects"),
            c("core/src/main/java/dev/playertwo/core/telemetry/CrashReport.java", "CrashReport", INFRA, "crash reporting"),
            c("core/src/main/java/dev/playertwo/core/telemetry/Telemetry.java", "Telemetry", INFRA, "task telemetry"),
            c("core/src/main/java/dev/playertwo/core/work/AreaHarvest.java", "AreaHarvest", cat(Category.BREAKING), "one area-harvest decision for every legacy area job; renewable supply left standing"),
            c("core/src/main/java/dev/playertwo/core/work/InventoryPolicy.java", "InventoryPolicy", cat(Category.INVENTORY), "what is kept on the person versus deposited"),
            c("core/src/main/java/dev/playertwo/core/work/Jobs.java", "Jobs", GOAL, "job order labels; decompose into categories"),
            c("core/src/main/java/dev/playertwo/core/work/Order.java", "Order", GOAL, "a standing work order"),
            c("core/src/main/java/dev/playertwo/core/work/Orders.java", "Orders", GOAL, "choosing the next standing order"),
            c("core/src/main/java/dev/playertwo/core/work/Pois.java", "Pois", cat(Category.FINDING), "shared points of interest: base, farm, ranch, mine"),
            c("core/src/main/java/dev/playertwo/core/work/Schedule.java", "Schedule", cat(Category.STATE_MANAGEMENT), "work schedule state"),
            c("core/src/main/java/dev/playertwo/core/work/Spot.java", "Spot", cat(Category.FINDING), "a marked place"),
            c("mc-common/src/main/java/dev/playertwo/mc/ActionMenu.java", "ActionMenu", INFRA, "right-click action menu"),
            c("mc-common/src/main/java/dev/playertwo/mc/AreaKeeper.java", "AreaKeeper", INFRA, "chunk loading tickets around work"),
            c("mc-common/src/main/java/dev/playertwo/mc/Backpack.java", "Backpack", cat(Category.INVENTORY), "companion inventory"),
            c("mc-common/src/main/java/dev/playertwo/mc/Budget.java", "Budget", INFRA, "tick/work budget accounting"),
            c("mc-common/src/main/java/dev/playertwo/mc/CompanionChat.java", "CompanionChat", INFRA, "chat command routing"),
            c("mc-common/src/main/java/dev/playertwo/mc/CompanionCommand.java", "CompanionCommand", INFRA, "server command"),
            c("mc-common/src/main/java/dev/playertwo/mc/CompanionEntity.java", "CompanionEntity", cat(Category.STATE_MANAGEMENT), "the companion entity: body, inventory, hunger, respawn state"),
            c("mc-common/src/main/java/dev/playertwo/mc/CompanionMenu.java", "CompanionMenu", INFRA, "companion GUI menu"),
            c("mc-common/src/main/java/dev/playertwo/mc/CompanionSpawner.java", "CompanionSpawner", INFRA, "spawning companions"),
            c("mc-common/src/main/java/dev/playertwo/mc/Containers.java", "Containers", cat(Category.INVENTORY), "container recognition and contents"),
            c("mc-common/src/main/java/dev/playertwo/mc/DebugLog.java", "DebugLog", INFRA, "debug trace log"),
            c("mc-common/src/main/java/dev/playertwo/mc/TickSprint.java", "TickSprint", INFRA, "test-only tick sprint (1.20.1 unlimited TPS)"),
            c("mc-common/src/main/java/dev/playertwo/mc/TestOwner.java", "TestOwner", INFRA, "test-only fake owner for follow/come/stay scenarios"),
            c("mc-common/src/main/java/dev/playertwo/mc/DragonFight.java", "DragonFight", cat(Category.FIGHTING), "dragon fight composition executor; rename pending EntityBody split"),
            c("mc-common/src/main/java/dev/playertwo/mc/EnchantWork.java", "EnchantWork", cat(Category.INTERACTION), "enchanting table, anvil and grindstone menus; rename pending EntityBody split"),
            c("mc-common/src/main/java/dev/playertwo/mc/EntityBody.java", "EntityBody", GOAL, "platform Body implementation spanning categories; split pending PR 208/209 merge"),
            c("mc-common/src/main/java/dev/playertwo/mc/Explorer.java", "Explorer", cat(Category.FINDING), "long-range exploration executor"),
            c("mc-common/src/main/java/dev/playertwo/mc/Graves.java", "Graves", cat(Category.FINDING), "death spot, grave and revival"),
            c("mc-common/src/main/java/dev/playertwo/mc/Icons.java", "Icons", INFRA, "menu icons"),
            c("mc-common/src/main/java/dev/playertwo/mc/KnowledgeLoader.java", "KnowledgeLoader", GOAL, "builds planner knowledge from loaded game data"),
            c("mc-common/src/main/java/dev/playertwo/mc/Logistics.java", "Logistics", cat(Category.INVENTORY), "store/retrieve/haul execution"),
            c("mc-common/src/main/java/dev/playertwo/mc/Manager.java", "Manager", GOAL, "order and companion management"),
            c("mc-common/src/main/java/dev/playertwo/mc/PageMenu.java", "PageMenu", INFRA, "chest-menu pages"),
            c("mc-common/src/main/java/dev/playertwo/mc/PlayerTwoCommon.java", "PlayerTwoCommon", INFRA, "mod common entry point"),
            c("mc-common/src/main/java/dev/playertwo/mc/PolymorphSupport.java", "PolymorphSupport", cat(Category.CRAFTING), "station recipe-choice support"),
            c("mc-common/src/main/java/dev/playertwo/mc/PrefsStore.java", "PrefsStore", INFRA, "preferences persistence"),
            c("mc-common/src/main/java/dev/playertwo/mc/RecipeEntry.java", "RecipeEntry", cat(Category.CRAFTING), "recipe menu entry model"),
            c("mc-common/src/main/java/dev/playertwo/mc/ReportCommand.java", "ReportCommand", INFRA, "report command"),
            c("mc-common/src/main/java/dev/playertwo/mc/RosterStore.java", "RosterStore", INFRA, "roster persistence"),
            c("mc-common/src/main/java/dev/playertwo/mc/SettingsStore.java", "SettingsStore", INFRA, "settings persistence"),
            c("mc-common/src/main/java/dev/playertwo/mc/SmelteryWork.java", "SmelteryWork", cat(Category.INTERACTION), "smeltery controller interaction; rename pending EntityBody split"),
            c("mc-common/src/main/java/dev/playertwo/mc/Survivor.java", "Survivor", cat(Category.STATE_MANAGEMENT), "survival reflex execution over vitals; split pending PR 208/209 merge"),
            c("mc-common/src/main/java/dev/playertwo/mc/TelemetrySender.java", "TelemetrySender", INFRA, "telemetry sending"),
            c("mc-common/src/main/java/dev/playertwo/mc/WorkRunner.java", "WorkRunner", GOAL, "area-job execution spanning categories; split pending PR 208/209 merge"),
            c("mc-common/src/main/java/dev/playertwo/mc/WorldData.java", "WorldData", INFRA, "shared world data persistence"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/communication/Reporter.java", "Reporter", new Placement.System("Communication"), "communication owner: say, problem, debug, decision timeline"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/communication/CommunicationHost.java", "CommunicationHost", new Placement.System("Communication"), "read access from the body to the communication owner"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/crafting/Crafter.java", "Crafter", cat(Category.CRAFTING), "crafting owner: hand/menu craft, smelting, stations, machines, fuel and refuel"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/crafting/CraftingHost.java", "CraftingHost", cat(Category.CRAFTING), "host callbacks from the body to the crafting owner"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/finding/DryShoreLocator.java", "DryShoreLocator", cat(Category.FINDING), "shared read-only locator for dry ground, inland shores, seafloor entry, and ceilinged floor columns"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/finding/Finder.java", "Finder", cat(Category.FINDING), "finding owner: blocks, stations, portals, ore depths, locators and bounded wandering"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/finding/FindingHost.java", "FindingHost", cat(Category.FINDING), "narrow seam from Finder into unextracted EntityBody state"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/farming/Farming.java", "Farming", cat(Category.FARMING), "farming owner: tree felling, replanting and crop growing"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/farming/FarmingHost.java", "FarmingHost", cat(Category.FARMING), "access from the body to the farming owner"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/interaction/Interaction.java", "Interaction", cat(Category.INTERACTION), "interaction category owner: portals, beds/sleep, machine & blueprint fitting, stations, Blood Magic altar/orbs"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/interaction/InteractionHost.java", "InteractionHost", cat(Category.INTERACTION), "host interface from EntityBody to the Interaction owner"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/fighting/Fighting.java", "Fighting", cat(Category.FIGHTING), "fighting owner: combat entry points, melee swing, mob farming hunt"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/fighting/FightingHost.java", "FightingHost", cat(Category.FIGHTING), "body services the fighting owner calls but does not own"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/inventory/Bag.java", "Bag", cat(Category.INVENTORY), "inside of a backpack item"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/inventory/Inventory.java", "Inventory", cat(Category.INVENTORY), "inventory owner: carried accounting, room/spoil tossing, retrieval, restock, tool choice, policy/surplus and auto-deposit"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/inventory/InventoryHost.java", "InventoryHost", cat(Category.INVENTORY), "narrow seam from Inventory into unextracted EntityBody state"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/navigation/Navigation.java", "Navigation", cat(Category.NAVIGATION), "navigation owner: travel, voxel approach following, portals, swimming, climbing, escape and tidy-up"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/navigation/NavigationHost.java", "NavigationHost", cat(Category.NAVIGATION), "cross-package bridge between Navigation and EntityBody"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/navigation/SwimMoveControl.java", "SwimMoveControl", cat(Category.NAVIGATION), "swim-aware move control"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/planning/Planning.java", "Planning", new Placement.System("Planning"), "planning owner: dispatch, jobs/orders, search legs, watchdog, approach commitment"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/planning/PlanningHost.java", "PlanningHost", new Placement.System("Planning"), "access from the body to the planning owner"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/perception/Memory.java", "Memory", new Placement.System("Perception:Memory"), "perception memory owner: shared POI registration, lookup and pricing"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/perception/Recognition.java", "Recognition", new Placement.System("Perception:Recognition"), "perception recognition owner: naming what a thing is"),
            c("core/src/main/java/dev/playertwo/core/category/perception/SurfaceEscapeModel.java", "SurfaceEscapeModel", new Placement.System("Perception:Sight"), "pure geometric contract for surfaceHere, inOpenShaft, nearOpenSky, and undergroundHere"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/perception/SurfaceEscapeAdapter.java", "SurfaceEscapeAdapter", new Placement.System("Perception:Sight"), "thin world adapter feeding SurfaceEscapeModel with tick-cached wide terrain height"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/using/Using.java", "Using", cat(Category.USING), "using owner: use-held-item primitive, food candidates, locators, torches, experience bottles, useOn"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/using/UsingHost.java", "UsingHost", cat(Category.USING), "access from the using owner to body state and helpers"),
            c("core/src/main/java/dev/playertwo/core/category/breaking/CastStateMachine.java", "CastStateMachine", cat(Category.BREAKING), "pure phase-machine state and anchor tracking for CAST fluid-contact block gathering"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/breaking/Breaking.java", "Breaking", cat(Category.BREAKING), "breaking owner: mining, digging, flattening, fluid safety and dig yield"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/breaking/BreakingHost.java", "BreakingHost", cat(Category.BREAKING), "access from the body to the breaking owner"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/breaking/CastController.java", "CastController", cat(Category.BREAKING), "cohesive phase-machine controller for CAST fluid-contact obsidian gathering"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/perception/Sight.java", "Sight", new Placement.System("Perception:Sight"), "perception sight owner: line-of-sight scan, biome, surface and nearby block sensing"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/placing/Placer.java", "Placer", cat(Category.PLACING), "placing owner: block placement, scaffolding, build anchoring/execution, station setup"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/placing/PlacingHost.java", "PlacingHost", cat(Category.PLACING), "host contract between EntityBody and the placing owner"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/placing/ScaffoldReservationAdapter.java", "ScaffoldReservationAdapter", cat(Category.PLACING), "Minecraft adapter over ScaffoldReservation for scaffold/build/restock protection"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/state/StateHost.java", "StateHost", cat(Category.STATE_MANAGEMENT), "access from the state management owner to shared body state and helpers"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/state/State.java", "State", cat(Category.STATE_MANAGEMENT), "state management owner: tick lifecycle, safety reflexes, follow/stay/come, escape, absorption"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/ranching/Ranching.java", "Ranching", cat(Category.RANCHING), "ranching owner: herd breeding, luring, penning, surplus culling and item-on-entity/fluid use"),
            c("mc-common/src/main/java/dev/playertwo/mc/category/ranching/RanchingHost.java", "RanchingHost", cat(Category.RANCHING), "access from the ranching owner to shared body state and helpers"),
            c("mc-common/src/main/java/dev/playertwo/mc/client/CompanionRenderer.java", "CompanionRenderer", INFRA, "client rendering"),
            c("mc-common/src/main/java/dev/playertwo/mc/client/CompanionScreen.java", "CompanionScreen", INFRA, "client GUI screen")
    );

    public static final Map<String, Component> BY_PATH = ALL.stream()
            .collect(Collectors.toUnmodifiableMap(Component::path, Function.identity()));
}
