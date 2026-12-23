package dfgg.application.recommend.v3.generator.transition;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 야간 집계가 미리 세어 둔 Build 전이 테이블을 읽는다.
 *
 * <p>테이블이 통째로 비어 있으면(배포 뒤 첫 복제 전) 원본에서 직접 세는 리더로 읽는다.
 */
public class AggregatedBuildTransitionReader implements BuildTransitionReader {

    private static final Logger log = LoggerFactory.getLogger(AggregatedBuildTransitionReader.class);

    private final JdbcClient jdbcClient;
    private final BuildTransitionReader rawReader;
    private final AtomicBoolean emptyTableLogged = new AtomicBoolean();

    public AggregatedBuildTransitionReader(JdbcClient jdbcClient, BuildTransitionReader rawReader) {
        this.jdbcClient = jdbcClient;
        this.rawReader = rawReader;
    }

    @Override
    public List<TransitionRow> exactPrefix(BuildTransitionRequest request) {
        List<TransitionRow> rows = jdbcClient.sql("""
                        SELECT item_id, support_all, support_recent
                        FROM champion_build_prefix_stats
                        WHERE champion_id = :championId AND position = :position AND prefix = :prefix
                        """)
                .param("championId", request.championId())
                .param("position", request.position().name())
                .param("prefix", prefixOf(request))
                .query(TransitionRow.class)
                .list();
        if (rows.isEmpty() && isTableEmpty()) {
            return rawReader.exactPrefix(request);
        }
        return coreItemsOnly(rows, request);
    }

    @Override
    public List<TransitionRow> lastItem(BuildTransitionRequest request) {
        List<TransitionRow> rows = jdbcClient.sql("""
                        SELECT item_id, support_all, support_recent
                        FROM champion_build_next_item_stats
                        WHERE champion_id = :championId AND position = :position AND last_item_id = :lastItemId
                        """)
                .param("championId", request.championId())
                .param("position", request.position().name())
                .param("lastItemId", request.lastItemId())
                .query(TransitionRow.class)
                .list();
        if (rows.isEmpty() && isTableEmpty()) {
            return rawReader.lastItem(request);
        }
        return coreItemsOnly(rows, request);
    }

    /** 두 테이블은 한 트랜잭션에서 함께 바뀌므로 하나만 본다. */
    private boolean isTableEmpty() {
        boolean empty = !jdbcClient.sql("SELECT EXISTS (SELECT 1 FROM champion_build_prefix_stats)")
                .query(Boolean.class)
                .single();
        if (empty && emptyTableLogged.compareAndSet(false, true)) {
            log.warn("Build 전이 테이블이 비어 있어 원본 참가자에서 직접 센다. 집계나 복제가 끝나면 테이블로 읽는다");
        }
        return empty;
    }

    private static String prefixOf(BuildTransitionRequest request) {
        return request.purchasedItemIds().stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    /** 테이블에는 구매 순서에 섞인 Core가 아닌 아이템도 있다. 후보로 내지 않는다(#297). */
    private static List<TransitionRow> coreItemsOnly(List<TransitionRow> rows, BuildTransitionRequest request) {
        return rows.stream().filter(row -> request.coreItemIds().contains(row.itemId())).toList();
    }
}
