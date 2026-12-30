package dfgg.recommendation.serving.dto.response;

import dfgg.recommendation.serving.dto.RecommendedItemDto;
import java.util.List;

public record NextItemRecommendationResponse(
        List<RecommendedItemDto> recommendedItems
) {
}
