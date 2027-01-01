package dfgg.recommendation.candidate.generator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dfgg.stats.RecentPatchReader;
import dfgg.stats.RecentPatchWindow;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RecentPatchWindowCacheTest {

    private static final int WINDOW_SIZE = 3;

    private final RecentPatchReader recentPatches = mock(RecentPatchReader.class);

    @Test
    @DisplayName("여러 번 꺼내도 최근 패치 목록은 DB에서 한 번만 계산한다")
    void current_WhenCalledRepeatedly_LoadPatchesOnce() {
        // given
        when(recentPatches.read(WINDOW_SIZE)).thenReturn(new RecentPatchWindow(Set.of("16.16", "16.17", "16.18")));
        RecentPatchWindowCache cache = new RecentPatchWindowCache(recentPatches, WINDOW_SIZE);

        // when
        cache.current();
        cache.current();
        cache.current();

        // then
        verify(recentPatches, times(1)).read(WINDOW_SIZE);
    }

    @Test
    @DisplayName("빈 DB로 기동했으면 데이터가 들어와도 갱신이 바꿔 줄 때까지 빈 창을 유지한다")
    void current_WhenStartedEmpty_KeepsEmptyUntilReplaced() {
        // given
        RecentPatchWindow added = new RecentPatchWindow(Set.of("16.18"));
        when(recentPatches.read(WINDOW_SIZE))
                .thenReturn(new RecentPatchWindow(Set.of()))
                .thenReturn(added);
        RecentPatchWindowCache cache = new RecentPatchWindowCache(recentPatches, WINDOW_SIZE);
        cache.current();

        // when
        RecentPatchWindow beforeRefresh = cache.current();
        cache.replace(added);

        // then
        assertThat(beforeRefresh.isEmpty()).isTrue();
        assertThat(cache.current().patches()).containsExactly("16.18");
    }

    @Test
    @DisplayName("첫 요청이 동시에 몰려도 최근 패치 목록은 한 번만 계산한다")
    void current_WhenCalledConcurrently_LoadPatchesOnce() throws Exception {
        // given: 첫 계산이 끝나지 않은 동안 다른 요청들이 들어온다
        CountDownLatch slowQuery = new CountDownLatch(1);
        when(recentPatches.read(WINDOW_SIZE)).thenAnswer(invocation -> {
            slowQuery.await(2, TimeUnit.SECONDS);
            return new RecentPatchWindow(Set.of("16.18"));
        });
        RecentPatchWindowCache cache = new RecentPatchWindowCache(recentPatches, WINDOW_SIZE);
        ExecutorService requests = Executors.newFixedThreadPool(8);

        // when
        List<Future<RecentPatchWindow>> results = new ArrayList<>();
        for (int request = 0; request < 8; request++) {
            results.add(requests.submit(cache::current));
        }
        Thread.sleep(200);
        slowQuery.countDown();

        // then
        for (Future<RecentPatchWindow> result : results) {
            assertThat(result.get(3, TimeUnit.SECONDS).patches()).containsExactly("16.18");
        }
        verify(recentPatches, times(1)).read(WINDOW_SIZE);
        requests.shutdown();
    }
}
