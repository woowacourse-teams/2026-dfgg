package dfgg.application.recommend.v3;

import static org.assertj.core.api.Assertions.assertThat;

import dfgg.application.itemstats.ItemStatsAggregationService;
import dfgg.application.recommend.v3.generator.AllySynergyCandidateGenerator;
import dfgg.application.recommend.v3.generator.ChampionBaselineReader;
import dfgg.application.recommend.v3.generator.PairBackoffLevel;
import dfgg.application.recommend.v3.generator.PairLiftCalculator;
import dfgg.application.recommend.v3.generator.PairScoreAggregate;
import dfgg.application.recommend.v3.generator.PairSynergyRetriever;
import dfgg.application.utils.WilsonScoreCalculator;
import dfgg.catalog.champion.ChampionPosition;
import dfgg.domain.itemstats.ChampionItemRollupRepository;
import dfgg.domain.itemstats.ChampionItemStatsRepository;
import dfgg.domain.itemstats.ChampionPairItemStatsRepository;
import dfgg.domain.itemstats.ItemStatsAggregationQueries;
import dfgg.domain.itemstats.PairRelation;
import dfgg.infrastructure.config.TierScopeConfiguration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;

@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({ItemStatsAggregationService.class, ItemStatsAggregationQueries.class, TierScopeConfiguration.class})
@Sql("/sql/ally-synergy-test-data.sql")
class AllySynergyCandidateGeneratorTest {

    /** 테스트 데이터의 구매 순서에 나오는 아이템. 모두 Core로 둔다 — Core 거르기는 이 테스트의 관심사가 아니다. */
    private static final Set<Long> CORE_ITEM_IDS = Set.of(3031L, 3068L, 3190L, 3222L, 3504L, 6617L);

    private static final long JANNA = 40L;
    private static final long JINX = 222L;
    private static final long KOGMAW = 96L;
    private static final long ORNN = 516L;
    private static final long AHRI = 103L;

    private static final long INCENSE = 3504L;   // 불타는 향로 — 징크스와 함께일 때
    private static final long MOONSTONE = 6617L; // 월석 재생기 — 코그모와 함께일 때
    private static final long MIKAEL = 3222L;
    private static final long LOCKET = 3190L;    // 오른과 1판 (지지도 부족)

    private static final int MINIMUM_PAIR_GAMES = 5;

    @Autowired
    private ItemStatsAggregationService aggregationService;
    @Autowired
    private ChampionPairItemStatsRepository pairRepository;
    @Autowired
    private ChampionItemStatsRepository championItemStatsRepository;
    @Autowired
    private ChampionItemRollupRepository championItemRollupRepository;

    private static final double NO_BASE_RATE_FLOOR = 0.0;

    private PairSynergyRetriever retriever;
    private AllySynergyCandidateGenerator generator;

    @BeforeEach
    void setUp() {
        aggregationService.aggregate(1);
        // 이 테스트는 아군별 점수 보존이 관심사다. base rate 하한은 별도 테스트에서 다룬다.
        retriever = new PairSynergyRetriever(
                pairRepository, new PairLiftCalculator(1.0, 159), MINIMUM_PAIR_GAMES,
                NO_BASE_RATE_FLOOR);
        generator = new AllySynergyCandidateGenerator(
                retriever, championItemStatsRepository, championItemRollupRepository,
                new WilsonScoreCalculator(), new ChampionBaselineReader(championItemStatsRepository, championItemRollupRepository)
        );
    }

    /**
     * 생성기가 lift 분모로 쓰는 것과 같은 값. 직접 조회와 생성기 결과를 비교하려면 같아야 한다.
     */
    private Map<Long, Integer> jannaBaseCounts() {
        Map<Long, Integer> countByItem = new java.util.HashMap<>();
        championItemStatsRepository
                .findByChampionIdAndPosition(Math.toIntExact(JANNA), ChampionPosition.SUPPORT)
                .forEach(stats -> countByItem.put(stats.getItemId(), stats.getPurchaseCountAll()));
        return countByItem;
    }

    private int jannaGameCount() {
        return championItemStatsRepository
                .findByChampionIdAndPosition(Math.toIntExact(JANNA), ChampionPosition.SUPPORT)
                .stream()
                .mapToInt(dfgg.domain.itemstats.ChampionItemStats::getChampionGameCountAll)
                .max().orElse(0);
    }

    private RecommendationQuery queryWithAllies(List<Long> allyChampionIds) {
        return new RecommendationQuery(
                JANNA, ChampionPosition.SUPPORT, List.of(),
                allyChampionIds, List.of(33L, 103L, 51L, 89L, 60L),
                "EMERALD", "16.17", CORE_ITEM_IDS
        );
    }

    private RecommendationQuery queryWithAlliesAndCore(List<Long> allyChampionIds, Set<Long> coreItemIds) {
        return new RecommendationQuery(
                JANNA, ChampionPosition.SUPPORT, List.of(),
                allyChampionIds, List.of(33L, 103L, 51L, 89L, 60L),
                "EMERALD", "16.17", coreItemIds
        );
    }

    @Test
    @DisplayName("포지션을 합친 통계로 물러나도 Core가 아닌 아이템을 내지 않는다 — #297")
    void generate_WhenBackedOffToRollupAndNonCoreItemsRankHighest_FillsTopKWithCoreItems() {
        // given: 잔나는 TOP 통계가 없어 rollup으로 물러나고, 아리와는 함께한 적이 없다. rollup 1·2위인 향로·월석이 Core가 아니다
        RecommendationQuery query = new RecommendationQuery(
                JANNA, ChampionPosition.TOP, List.of(),
                List.of(AHRI), List.of(33L, 51L, 89L, 60L, 222L),
                "EMERALD", "16.17", Set.of(MIKAEL, LOCKET)
        );

        // when
        GeneratorResult result = generator.generate(query, 2);

        // then
        assertThat(itemIdsOf(result)).containsExactly(MIKAEL, LOCKET);
    }

    @Test
    @DisplayName("아군과의 근거가 모두 Core가 아닌 아이템이면 챔피언 base rate로 물러난다 — #297")
    void generate_WhenEveryPairEvidenceIsNonCore_BacksOffToChampionBaseRate() {
        // given: 징크스와 함께일 때 산 향로·미카엘이 Core가 아니다
        RecommendationQuery query = queryWithAlliesAndCore(List.of(JINX), Set.of(MOONSTONE, LOCKET));

        // when
        GeneratorResult result = generator.generate(query, 10);

        // then: 근거가 없는데 TRIPLE 단계로 빈 결과를 내지 않는다
        assertThat(result.backoffLevel()).isEqualTo(PairBackoffLevel.BASE_RATE.ordinal());
    }

    @Test
    @DisplayName("base rate로 물러났을 때 Core가 아닌 아이템이 구매율 상위여도 topK를 Core 아이템으로 채운다 — #297")
    void generate_WhenBackedOffAndNonCoreItemsRankHighest_FillsTopKWithCoreItems() {
        // given: 잔나가 가장 많이 산 향로·월석이 Core가 아니고, 아리와는 함께한 적이 없다
        RecommendationQuery query = queryWithAlliesAndCore(List.of(AHRI), Set.of(MIKAEL, LOCKET));

        // when
        GeneratorResult result = generator.generate(query, 2);

        // then
        assertThat(itemIdsOf(result)).containsExactly(MIKAEL, LOCKET);
    }

    private List<Long> itemIdsOf(GeneratorResult result) {
        return result.rankedItems().stream().map(ScoredItem::itemId).toList();
    }

    @Test
    @DisplayName("아군 각각에 대해 따로 조회하고 결과를 union한다")
    void generate_WhenMultipleAllies_UnionsPerAllyCandidates() {
        // given: 향로는 징크스와, 월석은 코그모와 함께일 때 나온 아이템이다
        GeneratorResult result = generator.generate(queryWithAllies(List.of(JINX, KOGMAW)), 10);

        // then
        assertThat(itemIdsOf(result)).contains(INCENSE, MOONSTONE);
    }

    @Test
    @DisplayName("같은 챔피언이라도 아군이 누구냐에 따라 다른 아이템이 뜬다 — 이 generator의 존재 이유")
    void generate_WhenAllyDiffers_SurfacesDifferentItems() {
        // when
        List<Long> withJinx = itemIdsOf(generator.generate(queryWithAllies(List.of(JINX)), 10));
        List<Long> withKogmaw = itemIdsOf(generator.generate(queryWithAllies(List.of(KOGMAW)), 10));

        // then
        assertThat(withJinx).contains(INCENSE).doesNotContain(MOONSTONE);
        assertThat(withKogmaw).contains(MOONSTONE);
    }

    @Test
    @DisplayName("아군별 점수를 개별 보존한다 — 향로는 징크스 쪽 점수가 코그모 쪽보다 높다")
    void retrieve_WhenScoringPerAlly_KeepsEachAllyScoreSeparately() {
        // when
        Map<Long, PairScoreAggregate> byItem =
                retriever.scoresByItem(JANNA, List.of(JINX, KOGMAW), PairRelation.ALLY, CORE_ITEM_IDS,
                        jannaBaseCounts(), jannaGameCount());

        // then: 향로는 징크스와 8/10, 코그모와 1/10
        PairScoreAggregate incense = byItem.get(INCENSE);
        assertThat(incense.scoreOf(JINX)).isGreaterThan(incense.scoreOf(KOGMAW));
    }

    @Test
    @DisplayName("아군을 추가해도 기존 아군과의 점수는 변하지 않는다 — 5명을 하나의 window로 묶지 않는다는 증거")
    void retrieve_WhenAnotherAllyAdded_DoesNotChangeExistingAllyScores() {
        // given
        double beforeAdding = retriever.scoresByItem(JANNA, List.of(JINX), PairRelation.ALLY, CORE_ITEM_IDS,
                        jannaBaseCounts(), jannaGameCount())
                .get(INCENSE).scoreOf(JINX);

        // when: 관계없는 아군을 하나 더 넣는다
        double afterAdding = retriever.scoresByItem(JANNA, List.of(JINX, KOGMAW, ORNN), PairRelation.ALLY,
                        CORE_ITEM_IDS, jannaBaseCounts(), jannaGameCount())
                .get(INCENSE).scoreOf(JINX);

        // then: 통짜 window라면 아군이 늘 때마다 점수가 흔들린다
        assertThat(afterAdding).isEqualTo(beforeAdding);
    }

    @Test
    @DisplayName("아군 순서를 바꿔도 결과가 동일하다")
    void generate_WhenAllyOrderChanges_ProducesIdenticalResult() {
        // when
        GeneratorResult forward = generator.generate(queryWithAllies(List.of(JINX, KOGMAW, ORNN)), 10);
        GeneratorResult reversed = generator.generate(queryWithAllies(List.of(ORNN, KOGMAW, JINX)), 10);

        // then
        assertThat(itemIdsOf(reversed)).isEqualTo(itemIdsOf(forward));
    }

    @Test
    @DisplayName("함께한 판이 너무 적은 아군은 건너뛴다 — 우연을 궁합으로 읽지 않는다")
    void generate_WhenPairSampleIsTooThin_SkipsThatAlly() {
        // given: 잔나와 오른은 1판뿐이고 그때 솔라리를 샀다
        GeneratorResult result = generator.generate(queryWithAllies(List.of(JINX, ORNN)), 10);

        // then
        assertThat(itemIdsOf(result)).doesNotContain(LOCKET);
    }

    @Test
    @DisplayName("삼중항 표본이 충분하면 백오프하지 않는다")
    void generate_WhenTripleHasEnoughSupport_UsesTripleLevel() {
        // when
        GeneratorResult result = generator.generate(queryWithAllies(List.of(JINX, KOGMAW)), 10);

        // then
        assertThat(result.backoffLevel()).isEqualTo(PairBackoffLevel.TRIPLE.ordinal());
    }

    @Test
    @DisplayName("모든 아군의 표본이 부족하면 챔피언 base rate로 백오프한다 — 후보가 0이 되지 않게")
    void generate_WhenEveryAllyIsTooThin_BacksOffToChampionBaseRate() {
        // given: 아리와는 함께한 적이 없다
        GeneratorResult result = generator.generate(queryWithAllies(List.of(AHRI)), 10);

        // then
        assertThat(result.backoffLevel()).isEqualTo(PairBackoffLevel.BASE_RATE.ordinal());
        assertThat(itemIdsOf(result)).isNotEmpty();
    }

    @Test
    @DisplayName("어느 아군 때문에 올라온 후보인지를 결과에 남긴다 — 집계하면서 버리지 않는다")
    void generate_PreservesWhichAllyDroveEachCandidate() {
        // retriever는 아군별 점수를 이미 갖고 있는데, ScoredItem으로 옮기면서 max()만
        // 남기고 버리고 있었다. "누구 때문인가"는 추천 이유를 만들 때 필요하다.
        GeneratorResult result = generator.generate(queryWithAllies(List.of(JINX, KOGMAW)), 10);

        ScoredItem incense = result.rankedItems().stream()
                .filter(item -> item.itemId() == INCENSE)
                .findFirst().orElseThrow();

        assertThat(incense.scoreByChampionId()).containsKeys(JINX, KOGMAW);
    }

    @Test
    @DisplayName("남긴 아군별 점수가 개별 조회 결과와 같다 — 다시 계산하면 값이 갈릴 수 있다")
    void generate_PreservedAllyScoreMatchesTheDirectLookup() {
        double direct = retriever.scoresByItem(JANNA, List.of(JINX, KOGMAW), PairRelation.ALLY, CORE_ITEM_IDS,
                        jannaBaseCounts(), jannaGameCount())
                .get(INCENSE).scoreOf(JINX);

        GeneratorResult result = generator.generate(queryWithAllies(List.of(JINX, KOGMAW)), 10);
        ScoredItem incense = result.rankedItems().stream()
                .filter(item -> item.itemId() == INCENSE)
                .findFirst().orElseThrow();

        assertThat(incense.scoreByChampionId().get(JINX)).isEqualTo(direct);
    }

    @Test
    @DisplayName("랭킹 점수는 아군별 점수의 최댓값 그대로다 — 근거를 남겨도 순위는 달라지지 않는다")
    void generate_RankingScoreStillEqualsTheMaximumPerAllyScore() {
        GeneratorResult result = generator.generate(queryWithAllies(List.of(JINX, KOGMAW)), 10);

        assertThat(result.rankedItems()).allSatisfy(item ->
                assertThat(item.score())
                        .isEqualTo(item.scoreByChampionId().values().stream()
                                .mapToDouble(Double::doubleValue).max().orElseThrow()));
    }

    @Test
    @DisplayName("base rate로 백오프한 후보에는 아군을 붙이지 않는다 — 아군 덕이 아닌데 그렇게 말하면 거짓말이다")
    void generate_WhenBackedOffToChampionBaseRate_AttributesToNoAlly() {
        // 아리와는 함께한 적이 없어 아군 궁합이 아니라 챔피언 전반 통계로 뽑은 후보다.
        GeneratorResult result = generator.generate(queryWithAllies(List.of(AHRI)), 10);

        assertThat(result.backoffLevel()).isEqualTo(PairBackoffLevel.BASE_RATE.ordinal());
        assertThat(result.rankedItems())
                .isNotEmpty()
                .allSatisfy(item -> assertThat(item.scoreByChampionId()).isEmpty());
    }

    @Test
    @DisplayName("topK를 넘는 후보는 내지 않는다")
    void generate_WhenMoreCandidatesThanTopK_LimitsResultSize() {
        assertThat(generator.generate(queryWithAllies(List.of(JINX, KOGMAW)), 1).rankedItems())
                .hasSizeLessThanOrEqualTo(1);
    }

    @Test
    @DisplayName("source는 ALLY_SYNERGY다")
    void source_IsAllySynergy() {
        assertThat(generator.source()).isEqualTo(CandidateSource.ALLY_SYNERGY);
    }
}
