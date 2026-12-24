package dev.playertwo.mc;

import dev.playertwo.core.brain.Status;
import dev.playertwo.core.category.interaction.TableOffers;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.EnchantmentMenu;
import net.minecraft.world.inventory.GrindstoneMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * Interact-with-block implementation for the enchanting table, anvil and
 * grindstone menus (docs/taxonomy-composition-spec.md): enchanting is not
 * an action category — the goal composes obtaining the item/materials,
 * interacting with the table, and reroll/anvil composition, all owned by
 * the brain/planner. This class only performs the menu interaction itself,
 * through the vanilla menus with the companion's own levels and lapis: the
 * fake player carries its experience in, the menu charges what it would
 * charge a player (bookshelves and all), and what is left comes back.
 * Nothing is faked up or granted. Class name stays while the referencing
 * file (EntityBody) is in open PRs #208/#209.
 */
final class EnchantWork {
    private final EntityBody body;
    private final CompanionEntity me;
    private String activeKey;
    /** Levels the last interaction failed for want of; -1 when levels were not the blocker. */
    int levelBlocker = -1;
    private BlockPos target;
    private int ticks;

    EnchantWork(EntityBody body, CompanionEntity me) { this.body = body; this.me = me; }

    /** Primitive entry: interact with a table/anvil/grindstone block. */
    Status interactWithBlock(String block, String item, String option) {
        if (block.endsWith("enchanting_table")) return enchant(item, option);
        if (block.endsWith("anvil")) return anvil(item, option.equals("combine"));
        if (block.endsWith("grindstone")) return grindstone(item);
        return Status.FAILED;
    }

    // ---- getting to the station -------------------------------------------------------------

    private boolean begin(String key) {
        if (!key.equals(activeKey)) { activeKey = key; target = null; ticks = 0; }
        if (target != null) body.waitingAt(target); // not stuck: working at a station
        return ++ticks <= 20 * 90;
    }

    private Status done(Status st) {
        if (st == Status.SUCCESS) levelBlocker = -1;
        activeKey = null; target = null;
        body.releaseStation();
        return st;
    }

    private Status fail(String why) { body.fail(why); return done(Status.FAILED); }

    /** A standing station in sight, or one set down from what's carried; null (with the reason said) if neither. */
    private BlockPos stationFor(Block block, String itemId, String words) {
        return stationFor(Set.of(block), block, itemId, words);
    }

    private BlockPos stationFor(Set<Block> blocks, Block place, String itemId, String words) {
        if (target != null && blocks.contains(body.level().getBlockState(target).getBlock())) return target;
        // Seen, or remembered from when it was seen (a table inside its bookshelf ring
        // is occluded from most sides): findStation verifies a remembered station
        // still stands before trusting it, and navigation walks to the doorway.
        target = null;
        for (Block block : blocks) {
            target = body.findStation(block);
            if (target != null) break;
        }
        if (target == null && body.count(itemId) > 0) target = body.placeStation(place, itemId);
        if (target == null) body.fail("I can't see " + words + " and I'm not carrying one");
        else body.waitingAt(target);
        return target;
    }

    private boolean at(BlockPos p) {
        me.getLookControl().setLookAt(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5);
        return body.walkTo(p);
    }

    // ---- choosing gear ----------------------------------------------------------------------

    private static boolean matches(ItemStack s, String item) {
        return item.isEmpty() || EntityBody.idOf(s).equals(item);
    }

    private static int tier(ItemStack s) {
        String id = EntityBody.idOf(s);
        for (String[] t : new String[][] {{"netherite", "6"}, {"diamond", "5"}, {"iron", "4"}, {"chainmail", "3"},
                {"golden", "2"}, {"stone", "2"}, {"wooden", "1"}, {"leather", "1"}})
            if (id.contains(t[0])) return Integer.parseInt(t[1]);
        return 2;
    }

    /** The unenchanted thing most worth enchanting: best material first, a book last. -1 if there is none. */
    private int enchantableSlot(String item) {
        int best = -1, bestScore = -1;
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (s.isEmpty() || !matches(s, item) || !s.isEnchantable() || !Compat.enchantments(s).isEmpty()) continue;
            int score = tier(s) * 10 + (s.is(Items.BOOK) ? 0 : 5);
            if (score > bestScore) { bestScore = score; best = i; }
        }
        return best;
    }

    private boolean carried(String item) {
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (!s.isEmpty() && matches(s, item)) return true;
        }
        return false;
    }

    // ---- the fake player carries the levels in and out ---------------------------------------

    private ServerPlayer fake() {
        ServerPlayer fake = body.fakePlayer();
        fake.setPos(me.getX(), me.getY(), me.getZ());
        var xp = me.experience();
        fake.experienceLevel = xp.level();
        fake.experienceProgress = xp.progress();
        fake.totalExperience = (int) Math.min(Integer.MAX_VALUE, xp.total());
        return fake;
    }

    private void syncBack(ServerPlayer fake) {
        me.experience().set(fake.experienceLevel, fake.experienceProgress);
    }

    private void giveBack(ItemStack s) { if (s != null && !s.isEmpty()) body.keepOrDrop(s); }

    static String words(String id) { return id.substring(id.indexOf(':') + 1).replace('_', ' '); }

    static String describe(Map<String, Integer> enchants) {
        List<String> parts = new ArrayList<>();
        enchants.forEach((id, lvl) -> {
            String name = words(id);
            name = Character.toUpperCase(name.charAt(0)) + name.substring(1);
            parts.add(lvl > 1 ? name + " " + new String[] {"", "I", "II", "III", "IV", "V"}[Math.min(5, lvl)] : name);
        });
        return String.join(", ", parts);
    }

    // ---- enchanting table --------------------------------------------------------------------

    Status enchant(String item, String wanted) {
        if (!begin("enchant|" + item + "|" + wanted)) return fail("I couldn't get to an enchanting table");
        if (enchantableSlot(item) < 0)
            return fail(carried(item) && !item.isEmpty()
                    ? "the " + words(item) + " I have is already enchanted (a grindstone would strip it)"
                    : "I've nothing unenchanted to enchant" + (item.isEmpty() ? "" : ": no " + words(item)));
        if (body.count("minecraft:lapis_lazuli") == 0) return fail("I need lapis lazuli to enchant");
        if (me.experience().level() == 0) {
            levelBlocker = 1;
            return fail("I need experience levels first; I have none");
        }
        BlockPos table = stationFor(Blocks.ENCHANTING_TABLE, "minecraft:enchanting_table", "an enchanting table");
        if (table == null) return done(Status.FAILED);
        if (!at(table)) return Status.RUNNING;
        ringShelves(table);

        int slot = enchantableSlot(item);
        if (slot < 0) return fail("I've nothing unenchanted to enchant");
        ItemStack gear = me.inventory.removeItemNoUpdate(slot);
        ItemStack lapis = me.inventory.removeItemType(Items.LAPIS_LAZULI, Math.min(64, body.count("minecraft:lapis_lazuli")));
        ServerPlayer fake = fake();
        var menu = new EnchantmentMenu(0, fake.getInventory(), ContainerLevelAccess.create(body.level(), table));
        menu.getSlot(0).set(gear);
        menu.getSlot(1).set(lapis);
        int[] costs = menu.costs.clone();
        List<String> clues = new ArrayList<>();
        for (int i = 0; i < 3; i++) clues.add(costs[i] > 0 ? Compat.enchantmentClue(body.level(), menu.enchantClue[i]) : null);
        int choice = TableOffers.choose(costs, clues, me.experience().level(), lapis.getCount(), wanted);
        body.dbg("enchanting " + EntityBody.idOf(gear) + ": offers " + Arrays.toString(costs) + " clues " + clues
                + " level " + me.experience().level() + " lapis " + lapis.getCount() + " -> " + choice);
        if (choice < 0) {
            giveBack(menu.getSlot(0).getItem());
            giveBack(menu.getSlot(1).getItem());
            int cheapest = Arrays.stream(costs).filter(c -> c > 0).min().orElse(0);
            if (wanted.isEmpty() && cheapest > 0 && me.experience().level() < cheapest)
                levelBlocker = cheapest;
            return fail(!wanted.isEmpty()
                    ? "the table isn't showing " + wanted.replace('_', ' ') + " (it shows " + describe(clues.stream()
                            .filter(Objects::nonNull).collect(java.util.stream.Collectors.toMap(c -> c, c -> 1, (a, b) -> a))) + ")"
                    : cheapest == 0 ? "the table offers nothing for that"
                    : me.experience().level() < cheapest
                            ? "I need level " + cheapest + " for the cheapest offer; I'm level " + me.experience().level()
                            : "I need more lapis lazuli");
        }
        me.swing(InteractionHand.MAIN_HAND);
        boolean ok = menu.clickMenuButton(fake, choice);
        ItemStack result = menu.getSlot(0).getItem();
        giveBack(menu.getSlot(1).getItem());
        syncBack(fake);
        var enchants = Compat.enchantments(result);
        giveBack(result);
        if (!ok || enchants.isEmpty()) return fail("the enchanting table refused");
        body.say("Enchanted " + words(EntityBody.idOf(result)) + ": " + describe(enchants)
                + ". Level " + me.experience().level() + " now.");
        return done(Status.SUCCESS);
    }

    /**
     * Bookshelf ring: count shelves the table can see (radius two, table height or one
     * up, air between) and set carried bookshelves into missing ring cells until
     * fifteen stand or the carried ones run out. A ring that must already stand is no
     * longer a precondition when the shelves are in the pack.
     */
    private void ringShelves(BlockPos table) {
        int seen = 0;
        List<BlockPos> missing = new ArrayList<>();
        for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) {
            if (Math.max(Math.abs(x), Math.abs(z)) != 2) continue;
            for (int y = 0; y <= 1; y++) {
                BlockPos shelf = table.offset(x, y, z);
                BlockPos gap = table.offset(Integer.signum(x), y, Integer.signum(z));
                if (body.level().getBlockState(shelf).is(Blocks.BOOKSHELF)
                        && body.level().getBlockState(gap).isAir()) seen++;
                else if (y == 0 && !(x == -2 && z == 0)
                        && body.level().getBlockState(shelf).isAir()
                        && body.level().getBlockState(gap).isAir()
                        && body.level().getBlockState(shelf.below()).isSolid()) missing.add(shelf);
            }
        }
        int placed = 0;
        for (BlockPos cell : missing) {
            if (seen + placed >= 15 || body.count("minecraft:bookshelf") == 0) break;
            if (body.placeBlockAt(cell, "minecraft:bookshelf")) placed++;
        }
        if (placed > 0 || seen < 15)
            body.dbg("enchanting ring at " + table.toShortString() + ": " + seen + " shelves seen, "
                    + placed + " placed from carried bookshelves");
    }

    /**
     * Dynamic prerequisites the brain obtains storage-first: anvil repair
     * material alternatives derived from the damaged item's own repair rule,
     * count derived from damage (one material restores a quarter).
     */
    java.util.List<dev.playertwo.core.brain.Body.Need> interactionNeeds(String name, String item) {
        if (!name.equals("anvil")) return java.util.List.of();
        int baseSlot = anvilBase(item, false);
        if (baseSlot < 0) return java.util.List.of();
        ItemStack base = me.inventory.getItem(baseSlot);
        if (!base.isDamaged()) return java.util.List.of();
        // A spare copy already carried satisfies repair without material.
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack stack = me.inventory.getItem(i);
            if (i != baseSlot && !stack.isEmpty() && stack.is(base.getItem())) return java.util.List.of();
        }
        java.util.List<String> alternatives = new ArrayList<>();
        for (var candidate : net.minecraft.core.registries.BuiltInRegistries.ITEM) {
            ItemStack stack = new ItemStack(candidate);
            if (base.getItem().isValidRepairItem(base, stack))
                alternatives.add(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(candidate).toString());
        }
        if (alternatives.isEmpty()) return java.util.List.of();
        int count = Math.max(1, Math.min(4,
                (int) Math.ceil(base.getDamageValue() / (base.getMaxDamage() / 4.0))));
        return java.util.List.of(new dev.playertwo.core.brain.Body.Need(alternatives, count));
    }

    // ---- anvil --------------------------------------------------------------------------------

    /** Base slot for anvil work, or -1. Repair takes the most damaged; combine the most enchanted. */
    private int anvilBase(String item, boolean combine) {
        int best = -1;
        double bestScore = -1;
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (s.isEmpty() || !matches(s, item) || !s.isDamageableItem()) continue;
            double score = combine
                    ? Compat.enchantments(s).size() * 10.0 + tier(s) - (double) s.getDamageValue() / Math.max(1, s.getMaxDamage())
                    : (double) s.getDamageValue() / Math.max(1, s.getMaxDamage());
            if (score > bestScore) { bestScore = score; best = i; }
        }
        return best;
    }

    Status anvil(String item, boolean combine) {
        if (!begin("anvil|" + item + "|" + combine)) return fail("I couldn't get to an anvil");
        int baseSlot = anvilBase(item, combine);
        if (baseSlot < 0) return fail("I've no " + (item.isEmpty() ? "gear" : words(item)) + " for an anvil");
        ItemStack base = me.inventory.getItem(baseSlot);
        if (!combine && !base.isDamaged() && Compat.enchantments(base).isEmpty())
            return fail("the " + words(EntityBody.idOf(base)) + " isn't damaged");
        // What goes in the second slot: a spare copy to combine, else repair material, else a spare copy.
        int spareSlot = -1;
        for (int i = 0; i < me.inventory.getContainerSize(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (i == baseSlot || s.isEmpty() || !s.is(base.getItem())) continue;
            if (spareSlot < 0 || !Compat.enchantments(s).isEmpty()) spareSlot = i;
        }
        ItemStack material = ItemStack.EMPTY;
        if (!combine) for (int i = 0; i < me.inventory.getContainerSize() && material.isEmpty(); i++) {
            ItemStack s = me.inventory.getItem(i);
            if (!s.isEmpty() && i != baseSlot && base.getItem().isValidRepairItem(base, s)) material = s;
        }
        if (combine && spareSlot < 0) return fail("I've only one " + words(EntityBody.idOf(base)) + " to combine");
        if (!combine && spareSlot < 0 && material.isEmpty())
            return fail("I've nothing to repair the " + words(EntityBody.idOf(base)) + " with");
        BlockPos anvil = stationFor(Set.of(Blocks.ANVIL, Blocks.CHIPPED_ANVIL, Blocks.DAMAGED_ANVIL),
                Blocks.ANVIL, "minecraft:anvil", "an anvil");
        if (anvil == null) return done(Status.FAILED);
        if (!at(anvil)) return Status.RUNNING;

        baseSlot = anvilBase(item, combine);
        if (baseSlot < 0) return fail("I've nothing for an anvil");
        ItemStack in = me.inventory.removeItemNoUpdate(baseSlot);
        ItemStack second;
        if (!material.isEmpty() && !combine) {
            second = me.inventory.removeItemType(material.getItem(), Math.min(64, body.count(EntityBody.idOf(material))));
        } else {
            int spare = -1;
            for (int i = 0; i < me.inventory.getContainerSize(); i++) {
                ItemStack s = me.inventory.getItem(i);
                if (!s.isEmpty() && s.is(in.getItem()) && (spare < 0 || !Compat.enchantments(s).isEmpty())) spare = i;
            }
            if (spare < 0) { giveBack(in); return fail("I've nothing to put with it on the anvil"); }
            second = me.inventory.removeItemNoUpdate(spare);
        }
        ServerPlayer fake = fake();
        var menu = new AnvilMenu(0, fake.getInventory(), ContainerLevelAccess.create(body.level(), anvil));
        menu.getSlot(0).set(in);
        menu.getSlot(1).set(second);
        ItemStack result = menu.getSlot(2).getItem();
        int cost = menu.getCost();
        body.dbg("anvil " + (combine ? "combine " : "repair ") + EntityBody.idOf(in) + " with " + EntityBody.idOf(second)
                + ": cost " + cost + " levels, level " + me.experience().level());
        if (!result.isEmpty() && cost < 40 && me.experience().level() < cost) levelBlocker = cost;
        if (result.isEmpty() || cost >= 40 || me.experience().level() < cost) {
            giveBack(menu.getSlot(0).getItem());
            giveBack(menu.getSlot(1).getItem());
            return fail(result.isEmpty() ? "an anvil won't do anything with those"
                    : cost >= 40 ? "that's too expensive for an anvil (" + cost + " levels)"
                    : "that costs " + cost + " levels; I'm level " + me.experience().level());
        }
        result = result.copy();
        me.swing(InteractionHand.MAIN_HAND);
        menu.getSlot(2).onTake(fake, result);
        giveBack(menu.getSlot(0).getItem());
        giveBack(menu.getSlot(1).getItem());
        syncBack(fake);
        giveBack(result);
        var enchants = Compat.enchantments(result);
        body.say((combine ? "Combined " : "Repaired ") + words(EntityBody.idOf(result))
                + (enchants.isEmpty() ? "" : ": " + describe(enchants))
                + " for " + cost + " levels. Level " + me.experience().level() + " now.");
        return done(Status.SUCCESS);
    }

    // ---- grindstone ---------------------------------------------------------------------------

    Status grindstone(String item) {
        if (!begin("grindstone|" + item)) return fail("I couldn't get to a grindstone");
        int slot = -1;
        for (int i = 0; i < me.inventory.getContainerSize() && slot < 0; i++) {
            ItemStack s = me.inventory.getItem(i);
            if (!s.isEmpty() && matches(s, item) && !Compat.enchantments(s).isEmpty()) slot = i;
        }
        if (slot < 0) return fail("I've nothing enchanted to grind down" + (item.isEmpty() ? "" : ": no enchanted " + words(item)));
        BlockPos stone = stationFor(Blocks.GRINDSTONE, "minecraft:grindstone", "a grindstone");
        if (stone == null) return done(Status.FAILED);
        if (!at(stone)) return Status.RUNNING;

        slot = -1;
        for (int i = 0; i < me.inventory.getContainerSize() && slot < 0; i++) {
            ItemStack s = me.inventory.getItem(i);
            if (!s.isEmpty() && matches(s, item) && !Compat.enchantments(s).isEmpty()) slot = i;
        }
        if (slot < 0) return fail("I've nothing enchanted to grind down");
        ItemStack in = me.inventory.removeItemNoUpdate(slot);
        ServerPlayer fake = fake();
        var menu = new GrindstoneMenu(0, fake.getInventory(), ContainerLevelAccess.create(body.level(), stone));
        menu.getSlot(0).set(in);
        ItemStack result = menu.getSlot(2).getItem();
        if (result.isEmpty()) { giveBack(in); return fail("a grindstone won't do anything with that"); }
        result = result.copy();
        me.swing(InteractionHand.MAIN_HAND);
        menu.getSlot(2).onTake(fake, result);
        giveBack(menu.getSlot(0).getItem());
        giveBack(menu.getSlot(1).getItem());
        syncBack(fake);
        body.absorbXp(me.getBoundingBox().inflate(3.0), "grindstone");
        giveBack(result);
        body.say("Ground the " + words(EntityBody.idOf(result)) + " clean. Level " + me.experience().level() + " now.");
        return done(Status.SUCCESS);
    }
}
