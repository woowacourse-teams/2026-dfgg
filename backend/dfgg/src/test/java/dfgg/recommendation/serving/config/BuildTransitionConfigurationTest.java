package dfgg.recommendation.serving.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import dfgg.catalog.champion.ChampionPosition;
import dfgg.catalog.item.ItemService;
import dfgg.recommendation.candidate.generator.RecentPatchWindowCache;
import dfgg.recommendation.candidate.generator.transition.BuildCacheWarmer;
import dfgg.recommendation.candidate.generator.transition.BuildTransitionReader;
import dfgg.recommendation.candidate.generator.transition.BuildTransitionRequest;
import dfgg.recommendation.candidate.generator.transition.CachingBuildTransitionReader;
import dfgg.stats.RecentPatchWindow;
import dfgg.stats.item.ChampionItemStatsReader;
import dfgg.stats.item.ChampionPositionGameCount;
import dfgg.stats.version.ServingDataVersion;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BuildTransitionConfigurationTest {

    private static final int JINX = 222;

    @Test
    @DisplayName("기동 워밍업은 캐시를 채우되 추천 요청의 히트와 미스로 세지 않는다")
    void buildCacheWarmer_WhenRunAtStartup_FillsCacheWithoutCountingRequests() {
        // given
        BuildTransitionReader database = mock(BuildTransitionReader.class);
        given(database.exactPrefix(any())).willReturn(List.of());
        RecentPatchWindowCache recentPatchWindow = mock(RecentPatchWindowCache.class);
        given(recentPatchWindow.current()).willReturn(new RecentPatchWindow(Set.of("16.17")));
        CachingBuildTransitionReader caching = CachingBuildTransitionReader.of(
                database, recentPatchWindow, new ServingDataVersion(() -> 1), () -> Set.of(3031L), 100);
        MeterRegistry registry = new SimpleMeterRegistry();
        caching.bindMetrics(registry);
        ItemService itemService = mock(ItemService.class);
        given(itemService.findCoreItemIds()).willReturn(Set.of(3031));
        ChampionItemStatsReader championItemStatsReader = mock(ChampionItemStatsReader.class);
        given(championItemStatsReader.findGameCountsByChampionPosition())
                .willReturn(List.of(new ChampionPositionGameCount(JINX, ChampionPosition.BOTTOM, 100)));
        BuildCacheWarmer warmer = new BuildTransitionConfiguration().buildCacheWarmer(
                caching, championItemStatsReader, itemService, 10, 1, Duration.ofSeconds(10));

        // when
        warmer.run(null);

        // then
        assertThat(requestCount(registry, "miss")).isZero();

        // when
        caching.exactPrefix(new BuildTransitionRequest((long) JINX, ChampionPosition.BOTTOM, List.of(), Set.of(3031L)));

        // then
        assertThat(requestCount(registry, "hit")).isEqualTo(1);
        assertThat(requestCount(registry, "miss")).isZero();
    }

    private double requestCount(MeterRegistry registry, String result) {
        return registry.get("build_cache_requests").tag("result", result).functionCounter().count();
    }
}
