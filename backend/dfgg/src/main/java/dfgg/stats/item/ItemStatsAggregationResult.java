package dfgg.stats.item;

import java.util.Set;

public record ItemStatsAggregationResult(
        Set<String> recentPatches,
        long championItemStatsCount,
        long championItemRollupCount,
        long championPairItemStatsCount,
        long itemMetaStatsCount,
        long championBuildPrefixStatsCount,
        long championBuildNextItemStatsCount,
        long durationMillis
) {
}
