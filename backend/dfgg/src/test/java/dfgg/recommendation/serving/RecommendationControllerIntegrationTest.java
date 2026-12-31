package dfgg.recommendation.serving;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RecommendationControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @ParameterizedTest
    @ValueSource(strings = {"v1", "v2", "v3"})
    @DisplayName("없앤 추천 버전을 부르면 404다")
    void recommend_WhenRemovedVersion_ReturnsNotFound(String version) throws Exception {
        // given
        String request = """
                {"myChampion":{"name":"말파이트","position":"TOP"},"purchasedItemIds":[],
                 "allies":[{"name":"아군1","position":"JUNGLE"},{"name":"아군2","position":"MID"},
                           {"name":"아군3","position":"BOTTOM"},{"name":"아군4","position":"SUPPORT"}],
                 "enemies":[{"name":"적군1","position":"TOP"},{"name":"적군2","position":"JUNGLE"},
                            {"name":"적군3","position":"MID"},{"name":"적군4","position":"BOTTOM"},
                            {"name":"적군5","position":"SUPPORT"}]}
                """;

        // when & then
        mockMvc.perform(post("/api/recommendations/" + version)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isNotFound());
    }
}
