package dfgg.recommendation.serving;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;

/** 추천 응답 전체를 저장해 둔 JSON과 비교한다. 코드를 옮기거나 통계 조회 방법을 바꿀 때 응답이 달라지지 않는지 본다. */
class RecommendationResponseSnapshotTest extends RecommendationV5PipelineSupport {

    @Test
    void v3_응답이_저장된_응답과_같다() throws Exception {
        assertSameAsSnapshot(V3, v3Body(), "v3");
    }

    @Test
    void 통계가_없는_라인의_v3_응답이_저장된_응답과_같다() throws Exception {
        // given
        String offRole = v3Body().replace("\"야스오\",\"position\":\"MID\"", "\"야스오\",\"position\":\"TOP\"");

        // when & then
        assertSameAsSnapshot(V3, offRole, "v3-off-role");
    }

    @Test
    void v4_응답이_저장된_응답과_같다() throws Exception {
        assertSameAsSnapshot(V4, v4Body(), "v4");
    }

    @Test
    void v5_응답이_저장된_응답과_같다() throws Exception {
        assertSameAsSnapshot(V5, v5Body(5), "v5");
    }

    private void assertSameAsSnapshot(String endpoint, String body, String name) throws Exception {
        String expected = new ClassPathResource("recommendation-snapshot/" + name + ".json")
                .getContentAsString(StandardCharsets.UTF_8);
        mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(content().json(expected, JsonCompareMode.STRICT));
    }
}
