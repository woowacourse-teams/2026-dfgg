package dfgg.stats.aggregation;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

import dfgg.matchdata.normalization.NormalizedMatchParticipantRepository;
import dfgg.stats.item.ChampionItemRollupRepository;
import dfgg.stats.item.ChampionItemStatsRepository;
import dfgg.stats.item.ChampionPairItemStatsRepository;
import dfgg.stats.item.ItemMetaStatsRepository;
import dfgg.stats.item.ItemStatsAggregationResult;
import io.restassured.RestAssured;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Sql("/sql/item-stats-aggregation-test-data.sql")
class ItemStatsAggregationControllerTest {

    @LocalServerPort
    private int port;

    @Autowired
    private ChampionItemStatsRepository championItemStatsRepository;

    @Autowired
    private ChampionPairItemStatsRepository championPairItemStatsRepository;

    @Autowired
    private ChampionItemRollupRepository championItemRollupRepository;
    @Autowired
    private ItemMetaStatsRepository itemMetaStatsRepository;
    @Autowired
    private NormalizedMatchParticipantRepository participantRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        RestAssured.port = port;
    }

    /** {@code @SpringBootTest}는 롤백하지 않는다 — 집계 결과를 남기면 다른 테스트가 오염된다. */
    @AfterEach
    void cleanUp() {
        championItemStatsRepository.deleteAllInBatch();
        championItemRollupRepository.deleteAllInBatch();
        championPairItemStatsRepository.deleteAllInBatch();
        itemMetaStatsRepository.deleteAllInBatch();
        participantRepository.deleteAllInBatch();
        jdbcTemplate.update("DELETE FROM recent_patches");
    }

    @Test
    @DisplayName("관리자가 통계 집계를 트리거하면 네 테이블이 채워지고 최근 패치 윈도를 응답한다")
    void aggregateItemStats_WhenTriggered_PopulatesStatsAndReportsRecentWindow() {
        // when
        ItemStatsAggregationResult result = given()
                .queryParam("recentPatchWindowSize", 1)
                .when().post("/admin/mining/item-stats")
                .then().statusCode(200)
                .extract().as(ItemStatsAggregationResult.class);

        // then
        assertThat(result.recentPatches()).containsExactly("16.17");
        assertThat(result.championItemStatsCount()).isPositive();
        assertThat(result.championItemRollupCount()).isPositive();
        assertThat(result.championPairItemStatsCount()).isPositive();
        assertThat(result.itemMetaStatsCount()).isPositive();
        assertThat(championItemStatsRepository.count()).isEqualTo(result.championItemStatsCount());
        assertThat(championPairItemStatsRepository.count()).isEqualTo(result.championPairItemStatsCount());
    }

    @Test
    @DisplayName("저장된 최근 패치가 있으면 경기가 있는 더 높은 패치가 아니라 저장된 패치를 최근으로 본다")
    void aggregateItemStats_WhenRecentPatchesSaved_UsesSavedPatches() {
        // given
        jdbcTemplate.update("INSERT INTO recent_patches (patch) VALUES ('16.15')");

        // when
        ItemStatsAggregationResult result = given()
                .when().post("/admin/mining/item-stats")
                .then().statusCode(200)
                .extract().as(ItemStatsAggregationResult.class);

        // then
        assertThat(result.recentPatches()).containsExactly("16.15");
    }

    @Test
    @DisplayName("윈도 크기를 주지 않으면 기본값 3을 쓴다")
    void aggregateItemStats_WhenWindowSizeOmitted_UsesDefaultOfThree() {
        // when: 픽스처 패치는 16.15/16.17 둘뿐이라 윈도 3이면 전부 최근이 된다
        ItemStatsAggregationResult result = given()
                .when().post("/admin/mining/item-stats")
                .then().statusCode(200)
                .extract().as(ItemStatsAggregationResult.class);

        // then
        assertThat(result.recentPatches()).containsExactlyInAnyOrder("16.15", "16.17");
    }

    @Test
    @DisplayName("윈도 크기가 1 미만이면 400을 반환한다")
    void aggregateItemStats_WhenWindowSizeIsNotPositive_ReturnsBadRequest() {
        given()
                .queryParam("recentPatchWindowSize", 0)
                .when().post("/admin/mining/item-stats")
                .then().statusCode(400);
    }
}
