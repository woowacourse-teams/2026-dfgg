package dfgg.domain.itemstats;

import java.util.regex.Pattern;

/**
 * 집계 결과를 넣을 스키마. 서빙 테이블은 {@link #PUBLIC}, Spring Batch 집계는 임시 스키마에 넣고 교체한다(#326).
 * SQL에 이름을 그대로 넣으므로 소문자 식별자만 받는다.
 */
public record AggregationTarget(String schema) {

    // PUBLIC보다 먼저 초기화돼야 한다. 순서가 바뀌면 PUBLIC을 만들 때 검증이 NPE로 실패한다.
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z_][a-z0-9_]*");

    public static final AggregationTarget PUBLIC = new AggregationTarget("public");

    public AggregationTarget {
        if (schema == null || !IDENTIFIER.matcher(schema).matches()) {
            throw new IllegalArgumentException("집계 대상 스키마 이름이 올바르지 않습니다: " + schema);
        }
    }

    public String qualify(ItemStatsTable table) {
        return schema + "." + table.tableName();
    }
}
