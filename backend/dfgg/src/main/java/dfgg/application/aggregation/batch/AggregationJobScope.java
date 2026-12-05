package dfgg.application.aggregation.batch;

import dfgg.domain.itemstats.AggregationScope;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import org.springframework.batch.infrastructure.item.ExecutionContext;

/**
 * 집계 범위를 Job ExecutionContext에 둔다. 재시작 사이에 새 패치가 들어와도 앞 단계와 뒤 단계가 같은 "최근 패치"로
 * 집계하도록, 첫 실행에서 한 번 정한 값을 계속 쓴다(#326 D5).
 */
final class AggregationJobScope {

    private static final String RECENT_PATCHES = "aggregation.recentPatches";
    private static final String EXCLUDED_PATCHES = "aggregation.excludedPatches";
    private static final String TIERS = "aggregation.tiers";
    private static final String SEPARATOR = ",";

    private AggregationJobScope() {
    }

    static boolean isRemembered(ExecutionContext context) {
        return context.containsKey(RECENT_PATCHES);
    }

    static void remember(ExecutionContext context, AggregationScope scope) {
        context.putString(RECENT_PATCHES, join(scope.recentPatches()));
        context.putString(EXCLUDED_PATCHES, join(scope.excludedPatches()));
        context.putString(TIERS, join(scope.tiers()));
    }

    static AggregationScope recall(ExecutionContext context) {
        if (!isRemembered(context)) {
            throw new IllegalStateException("집계 범위가 정해지지 않았습니다. prepare 단계가 먼저 돌아야 합니다");
        }
        return new AggregationScope(
                split(context.getString(RECENT_PATCHES)),
                split(context.getString(EXCLUDED_PATCHES)),
                split(context.getString(TIERS)));
    }

    private static String join(Collection<String> values) {
        return String.join(SEPARATOR, values.stream().sorted().toList());
    }

    /** 빈 문자열 하나(아무것도 매칭하지 않는 값)도 그대로 되살린다. */
    private static List<String> split(String joined) {
        return Arrays.asList(joined.split(SEPARATOR, -1));
    }
}
