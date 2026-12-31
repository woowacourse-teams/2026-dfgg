package dfgg.recommendation.serving;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dfgg.recommendation.candidate.generator.RecentPatchWindowCache;
import dfgg.stats.RecentPatchWindow;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ServingPatchAdminControllerTest {

    private final RecentPatchWindowCache window = mock(RecentPatchWindowCache.class);
    private final ServingPatchRefresher refresher = mock(ServingPatchRefresher.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new ServingPatchAdminController(window, refresher)).build();

    @Test
    @DisplayName("응답에 쓰는 최근 패치를 숫자로 높은 순으로 알려 준다")
    void status_ReturnsServingPatchesNewestFirst() throws Exception {
        // given
        when(window.current()).thenReturn(new RecentPatchWindow(Set.of("16.9", "16.10")));

        // when & then
        mvc.perform(get("/admin/serving-patch"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recentPatches").value("16.10,16.9"));
    }

    @Test
    @DisplayName("갱신을 요청하면 패치 캐시를 다시 읽게 한다")
    void refresh_RequestsRefresh() throws Exception {
        // given
        when(window.current()).thenReturn(new RecentPatchWindow(Set.of("16.10")));

        // when & then
        mvc.perform(post("/admin/serving-patch/refresh")).andExpect(status().isOk());
        verify(refresher).requestRefresh();
    }
}
