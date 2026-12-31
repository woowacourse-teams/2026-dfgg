package dfgg.recommendation.serving;

import static dfgg.recommendation.feature.TestCompositions.NO_TAGS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import dfgg.catalog.champion.Champion;
import dfgg.catalog.champion.ChampionDto;
import dfgg.catalog.champion.ChampionPosition;
import dfgg.catalog.champion.ChampionRefDto;
import dfgg.catalog.champion.ChampionService;
import dfgg.catalog.datadragon.ItemResponse;
import dfgg.catalog.image.ImageUrls;
import dfgg.catalog.item.trait.ItemTraitCatalog;
import dfgg.catalog.language.Language;
import dfgg.common.exception.ChampionPositionNotFoundException;
import dfgg.common.exception.ComponentRecommendationUnavailableException;
import dfgg.common.exception.InvalidRecommendationRequestException;
import dfgg.common.exception.NextItemRecommendationNotFoundException;
import dfgg.recommendation.feature.ComponentCandidateFeatures;
import dfgg.recommendation.feature.CompositionFeatureCalculator;
import dfgg.recommendation.ranker.DecisionTree;
import dfgg.recommendation.ranker.GradientBoostedTrees;
import dfgg.recommendation.serving.component.ComponentPurchaseBundleMapper;
import dfgg.recommendation.serving.component.ComponentRecommendationQuery;
import dfgg.recommendation.serving.component.ComponentRecommendationRuntime;
import dfgg.recommendation.serving.component.ComponentRecommendationService;
import dfgg.recommendation.serving.component.ComponentRecommendationService.Status;
import dfgg.recommendation.serving.component.ComponentRecommendationService.TargetRecommendation;
import dfgg.recommendation.serving.component.ScoredPurchase;
import dfgg.recommendation.serving.dto.RecommendationDescription;
import dfgg.recommendation.serving.dto.RecommendedItemDto;
import dfgg.recommendation.serving.dto.request.InventoryItemRequest;
import dfgg.recommendation.serving.dto.request.NextItemRecommendationRequest;
import dfgg.recommendation.serving.dto.request.NextItemRecommendationV4Request;
import dfgg.recommendation.serving.dto.response.NextItemRecommendationResponse;
import dfgg.stats.position.ChampionPositionReader;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

class NextItemRecommendationV4ServiceTest {
    private final NextItemRecommendationService core = mock(NextItemRecommendationService.class);
    private final ComponentRecommendationService component = mock(ComponentRecommendationService.class);
    private final ChampionService champions = mock(ChampionService.class);
    private final CompositionFeatureCalculator compositions = mock(CompositionFeatureCalculator.class);
    private final ChampionPositionReader positions = mock(ChampionPositionReader.class);
    private final ImageUrls images = new ImageUrls("assets", "ap-northeast-2", "16.18");
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final Logger serviceLogger = (Logger) LoggerFactory.getLogger(NextItemRecommendationV4Service.class);
    private final ListAppender<ILoggingEvent> logAppender = new ListAppender<>();
    private ItemResponse catalog;
    private NextItemRecommendationV4Service service;

    @BeforeEach
    void setUp() throws Exception {
        catalog = new ObjectMapper().readValue("""
                {"version":"16.18","dataVersion":"16.18.1","data":{
                  "1036":{"name":"롱소드","gold":{"total":350,"purchasable":true}},
                  "1052":{"name":"증폭의 고서","gold":{"total":400,"purchasable":true}},
                  "1001":{"name":"장화","tags":["Boots"],"gold":{"total":300,"purchasable":true}},
                  "1033":{"name":"마법무효화의 망토","gold":{"total":400,"purchasable":true}},
                  "3133":{"name":"목표 A","from":["1036","1036"],"gold":{"total":1100,"purchasable":true}},
                  "3071":{"name":"목표 B","from":["1036","1036"],"gold":{"total":1100,"purchasable":true}},
                  "2055":{"name":"제어 와드","stacks":2,"gold":{"total":75,"purchasable":true}},
                  "3123":{"name":"처형인의 대검","gold":{"total":800,"purchasable":true}},
                  "3076":{"name":"덤불 조끼","gold":{"total":800,"purchasable":true}},
                  "3031":{"name":"무한의 대검","gold":{"total":3450,"purchasable":true}},
                  "3094":{"name":"고속 연사포","gold":{"total":2650,"purchasable":true}}
                },"englishNames":{"3123":"Executioner's Calling","3076":"Bramble Vest","1033":"Null-Magic Mantle"}}
                """, ItemResponse.class);
        service = service(ComponentRecommendationRuntime.available(component, catalog));
        for (int id = 1; id <= 9; id++) champion("champion" + id, id);
        champion("Garen", 86);
        logAppender.start();
        serviceLogger.addAppender(logAppender);
    }

    @AfterEach
    void detachLogAppender() {
        serviceLogger.detachAppender(logAppender);
    }

    private List<String> warnings() {
        return logAppender.list.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    @Test
    void Core_순서와_설명을_보존하고_목표별_최상위_구매_하나만_붙인다() {
        var request = request(null, List.of(new InventoryItemRequest(1036L, 2),
                new InventoryItemRequest(1001L, 1), new InventoryItemRequest(2055L, 2)));
        var first = coreItem(3133L);
        var second = coreItem(3086L);
        var third = coreItem(3071L);
        prepareCore(List.of(first, second, third));
        when(component.recommend(any(), eq(catalog))).thenReturn(List.of(
                new TargetRecommendation(3071, Status.OK, List.of(purchase(1052, 1)), null),
                new TargetRecommendation(3086, Status.NO_CANDIDATE, List.of(), "gold"),
                new TargetRecommendation(3133, Status.OK, List.of(purchase(1036, 2), purchase(1052, 1)), null)));

        var response = service.recommendNextItem(request, Language.KO_KR);

        assertThat(response.recommendedItems()).extracting(item -> item.id()).containsExactly(3133L, 3086L, 3071L);
        var recommended = response.recommendedItems().getFirst();
        assertThat(recommended.name()).isEqualTo(first.name());
        assertThat(recommended.imageUrl()).isEqualTo(first.imageUrl());
        assertThat(recommended.description()).isSameAs(first.description());
        assertThat(recommended.purchaseBundle().items()).hasSize(1);
        var item = recommended.purchaseBundle().items().getFirst();
        assertThat(item.itemId()).isEqualTo(1036L);
        assertThat(item.quantity()).isEqualTo(2);
        assertThat(item.name()).isEqualTo("롱소드");
        assertThat(item.imageUrl()).isEqualTo(images.itemOf(1036));
        assertThat(recommended.purchaseBundle().purchaseOrder()).containsExactly(1036L, 1036L);
        assertThat(recommended.purchaseBundle().additionalCost()).isEqualTo(700);
        assertThat(response.recommendedItems().get(1).purchaseBundle()).isNull();
        assertThat(response.recommendedItems().get(2).purchaseBundle().items().getFirst().itemId()).isEqualTo(1052L);

        var captured = ArgumentCaptor.forClass(ComponentRecommendationQuery.class);
        verify(component).recommend(captured.capture(), eq(catalog));
        var query = captured.getValue();
        assertThat(query.targetItemIds()).containsExactly(3133, 3086, 3071);
        assertThat(query.inventory().quantities()).isEqualTo(Map.of(1036, 2, 1001, 1, 2055, 2));
        assertThat(query.inventory().bootsInQuestSlot()).isFalse();
        assertThat(query.inventory().controlWardsInQuestSlot()).isFalse();
        assertThat(query.availableGold()).isEqualTo(1000);
        assertThat(query.gameTimeMs()).isEqualTo(600_000);
        assertThat(query.championId()).isEqualTo(86);
        assertThat(query.patch()).isEqualTo("16.18");
        assertThat(query.composition()).isSameAs(NO_TAGS);
        verify(core).recommendNextItem(new NextItemRecommendationRequest(request.myChampion(), List.of(3031L),
                request.allies(), request.enemies(), "EMERALD", "16.18"), Language.KO_KR);
        verify(compositions).calculate(List.of(1L, 2L, 3L, 4L), List.of(5L, 6L, 7L, 8L, 9L));
    }

    @Test
    void 요청_중에_카탈로그가_새_패치로_바뀌어도_처음_꺼낸_카탈로그로_끝까지_계산한다() {
        prepareCore(List.of(coreItem(3133)));
        ComponentRecommendationRuntime runtime = ComponentRecommendationRuntime.available(component, catalog);
        when(core.recommendNextItem(any(), any())).thenAnswer(invocation -> {
            runtime.replaceCatalog(new ItemResponse(null, "16.19.1", Map.of()));
            return new NextItemRecommendationResponse(List.of(coreItem(3133)));
        });
        when(component.recommend(any(), any())).thenReturn(List.of(
                new TargetRecommendation(3133, Status.NO_CANDIDATE, List.of(), null)));

        service(runtime).recommendNextItem(request(null, List.of()), Language.KO_KR);

        var query = ArgumentCaptor.forClass(ComponentRecommendationQuery.class);
        verify(component).recommend(query.capture(), eq(catalog));
        assertThat(query.getValue().patch()).isEqualTo("16.18");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "16.18", "16.17", "16.18.1", "invalid"})
    void 요청_패치와_무관하게_운영_패치를_Core와_Component에_동일하게_전달한다(String patch) {
        prepareCore(List.of(coreItem(3133)));
        when(component.recommend(any(), eq(catalog))).thenReturn(List.of(
                new TargetRecommendation(3133, Status.NO_CANDIDATE, List.of(), null)));
        service.recommendNextItem(request(patch, List.of()), Language.KO_KR);
        var coreRequest = ArgumentCaptor.forClass(NextItemRecommendationRequest.class);
        verify(core).recommendNextItem(coreRequest.capture(), eq(Language.KO_KR));
        assertThat(coreRequest.getValue().patch()).isEqualTo("16.18");
        var captured = ArgumentCaptor.forClass(ComponentRecommendationQuery.class);
        verify(component).recommend(captured.capture(), eq(catalog));
        assertThat(captured.getValue().patch()).isEqualTo("16.18");
    }

    @Test
    void 실제_Component_계산에서도_각_목표가_같은_재료와_예산을_독립적으로_사용한다() {
        prepareCore(List.of(coreItem(3133), coreItem(3071)));
        var model = new GradientBoostedTrees(List.of(new DecisionTree(new int[]{5}, new double[]{0.5},
                new boolean[]{true}, new int[]{-1}, new int[]{-2}, new double[]{0, 10},
                new double[]{2}, new double[]{1, 1})));
        var connected = service(ComponentRecommendationRuntime.available(new ComponentRecommendationService(model), catalog));

        var response = connected.recommendNextItem(request(null, List.of(new InventoryItemRequest(1036L, 1))), Language.KO_KR);

        assertThat(response.recommendedItems()).hasSize(2).allSatisfy(item -> {
            assertThat(item.purchaseBundle()).isNotNull();
            assertThat(item.purchaseBundle().additionalCost()).isEqualTo(750);
            assertThat(item.purchaseBundle().purchaseOrder()).containsExactly(item.id());
        });
    }

    @Test
    void 원딜이_코어_다섯개와_신발로_일반_6슬롯을_채워도_7번째_코어의_구매_묶음을_만든다() {
        prepareCore(List.of(coreItem(3133)));
        champion("Jinx", 222);
        var model = new GradientBoostedTrees(List.of(new DecisionTree(new int[]{5}, new double[]{0.5},
                new boolean[]{true}, new int[]{-1}, new int[]{-2}, new double[]{0, 10},
                new double[]{2}, new double[]{1, 1})));
        var connected = service(ComponentRecommendationRuntime.available(new ComponentRecommendationService(model), catalog));
        var inventory = List.of(new InventoryItemRequest(3031L, 1), new InventoryItemRequest(3094L, 1),
                new InventoryItemRequest(3071L, 1), new InventoryItemRequest(3123L, 1),
                new InventoryItemRequest(3076L, 1), new InventoryItemRequest(1001L, 1));

        var response = connected.recommendNextItem(bottomRequest(inventory, 2000L), Language.KO_KR);

        assertThat(response.recommendedItems()).singleElement().satisfies(item -> {
            assertThat(item.purchaseBundle()).isNotNull();
            assertThat(item.purchaseBundle().purchaseOrder()).containsExactly(3133L);
            assertThat(item.purchaseBundle().additionalCost()).isEqualTo(1100);
        });
    }

    @Test
    void 원딜이_하위_재료까지_들어_일반_슬롯이_6칸을_넘어도_예외_없이_구매_묶음을_만든다() {
        prepareCore(List.of(coreItem(3133)));
        champion("Jinx", 222);
        var model = new GradientBoostedTrees(List.of(new DecisionTree(new int[]{5}, new double[]{0.5},
                new boolean[]{true}, new int[]{-1}, new int[]{-2}, new double[]{0, 10},
                new double[]{2}, new double[]{1, 1})));
        var connected = service(ComponentRecommendationRuntime.available(new ComponentRecommendationService(model), catalog));
        // 신발까지 일반 슬롯으로 세면 7칸이다.
        var inventory = List.of(new InventoryItemRequest(3031L, 1), new InventoryItemRequest(3094L, 1),
                new InventoryItemRequest(3071L, 1), new InventoryItemRequest(3123L, 1),
                new InventoryItemRequest(3076L, 1), new InventoryItemRequest(1001L, 1),
                new InventoryItemRequest(1036L, 1));

        var response = connected.recommendNextItem(bottomRequest(inventory, 2000L), Language.KO_KR);

        assertThat(response.recommendedItems()).singleElement().satisfies(item -> {
            assertThat(item.purchaseBundle()).isNotNull();
            assertThat(item.purchaseBundle().purchaseOrder()).containsExactly(3133L);
            assertThat(item.purchaseBundle().additionalCost()).isEqualTo(750);
        });
    }

    @Test
    void 원딜이_코어_다섯개와_신발로_일반_6슬롯을_채워도_상황_대응_아이템을_추천한다() {
        prepareCore(List.of(coreItem(3133)));
        champion("Jinx", 222);
        Champion kennen = mock(Champion.class);
        when(kennen.getChampionId()).thenReturn(7L);
        when(kennen.getName()).thenReturn(Map.of("ko-KR", "케넨"));
        when(kennen.getRiotKey()).thenReturn("Kennen");
        when(champions.findChampionByName("champion7")).thenReturn(kennen);
        when(component.recommend(any(), eq(catalog))).thenReturn(List.of(
                new TargetRecommendation(3133, Status.OK, List.of(purchase(1036, 1)), null)));
        var lookup = new dfgg.recommendation.component.SituationalComponentLookup("16.18",
                Map.of(new dfgg.recommendation.component.SituationalComponentLookup.LiftKey(1033, 7, "BOTTOM"),
                        new dfgg.recommendation.component.SituationalComponentLookup.Lift(40, 3.0)),
                Map.of(new dfgg.recommendation.component.SituationalComponentLookup.BaseKey(222, "BOTTOM", 1033), .10));
        var situational = dfgg.recommendation.serving.situational.SituationalComponentRuntime.available(
                lookup, new dfgg.recommendation.component.SituationalThresholds(2.0, .01));
        var inventory = List.of(new InventoryItemRequest(3031L, 1), new InventoryItemRequest(3094L, 1),
                new InventoryItemRequest(3071L, 1), new InventoryItemRequest(3123L, 1),
                new InventoryItemRequest(3076L, 1), new InventoryItemRequest(1001L, 1));

        var response = service(ComponentRecommendationRuntime.available(component, catalog), situational)
                .recommendNextItem(bottomRequest(inventory, 2000L), Language.KO_KR);

        assertThat(response.situationalItems()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(1033L);
            assertThat(item.additionalCost()).isEqualTo(400);
            assertThat(item.affordable()).isTrue();
        });
    }

    @Test
    void 준비되지_않은_Component는_상세_원인_없는_서비스_불가_예외를_반환한다() {
        var unavailable = service(ComponentRecommendationRuntime.unavailable());
        assertThatThrownBy(() -> unavailable.recommendNextItem(request(null, List.of()), Language.KO_KR))
                .isInstanceOf(ComponentRecommendationUnavailableException.class)
                .hasMessage("현재 Component 추천을 사용할 수 없습니다.");
        verifyNoInteractions(core, component, champions, compositions);
    }

    @Test
    void 모르는_보유_아이템은_입력_오류로_거부한다() {
        assertThatThrownBy(() -> service.recommendNextItem(request(null, List.of(new InventoryItemRequest(999L, 1))), Language.KO_KR))
                .isInstanceOf(InvalidRecommendationRequestException.class).hasMessageContaining("999");
        verifyNoInteractions(core, component, champions, compositions);
    }

    @Test
    void Core가_빈_결과이면_Component를_계산하지_않는다() {
        when(core.recommendNextItem(any(), any())).thenReturn(new NextItemRecommendationResponse(List.of()));
        assertThat(service.recommendNextItem(request(null, List.of()), Language.KO_KR).recommendedItems()).isEmpty();
        verifyNoInteractions(component, compositions);
    }

    @Test
    void 단계별_시간을_한_번씩_기록하고_네_단계의_합은_전체를_넘지_않는다() {
        prepareCore(List.of(coreItem(3133)));
        when(component.recommend(any(), eq(catalog))).thenReturn(List.of(
                new TargetRecommendation(3133, Status.NO_CANDIDATE, List.of(), null)));

        service.recommendNextItem(request(null, List.of()), Language.KO_KR);

        var stages = List.of("prepare", "core", "situational", "component");
        for (String stage : stages) assertThat(stageTimer(stage).count()).as(stage).isEqualTo(1);
        assertThat(stageTimer("total").count()).isEqualTo(1);
        double sum = stages.stream().mapToDouble(stage -> stageTimer(stage).totalTime(TimeUnit.NANOSECONDS)).sum();
        assertThat(sum).isLessThanOrEqualTo(stageTimer("total").totalTime(TimeUnit.NANOSECONDS));
        assertThat(meterRegistry.find(NextItemRecommendationV4Service.EMPTY_CORE_METRIC).counter()).isNull();
    }

    @Test
    void Core가_빈_결과이면_Component_시간은_기록하지_않고_빈_Core_횟수를_센다() {
        when(core.recommendNextItem(any(), any())).thenReturn(new NextItemRecommendationResponse(List.of()));

        service.recommendNextItem(request(null, List.of()), Language.KO_KR);

        assertThat(meterRegistry.find(NextItemRecommendationV4Service.STAGE_METRIC).tag("stage", "component").timer()).isNull();
        assertThat(meterRegistry.get(NextItemRecommendationV4Service.EMPTY_CORE_METRIC).counter().count()).isEqualTo(1);
        assertThat(stageTimer("total").count()).isEqualTo(1);
    }

    @Test
    void Core의_실패를_빈_정상_응답으로_바꾸지_않는다() {
        var failure = new NextItemRecommendationNotFoundException("Garen", "TOP");
        when(core.recommendNextItem(any(), any())).thenThrow(failure);
        assertThatThrownBy(() -> service.recommendNextItem(request(null, List.of()), Language.KO_KR)).isSameAs(failure);
        verifyNoInteractions(component, compositions);
    }

    @Test
    void 목표_실패나_결과_누락은_Core를_제거하지_않는다() {
        prepareCore(List.of(coreItem(3133), coreItem(3086), coreItem(3071)));
        when(component.recommend(any(), eq(catalog))).thenReturn(List.of(
                new TargetRecommendation(3133, Status.CALCULATION_FAILED, List.of(), "internal failure"),
                new TargetRecommendation(3086, Status.OK, List.of(), null)));
        var response = service.recommendNextItem(request(null, List.of()), Language.KO_KR);
        assertThat(response.recommendedItems()).hasSize(3).allSatisfy(item -> assertThat(item.purchaseBundle()).isNull());
    }

    @Test
    void 표시_정보가_없는_묶음만_제외하고_다른_Core의_묶음은_유지한다() {
        prepareCore(List.of(coreItem(3133), coreItem(3086)));
        when(component.recommend(any(), eq(catalog))).thenReturn(List.of(
                new TargetRecommendation(3133, Status.OK, List.of(purchase(999, 1), purchase(1036, 1)), null),
                new TargetRecommendation(3086, Status.OK, List.of(purchase(1052, 1)), null)));
        var response = service.recommendNextItem(request(null, List.of()), Language.KO_KR);
        assertThat(response.recommendedItems().getFirst().purchaseBundle()).isNull();
        assertThat(response.recommendedItems().getLast().purchaseBundle()).isNotNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', textBlock = """
            KO_KR | 처형인의 대검 | 워윅 | 치유 감소 부여
            EN_US | "Executioner's Calling" | Warwick | Applies Healing Reduction
            """)
    void 상대_조합_근거가_있으면_효과당_하나의_상황_대응_아이템을_요청_언어로_함께_반환한다(
            Language language, String itemName, String championName, String trait) {
        prepareCore(List.of(coreItem(3133)));
        Champion warwick = mock(Champion.class);
        when(warwick.getChampionId()).thenReturn(7L);
        when(warwick.getName()).thenReturn(Map.of("ko-KR", "워윅", "en-US", "Warwick"));
        when(warwick.getRiotKey()).thenReturn("Warwick");
        when(champions.findChampionByName("champion7")).thenReturn(warwick);
        when(component.recommend(any(), eq(catalog))).thenReturn(List.of(
                new TargetRecommendation(3133, Status.OK, List.of(purchase(1036, 1)), null)));
        var lookup = new dfgg.recommendation.component.SituationalComponentLookup("16.18",
                Map.of(new dfgg.recommendation.component.SituationalComponentLookup.LiftKey(3123, 7, "TOP"), new dfgg.recommendation.component.SituationalComponentLookup.Lift(40, 3.0),
                        new dfgg.recommendation.component.SituationalComponentLookup.LiftKey(3076, 7, "TOP"), new dfgg.recommendation.component.SituationalComponentLookup.Lift(40, 2.5)),
                Map.of(new dfgg.recommendation.component.SituationalComponentLookup.BaseKey(86, "TOP", 3123), .05,
                        new dfgg.recommendation.component.SituationalComponentLookup.BaseKey(86, "TOP", 3076), .10));
        var situational = dfgg.recommendation.serving.situational.SituationalComponentRuntime.available(
                lookup, new dfgg.recommendation.component.SituationalThresholds(2.0, .01));

        var response = service(ComponentRecommendationRuntime.available(component, catalog), situational)
                .recommendNextItem(request(null, List.of(new InventoryItemRequest(1036L, 2))), language);

        assertThat(response.recommendedItems()).hasSize(1);
        assertThat(response.situationalItems()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(3123L);
            assertThat(item.name()).isEqualTo(itemName);
            assertThat(item.description().counter()).extracting(ChampionRefDto::name).containsExactly(championName);
            assertThat(item.description().ally()).isEmpty();
            assertThat(item.description().traits()).containsExactly(trait);
            assertThat(item.additionalCost()).isEqualTo(800);
            assertThat(item.affordable()).isTrue();
        });
    }

    @Test
    void 상황_대응_조회표가_없으면_빈_목록을_반환한다() {
        prepareCore(List.of(coreItem(3133)));
        when(component.recommend(any(), eq(catalog))).thenReturn(List.of(
                new TargetRecommendation(3133, Status.OK, List.of(purchase(1036, 1)), null)));
        assertThat(service.recommendNextItem(request(null, List.of()), Language.KO_KR).situationalItems()).isEmpty();
    }

    @Test
    void 구매_수량과_실행_순서가_모순인_묶음은_반환하지_않는다() {
        prepareCore(List.of(coreItem(3133)));
        var candidate = new ComponentCandidateFeatures(Map.of(1036, 1, 1052, 1), List.of(1036), Map.of(), features());
        when(component.recommend(any(), eq(catalog))).thenReturn(List.of(
                new TargetRecommendation(3133, Status.OK, List.of(new ScoredPurchase(candidate, 750, 1, 1)), null)));
        assertThat(service.recommendNextItem(request(null, List.of()), Language.KO_KR).recommendedItems().getFirst().purchaseBundle()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "NONE"})
    @DisplayName("훈련모드에서 포지션이 비었거나 라인이 아니면 주 라인으로 Core와 Component를 추천한다")
    void recommendNextItem_WhenPracticePositionUnknown_RecommendWithMainPosition(String position) {
        // given
        prepareCore(List.of(coreItem(3133)));
        when(positions.mainPositionOf(86)).thenReturn(Optional.of(ChampionPosition.JUNGLE));
        when(component.recommend(any(), eq(catalog))).thenReturn(List.of(
                new TargetRecommendation(3133, Status.OK, List.of(purchase(1036, 1)), null)));
        var request = practiceRequest(position);

        // when
        var response = service.recommendNextItem(request, Language.KO_KR);

        // then
        assertThat(response.recommendedItems()).singleElement()
                .satisfies(item -> assertThat(item.purchaseBundle()).isNotNull());
        verify(core).recommendNextItem(new NextItemRecommendationRequest(new ChampionDto("Garen", "JUNGLE"),
                List.of(), List.of(), List.of(), null, "16.18"), Language.KO_KR);
        var captured = ArgumentCaptor.forClass(ComponentRecommendationQuery.class);
        verify(component).recommend(captured.capture(), eq(catalog));
        assertThat(captured.getValue().position()).isEqualTo(ChampionPosition.JUNGLE);
        verify(compositions).calculate(List.of(), List.of());
    }

    @Test
    @DisplayName("훈련모드라도 포지션을 보냈으면 주 라인을 찾지 않고 그 포지션으로 추천한다")
    void recommendNextItem_WhenPracticePositionGiven_UseGivenPosition() {
        // given
        prepareCore(List.of(coreItem(3133)));
        when(component.recommend(any(), eq(catalog))).thenReturn(List.of(
                new TargetRecommendation(3133, Status.NO_CANDIDATE, List.of(), null)));

        // when
        service.recommendNextItem(practiceRequest("TOP"), Language.KO_KR);

        // then
        verify(positions, never()).mainPositionOf(org.mockito.ArgumentMatchers.anyLong());
        verify(core).recommendNextItem(new NextItemRecommendationRequest(new ChampionDto("Garen", "TOP"),
                List.of(), List.of(), List.of(), null, "16.18"), Language.KO_KR);
    }

    @Test
    @DisplayName("훈련모드에서 주 라인 기록도 없는 챔피언이면 추천하지 않고 알린다")
    void recommendNextItem_WhenPracticePositionMissingAndNoStats_ThrowChampionPositionNotFoundException() {
        // given
        prepareCore(List.of(coreItem(3133)));
        when(positions.mainPositionOf(86)).thenReturn(Optional.empty());

        // when & then
        assertThatThrownBy(() -> service.recommendNextItem(practiceRequest(""), Language.KO_KR))
                .isInstanceOf(ChampionPositionNotFoundException.class)
                .hasMessageContaining("Garen");
        verifyNoInteractions(core, component);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 3100, 3110, 3130, 3140})
    @DisplayName("훈련모드·사용자 설정 게임은 한 팀에서 겹치거나 모르는 챔피언을 빼고 추천한다")
    void recommendNextItem_WhenFreeRosterHasDuplicatesAndUnknowns_RecommendWithCleanRoster(int queueId) {
        // given
        prepareCore(List.of(coreItem(3133)));
        unknownChampion("Target Dummy");
        when(component.recommend(any(), eq(catalog))).thenReturn(List.of(
                new TargetRecommendation(3133, Status.NO_CANDIDATE, List.of(), null)));
        var request = new NextItemRecommendationV4Request(new ChampionDto("Garen", "TOP"), List.of(),
                List.of(new ChampionDto("Garen", "NONE"), new ChampionDto("champion1", "NONE"),
                        new ChampionDto("champion2", "NONE"), new ChampionDto("champion2", "NONE"),
                        new ChampionDto("", "NONE")),
                List.of(new ChampionDto("Garen", "NONE"), new ChampionDto("champion1", "NONE"),
                        new ChampionDto("champion1", "NONE"), new ChampionDto("Target Dummy", "NONE"),
                        new ChampionDto(null, "NONE")),
                null, null, List.of(), 1000L, 600_000L, queueId);

        // when
        service.recommendNextItem(request, Language.KO_KR);

        // then
        verify(core).recommendNextItem(new NextItemRecommendationRequest(new ChampionDto("Garen", "TOP"), List.of(),
                List.of(new ChampionDto("champion1", "NONE"), new ChampionDto("champion2", "NONE")),
                List.of(new ChampionDto("Garen", "NONE"), new ChampionDto("champion1", "NONE")),
                null, "16.18"), Language.KO_KR);
        verify(compositions).calculate(List.of(1L, 2L), List.of(86L, 1L));
        assertThat(warnings()).isEmpty();
    }

    @Test
    @DisplayName("일반 게임도 변신해서 모르는 이름이 되거나 같은 팀과 겹친 챔피언만 빼고 추천한다")
    void recommendNextItem_WhenRegularQueueHasTransformedChampions_RecommendWithoutThem() {
        // given: 와드와 미니언 이름으로 온 챔피언, 아군 모습(나, champion2)으로 변신한 니코
        prepareCore(List.of(coreItem(3133)));
        unknownChampion("Sight Ward");
        unknownChampion("Blue_Minion_Wizard");
        when(component.recommend(any(), eq(catalog))).thenReturn(List.of(
                new TargetRecommendation(3133, Status.NO_CANDIDATE, List.of(), null)));
        var request = regularRequest(
                List.of(new ChampionDto("Garen", "MID"), new ChampionDto("champion2", "JUNGLE"),
                        new ChampionDto("champion2", "BOTTOM"), new ChampionDto("Blue_Minion_Wizard", "SUPPORT")),
                List.of(new ChampionDto("Sight Ward", "TOP"), new ChampionDto("champion5", "JUNGLE"),
                        new ChampionDto("champion6", "MID"), new ChampionDto("champion7", "BOTTOM"),
                        new ChampionDto("champion8", "SUPPORT")));

        // when
        service.recommendNextItem(request, Language.KO_KR);

        // then
        verify(core).recommendNextItem(new NextItemRecommendationRequest(new ChampionDto("Garen", "TOP"), List.of(),
                List.of(new ChampionDto("champion2", "JUNGLE")),
                List.of(new ChampionDto("champion5", "JUNGLE"), new ChampionDto("champion6", "MID"),
                        new ChampionDto("champion7", "BOTTOM"), new ChampionDto("champion8", "SUPPORT")),
                null, "16.18"), Language.KO_KR);
        verify(compositions).calculate(List.of(2L), List.of(5L, 6L, 7L, 8L));
        assertThat(warnings()).singleElement().asString()
                .contains("[Garen, champion2, Blue_Minion_Wizard, Sight Ward]");
    }

    @Test
    @DisplayName("일반 게임에서 상대가 나나 아군과 같은 챔피언이면 명단을 그대로 Core에 넘긴다")
    void recommendNextItem_WhenRegularQueueHasSameChampionOnBothTeams_PassRosterAsIs() {
        // given
        prepareCore(List.of(coreItem(3133)));
        var allies = List.of(new ChampionDto("champion1", "MID"), new ChampionDto("champion2", "JUNGLE"),
                new ChampionDto("champion3", "BOTTOM"), new ChampionDto("champion4", "SUPPORT"));
        var enemies = List.of(new ChampionDto("Garen", "TOP"), new ChampionDto("champion2", "JUNGLE"),
                new ChampionDto("champion6", "MID"), new ChampionDto("champion7", "BOTTOM"),
                new ChampionDto("champion8", "SUPPORT"));

        // when
        service.recommendNextItem(regularRequest(allies, enemies), Language.KO_KR);

        // then
        verify(core).recommendNextItem(new NextItemRecommendationRequest(new ChampionDto("Garen", "TOP"), List.of(),
                allies, enemies, null, "16.18"), Language.KO_KR);
    }

    private void unknownChampion(String name) {
        when(champions.findChampionByName(name))
                .thenThrow(new dfgg.common.exception.ChampionNotFoundException(name));
    }

    private NextItemRecommendationV4Request regularRequest(List<ChampionDto> allies, List<ChampionDto> enemies) {
        return new NextItemRecommendationV4Request(new ChampionDto("Garen", "TOP"), List.of(), allies, enemies,
                null, null, List.of(), 1000L, 600_000L, 480);
    }

    private NextItemRecommendationV4Request practiceRequest(String position) {
        return new NextItemRecommendationV4Request(new ChampionDto("Garen", position), List.of(), List.of(),
                List.of(), null, null, List.of(), 1000L, 600_000L, 3140);
    }

    private io.micrometer.core.instrument.Timer stageTimer(String stage) {
        return meterRegistry.get(NextItemRecommendationV4Service.STAGE_METRIC).tag("stage", stage).timer();
    }

    private void prepareCore(List<RecommendedItemDto> items) {
        when(core.recommendNextItem(any(), any())).thenReturn(new NextItemRecommendationResponse(items));
        when(compositions.calculate(anyList(), anyList())).thenReturn(NO_TAGS);
    }

    private void champion(String name, long id) {
        Champion champion = mock(Champion.class);
        when(champion.getChampionId()).thenReturn(id);
        when(champions.findChampionByName(name)).thenReturn(champion);
    }

    private RecommendedItemDto coreItem(long id) {
        return new RecommendedItemDto(id, "core" + id, "core-image" + id,
                new RecommendationDescription(List.of(), List.of(), List.of("trait")));
    }

    private List<Double> features() {
        return java.util.Collections.nCopies(ComponentCandidateFeatures.FEATURE_NAMES.size(), 0.0);
    }

    private ScoredPurchase purchase(int id, int quantity) {
        return new ScoredPurchase(new ComponentCandidateFeatures(Map.of(id, quantity),
                java.util.Collections.nCopies(quantity, id), Map.of(), features()), 350L * quantity, 1, 1);
    }

    private NextItemRecommendationV4Service service(ComponentRecommendationRuntime runtime) {
        return service(runtime, dfgg.recommendation.serving.situational.SituationalComponentRuntime.disabled());
    }

    private NextItemRecommendationV4Service service(ComponentRecommendationRuntime runtime,
            dfgg.recommendation.serving.situational.SituationalComponentRuntime situational) {
        return new NextItemRecommendationV4Service(core, runtime, champions, positions, compositions,
                new ComponentPurchaseBundleMapper(images),
                situational, new dfgg.recommendation.serving.situational.SituationalItemMapper(images, new ItemTraitCatalog()),
                meterRegistry);
    }

    private NextItemRecommendationV4Request request(String patch, List<InventoryItemRequest> inventory) {
        var allies = java.util.stream.IntStream.rangeClosed(1, 4).mapToObj(i -> new ChampionDto("champion" + i, "TOP")).toList();
        var enemies = java.util.stream.IntStream.rangeClosed(5, 9).mapToObj(i -> new ChampionDto("champion" + i, "TOP")).toList();
        return new NextItemRecommendationV4Request(new ChampionDto("Garen", "TOP"), List.of(3031L), allies,
                enemies, "EMERALD", patch, inventory, 1000L, 600_000L);
    }

    private NextItemRecommendationV4Request bottomRequest(List<InventoryItemRequest> inventory, long availableGold) {
        var allies = java.util.stream.IntStream.rangeClosed(1, 4).mapToObj(i -> new ChampionDto("champion" + i, "TOP")).toList();
        var enemies = java.util.stream.IntStream.rangeClosed(5, 9).mapToObj(i -> new ChampionDto("champion" + i, "TOP")).toList();
        return new NextItemRecommendationV4Request(new ChampionDto("Jinx", "BOTTOM"),
                List.of(3031L, 3094L, 3071L, 3123L, 3076L, 1001L), allies, enemies, "EMERALD", null,
                inventory, availableGold, 1_800_000L);
    }
}
