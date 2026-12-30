package dfgg.matchdata.collection;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class RiotMatchCollectionControllerTest {

    private RiotMatchSyncService riotMatchSyncService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        riotMatchSyncService = mock(RiotMatchSyncService.class);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new RiotMatchCollectionController(riotMatchSyncService))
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
}
