package dev.playertwo.core.brain;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Goals as JSON, so what a companion was doing survives a restart or a death. */
public final class GoalCodec {
    private GoalCodec() {}

    public static JsonObject toJson(Goal g) {
        JsonObject o = new JsonObject();
        o.addProperty("goal", g.getClass().getSimpleName());
        if (g instanceof Goal.Obtain x) { o.addProperty("item", x.item()); o.addProperty("count", x.count()); }
        else if (g instanceof Goal.Deliver x) { o.addProperty("item", x.item()); o.addProperty("count", x.count()); o.addProperty("to", x.to()); }
        else if (g instanceof Goal.Sacrifice x) o.addProperty("lp", x.lp());
        else if (g instanceof Goal.ChargeOrb x) o.addProperty("lp", x.lp());
        else if (g instanceof Goal.Smeltery x) o.addProperty("empty", x.empty());
        else if (g instanceof Goal.GoTo x) o.addProperty("to", x.place());
        else if (g instanceof Goal.Job x) { o.addProperty("job", x.job()); o.addProperty("radius", x.radius()); }
        else if (g instanceof Goal.Build x) {
            o.addProperty("name", x.name());
            JsonArray placed = new JsonArray();
            for (Goal.Placement pl : x.placements()) {
                JsonObject cell = new JsonObject();
                cell.addProperty("x", pl.x()); cell.addProperty("y", pl.y()); cell.addProperty("z", pl.z());
                cell.addProperty("item", pl.item()); cell.addProperty("exact", pl.exact());
                if (!pl.state().isEmpty()) cell.addProperty("state", pl.state());
                if (pl.optional()) cell.addProperty("optional", true);
                placed.add(cell);
            }
            o.add("placements", placed);
            if (!x.formed().isEmpty()) {
                JsonArray formed = new JsonArray();
                for (Goal.Placement pl : x.formed()) {
                    JsonObject cell = new JsonObject();
                    cell.addProperty("x", pl.x()); cell.addProperty("y", pl.y()); cell.addProperty("z", pl.z());
                    cell.addProperty("item", pl.item()); cell.addProperty("exact", true);
                    if (!pl.state().isEmpty()) cell.addProperty("state", pl.state());
                    formed.add(cell);
                }
                o.add("formed", formed);
            }
            if (x.finish() != null) {
                JsonObject f = new JsonObject();
                f.addProperty("tool", x.finish().tool()); f.addProperty("x", x.finish().x());
                f.addProperty("y", x.finish().y()); f.addProperty("z", x.finish().z());
                f.addProperty("face", x.finish().face()); f.addProperty("formed", x.finish().formed());
                o.add("finish", f);
            }
        }
        else if (g instanceof Goal.Enchant x) { o.addProperty("item", x.item()); o.addProperty("enchantment", x.enchantment()); }
        else if (g instanceof Goal.Anvil x) { o.addProperty("item", x.item()); o.addProperty("combine", x.combine()); }
        else if (g instanceof Goal.Grindstone x) o.addProperty("item", x.item());
        else if (g instanceof Goal.EncodePattern x) o.addProperty("item", x.item());
        else if (g instanceof Goal.Explore x) { o.addProperty("kind", x.kind()); o.addProperty("distance", x.distance()); }
        else if (g instanceof Goal.Retrieve x) {
            o.addProperty("dim", x.dim()); o.addProperty("x", x.x()); o.addProperty("y", x.y()); o.addProperty("z", x.z());
            o.add("then", toJson(x.then()));
        }
        return o;
    }

    /** Empty for anything this version doesn't understand. */
    public static Optional<Goal> fromJson(JsonObject o) {
        try {
            return Optional.ofNullable(switch (o.get("goal").getAsString()) {
                case "Obtain" -> new Goal.Obtain(o.get("item").getAsString(), o.get("count").getAsInt());
                case "Deliver" -> new Goal.Deliver(o.get("item").getAsString(), o.get("count").getAsInt(), o.get("to").getAsString());
                case "GoTo" -> new Goal.GoTo(o.get("to").getAsString());
                case "Job" -> new Goal.Job(o.get("job").getAsString(), o.get("radius").getAsInt());
                case "Follow" -> new Goal.Follow();
                case "Come" -> new Goal.Come();
                case "Sleep" -> new Goal.Sleep();
                case "Stay" -> new Goal.Stay();
                case "Farm" -> new Goal.Farm();
                case "Flatten" -> new Goal.Flatten();
                case "Refuel" -> new Goal.Refuel();
                case "Sacrifice" -> new Goal.Sacrifice(o.has("lp") ? o.get("lp").getAsInt() : 1000);
                case "ChargeOrb" -> new Goal.ChargeOrb(o.has("lp") ? o.get("lp").getAsInt() : 1000);
                case "Smeltery" -> new Goal.Smeltery(o.get("empty").getAsBoolean());
                case "Unload" -> new Goal.Unload();
                case "Duty" -> new Goal.Duty();
                case "Scan" -> new Goal.Scan();
                case "DragonFight" -> new Goal.DragonFight();
                case "RespawnDragon" -> new Goal.RespawnDragon();
                case "Build" -> {
                    List<Goal.Placement> placed = new ArrayList<>();
                    for (var e : o.getAsJsonArray("placements")) {
                        JsonObject cell = e.getAsJsonObject();
                        placed.add(new Goal.Placement(cell.get("x").getAsInt(), cell.get("y").getAsInt(), cell.get("z").getAsInt(),
                                cell.get("item").getAsString(), cell.has("exact") && cell.get("exact").getAsBoolean(),
                                cell.has("state") ? cell.get("state").getAsString()
                                        : (cell.has("facing") && !cell.get("facing").getAsString().isEmpty()
                                                ? "facing=" + cell.get("facing").getAsString() : ""),
                                cell.has("optional") && cell.get("optional").getAsBoolean()));
                    }
                    Goal.Finish finish = null;
                    if (o.has("finish")) {
                        JsonObject f = o.getAsJsonObject("finish");
                        finish = new Goal.Finish(f.get("tool").getAsString(), f.get("x").getAsInt(), f.get("y").getAsInt(),
                                f.get("z").getAsInt(), f.get("face").getAsString(), f.get("formed").getAsString());
                    }
                    List<Goal.Placement> formed = new ArrayList<>();
                    if (o.has("formed")) for (var e : o.getAsJsonArray("formed")) {
                        JsonObject cell = e.getAsJsonObject();
                        formed.add(new Goal.Placement(cell.get("x").getAsInt(), cell.get("y").getAsInt(), cell.get("z").getAsInt(),
                                cell.get("item").getAsString(), true,
                                cell.has("state") ? cell.get("state").getAsString() : ""));
                    }
                    yield new Goal.Build(o.get("name").getAsString(), placed, finish, formed);
                }
                case "Enchant" -> new Goal.Enchant(o.get("item").getAsString(), o.has("enchantment") ? o.get("enchantment").getAsString() : "");
                case "Anvil" -> new Goal.Anvil(o.get("item").getAsString(), o.has("combine") && o.get("combine").getAsBoolean());
                case "Grindstone" -> new Goal.Grindstone(o.get("item").getAsString());
                case "EncodePattern" -> new Goal.EncodePattern(o.get("item").getAsString());
                case "Explore" -> new Goal.Explore(o.get("kind").getAsString(), o.has("distance") ? o.get("distance").getAsInt() : 0);
                case "Retrieve" -> new Goal.Retrieve(o.get("dim").getAsString(), o.get("x").getAsInt(), o.get("y").getAsInt(),
                        o.get("z").getAsInt(), fromJson(o.getAsJsonObject("then")).orElse(new Goal.Follow()));
                default -> null;
            });
        } catch (RuntimeException e) { return Optional.empty(); }
    }
}
