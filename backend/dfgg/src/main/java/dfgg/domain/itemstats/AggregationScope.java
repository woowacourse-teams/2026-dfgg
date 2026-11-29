package dfgg.domain.itemstats;

import java.util.Collection;
import java.util.List;

/**
 * 집계에 넣을 경기의 범위. 빈 컬렉션은 {@code IN ()} 문법 오류가 나므로 호출자가 채워서 넘긴다.
 *
 * @param recentPatches   "최근" 열에 셀 패치
 * @param excludedPatches 통계에서 뺄 패치 (patch split 평가용)
 * @param tiers           집계할 티어
 */
public record AggregationScope(
        Collection<String> recentPatches,
        Collection<String> excludedPatches,
        Collection<String> tiers
) {

    public AggregationScope {
        recentPatches = List.copyOf(recentPatches);
        excludedPatches = List.copyOf(excludedPatches);
        tiers = List.copyOf(tiers);
    }
}
