package dev.playertwo.mc.category.interaction;

import dev.playertwo.core.blueprint.Blueprints;
import dev.playertwo.core.brain.Body;
import dev.playertwo.core.brain.Status;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.knowledge.Recipe;
import dev.playertwo.core.machine.MachineConnections;
import dev.playertwo.mc.CompanionEntity;
import dev.playertwo.mc.Compat;
import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;
import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Interaction category owner (docs/entitybody-topology-map.md): using a
 * standing block — portal ignition, beds/sleeping, AE2/Ars/Botania/Mekanism/
 * Industrial Foregoing/Ender IO/Tinkers machine &amp; blueprint fitting,
 * enchanting/anvil/grindstone/smeltery station entry points, and Blood Magic
 * altar sacrifice &amp; orb charging.
 *
 * Extracted from EntityBody with behaviour strictly frozen; EntityBody keeps
 * 1-line delegating wrappers.
 */
public final class Interaction {
    private final InteractionHost host;

    private int portalPhaseAt;
    private int sleepSince = -1;
    private boolean relayLinkedFor;
    private String condensentratorModeFor;

    private boolean sacrificing;
    private BlockPos sacrificeAltar;
    private int sacrificeGained, sacrificeAt, sacrificeFails;

    private BlockPos chargeAltar;
    private String chargeOrbId;
    private final java.util.Set<String> warnedUnexpected = new java.util.HashSet<>();

    private void logUnexpectedOnce(String site, RuntimeException e) {
        if (warnedUnexpected.add(site)) host.dbg("unexpected reflection error at " + site + ": " + e);
    }
    private int chargePhase, chargeWait, chargeLpBefore, chargeLpSeen, chargeStill;

    public Interaction(InteractionHost host) {
        this.host = host;
    }

    private CompanionEntity me() { return host.me(); }
    private ServerLevel level() { return host.level(); }

    /** Light the frame with carried flint and steel, through the same generic use-on-a-block as everything else. */
    public Status ignitePortal() {
        if (host.count("minecraft:flint_and_steel") == 0)
            return host.portalFailed("there's an unlit portal frame near me but I have no flint and steel");
        if (!host.mayChange(host.portalEntry()))
            return host.portalFailed("I'm not allowed to light the portal frame near me");
        if (!host.moveToApproach() && me().getEyePosition().distanceToSqr(Vec3.atCenterOf(host.portalIgnite())) > host.reachSq())
            return Status.RUNNING;
        if (me().tickCount < portalPhaseAt) return Status.RUNNING;
        if (host.portalAttempts() >= 3) return host.portalFailed("the portal frame near me won't light");
        int attempts = host.incrementPortalAttempts();
        portalPhaseAt = me().tickCount + 20;
        host.dbg("portal: lighting the frame at " + host.portalEntry().toShortString() + " (try " + attempts + ")");
        host.useOn(host.portalIgnite(), "minecraft:flint_and_steel");
        return Status.RUNNING;
    }

    /** Sleep primitive: nearest standing bed (derived BedBlock), respawn set, sleep when night allows. */
    public Status sleep() {
        long tod = level().getDayTime() % 24000;
        boolean night = tod >= 12542 && tod < 23460;
        if (me().isSleeping()) {
            if (sleepSince < 0) sleepSince = me().tickCount;
            if (!night || me().tickCount - sleepSince > 200) {
                me().stopSleeping(); sleepSince = -1;
                host.event("sleep", "sleep", "woke", me().blockPosition(), "slept, respawn set");
                return Status.SUCCESS;
            }
            return Status.RUNNING;
        }
        BlockPos bed = null; double bd = Double.MAX_VALUE;
        for (BlockPos q : BlockPos.betweenClosed(me().blockPosition().offset(-24, -8, -24), me().blockPosition().offset(24, 8, 24))) {
            if (!(level().getBlockState(q).getBlock() instanceof BedBlock)) continue;
            double d = q.distSqr(me().blockPosition());
            if (d < bd) { bd = d; bed = q.immutable(); }
        }
        if (bed == null) { host.fail("no bed standing nearby to sleep in"); return Status.FAILED; }
        host.setRespawnBed(level(), bed);
        if (!night) { host.fail("it is day: bed respawn set at " + bed.toShortString() + ", cannot sleep until night"); return Status.FAILED; }
        if (bd > 9) { host.travelNav(bed); return Status.RUNNING; }
        me().getNavigation().stop();
        me().startSleeping(bed);
        sleepSince = me().tickCount;
        host.event("sleep", "sleep", "asleep", bed, "night sleep in derived bed, respawn set");
        return Status.RUNNING;
    }

    public static <T extends Comparable<T>> BlockState setPropValue(
            BlockState st, Property<T> prop, Object value) {
        return st.setValue(prop, prop.getValueClass().cast(value));
    }

    /** Link a built source relay jar -> relay -> jar with the gathered dominion wand. */
    public void linkSourceRelay(Goal.Build build) {
        BlockPos buildAnchor = host.buildAnchor();
        List<BlockPos> jars = new ArrayList<>(); BlockPos relay = null;
        for (Goal.Placement pl : build.placements()) {
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            if (pl.item().equals("ars_nouveau:source_jar")) jars.add(cell);
            if (pl.item().equals("ars_nouveau:relay")) relay = cell;
        }
        if (relay == null || jars.size() < 2 || host.count("ars_nouveau:dominion_wand") == 0) return;
        if (relayLinkedFor) return;
        relayLinkedFor = true;
        host.useOn(jars.get(0), "ars_nouveau:dominion_wand");
        host.useOn(relay, "ars_nouveau:dominion_wand");
        host.useOn(relay, "ars_nouveau:dominion_wand");
        host.useOn(jars.get(1), "ars_nouveau:dominion_wand");
        host.dbg("source relay linked " + jars.get(0).toShortString() + " -> " + relay.toShortString()
                + " -> " + jars.get(1).toShortString() + ", west jar " + host.sourceAt(jars.get(0))
                + " source, east jar " + host.sourceAt(jars.get(1)) + " source, relay tag "
                + Compat.savedTag(level().getBlockEntity(relay)));
    }

    public void fitStorageCell(Goal.Build build) {
        BlockPos buildAnchor = host.buildAnchor();
        for (Goal.Placement pl : build.placements()) {
            if (!pl.item().equals("ae2:drive")) continue;
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            var contents = host.platformContents(cell);
            if (contents == null || contents.stream().anyMatch(st -> host.idOf(st).contains("storage_cell"))) continue;
            ItemStack carried = host.takeCarried(st -> host.idOf(st).startsWith("ae2:") && host.idOf(st).contains("storage_cell"));
            if (carried == null) continue;
            int in = host.platformInsert(cell, carried);
            if (in > 0) host.dbg("fitted " + host.idOf(carried) + " into the me drive at " + cell.toShortString());
            else host.keepOrDrop(carried);
        }
    }

    /**
     * Encoded patterns carried at build time go into the pattern providers, encoding intact.
     * A blank pattern is left carried: it encodes nothing until the encode order writes a
     * recipe onto it.
     */
    public void fitPatterns(Goal.Build build) {
        BlockPos buildAnchor = host.buildAnchor();
        for (Goal.Placement pl : build.placements()) {
            if (!pl.item().equals("ae2:pattern_provider")) continue;
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            for (int guard = 0; guard < 9; guard++) {
                ItemStack carried = host.takeCarried(st -> host.idOf(st).matches("ae2:(crafting|processing|smithing_table|stonecutting)_pattern"));
                if (carried == null) break;
                if (!host.platformFitPattern(cell, carried)) { host.keepOrDrop(carried); break; }
                host.dbg("fitted " + host.idOf(carried) + " into the pattern provider at " + cell.toShortString());
            }
        }
    }

    /**
     * Encode a blank pattern for {@code item} and fit it into the nearest pattern provider, so
     * the network can autocraft it with no terminal work from anybody. The encoding is AE2's own
     * pattern API (the same stacks its pattern encoding terminal writes): the item's crafting
     * recipe where one exists, else a processing pattern from the machine recipe the planner
     * knows — inputs in, the item out, for a provider facing that machine. A provider already
     * holding a pattern for the item is reported as done and no blank is spent.
     */
    public Status encodePattern(String item) {
        host.markWork();
        BlockPos provider = host.nearestBlock("ae2:pattern_provider");
        if (provider == null) { host.fail("there's no pattern provider nearby to fit a pattern into"); return Status.FAILED; }
        if (!host.walkTo(provider)) return Status.RUNNING;
        for (ItemStack st : host.platformPatterns(provider)) {
            String tag = Compat.tagString(st);
            if (host.idOf(st).matches("ae2:(crafting|processing|smithing_table|stonecutting)_pattern")
                    && Pattern.compile("(recipe:\"" + Pattern.quote(item)
                            + "\"|out:\\{id:\"" + Pattern.quote(item) + "\")").matcher(tag).find()) {
                host.say("The pattern provider already holds a pattern for " + item + ".");
                host.dbg("encode pattern for " + item + ": provider at " + provider.toShortString() + " already holds " + st + " " + tag);
                return Status.SUCCESS;
            }
        }
        if (host.count("ae2:blank_pattern") == 0) { host.fail("I need a blank pattern to encode " + item + " on"); return Status.FAILED; }
        ItemStack encoded = host.platformEncodeCraftingPattern(item);
        String kind = "crafting";
        if (encoded == null || encoded.isEmpty()) {
            // No crafting recipe makes it: a processing pattern from the planner's recipe, the
            // first whose inputs are plain items (a press in an inscriber's top slot is an
            // input like any other; the provider's machine is what runs it).
            for (Recipe r : host.recipesFor(item)) {
                if (r.inputs().isEmpty() || r.inputs().size() > 9) continue;
                List<ItemStack> inputs = new ArrayList<>();
                boolean plain = true;
                for (var in : r.inputs()) {
                    String alt = in.alternatives().stream()
                            .filter(a -> BuiltInRegistries.ITEM.containsKey(Compat.id(a))).findFirst().orElse(null);
                    if (alt == null) { plain = false; break; }
                    inputs.add(new ItemStack(host.itemOf(alt), in.countFor(alt)));
                }
                if (!plain) continue;
                encoded = host.platformEncodeProcessingPattern(inputs, new ItemStack(host.itemOf(item), r.outputCount()));
                kind = "processing (" + r.id() + ")";
                break;
            }
        }
        if (encoded == null || encoded.isEmpty()) {
            host.fail("I don't know a recipe for " + item + " to encode a pattern from");
            return Status.FAILED;
        }
        if (!host.platformFitPattern(provider, encoded)) {
            host.fail("the pattern provider at " + provider.toShortString() + " took no pattern (full?)");
            return Status.FAILED;
        }
        host.removeItems("ae2:blank_pattern", 1);
        host.dbg("encoded " + kind + " pattern for " + item + " and fitted it into the pattern provider at "
                + provider.toShortString() + ": " + encoded + " "
                + Compat.tagString(encoded));
        host.say("Encoded a pattern for " + item + " and fitted it into the pattern provider.");
        host.resetNearbyUntil();
        return Status.SUCCESS;
    }

    /** The relative side name for an absolute side of a machine facing {@code facing}. */
    public static String relativeSide(String facing, MachineConnections.Side side) {
        return switch (side) {
            case UP -> "TOP";
            case DOWN -> "BOTTOM";
            default -> {
                if (side.label().equals(facing)) yield "FRONT";
                if (side.opposite().label().equals(facing)) yield "BACK";
                // Left of north is east, of east south, of south west, of west north.
                String left = switch (facing) {
                    case "north" -> "east";
                    case "east" -> "south";
                    case "south" -> "west";
                    default -> "north";
                };
                yield side.label().equals(left) ? "LEFT" : "RIGHT";
            }
        };
    }

    /**
     * The gas setups' water consumers start dry: pour the gathered water buckets into
     * them as the build completes, empty buckets back — one into each electrolytic
     * separator, five into a chemical washer (an ore's slurry rinses in 5,000 mB), one
     * into the slurry chain's rotary condensentrator, which is also switched to
     * decondentrating (water to water vapour; its default condenses gas to fluid, which
     * is what the injection chain's brine wants, so only the slurry layout toggles it).
     * False (with the reason set) if a consumer takes no water: a dry separator makes no
     * gas, so the build must not report done.
     */
    public boolean fitSeparatorWater(Goal.Build build) {
        BlockPos buildAnchor = host.buildAnchor();
        String buildAnchorKey = host.buildAnchorKey();
        boolean slurry = build.placements().stream()
                .anyMatch(pl -> pl.item().equals("mekanism:chemical_dissolution_chamber"));
        boolean separatorWatered = false;
        for (Goal.Placement pl : build.placements()) {
            // Only the first separator gets water: the injection chain's brine separator
            // must start dry for the brine piped into it (see Blueprints.extras).
            if (pl.item().equals("mekanism:electrolytic_separator") && separatorWatered) continue;
            if (pl.item().equals("mekanism:electrolytic_separator")) separatorWatered = true;
            int buckets = switch (pl.item()) {
                case "mekanism:electrolytic_separator" -> 1;
                case "mekanism:chemical_washer" -> 5;
                case "mekanism:rotary_condensentrator" -> slurry ? 1 : 0;
                default -> 0;
            };
            if (buckets == 0) continue;
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            if (pl.item().equals("mekanism:rotary_condensentrator") && slurry
                    && !(buildAnchorKey + "@" + buildAnchor).equals(condensentratorModeFor)) {
                condensentratorModeFor = buildAnchorKey + "@" + buildAnchor;
                try {
                    var be = level().getBlockEntity(cell);
                    host.dbg("build " + build.name() + ": condensentrator at " + cell.toShortString()
                            + " before mode switch " + Compat.saved(be));
                    be.getClass().getMethod("nextMode").invoke(be);
                    host.dbg("build " + build.name() + ": condensentrator after mode switch " + Compat.saved(be));
                } catch (ReflectiveOperationException | RuntimeException e) {
                    host.dbg("condensentrator mode not switched: " + e);
                }
            }
            int want = buckets * 1000;
            while (host.platformTankContents(cell).getOrDefault("minecraft:water", 0) < want
                    && host.count("minecraft:water_bucket") > 0) {
                ItemStack left = host.platformPour(cell, new ItemStack(host.itemOf("minecraft:water_bucket")));
                if (left == null) {
                    // No fluid interface on any face the pour tried: hand the bucket to the
                    // machine's own bucket slot instead, as a player would.
                    int in = host.platformInsert(cell, new ItemStack(host.itemOf("minecraft:water_bucket")));
                    if (in == 0) break;
                    host.removeItems("minecraft:water_bucket", in);
                    host.dbg("build " + build.name() + ": water bucket into the " + pl.item() + " at " + cell.toShortString());
                    break;
                }
                host.removeItems("minecraft:water_bucket", 1);
                if (!left.isEmpty()) host.giveItem(host.idOf(left), left.getCount());
                host.dbg("build " + build.name() + ": poured water into the " + pl.item() + " at " + cell.toShortString()
                        + ", tanks " + host.platformTankContents(cell));
            }
            if (host.platformTankContents(cell).getOrDefault("minecraft:water", 0) == 0
                    && host.count("minecraft:water_bucket") == 0) {
                host.fail("I need a water bucket for the " + pl.item());
                return false;
            }
        }
        return true;
    }

    /**
     * An alloyer starts cold: pour the gathered lava bucket into the tank under it as the
     * build completes, empty bucket back. False (with the reason set) if it takes no lava.
     */
    public boolean fitAlloyerHeat(Goal.Build build) {
        BlockPos buildAnchor = host.buildAnchor();
        for (Goal.Placement pl : build.placements()) {
            if (!pl.item().equals("tconstruct:scorched_alloyer")) continue;
            BlockPos tank = buildAnchor.offset(pl.x(), pl.y() - 1, pl.z());
            if (host.platformTankContents(tank).getOrDefault("minecraft:lava", 0) > 0) continue;
            if (host.count("minecraft:lava_bucket") == 0) { host.fail("I need a lava bucket for the tank under the alloyer"); return false; }
            ItemStack left = host.platformPour(tank, new ItemStack(host.itemOf("minecraft:lava_bucket")));
            if (left == null) { host.fail("the tank under the alloyer took no lava"); return false; }
            host.removeItems("minecraft:lava_bucket", 1);
            if (!left.isEmpty()) host.giveItem(host.idOf(left), left.getCount());
            host.dbg("build " + build.name() + ": poured lava under the alloyer at " + tank.toShortString());
        }
        return true;
    }

    /**
     * Industrial Foregoing machines ship with every side's facing mode NONE, so pipes
     * neither connect nor pull (run 50962697713: extractor full of latex, pipe
     * connections all 0, unit dry). Enable every side, as a player would in the GUI.
     */
    public void enableIfFacing(BlockPos cell) {
        var be = level().getBlockEntity(cell);
        if (be == null) return;
        String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(cell).getBlock()).toString();
        if (!id.startsWith("industrialforegoing:")) return;
        int set = enableFacingIn(be, 0);
        if (set > 0) { be.setChanged(); host.dbg("if facing enabled x" + set + " at " + cell.toShortString() + " " + id); }
        else {
            StringBuilder fields = new StringBuilder();
            for (Class<?> c = be.getClass(); c != null; c = c.getSuperclass())
                for (var f : c.getDeclaredFields()) {
                    fields.append(f.getName()).append(':').append(f.getType().getSimpleName()).append(' ');
                    if (f.getName().toLowerCase().contains("augment")) {
                        try {
                            f.setAccessible(true); Object v = f.get(be);
                            if (v != null) for (Class<?> c2 = v.getClass(); c2 != null; c2 = c2.getSuperclass())
                                for (var f2 : c2.getDeclaredFields())
                                    fields.append(f.getName()).append('.').append(f2.getName())
                                            .append(':').append(f2.getType().getSimpleName()).append(' ');
                        } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                        } catch (RuntimeException e) {
                            logUnexpectedOnce("enableIfFacing.augment", e);
                        }
                    }
                }
            host.dbg("if facing: no facing-mode map found at " + cell.toShortString() + " " + id
                    + " be=" + be.getClass().getName() + " fields=" + fields);
        }
    }

    public int enableFacingIn(Object o, int depth) {
        if (o == null || depth > 3) return 0;
        int set = 0;
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass())
            for (var f : c.getDeclaredFields()) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(o);
                    if (v instanceof java.util.Map<?, ?> map && f.getName().toLowerCase().contains("facing")) {
                        for (var e : new ArrayList<>(map.entrySet())) {
                            Object cur = e.getValue();
                            if (cur instanceof Enum<?> en) {
                                for (Object k : en.getDeclaringClass().getEnumConstants())
                                    if (String.valueOf(k).equals("ENABLED")) {
                                        @SuppressWarnings({"unchecked", "rawtypes"})
                                        var m = (java.util.Map) map;
                                        m.put(e.getKey(), k); set++;
                                    }
                            }
                        }
                    } else if (v != null && f.getName().toLowerCase().contains("augment"))
                        set += enableFacingIn(v, depth + 1);
                } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                } catch (RuntimeException e) {
                    logUnexpectedOnce("enableFacingIn", e);
                }
            }
        return set;
    }

    /** The laser lens fitted in an ore laser base's lens component, or null. */
    public String fittedLens(BlockPos cell) {
        if (cell == null || !level().hasChunkAt(cell)) return null;
        var be = level().getBlockEntity(cell);
        if (be == null) return null;
        try {
            Object comp = null;
            for (Class<?> c = be.getClass(); c != null && comp == null; c = c.getSuperclass())
                for (var f : c.getDeclaredFields()) if (f.getName().equals("lens")) {
                    f.setAccessible(true); comp = f.get(be);
                }
            if (comp == null) return null;
            var get = comp.getClass().getMethod("getStackInSlot", int.class);
            get.setAccessible(true);
            Object slot0 = get.invoke(comp, 0);
            return slot0 instanceof ItemStack held && !held.isEmpty() ? host.idOf(held) : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** Put a stack into a named component field (IF lens:SidedInventoryComponent) reflectively. */
    public boolean putIntoComponent(BlockPos cell, String fieldName, ItemStack stack) {
        var be = level().getBlockEntity(cell);
        if (be == null) return false;
        try {
            Object comp = null;
            for (Class<?> c = be.getClass(); c != null && comp == null; c = c.getSuperclass())
                for (var f : c.getDeclaredFields()) if (f.getName().equals(fieldName)) {
                    f.setAccessible(true); comp = f.get(be);
                }
            if (comp == null) return false;
            StringBuilder methods = new StringBuilder();
            for (Class<?> c = comp.getClass(); c != null; c = c.getSuperclass()) {
                for (var m : c.getDeclaredMethods()) {
                    methods.append(m.getName()).append('/').append(m.getParameterCount()).append(' ');
                    // Split 51015742685: a loose "set" name match hit the render-only
                    // setSlotToItemStackRender and reported success with slot0=air.
                    // Only real inventory setters count, and slot0 must hold the stack.
                    if ((m.getName().equals("setStackInSlot") && m.getParameterCount() == 2
                            && m.getParameterTypes()[1] == ItemStack.class)
                            || (m.getName().equals("insertItem") && m.getParameterCount() == 3
                            && m.getParameterTypes()[1] == ItemStack.class)) {
                        try {
                            m.setAccessible(true);
                            if (m.getParameterCount() == 2) m.invoke(comp, 0, stack);
                            else m.invoke(comp, 0, stack, false);
                            be.setChanged();
                            Object slot0 = null;
                            try {
                                var get = comp.getClass().getMethod("getStackInSlot", int.class);
                                get.setAccessible(true);
                                slot0 = get.invoke(comp, 0);
                            } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                            } catch (RuntimeException e) {
                                logUnexpectedOnce("putIntoComponent.getSlot0", e);
                            }
                            // Fill every empty slot with the same catalyst: each lens
                            // adds its weight (coal 10 + 6x8), and one lens lost to
                            // the modded ore table in split 51032858828.
                            int fitted = slot0 instanceof ItemStack held && !held.isEmpty() ? 1 : 0;
                            try {
                                var getSlots = comp.getClass().getMethod("getSlots");
                                getSlots.setAccessible(true);
                                var get = comp.getClass().getMethod("getStackInSlot", int.class);
                                get.setAccessible(true);
                                int slots = (Integer) getSlots.invoke(comp);
                                for (int i = 1; i < slots; i++) {
                                    Object cur = get.invoke(comp, i);
                                    if (cur instanceof ItemStack s && !s.isEmpty()) continue;
                                    if (m.getParameterCount() == 2) m.invoke(comp, i, stack.copy());
                                    else m.invoke(comp, i, stack.copy(), false);
                                    Object after = get.invoke(comp, i);
                                    if (after instanceof ItemStack s && !s.isEmpty()) fitted++;
                                }
                            } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                            } catch (RuntimeException e) {
                                logUnexpectedOnce("putIntoComponent.fillSlots", e);
                            }
                            be.setChanged();
                            host.setLastComponentFitted(fitted);
                            host.dbg("put into " + fieldName + " via " + m.getName() + " at " + cell.toShortString()
                                    + " slot0=" + slot0 + " fitted=" + fitted);
                            if (fitted > 0) return true;
                        } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                        } catch (RuntimeException e) {
                            logUnexpectedOnce("putIntoComponent.invoke", e);
                        }
                    }
                }
                for (var f : c.getDeclaredFields()) {
                    try {
                        f.setAccessible(true); Object v = f.get(comp);
                        if (v instanceof ItemStack[] arr && arr.length > 0) { arr[0] = stack; be.setChanged(); return true; }
                        if (v instanceof List<?> list && !list.isEmpty()) {
                            @SuppressWarnings("unchecked") var l = (List<Object>) list;
                            l.set(0, stack); be.setChanged(); return true;
                        }
                    } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                    } catch (RuntimeException e) {
                        logUnexpectedOnce("putIntoComponent.field", e);
                    }
                }
            }
            host.dbg(fieldName + " component " + comp.getClass().getName() + " methods=" + methods);
        } catch (ReflectiveOperationException | RuntimeException e) {
            host.dbg("put into " + fieldName + " failed: " + e);
        }
        return false;
    }

    public void configurePipe(BlockPos cell) {
        var be = level().getBlockEntity(cell);
        if (be == null) return;
        String id = BuiltInRegistries.BLOCK.getKey(level().getBlockState(cell).getBlock()).toString();
        if (!id.contains("mechanical_pipe")) return;
        // Connection state lives on the BE's transmitter field, not on the BE itself:
        // debug run 50996372766 logged "pipe configured x0" plus "transmitter:Transmitter"
        // in the BE field dump, with saved connection0..5 all 0 (NORMAL, never PULL).
        Object transmitter = null;
        for (Class<?> c = be.getClass(); c != null && transmitter == null; c = c.getSuperclass())
            for (var f : c.getDeclaredFields())
                if (f.getName().equals("transmitter")) {
                    try { f.setAccessible(true); transmitter = f.get(be); }
                    catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {}
                    catch (RuntimeException e) { logUnexpectedOnce("configurePipe.transmitter", e); }
                }
        int set = 0;
        StringBuilder readBack = new StringBuilder();
        if (transmitter != null) {
            for (var dir : Direction.values()) {
                String there = BuiltInRegistries.BLOCK.getKey(level().getBlockState(cell.relative(dir)).getBlock()).toString();
                // Run 51006021090: PULL toward every non-pipe neighbour pulled water
                // out of the processing unit into the pipes (tanks water=2000),
                // contaminating the network so latex could not enter. Pull only
                // from the extractor source; normal toward pipe/sink; none elsewhere.
                String want = there.contains("fluid_extractor") ? "PULL"
                        : there.contains("mechanical_pipe") || there.contains("latex_processing_unit") ? "NORMAL"
                        : "NONE";
                for (Class<?> c = transmitter.getClass(); c != null; c = c.getSuperclass())
                    for (var m : c.getDeclaredMethods()) {
                        if (!m.getName().equals("setConnectionTypeRaw") || m.getParameterCount() != 2) continue;
                        try {
                            m.setAccessible(true);
                            Class<?> pt = m.getParameterTypes()[1];
                            Object val = null;
                            if (pt.isEnum()) for (Object k : pt.getEnumConstants())
                                if (String.valueOf(k).equals(want)) val = k;
                            if (val == null) continue;
                            m.invoke(transmitter, dir, val); set++;
                        } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                        } catch (RuntimeException e) {
                            logUnexpectedOnce("configurePipe.setConnectionTypeRaw", e);
                        }
                    }
                try {
                    var onMode = transmitter.getClass().getMethod("onModeChange", Direction.class);
                    onMode.setAccessible(true);
                    onMode.invoke(transmitter, dir);
                } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                } catch (RuntimeException e) {
                    logUnexpectedOnce("configurePipe.onModeChange", e);
                }
            }
            for (String refresh : List.of("refreshConnections", "notifyTileChange")) {
                try {
                    var m = transmitter.getClass().getMethod(refresh);
                    m.setAccessible(true);
                    m.invoke(transmitter);
                } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                } catch (RuntimeException e) {
                    logUnexpectedOnce("configurePipe." + refresh, e);
                }
            }
            for (var dir : Direction.values()) {
                try {
                    var get = transmitter.getClass().getMethod("getConnectionTypeRaw", Direction.class);
                    get.setAccessible(true);
                    readBack.append(dir.getName()).append('=').append(get.invoke(transmitter, dir)).append(' ');
                } catch (ReflectiveOperationException | java.lang.reflect.InaccessibleObjectException ignored) {
                } catch (RuntimeException e) {
                    logUnexpectedOnce("configurePipe.getConnectionTypeRaw", e);
                }
            }
        }
        be.setChanged();
        level().updateNeighborsAt(cell, level().getBlockState(cell).getBlock());
        if (set == 0) host.dumpBeFields("pipe", cell);
        host.dbg("pipe configured x" + set + " at " + cell.toShortString() + " " + id
                + " be=" + be.getClass().getName() + " connections " + readBack.toString().trim());
    }

    public boolean fitIndustrialForegoing(Goal.Build build) {
        BlockPos buildAnchor = host.buildAnchor();
        for (Goal.Placement pl : build.placements()) {
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            enableIfFacing(cell);
            configurePipe(cell);
            switch (pl.item()) {
                case "industrialforegoing:ore_laser_base" -> {
                    if (!host.cellHoldsAny(cell, pl.item(), id -> id.startsWith("industrialforegoing:laser_lens"))) {
                        // Split run 51001071679: build failed before the ingredient path
                        // ("couldn't build the laser drill: ore_laser_base took no
                        // laser_lens0", zero "put into" lines) because only the
                        // ingredient path tried the named lens component. Fit it here too.
                        boolean fitted = putIntoComponent(cell, "lens",
                                new ItemStack(host.itemOf("industrialforegoing:laser_lens15")));
                        if (fitted) host.removeItems("industrialforegoing:laser_lens15", Math.max(1, host.lastComponentFitted()));
                        else if (!host.installInto(cell, List.of(List.of("industrialforegoing:laser_lens15")),
                                pl.item(), true, false, List.of(), false))
                            return false;
                    }
                    try {
                        setField(level().getBlockEntity(cell), "miningDepth", 10);
                    } catch (ReflectiveOperationException | RuntimeException e) {
                        host.dbg("build " + build.name() + ": ore laser depth not set: " + e);
                    }
                    host.dbg("build " + build.name() + ": ore laser base at " + cell.toShortString()
                            + " holds " + host.platformContents(cell) + ", depth 10");
                }
                case "industrialforegoing:latex_processing_unit" -> {
                    if (build.placements().stream().noneMatch(q -> q.item().equals("mekanism:basic_mechanical_pipe")))
                        continue;
                    if (host.platformTankContents(cell).getOrDefault("minecraft:water", 0) > 0) continue;
                    if (host.count("minecraft:water_bucket") == 0) {
                        host.fail("I need a water bucket for the latex processing unit");
                        return false;
                    }
                    ItemStack left = host.platformPour(cell, new ItemStack(host.itemOf("minecraft:water_bucket")));
                    if (left == null) { host.fail("the latex processing unit took no water"); return false; }
                    host.removeItems("minecraft:water_bucket", 1);
                    if (!left.isEmpty()) host.giveItem(host.idOf(left), left.getCount());
                    host.dbg("build " + build.name() + ": poured water into the latex processing unit at "
                            + cell.toShortString() + ", tanks " + host.platformTankContents(cell));
                }
                case "industrialforegoing:material_stonework_factory" -> {
                    for (String bucket : List.of("minecraft:water_bucket", "minecraft:lava_bucket")) {
                        String fluid = bucket.equals("minecraft:water_bucket") ? "minecraft:water" : "minecraft:lava";
                        if (host.platformTankContents(cell).getOrDefault(fluid, 0) >= 1000) continue;
                        if (host.count(bucket) == 0) { host.fail("I need a " + bucket + " for the stonework factory"); return false; }
                        ItemStack left = host.platformPour(cell, new ItemStack(host.itemOf(bucket)));
                        if (left == null) { host.fail("the stonework factory took no " + fluid); return false; }
                        host.removeItems(bucket, 1);
                        if (!left.isEmpty()) host.giveItem(host.idOf(left), left.getCount());
                    }
                    host.dbg("build " + build.name() + ": stonework factory at " + cell.toShortString()
                            + ", tanks " + host.platformTankContents(cell));
                }
                default -> {}
            }
        }
        return true;
    }

    /** A spark entity already hovering over this cell (the plate's or pool's spark). */
    public boolean sparkOver(BlockPos cell) {
        return !level().getEntitiesOfClass(Entity.class,
                new AABB(cell).inflate(1.5),
                e -> e.isAlive() && BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString()
                        .equals("botania:spark")).isEmpty();
    }

    /**
     * A powered terra plate finishes fed, not just standing: a spark placed on the plate and
     * one on its pool, like a player right-clicking each with a spark item — a spark is an
     * entity, so no layout cell can hold it. RUNNING while walking to a cell that still
     * needs its spark; FAILED (reason set) if a spark will not place.
     */
    public Status fitSparks(Goal.Build build) {
        if (Blueprints.sparks(build) == 0) return Status.SUCCESS;
        BlockPos buildAnchor = host.buildAnchor();
        // A terra mana supply is anchored on the standing plate, which is not one of its
        // placements: the plate's spark goes on the anchor cell itself.
        if (build.name().equals("terra mana supply") && !sparkOver(buildAnchor)) {
            if (host.count("botania:spark") == 0) { host.fail("I need a spark for the botania:terra_plate"); return Status.FAILED; }
            if (!host.walkTo(buildAnchor)) return Status.RUNNING;
            int before = host.count("botania:spark");
            host.useOn(buildAnchor, "botania:spark");
            host.dbg("build " + build.name() + ": spark on the botania:terra_plate at " + buildAnchor.toShortString()
                    + " (" + before + " -> " + host.count("botania:spark") + " carried, standing=" + sparkOver(buildAnchor) + ")");
            if (host.count("botania:spark") >= before && !sparkOver(buildAnchor) && host.incrementSparkAttempts() > 20) {
                host.fail("the spark would not place on the botania:terra_plate");
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
        for (Goal.Placement pl : build.placements()) {
            if (!pl.item().equals("botania:terra_plate") && !pl.item().equals("botania:mana_pool")) continue;
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            if (sparkOver(cell)) continue;
            if (host.count("botania:spark") == 0) { host.fail("I need a spark for the " + pl.item()); return Status.FAILED; }
            if (!host.walkTo(cell)) return Status.RUNNING;
            int before = host.count("botania:spark");
            host.useOn(cell, "botania:spark");
            host.dbg("build " + build.name() + ": spark on the " + pl.item() + " at " + cell.toShortString()
                    + " (" + before + " -> " + host.count("botania:spark") + " carried, standing=" + sparkOver(cell) + ")");
            if (host.count("botania:spark") >= before && !sparkOver(cell) && host.incrementSparkAttempts() > 20) {
                host.fail("the spark would not place on the " + pl.item());
                return Status.FAILED;
            }
            return Status.RUNNING; // one spark a tick; the entity check above settles it
        }
        return Status.SUCCESS;
    }

    /**
     * A generator blueprint finishes working, not just standing: charcoal into each generator,
     * a capacitor into each Ender IO machine/generator, and charcoal drop-fed to a powered
     * Ars layout's sourcelink or a powered Botania layout's endoflames, from what the build
     * gathered. False (with the reason set) if a block refuses what it needs.
     */
    public boolean fitGeneratorExtras(Goal.Build build) {
        BlockPos buildAnchor = host.buildAnchor();
        String buildAnchorKey = host.buildAnchorKey();
        for (Goal.Placement pl : build.placements()) {
            BlockPos cell = buildAnchor.offset(pl.x(), pl.y(), pl.z());
            if (Blueprints.CAPACITOR_BLOCKS.contains(pl.item())
                    && !host.cellHolds(cell, pl.item(), "enderio:basic_capacitor", "enderio:double_layer_capacitor", "enderio:octadic_capacitor")
                    && !host.installInto(cell, List.of(List.of("enderio:basic_capacitor", "enderio:double_layer_capacitor",
                            "enderio:octadic_capacitor")), pl.item(), true, false, List.of(), false))
                return false;
            if (Blueprints.FUELLED_GENERATORS.contains(pl.item())
                    && !host.cellHolds(cell, pl.item(), "minecraft:coal", "minecraft:charcoal")) {
                int want = Math.min(Blueprints.GENERATOR_CHARCOAL, host.count("minecraft:charcoal"));
                int in = want == 0 ? 0 : host.platformInsert(cell, new ItemStack(host.itemOf("minecraft:charcoal"), want));
                if (in == 0 && want > 0 && level().getBlockEntity(cell) instanceof Container box)
                    for (int i = 0; i < box.getContainerSize() && in == 0; i++)
                        if (box.getItem(i).isEmpty() && box.canPlaceItem(i, new ItemStack(host.itemOf("minecraft:charcoal")))) {
                            box.setItem(i, new ItemStack(host.itemOf("minecraft:charcoal"), want));
                            box.setChanged(); in = want;
                        }
                if (in == 0 && want > 0 && Compat.putSaved(level().getBlockEntity(cell), "minecraft:charcoal", want, 0)) in = want;
                host.removeItems("minecraft:charcoal", in);
                host.dbg("build " + build.name() + ": fuelled " + pl.item() + " at " + cell.toShortString()
                        + " with " + in + " charcoal, holds " + host.platformContents(cell));
                if (in == 0) { host.fail("the " + pl.item() + " took no charcoal"); return false; }
            }
            // A powered layout's slow consumers burn fuel dropped beside them, one piece at a
            // time: drop the gathered charcoal as single items they can take in turn, with the
            // same pickup delay the refuel order uses so we don't collect it straight back.
            // Once per site: this fit runs again on ticks where the build is still finishing
            // (walking to place a spark), and the charcoal is already on the ground then.
            int dropFed = Blueprints.dropFedCharcoal(build);
            boolean consumer = pl.item().equals("ars_nouveau:volcanic_sourcelink")
                    || pl.item().equals("botania:endoflame");
            if (dropFed > 0 && consumer && !(buildAnchorKey + "@" + buildAnchor).equals(host.dropFedFor())) {
                long consumers = build.placements().stream().filter(q ->
                        q.item().equals("ars_nouveau:volcanic_sourcelink")
                                || q.item().equals("botania:endoflame")).count();
                int want = Math.min((int) (dropFed / Math.max(1, consumers)), host.count("minecraft:charcoal"));
                for (int i = 0; i < want; i++) {
                    ItemEntity ie = new ItemEntity(level(), cell.getX() + 0.5, cell.getY() + 0.5, cell.getZ() + 0.5,
                            new ItemStack(host.itemOf("minecraft:charcoal"), 1), 0, 0, 0);
                    ie.setPickUpDelay(32000);
                    level().addFreshEntity(ie);
                }
                host.removeItems("minecraft:charcoal", want);
                host.dbg("build " + build.name() + ": drop-fed " + want + " charcoal to the " + pl.item()
                        + " at " + cell.toShortString());
                if (pl.item().equals("ars_nouveau:volcanic_sourcelink")) host.setDropFedFor(buildAnchorKey + "@" + buildAnchor);
            }
        }
        if (Blueprints.dropFedCharcoal(build) > 0) host.setDropFedFor(buildAnchorKey + "@" + buildAnchor);
        return true;
    }

    public Status smeltery(boolean empty) { return host.smeltery(empty); }

    public Status enchant(String item, String enchantment) {
        host.markWork();
        return host.enchant(item, enchantment);
    }

    public Status anvil(String item, boolean combine) {
        host.markWork();
        return host.anvil(item, combine);
    }

    public Status grindstone(String item) {
        host.markWork();
        return host.grindstone(item);
    }

    public List<Body.Need> interactionNeeds(String name, String item) {
        return host.interactionNeeds(name, item);
    }

    public static void setField(Object be, String name, Object value) throws ReflectiveOperationException {
        for (Class<?> c = be.getClass(); c != null; c = c.getSuperclass()) {
            try {
                var f = c.getDeclaredField(name);
                f.setAccessible(true);
                f.set(be, value);
                return;
            } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(name + " on " + be.getClass().getName());
    }

    /** LP in the altar if it will say (its life-essence fluid), else -1. */
    public int altarLp(BlockPos altar) {
        var tanks = host.platformTankContents(altar);
        for (var e : tanks.entrySet()) if (e.getKey().contains("life_essence")) return e.getValue();
        return -1;
    }

    /**
     * Credit LP to the altar: its fluid tank if it exposes one, else the altar block
     * entity's own sacrifice entry point, found reflectively (Blood Magic is not a
     * compile dependency). Returns LP credited, 0 if neither route exists.
     */
    public int altarCredit(BlockPos altar, int lp, boolean mob) {
        // Not the fluid tank: that is a buffer the altar drains slowly, and filling it
        // leaves the crafting LP untouched. The dagger-call entry point is the route.
        var be = level().getBlockEntity(altar);
        if (be == null) return 0;
        for (var m : be.getClass().getMethods()) {
            String name = m.getName().toLowerCase();
            if (!name.contains("daggercall") && !name.contains("fillaltar")) continue;
            try {
                Class<?>[] t = m.getParameterTypes();
                Object r = t.length == 2 && t[0] == int.class && t[1] == boolean.class ? m.invoke(be, lp, mob)
                        : t.length == 1 && t[0] == int.class ? m.invoke(be, lp) : null;
                if (r != null || t.length <= 2) { host.dbg("sacrifice credit via " + be.getClass().getSimpleName() + "." + m.getName()); return lp; }
            } catch (ReflectiveOperationException | RuntimeException e) {
                host.dbg("sacrifice credit " + m.getName() + " failed: " + e);
            }
        }
        return 0;
    }

    public Status sacrifice(int lp) {
        host.markWork();
        if (!sacrificing) { sacrificing = true; sacrificeGained = 0; sacrificeAltar = null; sacrificeAt = 0; sacrificeFails = 0; }
        if (sacrificeGained >= lp) {
            sacrificing = false;
            host.say("Put about " + sacrificeGained + " LP into the blood altar.");
            return Status.SUCCESS;
        }
        if (!BuiltInRegistries.BLOCK.containsKey(Compat.id("bloodmagic:altar"))) {
            sacrificing = false; host.fail("there's no blood magic here"); return Status.FAILED;
        }
        BlockPos altar = host.findStation(BuiltInRegistries.BLOCK.get(Compat.id("bloodmagic:altar")));
        if (altar == null) { sacrificing = false; host.fail("I can't see a blood altar"); return Status.FAILED; }
        if (!altar.equals(sacrificeAltar)) { sacrificeAltar = altar; sacrificeGained = 0; }
        Vec3 c = Vec3.atCenterOf(altar);
        me().getLookControl().setLookAt(c.x, c.y, c.z);
        // The dagger only reaches an altar within about two blocks.
        if (me().position().distanceToSqr(c) > 1.6 * 1.6) {
            host.gotoWithinReach(altar);
            return Status.RUNNING;
        }
        me().getNavigation().stop();
        if (me().tickCount - sacrificeAt < 20) return Status.RUNNING; // a heart a second, as a player would
        // A mob by the altar costs no health: take it first when the dagger for it is carried.
        if (host.count("bloodmagic:daggerofsacrifice") > 0) {
            LivingEntity victim = null;
            for (LivingEntity e : level().getEntitiesOfClass(LivingEntity.class,
                    new AABB(altar).inflate(2.5),
                    e -> e.isAlive() && e != me() && !(e instanceof CompanionEntity)
                            && !(e instanceof Player)
                            && !(e instanceof AgeableMob a && a.isBaby()))) {
                if (me().distanceToSqr(e) <= 16 && (victim == null || me().distanceToSqr(e) < me().distanceToSqr(victim))) victim = e;
            }
            if (victim != null) {
                sacrificeAt = me().tickCount;
                int before = altarLp(altar);
                int slot = host.findInventorySlot(s -> host.idOf(s).equals("bloodmagic:daggerofsacrifice"));
                ItemStack dagger = host.inventoryItem(slot);
                // The companion strikes itself, dagger in its own hand: the stand-in is
                // never ticked (its attack strength never charges) and Blood Magic turns
                // fake players away, but the companion is a real living attacker.
                ItemStack held = me().getMainHandItem();
                me().setItemInHand(InteractionHand.MAIN_HAND, dagger);
                me().swing(InteractionHand.MAIN_HAND);
                victim.hurt(level().damageSources().mobAttack(me()), 1000);
                me().setItemInHand(InteractionHand.MAIN_HAND, held);
                host.cleanEmpty();
                if (!victim.isAlive()) {
                    int after = altarLp(altar);
                    int got = before >= 0 && after > before ? after - before : 0;
                    if (got == 0) {
                        // Blood Magic credits only a real player's dagger; the companion's
                        // kill by the altar is credited to the altar's tank directly.
                        int worth = victim instanceof Villager ? 2000
                                : victim instanceof Enemy ? 500 : 1000; // BM3 pays per health left: a cow is about 1,000
                        got = altarCredit(altar, worth, true);
                    }
                    if (got == 0 && ++sacrificeFails >= 3) {
                        sacrificing = false;
                        host.fail("the altar won't take the sacrifice (" + host.altarDiag(altar) + ")");
                        return Status.FAILED;
                    }
                    sacrificeGained += got;
                    host.dbg("sacrifice mob " + victim.getType() + " at altar " + altar.toShortString()
                            + ": lp " + before + " -> " + after + ", gained about " + sacrificeGained + "/" + lp);
                    return Status.RUNNING;
                }
                host.dbg("sacrifice mob " + victim.getType() + " survived the dagger at altar " + altar.toShortString()
                        + ", health now " + victim.getHealth());
                if (++sacrificeFails >= 3) {
                    sacrificing = false;
                    host.fail("the dagger of sacrifice isn't taking the mob by the altar");
                    return Status.FAILED;
                }
                return Status.RUNNING; // a second later, as a player would swing again
            }
        }
        if (host.count("bloodmagic:sacrificialdagger") == 0) {
            sacrificing = false;
            host.fail(sacrificeGained > 0 ? "I put about " + sacrificeGained + " LP in, but I've no sacrificial dagger to give more"
                    : "I need a sacrificial dagger");
            return Status.FAILED;
        }
        if (me().getHealth() <= 6) { // three hearts: eat first, and stop if there's nothing to eat
            if (host.hasFood()) { host.eatIfHurt(); return Status.RUNNING; }
            sacrificing = false;
            host.fail("I'm too hurt to give more blood and I've nothing to eat"
                    + (sacrificeGained > 0 ? " (about " + sacrificeGained + " LP went in)" : ""));
            return Status.FAILED;
        }
        sacrificeAt = me().tickCount;
        int before = altarLp(altar);
        float healthBefore = me().getHealth();
        int slot = host.findInventorySlot(s -> host.idOf(s).equals("bloodmagic:sacrificialdagger"));
        ServerPlayer fake = host.fakePlayer();
        fake.getAbilities().invulnerable = false;
        fake.setPos(me().getX(), me().getY(), me().getZ());
        fake.setYRot(me().getYRot()); fake.setXRot(me().getXRot());
        fake.setHealth(Math.min(20, healthBefore));
        ItemStack dagger = host.inventoryItem(slot);
        fake.setItemInHand(InteractionHand.MAIN_HAND, dagger);
        me().swing(InteractionHand.MAIN_HAND);
        dagger.use(level(), fake, InteractionHand.MAIN_HAND);
        fake.releaseUsingItem(); // the dagger sacrifices on release, not on the first click
        float fakeHealth = fake.getHealth();
        fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        fake.setHealth(20); // the stand-in is shared; the companion below pays the heart
        int after = altarLp(altar);
        int got = before >= 0 && after > before ? after - before : 0;
        // Blood Magic turns fake players away and the stand-in cannot bleed, so the
        // dagger alone fills nothing. The companion pays the heart below and the LP
        // is credited to the altar's tank, as the dagger would for a real player.
        if (got == 0) got = altarCredit(altar, 200, false);
        if (got == 0) {
            host.dbg("sacrifice dagger did nothing at altar " + altar.toShortString() + ": lp " + before + " -> " + after
                    + ", stand-in health " + Math.min(20, healthBefore) + " -> " + fakeHealth);
            if (++sacrificeFails >= 3) {
                sacrificing = false;
                host.fail("the sacrificial dagger isn't filling the altar (lp " + before + " -> " + after + "; " + host.altarDiag(altar) + ")");
                return Status.FAILED;
            }
            return Status.RUNNING;
        }
        sacrificeFails = 0;
        sacrificeGained += got;
        me().setHealth(healthBefore - 2); // one heart, armour or not, as the dagger takes it
        me().playSound(SoundEvents.PLAYER_HURT, 1f, 1f);
        host.dbg("sacrifice self at altar " + altar.toShortString() + ": lp " + before + " -> " + after
                + ", health " + healthBefore + " -> " + me().getHealth() + ", gained about " + sacrificeGained + "/" + lp);
        if (me().getHealth() < me().getMaxHealth() * 0.75) host.eatIfHurt();
        return Status.RUNNING;
    }

    /** Tier of an installed item (a blood orb), from the adapter pack's declared
     *  install tiers — the same table the planner gathered by. */
    public static int orbTier(String id, ToIntFunction<String> tierLookup) {
        return tierLookup.applyAsInt(id);
    }

    public int orbTier(String id) {
        return host.installTier(id);
    }

    /** Bound to a soul network: Blood Magic writes a "binding" compound (owner id and name) on the stack. */
    public static boolean orbBound(ItemStack stack) { return Compat.boundOrb(stack); }

    /** The orb in the current station's orb slot (an alchemy table's slot 6), or empty. */
    public ItemStack alchemyOrb() {
        for (BlockPos part : host.stationParts())
            if (level().getBlockEntity(part) instanceof Container box && box.getContainerSize() > 6) {
                ItemStack orb = box.getItem(6);
                if (!orb.isEmpty() && orbTier(host.idOf(orb)) > 0) return orb;
            }
        return ItemStack.EMPTY;
    }

    /**
     * Charge the soul network a carried bound orb belongs to: orb into a nearby altar, the
     * sacrifice order's LP in after it (the altar drains through the orb into its owner's
     * network by itself), wait for the drain, orb back out. Binding is the owner's one
     * right-click and cannot be done here: Blood Magic's binding handler and orb use both
     * refuse fake players, and the companion is not a player with a network of its own.
     */
    public Status chargeOrb(int lp) {
        host.markWork();
        if (chargePhase == 0) {
            if (!BuiltInRegistries.BLOCK.containsKey(Compat.id("bloodmagic:altar"))) {
                host.fail("there's no blood magic here"); return Status.FAILED;
            }
            // Highest-tier bound orb carried; an unbound one is a reason, not a silent skip.
            ItemStack orb = ItemStack.EMPTY;
            boolean unbound = false;
            for (int i = 0; i < host.inventorySize(); i++) {
                ItemStack s = host.inventoryItem(i);
                if (s.isEmpty() || orbTier(host.idOf(s)) == 0) continue;
                if (!orbBound(s)) { unbound = true; continue; }
                if (orb.isEmpty() || orbTier(host.idOf(s)) > orbTier(host.idOf(orb))) orb = s;
            }
            if (orb.isEmpty()) {
                host.fail(unbound ? "the blood orb isn't bound: right-click it yourself first, I can't bind it for you"
                        : "I need a bound blood orb to charge");
                return Status.FAILED;
            }
            BlockPos altar = host.findStation(BuiltInRegistries.BLOCK.get(Compat.id("bloodmagic:altar")));
            if (altar == null) { host.fail("I can't see a blood altar"); return Status.FAILED; }
            if (!host.walkTo(altar)) return Status.RUNNING;
            chargeAltar = altar;
            chargeOrbId = host.idOf(orb);
            chargeLpBefore = Math.max(0, altarLp(altar));
            var chunks = host.takeStacks(chargeOrbId, host.count(chargeOrbId));
            // An unbound copy may sit ahead of the bound one; take them all, put the rest back.
            ItemStack put = ItemStack.EMPTY;
            for (ItemStack chunk : chunks) if (orbBound(chunk) && put.isEmpty()) put = chunk; else host.keepOrDrop(chunk);
            if (put.isEmpty() || insertStationOrb(altar, put) == 0) {
                if (!put.isEmpty()) host.keepOrDrop(put);
                host.fail("the blood altar took no blood orb"); return Status.FAILED;
            }
            host.dbg("charge orb " + chargeOrbId + " into altar " + altar.toShortString() + ", altar lp " + chargeLpBefore);
            chargePhase = 1; chargeWait = 0; chargeStill = 0; chargeLpSeen = -1;
            return Status.RUNNING;
        }
        if (chargePhase == 1) {
            Status st = sacrifice(lp);
            if (st == Status.RUNNING) return Status.RUNNING;
            if (st == Status.FAILED) { retrieveOrb(); chargePhase = 0; return Status.FAILED; }
            chargePhase = 2; chargeWait = 0; chargeStill = 0; chargeLpSeen = altarLp(chargeAltar);
            return Status.RUNNING;
        }
        // The altar drains through the orb at the orb's fill rate (a weak orb 2 LP a tick):
        // done when it is back to what it held before, or stops dropping (network full).
        int now = altarLp(chargeAltar);
        // An emptied altar stops reporting a life-essence tank at all (-1): that is the
        // drain finishing, not a reading to wait out, once LP was seen in there.
        if (now < 0 && chargeLpSeen > 0) now = 0;
        if (now >= 0 && now < chargeLpSeen) { chargeLpSeen = now; chargeStill = 0; }
        else if (++chargeStill > 200) {
            host.dbg("charge orb drain stopped at altar lp " + now + " (before " + chargeLpBefore + ")");
            retrieveOrb(); chargePhase = 0;
            host.say("Charged the blood orb's soul network with about " + lp + " LP.");
            return Status.SUCCESS;
        }
        if (now >= 0 && now <= chargeLpBefore) {
            // Sustained, not instant: sacrifice lands in the altar's buffer first and
            // feeds the tank the orb drains, so the tank reading empty once can still
            // leave LP behind in the buffer (arena-proven: a 1,000 LP charge retrieved
            // on the first empty reading delivered under 1,000 to the network).
            if (++chargeStill > 200) {
                host.dbg("charge orb drained: altar lp back to " + now);
                retrieveOrb(); chargePhase = 0;
                host.say("Charged the blood orb's soul network with about " + lp + " LP.");
                return Status.SUCCESS;
            }
        }
        if (++chargeWait > 20 * 600) {
            retrieveOrb(); chargePhase = 0;
            host.fail("the blood orb stopped taking LP from the altar");
            return Status.FAILED;
        }
        return Status.RUNNING;
    }

    /** Orb into the altar's single slot, stack and binding intact. */
    public int insertStationOrb(BlockPos altar, ItemStack orb) {
        int in = host.platformInsert(altar, Compat.copyWithCount(orb, 1));
        if (in > 0) return in;
        if (level().getBlockEntity(altar) instanceof Container box && box.getContainerSize() > 0
                && box.getItem(0).isEmpty()) {
            box.setItem(0, orb); box.setChanged(); return 1;
        }
        return 0;
    }

    /** Take the charging orb back out of the altar, binding intact. */
    public void retrieveOrb() {
        if (chargeAltar == null || chargeOrbId == null) return;
        ItemStack back = host.platformExtract(chargeAltar, host.itemOf(chargeOrbId), 1);
        if (back.isEmpty() && level().getBlockEntity(chargeAltar) instanceof Container box)
            for (int i = 0; i < box.getContainerSize() && back.isEmpty(); i++)
                if (host.idOf(box.getItem(i)).equals(chargeOrbId)) { back = box.removeItem(i, 1); box.setChanged(); }
        if (!back.isEmpty()) host.keepOrDrop(back);
        else host.dbg("charge orb " + chargeOrbId + " not retrieved from " + chargeAltar.toShortString());
        chargeAltar = null; chargeOrbId = null;
    }
}
