package dfgg.recommendation.serving.component;

import dfgg.catalog.datadragon.ItemResponse;
import dfgg.catalog.patch.PatchVersion;
import java.util.List;
import java.util.Objects;

/** Component 추천과 카탈로그를 함께 들고 있는다. 카탈로그는 서빙 패치가 바뀔 때 함께 바뀐다. */
public final class ComponentRecommendationRuntime {
    private final ComponentRecommendationService recommendations;
    private volatile ItemResponse catalog;

    private ComponentRecommendationRuntime(ComponentRecommendationService recommendations, ItemResponse catalog) {
        this.recommendations = recommendations;
        this.catalog = catalog;
    }

    public static ComponentRecommendationRuntime available(ComponentRecommendationService recommendations,
                                                           ItemResponse catalog) {
        return new ComponentRecommendationRuntime(Objects.requireNonNull(recommendations), Objects.requireNonNull(catalog));
    }

    /** 모델은 있지만 카탈로그를 아직 받지 못했다. 카탈로그를 넣으면 추천이 켜진다. */
    public static ComponentRecommendationRuntime waitingForCatalog(ComponentRecommendationService recommendations) {
        return new ComponentRecommendationRuntime(Objects.requireNonNull(recommendations), null);
    }

    public static ComponentRecommendationRuntime unavailable() {
        return new ComponentRecommendationRuntime(null, null);
    }

    public boolean isAvailable() {
        return catalog != null;
    }

    /** 모델이 있는데 이 패치의 카탈로그를 들고 있지 않은가. */
    public boolean needsCatalogOf(String patch) {
        if (recommendations == null) {
            return false;
        }
        ItemResponse loaded = catalog;
        return loaded == null || !PatchVersion.of(loaded.catalogVersion()).equals(PatchVersion.of(patch));
    }

    public ItemResponse catalog() {
        requireAvailable();
        return catalog;
    }

    /** 카탈로그는 요청이 시작할 때 꺼낸 것을 넘긴다. 요청 중에 바뀌어도 한 패치로 끝까지 계산한다. */
    public List<ComponentRecommendationService.TargetRecommendation> recommend(ComponentRecommendationQuery query,
                                                                                ItemResponse catalog) {
        requireAvailable();
        return recommendations.recommend(query, catalog);
    }

    public void replaceCatalog(ItemResponse next) {
        if (recommendations == null) {
            throw new IllegalStateException("Component 모델이 없습니다.");
        }
        catalog = Objects.requireNonNull(next);
    }

    private void requireAvailable() {
        if (!isAvailable()) {
            throw new IllegalStateException("Component 추천이 준비되지 않았습니다.");
        }
    }
}
