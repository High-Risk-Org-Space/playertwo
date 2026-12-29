package dev.playertwo.mc;

import dev.playertwo.core.adapter.AdapterRegistry;
import dev.playertwo.core.knowledge.*;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.*;
import net.minecraft.world.phys.Vec3;
import java.io.Reader;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Builds the companion's {@link Knowledge} from whatever is actually loaded: every recipe in the
 * recipe manager and every block's real drops. Modded content needs no code here, only (optionally)
 * an adapter pack describing how to perform its custom recipe types.
 */
public final class KnowledgeLoader {
    static final Logger LOG = LoggerFactory.getLogger("playertwo");
    private static final Set<String> WARNED_UNEXPECTED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static void logUnexpectedOnce(String site, RuntimeException e) {
        if (WARNED_UNEXPECTED.add(site)) LOG.debug("unexpected reflection error at {}: {}", site, e.toString());
    }
    public static final Knowledge KNOWLEDGE = new Knowledge();
    public static final AdapterRegistry ADAPTERS = new AdapterRegistry();
    static final Set<String> SEEN_TYPES = new TreeSet<>();
    public static final ToolCatalog TOOLS = new ToolCatalog();
    /** Template only (priors + grown registrations); each companion plans from its own copy. */
    static final SeenIndex SEEN = new SeenIndex();
    static SeenIndex newSeen() { return SEEN.copy(); }
    static final Set<String> ITEM_IDS = new TreeSet<>();
    /** Every registered item and block id -> localized display name (null: no localized name). */
    static final Map<String, String> DISPLAY_NAMES = new HashMap<>();

    /** The parser chat uses: perceives display names and ids of everything registered. */
    static dev.playertwo.core.brain.CommandParser parser() {
        return new dev.playertwo.core.brain.CommandParser(DISPLAY_NAMES.keySet(), DISPLAY_NAMES, ITEM_IDS);
    }

    static void loadDisplayNames() {
        DISPLAY_NAMES.clear();
        var lang = net.minecraft.locale.Language.getInstance();
        BuiltInRegistries.BLOCK.forEach(b -> {
            String key = b.getDescriptionId(), name = lang.getOrDefault(key);
            DISPLAY_NAMES.put(BuiltInRegistries.BLOCK.getKey(b).toString(), name.equals(key) ? null : name);
        });
        BuiltInRegistries.ITEM.forEach(i -> {
            String key = i.getDescriptionId(), name = lang.getOrDefault(key);
            DISPLAY_NAMES.put(BuiltInRegistries.ITEM.getKey(i).toString(), name.equals(key) ? null : name);
        });
    }

    private KnowledgeLoader() {}

    static void clear() { KNOWLEDGE.clear(); SEEN_TYPES.clear(); ITEM_IDS.clear(); DISPLAY_NAMES.clear(); EXAMPLES.clear(); MELTING.clear(); CASTS.clear(); FORMS.clear(); GENERATED_BLOCKS.clear(); STRUCTURE_BLOCKS.clear(); SEEN.clearPriors(); }

    static final dev.playertwo.core.adapter.Melting MELTING = new dev.playertwo.core.adapter.Melting();
    /** What can be cast from each fluid, for turning a smeltery's contents back into solid things. */
    record Form(Recipe recipe, String fluid, int amount) {}
    static final List<Form> FORMS = new ArrayList<>();
    /** Casting recipes waiting for all the melting recipes to have been read. */
    private static final List<Runnable> CASTS = new ArrayList<>();

    private static final Map<String, String> EXAMPLES = new HashMap<>();

    static void reload(MinecraftServer server) {
        clear();
        loadAdapters(server);
        registerTools();
        // Planner fuel is derived from the burn-time registry, never a pack table:
        // any item that burns (stick, bamboo, lava bucket, modded fuel) is plannable,
        // matching Crafter.isExpendableFuel so planner never crafts stations, tools,
        // or block-entity containers only to burn them.
        Map<String, Double> fuelRuns = new TreeMap<>();
        net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity.getFuel()
                .forEach((item, ticks) -> {
                    String id = BuiltInRegistries.ITEM.getKey(item).toString();
                    if (ADAPTERS.stations().contains(id) || ADAPTERS.standingStations().contains(id)) return;
                    if (TOOLS.kindOf(id) != null || new net.minecraft.world.item.ItemStack(item).isDamageableItem()) return;
                    if (item instanceof net.minecraft.world.item.BlockItem bi
                            && bi.getBlock() instanceof net.minecraft.world.level.block.EntityBlock) return;
                    fuelRuns.put(id, ticks / 200.0);
                });
        ADAPTERS.deriveFuel(fuelRuns);
        BuiltInRegistries.ITEM.keySet().forEach(k -> ITEM_IDS.add(k.toString()));
        loadDisplayNames();
        loadTags();
        loadRecipes(server);
        deriveGeneratedBlocks(server);
        loadBlockSources(server);
        loadMobSources(server);
        loadInteractSources(server);
        ADAPTERS.forEachExtraSource(KNOWLEDGE::addSource);
        // Fishing is a production route for fish. Without it "get 1 cod" hunts a
        // cod mob and crafts a sword from oak logs while a rod and water are already there.
        for (String fish : List.of("minecraft:cod", "minecraft:salmon", "minecraft:pufferfish", "minecraft:tropical_fish")) {
            if (BuiltInRegistries.ITEM.containsKey(Compat.id(fish)))
                KNOWLEDGE.addSource(fish, new Source(Source.Kind.FISHING, "minecraft:water", 1.0, 8.0, "minecraft:fishing_rod"));
        }
        registerPriors(server);
        Set<String> uncovered = ADAPTERS.uncovered(SEEN_TYPES);
        for (var f : ADAPTERS.refuels()) {
            String ns = f.block().substring(0, f.block().indexOf(':'));
            if (ADAPTERS.mods().contains(ns) && BuiltInRegistries.ITEM.keySet().stream().anyMatch(i -> i.getNamespace().equals(ns))
                    && !BuiltInRegistries.BLOCK.containsKey(Compat.id(f.block()))) LOG.warn("Adapter station missing: {} for refuelling", f.block());
        }
        for (String type : SEEN_TYPES) {
            var sup = ADAPTERS.supportFor(type);
            if (sup.station() != null && !sup.station().contains("|") && !BuiltInRegistries.BLOCK.containsKey(Compat.id(sup.station()))) LOG.warn("Adapter station missing: {} for {}", sup.station(), type);
        }
        for (String type : uncovered) LOG.info("No adapter for {}: {}", type, EXAMPLES.get(type)); // what an adapter pack would need to cover
        LOG.info("Companion knowledge: {} recipes, {} adapter packs {}, {} recipe types without an adapter",
                KNOWLEDGE.recipeCount(), ADAPTERS.mods().size(), ADAPTERS.mods(), uncovered.size());
    }

    /** Every item tag in the registry, so tag-based wants/plans see modded members too. */
    private static void loadTags() {
        BuiltInRegistries.ITEM.getTags().forEach(t -> {
            var items = new ArrayList<String>();
            t.getSecond().forEach(h -> items.add(BuiltInRegistries.ITEM.getKey(h.value()).toString()));
            KNOWLEDGE.addTag("#" + t.getFirst().location(), items.stream().distinct().sorted().toList());
        });
    }

    private static void loadAdapters(MinecraftServer server) {
        var found = server.getResourceManager().listResources("playertwo_adapters", id -> id.getPath().endsWith(".json"));
        // Sorted so pack ordering is deterministic; later packs override earlier ones.
        found.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> {
            try (Reader r = e.getValue().openAsReader()) { ADAPTERS.load(r); }
            catch (Exception ex) { LOG.warn("Bad adapter pack {}: {}", e.getKey(), ex.toString()); }
        });
    }

    private static String id(ItemStack s) { return BuiltInRegistries.ITEM.getKey(s.getItem()).toString(); }

    private static void loadRecipes(MinecraftServer server) {
        for (Recipe r : ADAPTERS.declaredRecipes()) {
            if (!BuiltInRegistries.ITEM.containsKey(Compat.id(r.output()))) continue; // that mod isn't installed
            SEEN_TYPES.add(r.type());
            KNOWLEDGE.addRecipe(r);
        }
        for (RecipeEntry h : Compat.recipes(server)) {
            String gameType = String.valueOf(BuiltInRegistries.RECIPE_TYPE.getKey(h.recipe().getType()));
            // Declared by the pack instead: pure daisy transforms, and the fluid extractor's
            // log-to-latex process (its game recipes name a block and a fluid, no item result
            // a planner could target; the pack declares the bucket the companion fills).
            // Laser drill recipes are weighted by biome and depth: read as ordinary recipes
            // they would promise a named ore for a lens alone, so the pack declares the
            // ore routes at a dear cost with the lens and depth that bias them, and no
            // fluid route at all (lava is nether-biome gated, ether gas wants a wither).
            if (gameType.equals("botania:pure_daisy") || gameType.equals("industrialforegoing:fluid_extractor")
                    || gameType.equals("industrialforegoing:laser_drill_ore")
                    || gameType.equals("industrialforegoing:laser_drill_fluid")) continue;
            try {
                var recipe = h.recipe();
                var typeId = BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType());
                if (typeId == null) continue; // some mods never register their recipe type
                String type = typeId.toString();
                SEEN_TYPES.add(type);
                if (ADAPTERS.meltingTypes().contains(type) || ADAPTERS.alloyTypes().contains(type) || ADAPTERS.fuelTypes().contains(type)) {
                    smelteryData(server, type, h.id().toString());
                    continue;
                }
                if (ADAPTERS.shape(type).isPresent()) { fromFile(server, h.id().toString(), type, recipe); continue; } // the object itself says too little
                EXAMPLES.computeIfAbsent(type, t -> h.id() + " [" + recipe.getClass().getSimpleName() + ", " + recipe.getIngredients().size() + " ingredient slots, result "
                        + id(Compat.result(recipe, server)) + "]");
                ItemStack out = Compat.result(recipe, server);
                // Some adapter types report no result through the vanilla interface because the
                // output is a list in the data file (Botania's elven trade): read it from there,
                // first output only, or those recipes never exist for the planner.
                if (out.isEmpty() && ADAPTERS.supportFor(type).supported()) out = fileOutput(server, h.id().toString());
                if (out.isEmpty()) continue;
                // Identical slots collapse into one counted ingredient (a shaped recipe lists each cell).
                Map<List<String>, Integer> merged = new LinkedHashMap<>();
                boolean ok = true;
                for (var ing : recipe.getIngredients()) {
                    if (ing.isEmpty()) continue;
                    List<String> alts = Arrays.stream(ing.getItems()).map(KnowledgeLoader::id).distinct().sorted().toList();
                    if (alts.isEmpty()) { ok = false; break; }
                    merged.merge(alts, 1, Integer::sum);
                }
                if (!ok) continue;
                // Smithing recipes expose no ingredients through the vanilla interface (template/base/addition
                // live in the data file): without this they look free, and the planner "crafts" a netherite
                // pickaxe from nothing whenever it needs an iron-tier tool.
                if (merged.isEmpty() && type.equals("minecraft:smithing")) {
                    var json = recipeFile(server, h.id());
                    if (json == null) continue;
                    for (String slot : List.of("template", "base", "addition")) {
                        if (!json.has(slot)) continue;
                        List<String> alts = ingredientIds(json.get(slot));
                        if (alts.isEmpty()) { ok = false; break; }
                        merged.merge(alts, 1, Integer::sum);
                    }
                    if (!ok || merged.isEmpty()) continue;
                }
                if (merged.isEmpty()) continue; // a recipe with no inputs is not a way to obtain anything
                // Anything bigger than the 2x2 inventory grid needs a crafting table, as it does for a player.
                String route = type.equals("minecraft:crafting") && !recipe.canCraftInDimensions(2, 2) ? "playertwo:crafting_table" : type;
                List<Ingredient> inputs = new ArrayList<>(merged.entrySet().stream().map(e -> new Ingredient(e.getKey(), e.getValue())).toList());
                int heat = 0;
                List<Integer> grid = new ArrayList<>();
                String output = id(out);
                int outputCount = out.getCount();
                List<Ingredient> extraOutputs = List.of();
                if (!type.startsWith("minecraft:") && ADAPTERS.supportFor(type).supported()) {
                    var file = applyRecipeFile(server, h.id(), inputs, grid);
                    if (file.heat() < 0) continue;
                    heat = file.heat();
                    // The file names what a filled container holds and every result a run
                    // leaves; the vanilla interface says only "a cell", which planned the
                    // wrong fluid as the right one and hid the tower's diesel entirely.
                    if (file.output() != null) { output = file.output(); outputCount = file.outputCount(); }
                    extraOutputs = file.extraOutputs();
                }
                inputs.addAll(ADAPTERS.extraInputs(type));
                KNOWLEDGE.addRecipe(new Recipe(h.id(), route, inputs, output, outputCount, heat, grid, List.of(), extraOutputs));
            } catch (Exception ex) {
                LOG.debug("Skipped recipe {}: {}", h.id(), ex.toString());
            }
        }
        CASTS.forEach(Runnable::run);
        CASTS.clear();
    }

    private static void smelteryData(MinecraftServer server, String type, String recipeId) {
        var json = recipeFile(server, recipeId);
        if (json == null) return;
        int unit = Platform.recipeFluidUnit(); // Fabric states these amounts in droplets, tanks in millibuckets
        if (ADAPTERS.meltingTypes().contains(type)) dev.playertwo.core.adapter.RecipeJson.melting(json).ifPresent(m -> {
            for (String f : fluids(m.result().name())) MELTING.add(f, Math.max(1, m.result().amount() / unit), expand(m.items()), m.temperature());
        });
        else if (ADAPTERS.alloyTypes().contains(type)) dev.playertwo.core.adapter.RecipeJson.alloy(json).ifPresent(a -> {
            List<dev.playertwo.core.adapter.Melting.Part> in = new ArrayList<>();
            for (int i = 0; i < a.inputs().size(); i++) {
                var part = a.inputs().get(i);
                List<String> f = fluids(part.name());
                if (f.isEmpty()) return;
                in.add(new dev.playertwo.core.adapter.Melting.Part(f.get(0), Math.max(1, part.amount() / unit),
                        i < a.catalysts().size() && a.catalysts().get(i)));
            }
            for (String f : fluids(a.result().name())) MELTING.alloy(in, new dev.playertwo.core.adapter.Melting.Part(f, Math.max(1, a.result().amount() / unit)), a.temperature());
        });
        else dev.playertwo.core.adapter.RecipeJson.fuel(json).ifPresent(f -> {
            for (String id : fluids(f.fluid().name())) MELTING.fuel(id, f.temperature());
        });
    }

    /** The first item of a recipe file's "output" (object or array of objects), or empty. */
    private static ItemStack fileOutput(MinecraftServer server, String recipeId) {
        var json = recipeFile(server, recipeId);
        if (json == null || !json.has("output")) return ItemStack.EMPTY;
        var el = json.get("output");
        if (el.isJsonArray()) {
            if (el.getAsJsonArray().isEmpty()) return ItemStack.EMPTY;
            el = el.getAsJsonArray().get(0);
        }
        if (!el.isJsonObject() || !el.getAsJsonObject().has("item")) return ItemStack.EMPTY;
        var o = el.getAsJsonObject();
        var item = BuiltInRegistries.ITEM.get(Compat.id(o.get("item").getAsString()));
        int count = o.has("count") ? o.get("count").getAsInt() : 1;
        return item == Items.AIR ? ItemStack.EMPTY : new ItemStack(item, count);
    }

    private static com.google.gson.JsonObject recipeFile(MinecraftServer server, String recipeId) {
        int colon = recipeId.indexOf(':');
        String ns = recipeId.substring(0, colon), path = recipeId.substring(colon + 1);
        var file = server.getResourceManager().getResource(Compat.id(ns, "recipes/" + path + ".json"))
                .or(() -> server.getResourceManager().getResource(Compat.id(ns, "recipe/" + path + ".json")));
        if (file.isEmpty()) return null;
        try (Reader r = file.get().openAsReader()) { return com.google.gson.JsonParser.parseReader(r).getAsJsonObject(); }
        catch (Exception e) { LOG.debug("Unreadable recipe file for {}: {}", recipeId, e.toString()); return null; }
    }

    /** Whether this item stands in for a machine's second substance (a gas or infusion), which has its own way in. */
    static boolean isChemical(String recipeType, String item) {
        var shape = ADAPTERS.shape(recipeType);
        return shape.isPresent() && shape.get().chemicals() != null
                && shape.get().chemicals().values().stream().anyMatch(c -> c.item() != null && expand(List.of(c.item())).contains(item));
    }

    /** Item ids from a recipe-file ingredient: {"item": ...}, {"tag": ...}, or a list of those. */
    private static List<String> ingredientIds(com.google.gson.JsonElement el) {
        List<String> names = new ArrayList<>();
        if (el.isJsonArray()) el.getAsJsonArray().forEach(e -> names.addAll(ingredientIds(e)));
        else if (el.isJsonObject()) {
            var o = el.getAsJsonObject();
            if (o.has("item")) names.add(o.get("item").getAsString());
            if (o.has("tag")) names.add("#" + o.get("tag").getAsString());
        }
        return expand(names);
    }

    /** Items for a name, or for a tag written {@code #namespace:path}; only ones that exist. */
    private static List<String> expand(List<String> names) {
        List<String> out = new ArrayList<>();
        for (String name : names) {
            if (name.startsWith("#")) {
                var tag = net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ITEM, Compat.id(name.substring(1)));
                BuiltInRegistries.ITEM.getTagOrEmpty(tag).forEach(h -> out.add(BuiltInRegistries.ITEM.getKey(h.value()).toString()));
            } else if (ITEM_IDS.contains(name)) out.add(name);
        }
        return out.stream().distinct().sorted().toList();
    }

    /** A recipe read from its data file, the way the adapter pack says this type is laid out. */
    private static void fromFile(MinecraftServer server, String recipeId, String type, net.minecraft.world.item.crafting.Recipe<?> object) {
        var json = recipeFile(server, recipeId);
        if (json == null) return;
        var shape = ADAPTERS.shape(type).orElseThrow();
        var parsed = dev.playertwo.core.adapter.RecipeJson.parse(json, shape);
        var support = ADAPTERS.supportFor(type);
        if (parsed.isEmpty()) {
            if (shape.askTheGame()) fromObject(server, recipeId, type, object);
            return;
        }
        boolean pedestal = support.mode() == dev.playertwo.core.adapter.RecipeSupport.Mode.PEDESTAL;
        List<Ingredient> inputs = new ArrayList<>();
        for (var slot : parsed.get().inputs()) {
            List<String> alts = expand(slot.alternatives());
            if (alts.isEmpty()) return;
            add(inputs, new Ingredient(alts, slot.count()), pedestal);
        }
        // Inputs the recipe file doesn't list (a blast furnace's coal coke, burnt per run).
        inputs.addAll(ADAPTERS.extraInputs(type));
        var fluid = parsed.get().fluid();
        // A fluid left in the station's tank comes out by the bucket: enough runs to fill one
        // (twenty cobblestone superheated into a bucket of lava, two coal into a bucket of
        // creosote beside the coal coke), plus the empty bucket to fill at the station. When
        // the fluid is the whole result there is no item recipe beside it.
        if (parsed.get().fluidOutput() != null && support.mode() == dev.playertwo.core.adapter.RecipeSupport.Mode.MACHINE) {
            var fo = parsed.get().fluidOutput();
            for (String f : fluids(fo.name())) {
                var bucket = BuiltInRegistries.FLUID.get(Compat.id(f)).getBucket();
                if (bucket == net.minecraft.world.item.Items.AIR) continue;
                int runs = dev.playertwo.core.adapter.RecipeJson.runsToFillBucket(fo.amount(), Platform.recipeFluidUnit());
                List<Ingredient> scaled = new ArrayList<>();
                for (Ingredient in : inputs) scaled.add(new Ingredient(in.alternatives(), in.count() * runs,
                        in.counts().stream().map(n -> n * runs).toList()));
                scaled.add(Ingredient.of(1, "minecraft:bucket"));
                // The bucket variant keeps the recipe's level: superheated cobble-to-lava
                // planned with heat 0 sat cold in the basin (scenario proof run).
                KNOWLEDGE.addRecipe(new Recipe(recipeId + "/bucket", type, scaled,
                        BuiltInRegistries.ITEM.getKey(bucket).toString(), 1, parsed.get().level()));
            }
            if (parsed.get().output() == null) return;
        }
        if (parsed.get().output() == null) return;
        List<String> out = expand(List.of(parsed.get().output()));
        if (out.isEmpty()) return;
        String output = out.stream().filter(i -> i.startsWith("minecraft:")).findFirst().orElse(out.get(0));
        // What the result is served into: the file's declared container where it states one
        // (a stuffed pumpkin's pumpkin), else the result's own crafting remainder (a soup's
        // bowl, a cider's glass bottle), where the pack says this station serves at all.
        List<String> container = List.of();
        if (shape.containerField() != null) {
            if (parsed.get().container() != null) container = expand(parsed.get().container().alternatives());
            else {
                var item = BuiltInRegistries.ITEM.get(Compat.id(output));
                if (item.hasCraftingRemainingItem())
                    container = List.of(BuiltInRegistries.ITEM.getKey(item.getCraftingRemainingItem()).toString());
            }
        }
        if (fluid == null) { KNOWLEDGE.addRecipe(new Recipe(recipeId, type, inputs, output, parsed.get().outputCount(), parsed.get().level(), List.of(), container)); return; }
        if (support.mode() == dev.playertwo.core.adapter.RecipeSupport.Mode.CAST) {
            // The fluid comes from whatever the faucet is fed with, so it is part of the station, not something to fetch.
            int made = parsed.get().outputCount();
            int amount = Math.max(1, fluid.amount() / Platform.recipeFluidUnit());
            for (String f : fluids(fluid.name())) {
                Recipe cast = new Recipe(recipeId + "/" + f, ADAPTERS.casting(type, f), inputs, output, made);
                KNOWLEDGE.addRecipe(cast);
                FORMS.add(new Form(cast, f, amount));
                CASTS.add(() -> {
                    MELTING.forPour(f, amount, output).forEach(p -> {
                        var pour = new dev.playertwo.core.adapter.AdapterRegistry.Pour(f, amount, p.melts(), p.fluids(), p.temperature());
                        KNOWLEDGE.addRecipe(ADAPTERS.melted(recipeId, type, inputs, output, made, pour));
                        // The one-block melter route: how a first controller is cast.
                        ADAPTERS.meltedInMelter(recipeId, type, inputs, output, made, pour).ifPresent(KNOWLEDGE::addRecipe);
                    });
                    // The alloyer route, where every alloy part comes in a bucket (water and
                    // lava into molten obsidian): buckets are the pour's inputs.
                    MELTING.alloyFor(f, amount).ifPresent(plan -> {
                        List<Ingredient> buckets = new ArrayList<>();
                        Set<String> through = new TreeSet<>(Set.of(f));
                        for (var part : plan.parts()) {
                            var bucket = BuiltInRegistries.FLUID.get(Compat.id(part.fluid())).getBucket();
                            if (bucket == Items.AIR) return;
                            buckets.add(Ingredient.of(Math.max(1, (part.amount() + 999) / 1000),
                                    BuiltInRegistries.ITEM.getKey(bucket).toString()));
                            through.add(part.fluid());
                        }
                        ADAPTERS.alloyed(recipeId, type, inputs, output, made,
                                new dev.playertwo.core.adapter.AdapterRegistry.Pour(f, amount, List.copyOf(buckets), through, plan.temperature()))
                                .ifPresent(KNOWLEDGE::addRecipe);
                    });
                });
            }
            return;
        }
        // Otherwise it is poured in from buckets.
        List<String> buckets = new ArrayList<>();
        for (String f : fluids(fluid.name())) {
            var bucket = BuiltInRegistries.FLUID.get(Compat.id(f)).getBucket();
            if (bucket != net.minecraft.world.item.Items.AIR) buckets.add(BuiltInRegistries.ITEM.getKey(bucket).toString());
        }
        if (buckets.isEmpty()) return;
        add(inputs, new Ingredient(buckets, dev.playertwo.core.adapter.RecipeJson.bucketsNeeded(fluid.amount(), Platform.recipeFluidUnit())), false);
        KNOWLEDGE.addRecipe(new Recipe(recipeId, type, inputs, output, parsed.get().outputCount(), parsed.get().level(), List.of(), container));
    }

    /** Pedestal recipes keep their order (the last goes in the middle); elsewhere identical slots collapse. */
    private static void add(List<Ingredient> inputs, Ingredient in, boolean keepOrder) {
        for (int i = 0; !keepOrder && i < inputs.size(); i++)
            if (inputs.get(i).alternatives().equals(in.alternatives())) { inputs.set(i, new Ingredient(in.alternatives(), inputs.get(i).count() + in.count())); return; }
        inputs.add(in);
    }

    private static List<String> fluids(String name) {
        List<String> out = new ArrayList<>();
        if (name.startsWith("#")) {
            var tag = net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.FLUID, Compat.id(name.substring(1)));
            BuiltInRegistries.FLUID.getTagOrEmpty(tag).forEach(h -> {
                if (h.value().isSource(h.value().defaultFluidState())) out.add(BuiltInRegistries.FLUID.getKey(h.value()).toString());
            });
        } else if (BuiltInRegistries.FLUID.containsKey(Compat.id(name))) out.add(name);
        return out;
    }

    /** For ingredient kinds only the mod itself can resolve: take them from the recipe object, whose first goes in the middle. */
    private static void fromObject(MinecraftServer server, String recipeId, String type, net.minecraft.world.item.crafting.Recipe<?> object) {
        List<Ingredient> all = new ArrayList<>();
        for (var in : object.getIngredients()) {
            List<String> alts = Arrays.stream(in.getItems()).map(KnowledgeLoader::id).distinct().sorted().toList();
            if (!alts.isEmpty()) all.add(new Ingredient(alts, 1));
        }
        ItemStack out = Compat.result(object, server);
        if (all.size() < 2 || out.isEmpty()) return;
        all.add(all.remove(0));
        KNOWLEDGE.addRecipe(new Recipe(recipeId, type, all, id(out), out.getCount()));
    }

    /** What a recipe file adds to the vanilla view: heat, the qualified first result, further results. */
    private record FileInfo(int heat, String output, int outputCount, List<Ingredient> extraOutputs) {}

    /**
     * Mod recipe objects rarely expose stack sizes, fluids or heat through the vanilla interface, but their data files say.
     * Takes counts from the file and returns its declared heat (0 where none); heat -1 if the recipe
     * needs a bare fluid, which the companion can't handle. A fluid in a holder item (a filled
     * Tech Reborn cell) is planned by its contents ({@link Filled}): the file's fluid component
     * qualifies the input and the result, so carrying oil no longer plans as carrying diesel,
     * and every entry of an "outputs" list is kept, not just the first. No file: leave as is.
     */
    private static FileInfo applyRecipeFile(MinecraftServer server, String recipeId, List<Ingredient> inputs,
                                       List<Integer> grid) {
        int colon = recipeId.indexOf(':');
        String ns = recipeId.substring(0, colon), path = recipeId.substring(colon + 1);
        var file = server.getResourceManager().getResource(Compat.id(ns, "recipes/" + path + ".json"))
                .or(() -> server.getResourceManager().getResource(Compat.id(ns, "recipe/" + path + ".json")));
        if (file.isEmpty()) return new FileInfo(0, null, 0, List.of());
        int heat = 0;
        String output = null;
        int outputCount = 0;
        List<Ingredient> extraOutputs = new ArrayList<>();
        try (Reader r = file.get().openAsReader()) {
            var json = com.google.gson.JsonParser.parseReader(r).getAsJsonObject();
            if (json.has("heat")) heat = json.get("heat").getAsInt();
            // Every result the file lists: the first is the recipe's output, the rest are
            // extra outputs a run also leaves (diesel, then sulfuric acid and glyceryl).
            for (String key : List.of("outputs", "results", "output", "result")) {
                if (!json.has(key)) continue;
                var el = json.get(key);
                List<com.google.gson.JsonElement> results = new ArrayList<>();
                if (el.isJsonArray()) el.getAsJsonArray().forEach(results::add); else results.add(el);
                for (var result : results) {
                    if (!result.isJsonObject()) continue;
                    var o = result.getAsJsonObject();
                    String item = o.has("id") ? o.get("id").getAsString()
                            : o.has("item") && o.get("item").isJsonPrimitive() ? o.get("item").getAsString() : null;
                    if (item == null || !ITEM_IDS.contains(item)) continue;
                    int n = o.has("count") ? o.get("count").getAsInt() : 1;
                    String qualified = Filled.qualify(item, fluidComponent(o));
                    if (output == null) { output = qualified; outputCount = n; }
                    else extraOutputs.add(Ingredient.of(n, qualified));
                }
                if (output != null) break;
            }
            // A shaped station recipe (the rolling machine's 3x3 grid) declares pattern/key
            // instead of ingredients; the layout is what the machine reads, so keep it as
            // nine cells naming the input that belongs in each. The pattern may sit at the
            // top level or nested under "shaped" (Tech Reborn 1.20.1): RecipeJson reads both.
            var shapedCells = dev.playertwo.core.adapter.RecipeJson.shapedGrid(json);
            if (!shapedCells.isEmpty()) {
                List<Integer> cells = new ArrayList<>();
                boolean mapped = true;
                for (var cell : shapedCells) {
                    if (cell == null) { cells.add(-1); continue; }
                    List<String> ids = expand(cell.alternatives());
                    int slot = -1;
                    for (int s = 0; s < inputs.size(); s++)
                        if (inputs.get(s).alternatives().stream().anyMatch(ids::contains)) slot = s;
                    if (slot < 0) { mapped = false; break; }
                    cells.add(slot);
                }
                if (mapped) grid.addAll(cells);
            }
            if (!json.has("ingredients") || !json.get("ingredients").isJsonArray())
                return new FileInfo(heat, output, outputCount, List.copyOf(extraOutputs));
            var list = json.getAsJsonArray("ingredients");
            // Where any ingredient names a contained fluid, the file's list is the truth
            // whole: the vanilla view merged 16 empty cells and 16 oil cells into 32 plain
            // cells, and no count fix can unmerge them. Rebuild the slots from the file.
            boolean qualified = false;
            for (int i = 0; i < list.size() && !qualified; i++)
                qualified = list.get(i).isJsonObject() && fluidComponent(list.get(i).getAsJsonObject()) != null;
            if (qualified) {
                List<Ingredient> rebuilt = new ArrayList<>();
                for (int i = 0; i < list.size(); i++) {
                    var el = list.get(i);
                    if (!el.isJsonObject()) return new FileInfo(-1, null, 0, List.of());
                    var o = el.getAsJsonObject();
                    if ((o.has("fluid") && !o.has("holder") && fluidComponent(o) == null) || o.has("fluidTag"))
                        return new FileInfo(-1, null, 0, List.of());
                    // 1.20.1 writes a filled cell as {"fluid": ..., "holder": "techreborn:cell"}.
                    List<String> ids = o.has("holder") && o.get("holder").isJsonPrimitive()
                            ? expand(List.of(o.get("holder").getAsString()))
                            : ingredientIds(o.has("base") ? o.get("base") : el);
                    if (ids.isEmpty()) return new FileInfo(-1, null, 0, List.of());
                    String fluid = fluidComponent(o);
                    if (fluid != null) ids = ids.stream().map(id -> Filled.qualify(id, fluid)).toList();
                    int n = o.has("count") ? o.get("count").getAsInt() : 1;
                    boolean mergedSlot = false;
                    for (int s = 0; s < rebuilt.size(); s++)
                        if (rebuilt.get(s).alternatives().equals(ids)) {
                            rebuilt.set(s, new Ingredient(ids, rebuilt.get(s).count() + n));
                            mergedSlot = true;
                        }
                    if (!mergedSlot) rebuilt.add(new Ingredient(ids, n));
                }
                inputs.clear();
                inputs.addAll(rebuilt);
                return new FileInfo(heat, output, outputCount, List.copyOf(extraOutputs));
            }
            for (int i = 0; i < list.size(); i++) {
                if (!list.get(i).isJsonObject()) continue;
                var o = list.get(i).getAsJsonObject();
                if ((o.has("fluid") && !o.has("holder")) || o.has("fluidTag")
                        || o.has("type") && o.get("type").getAsString().contains("fluid")) return new FileInfo(-1, null, 0, List.of());
                int n = o.has("count") ? o.get("count").getAsInt() : 1;
                if (n <= 1) continue;
                int slot = -1;
                if (o.has("item")) for (int s = 0; s < inputs.size(); s++) if (inputs.get(s).alternatives().contains(o.get("item").getAsString())) slot = s;
                if (slot < 0 && inputs.size() == list.size()) slot = i;
                if (slot >= 0) inputs.set(slot, new Ingredient(inputs.get(slot).alternatives(), n));
            }
        } catch (Exception e) { LOG.debug("Unreadable recipe file for {}: {}", recipeId, e.toString()); }
        return new FileInfo(heat, output, outputCount, List.copyOf(extraOutputs));
    }

    /**
     * The fluid a recipe-file entry's holder contains, or null: a "techreborn:fluid"
     * component (1.21), a "fluid" tag string on the stack (1.20.1), or an NBT fluid name.
     * "minecraft:empty" is a deliberately empty cell and qualifies as plain (see Filled).
     */
    private static String fluidComponent(com.google.gson.JsonObject o) {
        if (o.has("fluid") && o.has("holder") && o.get("fluid").isJsonPrimitive())
            return o.get("fluid").getAsString();
        if (o.has("components") && o.get("components").isJsonObject()) {
            var c = o.getAsJsonObject("components");
            for (var e : c.entrySet())
                if (e.getKey().endsWith(":fluid") && e.getValue().isJsonPrimitive())
                    return e.getValue().getAsString();
        }
        if (o.has("nbt") && o.get("nbt").isJsonObject()) {
            var nbt = o.getAsJsonObject("nbt");
            if (nbt.has("fluid") && nbt.get("fluid").isJsonPrimitive()) return nbt.get("fluid").getAsString();
            if (nbt.has("Fluid") && nbt.get("Fluid").isJsonObject()
                    && nbt.getAsJsonObject("Fluid").has("FluidName"))
                return nbt.getAsJsonObject("Fluid").get("FluidName").getAsString();
        }
        if (o.has("tag") && o.get("tag").isJsonObject()) {
            var tag = o.getAsJsonObject("tag");
            if (tag.has("fluid") && tag.get("fluid").isJsonPrimitive()) return tag.get("fluid").getAsString();
        }
        return null;
    }

    private static final int SAMPLES = 192; // yield noise at 48 flipped equal-yield route choices (tall vs short grass seeds)
    private static final double MIN_YIELD = 0.05;

    /**
     * Ask each block what it really drops (loot tables included, so modded ores/crops just work).
     * Loot is random, so each state is sampled many times and the expected yield per break is kept.
     * Crops are also evaluated fully grown, since their default state only drops seeds.
     */
    /** Bulk-generated blocks: placed-feature, carver and surface-rule config
     *  graphs name them, so breaking one is a natural source however crafted
     *  it looks (gravel, melon, glowstone, packed ice). Replaces the
     *  GENERATED_CRAFTED id set: a modded bulk block derives the same way. */
    static final java.util.Set<String> GENERATED_BLOCKS = new java.util.HashSet<>();
    /** Blocks that generate only inside structure templates (hay bale,
     *  bookshelf, prismarine, obsidian): a seen-only dismantling source,
     *  never an unseen search. Derived from template-pool palettes. */
    static final java.util.Set<String> STRUCTURE_BLOCKS = new java.util.HashSet<>();
    static final java.util.List<String> SAMPLING_NOTES = new java.util.ArrayList<>();

    private static void deriveGeneratedBlocks(MinecraftServer server) {
        try {
            var placed = server.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.PLACED_FEATURE);
            for (var f : placed) collectHabitat(f.feature().value().config(), GENERATED_BLOCKS, 0,
                    Collections.newSetFromMap(new IdentityHashMap<>()));
            var carvers = server.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.CONFIGURED_CARVER);
            for (var c : carvers) collectHabitat(c.config(), GENERATED_BLOCKS, 0,
                    Collections.newSetFromMap(new IdentityHashMap<>()));
        } catch (RuntimeException e) {
            LOG.debug("Placed-feature registry unavailable for generated blocks: {}", e.toString());
        }
        for (var level : server.getAllLevels())
            surfaceHabitat(level).values().forEach(GENERATED_BLOCKS::addAll);
        try {
            var pools = server.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.TEMPLATE_POOL);
            var locations = new java.util.HashSet<ResourceLocation>();
            for (var pool : pools) collectLocations(pool, locations, 0,
                    Collections.newSetFromMap(new IdentityHashMap<>()));
            for (var loc : locations)
                server.getStructureManager().get(loc).ifPresent(template ->
                        collectHabitat(template, STRUCTURE_BLOCKS, 0,
                                Collections.newSetFromMap(new IdentityHashMap<>())));
        } catch (RuntimeException e) {
            LOG.debug("Structure templates unavailable for structure blocks: {}", e.toString());
        }
        STRUCTURE_BLOCKS.removeAll(GENERATED_BLOCKS);
        LOG.info("Derived generated blocks {} structure-only blocks {}", GENERATED_BLOCKS.size(), STRUCTURE_BLOCKS.size());
    }

    /** ResourceLocations named in a worldgen object graph (template pool elements). */
    private static void collectLocations(Object o, java.util.Set<ResourceLocation> out, int depth, java.util.Set<Object> seen) {
        if (o == null || depth > 10 || !seen.add(o)) return;
        if (o instanceof ResourceLocation loc) { out.add(loc); return; }
        if (o instanceof java.util.Collection<?> c) { for (var e : c) collectLocations(e, out, depth + 1, seen); return; }
        if (o instanceof java.util.Map<?, ?> m) {
            for (var e : m.entrySet()) { collectLocations(e.getKey(), out, depth + 1, seen); collectLocations(e.getValue(), out, depth + 1, seen); }
            return;
        }
        if (o instanceof java.util.Optional<?> opt) { opt.ifPresent(v -> collectLocations(v, out, depth + 1, seen)); return; }
        if (o instanceof net.minecraft.core.Holder<?> h) { collectLocations(h.value(), out, depth + 1, seen); return; }
        String pkg = o.getClass().getPackageName();
        if (!pkg.startsWith("net.minecraft.world.level.levelgen") && !pkg.startsWith("com.mojang")) return;
        for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass())
            for (var field : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                try {
                    field.setAccessible(true);
                    collectLocations(field.get(o), out, depth + 1, seen);
                } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                } catch (RuntimeException e) {
                    logUnexpectedOnce("collectLocations", e);
                }
            }
    }

    private static final Map<String, Map<String, java.util.Set<String>>> SURFACE_HABITAT = new HashMap<>();

    /** Biome id -> block ids its surface rules place (sand vs red sand,
     *  stone, dirt, terracotta): terrain families are surface rules, not
     *  placed features, so habitat derivation must read them or red sand
     *  has no habitat and common sand prices like it. Empty when the
     *  generator has no noise surface rule (flat world): fail open. */
    private static Map<String, java.util.Set<String>> surfaceHabitat(net.minecraft.server.level.ServerLevel level) {
        String dim = level.dimension().location().toString();
        var cached = SURFACE_HABITAT.get(dim);
        if (cached != null) return cached;
        var byBiome = new HashMap<String, java.util.Set<String>>();
        try {
            var generator = level.getChunkSource().getGenerator();
            if (generator instanceof net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator noise) {
                var all = new java.util.HashSet<String>();
                var biomeRegistry = level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.BIOME);
                biomeRegistry.keySet().forEach(k -> all.add(k.toString()));
                collectSurface(noise.generatorSettings().value().surfaceRule(), null, all, byBiome, 0, new IdentityHashMap<>());
            }
        } catch (RuntimeException e) {
            LOG.debug("surface rule unavailable for {}: {}", dim, e.toString());
        }
        SURFACE_HABITAT.put(dim, byBiome);
        return byBiome;
    }

    /** Walk a surface-rule tree; a biome condition node scopes its subtree. */
    private static void collectSurface(Object o, java.util.Set<String> biomes, java.util.Set<String> all,
                                       Map<String, java.util.Set<String>> byBiome, int depth,
                                       Map<Object, java.util.Set<java.util.Set<String>>> visited) {
        if (o == null || depth > 16) return;
        if (o instanceof BlockState state) {
            String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
            for (String biome : biomes == null ? all : biomes)
                byBiome.computeIfAbsent(biome, k -> new java.util.HashSet<>()).add(id);
            return;
        }
        if (o instanceof java.util.Collection<?> c) { for (var e : c) collectSurface(e, biomes, all, byBiome, depth + 1, visited); return; }
        if (o instanceof java.util.Optional<?> opt) { opt.ifPresent(v -> collectSurface(v, biomes, all, byBiome, depth + 1, visited)); return; }
        String pkg = o.getClass().getPackageName();
        if (!pkg.startsWith("net.minecraft.world.level.levelgen") && !pkg.startsWith("com.mojang")) return;
        var contexts = visited.computeIfAbsent(o, k -> new java.util.HashSet<>());
        if (!contexts.add(biomes == null ? java.util.Set.of() : biomes)) return;
        // A biome-condition field on this node scopes the whole subtree.
        java.util.Set<String> scoped = biomes;
        var fields = new ArrayList<Object>();
        for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass())
            for (var field : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                try {
                    field.setAccessible(true);
                    Object v = field.get(o);
                    if (v instanceof java.util.Collection<?> coll && !coll.isEmpty()
                            && coll.stream().allMatch(e -> e instanceof net.minecraft.resources.ResourceKey<?>))
                        scoped = coll.stream().map(e -> ((net.minecraft.resources.ResourceKey<?>) e).location().toString())
                                .collect(java.util.stream.Collectors.toSet());
                    else fields.add(v);
                } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                } catch (RuntimeException e) {
                    logUnexpectedOnce("collectSurface", e);
                }
            }
        for (Object v : fields) collectSurface(v, scoped, all, byBiome, depth + 1, visited);
    }

    /** Blocks any placed ore feature generates, in any dimension: the generic prospecting set. */
    static Set<String> generatedOreBlocks(MinecraftServer server) {
        Set<String> out = new HashSet<>();
        try {
            var registry = server.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.PLACED_FEATURE);
            for (var placed : registry) {
                if (!(placed.feature().value().config() instanceof net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration ore)) continue;
                for (var target : ore.targetStates) {
                    String id = BuiltInRegistries.BLOCK.getKey(target.state.getBlock()).toString();
                    // Gravel/dirt/clay veins are not ore prospecting: branch-mining for gravel
                    // at the surface looped blocked for the whole bow milestone (run 50747262157).
                    if (id.endsWith(":gravel") || id.endsWith(":dirt") || id.endsWith(":clay")
                            || id.endsWith(":sand") || id.endsWith(":soul_sand") || id.endsWith(":soul_soil")) continue;
                    out.add(id);
                }
            }
        } catch (RuntimeException e) {
            LOG.debug("Placed-feature registry unavailable for ore prospecting: {}", e.toString());
        }
        return out;
    }

    private static final Map<String, Boolean> GENERATED_HERE = new HashMap<>();
    public static final java.util.Set<String> PROSPECTABLE_IDS = new java.util.HashSet<>();

    private static final Map<String, java.util.Set<String>> DIMENSION_HABITAT = new HashMap<>();
    /** Dimension -> biome id -> source ids whose habitat that biome is. */
    private static final Map<String, Map<String, java.util.Set<String>>> BIOME_HABITAT = new HashMap<>();

    /**
     * Sources whose habitat does not occur in this dimension, for planner
     * blocking (docs/finding-and-exploration.md). Habitat is derived for every
     * source kind from biome data, not a species table: mob spawn settings,
     * structure spawn overrides in biomes occurring here, placed-feature
     * config block states (nested providers), terrain families. Blocking
     * only prospected ores priced nether hoglin ranch + crimson fungus as
     * an overworld leather route (enchant segments 51529864968). Seen
     * sources still gather (SeenIndex blocks only unseen); CAST/GROW are
     * manufactured, not habitat-searched. Unknown data fails open.
     */
    public static java.util.Set<String> blockedHere(net.minecraft.server.level.ServerLevel level) {
        String dim = level.dimension().location().toString();
        var present = DIMENSION_HABITAT.get(dim);
        if (present == null) {
            present = habitatHere(level);
            if (present == null) return java.util.Set.of(); // unknown: fail open, retry next plan
            DIMENSION_HABITAT.put(dim, present);
        }
        var out = new java.util.HashSet<String>();
        for (var src : KNOWLEDGE.allSources()) {
            if (src.search() == Source.Search.CAST || src.kind() == Source.Kind.GROW
                    || src.kind() == Source.Kind.CHEST || src.kind() == Source.Kind.PEER
                    || src.kind() == Source.Kind.FISHING) continue;
            String id = src.id();
            boolean known = BuiltInRegistries.BLOCK.containsKey(Compat.id(id))
                    || BuiltInRegistries.ENTITY_TYPE.containsKey(Compat.id(id));
            if (known && !present.contains(id) && !terrainHere(level, id)) out.add(id);
        }
        return out;
    }

    /** Bulk terrain generates as surface rules, not placed features. */
    private static boolean terrainHere(net.minecraft.server.level.ServerLevel level, String blockId) {
        if (!BuiltInRegistries.BLOCK.containsKey(Compat.id(blockId))) return false;
        var state = BuiltInRegistries.BLOCK.get(Compat.id(blockId)).defaultBlockState();
        String dim = level.dimension().location().toString();
        if (state.is(BlockTags.BASE_STONE_OVERWORLD)) return dim.equals("minecraft:overworld");
        if (state.is(BlockTags.BASE_STONE_NETHER)) return dim.equals("minecraft:the_nether");
        if (state.is(BlockTags.DIRT) || state.is(BlockTags.SAND)
                || state.is(net.minecraft.world.level.block.Blocks.GRAVEL)) return !dim.equals("minecraft:the_end");
        return false;
    }

    /** Block/entity ids that can occur in this dimension, or null if biome data is unavailable. */
    private static java.util.Set<String> habitatHere(net.minecraft.server.level.ServerLevel level) {
        var byBiome = habitatByBiome(level);
        if (byBiome == null) return null;
        var present = new java.util.HashSet<String>();
        byBiome.values().forEach(present::addAll);
        return present;
    }

    /**
     * Per-biome habitat: biome id -> block/entity ids that can occur there,
     * derived from spawn settings, placed features, carvers and structure
     * biomes. Find targeting scores search legs by this, not dimension only.
     */
    private static Map<String, java.util.Set<String>> habitatByBiome(net.minecraft.server.level.ServerLevel level) {
        String dim = level.dimension().location().toString();
        var cached = BIOME_HABITAT.get(dim);
        if (cached != null) return cached;
        try {
            // Dimension habitat, not generator habitat: a flat world's
            // generator offers only plains, but the dimension is still the
            // overworld and sugar cane habitat exists in it (waterside
            // scenario 51564598021 plan-failed factor=Infinity). Vanilla
            // dimensions derive from biome tags; others from the generator.
            var biomeRegistry = level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.BIOME);
            var dimTag = dim.equals("minecraft:overworld") ? net.minecraft.tags.BiomeTags.IS_OVERWORLD
                    : dim.equals("minecraft:the_nether") ? net.minecraft.tags.BiomeTags.IS_NETHER
                    : dim.equals("minecraft:the_end") ? net.minecraft.tags.BiomeTags.IS_END : null;
            var biomes = dimTag != null
                    ? biomeRegistry.getTag(dimTag).map(t -> t.stream().toList()).orElse(java.util.List.of())
                    : level.getChunkSource().getGenerator().getBiomeSource().possibleBiomes();
            if (biomes.isEmpty()) return null;
            var byBiome = new HashMap<String, java.util.Set<String>>();
            var biomeValues = new java.util.HashMap<Object, String>();
            for (var biome : biomes) {
                String biomeId = biome.unwrapKey().map(k -> k.location().toString()).orElse("unknown");
                biomeValues.put(biome.value(), biomeId);
                var present = byBiome.computeIfAbsent(biomeId, k -> new java.util.HashSet<>());
                for (var category : net.minecraft.world.entity.MobCategory.values())
                    for (var spawner : biome.value().getMobSettings().getMobs(category).unwrap())
                        present.add(BuiltInRegistries.ENTITY_TYPE.getKey(spawner.type).toString());
                for (var step : biome.value().getGenerationSettings().features())
                    for (var placed : step) collectHabitat(placed.value().feature().value().config(), present, 0,
                            Collections.newSetFromMap(new IdentityHashMap<>()));
                for (var carver : biome.value().getGenerationSettings().getCarvers(
                        net.minecraft.world.level.levelgen.GenerationStep.Carving.AIR))
                    collectHabitat(carver.value().config(), present, 0,
                            Collections.newSetFromMap(new IdentityHashMap<>()));
            }
            // Structure-only spawns (blaze in a fortress, shulker in an end
            // city) are habitat of the structure's biomes occurring here.
            var structures = level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.STRUCTURE);
            for (var structure : structures) {
                var ids = new java.util.HashSet<String>();
                collectHabitat(structure, ids, 0, Collections.newSetFromMap(new IdentityHashMap<>()));
                structure.biomes().forEach(h -> {
                    String biomeId = biomeValues.get(h.value());
                    if (biomeId != null) byBiome.computeIfAbsent(biomeId, k -> new java.util.HashSet<>()).addAll(ids);
                });
            }
            // Surface-rule terrain (sand/red sand/stone/dirt) per biome.
            surfaceHabitat(level).forEach((biomeId, ids) -> {
                var present = byBiome.get(biomeId);
                if (present != null) present.addAll(ids);
            });
            BIOME_HABITAT.put(dim, byBiome);
            return byBiome;
        } catch (RuntimeException e) {
            LOG.debug("habitat set unavailable for {}: {}", level.dimension().location(), e.toString());
            return null;
        }
    }

    /**
     * Search-leg habitat score for a source at xz: 1 loaded biome is its
     * habitat, 0 unknown (unloaded chunk / no biome data / terrain family),
     * -1 loaded biome is not its habitat. Ordering only, never exclusion:
     * seen sources and systematic coverage are unaffected.
     */
    static int habitatScore(net.minecraft.server.level.ServerLevel level, String sourceId, int x, int z) {
        if (!level.hasChunk(x >> 4, z >> 4)) return 0;
        var byBiome = habitatByBiome(level);
        if (byBiome == null) return 0;
        // No habitat data for this source (terrain family in a flat world,
        // structure-only): neutral, never ordered away from.
        if (byBiome.values().stream().noneMatch(ids -> ids.contains(sourceId))) return 0;
        int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        String biomeId = level.getBiome(new BlockPos(x, y, z)).unwrapKey()
                .map(k -> k.location().toString()).orElse("unknown");
        var present = byBiome.get(biomeId);
        if (present == null) return 0;
        return present.contains(sourceId) ? 1 : -1;
    }

    /** Fraction of this dimension's biomes that are the source's habitat,
     *  or -1 when habitat data cannot say (no biome data, or a terrain
     *  family with no surface-rule habitat here). Rarity pricing and the
     *  ring budget derive from this one fact. */
    static double habitatFraction(net.minecraft.server.level.ServerLevel level, String sourceId) {
        var byBiome = habitatByBiome(level);
        if (byBiome == null || byBiome.isEmpty()) return -1;
        long in = byBiome.values().stream().filter(ids -> ids.contains(sourceId)).count();
        if (in == 0 && terrainHere(level, sourceId)) return -1;
        return (double) in / byBiome.size();
    }

    /**
     * Collect block/entity ids named anywhere in a worldgen config object
     * graph (ore targets, tree/patch state providers, structure spawn
     * overrides). Reflection by field type, never by name, so production
     * mappings and modded config types work the same.
     */
    private static void collectHabitat(Object o, java.util.Set<String> present, int depth, java.util.Set<Object> seen) {
        if (o == null || depth > 12 || !seen.add(o)) return;
        if (o instanceof BlockState state) {
            present.add(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString()); return;
        }
        if (o instanceof Block block) { present.add(BuiltInRegistries.BLOCK.getKey(block).toString()); return; }
        if (o instanceof EntityType<?> type) {
            present.add(BuiltInRegistries.ENTITY_TYPE.getKey(type).toString()); return;
        }
        // StructureSpawnOverride stores WeightedRandomList<SpawnerData> where SpawnerData
        // lives in net.minecraft.world.level.biome (skipped below to keep Holder<Biome> from
        // pulling whole biome spawn tables into a structure). Unwrap SpawnerData directly.
        if (o instanceof net.minecraft.world.level.biome.MobSpawnSettings.SpawnerData sp) {
            collectHabitat(sp.type, present, depth + 1, seen); return;
        }
        if (o instanceof java.util.Collection<?> c) { for (var e : c) collectHabitat(e, present, depth + 1, seen); return; }
        if (o instanceof java.util.Map<?, ?> m) {
            for (var e : m.entrySet()) { collectHabitat(e.getKey(), present, depth + 1, seen); collectHabitat(e.getValue(), present, depth + 1, seen); }
            return;
        }
        if (o instanceof java.util.Optional<?> opt) { opt.ifPresent(v -> collectHabitat(v, present, depth + 1, seen)); return; }
        // Nested placed features sit behind Holders (patch_sugar_cane ->
        // sugar_cane): without traversing them habitat derivation missed
        // every patch feature and blocked waterside search (run 51569232855).
        if (o instanceof net.minecraft.core.Holder<?> h) { collectHabitat(h.value(), present, depth + 1, seen); return; }
        if (o.getClass().isArray()) {
            int n = java.lang.reflect.Array.getLength(o);
            for (int i = 0; i < n; i++) collectHabitat(java.lang.reflect.Array.get(o, i), present, depth + 1, seen);
            return;
        }
        String pkg = o.getClass().getPackageName();
        if (!pkg.startsWith("net.minecraft.world.level.levelgen") && !pkg.startsWith("net.minecraft.util")
                && !pkg.startsWith("com.mojang")) return;
        for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass())
            for (var field : c.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) continue;
                try {
                    field.setAccessible(true);
                    collectHabitat(field.get(o), present, depth + 1, seen);
                } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                } catch (RuntimeException e) {
                    logUnexpectedOnce("collectHabitat", e);
                }
            }
    }

    /** Whether any biome in this dimension generates {@code blockId} as an ore feature.
     *  Nether gold ore in the overworld (and vice versa) can never be prospected here,
     *  however long the branch mine runs (issue #68 netherite outcome). */
    static boolean generatesInDimension(net.minecraft.server.level.ServerLevel level, String blockId) {
        String key = level.dimension().location() + "|" + blockId;
        Boolean cached = GENERATED_HERE.get(key);
        if (cached != null) return cached;
        boolean found = false;
        try {
            var block = BuiltInRegistries.BLOCK.get(Compat.id(blockId));
            // Bulk terrain is not an ore feature: stone/dirt/sand/gravel generate
            // as terrain, so the ore-feature scan below always said "does not
            // generate here" and every out-of-bound stone gather failed instantly
            // in a replan loop x14346 (build run 51181141062). Answer by terrain
            // family vs dimension instead.
            var state = block.defaultBlockState();
            String dim = level.dimension().location().toString();
            if (state.is(BlockTags.BASE_STONE_OVERWORLD)) return dim.equals("minecraft:overworld");
            if (state.is(BlockTags.BASE_STONE_NETHER)) return dim.equals("minecraft:the_nether");
            if (state.is(BlockTags.DIRT) || state.is(BlockTags.SAND)
                    || state.is(net.minecraft.world.level.block.Blocks.GRAVEL)) return !dim.equals("minecraft:the_end");
            for (var biome : level.getChunkSource().getGenerator().getBiomeSource().possibleBiomes()) {
                for (var step : biome.value().getGenerationSettings().features())
                    for (var placed : step)
                        if (placed.value().feature().value().config()
                                instanceof net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration ore)
                            for (var target : ore.targetStates)
                                if (target.state.getBlock() == block) { found = true; break; }
                if (found) break;
            }
        } catch (RuntimeException e) {
            LOG.debug("dimension generation check unavailable for {}: {}", blockId, e.toString());
            return true; // unknown: prospecting as before, bounded by the work area
        }
        GENERATED_HERE.put(key, found);
        return found;
    }


    private static final Map<Block, String> SEED_ITEMS = new HashMap<>();

    /** The item that plants {@code crop} (wheat_seeds, carrot, potato...), or null. */
    static String seedItemFor(Block crop) {
        return SEED_ITEMS.computeIfAbsent(crop, c -> {
            for (var item : BuiltInRegistries.ITEM)
                if (Block.byItem(item) == c) return BuiltInRegistries.ITEM.getKey(item).toString();
            return null;
        });
    }

    private static void loadBlockSources(MinecraftServer server) {
        ServerLevel level = server.overworld();
        Set<String> generatedOres = generatedOreBlocks(server);
        BlockPos origin = level.getSharedSpawnPos();
        for (Block block : BuiltInRegistries.BLOCK) {
            try {
                String blockId = BuiltInRegistries.BLOCK.getKey(block).toString();
                // Per item: {best yield, tool variant that gave it, hand yield}.
                // Tool-gated drops (snow layer/shovel, cobweb/shears) and
                // state-gated drops (tall grass upper half) are derived by
                // sampling variants, not by naming blocks.
                Map<String, double[]> totals = new HashMap<>();
                BlockState sample = null;
                List<BlockState> states;
                try { states = statesToSample(block); }
                catch (RuntimeException e) { SAMPLING_NOTES.add(blockId + " variants: " + e); states = List.of(block.defaultBlockState()); }
                for (BlockState state : states) {
                  try {
                    float hardness = state.getDestroySpeed(level, origin);
                    if (hardness < 0 || state.isAir()) continue;
                    sample = state;
                    var variants = new ArrayList<ItemStack>();
                    variants.add(ItemStack.EMPTY);
                    // Tool variants only where hand sampling cannot tell the
                    // story: nothing drops by hand, or a correct tool is required.
                    boolean handDrops = false;
                    for (int v = 0; v < variants.size(); v++) {
                        if (v > 0 && handDrops && !state.requiresCorrectToolForDrops()) break;
                        Map<String, Integer> sums = new HashMap<>();
                        for (int i = 0; i < SAMPLES; i++)
                            for (ItemStack drop : Block.getDrops(state, level, origin, null, Platform.fakePlayer(level, null), variants.get(v)))
                                if (!drop.isEmpty()) sums.merge(id(drop), drop.getCount(), Integer::sum);
                        if (v == 0) {
                            handDrops = !sums.isEmpty();
                            String kind = toolFor(state).split(":")[0];
                            String toolItem = kind.equals("any") ? "minecraft:diamond_pickaxe" : "minecraft:diamond_" + kind;
                            variants.add(new ItemStack(BuiltInRegistries.ITEM.get(Compat.id(toolItem))));
                            variants.add(new ItemStack(BuiltInRegistries.ITEM.get(Compat.id("minecraft:shears"))));
                        }
                        int variant = v;
                        sums.forEach((item, sum) -> {
                            double y = sum / (double) SAMPLES;
                            var t = totals.computeIfAbsent(item, x -> new double[3]);
                            if (variant == 0) t[2] = Math.max(t[2], y);
                            if (y > t[0]) { t[0] = y; t[1] = variant; }
                        });
                    }
                  } catch (RuntimeException e) {
                    SAMPLING_NOTES.add(blockId + " state " + state + ": " + e);
                  }
                }
                if (totals.isEmpty() && GENERATED_BLOCKS.contains(blockId)) SAMPLING_NOTES.add(blockId + " generated but no sampled drops states=" + states);
                if (totals.isEmpty()) lootTableFallback(server, blockId, totals);
                if (sample == null) continue;
                String tool = sample.requiresCorrectToolForDrops() ? toolFor(sample) : null;
                // Dig derivation: an item only a tool yields (leaves via shears,
                // cobweb via shears/sword) is invisible to empty-hand sampling.
                // Sample each registered tool kind's best representative; an item
                // a kind yields materially better than the hand becomes a source
                // requiring that kind, so the planner obtains the tool first.
                Map<String, String> toolForItem = new HashMap<>();
                for (String kind : List.of("pickaxe", "axe", "shovel", "hoe", "sword", "shears")) {
                    var reps = TOOLS.acceptable(kind);
                    if (reps.isEmpty()) continue;
                    ItemStack rep = new ItemStack(BuiltInRegistries.ITEM.get(Compat.id(reps.get(reps.size() - 1))));
                    Map<String, Double> toolTotals = new HashMap<>();
                    int toolSamples = 16;
                    try {
                        for (int i = 0; i < toolSamples; i++)
                            for (ItemStack drop : Block.getDrops(sample, level, origin, null, null, rep))
                                if (!drop.isEmpty()) toolTotals.merge(id(drop), (double) drop.getCount(), Double::sum);
                    } catch (RuntimeException ex) {
                        continue; // a modded loot table that assumes a breaker: hand sampling already ran
                    }
                    for (var te : toolTotals.entrySet()) {
                        double toolYield = te.getValue() / toolSamples;
                        // totals hold per-sample yield (lane D), not raw sums.
                        double handYield = totals.getOrDefault(te.getKey(), new double[3])[2];
                        // A tool is required only for an item the hand never yields.
                        // Flint from gravel drops by hand about 10% of the time; 16 tool
                        // samples can beat that noisy hand yield and stamp tool=axe:wood,
                        // so the plan crafts an axe instead of digging gravel with the shovel.
                        if (handYield <= 0.001 && toolYield > handYield + 0.05 && toolYield >= MIN_YIELD) {
                            var t = totals.computeIfAbsent(te.getKey(), x -> new double[3]);
                            if (toolYield > t[0]) { t[0] = toolYield; t[1] = 1; }
                            toolForItem.put(te.getKey(),
                                    tool != null && tool.startsWith(kind + ":") ? tool : kind + ":wood");
                        }
                    }
                }
                // Bulk worldgen material (gravel/dirt/sand/base stone) is prospectable
                // too: the body branch-digs for it when none is in sight, so the source
                // must say so or planner equipment-adequacy never ensures the pickaxe
                // that search method needs (segment run 51159226906, gravel by hand).
                // Sand/dirt are surface bulk: classifying them prospectable
                // branch-mined underground where they do not generate
                // (finale glass, run 51483212093). Gravel/base stone do
                // generate underground and stay prospectable.
                boolean bulk = sample.is(BlockTags.BASE_STONE_OVERWORLD) || sample.is(BlockTags.BASE_STONE_NETHER)
                        || sample.is(net.minecraft.world.level.block.Blocks.GRAVEL);
                boolean surfaceBulk = sample.is(BlockTags.DIRT) || sample.is(BlockTags.SAND);
                boolean prospectable = !blockId.equals("minecraft:coal_ore") && !blockId.equals("minecraft:deepslate_coal_ore")
                        && (generatedOres.contains(blockId) || isWorldgenMaterial(sample) && isOreBlock(sample)
                        || ADAPTERS.oreLevel(blockId).isPresent() || bulk);
                // A planted crop is somebody's field, not something to count on finding: making the item from what's held beats it.
                double cost = 1.0 + sample.getDestroySpeed(level, origin) + (block instanceof net.minecraft.world.level.block.CropBlock ? 15 : 0);
                Set<String> grown = new HashSet<>();
                for (var e : totals.entrySet()) {
                    String item = e.getKey();
                    double yield = e.getValue()[0];
                    if (yield < MIN_YIELD && !prospectable) continue; // a rare generated ore is still a route: dig to its level
                    if (prospectable) yield = Math.max(yield, MIN_YIELD);
                    // A placed form dropping its own item (piston, furnace, redstone wire) isn't a way to obtain it.
                    // The block's own placed-item form (piston, furnace, redstone wire) isn't a way to obtain that item.
                    // Compared by placed item, not block id: the wheat crop block and wheat item share an id but aren't the same thing.
                    boolean selfDrop = BuiltInRegistries.ITEM.getKey(block.asItem()).toString().equals(item);
                    // Worldgen/structure materials are exempt however many recipes (mod conversions included) also produce them.
                    boolean natural = ADAPTERS.isNaturalBlock(blockId) || isWorldgenMaterial(sample);
                    boolean structureOnly = !natural && STRUCTURE_BLOCKS.contains(blockId);
                    // Cast blocks (obsidian) are manufactured by fluid contact. A mod recipe whose
                    // output is a vanilla item is registered even when that mod is absent, and that
                    // recipe must not erase the cast source (cast 3 obsidian: sources=[]).
                    var castReq = ADAPTERS.castRequires(blockId);
                    if (castReq == null && selfDrop && !prospectable && !natural && !structureOnly && !KNOWLEDGE.recipesFor(item).isEmpty()) continue;
                    // Breaking a crafted block back down (hay bale -> wheat, bookshelf -> book) is dismantling
                    // somebody's placed block, not a way to obtain the item: it made the planner wander off
                    // looking for hay bales instead of harvesting the ripe field in front of it.
                    String blockItem = BuiltInRegistries.ITEM.getKey(block.asItem()).toString();
                    // A block with no item form dropping a craftable item is a placed form too (a potted
                    // pure daisy): gathering it is dismantling, and it outbid the petal apothecary.
                    boolean placedForm = !KNOWLEDGE.recipesFor(blockItem).isEmpty()
                            || blockItem.equals("minecraft:air") && !KNOWLEDGE.recipesFor(item).isEmpty()
                            // A potted plant is placed decoration, whatever it drops: bamboo has no
                            // recipe, so potted_bamboo slipped through and outbid crafting sticks
                            // from logs once log sources were excluded (run 50650680575).
                            || blockId.contains(":potted_");
                    if (castReq == null && !prospectable && !natural && !structureOnly && placedForm) continue;
                    // Incidental loot (stick from leaves/dead bush, string from
                    // cobweb) is not excluded: sampled yield + rarity prior
                    // price it against crafting/hunting, and a seen source
                    // stays gatherable. The id table that deleted these
                    // sources is gone (lane D checkpoint).
                    // Find component owns the route decision; platform derives
                    // facts only (no item-id checks): waterside from block
                    // behaviour class, cast from adapter declaration, natural
                    // from worldgen/adapter data.
                    var route = dev.playertwo.core.plan.SearchDerivation.derive(
                            new dev.playertwo.core.plan.SearchDerivation.Facts(prospectable,
                                    block instanceof net.minecraft.world.level.block.SugarCaneBlock,
                                    castReq != null, placedForm, natural, structureOnly));
                    Source.Search search = route.search();
                    // Drop exists only with a tool variant: declare that tool
                    // (correct kind, or shears) so the planner ensures it.
                    String itemTool = toolForItem.getOrDefault(item, tool);
                    if (itemTool == null && e.getValue()[2] < MIN_YIELD && e.getValue()[1] > 0)
                        itemTool = e.getValue()[1] == 2 ? "shears:wood" : toolFor(sample);
                    KNOWLEDGE.addSource(item, new Source(Source.Kind.BLOCK, blockId, yield, cost, itemTool, prospectable, null, search,
                            castReq != null ? castReq : java.util.List.of()));
                    // Quantified production: the same crop as a GROW source (plant seed,
                    // wait, harvest) so "get 5 wheat" on a bare plot is plannable, priced
                    // after chest fetch and ripe harvest, instead of a vague farm order.
                    if (grows(block)) {
                        String seed = block instanceof net.minecraft.world.level.block.CropBlock
                                ? seedItemFor(block)
                                : BuiltInRegistries.ITEM.getKey(block.asItem()).toString();
                        // Ripe yield, not an average over growth ages: wheat yields 1
                        // per plant at harvest. Averaging priced grow at 12/wheat and
                        // unseen hay search won (audit 3 run 51443388421).
                        if (seed != null) KNOWLEDGE.addSource(item,
                                new Source(Source.Kind.GROW, blockId, Math.max(yield, 1.0), 6.0, seed));
                    }
                    if (prospectable) PROSPECTABLE_IDS.add(blockId);
                    // Dismantling only: a worldgen material with a recipe (gravel from
                    // flint, clay, melon) is generated in bulk, so unseen it must still
                    // be plannable at exploring cost -- seenOnly made unseen gravel
                    // infinite-cost and "get 2 flint" plan-failed standing in place
                    // with a patch 35 blocks east (arena run 51269561219).
                    // Seen-only even when the world generates it in structures: hay_block
                    // is natural (village) yet unseen it must never be searched for when
                    // seeds/hoe/plot make growing deterministic (docs/planner-and-stability-spec.md).
                    // Bulk worldgen material above stays searchable/prospectable.
                    if (placedForm && !prospectable && !isWorldgenMaterial(sample)) SEEN.seenOnly(blockId);
                    if (grows(block)) SEEN.grows(blockId);
                }
            } catch (Exception ex) {
                SAMPLING_NOTES.add(block + ": " + ex);
            }
        }
    }


    /** Data-declared drops when sampling sees none (double plants):
     *  parse the block loot table's item entries with chance/tool
     *  conditions into the same totals shape sampling produces. */
    private static void lootTableFallback(net.minecraft.server.MinecraftServer server, String blockId, Map<String, double[]> totals) {
        try {
            var id = Compat.id(blockId);
            var res = server.getResourceManager().getResource(
                    Compat.id(id.getNamespace() + ":loot_table/blocks/" + id.getPath() + ".json"));
            if (res.isEmpty()) return;
            try (var in = res.get().open()) {
                var root = com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
                collectLootEntries(root, 1.0, false, totals);
            }
        } catch (Exception e) {
            SAMPLING_NOTES.add(blockId + " loot-table fallback: " + e);
        }
    }

    private static void collectLootEntries(com.google.gson.JsonElement el, double chance, boolean shearsOnly, Map<String, double[]> totals) {
        if (el.isJsonArray()) { for (var c : el.getAsJsonArray()) collectLootEntries(c, chance, shearsOnly, totals); return; }
        if (!el.isJsonObject()) return;
        var obj = el.getAsJsonObject();
        if (obj.has("conditions"))
            for (var c : obj.getAsJsonArray("conditions")) {
                if (!c.isJsonObject()) continue;
                var cond = c.getAsJsonObject();
                String type = cond.has("condition") ? cond.get("condition").getAsString() : "";
                if (type.endsWith("random_chance") && cond.has("chance")) chance *= cond.get("chance").getAsDouble();
                if (type.endsWith("random_chance_with_enchanted_bonus") && cond.has("unenchanted_chance"))
                    chance *= cond.get("unenchanted_chance").getAsDouble();
                if (type.endsWith("match_tool") && cond.toString().contains("shears")) shearsOnly = true;
                if (type.endsWith("inverted") && cond.toString().contains("shears")) shearsOnly = false;
                if (type.endsWith("match_tool") && cond.toString().contains("silk_touch")) chance = 0; // silk-only: not planner-representable
            }
        String type = obj.has("type") ? obj.get("type").getAsString() : "";
        if (type.endsWith(":item") && obj.has("name") && chance > 0) {
            double count = 1.0;
            if (obj.has("functions"))
                for (var f : obj.getAsJsonArray("functions"))
                    if (f.isJsonObject() && f.getAsJsonObject().has("count")) {
                        var n = f.getAsJsonObject().get("count");
                        count = n.isJsonPrimitive() ? n.getAsDouble()
                                : (n.getAsJsonObject().get("min").getAsDouble() + n.getAsJsonObject().get("max").getAsDouble()) / 2;
                    }
            double y = chance * count;
            var t = totals.computeIfAbsent(obj.get("name").getAsString(), x -> new double[3]);
            if (!shearsOnly) t[2] = Math.max(t[2], y);
            if (y > t[0]) { t[0] = y; t[1] = shearsOnly ? 2 : 0; }
        }
        for (var e : obj.entrySet())
            if (!e.getKey().equals("conditions")) collectLootEntries(e.getValue(), chance, shearsOnly, totals);
    }

    private static final net.minecraft.tags.TagKey<Block> ORES = net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.BLOCK, Compat.id("c:ores"));

    static boolean isOreBlock(BlockState s) {
        return s.is(BlockTags.COAL_ORES) || s.is(BlockTags.IRON_ORES) || s.is(BlockTags.COPPER_ORES) || s.is(BlockTags.GOLD_ORES)
                || s.is(BlockTags.DIAMOND_ORES) || s.is(BlockTags.REDSTONE_ORES) || s.is(BlockTags.LAPIS_ORES) || s.is(BlockTags.EMERALD_ORES)
                || s.is(ORES);
    }

    public static boolean isWorldgenMaterial(BlockState s) {
        return s.is(BlockTags.LOGS) || s.is(BlockTags.LEAVES) || s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(BlockTags.BASE_STONE_NETHER)
                || s.is(BlockTags.DIRT) || s.is(BlockTags.SAND) || s.is(BlockTags.ICE) || s.is(BlockTags.SNOW) || s.is(BlockTags.TERRACOTTA)
                || s.is(BlockTags.FLOWERS) || s.is(BlockTags.CROPS) || s.is(BlockTags.COAL_ORES) || s.is(BlockTags.IRON_ORES) || s.is(BlockTags.COPPER_ORES)
                || s.is(BlockTags.GOLD_ORES) || s.is(BlockTags.DIAMOND_ORES) || s.is(BlockTags.REDSTONE_ORES) || s.is(BlockTags.LAPIS_ORES)
                || s.is(BlockTags.EMERALD_ORES) || s.is(ORES)
                || GENERATED_BLOCKS.contains(BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString());
    }

    /** Crops and the like: worth something only once grown. (Cane and cactus are takeable at any age.) */
    public static boolean grows(Block block) {
        return age(block.defaultBlockState()) != null
                && (block instanceof net.minecraft.world.level.block.BonemealableBlock
                || block instanceof net.minecraft.world.level.block.BushBlock
                || block instanceof net.minecraft.world.level.block.CocoaBlock);
    }

    public static boolean ripe(BlockState s) {
        if (s.getBlock() instanceof net.minecraft.world.level.block.CropBlock crop) return crop.isMaxAge(s);
        var age = age(s);
        return age == null || s.getValue(age).equals(Collections.max(age.getPossibleValues()));
    }

    static int ageValue(BlockState s) { var a = age(s); return a == null ? -1 : s.getValue(a); }

    private static net.minecraft.world.level.block.state.properties.IntegerProperty age(BlockState s) {
        for (var p : s.getProperties())
            if (p instanceof net.minecraft.world.level.block.state.properties.IntegerProperty ip && ip.getName().equals("age")) return ip;
        return null;
    }

    /** Default state plus loot-relevant variants: fully grown age, upper
     *  half (tall grass seeds), max layers/honey. Property-driven, so
     *  modded crops/layers derive the same way. */
    private static List<BlockState> statesToSample(Block block) {
        BlockState def = block.defaultBlockState();
        List<BlockState> out = new ArrayList<>(List.of(def));
        for (var p : def.getProperties()) {
            if (p instanceof net.minecraft.world.level.block.state.properties.IntegerProperty ip
                    && (ip.getName().equals("age") || ip.getName().equals("layers") || ip.getName().equals("honey_level"))) {
                int max = Collections.max(ip.getPossibleValues());
                if (max != def.getValue(ip)) out.add(def.setValue(ip, max));
            } else if (p.getName().equals("half")) {
                for (var v : p.getPossibleValues())
                    if (v instanceof net.minecraft.util.StringRepresentable sr && sr.getSerializedName().equals("upper") && !def.getValue(p).equals(v))
                        out.add(setValueUnchecked(def, p, v));
            }
        }
        return out;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BlockState setValueUnchecked(BlockState state,
            net.minecraft.world.level.block.state.properties.Property property, Comparable value) {
        return state.setValue(property, value);
    }

    /** Expected loot per kill, sampled from each mob's own loot table so modded mobs work. */
    private static void loadMobSources(MinecraftServer server) {
        ServerLevel level = server.overworld();
        Vec3 origin = Vec3.atCenterOf(level.getSharedSpawnPos());
        int mobs = 0;
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            // Wither drops the nether star and is sampled like any other mob.
            // Only the player and the dragon (separate fight controller) stay unsampled.
            if (type == EntityType.PLAYER || type == EntityType.ENDER_DRAGON || !type.canSummon()) continue;
            try {
                var entity = type.create(level);
                if (!(entity instanceof LivingEntity living)) continue;
                Map<String, Integer> totals = new HashMap<>();
                int samples = 24;
                // Sampled as a player kill: the companion fights as another player, and some drops
                // (blaze rods) only exist for one — sampling without a killer hides those sources.
                var killer = Platform.fakePlayer(level, null);
                for (int i = 0; i < samples; i++)
                    for (ItemStack drop : Compat.mobLoot(server, level, living, origin, killer)) if (!drop.isEmpty()) totals.merge(id(drop), drop.getCount(), Integer::sum);
                // The wither's nether star is a custom death drop, not a loot-table roll,
                // so table sampling never records it and the planner reports no way to get one.
                if (type == EntityType.WITHER) totals.merge("minecraft:nether_star", samples, Integer::sum);
                String typeId = BuiltInRegistries.ENTITY_TYPE.getKey(type).toString();
                double cost = 6.0 + living.getMaxHealth() * 0.3;
                // Equipment adequacy declared from the mob's own traits, like a block's
                // tool requirement: any kill wants a sword rather than fists, a hostile
                // wants stone tier, and a dangerous mob (hard-hitting or very tough:
                // enderman/blaze tier) wants an iron sword and a full iron armour set
                // ensured by the planner before the hunt starts.
                boolean hostile = living instanceof net.minecraft.world.entity.monster.Enemy;
                // Passive mobs have no attack_damage attribute at all:
                // getAttributeValue throws and the whole mob's loot sources
                // were skipped (cow leather/beef, chicken, pig, sheep —
                // arena 51535438621). Absent attribute means damage 0.
                var dmgAttr = living.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE);
                double dmg = dmgAttr == null ? 0.0 : dmgAttr.getValue();
                boolean dangerous = hostile && (dmg >= 6.0 || living.getMaxHealth() >= 40.0);
                String weapon = dangerous ? "weapon:iron" : hostile ? "weapon:stone" : "weapon:wood";
                String armour = dangerous ? "armour:iron" : null;
                // Ranch food is derived once, isolated: a failure here must
                // never abort the mob's remaining loot sources (cow leather
                // vanished while beef survived, arena 51533895516).
                String ranchFood = null;
                if (entity instanceof net.minecraft.world.entity.animal.Animal animal) {
                    try { ranchFood = breedingFood(animal); }
                    catch (RuntimeException ex) { LOG.debug("No ranch food for {}: {}", typeId, ex.toString()); }
                }
                for (var e : totals.entrySet()) {
                    double yield = e.getValue() / (double) samples;
                    // Incidental mob loot (witch stick, wither-skeleton coal,
                    // skeleton arrow, golem ingot, mooshroom beef) is not
                    // excluded: sampled yield, danger cost and the habitat
                    // rarity prior price it against mining/crafting/common
                    // habitat, and a seen mob stays huntable. The id table
                    // that deleted these sources is gone (lane D checkpoint).
                    if (yield >= MIN_YIELD)
                        KNOWLEDGE.addSource(e.getKey(), new Source(Source.Kind.MOB, typeId, yield, cost, weapon, false, armour));
                        // A breedable animal is a ranch, not just prey: feathers/beef/wool come
                        // from breeding with its food and butchering the surplus, cheaper than
                        // hunting the wild ones out (arrow/beef segment stalls, runs 50753140740+).
                        if (ranchFood != null && yield >= MIN_YIELD)
                            KNOWLEDGE.addSource(e.getKey(),
                                    new Source(Source.Kind.RANCH, typeId, yield, cost * 2.0, ranchFood)); // breed+grow+butcher costs more than a hunt; known-herd POI factor is what makes ranch win
                }
                mobs++;
            } catch (Exception ex) {
                LOG.info("Skipped mob {}: {}", type, ex.toString());
            }
        }
        LOG.debug("Sampled loot for {} mob types", mobs);
    }

    /**
     * Gather-by-interaction sources derived by sampling the real interaction:
     * a fake player uses container/shear tools on a sampled entity and the
     * output (held item change or drops) becomes the source. Milk, shearing
     * and stew are discovered, not declared per species; modded entities
     * with right-click behaviour work the same. Hive blocks derive from
     * block class: bottle/shears on a full hive.
     */
    private static void loadInteractSources(MinecraftServer server) {
        ServerLevel level = server.overworld();
        Vec3 origin = Vec3.atCenterOf(level.getSharedSpawnPos());
        String[] tools = {"minecraft:bucket", "minecraft:glass_bottle", "minecraft:shears", "minecraft:bowl"};
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            if (type == EntityType.PLAYER || !type.canSummon()) continue;
            for (String toolId : tools) {
                try {
                    var entity = type.create(level);
                    if (!(entity instanceof LivingEntity living)) continue;
                    if (living instanceof net.minecraft.world.entity.Shearable sh && !sh.readyForShearing()) continue;
                    living.setPos(origin.x, origin.y, origin.z);
                    var fake = Platform.fakePlayer(level, null);
                    fake.setPos(origin.x, origin.y, origin.z);
                    fake.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND,
                            new ItemStack(BuiltInRegistries.ITEM.get(Compat.id(toolId))));
                    var result = living.interact(fake, net.minecraft.world.InteractionHand.MAIN_HAND);
                    if (!result.consumesAction()) continue;
                    String typeId = BuiltInRegistries.ENTITY_TYPE.getKey(type).toString();
                    ItemStack held = fake.getItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND);
                    // Tool-consumed sampled from the real interaction: hand
                    // still holds the tool (shears) = retained equipment;
                    // hand holds something else (milk bucket) = transformed.
                    boolean toolConsumed = held.isEmpty() || !id(held).equals(toolId);
                    if (!held.isEmpty() && !id(held).equals(toolId))
                        KNOWLEDGE.addSource(id(held), new Source(Source.Kind.INTERACT, typeId,
                                held.getCount(), 4.0, toolId, false, null, Source.Search.SURFACE).withToolConsumed(toolConsumed));
                    for (var drop : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                            new net.minecraft.world.phys.AABB(origin, origin).inflate(4))) {
                        KNOWLEDGE.addSource(id(drop.getItem()), new Source(Source.Kind.INTERACT, typeId,
                                drop.getItem().getCount(), 4.0, toolId, false, null, Source.Search.SURFACE).withToolConsumed(toolConsumed));
                        drop.discard();
                    }
                } catch (Exception ex) {
                    LOG.debug("Interact sample skipped {} {}: {}", type, toolId, ex.toString());
                }
            }
        }
        for (Block block : BuiltInRegistries.BLOCK) {
            if (!(block instanceof net.minecraft.world.level.block.BeehiveBlock)) continue;
            String blockId = BuiltInRegistries.BLOCK.getKey(block).toString();
            // Bottle transforms (consumed); shears are damageable retained
            // equipment, the same fact entity sampling observes in hand.
            KNOWLEDGE.addSource("minecraft:honey_bottle", new Source(Source.Kind.INTERACT, blockId,
                    1.0, 4.0, "minecraft:glass_bottle", false, null, Source.Search.SURFACE));
            KNOWLEDGE.addSource("minecraft:honeycomb", new Source(Source.Kind.INTERACT, blockId,
                    3.0, 4.0, "minecraft:shears", false, null, Source.Search.SURFACE).withToolConsumed(false));
        }
    }

    /** Cheapest breeding food the animal accepts, seeds/wheat/carrots before anything fancy. */
    private static String breedingFood(net.minecraft.world.entity.animal.Animal animal) {
        String best = null;
        for (Item item : BuiltInRegistries.ITEM) {
            if (!animal.isFood(new ItemStack(item))) continue;
            String id = BuiltInRegistries.ITEM.getKey(item).toString();
            if (id.endsWith("_seeds") || id.equals("minecraft:wheat") || id.equals("minecraft:carrot")) return id;
            if (best == null) best = id;
        }
        return best;
    }

    /** Unseen price from habitat rarity for every source kind: fraction of
     *  biomes (best dimension) that are its habitat, derived from spawn
     *  settings, placed features, carvers, structure overrides and surface
     *  rules. Replaces the tag/red-sand prior table: red sand prices by
     *  badlands surface-rule share, mooshroom by mushroom-field share,
     *  jungle log by jungle share. Unknown habitat keeps flat defaults. */
    private static void registerPriors(MinecraftServer server) {
        Map<String, Double> fractions = new HashMap<>();
        for (var level : server.getAllLevels()) {
            var byBiome = habitatByBiome(level);
            if (byBiome == null || byBiome.isEmpty()) continue;
            Map<String, Integer> counts = new HashMap<>();
            byBiome.values().forEach(ids -> ids.forEach(id -> counts.merge(id, 1, Integer::sum)));
            counts.forEach((id, n) -> fractions.merge(id, (double) n / byBiome.size(), Math::max));
        }
        int priced = 0;
        var rare = new ArrayList<String>();
        for (String id : KNOWLEDGE.allSources().stream().map(Source::id).distinct().toList()) {
            Double fraction = fractions.get(id);
            if (fraction == null) continue; // unknown habitat: flat unseen default
            // Underground ores only appear on exposed stone/cliffs rather than flat grassland:
            // scale their biome fraction by an exposure factor so unseen coal_ore does not
            // outrank seen forest trees for charcoal/torches.
            Block blk = BuiltInRegistries.BLOCK.get(Compat.id(id));
            double effectiveFraction = blk != net.minecraft.world.level.block.Blocks.AIR && isOreBlock(blk.defaultBlockState())
                    ? fraction * 0.25 : fraction;
            SEEN.prior(id, dev.playertwo.core.plan.HabitatRarity.prior(effectiveFraction));
            priced++;
            if (fraction < 0.05 && rare.size() < 24) rare.add(id + "=" + String.format("%.3f", fraction));
        }
        LOG.info("Habitat rarity priors for {} sources; rarest {}", priced, rare);
        KNOWLEDGE.sourcesByItem().forEach((item, sources) -> {
            if (item.endsWith("_seeds")) LOG.info("Seed sources {}: {}", item, sources);
        });
    }

    /** Modded pickaxes/axes/etc. count toward tool requirements by their durability tier. */
    private static void registerTools() {
        for (Item item : BuiltInRegistries.ITEM) {
            if (item instanceof ArmorItem armourItem) {
                String slot = switch (armourItem.getEquipmentSlot()) {
                    case HEAD -> "helmet"; case CHEST -> "chestplate";
                    case LEGS -> "leggings"; case FEET -> "boots"; default -> null;
                };
                if (slot == null) continue;
                String id = BuiltInRegistries.ITEM.getKey(item).toString();
                int tier = id.contains("netherite") ? 4 : id.contains("diamond") ? 3
                        : id.contains("iron") ? 2 : id.contains("chainmail") || id.contains("golden") || id.contains("gold") ? 1
                        : id.contains("leather") ? 0
                        : armourItem.getDefense() >= 6 ? 3 : armourItem.getDefense() >= 4 ? 2 : armourItem.getDefense() >= 2 ? 1 : 0;
                TOOLS.register(slot, tier, id);
                continue;
            }
            if (item instanceof ShearsItem) {
                TOOLS.register("shears", 0, BuiltInRegistries.ITEM.getKey(item).toString());
                continue;
            }
            String kind = item instanceof PickaxeItem ? "pickaxe" : item instanceof AxeItem ? "axe" : item instanceof ShovelItem ? "shovel"
                    : item instanceof HoeItem ? "hoe" : item instanceof SwordItem ? "sword" : null;
            if (kind == null || !(item instanceof TieredItem t)) continue;
            int uses = t.getTier().getUses();
            int tier = uses < 100 ? 0 : uses < 200 ? 1 : uses < 800 ? 2 : uses < 1800 ? 3 : 4;
            TOOLS.register(kind, tier, BuiltInRegistries.ITEM.getKey(item).toString());
        }
    }

    private static String toolFor(BlockState s) {
        String kind = s.is(BlockTags.MINEABLE_WITH_PICKAXE) ? "pickaxe" : s.is(BlockTags.MINEABLE_WITH_AXE) ? "axe"
                : s.is(BlockTags.MINEABLE_WITH_SHOVEL) ? "shovel" : s.is(BlockTags.MINEABLE_WITH_HOE) ? "hoe" : "any";
        String tier = s.is(BlockTags.NEEDS_DIAMOND_TOOL) ? "diamond" : s.is(BlockTags.NEEDS_IRON_TOOL) ? "iron"
                : s.is(BlockTags.NEEDS_STONE_TOOL) ? "stone" : "wood";
        return kind + ":" + tier;
    }
}
