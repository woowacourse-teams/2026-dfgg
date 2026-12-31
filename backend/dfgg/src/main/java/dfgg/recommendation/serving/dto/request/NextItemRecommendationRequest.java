package dfgg.recommendation.serving.dto.request;

import dfgg.catalog.champion.ChampionDto;
import java.util.List;

/** Core 추천에 넘기는 입력. HTTP 요청의 검증은 {@link NextItemRecommendationV4Request}와 v5 요청이 한다. */
public record NextItemRecommendationRequest(
        ChampionDto myChampion,
        List<Long> purchasedItemIds,
        List<ChampionDto> allies,
        List<ChampionDto> enemies,
        String tier,
        String patch
) {
}
