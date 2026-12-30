package dfgg.matchdata.collection;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class RiotMatchCollectionControllerTest {

    private RiotMatchSyncService riotMatchSyncService;
    private RiotCollectionOrchestrator collectionOrchestrator;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        riotMatchSyncService = mock(RiotMatchSyncService.class);
        collectionOrchestrator = mock(RiotCollectionOrchestrator.class);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new RiotMatchCollectionController(riotMatchSyncService, collectionOrchestrator))
                .build();
    }

    @Test
    void 전달받은_플레이어와_기본_매치_범위를_동기화한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches")
                        .param("puuids", "puuid-1"))
                .andExpect(status().isNoContent());

        verify(riotMatchSyncService).syncMatches(List.of("puuid-1"), 0, 1);
    }

    @Test
    void 요청_파라미터로_플레이어와_매치_조회_범위를_지정한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches")
                        .param("puuids", "puuid-1", "puuid-2")
                        .param("start", "20")
                        .param("count", "50"))
                .andExpect(status().isNoContent());

        verify(riotMatchSyncService).syncMatches(
                List.of("puuid-1", "puuid-2"),
                20,
                50
        );
    }

    @Test
    void 수집할_플레이어를_전달하지_않으면_요청을_거부한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(riotMatchSyncService);
    }

    @Test
    void 누락된_Timeline을_보완한다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches/timelines"))
                .andExpect(status().isNoContent());

        verify(riotMatchSyncService).syncMissingTimelines();
    }

    @ParameterizedTest
    @ValueSource(strings = {"PLATINUM", "MASTER", "GRANDMASTER", "CHALLENGER"})
    void 지정한_티어로_정규화하지_않은_매치를_정규화한다(String tier) throws Exception {
        mockMvc.perform(post("/admin/riot/matches/normalize")
                        .param("tier", tier))
                .andExpect(status().isNoContent());

        verify(collectionOrchestrator).normalizePendingMatches(tier);
    }

    @Test
    void 지원하지_않는_티어로는_정규화하지_않는다() throws Exception {
        mockMvc.perform(post("/admin/riot/matches/normalize")
                        .param("tier", "INVALID"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(collectionOrchestrator);
    }
}
