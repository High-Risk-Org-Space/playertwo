package dev.playertwo.core.brain;

import java.util.*;
import java.util.regex.*;

/** Chat lines that manage a companion rather than give it something to do now. */
public record Manage(Verb verb, String name, String value, int number) {
    public enum Verb {
        STATUS, SKIP, MARK, FORGET, PLACES,
        ORDER_ADD, ORDERS, ORDER_SET, ORDER_REMOVE,
        SCHEDULE, KEEP, UNKEEP, CHEST, ROLE, SKIN, REVIVE, GRAVE, GAME, WHY
    }

    private static Manage of(Verb v) { return new Manage(v, "", "", 0); }

    private static final Pattern MARK = Pattern.compile("^(?:mark|set)\\s+(?:(?:this|here)\\s+(?:as\\s+)?)?([a-z0-9_]+)(?:\\s+here)?$");
    private static final Pattern FORGET = Pattern.compile("^(?:forget|unmark)\\s+([a-z0-9_]+)$");
    private static final Pattern ORDER_REMOVE = Pattern.compile("^(?:remove|delete|cancel)\\s+order\\s+#?(\\d+)$");
    private static final Pattern ORDER_SET = Pattern.compile("^order\\s+(?:#?(\\d+)\\s+)?(priority|only|except|radius|redstone|for|link|count|height)\\s+(.+)$");
    private static final Pattern ORDER_ADD = Pattern.compile("^order\\s+(.+?)(?:\\s+(?:radius\\s+|r)?(\\d+))?(?:\\s+at\\s+([a-z0-9_]+))?$");
    private static final Pattern SCHEDULE = Pattern.compile("^(?:schedule|shift)\\s+(always|day|night)$");
    private static final Pattern KEEP = Pattern.compile("^(?:always\\s+)?keep\\s+(\\d+)\\s+(.+?)(?:\\s+(?:on you|on hand|stocked))?$");
    private static final Pattern UNKEEP = Pattern.compile("^(?:stop keeping|don't keep)\\s+(.+)$");
    private static final Pattern CHEST = Pattern.compile("^(?:chest|mark chest|this chest(?: is)?)\\s+(?:for\\s+)?(deposit|exclude|excluded|clear|normal)$");
    private static final Pattern ROLE = Pattern.compile("^role\\s+(any|miner|farmer|rancher|guard|hauler|crafter)$");
    private static final Pattern SKIN = Pattern.compile("^skin\\s+(\\d+|[a-z_]+)$");

    public static Optional<Manage> parse(String text) {
        String t = text.toLowerCase(Locale.ROOT).trim().replaceAll("[.!?]+$", "");
        if (t.matches("(status|jobs|queue|what are you (doing|up to)|how are you|report)")) return Optional.of(of(Verb.STATUS));
        if (t.matches("(why|explain|what are you thinking)")) return Optional.of(of(Verb.WHY));
        if (t.matches("(skip|cancel|cancel that|never ?mind|next job)")) return Optional.of(of(Verb.SKIP));
        if (t.matches("(places|list places)")) return Optional.of(of(Verb.PLACES));
        if (t.matches("(orders|list orders)")) return Optional.of(of(Verb.ORDERS));
        if (t.matches("(revive|come back|respawn)")) return Optional.of(of(Verb.REVIVE));
        if (t.matches("(grave|graves|where did you die)")) return Optional.of(of(Verb.GRAVE));
        if (t.matches("(play|play a game|game|gomoku|five in a row)")) return Optional.of(of(Verb.GAME));
        Matcher m;
        if (t.matches("(remove|delete|cancel|clear)( all)?( work)? orders")) return Optional.of(new Manage(Verb.ORDER_REMOVE, "", "all", 0));
        if ((m = CHEST.matcher(t)).matches()) return Optional.of(new Manage(Verb.CHEST, "", m.group(1), 0));
        if ((m = ORDER_REMOVE.matcher(t)).matches()) return Optional.of(new Manage(Verb.ORDER_REMOVE, "", "", Integer.parseInt(m.group(1))));
        if ((m = ORDER_SET.matcher(t)).matches()) return Optional.of(new Manage(Verb.ORDER_SET, m.group(2), m.group(3), m.group(1) == null ? 0 : Integer.parseInt(m.group(1))));
        if ((m = ORDER_ADD.matcher(t)).matches()) {
            var job = dev.playertwo.core.work.Jobs.named(m.group(1));
            if (job.isPresent() && !dev.playertwo.core.work.Jobs.PRODUCTION.contains(job.get())) return Optional.of(new Manage(Verb.ORDER_ADD, job.get(), m.group(3) == null ? "" : m.group(3),
                    m.group(2) == null ? CommandParser.DEFAULT_RADIUS : Integer.parseInt(m.group(2))));
        }
        if ((m = SCHEDULE.matcher(t)).matches()) return Optional.of(new Manage(Verb.SCHEDULE, "", m.group(1), 0));
        if ((m = KEEP.matcher(t)).matches()) return Optional.of(new Manage(Verb.KEEP, m.group(2), "", Integer.parseInt(m.group(1))));
        if ((m = UNKEEP.matcher(t)).matches()) return Optional.of(new Manage(Verb.UNKEEP, m.group(1), "", 0));
        if ((m = ROLE.matcher(t)).matches()) return Optional.of(new Manage(Verb.ROLE, "", m.group(1), 0));
        if ((m = SKIN.matcher(t)).matches()) return Optional.of(new Manage(Verb.SKIN, "", m.group(1), 0));
        if ((m = FORGET.matcher(t)).matches()) return Optional.of(new Manage(Verb.FORGET, m.group(1), "", 0));
        if ((m = MARK.matcher(t)).matches()) return Optional.of(new Manage(Verb.MARK, m.group(1), "", 0));
        return Optional.empty();
    }
}
