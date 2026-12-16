package dfgg.application.recommend;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dfgg.application.recommend.v3.generator.RecentPatchWindowCache;
import dfgg.domain.match.RecentPatchWindow;
import dfgg.infrastructure.config.LeagueOfLegendsVersionProperties;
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
