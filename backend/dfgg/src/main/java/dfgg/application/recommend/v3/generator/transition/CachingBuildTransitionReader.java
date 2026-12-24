package dfgg.application.recommend.v3.generator.transition;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dfgg.application.dataversion.ServingDataVersion;
import dfgg.application.recommend.v3.generator.RecentPatchWindowCache;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.cache.CaffeineCacheMetrics;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Build 전이 결과를 메모리에 담아 두고, 없을 때만 원본 리더로 읽는다.
 *
 * <p>요청은 응답 중인 세대만 읽고 세대를 바꾸지 않는다. 복제 알림, 관리 API 같은 이벤트가 {@link #requestRefresh()}를
 * 부르면 워커 하나가 데이터 버전(최근 패치 창, Core 아이템 목록, 복제 버전)을 다시 계산하고, 다르면 새 세대를 채운 뒤 바꾼다.
 * 진행 중 표시는 워커가 끝날 때 반드시 풀리므로, 워밍업이 실패해도 다음 이벤트에서 다시 시도한다.
 */
public class CachingBuildTransitionReader implements BuildTransitionReader {

    private static final Logger log = LoggerFactory.getLogger(CachingBuildTransitionReader.class);
    private static final String METRIC_CACHE_NAME = "build_transition";

    private final BuildTransitionReader delegate;
    private final RecentPatchWindowCache recentPatchWindow;
    private final ServingDataVersion servingDataVersion;
    private final Supplier<Set<Long>> coreItemIds;
    private final Cache<BuildTransitionKey, List<TransitionRow>> cache;
    private final AtomicBoolean dirty = new AtomicBoolean();
    private final AtomicBoolean scheduled = new AtomicBoolean();

    private volatile Generation active;
    private volatile GenerationWarmer warmer = target -> {
    };
    private volatile Executor refreshExecutor = Runnable::run;

    CachingBuildTransitionReader(
            BuildTransitionReader delegate,
            RecentPatchWindowCache recentPatchWindow,
            ServingDataVersion servingDataVersion,
            Supplier<Set<Long>> coreItemIds,
            Cache<BuildTransitionKey, List<TransitionRow>> cache
    ) {
        this.delegate = delegate;
        this.recentPatchWindow = recentPatchWindow;
        this.servingDataVersion = servingDataVersion;
        this.coreItemIds = coreItemIds;
        this.cache = cache;
        servingDataVersion.subscribe(ignored -> requestRefresh());
    }

    /** 시간 만료는 두지 않는다. 값은 데이터 버전이 바뀔 때만 틀려지고, 그때는 세대가 바뀐다. */
    public static CachingBuildTransitionReader of(
            BuildTransitionReader delegate,
            RecentPatchWindowCache recentPatchWindow,
            ServingDataVersion servingDataVersion,
            Supplier<Set<Long>> coreItemIds,
            long maximumSize
    ) {
        Cache<BuildTransitionKey, List<TransitionRow>> cache = Caffeine.newBuilder()
                .maximumSize(maximumSize)
                .recordStats()
                .build();
        return new CachingBuildTransitionReader(delegate, recentPatchWindow, servingDataVersion, coreItemIds, cache);
    }

    /** 새 세대를 채울 워머와 워커를 돌릴 실행기. 정하지 않으면 부른 스레드에서 채우지 않고 바로 바꾼다. */
    public void useWarmer(GenerationWarmer generationWarmer, Executor executor) {
        this.warmer = generationWarmer;
        this.refreshExecutor = executor;
    }

    /** 히트, 미스, 밀려난 수, 크기를 {@code cache="build_transition"}으로, 세대와 복제 버전을 게이지로 올린다. */
    public void bindMetrics(MeterRegistry registry) {
        CaffeineCacheMetrics.monitor(registry, cache, METRIC_CACHE_NAME);
        Gauge.builder("build_cache_generation", this, CachingBuildTransitionReader::currentGeneration)
                .description("Build 전이 캐시의 데이터 버전 세대")
                .register(registry);
        Gauge.builder("build_cache_stats_version", this, CachingBuildTransitionReader::servingStatsVersion)
                .description("Build 전이 캐시가 응답 중인 복제 버전")
                .register(registry);
    }

    @Override
    public List<TransitionRow> exactPrefix(BuildTransitionRequest request) {
        return readFrom(activeGeneration()).exactPrefix(request);
    }

    @Override
    public List<TransitionRow> lastItem(BuildTransitionRequest request) {
        return readFrom(activeGeneration()).lastItem(request);
    }

    /** 데이터 버전을 다시 계산해 바뀌었으면 새 세대로 바꾼다. 여러 번 불려도 워커는 하나다. */
    public void requestRefresh() {
        dirty.set(true);
        if (scheduled.compareAndSet(false, true)) {
            refreshExecutor.execute(this::refreshLoop);
        }
    }

    /** 응답 중인 세대 번호. 하루 한 번(복제)보다 자주 오르면 이벤트가 과하게 오고 있다는 뜻이다. */
    public long currentGeneration() {
        Generation generation = active;
        if (generation == null) {
            return 0;
        }
        return generation.number();
    }

    /** 응답 중인 세대의 복제 버전. 아직 요청이 없었으면 첫 세대가 쓸 값이다. */
    public long servingStatsVersion() {
        Generation generation = active;
        if (generation == null) {
            return servingDataVersion.current();
        }
        return generation.version().statsVersion();
    }

    public boolean isRefreshing() {
        return scheduled.get();
    }

    private Generation activeGeneration() {
        Generation generation = active;
        if (generation != null) {
            return generation;
        }
        return initialize();
    }

    // 첫 세대는 기동 워밍업(또는 첫 요청)이 바로 만든다. 채우는 동안 응답할 옛 세대가 없기 때문이다.
    private synchronized Generation initialize() {
        if (active == null) {
            active = new Generation(currentDataVersion(), 1);
        }
        return active;
    }

    private void refreshLoop() {
        try {
            while (dirty.getAndSet(false)) {
                refreshOnce();
            }
        } finally {
            scheduled.set(false);
        }
        // 루프를 나온 뒤 표시를 풀기 전에 들어온 요청을 놓치지 않는다.
        if (dirty.get()) {
            requestRefresh();
        }
    }

    private void refreshOnce() {
        Generation current = activeGeneration();
        BuildDataVersion next = currentDataVersion();
        if (current.matches(next)) {
            return;
        }
        Generation generation = new Generation(next, current.number() + 1);
        log.info("Build 캐시 새 세대 워밍업 시작: generation={}, statsVersion={}",
                generation.number(), next.statsVersion());
        try {
            warmer.warm(readFrom(generation));
        } catch (RuntimeException exception) {
            log.warn("Build 캐시 새 세대 워밍업 실패, 채운 만큼으로 바꾼다", exception);
        }
        active = generation;
        cache.asMap().keySet().removeIf(key -> key.generation() != generation.number());
        log.info("Build 캐시 세대 교체: generation={}, statsVersion={}", generation.number(), next.statsVersion());
    }

    private BuildDataVersion currentDataVersion() {
        return new BuildDataVersion(
                recentPatchWindow.current().patches(), coreItemIds.get(), servingDataVersion.current());
    }

    private BuildTransitionReader readFrom(Generation generation) {
        return new GenerationReader(generation);
    }

    /** 한 세대의 키로 읽는다. 요청의 Core 목록을 그 세대 버전의 값으로 맞춰서, 키와 값이 같은 조건을 가리키게 한다. */
    private class GenerationReader implements BuildTransitionReader {

        private final Generation generation;

        private GenerationReader(Generation generation) {
            this.generation = generation;
        }

        @Override
        public List<TransitionRow> exactPrefix(BuildTransitionRequest request) {
            BuildTransitionRequest aligned = align(request);
            BuildTransitionKey key = BuildTransitionKey.exactPrefix(generation.number(), aligned);
            return cache.get(key, ignored -> delegate.exactPrefix(aligned));
        }

        @Override
        public List<TransitionRow> lastItem(BuildTransitionRequest request) {
            BuildTransitionRequest aligned = align(request);
            BuildTransitionKey key = BuildTransitionKey.lastItem(generation.number(), aligned);
            return cache.get(key, ignored -> delegate.lastItem(aligned));
        }

        private BuildTransitionRequest align(BuildTransitionRequest request) {
            return new BuildTransitionRequest(request.championId(), request.position(), request.purchasedItemIds(),
                    generation.version().coreItemIds());
        }
    }

    private record Generation(BuildDataVersion version, long number) {

        private boolean matches(BuildDataVersion other) {
            return version.equals(other);
        }
    }
}
