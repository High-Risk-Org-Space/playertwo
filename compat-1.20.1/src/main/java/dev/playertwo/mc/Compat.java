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
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;

/** Everything that differs in Minecraft 1.20.1 from other versions. A sibling Compat exists per supported version. */
public final class Compat {
    private Compat() {}

    public static ResourceLocation id(String s) { return new ResourceLocation(s); }
    public static ResourceLocation id(String ns, String path) { return new ResourceLocation(ns, path); }

    public static List<RecipeEntry> recipes(MinecraftServer server) {
        List<RecipeEntry> out = new ArrayList<>();
        for (Recipe<?> r : server.getRecipeManager().getRecipes()) out.add(new RecipeEntry(r.getId().toString(), r));
        return out;
    }

    public static ItemStack result(Recipe<?> r, MinecraftServer server) { return r.getResultItem(server.registryAccess()); }

    /** One roll of a mob's death loot. */
    public static List<ItemStack> mobLoot(MinecraftServer server, ServerLevel level, LivingEntity living, Vec3 origin,
                                          net.minecraft.world.entity.player.Player killer) {
        var table = server.getLootData().getLootTable(living.getType().getDefaultLootTable());
        LootParams params = new LootParams.Builder(level)
                .withParameter(LootContextParams.THIS_ENTITY, living)
                .withParameter(LootContextParams.ORIGIN, origin)
                .withParameter(LootContextParams.DAMAGE_SOURCE, level.damageSources().playerAttack(killer))
                .withParameter(LootContextParams.LAST_DAMAGE_PLAYER, killer)
                .create(LootContextParamSets.ENTITY);
        return table.getRandomItems(params);
    }

    /** Hunger points it restores, or 0 if it isn't food. */
    public static int nutrition(ItemStack s) { var f = s.getItem().getFoodProperties(); return f == null ? 0 : f.getNutrition(); }
    public static float saturation(ItemStack s) { var f = s.getItem().getFoodProperties(); return f == null ? 0 : f.getSaturationModifier(); }

    public static net.minecraft.nbt.CompoundTag parseTag(String snbt) throws com.mojang.brigadier.exceptions.CommandSyntaxException { return net.minecraft.nbt.TagParser.parseTag(snbt); }

    /** One catch from open water. */
    public static List<ItemStack> fishingLoot(ServerLevel level, Vec3 at, ItemStack rod) {
        var table = level.getServer().getLootData().getLootTable(net.minecraft.world.level.storage.loot.BuiltInLootTables.FISHING);
        return table.getRandomItems(new LootParams.Builder(level).withParameter(LootContextParams.ORIGIN, at)
                .withParameter(LootContextParams.TOOL, rod).create(LootContextParamSets.FISHING));
    }

    public static ListTag saveInventory(SimpleContainer c, Entity e) { return c.createTag(); }
    /** One string from what a block entity would save. */
    public static String saved(net.minecraft.world.level.block.entity.BlockEntity be) { return be == null ? "none" : be.saveWithoutMetadata().toString(); }
    public static String savedTag(net.minecraft.world.level.block.entity.BlockEntity be) { return be == null ? "" : be.saveWithoutMetadata().toString(); }
    public static String savedString(net.minecraft.world.level.block.entity.BlockEntity be, String key) { return be == null ? "" : be.saveWithoutMetadata().getString(key); }
/** Put items into one slot of a block entity's saved inventory (handler shapes: an
        "Items" compound, or a plain "Inventory" list), for slots no handler exposes. */
    public static boolean putSaved(net.minecraft.world.level.block.entity.BlockEntity be, String itemId, int count, int slot) {
        if (be == null) return false;
        var tag = be.saveWithoutMetadata();
        var entry = new net.minecraft.nbt.CompoundTag();
        entry.putByte("Slot", (byte) slot); entry.putString("id", itemId); entry.putByte("Count", (byte) count);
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
        be.load(tag); be.setChanged();
        return true;
    }

    /** Put one item into the last slot of a block entity's saved item handler, for install
        slots no handler exposes (an Ender IO capacitor). False if the shape is not that. */
    public static boolean installSaved(net.minecraft.world.level.block.entity.BlockEntity be, String itemId) {
        if (be == null) return false;
        var tag = be.saveWithoutMetadata();
        var items = tag.getCompound("Items");
        if (!items.contains("Size") || !items.contains("Items")) return false;
        int slot = items.getInt("Size") - 1;
        var list = items.getList("Items", net.minecraft.nbt.Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) if (list.getCompound(i).getByte("Slot") == slot) return false;
        var entry = new net.minecraft.nbt.CompoundTag();
        entry.putByte("Slot", (byte) slot); entry.putString("id", itemId); entry.putByte("Count", (byte) 1);
        list.add(entry); items.put("Items", list); tag.put("Items", items);
        be.load(tag); be.setChanged();
        return true;
    }


    public static void loadInventory(SimpleContainer c, ListTag tag, Entity e) { c.fromTag(tag); }

    public static ItemStack named(ItemStack s, Component name) { return s.setHoverName(name); }
    public static ItemStack modelData(ItemStack s, int n) { s.getOrCreateTag().putInt("CustomModelData", n); return s; }
    public static boolean sameItem(ItemStack a, ItemStack b) { return ItemStack.isSameItemSameTags(a, b); }
    public static int useDuration(ItemStack s, net.minecraft.world.entity.LivingEntity user) { return s.getUseDuration(); }

    /** A blood orb bound to a soul network: Blood Magic writes a "binding" compound on the stack. */
    public static boolean boundOrb(ItemStack s) { return s.hasTag() && s.getTag().contains("binding", 10); }

    /** The stack's custom tag as text, or empty where it has none (an encoded pattern's recipe). */
    public static String tagString(ItemStack s) { return s.hasTag() ? s.getTag().toString() : ""; }

    public static ItemStack copyWithCount(ItemStack s, int n) { ItemStack c = s.copy(); c.setCount(n); return c; }
    /** The same stack as a filled container of {@code fluid} (a Tech Reborn cell), for /companion give. */
    public static ItemStack withFluid(ItemStack s, String fluid, MinecraftServer server) {
        s.getOrCreateTag().putString("fluid", fluid);
        return s;
    }

/** The enchantment an enchanting-table offer shows as its clue, or null if it shows none. */
    public static String enchantmentClue(ServerLevel level, int clue) {
        var e = net.minecraft.core.registries.BuiltInRegistries.ENCHANTMENT.byId(clue);
        return e == null ? null : String.valueOf(net.minecraft.core.registries.BuiltInRegistries.ENCHANTMENT.getKey(e));
    }

    /** Enchantments on a stack (a book's stored ones included), id to level. */
    public static java.util.Map<String, Integer> enchantments(ItemStack s) {
        java.util.Map<String, Integer> out = new java.util.TreeMap<>();
        net.minecraft.world.item.enchantment.EnchantmentHelper.getEnchantments(s).forEach((e, lvl) ->
                out.put(String.valueOf(net.minecraft.core.registries.BuiltInRegistries.ENCHANTMENT.getKey(e)), lvl));
        if (out.isEmpty() && s.is(net.minecraft.world.item.Items.ENCHANTED_BOOK))
            for (var t : net.minecraft.world.item.EnchantedBookItem.getEnchantments(s))
                if (t instanceof net.minecraft.nbt.CompoundTag c)
                    out.put(c.getString("id"), (int) c.getShort("lvl"));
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
                var recipe = level.getRecipeManager().byKey(id).orElse(null);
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

    static boolean canUsePortal(Entity e) { return true; } // no such gate before 1.21

    /** What a 2x2 crafting grid makes, or empty. */
    static ItemStack craftResult(net.minecraft.world.level.Level level, net.minecraft.world.inventory.CraftingContainer grid) {
        return level.getRecipeManager().getRecipeFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING, grid, level)
                .map(r -> r.assemble(grid, level.registryAccess())).orElse(ItemStack.EMPTY);
    }

    /** Ask the destination's portal forcer to find or create the exit portal near a guess; its lowest block, or null. */
    static net.minecraft.core.BlockPos createExitPortal(ServerLevel dest, net.minecraft.core.BlockPos guess, net.minecraft.core.Direction.Axis axis) {
        var forcer = dest.getPortalForcer();
        var found = forcer.findPortalAround(guess, dest.dimension() == net.minecraft.world.level.Level.NETHER,
                dest.getWorldBorder());
        if (found.isPresent()) return found.get().minCorner;
        return forcer.createPortal(guess, axis).map(r -> r.minCorner).orElse(null);
    }

    /** Explicit dimension change through the destination's portal forcer (finds or creates the exit portal). */
    static boolean changeDimension(Entity e, ServerLevel dest, net.minecraft.core.BlockPos guess) {
        return e.changeDimension(dest) != null;
    }

    /** Vanilla natural spawning is centred on real players only, so a companion alone
     *  never causes mobs to spawn (dark-arena scenario run 50969675241: prey=none for
     *  198s). Player-like: attempt monster spawns around the companion under the same
     *  conditions -- gamerule, difficulty, 24-48 block ring, biome spawn list,
     *  placement rules (light etc.), monster cap -- only when no real player is near
     *  enough for vanilla spawning to already cover the area. */
    static void spawnAround(ServerLevel level, net.minecraft.core.BlockPos centre) {
        if (level.getDifficulty() == net.minecraft.world.Difficulty.PEACEFUL) return;
        if (!level.getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_DOMOBSPAWNING)) return;
        for (var p : level.players()) if (p.blockPosition().distSqr(centre) < 128 * 128) return;
        var box = new net.minecraft.world.phys.AABB(centre).inflate(128);
        // Player-like despawn: companion counts for spawning, so it must count for
        // despawning too, else monsters accumulate past cap (segment snapshot
        // monsters128=132 spiders128=15) and no new prey ever spawns.
        for (var m : level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, box.inflate(64),
                m -> m.getType().getCategory() == net.minecraft.world.entity.MobCategory.MONSTER
                        && m.blockPosition().distSqr(centre) > 128 * 128 && !m.hasCustomName()))
            m.discard();
        long monsters = level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, box,
                m -> m.getType().getCategory() == net.minecraft.world.entity.MobCategory.MONSTER).size();
        // Passive animals too (ranch herd exhausted, arrows segment prey none):
        // vanilla passive cycle is slow with cap 10; run it on the same cadence
        // check every ~400 game ticks.
        boolean passiveCycle = level.getGameTime() % 400 < 20;
        long passive = passiveCycle ? level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, box,
                m -> m.getType().getCategory() == net.minecraft.world.entity.MobCategory.CREATURE).size() : 99;
        if (monsters >= 70 && passive >= 10) return;
        var random = level.getRandom();
        // surface arena: 3 attempts/20t gave monsters12 spiders0 in 12000t
        for (int attempt = 0; attempt < 12; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2, dist = 24 + random.nextDouble() * 24;
            int x = centre.getX() + (int) Math.round(Math.cos(angle) * dist);
            int z = centre.getZ() + (int) Math.round(Math.sin(angle) * dist);
            if (!level.hasChunkAt(new net.minecraft.core.BlockPos(x, centre.getY(), z))) continue;
            int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z);
            // In caves/arenas the surface height is the roof; also try the companion's own level.
            for (int yy : new int[] {y, centre.getY()}) {
                var pos = new net.minecraft.core.BlockPos(x, yy, z);
                var category = passiveCycle && passive < 10 && attempt >= 9
                        ? net.minecraft.world.entity.MobCategory.CREATURE
                        : net.minecraft.world.entity.MobCategory.MONSTER;
                if (category == net.minecraft.world.entity.MobCategory.MONSTER && monsters >= 70) continue;
                var mobs = level.getBiome(pos).value().getMobSettings().getMobs(category);
                if (mobs.isEmpty()) continue;
                var pick = net.minecraft.util.random.WeightedRandom.getRandomItem(random, mobs.unwrap()).orElse(null);
                if (pick == null) continue;
                var type = pick.type;
                if (!net.minecraft.world.entity.SpawnPlacements.checkSpawnRules(type, level,
                        net.minecraft.world.entity.MobSpawnType.NATURAL, pos, random)) continue;
                var entity = type.create(level);
                if (!(entity instanceof net.minecraft.world.entity.Mob mob)) continue;
                mob.moveTo(x + 0.5, yy, z + 0.5, random.nextFloat() * 360, 0);
                if (!level.noCollision(mob) || level.containsAnyLiquid(mob.getBoundingBox())) continue;
                mob.finalizeSpawn(level, level.getCurrentDifficultyAt(pos),
                        net.minecraft.world.entity.MobSpawnType.NATURAL, null, null);
                if (level.addFreshEntity(mob)) { if (category == net.minecraft.world.entity.MobCategory.CREATURE) passive++; else monsters++; break; }
            }
        }
    }
}
