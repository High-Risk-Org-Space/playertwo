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

    public static ListTag saveInventory(SimpleContainer c, Entity e) { return c.createTag(e.registryAccess()); }
    /** One string from what a block entity would save. */
    public static String saved(net.minecraft.world.level.block.entity.BlockEntity be) { return be == null ? "none" : be.saveWithoutMetadata(be.getLevel().registryAccess()).toString(); }
    public static String savedTag(net.minecraft.world.level.block.entity.BlockEntity be) { return be == null || be.getLevel() == null ? "" : be.saveWithoutMetadata(be.getLevel().registryAccess()).toString(); }
    public static String savedString(net.minecraft.world.level.block.entity.BlockEntity be, String key) { return be == null ? "" : be.saveWithoutMetadata(be.getLevel().registryAccess()).getStringOr(key, ""); }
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
            for (int i = 0; i < list.size(); i++) if (list.getCompound(i).getByteOr("Slot", (byte) -1) == slot) return false;
            list.add(entry); items.put("Items", list); tag.put("Items", items);
        } else if (tag.contains("Inventory")) {
            var list = tag.getList("Inventory", net.minecraft.nbt.Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) if (list.getCompound(i).getByteOr("Slot", (byte) -1) == slot) return false;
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
        int slot = items.getIntOr("Size", 0) - 1;
        var list = items.getList("Items", net.minecraft.nbt.Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) if (list.getCompound(i).getByteOr("Slot", (byte) -1) == slot) return false;
        var entry = new net.minecraft.nbt.CompoundTag();
        entry.putByte("Slot", (byte) slot); entry.putString("id", itemId); entry.putInt("count", 1);
        list.add(entry); items.put("Items", list); tag.put("Items", items);
        be.loadWithComponents(tag, be.getLevel().registryAccess()); be.setChanged();
        return true;
    }


    public static void loadInventory(SimpleContainer c, ListTag tag, Entity e) { c.fromTag(tag, e.registryAccess()); }
    public static ItemStack named(ItemStack s, Component name) { s.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, name); return s; }
    public static ItemStack modelData(ItemStack s, int n) { return s; }
    public static boolean sameItem(ItemStack a, ItemStack b) { return ItemStack.isSameItemSameComponents(a, b); }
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

    /** One spark of the signature colour, shown to this player only. */
    static void spark(net.minecraft.server.level.ServerPlayer to, double x, double y, double z) {
        var level = to.level();
        var dust = new net.minecraft.core.particles.DustParticleOptions(0x99aebb, 1f);
        level.sendParticles(to, dust, true, true, x, y, z, 1, 0, 0, 0, 0);
    }

    // ---- links in chat ----

    static Component openUrl(String label, String value) {
        return Component.literal(label).withStyle(s -> s.withColor(0x99aebb).withUnderlined(true).withClickEvent(new net.minecraft.network.chat.ClickEvent.OpenUrl(java.net.URI.create(value))));
    }

    static Component runCommand(String label, String value) {
        return Component.literal(label).withStyle(s -> s.withColor(0x99aebb).withUnderlined(true).withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand(value)));
    }

    static Component copyText(String label, String value) {
        return copyText(label, value, "Click to copy");
    }

    static Component copyText(String label, String value, String hover) {
        return Component.literal(label).withStyle(s -> s.withColor(0x99aebb).withUnderlined(true)
                .withClickEvent(new net.minecraft.network.chat.ClickEvent.CopyToClipboard(value))
                .withHoverEvent(new net.minecraft.network.chat.HoverEvent.ShowText(Component.literal(hover))));
    }

    static void openFolder(java.io.File folder) { net.minecraft.util.Util.getPlatform().openFile(folder); }
}
