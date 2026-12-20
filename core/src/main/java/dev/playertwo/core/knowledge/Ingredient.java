package dev.playertwo.core.knowledge;

import java.util.List;

/**
 * One recipe slot: any of {@code alternatives} (tags already expanded by the platform layer) x
 * {@code count}. Where the alternatives are not interchangeable one-for-one — a blast furnace
 * burns one coal coke or four charcoal per run, a furnace smelts eight items on a coal but
 * one and a half on a plank — {@code counts} says how many of each alternative one run takes,
 * parallel to {@code alternatives}; empty means every alternative takes {@code count}.
 */
public record Ingredient(List<String> alternatives, int count, List<Integer> counts) {
    public Ingredient {
        counts = counts == null ? List.of() : List.copyOf(counts);
        if (!counts.isEmpty() && counts.size() != alternatives.size())
            throw new IllegalArgumentException("counts must run parallel to alternatives");
    }

    public Ingredient(List<String> alternatives, int count) { this(alternatives, count, List.of()); }

    public static Ingredient of(int count, String... items) { return new Ingredient(List.of(items), count); }

    /** How many of {@code alternative} one run takes. */
    public int countFor(String alternative) {
        int i = alternatives.indexOf(alternative);
        return i >= 0 && !counts.isEmpty() ? counts.get(i) : count;
    }

    /** The alternatives do not all cost the same number of items. */
    public boolean uneven() {
        return counts.stream().distinct().count() > 1;
    }
}
