package dfgg.domain.itemstats;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ChampionPairItemStatsRepository extends JpaRepository<ChampionPairItemStats, Long> {

    Optional<ChampionPairItemStats> findByMyChampionIdAndOtherChampionIdAndRelationAndItemId(
            Integer myChampionId, Integer otherChampionId, PairRelation relation, Long itemId
    );

    List<ChampionPairItemStats> findByMyChampionId(Integer myChampionId);

    List<ChampionPairItemStats> findByMyChampionIdAndOtherChampionId(
            Integer myChampionId, Integer otherChampionId
    );

    List<ChampionPairItemStats> findByMyChampionIdAndRelationAndOtherChampionIdIn(
            Integer myChampionId, PairRelation relation, Collection<Integer> otherChampionIds
    );

    /** 추천 후보를 찾을 때 쓴다. 통계에 섞인 Core가 아닌 아이템을 읽지 않는다(#297). */
    List<ChampionPairItemStats> findByMyChampionIdAndRelationAndOtherChampionIdInAndItemIdIn(
            Integer myChampionId, PairRelation relation, Collection<Integer> otherChampionIds, Collection<Long> itemIds
    );
}
