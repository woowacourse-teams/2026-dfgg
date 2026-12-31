package dfgg.recommendation.rune;

import dfgg.catalog.patch.PatchVersion;
import dfgg.recommendation.candidate.generator.RecentPatchWindowCache;
import java.util.Comparator;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 룬 추천에 쓸 패치 후보. 최근 패치 중 최신부터 보고, 기록이 부족하면 다음 후보로 넘어간다.
 * 설정({@code recommendation.rune.patch})으로 고정하면 그 패치만 본다.
 */
@Component
public class RuneRecommendationPatch {

    private final RecentPatchWindowCache window;
    private final String pinnedPatch;

    public RuneRecommendationPatch(RecentPatchWindowCache window,
                                   @Value("${recommendation.rune.patch:}") String pinnedPatch) {
        this.window = window;
        this.pinnedPatch = normalize(pinnedPatch);
    }

    private static String normalize(String pinnedPatch) {
        if (pinnedPatch == null || pinnedPatch.isBlank()) {
            return null;
        }
        return PatchVersion.of(pinnedPatch).value();
    }

    /** 높은 패치 순. 최근 패치가 아직 없으면 비어 있다. */
    public List<String> candidates() {
        if (pinnedPatch != null) {
            return List.of(pinnedPatch);
        }
        return window.current().patches().stream()
                .map(PatchVersion::of)
                .sorted(Comparator.reverseOrder())
                .map(PatchVersion::value)
                .toList();
    }
}
