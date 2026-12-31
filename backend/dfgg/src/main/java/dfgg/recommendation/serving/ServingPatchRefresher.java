package dfgg.recommendation.serving;

import dfgg.catalog.datadragon.ItemResponse;
import dfgg.recommendation.candidate.generator.RecentPatchWindowCache;
import dfgg.recommendation.serving.component.ComponentCatalogLoader;
import dfgg.recommendation.serving.component.ComponentRecommendationRuntime;
import dfgg.stats.RecentPatchWindow;
import dfgg.stats.version.ServingDataVersion;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 복제 알림을 받으면 최근 패치를 다시 읽고, 바뀌었으면 재기동 없이 패치에 딸린 값을 바꾼다.
 * 새 값을 모두 준비한 뒤에 바꾸므로, 하나라도 실패하면 옛 패치를 유지하고 잠시 뒤 다시 한다.
 */
@Component
public class ServingPatchRefresher {

    private static final Logger log = LoggerFactory.getLogger(ServingPatchRefresher.class);

    private final RecentPatchWindowCache window;
    private final ServingPatch servingPatch;
    private final ServingIconVersion icons;
    private final ComponentRecommendationRuntime components;
    private final ComponentCatalogLoader catalogs;
    private final Duration retryDelay;
    private final ScheduledExecutorService executor;

    // 갱신 스레드 하나만 읽고 쓴다.
    private ScheduledFuture<?> retry;

    @Autowired
    public ServingPatchRefresher(RecentPatchWindowCache window, ServingPatch servingPatch, ServingIconVersion icons,
            ComponentRecommendationRuntime components, ComponentCatalogLoader catalogs, ServingDataVersion dataVersion,
            @Value("${recommendation.serving-patch.retry-delay:5m}") Duration retryDelay) {
        this(window, servingPatch, icons, components, catalogs, dataVersion, retryDelay,
                Executors.newSingleThreadScheduledExecutor(
                        Thread.ofPlatform().daemon().name("serving-patch-refresh").factory()));
    }

    ServingPatchRefresher(RecentPatchWindowCache window, ServingPatch servingPatch, ServingIconVersion icons,
            ComponentRecommendationRuntime components, ComponentCatalogLoader catalogs, ServingDataVersion dataVersion,
            Duration retryDelay, ScheduledExecutorService executor) {
        this.window = window;
        this.servingPatch = servingPatch;
        this.icons = icons;
        this.components = components;
        this.catalogs = catalogs;
        this.retryDelay = retryDelay;
        this.executor = executor;
        dataVersion.subscribe(ignored -> requestRefresh());
    }

    /** 갱신을 맡기고 바로 돌아온다. */
    public void requestRefresh() {
        executor.execute(this::refreshOrRetry);
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    private void refreshOrRetry() {
        cancelRetry();
        try {
            refresh();
        } catch (RuntimeException exception) {
            log.warn("패치 캐시 갱신 실패, 옛 패치로 응답하고 {}초 뒤 다시 한다: serving={}",
                    retryDelay.toSeconds(), servingPatch.current(), exception);
            retry = executor.schedule(this::refreshOrRetry, retryDelay.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    private void cancelRetry() {
        if (retry != null) {
            retry.cancel(false);
            retry = null;
        }
    }

    private void refresh() {
        RecentPatchWindow next = window.read();
        if (next.isEmpty()) {
            return;
        }
        String patch = servingPatch.patchOf(next);
        if (next.equals(window.current()) && patch.equals(servingPatch.current()) && icons.follows(patch)
                && !components.needsCatalogOf(patch)) {
            return;
        }
        String iconVersion = icons.prepare(patch, next.patches());
        Optional<ItemResponse> catalog = newCatalog(patch);

        catalog.ifPresent(components::replaceCatalog);
        servingPatch.replace(patch);
        icons.replace(iconVersion);
        window.replace(next);
        log.info("패치 캐시 갱신: serving={}, recentPatches={}, icons={}", patch, next.patches(), iconVersion);
    }

    private Optional<ItemResponse> newCatalog(String patch) {
        if (!components.needsCatalogOf(patch)) {
            return Optional.empty();
        }
        return Optional.of(catalogs.load(patch));
    }
}
