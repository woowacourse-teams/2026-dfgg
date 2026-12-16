package dfgg.infrastructure.config;

import dfgg.application.recommend.ServingPatch;
import dfgg.application.recommend.component.ComponentRecommendationRuntime;
import dfgg.application.recommend.component.ComponentRecommendationService;
import dfgg.infrastructure.external.client.DataDragonClient;
import java.net.http.HttpClient;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class ComponentRuntimeConfiguration {
    private static final Logger log = LoggerFactory.getLogger(ComponentRuntimeConfiguration.class);

    @Bean
    public ComponentRecommendationRuntime componentRecommendationRuntime(
            ObjectProvider<ComponentRecommendationService> recommendations,
            ServingPatch servingPatch,
            RestClient.Builder restClients,
            @Value("${recommendation.component-ltr.model-path:}") String modelPath) {
        // 패치를 읽다 실패해도 오류 로그에 남길 수 있게 try 밖에 둔다.
        String patch = null;
        try {
            ComponentRecommendationService service = serviceOf(recommendations, modelPath);
            if (service == null) {
                log.info("Component 모델이 설정되지 않아 Component 추천을 비활성화합니다.");
                return ComponentRecommendationRuntime.unavailable();
            }
            patch = servingPatch.current();
            DataDragonClient client = catalogClient(restClients);
            String dataVersion = client.resolveItemDataVersionForPatch(patch);
            var catalog = client.getLocalizedItems(dataVersion);
            log.info("Component 추천 준비 완료: patch={}, dataVersion={}", patch, dataVersion);
            return ComponentRecommendationRuntime.available(service, catalog);
        } catch (RuntimeException exception) {
            log.error("Component 추천 준비 실패: patch={}. Component 추천을 비활성화합니다.", patch, exception);
            return ComponentRecommendationRuntime.unavailable();
        }
    }

    /** 모델 경로가 비어 있으면 추천 서비스를 만들지 않는다. */
    private static ComponentRecommendationService serviceOf(
            ObjectProvider<ComponentRecommendationService> recommendations, String modelPath) {
        if (modelPath.isBlank()) {
            return null;
        }
        return recommendations.getIfAvailable();
    }

    private DataDragonClient catalogClient(RestClient.Builder restClients) {
        var httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        var requests = new JdkClientHttpRequestFactory(httpClient);
        requests.setReadTimeout(Duration.ofSeconds(5));
        return new DataDragonClient(restClients.clone().requestFactory(requests));
    }
}
