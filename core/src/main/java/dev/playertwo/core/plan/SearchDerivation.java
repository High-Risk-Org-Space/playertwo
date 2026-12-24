package dev.playertwo.core.plan;

import dev.playertwo.core.knowledge.Source;

/**
 * Find primitive: how an unseen source is searched for, derived from facts
 * about the source, never from its item id (primitive-components spec).
 * Platform layer derives the facts from registries/tags/block behaviour/
 * adapter declarations; this component owns the decision and its reason.
 */
public final class SearchDerivation {
    /** Facts the platform derives; no ids, so no per-item exception can hide here. */
    public record Facts(boolean prospectable, boolean waterside, boolean castable,
                        boolean placedForm, boolean natural, boolean structureOnly) {
        public Facts(boolean prospectable, boolean waterside, boolean castable,
                     boolean placedForm, boolean natural) {
            this(prospectable, waterside, castable, placedForm, natural, false);
        }
    }

    public record Route(Source.Search search, String reason) {}

    public static Route derive(Facts f) {
        if (f.castable()) return new Route(Source.Search.CAST, "made by fluid contact, fluids searched");
        if (f.prospectable()) return new Route(Source.Search.PROSPECT, "worldgen ore/bulk at depth, branch-mine");
        if (f.waterside()) return new Route(Source.Search.WATERSIDE, "survival needs adjacent water, search water edges");
        if (f.structureOnly())
            return new Route(Source.Search.SEEN, "generates only inside structures, dismantling only when in sight");
        if (f.placedForm() && !f.natural())
            return new Route(Source.Search.SEEN, "placed form, dismantling only when in sight");
        return new Route(Source.Search.SURFACE, "natural surface source, ring/bearing search");
    }

    private SearchDerivation() {}
}
