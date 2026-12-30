package dfgg.application.recommend.v3;

import static org.assertj.core.api.Assertions.assertThat;

import dfgg.application.itemstats.ItemStatsAggregationService;
import dfgg.application.recommend.v3.generator.BuildBackoffLevel;
import dfgg.application.recommend.v3.generator.BuildCandidateGenerator;
import dfgg.application.recommend.v3.generator.RecentPatchWindowCache;
import dfgg.application.utils.WilsonScoreCalculator;
import dfgg.catalog.champion.ChampionPosition;
import dfgg.catalog.champion.ChampionPositionNormalizer;
import dfgg.domain.itemstats.ItemStatsAggregationQueries;
import java.util.List;
import dfgg.infrastructure.config.BuildTransitionConfiguration;
import dfgg.infrastructure.config.TierScopeConfiguration;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;

@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TierScopeConfiguration.class, BuildCandidateGenerator.class, BuildTransitionConfiguration.class,
        RecentPatchWindowCache.class, ItemStatsAggregationService.class, ItemStatsAggregationQueries.class,
        ChampionPositionNormalizer.class, WilsonScoreCalculator.class})
@Sql("/sql/build-generator-test-data.sql")
// 생성기만 본다. 캐시를 거친 결과가 같은지는 CachedBuildCandidateGeneratorTest가 본다.
@TestPropertySource(properties = "recommendation.build-cache.enabled=false")
class BuildCandidateGeneratorTest {

    /** 테스트 데이터의 구매 순서에 나오는 아이템. 모두 Core로 둔다 — Core 거르기는 이 테스트의 관심사가 아니다. */
    private static final Set<Long> CORE_ITEM_IDS = Set.of(3006L, 3031L, 3033L, 3036L, 3072L, 3153L, 6673L);

    private static final long KRAKEN = 6673L;
    private static final long INFINITY_EDGE = 3031L;
    private static final long SHIELDBOW = 3036L;
    private static final long BOOTS = 3006L;
    private static final long BLACK_CLEAVER = 3072L;
    private static final long SURGING_ITEM = 3153L;
    private static final long NEVER_SEEN = 88888L;

    private static final int WINDOW_SIZE = 1;

    @Autowired
    private BuildCandidateGenerator generator;

    @Autowired
    private ItemStatsAggregationService aggregationService;

    @BeforeEach
    void aggregate() {
        aggregationService.aggregate(WINDOW_SIZE);
    }

    private RecommendationQuery queryWith(List<Long> purchasedItemIds) {
        return new RecommendationQuery(
                157L, ChampionPosition.MID, purchasedItemIds,
                List.of(222L, 412L, 64L, 516L), List.of(33L, 103L, 51L, 89L, 60L),
                "EMERALD", "16.17", CORE_ITEM_IDS
        );
    }

    private List<Long> itemIdsOf(GeneratorResult result) {
        return result.rankedItems().stream().map(ScoredItem::itemId).toList();
    }

    @Test
    @DisplayName("정확한 구매 prefix 다음에 실제로 산 아이템을 후보로 낸다")
    void generate_WhenExactPrefixMatches_ReturnsItemsPurchasedNext() {
        // given: [크라켄, 무한의대검] 다음은 표본에서 3036(3판) 또는 3006(2판)
        GeneratorResult result = generator.generate(queryWith(List.of(KRAKEN, INFINITY_EDGE)), 10);

        // then
        assertThat(itemIdsOf(result)).containsExactlyInAnyOrder(SHIELDBOW, BOOTS);
    }

    @Test
    @DisplayName("표본이 많은 전개를 더 높은 순위로 낸다")
    void generate_WhenOneContinuationIsMoreCommon_RanksItHigher() {
        // when
        GeneratorResult result = generator.generate(queryWith(List.of(KRAKEN, INFINITY_EDGE)), 10);

        // then: 3036이 3판, 3006이 2판
        assertThat(itemIdsOf(result)).containsExactly(SHIELDBOW, BOOTS);
    }

    @Test
    @DisplayName("정확 prefix가 맞으면 백오프하지 않는다")
    void generate_WhenExactPrefixMatches_UsesExactPrefixLevel() {
        // when
        GeneratorResult result = generator.generate(queryWith(List.of(KRAKEN, INFINITY_EDGE)), 10);

        // then
        assertThat(result.backoffLevel()).isEqualTo(BuildBackoffLevel.EXACT_PREFIX.ordinal());
    }

    @Test
    @DisplayName("정확 prefix가 없으면 마지막 아이템 다음 전개로 백오프한다")
    void generate_WhenExactPrefixHasNoMatch_BacksOffToLastItemTransition() {
        // given: [88888, 6673]은 표본에 없지만 마지막 아이템 6673 다음은 관측된다
        GeneratorResult result = generator.generate(queryWith(List.of(NEVER_SEEN, KRAKEN)), 10);

        // then: 6673 뒤에 온 것은 3031(5판)과 3072(4판)
        assertThat(result.backoffLevel()).isEqualTo(BuildBackoffLevel.LAST_ITEM.ordinal());
        assertThat(itemIdsOf(result)).containsExactlyInAnyOrder(INFINITY_EDGE, BLACK_CLEAVER);
    }

    @Test
    @DisplayName("마지막 아이템 전개도 없으면 챔피언 단위 통계로 백오프한다")
    void generate_WhenNoTransitionMatches_BacksOffToChampionLevel() {
        // given: 한 번도 안 나온 아이템만 들고 있으면 전개를 찾을 수 없다
        GeneratorResult result = generator.generate(queryWith(List.of(NEVER_SEEN)), 10);

        // then
        assertThat(result.backoffLevel()).isEqualTo(BuildBackoffLevel.CHAMPION.ordinal());
        assertThat(itemIdsOf(result)).contains(KRAKEN, SURGING_ITEM);
    }

    @Test
    @DisplayName("아무것도 안 샀으면 첫 코어 분포를 낸다")
    void generate_WhenNothingPurchased_ReturnsFirstCoreDistribution() {
        // when
        GeneratorResult result = generator.generate(queryWith(List.of()), 10);

        // then: 1코어로 관측된 것들 — 6673(9판), 3072(12판), 3033(11판), 3153(10판), 3031(1판)
        assertThat(itemIdsOf(result)).contains(KRAKEN, BLACK_CLEAVER, SURGING_ITEM);
    }

    @Test
    @DisplayName("아무것도 안 샀을 때 첫 구매 상위가 Core가 아닌 아이템이어도 topK를 Core 아이템으로 채운다 — #297")
    void generate_WhenNothingPurchasedAndNonCoreItemsLeadFirstPurchase_FillsTopKWithCoreItems() {
        // given: 첫 구매 1·2위인 3072(12판)·3033(11판)이 Core가 아니다 — 오염 데이터의 도란처럼
        RecommendationQuery query = new RecommendationQuery(
                157L, ChampionPosition.MID, List.of(),
                List.of(222L, 412L, 64L, 516L), List.of(33L, 103L, 51L, 89L, 60L),
                "EMERALD", "16.17", Set.of(KRAKEN, INFINITY_EDGE, SHIELDBOW, BOOTS, SURGING_ITEM)
        );

        // when
        GeneratorResult result = generator.generate(query, 2);

        // then
        assertThat(itemIdsOf(result)).containsExactlyInAnyOrder(SURGING_ITEM, KRAKEN);
    }

    @Test
    @DisplayName("챔피언 단위 통계로 물러나도 Core가 아닌 아이템을 내지 않는다 — #297")
    void generate_WhenBackedOffToChampionLevelAndNonCoreItemsRankHighest_FillsTopKWithCoreItems() {
        // given: 처음 보는 아이템을 샀다고 하면 전개가 없어 챔피언 단위로 물러난다. 구매 1·2위 3072·3033이 Core가 아니다
        RecommendationQuery query = new RecommendationQuery(
                157L, ChampionPosition.MID, List.of(NEVER_SEEN),
                List.of(222L, 412L, 64L, 516L), List.of(33L, 103L, 51L, 89L, 60L),
                "EMERALD", "16.17", Set.of(KRAKEN, INFINITY_EDGE, SHIELDBOW, BOOTS, SURGING_ITEM)
        );

        // when
        GeneratorResult result = generator.generate(query, 2);

        // then
        assertThat(result.backoffLevel()).isEqualTo(BuildBackoffLevel.CHAMPION.ordinal());
        assertThat(itemIdsOf(result)).hasSize(2).doesNotContain(BLACK_CLEAVER, 3033L);
    }

    @Test
    @DisplayName("최근 급등 아이템이 전체 표본 기준으로 밀려도 후보에 남는다 — recent/all union의 목적")
    void generate_WhenItemSurgedRecently_IsRetrievedEvenIfWeakOverall() {
        // given: 3153은 16.17에서만 5판. topK를 2로 좁혀 전체 기준으로는 잘리게 만든다.
        GeneratorResult result = generator.generate(queryWith(List.of(NEVER_SEEN)), 2);

        // then: all 기준 top-2에 못 들어도 recent 기준으로 올라와 살아남아야 한다
        assertThat(itemIdsOf(result)).contains(SURGING_ITEM);
    }

    @Test
    @DisplayName("topK를 넘는 후보는 내지 않는다")
    void generate_WhenMoreCandidatesThanTopK_LimitsResultSize() {
        // when
        GeneratorResult result = generator.generate(queryWith(List.of(NEVER_SEEN)), 2);

        // then: recent/all union이라 최대 2*topK지만 최종적으로는 topK로 자른다
        assertThat(result.rankedItems()).hasSizeLessThanOrEqualTo(2);
    }

    @Test
    @DisplayName("source는 BUILD다")
    void source_IsBuild() {
        assertThat(generator.source()).isEqualTo(CandidateSource.BUILD);
    }
}
