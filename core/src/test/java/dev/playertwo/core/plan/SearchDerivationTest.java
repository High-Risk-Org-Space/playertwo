package dev.playertwo.core.plan;

import dev.playertwo.core.knowledge.Source;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SearchDerivationTest {
    @Test void routesDerivedFromFactsNotIds() {
        assertEquals(Source.Search.CAST, SearchDerivation.derive(new SearchDerivation.Facts(false,false,true,false,true)).search());
        assertEquals(Source.Search.PROSPECT, SearchDerivation.derive(new SearchDerivation.Facts(true,false,false,false,true)).search());
        assertEquals(Source.Search.WATERSIDE, SearchDerivation.derive(new SearchDerivation.Facts(false,true,false,false,true)).search());
        assertEquals(Source.Search.SURFACE, SearchDerivation.derive(new SearchDerivation.Facts(false,false,false,false,true)).search());
        // Placed form that also generates naturally stays searchable; placed-only is seen-only.
        assertEquals(Source.Search.SURFACE, SearchDerivation.derive(new SearchDerivation.Facts(false,false,false,true,true)).search());
        assertEquals(Source.Search.SEEN, SearchDerivation.derive(new SearchDerivation.Facts(false,false,false,true,false)).search());
        // Cast/prospect outrank placed-form: made/mined routes exist unseen.
        assertEquals(Source.Search.CAST, SearchDerivation.derive(new SearchDerivation.Facts(false,false,true,true,false)).search());
    }
}
