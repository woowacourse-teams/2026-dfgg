package dfgg.recommendation.candidate.generator.transition;

import static org.assertj.core.api.Assertions.assertThat;

import dfgg.catalog.champion.ChampionPosition;
import dfgg.catalog.champion.ChampionPositionNormalizer;
import dfgg.matchdata.normalization.NormalizedMatchParticipantRepository;
import dfgg.recommendation.candidate.generator.RecentPatchWindowCache;
import dfgg.stats.RecentPatchReader;
import dfgg.stats.TierScopeConfiguration;
import dfgg.stats.item.ItemStatsAggregationQueries;
import dfgg.stats.item.ItemStatsAggregationService;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;

@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({TierScopeConfiguration.class, ItemStatsAggregationService.class, ItemStatsAggregationQueries.class})
@Sql("/sql/build-transition-stats-test-data.sql")
class AggregatedBuildTransitionReaderTest {

    private static final long YASUO = 157L;
    private static final long THRESH = 412L;
    private static final long KRAKEN = 6673L;
    private static final long INFINITY_EDGE = 3031L;
    private static final long SHIELDBOW = 3036L;
    private static final long BLOODTHIRSTER = 3072L;
    private static final long NEVER_SEEN = 88888L;
    private static final int WINDOW_SIZE = 1;
    private static final Set<Long> CORE_ITEM_IDS =
            Set.of(KRAKEN, INFINITY_EDGE, SHIELDBOW, BLOODTHIRSTER, 3153L, 3190L, 3109L, 3107L);

    @Autowired private JdbcClient jdbcClient;
    @Autowired private NormalizedMatchParticipantRepository participantRepository;
    @Autowired private ItemStatsAggregationService aggregationService;

    private RecordingReader rawReader;
    private AggregatedBuildTransitionReader reader;

    @BeforeEach
    void setUp() {
        jdbcClient.sql("DELETE FROM champion_build_prefix_stats").update();
        jdbcClient.sql("DELETE FROM champion_build_next_item_stats").update();
        rawReader = new RecordingReader(new DatabaseBuildTransitionReader(participantRepository,
                new ChampionPositionNormalizer(), new RecentPatchWindowCache(new RecentPatchReader(jdbcClient, participantRepository), WINDOW_SIZE)));
        reader = new AggregatedBuildTransitionReader(jdbcClient, rawReader);
    }

    @Test
    @DisplayName("집계 테이블에서 읽은 전이는 원본에서 직접 센 것과 같고, 원본을 읽지 않는다")
    void read_WhenAggregated_ReturnsSameRowsAsRawWithoutReadingRaw() {
        // given
        aggregationService.aggregate(WINDOW_SIZE);
        BuildTransitionReader raw = rawReader.delegate();

        for (BuildTransitionRequest request : requests(CORE_ITEM_IDS)) {
            // when & then
            assertThat(reader.exactPrefix(request)).as("prefix " + request)
                    .containsExactlyInAnyOrderElementsOf(raw.exactPrefix(request));
            if (request.hasPurchasedItem()) {
                assertThat(reader.lastItem(request)).as("last item " + request)
                        .containsExactlyInAnyOrderElementsOf(raw.lastItem(request));
            }
        }
        assertThat(rawReader.reads()).isZero();
    }

    @Test
    @DisplayName("포지션 별칭을 합치고 티어로 거르지 않고 전체와 최근 표본 수를 센다")
    void exactPrefix_WhenAggregated_CountsSupportAcrossAliasesAndTiers() {
        // given: 6673 다음은 3031(B1, B2, B4)과 3072(B3, GOLD). B2만 옛 패치다
        aggregationService.aggregate(WINDOW_SIZE);

        // when
        List<TransitionRow> rows = reader.exactPrefix(request(YASUO, ChampionPosition.MID, List.of(KRAKEN)));

        // then
        assertThat(rows).containsExactlyInAnyOrder(
                new TransitionRow(INFINITY_EDGE, 3, 2), new TransitionRow(BLOODTHIRSTER, 1, 1));
    }

    @Test
    @DisplayName("같은 아이템이 두 번 나온 빌드는 처음 나온 자리 다음 아이템만 센다")
    void lastItem_WhenItemAppearsTwice_CountsOnlyItemAfterFirstOccurrence() {
        // given: B4는 6673,3031,6673,3072 순서라 3072는 B3의 1판만 센다
        aggregationService.aggregate(WINDOW_SIZE);

        // when
        List<TransitionRow> rows = reader.lastItem(request(YASUO, ChampionPosition.MID, List.of(NEVER_SEEN, KRAKEN)));

        // then
        assertThat(rows).containsExactlyInAnyOrder(
                new TransitionRow(INFINITY_EDGE, 3, 2), new TransitionRow(BLOODTHIRSTER, 1, 1));
    }

    @Test
    @DisplayName("Core가 아닌 다음 아이템은 돌려주지 않는다 — #297")
    void read_WhenNextItemIsNotCore_ExcludesIt() {
        // given
        aggregationService.aggregate(WINDOW_SIZE);
        BuildTransitionRequest request = new BuildTransitionRequest(
                YASUO, ChampionPosition.MID, List.of(KRAKEN), Set.of(INFINITY_EDGE));

        // when & then
        assertThat(reader.exactPrefix(request)).extracting(TransitionRow::itemId).containsExactly(INFINITY_EDGE);
        assertThat(reader.lastItem(request)).extracting(TransitionRow::itemId).containsExactly(INFINITY_EDGE);
    }

    @Test
    @DisplayName("집계 테이블이 비어 있으면 원본에서 직접 센다")
    void read_WhenTableIsEmpty_FallsBackToRaw() {
        // given
        BuildTransitionRequest request = request(YASUO, ChampionPosition.MID, List.of(KRAKEN));

        // when
        List<TransitionRow> prefixRows = reader.exactPrefix(request);
        List<TransitionRow> lastItemRows = reader.lastItem(request);

        // then
        assertThat(prefixRows).isNotEmpty().isEqualTo(rawReader.delegate().exactPrefix(request));
        assertThat(lastItemRows).isNotEmpty().isEqualTo(rawReader.delegate().lastItem(request));
        assertThat(rawReader.reads()).isEqualTo(2);
    }

    @Test
    @DisplayName("테이블이 채워져 있으면 표본 없는 키는 원본을 다시 읽지 않고 빈 결과를 준다")
    void read_WhenKeyHasNoSample_ReturnsEmptyWithoutReadingRaw() {
        // given
        aggregationService.aggregate(WINDOW_SIZE);
        BuildTransitionRequest request = request(YASUO, ChampionPosition.MID, List.of(NEVER_SEEN));

        // when & then
        assertThat(reader.exactPrefix(request)).isEmpty();
        assertThat(reader.lastItem(request)).isEmpty();
        assertThat(rawReader.reads()).isZero();
    }

    @Test
    @DisplayName("집계에서 제외한 패치의 전이는 세지 않는다")
    void read_WhenPatchExcluded_DropsItsTransitions() {
        // given: 16.17을 빼면 6673 다음은 B2의 3031 하나다
        aggregationService.aggregate(WINDOW_SIZE, Set.of("16.17"));
        BuildTransitionRequest request = request(YASUO, ChampionPosition.MID, List.of(KRAKEN));

        // when & then
        assertThat(reader.exactPrefix(request)).containsExactly(new TransitionRow(INFINITY_EDGE, 1, 1));
        assertThat(reader.lastItem(request)).containsExactly(new TransitionRow(INFINITY_EDGE, 1, 1));
    }

    private static List<BuildTransitionRequest> requests(Set<Long> coreItemIds) {
        List<List<Long>> purchases = List.of(
                List.of(), List.of(KRAKEN), List.of(KRAKEN, INFINITY_EDGE), List.of(KRAKEN, INFINITY_EDGE, KRAKEN),
                List.of(KRAKEN, INFINITY_EDGE, SHIELDBOW), List.of(INFINITY_EDGE), List.of(SHIELDBOW),
                List.of(3190L), List.of(NEVER_SEEN));
        List<BuildTransitionRequest> requests = new ArrayList<>();
        for (long championId : List.of(YASUO, THRESH)) {
            for (ChampionPosition position : ChampionPosition.values()) {
                for (List<Long> purchased : purchases) {
                    requests.add(new BuildTransitionRequest(championId, position, purchased, coreItemIds));
                }
            }
        }
        return requests;
    }

    private static BuildTransitionRequest request(long championId, ChampionPosition position, List<Long> purchased) {
        return new BuildTransitionRequest(championId, position, purchased, CORE_ITEM_IDS);
    }

    private static class RecordingReader implements BuildTransitionReader {

        private final BuildTransitionReader delegate;
        private int reads;

        private RecordingReader(BuildTransitionReader delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<TransitionRow> exactPrefix(BuildTransitionRequest request) {
            reads++;
            return delegate.exactPrefix(request);
        }

        @Override
        public List<TransitionRow> lastItem(BuildTransitionRequest request) {
            reads++;
            return delegate.lastItem(request);
        }

        private BuildTransitionReader delegate() {
            return delegate;
        }

        private int reads() {
            return reads;
        }
    }
}
