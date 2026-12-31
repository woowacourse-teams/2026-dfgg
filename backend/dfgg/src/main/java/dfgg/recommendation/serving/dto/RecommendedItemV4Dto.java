package dfgg.recommendation.serving.dto;

/** Core 추천 아이템에 구매 묶음을 더한 v4, v5 응답의 아이템 하나. */
public record RecommendedItemV4Dto(
        Long id,
        String name,
        String imageUrl,
        RecommendationDescription description,
        PurchaseBundleDto purchaseBundle
) {
    public static RecommendedItemV4Dto of(RecommendedItemDto core, PurchaseBundleDto purchaseBundle) {
        return new RecommendedItemV4Dto(core.id(), core.name(), core.imageUrl(), core.description(), purchaseBundle);
    }
}
