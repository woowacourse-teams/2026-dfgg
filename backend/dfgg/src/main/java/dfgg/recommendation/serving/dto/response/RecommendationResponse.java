package dfgg.recommendation.serving.dto.response;

import dfgg.catalog.item.ItemDto;

import java.util.List;

public record RecommendationResponse(
        String champion,
        String position,
        List<ItemDto> items
) {
}
