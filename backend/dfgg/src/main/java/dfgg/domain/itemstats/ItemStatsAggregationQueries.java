package dfgg.domain.itemstats;

import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 통계 테이블을 {@code normalized_match_participants}에서 다시 만드는 집계 SQL.
 * 넣을 스키마를 {@link AggregationTarget}으로 받아, 서빙 테이블과 Spring Batch 임시 스키마(#326)가 같은 SQL을 쓴다.
 *
 * <p>참가자 수십만~수백만 명을 자바로 끌어올리지 않고 DB에서 집계한다. 자바는 최근 윈도 판정만 넘긴다 —
 * 패치는 문자열 정렬로 비교하면 틀린다({@code "16.10" < "16.9"}).
 */
@Repository
public class ItemStatsAggregationQueries {

    private static final String TARGET = "{target}";

    /**
     * 챔피언, 포지션, 아이템 통계. {@code position}은 Riot 원시값이라 {@code ChampionPosition} 이름으로 정규화하고,
     * 알 수 없는 포지션과 NULL은 버린다 — 엔티티가 enum으로 읽으므로 저장되면 조회가 깨진다.
     */
    private static final String CHAMPION_ITEM_STATS = """
            INSERT INTO {target} (
                champion_id, position, item_id,
                purchase_count_all, purchase_count_recent,
                win_count_all, win_count_recent,
                champion_game_count_all, champion_game_count_recent,
                champion_win_count_all
            )
            WITH participant AS (
                SELECT champion_id,
                       CASE position
                           WHEN 'MIDDLE' THEN 'MID'
                           WHEN 'UTILITY' THEN 'SUPPORT'
                           ELSE position
                       END AS normalized_position,
                       patch, win, core_item_purchase_order
                FROM normalized_match_participants
                WHERE (patch IS NULL OR patch NOT IN (:excludedPatches))
                  AND core_item_purchase_order_complete
                  AND core_item_purchase_order <> ''
                  AND tier IN (:tiers)
                  AND position IN ('TOP', 'JUNGLE', 'MID', 'MIDDLE', 'BOTTOM', 'SUPPORT', 'UTILITY')
            ),
            champion_games AS (
                SELECT champion_id, normalized_position,
                       count(*) AS game_all,
                       count(*) FILTER (WHERE patch IN (:recentPatches)) AS game_recent,
                       -- 아이템과 무관한 기준선. 시너지는 이 값 대비로만 말할 수 있다.
                       count(*) FILTER (WHERE win) AS win_all
                FROM participant
                GROUP BY champion_id, normalized_position
            ),
            purchase AS (
                SELECT champion_id, normalized_position, patch, win,
                       unnest(string_to_array(core_item_purchase_order, ','))::bigint AS item_id
                FROM participant
            )
            SELECT purchase.champion_id, purchase.normalized_position, purchase.item_id,
                   count(*),
                   count(*) FILTER (WHERE purchase.patch IN (:recentPatches)),
                   count(*) FILTER (WHERE purchase.win),
                   count(*) FILTER (WHERE purchase.win AND purchase.patch IN (:recentPatches)),
                   max(champion_games.game_all),
                   max(champion_games.game_recent),
                   max(champion_games.win_all)
            FROM purchase
            JOIN champion_games
              ON champion_games.champion_id = purchase.champion_id
             AND champion_games.normalized_position = purchase.normalized_position
            GROUP BY purchase.champion_id, purchase.normalized_position, purchase.item_id
            """;

    /**
     * {@link #CHAMPION_ITEM_STATS}와 같은 집계를 포지션 없이 한다. 포지션별 통계를 합산하지 않고 원본에서
     * 다시 센다 — 합산하면 게임 수 분모가 포지션 수만큼 부풀려진다.
     */
    private static final String CHAMPION_ITEM_ROLLUP = """
            INSERT INTO {target} (
                champion_id, item_id,
                purchase_count_all, purchase_count_recent,
                win_count_all, win_count_recent,
                champion_game_count_all, champion_game_count_recent
            )
            WITH participant AS (
                SELECT champion_id, patch, win, core_item_purchase_order
                FROM normalized_match_participants
                WHERE (patch IS NULL OR patch NOT IN (:excludedPatches))
                  AND core_item_purchase_order_complete
                  AND core_item_purchase_order <> ''
                  AND tier IN (:tiers)
            ),
            champion_games AS (
                SELECT champion_id,
                       count(*) AS game_all,
                       count(*) FILTER (WHERE patch IN (:recentPatches)) AS game_recent
                FROM participant
                GROUP BY champion_id
            ),
            purchase AS (
                SELECT champion_id, patch, win,
                       unnest(string_to_array(core_item_purchase_order, ','))::bigint AS item_id
                FROM participant
            )
            SELECT purchase.champion_id, purchase.item_id,
                   count(*),
                   count(*) FILTER (WHERE purchase.patch IN (:recentPatches)),
                   count(*) FILTER (WHERE purchase.win),
                   count(*) FILTER (WHERE purchase.win AND purchase.patch IN (:recentPatches)),
                   max(champion_games.game_all),
                   max(champion_games.game_recent)
            FROM purchase
            JOIN champion_games ON champion_games.champion_id = purchase.champion_id
            GROUP BY purchase.champion_id, purchase.item_id
            """;

    /**
     * {@code [내 챔피언 + 상대 챔피언 + 아이템]} 삼중항.
     *
     * <p>아이템을 세는 {@code purchaser}는 구매 순서가 완전한 참가자로 제한하지만, 맥락인 {@code context}는
     * 거르지 않는다 — 분모는 "그 조합이 함께 등장한 판 수"다. 상대를 같이 거르면 분모만 줄어 확률이 부풀려진다.
     * 자기 자신은 {@code puuid}로 뺀다. 챔피언 ID로 빼면 실제로 있는 미러 매치업이 사라진다.
     *
     * <p>{@code champion_id % buckets = bucket}인 내 챔피언만 만든다. 행이 내 챔피언별로 독립이라 구간을 모두
     * 돌면 한 번에 만든 결과와 같고, 한 번에 다루는 행이 줄어 DB 메모리를 덜 쓴다(#287).
     */
    private static final String CHAMPION_PAIR_ITEM_STATS = """
            INSERT INTO {target} (
                my_champion_id, other_champion_id, relation, item_id,
                co_count_all, co_count_recent,
                win_count_all, win_count_recent,
                pair_game_count_all, pair_game_count_recent,
                pair_win_count_all
            )
            WITH purchaser AS (
                SELECT match_id, puuid, team_id, champion_id, patch, win, core_item_purchase_order
                FROM normalized_match_participants
                WHERE (patch IS NULL OR patch NOT IN (:excludedPatches))
                  AND core_item_purchase_order_complete
                  AND core_item_purchase_order <> ''
                  AND tier IN (:tiers)
                  AND champion_id % :buckets = :bucket
            ),
            context AS (
                SELECT match_id, puuid, team_id, champion_id
                FROM normalized_match_participants
            ),
            pair AS (
                SELECT purchaser.champion_id AS my_champion_id,
                       context.champion_id AS other_champion_id,
                       CASE WHEN purchaser.team_id = context.team_id THEN 'ALLY' ELSE 'ENEMY' END AS relation,
                       purchaser.patch, purchaser.win, purchaser.core_item_purchase_order
                FROM purchaser
                JOIN context
                  ON context.match_id = purchaser.match_id
                 AND context.puuid <> purchaser.puuid
            ),
            pair_games AS (
                SELECT my_champion_id, other_champion_id, relation,
                       count(*) AS game_all,
                       count(*) FILTER (WHERE patch IN (:recentPatches)) AS game_recent,
                       -- 아이템과 무관한 조합 자체의 승수. 아군이 세서 모든 아이템이
                       -- 좋아 보이는 것을 상쇄하는 데 쓴다.
                       count(*) FILTER (WHERE win) AS win_all
                FROM pair
                GROUP BY my_champion_id, other_champion_id, relation
            ),
            pair_items AS (
                SELECT my_champion_id, other_champion_id, relation, patch, win,
                       unnest(string_to_array(core_item_purchase_order, ','))::bigint AS item_id
                FROM pair
            )
            SELECT pair_items.my_champion_id, pair_items.other_champion_id, pair_items.relation,
                   pair_items.item_id,
                   count(*),
                   count(*) FILTER (WHERE pair_items.patch IN (:recentPatches)),
                   count(*) FILTER (WHERE pair_items.win),
                   count(*) FILTER (WHERE pair_items.win AND pair_items.patch IN (:recentPatches)),
                   max(pair_games.game_all),
                   max(pair_games.game_recent),
                   max(pair_games.win_all)
            FROM pair_items
            JOIN pair_games
              ON pair_games.my_champion_id = pair_items.my_champion_id
             AND pair_games.other_champion_id = pair_items.other_champion_id
             AND pair_games.relation = pair_items.relation
            GROUP BY pair_items.my_champion_id, pair_items.other_champion_id, pair_items.relation,
                     pair_items.item_id
            """;

    /** 패치, 포지션별 아이템 픽률. 여기서만 patch가 GROUP BY 키에 들어가 최근 윈도를 쓰지 않는다. */
    private static final String ITEM_META_STATS = """
            INSERT INTO {target} (patch, position, item_id, pick_count, win_count, scope_game_count)
            WITH participant AS (
                SELECT patch,
                       CASE position
                           WHEN 'MIDDLE' THEN 'MID'
                           WHEN 'UTILITY' THEN 'SUPPORT'
                           ELSE position
                       END AS normalized_position,
                       win, core_item_purchase_order
                FROM normalized_match_participants
                WHERE (patch IS NULL OR patch NOT IN (:excludedPatches))
                  AND core_item_purchase_order_complete
                  AND core_item_purchase_order <> ''
                  AND tier IN (:tiers)
                  AND position IN ('TOP', 'JUNGLE', 'MID', 'MIDDLE', 'BOTTOM', 'SUPPORT', 'UTILITY')
            ),
            scope AS (
                SELECT patch, normalized_position, count(*) AS scope_game_count
                FROM participant
                GROUP BY patch, normalized_position
            ),
            pick AS (
                SELECT patch, normalized_position, win,
                       unnest(string_to_array(core_item_purchase_order, ','))::bigint AS item_id
                FROM participant
            )
            SELECT pick.patch, pick.normalized_position, pick.item_id,
                   count(*),
                   count(*) FILTER (WHERE pick.win),
                   max(scope.scope_game_count)
            FROM pick
            JOIN scope
              ON scope.patch = pick.patch
             AND scope.normalized_position = pick.normalized_position
            GROUP BY pick.patch, pick.normalized_position, pick.item_id
            """;

    /**
     * 정확한 구매 순서(prefix) 다음에 산 아이템. 원본 쿼리(findNextItemAfterExactPrefix)와 결과가 같아야 하므로 티어로
     * 거르지 않는다. 조회 키 순으로 넣어 한 키의 행이 같은 블록에 모이게 한다.
     */
    private static final String CHAMPION_BUILD_PREFIX_STATS = """
            INSERT INTO {target} (champion_id, position, prefix, item_id, support_all, support_recent)
            WITH participant AS (
                SELECT champion_id,
                       CASE position
                           WHEN 'MIDDLE' THEN 'MID'
                           WHEN 'UTILITY' THEN 'SUPPORT'
                           ELSE position
                       END AS normalized_position,
                       patch, string_to_array(core_item_purchase_order, ',') AS items
                FROM normalized_match_participants
                WHERE (patch IS NULL OR patch NOT IN (:excludedPatches))
                  AND core_item_purchase_order_complete
                  AND position IN ('TOP', 'JUNGLE', 'MID', 'MIDDLE', 'BOTTOM', 'SUPPORT', 'UTILITY')
            ),
            transition AS (
                SELECT champion_id, normalized_position, patch,
                       array_to_string(items[1\\:step - 1], ',') AS prefix,
                       items[step] AS item_id
                FROM participant
                CROSS JOIN LATERAL generate_subscripts(items, 1) AS step
                WHERE items[step] <> ''
            )
            SELECT champion_id, normalized_position, prefix, item_id::bigint,
                   count(*),
                   count(*) FILTER (WHERE patch IN (:recentPatches))
            FROM transition
            GROUP BY champion_id, normalized_position, prefix, item_id
            ORDER BY champion_id, normalized_position, prefix, item_id
            """;

    /**
     * 마지막 아이템 바로 다음에 산 아이템. 같은 아이템이 두 번 나오면 처음 나온 자리만 센다
     * (원본 쿼리 findNextItemAfterLastItem과 같은 규칙).
     */
    private static final String CHAMPION_BUILD_NEXT_ITEM_STATS = """
            INSERT INTO {target} (champion_id, position, last_item_id, item_id, support_all, support_recent)
            WITH participant AS (
                SELECT champion_id,
                       CASE position
                           WHEN 'MIDDLE' THEN 'MID'
                           WHEN 'UTILITY' THEN 'SUPPORT'
                           ELSE position
                       END AS normalized_position,
                       patch, string_to_array(core_item_purchase_order, ',') AS items
                FROM normalized_match_participants
                WHERE (patch IS NULL OR patch NOT IN (:excludedPatches))
                  AND core_item_purchase_order_complete
                  AND position IN ('TOP', 'JUNGLE', 'MID', 'MIDDLE', 'BOTTOM', 'SUPPORT', 'UTILITY')
            ),
            transition AS (
                SELECT champion_id, normalized_position, patch,
                       items[step] AS last_item_id,
                       items[step + 1] AS item_id
                FROM participant
                CROSS JOIN LATERAL generate_subscripts(items, 1) AS step
                WHERE items[step] <> ''
                  AND items[step + 1] <> ''
                  AND array_position(items, items[step]) = step
            )
            SELECT champion_id, normalized_position, last_item_id::bigint, item_id::bigint,
                   count(*),
                   count(*) FILTER (WHERE patch IN (:recentPatches))
            FROM transition
            GROUP BY champion_id, normalized_position, last_item_id, item_id
            ORDER BY champion_id, normalized_position, last_item_id, item_id
            """;

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ItemStatsAggregationQueries(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 대상 테이블의 행을 모두 지운다. */
    public void deleteAll(AggregationTarget target, ItemStatsTable table) {
        jdbcTemplate.update("DELETE FROM " + target.qualify(table), Map.of());
    }

    /** @return 넣은 행 수. 같은 트랜잭션에서 {@code count(*)}를 다시 하면 운영 DB에서 수 시간이 걸렸다(#291) */
    public int aggregateChampionItemStats(AggregationTarget target, AggregationScope scope) {
        return insert(CHAMPION_ITEM_STATS, target, ItemStatsTable.CHAMPION_ITEM_STATS, parameters(scope));
    }

    /** @return 넣은 행 수 */
    public int aggregateChampionItemRollup(AggregationTarget target, AggregationScope scope) {
        return insert(CHAMPION_ITEM_ROLLUP, target, ItemStatsTable.CHAMPION_ITEM_ROLLUP, parameters(scope));
    }

    /** @return 이 구간에 넣은 행 수 */
    public int aggregateChampionPairItemStats(AggregationTarget target, AggregationScope scope,
                                              int buckets, int bucket) {
        MapSqlParameterSource parameters = parameters(scope)
                .addValue("buckets", buckets)
                .addValue("bucket", bucket);
        return insert(CHAMPION_PAIR_ITEM_STATS, target, ItemStatsTable.CHAMPION_PAIR_ITEM_STATS, parameters);
    }

    /** @return 넣은 행 수 */
    public int aggregateItemMetaStats(AggregationTarget target, AggregationScope scope) {
        return insert(ITEM_META_STATS, target, ItemStatsTable.ITEM_META_STATS, parameters(scope));
    }

    /** @return 넣은 행 수 */
    public int aggregateChampionBuildPrefixStats(AggregationTarget target, AggregationScope scope) {
        return insert(CHAMPION_BUILD_PREFIX_STATS, target, ItemStatsTable.CHAMPION_BUILD_PREFIX_STATS,
                parameters(scope));
    }

    /** @return 넣은 행 수 */
    public int aggregateChampionBuildNextItemStats(AggregationTarget target, AggregationScope scope) {
        return insert(CHAMPION_BUILD_NEXT_ITEM_STATS, target, ItemStatsTable.CHAMPION_BUILD_NEXT_ITEM_STATS,
                parameters(scope));
    }

    private int insert(String sql, AggregationTarget target, ItemStatsTable table, MapSqlParameterSource parameters) {
        return jdbcTemplate.update(sql.replace(TARGET, target.qualify(table)), parameters);
    }

    private static MapSqlParameterSource parameters(AggregationScope scope) {
        return new MapSqlParameterSource()
                .addValue("recentPatches", scope.recentPatches())
                .addValue("excludedPatches", scope.excludedPatches())
                .addValue("tiers", scope.tiers());
    }
}
