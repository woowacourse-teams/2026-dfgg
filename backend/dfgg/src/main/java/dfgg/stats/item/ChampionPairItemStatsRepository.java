package dfgg.stats.item;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ChampionPairItemStatsRepository extends JpaRepository<ChampionPairItemStats, Long>, ChampionPairItemStatsReader {

    Optional<ChampionPairItemStats> findByMyChampionIdAndOtherChampionIdAndRelationAndItemId(
            Integer myChampionId, Integer otherChampionId, PairRelation relation, Long itemId
    );

    List<ChampionPairItemStats> findByMyChampionId(Integer myChampionId);

    List<ChampionPairItemStats> findByMyChampionIdAndOtherChampionId(
            Integer myChampionId, Integer otherChampionId
    );
}
