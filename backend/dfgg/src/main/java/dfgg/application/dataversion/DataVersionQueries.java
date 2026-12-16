package dfgg.application.dataversion;

import org.springframework.jdbc.core.simple.JdbcClient;

/** {@code data_version} 행을 읽는다. 행이 없으면(마이그레이션 전) 0으로 본다. */
public final class DataVersionQueries {

    public static final String SERVING_STATS = "serving_stats";

    private DataVersionQueries() {
    }

    public static long servingStats(JdbcClient jdbcClient) {
        return jdbcClient.sql("SELECT version FROM data_version WHERE name = :name")
                .param("name", SERVING_STATS)
                .query(Long.class)
                .optional()
                .orElse(0L);
    }
}
