package dfgg.recommendation.candidate.generator;

import dfgg.stats.RecentPatchReader;
import dfgg.stats.RecentPatchWindow;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 서빙이 쓰는 최근 패치 창. 처음 쓰일 때 한 번만 읽고, 새 통계가 복제되면 {@link #replace}로 바꾼다.
 */
@Component
public class RecentPatchWindowCache {

    private final RecentPatchReader recentPatches;
    // 집계(ItemStatsAggregationService)와 같은 값이어야 한다. 다르면 _recent 통계와 서빙의 "최근"이 어긋난다.
    private final int windowSize;

    private volatile RecentPatchWindow loaded;

    public RecentPatchWindowCache(
            RecentPatchReader recentPatches,
            @Value("${recommendation.recent-patch-window-size}") int windowSize
    ) {
        this.recentPatches = recentPatches;
        this.windowSize = windowSize;
    }

    public RecentPatchWindow current() {
        RecentPatchWindow window = loaded;
        if (window != null) {
            return window;
        }
        return load();
    }

    /** 지금 메모리에 있는 창. DB에서 읽지 않으며, 아직 없으면 비어 있다. */
    public RecentPatchWindow loaded() {
        RecentPatchWindow window = loaded;
        if (window == null) {
            return new RecentPatchWindow(Set.of());
        }
        return window;
    }

    /** DB의 최근 패치를 새로 읽는다. 응답에 쓰는 창은 바꾸지 않는다. */
    public RecentPatchWindow read() {
        return recentPatches.read(windowSize);
    }

    public synchronized void replace(RecentPatchWindow window) {
        loaded = window;
    }

    // 첫 요청이 몰려도 계산은 한 번이다. 기다린 요청은 먼저 계산된 값을 받는다.
    private synchronized RecentPatchWindow load() {
        if (loaded != null) {
            return loaded;
        }
        RecentPatchWindow window = read();
        if (window.isEmpty()) {
            return window;
        }
        loaded = window;
        return window;
    }
}
