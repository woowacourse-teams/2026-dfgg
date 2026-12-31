package dfgg.recommendation.serving.config;

import dfgg.recommendation.serving.ServingPatch;
import dfgg.recommendation.serving.component.ComponentCatalogLoader;
import dfgg.recommendation.serving.component.ComponentRecommendationRuntime;
import dfgg.recommendation.serving.component.ComponentRecommendationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
public class ComponentRuntimeConfiguration {
    private static final Logger log = LoggerFactory.getLogger(ComponentRuntimeConfiguration.class);

    @Bean
    public ComponentCatalogLoader componentCatalogLoader(RestClient.Builder restClients) {
        return new ComponentCatalogLoader(restClients);
    }

    @Bean
    public ComponentRecommendationRuntime componentRecommendationRuntime(
            ObjectProvider<ComponentRecommendationService> recommendations,
            ServingPatch servingPatch,
            ComponentCatalogLoader catalogs,
            @Value("${recommendation.component-ltr.model-path:}") String modelPath) {
        ComponentRecommendationService service;
        try {
            service = serviceOf(recommendations, modelPath);
        } catch (RuntimeException exception) {
            log.error("Component 추천 준비 실패. Component 추천을 비활성화합니다.", exception);
            return ComponentRecommendationRuntime.unavailable();
        }
        if (service == null) {
            log.info("Component 모델이 설정되지 않아 Component 추천을 비활성화합니다.");
            return ComponentRecommendationRuntime.unavailable();
        }
        return withCatalog(service, servingPatch, catalogs);
    }

    /** 카탈로그를 받지 못하면 꺼 둔 채로 기동하고, ServingPatchRefresher가 다시 받는다. */
    private static ComponentRecommendationRuntime withCatalog(ComponentRecommendationService service,
            ServingPatch servingPatch, ComponentCatalogLoader catalogs) {
        // 패치를 읽다 실패해도 오류 로그에 남길 수 있게 try 밖에 둔다.
        String patch = null;
        try {
            patch = servingPatch.current();
            var catalog = catalogs.load(patch);
            log.info("Component 추천 준비 완료: patch={}, dataVersion={}", patch, catalog.catalogVersion());
            return ComponentRecommendationRuntime.available(service, catalog);
        } catch (RuntimeException exception) {
            log.error("Component 추천 준비 실패: patch={}. 카탈로그를 받을 때까지 Component 추천을 비활성화합니다.", patch, exception);
            return ComponentRecommendationRuntime.waitingForCatalog(service);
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
}
