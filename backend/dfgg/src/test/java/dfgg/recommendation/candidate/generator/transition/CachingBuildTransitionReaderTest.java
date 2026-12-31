package dfgg.recommendation.candidate.generator.transition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.github.benmanes.caffeine.cache.Caffeine;
import dfgg.catalog.champion.ChampionPosition;
import dfgg.recommendation.candidate.generator.RecentPatchWindowCache;
import dfgg.stats.RecentPatchWindow;
import dfgg.stats.version.ServingDataVersion;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CachingBuildTransitionReaderTest {

    private static final Set<Long> CORE_ITEM_IDS = Set.of(3031L, 3036L, 6673L);
    private static final List<TransitionRow> ROWS = List.of(new TransitionRow(3031L, 5, 2));

    private CountingReader delegate;
    private RecentPatchWindowCache recentPatchWindow;
    private AtomicLong databaseVersion;
    private ServingDataVersion servingDataVersion;
    private AtomicReference<Set<Long>> coreItemIds;
    private CachingBuildTransitionReader reader;

    @BeforeEach
    void setUp() {
        delegate = new CountingReader(ROWS);
        recentPatchWindow = mock(RecentPatchWindowCache.class);
        given(recentPatchWindow.current()).willReturn(new RecentPatchWindow(Set.of("16.17")));
        databaseVersion = new AtomicLong(1);
        servingDataVersion = new ServingDataVersion(databaseVersion::get);
        coreItemIds = new AtomicReference<>(CORE_ITEM_IDS);
        reader = newReader(delegate);
    }

    private CachingBuildTransitionReader newReader(BuildTransitionReader source) {
        return CachingBuildTransitionReader.of(source, recentPatchWindow, servingDataVersion, coreItemIds::get, 100);
    }

    private BuildTransitionRequest request(List<Long> purchasedItemIds) {
        return new BuildTransitionRequest(157L, ChampionPosition.MID, purchasedItemIds, CORE_ITEM_IDS);
    }

    @Test
    @DisplayName("같은 구매 순서를 두 번 읽으면 원본은 한 번만 읽는다")
    void exactPrefix_WhenSameKeyReadTwice_ReadsDelegateOnce() {
        // when
        List<TransitionRow> first = reader.exactPrefix(request(List.of(6673L)));
        List<TransitionRow> second = reader.exactPrefix(request(List.of(6673L)));

        // then
        assertThat(first).isEqualTo(ROWS);
        assertThat(second).isEqualTo(ROWS);
        assertThat(delegate.exactPrefixCalls.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("빈 결과도 담아 두어 다시 읽지 않는다")
    void exactPrefix_WhenResultIsEmpty_CachesEmptyResult() {
        // given
        CountingReader emptyDelegate = new CountingReader(List.of());
        CachingBuildTransitionReader emptyReader = newReader(emptyDelegate);

        // when
        emptyReader.exactPrefix(request(List.of(6673L)));
        List<TransitionRow> second = emptyReader.exactPrefix(request(List.of(6673L)));

        // then
        assertThat(second).isEmpty();
        assertThat(emptyDelegate.exactPrefixCalls.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("구매 순서가 다르면 따로 읽는다")
    void exactPrefix_WhenPrefixDiffers_ReadsEachKey() {
        // when
        reader.exactPrefix(request(List.of(6673L)));
        reader.exactPrefix(request(List.of(6673L, 3031L)));

        // then
        assertThat(delegate.exactPrefixCalls.get()).isEqualTo(2);
    }

    @Test
    @DisplayName("정확한 prefix와 마지막 아이템 조회는 같은 아이템이어도 다른 키다")
    void lastItem_WhenSameItemsAsExactPrefix_UsesSeparateKey() {
        // when
        reader.exactPrefix(request(List.of(6673L)));
        reader.lastItem(request(List.of(6673L)));
        reader.lastItem(request(List.of(3036L, 6673L)));

        // then: 마지막 아이템이 같으면 앞쪽 구매가 달라도 같은 키다
        assertThat(delegate.exactPrefixCalls.get()).isEqualTo(1);
        assertThat(delegate.lastItemCalls.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("버전이 그대로면 세대가 오르지 않는다")
    void currentGeneration_WhenVersionUnchanged_StaysSame() {
        // when
        reader.exactPrefix(request(List.of(6673L)));
        reader.lastItem(request(List.of(3031L)));

        // then
        assertThat(reader.currentGeneration()).isEqualTo(1);
    }

    @Test
    @DisplayName("여러 요청이 같은 키를 동시에 읽어도 원본은 한 번만 읽는다")
    void exactPrefix_WhenConcurrentMissOnSameKey_ReadsDelegateOnce() throws Exception {
        // given
        CountDownLatch release = new CountDownLatch(1);
        CountingReader slowDelegate = new CountingReader(ROWS, release);
        CachingBuildTransitionReader slowReader = newReader(slowDelegate);
        ExecutorService executor = Executors.newFixedThreadPool(8);
        List<Future<List<TransitionRow>>> futures = new ArrayList<>();

        // when
        for (int i = 0; i < 8; i++) {
            futures.add(executor.submit(() -> slowReader.exactPrefix(request(List.of(6673L)))));
        }
        release.countDown();
        for (Future<List<TransitionRow>> future : futures) {
            assertThat(future.get(5, TimeUnit.SECONDS)).isEqualTo(ROWS);
        }
        executor.shutdown();

        // then
        assertThat(slowDelegate.exactPrefixCalls.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("용량을 넘으면 오래 안 쓴 키가 밀려나 다시 읽는다")
    void exactPrefix_WhenOverMaximumSize_EvictsAndReadsAgain() {
        // given
        CachingBuildTransitionReader tinyReader = new CachingBuildTransitionReader(
                delegate, recentPatchWindow, servingDataVersion, coreItemIds::get, Caffeine.newBuilder().maximumSize(1).executor(Runnable::run).build());

        // when
        tinyReader.exactPrefix(request(List.of(6673L)));
        tinyReader.exactPrefix(request(List.of(3031L)));
        tinyReader.exactPrefix(request(List.of(6673L)));

        // then
        assertThat(delegate.exactPrefixCalls.get()).isEqualTo(3);
    }

    @Test
    @DisplayName("요청의 Core 목록이 달라도 세대를 바꾸지 않고, 세대의 Core 목록으로 읽는다")
    void exactPrefix_WhenRequestCoreItemsDiffer_KeepsGenerationAndUsesItsCoreItems() {
        // given
        RecordingReader recording = new RecordingReader();
        CachingBuildTransitionReader recordingReader = newReader(recording);

        // when
        recordingReader.exactPrefix(request(List.of(6673L)));
        recordingReader.exactPrefix(new BuildTransitionRequest(
                157L, ChampionPosition.MID, List.of(6673L), Set.of(1L)));

        // then
        assertThat(recordingReader.currentGeneration()).isEqualTo(1);
        assertThat(recording.coreItemIds).containsExactly(CORE_ITEM_IDS);
    }

    @Test
    @DisplayName("요청은 세대를 바꾸지 않는다. 패치 창이 바뀌어도 갱신 요청이 올 때까지 지금 세대로 응답한다")
    void exactPrefix_WhenPatchWindowChangesWithoutRefresh_KeepsGeneration() {
        // given
        reader.exactPrefix(request(List.of(6673L)));
        given(recentPatchWindow.current()).willReturn(new RecentPatchWindow(Set.of("16.18")));

        // when
        reader.exactPrefix(request(List.of(6673L)));

        // then
        assertThat(delegate.exactPrefixCalls.get()).isEqualTo(1);
        assertThat(reader.currentGeneration()).isEqualTo(1);
    }

    @Test
    @DisplayName("워머가 없으면 복제 버전이 오를 때 바로 새 세대로 바꾸고 다시 읽는다")
    void requestRefresh_WhenStatsVersionRisesWithoutWarmer_SwitchesImmediately() {
        // given
        reader.exactPrefix(request(List.of(6673L)));

        // when
        servingDataVersion.update(2);
        reader.exactPrefix(request(List.of(6673L)));

        // then
        assertThat(delegate.exactPrefixCalls.get()).isEqualTo(2);
        assertThat(reader.servingStatsVersion()).isEqualTo(2);
        assertThat(reader.currentGeneration()).isEqualTo(2);
    }

    @Test
    @DisplayName("갱신 요청이 와도 데이터 버전이 그대로면 세대를 바꾸지 않는다")
    void requestRefresh_WhenNothingChanged_KeepsGeneration() {
        // given
        reader.exactPrefix(request(List.of(6673L)));

        // when
        reader.requestRefresh();
        reader.exactPrefix(request(List.of(6673L)));

        // then
        assertThat(reader.currentGeneration()).isEqualTo(1);
        assertThat(delegate.exactPrefixCalls.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("복제 버전이 그대로여도 Core 목록이 바뀌었으면 갱신 요청 때 새 세대로 바꾼다")
    void requestRefresh_WhenOnlyCoreItemsChanged_SwitchesGeneration() {
        // given
        RecordingReader recording = new RecordingReader();
        CachingBuildTransitionReader recordingReader = newReader(recording);
        recordingReader.exactPrefix(request(List.of(6673L)));
        coreItemIds.set(Set.of(3031L));

        // when
        recordingReader.requestRefresh();
        recordingReader.exactPrefix(request(List.of(6673L)));

        // then
        assertThat(recordingReader.currentGeneration()).isEqualTo(2);
        assertThat(recording.coreItemIds).containsExactly(CORE_ITEM_IDS, Set.of(3031L));
    }

    @Test
    @DisplayName("워머가 있으면 새 세대를 채우는 동안 옛 세대로 응답하고, 다 채운 뒤 바꾼다")
    void requestRefresh_WithWarmer_ServesOldGenerationUntilWarmed() {
        // given
        ManualExecutor executor = new ManualExecutor();
        reader.useWarmer(target -> target.exactPrefix(request(List.of(6673L))), executor);
        reader.exactPrefix(request(List.of(6673L)));

        // when: 알림으로 버전이 오르고, 워밍업이 끝나기 전에 요청이 온다
        servingDataVersion.update(2);
        reader.exactPrefix(request(List.of(6673L)));

        // then
        assertThat(reader.isRefreshing()).isTrue();
        assertThat(reader.servingStatsVersion()).isEqualTo(1);
        assertThat(delegate.exactPrefixCalls.get()).isEqualTo(1);

        // when: 워밍업이 끝난다
        executor.runAll();
        reader.exactPrefix(request(List.of(6673L)));

        // then: 새 세대는 워밍업에서 한 번 읽었고, 이후 요청은 히트다
        assertThat(reader.isRefreshing()).isFalse();
        assertThat(reader.servingStatsVersion()).isEqualTo(2);
        assertThat(delegate.exactPrefixCalls.get()).isEqualTo(2);
    }

    @Test
    @DisplayName("갱신 요청이 여러 번 와도 워커는 하나이고, 마지막 버전으로 한 번만 바꾼다")
    void requestRefresh_WhenRequestedRepeatedly_RunsOneWorkerToLatestVersion() {
        // given
        ManualExecutor executor = new ManualExecutor();
        reader.useWarmer(target -> target.exactPrefix(request(List.of(6673L))), executor);
        reader.exactPrefix(request(List.of(6673L)));

        // when
        servingDataVersion.update(2);
        servingDataVersion.update(3);
        reader.requestRefresh();

        // then
        assertThat(executor.size()).isEqualTo(1);

        // when
        executor.runAll();

        // then
        assertThat(reader.servingStatsVersion()).isEqualTo(3);
        assertThat(reader.currentGeneration()).isEqualTo(2);
    }

    @Test
    @DisplayName("워밍업이 Error로 끝나도 진행 중 표시가 풀려 다음 갱신 요청에서 다시 바꾼다")
    void requestRefresh_WhenWarmupThrowsError_RetriesOnNextRequest() {
        // given
        AtomicInteger warmups = new AtomicInteger();
        reader.useWarmer(target -> {
            if (warmups.incrementAndGet() == 1) {
                throw new StackOverflowError("simulated");
            }
        }, Runnable::run);
        reader.exactPrefix(request(List.of(6673L)));

        // when
        try {
            servingDataVersion.update(2);
        } catch (StackOverflowError ignored) {
            // 첫 워밍업이 Error로 끝난다
        }

        // then
        assertThat(reader.isRefreshing()).isFalse();
        assertThat(reader.servingStatsVersion()).isEqualTo(1);

        // when
        reader.requestRefresh();

        // then
        assertThat(reader.servingStatsVersion()).isEqualTo(2);
        assertThat(warmups.get()).isEqualTo(2);
    }

    @Test
    @DisplayName("요청이 한 번도 없었으면 첫 요청이 최신 버전으로 첫 세대를 만든다")
    void exactPrefix_WhenNoRequestBeforeVersionChange_StartsWithLatestVersion() {
        // given
        databaseVersion.set(5);

        // when
        reader.exactPrefix(request(List.of(6673L)));

        // then
        assertThat(reader.servingStatsVersion()).isEqualTo(5);
        assertThat(reader.currentGeneration()).isEqualTo(1);
    }

    @Test
    @DisplayName("요청의 첫 조회는 미스, 다시 읽으면 히트로 센다")
    void bindMetrics_WhenSameKeyRequestedTwice_CountsMissThenHit() {
        // given
        MeterRegistry registry = new SimpleMeterRegistry();
        reader.bindMetrics(registry);

        // when
        reader.exactPrefix(request(List.of(6673L)));
        reader.exactPrefix(request(List.of(6673L)));
        reader.lastItem(request(List.of(6673L)));

        // then
        assertThat(requestCount(registry, "hit")).isEqualTo(1);
        assertThat(requestCount(registry, "miss")).isEqualTo(2);
    }

    @Test
    @DisplayName("원본 조회가 실패한 요청도 미스로 센다")
    void bindMetrics_WhenDelegateFails_CountsMiss() {
        // given
        MeterRegistry registry = new SimpleMeterRegistry();
        BuildTransitionReader failing = mock(BuildTransitionReader.class);
        given(failing.exactPrefix(any())).willThrow(new IllegalStateException("simulated"));
        CachingBuildTransitionReader failingReader = newReader(failing);
        failingReader.bindMetrics(registry);

        // when & then
        assertThatThrownBy(() -> failingReader.exactPrefix(request(List.of(6673L))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(requestCount(registry, "hit")).isZero();
        assertThat(requestCount(registry, "miss")).isEqualTo(1);
    }

    @Test
    @DisplayName("기동 워밍업은 요청이 읽을 세대를 채우되 히트와 미스로 세지 않는다")
    void warmupReader_WhenFillingActiveGeneration_IsNotCounted() {
        // given
        MeterRegistry registry = new SimpleMeterRegistry();
        reader.bindMetrics(registry);

        // when
        reader.warmupReader().exactPrefix(request(List.of(6673L)));
        reader.warmupReader().lastItem(request(List.of(6673L)));

        // then
        assertThat(requestCount(registry, "hit")).isZero();
        assertThat(requestCount(registry, "miss")).isZero();

        // when
        reader.exactPrefix(request(List.of(6673L)));
        reader.lastItem(request(List.of(6673L)));

        // then
        assertThat(delegate.exactPrefixCalls.get()).isEqualTo(1);
        assertThat(requestCount(registry, "hit")).isEqualTo(2);
        assertThat(requestCount(registry, "miss")).isZero();
    }

    @Test
    @DisplayName("새 세대를 채우는 워밍업도 히트와 미스로 세지 않는다")
    void requestRefresh_WithWarmer_DoesNotCountWarmupReads() {
        // given
        MeterRegistry registry = new SimpleMeterRegistry();
        reader.bindMetrics(registry);
        reader.useWarmer(target -> target.exactPrefix(request(List.of(6673L))), Runnable::run);
        reader.exactPrefix(request(List.of(6673L)));

        // when
        servingDataVersion.update(2);
        reader.exactPrefix(request(List.of(6673L)));

        // then
        assertThat(delegate.exactPrefixCalls.get()).isEqualTo(2);
        assertThat(requestCount(registry, "hit")).isEqualTo(1);
        assertThat(requestCount(registry, "miss")).isEqualTo(1);
    }

    private double requestCount(MeterRegistry registry, String result) {
        return registry.get("build_cache_requests").tag("result", result).functionCounter().count();
    }

    private static class RecordingReader implements BuildTransitionReader {

        private final List<Set<Long>> coreItemIds = new ArrayList<>();

        @Override
        public List<TransitionRow> exactPrefix(BuildTransitionRequest request) {
            coreItemIds.add(request.coreItemIds());
            return ROWS;
        }

        @Override
        public List<TransitionRow> lastItem(BuildTransitionRequest request) {
            return ROWS;
        }
    }

    private static class ManualExecutor implements java.util.concurrent.Executor {

        private final java.util.Deque<Runnable> tasks = new java.util.ArrayDeque<>();

        @Override
        public void execute(Runnable task) {
            tasks.add(task);
        }

        private void runNext() {
            tasks.poll().run();
        }

        private int size() {
            return tasks.size();
        }

        private void runAll() {
            while (!tasks.isEmpty()) {
                runNext();
            }
        }
    }

    private static class CountingReader implements BuildTransitionReader {

        private final List<TransitionRow> rows;
        private final CountDownLatch release;
        private final AtomicInteger exactPrefixCalls = new AtomicInteger();
        private final AtomicInteger lastItemCalls = new AtomicInteger();

        private CountingReader(List<TransitionRow> rows) {
            this(rows, new CountDownLatch(0));
        }

        private CountingReader(List<TransitionRow> rows, CountDownLatch release) {
            this.rows = rows;
            this.release = release;
        }

        @Override
        public List<TransitionRow> exactPrefix(BuildTransitionRequest request) {
            exactPrefixCalls.incrementAndGet();
            await();
            return rows;
        }

        @Override
        public List<TransitionRow> lastItem(BuildTransitionRequest request) {
            lastItemCalls.incrementAndGet();
            return rows;
        }

        private void await() {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
