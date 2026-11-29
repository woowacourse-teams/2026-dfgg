package dfgg.domain.itemstats;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;

@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Sql("/sql/item-stats-aggregation-test-data.sql")
class ItemStatsAggregationQueriesTest {

    private static final AggregationTarget STAGE = new AggregationTarget("aggregation_queries_test");
    private static final AggregationScope SCOPE = new AggregationScope(
            List.of("16.17"), List.of(""), List.of("EMERALD"));

    @Autowired
    private NamedParameterJdbcTemplate jdbcTemplate;

    private ItemStatsAggregationQueries queries;

    @BeforeEach
    void setUp() {
        queries = new ItemStatsAggregationQueries(jdbcTemplate);
        // @DataJpaTest가 테스트마다 롤백하므로 스키마와 테이블도 함께 사라진다.
        execute("CREATE SCHEMA " + STAGE.schema());
        for (ItemStatsTable table : ItemStatsTable.values()) {
            execute("CREATE TABLE " + STAGE.qualify(table)
                    + " (LIKE " + AggregationTarget.PUBLIC.qualify(table) + " INCLUDING ALL)");
            queries.deleteAll(AggregationTarget.PUBLIC, table);
        }
    }

    @Test
    @DisplayName("다른 스키마를 대상으로 집계하면 그 스키마에만 넣고, 결과는 public에 넣은 것과 같다")
    void aggregate_WhenTargetIsAnotherSchema_WriteSameRowsThere() {
        // when
        aggregateAll(STAGE);
        long publicRowsBeforePublicRun = countAll(AggregationTarget.PUBLIC);
        aggregateAll(AggregationTarget.PUBLIC);

        // then
        assertThat(publicRowsBeforePublicRun).as("임시 스키마 집계가 서빙 테이블을 건드리면 안 된다").isZero();
        assertThat(countAll(STAGE)).isPositive();
        for (ItemStatsTable table : ItemStatsTable.values()) {
            assertThat(differenceCount(table, AggregationTarget.PUBLIC, STAGE)).as(table.tableName()).isZero();
            assertThat(differenceCount(table, STAGE, AggregationTarget.PUBLIC)).as(table.tableName()).isZero();
        }
    }

    @Test
    @DisplayName("대상 테이블의 행을 지우면 다른 스키마의 같은 테이블은 그대로다")
    void deleteAll_WhenTargetIsAnotherSchema_KeepPublicRows() {
        // given
        aggregateAll(STAGE);
        aggregateAll(AggregationTarget.PUBLIC);
        long publicRows = countAll(AggregationTarget.PUBLIC);

        // when
        for (ItemStatsTable table : ItemStatsTable.values()) {
            queries.deleteAll(STAGE, table);
        }

        // then
        assertThat(countAll(STAGE)).isZero();
        assertThat(countAll(AggregationTarget.PUBLIC)).isEqualTo(publicRows);
    }

    private void aggregateAll(AggregationTarget target) {
        queries.aggregateChampionItemStats(target, SCOPE);
        queries.aggregateChampionItemRollup(target, SCOPE);
        queries.aggregateChampionPairItemStats(target, SCOPE, 1, 0);
        queries.aggregateItemMetaStats(target, SCOPE);
    }

    private long countAll(AggregationTarget target) {
        long total = 0;
        for (ItemStatsTable table : ItemStatsTable.values()) {
            total += jdbcTemplate.queryForObject("SELECT count(*) FROM " + target.qualify(table), Map.of(), Long.class);
        }
        return total;
    }

    /** id는 시퀀스라 스키마마다 다르므로 빼고 비교한다. */
    private long differenceCount(ItemStatsTable table, AggregationTarget left, AggregationTarget right) {
        String columns = String.join(", ", jdbcTemplate.queryForList("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = :table AND column_name <> 'id'
                ORDER BY ordinal_position
                """, Map.of("table", table.tableName()), String.class));
        String sql = "SELECT count(*) FROM (SELECT " + columns + " FROM " + left.qualify(table)
                + " EXCEPT ALL SELECT " + columns + " FROM " + right.qualify(table) + ") difference";
        return jdbcTemplate.queryForObject(sql, Map.of(), Long.class);
    }

    private void execute(String sql) {
        jdbcTemplate.getJdbcTemplate().execute(sql);
    }
}
