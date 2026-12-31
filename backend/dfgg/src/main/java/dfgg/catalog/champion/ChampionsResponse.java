package dfgg.catalog.champion;

import java.util.List;

public record ChampionsResponse(
        List<ChampionSummaryDto> champions
) {
}
