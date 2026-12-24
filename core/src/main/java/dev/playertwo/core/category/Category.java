package dev.playertwo.core.category;

/**
 * The behaviour categories, exactly these eleven, plus state management kept
 * separate (docs/category-regroup-spec.md). A category is a kind of player
 * action, never an outcome: there is no enchanting category (using an
 * enchanting table is {@link #INTERACTION}; an enchanted-item goal composes
 * inventory, interaction, and crafting for reroll/combine), no obtain
 * category (obtain is a goal the planner composes from these), and no build
 * category (building a structure is {@link #PLACING} driven by a planner or
 * mod recipe layout). New capability is a new composition of these, or a
 * justified new category that is a player action, not a goal name.
 */
public enum Category {
    NAVIGATION("Navigation", "move to a place, entity or coordinate over any terrain: swim, climb, pillar, bridge"),
    BREAKING("Breaking", "break blocks with an adequate tool"),
    PLACING("Placing", "place block items with intended state and facing; a multi-block structure is placing driven by a planner or mod recipe layout"),
    FINDING("Finding", "locate a biome, coordinate, structure, block, entity or container contents"),
    FIGHTING("Fighting", "fight and kill a mob, by its traits"),
    RANCHING("Ranching", "lure, pen, breed, cull and gather from animals"),
    FARMING("Farming", "grow plants: plant, tend, wait, harvest, replant"),
    CRAFTING("Crafting", "recipes through menus, including smelting, processing, repair and combining at a station"),
    INVENTORY("Inventory", "store, retrieve, equip adequate gear, stocking, deliver, sort"),
    USING("Using", "eat, drink, throw, hold, cast or shoot a held item"),
    INTERACTION("Interaction", "use a standing block: enchanting table, anvil, grindstone, bed, machine, altar"),
    /** Kept separate from the behaviour categories: it is the state the others run under. */
    STATE_MANAGEMENT("State management", "follow, come, stay, hunger and vitals, current goal and order state");

    private final String label;
    private final String covers;

    Category(String label, String covers) {
        this.label = label;
        this.covers = covers;
    }

    /** Plain-words name, as in the capability matrix. */
    public String label() { return label; }

    /** What the category covers, in plain words. */
    public String covers() { return covers; }
}
