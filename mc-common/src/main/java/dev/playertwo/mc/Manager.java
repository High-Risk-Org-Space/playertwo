package dev.playertwo.mc;

import dev.playertwo.core.brain.Manage;
import dev.playertwo.core.brain.CommandParser;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.progress.Progress;
import dev.playertwo.core.storage.Storage;
import dev.playertwo.core.work.Jobs;
import dev.playertwo.core.work.Order;
import dev.playertwo.core.work.Orders;
import dev.playertwo.core.work.Schedule;
import dev.playertwo.core.work.Spot;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/** Carrying out the management side of chat: places, work orders, schedules, stock rules, chest marks and so on. */
final class Manager {
    private Manager() {}

    /** Where "here" is: the block the player is looking at if any, else where they stand; the companion for the console. */
    private static Spot here(ServerPlayer sender, CompanionEntity c, boolean looked) {
        if (sender == null) return WorldData.spot((ServerLevel) c.level(), c.blockPosition());
        if (looked && sender.pick(6.0, 0f, false) instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK)
            return WorldData.spot(sender.serverLevel(), hit.getBlockPos());
        return WorldData.spot(sender.serverLevel(), sender.blockPosition());
    }

    static String apply(ServerPlayer sender, CompanionEntity c, Manage m) {
        String said = "<" + c.getName().getString() + "> ";
        var data = WorldData.get(c.level().getServer());
        Orders orders = data.orders(c.dataOwner());
        Storage storage = data.storage(c.dataOwner());
        switch (m.verb()) {
            case STATUS: return said + status(c);
            case WHY: return said + why(c);
            case SKIP: c.brain().skip(); return said + CompanionChat.describe(c.brain().goal());
            case MARK: {
                Spot at = here(sender, c, false);
                orders.place(m.name(), at); data.changed();
                return said + "Marked " + m.name() + " at " + at.show() + ".";
            }
            case FORGET: { boolean had = orders.forget(m.name()); data.changed(); return said + (had ? "Forgot " + m.name() + "." : "I don't know that place."); }
            case PLACES: {
                StringJoiner j = new StringJoiner("; ");
                orders.places().forEach((k, v) -> j.add(k + " (" + v.show() + ")"));
                return said + (j.length() == 0 ? "No places marked." : j.toString());
            }
            case ORDER_ADD: {
                Spot at;
                if (m.value().isEmpty()) at = here(sender, c, false);
                else {
                    var place = orders.place(m.value());
                    if (place.isEmpty()) return said + "I don't know a place called " + m.value() + ".";
                    at = place.get();
                }
                Order o = orders.add(m.name(), at, m.number());
                data.changed();
                if (!(c.brain().goal() instanceof Goal.Duty)) c.brain().setGoal(new Goal.Duty());
                String need = Jobs.FILTERED.contains(m.name()) ? " Tell me what: order only <item>." : Jobs.LINKED.contains(m.name()) ? " Tell me where to: order link <place>." : "";
                return said + "Order " + o.describe() + "." + need;
            }
            case ORDERS: {
                StringJoiner j = new StringJoiner("; ");
                orders.all().forEach(o -> j.add(o.describe()));
                return said + (j.length() == 0 ? "No work orders." : j.toString());
            }
            case ORDER_REMOVE: {
                if (m.value().equals("all")) {
                    // Test servers run several ownerless companions in one world. Their orders share
                    // the NOBODY list, so clearing "all" from one plot wiped a sibling plot's orders.
                    // Only drop orders centred within this plot (256 blocks of this companion).
                    if (TickSprint.testMode()) {
                        var here = c.blockPosition();
                        var ids = new java.util.ArrayList<Integer>();
                        for (var o : orders.all()) {
                            var at = WorldData.pos(o.at());
                            if (at.distSqr(here) <= 256 * 256) ids.add(o.id());
                        }
                        for (int id : ids) orders.remove(id);
                    } else orders.clear();
                    data.changed(); return said + "All work orders removed.";
                }
                boolean had = orders.remove(m.number()); data.changed(); return said + (had ? "Order removed." : "There's no order #" + m.number() + "."); }
            case ORDER_SET: {
                Optional<Order> found = m.number() == 0 ? orders.last() : orders.get(m.number());
                if (found.isEmpty()) return said + "There's no such order.";
                Order o = change(found.get(), m.name(), m.value(), orders);
                if (o == null) return said + "I didn't understand that.";
                orders.put(o); data.changed();
                return said + "Order " + o.describe() + ".";
            }
            case SCHEDULE:
                c.brain().schedule(Schedule.valueOf(m.value().toUpperCase(Locale.ROOT)));
                return said + "Schedule: " + m.value() + ".";
            case KEEP: {
                var id = parser().resolve(m.name());
                if (id.isEmpty()) return said + "I don't know what " + m.name() + " is.";
                storage.keep(id.get(), Math.min(2304, m.number())); data.changed();
                return said + "I'll keep " + m.number() + " x " + id.get() + " on hand.";
            }
            case UNKEEP: {
                var id = parser().resolve(m.name());
                if (id.isEmpty()) return said + "I don't know what " + m.name() + " is.";
                storage.keep(id.get(), 0); data.changed();
                return said + "Not keeping " + id.get() + " any more.";
            }
            case CHEST: {
                Spot at = here(sender, c, true);
                BlockPos p = WorldData.pos(at);
                ServerLevel level = WorldData.level(c.level().getServer(), at);
                if (level == null || !Containers.isStorage(level, p)) return said + "Look at a container when you say that.";
                Storage.Mark mark = m.value().startsWith("deposit") ? Storage.Mark.DEPOSIT : m.value().startsWith("exclude") ? Storage.Mark.EXCLUDED : Storage.Mark.NONE;
                Containers.observe(level, p, c.dataOwner());
                storage.mark(at, mark); data.changed();
                return said + (mark == Storage.Mark.DEPOSIT ? "I'll put things in that one." : mark == Storage.Mark.EXCLUDED ? "I'll leave that one alone." : "That one is ordinary again.");
            }
            case ROLE:
                c.role(CompanionEntity.Role.valueOf(m.value().toUpperCase(Locale.ROOT)));
                return said + "Role: " + m.value() + ".";
            case SKIN: {
                int n = m.value().matches("\\d+") ? Math.min(16, Integer.parseInt(m.value())) : m.value().equals("auto") ? 0 : -1;
                if (n < 0) return said + "Pick a skin from 1 to 16, or auto.";
                c.setSkin(n);
                return said + "How do I look?";
            }
            case REVIVE: return sender == null ? said + "Only my owner can do that." : Graves.revive(sender, 0);
            case GRAVE: return sender == null ? said + "Only my owner can ask that." : Graves.list(sender);
            case GAME:
                if (sender == null) return said + "I need someone to play with.";
                PageMenu.open(sender, c, PageMenu.Page.GAME);
                return said + "Your move.";
            default: return said + "I didn't understand that.";
        }
    }

    private static CommandParser parser() { return KnowledgeLoader.parser(); }

    private static Order change(Order o, String what, String value, Orders orders) {
        try {
            switch (what) {
                case "priority": return o.withPriority(Integer.parseInt(value.trim()));
                case "radius": return o.withRadius(Integer.parseInt(value.trim()));
                case "count": return o.withCount(Integer.parseInt(value.trim()));
                case "redstone": return o.withRedstone(value.trim().equals("on"));
                case "for": return o.withCompanion(value.trim().matches("any(one)?") ? 0 : Integer.parseInt(value.trim().replaceAll("\\D", "")));
                case "link": return orders.place(value.trim()).map(o::withLink).orElse(null);
                case "only": case "except": {
                    List<String> ids = new ArrayList<>();
                    for (String name : value.split("\\s*,\\s*")) {
                        if (name.equals("anything") || name.equals("nothing")) return o.withFilter(List.of(), false);
                        var id = name.endsWith(":*") ? Optional.of(name) : parser().resolve(name);
                        if (id.isEmpty()) return null;
                        ids.add(id.get());
                    }
                    return o.withFilter(ids, what.equals("except"));
                }
                default: return null;
            }
        } catch (NumberFormatException e) { return null; }
    }

    /** Why it is doing what it is doing, in plain words (positions and the like are in the debug log). */
    static String why(CompanionEntity c) {
        var brain = c.brain();
        var goal = brain.goal();
        boolean showLast = goal instanceof Goal.Follow || goal instanceof Goal.Stay || goal instanceof Goal.Duty;
        String problem = !c.body().problem().isEmpty() ? c.body().problem() : showLast ? brain.problem() : "";
        return dev.playertwo.core.brain.Explain.why(goal, brain.idleDriven(), brain.plan(), brain.planSize(), brain.reflex(), c.body().doing(), problem);
    }

    /** What it is doing, how it is, and what has gone wrong lately. */
    static String status(CompanionEntity c) {
        var brain = c.brain();
        Progress p = c.progress();
        StringBuilder b = new StringBuilder(CompanionChat.describe(brain.goal()));
        if (!brain.queued().isEmpty()) b.append(" Then ").append(brain.queued().size()).append(" more.");
        brain.order().ifPresent(o -> b.append(" Order #").append(o.id()).append(' ').append(o.job()).append('.'));
        b.append(" Health ").append((int) c.getHealth()).append('/').append((int) c.getMaxHealth()).append('.');
        if (!brain.problem().isEmpty()) b.append(" Last trouble: ").append(brain.problem()).append('.');
        else if (!c.body().problem().isEmpty()) b.append(" Trouble: ").append(c.body().problem()).append('.');
        b.append(" Levels: health ").append(p.level(Progress.Stat.HEALTH)).append(", damage ").append(p.level(Progress.Stat.DAMAGE))
                .append(", defence ").append(p.level(Progress.Stat.DEFENCE)).append(", speed ").append(p.level(Progress.Stat.SPEED))
                .append(", carry ").append(p.level(Progress.Stat.CARRY)).append(", work ").append(p.level(Progress.Stat.WORK))
                .append(", bond ").append(p.bond()).append('.');
        return b.toString();
    }
}
