package dfgg.application.recommend;

import dfgg.application.recommend.v3.generator.RecentPatchWindowCache;
import dfgg.domain.match.PatchVersion;
import dfgg.infrastructure.config.LeagueOfLegendsVersionProperties;
import org.springframework.stereotype.Component;

/**
 * 추천이 기준으로 삼는 운영 패치. DB에 관측된 최신 패치이고, 하나도 없을 때만 riot.version을 쓴다.
 * 기동 때 받은 아이템 카탈로그와 어긋나지 않도록 한 번 정하면 재기동 전까지 바꾸지 않는다.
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
        resolved = PatchVersion.latest(window.current().patches())
                .map(PatchVersion::value)
                .orElse(fallback.version());
        return resolved;
    }
}
