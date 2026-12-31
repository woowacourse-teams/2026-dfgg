package dfgg.recommendation.serving;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dfgg.catalog.patch.LeagueOfLegendsVersionProperties;
import dfgg.recommendation.candidate.generator.RecentPatchWindowCache;
import dfgg.stats.RecentPatchWindow;
import java.util.Set;

public final class ServingPatchFixture {

    private ServingPatchFixture() {
    }

    /** DB에 관측된 패치가 없을 때처럼 주어진 패치로 고정한 운영 패치. */
    public static ServingPatch fixed(String patch) {
        RecentPatchWindowCache window = mock(RecentPatchWindowCache.class);
        when(window.current()).thenReturn(new RecentPatchWindow(Set.of()));
        return new ServingPatch(window, new LeagueOfLegendsVersionProperties(patch));
    }
}
