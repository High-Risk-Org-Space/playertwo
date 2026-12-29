package dev.playertwo.mc;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;

/** Everything that differs in Minecraft 1.21.1 from other versions. A sibling Compat exists per supported version. */
public final class Compat {
    private Compat() {}

    public static ResourceLocation id(String s) { return ResourceLocation.parse(s); }
    public static ResourceLocation id(String ns, String path) { return ResourceLocation.fromNamespaceAndPath(ns, path); }

    public static List<RecipeEntry> recipes(MinecraftServer server) {
        List<RecipeEntry> out = new ArrayList<>();
        for (RecipeHolder<?> h : server.getRecipeManager().getRecipes()) out.add(new RecipeEntry(h.id().toString(), h.value()));
        return out;
    }

    public static ItemStack result(Recipe<?> r, MinecraftServer server) { return r.getResultItem(server.registryAccess()); }

    /** One roll of a mob's death loot. */
    public static List<ItemStack> mobLoot(MinecraftServer server, ServerLevel level, LivingEntity living, Vec3 origin,
                                          net.minecraft.world.entity.player.Player killer) {
        var table = server.reloadableRegistries().getLootTable(living.getLootTable());
        LootParams params = new LootParams.Builder(level)
                .withParameter(LootContextParams.THIS_ENTITY, living)
                .withParameter(LootContextParams.ORIGIN, origin)
                .withParameter(LootContextParams.DAMAGE_SOURCE, level.damageSources().playerAttack(killer))
                .withParameter(LootContextParams.LAST_DAMAGE_PLAYER, killer)
                .create(LootContextParamSets.ENTITY);
        return table.getRandomItems(params);
    }

    /** Hunger points it restores, or 0 if it isn't food. */
    public static int nutrition(ItemStack s) { var f = s.get(net.minecraft.core.component.DataComponents.FOOD); return f == null ? 0 : f.nutrition(); }
    public static float saturation(ItemStack s) { var f = s.get(net.minecraft.core.component.DataComponents.FOOD); return f == null || f.nutrition() == 0 ? 0 : f.saturation() / (2 * f.nutrition()); }
    /** True when eating it can apply a harmful effect, derived from its food data. */
    public static boolean harmfulFood(ItemStack s) {
        var f = s.get(net.minecraft.core.component.DataComponents.FOOD);
        return f != null && f.effects().stream().anyMatch(e -> e.effect().getEffect().value().getCategory() == net.minecraft.world.effect.MobEffectCategory.HARMFUL);
    }


    /**
     * Use-held-item facts derived from the stack's own animation and components:
     * food nutrition/saturation/effects, potion effects, cure (milk-class item),
     * death-save. Vanilla's death protection itself keys off the totem item in
     * this version (no component), so that one game rule is mirrored here in the
     * platform layer; everything else is component/class derivation, no id table
     * in the decision or executor.
     */
    public static dev.playertwo.core.survival.UseHeldItem.Facts useFacts(ItemStack s,
            net.minecraft.world.entity.LivingEntity user) {
        double heal = 0;
        boolean harmful = false;
        for (var e : useEffects(s)) {
            var category = e.getEffect().value().getCategory();
            if (category == net.minecraft.world.effect.MobEffectCategory.HARMFUL) harmful = true;
            if (category == net.minecraft.world.effect.MobEffectCategory.BENEFICIAL
                    && e.getEffect().value().isInstantenous()) heal += 4 << e.getAmplifier();
        }
        return new dev.playertwo.core.survival.UseHeldItem.Facts(
                net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(s.getItem()).toString(),
                s.getUseAnimation().name(), nutrition(s), saturation(s), heal, harmful,
                s.getItem() instanceof net.minecraft.world.item.MilkBucketItem,
                s.is(net.minecraft.world.item.Items.TOTEM_OF_UNDYING), useDuration(s, user));
    }

    private static java.util.List<net.minecraft.world.effect.MobEffectInstance> useEffects(ItemStack s) {
        var out = new java.util.ArrayList<net.minecraft.world.effect.MobEffectInstance>();
        var food = s.get(net.minecraft.core.component.DataComponents.FOOD);
        if (food != null) food.effects().forEach(e -> out.add(e.effect()));
        var potion = s.get(net.minecraft.core.component.DataComponents.POTION_CONTENTS);
        if (potion != null) potion.getAllEffects().forEach(out::add);
        return out;
    }

    public static net.minecraft.world.effect.MobEffectCategory effectCategory(
            net.minecraft.world.effect.MobEffectInstance e) { return e.getEffect().value().getCategory(); }

    /** The same stack as a potion of the named potion id (for /companion give). */
    public static ItemStack withPotion(ItemStack s, String potionId) {
        var potion = net.minecraft.core.registries.BuiltInRegistries.POTION
                .getHolder(id(potionId)).orElse(null);
        if (potion == null) return s;
        s.set(net.minecraft.core.component.DataComponents.POTION_CONTENTS,
                new net.minecraft.world.item.alchemy.PotionContents(potion));
        return s;
    }

    public static net.minecraft.nbt.CompoundTag parseTag(String snbt) throws com.mojang.brigadier.exceptions.CommandSyntaxException { return net.minecraft.nbt.TagParser.parseTag(snbt); }

    /** One catch from open water. */
    public static List<ItemStack> fishingLoot(ServerLevel level, Vec3 at, ItemStack rod) {
        var table = level.getServer().reloadableRegistries().getLootTable(net.minecraft.world.level.storage.loot.BuiltInLootTables.FISHING);
        return table.getRandomItems(new LootParams.Builder(level).withParameter(LootContextParams.ORIGIN, at)
                .withParameter(LootContextParams.TOOL, rod).create(LootContextParamSets.FISHING));
    }

    public static ListTag saveInventory(SimpleContainer c, Entity e) { return c.createTag(e.registryAccess()); }
    /** One string from what a block entity would save. */
    public static String saved(net.minecraft.world.level.block.entity.BlockEntity be) { return be == null ? "none" : be.saveWithoutMetadata(be.getLevel().registryAccess()).toString(); }
    public static String savedTag(net.minecraft.world.level.block.entity.BlockEntity be) { return be == null || be.getLevel() == null ? "" : be.saveWithoutMetadata(be.getLevel().registryAccess()).toString(); }
    public static String savedString(net.minecraft.world.level.block.entity.BlockEntity be, String key) { return be == null ? "" : be.saveWithoutMetadata(be.getLevel().registryAccess()).getString(key); }
/** Put items into one slot of a block entity's saved inventory (handler shapes: an
        "Items" compound, or a plain "Inventory" list), for slots no handler exposes. */
    public static boolean putSaved(net.minecraft.world.level.block.entity.BlockEntity be, String itemId, int count, int slot) {
        if (be == null || be.getLevel() == null) return false;
        var tag = be.saveWithoutMetadata(be.getLevel().registryAccess());
        var entry = new net.minecraft.nbt.CompoundTag();
        entry.putByte("Slot", (byte) slot); entry.putString("id", itemId); entry.putInt("count", count);
        if (tag.contains("Items")) {
            var items = tag.getCompound("Items");
            if (!items.contains("Items")) return false;
            var list = items.getList("Items", net.minecraft.nbt.Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) if (list.getCompound(i).getByte("Slot") == slot) return false;
            list.add(entry); items.put("Items", list); tag.put("Items", items);
        } else if (tag.contains("Inventory")) {
            var list = tag.getList("Inventory", net.minecraft.nbt.Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) if (list.getCompound(i).getByte("Slot") == slot) return false;
            list.add(entry); tag.put("Inventory", list);
        } else return false;
        be.loadWithComponents(tag, be.getLevel().registryAccess()); be.setChanged();
        return true;
    }

    /** Put one item into the last slot of a block entity's saved item handler, for install
        slots no handler exposes (an Ender IO capacitor). False if the shape is not that. */
    public static boolean installSaved(net.minecraft.world.level.block.entity.BlockEntity be, String itemId) {
        if (be == null || be.getLevel() == null) return false;
        var tag = be.saveWithoutMetadata(be.getLevel().registryAccess());
        var items = tag.getCompound("Items");
        if (!items.contains("Size") || !items.contains("Items")) return false;
        int slot = items.getInt("Size") - 1;
        var list = items.getList("Items", net.minecraft.nbt.Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) if (list.getCompound(i).getByte("Slot") == slot) return false;
        var entry = new net.minecraft.nbt.CompoundTag();
        entry.putByte("Slot", (byte) slot); entry.putString("id", itemId); entry.putInt("count", 1);
        list.add(entry); items.put("Items", list); tag.put("Items", items);
        be.loadWithComponents(tag, be.getLevel().registryAccess()); be.setChanged();
        return true;
    }


    public static void loadInventory(SimpleContainer c, ListTag tag, Entity e) { c.fromTag(tag, e.registryAccess()); }
    public static ItemStack named(ItemStack s, Component name) { s.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, name); return s; }
    public static ItemStack modelData(ItemStack s, int n) { s.set(net.minecraft.core.component.DataComponents.CUSTOM_MODEL_DATA, new net.minecraft.world.item.component.CustomModelData(n)); return s; }
    public static boolean sameItem(ItemStack a, ItemStack b) { return ItemStack.isSameItemSameComponents(a, b); }
    public static int useDuration(ItemStack s, net.minecraft.world.entity.LivingEntity user) { return s.getUseDuration(user); }

    /** A blood orb bound to a soul network: the "binding" compound lives in custom data. */
    public static boolean boundOrb(ItemStack s) {
        var data = s.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
        return data != null && data.copyTag().contains("binding", 10);
    }

    /** The stack's custom tag as text, or empty where it has none (an encoded pattern's recipe). */
    public static String tagString(ItemStack s) {
        var data = s.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
        return data == null ? "" : data.copyTag().toString();
    }

    public static ItemStack withTag(ItemStack s, String snbt) {
        try { s.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA,
                net.minecraft.world.item.component.CustomData.of(net.minecraft.nbt.TagParser.parseTag(snbt))); } catch (Exception e) { }
        return s;
    }
    public static ItemStack copyWithCount(ItemStack s, int n) { return s.copyWithCount(n); }
    /** The same stack as a filled container of {@code fluid} (a Tech Reborn cell), for /companion give. */
    public static ItemStack withFluid(ItemStack s, String fluid, MinecraftServer server) {
        try {
            var tag = net.minecraft.nbt.TagParser.parseTag("{id:\"" + net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(s.getItem())
                    + "\",count:" + s.getCount() + ",components:{\"techreborn:fluid\":\"" + fluid + "\"}}");
            return ItemStack.CODEC.parse(server.registryAccess().createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE), tag)
                    .result().orElse(s);
        } catch (Exception e) {
            return s;
        }
    }

/** The enchantment an enchanting-table offer shows as its clue, or null if it shows none. */
    public static String enchantmentClue(ServerLevel level, int clue) {
        return level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT)
                .getHolder(clue).map(h -> h.key().location().toString()).orElse(null);
    }

    /** Enchantments on a stack (a book's stored ones included), id to level. */
    public static java.util.Map<String, Integer> enchantments(ItemStack s) {
        java.util.Map<String, Integer> out = new java.util.TreeMap<>();
        var held = s.get(net.minecraft.core.component.DataComponents.ENCHANTMENTS);
        if (held != null) held.entrySet().forEach(e -> e.getKey().unwrapKey()
                .ifPresent(k -> out.put(k.location().toString(), e.getValue())));
        var stored = s.get(net.minecraft.core.component.DataComponents.STORED_ENCHANTMENTS);
        if (stored != null) stored.entrySet().forEach(e -> e.getKey().unwrapKey()
                .ifPresent(k -> out.put(k.location().toString(), e.getValue())));
        return out;
    }

    /** What a kill is worth in experience points, as the mob itself reckons it. Found by signature, not
     *  name: production jars have Minecraft's names remapped, so a name would only work in dev runs. */
    public static int experienceReward(LivingEntity e, ServerLevel level, Entity killer) {
        try {
            java.lang.reflect.Method best = null;
            for (Class<?> c = e.getClass(); c != null && c != Entity.class; c = c.getSuperclass())
                for (var m : c.getDeclaredMethods()) {
                    if (m.getReturnType() != int.class) continue;
                    boolean shape = m.getParameterCount() == 2 && m.getParameterTypes()[0] == ServerLevel.class
                            && Entity.class.isAssignableFrom(m.getParameterTypes()[1])
                            || m.getParameterCount() == 0 && c != LivingEntity.class && c != Entity.class;
                    if (!shape) continue;
                    if (m.getName().toLowerCase(java.util.Locale.ROOT).contains("xperience")) { best = m; break; }
                    if (best == null && m.getParameterCount() == 2) best = m;
                }
            if (best == null) return 0;
            best.setAccessible(true);
            Object v = best.getParameterCount() == 2 ? best.invoke(e, level, killer) : best.invoke(e);
            return v instanceof Number n ? Math.max(0, n.intValue()) : 0;
        } catch (ReflectiveOperationException ignored) {}
        return 0;
    }

    /** Experience points a furnace's used recipes are worth, before the fractional roll. Clears the record.
     *  The record is a private field, found by its type for the same remapping reason as above. */
    public static float furnaceExperience(ServerLevel level, net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace) {
        float xp = 0;
        try {
            Object used = null;
            for (var f : net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity.class.getDeclaredFields())
                if (f.getType().getName().contains("Object2Int")) { f.setAccessible(true); used = f.get(furnace); }
            if (used == null) return 0;
            var entries = used.getClass().getMethod("object2IntEntrySet");
            entries.setAccessible(true);
            for (Object e : (Iterable<?>) entries.invoke(used)) {
                var key = e.getClass().getMethod("getKey");
                var value = e.getClass().getMethod("getIntValue");
                key.setAccessible(true);
                value.setAccessible(true);
                var id = (ResourceLocation) key.invoke(e);
                int count = (Integer) value.invoke(e);
                var recipe = level.getRecipeManager().byKey(id).map(h -> h.value()).orElse(null);
                if (recipe instanceof net.minecraft.world.item.crafting.AbstractCookingRecipe cooking)
                    xp += cooking.getExperience() * count;
            }
            ((java.util.Map<?, ?>) used).clear();
        } catch (ReflectiveOperationException ignored) {}
        return xp;
    }

    /** One spark of the signature colour, shown to this player only. */
    static void spark(net.minecraft.server.level.ServerPlayer to, double x, double y, double z) {
        var level = to.serverLevel();
        var dust = new net.minecraft.core.particles.DustParticleOptions(new org.joml.Vector3f(0x99 / 255f, 0xae / 255f, 0xbb / 255f), 1f);
        level.sendParticles(to, dust, true, x, y, z, 1, 0, 0, 0, 0);
    }

    // ---- links in chat ----

    static Component openUrl(String label, String value) {
        return Component.literal(label).withStyle(s -> s.withColor(0x99aebb).withUnderlined(true).withClickEvent(new net.minecraft.network.chat.ClickEvent(net.minecraft.network.chat.ClickEvent.Action.OPEN_URL, value)));
    }

    static Component runCommand(String label, String value) {
        return Component.literal(label).withStyle(s -> s.withColor(0x99aebb).withUnderlined(true).withClickEvent(new net.minecraft.network.chat.ClickEvent(net.minecraft.network.chat.ClickEvent.Action.RUN_COMMAND, value)));
    }

    static Component copyText(String label, String value) {
        return copyText(label, value, "Click to copy");
    }

    static Component copyText(String label, String value, String hover) {
        return Component.literal(label).withStyle(s -> s.withColor(0x99aebb).withUnderlined(true)
                .withClickEvent(new net.minecraft.network.chat.ClickEvent(net.minecraft.network.chat.ClickEvent.Action.COPY_TO_CLIPBOARD, value))
                .withHoverEvent(new net.minecraft.network.chat.HoverEvent(net.minecraft.network.chat.HoverEvent.Action.SHOW_TEXT, Component.literal(hover))));
    }

    static void openFolder(java.io.File folder) { net.minecraft.Util.getPlatform().openFile(folder); }

    static boolean canUsePortal(Entity e) { return e.canUsePortal(false); }

    /** What a 2x2 crafting grid makes, or empty. */
    static ItemStack craftResult(net.minecraft.world.level.Level level, net.minecraft.world.inventory.CraftingContainer grid) {
        var input = net.minecraft.world.item.crafting.CraftingInput.of(2, 2, grid.getItems());
        return level.getRecipeManager().getRecipeFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING, input, level)
                .map(h -> h.value().assemble(input, level.registryAccess())).orElse(ItemStack.EMPTY);
    }

    /** Ask the destination's portal forcer to find or create the exit portal near a guess; its lowest block, or null. */
    static net.minecraft.core.BlockPos createExitPortal(ServerLevel dest, net.minecraft.core.BlockPos guess, net.minecraft.core.Direction.Axis axis) {
        var forcer = dest.getPortalForcer();
        var found = forcer.findClosestPortalPosition(guess, dest.dimension() == net.minecraft.world.level.Level.NETHER,
                dest.getWorldBorder());
        if (found.isPresent()) return found.get();
        return forcer.createPortal(guess, axis).map(r -> r.minCorner).orElse(null);
    }

    /** Explicit dimension change to a guessed destination spot; only a fallback when vanilla portal
     *  travel has already failed, so landing at the scaled coordinates beats bouncing for ever. */
    static boolean changeDimension(Entity e, ServerLevel dest, net.minecraft.core.BlockPos guess) {
        var transition = new net.minecraft.world.level.portal.DimensionTransition(dest,
                Vec3.atBottomCenterOf(guess), Vec3.ZERO, e.getYRot(), e.getXRot(),
                net.minecraft.world.level.portal.DimensionTransition.DO_NOTHING);
        return e.changeDimension(transition) != null;
    }

    /** Vanilla natural spawning is centred on real players only, so a companion alone
     *  never causes mobs to spawn (dark-arena scenario run 50969675241: prey=none for
     *  198s), and NaturalSpawner itself keys off the nearest real player, so it cannot
     *  simply be called. This replicates vanilla NaturalSpawner + Mob.checkDespawn
     *  semantics with the companion as the reference point: per spawnable chunk
     *  (loaded, within 8 chunks), per category, cap = category max * spawnableChunks
     *  / 289, persistent categories on the 400-tick cycle, random position in chunk
     *  (Y random from min-build to surface), 24-128 distance gate, biome weighted
     *  pick, pack spawning with shared group data, placement rules. Despawn mirrors
     *  checkDespawn: >128 immediate when removeWhenFarAway, >32 random after 600
     *  idle ticks, peaceful clears non-friendly, persistence/custom-name exempt.
     *  Skipped entirely when a real player is within 128 (vanilla already covers
     *  the area). Structure spawn overrides are not replicated; biome list only. */
    // Debug counters for the failure dump: distinguishes spawn-too-far / too-rare / despawn.
    static long spawnAttempts, spawnOk, spawnRejectDist, spawnRejectRules, spawnRejectObstruct, spawnDespawns;
    static int spawnChunks, spawnMonsterCap, spawnMonsterCount, spawnCreatureCap, spawnCreatureCount;
    static final java.util.Map<String,Integer> spawnOkByCategory = new java.util.TreeMap<>();
    static String spawnCreatureSpecies = "";
    static String spawnerStats() {
        return "spawner chunks=" + spawnChunks + " monster=" + spawnMonsterCount + "/" + spawnMonsterCap
                + " creature=" + spawnCreatureCount + "/" + spawnCreatureCap
                + " attempts=" + spawnAttempts + " spawned=" + spawnOk + " rejectDist=" + spawnRejectDist
                + " rejectRules=" + spawnRejectRules + " rejectObstruct=" + spawnRejectObstruct
                + " despawns=" + spawnDespawns + " spawnedByCat=" + spawnOkByCategory
                + " creatureSpecies=" + spawnCreatureSpecies;
    }

    static void spawnAround(ServerLevel level, net.minecraft.core.BlockPos centre) {
        if (!level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_DOMOBSPAWNING)) return;
        for (var p : level.players()) if (p.blockPosition().distSqr(centre) < 128 * 128) return;
        var random = level.getRandom();
        boolean peaceful = level.getDifficulty() == net.minecraft.world.Difficulty.PEACEFUL;
        var box = new net.minecraft.world.phys.AABB(centre).inflate(160);
        // Despawn (Mob.checkDespawn with companion as nearest-player stand-in).
        for (var m : level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, box)) {
            var category = m.getType().getCategory();
            if (category == net.minecraft.world.entity.MobCategory.MISC) continue;
            if (peaceful && !category.isFriendly()) { m.discard(); continue; }
            if (m.isPersistenceRequired() || m.requiresCustomPersistence()) continue;
            double distSqr = m.blockPosition().distSqr(centre);
            if (distSqr > 128 * 128 && m.removeWhenFarAway(distSqr)) { m.discard(); spawnDespawns++; continue; }
            if (distSqr < 32 * 32) m.setNoActionTime(0);
            else if (m.getNoActionTime() > 600 && random.nextInt(800) == 0
                    && m.removeWhenFarAway(distSqr)) { m.discard(); spawnDespawns++; }
        }
        // Spawnable chunks: loaded chunks within simulation radius of companion.
        int ccx = centre.getX() >> 4, ccz = centre.getZ() >> 4;
        var chunks = new java.util.ArrayList<net.minecraft.world.level.chunk.LevelChunk>();
        for (int dx = -8; dx <= 8; dx++) for (int dz = -8; dz <= 8; dz++) {
            var chunk = level.getChunkSource().getChunkNow(ccx + dx, ccz + dz);
            if (chunk != null) chunks.add(chunk);
        }
        if (chunks.isEmpty()) return;
        if (!peaceful) tickCompanionSpawners(level, centre, chunks, random);
        // Category counts: non-persistent mobs within 128, as vanilla SpawnState.
        var counts = new java.util.EnumMap<net.minecraft.world.entity.MobCategory, Integer>(
                net.minecraft.world.entity.MobCategory.class);
        for (var m : level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class,
                new net.minecraft.world.phys.AABB(centre).inflate(128))) {
            if (m.isPersistenceRequired() || m.requiresCustomPersistence()) continue;
            counts.merge(m.getType().getCategory(), 1, Integer::sum);
        }
        if (level.getGameTime() % 400 == 0)
            com.mojang.logging.LogUtils.getLogger().info(
                    "spawner chunks={} monster={}/{} creature={}/{}",
                    chunks.size(),
                    counts.getOrDefault(net.minecraft.world.entity.MobCategory.MONSTER, 0),
                    net.minecraft.world.entity.MobCategory.MONSTER.getMaxInstancesPerChunk() * chunks.size() / 289,
                    counts.getOrDefault(net.minecraft.world.entity.MobCategory.CREATURE, 0),
                    net.minecraft.world.entity.MobCategory.CREATURE.getMaxInstancesPerChunk() * chunks.size() / 289);
        spawnChunks = chunks.size();
        spawnMonsterCap = net.minecraft.world.entity.MobCategory.MONSTER.getMaxInstancesPerChunk() * chunks.size() / 289;
        spawnMonsterCount = counts.getOrDefault(net.minecraft.world.entity.MobCategory.MONSTER, 0);
        spawnCreatureCap = net.minecraft.world.entity.MobCategory.CREATURE.getMaxInstancesPerChunk() * chunks.size() / 289;
        spawnCreatureCount = counts.getOrDefault(net.minecraft.world.entity.MobCategory.CREATURE, 0);
        var species = new java.util.TreeMap<String,Integer>();
        for (var m : level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class,
                new net.minecraft.world.phys.AABB(centre).inflate(128)))
            if (m.getType().getCategory() == net.minecraft.world.entity.MobCategory.CREATURE)
                species.merge(net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(m.getType()).toString(), 1, Integer::sum);
        spawnCreatureSpecies = species.toString();
        boolean cowNearby = species.containsKey("minecraft:cow");
        boolean persistentCycle = level.getGameTime() % 400 == 0;
        for (var category : net.minecraft.world.entity.MobCategory.values()) {
            int maxPerChunk = category.getMaxInstancesPerChunk();
            if (maxPerChunk <= 0) continue;
            if (category.isPersistent() && !persistentCycle) continue;
            if (!category.isFriendly() && peaceful) continue;
            int cap = maxPerChunk * chunks.size() / 289;
            if (counts.getOrDefault(category, 0) >= cap) continue;
            for (var chunk : chunks) {
                if (counts.getOrDefault(category, 0) >= cap) break;
                int x = (chunk.getPos().x << 4) + random.nextInt(16);
                int z = (chunk.getPos().z << 4) + random.nextInt(16);
                int surfaceY = chunk.getHeight(
                        net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x, z) + 1;
                int minY = level.getMinBuildHeight();
                if (surfaceY <= minY) continue;
                int y = minY + random.nextInt(surfaceY - minY);
                var pos = new net.minecraft.core.BlockPos(x, y, z);
                double distSqr = pos.distSqr(centre);
                spawnAttempts++;
                if (distSqr < 24 * 24 || distSqr > 128 * 128) { spawnRejectDist++; continue; }
                var mobs = net.minecraft.world.level.NaturalSpawner.isInNetherFortressBounds(
                        pos, level, category, level.structureManager())
                        ? net.minecraft.world.level.levelgen.structure.structures.NetherFortressStructure.FORTRESS_ENEMIES
                        : level.getChunkSource().getGenerator().getMobsAt(
                                level.getBiome(pos), level.structureManager(), category, pos);
                if (mobs.isEmpty()) continue;
                var pick = net.minecraft.util.random.WeightedRandom
                        .getRandomItem(random, mobs.unwrap()).orElse(null);
                if (pick == null) continue;
                // Creature species is a weighted biome roll, so a grass plain can fill
                // its creature cap with chickens and sheep and never spawn a cow
                // (passive animals spawn on grass plain for beef). While no cow is
                // nearby and this biome lists cows, spawn the cow entry instead.
                if (category == net.minecraft.world.entity.MobCategory.CREATURE && !cowNearby
                        && pick.type != net.minecraft.world.entity.EntityType.COW) {
                    for (var cand : mobs.unwrap()) {
                        if (cand.type == net.minecraft.world.entity.EntityType.COW) { pick = cand; break; }
                    }
                }
                int pack = pick.minCount + (pick.maxCount > pick.minCount
                        ? random.nextInt(1 + pick.maxCount - pick.minCount) : 0);
                net.minecraft.world.entity.SpawnGroupData group = null;
                int px = x, py = y, pz = z;
                for (int i = 0; i < pack; i++) {
                    if (counts.getOrDefault(category, 0) >= cap) break;
                    if (i > 0) {
                        px += random.nextInt(6) - random.nextInt(6);
                        pz += random.nextInt(6) - random.nextInt(6);
                        py = y + random.nextInt(3) - random.nextInt(3);
                    }
                    var ppos = new net.minecraft.core.BlockPos(px, py, pz);
                    double pd = ppos.distSqr(centre);
                    if (pd < 24 * 24 || pd > 128 * 128) continue;
                    if (!level.hasChunkAt(ppos)) continue;
                    if (!net.minecraft.world.entity.SpawnPlacements.checkSpawnRules(pick.type, level,
                            net.minecraft.world.entity.MobSpawnType.NATURAL, ppos, random)) { spawnRejectRules++; continue; }
                    var entity = pick.type.create(level);
                    if (!(entity instanceof net.minecraft.world.entity.Mob mob)) continue;
                    mob.moveTo(px + 0.5, py, pz + 0.5, random.nextFloat() * 360, 0);
                    if (!mob.checkSpawnObstruction(level)) { spawnRejectObstruct++; continue; }
                    group = mob.finalizeSpawn(level, level.getCurrentDifficultyAt(ppos),
                            net.minecraft.world.entity.MobSpawnType.NATURAL, group);
                    if (level.addFreshEntity(mob)) {
                        if (mob.getType() == net.minecraft.world.entity.EntityType.COW) cowNearby = true;
                        counts.merge(category, 1, Integer::sum);
                        spawnOk++; spawnOkByCategory.merge(category.name(), 1, Integer::sum);
                    }
                }
            }
        }
    }

    private static final java.util.Map<Long, Long> spawnerNextTick = new java.util.HashMap<>();

    /** Tick vanilla mob spawners within 16 blocks of a headless companion (same activation radius and cap as vanilla BaseSpawner). */
    private static void tickCompanionSpawners(ServerLevel level, net.minecraft.core.BlockPos centre,
                                              List<net.minecraft.world.level.chunk.LevelChunk> chunks,
                                              net.minecraft.util.RandomSource random) {
        long now = level.getGameTime();
        if (spawnerNextTick.size() > 512) spawnerNextTick.clear();
        for (var chunk : chunks) {
            for (var be : chunk.getBlockEntities().values()) {
                if (!(be instanceof net.minecraft.world.level.block.entity.SpawnerBlockEntity sbe)) continue;
                var pos = be.getBlockPos();
                if (pos.distSqr(centre) > 16 * 16) continue;
                Long next = spawnerNextTick.get(pos.asLong());
                if (next == null) { spawnerNextTick.put(pos.asLong(), now + 20 + random.nextInt(160)); continue; }
                if (now < next) continue;
                spawnerNextTick.put(pos.asLong(), now + 200 + random.nextInt(300));
                var tag = sbe.getSpawner().save(new net.minecraft.nbt.CompoundTag());
                String mobId = tag.getCompound("SpawnData").getCompound("entity").getString("id");
                if (mobId.isEmpty()) continue;
                var typeOpt = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getOptional(id(mobId));
                if (typeOpt.isEmpty()) continue;
                var type = typeOpt.get();
                int nearby = level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class,
                        new net.minecraft.world.phys.AABB(pos).inflate(8, 4, 8), m -> m.getType() == type).size();
                if (nearby >= 6) continue;
                int spawned = 0;
                for (int attempt = 0; attempt < 8 && spawned < 4; attempt++) {
                    double sx = pos.getX() + (random.nextDouble() - random.nextDouble()) * 4 + 0.5;
                    double sy = pos.getY() + random.nextInt(3) - 1;
                    double sz = pos.getZ() + (random.nextDouble() - random.nextDouble()) * 4 + 0.5;
                    var ppos = net.minecraft.core.BlockPos.containing(sx, sy, sz);
                    if (!level.hasChunkAt(ppos)) continue;
                    if (!net.minecraft.world.entity.SpawnPlacements.checkSpawnRules(type, level,
                            net.minecraft.world.entity.MobSpawnType.SPAWNER, ppos, random)) continue;
                    var entity = type.create(level);
                    if (!(entity instanceof net.minecraft.world.entity.Mob mob)) continue;
                    mob.moveTo(sx, sy, sz, random.nextFloat() * 360f, 0f);
                    if (!level.noCollision(mob)) continue;
                    mob.finalizeSpawn(level, level.getCurrentDifficultyAt(ppos),
                            net.minecraft.world.entity.MobSpawnType.SPAWNER, null);
                    if (level.addFreshEntity(mob)) {
                        spawned++; spawnOk++;
                        spawnOkByCategory.merge(type.getCategory().name(), 1, Integer::sum);
                    }
                }
            }
        }
    }

}
