package dev.playertwo.core.brain;

import java.util.*;

/**
 * Exhaustive order-name perception check (docs/order-name-perception-spec.md):
 * every registered id, both order forms, full failure lists, no sampling.
 * Ambiguous display names and entries with no localized name are listed and
 * handled, never counted as display success and never silently resolved.
 */
public final class PerceptionCheck {
    public record Report(int total, List<String> unresolved, List<String> wrongId,
                         Map<String, List<String>> ambiguous, List<String> noDisplayName) {
        public boolean pass() { return unresolved.isEmpty() && wrongId.isEmpty(); }
        public String summary() {
            return "PERCEPTION " + (pass() ? "PASS" : "FAIL") + " total=" + total
                    + " unresolved=" + unresolved.size() + " wrongId=" + wrongId.size()
                    + " ambiguousNames=" + ambiguous.size()
                    + " ambiguousIds=" + ambiguous.values().stream().mapToInt(List::size).sum()
                    + " noDisplayName=" + noDisplayName.size();
        }
    }

    private PerceptionCheck() {}

    public static Report check(CommandParser parser, Map<String, String> displayNames) {
        return check(parser, displayNames, displayNames.keySet());
    }

    /** @param displayNames every registered id -> localized display name, null if none
     *  @param itemFormIds ids obtainable as an item (wall variants sharing its name are handled, not ambiguous) */
    public static Report check(CommandParser parser, Map<String, String> displayNames, Set<String> itemFormIds) {
        Map<String, List<String>> byDisplay = new TreeMap<>();
        List<String> noName = new ArrayList<>();
        displayNames.forEach((id, name) -> {
            if (name == null || name.isBlank()) noName.add(id);
            else byDisplay.computeIfAbsent(CommandParser.normalize(name), k -> new ArrayList<>()).add(id);
        });
        Map<String, List<String>> ambiguous = new TreeMap<>();
        byDisplay.forEach((name, ids) -> {
            // Shared by one item form + block-only variants: display perceives the item form.
            if (ids.size() > 1 && ids.stream().filter(itemFormIds::contains).count() != 1)
                ambiguous.put(name, List.copyOf(ids));
        });

        List<String> unresolved = new ArrayList<>(), wrong = new ArrayList<>();
        for (var e : new TreeMap<>(displayNames).entrySet()) {
            String id = e.getKey();
            // Id form must resolve to exactly this id, display name or not.
            var byId = obtained(parser, "get 1 " + id);
            if (byId.isEmpty()) unresolved.add(id + " (id form)");
            else if (!byId.get().equals(id)) wrong.add(id + " (id form -> " + byId.get() + ")");
            if (e.getValue() == null || e.getValue().isBlank()) continue;
            var byName = obtained(parser, "get 1 " + e.getValue());
            if (ambiguous.containsKey(CommandParser.normalize(e.getValue()))) {
                // Shared visible name: display form must decline, not pick one.
                if (byName.isPresent()) wrong.add(id + " (ambiguous '" + e.getValue() + "' -> " + byName.get() + ")");
            } else if (!itemFormIds.contains(id)
                    && byDisplay.getOrDefault(CommandParser.normalize(e.getValue()), List.of()).size() > 1) {
                // Block-only variant sharing the item form's name: display perceives the item, id form is exact.
                String itemForm = byDisplay.get(CommandParser.normalize(e.getValue())).stream()
                        .filter(itemFormIds::contains).findFirst().orElse("");
                if (byName.isEmpty() || !byName.get().equals(itemForm))
                    wrong.add(id + " (shared '" + e.getValue() + "' -> " + byName.orElse("unresolved") + ", want item form " + itemForm + ")");
            } else if (byName.isEmpty()) unresolved.add(id + " ('" + e.getValue() + "')");
            else if (!byName.get().equals(id)) wrong.add(id + " ('" + e.getValue() + "' -> " + byName.get() + ")");
        }
        Collections.sort(noName);
        return new Report(displayNames.size(), List.copyOf(unresolved), List.copyOf(wrong),
                Collections.unmodifiableMap(ambiguous), List.copyOf(noName));
    }

    private static Optional<String> obtained(CommandParser parser, String order) {
        return parser.parseOrder(order)
                .filter(o -> o.goals().size() == 1 && o.goals().get(0) instanceof Goal.Obtain)
                .map(o -> ((Goal.Obtain) o.goals().get(0)).item());
    }
}
