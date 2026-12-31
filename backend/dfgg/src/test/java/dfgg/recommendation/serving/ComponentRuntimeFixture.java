package dfgg.recommendation.serving;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dfgg.catalog.datadragon.ItemResponse;
import dfgg.recommendation.serving.component.ComponentRecommendationRuntime;
import java.util.List;

/** 테스트 환경에는 조합 모델이 없어 v4가 503이다. Core 추천만 보는 테스트가 빈 조합 추천을 받게 한다. */
final class ComponentRuntimeFixture {

    private ComponentRuntimeFixture() {
    }

    static void makeAvailable(ComponentRecommendationRuntime runtime) throws JsonProcessingException {
        ItemResponse catalog = new ObjectMapper().readValue("""
                {"version":"99.1","dataVersion":"99.1.1","data":{}}
                """, ItemResponse.class);
        when(runtime.isAvailable()).thenReturn(true);
        when(runtime.catalog()).thenReturn(catalog);
        when(runtime.recommend(any(), any())).thenReturn(List.of());
    }
}
