package dfgg.stats.aggregation;

import dfgg.stats.RecentPatchReader;
import dfgg.stats.item.ItemStatsAggregationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 아이템 통계를 원본 참가자 데이터에서 다시 계산한다. 최근 패치는 서빙과 같은 목록을 쓴다. */
@Component
public class ItemStatsAggregationStep implements StatsAggregationStep {
    private final ItemStatsAggregationService service;
    private final RecentPatchReader recentPatches;
    private final int recentPatchWindowSize;

    public ItemStatsAggregationStep(ItemStatsAggregationService service, RecentPatchReader recentPatches,
                                    @Value("${recommendation.recent-patch-window-size}") int recentPatchWindowSize) {
        this.service = service;
        this.recentPatches = recentPatches;
        this.recentPatchWindowSize = recentPatchWindowSize;
    }

    @Override
    public String name() {
        return "item-stats";
    }

    @Override
    public int order() {
        return 10;
    }

    @Override
    public Object aggregate() {
        return service.aggregate(recentPatches.read(recentPatchWindowSize));
    }
}
