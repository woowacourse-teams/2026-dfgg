package dfgg.recommendation.serving.dto.response;

import dfgg.recommendation.serving.dto.RecommendedItemV4Dto;
import dfgg.recommendation.serving.dto.SituationalItemDto;
import java.util.List;

public record NextItemRecommendationV4Response(List<RecommendedItemV4Dto> recommendedItems,
                                               List<SituationalItemDto> situationalItems) {
    public NextItemRecommendationV4Response(List<RecommendedItemV4Dto> recommendedItems) {
        this(recommendedItems, List.of());
    }

    public NextItemRecommendationV4Response {
        recommendedItems = List.copyOf(recommendedItems);
        situationalItems = List.copyOf(situationalItems);
    }
}
