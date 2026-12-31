package dfgg.recommendation.serving.config;

import dfgg.catalog.champion.ChampionPositionNormalizer;
import dfgg.catalog.item.ItemService;
import dfgg.matchdata.normalization.NormalizedMatchParticipantRepository;
import dfgg.recommendation.candidate.generator.RecentPatchWindowCache;
import dfgg.recommendation.candidate.generator.transition.AggregatedBuildTransitionReader;
import dfgg.recommendation.candidate.generator.transition.BuildCacheWarmer;
import dfgg.recommendation.candidate.generator.transition.BuildCacheWarmer.WarmupLimit;
import dfgg.recommendation.candidate.generator.transition.BuildTransitionReader;
import dfgg.recommendation.candidate.generator.transition.CachingBuildTransitionReader;
import dfgg.recommendation.candidate.generator.transition.DatabaseBuildTransitionReader;
import dfgg.stats.item.ChampionItemStatsReader;
import dfgg.stats.version.DataVersionListener;
import dfgg.stats.version.DataVersionQueries;
import dfgg.stats.version.ServingDataVersion;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Build 전이 리더를 고른다. 집계 테이블을 읽고, 캐시를 켜면 그 앞에 Caffeine 캐시를 두고, 복제 알림을 받는 리스너를 띄운다.
 *
 * <p>학습 데이터 export(평가 프로필)는 과거 경기를 한 번씩만 읽어 히트가 없으므로 캐시를 끈다.
 */
@Configuration(proxyBeanMethods = false)
public class BuildTransitionConfiguration {

    private static final String CACHE_ENABLED = "${recommendation.build-cache.enabled:true}";

    @Bean
    ServingDataVersion servingDataVersion(JdbcClient jdbcClient) {
        return new ServingDataVersion(() -> DataVersionQueries.servingStats(jdbcClient));
    }

    @Bean
    BuildTransitionReader buildTransitionReader(
            JdbcClient jdbcClient,
            NormalizedMatchParticipantRepository participantRepository,
            ChampionPositionNormalizer positionNormalizer,
            RecentPatchWindowCache recentPatchWindow,
            ServingDataVersion servingDataVersion,
            ObjectProvider<ItemService> itemService,
            ObjectProvider<MeterRegistry> meterRegistry,
            @Value(CACHE_ENABLED) boolean cacheEnabled,
            @Value("${recommendation.build-cache.maximum-size:20000}") long maximumSize
    ) {
        BuildTransitionReader database = new AggregatedBuildTransitionReader(jdbcClient,
                new DatabaseBuildTransitionReader(participantRepository, positionNormalizer, recentPatchWindow));
        if (!cacheEnabled) {
            return database;
        }
        CachingBuildTransitionReader caching = CachingBuildTransitionReader.of(
                database, recentPatchWindow, servingDataVersion, () -> coreItemIds(itemService.getObject()), maximumSize);
        meterRegistry.ifAvailable(caching::bindMetrics);
        return caching;
    }

    // 카탈로그(items)는 복제의 upsert로만 바뀌므로, 복제 이벤트로 세대를 바꿀 때 다시 읽으면 된다.
    private static Set<Long> coreItemIds(ItemService itemService) {
        return itemService.findCoreItemIds().stream()
                .map(Long::valueOf)
                .collect(Collectors.toUnmodifiableSet());
    }

    /** 기동 때 한 번 채우고, 세대를 바꿀 때마다 새 세대를 백그라운드에서 같은 방식으로 채운다. */
    @Bean
    @ConditionalOnExpression(CACHE_ENABLED + " and ${recommendation.build-cache.warmup.enabled:true}")
    BuildCacheWarmer buildCacheWarmer(
            BuildTransitionReader buildTransitionReader,
            ChampionItemStatsReader championItemStatsReader,
            ItemService itemService,
            @Value("${recommendation.build-cache.warmup.max-keys:5000}") int maxKeys,
            @Value("${recommendation.build-cache.warmup.parallelism:4}") int parallelism,
            @Value("${recommendation.build-cache.warmup.timeout:45s}") Duration timeout
    ) {
        BuildCacheWarmer warmer = new BuildCacheWarmer(warmupReaderOf(buildTransitionReader), championItemStatsReader,
                itemService, new WarmupLimit(maxKeys, parallelism, timeout), Clock.systemUTC());
        if (buildTransitionReader instanceof CachingBuildTransitionReader caching) {
            caching.useWarmer(warmer, Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name("build-cache-refresh").factory()));
        }
        return warmer;
    }

    // 워밍업의 미스가 추천 요청의 히트율에 섞이지 않게 한다.
    private static BuildTransitionReader warmupReaderOf(BuildTransitionReader reader) {
        if (reader instanceof CachingBuildTransitionReader caching) {
            return caching.warmupReader();
        }
        return reader;
    }

    @Bean
    @ConditionalOnExpression(CACHE_ENABLED + " and ${recommendation.build-cache.version-listener.enabled:true}")
    DataVersionListener dataVersionListener(
            ServingDataVersion servingDataVersion,
            @Value("${spring.datasource.url}") String url,
            @Value("${spring.datasource.username:}") String username,
            @Value("${spring.datasource.password:}") String password,
            @Value("${recommendation.build-cache.version-listener.wait-timeout:30s}") Duration waitTimeout,
            @Value("${recommendation.build-cache.version-listener.retry-delay:5s}") Duration retryDelay
    ) {
        Properties properties = new Properties();
        properties.setProperty("user", username);
        properties.setProperty("password", password);
        properties.setProperty("tcpKeepAlive", "true");
        properties.setProperty("socketTimeout", String.valueOf(waitTimeout.plusSeconds(30).toSeconds()));
        properties.setProperty("ApplicationName", "dfgg-data-version-listener");
        return new DataVersionListener(() -> DriverManager.getConnection(url, properties),
                servingDataVersion, waitTimeout, retryDelay);
    }
}
