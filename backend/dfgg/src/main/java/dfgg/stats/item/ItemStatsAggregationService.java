package dfgg.stats.item;

import dfgg.matchdata.normalization.NormalizedMatchParticipantRepository;
import dfgg.stats.RecentPatchWindow;
import dfgg.stats.TierScope;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 4개 generator가 읽을 통계 테이블을 원본 참가자 데이터에서 다시 만든다.
 *
 * <p>전량 재계산 방식이라 멱등하다 — 부분 갱신은 이전 실행이 중간에 죽었을 때 남은 행을
 * 추적해야 하는데, 통계가 조금씩 어긋나면 추천 결과를 보고 역추적하기가 매우 어렵다.
 */
@Service
public class ItemStatsAggregationService {

    private static final Logger log = LoggerFactory.getLogger(ItemStatsAggregationService.class);

    /** 관측된 패치가 없을 때 {@code IN ()} 문법 오류를 피하려고 넣는, 아무것도 매칭하지 않는 값. */
    private static final List<String> MATCHES_NOTHING = List.of("");

    private final NormalizedMatchParticipantRepository participantRepository;
    private final ItemStatsAggregationQueries queries;
    private final TierScope tierScope;
    private final int pairAggregationBuckets;

    public ItemStatsAggregationService(
            NormalizedMatchParticipantRepository participantRepository,
            ItemStatsAggregationQueries queries,
            TierScope tierScope,
            @Value("${recommendation.aggregation.pair-buckets:4}") int pairAggregationBuckets
    ) {
        if (pairAggregationBuckets < 1) {
            throw new IllegalArgumentException("pair 집계 구간 수는 1 이상이어야 합니다: " + pairAggregationBuckets);
        }
        this.participantRepository = participantRepository;
        this.queries = queries;
        this.tierScope = tierScope;
        this.pairAggregationBuckets = pairAggregationBuckets;
    }

    @Transactional
    public ItemStatsAggregationResult aggregate(int recentPatchWindowSize) {
        return aggregate(recentPatchWindowSize, Set.of());
    }

    /**
     * {@code excludedPatches}의 경기를 통계에서 제외하고 집계한다.
     *
     * <p>patch split 평가용이다. test 패치의 경기가 통계에 남아 있으면 모델이 "아직 오지 않은
     * 패치"를 이미 본 셈이 되어 지표가 낙관적으로 나온다. 서빙 경로는 빈 집합으로 호출하므로
     * 동작이 달라지지 않는다.
     */
    @Transactional
    public ItemStatsAggregationResult aggregate(int recentPatchWindowSize, Collection<String> excludedPatches) {
        // 최근 윈도도 제외 후 남은 패치에서 고른다. 제외한 패치가 '최근'으로 뽑히면 누수가 그대로다.
        return aggregate(recentPatchWindow(recentPatchWindowSize, excludedPatches), excludedPatches);
    }

    /** 정해진 최근 패치로 서빙 통계를 만든다. */
    @Transactional
    public ItemStatsAggregationResult aggregate(RecentPatchWindow window) {
        return aggregate(window, Set.of());
    }

    private ItemStatsAggregationResult aggregate(RecentPatchWindow window, Collection<String> excludedPatches) {
        long startedAt = System.currentTimeMillis();
        AggregationScope scope = scope(window, excludedPatches);
        AggregationTarget target = AggregationTarget.PUBLIC;

        // 행 수는 INSERT가 돌려준 값을 쓴다. 같은 트랜잭션에서 count(*)를 다시 하면 방금 넣은 행이
        // visibility map에 없어 인덱스 항목마다 테이블을 무작위로 읽고, 운영 DB에서 수 시간이 걸렸다.
        queries.deleteAll(target, ItemStatsTable.CHAMPION_ITEM_STATS);
        int championItemStatsCount = queries.aggregateChampionItemStats(target, scope);

        queries.deleteAll(target, ItemStatsTable.CHAMPION_ITEM_ROLLUP);
        int championItemRollupCount = queries.aggregateChampionItemRollup(target, scope);

        queries.deleteAll(target, ItemStatsTable.CHAMPION_PAIR_ITEM_STATS);
        long championPairItemStatsCount = aggregatePairStats(target, scope);

        queries.deleteAll(target, ItemStatsTable.ITEM_META_STATS);
        int itemMetaStatsCount = queries.aggregateItemMetaStats(target, scope);

        queries.deleteAll(target, ItemStatsTable.CHAMPION_BUILD_PREFIX_STATS);
        int championBuildPrefixStatsCount = queries.aggregateChampionBuildPrefixStats(target, scope);

        queries.deleteAll(target, ItemStatsTable.CHAMPION_BUILD_NEXT_ITEM_STATS);
        int championBuildNextItemStatsCount = queries.aggregateChampionBuildNextItemStats(target, scope);

        ItemStatsAggregationResult result = new ItemStatsAggregationResult(
                window.patches(),
                championItemStatsCount,
                championItemRollupCount,
                championPairItemStatsCount,
                itemMetaStatsCount,
                championBuildPrefixStatsCount,
                championBuildNextItemStatsCount,
                System.currentTimeMillis() - startedAt
        );
        log.info(
                "Item stats aggregation completed: recentPatches={}, championItemStats={}, rollup={}, pair={}, meta={}, buildPrefix={}, buildNextItem={}, durationMs={}",
                result.recentPatches(), result.championItemStatsCount(), result.championItemRollupCount(),
                result.championPairItemStatsCount(), result.itemMetaStatsCount(),
                result.championBuildPrefixStatsCount(), result.championBuildNextItemStatsCount(), result.durationMillis()
        );
        return result;
    }

    /** 서빙 통계를 만들 범위. Spring Batch 집계가 첫 실행에서 한 번 정해 재시작에도 같은 값을 쓴다(#326). */
    public AggregationScope servingScope(RecentPatchWindow window) {
        return scope(window, Set.of());
    }

    private AggregationScope scope(RecentPatchWindow window, Collection<String> excludedPatches) {
        return new AggregationScope(
                recentPatchParameter(window), excludedPatchParameter(excludedPatches), tierScope.values());
    }

    /** 한 번에 만들면 1GB DB가 메모리 부족으로 죽어서, 내 챔피언 구간별로 나눠 만든다. */
    private long aggregatePairStats(AggregationTarget target, AggregationScope scope) {
        long insertedRows = 0;
        for (int bucket = 0; bucket < pairAggregationBuckets; bucket++) {
            long startedAt = System.currentTimeMillis();
            int bucketRows = queries.aggregateChampionPairItemStats(target, scope, pairAggregationBuckets, bucket);
            insertedRows += bucketRows;
            log.info("Pair stats bucket {}/{} completed: rows={}, durationMs={}",
                    bucket + 1, pairAggregationBuckets, bucketRows, System.currentTimeMillis() - startedAt);
        }
        return insertedRows;
    }

    private RecentPatchWindow recentPatchWindow(int recentPatchWindowSize, Collection<String> excludedPatches) {
        List<String> patches = participantRepository.findDistinctPatches().stream()
                .filter(patch -> !excludedPatches.contains(patch))
                .toList();
        return RecentPatchWindow.of(patches, recentPatchWindowSize);
    }

    /** 빈 컬렉션은 {@code NOT IN ()}이 되어 SQL 문법 오류가 난다. 어떤 patch와도 같지 않은 값을 넣는다. */
    private Collection<String> excludedPatchParameter(Collection<String> excludedPatches) {
        if (excludedPatches.isEmpty()) {
            return MATCHES_NOTHING;
        }
        return excludedPatches;
    }

    private Collection<String> recentPatchParameter(RecentPatchWindow window) {
        if (window.isEmpty()) {
            return MATCHES_NOTHING;
        }
        return window.patches();
    }
}
