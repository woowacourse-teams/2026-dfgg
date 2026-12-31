package dfgg.recommendation.serving;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dfgg.catalog.champion.Champion;
import dfgg.catalog.champion.ChampionDto;
import dfgg.catalog.champion.ChampionRepository;
import dfgg.catalog.champion.ChampionService;
import dfgg.catalog.item.Item;
import dfgg.catalog.item.ItemExclusionGroups;
import dfgg.catalog.item.ItemService;
import dfgg.catalog.language.Language;
import dfgg.common.exception.InvalidRecommendationRequestException;
import dfgg.common.exception.NextItemRecommendationNotFoundException;
import dfgg.recommendation.candidate.CandidateGenerator;
import dfgg.recommendation.candidate.CandidateSource;
import dfgg.recommendation.candidate.CandidateUnion;
import dfgg.recommendation.candidate.GeneratorResult;
import dfgg.recommendation.candidate.HardValidityFilter;
import dfgg.recommendation.candidate.RecommendationQuery;
import dfgg.recommendation.candidate.ScoredItem;
import dfgg.recommendation.feature.FeatureVector;
import dfgg.recommendation.ranker.CandidateRanker;
import dfgg.recommendation.ranker.RankedCandidate;
import dfgg.recommendation.serving.dto.request.NextItemRecommendationRequest;
import dfgg.recommendation.serving.dto.response.NextItemRecommendationResponse;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.slf4j.LoggerFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class NextItemRecommendationServiceTest {

    private static final long KRAKEN = 6673L;
    private static final long INFINITY_EDGE = 3031L;
    private static final long LIANDRY = 6653L;
    private static final long MIKAELS_BLESSING = 3222L;
    private static final long ZEKES_CONVERGENCE = 3050L;

    private ChampionService championService;
    private ItemService itemService;
    private CandidateGenerator buildGenerator;
    private CandidateRanker candidateRanker;
    private ChampionRepository championRepository;
    private NextItemRecommendationService service;

    private final Logger serviceLogger = (Logger) LoggerFactory.getLogger(NextItemRecommendationService.class);
    private final ListAppender<ILoggingEvent> logAppender = new ListAppender<>();
    private Level previousLogLevel;

    @BeforeEach
    void setUp() {
        championService = mock(ChampionService.class);
        itemService = mock(ItemService.class);
        buildGenerator = mock(CandidateGenerator.class);
        candidateRanker = mock(CandidateRanker.class);
        championRepository = mock(dfgg.catalog.champion.ChampionRepository.class);
        when(itemService.findCoreItemIds()).thenReturn(Set.of(6673, 3031, 6653, 3222, 3050));

        when(championService.findChampionByName(any())).thenAnswer(invocation -> {
            Champion champion = mock(Champion.class);
            when(champion.getChampionId()).thenReturn(championIdOf(invocation.getArgument(0)));
            when(champion.getName()).thenReturn(java.util.Map.of("ko-KR", invocation.getArgument(0)));
            return champion;
        });
        when(buildGenerator.source()).thenReturn(CandidateSource.BUILD);
        when(candidateRanker.modelVersion()).thenReturn("test-ranker");

        service = new NextItemRecommendationService(
                championService, itemService, List.of(buildGenerator),
                new HardValidityFilter(new ItemExclusionGroups()), candidateRanker,
                new dfgg.recommendation.candidate.CandidateTopK(20, 20, 20, 30),
                trivialShapCalculator(),
                new dfgg.recommendation.serving.explanation.ChampionDirectory(championRepository),
                new dfgg.catalog.item.trait.ItemTraitCatalog(),
                new dfgg.catalog.image.ImageUrls("test-bucket", "ap-northeast-2", "99.1"),
                ServingPatchFixture.fixed("99.1")
        );
    }

    @AfterEach
    void detachLogAppender() {
        serviceLogger.detachAppender(logAppender);
        serviceLogger.setLevel(previousLogLevel);
    }

    /** 이 서비스의 로그를 붙잡는다. 레벨은 테스트가 정한다. */
    private void captureLogsAt(Level level) {
        previousLogLevel = serviceLogger.getLevel();
        serviceLogger.setLevel(level);
        logAppender.start();
        serviceLogger.addAppender(logAppender);
    }

    /** 이유 계산은 여기 관심사가 아니다. 분기 없는 트리라 기여도가 전부 0이 된다. */
    private dfgg.recommendation.ranker.TreeShapCalculator trivialShapCalculator() {
        var tree = new dfgg.recommendation.ranker.DecisionTree(
                new int[]{}, new double[]{}, new boolean[]{},
                new int[]{}, new int[]{}, new double[]{0.0},
                new double[]{}, new double[]{1.0});
        return new dfgg.recommendation.ranker.TreeShapCalculator(
                new dfgg.recommendation.ranker.GradientBoostedTrees(List.of(tree)),
                dfgg.recommendation.feature.FeatureName.values().length);
    }

    private long championIdOf(String name) {
        return switch (name) {
            case "야스오", "Yasuo" -> 157L;
            case "징크스" -> 222L;
            case "쓰레쉬" -> 412L;
            case "리신" -> 64L;
            case "오른" -> 516L;
            case "람머스" -> 33L;
            case "아리" -> 103L;
            case "케이틀린" -> 51L;
            case "레오나" -> 89L;
            default -> 60L;
        };
    }

    private NextItemRecommendationRequest request() {
        return new NextItemRecommendationRequest(
                new ChampionDto("야스오", "MID"), List.of(),
                List.of(new ChampionDto("징크스", "BOTTOM"), new ChampionDto("쓰레쉬", "SUPPORT"),
                        new ChampionDto("리신", "JUNGLE"), new ChampionDto("오른", "TOP")),
                List.of(new ChampionDto("람머스", "TOP"), new ChampionDto("아리", "MID"),
                        new ChampionDto("케이틀린", "BOTTOM"), new ChampionDto("레오나", "SUPPORT"),
                        new ChampionDto("엘리스", "JUNGLE")),
                "EMERALD", "16.17"
        );
    }

    private NextItemRecommendationRequest requestWithPatch(String patch) {
        return new NextItemRecommendationRequest(
                new ChampionDto("야스오", "MID"), List.of(),
                List.of(new ChampionDto("징크스", "BOTTOM"), new ChampionDto("쓰레쉬", "SUPPORT"),
                        new ChampionDto("리신", "JUNGLE"), new ChampionDto("오른", "TOP")),
                List.of(new ChampionDto("람머스", "TOP"), new ChampionDto("아리", "MID"),
                        new ChampionDto("케이틀린", "BOTTOM"), new ChampionDto("레오나", "SUPPORT"),
                        new ChampionDto("엘리스", "JUNGLE")),
                "EMERALD", patch
        );
    }

    private void givenCandidates(long... itemIds) {
        List<ScoredItem> scored = java.util.stream.LongStream.of(itemIds)
                .mapToObj(id -> new ScoredItem(id, 0.5))
                .toList();
        when(buildGenerator.generate(any(RecommendationQuery.class), anyInt()))
                .thenReturn(GeneratorResult.of(CandidateSource.BUILD, scored));
        when(itemService.findItemsByIds(any())).thenReturn(
                java.util.stream.LongStream.of(itemIds)
                        .mapToObj(id -> new Item(id, Map.of("ko-KR", "아이템" + id), List.of()))
                        .toList()
        );
    }

    /** 랭커는 순위와 함께 feature를 돌려준다. 여기서는 순서만 보므로 빈 벡터로 채운다. */
    private List<RankedCandidate> rankedOf(long... itemIds) {
        return java.util.stream.LongStream.of(itemIds)
                .mapToObj(id -> new RankedCandidate(id, 0.0, FeatureVector.empty()))
                .toList();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  "})
    @DisplayName("패치를 보내지 않으면 서비스의 현재 버전으로 추천한다")
    void recommendNextItem_WhenPatchMissing_UseCurrentLeagueVersion(String patch) {
        // given
        givenCandidates(KRAKEN);
        when(candidateRanker.rank(any(CandidateUnion.class), any(RecommendationQuery.class), anyInt()))
                .thenReturn(rankedOf(KRAKEN));

        // when
        service.recommendNextItem(requestWithPatch(patch), Language.KO_KR);

        // then
        ArgumentCaptor<RecommendationQuery> query = ArgumentCaptor.forClass(RecommendationQuery.class);
        verify(buildGenerator).generate(query.capture(), anyInt());
        assertThat(query.getValue().patch()).isEqualTo("99.1");
    }

    @Test
    @DisplayName("패치를 보내면 그 패치로 추천한다")
    void recommendNextItem_WhenPatchGiven_UseRequestedPatch() {
        // given
        givenCandidates(KRAKEN);
        when(candidateRanker.rank(any(CandidateUnion.class), any(RecommendationQuery.class), anyInt()))
                .thenReturn(rankedOf(KRAKEN));

        // when
        service.recommendNextItem(requestWithPatch("16.17"), Language.KO_KR);

        // then
        ArgumentCaptor<RecommendationQuery> query = ArgumentCaptor.forClass(RecommendationQuery.class);
        verify(buildGenerator).generate(query.capture(), anyInt());
        assertThat(query.getValue().patch()).isEqualTo("16.17");
    }

    @Test
    @DisplayName("최종 순서는 랭커가 정한 그대로다 — 서비스가 다시 정렬하지 않는다")
    void recommendNextItem_WhenRankerReturnsOrder_PreservesItExactly() {
        // given: 랭커가 generator 점수 순서와 다른 순서를 돌려줘도 그대로 따라야 한다
        givenCandidates(KRAKEN, INFINITY_EDGE, LIANDRY);
        when(candidateRanker.rank(any(CandidateUnion.class), any(RecommendationQuery.class), anyInt()))
                .thenReturn(rankedOf(LIANDRY, KRAKEN, INFINITY_EDGE));

        // when
        NextItemRecommendationResponse response = service.recommendNextItem(request(), Language.KO_KR);

        // then
        assertThat(response.recommendedItems()).extracting(item -> item.id())
                .containsExactly(LIANDRY, KRAKEN, INFINITY_EDGE);
    }

    @Test
    @DisplayName("요청마다 Core 아이템 ID를 한 번 읽어 query에 싣는다")
    void recommendNextItem_WhenRequested_LoadsCoreItemIdsOnceIntoQuery() {
        // given
        givenCandidates(KRAKEN);
        when(candidateRanker.rank(any(CandidateUnion.class), any(RecommendationQuery.class), anyInt()))
                .thenReturn(rankedOf(KRAKEN));

        // when
        service.recommendNextItem(request(), Language.KO_KR);

        // then
        ArgumentCaptor<RecommendationQuery> query = ArgumentCaptor.forClass(RecommendationQuery.class);
        verify(buildGenerator).generate(query.capture(), anyInt());
        assertThat(query.getValue().coreItemIds()).containsExactlyInAnyOrder(6673L, 3031L, 6653L, 3222L, 3050L);
        verify(itemService, times(1)).findCoreItemIds();
    }

    @Test
    @DisplayName("Core 아이템이 하나도 없으면 후보를 찾지 않고 NotFound를 던진다 — 404 계약을 유지한다")
    void recommendNextItem_WhenNoCoreItemExists_ThrowsNotFound() {
        // given
        when(itemService.findCoreItemIds()).thenReturn(Set.of());

        // when & then
        assertThatThrownBy(() -> service.recommendNextItem(request(), Language.KO_KR))
                .isInstanceOf(NextItemRecommendationNotFoundException.class);
        verify(buildGenerator, never()).generate(any(RecommendationQuery.class), anyInt());
    }

    @Test
    @DisplayName("후보가 하나도 없으면 기존과 같이 NotFound를 던진다 — 404 계약을 유지한다")
    void recommendNextItem_WhenNoCandidates_ThrowsNotFound() {
        // given
        when(buildGenerator.generate(any(RecommendationQuery.class), anyInt()))
                .thenReturn(GeneratorResult.of(CandidateSource.BUILD, List.of()));
        when(itemService.findItemsByIds(any())).thenReturn(List.of());
        when(candidateRanker.rank(any(), any(), anyInt())).thenReturn(List.of());

        // when & then
        assertThatThrownBy(() -> service.recommendNextItem(request(), Language.KO_KR))
                .isInstanceOf(NextItemRecommendationNotFoundException.class);
    }

    @Test
    @DisplayName("내 챔피언이 아군 목록에도 있으면 입력 오류다 — 서버 내부 오류로 새지 않는다")
    void recommendNextItem_WhenMyChampionIsAlsoAnAlly_ThrowsInvalidRequest() {
        // given
        NextItemRecommendationRequest request = new NextItemRecommendationRequest(
                new ChampionDto("야스오", "MID"), List.of(),
                List.of(new ChampionDto("야스오", "BOTTOM"), new ChampionDto("쓰레쉬", "SUPPORT"),
                        new ChampionDto("리신", "JUNGLE"), new ChampionDto("오른", "TOP")),
                List.of(new ChampionDto("람머스", "TOP"), new ChampionDto("아리", "MID"),
                        new ChampionDto("케이틀린", "BOTTOM"), new ChampionDto("레오나", "SUPPORT"),
                        new ChampionDto("엘리스", "JUNGLE")),
                "EMERALD", "16.17");

        // when & then
        assertThatThrownBy(() -> service.recommendNextItem(request, Language.KO_KR))
                .isInstanceOf(InvalidRecommendationRequestException.class);
    }

    @Test
    @DisplayName("다른 표기로 들어와도 같은 챔피언이면 입력 오류다 — 이름이 아니라 해석된 ID로 비교한다")
    void recommendNextItem_WhenMyChampionIsAnAllyUnderAnotherSpelling_ThrowsInvalidRequest() {
        // given
        NextItemRecommendationRequest request = new NextItemRecommendationRequest(
                new ChampionDto("야스오", "MID"), List.of(),
                List.of(new ChampionDto("Yasuo", "BOTTOM"), new ChampionDto("쓰레쉬", "SUPPORT"),
                        new ChampionDto("리신", "JUNGLE"), new ChampionDto("오른", "TOP")),
                List.of(new ChampionDto("람머스", "TOP"), new ChampionDto("아리", "MID"),
                        new ChampionDto("케이틀린", "BOTTOM"), new ChampionDto("레오나", "SUPPORT"),
                        new ChampionDto("엘리스", "JUNGLE")),
                "EMERALD", "16.17");

        // when & then
        assertThatThrownBy(() -> service.recommendNextItem(request, Language.KO_KR))
                .isInstanceOf(InvalidRecommendationRequestException.class);
    }

    @Test
    @DisplayName("traits는 팀이 정한 표시명으로 낸다 — enum 이름이 화면에 새지 않는다")
    void recommendNextItem_WhenItemHasTraits_ReturnsDisplayNames() {
        // given
        givenCandidates(MIKAELS_BLESSING);
        when(candidateRanker.rank(any(), any(), anyInt())).thenReturn(rankedOf(MIKAELS_BLESSING));

        // when
        NextItemRecommendationResponse response = service.recommendNextItem(request(), Language.KO_KR);

        // then
        assertThat(response.recommendedItems().getFirst().description().traits())
                .containsExactly("CC 해제 및 회복");
    }

    @Test
    @DisplayName("영어로 요청하면 traits를 영어 표시명으로 낸다")
    void recommendNextItem_WhenEnglishRequested_ReturnsEnglishDisplayNames() {
        // given
        givenCandidates(MIKAELS_BLESSING);
        when(candidateRanker.rank(any(), any(), anyInt())).thenReturn(rankedOf(MIKAELS_BLESSING));

        // when
        NextItemRecommendationResponse response = service.recommendNextItem(request(), Language.EN_US);

        // then
        assertThat(response.recommendedItems().getFirst().description().traits())
                .containsExactly("CC Cleanse & Heal");
    }

    @Test
    @DisplayName("표시명이 없는 판정용 특성은 traits에 싣지 않는다 — 빈 문자열이 화면에 새지 않는다")
    void recommendNextItem_WhenItemHasTraitWithoutDisplayName_OmitsIt() {
        // given: 지크의 융합은 표시용 특성과 v2 판정용 ENGAGE(표시명 없음)를 함께 갖는다
        givenCandidates(ZEKES_CONVERGENCE);
        when(candidateRanker.rank(any(), any(), anyInt())).thenReturn(rankedOf(ZEKES_CONVERGENCE));

        // when
        NextItemRecommendationResponse response = service.recommendNextItem(request(), Language.KO_KR);

        // then
        assertThat(response.recommendedItems().getFirst().description().traits())
                .containsExactly("궁극기 연계 피해 및 둔화");
    }

    @Test
    @DisplayName("DEBUG가 켜져 있으면 추천마다 순위를 낸 모델, SHAP 묶음 기여도, 후보 소속을 로그로 남긴다")
    void recommendNextItem_WhenDebugEnabled_LogsContributionsWithSources() {
        // given: 부호만으로는 의미가 정해지지 않는다 — 어느 generator가 찾았는지를 함께 남긴다
        captureLogsAt(Level.DEBUG);
        givenCandidates(KRAKEN);
        when(candidateRanker.rank(any(), any(), anyInt())).thenReturn(rankedOf(KRAKEN));

        // when
        service.recommendNextItem(request(), Language.KO_KR);

        // then
        assertThat(logAppender.list).extracting(ILoggingEvent::getFormattedMessage)
                .anySatisfy(message -> assertThat(message)
                        .contains("model=test-ranker", "itemId=" + KRAKEN, "sources=[BUILD]",
                                "baseValue=", "BUILD="));
    }

    @Test
    @DisplayName("DEBUG가 꺼져 있으면 기여도 로그를 남기지 않는다 — 계산 비용도 들지 않는다")
    void recommendNextItem_WhenDebugDisabled_LogsNoContributions() {
        // given
        captureLogsAt(Level.INFO);
        givenCandidates(KRAKEN);
        when(candidateRanker.rank(any(), any(), anyInt())).thenReturn(rankedOf(KRAKEN));

        // when
        service.recommendNextItem(request(), Language.KO_KR);

        // then
        assertThat(logAppender.list).extracting(ILoggingEvent::getFormattedMessage)
                .noneMatch(message -> message.contains("baseValue="));
    }

    @Test
    @DisplayName("양 팀에 같은 챔피언이 있어도 그대로 추천한다 — 신속 대전에서는 실제로 가능한 명단이다")
    void recommendNextItem_WhenSameChampionOnBothTeams_RecommendsWithBoth() {
        // given: 상대에 내 챔피언(야스오)과 아군 챔피언(징크스)이 또 있다
        givenCandidates(KRAKEN);
        when(candidateRanker.rank(any(), any(), anyInt())).thenReturn(rankedOf(KRAKEN));
        NextItemRecommendationRequest request = new NextItemRecommendationRequest(
                new ChampionDto("야스오", "MID"), List.of(),
                List.of(new ChampionDto("징크스", "BOTTOM"), new ChampionDto("쓰레쉬", "SUPPORT"),
                        new ChampionDto("리신", "JUNGLE"), new ChampionDto("오른", "TOP")),
                List.of(new ChampionDto("람머스", "TOP"), new ChampionDto("야스오", "MID"),
                        new ChampionDto("징크스", "BOTTOM"), new ChampionDto("레오나", "SUPPORT"),
                        new ChampionDto("엘리스", "JUNGLE")),
                "EMERALD", "16.17");

        // when
        NextItemRecommendationResponse response = service.recommendNextItem(request, Language.KO_KR);

        // then
        assertThat(response.recommendedItems()).extracting(item -> item.id()).containsExactly(KRAKEN);
        ArgumentCaptor<RecommendationQuery> query = ArgumentCaptor.forClass(RecommendationQuery.class);
        verify(buildGenerator).generate(query.capture(), anyInt());
        assertThat(query.getValue().allyChampionIds()).containsExactly(222L, 412L, 64L, 516L);
        assertThat(query.getValue().enemyChampionIds()).containsExactly(33L, 157L, 222L, 89L, 60L);
    }

    @Test
    @DisplayName("상대 안에서 같은 챔피언이 겹치면 입력 오류다")
    void recommendNextItem_WhenEnemyRepeats_ThrowsInvalidRequest() {
        // given
        NextItemRecommendationRequest request = new NextItemRecommendationRequest(
                new ChampionDto("야스오", "MID"), List.of(),
                List.of(new ChampionDto("징크스", "BOTTOM"), new ChampionDto("쓰레쉬", "SUPPORT"),
                        new ChampionDto("리신", "JUNGLE"), new ChampionDto("오른", "TOP")),
                List.of(new ChampionDto("람머스", "TOP"), new ChampionDto("아리", "MID"),
                        new ChampionDto("아리", "BOTTOM"), new ChampionDto("레오나", "SUPPORT"),
                        new ChampionDto("엘리스", "JUNGLE")),
                "EMERALD", "16.17");

        // when & then
        assertThatThrownBy(() -> service.recommendNextItem(request, Language.KO_KR))
                .isInstanceOf(InvalidRecommendationRequestException.class)
                .hasMessageContaining("아리");
    }

    @Test
    @DisplayName("아군 안에서 같은 챔피언이 겹쳐도 입력 오류다")
    void recommendNextItem_WhenAllyRepeats_ThrowsInvalidRequest() {
        // given
        NextItemRecommendationRequest request = new NextItemRecommendationRequest(
                new ChampionDto("야스오", "MID"), List.of(),
                List.of(new ChampionDto("징크스", "BOTTOM"), new ChampionDto("징크스", "SUPPORT"),
                        new ChampionDto("리신", "JUNGLE"), new ChampionDto("오른", "TOP")),
                List.of(new ChampionDto("람머스", "TOP"), new ChampionDto("아리", "MID"),
                        new ChampionDto("케이틀린", "BOTTOM"), new ChampionDto("레오나", "SUPPORT"),
                        new ChampionDto("엘리스", "JUNGLE")),
                "EMERALD", "16.17");

        // when & then
        assertThatThrownBy(() -> service.recommendNextItem(request, Language.KO_KR))
                .isInstanceOf(InvalidRecommendationRequestException.class)
                .hasMessageContaining("징크스");
    }

    @Test
    @DisplayName("구매 아이템이 포지션 상한에 닿아 풀템이면 빈 추천을 낸다")
    void recommendNextItem_WhenFullBuild_ReturnsEmptyRecommendation() {
        // given
        NextItemRecommendationRequest request = midRequestWithPurchased(
                List.of(3031L, 3036L, 3046L, 3072L, 3094L, 6672L));

        // when
        NextItemRecommendationResponse response = service.recommendNextItem(request, Language.KO_KR);

        // then
        assertThat(response.recommendedItems()).isEmpty();
    }

    @Test
    @DisplayName("상한 아래면 평소대로 추천한다 — 풀템 처리가 정상 요청을 막지 않는다")
    void recommendNextItem_WhenBelowPositionLimit_RecommendsAsUsual() {
        // given
        givenCandidates(KRAKEN);
        when(candidateRanker.rank(any(), any(), anyInt())).thenReturn(rankedOf(KRAKEN));
        NextItemRecommendationRequest request = midRequestWithPurchased(
                List.of(3031L, 3036L, 3046L, 3072L, 3094L));

        // when
        NextItemRecommendationResponse response = service.recommendNextItem(request, Language.KO_KR);

        // then
        assertThat(response.recommendedItems()).extracting(item -> item.id()).containsExactly(KRAKEN);
    }

    private NextItemRecommendationRequest midRequestWithPurchased(List<Long> purchasedItemIds) {
        return new NextItemRecommendationRequest(
                new ChampionDto("야스오", "MID"), purchasedItemIds,
                List.of(new ChampionDto("징크스", "BOTTOM"), new ChampionDto("쓰레쉬", "SUPPORT"),
                        new ChampionDto("리신", "JUNGLE"), new ChampionDto("오른", "TOP")),
                List.of(new ChampionDto("람머스", "TOP"), new ChampionDto("아리", "MID"),
                        new ChampionDto("케이틀린", "BOTTOM"), new ChampionDto("레오나", "SUPPORT"),
                        new ChampionDto("엘리스", "JUNGLE")),
                "EMERALD", "16.17");
    }
}
