package dfgg.matchdata.collection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dfgg.matchdata.collection.player.RiotPlayerSyncService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class RiotCollectionOrchestratorTest {

    private static final Instant NOW = Instant.parse("2026-10-25T00:00:00Z");
    // 기본 조회 기간 14일을 뺀 시각이다.
    private static final Instant START_TIME = Instant.parse("2026-10-11T00:00:00Z");

    private RiotPlayerSyncService playerSyncService;
    private RiotMatchSyncService matchSyncService;
    private SimpleMeterRegistry meterRegistry;
    private RiotSchedulerProperties properties;
    private RiotCollectionOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        playerSyncService = mock(RiotPlayerSyncService.class);
        matchSyncService = mock(RiotMatchSyncService.class);
        meterRegistry = new SimpleMeterRegistry();
        properties = new RiotSchedulerProperties();
        properties.setPlayerPageSize(2);
        properties.setPlayerLimit(100);
        properties.setRecoverMissingTimelines(true);
        when(playerSyncService.syncLeagueEntries(
                anyString(), anyString(), anyString(), anyInt()
        )).thenReturn(new RiotPlayerSyncService.SyncResult(0, List.of()));
        when(playerSyncService.syncApexLeague(anyString(), anyString()))
                .thenReturn(new RiotPlayerSyncService.SyncResult(0, List.of()));
        when(matchSyncService.findMatchIdsSince(anyString(), anyInt(), any()))
                .thenReturn(List.of());

        orchestrator = new RiotCollectionOrchestrator(
                properties,
                playerSyncService,
                matchSyncService,
                meterRegistry,
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
    }

    @Test
    void 플레이어부터_원본까지_순서대로_수집한다() {
        when(playerSyncService.syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 1))
                .thenReturn(new RiotPlayerSyncService.SyncResult(
                        2,
                        List.of("puuid-1", "puuid-2")
                ));
        when(matchSyncService.findMatchIdsSince("puuid-1", 20, START_TIME))
                .thenReturn(List.of("KR_1"));
        when(matchSyncService.syncMatch("KR_1", "PLATINUM")).thenReturn(true);
        orchestrator.runOnce();

        InOrder order = inOrder(
                playerSyncService,
                matchSyncService
        );
        order.verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 1);
        order.verify(matchSyncService).findMatchIdsSince("puuid-1", 20, START_TIME);
        order.verify(matchSyncService).syncMatch("KR_1", "PLATINUM");
        order.verify(matchSyncService).findMatchIdsSince("puuid-2", 20, START_TIME);
        order.verify(matchSyncService).syncMissingTimelines();
    }

    @Test
    void 실행이_끝나면_매치_결과를_요약_로그와_메트릭으로_남긴다(CapturedOutput output) {
        collectMatches("KR_NEW", "KR_DUPLICATE", "KR_UNREACHABLE");
        when(matchSyncService.syncMatch("KR_DUPLICATE", "PLATINUM")).thenReturn(false);
        when(matchSyncService.syncMatch("KR_UNREACHABLE", "PLATINUM"))
                .thenThrow(new IllegalStateException("Riot timeout"));

        orchestrator.runOnce();

        assertThat(output).contains("Riot 데이터 수집 실행 요약: tier=PLATINUM, collected=1, duplicate=1, "
                + "collectionFailed=1");
        assertThat(matches("collected")).isEqualTo(1);
        assertThat(matches("duplicate")).isEqualTo(1);
        assertThat(matches("collection_failed")).isEqualTo(1);
    }

    @Test
    void 한_매치의_원본_수집이_실패해도_다음_매치를_계속한다() {
        collectMatches("KR_FAILED", "KR_SUCCEEDED");
        when(matchSyncService.syncMatch("KR_FAILED", "PLATINUM")).thenThrow(new IllegalStateException("Riot timeout"));

        orchestrator.runOnce();

        verify(matchSyncService).syncMatch("KR_SUCCEEDED", "PLATINUM");
    }

    @Test
    void 메트릭은_실행마다_누적되고_수집할_매치가_없어도_모든_결과를_0으로_남긴다() {
        orchestrator.runOnce();
        assertThat(matches("collected")).isZero();

        collectMatches("KR_1");
        orchestrator.runOnce();
        orchestrator.runOnce();

        assertThat(matches("collected")).isEqualTo(1);
        assertThat(matches("duplicate")).isZero();
    }

    @Test
    void 여러_플레이어가_같은_매치를_조회해도_한_번만_끝까지_처리한다() {
        when(playerSyncService.syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 1))
                .thenReturn(new RiotPlayerSyncService.SyncResult(
                        2,
                        List.of("puuid-1", "puuid-2")
                ));
        when(matchSyncService.findMatchIdsSince(anyString(), eq(20), eq(START_TIME)))
                .thenReturn(List.of("KR_SHARED"));
        when(matchSyncService.syncMatch("KR_SHARED", "PLATINUM")).thenReturn(true);
        orchestrator.runOnce();

        verify(matchSyncService, times(2)).findMatchIdsSince(anyString(), eq(20), eq(START_TIME));
        verify(matchSyncService).syncMatch("KR_SHARED", "PLATINUM");
    }

    @Test
    void 설정한_플레이어_수까지만_매치를_수집한다() {
        properties.setPlayerLimit(1);
        properties.setMatchCount(47);
        when(playerSyncService.syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 1))
                .thenReturn(new RiotPlayerSyncService.SyncResult(
                        2,
                        List.of("puuid-1", "puuid-2")
                ));

        orchestrator.runOnce();

        verify(matchSyncService).findMatchIdsSince("puuid-1", 47, START_TIME);
        verify(matchSyncService, never()).findMatchIdsSince("puuid-2", 47, START_TIME);
    }

    @Test
    void Master_리그는_디비전과_페이지_없이_수집한다() {
        properties.setTiers(List.of("MASTER"));
        properties.setDivisions(List.of());
        properties.setPlayerLimit(2);
        when(playerSyncService.syncApexLeague("RANKED_SOLO_5x5", "MASTER"))
                .thenReturn(new RiotPlayerSyncService.SyncResult(
                        3,
                        List.of("puuid-c", "puuid-a", "puuid-b")
                ));

        orchestrator.runOnce();

        verify(playerSyncService).syncApexLeague("RANKED_SOLO_5x5", "MASTER");
        verify(matchSyncService).findMatchIdsSince("puuid-a", 20, START_TIME);
        verify(matchSyncService).findMatchIdsSince("puuid-b", 20, START_TIME);
        verify(matchSyncService, never()).findMatchIdsSince("puuid-c", 20, START_TIME);
    }

    @Test
    void Master_리그_플레이어를_실행마다_순환한다() {
        properties.setTiers(List.of("MASTER"));
        properties.setPlayerLimit(2);
        when(playerSyncService.syncApexLeague("RANKED_SOLO_5x5", "MASTER"))
                .thenReturn(new RiotPlayerSyncService.SyncResult(
                        3,
                        List.of("puuid-c", "puuid-a", "puuid-b")
                ));

        orchestrator.runOnce();
        orchestrator.runOnce();

        verify(matchSyncService, times(2)).findMatchIdsSince("puuid-a", 20, START_TIME);
        verify(matchSyncService).findMatchIdsSince("puuid-b", 20, START_TIME);
        verify(matchSyncService).findMatchIdsSince("puuid-c", 20, START_TIME);
    }

    @Test
    void Master_매치를_Master_표본으로_수집한다() {
        properties.setTiers(List.of("MASTER"));
        properties.setPlayerLimit(1);
        when(playerSyncService.syncApexLeague("RANKED_SOLO_5x5", "MASTER"))
                .thenReturn(new RiotPlayerSyncService.SyncResult(1, List.of("master-puuid")));
        when(matchSyncService.findMatchIdsSince("master-puuid", 20, START_TIME))
                .thenReturn(List.of("KR_MASTER"));
        when(matchSyncService.syncMatch("KR_MASTER", "MASTER")).thenReturn(true);

        orchestrator.runOnce();
        verify(matchSyncService).syncMatch("KR_MASTER", "MASTER");
    }

    @Test
    void Grandmaster_매치를_Grandmaster_표본으로_수집한다() {
        properties.setTiers(List.of("GRANDMASTER"));
        properties.setDivisions(List.of());
        properties.setPlayerLimit(1);
        when(playerSyncService.syncApexLeague("RANKED_SOLO_5x5", "GRANDMASTER"))
                .thenReturn(new RiotPlayerSyncService.SyncResult(1, List.of("grandmaster-puuid")));
        when(matchSyncService.findMatchIdsSince("grandmaster-puuid", 20, START_TIME))
                .thenReturn(List.of("KR_GRANDMASTER"));
        when(matchSyncService.syncMatch("KR_GRANDMASTER", "GRANDMASTER")).thenReturn(true);

        orchestrator.runOnce();

        verify(playerSyncService).syncApexLeague("RANKED_SOLO_5x5", "GRANDMASTER");
        verify(matchSyncService).syncMatch("KR_GRANDMASTER", "GRANDMASTER");
    }

    @Test
    void Challenger_매치를_Challenger_표본으로_수집한다() {
        properties.setTiers(List.of("CHALLENGER"));
        properties.setDivisions(List.of());
        properties.setPlayerLimit(1);
        when(playerSyncService.syncApexLeague("RANKED_SOLO_5x5", "CHALLENGER"))
                .thenReturn(new RiotPlayerSyncService.SyncResult(1, List.of("challenger-puuid")));
        when(matchSyncService.findMatchIdsSince("challenger-puuid", 20, START_TIME))
                .thenReturn(List.of("KR_CHALLENGER"));
        when(matchSyncService.syncMatch("KR_CHALLENGER", "CHALLENGER")).thenReturn(true);

        orchestrator.runOnce();

        verify(playerSyncService).syncApexLeague("RANKED_SOLO_5x5", "CHALLENGER");
        verify(matchSyncService).syncMatch("KR_CHALLENGER", "CHALLENGER");
    }

    @Test
    void 자동_Timeline_복구가_꺼져_있으면_누락_Timeline을_조회하지_않는다() {
        properties.setRecoverMissingTimelines(false);

        orchestrator.runOnce();

        verify(matchSyncService, never()).syncMissingTimelines();
    }

    @Test
    void 한_단계가_실패해도_후속_단계를_계속한다() {
        when(playerSyncService.syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 1))
                .thenThrow(new IllegalStateException("league unavailable"));
        orchestrator.runOnce();
        verify(matchSyncService, never()).findMatchIdsSince(anyString(), eq(20), eq(START_TIME));
        verify(matchSyncService).syncMissingTimelines();
    }

    @Test
    void 스케줄이_성공할_때마다_다음_리그_페이지의_PUUID만_매치_수집에_전달한다() {
        when(playerSyncService.syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 1))
                .thenReturn(new RiotPlayerSyncService.SyncResult(1, List.of("puuid-1")));
        when(playerSyncService.syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 2))
                .thenReturn(new RiotPlayerSyncService.SyncResult(1, List.of("puuid-2")));
        orchestrator.runOnce();
        orchestrator.runOnce();

        verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 1);
        verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 2);
        verify(matchSyncService).findMatchIdsSince("puuid-1", 20, START_TIME);
        verify(matchSyncService).findMatchIdsSince("puuid-2", 20, START_TIME);
    }

    @Test
    void 페이지의_플레이어를_puuid_순으로_실행마다_이어서_쓰고_페이지는_다_쓸_때까지_다시_조회하지_않는다() {
        properties.setPlayerLimit(1);
        when(playerSyncService.syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 1))
                .thenReturn(new RiotPlayerSyncService.SyncResult(3, List.of("puuid-c", "puuid-a", "puuid-b")));
        when(playerSyncService.syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 2))
                .thenReturn(new RiotPlayerSyncService.SyncResult(1, List.of("puuid-d")));

        for (int execution = 0; execution < 4; execution++) {
            orchestrator.runOnce();
        }

        InOrder order = inOrder(matchSyncService);
        order.verify(matchSyncService).findMatchIdsSince("puuid-a", 20, START_TIME);
        order.verify(matchSyncService).findMatchIdsSince("puuid-b", 20, START_TIME);
        order.verify(matchSyncService).findMatchIdsSince("puuid-c", 20, START_TIME);
        order.verify(matchSyncService).findMatchIdsSince("puuid-d", 20, START_TIME);
        verify(playerSyncService).syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 1);
        verify(playerSyncService).syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 2);
    }

    @Test
    void 수집이_실패하면_해당_범위를_다음_스케줄에서_다시_시도한다() {
        when(playerSyncService.syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 1))
                .thenThrow(new IllegalStateException("league unavailable"));
        orchestrator.runOnce();
        orchestrator.runOnce();

        verify(playerSyncService, times(2))
                .syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 1);
        verify(matchSyncService, never()).findMatchIdsSince(anyString(), eq(20), eq(START_TIME));
    }

    @Test
    void 시작_디비전부터_I까지_진행한_뒤_다음_리그_페이지로_이동한다() {
        properties.setDivisions(List.of("IV"));
        when(playerSyncService.syncLeagueEntries(
                anyString(), anyString(), anyString(), anyInt()
        )).thenReturn(new RiotPlayerSyncService.SyncResult(0, List.of("puuid-1")));
        orchestrator.runOnce();
        orchestrator.runOnce();
        orchestrator.runOnce();
        orchestrator.runOnce();
        orchestrator.runOnce();

        verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "IV", 1);
        verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "III", 1);
        verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "II", 1);
        verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 1);
        verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "IV", 2);
    }

    @Test
    void 모든_디비전의_현재_페이지가_비어_있으면_첫_페이지로_돌아간다() {
        properties.setDivisions(List.of("IV"));
        orchestrator.runOnce();
        orchestrator.runOnce();
        orchestrator.runOnce();
        orchestrator.runOnce();
        orchestrator.runOnce();

        verify(playerSyncService, times(2))
                .syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "IV", 1);
        verify(playerSyncService, never())
                .syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "IV", 2);
    }

    @Test
    void 설정된_티어_순서대로_수집하고_첫_티어로_돌아온다() {
        properties.setTiers(List.of("EMERALD", "DIAMOND", "MASTER", "GRANDMASTER", "CHALLENGER"));
        properties.setDivisions(List.of("IV"));
        properties.setRecoverMissingTimelines(false);

        for (int execution = 0; execution < 6; execution++) {
            orchestrator.runOnce();
        }

        InOrder order = inOrder(playerSyncService);
        order.verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "EMERALD", "IV", 1);
        order.verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "DIAMOND", "IV", 1);
        order.verify(playerSyncService)
                .syncApexLeague("RANKED_SOLO_5x5", "MASTER");
        order.verify(playerSyncService)
                .syncApexLeague("RANKED_SOLO_5x5", "GRANDMASTER");
        order.verify(playerSyncService)
                .syncApexLeague("RANKED_SOLO_5x5", "CHALLENGER");
        order.verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "EMERALD", "III", 1);

        order.verifyNoMoreInteractions();
    }

    @Test
    void 티어_수집이_실패해도_다음_티어로_이동하고_실패한_위치를_유지한다() {
        // given
        properties.setTiers(List.of("EMERALD", "DIAMOND"));
        properties.setDivisions(List.of("IV"));
        properties.setRecoverMissingTimelines(false);

        // when
        when(playerSyncService.syncLeagueEntries("RANKED_SOLO_5x5", "EMERALD", "IV", 1))
                .thenThrow(new IllegalStateException("리그 조회 실패"))
                .thenReturn(new RiotPlayerSyncService.SyncResult(0, List.of()));

        for (int execution = 0; execution < 3; execution++) {
            orchestrator.runOnce();
        }

        InOrder order = inOrder(playerSyncService);

        // then
        order.verify(playerSyncService).syncLeagueEntries("RANKED_SOLO_5x5", "EMERALD", "IV", 1);
        order.verify(playerSyncService).syncLeagueEntries("RANKED_SOLO_5x5", "DIAMOND", "IV", 1);
        order.verify(playerSyncService).syncLeagueEntries("RANKED_SOLO_5x5", "EMERALD", "IV", 1);
        order.verifyNoMoreInteractions();
    }

    @Test
    void 상위_티어별_플레이어_수집_위치를_독립적으로_유지한다() {
        // given
        properties.setTiers(List.of("MASTER", "GRANDMASTER"));
        properties.setPlayerLimit(1);
        properties.setRecoverMissingTimelines(false);

        // when
        when(playerSyncService.syncApexLeague("RANKED_SOLO_5x5", "MASTER")).thenReturn(new RiotPlayerSyncService.SyncResult(
                2, List.of("master-a", "master-b")
        ));

        when(playerSyncService.syncApexLeague("RANKED_SOLO_5x5", "GRANDMASTER")).thenReturn(new RiotPlayerSyncService.SyncResult(
                2, List.of("grandmaster-a", "grandmaster-b")
        ));

        for (int execution = 0; execution < 4; execution++) {
            orchestrator.runOnce();
        }

        // then
        InOrder order = inOrder(matchSyncService);

        order.verify(matchSyncService).findMatchIdsSince("master-a", 20, START_TIME);
        order.verify(matchSyncService).findMatchIdsSince("grandmaster-a", 20, START_TIME);
        order.verify(matchSyncService).findMatchIdsSince("master-b", 20, START_TIME);
        order.verify(matchSyncService).findMatchIdsSince("grandmaster-b", 20, START_TIME);

        order.verifyNoMoreInteractions();
    }

    @Test
    void 일반_티어별_페이지와_플레이어_발견_여부를_독립적으로_유지한다() {
        // given
        properties.setTiers(List.of("EMERALD", "DIAMOND"));
        properties.setDivisions(List.of("IV", "III"));
        properties.setRecoverMissingTimelines(false);

        // when
        when(playerSyncService.syncLeagueEntries(
                "RANKED_SOLO_5x5", "EMERALD", "IV", 1
        )).thenReturn(new RiotPlayerSyncService.SyncResult(
                1, List.of("emerald-player")
        ));

        for (int execution = 0; execution < 6; execution++) {
            orchestrator.runOnce();
        }

        // then
        InOrder order = inOrder(playerSyncService);

        order.verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "EMERALD", "IV", 1);
        order.verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "DIAMOND", "IV", 1);
        order.verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "EMERALD", "III", 1);
        order.verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "DIAMOND", "III", 1);
        order.verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "EMERALD", "IV", 2);
        order.verify(playerSyncService)
                .syncLeagueEntries("RANKED_SOLO_5x5", "DIAMOND", "IV", 1);

        order.verifyNoMoreInteractions();
    }

    private double matches(String result) {
        return meterRegistry.get("riot.collection.matches").tag("result", result).counter().count();
    }

    /** 첫 리그 페이지의 플레이어 한 명이 주어진 매치들을 새로 수집하도록 준비한다. */
    private void collectMatches(String... matchIds) {
        when(playerSyncService.syncLeagueEntries("RANKED_SOLO_5x5", "PLATINUM", "I", 1))
                .thenReturn(new RiotPlayerSyncService.SyncResult(1, List.of("puuid-1")));
        when(matchSyncService.findMatchIdsSince("puuid-1", 20, START_TIME)).thenReturn(List.of(matchIds));
        for (String matchId : matchIds) {
            when(matchSyncService.syncMatch(matchId, "PLATINUM")).thenReturn(true);
        }
    }

}
