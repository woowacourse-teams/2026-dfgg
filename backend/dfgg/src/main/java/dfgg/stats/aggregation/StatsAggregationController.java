package dfgg.stats.aggregation;

import dfgg.stats.RecentPatchReader;
import dfgg.stats.item.ItemStatsAggregationResult;
import dfgg.stats.item.ItemStatsAggregationService;
import dfgg.stats.position.ChampionPositionAggregationResult;
import dfgg.stats.position.ChampionPositionAggregationService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/mining")
public class StatsAggregationController {

    private final ItemStatsAggregationService itemStatsAggregationService;
    private final ChampionPositionAggregationService championPositionAggregationService;
    private final StatsAggregationRunner statsAggregationRunner;
    private final RecentPatchReader recentPatches;

    public StatsAggregationController(
            ItemStatsAggregationService itemStatsAggregationService,
            ChampionPositionAggregationService championPositionAggregationService,
            StatsAggregationRunner statsAggregationRunner,
            RecentPatchReader recentPatches
    ) {
        this.itemStatsAggregationService = itemStatsAggregationService;
        this.championPositionAggregationService = championPositionAggregationService;
        this.statsAggregationRunner = statsAggregationRunner;
        this.recentPatches = recentPatches;
    }

    /**
     * 등록된 통계 집계를 모두 순서대로 실행한다. 야간 파이프라인이 복제 전에 부른다.
     * 오래 걸리므로 Nginx(60초)를 거치지 않고 활성 슬롯 포트로 부른다.
     */
    @PostMapping("/all")
    public ResponseEntity<StatsAggregationReport> aggregateAll() {
        return ResponseEntity.ok(statsAggregationRunner.runAll());
    }

    /**
     * 4개 generator가 읽을 통계 테이블을 원본 참가자 데이터에서 전량 재계산한다. 멱등하다.
     *
     * <p>저장된 최근 패치 목록에서 고른다. {@code recentPatchWindowSize}는 최신 몇 개 패치를 "최근"으로 볼지다. 기본 2(약 4주). 최근 2패치만 보관한다.
     */
    @PostMapping("/item-stats")
    public ResponseEntity<ItemStatsAggregationResult> aggregateItemStats(
            @RequestParam(defaultValue = "2") @Min(1) @Max(20) int recentPatchWindowSize
    ) {
        return ResponseEntity.ok(itemStatsAggregationService.aggregate(recentPatches.read(recentPatchWindowSize)));
    }

    /** 현재 패치의 챔피언별 라인 분포를 집계한다. 상대 픽 분석 응답의 라인 분포 %가 이 값을 쓴다. */
    @PostMapping("/champion-positions")
    public ResponseEntity<ChampionPositionAggregationResult> aggregateChampionPositions() {
        return ResponseEntity.ok(championPositionAggregationService.aggregate());
    }
}
