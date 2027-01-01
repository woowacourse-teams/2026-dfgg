package dfgg.stats.position;

import dfgg.catalog.patch.PatchVersion;
import dfgg.stats.RecentPatchReader;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 현재 패치의 라인 분포를 원본 참가자 데이터에서 집계한다. 현재 패치는 최근 패치 목록의 최신 패치이고,
 * 그 패치 행을 지운 뒤 새로 넣으므로 다시 돌려도 결과가 같다. 읽는 쪽이 가장 높은 패치를 쓰므로 더 높은 패치의 행도 지운다.
 */
@Service
public class ChampionPositionAggregationService {

    private final RecentPatchReader recentPatches;
    private final ChampionPositionStatsRepository statsRepository;

    public ChampionPositionAggregationService(
            RecentPatchReader recentPatches,
            ChampionPositionStatsRepository statsRepository
    ) {
        this.recentPatches = recentPatches;
        this.statsRepository = statsRepository;
    }

    @Transactional
    public ChampionPositionAggregationResult aggregate() {
        Optional<PatchVersion> currentPatch = PatchVersion.latest(recentPatches.read(1).patches());
        if (currentPatch.isEmpty()) {
            return ChampionPositionAggregationResult.empty();
        }
        String patch = currentPatch.get().value();
        deleteFrom(currentPatch.get());
        return new ChampionPositionAggregationResult(patch, statsRepository.aggregateFrom(patch));
    }

    private void deleteFrom(PatchVersion patch) {
        statsRepository.findDistinctPatches().stream()
                .filter(saved -> PatchVersion.of(saved).compareTo(patch) >= 0)
                .forEach(statsRepository::deleteByPatch);
    }
}
