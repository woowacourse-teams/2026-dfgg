package dfgg.domain.itemstats;

/** 야간 집계가 원본에서 통째로 다시 만드는 통계 테이블. */
public enum ItemStatsTable {

    CHAMPION_ITEM_STATS("champion_item_stats"),
    CHAMPION_ITEM_ROLLUP("champion_item_rollup"),
    CHAMPION_PAIR_ITEM_STATS("champion_pair_item_stats"),
    ITEM_META_STATS("item_meta_stats"),
    CHAMPION_BUILD_PREFIX_STATS("champion_build_prefix_stats"),
    CHAMPION_BUILD_NEXT_ITEM_STATS("champion_build_next_item_stats");

    private final String tableName;

    ItemStatsTable(String tableName) {
        this.tableName = tableName;
    }

    public String tableName() {
        return tableName;
    }
}
