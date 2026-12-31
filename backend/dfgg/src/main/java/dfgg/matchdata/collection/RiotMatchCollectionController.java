package dfgg.matchdata.collection;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin")
public class RiotMatchCollectionController {

    private final RiotMatchSyncService riotMatchSyncService;
    private final RiotCollectionOrchestrator collectionOrchestrator;

    public RiotMatchCollectionController(RiotMatchSyncService riotMatchSyncService,
                                         RiotCollectionOrchestrator collectionOrchestrator) {
        this.riotMatchSyncService = riotMatchSyncService;
        this.collectionOrchestrator = collectionOrchestrator;
    }

    @PostMapping("/riot/matches")
    public ResponseEntity<Void> syncMatches(
            @RequestParam List<@NotBlank String> puuids,
            @RequestParam(defaultValue = "0") @PositiveOrZero int start,
            @RequestParam(defaultValue = "1") @Min(1) @Max(100) int count
    ) {
        riotMatchSyncService.syncMatches(puuids, start, count);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/riot/matches/timelines")
    public ResponseEntity<Void> syncMissingTimelines() {
        riotMatchSyncService.syncMissingTimelines();
        return ResponseEntity.noContent().build();
    }

    /** 원본은 있지만 아직 정규화하지 않은 매치를 모두 정규화한다. 수집 중 정규화에 실패한 매치를 복구할 때 쓴다. */
    @PostMapping("/riot/matches/normalize")
    public ResponseEntity<Void> normalizePendingMatches(
            @RequestParam
            @Pattern(regexp = "IRON|BRONZE|SILVER|GOLD|PLATINUM|EMERALD|DIAMOND|MASTER|GRANDMASTER|CHALLENGER")
            String tier
    ) {
        collectionOrchestrator.normalizePendingMatches(tier);
        return ResponseEntity.noContent().build();
    }
}
