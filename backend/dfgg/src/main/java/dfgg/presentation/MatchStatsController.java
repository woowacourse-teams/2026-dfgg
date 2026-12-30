package dfgg.presentation;

import dfgg.application.stats.ChampionBuildStatsRebuildMatchService;
import dfgg.matchdata.collection.RiotCollectionOrchestrator;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin")
public class MatchStatsController {

    private final RiotCollectionOrchestrator collectionOrchestrator;
    private final ChampionBuildStatsRebuildMatchService statsRebuildService;

    public MatchStatsController(
            RiotCollectionOrchestrator collectionOrchestrator,
            ChampionBuildStatsRebuildMatchService statsRebuildService
    ) {
        this.collectionOrchestrator = collectionOrchestrator;
        this.statsRebuildService = statsRebuildService;
    }

    @PostMapping("/riot/matches/stats")
    public ResponseEntity<Void> rebuildStats(
            @RequestParam
            @Pattern(regexp = "IRON|BRONZE|SILVER|GOLD|PLATINUM|EMERALD|DIAMOND|MASTER|GRANDMASTER|CHALLENGER")
            String tier
    ) {
        // 신규 매치는 정규화 객체를 바로 집계하고, 과거 미완료 데이터는 DB에서 찾아 복구한다.
        try {
            collectionOrchestrator.normalizeAndAggregatePendingMatches(tier);
        } finally {
            // 신규 처리에서 실패해도 기존 정규화 데이터의 복구·백필은 실행한다.
            statsRebuildService.rebuildAll(tier);
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/riot/matches/{matchId}/stats/replay")
    public ResponseEntity<Void> replayStats(
            @PathVariable String matchId,
            @RequestParam
            @Pattern(regexp = "IRON|BRONZE|SILVER|GOLD|PLATINUM|EMERALD|DIAMOND|MASTER|GRANDMASTER|CHALLENGER")
            String tier
    ) {
        statsRebuildService.replayOne(matchId, tier);
        return ResponseEntity.noContent().build();
    }
}
