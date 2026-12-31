package dfgg.recommendation.serving;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import dfgg.catalog.champion.ChampionDto;
import dfgg.catalog.champion.ChampionRefDto;
import dfgg.catalog.champion.ChampionRepository;
import dfgg.catalog.item.ItemRepository;
import dfgg.catalog.item.trait.ItemTrait;
import dfgg.matchdata.normalization.NormalizedMatchParticipantRepository;
import dfgg.recommendation.ranker.CandidateRanker;
import dfgg.recommendation.ranker.LambdaMartRanker;
import dfgg.recommendation.serving.component.ComponentRecommendationRuntime;
import dfgg.recommendation.serving.dto.RecommendedItemV4Dto;
import dfgg.recommendation.serving.dto.request.NextItemRecommendationV4Request;
import dfgg.recommendation.serving.dto.response.NextItemRecommendationV4Response;
import dfgg.stats.item.ChampionItemRollupRepository;
import dfgg.stats.item.ChampionItemStatsRepository;
import dfgg.stats.item.ChampionPairItemStatsRepository;
import dfgg.stats.item.ItemMetaStatsRepository;
import dfgg.stats.item.ItemStatsAggregationService;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlMergeMode;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Sql("/sql/v3-recommendation-test-data.sql")
class NextItemRecommendationV4PipelineTest {

    private static final long KRAKEN = 6673L;
    private static final long INFINITY_EDGE = 3031L;
    private static final long DOMINIK = 3036L;
    private static final long BERSERKERS_GREAVES = 3006L;
    private static final long PLATED_STEELCAPS = 3047L;
    private static final long DORANS_BLADE = 1055L;

    private static final long RAMMUS_ID = 33L;
    private static final long AHRI_ID = 103L;
    private static final long CAITLYN_ID = 51L;
    private static final long LEONA_ID = 89L;
    private static final long ELISE_ID = 60L;

    @LocalServerPort
    private int port;

    @MockitoBean
    private ComponentRecommendationRuntime components;

    @Autowired
    private CandidateRanker candidateRanker;

    @Autowired
    private ItemStatsAggregationService aggregationService;

    @Autowired
    private NormalizedMatchParticipantRepository participantRepository;
    @Autowired
    private ChampionRepository championRepository;
    @Autowired
    private ItemRepository itemRepository;
    @Autowired
    private ChampionItemStatsRepository championItemStatsRepository;
    @Autowired
    private ChampionItemRollupRepository championItemRollupRepository;
    @Autowired
    private ChampionPairItemStatsRepository championPairItemStatsRepository;
    @Autowired
    private ItemMetaStatsRepository itemMetaStatsRepository;

    @BeforeEach
    void setUp() throws Exception {
        RestAssured.port = port;
        ComponentRuntimeFixture.makeAvailable(components);
        aggregationService.aggregate(3);
    }

    /**
     * {@code @SpringBootTest}는 롤백하지 않는다. {@code @Sql}로 넣은 챔피언·아이템과 집계 결과가 커밋된 채 남으면 전체 아이템 수를 세는 다른 테스트가 깨진다(실제로 깨졌다).
     */
    @AfterEach
    void cleanUp() {
        championItemStatsRepository.deleteAllInBatch();
        championItemRollupRepository.deleteAllInBatch();
        championPairItemStatsRepository.deleteAllInBatch();
        itemMetaStatsRepository.deleteAllInBatch();
        participantRepository.deleteAllInBatch();
        championRepository.deleteAllInBatch();
        itemRepository.deleteAllInBatch();
    }

    @ParameterizedTest(name = "tier=[{0}]")
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    @DisplayName("티어를 비워도 추천한다 — 모르는 티어는 지어내지 않고 모름으로 남긴다")
    void recommendV4_WhenTierIsMissing_StillRecommend(String tier) {
        // given
        NextItemRecommendationV4Request request = new NextItemRecommendationV4Request(
                new ChampionDto("야스오", "MID"),
                List.of(),
                List.of(new ChampionDto("징크스", "BOTTOM"), new ChampionDto("쓰레쉬", "SUPPORT"),
                        new ChampionDto("리신", "JUNGLE"), new ChampionDto("오른", "TOP")),
                List.of(new ChampionDto("람머스", "TOP"), new ChampionDto("아리", "MID"),
                        new ChampionDto("케이틀린", "BOTTOM"), new ChampionDto("레오나", "SUPPORT"),
                        new ChampionDto("엘리스", "JUNGLE")),
                tier, "16.17", List.of(), 1000L, 600_000L
        );

        // when & then
        given().contentType(ContentType.JSON).body(request)
                .when().post("/api/recommendations/v4")
                .then().statusCode(200);
    }

    private NextItemRecommendationV4Request requestWith(List<Long> purchasedItemIds) {
        return new NextItemRecommendationV4Request(
                new ChampionDto("야스오", "MID"),
                purchasedItemIds,
                List.of(new ChampionDto("징크스", "BOTTOM"), new ChampionDto("쓰레쉬", "SUPPORT"),
                        new ChampionDto("리신", "JUNGLE"), new ChampionDto("오른", "TOP")),
                List.of(new ChampionDto("람머스", "TOP"), new ChampionDto("아리", "MID"),
                        new ChampionDto("케이틀린", "BOTTOM"), new ChampionDto("레오나", "SUPPORT"),
                        new ChampionDto("엘리스", "JUNGLE")),
                "EMERALD", "16.17", List.of(), 1000L, 600_000L
        );
    }

    private NextItemRecommendationV4Response recommend(List<Long> purchasedItemIds) {
        return given().contentType(ContentType.JSON).body(requestWith(purchasedItemIds))
                .when().post("/api/recommendations/v4")
                .then().statusCode(200)
                .extract().as(NextItemRecommendationV4Response.class);
    }

    private List<Long> itemIdsOf(NextItemRecommendationV4Response response) {
        return response.recommendedItems().stream().map(item -> item.id()).toList();
    }

    @Test
    @SqlMergeMode(SqlMergeMode.MergeMode.MERGE)
    @Sql("/sql/starter-item-contamination-test-data.sql")
    @DisplayName("구매 순서에 시작 아이템이 섞인 통계에서도 시작 아이템을 추천하지 않는다 — #297")
    void recommendV4_WhenStatsContainStarterItem_DoesNotRecommendIt() {
        // given: 야스오 12판의 구매 순서 첫 자리에 도란의 검이 섞여 있다(09-17~10-17 정규화 데이터처럼)
        List<Long> nothingPurchased = List.of();

        // when
        NextItemRecommendationV4Response response = recommend(nothingPurchased);

        // then
        assertThat(itemIdsOf(response)).isNotEmpty().doesNotContain(DORANS_BLADE);
    }

    @Test
    @DisplayName("새 파이프라인으로 다음 아이템을 추천한다 — 실제 전개에서 온 후보가 나온다")
    void recommendV4_WhenPurchasePrefixMatches_ReturnsItemsFromRealTransitions() {
        // when
        NextItemRecommendationV4Response response = recommend(List.of(KRAKEN, INFINITY_EDGE));

        // then
        assertThat(itemIdsOf(response)).contains(DOMINIK);
    }

    @Test
    @DisplayName("상대가 나나 아군과 같은 챔피언이어도 끝까지 추천한다")
    void recommendV4_WhenSameChampionOnBothTeams_Recommend() {
        // given
        NextItemRecommendationV4Request request = requestWith(List.of(KRAKEN, INFINITY_EDGE)).withTeams(
                List.of(new ChampionDto("징크스", "BOTTOM"), new ChampionDto("쓰레쉬", "SUPPORT"),
                        new ChampionDto("리신", "JUNGLE"), new ChampionDto("오른", "TOP")),
                List.of(new ChampionDto("람머스", "TOP"), new ChampionDto("야스오", "MID"),
                        new ChampionDto("징크스", "BOTTOM"), new ChampionDto("레오나", "SUPPORT"),
                        new ChampionDto("엘리스", "JUNGLE")));

        // when
        NextItemRecommendationV4Response response = given().contentType(ContentType.JSON).body(request)
                .when().post("/api/recommendations/v4")
                .then().statusCode(200)
                .extract().as(NextItemRecommendationV4Response.class);

        // then
        assertThat(itemIdsOf(response)).contains(DOMINIK);
    }

    @Test
    @DisplayName("Top-5를 넘지 않는다")
    void recommendV4_WhenManyCandidates_ReturnsAtMostFive() {
        // when
        NextItemRecommendationV4Response response = recommend(List.of());

        // then
        assertThat(response.recommendedItems()).hasSizeLessThanOrEqualTo(5);
    }

    @Test
    @DisplayName("이미 산 아이템은 추천에 나오지 않는다")
    void recommendV4_WhenItemAlreadyPurchased_NeverRecommendsIt() {
        // when
        NextItemRecommendationV4Response response = recommend(List.of(KRAKEN, INFINITY_EDGE));

        // then
        assertThat(itemIdsOf(response)).doesNotContain(KRAKEN, INFINITY_EDGE);
    }

    @Test
    @DisplayName("신발을 이미 신고 있으면 다른 신발을 추천하지 않는다")
    void recommendV4_WhenBootsAlreadyOwned_NeverRecommendsOtherBoots() {
        // when: 광전사의 군화를 신은 상태
        NextItemRecommendationV4Response response = recommend(List.of(BERSERKERS_GREAVES));

        // then
        assertThat(itemIdsOf(response)).doesNotContain(PLATED_STEELCAPS, BERSERKERS_GREAVES);
    }

    @Test
    @DisplayName("어떤 후보도 못 찾으면 404를 반환한다 — 404 계약을 유지한다")
    void recommendV4_WhenNoCandidateFound_ReturnsNotFound() {
        // given: 표본에 전혀 없는 아이템만 들고 있고, 해당 챔피언 통계도 비운다
        given().contentType(ContentType.JSON)
                .body(new NextItemRecommendationV4Request(
                        new ChampionDto("람머스", "TOP"), List.of(),
                        List.of(new ChampionDto("징크스", "BOTTOM"), new ChampionDto("쓰레쉬", "SUPPORT"),
                                new ChampionDto("리신", "JUNGLE"), new ChampionDto("오른", "TOP")),
                        List.of(new ChampionDto("야스오", "MID"), new ChampionDto("아리", "MID"),
                                new ChampionDto("케이틀린", "BOTTOM"), new ChampionDto("레오나", "SUPPORT"),
                                new ChampionDto("엘리스", "JUNGLE")),
                        "EMERALD", "16.17", List.of(), 1000L, 600_000L))
                .when().post("/api/recommendations/v4")
                .then().statusCode(404);
    }

    @Test
    @DisplayName("응답에 서빙한 모델 정보가 실리지 않는다 — 클라이언트가 쓸 정보가 아니다")
    void recommendV4_WhenServed_CarriesNoServingModelInfo() {
        // when
        String body = given().contentType(ContentType.JSON)
                .body(requestWith(List.of(KRAKEN, INFINITY_EDGE)))
                .when().post("/api/recommendations/v4")
                .then().statusCode(200)
                .extract().asString();

        // then
        assertThat(body).doesNotContain("servedBy");
    }

    @Test
    @DisplayName("패치를 보내지 않아도 추천한다 — 클라이언트가 패치를 몰라도 된다")
    void recommendV4_WhenPatchOmitted_Recommends() {
        // given
        String requestWithoutPatch = """
                {
                  "myChampion": {"name": "야스오", "position": "MID"},
                  "inventoryItems": [], "availableGold": 1000, "gameTimeMs": 600000,
                  "purchasedItemIds": [6673, 3031],
                  "allies": [
                    {"name": "징크스", "position": "BOTTOM"}, {"name": "쓰레쉬", "position": "SUPPORT"},
                    {"name": "리신", "position": "JUNGLE"}, {"name": "오른", "position": "TOP"}
                  ],
                  "enemies": [
                    {"name": "람머스", "position": "TOP"}, {"name": "아리", "position": "MID"},
                    {"name": "케이틀린", "position": "BOTTOM"}, {"name": "레오나", "position": "SUPPORT"},
                    {"name": "엘리스", "position": "JUNGLE"}
                  ],
                  "tier": "EMERALD"
                }""";

        // when
        List<Map<String, Object>> items = given().contentType(ContentType.JSON).body(requestWithoutPatch)
                .when().post("/api/recommendations/v4")
                .then().statusCode(200)
                .extract().jsonPath().getList("recommendedItems");

        // then
        assertThat(items).isNotEmpty();
    }

    @Test
    @DisplayName("추천 아이템마다 S3 이미지 URL을 싣는다 — 클라이언트가 ddragon 주소를 조립하지 않아도 된다")
    void recommendV4_WhenServed_EachItemCarriesImageUrl() {
        // given
        NextItemRecommendationV4Request request = requestWith(List.of(KRAKEN, INFINITY_EDGE));

        // when
        List<Map<String, Object>> items = given().contentType(ContentType.JSON).body(request)
                .when().post("/api/recommendations/v4")
                .then().statusCode(200)
                .extract().jsonPath().getList("recommendedItems");

        // then
        assertThat(items).isNotEmpty().allSatisfy(item ->
                assertThat(item.get("imageUrl"))
                        .isEqualTo("https://test-bucket.s3.ap-northeast-2.amazonaws.com/dfgg/images/99.1/items/"
                                + item.get("id") + ".png"));
    }

    @Test
    @DisplayName("추천마다 구조화된 이유를 낸다 — 문장이 아니라 클라이언트가 렌더링할 단어다")
    void recommendV4_IncludesStructuredDescription() {
        NextItemRecommendationV4Response response = recommend(List.of(KRAKEN, INFINITY_EDGE));

        assertThat(response.recommendedItems()).allSatisfy(item -> {
            assertThat(item.description()).isNotNull();
            assertThat(item.description().counter()).isNotNull();
            assertThat(item.description().ally()).isNotNull();
            assertThat(item.description().traits()).isNotNull();
        });
    }

    @Test
    @DisplayName("counter로 지목한 챔피언이 질의에 있던 적이다 — 엉뚱한 챔피언을 지목하지 않는다")
    void recommendV4_CounterNamesOnlyEnemiesFromTheQuery() {
        List<Long> enemyIds = List.of(RAMMUS_ID, AHRI_ID, CAITLYN_ID, LEONA_ID, ELISE_ID);

        NextItemRecommendationV4Response response = recommend(List.of(KRAKEN, INFINITY_EDGE));

        assertThat(response.recommendedItems())
                .flatMap(RecommendedItemV4Dto::description)
                .isNotNull();
        response.recommendedItems().forEach(item ->
                assertThat(item.description().counter())
                        .extracting(ChampionRefDto::id)
                        .isSubsetOf(enemyIds));
    }

    @Test
    @DisplayName("지목한 챔피언에 한글 이름이 붙는다 — id만으로는 화면에 못 쓴다")
    void recommendV4_CounterCarriesKoreanNames() {
        NextItemRecommendationV4Response response = recommend(List.of(KRAKEN, INFINITY_EDGE));

        assertThat(response.recommendedItems())
                .flatMap(item -> item.description().counter())
                .allSatisfy(champion -> assertThat(champion.name()).isNotBlank());
    }

    @Test
    @DisplayName("Accept-Language가 없으면 아이템과 지목한 챔피언 이름을 영어로 낸다")
    void recommendV4_WhenLanguageAbsent_ReturnsEnglishNames() {
        NextItemRecommendationV4Response response = recommend(List.of(KRAKEN, INFINITY_EDGE));

        assertThat(response.recommendedItems()).isNotEmpty()
                .extracting(RecommendedItemV4Dto::name)
                .allSatisfy(name -> assertThat(name).matches("[A-Za-z' ()]+"));
        assertThat(response.recommendedItems())
                .flatMap(item -> item.description().counter())
                .extracting(ChampionRefDto::name)
                .isSubsetOf("Rammus", "Ahri", "Caitlyn", "Leona", "Elise");
    }

    @Test
    @DisplayName("Accept-Language가 없으면 traits를 영어로 낸다")
    void recommendV4_WhenLanguageAbsent_ReturnsEnglishTraits() {
        NextItemRecommendationV4Response response = recommend(List.of(KRAKEN, INFINITY_EDGE));

        assertThat(response.recommendedItems())
                .flatMap(item -> item.description().traits())
                .isNotEmpty()
                .allSatisfy(trait -> assertThat(trait).doesNotContainPattern("[가-힣]"));
    }

    @Test
    @DisplayName("Accept-Language가 ko면 traits를 한국어로 낸다")
    void recommendV4_WhenKoreanRequested_ReturnsKoreanTraits() {
        NextItemRecommendationV4Response response = given().contentType(ContentType.JSON)
                .header("Accept-Language", "ko")
                .body(requestWith(List.of(KRAKEN, INFINITY_EDGE)))
                .when().post("/api/recommendations/v4")
                .then().statusCode(200)
                .extract().as(NextItemRecommendationV4Response.class);

        assertThat(response.recommendedItems())
                .flatMap(item -> item.description().traits())
                .isNotEmpty()
                .allSatisfy(trait -> assertThat(trait).containsPattern("[가-힣]"));
    }

    @Test
    @DisplayName("Accept-Language가 ko면 아이템과 지목한 챔피언 이름을 한국어로 낸다")
    void recommendV4_WhenKoreanRequested_ReturnsKoreanNames() {
        NextItemRecommendationV4Response response = given().contentType(ContentType.JSON)
                .header("Accept-Language", "ko")
                .body(requestWith(List.of(KRAKEN, INFINITY_EDGE)))
                .when().post("/api/recommendations/v4")
                .then().statusCode(200)
                .extract().as(NextItemRecommendationV4Response.class);

        assertThat(response.recommendedItems()).isNotEmpty()
                .extracting(RecommendedItemV4Dto::name)
                .allSatisfy(name -> assertThat(name).matches(".*[가-힣].*"));
        assertThat(response.recommendedItems())
                .flatMap(item -> item.description().counter())
                .extracting(ChampionRefDto::name)
                .isSubsetOf("람머스", "아리", "케이틀린", "레오나", "엘리스");
    }

    @Test
    @DisplayName("counter는 두 명을 넘지 않는다")
    void recommendV4_CounterIsCappedAtTwo() {
        NextItemRecommendationV4Response response = recommend(List.of(KRAKEN, INFINITY_EDGE));

        assertThat(response.recommendedItems()).allSatisfy(item ->
                assertThat(item.description().counter()).hasSizeLessThanOrEqualTo(2));
    }

    @Test
    @DisplayName("traits는 팀 어휘의 표시명만 낸다 — Data Dragon 원본 태그도 enum 이름도 새어나가지 않는다")
    void recommendV4_TraitsUseTheTeamVocabularyOnly() {
        List<String> vocabulary = Arrays.stream(ItemTrait.values())
                .flatMap(trait -> trait.getDisplayName().values().stream())
                .toList();

        NextItemRecommendationV4Response response = recommend(List.of(KRAKEN, INFINITY_EDGE));

        assertThat(response.recommendedItems())
                .flatMap(item -> item.description().traits())
                .isSubsetOf(vocabulary);
    }

    @Test
    @DisplayName("응답에 문장이 남아 있지 않다 — 클라이언트가 단어를 조립한다")
    void recommendV4_NoLongerReturnsASentence() {
        String body = given().contentType(ContentType.JSON)
                .body(requestWith(List.of(KRAKEN, INFINITY_EDGE)))
                .when().post("/api/recommendations/v4")
                .then().statusCode(200)
                .extract().asString();

        assertThat(body).doesNotContain("추천했어요");
    }

    @Test
    @DisplayName("응답 본문에 NaN 리터럴이 실려나가지 않는다 — 표준 JSON이 아니라 클라이언트가 깨진다")
    void recommendV4_RawBodyContainsNoNaNLiteral() {
        // 역직렬화 성공은 증거가 못 된다. Jackson은 설정에 따라 NaN 리터럴을 읽어버린다.
        String body = given().contentType(ContentType.JSON)
                .body(requestWith(List.of(KRAKEN, INFINITY_EDGE)))
                .when().post("/api/recommendations/v4")
                .then().statusCode(200)
                .extract().asString();

        assertThat(body).doesNotContain("NaN", "Infinity");
    }

    @Test
    @DisplayName("응답에 SHAP 기여도가 실리지 않는다 — '예측을 얼마나 밀었나'는 사용자에게 보일 이유가 아니다")
    void recommendV4_WhenServed_CarriesNoShapContributions() {
        // when
        String body = given().contentType(ContentType.JSON)
                .body(requestWith(List.of(KRAKEN, INFINITY_EDGE)))
                .when().post("/api/recommendations/v4")
                .then().statusCode(200)
                .extract().asString();

        // then: SHAP은 서버 DEBUG 로그로만 남는다(NextItemRecommendationServiceTest)
        assertThat(body).doesNotContain("reasons", "contributions", "baseValue");
    }

    @Test
    @DisplayName("지금 모델을 쓰는 유일한 랭커가 LambdaMART다 — 임시 랭커가 남아 있으면 빈이 둘이 되어 여기서 걸린다")
    void candidateRankerBean_IsLambdaMart() {
        assertThat(candidateRanker).isInstanceOf(LambdaMartRanker.class);
    }

    @Test
    @DisplayName("기동 시 모델이 실제로 로드된다 — 스키마가 어긋난 모델이면 컨텍스트가 뜨지 않는다")
    void applicationContext_LoadsTheCommittedModelAtStartup() {
        // 이 테스트가 도는 것 자체가 컨텍스트 기동에 성공했다는 뜻이고,
        // 모델 빈은 기동 시점에 지문·feature 순서를 검증한다.
        assertThat(candidateRanker.modelVersion()).isNotBlank();
    }
}
