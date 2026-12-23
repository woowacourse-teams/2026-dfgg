package dfgg.domain.itemstats;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 통계 테이블을 임시 스키마에 만들고 public과 바꿔 끼운다(#326). 절차는 {@code replicate.sh}와 같다:
 * 같은 정의로 빈 테이블 → 적재 → 인덱스, 제약 → VACUUM (ANALYZE) → 한 트랜잭션에서 교체.
 */
@Repository
public class AggregationStage {

    public static final AggregationTarget STAGE = new AggregationTarget("aggregation_stage");
    private static final String OLD_SCHEMA = "aggregation_old";

    private final JdbcTemplate jdbcTemplate;

    public AggregationStage(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 지난 실행이 남긴 임시 스키마를 지우고 인덱스 없는 빈 테이블을 만든다. 인덱스는 적재 뒤에 만드는 편이 빠르다. */
    public void create() {
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + OLD_SCHEMA + " CASCADE");
        jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + STAGE.schema() + " CASCADE");
        jdbcTemplate.execute("CREATE SCHEMA " + STAGE.schema());
        for (ItemStatsTable table : ItemStatsTable.values()) {
            jdbcTemplate.execute("CREATE TABLE " + STAGE.qualify(table) + " (LIKE " + AggregationTarget.PUBLIC.qualify(table)
                    + " INCLUDING DEFAULTS INCLUDING CONSTRAINTS INCLUDING IDENTITY INCLUDING GENERATED INCLUDING STORAGE)");
        }
    }

    /** 단계를 다시 실행할 때 앞선 시도가 넣은 행을 지운다. 서빙이 읽지 않는 테이블이라 잠금이 문제없다. */
    public void truncate(ItemStatsTable table) {
        jdbcTemplate.execute("TRUNCATE " + STAGE.qualify(table));
    }

    /** 이 구간에서 앞선 시도가 넣은 행만 지운다. 구간끼리 행이 겹치지 않는다. */
    public void deletePairBucket(int buckets, int bucket) {
        jdbcTemplate.update("DELETE FROM " + STAGE.qualify(ItemStatsTable.CHAMPION_PAIR_ITEM_STATS)
                + " WHERE my_champion_id % ? = ?", buckets, bucket);
    }

    /** public의 기본 키, 유니크, 인덱스를 같은 이름으로 만든다. 이미 있는 것은 건너뛰어 다시 실행해도 된다. */
    public void buildIndexes() {
        for (ItemStatsTable table : ItemStatsTable.values()) {
            for (String ddl : missingIndexDdl(table)) {
                jdbcTemplate.execute(ddl);
            }
        }
    }

    /**
     * 새로 넣은 테이블은 visibility map이 비어 Index Only Scan을 못 탄다(#291의 원인). ANALYZE만으로는 안 채워진다.
     * 트랜잭션 안에서는 VACUUM을 못 하므로 자동 커밋 연결에서 부른다.
     */
    public void vacuumAnalyze() {
        for (ItemStatsTable table : ItemStatsTable.values()) {
            jdbcTemplate.execute("VACUUM (ANALYZE) " + STAGE.qualify(table));
        }
    }

    /** 임시 테이블의 인덱스 이름이 public과 다르거나 유효하지 않은 인덱스가 있으면 교체하지 않는다. */
    public List<String> indexProblems() {
        List<String> problems = new ArrayList<>();
        for (ItemStatsTable table : ItemStatsTable.values()) {
            List<String> expected = indexNames(AggregationTarget.PUBLIC, table);
            List<String> actual = indexNames(STAGE, table);
            if (!expected.equals(actual)) {
                problems.add(table.tableName() + ": public " + expected + ", stage " + actual);
            }
        }
        Integer invalid = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM pg_index i
                JOIN pg_class c ON c.oid = i.indrelid JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = ? AND NOT (i.indisvalid AND i.indisready)
                """, Integer.class, STAGE.schema());
        if (invalid != null && invalid > 0) {
            problems.add("유효하지 않은 인덱스 " + invalid + "개");
        }
        return problems;
    }

    /**
     * public 통계 테이블을 임시 테이블로 바꿔 끼우고 옛 테이블을 지운다. 호출자의 트랜잭션 하나에서 돌아야 한다.
     * 잠금을 오래 기다리면 서빙 조회가 줄줄이 막히므로 {@code lockTimeout}만 기다린다.
     */
    public void swap(String lockTimeout) {
        jdbcTemplate.execute("SET LOCAL lock_timeout = '" + requireDuration(lockTimeout) + "'");
        jdbcTemplate.execute("CREATE SCHEMA " + OLD_SCHEMA);
        for (ItemStatsTable table : ItemStatsTable.values()) {
            jdbcTemplate.execute("ALTER TABLE " + AggregationTarget.PUBLIC.qualify(table) + " SET SCHEMA " + OLD_SCHEMA);
            jdbcTemplate.execute("ALTER TABLE " + STAGE.qualify(table) + " SET SCHEMA public");
        }
        jdbcTemplate.execute("DROP SCHEMA " + OLD_SCHEMA + " CASCADE");
        jdbcTemplate.execute("DROP SCHEMA " + STAGE.schema());
    }

    /** 임시 스키마가 있는지. 교체가 끝났으면 없다. */
    public boolean exists() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM pg_namespace WHERE nspname = ?", Integer.class, STAGE.schema());
        return count != null && count > 0;
    }

    private List<String> missingIndexDdl(ItemStatsTable table) {
        String publicTable = AggregationTarget.PUBLIC.qualify(table);
        List<String> ddl = new ArrayList<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList("""
                SELECT con.conname AS name, pg_get_constraintdef(con.oid) AS definition
                FROM pg_constraint con
                WHERE con.conrelid = ?::regclass AND con.contype IN ('p', 'u', 'x')
                ORDER BY con.conname
                """, publicTable)) {
            String name = (String) row.get("name");
            if (!hasIndex(table, name)) {
                ddl.add("ALTER TABLE " + STAGE.qualify(table) + " ADD CONSTRAINT " + name + " " + row.get("definition"));
            }
        }
        for (Map<String, Object> row : jdbcTemplate.queryForList("""
                SELECT ic.relname AS name, pg_get_indexdef(i.indexrelid) AS definition
                FROM pg_index i JOIN pg_class ic ON ic.oid = i.indexrelid
                WHERE i.indrelid = ?::regclass
                  AND NOT EXISTS (SELECT 1 FROM pg_constraint con WHERE con.conindid = i.indexrelid)
                ORDER BY ic.relname
                """, publicTable)) {
            String name = (String) row.get("name");
            if (!hasIndex(table, name)) {
                String definition = (String) row.get("definition");
                ddl.add(definition.replace(" ON " + publicTable + " ", " ON " + STAGE.qualify(table) + " "));
            }
        }
        return ddl;
    }

    private boolean hasIndex(ItemStatsTable table, String name) {
        return indexNames(STAGE, table).contains(name);
    }

    private List<String> indexNames(AggregationTarget target, ItemStatsTable table) {
        return jdbcTemplate.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = ? AND tablename = ? ORDER BY indexname",
                String.class, target.schema(), table.tableName());
    }

    private static String requireDuration(String lockTimeout) {
        if (!lockTimeout.matches("\\d+(ms|s)")) {
            throw new IllegalArgumentException("lock_timeout 형식이 올바르지 않습니다: " + lockTimeout);
        }
        return lockTimeout;
    }
}
