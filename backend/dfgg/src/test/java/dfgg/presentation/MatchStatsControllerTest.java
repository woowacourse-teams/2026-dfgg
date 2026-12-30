package dfgg.presentation;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dfgg.application.stats.ChampionBuildStatsRebuildMatchService;
import dfgg.matchdata.collection.RiotCollectionOrchestrator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MatchStatsControllerTest {

    private RiotCollectionOrchestrator collectionOrchestrator;
    private ChampionBuildStatsRebuildMatchService statsRebuildService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        collectionOrchestrator = mock(RiotCollectionOrchestrator.class);
        statsRebuildService = mock(ChampionBuildStatsRebuildMatchService.class);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new MatchStatsController(collectionOrchestrator, statsRebuildService))
                .build();
    }

    @Test
    void 지정한_티어로_신규_매치를_즉시_집계하고_미완료_통계를_백필한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches/stats")
                        .param("tier", "PLATINUM"))
                .andExpect(status().isNoContent());

        InOrder order = inOrder(collectionOrchestrator, statsRebuildService);
        order.verify(collectionOrchestrator).normalizeAndAggregatePendingMatches("PLATINUM");
        order.verify(statsRebuildService).rebuildAll("PLATINUM");
    }

    @Test
    void 신규_매치_처리가_실패해도_미완료_통계_백필을_실행한다() {
        doThrow(new IllegalStateException("statistics unavailable"))
                .when(collectionOrchestrator)
                .normalizeAndAggregatePendingMatches("PLATINUM");
        MatchStatsController controller = new MatchStatsController(collectionOrchestrator, statsRebuildService);

        assertThatThrownBy(() -> controller.rebuildStats("PLATINUM"))
                .isInstanceOf(IllegalStateException.class);

        verify(statsRebuildService).rebuildAll("PLATINUM");
    }

    @Test
    void Master_티어의_빌드_통계를_재생성한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches/stats")
                        .param("tier", "MASTER"))
                .andExpect(status().isNoContent());

        InOrder order = inOrder(collectionOrchestrator, statsRebuildService);
        order.verify(collectionOrchestrator).normalizeAndAggregatePendingMatches("MASTER");
        order.verify(statsRebuildService).rebuildAll("MASTER");
    }

    @Test
    void Grandmaster_티어의_빌드_통계를_재생성한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches/stats")
                        .param("tier", "GRANDMASTER"))
                .andExpect(status().isNoContent());

        InOrder order = inOrder(collectionOrchestrator, statsRebuildService);
        order.verify(collectionOrchestrator).normalizeAndAggregatePendingMatches("GRANDMASTER");
        order.verify(statsRebuildService).rebuildAll("GRANDMASTER");
    }

    @Test
    void Challenger_티어의_빌드_통계를_재생성한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches/stats")
                        .param("tier", "CHALLENGER"))
                .andExpect(status().isNoContent());

        InOrder order = inOrder(collectionOrchestrator, statsRebuildService);
        order.verify(collectionOrchestrator).normalizeAndAggregatePendingMatches("CHALLENGER");
        order.verify(statsRebuildService).rebuildAll("CHALLENGER");
    }

    @Test
    void 지원하지_않는_티어의_빌드_통계_재생성을_거부한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches/stats")
                        .param("tier", "MYTHIC"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(collectionOrchestrator, statsRebuildService);
    }

    @Test
    void 지정한_매치의_통계를_안전하게_재집계한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches/KR_1/stats/replay")
                        .param("tier", "PLATINUM"))
                .andExpect(status().isNoContent());

        verify(statsRebuildService).replayOne("KR_1", "PLATINUM");
        verifyNoInteractions(collectionOrchestrator);
    }

    @Test
    void Master_매치의_통계를_재집계한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches/KR_MASTER/stats/replay")
                        .param("tier", "MASTER"))
                .andExpect(status().isNoContent());

        verify(statsRebuildService).replayOne("KR_MASTER", "MASTER");
        verifyNoInteractions(collectionOrchestrator);
    }
}
