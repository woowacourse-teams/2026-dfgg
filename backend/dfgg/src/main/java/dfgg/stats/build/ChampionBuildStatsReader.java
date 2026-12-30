package dfgg.stats.build;

import java.util.List;
import java.util.Optional;

/** 다른 모듈에 공개하는 조합별 빌드 통계 조회. */
public interface ChampionBuildStatsReader {

    /** 챔피언·포지션·조합 조건에 맞는 모든 빌드 통계를 빌드 키 순으로 조회한다. */
    List<ChampionBuildStats> findAllMatchingStats(
            Long championId,
            String position,
            boolean enemyTankHeavy,
            boolean enemyApHeavy,
            boolean enemyAssassinHeavy,
            boolean allyHasMarksman,
            boolean allyTankHeavy
    );

    /** 지정한 패치·큐·티어 범위에서 챔피언·포지션·조합 조건이 일치하는 빌드 통계를 조회한다. */
    List<ChampionBuildStats> findAllMatchingStatsForScope(
            String patch,
            Integer queueId,
            List<String> tiers,
            Long championId,
            String position,
            boolean enemyTankHeavy,
            boolean enemyApHeavy,
            boolean enemyAssassinHeavy,
            boolean allyHasMarksman,
            boolean allyTankHeavy
    );

    /** 지정한 패치보다 이전이면서 해당 큐·티어 범위에 통계가 존재하는 가장 최근 패치를 조회한다. */
    Optional<String> findLatestPatchBefore(
            int major,
            int minor,
            Integer queueId,
            List<String> tiers
    );
}
