package dfgg.recommendation.serving;

import dfgg.catalog.patch.LeagueOfLegendsVersionProperties;
import dfgg.catalog.patch.PatchVersion;
import dfgg.recommendation.candidate.generator.RecentPatchWindowCache;
import dfgg.stats.RecentPatchWindow;
import org.springframework.stereotype.Component;

/**
 * 추천이 기준으로 삼는 운영 패치. DB에 관측된 최신 패치이고, 하나도 없을 때만 riot.version을 쓴다.
 * 아이템 카탈로그와 어긋나지 않도록 {@link ServingPatchRefresher}가 함께 바꿀 때만 바뀐다.
 */
@Component
public class ServingPatch {

    private final RecentPatchWindowCache window;
    private final LeagueOfLegendsVersionProperties fallback;

    private volatile String resolved;

    public ServingPatch(RecentPatchWindowCache window, LeagueOfLegendsVersionProperties fallback) {
        this.window = window;
        this.fallback = fallback;
    }

    public String current() {
        String patch = resolved;
        if (patch != null) {
            return patch;
        }
        return resolve();
    }

    private synchronized String resolve() {
        if (resolved != null) {
            return resolved;
        }
        resolved = patchOf(window.current());
        return resolved;
    }

    String patchOf(RecentPatchWindow recentPatches) {
        return PatchVersion.latest(recentPatches.patches())
                .map(PatchVersion::value)
                .orElse(fallback.version());
    }

    synchronized void replace(String patch) {
        resolved = patch;
    }
}
