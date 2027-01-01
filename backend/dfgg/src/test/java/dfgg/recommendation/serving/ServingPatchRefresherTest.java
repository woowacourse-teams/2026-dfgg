package dfgg.recommendation.serving;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dfgg.catalog.datadragon.ItemResponse;
import dfgg.catalog.image.IconFolderProbe.Presence;
import dfgg.catalog.patch.LeagueOfLegendsVersionProperties;
import dfgg.recommendation.candidate.generator.RecentPatchWindowCache;
import dfgg.recommendation.serving.component.ComponentCatalogLoader;
import dfgg.recommendation.serving.component.ComponentRecommendationRuntime;
import dfgg.recommendation.serving.component.ComponentRecommendationService;
import dfgg.stats.RecentPatchReader;
import dfgg.stats.RecentPatchWindow;
import dfgg.stats.version.ServingDataVersion;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ServingPatchRefresherTest {

    private static final Duration RETRY_DELAY = Duration.ofMinutes(5);

    private final RecentPatchReader database = mock(RecentPatchReader.class);
    private final ComponentCatalogLoader catalogs = mock(ComponentCatalogLoader.class);
    private final ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
    private final Map<String, Presence> iconFolders = new HashMap<>();

    private final RecentPatchWindowCache window = new RecentPatchWindowCache(database, 2);
    private final ServingPatch servingPatch =
            new ServingPatch(window, new LeagueOfLegendsVersionProperties("16.1"));
    private final ServingIconVersion icons =
            new ServingIconVersion(version -> iconFolders.getOrDefault(version, Presence.MISSING), true, "16.1");
    private final ServingDataVersion dataVersion = new ServingDataVersion(() -> 1);

    private ComponentRecommendationRuntime components;
    private ServingPatchRefresher refresher;

    @BeforeEach
    void setUp() {
        iconFolders.put("16.23", Presence.EXISTS);
        iconFolders.put("16.24", Presence.EXISTS);
        when(database.read(2)).thenReturn(windowOf("16.23", "16.22"));
        components = ComponentRecommendationRuntime.available(
                mock(ComponentRecommendationService.class), catalogOf("16.23.1"));
        icons.initialize(servingPatch.current(), window.current().patches());
        dataVersion.current();
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(0).run();
            return null;
        }).when(executor).execute(any());
        refresher = new ServingPatchRefresher(
                window, servingPatch, icons, components, catalogs, dataVersion, RETRY_DELAY, executor);
    }

    @Test
    @DisplayName("복제 알림이 오고 최근 패치가 바뀌었으면 재기동 없이 패치 목록, 서빙 패치, 아이콘, 아이템 정보를 바꾼다")
    void refresh_WhenRecentPatchesChanged_SwitchesEverything() {
        // given
        when(database.read(2)).thenReturn(windowOf("16.24", "16.23"));
        when(catalogs.load("16.24")).thenReturn(catalogOf("16.24.1"));

        // when
        dataVersion.update(2);

        // then
        assertServing("16.24", "16.24.1");
        assertThat(window.current().patches()).containsExactlyInAnyOrder("16.24", "16.23");
    }

    @Test
    @DisplayName("최근 패치가 그대로면 아이템 정보를 다시 받지 않는다")
    void refresh_WhenRecentPatchesUnchanged_DoesNothing() {
        // when
        dataVersion.update(2);

        // then
        assertServing("16.23", "16.23.1");
        verifyNoInteractions(catalogs);
        verify(executor, never()).schedule(any(Runnable.class), anyLong(), any());
    }

    @Test
    @DisplayName("아이템 정보를 받지 못하면 모두 옛 패치를 유지하고, 다시 시도해 성공하면 바꾼다")
    void refresh_WhenCatalogFails_KeepsOldValuesAndRetries() {
        // given
        when(database.read(2)).thenReturn(windowOf("16.24", "16.23"));
        when(catalogs.load("16.24"))
                .thenThrow(new IllegalStateException("Data Dragon 장애"))
                .thenReturn(catalogOf("16.24.1"));

        // when
        dataVersion.update(2);

        // then
        assertServing("16.23", "16.23.1");
        assertThat(window.current().patches()).containsExactlyInAnyOrder("16.23", "16.22");

        // when
        scheduledRetry().run();

        // then
        assertServing("16.24", "16.24.1");
    }

    @Test
    @DisplayName("아이콘 폴더가 있는지 확인하지 못하면 옛 패치를 유지하고 다시 시도한다")
    void refresh_WhenIconFolderUnknown_KeepsOldValuesAndRetries() {
        // given
        iconFolders.put("16.24", Presence.UNKNOWN);
        when(database.read(2)).thenReturn(windowOf("16.24", "16.23"));
        when(catalogs.load("16.24")).thenReturn(catalogOf("16.24.1"));

        // when
        dataVersion.update(2);

        // then
        assertServing("16.23", "16.23.1");
        assertThat(scheduledRetry()).isNotNull();
    }

    @Test
    @DisplayName("새 패치 아이콘이 아직 없으면 이전 폴더를 쓰고, 다음 알림 때 생겼으면 새 폴더로 바꾼다")
    void refresh_WhenIconFolderAppearsLater_SwitchesIconsOnNextNotice() {
        // given
        iconFolders.put("16.24", Presence.MISSING);
        when(database.read(2)).thenReturn(windowOf("16.24", "16.23"));
        when(catalogs.load("16.24")).thenReturn(catalogOf("16.24.1"));
        dataVersion.update(2);
        assertThat(servingPatch.current()).isEqualTo("16.24");
        assertThat(icons.current()).isEqualTo("16.23");
        iconFolders.put("16.24", Presence.EXISTS);

        // when
        dataVersion.update(3);

        // then
        assertThat(icons.current()).isEqualTo("16.24");
        verify(catalogs).load("16.24");
    }

    @Test
    @DisplayName("Component 추천이 꺼져 있으면 아이템 정보를 받지 않고 나머지만 바꾼다")
    void refresh_WhenComponentUnavailable_SwitchesWithoutCatalog() {
        // given
        ServingDataVersion otherVersion = new ServingDataVersion(() -> 1);
        otherVersion.current();
        new ServingPatchRefresher(window, servingPatch, icons, ComponentRecommendationRuntime.unavailable(), catalogs,
                otherVersion, RETRY_DELAY, executor);
        when(database.read(2)).thenReturn(windowOf("16.24", "16.23"));

        // when
        otherVersion.update(2);

        // then
        assertThat(servingPatch.current()).isEqualTo("16.24");
        verifyNoInteractions(catalogs);
    }

    @Test
    @DisplayName("기동 때 아이템 정보를 받지 못했으면 패치가 그대로여도 다시 받아 Component 추천을 켠다")
    void refresh_WhenCatalogMissingSinceStartup_LoadsCatalog() {
        // given
        ComponentRecommendationRuntime waiting =
                ComponentRecommendationRuntime.waitingForCatalog(mock(ComponentRecommendationService.class));
        ServingDataVersion otherVersion = new ServingDataVersion(() -> 1);
        otherVersion.current();
        new ServingPatchRefresher(window, servingPatch, icons, waiting, catalogs, otherVersion, RETRY_DELAY, executor);
        when(catalogs.load("16.23")).thenReturn(catalogOf("16.23.1"));
        assertThat(waiting.isAvailable()).isFalse();

        // when
        otherVersion.update(2);

        // then
        assertThat(waiting.isAvailable()).isTrue();
        assertThat(waiting.catalog().catalogVersion()).isEqualTo("16.23.1");
    }

    @Test
    @DisplayName("기동하는 사이 최근 패치가 바뀌었으면 알림이 없어도 기동이 끝날 때 따라잡는다")
    void refreshOnStartup_WhenPatchesChangedWhileStarting_Switches() {
        // given
        when(database.read(2)).thenReturn(windowOf("16.24", "16.23"));
        when(catalogs.load("16.24")).thenReturn(catalogOf("16.24.1"));

        // when
        refresher.refreshOnStartup();

        // then
        assertServing("16.24", "16.24.1");
    }

    @Test
    @DisplayName("기동이 끝날 때도 아이템 정보를 받지 못하면 잠시 뒤 다시 시도한다")
    void refreshOnStartup_WhenCatalogStillFails_SchedulesRetry() {
        // given
        when(database.read(2)).thenReturn(windowOf("16.24", "16.23"));
        when(catalogs.load("16.24")).thenThrow(new IllegalStateException("Data Dragon 장애"));

        // when
        refresher.refreshOnStartup();

        // then
        assertServing("16.23", "16.23.1");
        assertThat(scheduledRetry()).isNotNull();
    }

    @Test
    @DisplayName("새 패치에 쓸 아이콘 폴더가 하나도 없으면 지금 쓰는 폴더를 유지하고 다음 알림 때 다시 본다")
    void refresh_WhenNoIconFolderExists_KeepsCurrentFolder() {
        // given
        iconFolders.put("16.25", Presence.MISSING);
        iconFolders.put("16.24", Presence.MISSING);
        when(database.read(2)).thenReturn(windowOf("16.25", "16.24"));
        when(catalogs.load("16.25")).thenReturn(catalogOf("16.25.1"));

        // when
        dataVersion.update(2);

        // then
        assertThat(servingPatch.current()).isEqualTo("16.25");
        assertThat(icons.current()).isEqualTo("16.23");
        assertThat(icons.follows("16.25")).isFalse();
    }

    @Test
    @DisplayName("패치 없이 기동한 뒤 첫 갱신이 실패하면 새 패치를 쓰는 것으로 알리지 않는다")
    void servingWindow_WhenFirstRefreshFails_ReportsNothing() {
        // given
        RecentPatchWindowCache emptyWindow = new RecentPatchWindowCache(database, 2);
        when(database.read(2)).thenReturn(windowOf());
        ServingPatch fallbackPatch = new ServingPatch(emptyWindow, new LeagueOfLegendsVersionProperties("16.1"));
        assertThat(fallbackPatch.current()).isEqualTo("16.1");
        ServingPatchRefresher started = new ServingPatchRefresher(emptyWindow, fallbackPatch, icons, components,
                catalogs, new ServingDataVersion(() -> 1), RETRY_DELAY, executor);
        when(database.read(2)).thenReturn(windowOf("16.24", "16.23"));
        when(catalogs.load("16.24")).thenThrow(new IllegalStateException("Data Dragon 장애"));

        // when
        started.requestRefresh();

        // then
        assertThat(emptyWindow.loaded().isEmpty()).isTrue();
        assertThat(started.servingWindow().isEmpty()).isTrue();

        // when: 실패한 뒤 추천 요청이 들어와도 새 목록을 쓰지 않는다
        RecentPatchWindow used = emptyWindow.current();

        // then
        assertThat(used.isEmpty()).isTrue();
        assertThat(started.servingWindow().isEmpty()).isTrue();
    }

    @Test
    @DisplayName("패치 없이 기동한 서버는 대체 패치가 새 패치와 같아도 갱신을 마쳐야 새 목록을 쓴다")
    void servingWindow_WhenFallbackEqualsNewPatch_ReportsOnlyAfterRefresh() {
        // given
        RecentPatchWindowCache emptyWindow = new RecentPatchWindowCache(database, 2);
        when(database.read(2)).thenReturn(windowOf());
        ServingPatch fallbackPatch = new ServingPatch(emptyWindow, new LeagueOfLegendsVersionProperties("16.23"));
        assertThat(fallbackPatch.current()).isEqualTo("16.23");
        ServingPatchRefresher started = new ServingPatchRefresher(emptyWindow, fallbackPatch, icons, components,
                catalogs, new ServingDataVersion(() -> 1), RETRY_DELAY, executor);
        when(database.read(2)).thenReturn(windowOf("16.23", "16.22"));

        // when: 알림을 놓친 채 추천 요청이 들어온다
        emptyWindow.current();

        // then
        assertThat(started.servingWindow().isEmpty()).isTrue();

        // when
        started.requestRefresh();

        // then
        assertThat(started.servingWindow().patches()).containsExactlyInAnyOrder("16.23", "16.22");
        assertThat(emptyWindow.current().patches()).containsExactlyInAnyOrder("16.23", "16.22");
    }

    @Test
    @DisplayName("아이템 정보를 받지 못한 서버는 최근 패치를 쓰는 것으로 알리지 않는다")
    void servingWindow_WhenCatalogMissing_ReportsNothing() {
        // given
        ComponentRecommendationRuntime waiting =
                ComponentRecommendationRuntime.waitingForCatalog(mock(ComponentRecommendationService.class));
        ServingPatchRefresher started = new ServingPatchRefresher(window, servingPatch, icons, waiting,
                catalogs, new ServingDataVersion(() -> 1), RETRY_DELAY, executor);

        // when & then
        assertThat(started.servingWindow().isEmpty()).isTrue();
        assertThat(refresher.servingWindow().patches()).containsExactlyInAnyOrder("16.23", "16.22");
    }

    @Test
    @DisplayName("읽은 최근 패치가 비어 있으면 지금 패치를 유지한다")
    void refresh_WhenNoRecentPatches_KeepsCurrent() {
        // given
        when(database.read(2)).thenReturn(windowOf());

        // when
        dataVersion.update(2);

        // then
        assertServing("16.23", "16.23.1");
    }

    private void assertServing(String patch, String catalogVersion) {
        assertThat(servingPatch.current()).isEqualTo(patch);
        assertThat(icons.current()).isEqualTo(patch);
        assertThat(components.catalog().catalogVersion()).isEqualTo(catalogVersion);
    }

    private Runnable scheduledRetry() {
        ArgumentCaptor<Runnable> retry = ArgumentCaptor.forClass(Runnable.class);
        verify(executor).schedule(retry.capture(), eq(RETRY_DELAY.toMillis()), eq(TimeUnit.MILLISECONDS));
        return retry.getValue();
    }

    private static RecentPatchWindow windowOf(String... patches) {
        return new RecentPatchWindow(Set.of(patches));
    }

    private static ItemResponse catalogOf(String version) {
        return new ItemResponse(null, version, Map.of());
    }
}
